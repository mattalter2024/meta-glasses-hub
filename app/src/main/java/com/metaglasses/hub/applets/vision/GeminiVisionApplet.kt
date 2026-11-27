package com.metaglasses.hub.applets.vision

import android.content.Context
import com.metaglasses.hub.core.applet.AppletLaunchRequest
import com.metaglasses.hub.core.applet.AppletSlot
import com.metaglasses.hub.core.applet.GlassesApplet
import com.metaglasses.hub.core.applet.GlassesHostRuntime
import com.metaglasses.hub.core.applet.TempleGesture
import com.metaglasses.hub.core.data.HubSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class VisionSubMode(val id: String, val label: String) {
    QA("qa", "Camera QA"),
    LIVE("live", "Gemini Live")
}

data class VisionMessage(
    val isUser: Boolean,
    val text: String,
    val isError: Boolean = false
)

data class VisionAppletState(
    val subMode: VisionSubMode = VisionSubMode.QA,
    val isQueryLoading: Boolean = false,
    val liveConnectionState: LiveConnectionState = LiveConnectionState.DISCONNECTED,
    val isLiveMuted: Boolean = false,
    val messages: List<VisionMessage> = emptyList()
)

/**
 * Integrated Gemini Vision applet for Meta Glasses Hub:
 *  - Mode "qa": Turn-by-turn POV glasses camera QA via Gemini 4 Interactions API (`POST /v1/interactions`)
 *  - Mode "live": Real-time full-duplex Gemini 3.8 Live call (1 FPS glasses video + 16k/24k PCM audio)
 *  - Voice Escape in Live Mode: inspects `InputTranscript` for global Hub commands
 *    (e.g. "hey glasses switch to groceries" or "end live session") so you can switch out hands-free!
 */
class GeminiVisionApplet(
    context: Context,
    private val settingsProvider: () -> HubSettings
) : GlassesApplet {

    override val id = "vision"
    override val displayName = "Gemini Vision"
    override val shortDescription = "POV Camera QA (Gemini 4) & Real-Time Gemini Live call"
    override val slot = AppletSlot.EXCLUSIVE
    override val voiceAliases = listOf(
        "gemini vision",
        "gemini live",
        "vision live",
        "vision",
        "gemini",
        "camera",
        "live"
    )
    override val modes = listOf("qa", "live")
    override val requiresCamera = true

    override val takesExclusiveDirectAudio: Boolean
        get() = _visionState.value.subMode == VisionSubMode.LIVE && _isActive.value

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val qaClient = GeminiQaClient()
    private val liveClient = GeminiLiveClient()
    private val liveAudio = LiveAudioEngine(context)

    private val _isActive = MutableStateFlow(false)
    override val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _activeModeLabel = MutableStateFlow<String?>(null)
    override val activeModeLabel: StateFlow<String?> = _activeModeLabel.asStateFlow()

    private val _statusLine = MutableStateFlow("Idle — say \"Open Vision\" or \"Start Gemini Live\"")
    override val statusLine: StateFlow<String> = _statusLine.asStateFlow()

    private val _visionState = MutableStateFlow(VisionAppletState())
    val visionState: StateFlow<VisionAppletState> = _visionState.asStateFlow()

    private var lastInteractionId: String? = null
    private var liveVideoPumpJob: Job? = null
    private var activeHost: GlassesHostRuntime? = null
    private val recentLiveUserTranscript = StringBuilder()

    override suspend fun onStart(request: AppletLaunchRequest, host: GlassesHostRuntime) {
        activeHost = host
        val settings = settingsProvider()
        if (settings.geminiApiKey.isBlank()) {
            _statusLine.value = "Missing Gemini API key (add in Hub Settings)"
            host.logEvent(displayName, "Gemini API key missing — open Settings to configure.")
            host.speak("Add your Gemini API key in Glasses Hub settings first.", resumeListeningAfter = false)
            host.requestSelfStop(id)
            return
        }

        val targetMode = if (request.mode.equals("live", ignoreCase = true)) {
            VisionSubMode.LIVE
        } else {
            VisionSubMode.QA
        }

        _isActive.value = true
        _activeModeLabel.value = targetMode.label
        _visionState.update { it.copy(subMode = targetMode) }

        val camReady = host.ensureCameraReady()
        if (!camReady) {
            host.logEvent(displayName, "Glasses camera not streaming yet — will use available frame or mock.")
        }

        if (targetMode == VisionSubMode.LIVE) {
            startLiveSession(host, request.initialQuery)
        } else {
            _statusLine.value = "Camera QA listening (${settings.qaModel})"
            host.logEvent(displayName, "Started Camera QA mode.")
            val initial = request.initialQuery?.trim().orEmpty()
            if (initial.isNotEmpty()) {
                runQaTurn(initial, host)
            } else {
                host.speak("Vision ready. What are you looking at?", resumeListeningAfter = true)
            }
        }
    }

    override suspend fun onVoiceCommand(utterance: String, host: GlassesHostRuntime): Boolean {
        if (!_isActive.value) return false
        val lower = utterance.lowercase().trim()
        if (lower in setOf("start live", "switch to live", "live mode", "go live")) {
            stopLiveInternal()
            _visionState.update { it.copy(subMode = VisionSubMode.LIVE) }
            _activeModeLabel.value = VisionSubMode.LIVE.label
            startLiveSession(host, null)
            return true
        }
        if (lower in setOf("clear", "new conversation", "reset")) {
            lastInteractionId = null
            _visionState.update { it.copy(messages = emptyList()) }
            host.speak("Conversation cleared.", resumeListeningAfter = true)
            return true
        }
        if (_visionState.value.subMode == VisionSubMode.QA) {
            runQaTurn(utterance, host)
            return true
        }
        return false
    }

    override suspend fun onTempleGesture(gesture: TempleGesture, host: GlassesHostRuntime): Boolean {
        if (!_isActive.value) return false
        if (_visionState.value.subMode == VisionSubMode.LIVE && gesture == TempleGesture.SINGLE_TAP) {
            val muted = !_visionState.value.isLiveMuted
            liveAudio.setMuted(muted)
            if (muted) liveClient.sendAudioStreamEnd()
            _visionState.update { it.copy(isLiveMuted = muted) }
            host.logEvent(displayName, if (muted) "Gemini Live mic muted" else "Gemini Live mic unmuted")
            return true
        }
        return false
    }

    private fun runQaTurn(prompt: String, host: GlassesHostRuntime) {
        if (_visionState.value.isQueryLoading) return
        val settings = settingsProvider()

        scope.launch {
            _visionState.update {
                it.copy(
                    isQueryLoading = true,
                    messages = (it.messages + VisionMessage(isUser = true, text = prompt)).takeLast(20)
                )
            }
            _statusLine.value = "Analyzing glasses POV frame..."
            host.logEvent(displayName, "You: $prompt")

            val frameResult = host.captureGlassesPhoto()
            val jpegBytes = frameResult.getOrNull()?.jpegBytes

            val result = qaClient.ask(
                apiKey = settings.geminiApiKey,
                model = settings.qaModel,
                prompt = prompt,
                jpegFrame = jpegBytes,
                previousInteractionId = lastInteractionId,
                systemInstruction = settings.visionSystemPrompt
            )

            result.fold(
                onSuccess = { interaction ->
                    lastInteractionId = interaction.interactionId
                    _visionState.update {
                        it.copy(
                            isQueryLoading = false,
                            messages = (it.messages + VisionMessage(isUser = false, text = interaction.text)).takeLast(20)
                        )
                    }
                    _statusLine.value = "Camera QA listening"
                    host.logEvent(displayName, "Gemini: ${interaction.text}")
                    if (_isActive.value) {
                        host.speak(interaction.text, resumeListeningAfter = true)
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: "Unable to reach Gemini."
                    _visionState.update {
                        it.copy(
                            isQueryLoading = false,
                            messages = (it.messages + VisionMessage(isUser = false, text = msg, isError = true)).takeLast(20)
                        )
                    }
                    _statusLine.value = "QA error: $msg"
                    host.logEvent(displayName, "Error: $msg")
                    if (_isActive.value) {
                        host.speak("Sorry, $msg", resumeListeningAfter = true)
                    }
                }
            )
        }
    }

    private fun startLiveSession(host: GlassesHostRuntime, initialNudge: String?) {
        val settings = settingsProvider()
        recentLiveUserTranscript.clear()
        _statusLine.value = "Connecting Gemini Live (${settings.liveModel})..."
        host.logEvent(displayName, "Starting Gemini Live call...")
        host.pauseHubSpeechRecognizer()

        liveClient.connect(
            apiKey = settings.geminiApiKey,
            model = settings.liveModel,
            voiceName = settings.liveVoice,
            systemInstruction = settings.visionSystemPrompt,
            listener = object : GeminiLiveClient.Listener {
                override fun onConnectionStateChanged(state: LiveConnectionState) {
                    _visionState.update { it.copy(liveConnectionState = state) }
                    when (state) {
                        LiveConnectionState.CONNECTED -> {
                            _statusLine.value = "Gemini Live active (1 FPS POV + Voice)"
                            host.playConfirmEarcon()
                            startLiveStreams(host)
                            if (!initialNudge.isNullOrBlank()) {
                                liveClient.sendTextNudge(initialNudge)
                            }
                        }
                        LiveConnectionState.DISCONNECTED -> {
                            stopLiveStreamsOnly()
                        }
                        LiveConnectionState.CONNECTING -> {
                            _statusLine.value = "Connecting Gemini Live..."
                        }
                    }
                }

                override fun onServerEvent(event: LiveServerEvent) {
                    handleLiveEvent(event, host)
                }

                override fun onClosed(reason: String) {
                    stopLiveStreamsOnly()
                    if (_isActive.value && _visionState.value.subMode == VisionSubMode.LIVE) {
                        host.logEvent(displayName, "Gemini Live closed: $reason")
                        host.requestSelfStop(id)
                    }
                }

                override fun onError(message: String) {
                    stopLiveStreamsOnly()
                    _statusLine.value = "Live error: $message"
                    host.logEvent(displayName, "Gemini Live error: $message")
                    host.releaseDirectAudioOwnership()
                    host.speak("Gemini Live disconnected: $message", resumeListeningAfter = false)
                    host.requestSelfStop(id)
                }
            }
        )
    }

    private fun startLiveStreams(host: GlassesHostRuntime) {
        val settings = settingsProvider()
        val audioRes = liveAudio.start(preferGlassesBluetooth = settings.preferGlassesAudio) { pcm16k ->
            liveClient.sendAudioPcm16k(pcm16k)
        }
        audioRes.onFailure { err ->
            host.logEvent(displayName, "Live audio error: ${err.message}")
        }

        liveVideoPumpJob?.cancel()
        liveVideoPumpJob = scope.launch {
            while (isActive && liveClient.isReady && _isActive.value) {
                val frame = host.getLatestGlassesJpeg()
                if (frame != null) {
                    liveClient.sendVideoFrameJpeg(frame)
                }
                delay(1000L)
            }
        }
    }

    private fun handleLiveEvent(event: LiveServerEvent, host: GlassesHostRuntime) {
        when (event) {
            LiveServerEvent.SetupComplete -> Unit
            is LiveServerEvent.AudioChunk -> liveAudio.enqueuePlaybackPcm24k(event.pcm24kBytes)
            LiveServerEvent.Interrupted -> liveAudio.flushPlayback()
            is LiveServerEvent.InputTranscript -> {
                recentLiveUserTranscript.append(" ").append(event.text)
                val rolling = recentLiveUserTranscript.toString().trim()
                if (rolling.length > 140) {
                    recentLiveUserTranscript.delete(0, rolling.length - 100)
                }
                // Hands-free escape from Gemini Live: detect "hey glasses ..." or "end live" / "switch to ..."
                if (host.dispatchGlobalVoiceUtterance(rolling)) {
                    recentLiveUserTranscript.clear()
                }
            }
            is LiveServerEvent.OutputTranscript -> {
                appendModelLine(event.text)
            }
            is LiveServerEvent.ModelText -> {
                appendModelLine(event.text)
            }
            LiveServerEvent.TurnComplete -> {
                recentLiveUserTranscript.clear()
            }
            is LiveServerEvent.Error -> {
                host.logEvent(displayName, "Live server error: ${event.message}")
            }
        }
    }

    private fun appendModelLine(delta: String) {
        if (delta.isBlank()) return
        _visionState.update { cur ->
            val list = cur.messages.toMutableList()
            val last = list.lastOrNull()
            if (last != null && !last.isUser && !last.isError && last.text.length < 320) {
                list[list.lastIndex] = last.copy(text = (last.text + " " + delta).trim())
            } else {
                list.add(VisionMessage(isUser = false, text = delta.trim()))
            }
            cur.copy(messages = list.takeLast(20))
        }
    }

    private fun stopLiveStreamsOnly() {
        liveVideoPumpJob?.cancel()
        liveVideoPumpJob = null
        liveAudio.stop()
    }

    private fun stopLiveInternal() {
        stopLiveStreamsOnly()
        liveClient.disconnect()
        _visionState.update {
            it.copy(
                liveConnectionState = LiveConnectionState.DISCONNECTED,
                isLiveMuted = false
            )
        }
    }

    override suspend fun onStop(host: GlassesHostRuntime) {
        val wasLive = _visionState.value.subMode == VisionSubMode.LIVE
        _isActive.value = false
        _activeModeLabel.value = null
        stopLiveInternal()
        if (wasLive) {
            host.releaseDirectAudioOwnership()
        }
        _statusLine.value = "Idle — say \"Open Vision\" or \"Start Gemini Live\""
        activeHost = null
    }

    override fun buildStatusSummary(): String {
        if (!_isActive.value) return "Gemini Vision is idle."
        return "Gemini Vision is active in ${_visionState.value.subMode.label} mode."
    }
}
