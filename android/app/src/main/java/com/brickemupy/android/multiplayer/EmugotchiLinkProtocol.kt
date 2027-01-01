package com.brickemupy.android.multiplayer

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Compact binary framing protocol & optional room-code AES-256-GCM encryption for
 * Emugotchi app-to-app multiplayer (Local Wi-Fi LAN, Local Bluetooth RFCOMM, and Online Relay).
 *
 * Frame layout (big-endian, 10-byte header):
 *  - [0..3]  Magic `"EMLK"` (0x454D4C4B)
 *  - [4]     Protocol version (1)
 *  - [5]     Packet type (`TYPE_*`)
 *  - [6..9]  Payload length (0..65536)
 *  - [10..]  Payload bytes
 */
object EmugotchiLinkProtocol {
    const val MAGIC: Int = 0x454D4C4B // "EMLK"
    const val PROTOCOL_VERSION: Int = 1
    const val MAX_PAYLOAD_BYTES: Int = 65_536

    const val TYPE_HELLO: Int = 0x01
    const val TYPE_IR_UART: Int = 0x02
    const val TYPE_IR_GPIO: Int = 0x03
    const val TYPE_NFC_BUMP: Int = 0x04
    const val TYPE_UART_RAW: Int = 0x05
    const val TYPE_CLASSIC_IR: Int = 0x06
    const val TYPE_CLASSIC_PIN: Int = 0x07
    const val TYPE_NFC_TOUCH_TRIGGER: Int = 0x08
    const val TYPE_PING: Int = 0x09
    const val TYPE_PONG: Int = 0x0A
    const val TYPE_BYE: Int = 0x0B
    const val TYPE_SOUND_LINK_TONES: Int = 0x0C

    private const val ROOM_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    private const val INVITE_PREFIX = "EMUG1-"
    private val rng = SecureRandom()

    data class LinkPacket(val type: Int, val payload: ByteArray)

    data class InviteInfo(
        val relayUrl: String,
        val roomCode: String
    )

    data class HelloInfo(
        val modelId: String,
        val displayName: String,
        val core: String,
        val colorDeviceKey: String,
        val deviceName: String,
        val appVersion: String
    )

    fun generateRoomCode(): String {
        val sb = StringBuilder(6)
        repeat(6) {
            sb.append(ROOM_ALPHABET[rng.nextInt(ROOM_ALPHABET.length)])
        }
        return sb.toString()
    }

    fun normalizeRoomCode(raw: String): String =
        raw.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }.take(12)

    fun formatRoomCode(code: String): String {
        val norm = normalizeRoomCode(code)
        return if (norm.length == 6) "${norm.substring(0, 3)}-${norm.substring(3)}" else norm
    }

    /** Encodes a relay server URL + room code into a compact single-paste invite code (`EMUG1-...`). */
    fun encodeInviteCode(relayUrl: String, roomCode: String): String {
        val raw = "${relayUrl.trim()}|${normalizeRoomCode(roomCode)}".toByteArray(Charsets.UTF_8)
        val b64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        return "$INVITE_PREFIX$b64"
    }

    /** Decodes an `EMUG1-...` invite code back into `(relayUrl, roomCode)`, or returns null if invalid. */
    fun decodeInviteCode(rawInput: String): InviteInfo? {
        val cleaned = rawInput.trim()
        if (!cleaned.startsWith(INVITE_PREFIX, ignoreCase = true)) return null
        val body = cleaned.substring(INVITE_PREFIX.length).trim()
        if (body.isEmpty()) return null
        val decoded = runCatching {
            String(java.util.Base64.getUrlDecoder().decode(body), Charsets.UTF_8)
        }.getOrNull() ?: return null
        val sep = decoded.lastIndexOf('|')
        if (sep <= 0 || sep >= decoded.length - 1) return null
        val url = decoded.substring(0, sep).trim()
        val room = normalizeRoomCode(decoded.substring(sep + 1))
        if (url.isEmpty() || room.length < 4) return null
        return InviteInfo(relayUrl = url, roomCode = room)
    }

    fun encodeFrame(type: Int, payload: ByteArray): ByteArray {
        val len = payload.size.coerceAtMost(MAX_PAYLOAD_BYTES)
        val out = ByteArray(10 + len)
        out[0] = ((MAGIC ushr 24) and 0xFF).toByte()
        out[1] = ((MAGIC ushr 16) and 0xFF).toByte()
        out[2] = ((MAGIC ushr 8) and 0xFF).toByte()
        out[3] = (MAGIC and 0xFF).toByte()
        out[4] = PROTOCOL_VERSION.toByte()
        out[5] = (type and 0xFF).toByte()
        out[6] = ((len ushr 24) and 0xFF).toByte()
        out[7] = ((len ushr 16) and 0xFF).toByte()
        out[8] = ((len ushr 8) and 0xFF).toByte()
        out[9] = (len and 0xFF).toByte()
        if (len > 0) {
            System.arraycopy(payload, 0, out, 10, len)
        }
        return out
    }

    fun decodeFrame(bytes: ByteArray): LinkPacket? {
        if (bytes.size < 10) return null
        val magic = ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
        if (magic != MAGIC) return null
        val ver = bytes[4].toInt() and 0xFF
        if (ver != PROTOCOL_VERSION) return null
        val type = bytes[5].toInt() and 0xFF
        val len = ((bytes[6].toInt() and 0xFF) shl 24) or
            ((bytes[7].toInt() and 0xFF) shl 16) or
            ((bytes[8].toInt() and 0xFF) shl 8) or
            (bytes[9].toInt() and 0xFF)
        if (len < 0 || len > MAX_PAYLOAD_BYTES || 10 + len > bytes.size) return null
        val payload = if (len == 0) ByteArray(0) else bytes.copyOfRange(10, 10 + len)
        return LinkPacket(type, payload)
    }

    fun writeFrameToStream(out: DataOutputStream, type: Int, payload: ByteArray) {
        val frame = encodeFrame(type, payload)
        out.write(frame)
        out.flush()
    }

    fun readFrameFromStream(inp: DataInputStream): LinkPacket? {
        val magic = try {
            inp.readInt()
        } catch (_: EOFException) {
            return null
        }
        if (magic != MAGIC) return null
        val ver = inp.readUnsignedByte()
        if (ver != PROTOCOL_VERSION) return null
        val type = inp.readUnsignedByte()
        val len = inp.readInt()
        if (len < 0 || len > MAX_PAYLOAD_BYTES) return null
        val payload = ByteArray(len)
        if (len > 0) {
            inp.readFully(payload)
        }
        return LinkPacket(type, payload)
    }

    fun encodeHello(info: HelloInfo): ByteArray {
        val joined = listOf(
            sanitizeField(info.modelId),
            sanitizeField(info.displayName),
            sanitizeField(info.core),
            sanitizeField(info.colorDeviceKey),
            sanitizeField(info.deviceName),
            sanitizeField(info.appVersion)
        ).joinToString("\t")
        return joined.toByteArray(Charsets.UTF_8)
    }

    fun decodeHello(payload: ByteArray): HelloInfo? {
        val parts = String(payload, Charsets.UTF_8).split('\t')
        if (parts.size < 6) return null
        return HelloInfo(
            modelId = parts[0],
            displayName = parts[1],
            core = parts[2],
            colorDeviceKey = parts[3],
            deviceName = parts[4],
            appVersion = parts[5]
        )
    }

    fun encodeLong(v: Long): ByteArray = byteArrayOf(
        ((v ushr 56) and 0xFFL).toByte(),
        ((v ushr 48) and 0xFFL).toByte(),
        ((v ushr 40) and 0xFFL).toByte(),
        ((v ushr 32) and 0xFFL).toByte(),
        ((v ushr 24) and 0xFFL).toByte(),
        ((v ushr 16) and 0xFFL).toByte(),
        ((v ushr 8) and 0xFFL).toByte(),
        (v and 0xFFL).toByte()
    )

    fun decodeLong(b: ByteArray): Long {
        if (b.size < 8) return 0L
        return ((b[0].toLong() and 0xFFL) shl 56) or
            ((b[1].toLong() and 0xFFL) shl 48) or
            ((b[2].toLong() and 0xFFL) shl 40) or
            ((b[3].toLong() and 0xFFL) shl 32) or
            ((b[4].toLong() and 0xFFL) shl 24) or
            ((b[5].toLong() and 0xFFL) shl 16) or
            ((b[6].toLong() and 0xFFL) shl 8) or
            (b[7].toLong() and 0xFFL)
    }

    private fun sanitizeField(s: String): String = s.replace('\t', ' ').replace('\n', ' ').trim()

    /**
     * End-to-end AES-256-GCM encryption derived from the shared room code so relay servers
     * cannot inspect raw emulated link traffic.
     */
    object RoomCrypto {
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        private fun deriveKey(roomCode: String): SecretKeySpec {
            val norm = normalizeRoomCode(roomCode)
            val digest = MessageDigest.getInstance("SHA-256")
            val keyBytes = digest.digest("Emugotchi-Link-v1:$norm".toByteArray(Charsets.UTF_8))
            return SecretKeySpec(keyBytes, "AES")
        }

        fun encrypt(roomCode: String, plaintext: ByteArray): ByteArray {
            val iv = ByteArray(IV_BYTES)
            rng.nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(roomCode), GCMParameterSpec(TAG_BITS, iv))
            val ct = cipher.doFinal(plaintext)
            val out = ByteArray(IV_BYTES + ct.size)
            System.arraycopy(iv, 0, out, 0, IV_BYTES)
            System.arraycopy(ct, 0, out, IV_BYTES, ct.size)
            return out
        }

        fun decrypt(roomCode: String, ciphertext: ByteArray): ByteArray? {
            if (ciphertext.size <= IV_BYTES + 16) return null
            return runCatching {
                val iv = ciphertext.copyOfRange(0, IV_BYTES)
                val body = ciphertext.copyOfRange(IV_BYTES, ciphertext.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, deriveKey(roomCode), GCMParameterSpec(TAG_BITS, iv))
                cipher.doFinal(body)
            }.getOrNull()
        }
    }
}
