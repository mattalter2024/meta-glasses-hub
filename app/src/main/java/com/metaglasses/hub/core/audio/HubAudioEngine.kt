package com.metaglasses.hub.core.audio

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.KeyEvent
import com.metaglasses.hub.core.applet.TempleGesture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.UUID

enum class ListenMode {
    IDLE,
    WAKE_WORD_STANDBY,
    LAUNCHER_COMMAND_PROMPT,
    APPLET_CONTINUOUS,
    DIRECT_PCM_EXTERNAL // Yielded to Gemini Live full-duplex PCM engine
}

data class HubAudioState(
    val listenMode: ListenMode = ListenMode.IDLE,
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val bluetoothDeviceName: String? = null,
    val isBluetoothConnected: Boolean = false,
    val partialTranscript: String = "",
    val lastHeardText: String = "",
    val lastSpokenText: String = ""
)

/**
 * Unified open-ear audio controller for Meta Glasses Hub:
 *  - Single TextToSpeech engine (assistant voice + ducking ambient navigation voice)
 *  - Single Bluetooth SCO / BLE Headset audio router (no conflicts between applets)
 *  - Single SpeechRecognizer supporting 3 clean states:
 *      1. WAKE_WORD_STANDBY: low-friction always-on listening for "Hey Glasses..."
 *      2. LAUNCHER_COMMAND_PROMPT: 1-turn high-priority launcher command capture (after Hey Meta / Temple Tap / Wake)
 *      3. APPLET_CONTINUOUS: hands-free conversation loop for the active exclusive applet
 *  - Single Master MediaSession capturing Ray-Ban Meta capacitive temple taps
 */
class HubAudioEngine(
    private val context: Context,
    private val onAudioRouteChanged: (deviceName: String?, isConnected: Boolean) -> Unit,
    private val onTempleGesture: (TempleGesture) -> Unit,
    private val onSpeechResult: (mode: ListenMode, text: String) -> Unit
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(HubAudioState())
    val state: StateFlow<HubAudioState> = _state.asStateFlow()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechRate = 1.06f
    private var speechRecognizer: SpeechRecognizer? = null
    private var mediaSession: MediaSession? = null
    private var pendingRearmRunnable: Runnable? = null
    private var onTtsDoneCallback: (() -> Unit)? = null

    @Volatile
    private var currentMode: ListenMode = ListenMode.IDLE

    private val assistantAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val navAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val navFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(navAudioAttributes)
        .setWillPauseWhenDucked(false)
        .build()

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshBluetoothRoute(activateSco = false)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshBluetoothRoute(activateSco = false)
        }
    }

    fun initialize() {
        initTts()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        refreshBluetoothRoute(activateSco = false)
    }

    private fun initTts() {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.let { engine ->
                    engine.language = Locale.getDefault()
                    engine.setSpeechRate(speechRate)
                    engine.setAudioAttributes(assistantAudioAttributes)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _state.update { it.copy(isSpeaking = true) }
                        }

                        override fun onDone(utteranceId: String?) {
                            _state.update { it.copy(isSpeaking = false) }
                            runCatching { audioManager.abandonAudioFocusRequest(navFocusRequest) }
                            mainHandler.post {
                                val cb = onTtsDoneCallback
                                onTtsDoneCallback = null
                                cb?.invoke()
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            onDone(utteranceId)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            onDone(utteranceId)
                        }
                    })
                    ttsReady = true
                }
            } else {
                Log.e(TAG, "TTS init failed status=$status")
            }
        }
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.8f, 1.5f)
        if (ttsReady) tts?.setSpeechRate(speechRate)
    }

    fun playWakeChime() = playTone(ToneGenerator.TONE_PROP_BEEP, 95, 65)

    fun playConfirmEarcon() = playTone(ToneGenerator.TONE_PROP_ACK, 120, 60)

    fun playSleepEarcon() = playTone(ToneGenerator.TONE_PROP_BEEP2, 110, 50)

    private fun playTone(toneType: Int, durationMs: Int, volume: Int) {
        mainHandler.post {
            runCatching {
                val stream = if (_state.value.isBluetoothConnected) {
                    AudioManager.STREAM_NOTIFICATION
                } else {
                    AudioManager.STREAM_MUSIC
                }
                val tg = ToneGenerator(stream, volume)
                tg.startTone(toneType, durationMs)
                mainHandler.postDelayed({ runCatching { tg.release() } }, durationMs + 100L)
            }
        }
    }

    fun speakAssistant(
        text: String,
        onDone: (() -> Unit)? = null
    ) {
        val clean = text
            .replace("**", "")
            .replace("*", "")
            .replace("`", "")
            .trim()
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }

        _state.update { it.copy(lastSpokenText = clean) }
        mainHandler.post {
            pauseRecognizerOnly()
            onTtsDoneCallback = onDone
            if (!ttsReady) {
                val cb = onTtsDoneCallback
                onTtsDoneCallback = null
                cb?.invoke()
                return@post
            }
            tts?.setAudioAttributes(assistantAudioAttributes)
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
        }
    }

    /**
     * Speaks ambient turn-by-turn navigation guidance using transient audio ducking
     * so it layers cleanly over music or other applets without hijacking the mic.
     */
    fun speakAmbientNavigation(text: String, playChime: Boolean = false) {
        val clean = text.trim()
        if (clean.isEmpty() || !ttsReady) return
        _state.update { it.copy(lastSpokenText = clean) }

        mainHandler.post {
            audioManager.requestAudioFocus(navFocusRequest)
            if (playChime) playConfirmEarcon()
            tts?.setAudioAttributes(navAudioAttributes)
            tts?.speak(clean, TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString())
        }
    }

    fun stopSpeaking() {
        mainHandler.post {
            onTtsDoneCallback = null
            tts?.stop()
            _state.update { it.copy(isSpeaking = false) }
        }
    }

    fun enterListenMode(mode: ListenMode, playPromptChime: Boolean = false) {
        currentMode = mode
        _state.update { it.copy(listenMode = mode, partialTranscript = "") }

        when (mode) {
            ListenMode.IDLE -> {
                mainHandler.post {
                    cancelPendingRearm()
                    destroyRecognizer()
                    releaseScoRouting()
                }
            }
            ListenMode.DIRECT_PCM_EXTERNAL -> {
                mainHandler.post {
                    cancelPendingRearm()
                    destroyRecognizer()
                    // Do not release SCO here; Gemini LiveAudioEngine takes ownership immediately
                }
            }
            ListenMode.WAKE_WORD_STANDBY,
            ListenMode.LAUNCHER_COMMAND_PROMPT,
            ListenMode.APPLET_CONTINUOUS -> {
                refreshBluetoothRoute(activateSco = true)
                if (playPromptChime) playWakeChime()
                mainHandler.postDelayed({
                    if (currentMode == mode && !_state.value.isSpeaking) {
                        launchRecognizer(mode)
                    }
                }, if (playPromptChime) 180L else 0L)
            }
        }
    }

    private fun launchRecognizer(mode: ListenMode) {
        cancelPendingRearm()
        destroyRecognizer()

        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            Log.w(TAG, "SpeechRecognizer unavailable on device")
            _state.update { it.copy(isListening = false) }
            return
        }

        val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull() ?: return
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _state.update { it.copy(isListening = true) }
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                _state.update { it.copy(isListening = false) }
            }

            override fun onError(error: Int) {
                _state.update { it.copy(isListening = false, partialTranscript = "") }
                if (currentMode != mode) return

                when (mode) {
                    ListenMode.LAUNCHER_COMMAND_PROMPT -> {
                        // Single-shot command timed out cleanly
                        onSpeechResult(mode, "")
                    }
                    ListenMode.WAKE_WORD_STANDBY,
                    ListenMode.APPLET_CONTINUOUS -> {
                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                            currentMode = ListenMode.IDLE
                            _state.update { it.copy(listenMode = ListenMode.IDLE) }
                            return
                        }
                        val delayMs = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 450L
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 800L
                            else -> 1200L
                        }
                        scheduleRearm(mode, delayMs)
                    }
                    else -> Unit
                }
            }

            override fun onResults(results: Bundle?) {
                _state.update { it.copy(isListening = false, partialTranscript = "") }
                if (currentMode != mode) return

                val heard = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()

                if (heard.isNotEmpty()) {
                    _state.update { it.copy(lastHeardText = heard) }
                    onSpeechResult(mode, heard)
                } else if (mode == ListenMode.LAUNCHER_COMMAND_PROMPT) {
                    onSpeechResult(mode, "")
                } else if (mode == ListenMode.WAKE_WORD_STANDBY || mode == ListenMode.APPLET_CONTINUOUS) {
                    scheduleRearm(mode, 400L)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    _state.update { it.copy(partialTranscript = partial) }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (mode == ListenMode.WAKE_WORD_STANDBY) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1600L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
            }
        }

        _state.update { it.copy(isListening = true) }
        runCatching { sr.startListening(intent) }
            .onFailure {
                _state.update { it.copy(isListening = false) }
                if (mode == ListenMode.WAKE_WORD_STANDBY || mode == ListenMode.APPLET_CONTINUOUS) {
                    scheduleRearm(mode, 900L)
                }
            }
    }

    private fun scheduleRearm(mode: ListenMode, delayMs: Long) {
        cancelPendingRearm()
        val r = Runnable {
            if (currentMode == mode && !_state.value.isSpeaking) {
                launchRecognizer(mode)
            }
        }
        pendingRearmRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelPendingRearm() {
        pendingRearmRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRearmRunnable = null
    }

    private fun pauseRecognizerOnly() {
        cancelPendingRearm()
        destroyRecognizer()
    }

    private fun destroyRecognizer() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
        _state.update { it.copy(isListening = false) }
    }

    fun enableMasterTempleSession() {
        if (mediaSession != null) return
        val session = MediaSession(appContext, "MetaGlassesHubSession")
        session.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                @Suppress("DEPRECATION")
                val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                if (event != null && event.action == KeyEvent.ACTION_DOWN) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_MEDIA_PLAY,
                        KeyEvent.KEYCODE_MEDIA_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_HEADSETHOOK -> {
                            onTempleGesture(TempleGesture.SINGLE_TAP)
                            return true
                        }
                        KeyEvent.KEYCODE_MEDIA_NEXT -> {
                            onTempleGesture(TempleGesture.DOUBLE_TAP)
                            return true
                        }
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                            onTempleGesture(TempleGesture.TRIPLE_TAP)
                            return true
                        }
                    }
                }
                return super.onMediaButtonEvent(mediaButtonIntent)
            }

            override fun onPlay() = onTempleGesture(TempleGesture.SINGLE_TAP)
            override fun onPause() = onTempleGesture(TempleGesture.SINGLE_TAP)
            override fun onSkipToNext() = onTempleGesture(TempleGesture.DOUBLE_TAP)
            override fun onSkipToPrevious() = onTempleGesture(TempleGesture.TRIPLE_TAP)
        })

        val playbackState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS
            )
            .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
            .build()
        session.setPlaybackState(playbackState)
        session.isActive = true
        mediaSession = session
    }

    fun disableMasterTempleSession() {
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
    }

    fun refreshBluetoothRoute(activateSco: Boolean) {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val btOutputs = outputs.filter { info ->
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                info.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        val preferredOutput = btOutputs.firstOrNull { info ->
            val name = info.productName?.toString()?.lowercase(Locale.US).orEmpty()
            name.contains("ray-ban") || name.contains("meta") || name.contains("oakley")
        } ?: btOutputs.firstOrNull()

        if (activateSco) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val commDevices = audioManager.availableCommunicationDevices
                val btComm = commDevices.firstOrNull { dev ->
                    val name = dev.productName?.toString()?.lowercase(Locale.US).orEmpty()
                    (dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                        (name.contains("ray-ban") || name.contains("meta") || name.contains("oakley"))
                } ?: commDevices.firstOrNull { dev ->
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (btComm != null) {
                    runCatching { audioManager.setCommunicationDevice(btComm) }
                }
            } else {
                @Suppress("DEPRECATION")
                if (audioManager.isBluetoothScoAvailableOffCall) {
                    @Suppress("DEPRECATION")
                    audioManager.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = true
                }
            }
        }

        val name = preferredOutput?.productName?.toString()?.takeIf { it.isNotBlank() }
        val connected = preferredOutput != null
        _state.update { it.copy(bluetoothDeviceName = name, isBluetoothConnected = connected) }
        onAudioRouteChanged(name, connected)
    }

    fun releaseScoRouting() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audioManager.stopBluetoothSco()
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    fun release() {
        currentMode = ListenMode.IDLE
        disableMasterTempleSession()
        cancelPendingRearm()
        destroyRecognizer()
        releaseScoRouting()
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
    }

    companion object {
        private const val TAG = "HubAudioEngine"
    }
}
