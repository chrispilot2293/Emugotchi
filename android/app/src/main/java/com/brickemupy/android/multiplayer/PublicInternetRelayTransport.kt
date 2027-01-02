package com.brickemupy.android.multiplayer

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Truly-online Internet Relay transport using pure-Kotlin TLS WebSocket + MQTT v3.1.1
 * (`Sec-WebSocket-Protocol: mqtt`) over globally-reachable public brokers.
 *
 * Why this works across ANY Wi-Fi, hotspot, or 4G/5G carrier CGNAT (`10.x.x.x`) mobile network:
 *  - Every device makes an outbound TLS connection to a public cloud relay broker (zero port forwarding,
 *    zero local `192.168.x.x` or `10.x.x.x` dependency).
 *  - Supports 2-way, 3-way, AND 4-way rooms (including Tamagotchi P's 4-way!) automatically via pub/sub
 *    fan-out on topic `emugotchi/v1/<sha256_room_hash>/<senderId>`.
 *  - Every frame is end-to-end encrypted with AES-256-GCM (`EmugotchiLinkProtocol.RoomCrypto`) using
 *    the shared Room Code, and the raw Room Code is never sent to the broker (only its SHA-256 prefix).
 */
class PublicInternetRelayTransport private constructor(
    private val roomCode: String,
    private val brokerUrls: List<String>,
    private val listener: RemoteLinkTransportListener
) : RemoteLinkTransport {

    override val kind: MultiplayerTransportKind = MultiplayerTransportKind.ONLINE_RELAY

    private val closed = AtomicBoolean(false)
    private val writeLock = Any()
    private val rng = SecureRandom()

    private val clientId: String = "emg-" + ByteArray(6).also { rng.nextBytes(it) }
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private val normalizedRoom: String = EmugotchiLinkProtocol.normalizeRoomCode(roomCode)
    private val roomHash: String = computeRoomTopicHash(normalizedRoom)
    private val publishTopic: String = "emugotchi/v1/$roomHash/$clientId"
    private val subscribeFilter: String = "emugotchi/v1/$roomHash/+"

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var outStream: OutputStream? = null

    @Volatile
    private var activeBrokerLabel: String = ""

    private var workerThread: Thread? = null
    private var pingScheduler: ScheduledExecutorService? = null

    private fun start() {
        workerThread = Thread({
            if (normalizedRoom.length < 4) {
                listener.onTransportError("Enter a valid Room Code (at least 4 characters).")
                return@Thread
            }
            var lastError: String? = null
            var connectedSuccessfully = false

            for (brokerUrl in brokerUrls) {
                if (closed.get()) return@Thread
                try {
                    connectAndRunBroker(brokerUrl)
                    connectedSuccessfully = true
                    break
                } catch (e: Exception) {
                    lastError = "${URI(brokerUrl).host ?: brokerUrl}: ${e.message ?: e.javaClass.simpleName}"
                    closeSocketOnly()
                }
            }

            if (!closed.get()) {
                if (connectedSuccessfully) {
                    listener.onTransportClosed("Global online room ended")
                } else {
                    listener.onTransportError("Could not reach global internet relay ($lastError). Check your internet connection or try a custom relay URL.")
                }
            }
            close()
        }, "Emugotchi-PublicRelay").apply {
            isDaemon = true
            start()
        }
    }

    private fun connectAndRunBroker(brokerUrl: String) {
        val uri = URI(brokerUrl)
        val scheme = uri.scheme?.lowercase() ?: "wss"
        val isTls = scheme == "wss" || scheme == "https"
        val host = uri.host ?: throw IllegalArgumentException("Invalid broker host")
        val port = when {
            uri.port > 0 -> uri.port
            isTls -> 443
            else -> 80
        }
        val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/mqtt") +
            (uri.rawQuery?.let { "?$it" } ?: "")

        val plain = Socket()
        plain.connect(InetSocketAddress(host, port), 7_000)
        runCatching { plain.tcpNoDelay = true }
        runCatching { plain.keepAlive = true }
        runCatching { plain.soTimeout = 70_000 }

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
            return
        }
        socket = activeSocket
        activeBrokerLabel = host

        val rawOut = BufferedOutputStream(activeSocket.getOutputStream(), 8192)
        val rawIn = BufferedInputStream(activeSocket.getInputStream(), 8192)

        performWebSocketHandshake(rawOut, rawIn, host, port, isTls, path)
        synchronized(writeLock) {
            outStream = rawOut
        }

        // Send MQTT v3.1.1 CONNECT + SUBSCRIBE to room wildcard topic
        if (!sendWsBinaryFrame(encodeMqttConnect(clientId, keepAliveSec = 30))) {
            throw IllegalStateException("Failed to send MQTT CONNECT")
        }

        val dataIn = DataInputStream(rawIn)
        val mqttBuf = ByteArrayOutputStream(4096)
        var connAcked = false
        var subAcked = false

        // Wait up to 6 seconds for CONNACK + SUBACK
        val handshakeDeadline = System.currentTimeMillis() + 6_000L
        while (!closed.get() && (!connAcked || !subAcked) && System.currentTimeMillis() < handshakeDeadline) {
            val wsPayload = readNextWsBinaryPayload(dataIn) ?: throw IllegalStateException("Relay closed before MQTT ready")
            mqttBuf.write(wsPayload)
            val consumed = drainMqttPackets(mqttBuf) { pktType, pktBody ->
                when (pktType) {
                    MQTT_TYPE_CONNACK -> {
                        if (pktBody.size >= 2 && (pktBody[1].toInt() and 0xFF) == 0) {
                            connAcked = true
                            sendWsBinaryFrame(encodeMqttSubscribe(packetId = 1, topicFilter = subscribeFilter))
                        } else {
                            throw IllegalStateException("Broker rejected MQTT CONNECT")
                        }
                    }
                    MQTT_TYPE_SUBACK -> {
                        subAcked = true
                    }
                }
            }
            if (consumed < 0) throw IllegalStateException("Malformed MQTT handshake packet")
        }
        if (!connAcked || !subAcked) {
            throw IllegalStateException("MQTT broker handshake timed out")
        }

        // Start MQTT keepalive ping every 22s so carrier NAT never drops the idle TLS stream
        val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "Emugotchi-PublicRelay-Ping").apply { isDaemon = true }
        }
        pingScheduler = scheduler
        scheduler.scheduleWithFixedDelay({
            if (!closed.get()) {
                sendWsBinaryFrame(encodeMqttPingReq())
            }
        }, 22L, 22L, TimeUnit.SECONDS)

        val formattedRoom = EmugotchiLinkProtocol.formatRoomCode(normalizedRoom)
        listener.onTransportReady(formattedRoom)
        listener.onTransportConnected("Internet Room $formattedRoom ($host)")

        // Steady-state loop
        while (!closed.get()) {
            val wsPayload = readNextWsBinaryPayload(dataIn) ?: break
            mqttBuf.write(wsPayload)
            drainMqttPackets(mqttBuf) { pktType, pktBody ->
                if (pktType == MQTT_TYPE_PUBLISH) {
                    handleMqttPublish(pktBody)
                }
            }
        }
    }

    private fun handleMqttPublish(body: ByteArray) {
        val parsed = decodeMqttPublish(body) ?: return
        val (topic, payload) = parsed
        // Ignore our own echoed publications
        if (topic == publishTopic || topic.endsWith("/$clientId")) return
        val plain = EmugotchiLinkProtocol.RoomCrypto.decrypt(normalizedRoom, payload) ?: return
        val linkPkt = EmugotchiLinkProtocol.decodeFrame(plain) ?: return
        listener.onPacketReceived(linkPkt)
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
            append("Sec-WebSocket-Protocol: mqtt\r\n")
            append("User-Agent: Emugotchi-Link/2\r\n\r\n")
        }
        out.write(req.toByteArray(Charsets.US_ASCII))
        out.flush()

        val headerBuf = ByteArrayOutputStream(512)
        var state = 0
        while (headerBuf.size() < 8192) {
            val b = inp.read()
            if (b < 0) throw IllegalStateException("Relay closed during WebSocket handshake")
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
            throw IllegalStateException("WebSocket upgrade rejected: $statusLine")
        }
    }

    private fun readNextWsBinaryPayload(inp: DataInputStream): ByteArray? {
        while (!closed.get()) {
            val b0 = inp.read()
            if (b0 < 0) return null
            val b1 = inp.read()
            if (b1 < 0) return null

            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                len = inp.readUnsignedShort().toLong()
            } else if (len == 127L) {
                len = inp.readLong()
            }
            if (len < 0L || len > 131_072L) return null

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
                0x02, 0x00 -> return data
                0x08 -> return null
                0x09 -> sendWsFrame(0x0A, data) // Pong
                0x0A -> { /* ignore Pong */ }
            }
        }
        return null
    }

    private fun sendWsBinaryFrame(payload: ByteArray): Boolean = sendWsFrame(0x02, payload)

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
        if (closed.get()) return false
        val frame = EmugotchiLinkProtocol.encodeFrame(type, payload)
        val encrypted = EmugotchiLinkProtocol.RoomCrypto.encrypt(normalizedRoom, frame)
        val mqttPublish = encodeMqttPublish(publishTopic, encrypted)
        return sendWsBinaryFrame(mqttPublish)
    }

    private fun closeSocketOnly() {
        pingScheduler?.shutdownNow()
        pingScheduler = null
        synchronized(writeLock) {
            outStream = null
        }
        runCatching { socket?.close() }
        socket = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { sendWsFrame(0x08, ByteArray(0)) }
        closeSocketOnly()
    }

    companion object {
        const val PUBLIC_RELAY_SENTINEL: String = "public://emugotchi"

        val DEFAULT_BROKERS: List<String> = listOf(
            "wss://broker.emqx.io:8084/mqtt",
            "wss://broker.hivemq.com:8884/mqtt",
            "wss://test.mosquitto.org:8081/mqtt"
        )

        const val MQTT_TYPE_CONNECT = 1
        const val MQTT_TYPE_CONNACK = 2
        const val MQTT_TYPE_PUBLISH = 3
        const val MQTT_TYPE_SUBSCRIBE = 8
        const val MQTT_TYPE_SUBACK = 9
        const val MQTT_TYPE_PINGREQ = 12
        const val MQTT_TYPE_PINGRESP = 13

        fun isPublicSentinel(url: String): Boolean {
            val u = url.trim().lowercase()
            return u.isEmpty() || u.startsWith("public://")
        }

        fun connect(
            roomCode: String,
            listener: RemoteLinkTransportListener,
            brokers: List<String> = DEFAULT_BROKERS
        ): PublicInternetRelayTransport =
            PublicInternetRelayTransport(roomCode, brokers, listener).apply { start() }

        fun computeRoomTopicHash(normalizedRoom: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("Emugotchi-GlobalRoom-v1:$normalizedRoom".toByteArray(Charsets.UTF_8))
            return digest.take(10).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        fun encodeRemainingLength(out: ByteArrayOutputStream, len: Int) {
            var x = len
            do {
                var digit = x and 0x7F
                x = x ushr 7
                if (x > 0) digit = digit or 0x80
                out.write(digit)
            } while (x > 0)
        }

        fun writeUtf8String(out: ByteArrayOutputStream, s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            out.write((bytes.size ushr 8) and 0xFF)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }

        fun encodeMqttConnect(clientId: String, keepAliveSec: Int = 30): ByteArray {
            val body = ByteArrayOutputStream(64)
            writeUtf8String(body, "MQTT") // Protocol Name
            body.write(0x04) // Protocol Level 4 = MQTT 3.1.1
            body.write(0x02) // Connect Flags: Clean Session
            body.write((keepAliveSec ushr 8) and 0xFF)
            body.write(keepAliveSec and 0xFF)
            writeUtf8String(body, clientId)

            val pkt = ByteArrayOutputStream(body.size() + 5)
            pkt.write(MQTT_TYPE_CONNECT shl 4)
            encodeRemainingLength(pkt, body.size())
            pkt.write(body.toByteArray())
            return pkt.toByteArray()
        }

        fun encodeMqttSubscribe(packetId: Int, topicFilter: String): ByteArray {
            val body = ByteArrayOutputStream(64)
            body.write((packetId ushr 8) and 0xFF)
            body.write(packetId and 0xFF)
            writeUtf8String(body, topicFilter)
            body.write(0x00) // Requested QoS 0

            val pkt = ByteArrayOutputStream(body.size() + 5)
            pkt.write((MQTT_TYPE_SUBSCRIBE shl 4) or 0x02) // Required fixed header flags 0010
            encodeRemainingLength(pkt, body.size())
            pkt.write(body.toByteArray())
            return pkt.toByteArray()
        }

        fun encodeMqttPublish(topic: String, payload: ByteArray): ByteArray {
            val topicBytes = topic.toByteArray(Charsets.UTF_8)
            val remLen = 2 + topicBytes.size + payload.size
            val pkt = ByteArrayOutputStream(remLen + 5)
            pkt.write(MQTT_TYPE_PUBLISH shl 4) // QoS 0, DUP=0, RETAIN=0
            encodeRemainingLength(pkt, remLen)
            pkt.write((topicBytes.size ushr 8) and 0xFF)
            pkt.write(topicBytes.size and 0xFF)
            pkt.write(topicBytes)
            pkt.write(payload)
            return pkt.toByteArray()
        }

        fun encodeMqttPingReq(): ByteArray = byteArrayOf((MQTT_TYPE_PINGREQ shl 4).toByte(), 0x00)

        fun decodeMqttPublish(body: ByteArray): Pair<String, ByteArray>? {
            if (body.size < 2) return null
            val topicLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
            if (2 + topicLen > body.size) return null
            val topic = String(body, 2, topicLen, Charsets.UTF_8)
            val payload = body.copyOfRange(2 + topicLen, body.size)
            return topic to payload
        }

        /**
         * Drains zero or more complete MQTT packets from [buf], compacting any incomplete trailing bytes.
         */
        fun drainMqttPackets(
            buf: ByteArrayOutputStream,
            onPacket: (type: Int, body: ByteArray) -> Unit
        ): Int {
            val raw = buf.toByteArray()
            var offset = 0
            var count = 0
            while (offset + 2 <= raw.size) {
                val fixedHeader = raw[offset].toInt() and 0xFF
                val pktType = (fixedHeader ushr 4) and 0x0F
                var mult = 1
                var remLen = 0
                var pos = offset + 1
                var lengthComplete = false
                while (pos < raw.size) {
                    val b = raw[pos++].toInt() and 0xFF
                    remLen += (b and 0x7F) * mult
                    if ((b and 0x80) == 0) {
                        lengthComplete = true
                        break
                    }
                    mult *= 128
                    if (mult > 128 * 128 * 128) return -1
                }
                if (!lengthComplete) break
                val totalEnd = pos + remLen
                if (totalEnd > raw.size) break

                // QoS 1/2 PUBLISH carries a 2-byte Packet Identifier after topic; we always subscribe QoS 0
                val body = raw.copyOfRange(pos, totalEnd)
                onPacket(pktType, body)
                offset = totalEnd
                count++
            }
            if (offset > 0) {
                buf.reset()
                if (offset < raw.size) {
                    buf.write(raw, offset, raw.size - offset)
                }
            }
            return count
        }
    }
}
