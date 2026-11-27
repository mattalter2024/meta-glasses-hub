package com.metaglasses.hub.applets.groceries

import com.metaglasses.hub.core.applet.AppletLaunchRequest
import com.metaglasses.hub.core.applet.AppletSlot
import com.metaglasses.hub.core.applet.GlassesApplet
import com.metaglasses.hub.core.applet.GlassesHostRuntime
import com.metaglasses.hub.core.data.HubSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class GroceriesAppletState(
    val list: GroceryListPayload = GroceryListPayload(),
    val health: HealthPayload = HealthPayload(),
    val focusedAisleIndex: Int = 0,
    val isSyncing: Boolean = false,
    val isScanning: Boolean = false,
    val lastMessage: String? = null
)

/**
 * Integrated Keep Groceries applet for Meta Glasses Hub:
 *  - Syncs live Google Keep checklist via your FastAPI sync backend
 *  - Reads aisles aloud one at a time, fuzzy-checks/unchecks/adds items by voice
 *  - Uses the Hub's shared Meta DAT camera for "Scan this" POV product auto-check
 */
class KeepGroceriesApplet(
    settingsProvider: () -> HubSettings
) : GlassesApplet {

    override val id = "groceries"
    override val displayName = "Keep Groceries"
    override val shortDescription = "Hands-free Google Keep aisle shopping + POV product scan"
    override val slot = AppletSlot.EXCLUSIVE
    override val voiceAliases = listOf(
        "keep groceries",
        "keep glasses",
        "grocery list",
        "shopping list",
        "groceries",
        "grocery",
        "shopping",
        "keep"
    )
    override val modes = listOf("default", "scan")
    override val requiresCamera = true

    private val client = KeepSyncClient(settingsProvider)

    private val _isActive = MutableStateFlow(false)
    override val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _activeModeLabel = MutableStateFlow<String?>(null)
    override val activeModeLabel: StateFlow<String?> = _activeModeLabel.asStateFlow()

    private val _statusLine = MutableStateFlow("Idle — say \"Open Groceries\"")
    override val statusLine: StateFlow<String> = _statusLine.asStateFlow()

    private val _groceriesState = MutableStateFlow(GroceriesAppletState())
    val groceriesState: StateFlow<GroceriesAppletState> = _groceriesState.asStateFlow()

    private var lastCheckedItemId: String? = null

    override suspend fun onStart(request: AppletLaunchRequest, host: GlassesHostRuntime) {
        _isActive.value = true
        _activeModeLabel.value = "Hands-Free Shopping"
        _statusLine.value = "Syncing Google Keep list..."
        host.logEvent(displayName, "Starting Keep Groceries & syncing list...")

        // Warm shared glasses camera in background if available so "Scan this" is instant
        host.ensureCameraReady()

        val synced = syncFromServer(forceSync = false, host = host)

        val initial = request.initialQuery?.trim().orEmpty()
        if (request.mode.equals("scan", ignoreCase = true)) {
            performPovScan(initial.ifEmpty { null }, host)
            return
        }
        if (initial.isNotEmpty()) {
            onVoiceCommand(initial, host)
            return
        }

        if (synced) {
            val list = _groceriesState.value.list
            val activeAisles = list.aisles.filter { it.uncheckedCount > 0 }
            val intro = if (activeAisles.isEmpty()) {
                "Groceries ready. Your list is completely checked off!"
            } else {
                val first = activeAisles.first()
                "Groceries ready, ${list.remainingCount} items left. ${GroceryVoiceParser.formatAisleForGlassesSpeech(first)}"
            }
            host.speak(intro, resumeListeningAfter = true)
        } else {
            host.speak(
                "Groceries open, but I couldn't reach your Keep sync server. Say sync to retry, or switch apps.",
                resumeListeningAfter = true
            )
        }
    }

    override suspend fun onVoiceCommand(utterance: String, host: GlassesHostRuntime): Boolean {
        if (!_isActive.value) return false
        val intent = GroceryVoiceParser.parse(utterance)
        val currentList = _groceriesState.value.list
        host.logEvent(displayName, "Heard: \"$utterance\"")

        when (intent) {
            GroceryVoiceIntent.StopAssistant -> {
                host.requestSelfStop(id, "Closing groceries.")
            }
            GroceryVoiceIntent.SyncKeep -> {
                val ok = syncFromServer(forceSync = true, host = host)
                val msg = if (ok) {
                    val l = _groceriesState.value.list
                    "Synced ${l.title}. ${l.remainingCount} items remaining."
                } else {
                    "Couldn't reach your Google Keep sync server."
                }
                host.speak(msg, resumeListeningAfter = true)
            }
            GroceryVoiceIntent.ReadProgress -> {
                val msg = if (currentList.remainingCount == 0) {
                    "You got everything! Zero items left."
                } else {
                    "${currentList.remainingCount} items left, ${currentList.checkedCount} in your cart."
                }
                host.speak(msg, resumeListeningAfter = true)
            }
            GroceryVoiceIntent.ReadNextAisle -> readCurrentAisle(host)
            GroceryVoiceIntent.AdvanceAisle -> {
                val activeAisles = currentList.aisles.filter { it.uncheckedCount > 0 }
                if (activeAisles.isEmpty()) {
                    host.speak("No aisles remaining.", resumeListeningAfter = true)
                } else {
                    val nextIdx = (_groceriesState.value.focusedAisleIndex + 1) % activeAisles.size
                    _groceriesState.update { it.copy(focusedAisleIndex = nextIdx) }
                    host.speak(
                        GroceryVoiceParser.formatAisleForGlassesSpeech(activeAisles[nextIdx]),
                        resumeListeningAfter = true
                    )
                }
            }
            is GroceryVoiceIntent.ReadSpecificAisle -> {
                val q = intent.aisleQuery.lowercase()
                val match = currentList.aisles.firstOrNull {
                    it.name.lowercase().contains(q) || q.contains(it.name.lowercase().substringBefore(" "))
                }
                val msg = if (match == null) {
                    "No items found in ${intent.aisleQuery}."
                } else {
                    GroceryVoiceParser.formatAisleForGlassesSpeech(match)
                }
                host.speak(msg, resumeListeningAfter = true)
            }
            is GroceryVoiceIntent.CheckOffItem -> {
                val match = GroceryVoiceParser.findBestMatchingItem(
                    intent.itemQuery,
                    currentList.items.filter { !it.checked }
                )
                if (match != null) toggleItem(match.id, true, host)
                else host.speak("I couldn't find ${intent.itemQuery} on your remaining list.", resumeListeningAfter = true)
            }
            is GroceryVoiceIntent.UncheckItem -> {
                val match = GroceryVoiceParser.findBestMatchingItem(
                    intent.itemQuery,
                    currentList.items.filter { it.checked }
                )
                if (match != null) toggleItem(match.id, false, host)
                else host.speak("${intent.itemQuery} isn't currently checked off.", resumeListeningAfter = true)
            }
            GroceryVoiceIntent.UndoLastCheck -> {
                val idToUndo = lastCheckedItemId
                if (idToUndo != null) {
                    lastCheckedItemId = null
                    toggleItem(idToUndo, false, host)
                } else {
                    host.speak("Nothing recent to undo.", resumeListeningAfter = true)
                }
            }
            is GroceryVoiceIntent.AddItem -> addItem(intent.itemText, host)
            is GroceryVoiceIntent.ScanPovCamera -> performPovScan(intent.hint, host)
            is GroceryVoiceIntent.Unknown -> {
                val directMatch = GroceryVoiceParser.findBestMatchingItem(
                    intent.rawText,
                    currentList.items.filter { !it.checked }
                )
                if (directMatch != null) {
                    toggleItem(directMatch.id, true, host)
                } else {
                    host.speak(
                        "Try saying what's next, check off milk, add bread, scan this, or switch to vision.",
                        resumeListeningAfter = true
                    )
                }
            }
        }
        return true
    }

    private suspend fun syncFromServer(forceSync: Boolean, host: GlassesHostRuntime): Boolean {
        _groceriesState.update { it.copy(isSyncing = true) }
        return runCatching {
            val health = client.fetchHealth()
            val list = if (forceSync) client.syncNow() else client.fetchList(false)
            health to list
        }.fold(
            onSuccess = { (health, list) ->
                _groceriesState.update {
                    it.copy(
                        isSyncing = false,
                        health = health,
                        list = list,
                        lastMessage = "${list.remainingCount} left (${health.keepMode})"
                    )
                }
                _statusLine.value = "${list.title}: ${list.remainingCount} remaining"
                true
            },
            onFailure = { err ->
                _groceriesState.update {
                    it.copy(isSyncing = false, lastMessage = err.message ?: "Sync server unreachable")
                }
                _statusLine.value = "Sync server unreachable"
                host.logEvent(displayName, "Sync failed: ${err.message}")
                false
            }
        )
    }

    private fun readCurrentAisle(host: GlassesHostRuntime) {
        val activeAisles = _groceriesState.value.list.aisles.filter { it.uncheckedCount > 0 }
        if (activeAisles.isEmpty()) {
            host.speak("Your grocery list is completely checked off!", resumeListeningAfter = true)
            return
        }
        val idx = _groceriesState.value.focusedAisleIndex.coerceIn(0, activeAisles.lastIndex)
        host.speak(
            GroceryVoiceParser.formatAisleForGlassesSpeech(activeAisles[idx]),
            resumeListeningAfter = true
        )
    }

    private suspend fun toggleItem(itemId: String, checked: Boolean, host: GlassesHostRuntime) {
        runCatching { client.setItemChecked(itemId, checked) }
            .onSuccess { res ->
                if (res.item.checked) {
                    lastCheckedItemId = res.item.id
                    host.playConfirmEarcon()
                }
                _groceriesState.update { it.copy(list = res.list, lastMessage = res.spokenResponse) }
                _statusLine.value = "${res.list.title}: ${res.list.remainingCount} remaining"
                host.logEvent(displayName, res.spokenResponse)
                host.speak(res.spokenResponse, resumeListeningAfter = true)
            }
            .onFailure { err ->
                host.logEvent(displayName, "Update failed: ${err.message}")
                host.speak("Couldn't update that item.", resumeListeningAfter = true)
            }
    }

    private suspend fun addItem(itemText: String, host: GlassesHostRuntime) {
        runCatching { client.addItem(itemText) }
            .onSuccess { res ->
                host.playConfirmEarcon()
                _groceriesState.update { it.copy(list = res.list, lastMessage = res.spokenResponse) }
                _statusLine.value = "${res.list.title}: ${res.list.remainingCount} remaining"
                host.logEvent(displayName, res.spokenResponse)
                host.speak(res.spokenResponse, resumeListeningAfter = true)
            }
            .onFailure { err ->
                host.logEvent(displayName, "Add failed: ${err.message}")
                host.speak("Couldn't add $itemText.", resumeListeningAfter = true)
            }
    }

    private suspend fun performPovScan(hint: String?, host: GlassesHostRuntime) {
        _groceriesState.update { it.copy(isScanning = true) }
        host.speak("Scanning.", resumeListeningAfter = false)

        val frameResult = host.captureGlassesPhoto()
        frameResult.fold(
            onSuccess = { frame ->
                runCatching { client.scanPovPhoto(frame.jpegBytes, frame.mimeType, hint) }
                    .onSuccess { scan ->
                        if (scan.autoChecked && scan.matchedItemId != null) {
                            lastCheckedItemId = scan.matchedItemId
                            host.playConfirmEarcon()
                        }
                        _groceriesState.update {
                            it.copy(isScanning = false, list = scan.list, lastMessage = scan.spokenResponse)
                        }
                        _statusLine.value = "${scan.list.title}: ${scan.list.remainingCount} remaining"
                        host.logEvent(displayName, "POV Scan: ${scan.spokenResponse}")
                        host.speak(scan.spokenResponse, resumeListeningAfter = true)
                    }
                    .onFailure { err ->
                        _groceriesState.update { it.copy(isScanning = false, lastMessage = err.message) }
                        host.logEvent(displayName, "Scan failed: ${err.message}")
                        host.speak("Vision scan failed. Check your Keep sync server.", resumeListeningAfter = true)
                    }
            },
            onFailure = { err ->
                _groceriesState.update { it.copy(isScanning = false, lastMessage = err.message) }
                host.speak(err.message ?: "Unable to capture glasses photo.", resumeListeningAfter = true)
            }
        )
    }

    override suspend fun onStop(host: GlassesHostRuntime) {
        _isActive.value = false
        _activeModeLabel.value = null
        _statusLine.value = "Idle — say \"Open Groceries\""
    }

    override fun buildStatusSummary(): String {
        val rem = _groceriesState.value.list.remainingCount
        return if (_isActive.value) "Keep Groceries is active with $rem items remaining." else "Keep Groceries is idle."
    }
}
