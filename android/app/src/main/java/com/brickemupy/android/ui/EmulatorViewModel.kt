package com.brickemupy.android.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.brickemupy.android.data.AppPreferencesState
import com.brickemupy.android.data.CustomTamaSession
import com.brickemupy.android.data.DeviceShellOption
import com.brickemupy.android.data.GameRepository
import com.brickemupy.android.data.MissingRomException
import com.brickemupy.android.data.SettingsStore
import com.brickemupy.android.emulation.AttentionCallDetector
import com.brickemupy.android.emulation.AudioEngine
import com.brickemupy.android.util.EmugotchiKeepAliveService
import com.brickemupy.android.emulation.EmulatorBridge
import com.brickemupy.android.emulation.EmulatorCallbacks
import com.brickemupy.android.emulation.TamaColorCallbacks
import com.brickemupy.android.emulation.TamaColorSession
import com.brickemupy.android.model.BrickGameEntry
import com.brickemupy.android.model.ButtonOverlaySpec
import com.brickemupy.android.model.GameControlProfile
import com.brickemupy.android.model.GlobalControlSettings
import com.brickemupy.android.model.HapticStrength
import com.brickemupy.android.model.LcdStyleConfig
import com.brickemupy.android.renderer.BrickHandheldView
import com.brickemupy.android.renderer.BrickSvgScene
import android.hardware.usb.UsbDevice
import com.brickemupy.android.BuildConfig
import com.brickemupy.android.cores.capybara.CapybaraColorCore
import com.brickemupy.android.cores.mods.TamaModsManager
import com.brickemupy.android.cores.nijiiro.MeetsBleGattServer
import com.brickemupy.android.cores.nijiiro.MeetsBleUiState
import com.brickemupy.android.cores.nijiiro.NijiiroColorCore
import com.brickemupy.android.irda.UsbIrdaDeviceInfo
import com.brickemupy.android.irda.UsbIrdaManager
import com.brickemupy.android.irda.UsbIrdaState
import com.brickemupy.android.multiplayer.DiscoveredPeer
import com.brickemupy.android.multiplayer.EmbeddedRelayServer
import com.brickemupy.android.multiplayer.EmbeddedRelayUiState
import com.brickemupy.android.multiplayer.EmugotchiLinkProtocol
import com.brickemupy.android.multiplayer.LanLinkTransport
import com.brickemupy.android.multiplayer.RemoteLinkManager
import com.brickemupy.android.multiplayer.RemoteLinkUiState
import com.brickemupy.android.uart.UsbSerialUartManager
import com.brickemupy.android.uart.UsbUartUiState
import com.brickemupy.android.util.AppUpdateManager
import com.brickemupy.android.util.AppUpdateUiState
import com.brickemupy.android.util.PhoneAttentionNotifier
import com.brickemupy.android.util.PixCameraFeedController
import com.brickemupy.android.wearsync.PairedWatchInfo
import com.brickemupy.android.wearsync.PhoneWearMirrorHub
import com.brickemupy.android.wearsync.PhoneWearMirrorService
import com.brickemupy.android.wearsync.PhoneWearSyncBus
import com.brickemupy.android.wearsync.WearSyncManager
import com.brickemupy.android.widget.BrickWidgetLiveService
import com.brickemupy.android.widget.BrickWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID

enum class AppDestination(val label: String) {
    PLAY("Play"),
    LIBRARY("Library"),
    COLORS("LCD"),
    CONTROLS("Controls")
}

data class MissingRomUiPrompt(
    val entry: BrickGameEntry,
    val expectedFileName: String
)

data class WearVersionMismatchPrompt(
    val watchNodeId: String,
    val watchName: String,
    val watchVersionName: String,
    val watchVersionCode: Int,
    val phoneVersionName: String,
    val phoneVersionCode: Int
)

data class EmulatorUiState(
    val destination: AppDestination = AppDestination.PLAY,
    val catalog: List<BrickGameEntry> = emptyList(),
    val activeGame: BrickGameEntry? = null,
    val activeScene: BrickSvgScene? = null,
    val isLoadingGame: Boolean = true,
    val loadingStatusText: String = "Powering up handheld…",
    val isPaused: Boolean = false,
    val isStopped: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val missingRomPrompt: MissingRomUiPrompt? = null,
    val isEditingOverlay: Boolean = false,
    val selectedEditButtonId: String? = null,
    val capturingKeyForButtonId: String? = null,
    val showQuickLcdSheet: Boolean = false,
    val pressedButtonIds: Set<String> = emptySet(),
    val clockSyncSupported: Boolean = false,
    val pairedWatches: List<PairedWatchInfo> = emptyList(),
    val isSyncingToWatch: Boolean = false,
    val wearVersionMismatch: WearVersionMismatchPrompt? = null,
    val availableShells: List<DeviceShellOption> = emptyList(),
    val activeShellSpec: String = "",
    val activeVdpName: String? = null,
    val availableTamaGoFigures: List<File> = emptyList(),
    val active4uNfcName: String? = null,
    val active4uTouchSpot: Boolean = false,
    val linkedPeerGame: BrickGameEntry? = null,
    val linkedPeerScene: BrickSvgScene? = null,
    val linkedPeerPaused: Boolean = false,
    val remoteLinkState: RemoteLinkUiState = RemoteLinkUiState(),
    val embeddedRelayState: EmbeddedRelayUiState = EmbeddedRelayUiState(),
    val meetsBleState: MeetsBleUiState = MeetsBleUiState(),
    val usbUartState: UsbUartUiState = UsbUartUiState(),
    val availableMods: List<TamaModsManager.ModCatalogEntry> = emptyList(),
    val ezgotchiPoints: TamaModsManager.PointsSnapshot? = null,
    val ezgotchiSupported: Boolean = false,
    val tapToPetSupported: Boolean = false,
    val tapToPetEnabled: Boolean = false,
    val tmodSupported: Boolean = false,
    val pixCameraLive: Boolean = false,
    val pixCameraPermissionGranted: Boolean = false,
    val pixCameraStatus: String? = null,
    val pixUseFrontCamera: Boolean = false,
    val pixHasMultipleCameras: Boolean = false,
    val usbIrdaState: UsbIrdaState = UsbIrdaState(),
    val appUpdate: AppUpdateUiState = AppUpdateUiState(currentVersion = BuildConfig.VERSION_NAME),
    val prefsLoaded: Boolean = false,
    val romPackDownloadInProgress: Boolean = false,
    val romPackDownloadPercent: Int = 0,
    val romPackDownloadStatus: String = "",
    val prefs: AppPreferencesState = AppPreferencesState()
) {
    val activeControlProfile: GameControlProfile?
        get() = activeGame?.let { g ->
            prefs.profileFor(g.id, g.buttons.map { it.name })
        }

    val activeLcdStyle: LcdStyleConfig
        get() = prefs.lcdStyleFor(activeGame?.id)
}

class EmulatorViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsStore = SettingsStore(appContext)
    private val repository = GameRepository(appContext)
    private val bridge = EmulatorBridge(appContext)
    private val colorSession = TamaColorSession()
    private val peerBridge = EmulatorBridge(appContext)
    private val peerColorSession = TamaColorSession()
    private val audioEngine = AudioEngine()
    private val wearSyncManager = WearSyncManager(appContext)
    private val sessionMutex = Mutex()

    private val _uiState = MutableStateFlow(EmulatorUiState())
    val uiState: StateFlow<EmulatorUiState> = _uiState.asStateFlow()

    private val pixCameraController = PixCameraFeedController(
        context = appContext,
        onYuyvFrame = { yuyv ->
            if (isColorSessionActive) {
                colorSession.updateCameraFrameYuyv(yuyv)
            }
        },
        onStatusChanged = { live, msg ->
            _uiState.update { it.copy(pixCameraLive = live, pixCameraStatus = msg) }
        }
    )

    private val usbIrdaManager: UsbIrdaManager = UsbIrdaManager(
        context = appContext,
        onStateChanged = { st ->
            _uiState.update { it.copy(usbIrdaState = st) }
            if (st.connectedDevice != null) {
                if (isColorSessionActive) {
                    colorSession.setExternalIrBridge(usbIrdaManager)
                } else {
                    bridge.setExternalIrBridge(usbIrdaManager)
                }
            }
        },
        onHardwareIrUartRx = { bytes ->
            if (isColorSessionActive) {
                colorSession.deliverExternalIrUartBytes(bytes)
            } else {
                bridge.deliverExternalIrBytes(bytes)
            }
        },
        onHardwareIrEnvelopeRx = { gapUs, markUs ->
            if (isColorSessionActive) {
                colorSession.deliverExternalIrEnvelope(gapUs, markUs)
            }
        }
    )

    private val remoteLinkManager: RemoteLinkManager = RemoteLinkManager(
        context = appContext,
        localHelloProvider = {
            val g = _uiState.value.activeGame ?: return@RemoteLinkManager null
            EmugotchiLinkProtocol.HelloInfo(
                modelId = g.id,
                displayName = g.displayName,
                core = g.core,
                colorDeviceKey = g.linkProtocolKey ?: g.colorDeviceKeyOverride ?: "",
                deviceName = LanLinkTransport.localDeviceLabel(),
                appVersion = BuildConfig.VERSION_NAME
            )
        },
        compatibilityChecker = { peerHello ->
            val active = _uiState.value.activeGame
            if (active == null || !active.supportsLinking) {
                false to "Current handheld does not support linking."
            } else {
                val catalogPeer = _uiState.value.catalog.firstOrNull { it.id == peerHello.modelId }
                    ?: _uiState.value.catalog.firstOrNull {
                        it.core.equals(peerHello.core, ignoreCase = true) &&
                            (peerHello.colorDeviceKey.isBlank() ||
                                (it.linkProtocolKey ?: it.colorDeviceKeyOverride ?: "").equals(peerHello.colorDeviceKey, ignoreCase = true))
                    }
                val compatible = if (catalogPeer != null) {
                    active.canLinkWith(catalogPeer)
                } else {
                    active.core.equals(peerHello.core, ignoreCase = true)
                }
                if (compatible) {
                    true to "Linked with ${peerHello.deviceName} (${peerHello.displayName})"
                } else {
                    false to "Incompatible handhelds: ${active.displayName} cannot link with ${peerHello.displayName}."
                }
            }
        },
        onDeliverColorIrUart = { bytes ->
            if (isColorSessionActive) colorSession.deliverExternalIrUartBytes(bytes)
        },
        onDeliverColorGpioIr = { bytes ->
            if (isColorSessionActive) colorSession.deliverRemoteGpioIrBytes(bytes)
        },
        onDeliverColorNfc = { bytes ->
            if (isColorSessionActive) colorSession.sendNfcPayload(bytes)
        },
        onDeliverColorUartRaw = { bytes ->
            if (isColorSessionActive) colorSession.deliverRemoteUartBytes(bytes)
        },
        onDeliverClassicIr = { bytes ->
            if (!isColorSessionActive) bridge.deliverExternalIrBytes(bytes)
        },
        onDeliverClassicPin = { level ->
            if (!isColorSessionActive) bridge.deliverRemotePinState(level)
        },
        onRemoteNfcTouchTriggered = {
            if (isColorSessionActive) {
                viewModelScope.launch(Dispatchers.IO) {
                    colorSession.setNfcTouch(true)
                    delay(380L)
                    colorSession.setNfcTouch(false)
                }
            }
        },
        onPeerAttachedStateChanged = { attached ->
            if (attached) {
                if (isColorSessionActive) {
                    colorSession.setRemoteLinkPeer(remoteLinkManager.remoteColorPeer)
                } else {
                    bridge.setRemoteLinkPeer(remoteLinkManager.remoteClassicPeer)
                }
            } else {
                // Only detach if no local dual-screen peer is active
                if (_uiState.value.linkedPeerGame == null) {
                    if (isColorSessionActive) {
                        colorSession.setRemoteLinkPeer(null)
                    } else {
                        bridge.setRemoteLinkPeer(null)
                    }
                }
            }
        },
        onDeliverColorSoundLink = { bytes ->
            if (isColorSessionActive) colorSession.deliverRemoteSoundLinkTones(bytes)
        }
    )

    private val embeddedRelayServer = EmbeddedRelayServer()
    private val meetsBleServer = MeetsBleGattServer(appContext)
    private val usbSerialUartManager = UsbSerialUartManager(appContext) { rxBytes ->
        if (isColorSessionActive) {
            colorSession.deliverRemoteUartBytes(rxBytes)
        }
    }
    private val appliedTmodBackups = LinkedHashMap<String, TamaModsManager.AppliedModBackup>()

    private val attentionDetector = AttentionCallDetector { reason ->
        val active = _uiState.value.activeGame ?: return@AttentionCallDetector
        if (_uiState.value.prefs.attentionCallNotifications) {
            PhoneAttentionNotifier.notifyAttentionCall(
                context = appContext,
                gameId = active.id,
                deviceName = active.displayName,
                detail = reason
            )
        }
    }

    private var handheldViewRef: WeakReference<BrickHandheldView>? = null
    private var peerHandheldViewRef: WeakReference<BrickHandheldView>? = null
    private val activeHardwareKeys = mutableSetOf<Int>()
    @Volatile
    private var isColorSessionActive: Boolean = false
    @Volatile
    private var isPeerColorSessionActive: Boolean = false
    @Volatile
    private var lastVramPersistMs: Long = 0L
    @Volatile
    private var lastColorWearPushMs: Long = 0L
    @Volatile
    private var lastPixCamCheckMs: Long = 0L
    @Volatile
    private var pixCameraAutoEnabled: Boolean = true
    @Volatile
    private var latestVramBytes: ByteArray? = null
    private var pendingWidgetLaunchGameId: String? = null

    private fun exportCurrentStateBytes(): ByteArray? =
        if (isColorSessionActive) colorSession.exportStateBytes() else bridge.exportStateBytes()

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    init {
        com.brickemupy.android.cores.t7.T7SvgOverlay.init(appContext)
        audioEngine.start()
        usbIrdaManager.register()
        viewModelScope.launch {
            remoteLinkManager.state.collect { rState ->
                _uiState.update { it.copy(remoteLinkState = rState) }
            }
        }
        viewModelScope.launch {
            embeddedRelayServer.state.collect { srvState ->
                _uiState.update { it.copy(embeddedRelayState = srvState) }
            }
        }
        viewModelScope.launch {
            meetsBleServer.state.collect { bleState ->
                _uiState.update { it.copy(meetsBleState = bleState) }
            }
        }
        viewModelScope.launch {
            usbSerialUartManager.state.collect { uartState ->
                _uiState.update { it.copy(usbUartState = uartState) }
            }
        }
        _uiState.update {
            it.copy(
                pixCameraPermissionGranted = pixCameraController.hasCameraPermission(),
                pixUseFrontCamera = pixCameraController.preferFrontCamera,
                pixHasMultipleCameras = pixCameraController.hasMultipleCameras(),
                usbIrdaState = usbIrdaManager.currentState
            )
        }
        // Silently check GitHub apk-releases for a newer Emugotchi APK on every app launch
        checkForAppUpdates(silent = true)
        // Check connected Wear OS companion app version on every app launch
        checkWearCompanionVersion()

        viewModelScope.launch {
            PhoneWearSyncBus.wearVersionReported.collect { (nodeId, watchCode, watchNameVer) ->
                val phoneCode = BuildConfig.VERSION_CODE
                val phoneName = BuildConfig.VERSION_NAME
                if (watchCode != phoneCode || watchNameVer != phoneName) {
                    val watches = _uiState.value.pairedWatches.ifEmpty { wearSyncManager.queryPairedWatches() }
                    val watchLabel = watches.firstOrNull { it.nodeId == nodeId }?.displayName ?: "Paired Wear OS Watch"
                    _uiState.update {
                        it.copy(
                            wearVersionMismatch = WearVersionMismatchPrompt(
                                watchNodeId = nodeId,
                                watchName = watchLabel,
                                watchVersionName = watchNameVer,
                                watchVersionCode = watchCode,
                                phoneVersionName = phoneName,
                                phoneVersionCode = phoneCode
                            )
                        )
                    }
                } else {
                    _uiState.update { it.copy(wearVersionMismatch = null) }
                }
            }
        }

        viewModelScope.launch {
            settingsStore.stateFlow.collect { prefs ->
                audioEngine.setMuted(prefs.audioMuted)
                audioEngine.setVolume(prefs.audioVolume)
                attentionDetector.setEnabled(prefs.attentionCallNotifications)
                val active = _uiState.value.activeGame
                if (active != null && active.isMonochromeT7 && isColorSessionActive) {
                    val st = prefs.lcdStyleFor(active.id)
                    colorSession.setLcdPalette(st.activePixelColor.toInt(), st.reflectorColor.toInt())
                }
                _uiState.update { it.copy(prefs = prefs, prefsLoaded = true) }
            }
        }

        // Listen for Watch Mirror Mode device switches: automatically kill running ROM & switch on phone!
        viewModelScope.launch {
            PhoneWearSyncBus.switchGameRequested.collect { (gameId, _) ->
                val cat = _uiState.value.catalog.ifEmpty {
                    repository.loadCatalog(_uiState.value.prefs).also { loaded ->
                        _uiState.update { it.copy(catalog = loaded) }
                    }
                }
                val target = cat.firstOrNull { it.id == gameId && it.isPlayable }
                if (target != null && (_uiState.value.activeGame?.id != target.id || _uiState.value.isStopped)) {
                    loadGame(target)
                }
            }
        }

        // Listen for live sync pull requests from paired Wear OS watches
        viewModelScope.launch {
            PhoneWearSyncBus.watchRequestedSync.collect { nodeId ->
                val cur = _uiState.value.activeGame ?: return@collect
                if (cur.isPlayable) {
                    val state = withContext(Dispatchers.IO) { exportCurrentStateBytes() }
                    wearSyncManager.syncGameToWatches(cur, _uiState.value.prefs, repository, state, targetNodeId = nodeId)
                    wearSyncManager.pushPlayableCatalog(
                        _uiState.value.catalog.filter { it.isPlayable },
                        targetNodeId = nodeId
                    )
                }
            }
        }

        // Real-time Phone <-> Watch Live Mirror: handle instant remote button inputs & combos from watch
        PhoneWearMirrorHub.registerForegroundInputHandler { cmd ->
            when {
                cmd.startsWith("P:") -> pressButtonFromWatch(cmd.removePrefix("P:"))
                cmd.startsWith("R:") -> releaseButtonFromWatch(cmd.removePrefix("R:"))
                cmd.startsWith("PULSE:") -> {
                    val btn = cmd.removePrefix("PULSE:")
                    viewModelScope.launch {
                        pressButtonFromWatch(btn)
                        delay(130L)
                        releaseButtonFromWatch(btn)
                    }
                }
                cmd.startsWith("BURST:") -> {
                    val btn = cmd.removePrefix("BURST:")
                    viewModelScope.launch {
                        repeat(3) {
                            pressButtonFromWatch(btn)
                            delay(65L)
                            releaseButtonFromWatch(btn)
                            delay(65L)
                        }
                    }
                }
                cmd.startsWith("COMBO:") -> {
                    val btns = cmd.removePrefix("COMBO:").split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (btns.isNotEmpty()) {
                        viewModelScope.launch {
                            btns.forEach { pressButtonFromWatch(it) }
                            delay(165L)
                            btns.forEach { releaseButtonFromWatch(it) }
                        }
                    }
                }
                cmd.startsWith("TOUCH:") -> {
                    val mask = cmd.removePrefix("TOUCH:").trim().toIntOrNull() ?: 0
                    PhoneWearMirrorHub.setAudioRoutedToWatch(true)
                    setSmartTouchMask(mask and 0xF)
                }
                cmd == "DIAL:UP" -> triggerDialZoomStep(+1)
                cmd == "DIAL:DOWN" -> triggerDialZoomStep(-1)
                cmd == "DIAL:STEP_UP" -> {
                    PhoneWearMirrorHub.setAudioRoutedToWatch(true)
                    colorSession.triggerDialSingleClick(+1)
                }
                cmd == "DIAL:STEP_DOWN" -> {
                    PhoneWearMirrorHub.setAudioRoutedToWatch(true)
                    colorSession.triggerDialSingleClick(-1)
                }
                cmd == "DIAL:LONGPRESS" -> {
                    viewModelScope.launch {
                        pressButtonFromWatch("btnDialPress")
                        delay(1_800L)
                        releaseButtonFromWatch("btnDialPress")
                    }
                }
                cmd == "RESET" -> {
                    PhoneWearMirrorHub.setAudioRoutedToWatch(true)
                    audioEngine.reset()
                    resetEmulation()
                    PhoneWearMirrorHub.broadcastAudioReset(appContext)
                }
                cmd == "CLOCK" -> syncClockNow()
            }
        }

        // When a watch starts Live Mirroring while the phone app is open, push active handheld SVG + catalog + live VRAM
        viewModelScope.launch {
            PhoneWearSyncBus.mirrorStarted.collect { nodeId ->
                audioEngine.reset()
                val cur = _uiState.value.activeGame ?: return@collect
                if (cur.isPlayable) {
                    val state = withContext(Dispatchers.IO) { exportCurrentStateBytes() }
                    wearSyncManager.syncGameToWatches(cur, _uiState.value.prefs, repository, state, targetNodeId = nodeId)
                    wearSyncManager.pushPlayableCatalog(
                        _uiState.value.catalog.filter { it.isPlayable },
                        targetNodeId = nodeId
                    )
                    if (isColorSessionActive) {
                        PhoneWearMirrorHub.getLastKnownColorFrame()?.let {
                            PhoneWearMirrorHub.broadcastColorFrame(appContext, it, force = true, gameId = cur.id)
                        }
                    } else {
                        latestVramBytes?.let { PhoneWearMirrorHub.broadcastVram(appContext, it, force = true, gameId = cur.id) }
                    }
                }
            }
        }

        viewModelScope.launch {
            val initialPrefs = settingsStore.stateFlow.first()
            _uiState.update { it.copy(prefs = initialPrefs) }
            val catalog = repository.loadCatalog(initialPrefs)
            _uiState.update { it.copy(catalog = catalog) }

            val requestedId = pendingWidgetLaunchGameId
            pendingWidgetLaunchGameId = null
            val startGame = (requestedId?.let { id -> catalog.firstOrNull { it.id == id && it.isPlayable } })
                ?: catalog.firstOrNull { it.id == initialPrefs.lastGameId && it.isPlayable }
                ?: catalog.firstOrNull { it.fileName.equals("E23PlusMarkII96in1.brick", ignoreCase = true) && it.isPlayable }
                ?: catalog.firstOrNull { it.isPlayable }
                ?: catalog.firstOrNull()

            if (startGame != null) {
                loadGame(startGame)
            } else {
                _uiState.update {
                    it.copy(isLoadingGame = false, errorMessage = "No .brick game files found.")
                }
            }
            refreshPairedWatches()
        }
    }

    fun openGameById(gameId: String) {
        val match = _uiState.value.catalog.firstOrNull { it.id == gameId }
        if (match != null) {
            if (_uiState.value.activeGame?.id != match.id || _uiState.value.isStopped) {
                loadGame(match)
            } else {
                navigateTo(AppDestination.PLAY)
            }
        } else {
            pendingWidgetLaunchGameId = gameId
        }
    }

    fun attachHandheldView(view: BrickHandheldView?) {
        handheldViewRef = if (view != null) WeakReference(view) else null
    }

    fun attachPeerHandheldView(view: BrickHandheldView?) {
        peerHandheldViewRef = if (view != null) WeakReference(view) else null
    }

    fun navigateTo(dest: AppDestination) {
        _uiState.update {
            it.copy(
                destination = dest,
                isEditingOverlay = if (dest != AppDestination.PLAY) false else it.isEditingOverlay
            )
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun setShowQuickLcdSheet(show: Boolean) {
        _uiState.update { it.copy(showQuickLcdSheet = show) }
    }

    fun resetViewport() {
        handheldViewRef?.get()?.resetViewport()
    }

    private fun stopLinkedPeerInternal() {
        val peer = _uiState.value.linkedPeerGame
        val active = _uiState.value.activeGame
        runCatching { colorSession.setLinkPeer(null) }
        runCatching { bridge.setLinkPeer(null) }
        if (peer != null) {
            val peerSaveId = if (active != null && active.id == peer.id) "${peer.id}_peer2" else peer.id
            val peerBytes = if (isPeerColorSessionActive) peerColorSession.exportStateBytes() else peerBridge.exportStateBytes()
            peerBytes?.let { repository.saveStateBytes(peerSaveId, it) }
        }
        peerColorSession.stop()
        peerBridge.stopSession()
        isPeerColorSessionActive = false
        peerHandheldViewRef?.get()?.clearColorFrame()
    }

    fun loadGame(entry: BrickGameEntry) {
        viewModelScope.launch {
            sessionMutex.withLock {
                val prevGame = _uiState.value.activeGame
                val wasStopped = _uiState.value.isStopped
                _uiState.update {
                    it.copy(
                        destination = AppDestination.PLAY,
                        isLoadingGame = true,
                        loadingStatusText = if (entry.isParadiseTama) {
                            "Loading ${entry.displayName}…"
                        } else {
                            "Powering up ${entry.displayName}…"
                        },
                        isPaused = false,
                        isStopped = false,
                        errorMessage = null,
                        missingRomPrompt = null,
                        pressedButtonIds = emptySet(),
                        isEditingOverlay = false,
                        linkedPeerGame = null,
                        linkedPeerScene = null
                    )
                }

                // Automatically save & completely kill any linked peer + currently running ROM before launching the new one!
                withContext(Dispatchers.IO) {
                    pixCameraController.stop()
                    PhoneWearMirrorService.stopMirror(appContext)
                    stopLinkedPeerInternal()
                    if (prevGame != null && !wasStopped) {
                        exportCurrentStateBytes()?.let { repository.saveStateBytes(prevGame.id, it) }
                        latestVramBytes?.let { repository.saveVramSnapshot(prevGame.id, it) }
                    }
                    colorSession.stop()
                    bridge.stopSession()
                    isColorSessionActive = false
                    audioEngine.reset()
                    PhoneWearMirrorHub.broadcastAudioReset(appContext)
                    PhoneWearMirrorHub.clearLastKnownVram()
                    latestVramBytes = null
                }
                handheldViewRef?.get()?.clearColorFrame()

                val prefs = _uiState.value.prefs
                try {
                    val prepared = repository.prepareSession(entry, prefs)
                    val savedState = withContext(Dispatchers.IO) { repository.loadStateBytes(entry.id) }
                    val shells = repository.listShellOptionsForGame(entry)
                    val activeShellSpec = prefs.deviceShellOverrides[entry.id] ?: ""
                    val vdpFiles = if (entry.isPsTama || entry.isTamaGoTama || entry.isTouchScreenTama) {
                        prefs.vdpPathsFor(entry.id).map { File(it) }.filter { it.exists() && it.length() > 0L }
                    } else emptyList()
                    val vdpByteList = vdpFiles.mapNotNull { f ->
                        withContext(Dispatchers.IO) { runCatching { f.readBytes() }.getOrNull() }
                    }
                    val activeVdpName = if (entry.isTamaGoTama || entry.isTouchScreenTama) {
                        vdpFiles.firstOrNull()?.nameWithoutExtension
                    } else {
                        formatVdpSummary(vdpFiles)
                    }
                    val tamaGoFigures = if (entry.isTamaGoTama) {
                        withContext(Dispatchers.IO) { repository.listTamaGoFigures() }
                    } else emptyList()

                    appliedTmodBackups.clear()
                    attentionDetector.resetForSession(
                        prepared.svgScene,
                        hasDedicatedAttentionIcon = !entry.usesFramebufferEngine
                    )

                    _uiState.update {
                        it.copy(
                            activeGame = entry,
                            activeScene = prepared.svgScene,
                            availableShells = shells,
                            activeShellSpec = activeShellSpec,
                            activeVdpName = activeVdpName,
                            availableTamaGoFigures = tamaGoFigures,
                            isLoadingGame = entry.isParadiseTama, // keep spinner visible during Paradise key search
                            isPaused = false,
                            isStopped = false,
                            errorMessage = null,
                            missingRomPrompt = null
                        )
                    }
                    settingsStore.setLastGameId(entry.id)

                    // Start 100% pure-Kotlin Framebuffer Tamagotchi core OR Classic SVG core
                    val clockSupported = withContext(Dispatchers.IO) {
                        if (entry.usesFramebufferEngine) {
                            val devKey = prepared.colorDeviceKey ?: "idl"
                            val romPath = prepared.resolvedRomPath
                                ?: throw MissingRomException(entry, entry.romPathRaw?.substringAfterLast('/') ?: "${entry.displayName}.bin")
                            val savPath = prepared.colorSavePath ?: ""
                            val started = colorSession.start(
                                deviceKey = devKey,
                                romPath = romPath,
                                savPath = savPath,
                                initialStateBytes = savedState,
                                autoSync = prefs.autoSyncClock,
                                cb = createColorCallbacks(entry.id),
                                initialVdpBytes = vdpByteList.firstOrNull(),
                                initialStayAwake = prefs.keepColorDisplayAwake,
                                onProgress = { pct, msg ->
                                    _uiState.update { st ->
                                        st.copy(
                                            isLoadingGame = true,
                                            loadingStatusText = if (pct in 1..99) "$msg ($pct%)" else msg
                                        )
                                    }
                                },
                                biosPath = prepared.resolvedBiosPath
                            )
                            isColorSessionActive = started
                            if (started) {
                                // Attach any additional multi-part VDP files cumulatively
                                for (idx in 1 until vdpByteList.size) {
                                    colorSession.attachVdp(vdpByteList[idx])
                                }
                                colorSession.setSpeed(prefs.emulationSpeed)
                                colorSession.setExternalIrBridge(usbIrdaManager)
                                // Wire MyMeets / Mixing Meets BLE module if enabled & running Meets/ON/Some
                                (colorSession.getActiveCore() as? NijiiroColorCore)?.let { nij ->
                                    nij.attachBleModule(if (meetsBleServer.state.value.enabled) meetsBleServer.module else null)
                                }
                                // Wire real hardware USB-UART bridge for Paradise & My Lab
                                (colorSession.getActiveCore() as? CapybaraColorCore)?.let { capy ->
                                    capy.setExternalUartBridge(usbSerialUartManager)
                                }
                                if (remoteLinkManager.state.value.isConnected) {
                                    colorSession.setRemoteLinkPeer(remoteLinkManager.remoteColorPeer)
                                }
                                usbIrdaManager.setActiveDeviceProtocol(entry.linkProtocolKey)
                            }
                            started // All Color Tamagotchis (S1C33, ON/Meets, Paradise) have hardware RTC!
                        } else {
                            isColorSessionActive = false
                            val supported = bridge.startSession(
                                configJson = prepared.resolvedConfigJson,
                                callbacks = createEmulatorCallbacks(entry.id),
                                autoSyncClock = prefs.autoSyncClock,
                                initialStateBytes = savedState
                            )
                            bridge.setSpeed(prefs.emulationSpeed)
                            bridge.setExternalIrBridge(usbIrdaManager)
                            if (remoteLinkManager.state.value.isConnected) {
                                bridge.setRemoteLinkPeer(remoteLinkManager.remoteClassicPeer)
                            }
                            usbIrdaManager.setActiveDeviceProtocol(entry.linkProtocolKey)
                            supported
                        }
                    }
                    _uiState.update {
                        it.copy(
                            clockSyncSupported = clockSupported,
                            isLoadingGame = false,
                            loadingStatusText = "Powering up handheld…"
                        )
                    }
                    refreshModsState()

                    // If a Wear OS watch is actively mirroring or Watch Face is subscribed, push the newly selected handheld live!
                    if (PhoneWearMirrorHub.hasAnyWearConsumers()) {
                        val targets = (PhoneWearMirrorHub.activeMirrorNodes() + PhoneWearMirrorHub.activeWatchFaceNodes()).distinct()
                        val playable = _uiState.value.catalog.filter { it.isPlayable }
                        viewModelScope.launch(Dispatchers.IO) {
                            for (nodeId in targets) {
                                wearSyncManager.syncGameToWatches(entry, prefs, repository, savedState, targetNodeId = nodeId)
                                wearSyncManager.pushPlayableCatalog(playable, targetNodeId = nodeId)
                            }
                        }
                    }
                } catch (missing: MissingRomException) {
                    _uiState.update {
                        it.copy(
                            activeGame = entry,
                            activeScene = null,
                            isLoadingGame = false,
                            isStopped = false,
                            missingRomPrompt = MissingRomUiPrompt(entry, missing.missingFileName),
                            errorMessage = null
                        )
                    }
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            activeGame = entry,
                            activeScene = null,
                            isLoadingGame = false,
                            isStopped = true,
                            errorMessage = e.message ?: "Failed to start ${entry.displayName}"
                        )
                    }
                }
            }
        }
    }

    /**
     * Saves progress cleanly and completely kills the currently running ROM (CPU thread, audio,
     * linked peer, background mirror, screen-off keep-alive, and live widget runner).
     */
    fun stopEmulation() {
        viewModelScope.launch {
            sessionMutex.withLock {
                val active = _uiState.value.activeGame
                withContext(Dispatchers.IO) {
                    pixCameraController.stop()
                    stopLinkedPeerInternal()
                    if (active != null) {
                        exportCurrentStateBytes()?.let { repository.saveStateBytes(active.id, it) }
                        latestVramBytes?.let { repository.saveVramSnapshot(active.id, it) }
                    }
                    colorSession.stop()
                    bridge.stopSession()
                    isColorSessionActive = false
                    audioEngine.reset()
                    EmugotchiKeepAliveService.stop(appContext)
                    PhoneWearMirrorHub.setKeepAliveEngineActive(false)
                    BrickWidgetLiveService.setKeepAliveEngineActive(appContext, false)
                    PhoneWearMirrorService.stopMirror(appContext)
                    PhoneWearMirrorHub.broadcastAudioReset(appContext)
                    PhoneWearMirrorHub.clearLastKnownVram()
                    BrickWidgetLiveService.stopService(appContext)
                    latestVramBytes = null
                }
                handheldViewRef?.get()?.clearColorFrame()
                _uiState.update {
                    it.copy(
                        activeScene = null,
                        linkedPeerGame = null,
                        linkedPeerScene = null,
                        isPaused = false,
                        isStopped = true,
                        isLoadingGame = false,
                        pressedButtonIds = emptySet(),
                        isEditingOverlay = false,
                        statusMessage = active?.let { g -> "Stopped ${g.displayName}" } ?: "Handheld stopped"
                    )
                }
            }
        }
    }

    private fun createColorCallbacks(gameId: String): TamaColorCallbacks = object : TamaColorCallbacks {
        override fun onFrame(pixelsArgb: IntArray, width: Int, height: Int) {
            handheldViewRef?.get()?.updateColorFrame(pixelsArgb, width, height)
            PhoneWearMirrorHub.notifyColorFrameForObservers(gameId, pixelsArgb, width, height)
            val now = android.os.SystemClock.uptimeMillis()
            if (PhoneWearMirrorHub.hasAnyWearConsumers()) {
                PhoneWearMirrorHub.submitColorFrameAsync(appContext, pixelsArgb, width, height, gameId)
            }
            if (now - lastPixCamCheckMs >= 250L) {
                lastPixCamCheckMs = now
                val active = _uiState.value.activeGame
                if (active != null && active.isPixTama && pixCameraAutoEnabled) {
                    val camWanted = colorSession.isCameraActive()
                    if (camWanted && !pixCameraController.isRunning && pixCameraController.hasCameraPermission()) {
                        pixCameraController.start()
                    } else if (!camWanted && pixCameraController.isRunning) {
                        pixCameraController.stop()
                    }
                }
            }
        }

        override fun onAudioBatch(packedEvents: ByteArray) {
            // Color cores (S1C33, Nijiiro ON/Meets, Paradise) play crisp 44.1 kHz PCM locally via onPcmAudio;
            // compact event packets are kept for low-bandwidth Wear OS live mirror speaker routing.
            if (packedEvents.isNotEmpty()) {
                attentionDetector.onColorActivity(colorSession.isDisplayAwake(), hasAudio = true)
            }
            if (PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
                PhoneWearMirrorHub.broadcastAudio(appContext, packedEvents)
            }
        }

        override fun onPcmAudio(samples: ShortArray, sampleRate: Int) {
            val hasEnergy = AttentionCallDetector.hasSignificantPcmEnergy(samples)
            attentionDetector.onColorActivity(colorSession.isDisplayAwake(), hasAudio = hasEnergy)
            if (PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
                PhoneWearMirrorHub.broadcastPcmAudio(appContext, samples, sampleRate)
            } else {
                audioEngine.submitPcmSamples(samples, sampleRate)
            }
        }

        override fun onAudioReset() {
            audioEngine.reset()
            if (PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
                PhoneWearMirrorHub.broadcastAudioReset(appContext)
            }
        }

        override fun onClockSyncResult(success: Boolean, message: String) {
            _uiState.update { it.copy(statusMessage = message) }
        }

        override fun onError(message: String) {
            _uiState.update { it.copy(errorMessage = message, isLoadingGame = false) }
        }
    }

    private fun createEmulatorCallbacks(gameId: String): EmulatorCallbacks = object : EmulatorCallbacks {
        override fun onReady() {
            // Emulation thread running
        }

        override fun onVram(vram: ByteArray) {
            latestVramBytes = vram
            attentionDetector.onVram(vram)
            handheldViewRef?.get()?.updateVram(vram)
            if (PhoneWearMirrorHub.hasAnyWearConsumers()) {
                PhoneWearMirrorHub.broadcastVram(appContext, vram, gameId = gameId)
            } else {
                PhoneWearMirrorHub.updateLastKnownVram(gameId, vram)
            }
            val now = System.currentTimeMillis()
            if (now - lastVramPersistMs > 3000L) {
                lastVramPersistMs = now
                repository.saveVramSnapshot(gameId, vram)
            }
        }

        override fun onAudioBatch(packedEvents: ByteArray) {
            if (PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
                PhoneWearMirrorHub.broadcastAudio(appContext, packedEvents)
            } else {
                audioEngine.submitBatch(packedEvents)
            }
        }

        override fun onAudioReset() {
            audioEngine.reset()
            if (PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
                PhoneWearMirrorHub.broadcastAudioReset(appContext)
            }
        }

        override fun onSvgElement(elementId: String, visible: Boolean) {
            handheldViewRef?.get()?.updateSvgOutput(elementId, visible)
        }

        override fun onClockSyncResult(success: Boolean, message: String) {
            _uiState.update { it.copy(statusMessage = message) }
        }

        override fun onError(message: String) {
            _uiState.update { it.copy(errorMessage = message, isLoadingGame = false) }
        }
    }

    // --- Emulation Transport Controls ---
    fun togglePause() {
        val state = _uiState.value
        if (state.isStopped) {
            state.activeGame?.let { loadGame(it) }
            return
        }
        val nextPaused = !state.isPaused
        _uiState.update { it.copy(isPaused = nextPaused, pressedButtonIds = emptySet()) }
        if (nextPaused) {
            EmugotchiKeepAliveService.stop(appContext)
            PhoneWearMirrorHub.setKeepAliveEngineActive(false)
            BrickWidgetLiveService.setKeepAliveEngineActive(appContext, false)
            if (isColorSessionActive) colorSession.pause() else bridge.pause()
            if (_uiState.value.linkedPeerGame != null) {
                if (isPeerColorSessionActive) peerColorSession.pause() else peerBridge.pause()
            }
            audioEngine.reset()
            PhoneWearMirrorHub.broadcastAudioReset(appContext)
            val active = state.activeGame
            if (active != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    exportCurrentStateBytes()?.let { repository.saveStateBytes(active.id, it) }
                    latestVramBytes?.let { repository.saveVramSnapshot(active.id, it) }
                }
            }
        } else {
            if (isColorSessionActive) {
                colorSession.resume()
            } else {
                bridge.resume()
                if (state.prefs.autoSyncClock && state.clockSyncSupported) {
                    bridge.syncClockToAndroidNow(force = false)
                }
            }
            if (_uiState.value.linkedPeerGame != null) {
                if (isPeerColorSessionActive) peerColorSession.resume() else peerBridge.resume()
            }
        }
    }

    fun onActivityPaused() {
        pixCameraController.stop()
        val state = _uiState.value
        val active = state.activeGame
        val haltedByUser = state.isPaused || state.isStopped
        val keepScreenOff = state.prefs.keepRunningScreenOff && !haltedByUser && active != null && state.missingRomPrompt == null

        PhoneWearMirrorHub.setMainAppForeground(false)
        BrickWidgetLiveService.setMainAppForeground(false)

        if (keepScreenOff && active != null) {
            // Keep CPU + audio + Attention Icon detector alive while screen is off, AND passively
            // mirror live frames + button inputs to any Home Screen Widgets so they NEVER freeze!
            PhoneWearMirrorHub.setKeepAliveEngineActive(true)
            BrickWidgetLiveService.setKeepAliveEngineActive(appContext, true)
            EmugotchiKeepAliveService.start(appContext, active.displayName)
            viewModelScope.launch(Dispatchers.IO) {
                exportCurrentStateBytes()?.let { repository.saveStateBytes(active.id, it) }
                latestVramBytes?.let { repository.saveVramSnapshot(active.id, it) }
            }
            return
        }

        PhoneWearMirrorHub.setKeepAliveEngineActive(false)
        BrickWidgetLiveService.setKeepAliveEngineActive(appContext, false)

        if (!haltedByUser && active != null) {
            if (isColorSessionActive) colorSession.pause() else bridge.pause()
            if (state.linkedPeerGame != null) {
                if (isPeerColorSessionActive) peerColorSession.pause() else peerBridge.pause()
            }
            audioEngine.reset()
        }

        // Only promote background services when the user did NOT explicitly Pause or Stop the ROM!
        val hasMirrorWatch = !haltedByUser && PhoneWearMirrorHub.hasMirrorWatches()
        val mirrorNode = PhoneWearMirrorHub.activeMirrorNodes().firstOrNull()
        if (hasMirrorWatch) {
            BrickWidgetLiveService.setWearMirrorActive(appContext, true)
            PhoneWearMirrorService.startForWatch(appContext, mirrorNode ?: "network")
        } else {
            BrickWidgetLiveService.setWearMirrorActive(appContext, false)
        }

        viewModelScope.launch(Dispatchers.IO) {
            if (active != null && !state.isStopped) {
                exportCurrentStateBytes()?.let { repository.saveStateBytes(active.id, it) }
                latestVramBytes?.let { repository.saveVramSnapshot(active.id, it) }
            }

            if (!haltedByUser && BrickWidgetLiveService.hasAnyWidgets(appContext)) {
                BrickWidgetLiveService.resumeAfterMainApp(appContext)
            }
        }
    }

    private fun persistActiveSnapshotAndRefreshWidgets(autoSyncWatch: Boolean = false) {
        val active = _uiState.value.activeGame ?: return
        val prefs = _uiState.value.prefs
        viewModelScope.launch(Dispatchers.IO) {
            val stateBytes = exportCurrentStateBytes()
            if (stateBytes != null) {
                repository.saveStateBytes(active.id, stateBytes)
            }
            latestVramBytes?.let { repository.saveVramSnapshot(active.id, it) }
            if (!PhoneWearMirrorHub.hasMirrorWatches() && !_uiState.value.isPaused && !_uiState.value.isStopped) {
                BrickWidgetProvider.refreshAllWidgets(appContext)
            }
            if (autoSyncWatch && active.isPlayable && PhoneWearMirrorHub.hasMirrorWatches()) {
                val watches = wearSyncManager.queryPairedWatches()
                if (watches.any { it.isCompanionInstalled }) {
                    wearSyncManager.syncGameToWatches(active, prefs, repository, stateBytes)
                }
            }
        }
    }

    fun onActivityResumed() {
        PhoneWearMirrorHub.setMainAppForeground(true)
        PhoneWearMirrorHub.setKeepAliveEngineActive(false)
        BrickWidgetLiveService.setKeepAliveEngineActive(appContext, false)
        PhoneWearMirrorService.stopMirror(appContext)
        EmugotchiKeepAliveService.stop(appContext)
        val state = _uiState.value
        if (!state.isPaused && !state.isStopped && state.activeGame != null && state.missingRomPrompt == null) {
            if (isColorSessionActive) {
                colorSession.resume()
            } else {
                bridge.resume()
                if (state.prefs.autoSyncClock && state.clockSyncSupported) {
                    bridge.syncClockToAndroidNow(force = false)
                }
            }
            if (state.linkedPeerGame != null) {
                if (isPeerColorSessionActive) peerColorSession.resume() else peerBridge.resume()
            }
        }
        _uiState.update { it.copy(pixCameraPermissionGranted = pixCameraController.hasCameraPermission()) }
        usbIrdaManager.refreshDevices()
        refreshPairedWatches()
    }

    // --- Full-Screen LCD Mode ---
    fun toggleFullScreenLcdMode() {
        setFullScreenLcdMode(!_uiState.value.prefs.fullScreenLcdMode)
    }

    fun setFullScreenLcdMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setFullScreenLcdMode(enabled)
            val currentOverlay = _uiState.value.prefs.globalControls.showOverlayControls
            // Entering full-screen LCD hides faceplate buttons -> show overlay controls;
            // exiting full-screen LCD restores the faceplate -> hide overlay controls automatically.
            if (enabled && !currentOverlay) {
                settingsStore.updateGlobalControls(
                    _uiState.value.prefs.globalControls.copy(showOverlayControls = true)
                )
            } else if (!enabled && currentOverlay) {
                settingsStore.updateGlobalControls(
                    _uiState.value.prefs.globalControls.copy(showOverlayControls = false)
                )
            }
        }
    }

    // --- Wear OS Companion & Sync ---
    fun refreshPairedWatches() {
        viewModelScope.launch {
            val watches = wearSyncManager.queryPairedWatches()
            _uiState.update { it.copy(pairedWatches = watches) }
        }
    }

    fun setAutoSyncWearOs(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAutoSyncWearOs(enabled) }
    }

    fun syncActiveGameToWatch() {
        val active = _uiState.value.activeGame ?: return
        if (!active.isPlayable) {
            _uiState.update { it.copy(statusMessage = "Attach a ROM first before syncing to watch") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingToWatch = true) }
            val stateBytes = withContext(Dispatchers.IO) { exportCurrentStateBytes() }
            if (stateBytes != null) {
                withContext(Dispatchers.IO) { repository.saveStateBytes(active.id, stateBytes) }
            }
            val result = wearSyncManager.syncGameToWatches(
                entry = active,
                prefs = _uiState.value.prefs,
                repo = repository,
                liveStateBytes = stateBytes
            )
            wearSyncManager.pushPlayableCatalog(_uiState.value.catalog.filter { it.isPlayable })
            val watches = wearSyncManager.queryPairedWatches()
            _uiState.update {
                it.copy(
                    isSyncingToWatch = false,
                    pairedWatches = watches,
                    statusMessage = result.getOrElse { err -> err.message ?: "Watch sync failed" }
                )
            }
        }
    }

    fun triggerRemoteWatchInstall(nodeId: String) {
        viewModelScope.launch {
            val ok = wearSyncManager.triggerRemoteInstallPrompt(nodeId)
            _uiState.update {
                it.copy(
                    statusMessage = if (ok) {
                        "Sent companion install request to watch"
                    } else {
                        "Use 'Share / Install Watch APK' to sideload directly to watch"
                    }
                )
            }
        }
    }

    fun createShareWearApkIntent() = wearSyncManager.createShareEmbeddedWearApkIntent()

    fun setAutoSyncClock(enabled: Boolean) {
        if (isColorSessionActive) {
            colorSession.setAutoSyncClock(enabled)
        } else {
            bridge.setAutoSyncClock(enabled)
            if (enabled && _uiState.value.clockSyncSupported) {
                bridge.syncClockToAndroidNow(force = false)
            }
        }
        viewModelScope.launch { settingsStore.setAutoSyncClock(enabled) }
    }

    fun syncClockNow() {
        if (isColorSessionActive) {
            colorSession.syncClockNow(notify = true)
        } else {
            bridge.syncClockToAndroidNow(force = true)
        }
    }

    fun resetEmulation() {
        if (_uiState.value.isStopped) {
            _uiState.value.activeGame?.let { loadGame(it) }
            return
        }
        if (isColorSessionActive) colorSession.reset() else bridge.reset()
        audioEngine.reset()
        _uiState.update { it.copy(isPaused = false, statusMessage = "Handheld reset") }
    }

    fun cycleSpeed() {
        val speeds = listOf(0.5f, 1.0f, 1.5f, 2.0f, 4.0f)
        val current = _uiState.value.prefs.emulationSpeed
        val idx = speeds.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }
        val next = speeds[(idx + 1) % speeds.size]
        setSpeed(next)
    }

    fun setSpeed(multiplier: Float) {
        if (isColorSessionActive) colorSession.setSpeed(multiplier) else bridge.setSpeed(multiplier)
        viewModelScope.launch {
            settingsStore.setEmulationSpeed(multiplier)
        }
    }

    fun toggleAudioMute() {
        val next = !_uiState.value.prefs.audioMuted
        audioEngine.setMuted(next)
        viewModelScope.launch { settingsStore.setAudioMuted(next) }
    }

    fun setAudioVolume(volume: Float) {
        audioEngine.setVolume(volume)
        viewModelScope.launch { settingsStore.setAudioVolume(volume) }
    }

    // --- Button Input + Haptics ---
    fun pressButton(buttonId: String) {
        if (_uiState.value.isPaused || _uiState.value.isStopped) return
        attentionDetector.onUserInput()
        if (PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
            PhoneWearMirrorHub.setAudioRoutedToWatch(false)
            PhoneWearMirrorHub.broadcastAudioReset(appContext)
        }
        if (isColorSessionActive) colorSession.pressButton(buttonId) else bridge.pressButton(buttonId)
        handheldViewRef?.get()?.setExternalButtonHighlight(buttonId, true)
        _uiState.update { it.copy(pressedButtonIds = it.pressedButtonIds + buttonId) }
        triggerHaptic(_uiState.value.prefs.globalControls.hapticStrength)
    }

    fun releaseButton(buttonId: String) {
        if (_uiState.value.isPaused || _uiState.value.isStopped) return
        if (isColorSessionActive) colorSession.releaseButton(buttonId) else bridge.releaseButton(buttonId)
        handheldViewRef?.get()?.setExternalButtonHighlight(buttonId, false)
        _uiState.update { it.copy(pressedButtonIds = it.pressedButtonIds - buttonId) }
    }

    private fun pressButtonFromWatch(buttonId: String) {
        if (_uiState.value.isPaused || _uiState.value.isStopped) return
        attentionDetector.onUserInput()
        val wasRouted = PhoneWearMirrorHub.shouldRouteAudioToWatch()
        PhoneWearMirrorHub.setAudioRoutedToWatch(true)
        if (!wasRouted) {
            audioEngine.reset()
        }
        if (isColorSessionActive) colorSession.pressButton(buttonId) else bridge.pressButton(buttonId)
        handheldViewRef?.get()?.setExternalButtonHighlight(buttonId, true)
        _uiState.update { it.copy(pressedButtonIds = it.pressedButtonIds + buttonId) }
    }

    private fun releaseButtonFromWatch(buttonId: String) {
        if (_uiState.value.isPaused || _uiState.value.isStopped) return
        if (isColorSessionActive) colorSession.releaseButton(buttonId) else bridge.releaseButton(buttonId)
        handheldViewRef?.get()?.setExternalButtonHighlight(buttonId, false)
        _uiState.update { it.copy(pressedButtonIds = it.pressedButtonIds - buttonId) }
    }

    fun triggerHaptic(strength: HapticStrength) {
        if (strength == HapticStrength.OFF) return
        val vib = vibrator
        var vibrated = false
        if (vib != null && vib.hasVibrator()) {
            runCatching {
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                        val attrs = android.os.VibrationAttributes.Builder()
                            .setUsage(android.os.VibrationAttributes.USAGE_TOUCH)
                            .build()
                        vib.vibrate(
                            VibrationEffect.createOneShot(strength.durationMs, strength.amplitude),
                            attrs
                        )
                        vibrated = true
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                        @Suppress("DEPRECATION")
                        val audioAttrs = android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                        @Suppress("DEPRECATION")
                        vib.vibrate(
                            VibrationEffect.createOneShot(strength.durationMs, strength.amplitude),
                            audioAttrs
                        )
                        vibrated = true
                    }
                    else -> {
                        @Suppress("DEPRECATION")
                        vib.vibrate(strength.durationMs)
                        vibrated = true
                    }
                }
            }
        }
        if (!vibrated) {
            handheldViewRef?.get()?.post {
                val flag = if (strength == HapticStrength.STRONG) {
                    android.view.HapticFeedbackConstants.LONG_PRESS
                } else {
                    android.view.HapticFeedbackConstants.VIRTUAL_KEY
                }
                @Suppress("DEPRECATION")
                handheldViewRef?.get()?.performHapticFeedback(
                    flag,
                    android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING or
                        android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                )
            }
        }
    }

    // --- Hardware Keyboard & Bluetooth/USB Gamepad Input ---
    fun handleKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_BACK ||
            keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_POWER
        ) {
            return false
        }

        // Interactive key-binding capture mode
        val capturingFor = _uiState.value.capturingKeyForButtonId
        if (capturingFor != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                bindKeyToButton(capturingFor, keyCode)
                _uiState.update { it.copy(capturingKeyForButtonId = null) }
            }
            return true
        }

        if (_uiState.value.destination != AppDestination.PLAY) return false
        val profile = _uiState.value.activeControlProfile ?: return false

        val matchedButtons = profile.keyBindings.filterValues { it == keyCode }.keys
        if (matchedButtons.isEmpty()) return false

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (activeHardwareKeys.add(keyCode)) {
                    matchedButtons.forEach { pressButton(it) }
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                activeHardwareKeys.remove(keyCode)
                matchedButtons.forEach { releaseButton(it) }
                return true
            }
        }
        return false
    }

    // --- Per-Device & Default LCD Pixel Color Settings ---
    fun updateLcdStyle(
        forGlobalDefault: Boolean = false,
        transform: (LcdStyleConfig) -> LcdStyleConfig
    ) {
        val state = _uiState.value
        val activeId = state.activeGame?.id
        if (!forGlobalDefault && activeId != null) {
            val updated = transform(state.prefs.lcdStyleFor(activeId))
            viewModelScope.launch { settingsStore.updateDeviceLcdStyle(activeId, updated) }
        } else {
            val updated = transform(state.prefs.lcdStyle)
            viewModelScope.launch { settingsStore.updateLcdStyle(updated) }
        }
    }

    fun resetActiveDeviceLcdStyle() {
        val active = _uiState.value.activeGame ?: return
        viewModelScope.launch {
            settingsStore.resetDeviceLcdStyle(active.id)
            _uiState.update { it.copy(statusMessage = "${active.displayName} now uses default LCD colors") }
        }
    }

    fun applyActiveLcdStyleToDefault() {
        val active = _uiState.value.activeGame ?: return
        val style = _uiState.value.activeLcdStyle
        viewModelScope.launch {
            settingsStore.updateLcdStyle(style)
            _uiState.update { it.copy(statusMessage = "Saved ${active.displayName}'s LCD colors as default") }
        }
    }

    fun setPlayUiCollapsed(collapsed: Boolean) {
        viewModelScope.launch { settingsStore.setPlayUiCollapsed(collapsed) }
    }

    fun setKeepRunningScreenOff(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setKeepRunningScreenOff(enabled) }
        if (!enabled) {
            EmugotchiKeepAliveService.stop(appContext)
            PhoneWearMirrorHub.setKeepAliveEngineActive(false)
            BrickWidgetLiveService.setKeepAliveEngineActive(appContext, false)
        }
    }

    fun setKeepColorDisplayAwake(enabled: Boolean) {
        colorSession.setStayAwake(enabled)
        peerColorSession.setStayAwake(enabled)
        viewModelScope.launch { settingsStore.setKeepColorDisplayAwake(enabled) }
    }

    fun setAttentionCallNotifications(enabled: Boolean) {
        attentionDetector.setEnabled(enabled)
        viewModelScope.launch { settingsStore.setAttentionCallNotifications(enabled) }
    }

    fun setStatusMessage(msg: String) {
        _uiState.update { it.copy(statusMessage = msg) }
    }

    // --- Control Customization & Overlay Layout Editing ---
    fun updateGlobalControls(transform: (GlobalControlSettings) -> GlobalControlSettings) {
        val updated = transform(_uiState.value.prefs.globalControls)
        viewModelScope.launch { settingsStore.updateGlobalControls(updated) }
    }

    fun startOverlayLayoutEditor() {
        updateGlobalControls { it.copy(showOverlayControls = true) }
        _uiState.update {
            it.copy(
                destination = AppDestination.PLAY,
                isEditingOverlay = true,
                selectedEditButtonId = it.activeControlProfile?.buttons?.firstOrNull()?.buttonId
            )
        }
    }

    fun toggleEditOverlayMode() {
        val next = !_uiState.value.isEditingOverlay
        if (next) {
            updateGlobalControls { it.copy(showOverlayControls = true) }
        }
        _uiState.update {
            it.copy(
                isEditingOverlay = next,
                selectedEditButtonId = if (next) it.activeControlProfile?.buttons?.firstOrNull()?.buttonId else null
            )
        }
    }

    fun selectEditButton(buttonId: String?) {
        _uiState.update { it.copy(selectedEditButtonId = buttonId) }
    }

    fun updateOverlayButton(buttonId: String, transform: (ButtonOverlaySpec) -> ButtonOverlaySpec) {
        val profile = _uiState.value.activeControlProfile ?: return
        val updatedButtons = profile.buttons.map { if (it.buttonId == buttonId) transform(it) else it }
        val updatedProfile = profile.copy(buttons = updatedButtons)
        viewModelScope.launch { settingsStore.saveControlProfile(updatedProfile) }
    }

    fun startKeyCapture(buttonId: String) {
        _uiState.update { it.copy(capturingKeyForButtonId = buttonId) }
    }

    fun cancelKeyCapture() {
        _uiState.update { it.copy(capturingKeyForButtonId = null) }
    }

    fun bindKeyToButton(buttonId: String, keyCode: Int) {
        val profile = _uiState.value.activeControlProfile ?: return
        val nextMap = profile.keyBindings.toMutableMap()
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            nextMap.remove(buttonId)
        } else {
            nextMap[buttonId] = keyCode
        }
        viewModelScope.launch {
            settingsStore.saveControlProfile(profile.copy(keyBindings = nextMap))
        }
    }

    fun resetActiveGameControls() {
        val gameId = _uiState.value.activeGame?.id ?: return
        viewModelScope.launch {
            settingsStore.resetControlProfile(gameId)
            _uiState.update { it.copy(statusMessage = "Controls reset to default layout") }
        }
    }

    // --- System File Selector (SAF) Actions ---
    fun onSystemFolderSelected(uri: Uri) {
        viewModelScope.launch {
            settingsStore.setSystemFolderUri(uri.toString())
            val refreshedPrefs = settingsStore.stateFlow.first()
            val catalog = repository.loadCatalog(refreshedPrefs)
            _uiState.update {
                it.copy(
                    catalog = catalog,
                    statusMessage = "Linked system folder • ${catalog.count { g -> g.isPlayable }} playable games"
                )
            }
        }
    }

    fun clearSystemFolder() {
        viewModelScope.launch {
            settingsStore.setSystemFolderUri(null)
            val refreshedPrefs = settingsStore.stateFlow.first()
            val catalog = repository.loadCatalog(refreshedPrefs)
            _uiState.update {
                it.copy(catalog = catalog, statusMessage = "Unlinked system folder")
            }
        }
    }

    fun onImportSystemDocument(uri: Uri) {
        viewModelScope.launch {
            try {
                val prefs = _uiState.value.prefs
                val importedEntry = repository.importDocumentFile(uri, prefs)
                val catalog = repository.loadCatalog(prefs)
                _uiState.update { it.copy(catalog = catalog) }
                if (importedEntry != null) {
                    _uiState.update { it.copy(statusMessage = "Imported ${importedEntry.displayName}") }
                    loadGame(importedEntry)
                } else {
                    _uiState.update {
                        it.copy(statusMessage = "Imported supporting file into local library")
                    }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Import failed: ${e.message}") }
            }
        }
    }

    fun onAttachRomFile(gameEntry: BrickGameEntry, uri: Uri, isSoundRom: Boolean) {
        viewModelScope.launch {
            try {
                val savedPath = repository.importUserRomForGame(gameEntry.id, uri, isSoundRom)
                if (isSoundRom) {
                    settingsStore.setSoundRomOverride(gameEntry.id, savedPath)
                } else {
                    settingsStore.setRomOverride(gameEntry.id, savedPath)
                    // Clear stale saved CPU snapshot from any previous ROM dump so the new ROM boots cleanly
                    withContext(Dispatchers.IO) { repository.deleteStateBytes(gameEntry.id) }
                }
                val refreshedPrefs = settingsStore.stateFlow.first()
                val catalog = repository.loadCatalog(refreshedPrefs)
                val updatedEntry = catalog.firstOrNull { it.id == gameEntry.id } ?: gameEntry
                _uiState.update {
                    it.copy(
                        catalog = catalog,
                        statusMessage = if (isSoundRom) "Attached sound ROM" else "ROM updated! Launching ${updatedEntry.displayName}"
                    )
                }
                if (!isSoundRom) {
                    loadGame(updatedEntry)
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not attach ROM: ${e.message}") }
            }
        }
    }

    // --- Custom Device Shell Switcher ---
    fun refreshShellOptionsForActiveGame() {
        val active = _uiState.value.activeGame ?: return
        viewModelScope.launch {
            val shells = repository.listShellOptionsForGame(active)
            val currentSpec = _uiState.value.prefs.deviceShellOverrides[active.id] ?: ""
            _uiState.update {
                it.copy(
                    availableShells = shells,
                    activeShellSpec = currentSpec
                )
            }
        }
    }

    fun selectShellForActiveGame(spec: String) {
        val active = _uiState.value.activeGame ?: return
        viewModelScope.launch {
            settingsStore.setDeviceShellOverride(active.id, spec.ifBlank { null })
            val updatedPrefs = settingsStore.stateFlow.first()
            val newScene = repository.reloadShellScene(active, updatedPrefs)
            val shells = repository.listShellOptionsForGame(active)
            val label = shells.firstOrNull { it.spec == spec }?.name ?: "Default Shell"
            _uiState.update {
                it.copy(
                    activeScene = newScene ?: it.activeScene,
                    availableShells = shells,
                    activeShellSpec = spec,
                    pressedButtonIds = emptySet(),
                    statusMessage = "Shell switched to $label"
                )
            }
            if (newScene != null) {
                latestVramBytes?.let { handheldViewRef?.get()?.updateVram(it, instant = true) }
            }
        }
    }

    fun onImportCustomShellForActiveGame(uri: Uri) {
        val active = _uiState.value.activeGame ?: return
        viewModelScope.launch {
            try {
                val imported = repository.importCustomShellSvg(active.id, uri)
                selectShellForActiveGame(imported.spec)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not import SVG shell: ${e.message}") }
            }
        }
    }

    // --- Tamagotchi P's Virtual Deco Pierce (VDP: .png / .jpg / .bin / .vdp / .zip) ---
    private fun formatVdpSummary(files: List<File>): String? {
        if (files.isEmpty()) return null
        val names = files.map { it.name.substringAfter('_', it.name) }
        return if (names.size == 1) names.first()
        else "${names.size} files (${names.take(2).joinToString(", ")}${if (names.size > 2) "…" else ""})"
    }

    fun onAttachVdpForActiveGame(uri: Uri) {
        onAttachVdpFilesForActiveGame(listOf(uri))
    }

    fun onAttachVdpFilesForActiveGame(uris: List<Uri>) {
        val active = _uiState.value.activeGame ?: return
        if (!active.isPsTama && !active.isTouchScreenTama) {
            _uiState.update { it.copy(statusMessage = "Virtual Deco Pierce / TamaSmaCard is only supported on Tamagotchi P's and Smart") }
            return
        }
        if (uris.isEmpty()) return
        if (active.isTouchScreenTama) {
            viewModelScope.launch {
                try {
                    val uri = uris.first()
                    val path = repository.importVdpFileForGame(active.id, uri)
                    val bytes = withContext(Dispatchers.IO) { File(path).readBytes() }
                    val ok = withContext(Dispatchers.IO) { colorSession.attachVdp(bytes) }
                    if (ok) {
                        settingsStore.setDeviceVdpPaths(active.id, listOf(path))
                        val label = path.substringAfterLast('/').substringAfter('_').substringBeforeLast('.')
                        _uiState.update {
                            it.copy(
                                activeVdpName = label,
                                statusMessage = "Inserted TamaSmaCard: $label (unlimited uses!)"
                            )
                        }
                    } else {
                        withContext(Dispatchers.IO) { runCatching { File(path).delete() } }
                        _uiState.update {
                            it.copy(errorMessage = "Not a valid TamaSmaCard .bin file (must be 128 KB–4 MB power-of-2 dump with BANDAINTPD header).")
                        }
                    }
                } catch (e: Exception) {
                    _uiState.update { it.copy(errorMessage = "Could not insert TamaSmaCard: ${e.message}") }
                }
            }
            return
        }
        viewModelScope.launch {
            try {
                val attachedPaths = mutableListOf<String>()
                var attachedCount = 0
                for (uri in uris) {
                    val path = repository.importVdpFileForGame(active.id, uri)
                    val bytes = withContext(Dispatchers.IO) { File(path).readBytes() }
                    val ok = withContext(Dispatchers.IO) { colorSession.attachVdp(bytes) }
                    if (ok) {
                        attachedPaths.add(path)
                        attachedCount++
                    } else {
                        withContext(Dispatchers.IO) { runCatching { File(path).delete() } }
                    }
                }
                if (attachedCount > 0) {
                    settingsStore.addDeviceVdpPaths(active.id, attachedPaths)
                    val refreshedPrefs = settingsStore.stateFlow.first()
                    val allFiles = refreshedPrefs.vdpPathsFor(active.id)
                        .map { File(it) }
                        .filter { it.exists() && it.length() > 0L }
                    val summary = formatVdpSummary(allFiles)
                    _uiState.update {
                        it.copy(
                            activeVdpName = summary,
                            statusMessage = if (attachedCount == 1) {
                                "Attached Virtual Deco Pierce: ${attachedPaths.first().substringAfterLast('/').substringAfter('_')}"
                            } else {
                                "Attached $attachedCount Virtual Deco Pierce files"
                            }
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(errorMessage = "No valid Tamagotchi P's VDP payload found in selected file(s). Select P's VDP .png / .jpg / .bin / .vdp / .zip files containing TAMAGO data.")
                    }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not attach VDP: ${e.message}") }
            }
        }
    }

    fun ejectVdpForActiveGame() {
        val active = _uiState.value.activeGame ?: return
        viewModelScope.launch {
            settingsStore.setDeviceVdpPaths(active.id, emptyList())
            withContext(Dispatchers.IO) { colorSession.attachVdp(null) }
            _uiState.update {
                it.copy(
                    activeVdpName = null,
                    statusMessage = when {
                        active.isTamaGoTama -> "Removed Gotchi Figure"
                        active.isTouchScreenTama -> "Ejected TamaSmaCard"
                        else -> "Ejected Virtual Deco Pierce"
                    }
                )
            }
        }
    }

    // --- TamaTown Tama-Go Gotchi Figure (SPI Cartridge) Support ---
    fun attachTamaGoFigure(file: File) {
        val active = _uiState.value.activeGame ?: return
        if (!active.isTamaGoTama) return
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                if (bytes.size < 1024) {
                    _uiState.update { it.copy(errorMessage = "Selected Gotchi Figure file is too small or empty.") }
                    return@launch
                }
                val ok = withContext(Dispatchers.IO) { colorSession.attachVdp(bytes) }
                if (ok) {
                    settingsStore.setDeviceVdpPaths(active.id, listOf(file.absolutePath))
                    val figures = withContext(Dispatchers.IO) { repository.listTamaGoFigures() }
                    _uiState.update {
                        it.copy(
                            activeVdpName = file.nameWithoutExtension,
                            availableTamaGoFigures = figures,
                            statusMessage = "Attached Gotchi Figure: ${file.nameWithoutExtension}"
                        )
                    }
                } else {
                    _uiState.update { it.copy(errorMessage = "Could not attach Gotchi Figure to Tama-Go.") }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not attach Gotchi Figure: ${e.message}") }
            }
        }
    }

    fun importAndAttachTamaGoFigure(uri: Uri) {
        val active = _uiState.value.activeGame ?: return
        if (!active.isTamaGoTama) return
        viewModelScope.launch {
            try {
                val file = repository.importTamaGoFigure(uri)
                attachTamaGoFigure(file)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not import Gotchi Figure: ${e.message}") }
            }
        }
    }

    // --- Tamagotchi 4U / 4U+ NFC, BUMP & Touch Card (TamaNest tn4u + .jpeg Touch Cards) ---
    fun trigger4uBump() {
        val active = _uiState.value.activeGame ?: return
        if (!active.is4uTama) return
        viewModelScope.launch(Dispatchers.IO) {
            colorSession.sendNfcPayload(com.brickemupy.android.cores.s1c33.S1C33Tn4u.CMD_BUMP)
        }
        _uiState.update {
            it.copy(
                statusMessage = if (it.linkedPeerGame != null) {
                    "4U NFC BUMP signal sent to linked device"
                } else {
                    "4U BUMP requested (keep Tamagotchi awake on home room)"
                }
            )
        }
    }

    fun toggle4uTouchSpot() {
        val active = _uiState.value.activeGame ?: return
        if (!active.is4uTama) return
        val next = !_uiState.value.active4uTouchSpot
        viewModelScope.launch(Dispatchers.IO) {
            colorSession.sendNfcPayload(
                if (next) com.brickemupy.android.cores.s1c33.S1C33Tn4u.CMD_SPOT_ON
                else com.brickemupy.android.cores.s1c33.S1C33Tn4u.CMD_SPOT_OFF
            )
        }
        _uiState.update {
            it.copy(
                active4uTouchSpot = next,
                active4uNfcName = if (next) null else it.active4uNfcName,
                statusMessage = if (next) "4U Touch Spot active" else "4U Touch Spot off"
            )
        }
    }

    fun stage4uNfcFile(uri: Uri) {
        val active = _uiState.value.activeGame ?: return
        if (!active.is4uTama) return
        viewModelScope.launch {
            try {
                val (name, bytes) = withContext(Dispatchers.IO) {
                    val cr = getApplication<android.app.Application>().contentResolver
                    val displayName = cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "nfc_card.bin"
                    val data = cr.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read selected NFC file")
                    displayName to data
                }
                val extracted = com.brickemupy.android.cores.s1c33.S1C33Tn4u.extractTouchCardPayload(bytes)
                if (extracted == null) {
                    _uiState.update {
                        it.copy(errorMessage = "Unrecognized 4U NFC file. Select a .jpeg/.jpg 4U Touch Card, TC01 card, TAMAGO download item, or NDEF file.")
                    }
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    colorSession.sendNfcPayload(extracted.payload)
                }
                val kind = when (extracted.kind) {
                    com.brickemupy.android.cores.s1c33.S1C33Tn4u.TouchCardPayloadKind.TC01 ->
                        if (extracted.fromImageContainer) "JPEG Touch Card" else "Touch Card"
                    com.brickemupy.android.cores.s1c33.S1C33Tn4u.TouchCardPayloadKind.NDEF ->
                        if (extracted.fromImageContainer) "JPEG NDEF Card" else "NDEF Peer"
                    com.brickemupy.android.cores.s1c33.S1C33Tn4u.TouchCardPayloadKind.TAMAGO ->
                        if (extracted.fromImageContainer) "JPEG Touch Card" else "4U App Item"
                }
                _uiState.update {
                    it.copy(
                        active4uNfcName = "$kind: $name",
                        active4uTouchSpot = false,
                        statusMessage = "Staged $kind ($name) — open Touch Spot / 4U App on your Tamagotchi"
                    )
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not load 4U NFC file: ${e.message}") }
            }
        }
    }

    fun clear4uNfc() {
        viewModelScope.launch(Dispatchers.IO) {
            colorSession.sendNfcPayload(com.brickemupy.android.cores.s1c33.S1C33Tn4u.CMD_CLEAR)
        }
        _uiState.update {
            it.copy(
                active4uNfcName = null,
                active4uTouchSpot = false,
                statusMessage = "Cleared staged 4U NFC / Touch Card"
            )
        }
    }

    // --- Multi-Session Support ("Start New Tama") ---
    fun startNewTamaSession(baseEntry: BrickGameEntry, customLabel: String? = null) {
        viewModelScope.launch {
            val prefs = _uiState.value.prefs
            val groupId = baseEntry.modelGroupId
            val existingInGroup = prefs.customSessions.count { it.modelGroupId == groupId }
            val variantPrefix = baseEntry.variantLabel?.takeIf { it.isNotBlank() }?.let { "$it • " } ?: ""
            val label = customLabel?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${variantPrefix}Tama #${existingInGroup + 2}"
            val sessionId = "${baseEntry.baseEntryId}__sess_${UUID.randomUUID().toString().take(8)}"
            val newSession = CustomTamaSession(
                sessionId = sessionId,
                baseEntryId = baseEntry.baseEntryId,
                modelGroupId = groupId,
                label = label,
                variantKey = baseEntry.variantLabel ?: "",
                colorDeviceKey = baseEntry.colorDeviceKeyOverride,
                defaultShellAsset = baseEntry.defaultShellAssetOverride
            )
            // If the parent variant already had a user ROM override, copy that pointer so the new session is immediately playable!
            val inheritedRom = prefs.romOverrides[baseEntry.id]
                ?: baseEntry.parentRomFallbackId?.let { prefs.romOverrides[it] }
                ?: prefs.romOverrides[baseEntry.baseEntryId]
            settingsStore.addCustomSession(newSession)
            if (!inheritedRom.isNullOrBlank() && File(inheritedRom).exists()) {
                settingsStore.setRomOverride(sessionId, inheritedRom)
            }
            val refreshedPrefs = settingsStore.stateFlow.first()
            val catalog = repository.loadCatalog(refreshedPrefs)
            val createdEntry = catalog.firstOrNull { it.id == sessionId }
            _uiState.update {
                it.copy(
                    catalog = catalog,
                    statusMessage = "Created new session: ${createdEntry?.displayName ?: label}"
                )
            }
            if (createdEntry != null && createdEntry.isPlayable) {
                loadGame(createdEntry)
            }
        }
    }

    fun deleteCustomTamaSession(sessionId: String) {
        viewModelScope.launch {
            val wasActive = _uiState.value.activeGame?.id == sessionId
            if (wasActive) {
                stopEmulation()
            }
            withContext(Dispatchers.IO) {
                repository.deleteStateBytes(sessionId)
                repository.deleteColorSaveFile(sessionId)
            }
            settingsStore.removeCustomSession(sessionId)
            settingsStore.clearRomOverride(sessionId)
            settingsStore.setDeviceShellOverride(sessionId, null)
            settingsStore.setDeviceVdpPaths(sessionId, emptyList())
            val refreshedPrefs = settingsStore.stateFlow.first()
            val catalog = repository.loadCatalog(refreshedPrefs)
            _uiState.update {
                it.copy(
                    catalog = catalog,
                    statusMessage = "Removed Tama session"
                )
            }
        }
    }

    // --- ROM History Selection (1-Tap Revert) ---
    fun selectHistoricalRom(gameEntry: BrickGameEntry, filePath: String) {
        viewModelScope.launch {
            val f = File(filePath)
            if (!f.isFile || !f.canRead()) {
                _uiState.update { it.copy(errorMessage = "Saved ROM file no longer exists: ${f.name}") }
                return@launch
            }
            settingsStore.setRomOverride(gameEntry.id, filePath)
            val refreshedPrefs = settingsStore.stateFlow.first()
            val updatedCatalog = repository.loadCatalog(refreshedPrefs)
            val updatedEntry = updatedCatalog.firstOrNull { it.id == gameEntry.id } ?: gameEntry
            val wasActive = _uiState.value.activeGame?.id == gameEntry.id ||
                _uiState.value.missingRomPrompt?.entry?.id == gameEntry.id
            _uiState.update {
                it.copy(
                    catalog = updatedCatalog,
                    statusMessage = "Switched ROM to ${f.name}"
                )
            }
            if (wasActive) {
                loadGame(updatedEntry)
            }
        }
    }

    /**
     * Creates a brand-new persistent Tama / Digimon session in the Library and immediately launches
     * it as the concurrently linked 2nd handheld on the Play screen.
     */
    fun startNewLinkedSessionInLibrary(baseEntry: BrickGameEntry) {
        val active = _uiState.value.activeGame ?: return
        if (_uiState.value.isStopped) return
        viewModelScope.launch {
            val prefs = _uiState.value.prefs
            val groupId = baseEntry.modelGroupId
            val existingInGroup = prefs.customSessions.count { it.modelGroupId == groupId }
            val variantPrefix = baseEntry.variantLabel?.takeIf { it.isNotBlank() }?.let { "$it • " } ?: ""
            val isDigimon = baseEntry.category == com.brickemupy.android.model.GameCategory.DIGIMON
            val noun = if (isDigimon) "Digimon" else "Tama"
            val label = "${variantPrefix}$noun #${existingInGroup + 2}"
            val sessionId = "${baseEntry.baseEntryId}__sess_${UUID.randomUUID().toString().take(8)}"
            val newSession = CustomTamaSession(
                sessionId = sessionId,
                baseEntryId = baseEntry.baseEntryId,
                modelGroupId = groupId,
                label = label,
                variantKey = baseEntry.variantLabel ?: "",
                colorDeviceKey = baseEntry.colorDeviceKeyOverride,
                defaultShellAsset = baseEntry.defaultShellAssetOverride
            )
            val inheritedRom = prefs.romOverrides[baseEntry.id]
                ?: baseEntry.parentRomFallbackId?.let { prefs.romOverrides[it] }
                ?: prefs.romOverrides[baseEntry.baseEntryId]
            val inheritedBios = prefs.biosOverrides[baseEntry.id]
                ?: baseEntry.parentRomFallbackId?.let { prefs.biosOverrides[it] }
                ?: prefs.biosOverrides[baseEntry.baseEntryId]
            settingsStore.addCustomSession(newSession)
            if (!inheritedRom.isNullOrBlank() && File(inheritedRom).exists()) {
                settingsStore.setRomOverride(sessionId, inheritedRom)
            }
            if (!inheritedBios.isNullOrBlank() && File(inheritedBios).exists()) {
                settingsStore.setBiosOverrides(mapOf(sessionId to inheritedBios))
            }
            val refreshedPrefs = settingsStore.stateFlow.first()
            val catalog = repository.loadCatalog(refreshedPrefs)
            val createdEntry = catalog.firstOrNull { it.id == sessionId }
            _uiState.update {
                it.copy(
                    catalog = catalog,
                    statusMessage = "Added ${createdEntry?.displayName ?: label} to Library & linking…"
                )
            }
            if (createdEntry != null && createdEntry.isPlayable && active.id != createdEntry.id) {
                startLinkedPeerDevice(createdEntry)
            }
        }
    }

    // --- Dual-Device Concurrent Emulation & Virtual Link (IR / NFC / UART / 2-Pin) ---
    fun startLinkedPeerDevice(peerEntry: BrickGameEntry) {
        val active = _uiState.value.activeGame ?: return
        if (_uiState.value.isStopped) return
        // If linking the exact same session ID as primary, create a real Library session so it's saved & visible in Library!
        if (active.id == peerEntry.id) {
            startNewLinkedSessionInLibrary(peerEntry)
            return
        }
        remoteLinkManager.disconnect(silent = true)
        viewModelScope.launch {
            sessionMutex.withLock {
                withContext(Dispatchers.IO) {
                    stopLinkedPeerInternal()
                }
                val prefs = _uiState.value.prefs
                try {
                    val prepared = repository.prepareSession(peerEntry, prefs)
                    val peerSaveId = peerEntry.id
                    val peerSavedState = withContext(Dispatchers.IO) { repository.loadStateBytes(peerSaveId) }
                    val peerColorSavePath = if (peerEntry.usesFramebufferEngine) prepared.colorSavePath ?: "" else null

                    val started = withContext(Dispatchers.IO) {
                        if (peerEntry.usesFramebufferEngine) {
                            val devKey = prepared.colorDeviceKey ?: "idl"
                            val romPath = prepared.resolvedRomPath
                                ?: throw MissingRomException(peerEntry, peerEntry.romPathRaw?.substringAfterLast('/') ?: "${peerEntry.displayName}.bin")
                            val ok = peerColorSession.start(
                                deviceKey = devKey,
                                romPath = romPath,
                                savPath = peerColorSavePath ?: "",
                                initialStateBytes = peerSavedState,
                                autoSync = prefs.autoSyncClock,
                                initialStayAwake = prefs.keepColorDisplayAwake,
                                cb = createPeerColorCallbacks(),
                                biosPath = prepared.resolvedBiosPath
                            )
                            isPeerColorSessionActive = ok
                            if (ok) {
                                peerColorSession.setSpeed(prefs.emulationSpeed)
                                if (isColorSessionActive) {
                                    colorSession.setLinkPeer(peerColorSession)
                                }
                            }
                            ok
                        } else {
                            isPeerColorSessionActive = false
                            peerBridge.startSession(
                                configJson = prepared.resolvedConfigJson,
                                callbacks = createPeerEmulatorCallbacks(),
                                autoSyncClock = prefs.autoSyncClock,
                                initialStateBytes = peerSavedState
                            )
                            peerBridge.setSpeed(prefs.emulationSpeed)
                            if (!isColorSessionActive) {
                                bridge.setLinkPeer(peerBridge)
                            }
                            true
                        }
                    }

                    if (started) {
                        _uiState.update {
                            it.copy(
                                linkedPeerGame = peerEntry,
                                linkedPeerScene = prepared.svgScene,
                                linkedPeerPaused = false,
                                statusMessage = "Linked with ${peerEntry.displayName} (Virtual Link active)"
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(errorMessage = "Could not start linked device ${peerEntry.displayName}")
                        }
                    }
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(errorMessage = "Link failed: ${e.message ?: "Unable to start peer device"}")
                    }
                }
            }
        }
    }

    fun stopLinkedPeerDevice() {
        viewModelScope.launch {
            sessionMutex.withLock {
                val peerName = _uiState.value.linkedPeerGame?.displayName
                withContext(Dispatchers.IO) {
                    stopLinkedPeerInternal()
                }
                _uiState.update {
                    it.copy(
                        linkedPeerGame = null,
                        linkedPeerScene = null,
                        linkedPeerPaused = false,
                        statusMessage = peerName?.let { n -> "Disconnected $n" } ?: "Disconnected linked device"
                    )
                }
            }
        }
    }

    fun toggleLinkedPeerPause() {
        if (_uiState.value.linkedPeerGame == null) return
        val next = !_uiState.value.linkedPeerPaused
        if (isPeerColorSessionActive) {
            if (next) peerColorSession.pause() else peerColorSession.resume()
        } else {
            if (next) peerBridge.pause() else peerBridge.resume()
        }
        _uiState.update {
            it.copy(
                linkedPeerPaused = next,
                statusMessage = if (next) "Paused linked ${it.linkedPeerGame?.displayName}" else "Resumed linked ${it.linkedPeerGame?.displayName}"
            )
        }
    }

    fun resetLinkedPeer() {
        val peer = _uiState.value.linkedPeerGame ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (isPeerColorSessionActive) peerColorSession.reset() else peerBridge.reset()
        }
        _uiState.update { it.copy(statusMessage = "Reset linked ${peer.displayName}") }
    }

    fun syncLinkedPeerClockNow() {
        val peer = _uiState.value.linkedPeerGame ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (isPeerColorSessionActive) {
                peerColorSession.syncClockNow(notify = false)
            } else {
                peerBridge.syncClockToAndroidNow(force = true)
            }
        }
        _uiState.update { it.copy(statusMessage = "Synced clock on linked ${peer.displayName}") }
    }

    fun triggerLinkedPeerNfcBump() {
        val peer = _uiState.value.linkedPeerGame ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (isColorSessionActive) colorSession.setNfcTouch(true)
            if (isPeerColorSessionActive) peerColorSession.setNfcTouch(true)
            delay(320L)
            if (isColorSessionActive) colorSession.setNfcTouch(false)
            if (isPeerColorSessionActive) peerColorSession.setNfcTouch(false)
        }
        _uiState.update { it.copy(statusMessage = "Triggered NFC / BUMP on ${peer.displayName}") }
    }

    fun pressPeerButton(buttonId: String) {
        if (_uiState.value.isPaused || _uiState.value.isStopped || _uiState.value.linkedPeerPaused || _uiState.value.linkedPeerGame == null) return
        if (isPeerColorSessionActive) peerColorSession.pressButton(buttonId) else peerBridge.pressButton(buttonId)
        peerHandheldViewRef?.get()?.setExternalButtonHighlight(buttonId, true)
        triggerHaptic(_uiState.value.prefs.globalControls.hapticStrength)
    }

    fun releasePeerButton(buttonId: String) {
        if (_uiState.value.isPaused || _uiState.value.isStopped || _uiState.value.linkedPeerPaused || _uiState.value.linkedPeerGame == null) return
        if (isPeerColorSessionActive) peerColorSession.releaseButton(buttonId) else peerBridge.releaseButton(buttonId)
        peerHandheldViewRef?.get()?.setExternalButtonHighlight(buttonId, false)
    }

    private fun createPeerColorCallbacks(): TamaColorCallbacks = object : TamaColorCallbacks {
        override fun onFrame(pixelsArgb: IntArray, width: Int, height: Int) {
            peerHandheldViewRef?.get()?.updateColorFrame(pixelsArgb, width, height)
        }
        override fun onAudioBatch(packedEvents: ByteArray) {}
        override fun onAudioReset() {}
        override fun onClockSyncResult(success: Boolean, message: String) {}
        override fun onError(message: String) {
            _uiState.update { it.copy(errorMessage = "Linked device error: $message") }
        }
    }

    private fun createPeerEmulatorCallbacks(): EmulatorCallbacks = object : EmulatorCallbacks {
        override fun onReady() {}
        override fun onVram(vram: ByteArray) {
            peerHandheldViewRef?.get()?.updateVram(vram)
        }
        override fun onAudioBatch(packedEvents: ByteArray) {}
        override fun onAudioReset() {}
        override fun onSvgElement(elementId: String, visible: Boolean) {
            peerHandheldViewRef?.get()?.updateSvgOutput(elementId, visible)
        }
        override fun onClockSyncResult(success: Boolean, message: String) {}
        override fun onError(message: String) {
            _uiState.update { it.copy(errorMessage = "Linked device error: $message") }
        }
    }

    fun setSmartTouchMask(mask: Int) {
        if (_uiState.value.isPaused || _uiState.value.isStopped || !isColorSessionActive) return
        colorSession.setTouchState(mask)
    }

    fun setPeerSmartTouchMask(mask: Int) {
        if (_uiState.value.isPaused || _uiState.value.isStopped || !isPeerColorSessionActive) return
        peerColorSession.setTouchState(mask)
    }

    fun triggerDialZoomStep(direction: Int) {
        if (_uiState.value.isPaused || _uiState.value.isStopped || !isColorSessionActive) return
        colorSession.triggerDialZoomStep(direction)
        triggerHaptic(_uiState.value.prefs.globalControls.hapticStrength)
    }

    fun triggerPeerDialZoomStep(direction: Int) {
        if (_uiState.value.isPaused || _uiState.value.isStopped || !isPeerColorSessionActive) return
        peerColorSession.triggerDialZoomStep(direction)
        triggerHaptic(_uiState.value.prefs.globalControls.hapticStrength)
    }

    // --- Onboarding Wizard & ROM Pack Downloader ---
    fun completeOnboarding() {
        viewModelScope.launch {
            settingsStore.setOnboardingCompleted(true)
            val current = _uiState.value.activeGame
            if (current == null || !current.isPlayable) {
                openGameById(GameRepository.ID_P1_JP)
            }
        }
    }

    fun reopenOnboarding() {
        viewModelScope.launch {
            settingsStore.setOnboardingCompleted(false)
        }
    }

    fun setCustomRomPackUrl(url: String) {
        viewModelScope.launch {
            settingsStore.setCustomRomPackUrl(url)
        }
    }

    fun downloadArchiveRomPack(
        completeOnboardingAfter: Boolean = false,
        customUrlOverride: String? = null
    ) {
        if (_uiState.value.romPackDownloadInProgress) return
        viewModelScope.launch {
            val effectiveCustomUrl = (customUrlOverride ?: _uiState.value.prefs.customRomPackUrl).trim()
            if (customUrlOverride != null) {
                settingsStore.setCustomRomPackUrl(effectiveCustomUrl)
            }
            _uiState.update {
                it.copy(
                    romPackDownloadInProgress = true,
                    romPackDownloadPercent = 1,
                    romPackDownloadStatus = "Downloading ROM pack…"
                )
            }
            try {
                val result = repository.downloadAndInstallArchiveRomPack(
                    customUrl = effectiveCustomUrl.ifEmpty { null }
                ) { pct, msg ->
                    _uiState.update {
                        it.copy(
                            romPackDownloadPercent = pct,
                            romPackDownloadStatus = msg
                        )
                    }
                }
                settingsStore.setRomOverrides(result.matchedOverrides)
                if (result.matchedBiosOverrides.isNotEmpty()) {
                    settingsStore.setBiosOverrides(result.matchedBiosOverrides)
                }
                if (completeOnboardingAfter) {
                    settingsStore.setOnboardingCompleted(true)
                }
                val updatedPrefs = settingsStore.stateFlow.first()
                val updatedCatalog = repository.loadCatalog(updatedPrefs)
                val biosMsg = if (result.matchedBiosOverrides.isNotEmpty()) " + Color BIOS" else ""
                _uiState.update {
                    it.copy(
                        catalog = updatedCatalog,
                        romPackDownloadInProgress = false,
                        romPackDownloadPercent = 100,
                        romPackDownloadStatus = "",
                        statusMessage = "Installed ${result.extractedFilesCount} ROMs$biosMsg across ${result.matchedDevicesCount} devices!"
                    )
                }
                // Auto-boot Tamagotchi P1 JP (or reload active game if it was waiting for a ROM)
                val targetGameId = if (completeOnboardingAfter) {
                    updatedCatalog.firstOrNull { it.id == GameRepository.ID_P1_JP }?.id
                        ?: updatedCatalog.firstOrNull { it.isPlayable }?.id
                } else {
                    val activeId = _uiState.value.activeGame?.id
                    if (_uiState.value.missingRomPrompt != null && activeId != null) activeId else null
                }
                if (targetGameId != null) {
                    openGameById(targetGameId)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        romPackDownloadInProgress = false,
                        romPackDownloadStatus = "",
                        statusMessage = "ROM pack download failed: ${e.message ?: "Check internet connection or set a custom URL"}"
                    )
                }
            }
        }
    }

    // --- Export / Import Save States & Saves Backup (.zip) ---
    fun exportSaveBackup(targetUri: Uri) {
        viewModelScope.launch {
            try {
                // Flush active emulator state before exporting so the backup has the freshest progress!
                val active = _uiState.value.activeGame
                if (active != null && !_uiState.value.isStopped) {
                    withContext(Dispatchers.IO) {
                        exportCurrentStateBytes()?.let { repository.saveStateBytes(active.id, it) }
                    }
                }
                val prefs = _uiState.value.prefs
                val count = repository.exportAllSavesZip(targetUri, prefs)
                _uiState.update {
                    it.copy(statusMessage = "Exported save backup ($count files) successfully")
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Save export failed: ${e.message ?: "Unable to write backup"}")
                }
            }
        }
    }

    fun importSaveBackup(sourceUri: Uri) {
        viewModelScope.launch {
            try {
                val res = repository.importAllSavesZip(sourceUri)
                if (res.restoredCustomSessions.isNotEmpty()) {
                    settingsStore.mergeCustomSessions(res.restoredCustomSessions)
                }
                val updatedPrefs = settingsStore.stateFlow.first()
                val updatedCatalog = repository.loadCatalog(updatedPrefs)
                _uiState.update {
                    it.copy(
                        catalog = updatedCatalog,
                        statusMessage = "Restored ${res.restoredFilesCount} save files" +
                            if (res.restoredCustomSessions.isNotEmpty()) " & ${res.restoredCustomSessions.size} sessions" else ""
                    )
                }
                // Reload active device so restored state/save loads immediately!
                val activeId = _uiState.value.activeGame?.id
                if (activeId != null) {
                    openGameById(activeId)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Save restore failed: ${e.message ?: "Invalid backup archive"}")
                }
            }
        }
    }

    // --- App Appearance ---
    fun setThemeMode(mode: String) {
        viewModelScope.launch { settingsStore.setThemeMode(mode) }
    }

    fun setUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setUseDynamicColor(enabled) }
    }

    fun resolveSvgPreviewSpec(entry: BrickGameEntry): String =
        repository.resolveSvgPreviewSpec(entry, _uiState.value.prefs.deviceShellOverrides)

    fun readSvgPreviewXml(spec: String): String? =
        repository.readSvgPreviewXml(spec)

    // --- Tamagotchi Pix Camera Shutter & Live Android Camera2 Feed ---
    fun pressPixShutter() {
        pressButton("topCap")
    }

    fun releasePixShutter() {
        releaseButton("topCap")
    }

    /** Latched 1.8 s topCap shutter hold so long-pressing reliably opens the Pix Camera app. */
    fun triggerPixShutterLongPress() {
        viewModelScope.launch {
            pressButton("topCap")
            delay(1_800L)
            releaseButton("topCap")
        }
    }

    fun switchPixCameraFacing() {
        val nowFront = pixCameraController.toggleCameraFacing()
        _uiState.update {
            it.copy(
                pixUseFrontCamera = nowFront,
                statusMessage = if (nowFront) "Pix camera switched to Front" else "Pix camera switched to Rear"
            )
        }
    }

    fun onCameraPermissionResult(granted: Boolean) {
        _uiState.update {
            it.copy(
                pixCameraPermissionGranted = granted,
                statusMessage = if (granted) {
                    "Live camera enabled for Tamagotchi Pix"
                } else {
                    "Camera permission denied — Pix will use built-in color feed"
                }
            )
        }
        if (granted) {
            pixCameraAutoEnabled = true
            val active = _uiState.value.activeGame
            if (active != null && active.isPixTama && isColorSessionActive && colorSession.isCameraActive()) {
                pixCameraController.start()
            }
        }
    }

    fun togglePixLiveCamera(requestPermission: () -> Unit) {
        if (!pixCameraController.hasCameraHardware()) {
            _uiState.update { it.copy(statusMessage = "No camera hardware detected on this device") }
            return
        }
        if (!pixCameraController.hasCameraPermission()) {
            requestPermission()
            return
        }
        if (pixCameraController.isRunning) {
            pixCameraAutoEnabled = false
            pixCameraController.stop()
            _uiState.update { it.copy(statusMessage = "Pix live camera paused (using built-in feed)") }
        } else {
            pixCameraAutoEnabled = true
            val started = pixCameraController.start()
            _uiState.update {
                it.copy(
                    statusMessage = if (started) {
                        val side = if (pixCameraController.preferFrontCamera) "Front" else "Rear"
                        "Live $side Android camera streaming to Tamagotchi Pix"
                    } else {
                        "Could not open Android camera"
                    }
                )
            }
        }
    }

    // --- App Auto-Update (Silent Check on Launch + Manual Check & In-App Installer) ---
    fun checkForAppUpdates(silent: Boolean = false) {
        if (_uiState.value.appUpdate.isChecking || _uiState.value.appUpdate.isDownloading) return
        val currentVersion = _uiState.value.appUpdate.currentVersion.ifBlank { BuildConfig.VERSION_NAME }
        viewModelScope.launch {
            _uiState.update { st ->
                st.copy(
                    appUpdate = st.appUpdate.copy(
                        currentVersion = currentVersion,
                        isChecking = true,
                        statusText = if (silent) st.appUpdate.statusText else "Checking for updates…"
                    )
                )
            }
            val result = AppUpdateManager.checkForUpdate(currentVersion)
            result.fold(
                onSuccess = { latest ->
                    _uiState.update { st ->
                        if (latest != null) {
                            st.copy(
                                appUpdate = st.appUpdate.copy(
                                    isChecking = false,
                                    availableUpdate = latest,
                                    // Manual check re-surfaces the dialog even if previously dismissed
                                    dismissedVersion = if (silent) st.appUpdate.dismissedVersion else null,
                                    statusText = "Emugotchi v${latest.versionName} is available!"
                                ),
                                statusMessage = if (silent) st.statusMessage else "Update available: Emugotchi v${latest.versionName}"
                            )
                        } else {
                            st.copy(
                                appUpdate = st.appUpdate.copy(
                                    isChecking = false,
                                    availableUpdate = null,
                                    statusText = "Up to date (v$currentVersion)"
                                ),
                                statusMessage = if (silent) st.statusMessage else "Emugotchi v$currentVersion is already up to date"
                            )
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update { st ->
                        st.copy(
                            appUpdate = st.appUpdate.copy(
                                isChecking = false,
                                statusText = if (silent) st.appUpdate.statusText else "Update check failed: ${err.message ?: "Network error"}"
                            ),
                            statusMessage = if (silent) st.statusMessage else "Update check failed: ${err.message ?: "Check internet connection"}"
                        )
                    }
                }
            )
        }
    }

    fun dismissAvailableUpdate() {
        val ver = _uiState.value.appUpdate.availableUpdate?.versionName ?: return
        _uiState.update { st ->
            st.copy(appUpdate = st.appUpdate.copy(dismissedVersion = ver))
        }
    }

    fun downloadAndInstallAppUpdate() {
        val update = _uiState.value.appUpdate.availableUpdate ?: return
        if (_uiState.value.appUpdate.isDownloading) return
        val currentVersion = _uiState.value.appUpdate.currentVersion.ifBlank { BuildConfig.VERSION_NAME }
        viewModelScope.launch {
            _uiState.update { st ->
                st.copy(
                    appUpdate = st.appUpdate.copy(
                        isDownloading = true,
                        downloadPercent = 1,
                        statusText = "Downloading Emugotchi v${update.versionName}…"
                    )
                )
            }
            val result = AppUpdateManager.downloadUpdateApk(
                context = appContext,
                update = update,
                currentVersion = currentVersion,
                onProgress = { pct ->
                    _uiState.update { st ->
                        st.copy(
                            appUpdate = st.appUpdate.copy(
                                downloadPercent = pct,
                                statusText = "Downloading v${update.versionName} ($pct%)…"
                            )
                        )
                    }
                }
            )
            result.fold(
                onSuccess = { apkFile ->
                    val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        !appContext.packageManager.canRequestPackageInstalls()
                    val installIntent = AppUpdateManager.createInstallIntent(appContext, apkFile)
                    val launchError = runCatching { appContext.startActivity(installIntent) }.exceptionOrNull()
                    _uiState.update { st ->
                        st.copy(
                            appUpdate = st.appUpdate.copy(
                                isDownloading = false,
                                downloadPercent = 100,
                                dismissedVersion = if (needsPermission) st.appUpdate.dismissedVersion else update.versionName,
                                statusText = when {
                                    launchError != null -> "Install launch failed: ${launchError.message}"
                                    needsPermission -> "Enable 'Install unknown apps' for Emugotchi, then tap Install again"
                                    else -> "Installer opened for Emugotchi v${update.versionName}"
                                }
                            ),
                            statusMessage = when {
                                launchError != null -> "Could not launch installer: ${launchError.message}"
                                needsPermission -> "Allow 'Install unknown apps' for Emugotchi, then tap Download & Install again"
                                else -> "Installing Emugotchi v${update.versionName}…"
                            }
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { st ->
                        st.copy(
                            appUpdate = st.appUpdate.copy(
                                isDownloading = false,
                                downloadPercent = 0,
                                statusText = "Download failed: ${err.message ?: "Network error"}"
                            ),
                            statusMessage = "Update download failed: ${err.message ?: "Please try again"}"
                        )
                    }
                }
            )
        }
    }

    // --- Real Hardware USB IrDA Transceiver (Irdroid-USB / IR Toy / MCS7780 / Serial IrDA) ---
    fun refreshUsbIrdaDevices() {
        usbIrdaManager.refreshDevices()
    }

    fun connectUsbIrdaDevice(info: UsbIrdaDeviceInfo) {
        usbIrdaManager.connectOrRequestPermission(info)
    }

    fun connectFirstUsbIrdaDevice() {
        val list = usbIrdaManager.refreshDevices()
        val first = list.firstOrNull()
        if (first != null) {
            usbIrdaManager.connectOrRequestPermission(first)
        } else {
            _uiState.update {
                it.copy(statusMessage = "Plug in an Irdroid-USB, USB IR Toy, MCS7780, or Serial IrDA adapter via USB-OTG")
            }
        }
    }

    fun disconnectUsbIrda() {
        usbIrdaManager.disconnect()
        _uiState.update { it.copy(statusMessage = "Disconnected USB IrDA transceiver") }
    }

    fun sendTestUsbIrdaPulse() {
        if (!usbIrdaManager.isConnected) {
            _uiState.update { it.copy(statusMessage = "Connect a USB IrDA transceiver first") }
            return
        }
        usbIrdaManager.sendTestIrPulse()
        _uiState.update { it.copy(statusMessage = "Sent 38 kHz test IR pulse — check IR LED through a camera") }
    }

    fun setUsbIrdaDiagnosticEnabled(enabled: Boolean) {
        usbIrdaManager.setDiagnosticEnabled(enabled)
    }

    fun setUsbIrdaManualBaud(baud: Int?) {
        usbIrdaManager.setManualBaudOverride(baud)
    }

    fun setUsbIrdaSir16us(enabled: Boolean) {
        usbIrdaManager.setMcsSir16us(enabled)
    }

    fun clearUsbIrdaDiagnosticLogs() {
        usbIrdaManager.clearDiagnosticLogs()
        _uiState.update { it.copy(statusMessage = "Cleared IrDA diagnostic log") }
    }

    fun saveUsbIrdaDiagnosticLog() {
        viewModelScope.launch(Dispatchers.IO) {
            val content = usbIrdaManager.exportDiagnosticLogText()
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            val fileName = "emugotchi_irda_diag_$stamp.log"
            val result = runCatching {
                // Save persistent copy in app Documents/irda_logs/
                val extDocs = appContext.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS)
                val logDir = java.io.File(extDocs ?: appContext.filesDir, "irda_logs").apply { mkdirs() }
                val savedFile = java.io.File(logDir, fileName)
                savedFile.writeText(content, Charsets.UTF_8)

                // Also stage in cacheDir/irda_logs for FileProvider share sheet so user can save to Downloads/Drive/etc.
                val shareDir = java.io.File(appContext.cacheDir, "irda_logs").apply { mkdirs() }
                val shareFile = java.io.File(shareDir, fileName)
                shareFile.writeText(content, Charsets.UTF_8)
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    shareFile
                )
                val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    putExtra(android.content.Intent.EXTRA_SUBJECT, "Emugotchi IrDA Diagnostic Log ($stamp)")
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = android.content.Intent.createChooser(shareIntent, "Save or Share IrDA Diagnostic Log").apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(chooser)
                savedFile.absolutePath
            }
            val msg = result.fold(
                onSuccess = { "Saved IrDA log ($fileName)" },
                onFailure = { "Could not save IrDA log: ${it.message}" }
            )
            _uiState.update { it.copy(statusMessage = msg) }
        }
    }

    // --- Per-Device / Session Save State Management (Library Long-Press Menu) ---

    fun hasSavedStateFor(gameId: String): Boolean =
        repository.hasSavedStateFor(gameId) || _uiState.value.activeGame?.id == gameId

    fun backupSingleDeviceState(entry: BrickGameEntry, targetUri: Uri) {
        viewModelScope.launch {
            val isRunningThis = _uiState.value.activeGame?.id == entry.id && !_uiState.value.isStopped
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    if (isRunningThis) {
                        exportCurrentStateBytes()?.let { repository.saveStateBytes(entry.id, it) }
                    }
                    val os = appContext.contentResolver.openOutputStream(targetUri)
                        ?: throw IllegalStateException("Unable to open destination file")
                    os.use { repository.exportDeviceStateBackup(entry.id, entry.displayName, it) }
                }
            }
            val msg = res.fold(
                onSuccess = { count ->
                    if (count > 0) "Backed up ${entry.displayName} state ($count file${if (count == 1) "" else "s"})"
                    else "No saved state found yet for ${entry.displayName} (exported empty placeholder)"
                },
                onFailure = { "Backup failed: ${it.message}" }
            )
            _uiState.update { it.copy(statusMessage = msg) }
        }
    }

    fun restoreSingleDeviceState(entry: BrickGameEntry, sourceUri: Uri) {
        viewModelScope.launch {
            val wasActive = _uiState.value.activeGame?.id == entry.id && !_uiState.value.isStopped
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val ins = appContext.contentResolver.openInputStream(sourceUri)
                        ?: throw IllegalStateException("Unable to open backup file")
                    ins.use { repository.importDeviceStateBackup(entry.id, it) }
                }
            }
            val msg = res.fold(
                onSuccess = { count ->
                    if (count > 0) {
                        if (wasActive) loadGame(entry)
                        "Restored saved state for ${entry.displayName} ($count file${if (count == 1) "" else "s"})"
                    } else {
                        "Backup file did not contain any Emugotchi save state data"
                    }
                },
                onFailure = { "Restore failed: ${it.message}" }
            )
            _uiState.update { it.copy(statusMessage = msg) }
        }
    }

    fun clearSingleDeviceState(entry: BrickGameEntry) {
        viewModelScope.launch {
            val wasActive = _uiState.value.activeGame?.id == entry.id && !_uiState.value.isStopped
            if (wasActive) {
                stopEmulation()
            }
            withContext(Dispatchers.IO) {
                repository.clearDeviceSavedState(entry.id)
            }
            _uiState.update { it.copy(statusMessage = "Cleared saved state for ${entry.displayName}") }
        }
    }

    fun handleUsbDeviceAttachedIntent(device: UsbDevice?) {
        usbIrdaManager.refreshDevices()
        if (device != null && UsbIrdaManager.classifyDevice(device) != null) {
            val info = usbIrdaManager.currentState.discoveredDevices.firstOrNull { it.deviceId == device.deviceId }
            if (info != null && !usbIrdaManager.isConnected) {
                usbIrdaManager.connectOrRequestPermission(info)
            }
        }
    }

    // --- App-to-App Multiplayer (Experimental Trial: Wi-Fi LAN, Bluetooth RFCOMM, Online Room Relay) ---

    fun startMultiplayerDiscovery() {
        remoteLinkManager.startWifiDiscovery()
        remoteLinkManager.refreshBluetoothPairedPeers()
    }

    fun stopMultiplayerDiscovery() {
        remoteLinkManager.stopDiscovery()
    }

    fun refreshBluetoothMultiplayerPeers() {
        remoteLinkManager.refreshBluetoothPairedPeers()
    }

    fun startWifiMultiplayerHost() {
        viewModelScope.launch {
            if (_uiState.value.linkedPeerGame != null) {
                stopLinkedPeerDevice()
            }
            remoteLinkManager.startWifiHost()
        }
    }

    fun connectWifiMultiplayer(host: String, port: Int) {
        viewModelScope.launch {
            if (_uiState.value.linkedPeerGame != null) {
                stopLinkedPeerDevice()
            }
            remoteLinkManager.connectWifi(host, port)
        }
    }

    fun connectWifiMultiplayerAddress(addressInput: String) {
        val parsed = LanLinkTransport.parseHostAndPort(addressInput)
        if (parsed == null) {
            _uiState.update { it.copy(statusMessage = "Enter a valid IP:Port (e.g. 192.168.1.42:49152)") }
            return
        }
        connectWifiMultiplayer(parsed.first, parsed.second)
    }

    fun startBluetoothMultiplayerHost() {
        viewModelScope.launch {
            if (_uiState.value.linkedPeerGame != null) {
                stopLinkedPeerDevice()
            }
            remoteLinkManager.startBluetoothHost()
        }
    }

    fun connectBluetoothMultiplayer(deviceAddress: String) {
        viewModelScope.launch {
            if (_uiState.value.linkedPeerGame != null) {
                stopLinkedPeerDevice()
            }
            remoteLinkManager.connectBluetooth(deviceAddress)
        }
    }

    fun connectDiscoveredMultiplayerPeer(peer: DiscoveredPeer) {
        when (peer.transport) {
            com.brickemupy.android.multiplayer.MultiplayerTransportKind.WIFI_LAN ->
                connectWifiMultiplayer(peer.address, peer.port)
            com.brickemupy.android.multiplayer.MultiplayerTransportKind.BLUETOOTH ->
                connectBluetoothMultiplayer(peer.address)
            else -> {}
        }
    }

    fun saveOnlineRelayUrl(url: String) {
        viewModelScope.launch {
            settingsStore.setOnlineRelayUrl(url)
        }
    }

    fun createAndJoinGlobalOnlineRoom(): Pair<String, String> {
        val code = EmugotchiLinkProtocol.generateRoomCode()
        val formatted = EmugotchiLinkProtocol.formatRoomCode(code)
        val invite = EmugotchiLinkProtocol.encodeInviteCode(
            com.brickemupy.android.multiplayer.PublicInternetRelayTransport.PUBLIC_RELAY_SENTINEL,
            code
        )
        joinOnlineRoom(
            com.brickemupy.android.multiplayer.PublicInternetRelayTransport.PUBLIC_RELAY_SENTINEL,
            code
        )
        return formatted to invite
    }

    fun joinGlobalOnlineRoom(roomCode: String) {
        joinOnlineRoom(
            com.brickemupy.android.multiplayer.PublicInternetRelayTransport.PUBLIC_RELAY_SENTINEL,
            roomCode
        )
    }

    fun createAndJoinOnlineRoom(relayUrl: String): String {
        val code = EmugotchiLinkProtocol.generateRoomCode()
        joinOnlineRoom(relayUrl, code)
        return EmugotchiLinkProtocol.formatRoomCode(code)
    }

    fun joinOnlineRoom(relayUrl: String, roomCode: String) {
        viewModelScope.launch {
            val cleanedUrl = relayUrl.trim()
            val isPublic = com.brickemupy.android.multiplayer.PublicInternetRelayTransport.isPublicSentinel(cleanedUrl)
            if (!isPublic && cleanedUrl.isNotEmpty() && cleanedUrl != _uiState.value.prefs.onlineRelayUrl) {
                settingsStore.setOnlineRelayUrl(cleanedUrl)
            }
            if (_uiState.value.linkedPeerGame != null) {
                stopLinkedPeerDevice()
            }
            remoteLinkManager.connectOnlineRoom(cleanedUrl, roomCode)
        }
    }

    fun triggerRemoteMultiplayerBump() {
        remoteLinkManager.triggerRemoteNfcBump()
        _uiState.update { it.copy(statusMessage = "Triggered synced NFC / Bump on both phones") }
    }

    fun disconnectRemoteMultiplayer() {
        remoteLinkManager.disconnect(silent = false)
    }

    fun checkWearCompanionVersion() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { wearSyncManager.requestConnectedWatchVersions() }
        }
    }

    fun dismissWearVersionMismatch() {
        _uiState.update { it.copy(wearVersionMismatch = null) }
    }

    fun openWearCompanionUpdater() {
        _uiState.update {
            it.copy(
                wearVersionMismatch = null,
                destination = AppDestination.CONTROLS,
                statusMessage = "Use Direct Wireless Install or Share APK under Watch Companion to update your watch to v${BuildConfig.VERSION_NAME}."
            )
        }
    }

    // -------------------------------------------------------------------------
    // Experimental On-Device Local Online Relay Server & Shareable Invite Codes
    // -------------------------------------------------------------------------

    fun startEmbeddedRelayServer(port: Int = EmbeddedRelayServer.DEFAULT_PORT, publicHostOverride: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            val room = EmugotchiLinkProtocol.generateRoomCode()
            val ok = embeddedRelayServer.start(port = port, roomCode = room, publicHostOverride = publicHostOverride)
            if (ok) {
                val localUrl = "ws://127.0.0.1:${embeddedRelayServer.boundPort}"
                withContext(Dispatchers.Main) {
                    joinOnlineRoom(localUrl, room)
                    _uiState.update {
                        it.copy(statusMessage = "Local relay server started on port ${embeddedRelayServer.boundPort} — share your Invite Code!")
                    }
                }
            }
        }
    }

    fun stopEmbeddedRelayServer() {
        viewModelScope.launch(Dispatchers.IO) {
            embeddedRelayServer.stop()
        }
        if (_uiState.value.remoteLinkState.transportKind == com.brickemupy.android.multiplayer.MultiplayerTransportKind.ONLINE_RELAY) {
            remoteLinkManager.disconnect(silent = false)
        }
    }

    fun updateEmbeddedRelayHost(publicHostOverride: String) {
        embeddedRelayServer.updatePublicHost(publicHostOverride)
    }

    fun joinWithInviteCode(rawInvite: String): Boolean {
        val decoded = EmugotchiLinkProtocol.decodeInviteCode(rawInvite)
        if (decoded == null) {
            _uiState.update { it.copy(errorMessage = "Invalid Invite Code. Paste a full EMUG1-... code shared by the host.") }
            return false
        }
        val (url, room) = decoded
        joinOnlineRoom(url, room)
        _uiState.update { it.copy(statusMessage = "Joining invited room ${EmugotchiLinkProtocol.formatRoomCode(room)}...") }
        return true
    }

    // -------------------------------------------------------------------------
    // MyMeets / Mixing Meets BLE Peripheral Bridge (ON / Meets / Some)
    // -------------------------------------------------------------------------

    fun toggleMeetsBleServer(enable: Boolean) {
        val core = colorSession.getActiveCore() as? NijiiroColorCore
        if (enable) {
            val started = meetsBleServer.start()
            if (started) {
                core?.attachBleModule(meetsBleServer.module)
                _uiState.update { it.copy(statusMessage = "MyMeets / Mixing Meets BLE ready — open App on your Meets/ON!") }
            }
        } else {
            core?.attachBleModule(null)
            meetsBleServer.stop()
            _uiState.update { it.copy(statusMessage = "MyMeets / Mixing Meets BLE turned off") }
        }
    }

    // -------------------------------------------------------------------------
    // Real Hardware USB-UART Bridge (Paradise & Paradise My Lab)
    // -------------------------------------------------------------------------

    fun scanUsbUartDevices() {
        usbSerialUartManager.scanDevices()
    }

    fun connectUsbUart() {
        val ok = usbSerialUartManager.connect()
        if (ok) {
            (colorSession.getActiveCore() as? CapybaraColorCore)?.setExternalUartBridge(usbSerialUartManager)
            _uiState.update { it.copy(statusMessage = "Connected USB-UART at ${usbSerialUartManager.state.value.baudRate} baud") }
        }
    }

    fun disconnectUsbUart() {
        usbSerialUartManager.disconnect()
        _uiState.update { it.copy(statusMessage = "Disconnected USB-UART hardware link") }
    }

    fun setUsbUartBaud(baud: Int) {
        usbSerialUartManager.setBaudRate(baud)
    }

    // -------------------------------------------------------------------------
    // TamaCube Mods (Ezgotchi +9,999 GP, Tap to Pet, Bundled & Custom .tmod)
    // -------------------------------------------------------------------------

    fun refreshModsState() {
        val active = _uiState.value.activeGame
        val core = if (isColorSessionActive) colorSession.getActiveCore() else null
        viewModelScope.launch(Dispatchers.IO) {
            val ezSup = TamaModsManager.supportsEzgotchi(core)
            val petSup = TamaModsManager.supportsTapToPet(core, active?.colorDeviceKeyOverride)
            val tmodSup = TamaModsManager.supportsTmodPatches(core)
            val pts = if (ezSup) runCatching { TamaModsManager.readPoints(core) }.getOrNull() else null
            val allowedDevs = if (active != null) {
                TamaModsManager.tamaCubeModDeviceKeys(core, active.id, active.colorDeviceKeyOverride)
            } else emptyList()
            val allMods = TamaModsManager.loadAvailableTmods(appContext)
            val catalogEntries = allMods.map { mod ->
                val applied = appliedTmodBackups.containsKey(mod.fileName)
                val fit = when {
                    applied -> TamaModsManager.ModFit.FITS
                    core == null || !tmodSup -> TamaModsManager.ModFit.OTHER_GAME
                    else -> {
                        val romArr = when (core) {
                            is com.brickemupy.android.cores.s1c33.S1C33ColorCore -> core.getS1C33State().rom
                            is NijiiroColorCore -> core.getMachine().sys.ram
                            else -> null
                        }
                        val romLen = when (core) {
                            is com.brickemupy.android.cores.s1c33.S1C33ColorCore -> core.getS1C33State().rom.size
                            is NijiiroColorCore -> com.brickemupy.android.cores.nijiiro.NijiiroConst.FLASH_SIZE
                            else -> 0
                        }
                        if (romArr != null && romLen > 0) {
                            TamaModsManager.matchTmod(mod, romArr, romLen, allowedDevs).first
                        } else TamaModsManager.ModFit.OTHER_GAME
                    }
                }
                TamaModsManager.ModCatalogEntry(
                    fileName = mod.fileName,
                    name = mod.name,
                    author = mod.author,
                    about = mod.about,
                    version = mod.version,
                    supportedDevices = mod.supportedDevices,
                    isBundled = mod.isBundled,
                    fit = fit,
                    isApplied = applied
                )
            }
            _uiState.update {
                it.copy(
                    availableMods = catalogEntries,
                    ezgotchiPoints = pts,
                    ezgotchiSupported = ezSup,
                    tapToPetSupported = petSup,
                    tmodSupported = tmodSup
                )
            }
        }
    }

    fun giveEzgotchiPoints() {
        val core = if (isColorSessionActive) colorSession.getActiveCore() else null
        viewModelScope.launch(Dispatchers.IO) {
            val (ok, msg) = TamaModsManager.addEzgotchiPoints(core)
            val updatedPts = runCatching { TamaModsManager.readPoints(core) }.getOrNull()
            _uiState.update {
                it.copy(
                    ezgotchiPoints = updatedPts,
                    statusMessage = if (ok) msg else null,
                    errorMessage = if (!ok) msg else null
                )
            }
        }
    }

    fun toggleTapToPet(enabled: Boolean) {
        _uiState.update {
            it.copy(
                tapToPetEnabled = enabled,
                statusMessage = if (enabled) {
                    "Tap to Pet active — tap the LCD to call your Tama, then rub across the screen to pet!"
                } else {
                    "Tap to Pet disabled"
                }
            )
        }
    }

    fun onTapToPetCall() {
        if (!_uiState.value.tapToPetEnabled || _uiState.value.isStopped || _uiState.value.isPaused) return
        triggerHaptic(_uiState.value.prefs.globalControls.hapticStrength)
        // TamaCube exclamation chirp (A5 -> D6 -> A6, petting.cpp:283)
        val now = System.nanoTime() / 1_000_000_000.0
        val b = com.brickemupy.android.cores.KotlinAudioBatchBuilder(8)
        b.emitTone(channel = 1, freq = 880.3, amplitude = 0.55, goalTimeSec = now, durationSec = 0.06, square = true)
        b.emitTone(channel = 1, freq = 1174.8, amplitude = 0.55, goalTimeSec = now + 0.065, durationSec = 0.035, square = true)
        b.emitTone(channel = 1, freq = 1760.6, amplitude = 0.55, goalTimeSec = now + 0.105, durationSec = 0.065, square = true)
        if (!PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
            audioEngine.submitBatch(b.drain())
        }
        _uiState.update { it.copy(statusMessage = "Calling Tamagotchi — rub the LCD to pet!") }
    }

    fun onTapToPetStroke(strokeCount: Int) {
        if (!_uiState.value.tapToPetEnabled || _uiState.value.isStopped || _uiState.value.isPaused) return
        val now = System.nanoTime() / 1_000_000_000.0
        val b = com.brickemupy.android.cores.KotlinAudioBatchBuilder(8)
        if (strokeCount % 3 == 0) {
            // Happy reward tune (TamaCube petting.cpp:297) + safe happiness boost
            b.emitTone(channel = 1, freq = 1318.6, amplitude = 0.6, goalTimeSec = now, durationSec = 0.04, square = true)
            b.emitTone(channel = 1, freq = 1396.6, amplitude = 0.6, goalTimeSec = now + 0.045, durationSec = 0.04, square = true)
            b.emitTone(channel = 1, freq = 1662.2, amplitude = 0.6, goalTimeSec = now + 0.11, durationSec = 0.04, square = true)
            b.emitTone(channel = 1, freq = 1760.6, amplitude = 0.6, goalTimeSec = now + 0.155, durationSec = 0.07, square = true)
            triggerHaptic(_uiState.value.prefs.globalControls.hapticStrength)
            val core = if (isColorSessionActive) colorSession.getActiveCore() else null
            val (_, msg) = TamaModsManager.applyTapToPetHappinessReward(core)
            _uiState.update { it.copy(statusMessage = msg) }
        } else {
            // Gentle stroking trill (TamaCube petting.cpp:285)
            b.emitTone(channel = 1, freq = 1475.0, amplitude = 0.45, goalTimeSec = now, durationSec = 0.04, square = true)
            b.emitTone(channel = 1, freq = 1571.0, amplitude = 0.45, goalTimeSec = now + 0.045, durationSec = 0.045, square = true)
        }
        if (!PhoneWearMirrorHub.shouldRouteAudioToWatch()) {
            audioEngine.submitBatch(b.drain())
        }
    }

    fun toggleTmodPatch(fileName: String) {
        val active = _uiState.value.activeGame ?: return
        val core = if (isColorSessionActive) colorSession.getActiveCore() else null
        if (core == null) return
        viewModelScope.launch(Dispatchers.IO) {
            val existing = appliedTmodBackups.remove(fileName)
            if (existing != null) {
                TamaModsManager.revertTmodFromCore(existing, core)
                _uiState.update { it.copy(statusMessage = "Disabled mod: ${existing.modName}") }
            } else {
                val mod = TamaModsManager.loadAvailableTmods(appContext).firstOrNull { it.fileName == fileName }
                if (mod == null) {
                    _uiState.update { it.copy(errorMessage = "Mod file not found: $fileName") }
                    return@launch
                }
                val allowed = TamaModsManager.tamaCubeModDeviceKeys(core, active.id, active.colorDeviceKeyOverride)
                val (backup, msg) = TamaModsManager.applyTmodToCore(mod, core, allowed)
                if (backup != null) {
                    appliedTmodBackups[fileName] = backup
                    _uiState.update { it.copy(statusMessage = msg) }
                } else {
                    _uiState.update { it.copy(errorMessage = msg) }
                }
            }
            refreshModsState()
        }
    }

    fun importCustomTmod(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Unable to read selected file")
                val rawName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "custom_mod.tmod"
                val safeName = if (rawName.endsWith(".tmod", ignoreCase = true)) rawName else "$rawName.tmod"
                val parsed = TamaModsManager.parseTmod(bytes, safeName, isBundled = false)
                if (parsed == null) {
                    _uiState.update { it.copy(errorMessage = "Selected file is not a valid TamaCube .tmod package.") }
                    return@launch
                }
                val dest = File(TamaModsManager.userModsDir(appContext), safeName)
                dest.writeBytes(bytes)
                _uiState.update { it.copy(statusMessage = "Imported mod: ${parsed.name} (${parsed.version})") }
                refreshModsState()
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Could not import .tmod: ${e.message}") }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        pixCameraController.stop()
        usbIrdaManager.unregister()
        usbSerialUartManager.shutdown()
        meetsBleServer.stop()
        embeddedRelayServer.stop()
        remoteLinkManager.shutdown()
        PhoneWearMirrorHub.setMainAppForeground(false)
        PhoneWearMirrorHub.setKeepAliveEngineActive(false)
        PhoneWearMirrorHub.registerForegroundInputHandler(null)
        BrickWidgetLiveService.setMainAppForeground(false)
        BrickWidgetLiveService.setKeepAliveEngineActive(appContext, false)
        EmugotchiKeepAliveService.stop(appContext)
        stopLinkedPeerInternal()
        colorSession.stop()
        bridge.stopSession()
        audioEngine.stop()
    }
}
