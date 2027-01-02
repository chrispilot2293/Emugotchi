package com.brickemupy.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.format.DateFormat
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.brickemupy.android.emulation.AudioEngine
import com.brickemupy.android.emulation.EmulatorBridge
import com.brickemupy.android.emulation.EmulatorCallbacks
import com.brickemupy.android.emulation.TamaColorCallbacks
import com.brickemupy.android.emulation.TamaColorSession
import com.brickemupy.android.model.ControlDefaults
import com.brickemupy.android.model.GlobalControlSettings
import com.brickemupy.android.renderer.BrickHandheldView
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Wear OS Companion Activity supporting TWO seamless modes + Swipe/Multi-Finger Controls + Inverted AMOLED AOD:
 *  1. Real-Time Live Phone Mirror (default when paired phone is connected):
 *     - Phone runs the emulator at 100% full speed (including SPLB32, S1C33, ON/Meets, Paradise!)
 *     - Streams tiny 256–512 byte raw VRAM frames (or RGB Color frames) + Watch Speaker audio
 *     - Watch renders razor-sharp native vector SVG LCD locally (0% watch CPU!)
 *     - Swipe Right = A, Single Tap = B, Swipe Left = C, 2-Finger Tap = A+C, 2-Finger Double Tap = A+B
 *     - Angel / Umino / Morino Shell-Tap Sensor: Double Finger+Thumb Pinch Gesture, Fast Center Display Taps, or Mic Audio!
 *  2. Standalone Local Watch Mode (when away from phone or toggled in menu):
 *     - Runs directly from local watch internal storage in pure Kotlin ART (supports Vintage, Connection, AND Color Tamagotchis!).
 *  3. Always-On Display (AOD) Ambient Mode:
 *     - Automatically renders pure #000000 AMOLED black with inverted active pixels (Pure White or selected color).
 */
class WearMainActivity : ComponentActivity(), MessageClient.OnMessageReceivedListener {

    private enum class WatchTransportMode(val shortBadge: String) {
        BLUETOOTH("BT • "),
        WIFI_DIRECT("WIFI • "),
        CLOUD_SYNC("CLOUD • "),
        LOCAL("")
    }

    private lateinit var store: WearSyncedStore
    private lateinit var bridge: EmulatorBridge
    private val colorSession = TamaColorSession()
    private lateinit var audioEngine: AudioEngine
    private lateinit var networkClient: WatchNetworkMirrorClient
    private lateinit var shellTapDetector: WatchShellTapDetector
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var viewRef: WeakReference<BrickHandheldView>? = null
    private var colorLcdViewRef: WeakReference<WearColorLcdView>? = null
    private var currentItem: WearGameItem? = null
    @Volatile
    private var isLocalColorActive: Boolean = false
    @Volatile
    private var latestVram: ByteArray? = null
    @Volatile
    private var aodStableVram: ByteArray? = null
    @Volatile
    private var aodBlankSinceMs: Long = 0L
    @Volatile
    private var isLiveMirrorActive: Boolean = false
    @Volatile
    private var connectedPhoneNodeId: String? = null
    @Volatile
    private var lastVramSaveMs: Long = 0L
    @Volatile
    private var lastAmbientRedrawMs: Long = 0L
    @Volatile
    private var activeShellSensorBtn: String? = null
    @Volatile
    private var shellTapTriggerCallback: ((String, String) -> Unit)? = null

    private var transportModeState by mutableStateOf(WatchTransportMode.LOCAL)
    private var isAmbientState by mutableStateOf(false)
    private var burnInProtection by mutableStateOf(false)
    private var ambientTick by mutableIntStateOf(0)
    private var ambientVramTick by mutableIntStateOf(0)
    private var micPermissionTick by mutableIntStateOf(0)
    private var hasColorFrameState by mutableStateOf(false)

    private fun pressLocal(id: String) {
        if (isLocalColorActive) colorSession.pressButton(id) else bridge.pressButton(id)
    }

    private fun releaseLocal(id: String) {
        if (isLocalColorActive) colorSession.releaseButton(id) else bridge.releaseButton(id)
    }

    private fun pauseLocal() {
        if (isLocalColorActive) colorSession.pause() else bridge.pause()
    }

    private fun resumeLocal() {
        if (isLocalColorActive) colorSession.resume() else bridge.resume()
    }

    private fun exportLocalState(): ByteArray? =
        if (isLocalColorActive) colorSession.exportStateBytes() else bridge.exportStateBytes()

    private fun stopLocalEngines() {
        colorSession.stop()
        bridge.stopSession()
        isLocalColorActive = false
    }

    private val colorPixelPaint = android.graphics.Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
    }

    private val attentionDetector = com.brickemupy.android.emulation.AttentionCallDetector { reason ->
        val name = currentItem?.displayName ?: "Emugotchi"
        WearAttentionNotifier.notifyAttentionCall(applicationContext, name, reason)
    }

    private fun hasAnyActivePixel(vram: ByteArray): Boolean {
        for (b in vram) {
            if (b.toInt() != 0) return true
        }
        return false
    }

    private fun updateAodStableVram(vram: ByteArray, nowMs: Long) {
        if (hasAnyActivePixel(vram)) {
            aodStableVram = vram
            aodBlankSinceMs = 0L
        } else if (aodStableVram == null) {
            aodStableVram = vram
        } else {
            if (aodBlankSinceMs == 0L) {
                aodBlankSinceMs = nowMs
            } else if (nowMs - aodBlankSinceMs >= 2500L) {
                aodStableVram = vram
            }
        }
    }

    @Deprecated("Handled via ActivityCompat.requestPermissions for Wear OS compatibility")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4091 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            micPermissionTick++
        }
    }

    private val ambientCallback = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            val nowMs = SystemClock.uptimeMillis()
            val id = currentItem?.id
            val snap = latestVram ?: id?.let { WearLiveVramCache.get(it) ?: store.loadLastVram(it) }
            if (snap != null) {
                updateAodStableVram(snap.copyOf(), nowMs)
            }
            aodBlankSinceMs = 0L
            lastAmbientRedrawMs = nowMs
            isAmbientState = true
            burnInProtection = ambientDetails.burnInProtectionRequired
            ambientTick++
            shellTapDetector.stop()
            // Mute speaker while wrist is down, but keep live VRAM updating cleanly at 1 Hz if enabled!
            audioEngine.setMuted(true)
            audioEngine.reset()
            if (!store.liveAodRefresh) {
                if (isLiveMirrorActive) {
                    stopPhoneMirrorSessionAsync()
                } else {
                    pauseLocal()
                }
            }
            val vram = aodStableVram ?: latestVram
            if (id != null && vram != null) {
                WearLiveVramCache.put(id, vram)
                ioScope.launch {
                    store.saveLastVram(id, vram)
                    BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                }
            }
        }

        override fun onUpdateAmbient() {
            ambientTick++
            ambientVramTick++
        }

        override fun onExitAmbient() {
            isAmbientState = false
            aodBlankSinceMs = 0L
            audioEngine.setMuted(store.audioMuted)
            (latestVram ?: aodStableVram)?.let { v ->
                runOnUiThread { viewRef?.get()?.updateVram(v, instant = true) }
            }
            if (isLiveMirrorActive) {
                if (!store.liveAodRefresh || (!networkClient.isConnected() && connectedPhoneNodeId == null)) {
                    ioScope.launch { startPhoneMirrorSession() }
                }
            } else {
                resumeLocal()
            }
        }
    }

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.brickemupy.android.cores.t7.T7SvgOverlay.init(applicationContext)
        lifecycle.addObserver(AmbientLifecycleObserver(this, ambientCallback))

        store = WearSyncedStore(applicationContext)
        attentionDetector.setEnabled(store.attentionAlertsEnabled)
        bridge = EmulatorBridge(applicationContext)
        audioEngine = AudioEngine().apply {
            setMuted(store.audioMuted)
            start()
        }
        shellTapDetector = WatchShellTapDetector(applicationContext) { sourceLabel ->
            val sensorBtn = activeShellSensorBtn ?: return@WatchShellTapDetector
            runOnUiThread {
                shellTapTriggerCallback?.invoke(sensorBtn, sourceLabel)
            }
        }
        networkClient = WatchNetworkMirrorClient(
            context = applicationContext,
            onVram = { data -> handleIncomingLiveVram(data) },
            onAudio = { data -> handleIncomingLiveAudio(data) },
            onAudioReset = { audioEngine.reset() },
            onBundle = { zipBytes ->
                val syncedId = runCatching { store.unpackSyncedBundle(zipBytes) }.getOrNull()
                if (syncedId != null) {
                    WearSceneCache.invalidate(syncedId)
                    WearSyncBus.notifyBundleReceived(syncedId)
                    if (store.liveMirrorMode) {
                        BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                    }
                }
            },
            onDisconnected = {
                if (transportModeState == WatchTransportMode.WIFI_DIRECT) {
                    transportModeState = WatchTransportMode.LOCAL
                }
            },
            onCatalog = { catalogBytes ->
                if (catalogBytes.isNotEmpty()) {
                    store.saveRemoteCatalog(catalogBytes.toString(Charsets.UTF_8))
                    WearSyncBus.notifyCatalogUpdated()
                }
            },
            onColorFrame = { frameBytes -> handleIncomingLiveColor(frameBytes) }
        )

        setContent {
            MaterialTheme {
                WearEmulatorApp()
            }
        }
    }

    @Volatile private var isParadisePlaying: Boolean = false
    @Volatile private var isMenuShowing: Boolean = false
    @Volatile private var rotaryZoomCallback: ((Int) -> Unit)? = null
    private var activityRotaryAccum: Float = 0f
    private var lastRotaryStepMs: Long = 0L

    // Single-slot conflating off-thread JPEG decoder so incoming mirror frames never block the UI/Binder thread
    private val pendingMirrorColorBytes = java.util.concurrent.atomic.AtomicReference<ByteArray?>(null)
    private val mirrorColorDecodeBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean {
        if (event != null &&
            event.action == MotionEvent.ACTION_SCROLL &&
            event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER) &&
            isParadisePlaying &&
            !isMenuShowing &&
            !isAmbientState
        ) {
            val delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (delta != 0f) {
                val nowMs = SystemClock.uptimeMillis()
                // Reset accumulator if user reversed rotation direction or paused between twists
                if ((activityRotaryAccum > 0f && delta < 0f) || (activityRotaryAccum < 0f && delta > 0f) || (nowMs - lastRotaryStepMs > 450L)) {
                    activityRotaryAccum = 0f
                }
                activityRotaryAccum += delta
                val threshold = if (::store.isInitialized && store.paradiseRotaryMode == "samsung") 0.75f else 0.85f
                if (abs(activityRotaryAccum) >= threshold && (nowMs - lastRotaryStepMs) >= 120L) {
                    // On Wear OS, upward crown rotation reports negative AXIS_SCROLL (scroll down = positive);
                    // reverse sign so Crown Up / Bezel Left zooms IN (+1) and Crown Down / Bezel Right zooms OUT (-1).
                    val dir = if (activityRotaryAccum < 0f) +1 else -1
                    activityRotaryAccum = 0f
                    lastRotaryStepMs = nowMs
                    rotaryZoomCallback?.invoke(dir)
                }
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val sensorBtn = activeShellSensorBtn
        val mode = if (::store.isInitialized) store.shellTapSensorMode else "off"
        if (sensorBtn != null && (mode == "both" || mode == "pinch") &&
            (keyCode == KeyEvent.KEYCODE_STEM_PRIMARY || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        ) {
            shellTapTriggerCallback?.invoke(sensorBtn, "GESTURE TAP!")
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun notifyAmbientFrameIfNeeded(nowMs: Long) {
        if (isAmbientState && store.liveAodRefresh && (nowMs - lastAmbientRedrawMs >= 1000L)) {
            lastAmbientRedrawMs = nowMs
            runOnUiThread { ambientVramTick++ }
        }
    }

    private fun handleIncomingLiveColor(encodedBytes: ByteArray) {
        if (!isLiveMirrorActive || encodedBytes.isEmpty()) return
        val gameId = currentItem?.id
        if (gameId != null) {
            WearLiveColorCache.put(gameId, encodedBytes)
        }
        pendingMirrorColorBytes.set(encodedBytes)
        if (mirrorColorDecodeBusy.compareAndSet(false, true)) {
            ioScope.launch {
                try {
                    while (true) {
                        val bytes = pendingMirrorColorBytes.getAndSet(null) ?: break
                        val decoded = runCatching {
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                        if (decoded != null) {
                            colorLcdViewRef?.get()?.updateBitmap(decoded)
                            if (!hasColorFrameState) {
                                runOnUiThread { hasColorFrameState = true }
                            }
                        }
                        if (pendingMirrorColorBytes.get() == null) break
                    }
                } finally {
                    mirrorColorDecodeBusy.set(false)
                }
            }
        }
    }

    private fun handleIncomingLiveVram(data: ByteArray) {
        if (!isLiveMirrorActive || data.isEmpty()) return
        val copy = data.copyOf()
        val now = SystemClock.uptimeMillis()
        latestVram = copy
        updateAodStableVram(copy, now)
        val gameId = currentItem?.id
        if (gameId != null) {
            WearLiveVramCache.put(gameId, copy)
        }
        if (isAmbientState) {
            notifyAmbientFrameIfNeeded(now)
        } else {
            runOnUiThread { viewRef?.get()?.updateVram(copy, instant = true) }
        }
        if (gameId != null && now - lastVramSaveMs > 2500L) {
            lastVramSaveMs = now
            ioScope.launch {
                store.saveLastVram(gameId, copy)
            }
        }
    }

    private fun handleIncomingLiveAudio(data: ByteArray) {
        if (!isLiveMirrorActive || isAmbientState || store.audioMuted || data.isEmpty()) return
        val pcmPair = AudioEngine.WireCodec.decodePcm(data)
        if (pcmPair != null) {
            audioEngine.submitPcmSamples(pcmPair.first, pcmPair.second)
            return
        }
        val decoded = AudioEngine.WireCodec.decode(data)
        if (decoded.isNotEmpty()) {
            audioEngine.submitBatch(decoded)
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == WearSyncListenerService.PATH_PLAYABLE_CATALOG && messageEvent.data.isNotEmpty()) {
            store.saveRemoteCatalog(messageEvent.data.toString(Charsets.UTF_8))
            WearSyncBus.notifyCatalogUpdated()
            return
        }
        if (!isLiveMirrorActive) return
        when (messageEvent.path) {
            WearSyncListenerService.PATH_LIVE_VRAM -> handleIncomingLiveVram(messageEvent.data)
            WearSyncListenerService.PATH_LIVE_COLOR -> handleIncomingLiveColor(messageEvent.data)
            WearSyncListenerService.PATH_LIVE_AUDIO -> handleIncomingLiveAudio(messageEvent.data)
            WearSyncListenerService.PATH_LIVE_AUDIO_RESET -> audioEngine.reset()
        }
    }

    private fun pulseHaptic(doublePulse: Boolean = false) {
        val vib = vibrator ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (doublePulse) {
                    vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 14L, 38L, 16L), -1))
                } else {
                    vib.vibrate(VibrationEffect.createOneShot(14L, 145))
                }
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(if (doublePulse) 28L else 14L)
            }
        }
    }

    private fun sendRemoteCommand(cmd: String) {
        if (networkClient.isConnected() && networkClient.sendInput(cmd)) {
            return
        }
        val nodeId = connectedPhoneNodeId
        val payload = cmd.toByteArray(Charsets.UTF_8)
        val client = Wearable.getMessageClient(applicationContext)
        if (nodeId != null) {
            client.sendMessage(nodeId, WearSyncListenerService.PATH_REMOTE_INPUT, payload)
        } else {
            ioScope.launch {
                val phone = findReachablePhoneNode()
                if (phone != null) {
                    connectedPhoneNodeId = phone.id
                    client.sendMessage(phone.id, WearSyncListenerService.PATH_REMOTE_INPUT, payload)
                }
            }
        }
    }

    /**
     * Instructs the paired phone (over Wi-Fi Direct TCP, Bluetooth, or Cloud Sync) to immediately
     * kill its currently running ROM and switch to [gameId] in Live Mirror Mode.
     */
    private suspend fun sendMirrorSwitchGame(gameId: String): Boolean = withContext(Dispatchers.IO) {
        if (networkClient.isConnected() && networkClient.sendInput("SWITCH:$gameId")) {
            return@withContext true
        }
        val phoneId = connectedPhoneNodeId ?: findReachablePhoneNode()?.id?.also { connectedPhoneNodeId = it }
            ?: return@withContext false
        runCatching {
            Wearable.getMessageClient(applicationContext)
                .sendMessage(phoneId, WearSyncListenerService.PATH_MIRROR_SWITCH_GAME, gameId.toByteArray(Charsets.UTF_8))
                .await()
            true
        }.getOrDefault(false)
    }

    private suspend fun findReachablePhoneNode(): com.google.android.gms.wearable.Node? {
        val connected = runCatching { Wearable.getNodeClient(applicationContext).connectedNodes.await() }
            .getOrDefault(emptyList())
        val capNodes = runCatching {
            Wearable.getCapabilityClient(applicationContext)
                .getCapability("brickemupy_phone_companion", com.google.android.gms.wearable.CapabilityClient.FILTER_REACHABLE)
                .await()
                .nodes
        }.getOrDefault(emptySet())
        val all = (connected + capNodes).distinctBy { it.id }
        return all.firstOrNull { it.isNearby } ?: all.firstOrNull()
    }

    /**
     * Live Mirror Connect honoring the user's manual Mirror Transport preference:
     *  - "auto"        : Bluetooth nearby -> Direct Wi-Fi TCP -> Cloud Sync (Wi-Fi / Mobile Data)
     *  - "bluetooth"   : Bluetooth nearby Wearable node only
     *  - "wifi_mobile" : Direct Wi-Fi TCP (mDNS / cached IP) -> Cloud Sync (Wi-Fi / LTE / 5G Mobile Data)
     */
    private suspend fun startPhoneMirrorSession(): Boolean = withContext(Dispatchers.IO) {
        // Cleanly stop any prior transport before connecting on the selected link
        networkClient.disconnect(notify = false)
        connectedPhoneNodeId?.let { oldId ->
            runCatching {
                Wearable.getMessageClient(applicationContext)
                    .sendMessage(oldId, WearSyncListenerService.PATH_MIRROR_STOP, ByteArray(0))
            }
        }
        connectedPhoneNodeId = null

        val transportPref = store.mirrorTransportMode
        val phone = findReachablePhoneNode()

        // Tier 1: Bluetooth nearby Wearable node (used in "auto" or "bluetooth")
        if (transportPref != "wifi_mobile" && phone != null && phone.isNearby) {
            connectedPhoneNodeId = phone.id
            val ok = runCatching {
                Wearable.getMessageClient(applicationContext)
                    .sendMessage(phone.id, WearSyncListenerService.PATH_MIRROR_START, "BT".toByteArray(Charsets.UTF_8))
                    .await()
                true
            }.getOrDefault(false)
            if (ok) {
                transportModeState = WatchTransportMode.BLUETOOTH
                return@withContext true
            }
            connectedPhoneNodeId = null
        }

        if (transportPref == "bluetooth") {
            transportModeState = WatchTransportMode.LOCAL
            return@withContext false
        }

        // Tier 2: Direct Wi-Fi / Hotspot / VPN TCP (auto-discovered via mDNS or cached IP)
        val candidates = listOfNotNull(store.lastPhoneNetworkHost)
        if (networkClient.connectAuto(candidates)) {
            connectedPhoneNodeId = null
            transportModeState = WatchTransportMode.WIFI_DIRECT
            return@withContext true
        }

        // Tier 3: Wi-Fi / Mobile Data (LTE/5G) via Wear OS Cloud Sync
        if (phone != null) {
            connectedPhoneNodeId = phone.id
            val ok = runCatching {
                Wearable.getMessageClient(applicationContext)
                    .sendMessage(phone.id, WearSyncListenerService.PATH_MIRROR_START, "CLOUD".toByteArray(Charsets.UTF_8))
                    .await()
                true
            }.getOrDefault(false)
            if (ok) {
                transportModeState = WatchTransportMode.CLOUD_SYNC
                return@withContext true
            }
            connectedPhoneNodeId = null
        }

        transportModeState = WatchTransportMode.LOCAL
        false
    }

    private fun stopPhoneMirrorSessionAsync() {
        networkClient.disconnect(notify = false)
        val nodeId = connectedPhoneNodeId
        if (nodeId != null) {
            runCatching {
                Wearable.getMessageClient(applicationContext)
                    .sendMessage(nodeId, WearSyncListenerService.PATH_MIRROR_STOP, ByteArray(0))
            }
        }
        transportModeState = WatchTransportMode.LOCAL
    }

    private suspend fun requestSyncFromPhone(): String = withContext(Dispatchers.IO) {
        if (networkClient.isConnected() && networkClient.sendInput("SYNC_REQ")) {
            return@withContext "Pulling active ROM over Wi-Fi…"
        }
        val phone = findReachablePhoneNode() ?: return@withContext "No phone reachable (BT/Wi-Fi/Cloud)"
        val ok = runCatching {
            Wearable.getMessageClient(applicationContext)
                .sendMessage(phone.id, WearSyncListenerService.PATH_REQUEST_SYNC, ByteArray(0))
                .await()
            true
        }.getOrDefault(false)
        if (ok) "Pulling active ROM from phone…" else "Could not reach phone"
    }

    private suspend fun requestBulkRomSyncFromPhone(forceAll: Boolean = false): String = withContext(Dispatchers.IO) {
        val phone = findReachablePhoneNode() ?: return@withContext "No phone reachable for ROM sync"
        val existingIds = if (forceAll) {
            "FORCE"
        } else {
            store.listGames().filter { it.isSyncedFromPhone }.joinToString("\n") { it.id }
        }
        val ok = runCatching {
            Wearable.getMessageClient(applicationContext)
                .sendMessage(
                    phone.id,
                    WearSyncListenerService.PATH_REQUEST_SYNC_ALL,
                    existingIds.toByteArray(Charsets.UTF_8)
                )
                .await()
            true
        }.getOrDefault(false)
        if (ok) "Syncing all phone ROMs to watch…" else "Could not reach phone for ROM sync"
    }

    @Composable
    private fun WearEmulatorApp() {
        val scope = rememberCoroutineScope()
        var games by remember { mutableStateOf<List<WearGameItem>>(emptyList()) }
        var remoteCatalog by remember { mutableStateOf<List<WearRemoteGameEntry>>(store.loadRemoteCatalog()) }
        var mirrorActiveRemote by remember { mutableStateOf<WearRemoteGameEntry?>(null) }
        var activePrepared by remember { mutableStateOf<WearPreparedGame?>(null) }
        var fullScreenLcd by remember { mutableStateOf(store.fullScreenLcdMode) }
        var colorDisplayMode by remember { mutableStateOf(store.colorDisplayMode) }
        var liveMirror by remember { mutableStateOf(store.liveMirrorMode) }
        var mirrorTransport by remember { mutableStateOf(store.mirrorTransportMode) }
        var swipeControls by remember { mutableStateOf(store.swipeControlsEnabled) }
        var wfFullScreen by remember { mutableStateOf(store.watchFaceFullScreenLcd) }
        var wfArcIcons by remember { mutableStateOf(store.watchFaceArcIcons) }
        var classicFullScreenBg by remember { mutableStateOf(store.classicFullScreenBackground) }
        var liveAodRefresh by remember { mutableStateOf(store.liveAodRefresh) }
        var wfAodColorId by remember { mutableStateOf(store.watchFaceAodColorId) }
        var shellTapMode by remember { mutableStateOf(store.shellTapSensorMode) }
        var paradiseRotaryMode by remember { mutableStateOf(store.paradiseRotaryMode) }
        var attentionAlerts by remember { mutableStateOf(store.attentionAlertsEnabled) }
        var muted by remember { mutableStateOf(store.audioMuted) }
        var showSetupWizard by remember { mutableStateOf(!store.wearSetupCompleted) }
        var bulkSyncProgress by remember { mutableStateOf<WearBulkSyncProgress?>(WearSyncBus.bulkSyncProgress.value) }
        var showMenu by remember { mutableStateOf(false) }
        var statusBanner by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(true) }

        fun loadWearGame(item: WearGameItem, useLiveMirror: Boolean) {
            scope.launch {
                loading = true
                showMenu = false
                if (!useLiveMirror || mirrorActiveRemote?.id != item.id) {
                    mirrorActiveRemote = null
                }

                // Stop any previous local engine cleanly (kill old ROM completely!)
                currentItem?.let { prev ->
                    if (!isLiveMirrorActive) {
                        withContext(Dispatchers.IO) {
                            exportLocalState()?.let { store.saveLocalState(prev, it) }
                            stopLocalEngines()
                            audioEngine.reset()
                        }
                    }
                }

                val prepared = runCatching { store.prepareGame(item) }.getOrNull()
                if (prepared == null) {
                    statusBanner = "Could not load ${item.displayName}"
                    loading = false
                    return@launch
                }
                currentItem = item
                store.activeGameId = item.id
                WearSceneCache.invalidate(item.id)
                colorLcdViewRef?.get()?.clearFrame()
                hasColorFrameState = false
                aodStableVram = null
                aodBlankSinceMs = 0L
                attentionDetector.resetForSession(
                    prepared.svgScene,
                    hasDedicatedAttentionIcon = !item.usesFramebufferEngine
                )
                activePrepared = prepared
                loading = false

                // Pre-fill cached frame immediately so display is never blank while connecting
                if (item.usesFramebufferEngine) {
                    WearLiveColorCache.get(item.id)?.let { cachedBytes ->
                        runCatching {
                            android.graphics.BitmapFactory.decodeByteArray(cachedBytes, 0, cachedBytes.size)
                        }.getOrNull()?.let { bmp ->
                            colorLcdViewRef?.get()?.updateBitmap(bmp)
                            hasColorFrameState = true
                        }
                    }
                } else {
                    (WearLiveVramCache.get(item.id) ?: store.loadLastVram(item.id))?.let { cached ->
                        latestVram = cached
                        updateAodStableVram(cached, SystemClock.uptimeMillis())
                        viewRef?.get()?.updateVram(cached, instant = true)
                    }
                }

                if (useLiveMirror) {
                    // Phone-powered Real-Time Mirror: 0% watch CPU!
                    withContext(Dispatchers.IO) {
                        stopLocalEngines()
                        audioEngine.reset()
                    }
                    isLiveMirrorActive = true
                    val ok = startPhoneMirrorSession()
                    if (!ok) {
                        if (!item.usesFramebufferEngine || prepared.hasLocalRom) {
                            // Phone unreachable -> fall back seamlessly to Standalone Local Watch Mode!
                            isLiveMirrorActive = false
                            liveMirror = false
                            store.liveMirrorMode = false
                            statusBanner = "Phone offline — Standalone (no state sync)"
                            startLocalEmulation(prepared) { msg -> statusBanner = msg }
                        } else {
                            isLiveMirrorActive = false
                            liveMirror = false
                            store.liveMirrorMode = false
                            statusBanner = "Sync ${item.displayName} from Phone once to play standalone"
                        }
                    }
                } else {
                    // Standalone local mode: state syncing with phone is completely disabled!
                    isLiveMirrorActive = false
                    stopPhoneMirrorSessionAsync()
                    if (item.usesFramebufferEngine && !prepared.hasLocalRom) {
                        statusBanner = "Sync ${item.displayName} from Phone once to play standalone"
                    } else {
                        startLocalEmulation(prepared) { msg -> statusBanner = msg }
                    }
                }
            }
        }

        // Initial load + publish watch version to phone + automatic first-launch bulk push of phone ROMs
        LaunchedEffect(Unit) {
            ioScope.launch {
                val phone = findReachablePhoneNode()
                if (phone != null) {
                    val payload = "${BuildConfig.VERSION_CODE}|${BuildConfig.VERSION_NAME}".toByteArray(Charsets.UTF_8)
                    runCatching {
                        Wearable.getMessageClient(applicationContext)
                            .sendMessage(phone.id, WearSyncListenerService.PATH_WEAR_VERSION, payload)
                            .await()
                    }
                }
            }
            val list = store.listGames()
            games = list
            remoteCatalog = store.loadRemoteCatalog()
            val first = list.firstOrNull { it.id == store.activeGameId } ?: list.firstOrNull()
            if (first != null) {
                loadWearGame(first, useLiveMirror = liveMirror)
            } else {
                loading = false
            }
            if (!store.initialBulkRomSyncDone) {
                requestBulkRomSyncFromPhone(forceAll = false)
            }
        }

        // Collect live phone -> watch bulk ROM transfer progress
        LaunchedEffect(Unit) {
            WearSyncBus.bulkSyncProgress.collect { prog ->
                bulkSyncProgress = prog
                if (prog != null && prog.finished) {
                    games = store.listGames()
                    remoteCatalog = store.loadRemoteCatalog()
                    delay(3500L)
                    if (WearSyncBus.bulkSyncProgress.value?.finished == true) {
                        WearSyncBus.notifyBulkSyncProgress(null)
                    }
                }
            }
        }

        // Refresh Mirror Mode playable phone catalog whenever phone pushes updates
        LaunchedEffect(Unit) {
            WearSyncBus.catalogUpdated.collect {
                remoteCatalog = store.loadRemoteCatalog()
            }
        }

        // Auto-reload when phone pushes a bundle ONLY in Mirror Mode (Standalone mode ignores phone state sync!)
        LaunchedEffect(Unit) {
            WearSyncBus.bundleReceived.collect { syncedId ->
                val list = store.listGames()
                games = list
                fullScreenLcd = store.fullScreenLcdMode
                // Do not interrupt active gameplay when background bulk ROM push is populating library
                if (bulkSyncProgress != null && bulkSyncProgress?.finished == false) {
                    return@collect
                }
                if (!liveMirror) {
                    // Standalone mode: ROM is available locally, do NOT interrupt or sync state!
                    // Only auto-start if the current item was waiting for its ROM to be synced!
                    val cur = currentItem
                    if (cur != null && cur.id == syncedId && cur.usesFramebufferEngine && !isLocalColorActive) {
                        val refreshed = list.firstOrNull { it.id == syncedId }
                        if (refreshed != null) {
                            loadWearGame(refreshed, useLiveMirror = false)
                        }
                    }
                    return@collect
                }
                val target = list.firstOrNull { it.id == syncedId }
                if (target != null && (currentItem?.id != target.id || !isLiveMirrorActive)) {
                    loadWearGame(target, useLiveMirror = true)
                }
            }
        }

        // Forward background-service live Color frames if any arrive via WearSyncBus
        LaunchedEffect(Unit) {
            WearSyncBus.liveColorReceived.collect { frameBytes ->
                if (isLiveMirrorActive) {
                    handleIncomingLiveColor(frameBytes)
                }
            }
        }

        fun pressActiveButton(id: String) {
            attentionDetector.onUserInput()
            pulseHaptic()
            if (isLiveMirrorActive) {
                sendRemoteCommand("P:$id")
            } else {
                pressLocal(id)
            }
        }

        fun releaseActiveButton(id: String) {
            if (isLiveMirrorActive) {
                sendRemoteCommand("R:$id")
            } else {
                releaseLocal(id)
            }
        }

        fun pulseActiveButton(id: String?, @Suppress("UNUSED_PARAMETER") hudLabel: String) {
            if (id == null) return
            attentionDetector.onUserInput()
            pulseHaptic(doublePulse = false)
            if (isLiveMirrorActive) {
                sendRemoteCommand("PULSE:$id")
            } else {
                scope.launch {
                    pressLocal(id)
                    delay(130L)
                    releaseLocal(id)
                }
            }
        }

        fun comboActiveButtons(id1: String?, id2: String?, @Suppress("UNUSED_PARAMETER") hudLabel: String) {
            val btns = listOfNotNull(id1, id2).distinct()
            if (btns.isEmpty()) return
            pulseHaptic(doublePulse = true)
            if (isLiveMirrorActive) {
                sendRemoteCommand("COMBO:${btns.joinToString(",")}")
            } else {
                scope.launch {
                    btns.forEach { pressLocal(it) }
                    delay(165L)
                    btns.forEach { releaseLocal(it) }
                }
            }
        }

        fun triggerShellTapBurst(sensorBtn: String, @Suppress("UNUSED_PARAMETER") hudLabel: String) {
            pulseHaptic(doublePulse = true)
            if (isLiveMirrorActive) {
                sendRemoteCommand("BURST:$sensorBtn")
            } else {
                scope.launch {
                    repeat(3) {
                        pressLocal(sensorBtn)
                        delay(65L)
                        releaseLocal(sensorBtn)
                        delay(65L)
                    }
                }
            }
        }

        fun triggerParadiseDialZoom(direction: Int) {
            if (direction == 0) return
            attentionDetector.onUserInput()
            pulseHaptic(doublePulse = false)
            if (isLiveMirrorActive) {
                sendRemoteCommand(if (direction > 0) "DIAL:STEP_UP" else "DIAL:STEP_DOWN")
            } else if (isLocalColorActive) {
                colorSession.triggerDialSingleClick(direction)
            }
        }

        fun triggerParadiseDialLongPress() {
            attentionDetector.onUserInput()
            pulseHaptic(doublePulse = true)
            if (isLiveMirrorActive) {
                sendRemoteCommand("DIAL:LONGPRESS")
            } else if (isLocalColorActive) {
                scope.launch {
                    colorSession.pressButton("btnDialPress")
                    delay(1_800L)
                    colorSession.releaseButton("btnDialPress")
                }
            }
        }

        fun setSmartTouch(mask: Int) {
            val clean = mask and 0xF
            if (clean != 0) attentionDetector.onUserInput()
            if (isLiveMirrorActive) {
                sendRemoteCommand("TOUCH:$clean")
            } else if (isLocalColorActive) {
                colorSession.setTouchState(clean)
            }
        }

        fun triggerSmartHomeButton() {
            attentionDetector.onUserInput()
            setSmartTouch(0)
            pulseHaptic(doublePulse = true)
            if (isLiveMirrorActive) {
                sendRemoteCommand("PULSE:btnHome")
            } else if (isLocalColorActive) {
                scope.launch {
                    colorSession.pressButton("btnHome")
                    delay(180L)
                    colorSession.releaseButton("btnHome")
                }
            }
        }

        val currentShellSensorBtn = remember(activePrepared) {
            activePrepared?.buttonIds?.let { ControlDefaults.resolveShellTapSensor(it) }
        }
        LaunchedEffect(currentShellSensorBtn, shellTapMode, isAmbientState, showMenu, micPermissionTick) {
            activeShellSensorBtn = currentShellSensorBtn
            shellTapTriggerCallback = { btn, label -> triggerShellTapBurst(btn, label) }
            val armed = currentShellSensorBtn != null && !isAmbientState && !showMenu && shellTapMode != "off"
            if (armed) {
                val enablePinch = shellTapMode == "both" || shellTapMode == "pinch"
                val enableAudio = shellTapMode == "audio"
                shellTapDetector.start(enablePinchImu = enablePinch, enableMicAudio = enableAudio)
            } else {
                shellTapDetector.stop()
            }
        }

        // Combined Mirror Mode device switcher list (all playable phone ROMs + any locally stored watch ROMs)
        val mirrorSwitchDevices = remember(remoteCatalog, games) {
            val byId = LinkedHashMap<String, WearRemoteGameEntry>()
            for (r in remoteCatalog) byId[r.id] = r
            for (g in games) {
                if (g.id !in byId) byId[g.id] = WearRemoteGameEntry(g.id, g.displayName, g.core)
            }
            byId.values.toList()
        }

        val effectiveActiveId = if (liveMirror) {
            mirrorActiveRemote?.id ?: activePrepared?.item?.id
        } else {
            activePrepared?.item?.id
        }
        val activeIsParadise = activePrepared?.item?.isParadiseTama == true ||
            (liveMirror && mirrorActiveRemote?.isParadiseTama == true)
        val activeIsSmart = activePrepared?.item?.isSmartTama == true ||
            (liveMirror && mirrorActiveRemote?.isSmartTama == true)
        val activeUsesFramebufferEngine = activePrepared?.item?.usesFramebufferEngine == true ||
            (liveMirror && mirrorActiveRemote?.usesFramebufferEngine == true)
        val activeClassicArcProfile = (if (liveMirror) mirrorActiveRemote?.classicArcProfile else null)
            ?: activePrepared?.item?.classicArcProfile
        val activeIsColorTama = activePrepared?.item?.isColorTama == true ||
            (liveMirror && mirrorActiveRemote?.isColorTama == true)

        LaunchedEffect(activeIsParadise, showMenu, liveMirror) {
            isParadisePlaying = activeIsParadise
            isMenuShowing = showMenu
            rotaryZoomCallback = { dir -> triggerParadiseDialZoom(dir) }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (isAmbientState) {
                val prepared = activePrepared
                val tick = ambientTick
                val liveFrameTick = ambientVramTick
                val is24h = DateFormat.is24HourFormat(this@WearMainActivity)
                val nowStr = remember(tick, is24h) {
                    LocalTime.now().format(DateTimeFormatter.ofPattern(if (is24h) "HH:mm" else "h:mm"))
                }
                val aodPixelColor = store.resolveWatchFaceAodPixelColor()
                val shiftX = if (burnInProtection) ((tick % 5) - 2) * 2f else 0f
                val shiftY = if (burnInProtection) (((tick / 5) % 5) - 2) * 2f else 0f

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    if (prepared != null) {
                        Canvas(
                            modifier = Modifier.fillMaxSize()
                        ) {
                            // Subscribe to liveFrameTick so AMOLED AOD updates cleanly at 1 Hz with zero ghosting!
                            @Suppress("UNUSED_VARIABLE")
                            val triggerRedraw = liveFrameTick
                            drawIntoCanvas { c ->
                                c.nativeCanvas.drawColor(android.graphics.Color.BLACK)
                                prepared.svgScene.drawWatchFaceScene(
                                    canvas = c.nativeCanvas,
                                    drawBounds = RectF(0f, 0f, size.width, size.height),
                                    vram = aodStableVram ?: latestVram,
                                    style = store.lcdStyle,
                                    fullScreenLcd = true,
                                    isAmbient = true,
                                    ambientPixelColor = aodPixelColor,
                                    burnInShiftX = shiftX,
                                    burnInShiftY = shiftY,
                                    wrapIconsInArc = wfArcIcons,
                                    fillCircularBackground = false,
                                    topInsetFrac = 0.095f,
                                    bottomInsetFrac = 0f
                                )
                            }
                        }
                    }
                    Text(
                        text = nowStr,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(aodPixelColor),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 6.dp)
                    )
                }
            } else if (showSetupWizard) {
                WearFirstRunWizard(
                    initialColorMode = colorDisplayMode,
                    initialFullScreenLcd = fullScreenLcd,
                    initialArcIcons = wfArcIcons,
                    initialLiveMirror = liveMirror,
                    bulkSyncProgress = bulkSyncProgress,
                    onFinish = { chosenColorMode, chosenFullScreen, chosenArcIcons, chosenLiveMirror ->
                        colorDisplayMode = chosenColorMode
                        store.colorDisplayMode = chosenColorMode
                        colorLcdViewRef?.get()?.displayMode = chosenColorMode
                        fullScreenLcd = chosenFullScreen
                        store.fullScreenLcdMode = chosenFullScreen
                        wfArcIcons = chosenArcIcons
                        store.watchFaceArcIcons = chosenArcIcons
                        swipeControls = true
                        store.swipeControlsEnabled = true
                        val modeChanged = liveMirror != chosenLiveMirror
                        liveMirror = chosenLiveMirror
                        store.liveMirrorMode = chosenLiveMirror
                        store.wearSetupCompleted = true
                        showSetupWizard = false
                        BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                        if (modeChanged) {
                            val item = activePrepared?.item ?: games.firstOrNull()
                            if (item != null) {
                                loadWearGame(item, useLiveMirror = chosenLiveMirror)
                            }
                        }
                        if (!store.initialBulkRomSyncDone) {
                            scope.launch { requestBulkRomSyncFromPhone(forceAll = false) }
                        }
                    }
                )
            } else if (showMenu) {
                WearQuickMenu(
                    store = store,
                    localGames = games,
                    mirrorDevices = mirrorSwitchDevices,
                    activeId = effectiveActiveId,
                    fullScreenLcd = fullScreenLcd,
                    colorDisplayModeLabel = store.colorDisplayModeLabel(colorDisplayMode),
                    isColorTamaActive = activeIsColorTama,
                    isSmartActive = activeIsSmart,
                    liveMirror = liveMirror,
                    mirrorTransportLabel = store.mirrorTransportDisplayName(mirrorTransport),
                    swipeControls = swipeControls,
                    wfFullScreen = wfFullScreen,
                    wfArcIcons = wfArcIcons,
                    classicFullScreenBg = classicFullScreenBg,
                    liveAodRefresh = liveAodRefresh,
                    wfAodColorLabel = store.aodColorDisplayName(wfAodColorId),
                    shellTapLabel = store.shellTapModeDisplayName(shellTapMode),
                    hasShellTapSensor = currentShellSensorBtn != null,
                    paradiseRotaryLabel = store.paradiseRotaryDisplayName(paradiseRotaryMode),
                    isParadiseActive = activeIsParadise,
                    attentionAlerts = attentionAlerts,
                    muted = muted,
                    bulkSyncProgress = bulkSyncProgress,
                    onToggleParadiseRotaryMode = {
                        paradiseRotaryMode = store.toggleParadiseRotaryMode()
                    },
                    onToggleAttentionAlerts = {
                        val next = !attentionAlerts
                        attentionAlerts = next
                        store.attentionAlertsEnabled = next
                        attentionDetector.setEnabled(next)
                    },
                    onToggleLiveMirror = {
                        val next = !liveMirror
                        liveMirror = next
                        store.liveMirrorMode = next
                        if (!next) mirrorActiveRemote = null
                        val item = activePrepared?.item ?: games.firstOrNull()
                        if (item != null) {
                            loadWearGame(item, useLiveMirror = next)
                        } else {
                            showMenu = false
                        }
                    },
                    onCycleMirrorTransport = {
                        val next = store.cycleMirrorTransportMode()
                        mirrorTransport = next
                        if (liveMirror && isLiveMirrorActive) {
                            scope.launch {
                                val ok = startPhoneMirrorSession()
                                if (!ok) {
                                    statusBanner = "${store.mirrorTransportDisplayName(next)} unavailable"
                                }
                            }
                        }
                    },
                    onToggleSwipeControls = {
                        val next = !swipeControls
                        swipeControls = next
                        store.swipeControlsEnabled = next
                    },
                    onToggleFullScreen = {
                        fullScreenLcd = !fullScreenLcd
                        store.fullScreenLcdMode = fullScreenLcd
                        showMenu = false
                    },
                    onCycleColorDisplayMode = {
                        val next = store.cycleColorDisplayMode()
                        colorDisplayMode = next
                        BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                    },
                    onToggleWatchFaceShell = {
                        val next = !wfFullScreen
                        wfFullScreen = next
                        store.watchFaceFullScreenLcd = next
                        BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                    },
                    onToggleArcIcons = {
                        val next = !wfArcIcons
                        wfArcIcons = next
                        store.watchFaceArcIcons = next
                        BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                    },
                    onToggleClassicFullScreenBg = {
                        val next = !classicFullScreenBg
                        classicFullScreenBg = next
                        store.classicFullScreenBackground = next
                        BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                    },
                    onToggleLiveAod = {
                        val next = !liveAodRefresh
                        liveAodRefresh = next
                        store.liveAodRefresh = next
                    },
                    onCycleWatchFaceAodColor = {
                        wfAodColorId = store.cycleWatchFaceAodColor()
                        BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                    },
                    onCycleShellTapMode = {
                        val next = store.cycleShellTapMode()
                        shellTapMode = next
                        if (next == "audio" &&
                            ContextCompat.checkSelfPermission(this@WearMainActivity, Manifest.permission.RECORD_AUDIO)
                            != PackageManager.PERMISSION_GRANTED
                        ) {
                            ActivityCompat.requestPermissions(
                                this@WearMainActivity,
                                arrayOf(Manifest.permission.RECORD_AUDIO),
                                4091
                            )
                        }
                    },
                    onToggleMute = {
                        muted = !muted
                        store.audioMuted = muted
                        audioEngine.setMuted(muted)
                    },
                    onPullFromPhone = {
                        showMenu = false
                        scope.launch { statusBanner = requestSyncFromPhone() }
                    },
                    onSyncAllRoms = {
                        scope.launch {
                            statusBanner = requestBulkRomSyncFromPhone(forceAll = false)
                        }
                    },
                    onOpenSetupWizard = {
                        showMenu = false
                        showSetupWizard = true
                    },
                    onSyncClock = {
                        if (isLiveMirrorActive) sendRemoteCommand("CLOCK")
                        else if (isLocalColorActive) colorSession.syncClockNow(notify = true)
                        else bridge.syncClockToAndroidNow(force = true)
                        showMenu = false
                    },
                    onReset = {
                        if (isLiveMirrorActive) sendRemoteCommand("RESET")
                        else {
                            if (isLocalColorActive) colorSession.reset() else bridge.reset()
                            audioEngine.reset()
                        }
                        showMenu = false
                    },
                    onStopRom = {
                        showMenu = false
                        mirrorActiveRemote = null
                        scope.launch {
                            val prev = currentItem
                            withContext(Dispatchers.IO) {
                                if (!isLiveMirrorActive && prev != null) {
                                    exportLocalState()?.let { store.saveLocalState(prev, it) }
                                }
                                stopLocalEngines()
                                audioEngine.reset()
                            }
                            if (isLiveMirrorActive) {
                                stopPhoneMirrorSessionAsync()
                            }
                            activePrepared = null
                            currentItem = null
                            colorLcdViewRef?.get()?.clearFrame()
                            hasColorFrameState = false
                            statusBanner = "Stopped ROM"
                        }
                    },
                    onSelectMirrorDevice = { selected ->
                        // Stay in Mirror Mode and automatically switch the phone to this device (killing the old ROM)!
                        showMenu = false
                        mirrorActiveRemote = selected
                        scope.launch {
                            statusBanner = "Switching phone to ${selected.displayName}…"
                            val ok = sendMirrorSwitchGame(selected.id)
                            if (ok) {
                                val localMatch = games.firstOrNull { it.id == selected.id }
                                if (localMatch != null) {
                                    if (currentItem?.id != localMatch.id) {
                                        val prep = runCatching { store.prepareGame(localMatch) }.getOrNull()
                                        if (prep != null) {
                                            currentItem = localMatch
                                            store.activeGameId = localMatch.id
                                            WearSceneCache.invalidate(localMatch.id)
                                            colorLcdViewRef?.get()?.clearFrame()
                                            hasColorFrameState = false
                                            activePrepared = prep
                                            latestVram = null
                                            audioEngine.reset()
                                            store.loadLastVram(localMatch.id)?.let { viewRef?.get()?.updateVram(it, instant = true) }
                                        }
                                    }
                                } else {
                                    // Phone-only ROM: clear previous frame so incoming live mirror frames render cleanly
                                    colorLcdViewRef?.get()?.clearFrame()
                                    hasColorFrameState = false
                                    latestVram = null
                                    audioEngine.reset()
                                }
                            } else {
                                statusBanner = "Could not reach phone to switch"
                            }
                        }
                    },
                    onSelectStandaloneGame = { selected ->
                        // Standalone mode: state syncing disabled, cleanly kills old ROM and runs locally
                        liveMirror = false
                        store.liveMirrorMode = false
                        mirrorActiveRemote = null
                        loadWearGame(selected, useLiveMirror = false)
                    },
                    onExitApp = { finish() },
                    onClose = { showMenu = false }
                )
            } else {
                val prepared = activePrepared
                if (prepared != null && !loading) {
                    val isColorTama = activeIsColorTama
                    val usesFramebuffer = activeUsesFramebufferEngine
                    val classicArcProfile = activeClassicArcProfile
                    val isParadise = activeIsParadise
                    val isSmart = activeIsSmart
                    val (btnA, btnB, btnC) = remember(prepared.buttonIds) {
                        ControlDefaults.resolveAbcButtons(prepared.buttonIds)
                    }
                    val shellSensorBtn = remember(prepared.buttonIds) {
                        ControlDefaults.resolveShellTapSensor(prepared.buttonIds)
                    }
                    val rapidCenterTracker = remember { RapidCenterTapTracker() }
                    val useCircularFill = (!usesFramebuffer && fullScreenLcd && wfArcIcons && prepared.svgScene.circularLayout != null) ||
                        (classicArcProfile != null && wfArcIcons)

                    if (usesFramebuffer) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WearColorLcdView(ctx).apply {
                                        this.displayMode = colorDisplayMode
                                        this.classicArcProfile = classicArcProfile
                                        this.arcIconsEnabled = wfArcIcons
                                        colorLcdViewRef = WeakReference(this)
                                    }
                                },
                                update = { view ->
                                    view.displayMode = colorDisplayMode
                                    view.classicArcProfile = classicArcProfile
                                    view.arcIconsEnabled = wfArcIcons
                                    colorLcdViewRef = WeakReference(view)
                                }
                            )
                            DisposableEffect(Unit) {
                                onDispose { colorLcdViewRef = null }
                            }
                            if (!hasColorFrameState) {
                                Text(
                                    text = if (liveMirror) {
                                        "Connecting to phone…"
                                    } else if (!prepared.hasLocalRom) {
                                        "Sync ROM from Phone\nto play standalone"
                                    } else {
                                        "Booting ${prepared.item.displayName}…"
                                    },
                                    color = Color(0xFF9EC4BC),
                                    fontSize = 10.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 24.dp)
                                )
                            }
                        }
                    } else {
                        // Edge-to-edge crisp LCD / Handheld View
                        AndroidView(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(
                                    top = if (useCircularFill) 0.dp else if (fullScreenLcd) 18.dp else 6.dp,
                                    bottom = if (useCircularFill) 0.dp else if (fullScreenLcd) 38.dp else 34.dp,
                                    start = if (fullScreenLcd) 0.dp else 4.dp,
                                    end = if (fullScreenLcd) 0.dp else 4.dp
                                ),
                            factory = { ctx ->
                                BrickHandheldView(ctx).apply {
                                    lowPowerWatchMode = true
                                    circularArcIconsMode = wfArcIcons
                                    showDeviceBackgroundInFullScreen = classicFullScreenBg
                                    onButtonPressed = { id -> pressActiveButton(id) }
                                    onButtonReleased = { id -> releaseActiveButton(id) }
                                    viewRef = WeakReference(this)
                                }
                            },
                            update = { view ->
                                val sceneChanged = view.scene !== prepared.svgScene
                                view.lowPowerWatchMode = true
                                view.lcdStyle = store.lcdStyle
                                view.fullScreenLcdMode = fullScreenLcd
                                view.circularArcIconsMode = wfArcIcons
                                view.showDeviceBackgroundInFullScreen = classicFullScreenBg
                                view.controlSettings = GlobalControlSettings(
                                    directFaceplateTouch = !fullScreenLcd && !swipeControls
                                )
                                view.scene = prepared.svgScene
                                if (sceneChanged) {
                                    (latestVram ?: store.loadLastVram(prepared.item.id))?.let {
                                        view.updateVram(it, instant = true)
                                    }
                                }
                                viewRef = WeakReference(view)
                            }
                        )
                        DisposableEffect(Unit) {
                            onDispose { viewRef = null }
                        }
                    }

                    // Tamagotchi Smart Direct 4-Quadrant Capacitive Touch Surface on Wear OS:
                    //   Tap / Drag / Swipe across UL/UR/LL/LR quadrants -> direct capacitive CTS touch mask!
                    //   Long Press main screen (y >= 22%) -> Physical Home Button!
                    //   Long Press top edge (y < 22%) OR Two-Finger Tap -> Watch Quick Menu!
                    val hideBottomQuickBtns = useCircularFill || isSmart || (swipeControls && isColorTama)
                    if (isSmart) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(liveMirror, isSmart) {
                                    val tapMaxMovePx = 22.dp.toPx()
                                    val longPressMs = 520L

                                    fun mapSmartQuad(x: Float, y: Float, prevQuad: Int): Int {
                                        val cx = size.width * 0.5f
                                        val cy = size.height * 0.5f
                                        val hx = size.width * 0.06f
                                        val hy = size.height * 0.06f
                                        val prevRight = (prevQuad and (2 or 8)) != 0
                                        val prevBottom = (prevQuad and (4 or 8)) != 0
                                        val right = if (prevQuad != 0) {
                                            when {
                                                x >= cx + hx -> true
                                                x <= cx - hx -> false
                                                else -> prevRight
                                            }
                                        } else {
                                            x >= cx
                                        }
                                        val bottom = if (prevQuad != 0) {
                                            when {
                                                y >= cy + hy -> true
                                                y <= cy - hy -> false
                                                else -> prevBottom
                                            }
                                        } else {
                                            y >= cy
                                        }
                                        return when {
                                            !bottom && !right -> 1
                                            !bottom && right -> 2
                                            bottom && !right -> 4
                                            else -> 8
                                        }
                                    }

                                    awaitEachGesture {
                                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                                        val startPos = firstDown.position
                                        var maxPointers = 1
                                        var maxMove = 0f
                                        var longPressTriggered = false
                                        var currentQuad = mapSmartQuad(startPos.x, startPos.y, 0)
                                        setSmartTouch(currentQuad)

                                        val longPressJob = scope.launch {
                                            delay(longPressMs)
                                            if (maxPointers == 1 && maxMove <= tapMaxMovePx) {
                                                longPressTriggered = true
                                                setSmartTouch(0)
                                                if (startPos.y < size.height * 0.22f) {
                                                    pulseHaptic(doublePulse = true)
                                                    showMenu = true
                                                } else {
                                                    triggerSmartHomeButton()
                                                }
                                            }
                                        }

                                        try {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val pressedCount = event.changes.count { it.pressed }
                                                if (pressedCount > maxPointers) {
                                                    maxPointers = pressedCount
                                                    if (maxPointers >= 2) {
                                                        longPressJob.cancel()
                                                        setSmartTouch(0)
                                                    }
                                                }
                                                if (maxPointers == 1 && !longPressTriggered) {
                                                    event.changes.firstOrNull { it.id == firstDown.id }?.let { ch ->
                                                        val pos = ch.position
                                                        val dist = (pos - startPos).getDistance()
                                                        if (dist > maxMove) {
                                                            maxMove = dist
                                                            if (maxMove > tapMaxMovePx) longPressJob.cancel()
                                                        }
                                                        if (ch.pressed) {
                                                            val nextQuad = mapSmartQuad(pos.x, pos.y, currentQuad)
                                                            if (nextQuad != currentQuad) {
                                                                currentQuad = nextQuad
                                                                setSmartTouch(nextQuad)
                                                            }
                                                        }
                                                    }
                                                }
                                                event.changes.forEach { it.consume() }
                                                if (pressedCount == 0) break
                                            }
                                        } finally {
                                            longPressJob.cancel()
                                            setSmartTouch(0)
                                        }

                                        if (!longPressTriggered && maxPointers >= 2) {
                                            pulseHaptic(doublePulse = true)
                                            showMenu = true
                                        }
                                    }
                                }
                        )
                    } else if (swipeControls || useCircularFill || isParadise || isColorTama) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(
                                    top = if (useCircularFill || isColorTama) 0.dp else 24.dp,
                                    bottom = if (hideBottomQuickBtns) 0.dp else 38.dp
                                )
                                .pointerInput(btnA, btnB, btnC, shellSensorBtn, shellTapMode, liveMirror, useCircularFill, isParadise) {
                                    val swipeMinPx = 34.dp.toPx()
                                    val tapMaxMovePx = 22.dp.toPx()
                                    val doubleTwoFingerWindowMs = 320L
                                    val longPressMs = 550L
                                    var lastTwoFingerUpMs = 0L
                                    var pendingTwoFingerJob: Job? = null

                                    awaitEachGesture {
                                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                                        val startPos = firstDown.position
                                        val downMs = SystemClock.uptimeMillis()
                                        var lastPos = startPos
                                        var maxPointers = 1
                                        var maxMove = 0f
                                        var longPressTriggered = false

                                        val longPressJob = scope.launch {
                                            delay(longPressMs)
                                            if (maxPointers == 1 && maxMove <= tapMaxMovePx) {
                                                longPressTriggered = true
                                                if (isParadise) {
                                                    if (startPos.y < size.height * 0.35f) {
                                                        pulseHaptic(doublePulse = true)
                                                        showMenu = true
                                                    } else {
                                                        triggerParadiseDialLongPress()
                                                    }
                                                } else {
                                                    pulseHaptic(doublePulse = true)
                                                    showMenu = true
                                                }
                                            }
                                        }

                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val pressedCount = event.changes.count { it.pressed }
                                            if (pressedCount > maxPointers) {
                                                maxPointers = pressedCount
                                                if (maxPointers >= 2) longPressJob.cancel()
                                            }
                                            event.changes.firstOrNull { it.id == firstDown.id }?.let { ch ->
                                                lastPos = ch.position
                                                val dist = (lastPos - startPos).getDistance()
                                                if (dist > maxMove) {
                                                    maxMove = dist
                                                    if (maxMove > tapMaxMovePx) longPressJob.cancel()
                                                }
                                            }
                                            if (maxPointers >= 2 || maxMove > viewConfiguration.touchSlop) {
                                                event.changes.forEach { it.consume() }
                                            }
                                            if (pressedCount == 0) break
                                        }
                                        longPressJob.cancel()
                                        if (longPressTriggered) return@awaitEachGesture

                                        val upMs = SystemClock.uptimeMillis()
                                        if (maxPointers >= 2) {
                                            if (lastTwoFingerUpMs > 0L && (upMs - lastTwoFingerUpMs) <= doubleTwoFingerWindowMs) {
                                                pendingTwoFingerJob?.cancel()
                                                pendingTwoFingerJob = null
                                                lastTwoFingerUpMs = 0L
                                                comboActiveButtons(btnA, btnB, "A + B")
                                            } else {
                                                lastTwoFingerUpMs = upMs
                                                pendingTwoFingerJob?.cancel()
                                                pendingTwoFingerJob = scope.launch {
                                                    delay(doubleTwoFingerWindowMs)
                                                    lastTwoFingerUpMs = 0L
                                                    comboActiveButtons(btnA, btnC, "A + C")
                                                }
                                            }
                                        } else if (upMs - downMs < longPressMs) {
                                            val dx = lastPos.x - startPos.x
                                            val dy = lastPos.y - startPos.y
                                            when {
                                                dx >= swipeMinPx && abs(dx) > abs(dy) * 1.15f -> {
                                                    rapidCenterTracker.reset()
                                                    pulseActiveButton(btnA, "→ A")
                                                }
                                                dx <= -swipeMinPx && abs(dx) > abs(dy) * 1.15f -> {
                                                    rapidCenterTracker.reset()
                                                    pulseActiveButton(btnC, "← C")
                                                }
                                                maxMove <= tapMaxMovePx -> {
                                                    val centerDist = hypot(
                                                        (lastPos.x - size.width * 0.5f).toDouble(),
                                                        (lastPos.y - size.height * 0.5f).toDouble()
                                                    ).toFloat()
                                                    val centerRadius = kotlin.math.min(size.width, size.height) * 0.34f
                                                    val rapidEnabled = shellSensorBtn != null &&
                                                        (shellTapMode == "both" || shellTapMode == "rapid_tap")
                                                    if (rapidEnabled && centerDist <= centerRadius &&
                                                        rapidCenterTracker.recordCenterTap(upMs)
                                                    ) {
                                                        triggerShellTapBurst(shellSensorBtn!!, "SHELL TAP!")
                                                    } else {
                                                        pulseActiveButton(btnB, "• B")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                        )
                    }

                    // Top Menu Pill is HIDDEN on all Color devices (clean full-circle display!) AND when Arc Edge Icons
                    // are active; long-press (or Top-35% hold on Paradise / Top-22% hold or 2-finger tap on Smart) opens Menu.
                    if (!useCircularFill && !isColorTama) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 4.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xBB161D1B))
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        awaitFirstDown()
                                        waitForUpOrCancellation()?.let { showMenu = true }
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = WearIcons.Menu,
                                    contentDescription = "Menu",
                                    tint = if (liveMirror) Color(0xFF7CFFB2) else Color(0xFF8FF7E4),
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = (if (liveMirror) transportModeState.shortBadge.ifEmpty { "LIVE • " } else "") + prepared.item.displayName,
                                    fontSize = 10.sp,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (!useCircularFill && !hideBottomQuickBtns) {
                            // Tactile Bottom Controls Row for Watch Play
                            val quickBtns = remember(prepared.buttonIds) {
                                selectWatchButtons(prepared.buttonIds)
                            }
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                quickBtns.forEach { btnId ->
                                    var pressed by remember(btnId) { mutableStateOf(false) }
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(width = 40.dp, height = 30.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (pressed) Color(0xFF4ED8C0) else Color(0xCC263330)
                                            )
                                            .pointerInput(btnId, liveMirror) {
                                                awaitEachGesture {
                                                    awaitFirstDown(requireUnconsumed = false)
                                                    pressed = true
                                                    pressActiveButton(btnId)
                                                    waitForUpOrCancellation()
                                                    pressed = false
                                                    releaseActiveButton(btnId)
                                                }
                                            }
                                    ) {
                                        Text(
                                            text = ControlDefaults.friendlyLabel(btnId).take(4),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (pressed) Color.Black else Color.White,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (loading) "Loading…" else "Sync a ROM from Phone",
                            color = Color.White,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { showMenu = true }) {
                            Text("Menu", fontSize = 11.sp)
                        }
                    }
                }

                bulkSyncProgress?.takeIf { !it.finished && it.total > 0 }?.let { prog ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp, start = 16.dp, end = 16.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xCC0D2320))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "Syncing ROMs ${prog.done}/${prog.total}",
                            color = Color(0xFF8FF7E4),
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                statusBanner?.let { msg ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xDD101614))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .pointerInput(msg) {
                                awaitEachGesture {
                                    awaitFirstDown()
                                    statusBanner = null
                                }
                            }
                    ) {
                        Text(
                            text = msg,
                            color = Color(0xFF8FF7E4),
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    private suspend fun startLocalEmulation(prepared: WearPreparedGame, onStatus: (String) -> Unit) {
        withContext(Dispatchers.IO) {
            if (prepared.item.usesFramebufferEngine) {
                val romPath = prepared.resolvedRomPath
                if (romPath.isNullOrBlank()) {
                    isLocalColorActive = false
                    onStatus("Sync ${prepared.item.displayName} from Phone once to play standalone")
                    return@withContext
                }
                val devKey = prepared.colorDeviceKey ?: "idl"
                val savPath = prepared.colorSavePath ?: ""
                var lastCacheMs = 0L
                val wearOptimizedCore = WearOptimizedCoreFactory.createOptimizedColorCore(
                    deviceKey = devKey,
                    romPath = romPath,
                    savPath = savPath
                )
                val started = colorSession.start(
                    deviceKey = devKey,
                    romPath = romPath,
                    savPath = savPath,
                    initialStateBytes = prepared.initialStateBytes,
                    autoSync = true,
                    initialStayAwake = store.keepColorDisplayAwake,
                    watchLowPowerMode = true,
                    precreatedCore = wearOptimizedCore,
                    cb = object : TamaColorCallbacks {
                        override fun onFrame(pixelsArgb: IntArray, width: Int, height: Int) {
                            if (isLiveMirrorActive) return
                            val w = width.coerceAtLeast(1)
                            val h = height.coerceAtLeast(1)
                            colorLcdViewRef?.get()?.updatePixels(pixelsArgb, w, h)
                            if (!hasColorFrameState) {
                                runOnUiThread { hasColorFrameState = true }
                            }
                            val now = SystemClock.uptimeMillis()
                            if (now - lastCacheMs >= 4000L) {
                                lastCacheMs = now
                                val snap = pixelsArgb.copyOf(w * h)
                                ioScope.launch {
                                    val jpg = TamaColorSession.encodeFrameJpeg(snap, quality = 60, width = w, height = h)
                                    WearLiveColorCache.put(prepared.item.id, jpg)
                                }
                            }
                        }

                        override fun onAudioBatch(packedEvents: ByteArray) {
                            if (packedEvents.isNotEmpty()) {
                                attentionDetector.onColorActivity(colorSession.isDisplayAwake(), hasAudio = true)
                            }
                        }

                        override fun onPcmAudio(samples: ShortArray, sampleRate: Int) {
                            val hasEnergy = com.brickemupy.android.emulation.AttentionCallDetector.hasSignificantPcmEnergy(samples)
                            attentionDetector.onColorActivity(colorSession.isDisplayAwake(), hasAudio = hasEnergy)
                            if (!isLiveMirrorActive && !isAmbientState && !store.audioMuted) {
                                audioEngine.submitPcmSamples(samples, sampleRate)
                            }
                        }

                        override fun onAudioReset() {
                            audioEngine.reset()
                        }

                        override fun onClockSyncResult(success: Boolean, message: String) {
                            onStatus(message)
                        }

                        override fun onError(message: String) {
                            onStatus(message)
                        }
                    }
                )
                isLocalColorActive = started
                return@withContext
            }

            isLocalColorActive = false
            bridge.startSession(
                configJson = prepared.resolvedConfigJson,
                callbacks = object : EmulatorCallbacks {
                    override fun onReady() {}
                    override fun onVram(vram: ByteArray) {
                        if (!isLiveMirrorActive) {
                            val copy = vram.copyOf()
                            val now = SystemClock.uptimeMillis()
                            latestVram = copy
                            updateAodStableVram(copy, now)
                            WearLiveVramCache.put(prepared.item.id, copy)
                            attentionDetector.onVram(copy)
                            if (isAmbientState) {
                                notifyAmbientFrameIfNeeded(now)
                            } else {
                                runOnUiThread { viewRef?.get()?.updateVram(copy) }
                            }
                        }
                    }
                    override fun onAudioBatch(packedEvents: ByteArray) {
                        if (!isLiveMirrorActive) {
                            if (!isAmbientState) audioEngine.submitBatch(packedEvents)
                        }
                    }
                    override fun onAudioReset() {
                        audioEngine.reset()
                    }
                    override fun onSvgElement(elementId: String, visible: Boolean) {
                        runOnUiThread { viewRef?.get()?.updateSvgOutput(elementId, visible) }
                    }
                    override fun onClockSyncResult(success: Boolean, message: String) {
                        onStatus(message)
                    }
                    override fun onError(message: String) {
                        onStatus(message)
                    }
                },
                autoSyncClock = true,
                initialStateBytes = prepared.initialStateBytes,
                targetFps = 30
            )
        }
    }

    private fun selectWatchButtons(all: List<String>): List<String> {
        if (all.size <= 4) return all
        val out = mutableListOf<String>()
        val pick: (List<String>) -> String? = { keys ->
            all.firstOrNull { b -> keys.any { b.lowercase().contains(it) } && b !in out }
        }
        pick(listOf("left", "btna"))?.let { out.add(it) }
        pick(listOf("center", "rotate", "btnb", "action", "down"))?.let { out.add(it) }
        pick(listOf("right", "btnc"))?.let { out.add(it) }
        pick(listOf("start", "onoff", "select"))?.let { out.add(it) }
        for (b in all) {
            if (out.size >= 4) break
            if (b !in out) out.add(b)
        }
        return out.take(4)
    }

    override fun onPause() {
        super.onPause()
        WatchFaceLiveUpdater.setWearActivityForeground(false)
        shellTapDetector.stop()
        Wearable.getMessageClient(this).removeListener(this)
        audioEngine.reset()
        val id = currentItem?.id
        val vram = latestVram
        if (id != null && vram != null) {
            WearLiveVramCache.put(id, vram)
            ioScope.launch {
                store.saveLastVram(id, vram)
                BrickComplicationRefresher.requestLcdRefresh(applicationContext)
            }
        }
        if (isLiveMirrorActive) {
            stopPhoneMirrorSessionAsync()
        } else {
            pauseLocal()
            currentItem?.let { item ->
                Thread {
                    exportLocalState()?.let { store.saveLocalState(item, it) }
                    BrickComplicationRefresher.requestLcdRefresh(applicationContext)
                }.start()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        WatchFaceLiveUpdater.setWearActivityForeground(true)
        Wearable.getMessageClient(this).addListener(this)
        if (isLiveMirrorActive) {
            ioScope.launch { startPhoneMirrorSession() }
        } else {
            resumeLocal()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        WatchFaceLiveUpdater.setWearActivityForeground(false)
        shellTapDetector.stop()
        Wearable.getMessageClient(this).removeListener(this)
        networkClient.disconnect(notify = false)
        if (isLiveMirrorActive) stopPhoneMirrorSessionAsync()
        stopLocalEngines()
        audioEngine.stop()
    }
}

@Composable
private fun WearDeviceThumb(
    store: WearSyncedStore,
    gameId: String,
    category: WearDeviceCategory,
    isActive: Boolean
) {
    var bmp by remember(gameId) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(gameId) {
        bmp = withContext(Dispatchers.IO) { store.loadDeviceThumbnail(gameId, sizePx = 56) }
    }
    val curBmp = bmp
    val badgeBg = when (category) {
        WearDeviceCategory.TAMAGOTCHI_COLOR -> Color(0xFF3A245E)
        WearDeviceCategory.TAMAGOTCHI_CONNECTION -> Color(0xFF1A3F54)
        WearDeviceCategory.TAMAGOTCHI_CLASSIC -> Color(0xFF1F4B43)
        WearDeviceCategory.DIGIMON -> Color(0xFF4A2A1A)
        WearDeviceCategory.BRICK_AND_OTHER -> Color(0xFF283546)
    }
    val badgeAccent = when (category) {
        WearDeviceCategory.TAMAGOTCHI_COLOR -> Color(0xFFFFA8E2)
        WearDeviceCategory.TAMAGOTCHI_CONNECTION -> Color(0xFF7CE8FF)
        WearDeviceCategory.TAMAGOTCHI_CLASSIC -> Color(0xFF8FF7E4)
        WearDeviceCategory.DIGIMON -> Color(0xFFFFB76B)
        WearDeviceCategory.BRICK_AND_OTHER -> Color(0xFF9AC8FF)
    }
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (isActive) Color(0xFF1E5C4E) else badgeBg),
        contentAlignment = Alignment.Center
    ) {
        if (curBmp != null && !curBmp.isRecycled) {
            Image(
                bitmap = curBmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.size(24.dp)
            )
        } else {
            // Crisp minimal silhouette badge for unsynced remote mirror devices
            Canvas(modifier = Modifier.size(16.dp)) {
                when (category) {
                    WearDeviceCategory.TAMAGOTCHI_COLOR,
                    WearDeviceCategory.TAMAGOTCHI_CONNECTION,
                    WearDeviceCategory.TAMAGOTCHI_CLASSIC -> {
                        drawOval(color = badgeAccent)
                        drawRect(
                            color = Color(0xFF101818),
                            topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.25f, size.height * 0.26f),
                            size = androidx.compose.ui.geometry.Size(size.width * 0.50f, size.height * 0.36f)
                        )
                    }
                    WearDeviceCategory.DIGIMON -> {
                        drawRoundRect(
                            color = badgeAccent,
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f, 4f)
                        )
                        drawRect(
                            color = Color(0xFF101818),
                            topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.22f, size.height * 0.24f),
                            size = androidx.compose.ui.geometry.Size(size.width * 0.56f, size.height * 0.44f)
                        )
                    }
                    WearDeviceCategory.BRICK_AND_OTHER -> {
                        drawRoundRect(
                            color = badgeAccent,
                            topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.14f, 0f),
                            size = androidx.compose.ui.geometry.Size(size.width * 0.72f, size.height),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(3f, 3f)
                        )
                        drawRect(
                            color = Color(0xFF101818),
                            topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.24f, size.height * 0.14f),
                            size = androidx.compose.ui.geometry.Size(size.width * 0.52f, size.height * 0.36f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WearQuickMenu(
    store: WearSyncedStore,
    localGames: List<WearGameItem>,
    mirrorDevices: List<WearRemoteGameEntry>,
    activeId: String?,
    fullScreenLcd: Boolean,
    colorDisplayModeLabel: String,
    isColorTamaActive: Boolean,
    isSmartActive: Boolean,
    liveMirror: Boolean,
    mirrorTransportLabel: String,
    swipeControls: Boolean,
    wfFullScreen: Boolean,
    wfArcIcons: Boolean,
    classicFullScreenBg: Boolean,
    liveAodRefresh: Boolean,
    wfAodColorLabel: String,
    shellTapLabel: String,
    hasShellTapSensor: Boolean,
    paradiseRotaryLabel: String,
    isParadiseActive: Boolean,
    attentionAlerts: Boolean,
    muted: Boolean,
    bulkSyncProgress: WearBulkSyncProgress?,
    onToggleParadiseRotaryMode: () -> Unit,
    onToggleAttentionAlerts: () -> Unit,
    onToggleLiveMirror: () -> Unit,
    onCycleMirrorTransport: () -> Unit,
    onToggleSwipeControls: () -> Unit,
    onToggleFullScreen: () -> Unit,
    onCycleColorDisplayMode: () -> Unit,
    onToggleWatchFaceShell: () -> Unit,
    onToggleArcIcons: () -> Unit,
    onToggleClassicFullScreenBg: () -> Unit,
    onToggleLiveAod: () -> Unit,
    onCycleWatchFaceAodColor: () -> Unit,
    onCycleShellTapMode: () -> Unit,
    onToggleMute: () -> Unit,
    onPullFromPhone: () -> Unit,
    onSyncAllRoms: () -> Unit,
    onOpenSetupWizard: () -> Unit,
    onSyncClock: () -> Unit,
    onReset: () -> Unit,
    onStopRom: () -> Unit,
    onSelectMirrorDevice: (WearRemoteGameEntry) -> Unit,
    onSelectStandaloneGame: (WearGameItem) -> Unit,
    onExitApp: () -> Unit,
    onClose: () -> Unit
) {
    val activeCategory = remember(activeId, mirrorDevices, localGames, liveMirror) {
        if (liveMirror) {
            mirrorDevices.firstOrNull { it.id == activeId }?.category
        } else {
            localGames.firstOrNull { it.id == activeId }?.category
        } ?: WearDeviceCategory.TAMAGOTCHI_COLOR
    }
    val activeFolder = remember(activeId, mirrorDevices, localGames, liveMirror) {
        if (liveMirror) {
            mirrorDevices.firstOrNull { it.id == activeId }?.modelFolder
        } else {
            localGames.firstOrNull { it.id == activeId }?.modelFolder
        }
    }
    val expandedCats = remember(activeCategory) {
        mutableStateMapOf(
            WearDeviceCategory.TAMAGOTCHI_COLOR to (activeCategory == WearDeviceCategory.TAMAGOTCHI_COLOR),
            WearDeviceCategory.TAMAGOTCHI_CONNECTION to (activeCategory == WearDeviceCategory.TAMAGOTCHI_CONNECTION),
            WearDeviceCategory.TAMAGOTCHI_CLASSIC to (activeCategory == WearDeviceCategory.TAMAGOTCHI_CLASSIC),
            WearDeviceCategory.DIGIMON to (activeCategory == WearDeviceCategory.DIGIMON),
            WearDeviceCategory.BRICK_AND_OTHER to (activeCategory == WearDeviceCategory.BRICK_AND_OTHER)
        )
    }
    val expandedFolders = remember(activeFolder) {
        mutableStateMapOf<String, Boolean>().apply {
            if (activeFolder != null) put(activeFolder, true)
        }
    }

    ScalingLazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            Text(
                text = "Emugotchi Watch",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF8FF7E4),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Button(onClick = onToggleLiveMirror, modifier = Modifier.fillMaxWidth()) {
                Icon(WearIcons.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text(
                    text = if (liveMirror) "Mode: Live Phone Mirror" else "Mode: Standalone Watch",
                    fontSize = 11.sp
                )
            }
        }
        if (liveMirror) {
            item {
                FilledTonalButton(onClick = onCycleMirrorTransport, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Mirror Link: $mirrorTransportLabel",
                        fontSize = 11.sp
                    )
                }
            }
        }
        item {
            Text(
                text = if (liveMirror) {
                    "Live synced with phone in real time"
                } else {
                    "Standalone: local watch ROM only (state sync disabled)"
                },
                fontSize = 9.sp,
                color = Color(0xFF9EC4BC),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            FilledTonalButton(onClick = onCycleColorDisplayMode, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    imageVector = WearIcons.Fullscreen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = "Color LCD: $colorDisplayModeLabel",
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (isColorTamaActive) {
            item {
                Text(
                    text = "Cropped fills • Edge Fill extends edges cleanly • Wrap curves outer edges • Fit stays square",
                    fontSize = 9.sp,
                    color = Color(0xFF9EC4BC),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (isSmartActive) {
            item {
                Text(
                    text = "Smart Touch: Tap/Swipe 4 quadrants • Hold Screen = Home Btn • Hold Top Edge / 2-Finger Tap = Menu",
                    fontSize = 9.sp,
                    color = Color(0xFF7CFFB2),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        item {
            FilledTonalButton(onClick = onToggleParadiseRotaryMode, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Paradise Dial: $paradiseRotaryLabel",
                    fontSize = 10.sp
                )
            }
        }
        if (isParadiseActive) {
            item {
                Text(
                    text = "Crown/Bezel = Zoom • Hold Top = Menu • Hold Center/Bottom = Lab Dial",
                    fontSize = 9.sp,
                    color = Color(0xFF7CFFB2),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        item {
            FilledTonalButton(onClick = onToggleAttentionAlerts, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (attentionAlerts) "Attention Alerts: ON" else "Attention Alerts: OFF",
                    fontSize = 11.sp
                )
            }
        }
        item {
            FilledTonalButton(onClick = onToggleSwipeControls, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (swipeControls) "Swipe Controls: ON" else "Swipe Controls: OFF",
                    fontSize = 11.sp
                )
            }
        }
        if (swipeControls || wfArcIcons) {
            item {
                Text(
                    text = "→ A • Tap B • ← C • Hold = Menu\n2-Tap A+C • 2×2-Tap A+B",
                    fontSize = 9.sp,
                    color = Color(0xFF9EC4BC),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        item {
            FilledTonalButton(onClick = onCycleShellTapMode, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Shell Tap: $shellTapLabel",
                    fontSize = 11.sp
                )
            }
        }
        item {
            Text(
                text = if (hasShellTapSensor) {
                    "Angel/Umino/Morino active: double pinch finger+thumb or tap center fast to fend off predators"
                } else {
                    "For Angel/Umino/Morino predators: pinch gesture, fast center taps, or mic tap"
                },
                fontSize = 9.sp,
                color = Color(0xFF9EC4BC),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (!isColorTamaActive) {
            item {
                FilledTonalButton(onClick = onToggleFullScreen, modifier = Modifier.fillMaxWidth()) {
                    Icon(
                        imageVector = if (fullScreenLcd) WearIcons.FullscreenExit else WearIcons.Fullscreen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(if (fullScreenLcd) "Show Device Shell" else "Full-Screen LCD", fontSize = 11.sp)
                }
            }
        }
        item {
            FilledTonalButton(onClick = onToggleArcIcons, modifier = Modifier.fillMaxWidth()) {
                Text(if (wfArcIcons) "Arc Edge Icons: ON" else "Arc Edge Icons: OFF", fontSize = 11.sp)
            }
        }
        item {
            FilledTonalButton(onClick = onToggleClassicFullScreenBg, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (classicFullScreenBg) "Classic BG: Device Art" else "Classic BG: Solid LCD",
                    fontSize = 11.sp
                )
            }
        }
        item {
            FilledTonalButton(onClick = onToggleLiveAod, modifier = Modifier.fillMaxWidth()) {
                Text(if (liveAodRefresh) "Live AOD Refresh: ON" else "Live AOD Refresh: OFF", fontSize = 11.sp)
            }
        }
        item {
            FilledTonalButton(onClick = onCycleWatchFaceAodColor, modifier = Modifier.fillMaxWidth()) {
                Text("AOD Pixels: $wfAodColorLabel", fontSize = 11.sp)
            }
        }
        item {
            FilledTonalButton(onClick = onToggleWatchFaceShell, modifier = Modifier.fillMaxWidth()) {
                Text(if (wfFullScreen) "Watch Face: Fill LCD" else "Watch Face: Shell", fontSize = 11.sp)
            }
        }
        if (liveMirror) {
            item {
                FilledTonalButton(onClick = onPullFromPhone, modifier = Modifier.fillMaxWidth()) {
                    Icon(WearIcons.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Refresh Active Mirror ROM", fontSize = 11.sp)
                }
            }
        }
        item {
            FilledTonalButton(onClick = onSyncAllRoms, modifier = Modifier.fillMaxWidth()) {
                Icon(WearIcons.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                val label = if (bulkSyncProgress != null && !bulkSyncProgress.finished && bulkSyncProgress.total > 0) {
                    "Syncing ${bulkSyncProgress.done}/${bulkSyncProgress.total}…"
                } else {
                    "Sync All Phone ROMs"
                }
                Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        item {
            FilledTonalButton(onClick = onOpenSetupWizard, modifier = Modifier.fillMaxWidth()) {
                Text("Setup Wizard", fontSize = 11.sp)
            }
        }
        item {
            FilledTonalButton(onClick = onSyncClock, modifier = Modifier.fillMaxWidth()) {
                Icon(WearIcons.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text("Align Clock", fontSize = 11.sp)
            }
        }
        item {
            FilledTonalButton(onClick = onToggleMute, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    imageVector = if (muted) WearIcons.VolumeOff else WearIcons.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.size(6.dp))
                Text(if (muted) "Unmute Watch Audio" else "Mute Watch Audio", fontSize = 11.sp)
            }
        }
        item {
            FilledTonalButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
                Icon(WearIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text("Reset Handheld", fontSize = 11.sp)
            }
        }
        if (!liveMirror && activeId != null) {
            item {
                FilledTonalButton(onClick = onStopRom, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop ROM", fontSize = 11.sp)
                }
            }
        }
        if (liveMirror && mirrorDevices.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Phone Library (Mirror)",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF7CFFB2),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
            for (cat in WearDeviceCategory.entries) {
                val catDevices = mirrorDevices.filter { it.category == cat }
                if (catDevices.isEmpty()) continue
                val isOpen = expandedCats[cat] == true
                val folders = catDevices.groupBy { it.modelFolder }
                item(key = "m_cat_${cat.name}") {
                    Button(
                        onClick = { expandedCats[cat] = !isOpen },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${if (isOpen) "▾" else "▸"} ${cat.title} (${folders.size})",
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (isOpen) {
                    for ((folderName, versions) in folders) {
                        val folderKey = "m_f_${cat.name}_$folderName"
                        val firstDev = versions.first()
                        val hasActive = versions.any { it.id == activeId }
                        if (versions.size == 1) {
                            item(key = "m_${firstDev.id}") {
                                FilledTonalButton(
                                    onClick = { onSelectMirrorDevice(firstDev) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        WearDeviceThumb(
                                            store = store,
                                            gameId = firstDev.id,
                                            category = firstDev.category,
                                            isActive = hasActive
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = if (hasActive) "● ${firstDev.displayName}" else firstDev.displayName,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        } else {
                            val folderOpen = expandedFolders[folderName] == true
                            item(key = folderKey) {
                                FilledTonalButton(
                                    onClick = { expandedFolders[folderName] = !folderOpen },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        WearDeviceThumb(
                                            store = store,
                                            gameId = firstDev.id,
                                            category = firstDev.category,
                                            isActive = hasActive
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "${if (folderOpen) "▾" else "▸"} $folderName (${versions.size})",
                                            fontSize = 11.sp,
                                            fontWeight = if (hasActive) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (folderOpen) {
                                items(versions, key = { "m_" + it.id }) { dev ->
                                    val isCur = dev.id == activeId
                                    FilledTonalButton(
                                        onClick = { onSelectMirrorDevice(dev) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 10.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            WearDeviceThumb(
                                                store = store,
                                                gameId = dev.id,
                                                category = dev.category,
                                                isActive = isCur
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = if (isCur) "● ${dev.displayName}" else dev.displayName,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (!liveMirror && localGames.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Watch Library (Standalone)",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF9EC4BC),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
            for (cat in WearDeviceCategory.entries) {
                val catGames = localGames.filter { it.category == cat }
                if (catGames.isEmpty()) continue
                val isOpen = expandedCats[cat] == true
                val folders = catGames.groupBy { it.modelFolder }
                item(key = "s_cat_${cat.name}") {
                    Button(
                        onClick = { expandedCats[cat] = !isOpen },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${if (isOpen) "▾" else "▸"} ${cat.title} (${folders.size})",
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (isOpen) {
                    for ((folderName, versions) in folders) {
                        val folderKey = "s_f_${cat.name}_$folderName"
                        val firstGame = versions.first()
                        val hasActive = versions.any { it.id == activeId }
                        if (versions.size == 1) {
                            item(key = "s_${firstGame.id}") {
                                FilledTonalButton(
                                    onClick = { onSelectStandaloneGame(firstGame) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        WearDeviceThumb(
                                            store = store,
                                            gameId = firstGame.id,
                                            category = firstGame.category,
                                            isActive = hasActive
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = if (hasActive) "● ${firstGame.displayName}" else firstGame.displayName,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        } else {
                            val folderOpen = expandedFolders[folderName] == true
                            item(key = folderKey) {
                                FilledTonalButton(
                                    onClick = { expandedFolders[folderName] = !folderOpen },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        WearDeviceThumb(
                                            store = store,
                                            gameId = firstGame.id,
                                            category = firstGame.category,
                                            isActive = hasActive
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "${if (folderOpen) "▾" else "▸"} $folderName (${versions.size})",
                                            fontSize = 11.sp,
                                            fontWeight = if (hasActive) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (folderOpen) {
                                items(versions, key = { "s_" + it.id }) { g ->
                                    val isCur = g.id == activeId
                                    FilledTonalButton(
                                        onClick = { onSelectStandaloneGame(g) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 10.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            WearDeviceThumb(
                                                store = store,
                                                gameId = g.id,
                                                category = g.category,
                                                isActive = isCur
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = if (isCur) "● ${g.displayName}" else g.displayName,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                Text("Back to Game", fontSize = 11.sp)
            }
        }
        item {
            FilledTonalButton(onClick = onExitApp, modifier = Modifier.fillMaxWidth()) {
                Text("Exit App", fontSize = 11.sp)
            }
        }
    }
}

/**
 * 3-step Wear OS first-run onboarding wizard (also re-openable anytime from Quick Menu -> Setup Wizard):
 *  1. Interactive Swipe Gesture Tutorial
 *  2. Preferred Watch Screen Layout (Color Circular LCD mode + Classic Arc/Shell mode)
 *  3. Mode Selection (Live Phone Mirror vs Standalone Watch) + automatic background ROM push status
 */
@Composable
private fun WearFirstRunWizard(
    initialColorMode: String,
    initialFullScreenLcd: Boolean,
    initialArcIcons: Boolean,
    initialLiveMirror: Boolean,
    bulkSyncProgress: WearBulkSyncProgress?,
    onFinish: (colorMode: String, fullScreenLcd: Boolean, arcIcons: Boolean, liveMirror: Boolean) -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    var colorMode by remember { mutableStateOf(initialColorMode) }
    var fullScreenLcd by remember { mutableStateOf(initialFullScreenLcd) }
    var arcIcons by remember { mutableStateOf(initialArcIcons) }
    var liveMirror by remember { mutableStateOf(initialLiveMirror) }
    var gestureDemoHint by remember { mutableStateOf("Try swiping or tapping here") }

    ScalingLazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            Text(
                text = "Emugotchi Setup (${step + 1}/3)",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF8FF7E4),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        when (step) {
            0 -> {
                item {
                    Text(
                        text = "Swipe Controls",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF152725))
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    val start = down.position
                                    var last = start
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull() ?: break
                                        last = ch.position
                                        if (!ch.pressed) break
                                        ch.consume()
                                    }
                                    val dx = last.x - start.x
                                    gestureDemoHint = when {
                                        dx > 28f -> "✓ Swipe Right → Button A"
                                        dx < -28f -> "✓ Swipe Left → Button C"
                                        else -> "✓ Tap Center → Button B"
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "→ Right: A (Select)\n• Tap: B (Confirm)\n← Left: C (Cancel)\n2-Finger: A+C • Hold: Menu",
                                fontSize = 10.sp,
                                color = Color(0xFFD9F7F1),
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = gestureDemoHint,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF7CFFB2),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                item {
                    Button(onClick = { step = 1 }, modifier = Modifier.fillMaxWidth()) {
                        Text("Next: Screen Layout", fontSize = 11.sp)
                    }
                }
            }

            1 -> {
                item {
                    Text(
                        text = "Preferred Screen Layout",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    val isCropped = colorMode == com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_CROPPED
                    FilledTonalButton(
                        onClick = { colorMode = com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_CROPPED },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isCropped) "● Full Screen (Cropped)" else "Full Screen (Cropped)",
                            fontSize = 10.sp
                        )
                    }
                }
                item {
                    val isEdgeFill = colorMode == com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_EDGE_FILL
                    FilledTonalButton(
                        onClick = { colorMode = com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_EDGE_FILL },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isEdgeFill) "● Full Screen (Edge Fill)" else "Full Screen (Edge Fill)",
                            fontSize = 10.sp
                        )
                    }
                }
                item {
                    val isWrap = colorMode == com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_WRAP
                    FilledTonalButton(
                        onClick = { colorMode = com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_WRAP },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isWrap) "● Full Screen (Wrap)" else "Full Screen (Wrap)",
                            fontSize = 10.sp
                        )
                    }
                }
                item {
                    val isConvex = colorMode == com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_CONVEX_WRAP
                    FilledTonalButton(
                        onClick = { colorMode = com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_CONVEX_WRAP },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isConvex) "● Full Screen (Convex Wrap)" else "Full Screen (Convex Wrap)",
                            fontSize = 10.sp
                        )
                    }
                }
                item {
                    val isConcave = colorMode == com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_CONCAVE_WRAP
                    FilledTonalButton(
                        onClick = { colorMode = com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_CONCAVE_WRAP },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isConcave) "● Full Screen (Concave Wrap)" else "Full Screen (Concave Wrap)",
                            fontSize = 10.sp
                        )
                    }
                }
                item {
                    val isFit = colorMode == com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_FIT
                    FilledTonalButton(
                        onClick = { colorMode = com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_FIT },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isFit) "● Fit (Inscribed Square)" else "Fit (Inscribed Square)",
                            fontSize = 10.sp
                        )
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            val nextFull = !fullScreenLcd
                            fullScreenLcd = nextFull
                            arcIcons = nextFull
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (fullScreenLcd) "Classic: Full LCD + Arc Icons" else "Classic: Device Shell",
                            fontSize = 10.sp
                        )
                    }
                }
                item {
                    Button(onClick = { step = 2 }, modifier = Modifier.fillMaxWidth()) {
                        Text("Next: Play Mode", fontSize = 11.sp)
                    }
                }
            }

            else -> {
                item {
                    Text(
                        text = "Choose Play Mode",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    FilledTonalButton(
                        onClick = { liveMirror = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (liveMirror) "● Live Phone Mirror" else "Live Phone Mirror",
                            fontSize = 11.sp
                        )
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = { liveMirror = false },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (!liveMirror) "● Standalone Watch" else "Standalone Watch",
                            fontSize = 11.sp
                        )
                    }
                }
                item {
                    val syncNote = when {
                        bulkSyncProgress != null && !bulkSyncProgress.finished && bulkSyncProgress.total > 0 ->
                            "Syncing phone ROMs (${bulkSyncProgress.done}/${bulkSyncProgress.total})…"
                        bulkSyncProgress?.finished == true ->
                            "Phone ROMs synced to watch!"
                        else -> if (liveMirror) {
                            "Streams live video & audio from phone in real time."
                        } else {
                            "Runs locally on watch. Phone ROMs push automatically."
                        }
                    }
                    Text(
                        text = syncNote,
                        fontSize = 9.sp,
                        color = Color(0xFF9EC4BC),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Button(
                        onClick = { onFinish(colorMode, fullScreenLcd, arcIcons, liveMirror) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Finish & Play", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

/**
 * Lightweight zero-recomposition Android View for rendering Color Tamagotchi frames on Wear OS
 * at native speed without triggering Jetpack Compose recompositions or per-frame Bitmap allocations.
 */
private class WearColorLcdView(context: Context) : android.view.View(context) {
    private val bmpLock = Any()
    private var bitmap: android.graphics.Bitmap? = null
    private val paint = android.graphics.Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
    }
    private val wrapPaint = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
    )
    private val srcRect = android.graphics.Rect()
    private val dstRect = RectF()
    private var cachedWrapMesh: FloatArray? = null
    private var cachedMeshW: Int = 0
    private var cachedMeshH: Int = 0
    private var cachedMeshMode: String = ""

    @Volatile
    var displayMode: String = com.brickemupy.android.renderer.CircularColorLcdRenderer.MODE_CROPPED
        set(value) {
            val norm = com.brickemupy.android.renderer.CircularColorLcdRenderer.normalizeMode(value)
            if (field != norm) {
                field = norm
                cachedWrapMesh = null
                cachedMeshMode = ""
                postInvalidate()
            }
        }

    @Volatile
    var classicArcProfile: String? = null
        set(value) {
            if (field != value) {
                field = value
                postInvalidate()
            }
        }

    @Volatile
    var arcIconsEnabled: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                postInvalidate()
            }
        }

    fun updatePixels(pixelsArgb: IntArray, w: Int, h: Int) {
        synchronized(bmpLock) {
            val cur = bitmap
            val bmp = if (cur != null && !cur.isRecycled && cur.width == w && cur.height == h) {
                cur
            } else {
                android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also {
                    bitmap = it
                }
            }
            bmp.setPixels(pixelsArgb, 0, w, 0, 0, w, h)
        }
        postInvalidate()
    }

    fun updateBitmap(bmp: android.graphics.Bitmap) {
        synchronized(bmpLock) {
            bitmap = bmp
        }
        postInvalidate()
    }

    fun clearFrame() {
        synchronized(bmpLock) {
            bitmap = null
        }
        postInvalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        canvas.drawColor(android.graphics.Color.BLACK)
        synchronized(bmpLock) {
            val bmp = bitmap ?: return
            if (bmp.isRecycled) return
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val arcProfile = classicArcProfile
            val useClassicArc = arcProfile != null && (
                arcProfile != com.brickemupy.android.renderer.CircularColorLcdRenderer.CLASSIC_ARC_COLOR_LEGACY ||
                    arcIconsEnabled
                )
            if (useClassicArc) {
                com.brickemupy.android.renderer.CircularColorLcdRenderer.drawClassicArcFrame(
                    canvas = canvas,
                    bitmap = bmp,
                    width = w.toFloat(),
                    height = h.toFloat(),
                    profile = arcProfile!!,
                    arcIcons = arcIconsEnabled,
                    crispPaint = paint,
                    iconPaint = wrapPaint,
                    scratchSrc = srcRect,
                    scratchDst = dstRect
                )
                return
            }
            if (w != cachedMeshW || h != cachedMeshH || displayMode != cachedMeshMode) {
                cachedWrapMesh = null
                cachedMeshW = w
                cachedMeshH = h
                cachedMeshMode = displayMode
            }
            cachedWrapMesh = com.brickemupy.android.renderer.CircularColorLcdRenderer.drawColorLcd(
                canvas = canvas,
                bitmap = bmp,
                width = w.toFloat(),
                height = h.toFloat(),
                mode = displayMode,
                crispPaint = paint,
                wrapPaint = wrapPaint,
                scratchRect = dstRect,
                cachedMesh = cachedWrapMesh
            )
        }
    }
}

