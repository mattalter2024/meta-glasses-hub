package com.metaglasses.hub.core

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import com.metaglasses.hub.applets.groceries.KeepGroceriesApplet
import com.metaglasses.hub.applets.maps.HubMapsNotificationListenerService
import com.metaglasses.hub.applets.maps.MapsBridgeApplet
import com.metaglasses.hub.applets.vision.GeminiVisionApplet
import com.metaglasses.hub.core.applet.AppletLaunchRequest
import com.metaglasses.hub.core.applet.AppletRegistry
import com.metaglasses.hub.core.applet.AppletSlot
import com.metaglasses.hub.core.applet.AppletSummary
import com.metaglasses.hub.core.applet.CapturedGlassesFrame
import com.metaglasses.hub.core.applet.GlassesApplet
import com.metaglasses.hub.core.applet.GlassesHostRuntime
import com.metaglasses.hub.core.applet.TempleGesture
import com.metaglasses.hub.core.audio.HubAudioEngine
import com.metaglasses.hub.core.audio.HubAudioState
import com.metaglasses.hub.core.audio.ListenMode
import com.metaglasses.hub.core.data.HubSettings
import com.metaglasses.hub.core.data.HubSettingsRepository
import com.metaglasses.hub.core.data.WakeTriggerMode
import com.metaglasses.hub.core.service.GlassesHubService
import com.metaglasses.hub.core.updater.AppUpdateManager
import com.metaglasses.hub.core.updater.AppUpdateStatus
import com.metaglasses.hub.core.updater.HubUpdatesState
import com.metaglasses.hub.core.voice.HubCommand
import com.metaglasses.hub.core.voice.HubVoiceRouter
import com.metaglasses.hub.core.wearables.HubGlassesStatus
import com.metaglasses.hub.core.wearables.HubWearablesManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class HubLogEntry(
    val id: Long,
    val timeLabel: String,
    val source: String,
    val message: String
)

data class HubDashboardState(
    val settings: HubSettings = HubSettings(),
    val glasses: HubGlassesStatus = HubGlassesStatus(),
    val audio: HubAudioState = HubAudioState(),
    val isHubServiceRunning: Boolean = false,
    val activeExclusiveAppletId: String? = null,
    val activeAmbientAppletIds: Set<String> = emptySet(),
    val applets: List<AppletSummary> = emptyList(),
    val activityLog: List<HubLogEntry> = emptyList()
)

/**
 * Central "Glasses OS" coordinator for Meta Glasses Hub:
 *  - Owns the single Meta DAT 1.1.0 wearables session, shared POV camera, and unified BT audio engine
 *  - Hosts all plug-in [GlassesApplet]s via [AppletRegistry]
 *  - Orchestrates voice launching, clean exclusive-slot handoffs, ambient-slot layering,
 *    temple gestures, "Hey Meta" invocations, and wear-state auto-sleep.
 */
class HubCoordinator(private val context: Context) : GlassesHostRuntime {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lifecycleMutex = Mutex()
    private val logIdGen = AtomicLong(1L)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val settingsRepo = HubSettingsRepository(appContext)
    private val _settings = MutableStateFlow(settingsRepo.load())
    val settings: StateFlow<HubSettings> = _settings.asStateFlow()

    val visionApplet = GeminiVisionApplet(appContext) { _settings.value }
    val groceriesApplet = KeepGroceriesApplet { _settings.value }
    val mapsApplet = MapsBridgeApplet(appContext) { _settings.value }

    // Register any future non-display Meta glasses applets right here:
    val registry = AppletRegistry(
        listOf(
            visionApplet,
            groceriesApplet,
            mapsApplet
        )
    )

    val updateManager = AppUpdateManager(appContext) { _settings.value }
    val updatesState: StateFlow<HubUpdatesState> = updateManager.state

    val wearablesManager = HubWearablesManager(
        context = appContext,
        onHeyMetaLaunchRequested = { handleHeyMetaVoiceInvocation() },
        onWearStateChanged = { isDoffed -> handleWearStateChanged(isDoffed) }
    )

    val audioEngine = HubAudioEngine(
        context = appContext,
        onAudioRouteChanged = { name, connected ->
            wearablesManager.updateBluetoothAudioInfo(name, connected)
        },
        onTempleGesture = { gesture ->
            scope.launch { handleTempleGesture(gesture) }
        },
        onSpeechResult = { mode, text ->
            scope.launch { handleSpeechResult(mode, text) }
        }
    )

    private val _isHubServiceRunning = MutableStateFlow(false)
    val isHubServiceRunning: StateFlow<Boolean> = _isHubServiceRunning.asStateFlow()

    private val _activeExclusiveAppletId = MutableStateFlow<String?>(null)
    val activeExclusiveAppletId: StateFlow<String?> = _activeExclusiveAppletId.asStateFlow()

    private val _activeAmbientAppletIds = MutableStateFlow<Set<String>>(emptySet())
    val activeAmbientAppletIds: StateFlow<Set<String>> = _activeAmbientAppletIds.asStateFlow()

    private val _activityLog = MutableStateFlow<List<HubLogEntry>>(emptyList())
    val activityLog: StateFlow<List<HubLogEntry>> = _activityLog.asStateFlow()

    private val _appletSummaries = MutableStateFlow(registry.summaries())

    private val _dashboardState = MutableStateFlow(HubDashboardState(settings = _settings.value))
    val dashboardState: StateFlow<HubDashboardState> = _dashboardState.asStateFlow()

    val previewBitmap: StateFlow<Bitmap?> = wearablesManager.previewBitmap

    fun initialize() {
        audioEngine.initialize()
        audioEngine.setSpeechRate(_settings.value.speechRate)
        wearablesManager.initializeSdk()
        mapsApplet.setNotificationListenerConnected(
            HubMapsNotificationListenerService.isPermissionGranted(appContext)
        )

        // Observe every applet's live status so launcher UI cards stay reactive
        for (applet in registry.all()) {
            scope.launch {
                combine(applet.isActive, applet.activeModeLabel, applet.statusLine) { _, _, _ ->
                    registry.summaries()
                }.collect { summaries ->
                    _appletSummaries.value = summaries
                }
            }
        }

        scope.launch {
            combine(
                _settings,
                wearablesManager.status,
                audioEngine.state,
                _isHubServiceRunning,
                _activeExclusiveAppletId
            ) { s, g, a, running, excl ->
                _dashboardState.value.copy(
                    settings = s,
                    glasses = g,
                    audio = a,
                    isHubServiceRunning = running,
                    activeExclusiveAppletId = excl
                )
            }.collect { updated ->
                _dashboardState.value = updated.copy(
                    activeAmbientAppletIds = _activeAmbientAppletIds.value,
                    applets = _appletSummaries.value,
                    activityLog = _activityLog.value
                )
            }
        }

        scope.launch {
            combine(_activeAmbientAppletIds, _appletSummaries, _activityLog) { amb, apps, log ->
                Triple(amb, apps, log)
            }.collect { (amb, apps, log) ->
                _dashboardState.update {
                    it.copy(
                        activeAmbientAppletIds = amb,
                        applets = apps,
                        activityLog = log
                    )
                }
            }
        }

        logEvent("Hub", "Meta Glasses Hub initialized with ${registry.all().size} applets.")
        if (_settings.value.autoCheckUpdatesOnLaunch) {
            checkForUpdates(speakSummary = false)
        }
    }

    fun onServiceRunningChanged(running: Boolean) {
        _isHubServiceRunning.value = running
        if (running) {
            audioEngine.enableMasterTempleSession()
            restoreStandbyListeningIfAppropriate()
        } else {
            audioEngine.disableMasterTempleSession()
            audioEngine.enterListenMode(ListenMode.IDLE)
        }
    }

    fun startHubService() {
        GlassesHubService.start(appContext)
    }

    fun stopHubService() {
        scope.launch {
            stopAllApplets(announce = false)
            GlassesHubService.stop(appContext)
        }
    }

    fun refreshPermissions() {
        mapsApplet.setNotificationListenerConnected(
            HubMapsNotificationListenerService.isPermissionGranted(appContext)
        )
        audioEngine.refreshBluetoothRoute(activateSco = false)
        scope.launch {
            updateManager.reverifyInstalledStatuses()
            wearablesManager.refreshCameraPermission()
        }
    }

    fun checkForUpdates(speakSummary: Boolean = false) {
        scope.launch {
            logEvent("Updates", "Checking published GitHub repos for latest APKs...")
            val result = updateManager.checkAllUpdates()
            result.summaryMessage?.let { logEvent("Updates", it) }

            if (speakSummary) {
                val updates = result.entries.filter { it.status == AppUpdateStatus.UPDATE_AVAILABLE }
                val notInstalled = result.entries.filter { it.status == AppUpdateStatus.NOT_INSTALLED }
                val spoken = when {
                    updates.isNotEmpty() -> {
                        val names = updates.joinToString(", ") { it.spec.displayName }
                        "Found ${updates.size} app ${if (updates.size == 1) "update" else "updates"}: $names. Say pull updates to download to your phone."
                    }
                    notInstalled.isNotEmpty() -> {
                        val names = notInstalled.joinToString(", ") { it.spec.displayName }
                        "All installed apps are up to date. Published apps ready to pull: $names."
                    }
                    else -> "All published glasses apps are up to date."
                }
                speak(spoken, resumeListeningAfter = false)
            }
        }
    }

    fun pullAndInstallLatestApk(repoKey: String, speakProgress: Boolean = false) {
        scope.launch {
            val entry = updateManager.state.value.entries.firstOrNull { it.spec.repoKey == repoKey }
            val name = entry?.spec?.displayName ?: repoKey
            logEvent("Updates", "Pulling latest APK for $name...")
            if (speakProgress) {
                speak("Downloading the latest $name update to your phone.", resumeListeningAfter = false)
            }

            val res = updateManager.downloadLatestApk(repoKey)
            res.fold(
                onSuccess = { apkFile ->
                    logEvent("Updates", "Downloaded ${apkFile.name} (${apkFile.length() / (1024 * 1024)} MB).")
                    val launched = updateManager.launchApkInstaller(apkFile)
                    if (!launched) {
                        logEvent("Updates", "Enable 'Install unknown apps' for Glasses Hub to finish installing ${apkFile.name}.")
                        if (speakProgress) {
                            speak("Download complete. Allow unknown app installs on your phone to install $name.", resumeListeningAfter = false)
                        }
                    } else if (speakProgress) {
                        speak("$name update downloaded and installer opened on your phone.", resumeListeningAfter = false)
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: "Download failed"
                    logEvent("Updates", "Failed to pull $name: $msg")
                    if (speakProgress) {
                        speak("Couldn't download $name: $msg", resumeListeningAfter = false)
                    }
                }
            )
        }
    }

    fun installDownloadedApk(repoKey: String) {
        val entry = updateManager.state.value.entries.firstOrNull { it.spec.repoKey == repoKey } ?: return
        val path = entry.localApkPath ?: return
        val file = File(path)
        if (!file.exists()) {
            pullAndInstallLatestApk(repoKey)
            return
        }
        val launched = updateManager.launchApkInstaller(file)
        if (!launched) {
            logEvent("Updates", "Grant 'Install unknown apps' permission, then tap Install again.")
        }
    }

    fun pullLatestUpdatesByVoice(targetHint: String?, speakProgress: Boolean = true) {
        scope.launch {
            var current = updateManager.state.value
            if (current.entries.none { it.remoteArtifact != null }) {
                current = updateManager.checkAllUpdates()
            }

            val targetEntry = if (!targetHint.isNullOrBlank()) {
                val q = targetHint.lowercase()
                current.entries.firstOrNull {
                    it.spec.displayName.lowercase().contains(q) ||
                        it.spec.repo.lowercase().contains(q) ||
                        it.spec.id.lowercase() == q
                }
            } else {
                current.entries.firstOrNull { it.status == AppUpdateStatus.UPDATE_AVAILABLE }
                    ?: current.entries.firstOrNull { it.status == AppUpdateStatus.NOT_INSTALLED }
                    ?: current.entries.firstOrNull { it.spec.isSelf && it.remoteArtifact != null }
            }

            if (targetEntry == null) {
                if (speakProgress) {
                    speak("No published updates are ready to pull right now.", resumeListeningAfter = false)
                }
                return@launch
            }
            pullAndInstallLatestApk(targetEntry.spec.repoKey, speakProgress = speakProgress)
        }
    }

    fun saveSettings(newSettings: HubSettings) {
        val repoConfigChanged = newSettings.githubOwner != _settings.value.githubOwner ||
            newSettings.githubToken != _settings.value.githubToken ||
            newSettings.extraUpdateRepos != _settings.value.extraUpdateRepos ||
            newSettings.autoDiscoverGitHubApps != _settings.value.autoDiscoverGitHubApps
        settingsRepo.save(newSettings)
        _settings.value = newSettings
        audioEngine.setSpeechRate(newSettings.speechRate)
        if (_activeExclusiveAppletId.value == null && _isHubServiceRunning.value) {
            restoreStandbyListeningIfAppropriate()
        }
        updateManager.refreshLocalCatalogOnly()
        if (repoConfigChanged) {
            checkForUpdates(speakSummary = false)
        }
        logEvent("Settings", "Updated Hub settings (Wake: ${newSettings.wakeMode.label}).")
    }

    fun startMetaRegistration(activity: Activity) = wearablesManager.startRegistration(activity)

    fun toggleMockGlasses(enable: Boolean) {
        wearablesManager.toggleMockRayBanMeta(enable)
        logEvent("Glasses", if (enable) "Mock Ray-Ban Meta enabled (88%, Donned)." else "Mock glasses disabled.")
    }

    fun toggleMockWearState() = wearablesManager.toggleMockWearState()

    /**
     * Summons the 1-turn Voice Launcher command prompt immediately (triggered by Hey Meta,
     * Temple Tap, Notification action, or the companion UI mic button).
     */
    fun summonVoiceLauncher() {
        if (!_isHubServiceRunning.value) {
            startHubService()
        }
        audioEngine.stopSpeaking()
        logEvent("Launcher", "Listening for voice launcher command...")
        audioEngine.enterListenMode(ListenMode.LAUNCHER_COMMAND_PROMPT, playPromptChime = true)
    }

    /**
     * Allows typing or tapping a simulated spoken command (e.g. "open groceries", "start gemini live",
     * "navigate to Trader Joe's") from the companion UI to verify voice routing instantly.
     */
    fun submitTextVoiceCommand(utterance: String) {
        val clean = utterance.trim()
        if (clean.isEmpty()) return
        scope.launch {
            logEvent("Voice (Sim)", "\"$clean\"")
            val inActiveApplet = _activeExclusiveAppletId.value != null
            handleRecognizedUtterance(clean, fromLauncherPrompt = !inActiveApplet)
        }
    }

    fun launchAppletFromUi(appletId: String, mode: String? = null, initialQuery: String? = null) {
        scope.launch {
            launchApplet(appletId, mode, initialQuery, triggeredByVoice = false)
        }
    }

    fun stopAppletFromUi(appletId: String) {
        scope.launch {
            stopApplet(appletId, announce = false)
        }
    }

    fun toggleMapsSimulation() {
        if (!_isHubServiceRunning.value) startHubService()
        mapsApplet.toggleRouteSimulation(this)
        if (mapsApplet.isActive.value) {
            _activeAmbientAppletIds.update { it + mapsApplet.id }
            updateNotification()
        }
    }

    private fun handleHeyMetaVoiceInvocation(): String {
        logEvent("Hey Meta", "Received Meta DAT LaunchApp voice invocation.")
        scope.launch { summonVoiceLauncher() }
        return "Glasses Hub listening."
    }

    private fun handleWearStateChanged(isDoffed: Boolean) {
        if (isDoffed && _settings.value.autoSleepOnDoff) {
            logEvent("Glasses", "Glasses doffed/folded — pausing active applets to save battery.")
            scope.launch {
                stopExclusiveApplet(announce = false)
                audioEngine.enterListenMode(ListenMode.IDLE)
            }
        } else if (!isDoffed) {
            logEvent("Glasses", "Glasses donned — Hub ready.")
            if (_isHubServiceRunning.value && _activeExclusiveAppletId.value == null) {
                restoreStandbyListeningIfAppropriate()
            }
        }
    }

    private suspend fun handleTempleGesture(gesture: TempleGesture) {
        val activeExcl = _activeExclusiveAppletId.value?.let { registry.findById(it) }
        if (activeExcl != null && activeExcl.onTempleGesture(gesture, this)) {
            return
        }

        when (gesture) {
            TempleGesture.SINGLE_TAP -> {
                if (activeExcl == null && mapsApplet.isActive.value && mapsApplet.mapsState.value.currentCue != null) {
                    mapsApplet.repeatCurrentDirection(this)
                } else {
                    summonVoiceLauncher()
                }
            }
            TempleGesture.DOUBLE_TAP -> {
                // Always summon Voice Launcher (quick hands-free app switch hotkey)
                summonVoiceLauncher()
            }
            TempleGesture.TRIPLE_TAP -> {
                if (activeExcl != null) {
                    stopExclusiveApplet(announce = true)
                } else {
                    speakHubStatus()
                }
            }
        }
    }

    private suspend fun handleSpeechResult(mode: ListenMode, text: String) {
        when (mode) {
            ListenMode.WAKE_WORD_STANDBY -> {
                val afterWake = HubVoiceRouter.extractAfterWakePhrase(text, _settings.value.wakePhrase)
                if (afterWake == null) {
                    // Ignore ambient speech without wake phrase; quietly re-arm standby
                    restoreStandbyListeningIfAppropriate()
                    return
                }
                logEvent("Wake", "Heard wake phrase: \"$text\"")
                if (afterWake.isEmpty()) {
                    summonVoiceLauncher()
                } else {
                    handleRecognizedUtterance(afterWake, fromLauncherPrompt = true)
                }
            }
            ListenMode.LAUNCHER_COMMAND_PROMPT -> {
                if (text.isBlank()) {
                    audioEngine.playSleepEarcon()
                    restoreAfterPrompt()
                    return
                }
                logEvent("Launcher", "Heard: \"$text\"")
                handleRecognizedUtterance(text, fromLauncherPrompt = true)
            }
            ListenMode.APPLET_CONTINUOUS -> {
                if (text.isBlank()) {
                    restoreAfterPrompt()
                    return
                }
                handleRecognizedUtterance(text, fromLauncherPrompt = false)
            }
            else -> Unit
        }
    }

    private suspend fun handleRecognizedUtterance(utterance: String, fromLauncherPrompt: Boolean) {
        val activeExcl = _activeExclusiveAppletId.value?.let { registry.findById(it) }
        val command = HubVoiceRouter.parseCommand(
            utterance = utterance,
            applets = registry.voiceSpecs(),
            primaryWakePhrase = _settings.value.wakePhrase,
            requireExplicitVerbForApplet = !fromLauncherPrompt && activeExcl != null
        )

        when (command) {
            HubCommand.WakeOnly -> summonVoiceLauncher()

            is HubCommand.LaunchApplet -> {
                launchApplet(
                    appletId = command.appletId,
                    mode = command.mode,
                    initialQuery = command.initialQuery,
                    triggeredByVoice = true
                )
            }

            is HubCommand.StopApplet -> {
                when {
                    command.stopAll -> stopAllApplets(announce = true)
                    command.appletId != null -> stopApplet(command.appletId, announce = true)
                    else -> stopExclusiveApplet(announce = true)
                }
            }

            HubCommand.ListApps -> {
                val names = registry.all().joinToString(", ") { it.displayName }
                speak("Installed glasses apps: $names. Say open followed by any app name.", resumeListeningAfter = false)
            }

            HubCommand.SpeakStatus -> speakHubStatus()

            HubCommand.CheckUpdates -> checkForUpdates(speakSummary = true)

            is HubCommand.PullUpdates -> pullLatestUpdatesByVoice(command.targetAppHint, speakProgress = true)

            is HubCommand.Unmatched -> {
                if (activeExcl != null) {
                    activeExcl.onVoiceCommand(command.cleanedUtterance, this)
                } else if (mapsApplet.isActive.value && mapsApplet.onVoiceCommand(command.cleanedUtterance, this)) {
                    restoreStandbyListeningIfAppropriate()
                } else if (fromLauncherPrompt) {
                    val names = registry.all().joinToString(", ") { it.displayName }
                    speak("I didn't match an app for ${command.cleanedUtterance}. Try $names.", resumeListeningAfter = false)
                } else {
                    restoreStandbyListeningIfAppropriate()
                }
            }
        }
    }

    suspend fun launchApplet(
        appletId: String,
        mode: String? = null,
        initialQuery: String? = null,
        triggeredByVoice: Boolean = true
    ) = lifecycleMutex.withLock {
        val target = registry.findById(appletId) ?: return
        if (!_isHubServiceRunning.value) {
            startHubService()
        }

        if (target.slot == AppletSlot.EXCLUSIVE) {
            val currentId = _activeExclusiveAppletId.value
            if (currentId != null && currentId != target.id) {
                val prev = registry.findById(currentId)
                logEvent("Hub", "Switching from ${prev?.displayName ?: currentId} → ${target.displayName}")
                prev?.onStop(this)
                if (!target.requiresCamera) {
                    wearablesManager.stopCameraOnly()
                }
            } else if (currentId == target.id) {
                // Restart/switch mode cleanly (e.g. Vision QA -> Vision Live)
                target.onStop(this)
            }
            _activeExclusiveAppletId.value = target.id
        } else {
            _activeAmbientAppletIds.update { it + target.id }
        }

        logEvent("Hub", "Launching ${target.displayName}${mode?.let { " ($it)" }.orEmpty()}")
        target.onStart(AppletLaunchRequest(mode, initialQuery, triggeredByVoice), this)
        updateNotification()
    }

    suspend fun stopApplet(appletId: String, announce: Boolean) = lifecycleMutex.withLock {
        val target = registry.findById(appletId) ?: return
        if (!target.isActive.value) return
        target.onStop(this)

        if (_activeExclusiveAppletId.value == appletId) {
            _activeExclusiveAppletId.value = null
        }
        _activeAmbientAppletIds.update { it - appletId }
        releaseCameraIfUnused()
        updateNotification()
        logEvent("Hub", "Stopped ${target.displayName}.")

        if (announce) {
            speak("Stopped ${target.displayName}.", resumeListeningAfter = false)
        } else {
            restoreStandbyListeningIfAppropriate()
        }
    }

    suspend fun stopExclusiveApplet(announce: Boolean) = lifecycleMutex.withLock {
        val currentId = _activeExclusiveAppletId.value
        if (currentId == null) {
            if (announce) speak("No active app to close.", resumeListeningAfter = false)
            return
        }
        val target = registry.findById(currentId)
        target?.onStop(this)
        _activeExclusiveAppletId.value = null
        releaseCameraIfUnused()
        updateNotification()
        logEvent("Hub", "Closed ${target?.displayName ?: currentId} — back to Hub standby.")

        if (announce) {
            audioEngine.playSleepEarcon()
            speak("Closed ${target?.displayName ?: "app"}.", resumeListeningAfter = false)
        } else {
            restoreStandbyListeningIfAppropriate()
        }
    }

    suspend fun stopAllApplets(announce: Boolean) = lifecycleMutex.withLock {
        for (applet in registry.all()) {
            if (applet.isActive.value) applet.onStop(this)
        }
        _activeExclusiveAppletId.value = null
        _activeAmbientAppletIds.value = emptySet()
        wearablesManager.stopCameraOnly()
        updateNotification()
        logEvent("Hub", "Stopped all active applets.")

        if (announce) {
            audioEngine.playSleepEarcon()
            speak("Stopped all glasses apps.", resumeListeningAfter = false)
        } else {
            restoreStandbyListeningIfAppropriate()
        }
    }

    private fun releaseCameraIfUnused() {
        val anyNeedsCamera = registry.all().any { it.isActive.value && it.requiresCamera }
        if (!anyNeedsCamera) {
            wearablesManager.stopCameraOnly()
        }
    }

    private fun speakHubStatus() {
        val g = wearablesManager.status.value
        val activeNames = registry.all().filter { it.isActive.value }.map {
            val mode = it.activeModeLabel.value
            if (mode != null) "${it.displayName} in $mode" else it.displayName
        }
        val appsPart = if (activeNames.isEmpty()) {
            "No apps currently running."
        } else {
            "Running ${activeNames.joinToString(" and ")}."
        }
        val batteryPart = g.batteryLevel?.let { " Glasses battery is $it percent." }.orEmpty()
        speak("$appsPart$batteryPart", resumeListeningAfter = _activeExclusiveAppletId.value != null)
    }

    private fun restoreAfterPrompt() {
        val activeExcl = _activeExclusiveAppletId.value?.let { registry.findById(it) }
        if (activeExcl != null) {
            if (activeExcl.takesExclusiveDirectAudio) {
                audioEngine.enterListenMode(ListenMode.DIRECT_PCM_EXTERNAL)
            } else {
                audioEngine.enterListenMode(ListenMode.APPLET_CONTINUOUS)
            }
        } else {
            restoreStandbyListeningIfAppropriate()
        }
    }

    private fun restoreStandbyListeningIfAppropriate() {
        val s = _settings.value
        val g = wearablesManager.status.value
        if (_activeExclusiveAppletId.value != null) return
        if (s.wakeMode == WakeTriggerMode.ALWAYS_ON_WAKE_WORD &&
            _isHubServiceRunning.value &&
            !(s.autoSleepOnDoff && g.isExplicitlyDoffed)
        ) {
            audioEngine.enterListenMode(ListenMode.WAKE_WORD_STANDBY)
        } else {
            audioEngine.enterListenMode(ListenMode.IDLE)
        }
    }

    private fun updateNotification() {
        if (!_isHubServiceRunning.value) return
        val exclName = _activeExclusiveAppletId.value?.let { registry.findById(it)?.displayName }
        val ambNames = _activeAmbientAppletIds.value.mapNotNull { registry.findById(it)?.displayName }
        val summary = buildList {
            if (exclName != null) add(exclName)
            addAll(ambNames)
        }.joinToString(" + ").ifBlank { "Standby (${_settings.value.wakeMode.label})" }
        GlassesHubService.updateNotification(appContext, summary)
    }

    // region GlassesHostRuntime

    override fun speak(text: String, resumeListeningAfter: Boolean, onDone: (() -> Unit)?) {
        audioEngine.speakAssistant(text) {
            onDone?.invoke()
            if (resumeListeningAfter && _activeExclusiveAppletId.value != null) {
                val activeExcl = _activeExclusiveAppletId.value?.let { registry.findById(it) }
                if (activeExcl != null && !activeExcl.takesExclusiveDirectAudio) {
                    audioEngine.enterListenMode(ListenMode.APPLET_CONTINUOUS)
                }
            } else if (_activeExclusiveAppletId.value == null) {
                restoreStandbyListeningIfAppropriate()
            }
        }
    }

    override fun speakAmbient(text: String, playChime: Boolean) {
        audioEngine.speakAmbientNavigation(text, playChime)
    }

    override fun playConfirmEarcon() = audioEngine.playConfirmEarcon()

    override fun armAppletListening(continuous: Boolean) {
        audioEngine.enterListenMode(
            if (continuous) ListenMode.APPLET_CONTINUOUS else ListenMode.LAUNCHER_COMMAND_PROMPT
        )
    }

    override fun pauseHubSpeechRecognizer() {
        audioEngine.enterListenMode(ListenMode.DIRECT_PCM_EXTERNAL)
    }

    override fun releaseDirectAudioOwnership() {
        audioEngine.enterListenMode(ListenMode.IDLE)
    }

    override suspend fun ensureCameraReady(): Boolean = wearablesManager.ensureCameraStreaming()

    override suspend fun captureGlassesPhoto(): Result<CapturedGlassesFrame> =
        wearablesManager.capturePhotoOrLatestFrame()

    override fun getLatestGlassesJpeg(): ByteArray? = wearablesManager.getLatestJpegFrame()

    override fun isWearingGlassesOrUnknown(): Boolean {
        val g = wearablesManager.status.value
        return !g.isConnected || !g.isExplicitlyDoffed
    }

    override fun dispatchGlobalVoiceUtterance(utterance: String): Boolean {
        val cmd = HubVoiceRouter.parseCommand(
            utterance = utterance,
            applets = registry.voiceSpecs(),
            primaryWakePhrase = _settings.value.wakePhrase,
            requireExplicitVerbForApplet = true
        )
        if (cmd is HubCommand.Unmatched || cmd is HubCommand.WakeOnly) return false
        logEvent("Voice Escape", "Intercepted global command: \"$utterance\"")
        scope.launch { handleRecognizedUtterance(utterance, fromLauncherPrompt = false) }
        return true
    }

    override fun logEvent(source: String, message: String) {
        val entry = HubLogEntry(
            id = logIdGen.getAndIncrement(),
            timeLabel = timeFmt.format(Date()),
            source = source,
            message = message
        )
        _activityLog.update { (listOf(entry) + it).take(50) }
    }

    override fun requestSelfStop(appletId: String, announce: String?) {
        scope.launch {
            stopApplet(appletId, announce = false)
            if (!announce.isNullOrBlank()) {
                speak(announce, resumeListeningAfter = false)
            }
        }
    }

    // endregion
}
