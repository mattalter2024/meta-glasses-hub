package com.metaglasses.hub

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.metaglasses.hub.ui.HubScreen
import com.metaglasses.hub.ui.HubSettingsSheet
import com.metaglasses.hub.ui.theme.MetaGlassesHubTheme

class MainActivity : ComponentActivity() {

    private val coordinator by lazy { (application as MetaGlassesHubApp).coordinator }

    private val metaCameraPermissionLauncher = registerForActivityResult(
        Wearables.RequestPermissionContract()
    ) { result ->
        result.fold(
            onSuccess = { status ->
                coordinator.wearablesManager.onCameraPermissionResult(status == PermissionStatus.Granted)
            },
            onFailure = { err, throwable ->
                coordinator.wearablesManager.onCameraPermissionResult(
                    granted = false,
                    errorMessage = throwable?.message ?: "Meta glasses camera error: $err"
                )
            }
        )
    }

    private val runtimePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        coordinator.refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleMetaIntent(intent)
        requestBasePermissions()

        setContent {
            MetaGlassesHubTheme {
                val state by coordinator.dashboardState.collectAsState()
                val previewBitmap by coordinator.previewBitmap.collectAsState()
                val mapsState by coordinator.mapsApplet.mapsState.collectAsState()
                val updatesState by coordinator.updatesState.collectAsState()
                var showSettings by remember { mutableStateOf(false) }

                HubScreen(
                    state = state,
                    updatesState = updatesState,
                    previewBitmap = previewBitmap,
                    isMapsNotifEnabled = mapsState.isNotificationListenerConnected,
                    onOpenSettings = { showSettings = true },
                    onToggleHubService = {
                        if (state.isHubServiceRunning) coordinator.stopHubService()
                        else coordinator.startHubService()
                    },
                    onPairGlasses = { coordinator.startMetaRegistration(this) },
                    onRequestCameraPermission = { metaCameraPermissionLauncher.launch(Permission.CAMERA) },
                    onToggleMockGlasses = { coordinator.toggleMockGlasses(!state.glasses.isMockMode) },
                    onToggleMockWear = { coordinator.toggleMockWearState() },
                    onSelectWakeMode = { mode ->
                        coordinator.saveSettings(state.settings.copy(wakeMode = mode))
                    },
                    onSummonVoiceLauncher = { coordinator.summonVoiceLauncher() },
                    onSubmitVoiceCommand = { cmd -> coordinator.submitTextVoiceCommand(cmd) },
                    onLaunchApplet = { id, mode -> coordinator.launchAppletFromUi(id, mode) },
                    onStopApplet = { id -> coordinator.stopAppletFromUi(id) },
                    onOpenMapsNotifSettings = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    onToggleMapsSim = { coordinator.toggleMapsSimulation() },
                    onCheckUpdates = { coordinator.checkForUpdates(speakSummary = false) },
                    onPullApk = { repoKey -> coordinator.pullAndInstallLatestApk(repoKey) },
                    onInstallApk = { repoKey -> coordinator.installDownloadedApk(repoKey) },
                    onPullNextUpdate = { coordinator.pullLatestUpdatesByVoice(null, speakProgress = false) }
                )

                if (showSettings) {
                    HubSettingsSheet(
                        settings = state.settings,
                        onSave = { updated -> coordinator.saveSettings(updated) },
                        onDismiss = { showSettings = false }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        coordinator.refreshPermissions()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleMetaIntent(intent)
    }

    private fun handleMetaIntent(intent: Intent?) {
        intent ?: return
        runCatching { Wearables.handleIntent(intent) { } }
    }

    private fun requestBasePermissions() {
        val needed = buildList {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            runtimePermissionsLauncher.launch(needed.toTypedArray())
        }
    }
}
