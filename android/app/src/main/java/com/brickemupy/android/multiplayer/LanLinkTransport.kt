package com.brickemupy.android.multiplayer

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local Wi-Fi LAN / Hotspot transport using TCP (`TCP_NODELAY = true`) and Android [NsdManager]
 * mDNS discovery (`_emugotchi-link._tcp.`) with direct IP:Port fallback.
 */
class LanLinkTransport private constructor(
    private val context: Context,
    private val listener: RemoteLinkTransportListener
) : RemoteLinkTransport {

    override val kind: MultiplayerTransportKind = MultiplayerTransportKind.WIFI_LAN

    private class TcpPeer(
        val socket: Socket,
        val label: String,
        val writeLock: Any = Any()
    ) {
        val out = socket.getOutputStream()
        fun sendFrame(frame: ByteArray): Boolean = synchronized(writeLock) {
            try {
                out.write(frame)
                out.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
        fun closeQuietly() {
            runCatching { out.close() }
            runCatching { socket.close() }
        }
    }

    private val closed = AtomicBoolean(false)
    private val peers = java.util.concurrent.CopyOnWriteArrayList<TcpPeer>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var workerThread: Thread? = null

    private fun startHosting(deviceName: String, modelName: String) {
        workerThread = Thread({
            try {
                val ss = ServerSocket(0).apply { reuseAddress = true }
                serverSocket = ss
                val port = ss.localPort
                val ip = getLocalIpv4Address() ?: "127.0.0.1"
                val hint = "$ip:$port"
                registerNsdService(deviceName, modelName, port)
                listener.onTransportReady(hint)

                // Accept up to 3 simultaneous peers so Tamagotchi P's 3-way connection works over Wi-Fi LAN!
                while (!closed.get()) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    if (closed.get()) {
                        runCatching { sock.close() }
                        break
                    }
                    if (peers.size >= 3) {
                        runCatching { sock.close() }
                        continue
                    }
                    runCatching { sock.tcpNoDelay = true }
                    runCatching { sock.keepAlive = true }
                    val label = sock.inetAddress?.hostAddress ?: "Wi-Fi Peer"
                    val peer = TcpPeer(sock, label)
                    peers.add(peer)
                    listener.onTransportConnected(label)
                    Thread({ readLoop(peer, isHostHub = true) }, "Emugotchi-LAN-Peer-${peers.size}").apply {
                        isDaemon = true
                        start()
                    }
                }
            } catch (e: Exception) {
                if (!closed.get() && peers.isEmpty()) {
                    listener.onTransportError("Wi-Fi Host stopped: ${e.message ?: e::class.java.simpleName}")
                }
            } finally {
                unregisterNsdService()
            }
        }, "Emugotchi-LAN-Host").apply {
            isDaemon = true
            start()
        }
    }

    private fun startConnecting(host: String, port: Int) {
        workerThread = Thread({
            try {
                val sock = Socket()
                sock.connect(InetSocketAddress(host.trim(), port), 6_000)
                if (closed.get()) {
                    runCatching { sock.close() }
                    return@Thread
                }
                runCatching { sock.tcpNoDelay = true }
                runCatching { sock.keepAlive = true }
                val peer = TcpPeer(sock, "$host:$port")
                peers.add(peer)
                listener.onTransportConnected("$host:$port")
                readLoop(peer, isHostHub = false)
            } catch (e: Exception) {
                if (!closed.get()) {
                    listener.onTransportError("Wi-Fi connect failed ($host:$port): ${e.message ?: e::class.java.simpleName}")
                }
            }
        }, "Emugotchi-LAN-Client").apply {
            isDaemon = true
            start()
        }
    }

    private fun isBroadcastTraffic(type: Int): Boolean =
        type == EmugotchiLinkProtocol.TYPE_IR_UART ||
            type == EmugotchiLinkProtocol.TYPE_IR_GPIO ||
            type == EmugotchiLinkProtocol.TYPE_NFC_BUMP ||
            type == EmugotchiLinkProtocol.TYPE_UART_RAW ||
            type == EmugotchiLinkProtocol.TYPE_CLASSIC_IR ||
            type == EmugotchiLinkProtocol.TYPE_CLASSIC_PIN ||
            type == EmugotchiLinkProtocol.TYPE_SOUND_LINK_TONES ||
            type == EmugotchiLinkProtocol.TYPE_HELLO

    private fun readLoop(peer: TcpPeer, isHostHub: Boolean) {
        try {
            val inp = DataInputStream(BufferedInputStream(peer.socket.getInputStream(), 8192))
            while (!closed.get()) {
                val pkt = EmugotchiLinkProtocol.readFrameFromStream(inp) ?: break
                // Multi-peer hub relay (P's 3-way): fan out traffic from peer A to peer B as well as local host
                if (isHostHub && peers.size > 1 && isBroadcastTraffic(pkt.type)) {
                    val frame = EmugotchiLinkProtocol.encodeFrame(pkt.type, pkt.payload)
                    for (other in peers) {
                        if (other !== peer) other.sendFrame(frame)
                    }
                }
                listener.onPacketReceived(pkt)
            }
        } catch (_: Exception) {
        } finally {
            peers.remove(peer)
            peer.closeQuietly()
            if (!closed.get() && peers.isEmpty()) {
                listener.onTransportClosed("Wi-Fi peer disconnected")
                close()
            }
        }
    }

    override fun sendPacket(type: Int, payload: ByteArray): Boolean {
        if (closed.get() || peers.isEmpty()) return false
        val frame = EmugotchiLinkProtocol.encodeFrame(type, payload)
        var anySent = false
        for (p in peers) {
            if (p.sendFrame(frame)) anySent = true
        }
        return anySent
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        unregisterNsdService()
        for (p in peers) p.closeQuietly()
        peers.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun registerNsdService(deviceName: String, modelName: String, port: Int) {
        runCatching {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = mgr
            val safeDev = deviceName.replace("|", " ").take(18)
            val safeModel = modelName.replace("|", " ").take(24)
            val info = NsdServiceInfo().apply {
                serviceName = "Emugotchi|$safeDev|$safeModel"
                serviceType = NSD_SERVICE_TYPE
                setPort(port)
            }
            val regListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            registrationListener = regListener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener)
        }
    }

    private fun unregisterNsdService() {
        val mgr = nsdManager
        val reg = registrationListener
        registrationListener = null
        if (mgr != null && reg != null) {
            runCatching { mgr.unregisterService(reg) }
        }
    }

    /**
     * Live mDNS browser for finding nearby Emugotchi hosts on the same Wi-Fi network or hotspot.
     */
    class LanDiscoverySession(
        private val context: Context,
        private val onPeersChanged: (List<DiscoveredPeer>) -> Unit
    ) {
        private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        private val peersLock = Any()
        private val peers = LinkedHashMap<String, DiscoveredPeer>()
        private var discoveryListener: NsdManager.DiscoveryListener? = null
        private val active = AtomicBoolean(false)

        fun start() {
            val mgr = nsdManager ?: return
            if (!active.compareAndSet(false, true)) return
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (!service.serviceType.contains("emugotchi-link")) return
                    resolveServiceSafe(mgr, service)
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    val snapshot = synchronized(peersLock) {
                        peers.remove(service.serviceName)
                        peers.values.toList()
                    }
                    onPeersChanged(snapshot)
                }

                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    active.set(false)
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            discoveryListener = listener
            runCatching {
                mgr.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure {
                active.set(false)
            }
        }

        @Suppress("DEPRECATION")
        private fun resolveServiceSafe(mgr: NsdManager, service: NsdServiceInfo) {
            runCatching {
                mgr.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val hostAddr = serviceInfo.host?.hostAddress ?: return
                        val port = serviceInfo.port
                        if (port <= 0) return
                        val rawName = serviceInfo.serviceName ?: "Emugotchi"
                        val parts = rawName.split('|')
                        val devName = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: rawName
                        val modelLabel = parts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "Emugotchi Host"
                        val peer = DiscoveredPeer(
                            id = "lan:$hostAddr:$port",
                            displayName = devName,
                            modelLabel = modelLabel,
                            transport = MultiplayerTransportKind.WIFI_LAN,
                            address = hostAddr,
                            port = port
                        )
                        val snapshot = synchronized(peersLock) {
                            peers[rawName] = peer
                            peers.values.toList()
                        }
                        onPeersChanged(snapshot)
                    }
                })
            }
        }

        fun stop() {
            if (!active.compareAndSet(true, false)) return
            val mgr = nsdManager
            val dl = discoveryListener
            discoveryListener = null
            if (mgr != null && dl != null) {
                runCatching { mgr.stopServiceDiscovery(dl) }
            }
            synchronized(peersLock) { peers.clear() }
        }
    }

    companion object {
        const val NSD_SERVICE_TYPE = "_emugotchi-link._tcp."

        fun host(
            context: Context,
            deviceName: String,
            modelName: String,
            listener: RemoteLinkTransportListener
        ): LanLinkTransport = LanLinkTransport(context.applicationContext, listener).apply {
            startHosting(deviceName, modelName)
        }

        fun connect(
            context: Context,
            host: String,
            port: Int,
            listener: RemoteLinkTransportListener
        ): LanLinkTransport = LanLinkTransport(context.applicationContext, listener).apply {
            startConnecting(host, port)
        }

        fun getLocalIpv4Address(): String? {
            return runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                var fallback: String? = null
                while (ifaces.hasMoreElements()) {
                    val ni = ifaces.nextElement()
                    if (!ni.isUp || ni.isLoopback) continue
                    val addrs = ni.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (ni.name.startsWith("wlan") || ni.name.startsWith("ap") || ni.name.startsWith("swlan")) {
                                return ip
                            }
                            if (fallback == null) fallback = ip
                        }
                    }
                }
                fallback
            }.getOrNull()
        }

        fun parseHostAndPort(input: String): Pair<String, Int>? {
            val trimmed = input.trim()
            val idx = trimmed.lastIndexOf(':')
            if (idx <= 0 || idx >= trimmed.length - 1) return null
            val host = trimmed.substring(0, idx).trim()
            val port = trimmed.substring(idx + 1).trim().toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) return null
            return host to port
        }

        fun localDeviceLabel(): String =
            Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android Phone"
    }
}
