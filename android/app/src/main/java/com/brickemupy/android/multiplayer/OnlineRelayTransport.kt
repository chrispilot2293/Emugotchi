package com.brickemupy.android.multiplayer

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Zero-dependency pure-Kotlin RFC 6455 WebSocket transport (`ws://` and `wss://`) for Online
 * Room-Code multiplayer. Every outbound [EmugotchiLinkProtocol] frame is end-to-end encrypted
 * with AES-256-GCM derived from the shared room code so the relay never sees plaintext payloads.
 */
class OnlineRelayTransport private constructor(
    private val relayUrl: String,
    private val roomCode: String,
    private val listener: RemoteLinkTransportListener
) : RemoteLinkTransport {

    override val kind: MultiplayerTransportKind = MultiplayerTransportKind.ONLINE_RELAY

    private val closed = AtomicBoolean(false)
    private val writeLock = Any()
    private val rng = SecureRandom()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var outStream: OutputStream? = null

    private var workerThread: Thread? = null

    private fun start() {
        workerThread = Thread({
            try {
                val normalizedRoom = EmugotchiLinkProtocol.normalizeRoomCode(roomCode)
                if (normalizedRoom.length < 4) {
                    listener.onTransportError("Enter a valid Room Code (at least 4 characters).")
                    return@Thread
                }
                val rawUrl = relayUrl.trim()
                if (rawUrl.isEmpty()) {
                    listener.onTransportError("Enter a Relay WebSocket URL (wss://... or ws://...) to test online rooms.")
                    return@Thread
                }
                val wsUrl = buildRoomEndpointUrl(rawUrl, normalizedRoom)
                val uri = URI(wsUrl)
                val scheme = uri.scheme?.lowercase() ?: ""
                val isTls = scheme == "wss" || scheme == "https"
                if (!isTls && scheme != "ws" && scheme != "http") {
                    listener.onTransportError("Relay URL must start with wss:// or ws://")
                    return@Thread
                }
                val host = uri.host ?: throw IllegalArgumentException("Invalid relay host in $wsUrl")
                val port = when {
                    uri.port > 0 -> uri.port
                    isTls -> 443
                    else -> 80
                }
                val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
                    (uri.rawQuery?.let { "?$it" } ?: "")

                val plain = Socket()
                plain.connect(InetSocketAddress(host, port), 8_000)
                runCatching { plain.tcpNoDelay = true }
                runCatching { plain.keepAlive = true }

                val activeSocket: Socket = if (isTls) {
                    val sf = SSLSocketFactory.getDefault() as SSLSocketFactory
                    (sf.createSocket(plain, host, port, true) as SSLSocket).apply {
                        startHandshake()
                    }
                } else {
                    plain
                }
                if (closed.get()) {
                    runCatching { activeSocket.close() }
                    return@Thread
                }
                socket = activeSocket

                val rawOut = BufferedOutputStream(activeSocket.getOutputStream(), 8192)
                val rawIn = BufferedInputStream(activeSocket.getInputStream(), 8192)

                performWebSocketHandshake(rawOut, rawIn, host, port, isTls, path)
                synchronized(writeLock) {
                    outStream = rawOut
                }
                listener.onTransportReady(EmugotchiLinkProtocol.formatRoomCode(normalizedRoom))
                listener.onTransportConnected("Room ${EmugotchiLinkProtocol.formatRoomCode(normalizedRoom)}")

                readWebSocketLoop(DataInputStream(rawIn), normalizedRoom)
            } catch (e: Exception) {
                if (!closed.get()) {
                    listener.onTransportError("Online relay failed: ${e.message ?: e::class.java.simpleName}")
                }
            } finally {
                close()
            }
        }, "Emugotchi-Online-WS").apply {
            isDaemon = true
            start()
        }
    }

    private fun performWebSocketHandshake(
        out: OutputStream,
        inp: BufferedInputStream,
        host: String,
        port: Int,
        isTls: Boolean,
        path: String
    ) {
        val keyBytes = ByteArray(16)
        rng.nextBytes(keyBytes)
        val wsKey = Base64.getEncoder().encodeToString(keyBytes)
        val hostHeader = if ((isTls && port == 443) || (!isTls && port == 80)) host else "$host:$port"
        val req = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("User-Agent: Emugotchi-Link/1\r\n\r\n")
        }
        out.write(req.toByteArray(Charsets.US_ASCII))
        out.flush()

        val headerBuf = ByteArrayOutputStream(512)
        var state = 0
        while (headerBuf.size() < 8192) {
            val b = inp.read()
            if (b < 0) throw IllegalStateException("Relay closed during handshake")
            headerBuf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> break
                else -> 0
            }
        }
        val headerStr = String(headerBuf.toByteArray(), Charsets.ISO_8859_1)
        val statusLine = headerStr.lineSequence().firstOrNull() ?: ""
        if (!statusLine.contains("101")) {
            throw IllegalStateException("Relay HTTP upgrade rejected: $statusLine")
        }
    }

    private fun readWebSocketLoop(inp: DataInputStream, normalizedRoom: String) {
        while (!closed.get()) {
            val b0 = inp.read()
            if (b0 < 0) break
            val b1 = inp.read()
            if (b1 < 0) break

            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                len = inp.readUnsignedShort().toLong()
            } else if (len == 127L) {
                len = inp.readLong()
            }
            if (len < 0L || len > 131_072L) break

            val maskKey = if (masked) ByteArray(4).also { inp.readFully(it) } else null
            val data = ByteArray(len.toInt())
            if (data.isNotEmpty()) {
                inp.readFully(data)
                if (maskKey != null) {
                    for (i in data.indices) {
                        data[i] = (data[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                    }
                }
            }

            when (opcode) {
                0x02 -> { // Binary frame (E2E encrypted EmugotchiLinkProtocol frame)
                    val plain = EmugotchiLinkProtocol.RoomCrypto.decrypt(normalizedRoom, data) ?: continue
                    val pkt = EmugotchiLinkProtocol.decodeFrame(plain) ?: continue
                    listener.onPacketReceived(pkt)
                }
                0x08 -> { // Close
                    break
                }
                0x09 -> { // Ping -> reply Pong
                    sendWsFrame(0x0A, data)
                }
                0x0A -> { /* Pong */ }
            }
        }
        if (!closed.get()) {
            listener.onTransportClosed("Online relay session ended")
        }
    }

    private fun sendWsFrame(opcode: Int, payload: ByteArray): Boolean {
        if (closed.get()) return false
        return synchronized(writeLock) {
            val out = outStream ?: return@synchronized false
            try {
                val len = payload.size
                val headerSize = when {
                    len <= 125 -> 2
                    len <= 65535 -> 4
                    else -> 10
                }
                val mask = ByteArray(4)
                rng.nextBytes(mask)
                val frame = ByteArray(headerSize + 4 + len)
                frame[0] = (0x80 or (opcode and 0x0F)).toByte()
                var pos = 2
                when {
                    len <= 125 -> frame[1] = (0x80 or len).toByte()
                    len <= 65535 -> {
                        frame[1] = (0x80 or 126).toByte()
                        frame[2] = ((len ushr 8) and 0xFF).toByte()
                        frame[3] = (len and 0xFF).toByte()
                        pos = 4
                    }
                    else -> {
                        frame[1] = (0x80 or 127).toByte()
                        val l64 = len.toLong()
                        for (k in 0 until 8) {
                            frame[2 + k] = ((l64 ushr (56 - k * 8)) and 0xFFL).toByte()
                        }
                        pos = 10
                    }
                }
                System.arraycopy(mask, 0, frame, pos, 4)
                pos += 4
                for (i in 0 until len) {
                    frame[pos + i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                }
                out.write(frame)
                out.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun sendPacket(type: Int, payload: ByteArray): Boolean {
        val rawFrame = EmugotchiLinkProtocol.encodeFrame(type, payload)
        val encrypted = EmugotchiLinkProtocol.RoomCrypto.encrypt(roomCode, rawFrame)
        return sendWsFrame(0x02, encrypted)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { sendWsFrame(0x08, ByteArray(0)) }
        synchronized(writeLock) {
            runCatching { outStream?.close() }
            outStream = null
        }
        runCatching { socket?.close() }
        socket = null
    }

    companion object {
        fun buildRoomEndpointUrl(baseUrl: String, normalizedRoom: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            return when {
                clean.contains("{room}") -> clean.replace("{room}", normalizedRoom)
                clean.contains("?") -> "$clean&room=$normalizedRoom"
                clean.endsWith("/room") -> "$clean/$normalizedRoom"
                else -> "$clean/room/$normalizedRoom"
            }
        }

        fun connect(
            relayUrl: String,
            roomCode: String,
            listener: RemoteLinkTransportListener
        ): OnlineRelayTransport = OnlineRelayTransport(relayUrl, roomCode, listener).apply { start() }
    }
}
