package com.metaglasses.hub.core.applet

import android.graphics.Bitmap
import kotlinx.coroutines.flow.StateFlow

/**
 * Defines how an applet shares hardware resources on non-display Meta smart glasses:
 * - [EXCLUSIVE]: Owns the glasses POV camera and/or active voice loop (e.g. Gemini Vision, Keep Groceries).
 *   Launching a new exclusive applet cleanly stops any currently running exclusive applet first.
 * - [AMBIENT]: Runs quietly alongside exclusive applets and ducks audio briefly for alerts
 *   (e.g. Meta Maps Bridge speaking turn-by-turn directions while you shop or ask Vision).
 */
enum class AppletSlot {
    EXCLUSIVE,
    AMBIENT
}

enum class TempleGesture {
    SINGLE_TAP,
    DOUBLE_TAP,
    TRIPLE_TAP
}

data class AppletLaunchRequest(
    val mode: String? = null,
    val initialQuery: String? = null,
    val triggeredByVoice: Boolean = true
)

data class AppletSummary(
    val id: String,
    val displayName: String,
    val shortDescription: String,
    val slot: AppletSlot,
    val voiceAliases: List<String>,
    val modes: List<String>,
    val isActive: Boolean,
    val activeModeLabel: String? = null,
    val statusLine: String = "Idle"
)

data class CapturedGlassesFrame(
    val jpegBytes: ByteArray,
    val mimeType: String = "image/jpeg",
    val bitmap: Bitmap? = null,
    val isSimulated: Boolean = false
)

/**
 * Shared runtime surface injected into every [GlassesApplet] by the Hub coordinator.
 * All applets share ONE Meta DAT registration, ONE camera stream, ONE TTS engine,
 * and ONE Bluetooth SCO audio arbitration layer.
 */
interface GlassesHostRuntime {
    /** Speak concisely into the glasses' open-ear speakers (assistant/applet voice). */
    fun speak(text: String, resumeListeningAfter: Boolean = false, onDone: (() -> Unit)? = null)

    /** Speak short navigation/ambient guidance that ducks other audio without stealing the mic. */
    fun speakAmbient(text: String, playChime: Boolean = false)

    /** Play a subtle confirmation chime into the glasses. */
    fun playConfirmEarcon()

    /** Start or continue listening for a single voice turn directed to the active exclusive applet. */
    fun armAppletListening(continuous: Boolean = true)

    /** Pause SpeechRecognizer listening (e.g. while Gemini Live takes direct 16kHz PCM SCO audio). */
    fun pauseHubSpeechRecognizer()

    /** Resume Hub wake-word / standby listening once direct PCM streaming ends. */
    fun releaseDirectAudioOwnership()

    /** Ensure the shared Meta DAT glasses POV camera stream is active. */
    suspend fun ensureCameraReady(): Boolean

    /** Capture a sharp POV photo (or latest streaming frame / mock frame) from the shared glasses camera. */
    suspend fun captureGlassesPhoto(): Result<CapturedGlassesFrame>

    /** Returns the latest JPEG frame for 1 FPS video streaming (Gemini Live). */
    fun getLatestGlassesJpeg(): ByteArray?

    /** Returns true if Meta DAT reports glasses are worn (or if wear-gating is disabled). */
    fun isWearingGlassesOrUnknown(): Boolean

    /** Called by an applet (e.g. Gemini Live transcript) when it hears a global Hub switch/exit command. */
    fun dispatchGlobalVoiceUtterance(utterance: String): Boolean

    /** Append a human-readable line to the Hub's live voice/activity feed. */
    fun logEvent(source: String, message: String)

    /** Request the Hub to stop this applet and return to standby. */
    fun requestSelfStop(appletId: String, announce: String? = null)
}

/**
 * Standard plug-in interface for every non-display Meta glasses applet in Meta Glasses Hub.
 *
 * Adding a future glasses app takes just two steps:
 *  1. Implement [GlassesApplet] in `applets/<yourapp>/`
 *  2. Register it in [AppletRegistry]
 *
 * The Voice Launcher, wake-word router, temple gesture dispatcher, wear-state auto-sleep,
 * Foreground Service notification, and Compose launcher UI automatically support it.
 */
interface GlassesApplet {
    val id: String
    val displayName: String
    val shortDescription: String
    val slot: AppletSlot
    val voiceAliases: List<String>
    val modes: List<String>
    val requiresCamera: Boolean
    val takesExclusiveDirectAudio: Boolean
        get() = false

    val isActive: StateFlow<Boolean>
    val activeModeLabel: StateFlow<String?>
    val statusLine: StateFlow<String>

    suspend fun onStart(request: AppletLaunchRequest, host: GlassesHostRuntime)

    /**
     * Handle a spoken utterance while this applet is active.
     * Return true if consumed; false if unhandled.
     */
    suspend fun onVoiceCommand(utterance: String, host: GlassesHostRuntime): Boolean

    /**
     * Optional temple tap override while this applet is active.
     * Return true if handled, false to let the Hub's default launcher gesture run.
     */
    suspend fun onTempleGesture(gesture: TempleGesture, host: GlassesHostRuntime): Boolean = false

    suspend fun onStop(host: GlassesHostRuntime)

    fun buildStatusSummary(): String = "$displayName is ${if (isActive.value) "running" else "idle"}."

    fun snapshot(): AppletSummary = AppletSummary(
        id = id,
        displayName = displayName,
        shortDescription = shortDescription,
        slot = slot,
        voiceAliases = voiceAliases,
        modes = modes,
        isActive = isActive.value,
        activeModeLabel = activeModeLabel.value,
        statusLine = statusLine.value
    )
}
