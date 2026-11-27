package com.metaglasses.hub.core.wearables

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.selectors.SpecificDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.ChargingState
import com.meta.wearable.dat.core.types.Device
import com.meta.wearable.dat.core.types.DeviceCompatibility
import com.meta.wearable.dat.core.types.DeviceIdentifier
import com.meta.wearable.dat.core.types.DonState
import com.meta.wearable.dat.core.types.HingeState
import com.meta.wearable.dat.core.types.LinkState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.core.voiceinvocations.VoiceInvocationsStream
import com.meta.wearable.dat.core.voiceinvocations.startVoiceInvocationsStream
import com.meta.wearable.dat.core.voiceinvocations.types.actions.LaunchApp
import com.meta.wearable.dat.mockdevice.MockDeviceKit
import com.meta.wearable.dat.mockdevice.api.GlassesModel
import com.meta.wearable.dat.mockdevice.api.MockDeviceKitConfig
import com.meta.wearable.dat.mockdevice.api.MockGlasses
import com.metaglasses.hub.core.applet.CapturedGlassesFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

data class HubGlassesStatus(
    val sdkInitialized: Boolean = false,
    val registrationState: RegistrationState = RegistrationState.UNAVAILABLE,
    val sessionState: DeviceSessionState = DeviceSessionState.IDLE,
    val streamState: StreamState = StreamState.STOPPED,
    val discoveredDeviceCount: Int = 0,
    val deviceName: String = "No Meta glasses paired",
    val isDisplayCapable: Boolean = false,
    val batteryLevel: Int? = null,
    val linkState: LinkState = LinkState.DISCONNECTED,
    val compatibility: DeviceCompatibility? = null,
    val donState: DonState = DonState.UNKNOWN,
    val hingeState: HingeState = HingeState.UNKNOWN,
    val cameraPermissionGranted: Boolean = false,
    val isMockMode: Boolean = false,
    val bluetoothAudioDevice: String? = null,
    val isBluetoothAudioConnected: Boolean = false,
    val lastVoiceInvocation: String? = null,
    val lastError: String? = null
) {
    val isRegistered: Boolean
        get() = registrationState == RegistrationState.REGISTERED || isMockMode

    val isConnected: Boolean
        get() = linkState == LinkState.CONNECTED || isMockMode

    val isCameraStreaming: Boolean
        get() = streamState == StreamState.STREAMING || streamState == StreamState.STARTED || isMockMode

    val isWearingGlasses: Boolean
        get() = donState == DonState.DONNED && hingeState != HingeState.CLOSED

    val isExplicitlyDoffed: Boolean
        get() = donState == DonState.DOFFED || hingeState == HingeState.CLOSED
}

/**
 * Unified Meta Wearables DAT 1.1.0 hardware manager shared across ALL applets in Meta Glasses Hub:
 *  - Single Meta AI app registration & Permission.CAMERA approval
 *  - Non-display glasses preference (Ray-Ban Meta / Oakley Meta)
 *  - Shared DeviceSession + on-demand POV Camera stream & photo capture
 *  - Single "Hey Meta, start Glasses Hub" VoiceInvocationsStream listener
 *  - Wear-state telemetry (DonState / HingeState / Battery) with auto-sleep callbacks
 *  - Built-in MockDeviceKit simulator for testing without physical glasses
 */
class HubWearablesManager(
    private val context: Context,
    private val onHeyMetaLaunchRequested: () -> String,
    private val onWearStateChanged: (isDoffed: Boolean) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(HubGlassesStatus())
    val status: StateFlow<HubGlassesStatus> = _status.asStateFlow()

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    private val latestJpegRef = AtomicReference<ByteArray?>(null)
    private val latestBitmapRef = AtomicReference<Bitmap?>(null)
    private val activeDeviceIdRef = AtomicReference<DeviceIdentifier?>(null)

    @Volatile
    private var deviceSession: DeviceSession? = null
    @Volatile
    private var camera: Camera? = null
    @Volatile
    private var voiceStream: VoiceInvocationsStream? = null
    @Volatile
    private var mockGlasses: MockGlasses? = null

    private var deviceMetaJob: Job? = null
    private var sessionWatcherJob: Job? = null
    private var videoCollectJob: Job? = null
    private var streamStateJob: Job? = null
    private var voiceJob: Job? = null
    private var lastReportedDoffed: Boolean = false

    fun initializeSdk() {
        runCatching {
            Wearables.initialize(context.applicationContext)
                .onSuccess {
                    _status.update { it.copy(sdkInitialized = true, lastError = null) }
                    observeWearables()
                }
                .onFailure { err, _ ->
                    _status.update {
                        it.copy(sdkInitialized = false, lastError = "DAT init error: ${err.description}")
                    }
                }
        }.onFailure { err ->
            Log.e(TAG, "Wearables.initialize failed", err)
            _status.update { it.copy(sdkInitialized = false, lastError = err.message) }
        }
    }

    private fun observeWearables() {
        scope.launch {
            runCatching {
                Wearables.registrationState.collectLatest { regState ->
                    _status.update { it.copy(registrationState = regState) }
                    if (regState == RegistrationState.REGISTERED) {
                        refreshCameraPermission()
                    }
                }
            }
        }

        scope.launch {
            runCatching {
                Wearables.devices.collectLatest { deviceIds ->
                    deviceMetaJob?.cancel()
                    _status.update { it.copy(discoveredDeviceCount = deviceIds.size) }

                    if (deviceIds.isEmpty()) {
                        activeDeviceIdRef.set(null)
                        if (!_status.value.isMockMode) {
                            _status.update {
                                it.copy(
                                    deviceName = "No Meta glasses paired",
                                    linkState = LinkState.DISCONNECTED,
                                    donState = DonState.UNKNOWN,
                                    hingeState = HingeState.UNKNOWN,
                                    batteryLevel = null
                                )
                            }
                        }
                        return@collectLatest
                    }

                    val preferredId = pickPreferredNonDisplayDevice(deviceIds)
                    activeDeviceIdRef.set(preferredId)
                    if (preferredId != null) {
                        observeDevice(preferredId)
                        if (deviceSession == null) {
                            startSession(preferredId)
                        }
                    }
                }
            }
        }

        scope.launch {
            runCatching {
                Wearables.registrationErrorStream.collect { error ->
                    _status.update { it.copy(lastError = "Meta registration error: ${error.description}") }
                }
            }
        }
    }

    private fun pickPreferredNonDisplayDevice(ids: Set<DeviceIdentifier>): DeviceIdentifier? {
        if (ids.isEmpty()) return null
        val metadata = Wearables.devicesMetadata
        val connectedNonDisplay = ids.firstOrNull { id ->
            val dev = metadata[id]?.value
            dev != null && dev.linkState == LinkState.CONNECTED && !dev.isDisplayCapable()
        }
        val anyNonDisplay = ids.firstOrNull { id ->
            val dev = metadata[id]?.value
            dev != null && !dev.isDisplayCapable()
        }
        return connectedNonDisplay ?: anyNonDisplay ?: ids.first()
    }

    private fun observeDevice(deviceId: DeviceIdentifier) {
        deviceMetaJob?.cancel()
        val metaFlow = Wearables.devicesMetadata[deviceId] ?: return
        deviceMetaJob = scope.launch {
            metaFlow.collectLatest { device: Device ->
                val isDoffed = device.donState == DonState.DOFFED || device.hingeState == HingeState.CLOSED
                _status.update { prev ->
                    prev.copy(
                        deviceName = device.name.ifBlank { device.deviceType.description },
                        isDisplayCapable = device.isDisplayCapable(),
                        batteryLevel = device.batteryLevel.takeIf { lvl -> lvl in 0..100 },
                        linkState = device.linkState,
                        compatibility = device.compatibility,
                        donState = device.donState,
                        hingeState = device.hingeState
                    )
                }
                if (isDoffed != lastReportedDoffed) {
                    lastReportedDoffed = isDoffed
                    onWearStateChanged(isDoffed)
                }
            }
        }
    }

    fun startRegistration(activity: Activity) {
        _status.update { it.copy(lastError = null) }
        runCatching { Wearables.startRegistration(activity) }
            .onFailure { err ->
                _status.update { it.copy(lastError = "Registration failed: ${err.message}") }
            }
    }

    suspend fun refreshCameraPermission(): Boolean {
        if (_status.value.isMockMode) {
            _status.update { it.copy(cameraPermissionGranted = true) }
            return true
        }
        val granted = runCatching {
            Wearables.checkPermissionStatus(Permission.CAMERA).getOrNull() == PermissionStatus.Granted
        }.getOrDefault(false)
        _status.update { it.copy(cameraPermissionGranted = granted) }
        return granted
    }

    fun onCameraPermissionResult(granted: Boolean, errorMessage: String? = null) {
        _status.update {
            it.copy(
                cameraPermissionGranted = granted,
                lastError = errorMessage ?: if (!granted) "Glasses camera permission denied in Meta AI." else null
            )
        }
    }

    fun startSession(deviceId: DeviceIdentifier? = activeDeviceIdRef.get()) {
        if (deviceSession != null && _status.value.sessionState == DeviceSessionState.STARTED) return
        stopSession()

        val selector = if (deviceId != null) SpecificDeviceSelector(deviceId) else AutoDeviceSelector()
        runCatching {
            Wearables.createSession(selector)
                .onSuccess { session ->
                    deviceSession = session
                    sessionWatcherJob?.cancel()
                    sessionWatcherJob = scope.launch {
                        launch {
                            session.errors.collect { err ->
                                _status.update { it.copy(lastError = "Glasses session: ${err.description}") }
                            }
                        }
                        session.state.collectLatest { st ->
                            _status.update { it.copy(sessionState = st) }
                            if (st == DeviceSessionState.STARTED) {
                                startVoiceInvocations()
                            } else if (st == DeviceSessionState.STOPPED) {
                                _status.update { it.copy(streamState = StreamState.STOPPED) }
                            }
                        }
                    }
                    session.start()
                }
                .onFailure { err, _ ->
                    _status.update { it.copy(lastError = "Session error: ${err.description}") }
                }
        }.onFailure { err ->
            _status.update { it.copy(lastError = err.message) }
        }
    }

    private fun startVoiceInvocations() {
        voiceJob?.cancel()
        runCatching { voiceStream?.close() }
        runCatching {
            val stream = Wearables.startVoiceInvocationsStream(AutoDeviceSelector())
            voiceStream = stream
            voiceJob = scope.launch {
                stream.invocations.collect { invocation ->
                    if (invocation is LaunchApp) {
                        val reply = onHeyMetaLaunchRequested()
                        _status.update { it.copy(lastVoiceInvocation = reply) }
                        runCatching { invocation.responseHandle.sendSuccess(reply) }
                    }
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "VoiceInvocationsStream unavailable: ${err.message}")
        }
    }

    /**
     * Ensures the shared glasses POV camera stream is active (used by Gemini Vision & Keep Groceries).
     */
    suspend fun ensureCameraStreaming(): Boolean = withContext(Dispatchers.IO) {
        if (_status.value.isMockMode) {
            if (latestBitmapRef.get() == null) {
                val mockBmp = FrameCodec.renderMockPovBitmap()
                latestBitmapRef.set(mockBmp)
                _previewBitmap.value = mockBmp
            }
            return@withContext true
        }

        if (_status.value.isCameraStreaming && camera != null) return@withContext true

        val perm = refreshCameraPermission()
        if (!perm) {
            _status.update { it.copy(lastError = "Grant glasses Camera permission in the Hub first.") }
            return@withContext false
        }

        if (deviceSession == null || _status.value.sessionState != DeviceSessionState.STARTED) {
            startSession()
            repeat(15) {
                if (_status.value.sessionState == DeviceSessionState.STARTED) return@repeat
                delay(200L)
            }
        }

        val session = deviceSession ?: return@withContext false
        if (camera == null) {
            attachAndStartCamera(session)
            repeat(15) {
                if (_status.value.isCameraStreaming) return@repeat
                delay(200L)
            }
        }
        _status.value.isCameraStreaming
    }

    private fun attachAndStartCamera(session: DeviceSession) {
        val config = StreamConfiguration(
            videoQuality = VideoQuality.MEDIUM,
            frameRate = 24
        )
        session.addCamera(config).fold(
            onSuccess = { addedCamera ->
                camera = addedCamera
                val stream = addedCamera.stream

                streamStateJob?.cancel()
                streamStateJob = scope.launch {
                    stream.state.collectLatest { st ->
                        _status.update { it.copy(streamState = st) }
                    }
                }

                videoCollectJob?.cancel()
                videoCollectJob = scope.launch(Dispatchers.Default) {
                    stream.videoStream.conflate().collect { frame ->
                        if (frame.isCodecConfig || frame.isCompressed) return@collect
                        val bitmap = FrameCodec.i420BufferToBitmapFast(
                            buffer = frame.buffer,
                            width = frame.width,
                            height = frame.height,
                            maxEdge = 720
                        ) ?: return@collect
                        latestBitmapRef.set(bitmap)
                        _previewBitmap.value = bitmap
                    }
                }

                stream.start().onFailure { err, _ ->
                    _status.update { it.copy(lastError = "Camera stream failed: ${err.description}") }
                }
            },
            onFailure = { err, _ ->
                _status.update { it.copy(lastError = "Unable to attach glasses camera: ${err.description}") }
            }
        )
    }

    fun stopCameraOnly() {
        videoCollectJob?.cancel()
        videoCollectJob = null
        streamStateJob?.cancel()
        streamStateJob = null
        runCatching { camera?.stream?.stop() }
        runCatching { camera?.stop() }
        runCatching { camera?.close() }
        camera = null
        if (!_status.value.isMockMode) {
            _status.update { it.copy(streamState = StreamState.STOPPED) }
        }
    }

    fun getLatestJpegFrame(): ByteArray? {
        val bmp = latestBitmapRef.get()
        if (bmp != null && !bmp.isRecycled) {
            val jpeg = runCatching { FrameCodec.bitmapToJpeg(bmp, maxEdge = 768, jpegQuality = 76) }.getOrNull()
            if (jpeg != null) {
                latestJpegRef.set(jpeg)
                return jpeg
            }
        }
        return latestJpegRef.get()
    }

    suspend fun capturePhotoOrLatestFrame(): Result<CapturedGlassesFrame> = withContext(Dispatchers.IO) {
        val activeStream = camera?.stream
        if (activeStream != null && _status.value.isCameraStreaming && !_status.value.isMockMode) {
            val captured = runCatching { activeStream.capturePhoto() }.getOrNull()?.getOrNull()
            when (captured) {
                is PhotoData.Bitmap -> {
                    val (jpeg, scaled) = FrameCodec.downscaleBitmapToJpeg(captured.bitmap)
                    latestJpegRef.set(jpeg)
                    return@withContext Result.success(CapturedGlassesFrame(jpegBytes = jpeg, bitmap = scaled))
                }
                is PhotoData.HEIC -> {
                    val dup = captured.data.duplicate()
                    dup.rewind()
                    val heicBytes = ByteArray(dup.remaining())
                    dup.get(heicBytes)
                    val decoded = BitmapFactory.decodeByteArray(heicBytes, 0, heicBytes.size)
                    if (decoded != null) {
                        val (jpeg, scaled) = FrameCodec.downscaleBitmapToJpeg(decoded)
                        if (scaled != decoded) decoded.recycle()
                        latestJpegRef.set(jpeg)
                        return@withContext Result.success(CapturedGlassesFrame(jpegBytes = jpeg, bitmap = scaled))
                    }
                    return@withContext Result.success(
                        CapturedGlassesFrame(jpegBytes = heicBytes, mimeType = "image/heic")
                    )
                }
                null -> Unit
            }
        }

        val fallbackJpeg = getLatestJpegFrame()
        if (fallbackJpeg != null) {
            return@withContext Result.success(
                CapturedGlassesFrame(
                    jpegBytes = fallbackJpeg,
                    bitmap = latestBitmapRef.get(),
                    isSimulated = _status.value.isMockMode
                )
            )
        }

        if (_status.value.isMockMode) {
            val mockBmp = FrameCodec.renderMockPovBitmap()
            val jpeg = FrameCodec.bitmapToJpeg(mockBmp)
            latestBitmapRef.set(mockBmp)
            latestJpegRef.set(jpeg)
            _previewBitmap.value = mockBmp
            return@withContext Result.success(
                CapturedGlassesFrame(jpegBytes = jpeg, bitmap = mockBmp, isSimulated = true)
            )
        }

        Result.failure(
            IllegalStateException("Glasses camera isn't active yet. Connect your Meta glasses or enable Mock Glasses.")
        )
    }

    fun toggleMockRayBanMeta(enable: Boolean) {
        if (!enable) {
            runCatching {
                val kit = MockDeviceKit.getInstance(context.applicationContext)
                mockGlasses?.let { kit.unpairDevice(it) }
                mockGlasses = null
                if (kit.isEnabled) kit.disable()
            }
            stopSession()
            _previewBitmap.value = null
            latestBitmapRef.set(null)
            latestJpegRef.set(null)
            _status.update {
                it.copy(
                    isMockMode = false,
                    deviceName = "No Meta glasses paired",
                    linkState = LinkState.DISCONNECTED,
                    donState = DonState.UNKNOWN,
                    hingeState = HingeState.UNKNOWN,
                    batteryLevel = null,
                    streamState = StreamState.STOPPED
                )
            }
            return
        }

        runCatching {
            val kit = MockDeviceKit.getInstance(context.applicationContext)
            if (!kit.isEnabled) {
                kit.enable(
                    MockDeviceKitConfig(
                        initiallyRegistered = true,
                        initialPermissionsGranted = true
                    )
                )
            }
            kit.pairGlasses(GlassesModel.RAYBAN_META).onSuccess { glasses ->
                mockGlasses = glasses
                glasses.powerOn()
                glasses.unfold()
                glasses.don()
                glasses.setBatteryLevel(88)
                glasses.setChargingState(ChargingState.NOT_CHARGING)
            }
        }.onFailure { err ->
            Log.i(TAG, "MockDeviceKit fallback active: ${err.message}")
        }

        val mockBmp = FrameCodec.renderMockPovBitmap()
        latestBitmapRef.set(mockBmp)
        _previewBitmap.value = mockBmp
        lastReportedDoffed = false

        _status.update {
            it.copy(
                isMockMode = true,
                registrationState = RegistrationState.REGISTERED,
                cameraPermissionGranted = true,
                deviceName = "Ray-Ban Meta (Mock)",
                isDisplayCapable = false,
                linkState = LinkState.CONNECTED,
                donState = DonState.DONNED,
                hingeState = HingeState.OPEN,
                batteryLevel = 88,
                streamState = StreamState.STREAMING,
                lastError = null
            )
        }
    }

    fun toggleMockWearState() {
        if (!_status.value.isMockMode) return
        val currentlyDoffed = _status.value.isExplicitlyDoffed
        if (currentlyDoffed) {
            runCatching {
                mockGlasses?.unfold()
                mockGlasses?.don()
            }
            _status.update { it.copy(donState = DonState.DONNED, hingeState = HingeState.OPEN) }
            lastReportedDoffed = false
            onWearStateChanged(false)
        } else {
            runCatching { mockGlasses?.doff() }
            _status.update { it.copy(donState = DonState.DOFFED) }
            lastReportedDoffed = true
            onWearStateChanged(true)
        }
    }

    fun updateBluetoothAudioInfo(deviceName: String?, isConnected: Boolean) {
        _status.update {
            it.copy(
                bluetoothAudioDevice = deviceName,
                isBluetoothAudioConnected = isConnected
            )
        }
    }

    fun stopSession() {
        stopCameraOnly()
        voiceJob?.cancel()
        voiceJob = null
        runCatching { voiceStream?.close() }
        voiceStream = null
        sessionWatcherJob?.cancel()
        sessionWatcherJob = null
        runCatching { deviceSession?.stop() }
        deviceSession = null
        _status.update { it.copy(sessionState = DeviceSessionState.STOPPED) }
    }

    fun release() {
        stopSession()
        deviceMetaJob?.cancel()
    }

    companion object {
        private const val TAG = "HubWearablesMgr"
    }
}
