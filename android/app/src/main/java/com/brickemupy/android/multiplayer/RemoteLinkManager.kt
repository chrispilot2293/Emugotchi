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
    private val onPeerAttachedStateChanged: (Boolean) -> Unit,
    private val onDeliverColorSoundLink: (ByteArray) -> Unit = {}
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

    // Multi-peer map for P's 3-way (keyed by deviceName + modelId)
    private val connectedPeersMap = java.util.concurrent.ConcurrentHashMap<String, String>()

    // Coalescing scratch buffers for bursty IR UART / GPIO / Classic IR envelopes (accessed only on txExecutor)
    private val irUartBuf = java.io.ByteArrayOutputStream(256)
    private var irUartFlushTask: ScheduledFuture<*>? = null
    private val gpioIrBuf = java.io.ByteArrayOutputStream(256)
    private var gpioIrFlushTask: ScheduledFuture<*>? = null
    private val classicIrBuf = java.io.ByteArrayOutputStream(128)
    private var classicIrFlushTask: ScheduledFuture<*>? = null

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

        override fun receiveSoundLinkTones(data: ByteArray) {
            if (data.isEmpty()) return
            val copy = data.copyOf()
            enqueueCoalescedSoundLink(copy)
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
            enqueueCoalescedClassicIr(copy)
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
        val usePublicInternet = PublicInternetRelayTransport.isPublicSentinel(relayUrl)
        val effectiveUrl = if (usePublicInternet) PublicInternetRelayTransport.PUBLIC_RELAY_SENTINEL else relayUrl.trim()
        val invite = EmugotchiLinkProtocol.encodeInviteCode(effectiveUrl, norm)
        _state.update {
            it.copy(
                phase = RemoteLinkPhase.CONNECTING,
                transportKind = MultiplayerTransportKind.ONLINE_RELAY,
                roomCode = formatted,
                hostAddressHint = invite,
                statusNote = if (usePublicInternet) {
                    "Connecting to global internet room $formatted (Wi-Fi & Mobile Data)..."
                } else {
                    "Connecting to online room $formatted..."
                }
            )
        }
        activeTransport = if (usePublicInternet) {
            PublicInternetRelayTransport.connect(
                roomCode = norm,
                listener = createListener(MultiplayerTransportKind.ONLINE_RELAY, roomCode = formatted)
            )
        } else {
            OnlineRelayTransport.connect(
                relayUrl = effectiveUrl,
                roomCode = norm,
                listener = createListener(MultiplayerTransportKind.ONLINE_RELAY, roomCode = formatted)
            )
        }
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
                val peerKey = "${info.deviceName}|${info.modelId}"
                val peerLabel = if (info.displayName.isNotBlank()) "${info.deviceName.ifBlank { "Friend" }} (${info.displayName})" else info.deviceName.ifBlank { "Friend" }
                connectedPeersMap[peerKey] = peerLabel
                val peerNames = connectedPeersMap.values.toList()
                val (compat, note) = compatibilityChecker(info)
                val multiNote = if (peerNames.size >= 2) {
                    "Linked with ${peerNames.size} peers: ${peerNames.joinToString(", ")}"
                } else {
                    note
                }
                _state.update {
                    it.copy(
                        phase = RemoteLinkPhase.CONNECTED,
                        peerDeviceName = info.deviceName.ifBlank { it.peerDeviceName.ifBlank { "Friend" } },
                        peerModelName = info.displayName,
                        peerModelId = info.modelId,
                        isPeerCompatible = compat,
                        connectedPeerCount = peerNames.size,
                        connectedPeerNames = peerNames,
                        statusNote = multiNote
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
                connectedPeersMap.clear()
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
                        connectedPeerCount = 0,
                        connectedPeerNames = emptyList(),
                        rttMs = -1,
                        statusNote = msg
                    )
                }
            }
            EmugotchiLinkProtocol.TYPE_IR_UART -> {
                bumpRxCount()
                val curState = _state.value
                val localKey = localHelloProvider()?.colorDeviceKey?.lowercase().orEmpty()
                val isMeetsLink = localKey == "on_meets" || localKey == "on" || localKey == "meets" ||
                    curState.peerModelId.contains("meets", ignoreCase = true) ||
                    curState.peerModelId.contains("tamagotchi_on", ignoreCase = true) ||
                    curState.peerModelId.contains("some", ignoreCase = true)
                if (curState.transportKind == MultiplayerTransportKind.WIFI_LAN && isMeetsLink) {
                    // Meets/ON GPBT03 IR stack takes ~6-8 ms to switch from TX to RX after sending a frame;
                    // sub-millisecond Wi-Fi LAN replies can otherwise arrive while the receiver is still closed!
                    val payloadCopy = packet.payload.copyOf()
                    txExecutor.schedule({ onDeliverColorIrUart(payloadCopy) }, 8L, TimeUnit.MILLISECONDS)
                } else {
                    onDeliverColorIrUart(packet.payload)
                }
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
            EmugotchiLinkProtocol.TYPE_SOUND_LINK_TONES -> {
                bumpRxCount()
                onDeliverColorSoundLink(packet.payload)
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

    private val soundToneBuf = java.io.ByteArrayOutputStream(256)
    private var soundToneFlushTask: ScheduledFuture<*>? = null

    private fun enqueueCoalescedIrUart(data: ByteArray) {
        txExecutor.execute {
            irUartBuf.write(data)
            val isBt = activeTransport?.kind == MultiplayerTransportKind.BLUETOOTH
            val endsFrame = data.any { (it.toInt() and 0xFF) == 0xC1 }
            val maxBatch = if (isBt) 256 else 128
            if (endsFrame || irUartBuf.size() >= maxBatch) {
                flushIrUartLocked()
            } else if (irUartFlushTask == null) {
                // On Bluetooth RFCOMM, wait up to 12 ms so full IrDA frames (iD/iDL/P's) travel atomically
                // instead of splitting across 15–30 ms Bluetooth ACL polling slots!
                val delayMs = if (isBt) 12L else 3L
                irUartFlushTask = txExecutor.schedule({ flushIrUartLocked() }, delayMs, TimeUnit.MILLISECONDS)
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
            val isBt = activeTransport?.kind == MultiplayerTransportKind.BLUETOOTH
            val maxBatch = if (isBt) 256 else 128
            if (gpioIrBuf.size() >= maxBatch) {
                flushGpioIrLocked()
            } else if (gpioIrFlushTask == null) {
                // +Color transmits 10–14 ms pulse bursts: hold 16 ms on Bluetooth so the entire burst
                // crosses RFCOMM as one intact sequence rather than fragmenting mid-bit!
                val delayMs = if (isBt) 16L else 4L
                gpioIrFlushTask = txExecutor.schedule({ flushGpioIrLocked() }, delayMs, TimeUnit.MILLISECONDS)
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

    private fun enqueueCoalescedClassicIr(data: ByteArray) {
        txExecutor.execute {
            classicIrBuf.write(data)
            val isBt = activeTransport?.kind == MultiplayerTransportKind.BLUETOOTH
            val maxBatch = if (isBt) 64 else 48
            if (classicIrBuf.size() >= maxBatch) {
                flushClassicIrLocked()
            } else if (classicIrFlushTask == null) {
                // Coalesce 1-byte SPLB32 IR bursts into a single RFCOMM/TCP frame so V3/Uratama never
                // fragments mid-packet across Bluetooth radio intervals!
                val delayMs = if (isBt) 14L else 4L
                classicIrFlushTask = txExecutor.schedule({ flushClassicIrLocked() }, delayMs, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun flushClassicIrLocked() {
        classicIrFlushTask?.cancel(false)
        classicIrFlushTask = null
        if (classicIrBuf.size() <= 0) return
        val out = classicIrBuf.toByteArray()
        classicIrBuf.reset()
        if (activeTransport?.sendPacket(EmugotchiLinkProtocol.TYPE_CLASSIC_IR, out) == true) {
            bumpTxCount()
        }
    }

    private fun enqueueCoalescedSoundLink(data: ByteArray) {
        if (activeTransport?.kind != MultiplayerTransportKind.BLUETOOTH) {
            sendAsync(EmugotchiLinkProtocol.TYPE_SOUND_LINK_TONES, data)
            return
        }
        txExecutor.execute {
            soundToneBuf.write(data)
            if (soundToneBuf.size() >= 256) {
                flushSoundLinkLocked()
            } else if (soundToneFlushTask == null) {
                soundToneFlushTask = txExecutor.schedule({ flushSoundLinkLocked() }, 14L, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun flushSoundLinkLocked() {
        soundToneFlushTask?.cancel(false)
        soundToneFlushTask = null
        if (soundToneBuf.size() <= 0) return
        val out = soundToneBuf.toByteArray()
        soundToneBuf.reset()
        if (activeTransport?.sendPacket(EmugotchiLinkProtocol.TYPE_SOUND_LINK_TONES, out) == true) {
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
        connectedPeersMap.clear()
        val t = activeTransport
        activeTransport = null
        t?.close()
    }
}
