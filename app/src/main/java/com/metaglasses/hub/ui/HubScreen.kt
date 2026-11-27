package com.metaglasses.hub.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metaglasses.hub.core.HubDashboardState
import com.metaglasses.hub.core.applet.AppletSlot
import com.metaglasses.hub.core.applet.AppletSummary
import com.metaglasses.hub.core.audio.ListenMode
import com.metaglasses.hub.core.data.WakeTriggerMode
import com.metaglasses.hub.core.updater.AppUpdateEntry
import com.metaglasses.hub.core.updater.AppUpdateStatus
import com.metaglasses.hub.core.updater.HubUpdatesState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HubScreen(
    state: HubDashboardState,
    updatesState: HubUpdatesState,
    previewBitmap: Bitmap?,
    isMapsNotifEnabled: Boolean,
    onOpenSettings: () -> Unit,
    onToggleHubService: () -> Unit,
    onPairGlasses: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onToggleMockGlasses: () -> Unit,
    onToggleMockWear: () -> Unit,
    onSelectWakeMode: (WakeTriggerMode) -> Unit,
    onSummonVoiceLauncher: () -> Unit,
    onSubmitVoiceCommand: (String) -> Unit,
    onLaunchApplet: (appletId: String, mode: String?) -> Unit,
    onStopApplet: (appletId: String) -> Unit,
    onOpenMapsNotifSettings: () -> Unit,
    onToggleMapsSim: () -> Unit,
    onCheckUpdates: () -> Unit,
    onPullApk: (repoKey: String) -> Unit,
    onInstallApk: (repoKey: String) -> Unit,
    onPullNextUpdate: () -> Unit
) {
    var voiceSimDraft by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Meta Glasses Hub", fontWeight = FontWeight.Bold)
                        Text(
                            text = if (state.isHubServiceRunning) {
                                "Pocket Service Running • Hands-Free Ready"
                            } else {
                                "Service Stopped — Tap Start Hub to Arm"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.isHubServiceRunning) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Glasses Link & Hub Pocket Service Card
            item {
                GlassesStatusCard(
                    state = state,
                    onToggleHubService = onToggleHubService,
                    onPairGlasses = onPairGlasses,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onToggleMockGlasses = onToggleMockGlasses,
                    onToggleMockWear = onToggleMockWear
                )
            }

            // 2. Voice Launcher & Wake Triggers Card
            item {
                VoiceLauncherCard(
                    state = state,
                    voiceSimDraft = voiceSimDraft,
                    onVoiceSimChange = { voiceSimDraft = it },
                    onSelectWakeMode = onSelectWakeMode,
                    onSummonVoiceLauncher = onSummonVoiceLauncher,
                    onSubmitVoiceCommand = { cmd ->
                        onSubmitVoiceCommand(cmd)
                        voiceSimDraft = ""
                    }
                )
            }

            // 3. Optional Live Glasses POV Preview
            if (previewBitmap != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                "Shared Glasses POV Camera Feed",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(8.dp))
                            Image(
                                bitmap = previewBitmap.asImageBitmap(),
                                contentDescription = "Glasses POV Camera",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(170.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                        }
                    }
                }
            }

            // 4. Installed Applets (Auto-rendered from AppletRegistry)
            item {
                Text(
                    text = "Glasses Applets (${state.applets.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            items(state.applets, key = { it.id }) { applet ->
                AppletLauncherCard(
                    applet = applet,
                    isMapsNotifEnabled = isMapsNotifEnabled,
                    onLaunch = { mode -> onLaunchApplet(applet.id, mode) },
                    onStop = { onStopApplet(applet.id) },
                    onOpenMapsNotifSettings = onOpenMapsNotifSettings,
                    onToggleMapsSim = onToggleMapsSim
                )
            }

            // 5. Published App Updates (GitHub Releases + tracked dist/*.apk)
            item {
                PublishedUpdatesCard(
                    updatesState = updatesState,
                    onCheckUpdates = onCheckUpdates,
                    onPullApk = onPullApk,
                    onInstallApk = onInstallApk,
                    onPullNextUpdate = onPullNextUpdate,
                    onOpenSettings = onOpenSettings
                )
            }

            // 6. Activity Log
            item {
                Text(
                    text = "Live Voice & Handoff Log",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            if (state.activityLog.isEmpty()) {
                item {
                    Text(
                        "No activity yet. Start Hub Service and tap Speak or say \"Hey Glasses, open groceries\".",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(state.activityLog.take(15), key = { it.id }) { entry ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = entry.timeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "[${entry.source}]",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = entry.message,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlassesStatusCard(
    state: HubDashboardState,
    onToggleHubService: () -> Unit,
    onPairGlasses: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onToggleMockGlasses: () -> Unit,
    onToggleMockWear: () -> Unit
) {
    val g = state.glasses
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (g.isConnected) Color(0xFF4ADE80) else Color(0xFF64748B))
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(g.deviceName, fontWeight = FontWeight.Bold)
                        Text(
                            text = buildString {
                                append("DAT: ${g.registrationState.name}")
                                g.batteryLevel?.let { append(" • $it%") }
                                append(" • Wear: ${g.donState.name}")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Button(
                    onClick = onToggleHubService,
                    colors = if (state.isHubServiceRunning) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    }
                ) {
                    Icon(
                        imageVector = if (state.isHubServiceRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (state.isHubServiceRunning) "Stop Hub" else "Start Hub")
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Bluetooth,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (state.audio.isBluetoothConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = state.audio.bluetoothDeviceName?.let { "Audio: $it" }
                        ?: "Audio: Phone Speaker (pair Ray-Ban/Oakley Meta via BT)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!g.lastError.isNullOrBlank()) {
                Text(
                    text = g.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!g.isRegistered) {
                    FilledTonalButton(onClick = onPairGlasses) {
                        Text("1. Pair Meta AI")
                    }
                }
                if (!g.cameraPermissionGranted) {
                    FilledTonalButton(onClick = onRequestCameraPermission) {
                        Text("2. Grant Camera")
                    }
                }
                OutlinedButton(onClick = onToggleMockGlasses) {
                    Text(if (g.isMockMode) "Disable Mock" else "Mock Ray-Ban")
                }
                if (g.isMockMode) {
                    OutlinedButton(onClick = onToggleMockWear) {
                        Text(if (g.isExplicitlyDoffed) "Mock: Put On" else "Mock: Take Off")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceLauncherCard(
    state: HubDashboardState,
    voiceSimDraft: String,
    onVoiceSimChange: (String) -> Unit,
    onSelectWakeMode: (WakeTriggerMode) -> Unit,
    onSummonVoiceLauncher: () -> Unit,
    onSubmitVoiceCommand: (String) -> Unit
) {
    val listenBadge = when (state.audio.listenMode) {
        ListenMode.WAKE_WORD_STANDBY -> "Wake Standby (\"${state.settings.wakePhrase}\")"
        ListenMode.LAUNCHER_COMMAND_PROMPT -> "Listening for Launcher Command..."
        ListenMode.APPLET_CONTINUOUS -> "Listening inside active applet"
        ListenMode.DIRECT_PCM_EXTERNAL -> "Gemini Live Full-Duplex Audio"
        ListenMode.IDLE -> "Low-Power Standby (Hey Meta / Temple Tap)"
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hands-Free Voice Launcher", fontWeight = FontWeight.Bold)
                    Text(
                        text = listenBadge,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.audio.isListening) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                    )
                }
                Button(onClick = onSummonVoiceLauncher) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Speak")
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WakeTriggerMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.settings.wakeMode == mode,
                        onClick = { onSelectWakeMode(mode) },
                        label = {
                            Text(
                                if (mode == WakeTriggerMode.HEY_META_AND_TEMPLE) "Hey Meta + Temple"
                                else "Always-On \"${state.settings.wakePhrase}\""
                            )
                        }
                    )
                }
            }

            Text(
                text = "Temple controls: Single/Double tap = Summon Launcher • Triple tap = Close active app / Status",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (state.audio.partialTranscript.isNotBlank() || state.audio.lastHeardText.isNotBlank()) {
                val preview = state.audio.partialTranscript.ifBlank { "Last heard: \"${state.audio.lastHeardText}\"" }
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            // Quick voice test chips + manual voice simulator
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "Open Vision",
                    "Start Gemini Live",
                    "Open Groceries",
                    "Navigate to Trader Joe's",
                    "Check for updates",
                    "Pull updates",
                    "Close app"
                ).forEach { phrase ->
                    AssistChip(
                        onClick = { onSubmitVoiceCommand(phrase) },
                        label = { Text("\"$phrase\"") }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = voiceSimDraft,
                    onValueChange = onVoiceSimChange,
                    placeholder = { Text("Simulate voice command...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { if (voiceSimDraft.isNotBlank()) onSubmitVoiceCommand(voiceSimDraft) }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Run Command")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppletLauncherCard(
    applet: AppletSummary,
    isMapsNotifEnabled: Boolean,
    onLaunch: (mode: String?) -> Unit,
    onStop: () -> Unit,
    onOpenMapsNotifSettings: () -> Unit,
    onToggleMapsSim: () -> Unit
) {
    val icon = when (applet.id) {
        "vision" -> Icons.Default.Visibility
        "groceries" -> Icons.Default.ShoppingCart
        else -> Icons.Default.Directions
    }
    val containerColor = if (applet.isActive) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.surface
    }

    Card(colors = CardDefaults.cardColors(containerColor = containerColor)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (applet.isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(applet.displayName, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (applet.slot == AppletSlot.AMBIENT) "AMBIENT" else "EXCLUSIVE",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (applet.slot == AppletSlot.AMBIENT) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        Text(
                            text = applet.statusLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (applet.isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Text(
                text = "Voice aliases: ${applet.voiceAliases.take(5).joinToString(", ")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (applet.id) {
                    "vision" -> {
                        FilledTonalButton(onClick = { onLaunch("qa") }) { Text("Camera QA") }
                        FilledTonalButton(onClick = { onLaunch("live") }) { Text("Gemini Live") }
                    }
                    "groceries" -> {
                        FilledTonalButton(onClick = { onLaunch("default") }) { Text("Start Shopping") }
                        OutlinedButton(onClick = { onLaunch("scan") }) { Text("POV Scan") }
                    }
                    "maps" -> {
                        FilledTonalButton(onClick = { onLaunch("bridge") }) {
                            Text(if (applet.isActive) "Bridge Active" else "Enable Bridge")
                        }
                        OutlinedButton(onClick = onToggleMapsSim) { Text("Simulate Route") }
                        if (!isMapsNotifEnabled) {
                            OutlinedButton(onClick = onOpenMapsNotifSettings) {
                                Text("Grant Maps Access")
                            }
                        }
                    }
                    else -> {
                        FilledTonalButton(onClick = { onLaunch(null) }) { Text("Launch") }
                    }
                }
                if (applet.isActive) {
                    OutlinedButton(onClick = onStop) { Text("Stop") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublishedUpdatesCard(
    updatesState: HubUpdatesState,
    onCheckUpdates: () -> Unit,
    onPullApk: (repoKey: String) -> Unit,
    onInstallApk: (repoKey: String) -> Unit,
    onPullNextUpdate: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.Default.SystemUpdate,
                        contentDescription = null,
                        tint = if (updatesState.availableUpdateCount > 0) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text("Published App Updates", fontWeight = FontWeight.Bold)
                        Text(
                            text = updatesState.summaryMessage
                                ?: "Checks GitHub Releases & dist/*.apk and pulls APKs to your phone",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = onCheckUpdates,
                    enabled = !updatesState.isCheckingAll
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (updatesState.isCheckingAll) "Checking..." else "Check Updates")
                }
                if (updatesState.installableCount > 0) {
                    Button(onClick = onPullNextUpdate) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pull Latest")
                    }
                }
            }

            if (updatesState.isCheckingAll) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            updatesState.entries.forEachIndexed { idx, entry ->
                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                PublishedAppUpdateRow(
                    entry = entry,
                    onPullApk = { onPullApk(entry.spec.repoKey) },
                    onInstallApk = { onInstallApk(entry.spec.repoKey) },
                    onOpenSettings = onOpenSettings
                )
            }
        }
    }
}

@Composable
private fun PublishedAppUpdateRow(
    entry: AppUpdateEntry,
    onPullApk: () -> Unit,
    onInstallApk: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val badgeColor = when (entry.status) {
        AppUpdateStatus.UPDATE_AVAILABLE -> Color(0xFF4ADE80)
        AppUpdateStatus.DOWNLOADED -> Color(0xFF38BDF8)
        AppUpdateStatus.NOT_INSTALLED -> Color(0xFFC084FC)
        AppUpdateStatus.AUTH_REQUIRED -> Color(0xFFFBBF24)
        AppUpdateStatus.ERROR -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val badgeLabel = when (entry.status) {
        AppUpdateStatus.UPDATE_AVAILABLE -> "UPDATE"
        AppUpdateStatus.UP_TO_DATE -> "UP TO DATE"
        AppUpdateStatus.NOT_INSTALLED -> "NOT INSTALLED"
        AppUpdateStatus.DOWNLOADING -> "PULLING"
        AppUpdateStatus.DOWNLOADED -> "READY"
        AppUpdateStatus.AUTH_REQUIRED -> "PRIVATE"
        AppUpdateStatus.NO_APK_PUBLISHED -> "NO APK"
        AppUpdateStatus.CHECKING -> "CHECKING"
        AppUpdateStatus.ERROR -> "ERROR"
        AppUpdateStatus.IDLE -> if (entry.isInstalled) "INSTALLED" else "IDLE"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.spec.displayName, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor
                    )
                }
                Text(
                    text = entry.statusDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.width(8.dp))

            when (entry.status) {
                AppUpdateStatus.DOWNLOADING -> Unit
                AppUpdateStatus.DOWNLOADED -> {
                    Button(onClick = onInstallApk) {
                        Text("Install")
                    }
                }
                AppUpdateStatus.AUTH_REQUIRED -> {
                    OutlinedButton(onClick = onOpenSettings) {
                        Text("Add Token")
                    }
                }
                AppUpdateStatus.UPDATE_AVAILABLE,
                AppUpdateStatus.NOT_INSTALLED -> {
                    FilledTonalButton(onClick = onPullApk) {
                        Text("Pull APK")
                    }
                }
                AppUpdateStatus.UP_TO_DATE -> {
                    if (entry.remoteArtifact != null) {
                        OutlinedButton(onClick = onPullApk) {
                            Text("Re-Pull")
                        }
                    }
                }
                else -> Unit
            }
        }

        if (entry.status == AppUpdateStatus.DOWNLOADING) {
            if (entry.downloadProgress > 0f) {
                LinearProgressIndicator(
                    progress = { entry.downloadProgress },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
