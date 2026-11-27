package com.metaglasses.hub.applets.maps

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.metaglasses.hub.core.applet.AppletLaunchRequest
import com.metaglasses.hub.core.applet.AppletSlot
import com.metaglasses.hub.core.applet.GlassesApplet
import com.metaglasses.hub.core.applet.GlassesHostRuntime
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
import kotlinx.coroutines.launch

data class MapsAppletState(
    val isNotificationListenerConnected: Boolean = false,
    val isMuted: Boolean = false,
    val isSimulating: Boolean = false,
    val currentCue: NavigationCue? = null
)

/**
 * Ambient Google Maps turn-by-turn forwarding applet for Meta Glasses Hub:
 *  - Runs in the AMBIENT slot so directions duck cleanly over music OR while Vision / Groceries is active!
 *  - Supports voice-triggered navigation ("Navigate to Trader Joe's") via Google Maps deep-link intent
 *  - Deduplicates per-second distance ticks and honors wear-state gating
 */
class MapsBridgeApplet(
    private val context: Context,
    private val settingsProvider: () -> HubSettings
) : GlassesApplet {

    override val id = "maps"
    override val displayName = "Maps Bridge"
    override val shortDescription = "Ambient Google Maps turn-by-turn cues & voice navigation"
    override val slot = AppletSlot.AMBIENT
    override val voiceAliases = listOf(
        "maps bridge",
        "google maps",
        "maps",
        "navigation",
        "directions",
        "navigate"
    )
    override val modes = listOf("bridge", "navigate")
    override val requiresCamera = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val deduplicator = DirectionDeduplicator()
    private var activeHost: GlassesHostRuntime? = null
    private var simulationJob: Job? = null

    private val _isActive = MutableStateFlow(false)
    override val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _activeModeLabel = MutableStateFlow<String?>(null)
    override val activeModeLabel: StateFlow<String?> = _activeModeLabel.asStateFlow()

    private val _statusLine = MutableStateFlow("Idle — say \"Start Maps\" or \"Navigate to ...\"")
    override val statusLine: StateFlow<String> = _statusLine.asStateFlow()

    private val _mapsState = MutableStateFlow(MapsAppletState())
    val mapsState: StateFlow<MapsAppletState> = _mapsState.asStateFlow()

    fun setNotificationListenerConnected(connected: Boolean) {
        _mapsState.update { it.copy(isNotificationListenerConnected = connected) }
    }

    override suspend fun onStart(request: AppletLaunchRequest, host: GlassesHostRuntime) {
        activeHost = host
        _isActive.value = true
        _activeModeLabel.value = "Ambient Forwarding"
        _mapsState.update { it.copy(isMuted = false) }
        _statusLine.value = "Listening for Google Maps directions..."

        val destination = request.initialQuery?.trim().orEmpty()
        if (destination.isNotEmpty()) {
            val launched = launchGoogleMapsNavigation(destination)
            if (launched) {
                _statusLine.value = "Navigating to $destination"
                host.logEvent(displayName, "Started Google Maps navigation to \"$destination\".")
                host.speakAmbient("Starting directions to $destination.", playChime = true)
            } else {
                host.logEvent(displayName, "Could not launch Google Maps for \"$destination\".")
                host.speakAmbient("Maps Bridge is active, but Google Maps isn't installed.", playChime = false)
            }
        } else {
            val cue = _mapsState.value.currentCue
            if (cue != null) {
                _statusLine.value = cue.spokenText
                host.speakAmbient("Maps Bridge active. ${cue.spokenText}", playChime = true)
            } else {
                host.logEvent(displayName, "Ambient Maps Bridge enabled.")
                host.speakAmbient("Maps Bridge ready. Waiting for Google Maps directions.", playChime = true)
            }
        }
    }

    override suspend fun onVoiceCommand(utterance: String, host: GlassesHostRuntime): Boolean {
        if (!_isActive.value) return false
        val lower = utterance.lowercase()
        when {
            lower.contains("repeat") || lower.contains("next turn") -> {
                repeatCurrentDirection(host)
                return true
            }
            lower.contains("eta") || lower.contains("how long") -> {
                speakEtaSummary(host)
                return true
            }
            lower.contains("unmute maps") -> {
                _mapsState.update { it.copy(isMuted = false) }
                host.speakAmbient("Maps unmuted.")
                return true
            }
            lower.contains("mute maps") -> {
                _mapsState.update { it.copy(isMuted = true) }
                return true
            }
        }
        return false
    }

    fun onDirectionCueReceived(cue: NavigationCue) {
        _mapsState.update { it.copy(currentCue = cue) }
        val host = activeHost ?: return
        if (!_isActive.value) return
        if (_mapsState.value.isMuted) return

        val settings = settingsProvider()
        if (settings.mapsOnlySpeakWhenWearing && !host.isWearingGlassesOrUnknown()) return

        val decision = deduplicator.evaluate(cue, settings.mapsAnnounceApproachThresholds)
        if (decision.shouldSpeak) {
            _statusLine.value = cue.spokenText
            host.logEvent(displayName, cue.spokenText)
            host.speakAmbient(cue.spokenText, playChime = settings.mapsPlayPreCueChime)
        }
    }

    fun onNavigationEnded() {
        deduplicator.reset()
        _mapsState.update { it.copy(currentCue = null) }
        if (_isActive.value) {
            _statusLine.value = "Listening for Google Maps directions..."
        }
    }

    fun repeatCurrentDirection(host: GlassesHostRuntime? = activeHost) {
        val h = host ?: return
        val cue = _mapsState.value.currentCue
        if (cue == null) {
            h.speakAmbient("No active Google Maps directions.")
        } else {
            h.speakAmbient(cue.spokenText, playChime = settingsProvider().mapsPlayPreCueChime)
        }
    }

    fun speakEtaSummary(host: GlassesHostRuntime? = activeHost) {
        val h = host ?: return
        val cue = _mapsState.value.currentCue
        val msg = when {
            cue == null -> "No active route right now."
            !cue.etaText.isNullOrBlank() -> "ETA ${cue.etaText}. Next: ${cue.spokenText}"
            else -> "Next direction: ${cue.spokenText}"
        }
        h.speakAmbient(msg)
    }

    fun toggleMute() {
        val nextMuted = !_mapsState.value.isMuted
        _mapsState.update { it.copy(isMuted = nextMuted) }
        if (!nextMuted) activeHost?.speakAmbient("Maps audio unmuted.")
    }

    fun toggleRouteSimulation(host: GlassesHostRuntime) {
        if (_mapsState.value.isSimulating) {
            stopRouteSimulation()
            return
        }
        activeHost = host
        if (!_isActive.value) {
            _isActive.value = true
            _activeModeLabel.value = "Simulated Route"
        }
        deduplicator.reset()
        _mapsState.update { it.copy(isSimulating = true) }

        val samples = listOf(
            MapsDirectionParser.RawNotificationPayload(
                packageName = MapsDirectionParser.GOOGLE_MAPS_PACKAGE,
                title = "850 ft · Turn right onto Market St",
                text = "toward 4th St",
                subText = "7 min · 0.6 mi"
            ),
            MapsDirectionParser.RawNotificationPayload(
                packageName = MapsDirectionParser.GOOGLE_MAPS_PACKAGE,
                title = "120 ft · Turn right onto Market St",
                text = "toward 4th St",
                subText = "5 min · 0.4 mi"
            ),
            MapsDirectionParser.RawNotificationPayload(
                packageName = MapsDirectionParser.GOOGLE_MAPS_PACKAGE,
                title = "400 ft · Turn left onto Mission St",
                text = "toward Embarcadero",
                subText = "3 min · 0.2 mi"
            ),
            MapsDirectionParser.RawNotificationPayload(
                packageName = MapsDirectionParser.GOOGLE_MAPS_PACKAGE,
                title = "You have arrived at your destination",
                text = "Trader Joe's",
                subText = "0 min"
            )
        )
        simulationJob = scope.launch {
            for (payload in samples) {
                MapsDirectionParser.parse(payload)?.copy(isSimulated = true)?.let { onDirectionCueReceived(it) }
                delay(3200L)
            }
            _mapsState.update { it.copy(isSimulating = false) }
        }
    }

    private fun stopRouteSimulation() {
        simulationJob?.cancel()
        simulationJob = null
        _mapsState.update { it.copy(isSimulating = false) }
    }

    private fun launchGoogleMapsNavigation(destination: String): Boolean {
        val encoded = Uri.encode(destination)
        val uri = Uri.parse("google.navigation:q=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(MapsDirectionParser.GOOGLE_MAPS_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    override suspend fun onStop(host: GlassesHostRuntime) {
        stopRouteSimulation()
        deduplicator.reset()
        _isActive.value = false
        _activeModeLabel.value = null
        _statusLine.value = "Idle — say \"Start Maps\" or \"Navigate to ...\""
        activeHost = null
    }

    override fun buildStatusSummary(): String {
        if (!_isActive.value) return "Maps Bridge is idle."
        val cue = _mapsState.value.currentCue
        return if (cue != null) "Maps Bridge active: ${cue.spokenText}." else "Maps Bridge is active and waiting for directions."
    }
}
