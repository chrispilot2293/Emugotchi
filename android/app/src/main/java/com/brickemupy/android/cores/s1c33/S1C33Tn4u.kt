package com.brickemupy.android.cores.s1c33

/**
 * Pure Kotlin port of `WavieGotchi/TamaNest` (`components/tama_core/tn4u/`:
 * `tn4u.c`, `tn4u_radio.c`, `tn4u_peer.c`, `tn4u_profile.c`, `tn4u_idle.c`, and `tc_periph.c` BUMP sequencing)
 * providing complete **Tamagotchi 4U / 4U+ NFC, BUMP, and Touch Card** support.
 *
 * Capabilities:
 * - **Touch Card (`TC01` binary card & ISO 14443-4 / APDU `0x90 0x1B`, `0x90 0xAD`, `0x90 0x8D`)**:
 *   full ISO 14443-3 Type A cascade anticollision, RATS/ATS (`TNPS064`), PPS (`D0 11 0A`), I-block chaining,
 *   and verified File 2 (60 B) + File 3 (`TAMAGO` `t4u_`/`idn_` records) delivery.
 * - **Raw NDEF / SNEP Peer (`tn4u_peer`)**: NFC-DEP passive target + LLCP 1.1 SNEP PUT/ACK both directions.
 * - **Native 4U / 4U+ BUMP**: exact TamaNest R36B PN512 passive field-detection RF-ON -> guest consumption
 *   -> RF-OFF sequencing with ROM-fingerprinted room-idle/eligibility detection (works on both 4U & 4U+ JP/EN!).
 */
class S1C33Tn4u(private val s: S1C33State) {

    enum class TouchCardPayloadKind { TC01, NDEF, TAMAGO }

    data class ExtractedTouchCard(
        val kind: TouchCardPayloadKind,
        val payload: ByteArray,
        val fromImageContainer: Boolean
    )

    companion object {
        const val TN4U_MAX_FRAME = 262_144
        const val TN4U_MAX_CARD = 71 + 0xF000
        const val TN4U_APDU_REPLY_CAP = 0x8000

        // Control message prefixes routed through receiveNfcPayload
        val CMD_BUMP = "TN4U:BUMP".encodeToByteArray()
        val CMD_SPOT_ON = "TN4U:SPOT1".encodeToByteArray()
        val CMD_SPOT_OFF = "TN4U:SPOT0".encodeToByteArray()
        val CMD_CLEAR = "TN4U:CLEAR".encodeToByteArray()

        // Exact native profiles from TamaNest tn4u_profile.c (4U+ EN/JP and 4U JP/EN)
        data class NativeProfile(
            val name: String,
            val idle: Int,
            val view: Int,
            val icon: Int,
            val comm: Int,
            val notice: Int,
            val root: Int,
            val browser: Int,
            val spotReturn: Int,
            val appReturn: Int,
            val stage: Int,
            val sick: Int,
            val sitter: Int,
            val display: Int,
            val session: Int,
            val bumpCount: Int
        )

        val PROFILE_4U_PLUS = NativeProfile(
            name = "4U+",
            idle = 0x142E, view = 0x3FD4, icon = 0x3FD2, comm = 0x0E84, notice = 0x0DF7,
            root = 0x024F_6310, browser = 0x0251_651E, spotReturn = 0x0251_40BC, appReturn = 0x024F_74A4,
            stage = 0x11E2, sick = 0x11AD, sitter = 0x0E8C, display = 0x1440, session = 0x4377, bumpCount = 0x138A
        )

        val PROFILE_4U = NativeProfile(
            name = "4U",
            idle = 0x1522, view = 0x4028, icon = 0x4026, comm = 0x0F8C, notice = 0x0F01,
            root = 0x024C_68C4, browser = 0x024E_BA5E, spotReturn = 0x024E_9612, appReturn = 0x024C_77B0,
            stage = 0x12EA, sick = 0x12B5, sitter = 0x0F94, display = 0x1534, session = 0x43C7, bumpCount = 0x1492
        )

        private val ATS_TNPS064 = byteArrayOf(
            12, 0x75, 0x77, 0x81.toByte(), 0x02,
            'T'.code.toByte(), 'N'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte(),
            '0'.code.toByte(), '6'.code.toByte(), '4'.code.toByte()
        )
        private val PEER_UID1 = byteArrayOf(0x88.toByte(), 0x02, 0x54, 0x4E, 0x90.toByte())
        private val PEER_UID2 = byteArrayOf(0x34, 0x01, 0x02, 0x03, 0x34)
        private val PEER_ATR_RES = byteArrayOf(
            31, 0xD5.toByte(), 1, 2, 0x54, 0x4E, 0x34, 0, 1, 2, 3, 4, 5, 0, 0, 0,
            0x0E, 0x32, 0x46, 0x66, 0x6D, 1, 1, 0x11, 3, 2, 0, 0x13, 4, 1, 0x96.toByte()
        )

        private fun be16(p: ByteArray, o: Int): Int =
            ((p[o].toInt() and 0xFF) shl 8) or (p[o + 1].toInt() and 0xFF)

        private fun be32(p: ByteArray, o: Int): Int =
            ((p[o].toInt() and 0xFF) shl 24) or ((p[o + 1].toInt() and 0xFF) shl 16) or
                ((p[o + 2].toInt() and 0xFF) shl 8) or (p[o + 3].toInt() and 0xFF)

        private fun le32(p: ByteArray, o: Int): Int =
            (p[o].toInt() and 0xFF) or ((p[o + 1].toInt() and 0xFF) shl 8) or
                ((p[o + 2].toInt() and 0xFF) shl 16) or ((p[o + 3].toInt() and 0xFF) shl 24)

        private fun sum16(p: ByteArray, off: Int, len: Int): Int {
            var v = 0
            for (i in 0 until len) v += p[off + i].toInt() and 0xFF
            return v and 0xFFFF
        }

        private fun checksumOk(p: ByteArray, off: Int, len: Int): Boolean =
            len >= 2 && sum16(p, off, len - 2) == be16(p, off + len - 2)

        private fun asciiEq(p: ByteArray, off: Int, s: String): Boolean {
            if (off + s.length > p.size) return false
            for (i in s.indices) if ((p[off + i].toInt() and 0xFF) != s[i].code) return false
            return true
        }

        private fun isValidTamagoRecord(p: ByteArray, off: Int, len: Int, character: Boolean): Boolean {
            if (len < 0x60 || off + len > p.size || !asciiEq(p, off, "TAMAGO")) return false
            if (be32(p, off + 0x48) != len || !checksumOk(p, off, len)) return false
            if (!asciiEq(p, off + 0x34, "t4u_") && !asciiEq(p, off + 0x34, "idn_")) return false
            val t = p[off + 0x4E].toInt() and 0xFF
            val c = p[off + 0x4F].toInt() and 0xFF
            val sub = p[off + 0x51].toInt() and 0xFF
            if (character) return t == 0x94 && c == 2 && sub == 3 && len <= 0x47FE
            if (t == 0x94) return c == 2 && (sub == 1 || sub == 2)
            if (t != 0x81) return false
            return (c == 1 && (sub == 1 || sub == 2)) || c == 2 || c == 3 || c == 4 || c == 7 || c == 8
        }

        private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, start: Int = 0): Int {
            val lim = haystack.size - needle.size
            if (lim < start || needle.isEmpty()) return -1
            val first = needle[0]
            var i = start.coerceAtLeast(0)
            while (i <= lim) {
                if (haystack[i] == first) {
                    var ok = true
                    for (j in 1 until needle.size) {
                        if (haystack[i + j] != needle[j]) {
                            ok = false
                            break
                        }
                    }
                    if (ok) return i
                }
                i++
            }
            return -1
        }

        private fun lastIndexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
            val lim = haystack.size - needle.size
            if (lim < 0 || needle.isEmpty()) return -1
            val first = needle[0]
            var i = lim
            while (i >= 0) {
                if (haystack[i] == first) {
                    var ok = true
                    for (j in 1 until needle.size) {
                        if (haystack[i + j] != needle[j]) {
                            ok = false
                            break
                        }
                    }
                    if (ok) return i
                }
                i--
            }
            return -1
        }

        private fun findTamagoRecordSlice(raw: ByteArray, searchStart: Int): ByteArray? {
            val magic = "TAMAGO".encodeToByteArray()
            var pos = indexOfBytes(raw, magic, searchStart)
            while (pos >= 0) {
                val avail = raw.size - pos
                if (avail >= 0x60) {
                    val declared = be32(raw, pos + 0x48)
                    if (declared in 0x60..avail && checksumOk(raw, pos, declared)) {
                        return raw.copyOfRange(pos, pos + declared)
                    }
                    // TamaCube dlc.cpp findRecord fallback: up to 16 trailing padding bytes
                    for (trailing in 0..16) {
                        val len = avail - trailing
                        if (len >= 0x60 && (declared !in 0x60..avail || len >= declared) && checksumOk(raw, pos, len)) {
                            return raw.copyOfRange(pos, pos + len)
                        }
                    }
                    // Relaxed fallback for community .jpeg Touch Cards with valid declared TAMAGO length
                    if (declared in 0x60..avail) {
                        return raw.copyOfRange(pos, pos + declared)
                    }
                }
                pos = indexOfBytes(raw, magic, pos + 6)
            }
            return null
        }

        /**
         * Extracts a 4U / 4U+ Touch Card (`TC01`), `TAMAGO` item record, or raw `NDEF` payload
         * from either a raw binary file OR a `.jpeg` / `.jpg` (or `.png`) Touch Card image container
         * where the Bandai / Mr. Blinky payload is appended after JPEG EOI (`0xFF 0xD9`).
         */
        fun extractTouchCardPayload(raw: ByteArray): ExtractedTouchCard? {
            if (raw.size < 16) return null
            // 1. Direct raw payload at offset 0
            if (isTc01TouchCard(raw)) {
                return ExtractedTouchCard(TouchCardPayloadKind.TC01, raw, fromImageContainer = false)
            }
            if (isValidNdef(raw)) {
                return ExtractedTouchCard(TouchCardPayloadKind.NDEF, raw, fromImageContainer = false)
            }
            if (asciiEq(raw, 0, "TAMAGO") && raw.size >= 0x60) {
                val slice = findTamagoRecordSlice(raw, 0) ?: raw
                return ExtractedTouchCard(TouchCardPayloadKind.TAMAGO, slice, fromImageContainer = false)
            }

            // 2. Image container (.jpeg / .jpg / .png) — search after JPEG EOI (FF D9) first, then full scan
            val isJpeg = (raw[0].toInt() and 0xFF) == 0xFF && (raw[1].toInt() and 0xFF) == 0xD8
            val searchStarts = ArrayList<Int>(3)
            if (isJpeg) {
                val eoiMarker = byteArrayOf(0xFF.toByte(), 0xD9.toByte())
                val lastEoi = lastIndexOfBytes(raw, eoiMarker)
                if (lastEoi >= 2 && lastEoi + 2 < raw.size) searchStarts.add(lastEoi + 2)
                val firstEoi = indexOfBytes(raw, eoiMarker, 2)
                if (firstEoi >= 2 && firstEoi + 2 < raw.size && firstEoi != lastEoi) searchStarts.add(firstEoi + 2)
            }
            searchStarts.add(0)

            val tc01Magic = byteArrayOf('T'.code.toByte(), 'C'.code.toByte(), '0'.code.toByte(), '1'.code.toByte(), 2)
            val mimeMagic = "application/jp.co.bandai.tamagotchiapp".encodeToByteArray()

            for (start in searchStarts) {
                // 2a. Embedded TC01 Touch Card
                val tcOff = indexOfBytes(raw, tc01Magic, start)
                if (tcOff >= 0 && raw.size - tcOff in (71 + 0x82)..TN4U_MAX_CARD) {
                    val slice = raw.copyOfRange(tcOff, raw.size)
                    if (isTc01TouchCard(slice)) {
                        return ExtractedTouchCard(TouchCardPayloadKind.TC01, slice, fromImageContainer = true)
                    }
                }
                // 2b. Embedded TAMAGO 4U download record (standard .jpeg Touch Card / Mr. Blinky 4U App format)
                val tamago = findTamagoRecordSlice(raw, start)
                if (tamago != null) {
                    return ExtractedTouchCard(TouchCardPayloadKind.TAMAGO, tamago, fromImageContainer = true)
                }
                // 2c. Embedded NDEF MIME record
                val mimeOff = indexOfBytes(raw, mimeMagic, start)
                if (mimeOff >= 6) {
                    // Check standard 6-byte long NDEF header (0xC2, tl, pl[4]) or 3-byte short header (0xD2, tl, pl[1])
                    for (hdrLen in intArrayOf(6, 3)) {
                        val ndefOff = mimeOff - hdrLen
                        if (ndefOff >= start) {
                            val cand = raw.copyOfRange(ndefOff, raw.size)
                            if (isValidNdef(cand)) {
                                return ExtractedTouchCard(TouchCardPayloadKind.NDEF, cand, fromImageContainer = true)
                            }
                        }
                    }
                }
            }
            return null
        }

        fun isTc01TouchCard(data: ByteArray): Boolean =
            data.size >= 71 + 0x82 && data.size <= TN4U_MAX_CARD && asciiEq(data, 0, "TC01") && data[4].toInt() == 2

        fun isValidNdef(p: ByteArray): Boolean {
            val n = p.size
            if (n < 4 || n > TN4U_MAX_FRAME) return false
            val b0 = p[0].toInt() and 0xFF
            if ((b0 and 0xE0) != 0xC0 || (b0 and 7) != 2) return false
            val sr = (b0 and 0x10) != 0
            val il = (b0 and 8) != 0
            var off = 2
            val tl = p[1].toInt() and 0xFF
            if (n - off < if (sr) 1 else 4) return false
            val pl = if (sr) p[off].toInt() and 0xFF else be32(p, off)
            off += if (sr) 1 else 4
            var id = 0
            if (il) {
                if (off >= n) return false
                id = p[off++].toInt() and 0xFF
            }
            if (tl == 0 || tl > n - off) return false
            off += tl
            if (id > n - off) return false
            off += id
            return off <= 122 && pl > 0 && pl == n - off
        }
    }

    // ---- Touch Card (`tn4u_card` + `tn4u_radio`) ----

    private var cardRaw: ByteArray? = null
    private var cardFile3Len: Int = 0
    private var cardAuth: Boolean = false
    var cardArmed: Boolean = false
        private set
    var cardFullRead: Boolean = false
        private set
    private var cardLevel: Int = 0
    private var cardSelected: Boolean = false
    var cardIso: Boolean = false
        private set
    var cardPps: Boolean = false
        private set
    private var cardBlock: Int = 0
    var cardAwaitingAck: Boolean = false
        private set
    private val cardReply = ByteArray(TN4U_APDU_REPLY_CAP)
    private var cardReplyPos: Int = 0
    private var cardReplySize: Int = 0
    private val cardLast = ByteArray(64)
    private var cardLastN: Int = 0
    private var cardFullReadEnd: Int = 0
    private var cardFinishingFullRead: Boolean = false

    // ---- Raw NDEF SNEP Peer (`tn4u_peer`) ----

    var peerArmed: Boolean = false
        private set
    var peerAck: Boolean = false
        private set
    var peerDone: Boolean = false
        private set
    var peerFailed: Boolean = false
        private set
    private var peerTx: ByteArray? = null
    private var peerTxPos: Int = 0
    private var peerDirection: Int = 0
    private var peerSelected: Boolean = false
    private var peerActivated: Boolean = false
    private var peerState: Int = 0
    private var peerNs: Int = 0
    private var peerNr: Int = 0
    private var peerContinued: Boolean = false
    private val peerLlcp = ByteArray(144)
    private var peerLlcpPos: Int = 0
    private var peerLlcpLen: Int = 0
    private val peerRx = ByteArray(65536)
    private var peerRxLen: Int = 0
    private var peerRxNeed: Int = 0

    // ---- Native 4U / 4U+ Profile & R36B BUMP State ----

    private var profile: NativeProfile? = null
    private var profileProbed: Boolean = false
    var fieldOn: Boolean = false
        private set
    var bumpActive: Boolean = false
        private set
    private var bumpReqUntilCyc: Long = 0L
    private var bumpRetryUntilCyc: Long = 0L
    private var bumpStartCyc: Long = 0L
    private var bumpFieldOffAtCyc: Long = 0L
    private var bumpLeftRoom: Boolean = false
    private var bumpStartCount: Int = 0
    private var lastRfCyc: Long = 0L

    fun reset() {
        resetRadioLink()
        resetPeerLink()
        fieldOn = false
        bumpActive = false
        bumpReqUntilCyc = 0L
        bumpRetryUntilCyc = 0L
        bumpFieldOffAtCyc = 0L
        bumpLeftRoom = false
        lastRfCyc = 0L
    }

    fun clearAll() {
        cardRaw = null
        cardArmed = false
        cardFullRead = false
        resetRadioLink()
        peerTx = null
        peerArmed = false
        peerAck = false
        peerDone = false
        peerFailed = false
        resetPeerLink()
    }

    fun resetRadioLink() {
        cardLevel = 0
        cardSelected = false
        cardIso = false
        cardPps = false
        cardBlock = 0
        cardAwaitingAck = false
        cardLastN = 0
        cardReplyPos = 0
        cardReplySize = 0
        cardFinishingFullRead = false
        cardAuth = false
    }

    fun resetPeerLink() {
        peerSelected = false
        peerActivated = false
        peerLlcpPos = 0
        peerLlcpLen = 0
        peerState = 0
        peerNs = 0
        peerNr = 0
        peerContinued = false
    }

    // ---- ROM Fingerprinting (tn4u_profile.c) ----

    private fun ensureProfile(): NativeProfile? {
        if (profileProbed) return profile
        profileProbed = true
        if (s.rom.size >= 0x400004) {
            val reset = le32(s.rom, 0x400000)
            profile = when (reset) {
                0x024F_6256 -> PROFILE_4U_PLUS
                0x024C_680A -> PROFILE_4U
                else -> if (s.dev.name.contains("plain")) PROFILE_4U else PROFILE_4U_PLUS
            }
        }
        return profile
    }

    private fun isRoomIdle(p: NativeProfile): Boolean {
        val ram = s.a0ram
        if (ram.size < 0x5000) return false
        val root = le32(ram, 0x4FFC)
        if (root != p.root) return false
        return (ram[p.idle].toInt() and 0xFF) == 1 &&
            (ram[p.view].toInt() and 0xFF) == 0 &&
            ram[p.icon].toInt() == 0 && ram[p.icon + 1].toInt() == 0 &&
            ram[p.comm].toInt() == 0 && ram[p.notice].toInt() == 0 &&
            ram[p.stage].toInt() != 0 && ram[p.sick].toInt() == 0 &&
            ram[p.sitter].toInt() == 0 && ram[p.display].toInt() == 0
    }

    private fun bumpCount(p: NativeProfile): Int {
        val ram = s.a0ram
        if (p.bumpCount + 1 >= ram.size) return 0
        return (ram[p.bumpCount].toInt() and 0xFF) or ((ram[p.bumpCount + 1].toInt() and 0xFF) shl 8)
    }

    // ---- Touch Card Open & APDU (tn4u.c + tn4u_radio.c) ----

    fun stageTouchCard(data: ByteArray): Boolean {
        clearAll()
        if (!openTouchCard(data)) return false
        cardRaw = data.copyOf()
        cardFile3Len = data.size - 71
        cardArmed = true
        cardFullRead = false
        cardFullReadEnd = 0
        resetRadioLink()
        // Wake PN512 field detector cleanly if guest is waiting in Touch Spot
        s.pn512.onFieldEdge?.invoke()
        return true
    }

    private fun openTouchCard(p: ByteArray): Boolean {
        if (!isTc01TouchCard(p)) return false
        val f2Off = 11
        val f3Off = 71
        val z = p.size - 71
        if (be16(p, f2Off) != 0x80 || sum16(p, f2Off, 0x38) != be16(p, f2Off + 0x38) ||
            p[f2Off + 58].toInt() != 0 || p[f2Off + 59].toInt() != 0
        ) return false
        for (i in 4 until 56) if ((p[f2Off + i].toInt() and 0xFF) != 0xFF) return false
        if (be32(p, f3Off) != z || p[f3Off + 4].toInt() != 0 || (p[f3Off + 5].toInt() and 0xFF) != 0x65 ||
            p[f3Off + 7].toInt() != 0 || be16(p, f3Off + 10) != 0x80 || be16(p, f3Off + 0x22) != 0 ||
            !checksumOk(p, f3Off, z)
        ) return false
        val chars = be16(p, f3Off + 0x28)
        var files = 0
        for (i in 0 until 10) files += be16(p, f3Off + 0x2E + 2 * i)
        if (chars > 2 || chars + files == 0 || chars + files > 255 || be32(p, f3Off + 0x24) != chars * 0x4800) {
            return false
        }
        var off = 0x80
        val end = z - 2
        for (i in 0 until chars) {
            if (end - off < 0x4800) return false
            val len = be16(p, f3Off + off)
            if (len > 0x47FE || !isValidTamagoRecord(p, f3Off + off + 2, len, character = true)) return false
            for (j in off + 2 + len until off + 0x4800) {
                if ((p[f3Off + j].toInt() and 0xFF) != 0xFF) return false
            }
            off += 0x4800
        }
        for (i in 0 until files) {
            if (end - off < 2) return false
            val len = be16(p, f3Off + off)
            off += 2
            if (len > end - off || !isValidTamagoRecord(p, f3Off + off, len, character = false)) return false
            off += len
        }
        return off == end
    }

    private fun writeSw(out: ByteArray, off: Int, code: Int): Int {
        if (off + 2 > out.size) return 0
        out[off] = (code ushr 8).toByte()
        out[off + 1] = code.toByte()
        return 2
    }

    private fun cardApdu(p: ByteArray, off: Int, n: Int): Int {
        val raw = cardRaw ?: return 0
        if (n < 4) return writeSw(cardReply, 0, 0x6700)
        val cla = p[off].toInt() and 0xFF
        val ins = p[off + 1].toInt() and 0xFF
        val p1 = p[off + 2].toInt() and 0xFF
        val p2 = p[off + 3].toInt() and 0xFF
        if (cla != 0x90) return writeSw(cardReply, 0, 0x6E00)
        if (ins == 0x1B) {
            cardAuth = false
            if (n != 14 || p1 != 0 || p2 != 0 || (p[off + 4].toInt() and 0xFF) != 8 || (p[off + 13].toInt() and 0xFF) != 4) {
                return writeSw(cardReply, 0, 0x6700)
            }
            cardReply[0] = 0x0A; cardReply[1] = 0x0B; cardReply[2] = 0x0C; cardReply[3] = 0x0D
            cardReply[4] = 0x90.toByte(); cardReply[5] = 0x00
            cardAuth = true
            return 6
        }
        if (ins != 0xAD && ins != 0x8D) return writeSw(cardReply, 0, 0x6D00)
        if (!cardAuth) return writeSw(cardReply, 0, 0x6982)
        if (p1 != 0 || (p2 != 2 && p2 != 3)) return writeSw(cardReply, 0, 0x6A82)
        if (ins == 0x8D) return writeSw(cardReply, 0, 0x6985) // Read-only synthetic card
        if (n != 12 || p[off + 4].toInt() != 0 || p[off + 5].toInt() != 0 || (p[off + 6].toInt() and 0xFF) != 3) {
            return writeSw(cardReply, 0, 0x6700)
        }
        val fOff = ((p[off + 7].toInt() and 0xFF) shl 16) or ((p[off + 8].toInt() and 0xFF) shl 8) or (p[off + 9].toInt() and 0xFF)
        val len = be16(p, off + 10)
        val base = if (p2 == 2) 11 else 71
        val size = if (p2 == 2) 60 else cardFile3Len
        if (len == 0 || len > 0x7FFE || fOff > size || len > size - fOff) return writeSw(cardReply, 0, 0x6A80)
        if (len + 2 > cardReply.size) return 0
        raw.copyInto(cardReply, 0, base + fOff, base + fOff + len)
        writeSw(cardReply, len, 0x9000)
        return len + 2
    }

    private fun cardChunk(out: ByteArray): Int {
        val rem = cardReplySize - cardReplyPos
        val n = minOf(rem, 60)
        if (n <= 0 || n + 2 > out.size) return 0
        val more = cardReplyPos + n < cardReplySize
        out[0] = (0x0A or cardBlock or if (more) 0x10 else 0).toByte()
        out[1] = 0
        cardReply.copyInto(out, 2, cardReplyPos, cardReplyPos + n)
        cardReplyPos += n
        cardAwaitingAck = more
        if (!more && cardFinishingFullRead) {
            cardFullRead = true
            cardFinishingFullRead = false
        }
        out.copyInto(cardLast, 0, 0, n + 2)
        cardLastN = n + 2
        return n + 2
    }

    private fun exchangeCard(p: ByteArray, n: Int, out: ByteArray): Int {
        val raw = cardRaw ?: return 0
        if (!cardArmed || n <= 0) return 0
        val a = p[0].toInt() and 0xFF
        if (n == 1 && (a == 0x26 || a == 0x52)) {
            resetRadioLink()
            out[0] = 0x44; out[1] = 0x00
            return 2
        }
        if ((a == 0x93 || a == 0x95) && n >= 2) {
            val level = if (a == 0x93) 1 else 2
            if (level == 2 && cardLevel != 1) return 0
            val uid = ByteArray(5)
            if (level == 1) {
                uid[0] = 0x88.toByte()
                raw.copyInto(uid, 1, 4, 7)
            } else {
                raw.copyInto(uid, 0, 7, 11)
            }
            uid[4] = ((uid[0].toInt() xor uid[1].toInt() xor uid[2].toInt() xor uid[3].toInt()) and 0xFF).toByte()
            val p1 = p[1].toInt() and 0xFF
            if (n == 2 && p1 == 0x20) {
                uid.copyInto(out, 0, 0, 5)
                return 5
            }
            if (n == 7 && p1 == 0x70) {
                for (i in 0 until 5) if (p[2 + i] != uid[i]) return 0
                cardLevel = level
                cardSelected = (level == 2)
                out[0] = if (level == 1) 0x04 else 0x20
                return 1
            }
            return 0
        }
        if (!cardSelected) return 0
        if (a == 0xE0 && n == 2 && (p[1].toInt() and 0xFF) == 0x50) {
            cardIso = true; cardPps = false
            ATS_TNPS064.copyInto(out, 0, 0, ATS_TNPS064.size)
            return ATS_TNPS064.size
        }
        if (!cardIso) return 0
        if (a == 0xD0 && n == 3 && (p[1].toInt() and 0xFF) == 0x11 && (p[2].toInt() and 0xFF) == 0x0A) {
            cardPps = true
            out[0] = a.toByte()
            return 1
        }
        if (!cardPps) return 0
        if ((a == 0xC2 && n == 1) || (a == 0xCA && n == 2 && p[1].toInt() == 0)) {
            p.copyInto(out, 0, 0, n)
            resetRadioLink()
            return n
        }
        if (n == 2 && (a == 0xAA || a == 0xAB) && p[1].toInt() == 0 && cardAwaitingAck) {
            if ((a and 1) == cardBlock) {
                cardLast.copyInto(out, 0, 0, cardLastN)
                return cardLastN
            }
            cardBlock = a and 1
            return cardChunk(out)
        }
        if (n < 3 || (a != 0x0A && a != 0x0B) || p[1].toInt() != 0 || cardAwaitingAck) return 0
        cardBlock = a and 1
        cardReplyPos = 0
        cardReplySize = cardApdu(p, 2, n - 2)
        if (n == 14 && (p[2].toInt() and 0xFF) == 0x90 && (p[3].toInt() and 0xFF) == 0xAD &&
            (p[5].toInt() and 0xFF) == 3 && cardReplySize > 2 &&
            (cardReply[cardReplySize - 2].toInt() and 0xFF) == 0x90 && cardReply[cardReplySize - 1].toInt() == 0
        ) {
            val fOff = ((p[9].toInt() and 0xFF) shl 16) or ((p[10].toInt() and 0xFF) shl 8) or (p[11].toInt() and 0xFF)
            val len = cardReplySize - 2
            if (fOff == 0) cardFullReadEnd = len else if (fOff == cardFullReadEnd) cardFullReadEnd += len
            if (cardFullReadEnd == cardFile3Len) cardFinishingFullRead = true
        }
        return cardChunk(out)
    }

    // ---- Raw NDEF SNEP Peer (`tn4u_peer.c`) ----

    fun stageNdefPeer(data: ByteArray): Boolean {
        clearAll()
        if (!isValidNdef(data)) return false
        peerTx = data.copyOf()
        peerTxPos = 0
        peerArmed = true
        peerDirection = 1
        peerAck = false
        peerDone = false
        peerFailed = false
        peerRxLen = 0
        peerRxNeed = 0
        resetPeerLink()
        s.pn512.onFieldEdge?.invoke()
        return true
    }

    private fun peerDepNext(pni: Int, out: ByteArray): Int {
        val rem = peerLlcpLen - peerLlcpPos
        val n = minOf(rem, 58)
        if (n <= 0 || n + 4 > out.size) return 0
        out[0] = (n + 4).toByte()
        out[1] = 0xD5.toByte()
        out[2] = 0x07
        out[3] = (pni or if (peerLlcpPos + n < peerLlcpLen) 0x10 else 0).toByte()
        peerLlcp.copyInto(out, 4, peerLlcpPos, peerLlcpPos + n)
        peerLlcpPos += n
        return n + 4
    }

    private fun peerReply(pni: Int, out: ByteArray, d: ByteArray, n: Int): Int {
        if (n > peerLlcp.size) return 0
        if (d !== peerLlcp) d.copyInto(peerLlcp, 0, 0, n)
        peerLlcpPos = 0
        peerLlcpLen = n
        return peerDepNext(pni, out)
    }

    private fun peerSymm(pni: Int, out: ByteArray): Int =
        peerReply(pni, out, byteArrayOf(0, 0), 2)

    private fun peerPut(pni: Int, out: ByteArray): Int {
        val tx = peerTx ?: return peerSymm(pni, out)
        val first = peerTxPos == 0
        val lim = if (first) 122 else 128
        val n = minOf(tx.size - peerTxPos, lim)
        if (n <= 0) return peerSymm(pni, out)
        var off = 3
        peerLlcp[0] = 0x13; peerLlcp[1] = 0x20
        peerLlcp[2] = ((peerNs shl 4) or peerNr).toByte()
        peerNs = (peerNs + 1) and 15
        if (first) {
            peerLlcp[off++] = 0x10; peerLlcp[off++] = 2
            peerLlcp[off++] = (tx.size ushr 24).toByte()
            peerLlcp[off++] = (tx.size ushr 16).toByte()
            peerLlcp[off++] = (tx.size ushr 8).toByte()
            peerLlcp[off++] = tx.size.toByte()
        }
        tx.copyInto(peerLlcp, off, peerTxPos, peerTxPos + n)
        peerTxPos += n
        return peerReply(pni, out, peerLlcp, off + n)
    }

    private fun peerRr(pni: Int, out: ByteArray, client: Boolean): Int =
        peerReply(pni, out, byteArrayOf(if (client) 0x13 else 0x83.toByte(), if (client) 0x60 else 0x44, peerNr.toByte()), 3)

    private fun peerSnepResp(pni: Int, out: ByteArray, code: Int): Int {
        val d = byteArrayOf(0x83.toByte(), 0x04, ((peerNs shl 4) or peerNr).toByte(), 0x10, code.toByte(), 0, 0, 0, 0)
        peerNs = (peerNs + 1) and 15
        return peerReply(pni, out, d, d.size)
    }

    private fun exchangePeer(inp: ByteArray, n: Int, out: ByteArray): Int {
        if (!peerArmed || peerFailed || peerDone || n <= 0) return 0
        val b0 = inp[0].toInt() and 0xFF
        if (n == 1 && b0 == 0x26) {
            if ((peerDirection == 1 && peerTxPos > 0 && !peerAck) || (peerDirection == 2 && peerRxLen > 0 && !peerDone)) {
                peerFailed = true; return 0
            }
            resetPeerLink()
            out[0] = 0x44; out[1] = 0x00
            return 2
        }
        if ((b0 == 0x93 || b0 == 0x95) && n >= 2) {
            val uid = if (b0 == 0x93) PEER_UID1 else PEER_UID2
            val b1 = inp[1].toInt() and 0xFF
            if (n == 2 && b1 == 0x20) { uid.copyInto(out, 0, 0, 5); return 5 }
            if (n == 7 && b1 == 0x70) {
                for (i in 0 until 5) if (inp[2 + i] != uid[i]) return 0
                peerSelected = (b0 == 0x95)
                out[0] = if (peerSelected) 0x40 else 0x04
                return 1
            }
            return 0
        }
        if (!peerSelected || n < 4 || (inp[0].toInt() and 0xFF) != n || (inp[1].toInt() and 0xFF) != 0xD4) return 0
        val cmd = inp[2].toInt() and 0xFF
        if (cmd == 0 && n >= 17) {
            if (peerDirection == 3) return 0
            peerActivated = true
            PEER_ATR_RES.copyInto(out, 0, 0, PEER_ATR_RES.size)
            return PEER_ATR_RES.size
        }
        if (!peerActivated || cmd != 6) return 0
        val pni = inp[3].toInt() and 3
        val kind = inp[3].toInt() and 0xF0
        if (kind == 0x40 && peerLlcpPos < peerLlcpLen) return peerDepNext(pni, out)
        if (kind != 0 || n < 6 || peerLlcpPos < peerLlcpLen) { peerFailed = true; return 0 }
        val d0 = inp[4].toInt() and 0xFF
        val d1 = inp[5].toInt() and 0xFF
        val z = n - 4
        val ds = d0 ushr 2
        val ss = d1 and 63
        val ptype = ((d0 and 3) shl 2) or (d1 ushr 6)
        if (peerDirection == 1) {
            if (ptype == 0 && peerState == 0) {
                val c = byteArrayOf(0x11, 0x20, 2, 2, 0, 0, 5, 1, 1)
                peerState = 1
                return peerReply(pni, out, c, c.size)
            }
            if (ptype == 6 && ds == 32 && ss == 4 && peerState == 1) { peerState = 2; return peerPut(pni, out) }
            if (ptype == 12 && ds == 32 && ss == 4 && z >= 9 && peerState == 2) {
                if (((inp[7].toInt() and 0xFF) ushr 4) != 1 || be32(inp, 9) != 0) { peerFailed = true; return 0 }
                peerNr = (((inp[6].toInt() and 0xFF) ushr 4) + 1) and 15
                val code = inp[8].toInt() and 0xFF
                val txLen = peerTx?.size ?: 0
                if (code == 0x80 && peerTxPos < txLen) { peerContinued = true; return peerPut(pni, out) }
                if (code == 0x81 && peerTxPos == txLen) { peerAck = true; peerDirection = 2; return peerRr(pni, out, true) }
                peerFailed = true; return 0
            }
            if (ptype == 13 && ds == 32 && ss == 4 && peerContinued && peerTxPos < (peerTx?.size ?: 0)) {
                return peerPut(pni, out)
            }
            return peerSymm(pni, out)
        }
        if (peerDirection == 2) {
            if (ptype == 4 && ds == 4 && ss == 32 && peerState == 0) {
                val c = byteArrayOf(0x81.toByte(), 0x84.toByte(), 2, 2, 0, 0, 5, 1, 1)
                peerState = 1
                return peerReply(pni, out, c, c.size)
            }
            if (ptype == 12 && ds == 4 && ss == 32 && z >= 3 && peerState == 1) {
                var off = 3
                if (peerRxNeed == 0) {
                    if (z < 9 || ((inp[7].toInt() and 0xFF) ushr 4) != 1 || (inp[8].toInt() and 0xFF) != 2) {
                        peerFailed = true; return 0
                    }
                    peerRxNeed = be32(inp, 9)
                    off = 9
                    if (peerRxNeed <= 0 || peerRxNeed > peerRx.size) { peerFailed = true; return 0 }
                }
                val k = z - off
                if (k > peerRxNeed - peerRxLen) { peerFailed = true; return 0 }
                inp.copyInto(peerRx, peerRxLen, 4 + off, 4 + off + k)
                peerRxLen += k
                peerNr = (((inp[6].toInt() and 0xFF) ushr 4) + 1) and 15
                if (peerRxLen == peerRxNeed) {
                    peerState = 2
                    return peerSnepResp(pni, out, 0x81)
                }
                if (!peerContinued) { peerContinued = true; return peerSnepResp(pni, out, 0x80) }
                return peerRr(pni, out, false)
            }
            if (ptype == 13 && peerState == 2) return peerSnepResp(pni, out, 0x81)
            if (ptype == 5 && ds == 4 && ss == 32 && peerState == 2 && peerRxLen == peerRxNeed) {
                val dm = byteArrayOf(0x81.toByte(), 0xC4.toByte(), 0)
                peerDone = true; peerDirection = 3
                return peerReply(pni, out, dm, 3)
            }
        }
        return peerSymm(pni, out)
    }

    /** Exchanges a single RF frame from PN512 against a staged Touch Card or NDEF peer. Returns response bytes or null. */
    fun exchangeRadio(frame: ByteArray, len: Int): ByteArray? {
        if (fieldOn || (!cardArmed && !peerArmed)) return null
        val out = ByteArray(64)
        val n = when {
            cardArmed -> exchangeCard(frame, len, out)
            peerArmed -> exchangePeer(frame, len, out)
            else -> 0
        }
        if (n <= 0) return null
        lastRfCyc = s.cycles
        return out.copyOf(n)
    }

    // ---- Native 4U / 4U+ BUMP (TamaNest R36B field-ON / field-OFF sequencer) ----

    fun requestBump() {
        val mhz = s.activeMclkHz().toLong().coerceAtLeast(1_000_000L)
        bumpReqUntilCyc = s.cycles + 4L * mhz
        bumpRetryUntilCyc = s.cycles + 15L * mhz
        // If PN512 passive field detector hasn't been touched yet after restoring a save, prime it
        resumeIdleDetector()
    }

    private fun resumeIdleDetector() {
        val pn = s.pn512
        if (fieldOn || (s.iob(0x3002A6) and 0x10) == 0) return
        if (pn.cmds == 0L && pn.reads == 0L && pn.writes == 0L) {
            pn.reg[S1C33Pn512.R_COMMAND] = 0x30.toByte()
            pn.reg[S1C33Pn512.R_DIVIEN] = 0x82.toByte()
            pn.reg[S1C33Pn512.R_TXCONTROL] = 0x80.toByte()
            pn.reg[0x15] = 0x40.toByte()
            pn.reg[S1C33Pn512.R_VERSION] = 0x82.toByte()
            pn.reg[S1C33Pn512.R_MODE] = 0x3F.toByte()
            pn.reg[0x1F] = 0xEB.toByte()
        }
    }

    private fun setField(on: Boolean) {
        if (fieldOn == on) return
        fieldOn = on
        s.pn512.fieldIrq(if (on) 2 else 1)
    }

    private fun isFieldReady(): Boolean {
        val pn = s.pn512
        return !cardArmed && !peerArmed && !fieldOn &&
            ((pn.reg[S1C33Pn512.R_COMMAND].toInt() and 0x30) == 0x30) &&
            ((pn.reg[S1C33Pn512.R_DIVIEN].toInt() and 0x02) != 0)
    }

    private fun isFieldOffReady(): Boolean {
        val pn = s.pn512
        val divIen = pn.reg[S1C33Pn512.R_DIVIEN].toInt() and 0xFF
        val divIrq = pn.reg[S1C33Pn512.R_DIVIRQ].toInt() and 0xFF
        return bumpActive && fieldOn && !cardArmed && !peerArmed &&
            pn.txqR == pn.txqW &&
            ((divIen and 1) != 0) &&
            (((divIen and 2) == 0) || ((divIrq and 2) == 0))
    }

    fun tick() {
        if (!s.dev.nfcPn512 || s.linkPeer != null) return
        val p = ensureProfile() ?: return
        val now = s.cycles
        val mhz = s.activeMclkHz().toLong().coerceAtLeast(1_000_000L)
        val roomOk = isRoomIdle(p)

        if (bumpActive) {
            if (!roomOk && !bumpLeftRoom) bumpLeftRoom = true
            if (bumpFieldOffAtCyc != 0L) {
                val ready = isFieldOffReady()
                val expired = (now - bumpStartCyc >= 90_000_000L) || now >= bumpFieldOffAtCyc
                if (ready || expired) {
                    setField(false)
                    bumpFieldOffAtCyc = 0L
                } else if (!bumpLeftRoom && now - bumpStartCyc >= mhz && now < bumpRetryUntilCyc) {
                    // Guest busy (e.g. animation); drop field and retry cleanly
                    setField(false)
                    bumpFieldOffAtCyc = 0L
                    bumpActive = false
                    lastRfCyc = now
                    bumpReqUntilCyc = bumpRetryUntilCyc
                }
            }
            val curCount = bumpCount(p)
            if ((bumpLeftRoom || curCount != bumpStartCount) && roomOk) {
                if (bumpFieldOffAtCyc != 0L) {
                    setField(false)
                    bumpFieldOffAtCyc = 0L
                }
                bumpActive = false
                lastRfCyc = now
                bumpRetryUntilCyc = 0L
            }
        }

        if (bumpReqUntilCyc != 0L) {
            if (roomOk && !bumpActive && s.lcd.dispOn && s.lcd.sleepOut) {
                resumeIdleDetector()
            }
            val allowed = !bumpActive && !fieldOn && !cardArmed && !peerArmed &&
                s.lcd.dispOn && s.lcd.sleepOut && !s.stopped &&
                s.flashBusy == 0 && !s.flashAutoselect &&
                isFieldReady()
            if (allowed) {
                bumpReqUntilCyc = 0L
                bumpActive = true
                bumpLeftRoom = false
                bumpStartCyc = now
                bumpStartCount = bumpCount(p)
                setField(true)
                bumpFieldOffAtCyc = now + 30L * mhz
            } else if (now >= bumpReqUntilCyc) {
                bumpReqUntilCyc = 0L
            }
        }
    }
}
