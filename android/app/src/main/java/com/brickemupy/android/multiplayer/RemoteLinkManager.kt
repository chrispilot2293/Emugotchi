package com.brickemupy.android.multiplayer

import android.content.Context
import com.brickemupy.android.BuildConfig
import com.brickemupy.android.cores.KotlinClassicCore
import com.brickemupy.android.cores.KotlinColorCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates App-to-App Multiplayer (Local Wi-Fi LAN, Local Bluetooth RFCOMM, and Online Room-Code
 * Relay) and exposes virtual [KotlinColorCore] / [KotlinClassicCore] proxy peers that plug straight
 * into every Emugotchi core's existing `setLinkPeer(...)` hook.
 */
class RemoteLinkManager(
    private val context: Context,
    private val localHelloProvider: () -> EmugotchiLinkProtocol.HelloInfo?,
    private val compatibilityChecker: (EmugotchiLinkProtocol.HelloInfo) -> Pair<Boolean, String>,
    private val onDeliverColorIrUart: (ByteArray) -> Unit,
    private val onDeliverColorGpioIr: (ByteArray) -> Unit,
    private val onDeliverColorNfc: (ByteArray) -> Unit,
    private val onDeliverColorUartRaw: (ByteArray) -> Unit,
    private val onDeliverClassicIr: (ByteArray) -> Unit,
    private val onDeliverClassicPin: (Int) -> Unit,
    private val onRemoteNfcTouchTriggered: () -> Unit,
    private val onPeerAttachedStateChanged: (Boolean) -> Unit
) {
    private val _state = MutableStateFlow(RemoteLinkUiState())
    val state: StateFlow<RemoteLinkUiState> = _state.asStateFlow()

    private val txExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "Emugotchi-RemoteLink-TX").apply { isDaemon = true }
    }

    @Volatile
    private var activeTransport: RemoteLinkTransport? = null

    @Volatile
    private var lanDiscovery: LanLinkTransport.LanDiscoverySession? = null

    private var heartbeatTask: ScheduledFuture<*>? = null
    private val peerHelloReceived = AtomicBoolean(false)
    private val txCounter = AtomicLong(0L)
    private val rxCounter = AtomicLong(0L)

    // Coalescing scratch buffers for bursty IR UART / GPIO envelopes (accessed only on txExecutor)
    private val irUartBuf = java.io.ByteArrayOutputStream(256)
    private var irUartFlushTask: ScheduledFuture<*>? = null
    private val gpioIrBuf = java.io.ByteArrayOutputStream(256)
    private var gpioIrFlushTask: ScheduledFuture<*>? = null

    /**
     * Virtual [KotlinColorCore] proxy peer passed to `activeColorCore.setLinkPeer(remoteColorPeer)`.
     * Never executes locally (`supportsLockstepSlices = false`); simply forwards all outgoing link
     * traffic over the active network transport.
     */
    val remoteColorPeer: KotlinColorCore = object : KotlinColorCore {
        override val coreTag: String = "remote_link_peer"
        override val supportsLockstepSlices: Boolean = false
        override fun reset() {}
        override fun stepFrame(
            btnMask: Int,
            rtcMult: Int,
            stayAwake: Boolean,
            wallRelSec: Double,
            outPixels: IntArray
        ): ByteArray = ByteArray(0)

        override fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {}
        override fun exportStateBytes(): ByteArray? = null
        override fun importStateBytes(stateBytes: ByteArray): Boolean = false
        override fun flushSave(savPath: String?): Boolean = false

        override fun receiveIrBytes(data: ByteArray) {
            if (data.isEmpty()) return
            val copy = data.copyOf()
            enqueueCoalescedIrUart(copy)
        }

        override fun receiveGpioIrBytes(data: ByteArray) {
            if (data.isEmpty()) return
            val copy = data.copyOf()
            enqueueCoalescedGpioIr(copy)
        }

        override fun receiveNfcPayload(data: ByteArray) {
            if (data.isEmpty()) return
            val copy = data.copyOf()
            sendAsync(EmugotchiLinkProtocol.TYPE_NFC_BUMP, copy)
        }

        override fun receiveUartBytes(data: ByteArray) {
            if (data.isEmpty()) return
            val copy = data.copyOf()
            sendAsync(EmugotchiLinkProtocol.TYPE_UART_RAW, copy)
        }
    }

    /**
     * Virtual [KotlinClassicCore] proxy peer passed to `activeClassicCore.setLinkPeer(remoteClassicPeer)`.
     */
    val remoteClassicPeer: KotlinClassicCore = object : KotlinClassicCore {
        override val clockHz: Long = 32_768L
        override val isClockSyncSupported: Boolean = false
        override fun reset() {}
        override fun stepCycles(cycles: Long) {}
        override fun getVram(): ByteArray = ByteArray(0)
        override fun setButton(buttonName: String, pressed: Boolean) {}
        override fun drainAudioEvents(wallTimeSec: Double): ByteArray = ByteArray(0)
        override fun exportStateBytes(): ByteArray = ByteArray(0)
        override fun importStateBytes(stateBytes: ByteArray): Boolean = false
        override fun syncClockNow(
            month: Int,
            day: Int,
            hour24: Int,
            minute: Int,
            second: Int,
            force: Boolean
        ): Pair<Boolean, String> = false to ""

        override fun onPeerIrBytes(data: ByteArray) {
            if (data.isEmpty()) return
            val copy = data.copyOf()
            sendAsync(EmugotchiLinkProtocol.TYPE_CLASSIC_IR, copy)
        }

        override fun onPeerPinState(pinLevel: Int) {
            sendAsync(EmugotchiLinkProtocol.TYPE_CLASSIC_PIN, byteArrayOf((pinLevel and 0xFF).toByte()))
        }
    }

    private fun createListener(kind: MultiplayerTransportKind, roomCode: String = ""): RemoteLinkTransportListener =
        object : RemoteLinkTransportListener {
            override fun onTransportReady(hostHint: String) {
                _state.update {
                    it.copy(
                        phase = if (kind == MultiplayerTransportKind.ONLINE_RELAY) RemoteLinkPhase.CONNECTING else RemoteLinkPhase.HOSTING,
                        transportKind = kind,
                        hostAddressHint = hostHint,
                        roomCode = roomCode,
                        statusNote = when (kind) {
                            MultiplayerTransportKind.WIFI_LAN -> "Hosting on $hostHint — waiting for friend on same Wi-Fi..."
                            MultiplayerTransportKind.BLUETOOTH -> "Hosting over $hostHint — waiting for friend to connect..."
                            MultiplayerTransportKind.ONLINE_RELAY -> "In room $hostHint — waiting for friend to join..."
                            MultiplayerTransportKind.NONE -> ""
                        }
                    )
                }
            }

            override fun onTransportConnected(remoteLabel: String) {
                peerHelloReceived.set(false)
                txCounter.set(0L)
                rxCounter.set(0L)
                val waitingForOnlinePeer = kind == MultiplayerTransportKind.ONLINE_RELAY
                _state.update {
                    it.copy(
                        phase = if (waitingForOnlinePeer) RemoteLinkPhase.HOSTING else RemoteLinkPhase.CONNECTED,
                        transportKind = kind,
                        peerDeviceName = if (waitingForOnlinePeer) "" else remoteLabel,
                        rttMs = -1,
                        txPackets = 0L,
                        rxPackets = 0L,
                        statusNote = if (waitingForOnlinePeer) {
                            "Connected to relay ($remoteLabel) — waiting for friend to join room..."
                        } else {
                            "Connected to $remoteLabel — exchanging device info..."
                        }
                    )
                }
                if (!waitingForOnlinePeer) {
                    onPeerAttachedStateChanged(true)
                }
                sendHelloNow()
                startHeartbeat(isOnlineRoom = waitingForOnlinePeer)
            }

            override fun onPacketReceived(packet: EmugotchiLinkProtocol.LinkPacket) {
                handleIncomingPacket(packet)
            }

            override fun onTransportClosed(reason: String) {
                cleanupTransportOnly()
                _state.update {
                    it.copy(
                        phase = RemoteLinkPhase.IDLE,
                        transportKind = MultiplayerTransportKind.NONE,
                        hostAddressHint = "",
                        peerDeviceName = "",
                        peerModelName = "",
                        peerModelId = "",
                        rttMs = -1,
                        statusNote = reason
                    )
                }
                onPeerAttachedStateChanged(false)
            }

            override fun onTransportError(message: String) {
                cleanupTransportOnly()
                _state.update {
                    it.copy(
                        phase = RemoteLinkPhase.ERROR,
                        transportKind = MultiplayerTransportKind.NONE,
                        hostAddressHint = "",
                        peerDeviceName = "",
                        peerModelName = "",
                        peerModelId = "",
                        rttMs = -1,
                        statusNote = message
                    )
                }
                onPeerAttachedStateChanged(false)
            }
        }

    // -------------------------------------------------------------------------
    // Public Connection Controls
    // -------------------------------------------------------------------------

    fun startWifiHost() {
        disconnect(silent = true)
        stopDiscovery()
        val hello = localHelloProvider()
        val devName = hello?.deviceName ?: LanLinkTransport.localDeviceLabel()
        val modelName = hello?.displayName ?: "Emugotchi"
        _state.update {
            it.copy(
                phase = RemoteLinkPhase.HOSTING,
                transportKind = MultiplayerTransportKind.WIFI_LAN,
                statusNote = "Starting Wi-Fi host..."
            )
        }
        activeTransport = LanLinkTransport.host(
            context = context,
            deviceName = devName,
            modelName = modelName,
            listener = createListener(MultiplayerTransportKind.WIFI_LAN)
        )
    }

    fun connectWifi(host: String, port: Int) {
        disconnect(silent = true)
        stopDiscovery()
        _state.update {
            it.copy(
                phase = RemoteLinkPhase.CONNECTING,
                transportKind = MultiplayerTransportKind.WIFI_LAN,
                hostAddressHint = "$host:$port",
                statusNote = "Connecting to $host:$port..."
            )
        }
        activeTransport = LanLinkTransport.connect(
            context = context,
            host = host,
            port = port,
            listener = createListener(MultiplayerTransportKind.WIFI_LAN)
        )
    }

    fun startWifiDiscovery() {
        stopDiscovery()
        val session = LanLinkTransport.LanDiscoverySession(context) { peers ->
            _state.update { cur ->
                val btPeers = cur.discoveredPeers.filter { it.transport == MultiplayerTransportKind.BLUETOOTH }
                cur.copy(discoveredPeers = peers + btPeers)
            }
        }
        lanDiscovery = session
        session.start()
    }

    fun refreshBluetoothPairedPeers() {
        val btPeers = BluetoothLinkTransport.listPairedPeers(context)
        _state.update { cur ->
            val lanPeers = cur.discoveredPeers.filter { it.transport == MultiplayerTransportKind.WIFI_LAN }
            cur.copy(discoveredPeers = lanPeers + btPeers)
        }
    }

    fun stopDiscovery() {
        lanDiscovery?.stop()
        lanDiscovery = null
    }

    fun startBluetoothHost() {
        disconnect(silent = true)
        _state.update {
            it.copy(
                phase = RemoteLinkPhase.HOSTING,
                transportKind = MultiplayerTransportKind.BLUETOOTH,
                statusNote = "Opening Bluetooth RFCOMM listener..."
            )
        }
        activeTransport = BluetoothLinkTransport.host(
            context = context,
            listener = createListener(MultiplayerTransportKind.BLUETOOTH)
        )
    }

    fun connectBluetooth(deviceAddress: String) {
        disconnect(silent = true)
        _state.update {
            it.copy(
                phase = RemoteLinkPhase.CONNECTING,
                transportKind = MultiplayerTransportKind.BLUETOOTH,
                hostAddressHint = deviceAddress,
                statusNote = "Connecting via Bluetooth..."
            )
        }
        activeTransport = BluetoothLinkTransport.connect(
            context = context,
            deviceAddress = deviceAddress,
            listener = createListener(MultiplayerTransportKind.BLUETOOTH)
        )
    }

    fun connectOnlineRoom(relayUrl: String, rawRoomCode: String) {
        disconnect(silent = true)
        val norm = EmugotchiLinkProtocol.normalizeRoomCode(rawRoomCode)
        val formatted = EmugotchiLinkProtocol.formatRoomCode(norm)
        _state.update {
            it.copy(
                phase = RemoteLinkPhase.CONNECTING,
                transportKind = MultiplayerTransportKind.ONLINE_RELAY,
                roomCode = formatted,
                hostAddressHint = formatted,
                statusNote = "Connecting to online room $formatted..."
            )
        }
        activeTransport = OnlineRelayTransport.connect(
            relayUrl = relayUrl,
            roomCode = norm,
            listener = createListener(MultiplayerTransportKind.ONLINE_RELAY, roomCode = formatted)
        )
    }

    /**
     * Triggers a synchronized NFC / BUMP touch across BOTH phones (for 4U / 4U+ / Friends).
     */
    fun triggerRemoteNfcBump() {
        onRemoteNfcTouchTriggered()
        sendAsync(EmugotchiLinkProtocol.TYPE_NFC_TOUCH_TRIGGER, byteArrayOf(1))
    }

    fun disconnect(silent: Boolean = false) {
        val t = activeTransport
        if (t != null) {
            runCatching { t.sendPacket(EmugotchiLinkProtocol.TYPE_BYE, "Disconnected".toByteArray(Charsets.UTF_8)) }
        }
        cleanupTransportOnly()
        onPeerAttachedStateChanged(false)
        if (!silent) {
            _state.update {
                it.copy(
                    phase = RemoteLinkPhase.IDLE,
                    transportKind = MultiplayerTransportKind.NONE,
                    hostAddressHint = "",
                    peerDeviceName = "",
                    peerModelName = "",
                    peerModelId = "",
                    isPeerCompatible = true,
                    rttMs = -1,
                    txPackets = 0L,
                    rxPackets = 0L,
                    statusNote = "Disconnected"
                )
            }
        }
    }

    fun shutdown() {
        stopDiscovery()
        disconnect(silent = true)
        txExecutor.shutdownNow()
    }

    /** For unit tests: attaches a custom in-memory loopback [RemoteLinkTransport]. */
    internal fun attachCustomTransportForTest(
        transport: RemoteLinkTransport,
        remoteLabel: String = "Loopback Peer"
    ): RemoteLinkTransportListener {
        disconnect(silent = true)
        activeTransport = transport
        val l = createListener(transport.kind)
        l.onTransportConnected(remoteLabel)
        return l
    }

    // -------------------------------------------------------------------------
    // Internal Packet Handling & Coalesced TX
    // -------------------------------------------------------------------------

    private fun handleIncomingPacket(packet: EmugotchiLinkProtocol.LinkPacket) {
        when (packet.type) {
            EmugotchiLinkProtocol.TYPE_HELLO -> {
                val info = EmugotchiLinkProtocol.decodeHello(packet.payload) ?: return
                val wasFirstHello = peerHelloReceived.compareAndSet(false, true)
                val (compat, note) = compatibilityChecker(info)
                _state.update {
                    it.copy(
                        phase = RemoteLinkPhase.CONNECTED,
                        peerDeviceName = info.deviceName.ifBlank { it.peerDeviceName.ifBlank { "Friend" } },
                        peerModelName = info.displayName,
                        peerModelId = info.modelId,
                        isPeerCompatible = compat,
                        statusNote = note
                    )
                }
                if (wasFirstHello) {
                    onPeerAttachedStateChanged(true)
                    // Reply HELLO so an Online Relay room host also learns about the joining guest
                    sendHelloNow()
                }
            }
            EmugotchiLinkProtocol.TYPE_PING -> {
                sendAsync(EmugotchiLinkProtocol.TYPE_PONG, packet.payload)
            }
            EmugotchiLinkProtocol.TYPE_PONG -> {
                val sent = EmugotchiLinkProtocol.decodeLong(packet.payload)
                if (sent > 0L) {
                    val rtt = (System.currentTimeMillis() - sent).coerceIn(0L, 9999L).toInt()
                    _state.update { it.copy(rttMs = rtt) }
                }
            }
            EmugotchiLinkProtocol.TYPE_BYE -> {
                val msg = if (packet.payload.isNotEmpty()) String(packet.payload, Charsets.UTF_8) else "Friend disconnected"
                cleanupTransportOnly()
                onPeerAttachedStateChanged(false)
                _state.update {
                    it.copy(
                        phase = RemoteLinkPhase.IDLE,
                        transportKind = MultiplayerTransportKind.NONE,
                        hostAddressHint = "",
                        peerDeviceName = "",
                        peerModelName = "",
                        peerModelId = "",
                        rttMs = -1,
                        statusNote = msg
                    )
                }
            }
            EmugotchiLinkProtocol.TYPE_IR_UART -> {
                bumpRxCount()
                onDeliverColorIrUart(packet.payload)
            }
            EmugotchiLinkProtocol.TYPE_IR_GPIO -> {
                bumpRxCount()
                val raw = packet.payload
                var off = 0
                while (off + 4 <= raw.size) {
                    onDeliverColorGpioIr(raw.copyOfRange(off, off + 4))
                    off += 4
                }
            }
            EmugotchiLinkProtocol.TYPE_NFC_BUMP -> {
                bumpRxCount()
                onDeliverColorNfc(packet.payload)
            }
            EmugotchiLinkProtocol.TYPE_UART_RAW -> {
                bumpRxCount()
                onDeliverColorUartRaw(packet.payload)
            }
            EmugotchiLinkProtocol.TYPE_CLASSIC_IR -> {
                bumpRxCount()
                onDeliverClassicIr(packet.payload)
            }
            EmugotchiLinkProtocol.TYPE_CLASSIC_PIN -> {
                bumpRxCount()
                for (b in packet.payload) {
                    onDeliverClassicPin(b.toInt() and 0xFF)
                }
            }
            EmugotchiLinkProtocol.TYPE_NFC_TOUCH_TRIGGER -> {
                bumpRxCount()
                onRemoteNfcTouchTriggered()
            }
        }
    }

    private fun sendHelloNow() {
        val info = localHelloProvider() ?: EmugotchiLinkProtocol.HelloInfo(
            modelId = "",
            displayName = "Emugotchi",
            core = "",
            colorDeviceKey = "",
            deviceName = LanLinkTransport.localDeviceLabel(),
            appVersion = BuildConfig.VERSION_NAME
        )
        sendAsync(EmugotchiLinkProtocol.TYPE_HELLO, EmugotchiLinkProtocol.encodeHello(info), countAsTraffic = false)
    }

    private fun startHeartbeat(isOnlineRoom: Boolean) {
        heartbeatTask?.cancel(false)
        heartbeatTask = txExecutor.scheduleAtFixedRate({
            val t = activeTransport ?: return@scheduleAtFixedRate
            if (isOnlineRoom && !peerHelloReceived.get()) {
                // Re-announce HELLO every 2.5s until the second phone joins the relay room
                sendHelloNow()
            } else {
                t.sendPacket(
                    EmugotchiLinkProtocol.TYPE_PING,
                    EmugotchiLinkProtocol.encodeLong(System.currentTimeMillis())
                )
            }
        }, 2000L, 2500L, TimeUnit.MILLISECONDS)
    }

    private fun enqueueCoalescedIrUart(data: ByteArray) {
        txExecutor.execute {
            irUartBuf.write(data)
            val endsFrame = data.any { (it.toInt() and 0xFF) == 0xC1 }
            if (endsFrame || irUartBuf.size() >= 128) {
                flushIrUartLocked()
            } else if (irUartFlushTask == null) {
                irUartFlushTask = txExecutor.schedule({ flushIrUartLocked() }, 3L, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun flushIrUartLocked() {
        irUartFlushTask?.cancel(false)
        irUartFlushTask = null
        if (irUartBuf.size() <= 0) return
        val out = irUartBuf.toByteArray()
        irUartBuf.reset()
        if (activeTransport?.sendPacket(EmugotchiLinkProtocol.TYPE_IR_UART, out) == true) {
            bumpTxCount()
        }
    }

    private fun enqueueCoalescedGpioIr(data: ByteArray) {
        txExecutor.execute {
            gpioIrBuf.write(data)
            if (gpioIrBuf.size() >= 128) {
                flushGpioIrLocked()
            } else if (gpioIrFlushTask == null) {
                gpioIrFlushTask = txExecutor.schedule({ flushGpioIrLocked() }, 4L, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun flushGpioIrLocked() {
        gpioIrFlushTask?.cancel(false)
        gpioIrFlushTask = null
        if (gpioIrBuf.size() <= 0) return
        val out = gpioIrBuf.toByteArray()
        gpioIrBuf.reset()
        if (activeTransport?.sendPacket(EmugotchiLinkProtocol.TYPE_IR_GPIO, out) == true) {
            bumpTxCount()
        }
    }

    private fun sendAsync(type: Int, payload: ByteArray, countAsTraffic: Boolean = true) {
        txExecutor.execute {
            if (activeTransport?.sendPacket(type, payload) == true && countAsTraffic) {
                bumpTxCount()
            }
        }
    }

    private fun bumpTxCount() {
        val c = txCounter.incrementAndGet()
        if (c <= 10L || (c and 7L) == 0L) {
            _state.update { it.copy(txPackets = c) }
        }
    }

    private fun bumpRxCount() {
        val c = rxCounter.incrementAndGet()
        if (c <= 10L || (c and 7L) == 0L) {
            _state.update { it.copy(rxPackets = c) }
        }
    }

    private fun cleanupTransportOnly() {
        heartbeatTask?.cancel(false)
        heartbeatTask = null
        peerHelloReceived.set(false)
        val t = activeTransport
        activeTransport = null
        t?.close()
    }
}
