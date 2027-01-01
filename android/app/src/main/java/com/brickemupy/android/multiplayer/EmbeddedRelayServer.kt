package com.brickemupy.android.multiplayer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class EmbeddedRelayUiState(
    val isRunning: Boolean = false,
    val port: Int = EmbeddedRelayServer.DEFAULT_PORT,
    val localWsUrl: String = "",
    val publicHostOverride: String = "",
    val activeRoomCode: String = "",
    val inviteCode: String = "",
    val activeRooms: Int = 0,
    val connectedClients: Int = 0,
    val statusNote: String = "Off — host an experimental Emugotchi relay server right on this phone and share an Invite Code."
)

/**
 * Experimental zero-dependency pure-Kotlin RFC 6455 WebSocket room relay server that runs directly
 * on the Android device. Supports up to 4 simultaneous peers per room (2-player links and Tamagotchi
 * P's 3-way links!), forwarding E2E-encrypted binary [EmugotchiLinkProtocol] frames from any peer in
 * `/room/<CODE>` to all other peers in that room.
 *
 * Pair with [EmugotchiLinkProtocol.encodeInviteCode] / [EmugotchiLinkProtocol.decodeInviteCode] so
 * friends can connect by pasting a single `EMUG1-...` Invite Code!
 */
class EmbeddedRelayServer {

    companion object {
        const val DEFAULT_PORT = 8765
        const val MAX_PEERS_PER_ROOM = 4
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        fun detectLocalIpv4(): String {
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                var fallback: String? = null
                for (iface in ifaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                                return ip
                            }
                            if (fallback == null) fallback = ip
                        }
                    }
                }
                if (fallback != null) return fallback
            }
            return "127.0.0.1"
        }
    }

    private class ClientConn(
        val id: Int,
        val room: String,
        val socket: Socket,
        val out: OutputStream
    ) {
        val writeLock = Any()
        fun sendBinaryFrame(payload: ByteArray): Boolean = synchronized(writeLock) {
            try {
                val len = payload.size
                val headerSize = when {
                    len <= 125 -> 2
                    len <= 65535 -> 4
                    else -> 10
                }
                val frame = ByteArray(headerSize + len)
                frame[0] = 0x82.toByte() // FIN + Binary opcode
                var pos = 2
                when {
                    len <= 125 -> frame[1] = len.toByte()
                    len <= 65535 -> {
                        frame[1] = 126.toByte()
                        frame[2] = ((len ushr 8) and 0xFF).toByte()
                        frame[3] = (len and 0xFF).toByte()
                        pos = 4
                    }
                    else -> {
                        frame[1] = 127.toByte()
                        val l64 = len.toLong()
                        for (k in 0 until 8) {
                            frame[2 + k] = ((l64 ushr (56 - k * 8)) and 0xFFL).toByte()
                        }
                        pos = 10
                    }
                }
                System.arraycopy(payload, 0, frame, pos, len)
                out.write(frame)
                out.flush()
                true
            } catch (_: Exception) {
                false
            }
        }

        fun sendControlFrame(opcode: Int, payload: ByteArray) = synchronized(writeLock) {
            runCatching {
                val len = minOf(payload.size, 125)
                val frame = ByteArray(2 + len)
                frame[0] = (0x80 or (opcode and 0x0F)).toByte()
                frame[1] = len.toByte()
                if (len > 0) System.arraycopy(payload, 0, frame, 2, len)
                out.write(frame)
                out.flush()
            }
        }

        fun closeQuiet() {
            runCatching { socket.close() }
        }
    }

    private val _state = MutableStateFlow(EmbeddedRelayUiState())
    val state: StateFlow<EmbeddedRelayUiState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    private val nextClientId = AtomicInteger(1)
    private val rooms = ConcurrentHashMap<String, CopyOnWriteArrayList<ClientConn>>()

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    val boundPort: Int
        get() = serverSocket?.localPort ?: _state.value.port

    fun start(
        port: Int = DEFAULT_PORT,
        roomCode: String = EmugotchiLinkProtocol.generateRoomCode(),
        publicHostOverride: String = ""
    ): Boolean {
        stop()
        val normRoom = EmugotchiLinkProtocol.normalizeRoomCode(roomCode)
            .ifBlank { EmugotchiLinkProtocol.generateRoomCode() }
        val fmtRoom = EmugotchiLinkProtocol.formatRoomCode(normRoom)
        return try {
            val srv = ServerSocket(port.coerceIn(0, 65535))
            val actualPort = srv.localPort
            serverSocket = srv
            running.set(true)

            val localIp = detectLocalIpv4()
            val localWs = "ws://$localIp:$actualPort"
            val shareUrl = buildShareUrl(localIp, actualPort, publicHostOverride)
            val invite = EmugotchiLinkProtocol.encodeInviteCode(shareUrl, normRoom)

            _state.update {
                it.copy(
                    isRunning = true,
                    port = actualPort,
                    localWsUrl = localWs,
                    publicHostOverride = publicHostOverride.trim(),
                    activeRoomCode = fmtRoom,
                    inviteCode = invite,
                    activeRooms = 0,
                    connectedClients = 0,
                    statusNote = "Running on $localWs — share your Invite Code (port-forward TCP $actualPort or use Tailscale/ZeroTier for internet friends)."
                )
            }

            acceptThread = Thread({
                while (running.get()) {
                    val sock = try {
                        srv.accept()
                    } catch (_: Exception) {
                        break
                    }
                    Thread({ handleClient(sock) }, "Emugotchi-Relay-Client-${nextClientId.get()}").apply {
                        isDaemon = true
                        start()
                    }
                }
            }, "Emugotchi-EmbeddedRelay-Accept").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            stop()
            _state.update {
                it.copy(
                    isRunning = false,
                    statusNote = "Could not start local server on port $port: ${e.message ?: e::class.java.simpleName}"
                )
            }
            false
        }
    }

    fun updatePublicHost(publicHostOverride: String, roomCodeOverride: String? = null) {
        val cur = _state.value
        val localIp = detectLocalIpv4()
        val activePort = boundPort
        val normRoom = EmugotchiLinkProtocol.normalizeRoomCode(roomCodeOverride ?: cur.activeRoomCode)
            .ifBlank { EmugotchiLinkProtocol.generateRoomCode() }
        val shareUrl = buildShareUrl(localIp, activePort, publicHostOverride)
        val invite = EmugotchiLinkProtocol.encodeInviteCode(shareUrl, normRoom)
        _state.update {
            it.copy(
                publicHostOverride = publicHostOverride.trim(),
                activeRoomCode = EmugotchiLinkProtocol.formatRoomCode(normRoom),
                inviteCode = invite
            )
        }
    }

    private fun buildShareUrl(localIp: String, port: Int, override: String): String {
        val clean = override.trim()
        if (clean.isEmpty()) return "ws://$localIp:$port"
        if (clean.startsWith("ws://", ignoreCase = true) || clean.startsWith("wss://", ignoreCase = true)) {
            return clean.trimEnd('/')
        }
        return if (clean.contains(":")) "ws://$clean" else "ws://$clean:$port"
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        for ((_, list) in rooms) {
            for (c in list) c.closeQuiet()
            list.clear()
        }
        rooms.clear()
        _state.update {
            it.copy(
                isRunning = false,
                activeRooms = 0,
                connectedClients = 0,
                statusNote = "Off — host an experimental Emugotchi relay server right on this phone and share an Invite Code."
            )
        }
    }

    private fun handleClient(sock: Socket) {
        var client: ClientConn? = null
        try {
            runCatching { sock.tcpNoDelay = true }
            runCatching { sock.keepAlive = true }
            val rawIn = BufferedInputStream(sock.getInputStream(), 8192)
            val rawOut = sock.getOutputStream()

            // Read HTTP Upgrade request headers
            val headerBuf = ByteArrayOutputStream(512)
            var state = 0
            while (headerBuf.size() < 8192) {
                val b = rawIn.read()
                if (b < 0) return
                headerBuf.write(b)
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> break
                    else -> 0
                }
            }
            val headersText = String(headerBuf.toByteArray(), Charsets.ISO_8859_1)
            val lines = headersText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val path = requestLine.split(" ").getOrNull(1).orEmpty()
            val wsKey = lines.firstOrNull { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }
                ?.substringAfter(":")?.trim().orEmpty()

            if (wsKey.isEmpty()) {
                val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\nEmugotchi Relay Server OK\n"
                rawOut.write(resp.toByteArray(Charsets.US_ASCII))
                rawOut.flush()
                return
            }

            val room = extractRoomFromPath(path)
            val list = rooms.computeIfAbsent(room) { CopyOnWriteArrayList() }
            if (list.size >= MAX_PEERS_PER_ROOM) {
                val resp = "HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\nRoom full\n"
                rawOut.write(resp.toByteArray(Charsets.US_ASCII))
                rawOut.flush()
                return
            }

            val acceptHash = MessageDigest.getInstance("SHA-1")
                .digest((wsKey + WS_GUID).toByteArray(Charsets.US_ASCII))
            val acceptKey = Base64.getEncoder().encodeToString(acceptHash)
            val upgrade = buildString {
                append("HTTP/1.1 101 Switching Protocols\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Accept: ").append(acceptKey).append("\r\n\r\n")
            }
            rawOut.write(upgrade.toByteArray(Charsets.US_ASCII))
            rawOut.flush()

            val conn = ClientConn(nextClientId.getAndIncrement(), room, sock, rawOut)
            client = conn
            list.add(conn)
            refreshCounts()

            val din = DataInputStream(rawIn)
            while (running.get() && !sock.isClosed) {
                val b0 = din.read()
                if (b0 < 0) break
                val b1 = din.read()
                if (b1 < 0) break

                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) len = din.readUnsignedShort().toLong()
                else if (len == 127L) len = din.readLong()
                if (len < 0L || len > 131_072L) break

                val maskKey = if (masked) ByteArray(4).also { din.readFully(it) } else null
                val data = ByteArray(len.toInt())
                if (data.isNotEmpty()) {
                    din.readFully(data)
                    if (maskKey != null) {
                        for (i in data.indices) {
                            data[i] = (data[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                        }
                    }
                }

                when (opcode) {
                    0x02 -> {
                        // Broadcast binary frame to all OTHER peers in the same room (2-way or P's 3-way!)
                        val peers = rooms[room]
                        if (peers != null) {
                            for (peer in peers) {
                                if (peer.id != conn.id) {
                                    peer.sendBinaryFrame(data)
                                }
                            }
                        }
                    }
                    0x08 -> {
                        conn.sendControlFrame(0x08, ByteArray(0))
                        break
                    }
                    0x09 -> conn.sendControlFrame(0x0A, data)
                }
            }
        } catch (_: Exception) {
            // Client disconnected cleanly
        } finally {
            client?.let { c ->
                rooms[c.room]?.let { list ->
                    list.remove(c)
                    if (list.isEmpty()) rooms.remove(c.room, list)
                }
                c.closeQuiet()
            } ?: runCatching { sock.close() }
            refreshCounts()
        }
    }

    private fun extractRoomFromPath(rawPath: String): String {
        val clean = rawPath.substringBefore('?').trimEnd('/')
        val query = rawPath.substringAfter('?', "")
        val fromQuery = query.split('&')
            .firstOrNull { it.startsWith("room=", ignoreCase = true) }
            ?.substringAfter('=')
        val raw = when {
            !fromQuery.isNullOrBlank() -> fromQuery
            clean.contains("/room/") -> clean.substringAfterLast("/room/")
            clean.length > 1 -> clean.substringAfterLast('/')
            else -> "DEFAULT"
        }
        return EmugotchiLinkProtocol.normalizeRoomCode(raw).ifBlank { "DEFAULT" }
    }

    private fun refreshCounts() {
        var total = 0
        var active = 0
        for ((_, list) in rooms) {
            if (list.isNotEmpty()) {
                active++
                total += list.size
            }
        }
        _state.update {
            if (it.isRunning) it.copy(activeRooms = active, connectedClients = total) else it
        }
    }
}
