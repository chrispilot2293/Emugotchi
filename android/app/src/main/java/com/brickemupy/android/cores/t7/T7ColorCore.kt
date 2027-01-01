package com.brickemupy.android.cores.t7

import com.brickemupy.android.cores.KotlinColorCore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.abs

/**
 * Pure Kotlin (ART) port of `maragotchi/tamacube` (`firmware/tama/src/tamago/tamago_core.c`
 * and `firmware/tama/src/app/tamago.cpp`) for **TamaTown Tama-Go** (640 KiB, 20 banks) and
 * **Tamagotchi Friends** (768 KiB, 24 banks) on the GeneralPlus GPLB52320A 6502 SoC.
 *
 * Key TamaCube architecture features:
 * - Accurate 8 MHz 6502 core with local-register batch execution and lazy timer synchronization
 * - Exact idle-loop fast-forward (`$CE11` Friends / `$CE66` Tama-Go) preserving RAM, stack, flags & cycle count
 * - Accurate 512 Hz TBH (music sequencer), 2 Hz TBL (RTC/sleep animations), 32768 Hz Timer 1 (32 Hz frame tick + NMI),
 *   Timer 0 (CPU-cycle sound pitch), and 2048/8192-cycle dividers
 * - Key-edge wake on BOTH press and release (prevents swallowed quick taps on Friends) plus 120 ms tap hold
 * - 4 KiB bit-banged I2C EEPROM (`24C32`, compatible with existing `.sav` files) and SPI Tama-Go figure reader
 * - TamaCube `onSound` + `endToneIfQuiet` + 60 ms lookahead pitch-glitch filter synthesized to clean 44.1 kHz PCM
 * - Native Tama-Go packet-level IR link (`JSR $72D0` + Port B bit 3 LED) and Friends byte-level BUMP link
 *   (`JSR $A548` / `JSR $A606`) via [setLinkPeer]
 */
class T7ColorCore private constructor(
    internal val rom: ByteArray,
    val isFriends: Boolean,
    private val defaultSavPath: String?
) : KotlinColorCore {

    companion object {
        const val TG_CLOCK_HZ: Long = 8_000_000L
        private const val TG_TBH_HZ: Long = 512L
        private const val TBL_PERIOD: Long = TG_CLOCK_HZ / 2L          // 2 Hz
        private const val TBH_PERIOD: Long = TG_CLOCK_HZ / TG_TBH_HZ   // 512 Hz
        private const val FP_PERIOD: Long = TG_CLOCK_HZ / 64L          // 64 Hz frame pulse
        private const val T2K_PERIOD: Long = 2048L
        private const val T8K_PERIOD: Long = 8192L
        private const val IDLE_LOOP_CYCLES: Int = 116
        private const val IDLE_LOOP_INSTR: Int = 32
        private const val KEY_HOLD_FRAMES: Int = 7                     // ~117 ms (TamaCube KEY_HOLD_MS = 120)
        private const val OUT_AUDIO_RATE: Int = 44_100
        private const val SOUND_LOOKAHEAD_SEC: Double = 0.060

        private val STATE_MAGIC_V2 = "T7TC0002".encodeToByteArray()
        private val STATE_MAGIC_V1 = "T7KT0001".encodeToByteArray()

        // I/O register offsets inside $3000..$30FF
        private const val R_BANK = 0x00
        private const val R_CLKCTL = 0x01
        private const val R_WAKE_EN = 0x07
        private const val R_WAKE_FL = 0x08
        private const val R_PA_DIR = 0x11
        private const val R_PA_DATA = 0x12
        private const val R_PB_DIR = 0x15
        private const val R_PB_DATA = 0x16
        private const val R_INT_EN0 = 0x70
        private const val R_INT_EN1 = 0x71
        private const val R_INT_PEND0 = 0x73
        private const val R_INT_PEND1 = 0x74
        private const val R_NMI_EN = 0x76

        // EEPROM I2C state machine
        private const val EE_OFF = 0
        private const val EE_CMD = 1
        private const val EE_ADDR = 2
        private const val EE_READ = 3
        private const val EE_WRITE = 4

        // Link packet tags for receiveNfcPayload
        private const val LINK_TAG_TAMAGO_PKT: Byte = 0x54 // 'T' + 32-byte Tama-Go IR packet
        private const val LINK_TAG_FRIENDS_BYTE: Byte = 0x46 // 'F' + raw Friends byte(s)

        private val CYC = intArrayOf(
            7,6,0,0,0,3,5,0, 3,2,2,0,0,4,6,0,  2,5,0,0,0,4,6,0, 2,4,0,0,0,4,7,0,
            6,6,0,0,3,3,5,0, 4,2,2,0,4,4,6,0,  2,5,0,0,0,4,6,0, 2,4,0,0,0,4,7,0,
            6,6,0,0,0,3,5,0, 3,2,2,0,3,4,6,0,  2,5,0,0,0,4,6,0, 2,4,0,0,0,4,7,0,
            6,6,0,0,0,3,5,0, 4,2,2,0,5,4,6,0,  2,5,0,0,0,4,6,0, 2,4,0,0,0,4,7,0,
            0,6,0,0,3,3,3,0, 2,0,2,0,4,4,4,0,  2,6,0,0,4,4,4,0, 2,5,2,0,0,5,0,0,
            2,6,2,0,3,3,3,0, 2,2,2,0,4,4,4,0,  2,5,0,0,4,4,4,0, 2,4,2,0,4,4,4,0,
            2,6,0,0,3,3,5,0, 2,2,2,0,4,4,6,0,  2,5,0,0,0,4,6,0, 2,4,0,0,0,4,7,0,
            2,6,0,0,3,3,5,0, 2,2,2,0,4,4,6,0,  2,5,0,0,0,4,6,0, 2,4,0,0,0,4,7,0
        )

        private val LCD_ROW = intArrayOf(
            0x0C0, 0x0CC, 0x0D8, 0x0E4, 0x0F0, 0x0FC, 0x108, 0x114,
            0x120, 0x12C, 0x138, 0x144, 0x150, 0x15C, 0x168, 0x174,
            0x0B4, 0x0A8, 0x09C, 0x090, 0x084, 0x078, 0x06C, 0x060,
            0x054, 0x048, 0x03C, 0x030, 0x024, 0x018, 0x00C
        )

        /** Crisp 12x12 pictograms for the 10 Tama-Go / Friends status icons (top 5 + bottom 5). */
        private val ICON_GLYPHS: Array<Array<String>> = arrayOf(
            // 0: Stats / Meter
            arrayOf(
                "............",
                ".##########.",
                ".#........#.",
                ".#.##..##.#.",
                ".#.##..##.#.",
                ".#.##..##.#.",
                ".#....###.#.",
                ".#.##.###.#.",
                ".#.##.###.#.",
                ".#........#.",
                ".##########.",
                "............"
            ),
            // 1: Food (Fork & Spoon)
            arrayOf(
                "............",
                "..#.#.#..##.",
                "..#.#.#.###.",
                "..#.#.#.###.",
                "..#####.###.",
                "...###...##.",
                "....#....#..",
                "....#....#..",
                "....#....#..",
                "....#....#..",
                "...###..###.",
                "............"
            ),
            // 2: Toilet (Duck)
            arrayOf(
                "............",
                "......###...",
                ".....#...#..",
                ".....#.#.##.",
                "......###...",
                "..#..#...#..",
                "..####....#.",
                "..#.......#.",
                "...#.....#..",
                "....#####...",
                "............",
                "............"
            ),
            // 3: Door / Games / Shop
            arrayOf(
                "............",
                "...######...",
                "..#......#..",
                "..#......#..",
                "..#.....##..",
                "..#.....##..",
                "..#......#..",
                "..#......#..",
                "..#......#..",
                "..########..",
                "............",
                "............"
            ),
            // 4: Connect / Heart-BUMP
            arrayOf(
                "............",
                "..###..###..",
                ".#####.####.",
                ".##########.",
                ".##########.",
                "..########..",
                "...######...",
                "....####....",
                ".....##.....",
                "............",
                "............",
                "............"
            ),
            // 5: Chest / Items
            arrayOf(
                "............",
                ".##########.",
                ".#........#.",
                ".####..####.",
                ".###.##.###.",
                ".##########.",
                ".#........#.",
                ".#........#.",
                ".#........#.",
                ".##########.",
                "............",
                "............"
            ),
            // 6: Medicine / First Aid
            arrayOf(
                "............",
                "....####....",
                "....#..#....",
                ".####..####.",
                ".#........#.",
                ".#........#.",
                ".####..####.",
                "....#..#....",
                "....####....",
                "............",
                "............",
                "............"
            ),
            // 7: Light / Mail
            arrayOf(
                "............",
                "....####....",
                "..##....##..",
                ".#........#.",
                ".#........#.",
                "..#......#..",
                "...#....#...",
                "....####....",
                "....####....",
                ".....##.....",
                "............",
                "............"
            ),
            // 8: Notebook / Friends List
            arrayOf(
                "............",
                "..########..",
                ".##......#..",
                "..#..###.#..",
                ".##......#..",
                "..#..###.#..",
                ".##......#..",
                "..#..###.#..",
                ".##......#..",
                "..########..",
                "............",
                "............"
            ),
            // 9: Attention Call (!)
            arrayOf(
                "............",
                ".....##.....",
                "....####....",
                "....####....",
                "....####....",
                ".....##.....",
                ".....##.....",
                "............",
                ".....##.....",
                "....####....",
                ".....##.....",
                "............"
            )
        )

        fun friendsPayloadLen(op: Int): Int = when (op and 0xFF) {
            0x00, 0x01 -> 15
            0x02 -> 6
            0x03, 0x06, 0x11, 0x20, 0x31, 0xF0, 0xF1 -> 4
            0x04, 0x07, 0x21, 0x30 -> 5
            0x05 -> 7
            0x10 -> 28
            else -> 0
        }

        fun create(
            modelId: String,
            romPath: String,
            savPath: String
        ): T7ColorCore? {
            val f = File(romPath)
            if (!f.isFile || f.length() < 0x4000L) return null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
            return createFromBytes(modelId, bytes, savPath)
        }

        fun createFromBytes(
            modelId: String,
            romBytes: ByteArray,
            savPath: String? = null
        ): T7ColorCore? {
            if (romBytes.size < 0x4000) return null
            val friendsVecAtF = romBytes.size >= 0x10000 &&
                (romBytes[0xFFFC].toInt() and 0xFF) == 0x00 &&
                (romBytes[0xFFFD].toInt() and 0xFF) == 0xCC
            val v0 = (romBytes[0x3FFC].toInt() and 0xFF) or (romBytes[0x3FFD].toInt() and 0xFF)
            val v1 = if (romBytes.size >= 0x8000) {
                (romBytes[0x7FFC].toInt() and 0xFF) or (romBytes[0x7FFD].toInt() and 0xFF)
            } else 0
            val detectedFriends = friendsVecAtF ||
                (v0 == 0 && v1 != 0) ||
                romBytes.size >= 700_000 ||
                modelId.equals("friends", ignoreCase = true)
            val core = T7ColorCore(romBytes, detectedFriends, savPath?.takeIf { it.isNotBlank() })
            if (!savPath.isNullOrBlank()) {
                val sf = File(savPath)
                if (sf.isFile && sf.length() > 0L) {
                    runCatching {
                        val saved = sf.readBytes()
                        saved.copyInto(core.eeprom, 0, 0, minOf(saved.size, core.eeprom.size))
                    }
                }
            }
            core.reset()
            return core
        }
    }

    override val panelWidth: Int = T7SvgOverlay.CANVAS_W
    override val panelHeight: Int = T7SvgOverlay.CANVAS_H
    override val coreTag: String = if (isFriends) "tamacube-friends" else "tamacube-tamago"

    // Deferred post-boot RTC sync (so cold-boot RAM clear never wipes Android date & time)
    private var pendingClockSync: Boolean = false
    private var pendClockMonth: Int = 1
    private var pendClockDay: Int = 1
    private var pendClockHour: Int = 0
    private var pendClockMinute: Int = 0
    private var pendClockSecond: Int = 0
    private var pendClockSetMs: Long = 0L

    // ROM layout (exact TamaCube tg_set_model, with fallback for alt Friends dumps with fixed bank at 0x4000)
    private val fixedBase: Int
    private val bankBase: Int
    private val bank0Base: Int
    private val bankCount: Int

    // Memory & I/O
    val ram = ByteArray(0x600)
    val dram = ByteArray(0x200)
    val reg = ByteArray(0x100)
    val eeprom = ByteArray(0x1000) { 0xFF.toByte() }
    private var eepromDirty: Boolean = false

    // 6502 CPU registers
    var a: Int = 0
    var x: Int = 0
    var y: Int = 0
    var s: Int = 0xFD
    var pc: Int = 0
    private var fc: Int = 0
    private var fz: Int = 0
    private var fi: Int = 1
    private var fd: Int = 0
    private var fv: Int = 0
    private var fn: Int = 0

    var bank: Int = 0
    private var keys: Int = 0
    private var prevRawBtnMask: Int = 0
    private val btnHoldFrames = IntArray(3)
    private var keyActCycles: Long = 0L

    // Timers & cycle counters
    var cycles: Long = 0L
    private var t0: Int = 0
    private var t0pre: Int = 0
    private var t1: Int = 0
    private var t1pre: Int = 0
    private var t1Acc: Long = 0L
    private var tsync: Long = 0L
    private var tbhNext: Long = TBH_PERIOD
    private var tblNext: Long = TBL_PERIOD
    private var fpNext: Long = FP_PERIOD
    private var t2kNext: Long = T2K_PERIOD
    private var t8kNext: Long = T8K_PERIOD
    private var nmiPending: Boolean = false
    private var sleeping: Boolean = false
    private var wakeReq: Int = 0
    private var batchEnd: Boolean = false
    private var crashed: Boolean = false

    // Idle loop fast-forward (parsed from fixed bank at $CE11 or $CE66)
    private var idlePc: Int = 0
    private var idleZp: Int = 0
    private val idleAdd = IntArray(5)
    private var idleRet: Int = 0

    // I2C 24C32 EEPROM state
    private var eeState: Int = EE_OFF
    private var eeLastClk: Int = 0
    private var eeLastData: Int = 0
    private var eeBits: Int = 0
    private var eeRd: Int = 0
    private var eeAddr: Int = 0
    private var eeAddrBytes: Int = 0
    private var eeOutput: Int = 1

    // SPI figure reader (Port B 4..7, Port A 4)
    private var spiCs: Boolean = false
    private var spiPhase: Int = 0
    private var spiAddr: Int = 0
    private val spiRx = ByteArray(256)
    private var spiRxHead: Int = 0
    private var spiRxTail: Int = 0
    private var figureBytes: ByteArray? = null
    private var figureCd: Int = 1

    // Link state (Tama-Go packet-level IR & Friends byte-level BUMP)
    @Volatile
    private var linkPeer: KotlinColorCore? = null
    private var linkOn: Boolean = false
    private var linkTxSeen: Boolean = false
    private val linkRxLock = Any()
    private val linkRxPkts = ArrayDeque<ByteArray>()
    private val linkRxBytes = ArrayDeque<Int>()
    private var linkRxPendingPkt: ByteArray? = null

    // TamaCube tone-based audio synthesizer (onSound + endToneIfQuiet + lookahead filter -> 44.1 kHz PCM)
    private data class ToneEvent(val tSec: Double, val hz: Float, val on: Boolean)
    private val pendingTones = ArrayList<ToneEvent>(48)
    private val readyTones = ArrayDeque<ToneEvent>()
    private var toneOn: Boolean = false
    private var toneHz: Float = 0f
    private var lastSoundWrite: Long = 0L
    private var lastSoundPeriod: Long = 0L
    private var synthActive: Boolean = false
    private var synthHz: Double = 0.0
    private var synthPhase: Double = 0.0
    private var synthEnv: Double = 0.0
    private var synthTimeSec: Double = 0.0
    private var pendingPcm: ShortArray? = null

    // 4-shade LCD palette (respects user-selected pixel color)
    @Volatile
    private var paletteShades = buildPalette(0xFF1A201C.toInt(), 0xFFCEDAB0.toInt())

    init {
        if (isFriends) {
            val vecF = rom.size >= 0x10000 &&
                ((rom[0xFFFC].toInt() and 0xFF) or ((rom[0xFFFD].toInt() and 0xFF) shl 8)) in 0xC000..0xFFF0
            fixedBase = if (vecF) 0xC000 else 0x4000
            bankBase = 0x8000
            bank0Base = 0x4000
            bankCount = (((rom.size - 0x8000) / 0x8000).coerceAtLeast(1) + 1).coerceIn(1, 24)
        } else {
            fixedBase = 0
            bankBase = 0
            bank0Base = 0
            bankCount = (rom.size / 0x8000).coerceIn(1, 20)
        }
        parseIdleLoop()
    }

    private fun buildPalette(activeArgb: Int, bgArgb: Int): IntArray {
        val r0 = (bgArgb ushr 16) and 0xFF
        val g0 = (bgArgb ushr 8) and 0xFF
        val b0 = bgArgb and 0xFF
        val r3 = (activeArgb ushr 16) and 0xFF
        val g3 = (activeArgb ushr 8) and 0xFF
        val b3 = activeArgb and 0xFF
        fun lerp(t: Float): Int {
            val r = (r0 + (r3 - r0) * t).toInt().coerceIn(0, 255)
            val g = (g0 + (g3 - g0) * t).toInt().coerceIn(0, 255)
            val b = (b0 + (b3 - b0) * t).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return intArrayOf(lerp(0.0f), lerp(0.35f), lerp(0.68f), lerp(1.0f))
    }

    override fun setLcdPalette(activeArgb: Int, bgArgb: Int) {
        paletteShades = buildPalette(activeArgb, bgArgb)
    }

    private fun romAt(i: Int): Int = if (i >= 0 && i < rom.size) rom[i].toInt() and 0xFF else 0xFF

    private fun winBase(): Int = if (bank != 0) bankBase + bank * 0x8000 else bank0Base

    private fun parseIdleLoop() {
        idlePc = 0
        if (fixedBase + 0x4000 > rom.size) return
        val candidates = intArrayOf(0xCE11, 0xCE66)
        for (cand in candidates) {
            val base = fixedBase + (cand - 0xC000)
            if (base + 19 > rom.size) continue
            var zp = 0
            var ok = true
            val add = IntArray(5)
            for (j in 0 until 5) {
                if (romAt(base + 3 * j) != 0x20) { ok = false; break }
                val sAddr = romAt(base + 3 * j + 1) or (romAt(base + 3 * j + 2) shl 8)
                if (sAddr < 0xC000 || sAddr > 0xFFF8) { ok = false; break }
                val q = fixedBase + (sAddr - 0xC000)
                if (j == 0) zp = romAt(q + 1)
                if (romAt(q) != 0xA5 || romAt(q + 1) != ((zp + j) and 0xFF) ||
                    romAt(q + 2) != 0x18 || romAt(q + 3) != 0x69 ||
                    romAt(q + 5) != 0x85 || romAt(q + 6) != romAt(q + 1) ||
                    romAt(q + 7) != 0x60
                ) {
                    ok = false; break
                }
                add[j] = romAt(q + 4)
            }
            if (!ok) continue
            if (zp > 0xFB || romAt(base + 15) != 0xA5 || romAt(base + 16) != 0x2D ||
                romAt(base + 17) != 0xF0 || romAt(base + 18) != 0xED
            ) continue
            if (zp <= 0x2D && 0x2D <= zp + 4) continue
            idleZp = zp
            for (j in 0 until 5) idleAdd[j] = add[j]
            idleRet = (cand + 14) and 0xFFFF
            idlePc = cand
            return
        }
    }

    // ---- Interrupts ----

    private fun pendingIrq(): Int = ((reg[R_INT_PEND0].toInt() and 0xFF) shl 8) or (reg[R_INT_PEND1].toInt() and 0xFF)

    private fun fireIrq(i: Int) {
        val mask = ((reg[R_INT_EN0].toInt() and 0xFF) shl 8) or (reg[R_INT_EN1].toInt() and 0xFF)
        if (((0x8000 ushr i) and mask) == 0) return
        val rIdx = R_INT_PEND0 + (i ushr 3)
        reg[rIdx] = ((reg[rIdx].toInt() and 0xFF) or (0x80 ushr (i and 7))).toByte()
    }

    private fun irqVector(): Int {
        var p = pendingIrq()
        if (p == 0) {
            return romAt(fixedBase + 0x3FFE) or (romAt(fixedBase + 0x3FFF) shl 8)
        }
        var hi = 0
        while (p > 1) {
            p = p ushr 1
            hi++
        }
        val idx = 15 - hi
        val off = fixedBase + 0x3FC0 + 2 * idx
        return romAt(off) or (romAt(off + 1) shl 8)
    }

    // ---- Bit-banged I2C 24C32 EEPROM ----

    private fun eeUpdate(power: Boolean, clkIn: Int, dataIn: Int) {
        val clk = if (clkIn != 0) 1 else 0
        val data = if (dataIn != 0) 1 else 0
        val clkD = clk - eeLastClk
        val dataD = data - eeLastData
        eeLastClk = clk
        eeLastData = data
        if (!power) {
            eeState = EE_OFF
            eeOutput = 1
            return
        }
        if (clkD == 0 && dataD == 0) return
        if (clk != 0 && dataD != 0) {
            if (dataD > 0) {
                eeState = EE_OFF
                eeOutput = 0
            } else {
                eeState = EE_CMD
                eeOutput = 0
                eeBits = 0
                eeRd = 0
            }
        }
        if (eeState == EE_OFF) return
        if (clkD > 0) {
            eeRd = ((eeRd shl 1) and 0xFF) or data
        } else if (clkD < 0) {
            if (eeBits < 8) {
                eeOutput = if (eeState == EE_READ) {
                    if ((((eeprom[eeAddr].toInt() and 0xFF) shl eeBits) and 0x80) != 0) 1 else 0
                } else 1
            } else if (eeBits == 8) {
                eeOutput = 0 // ACK
                when (eeState) {
                    EE_CMD -> {
                        if ((eeRd and 0xF1) == 0xA0) {
                            eeState = EE_ADDR
                            eeAddrBytes = 0
                            eeAddr = 0
                        } else if ((eeRd and 0xF1) == 0xA1) {
                            eeState = EE_READ
                        } else {
                            eeOutput = 1
                        }
                    }
                    EE_ADDR -> {
                        eeAddr = (eeAddr shl 8) or (eeRd and 0xFF)
                        eeAddrBytes++
                        if (eeAddrBytes >= 2) {
                            eeAddr = eeAddr and 0xFFF
                            eeState = EE_WRITE
                        }
                    }
                    EE_WRITE -> {
                        val b = (eeRd and 0xFF).toByte()
                        if (eeprom[eeAddr] != b) {
                            eeprom[eeAddr] = b
                            eepromDirty = true
                        }
                        eeAddr = (eeAddr + 1) and 0xFFF
                    }
                    EE_READ -> {
                        eeAddr = (eeAddr + 1) and 0xFFF
                    }
                }
            }
            eeBits = (eeBits + 1) % 9
        }
    }

    // ---- SPI Figure Reader ----

    private fun spiPush(b: Int) {
        spiRx[spiRxTail and 255] = b.toByte()
        spiRxTail++
    }

    private fun spiHave(): Boolean = spiRxHead != spiRxTail

    private fun spiPop(): Int {
        if (!spiHave()) return 0xFF
        val v = spiRx[spiRxHead and 255].toInt() and 0xFF
        spiRxHead++
        return v
    }

    private fun spiTransfer(v: Int) {
        var out = 0xFF
        val fig = figureBytes
        if (spiCs && fig != null) {
            when (spiPhase) {
                0 -> { spiPhase = if (v == 0x03) 1 else 9; spiAddr = 0 }
                1, 2, 3 -> { spiAddr = (spiAddr shl 8) or (v and 0xFF); spiPhase++ }
                4 -> {
                    out = if (spiAddr in fig.indices) fig[spiAddr].toInt() and 0xFF else 0xFF
                    spiAddr++
                }
            }
        }
        spiPush(out)
    }

    // ---- TamaCube Audio (onSound + endToneIfQuiet + 60 ms lookahead glitch filter) ----

    private fun toySeconds(cyc: Long): Double = cyc.toDouble() / TG_CLOCK_HZ.toDouble()

    private fun pushTone(tSec: Double, hz: Float, on: Boolean) {
        if (pendingTones.size >= 48) {
            readyTones.addLast(pendingTones.removeAt(0))
        }
        pendingTones.add(ToneEvent(tSec, hz, on))
    }

    private fun inaudibleNote(i: Int, nowSec: Double): Boolean {
        if (i + 1 >= pendingTones.size) return false
        val end = pendingTones[i + 1].tSec
        val dur = end - pendingTones[i].tSec
        if (dur < 0.004) return true
        if (dur >= 0.020) return false
        for (k in i + 1 until pendingTones.size) {
            if (!pendingTones[k].on) continue
            val kEnd = if (k + 1 < pendingTones.size) pendingTones[k + 1].tSec else nowSec
            val kDur = kEnd - pendingTones[k].tSec
            if (kDur < 0.004) continue
            return (pendingTones[k].tSec - end < 0.015) && (kDur >= 0.021)
        }
        return false
    }

    private fun flushTones(nowSec: Double, all: Boolean) {
        var n = 0
        while (n < pendingTones.size && (all || nowSec - pendingTones[n].tSec >= SOUND_LOOKAHEAD_SEC)) {
            val p = pendingTones[n]
            if (!(p.on && inaudibleNote(n, nowSec))) {
                readyTones.addLast(p)
            }
            n++
        }
        if (n > 0) {
            pendingTones.subList(0, n).clear()
        }
    }

    private fun endToneIfQuiet(nowCycles: Long) {
        if (!toneOn) return
        val quiet = maxOf(3L * lastSoundPeriod, TG_CLOCK_HZ / 500L)
        if (nowCycles - lastSoundWrite > quiet) {
            pushTone(toySeconds(lastSoundWrite + lastSoundPeriod), toneHz, false)
            toneOn = false
        }
    }

    private fun onSound(cyc: Long, value: Int) {
        endToneIfQuiet(cyc)
        val period = (0x10000 - t0pre).toLong()
        lastSoundWrite = cyc
        lastSoundPeriod = period
        if (value != 0) {
            val hz = if (period > 0L) TG_CLOCK_HZ.toFloat() / (2.0f * period.toFloat()) else 0.0f
            if (hz < 60.0f || hz > 12000.0f) return
            if (!toneOn || abs(hz - toneHz) > toneHz * 0.02f) {
                pushTone(toySeconds(cyc), hz, true)
                toneOn = true
                toneHz = hz
            }
        } else if (toneOn) {
            pushTone(toySeconds(cyc), toneHz, false)
            toneOn = false
        }
    }

    private fun renderAudioPcm(numSamples: Int): ShortArray {
        val nowSec = toySeconds(cycles)
        endToneIfQuiet(cycles)
        flushTones(nowSec, all = false)
        val out = ShortArray(numSamples)
        val dt = 1.0 / OUT_AUDIO_RATE.toDouble()
        val playTargetEnd = (nowSec - SOUND_LOOKAHEAD_SEC).coerceAtLeast(0.0)
        // Re-align synthesizer timeline gently if drifted more than 80 ms (e.g., speed-up or reset)
        val targetStart = (playTargetEnd - numSamples * dt).coerceAtLeast(0.0)
        if (abs(synthTimeSec - targetStart) > 0.080) {
            synthTimeSec = targetStart
            while (readyTones.isNotEmpty() && readyTones.first().tSec < synthTimeSec - 0.05) {
                val ev = readyTones.removeFirst()
                synthActive = ev.on
                if (ev.on) synthHz = ev.hz.toDouble()
            }
        }
        val amp = 14_000.0
        val rampStep = 1.0 / (OUT_AUDIO_RATE * 0.002) // 2 ms de-click envelope
        for (i in 0 until numSamples) {
            val t = synthTimeSec
            while (readyTones.isNotEmpty() && readyTones.first().tSec <= t) {
                val ev = readyTones.removeFirst()
                synthActive = ev.on
                if (ev.on) synthHz = ev.hz.toDouble()
            }
            if (synthActive) {
                synthEnv = (synthEnv + rampStep).coerceAtMost(1.0)
            } else {
                synthEnv = (synthEnv - rampStep).coerceAtLeast(0.0)
            }
            if (synthEnv > 0.0 && synthHz > 20.0) {
                synthPhase += synthHz * dt
                if (synthPhase >= 1.0) synthPhase -= synthPhase.toInt()
                val sq = if (synthPhase < 0.5) 1.0 else -1.0
                out[i] = (sq * amp * synthEnv).toInt().coerceIn(-32767, 32767).toShort()
            } else {
                out[i] = 0
            }
            synthTimeSec += dt
        }
        return out
    }

    // ---- Tama-Go IR Link TX (Port B bit 3 LED) ----

    private fun linkLedOn() {
        if (isFriends || bank != 3) return
        val r32 = ram[0x32].toInt() and 0xFF
        val r5b = ram[0x5B].toInt() and 0xFF
        if (r32 != r5b || r32 == 0) {
            linkTxSeen = false
            return
        }
        if (linkTxSeen || (ram[0x220].toInt() and 0x0F) != 2) return
        linkTxSeen = true
        val n = ((0 - r32) and 0xFF).coerceAtMost(32)
        val pkt = ByteArray(33)
        pkt[0] = LINK_TAG_TAMAGO_PKT
        var sum = 0
        for (i in 0 until 32) {
            val b = if (i < n) ram[0x220 + i].toInt() and 0xFF else 0
            pkt[1 + i] = b.toByte()
            if (i < 31) sum += b
        }
        if (pkt[32].toInt() == 0) pkt[32] = (sum and 0xFF).toByte()
        linkPeer?.receiveNfcPayload(pkt)
    }

    // ---- Registers & Memory Map ----

    private fun regRead(r: Int): Int = when (r) {
        R_PA_DATA -> {
            val mask = reg[R_PA_DIR].toInt() and 0xFF
            val v = reg[R_PA_DATA].toInt() and 0xFF
            val spiPower = (mask and v and 0x10) != 0
            var inp = keys.inv() and 0x0F
            if (figureBytes != null && !spiPower) {
                inp = inp or ((figureCd shl 5) and 0x60)
            }
            if (linkOn || isFriends) inp = inp or 0x80
            ((mask and v) or (mask.inv() and inp)) and 0xFF
        }
        R_PB_DATA -> {
            val mask = reg[R_PB_DIR].toInt() and 0xFF
            val inp = if (eeOutput != 0) 1 else 0
            ((mask and (reg[R_PB_DATA].toInt() and 0xFF)) or (mask.inv() and inp)) and 0xFF
        }
        0x08 -> reg[0x08].toInt() and 0xFF
        0xB6 -> spiPop()
        0xB7 -> if (spiHave()) 0x04 else 0x00
        0x32 -> { timersSync(cycles); t0 and 0xFF }
        0x33 -> { timersSync(cycles); (t0 ushr 8) and 0xFF }
        0x82 -> (reg[0x80].toInt() and 0xFF) ushr 4
        0x83 -> reg[0x80].toInt() and 0x0F
        0x8A -> {
            val b = reg[0x80].toInt() and 0xFF
            ((b shl 4) or (b ushr 4)) and 0xFF
        }
        else -> reg[r].toInt() and 0xFF
    }

    private fun regWrite(r: Int, vIn: Int, curCycles: Long) {
        val v = vIn and 0xFF
        if (r in 0x31..0x35) {
            timersSync(curCycles)
            batchEnd = true
        }
        when (r) {
            0x60 -> {
                reg[r] = v.toByte()
                onSound(curCycles, v)
            }
            0x08 -> reg[0x08] = ((reg[0x08].toInt() and 0xFF) and v.inv()).toByte()
            R_CLKCTL -> {
                reg[r] = v.toByte()
                if (v == 0x07) {
                    sleeping = true
                    batchEnd = true
                }
            }
            R_BANK -> {
                reg[r] = v.toByte()
                bank = v % bankCount
            }
            R_INT_PEND0, R_INT_PEND1 -> {
                reg[r] = ((reg[r].toInt() and 0xFF) and v.inv()).toByte()
            }
            R_PB_DATA, R_PB_DIR -> {
                reg[r] = v.toByte()
                val mask = reg[R_PB_DIR].toInt() and 0xFF
                val d = (mask.inv() or (reg[R_PB_DATA].toInt() and 0xFF)) and 0xFF
                if (linkOn && (d and 8) != 0 && (mask and 8) != 0) linkLedOn()
                eeUpdate((d and 4) != 0, d and 2, d and 1)
                val cs = (mask and 0x10) != 0 && (d and 0x10) == 0
                if (cs && !spiCs) {
                    spiPhase = 0
                    spiAddr = 0
                    spiRxHead = 0
                    spiRxTail = 0
                }
                spiCs = cs
            }
            0xB3 -> {
                reg[r] = v.toByte()
                if ((reg[0xB0].toInt() and 0x80) != 0) spiTransfer(v)
            }
            0xB0 -> {
                reg[r] = v.toByte()
                if ((v and 0x80) == 0) {
                    spiRxHead = 0
                    spiRxTail = 0
                }
            }
            0x32 -> { t0pre = (t0pre and 0xFF00) or v; t0 = t0pre }
            0x33 -> { t0pre = (t0pre and 0x00FF) or (v shl 8); t0 = t0pre }
            0x34 -> { t1pre = (t1pre and 0xFF00) or v; t1 = t1pre }
            0x35 -> { t1pre = (t1pre and 0x00FF) or (v shl 8); t1 = t1pre }
            else -> reg[r] = v.toByte()
        }
    }

    fun read(addr: Int): Int {
        val a = addr and 0xFFFF
        return when {
            a < 0x0600 -> ram[a].toInt() and 0xFF
            a < 0x1000 -> ram[((a ushr 8) % 6) * 256 + (a and 0xFF)].toInt() and 0xFF
            a < 0x1200 -> dram[a - 0x1000].toInt() and 0xFF
            a < 0x3000 -> dram[a and 0x1FF].toInt() and 0xFF
            a < 0x3100 -> regRead(a and 0xFF)
            a < 0x4000 -> 0xFF // strict $3000..$30FF I/O window
            a < 0xC000 -> romAt(winBase() + (a - 0x4000))
            a >= 0xFFFE -> {
                val vec = irqVector()
                if (a == 0xFFFE) vec and 0xFF else (vec ushr 8) and 0xFF
            }
            else -> romAt(fixedBase + (a - 0xC000))
        }
    }

    fun write(addr: Int, v: Int) {
        val a = addr and 0xFFFF
        when {
            a < 0x0600 -> ram[a] = v.toByte()
            a < 0x1000 -> ram[((a ushr 8) % 6) * 256 + (a and 0xFF)] = v.toByte()
            a < 0x1200 -> dram[a - 0x1000] = v.toByte()
            a < 0x3000 -> dram[a and 0x1FF] = v.toByte()
            a < 0x3100 -> regWrite(a and 0xFF, v, cycles)
            // >= 0x3100 ignored (strict I/O window + ROM)
        }
    }

    // ---- Lazy Timers ----

    private fun timersSync(now: Long) {
        val dc = now - tsync
        val ctl = reg[0x31].toInt() and 0xFF
        tsync = now
        if (dc <= 0L) return
        if ((ctl and 0x20) != 0) {
            t0 += dc.toInt()
            if (t0 > 0xFFFF) {
                t0 = t0pre + (t0 - 0x10000)
                fireIrq(0)
            }
        }
        if ((ctl and 0x02) != 0) {
            val acc = t1Acc + dc * 32768L
            t1 += (acc / TG_CLOCK_HZ).toInt()
            t1Acc = acc % TG_CLOCK_HZ
            if (t1 > 0xFFFF) {
                t1 = t1pre + (t1 - 0x10000)
                fireIrq(10)
                if ((reg[R_NMI_EN].toInt() and 0x02) != 0) nmiPending = true
            }
        }
    }

    private fun timersHorizon(): Long {
        var h = Long.MAX_VALUE
        val ctl = reg[0x31].toInt() and 0xFF
        if ((ctl and 0x20) != 0) {
            h = if (t0 > 0xFFFF) tsync else tsync + (0x10000 - t0).toLong()
        }
        if ((ctl and 0x02) != 0) {
            val h1 = if (t1 > 0xFFFF) {
                tsync
            } else {
                val need = (0x10000 - t1).toLong() * TG_CLOCK_HZ - t1Acc
                tsync + (need + 32767L) / 32768L
            }
            if (h1 < h) h = h1
        }
        return h
    }

    // ---- 6502 Execution Batch (exact TamaCube run_batch port) ----

    private fun runBatch(next: Long) {
        var A = a
        var X = x
        var Y = y
        var S = s
        var FC = fc
        var FV = fv
        var NZ = (if (fz != 0) 0 else 1) or (if (fn != 0) 0x8000 else 0)
        var ID = (if (fi != 0) 4 else 0) or (if (fd != 0) 8 else 0)
        var PC = pc
        val cyc0 = cycles
        val limit = when {
            next <= cyc0 -> 0
            next - cyc0 > 0x4000_0000L -> 0x4000_0000
            else -> (next - cyc0).toInt()
        }
        var used = 0
        batchEnd = false

        val romArr = rom
        val romLen = romArr.size
        val ramArr = ram
        val dramArr = dram
        val fixB = fixedBase
        var wBase = winBase()

        fun rd(addr: Int): Int {
            val a16 = addr and 0xFFFF
            if (a16 < 0x0600) return ramArr[a16].toInt() and 0xFF
            if (a16 >= 0xC000) {
                if (a16 >= 0xFFFE) {
                    val vec = irqVector()
                    return if (a16 == 0xFFFE) vec and 0xFF else (vec ushr 8) and 0xFF
                }
                val off = fixB + (a16 - 0xC000)
                return if (off < romLen) romArr[off].toInt() and 0xFF else 0xFF
            }
            if (a16 >= 0x4000) {
                val off = wBase + (a16 - 0x4000)
                return if (off < romLen) romArr[off].toInt() and 0xFF else 0xFF
            }
            if (a16 in 0x3000 until 0x3100) {
                pc = PC
                cycles = cyc0 + used
                return regRead(a16 and 0xFF)
            }
            if (a16 in 0x1000 until 0x3000) return dramArr[a16 and 0x1FF].toInt() and 0xFF
            if (a16 < 0x1000) return ramArr[((a16 ushr 8) % 6) * 256 + (a16 and 0xFF)].toInt() and 0xFF
            return 0xFF
        }

        fun wr(addr: Int, v: Int) {
            val a16 = addr and 0xFFFF
            if (a16 < 0x0600) {
                ramArr[a16] = v.toByte()
                return
            }
            if (a16 in 0x3000 until 0x3100) {
                val r = a16 and 0xFF
                pc = PC
                cycles = cyc0 + used
                regWrite(r, v, cyc0 + used)
                if (r == R_BANK) wBase = winBase()
                return
            }
            if (a16 in 0x1000 until 0x3000) {
                dramArr[a16 and 0x1FF] = v.toByte()
                return
            }
            if (a16 < 0x1000) {
                ramArr[((a16 ushr 8) % 6) * 256 + (a16 and 0xFF)] = v.toByte()
            }
        }

        fun fetch(): Int {
            val v = rd(PC)
            PC = (PC + 1) and 0xFFFF
            return v
        }

        fun setNz(v: Int) {
            val b = v and 0xFF
            NZ = b or ((b and 0x80) shl 8)
        }

        fun push(v: Int) {
            ramArr[0x100 + S] = v.toByte()
            S = (S - 1) and 0xFF
        }

        fun pull(): Int {
            S = (S + 1) and 0xFF
            return ramArr[0x100 + S].toInt() and 0xFF
        }

        fun getP(): Int {
            val flN = (NZ ushr 15) and 1
            val flZ = if ((NZ and 0xFF) == 0) 1 else 0
            return FC or (flZ shl 1) or ID or 0x20 or (FV shl 6) or (flN shl 7)
        }

        fun setP(p: Int) {
            FC = p and 1
            NZ = (if ((p and 2) != 0) 0 else 1) or ((p and 0x80) shl 8)
            ID = p and 0x0C
            FV = (p ushr 6) and 1
        }

        fun doIrq(brk: Boolean) {
            push((PC ushr 8) and 0xFF)
            push(PC and 0xFF)
            push(getP() or (if (brk) 0x10 else 0))
            val lo = rd(0xFFFE)
            PC = lo or (rd(0xFFFF) shl 8)
            ID = ID or 4
        }

        fun cmp(rVal: Int, mVal: Int) {
            FC = if (rVal >= mVal) 1 else 0
            setNz(rVal - mVal)
        }

        fun adc(mVal: Int) {
            val sum = A + mVal + FC
            FV = if (((A xor mVal).inv() and (A xor sum) and 0x80) != 0) 1 else 0
            if ((ID and 8) != 0) {
                var al = (A and 0x0F) + (mVal and 0x0F) + FC
                var ah = (A ushr 4) + (mVal ushr 4)
                NZ = if ((sum and 0xFF) != 0) 1 else 0
                if (al > 9) { al += 6; ah++ }
                if ((ah and 8) != 0) NZ = NZ or 0x8000
                FV = if (((A xor mVal).inv() and (A xor (ah shl 4)) and 0x80) != 0) 1 else 0
                if (ah > 9) ah += 6
                FC = if (ah > 15) 1 else 0
                A = ((ah shl 4) or (al and 0x0F)) and 0xFF
            } else {
                FC = if (sum > 0xFF) 1 else 0
                A = sum and 0xFF
                setNz(A)
            }
        }

        fun sbc(mVal: Int) {
            val diff = A - mVal - (1 - FC)
            FV = if (((A xor mVal) and (A xor diff) and 0x80) != 0) 1 else 0
            val cOut = if ((diff and 0x100) == 0) 1 else 0
            if ((ID and 8) != 0) {
                var al = (A and 0x0F) - (mVal and 0x0F) - (1 - FC)
                var ah = (A ushr 4) - (mVal ushr 4)
                if (al < 0) { al -= 6; ah-- }
                if (ah < 0) ah -= 6
                setNz(diff)
                A = (((ah and 0x0F) shl 4) or (al and 0x0F)) and 0xFF
            } else {
                A = diff and 0xFF
                setNz(A)
            }
            FC = cOut
        }

        fun aAbs(): Int {
            val lo = fetch()
            return lo or (fetch() shl 8)
        }

        var extra = 0
        fun aIdx(regV: Int, cross: Boolean): Int {
            val b = aAbs()
            val v = (b + regV) and 0xFFFF
            if (cross && ((b xor v) and 0xFF00) != 0) extra = 1
            return v
        }

        fun aInx(): Int {
            val z = (fetch() + X) and 0xFF
            val lo = rd(z)
            return lo or (rd((z + 1) and 0xFF) shl 8)
        }

        fun aIny(cross: Boolean): Int {
            val z = fetch()
            val lo = rd(z)
            val b = lo or (rd((z + 1) and 0xFF) shl 8)
            val v = (b + Y) and 0xFFFF
            if (cross && ((b xor v) and 0xFF00) != 0) extra = 1
            return v
        }

        if (nmiPending) {
            nmiPending = false
            push((PC ushr 8) and 0xFF)
            push(PC and 0xFF)
            push(getP())
            PC = romAt(fixB + 0x3FFA) or (romAt(fixB + 0x3FFB) shl 8)
            ID = ID or 4
            used += 7
            tsync += 7
        }

        do {
            if ((ID and 4) == 0 && ((reg[R_INT_PEND0].toInt() or reg[R_INT_PEND1].toInt()) != 0)) {
                if (sleeping && (reg[R_WAKE_EN].toInt() and 2) != 0) {
                    reg[R_WAKE_FL] = ((reg[R_WAKE_FL].toInt() and 0xFF) or 2).toByte()
                }
                sleeping = false
                doIrq(false)
                used += 7
                tsync += 7
            }

            val pc0 = PC
            val op = fetch()
            var cy = CYC[op]
            extra = 0

            when (op) {
                // Loads / Stores
                0xA9 -> { A = fetch(); setNz(A) }
                0xA5 -> { A = rd(fetch()); setNz(A) }
                0xB5 -> { A = rd((fetch() + X) and 0xFF); setNz(A) }
                0xAD -> { A = rd(aAbs()); setNz(A) }
                0xBD -> { A = rd(aIdx(X, true)); setNz(A) }
                0xB9 -> { A = rd(aIdx(Y, true)); setNz(A) }
                0xA1 -> { A = rd(aInx()); setNz(A) }
                0xB1 -> { A = rd(aIny(true)); setNz(A) }
                0xA2 -> { X = fetch(); setNz(X) }
                0xA6 -> { X = rd(fetch()); setNz(X) }
                0xB6 -> { X = rd((fetch() + Y) and 0xFF); setNz(X) }
                0xAE -> { X = rd(aAbs()); setNz(X) }
                0xBE -> { X = rd(aIdx(Y, true)); setNz(X) }
                0xA0 -> { Y = fetch(); setNz(Y) }
                0xA4 -> { Y = rd(fetch()); setNz(Y) }
                0xB4 -> { Y = rd((fetch() + X) and 0xFF); setNz(Y) }
                0xAC -> { Y = rd(aAbs()); setNz(Y) }
                0xBC -> { Y = rd(aIdx(X, true)); setNz(Y) }
                0x85 -> wr(fetch(), A)
                0x95 -> wr((fetch() + X) and 0xFF, A)
                0x8D -> wr(aAbs(), A)
                0x9D -> wr(aIdx(X, false), A)
                0x99 -> wr(aIdx(Y, false), A)
                0x81 -> wr(aInx(), A)
                0x91 -> wr(aIny(false), A)
                0x86 -> wr(fetch(), X)
                0x96 -> wr((fetch() + Y) and 0xFF, X)
                0x8E -> wr(aAbs(), X)
                0x84 -> wr(fetch(), Y)
                0x94 -> wr((fetch() + X) and 0xFF, Y)
                0x8C -> wr(aAbs(), Y)

                // Transfers / Stack / Flags
                0xAA -> { X = A; setNz(X) }
                0xA8 -> { Y = A; setNz(Y) }
                0x8A -> { A = X; setNz(A) }
                0x98 -> { A = Y; setNz(A) }
                0xBA -> { X = S; setNz(X) }
                0x9A -> S = X
                0x48 -> push(A)
                0x68 -> { A = pull(); setNz(A) }
                0x08 -> push(getP() or 0x10)
                0x28 -> setP(pull())
                0x18 -> FC = 0
                0x38 -> FC = 1
                0x58 -> ID = ID and 4.inv()
                0x78 -> ID = ID or 4
                0xB8 -> FV = 0
                0xD8 -> ID = ID and 8.inv()
                0xF8 -> ID = ID or 8
                0xEA -> {}

                // ORA
                0x09 -> { A = A or fetch(); setNz(A) }
                0x05 -> { A = A or rd(fetch()); setNz(A) }
                0x15 -> { A = A or rd((fetch() + X) and 0xFF); setNz(A) }
                0x0D -> { A = A or rd(aAbs()); setNz(A) }
                0x1D -> { A = A or rd(aIdx(X, true)); setNz(A) }
                0x19 -> { A = A or rd(aIdx(Y, true)); setNz(A) }
                0x01 -> { A = A or rd(aInx()); setNz(A) }
                0x11 -> { A = A or rd(aIny(true)); setNz(A) }
                // AND
                0x29 -> { A = A and fetch(); setNz(A) }
                0x25 -> { A = A and rd(fetch()); setNz(A) }
                0x35 -> { A = A and rd((fetch() + X) and 0xFF); setNz(A) }
                0x2D -> { A = A and rd(aAbs()); setNz(A) }
                0x3D -> { A = A and rd(aIdx(X, true)); setNz(A) }
                0x39 -> { A = A and rd(aIdx(Y, true)); setNz(A) }
                0x21 -> { A = A and rd(aInx()); setNz(A) }
                0x31 -> { A = A and rd(aIny(true)); setNz(A) }
                // EOR
                0x49 -> { A = A xor fetch(); setNz(A) }
                0x45 -> { A = A xor rd(fetch()); setNz(A) }
                0x55 -> { A = A xor rd((fetch() + X) and 0xFF); setNz(A) }
                0x4D -> { A = A xor rd(aAbs()); setNz(A) }
                0x5D -> { A = A xor rd(aIdx(X, true)); setNz(A) }
                0x59 -> { A = A xor rd(aIdx(Y, true)); setNz(A) }
                0x41 -> { A = A xor rd(aInx()); setNz(A) }
                0x51 -> { A = A xor rd(aIny(true)); setNz(A) }
                // ADC
                0x69 -> adc(fetch())
                0x65 -> adc(rd(fetch()))
                0x75 -> adc(rd((fetch() + X) and 0xFF))
                0x6D -> adc(rd(aAbs()))
                0x7D -> adc(rd(aIdx(X, true)))
                0x79 -> adc(rd(aIdx(Y, true)))
                0x61 -> adc(rd(aInx()))
                0x71 -> adc(rd(aIny(true)))
                // SBC
                0xE9 -> sbc(fetch())
                0xE5 -> sbc(rd(fetch()))
                0xF5 -> sbc(rd((fetch() + X) and 0xFF))
                0xED -> sbc(rd(aAbs()))
                0xFD -> sbc(rd(aIdx(X, true)))
                0xF9 -> sbc(rd(aIdx(Y, true)))
                0xE1 -> sbc(rd(aInx()))
                0xF1 -> sbc(rd(aIny(true)))
                // CMP / CPX / CPY / BIT
                0xC9 -> cmp(A, fetch())
                0xC5 -> cmp(A, rd(fetch()))
                0xD5 -> cmp(A, rd((fetch() + X) and 0xFF))
                0xCD -> cmp(A, rd(aAbs()))
                0xDD -> cmp(A, rd(aIdx(X, true)))
                0xD9 -> cmp(A, rd(aIdx(Y, true)))
                0xC1 -> cmp(A, rd(aInx()))
                0xD1 -> cmp(A, rd(aIny(true)))
                0xE0 -> cmp(X, fetch())
                0xE4 -> cmp(X, rd(fetch()))
                0xEC -> cmp(X, rd(aAbs()))
                0xC0 -> cmp(Y, fetch())
                0xC4 -> cmp(Y, rd(fetch()))
                0xCC -> cmp(Y, rd(aAbs()))
                0x24 -> {
                    val m = rd(fetch())
                    FV = (m ushr 6) and 1
                    NZ = (A and m) or ((m and 0x80) shl 8)
                }
                0x2C -> {
                    val m = rd(aAbs())
                    FV = (m ushr 6) and 1
                    NZ = (A and m) or ((m and 0x80) shl 8)
                }

                // Shifts & RMW
                0x0A -> { FC = A ushr 7; A = (A shl 1) and 0xFF; setNz(A) }
                0x06 -> { val ea = fetch(); val v = rd(ea); FC = v ushr 7; val r = (v shl 1) and 0xFF; setNz(r); wr(ea, r) }
                0x16 -> { val ea = (fetch() + X) and 0xFF; val v = rd(ea); FC = v ushr 7; val r = (v shl 1) and 0xFF; setNz(r); wr(ea, r) }
                0x0E -> { val ea = aAbs(); val v = rd(ea); FC = v ushr 7; val r = (v shl 1) and 0xFF; setNz(r); wr(ea, r) }
                0x1E -> { val ea = aIdx(X, false); val v = rd(ea); FC = v ushr 7; val r = (v shl 1) and 0xFF; setNz(r); wr(ea, r) }

                0x4A -> { FC = A and 1; A = A ushr 1; setNz(A) }
                0x46 -> { val ea = fetch(); val v = rd(ea); FC = v and 1; val r = v ushr 1; setNz(r); wr(ea, r) }
                0x56 -> { val ea = (fetch() + X) and 0xFF; val v = rd(ea); FC = v and 1; val r = v ushr 1; setNz(r); wr(ea, r) }
                0x4E -> { val ea = aAbs(); val v = rd(ea); FC = v and 1; val r = v ushr 1; setNz(r); wr(ea, r) }
                0x5E -> { val ea = aIdx(X, false); val v = rd(ea); FC = v and 1; val r = v ushr 1; setNz(r); wr(ea, r) }

                0x2A -> { val c = FC; FC = A ushr 7; A = ((A shl 1) or c) and 0xFF; setNz(A) }
                0x26 -> { val ea = fetch(); val v = rd(ea); val c = FC; FC = v ushr 7; val r = ((v shl 1) or c) and 0xFF; setNz(r); wr(ea, r) }
                0x36 -> { val ea = (fetch() + X) and 0xFF; val v = rd(ea); val c = FC; FC = v ushr 7; val r = ((v shl 1) or c) and 0xFF; setNz(r); wr(ea, r) }
                0x2E -> { val ea = aAbs(); val v = rd(ea); val c = FC; FC = v ushr 7; val r = ((v shl 1) or c) and 0xFF; setNz(r); wr(ea, r) }
                0x3E -> { val ea = aIdx(X, false); val v = rd(ea); val c = FC; FC = v ushr 7; val r = ((v shl 1) or c) and 0xFF; setNz(r); wr(ea, r) }

                0x6A -> { val c = FC; FC = A and 1; A = ((A ushr 1) or (c shl 7)) and 0xFF; setNz(A) }
                0x66 -> { val ea = fetch(); val v = rd(ea); val c = FC; FC = v and 1; val r = ((v ushr 1) or (c shl 7)) and 0xFF; setNz(r); wr(ea, r) }
                0x76 -> { val ea = (fetch() + X) and 0xFF; val v = rd(ea); val c = FC; FC = v and 1; val r = ((v ushr 1) or (c shl 7)) and 0xFF; setNz(r); wr(ea, r) }
                0x6E -> { val ea = aAbs(); val v = rd(ea); val c = FC; FC = v and 1; val r = ((v ushr 1) or (c shl 7)) and 0xFF; setNz(r); wr(ea, r) }
                0x7E -> { val ea = aIdx(X, false); val v = rd(ea); val c = FC; FC = v and 1; val r = ((v ushr 1) or (c shl 7)) and 0xFF; setNz(r); wr(ea, r) }

                // INC / DEC
                0xC6 -> { val ea = fetch(); val m = (rd(ea) - 1) and 0xFF; setNz(m); wr(ea, m) }
                0xD6 -> { val ea = (fetch() + X) and 0xFF; val m = (rd(ea) - 1) and 0xFF; setNz(m); wr(ea, m) }
                0xCE -> { val ea = aAbs(); val m = (rd(ea) - 1) and 0xFF; setNz(m); wr(ea, m) }
                0xDE -> { val ea = aIdx(X, false); val m = (rd(ea) - 1) and 0xFF; setNz(m); wr(ea, m) }
                0xE6 -> { val ea = fetch(); val m = (rd(ea) + 1) and 0xFF; setNz(m); wr(ea, m) }
                0xF6 -> { val ea = (fetch() + X) and 0xFF; val m = (rd(ea) + 1) and 0xFF; setNz(m); wr(ea, m) }
                0xEE -> { val ea = aAbs(); val m = (rd(ea) + 1) and 0xFF; setNz(m); wr(ea, m) }
                0xFE -> { val ea = aIdx(X, false); val m = (rd(ea) + 1) and 0xFF; setNz(m); wr(ea, m) }
                0xCA -> { X = (X - 1) and 0xFF; setNz(X) }
                0x88 -> { Y = (Y - 1) and 0xFF; setNz(Y) }
                0xE8 -> { X = (X + 1) and 0xFF; setNz(X) }
                0xC8 -> { Y = (Y + 1) and 0xFF; setNz(Y) }

                // Control flow
                0x4C -> PC = aAbs()
                0x6C -> {
                    val p2 = aAbs()
                    val hi = (p2 and 0xFF00) or ((p2 + 1) and 0x00FF)
                    PC = rd(p2) or (rd(hi) shl 8)
                }
                0x20 -> {
                    val dst = aAbs()
                    var handled = false
                    // Tama-Go packet-level IR RX (JSR $72D0 at $60C4 bank 3)
                    if (dst == 0x72D0 && pc0 == 0x60C4 && linkOn && !isFriends && bank == 3) {
                        val pkt = linkRxPendingPkt ?: synchronized(linkRxLock) {
                            if (linkRxPkts.isNotEmpty()) linkRxPkts.removeFirst() else null
                        }
                        if (pkt != null) {
                            pkt.copyInto(ramArr, 0x200, 0, minOf(32, pkt.size))
                            ramArr[0x5A] = 0x20
                            ramArr[0x1B2] = 0x20
                            A = 0x80; setNz(A); FC = 0
                            linkRxPendingPkt = null
                            handled = true
                        }
                    }
                    // Friends byte-level BUMP TX/RX (JSR $A548 / JSR $A606 bank 0)
                    if (!handled && isFriends && bank == 0) {
                        if (dst == 0xA548 && ((ramArr[0x169].toInt() and 3) == 0)) {
                            if (linkOn) {
                                linkPeer?.receiveNfcPayload(byteArrayOf(LINK_TAG_FRIENDS_BYTE, A.toByte()))
                            }
                            ramArr[0x167] = A.toByte()
                            ramArr[0x169] = 0x10
                            A = 0; setNz(A)
                            handled = true
                        } else if (linkOn && dst == 0xA606) {
                            if ((ramArr[0x169].toInt() and 3) == 0) {
                                val nextByte = synchronized(linkRxLock) {
                                    if (linkRxBytes.isNotEmpty()) linkRxBytes.removeFirst() else -1
                                }
                                if (nextByte >= 0) {
                                    ramArr[0x168] = nextByte.toByte()
                                    ramArr[0x169] = 8
                                    handled = true
                                }
                            }
                        }
                    }
                    if (!handled) {
                        val r = (PC - 1) and 0xFFFF
                        push((r ushr 8) and 0xFF)
                        push(r and 0xFF)
                        PC = dst
                    }
                }
                0x60 -> {
                    val lo = pull()
                    PC = ((lo or (pull() shl 8)) + 1) and 0xFFFF
                }
                0x40 -> {
                    setP(pull())
                    val lo = pull()
                    PC = lo or (pull() shl 8)
                }
                0x00 -> { PC = (PC + 1) and 0xFFFF; doIrq(true) }

                // Branches
                0x10 -> { val off = fetch().toByte().toInt(); if ((NZ and 0x8000) == 0) { val dst = (PC + off) and 0xFFFF; cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0; PC = dst } }
                0x30 -> { val off = fetch().toByte().toInt(); if ((NZ and 0x8000) != 0) { val dst = (PC + off) and 0xFFFF; cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0; PC = dst } }
                0x50 -> { val off = fetch().toByte().toInt(); if (FV == 0) { val dst = (PC + off) and 0xFFFF; cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0; PC = dst } }
                0x70 -> { val off = fetch().toByte().toInt(); if (FV != 0) { val dst = (PC + off) and 0xFFFF; cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0; PC = dst } }
                0x90 -> { val off = fetch().toByte().toInt(); if (FC == 0) { val dst = (PC + off) and 0xFFFF; cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0; PC = dst } }
                0xB0 -> { val off = fetch().toByte().toInt(); if (FC != 0) { val dst = (PC + off) and 0xFFFF; cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0; PC = dst } }
                0xD0 -> { val off = fetch().toByte().toInt(); if ((NZ and 0xFF) != 0) { val dst = (PC + off) and 0xFFFF; cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0; PC = dst } }
                0xF0 -> {
                    val off = fetch().toByte().toInt()
                    if ((NZ and 0xFF) == 0) {
                        val dst = (PC + off) and 0xFFFF
                        cy += 1 + if (((dst xor PC) and 0xFF00) != 0) 1 else 0
                        PC = dst
                        // Exact TamaCube idle-loop fast-forward
                        if (dst == idlePc && idlePc != 0 &&
                            ramArr[0x2D].toInt() == 0 &&
                            (ID and 8) == 0 &&
                            ((ID and 4) != 0 || ((reg[R_INT_PEND0].toInt() or reg[R_INT_PEND1].toInt()) == 0)) &&
                            !batchEnd
                        ) {
                            val room = if (limit > used + cy) limit - used - cy else 0
                            val k = room / IDLE_LOOP_CYCLES
                            if (k > 0) {
                                val n4 = idleAdd[4]
                                val r4Cur = ramArr[idleZp + 4].toInt() and 0xFF
                                val last = (r4Cur + (k - 1) * n4) and 0xFF
                                val sum = last + n4
                                for (j in 0 until 4) {
                                    val rv = ramArr[idleZp + j].toInt() and 0xFF
                                    ramArr[idleZp + j] = ((rv + k * idleAdd[j]) and 0xFF).toByte()
                                }
                                ramArr[idleZp + 4] = (sum and 0xFF).toByte()
                                FC = if (sum > 0xFF) 1 else 0
                                FV = if (((last xor n4).inv() and (last xor sum) and 0x80) != 0) 1 else 0
                                ramArr[0x100 + S] = ((idleRet ushr 8) and 0xFF).toByte()
                                ramArr[0x100 + ((S - 1) and 0xFF)] = (idleRet and 0xFF).toByte()
                                used += k * IDLE_LOOP_CYCLES
                            }
                        }
                    }
                }

                else -> {
                    crashed = true
                    PC = pc0
                    batchEnd = true
                    continue
                }
            }

            used += cy + extra
        } while (used < limit && !batchEnd)

        a = A; x = X; y = Y; s = S; pc = PC
        fc = FC; fz = if ((NZ and 0xFF) == 0) 1 else 0; fn = (NZ ushr 15) and 1
        fi = (ID ushr 2) and 1; fd = (ID ushr 3) and 1; fv = FV
        cycles = cyc0 + used
        timersSync(cycles)
    }

    private fun runCycles(budget: Long) {
        val end = cycles + budget
        val deadlineNs = System.nanoTime() + 20_000_000L
        var checkCountdown = 64
        while (cycles < end && !crashed) {
            var next: Long
            if (sleeping) {
                if (wakeReq != 0) {
                    val ev = wakeReq and (reg[R_WAKE_EN].toInt() and 0xFF)
                    wakeReq = 0
                    if (ev != 0) {
                        reg[R_WAKE_FL] = ((reg[R_WAKE_FL].toInt() and 0xFF) or ev).toByte()
                        sleeping = false
                        continue
                    }
                }
                next = minOf(tblNext, end)
                if (cycles < next) cycles = next
                tsync = cycles
                while (tbhNext <= cycles) tbhNext += TBH_PERIOD
                while (fpNext <= cycles) fpNext += FP_PERIOD
                while (t2kNext <= cycles) t2kNext += T2K_PERIOD
                while (t8kNext <= cycles) t8kNext += T8K_PERIOD
                if (cycles >= tblNext) {
                    tblNext += TBL_PERIOD
                    fireIrq(13)
                }
                if (pendingIrq() == 0 || fi != 0) continue
                next = 0L // woken: run one instruction to enter ISR
            } else {
                wakeReq = 0
                if (cycles >= tbhNext) { tbhNext += TBH_PERIOD; fireIrq(12) }
                if (cycles >= tblNext) { tblNext += TBL_PERIOD; fireIrq(13) }
                if (cycles >= fpNext) { fpNext += FP_PERIOD; fireIrq(7) }
                if (cycles >= t2kNext) { t2kNext += T2K_PERIOD; fireIrq(3) }
                if (cycles >= t8kNext) { t8kNext += T8K_PERIOD; fireIrq(4) }
                next = end
                if (tbhNext < next) next = tbhNext
                if (tblNext < next) next = tblNext
                if (fpNext < next) next = fpNext
                if (t2kNext < next) next = t2kNext
                if (t8kNext < next) next = t8kNext
                val h = timersHorizon()
                if (h < next) next = h
            }
            runBatch(next)
            if (--checkCountdown <= 0) {
                checkCountdown = 64
                if (System.nanoTime() >= deadlineNs) break
            }
        }
    }

    // ---- Rendering (48x31 4-shade LCD + SVG 10 icons + Friends scalloped heart backdrop into 288x288 ARGB8888) ----

    private fun renderFrame(outPixels: IntArray) {
        if (outPixels.size < panelWidth * panelHeight) return
        val pal = paletteShades
        val bg = pal[0]
        val ink = pal[3]
        val ghost = pal[1]
        outPixels.fill(bg, 0, panelWidth * panelHeight)

        // 1. Layer Tamagotchi Friends pastel scalloped-heart icon backdrop beneath the top & bottom icon strips
        if (isFriends) {
            val bgOverlay = T7SvgOverlay.friendsBgArgb
            if (bgOverlay != null && bgOverlay.size >= panelWidth * panelHeight) {
                // Top scalloped strip (y = 0..64) and bottom scalloped strip (y = 223..287) — center stays 100% open
                val topEnd = 65 * panelWidth
                for (p in 0 until topEnd) {
                    val fg = bgOverlay[p]
                    if ((fg ushr 24) != 0) outPixels[p] = T7SvgOverlay.blendOver(outPixels[p], fg)
                }
                val botStart = 223 * panelWidth
                val totalPx = panelWidth * panelHeight
                for (p in botStart until totalPx) {
                    val fg = bgOverlay[p]
                    if ((fg ushr 24) != 0) outPixels[p] = T7SvgOverlay.blendOver(outPixels[p], fg)
                }
            }
        }

        // 2. 48x31 dot matrix at 6x5 integer scale -> 288x155 centered at y=66 (cleanly inside open window y=62..226)
        val matTop = 66
        for (y in 0 until 31) {
            val rowOff = LCD_ROW[y]
            val pyBase = matTop + y * 5
            var x = 0
            var r = rowOff
            while (x < 48) {
                val d = dram[r++].toInt() and 0xFF
                for (k in 0 until 4) {
                    val shade = (d ushr (6 - k * 2)) and 3
                    if (shade == 0) continue
                    val col = pal[shade]
                    val pxBase = (x + k) * 6
                    for (dy in 0 until 5) {
                        val o = (pyBase + dy) * panelWidth + pxBase
                        outPixels[o] = col
                        outPixels[o + 1] = col
                        outPixels[o + 2] = col
                        outPixels[o + 3] = col
                        outPixels[o + 4] = col
                        outPixels[o + 5] = col
                    }
                }
                x += 4
            }
        }

        // 3. 10 icons (TamaCube tg_icons exact DRAM mapping: byte 4 bit 0..1 downward)
        val svgIcons = if (isFriends) T7SvgOverlay.friendsIconAlphas else T7SvgOverlay.tamaGoIconAlphas
        var ia = 4
        var ib = 0
        for (i in 0 until 10) {
            val shade = ((dram[ia].toInt() and 0xFF) ushr ib) and 3
            ib -= 2
            if (ib < 0) { ib = 6; ia++ }
            val slot = i % 5
            if (svgIcons != null && i < svgIcons.size) {
                val alphaMap = svgIcons[i]
                val cell = T7SvgOverlay.ICON_CELL
                val ix = (slot * panelWidth) / 5
                val iy = if (i < 5) 4 else (panelHeight - cell - 2)
                // Active icons render crisp LCD ink scaled by 2-bit LCD shade; inactive icons render authentic subtle glass ghost
                val drawColor = if (shade != 0) pal[shade] else ink
                val opacityScale = if (shade != 0) 255 else (if (isFriends) 36 else 44)
                for (gy in 0 until cell) {
                    val dstY = iy + gy
                    if (dstY < 0 || dstY >= panelHeight) continue
                    val srcRow = gy * cell
                    val dstRow = dstY * panelWidth + ix
                    for (gx in 0 until cell) {
                        val dstX = ix + gx
                        if (dstX < 0 || dstX >= panelWidth) continue
                        val aRaw = alphaMap[srcRow + gx].toInt() and 0xFF
                        if (aRaw == 0) continue
                        val a = if (opacityScale == 255) aRaw else (aRaw * opacityScale + 127) / 255
                        if (a > 0) {
                            outPixels[dstRow + gx] = T7SvgOverlay.blendInk(outPixels[dstRow + gx], drawColor, a)
                        }
                    }
                }
            } else {
                // Pure JVM unit-test fallback (3x scaled 12x12 built-in glyphs)
                val col = if (shade != 0) ink else ghost
                val ix = 10 + slot * 58
                val iy = if (i < 5) 12 else 240
                val glyph = ICON_GLYPHS[i]
                for (gy in 0 until 12) {
                    val line = glyph[gy]
                    for (gx in 0 until 12) {
                        if (line[gx] == '#') {
                            for (sy in 0 until 3) {
                                val o = (iy + gy * 3 + sy) * panelWidth + ix + gx * 3
                                outPixels[o] = col
                                outPixels[o + 1] = col
                                outPixels[o + 2] = col
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- Input (TamaCube press+release edge wake + 120 ms tap hold) ----

    private fun updateButtons(btnMask: Int) {
        val raw = btnMask and 7
        var eff = 0
        for (bit in 0 until 3) {
            val m = 1 shl bit
            val down = (raw and m) != 0
            val wasDown = (prevRawBtnMask and m) != 0
            if (down && !wasDown) btnHoldFrames[bit] = KEY_HOLD_FRAMES
            if (down) {
                eff = eff or m
                if (btnHoldFrames[bit] > 0) btnHoldFrames[bit]--
            } else if (btnHoldFrames[bit] > 0) {
                eff = eff or m
                btnHoldFrames[bit]--
            }
        }
        prevRawBtnMask = raw
        if ((eff xor keys) != 0) {
            // Wake on BOTH press and release (exact TamaCube tg_set_keys fix for Friends!)
            wakeReq = wakeReq or 1
            keyActCycles = TG_CLOCK_HZ
        }
        keys = eff
    }

    // ---- KotlinColorCore Implementation ----

    override val supportsLockstepSlices: Boolean = true
    override val needsFineLockstepSlices: Boolean
        get() = linkOn && linkPeer != null

    override fun reset() {
        ram.fill(0)
        dram.fill(0)
        reg.fill(0)
        bank = 0
        a = 0; x = 0; y = 0; s = 0xFD
        fc = 0; fz = 0; fi = 1; fd = 0; fv = 0; fn = 0
        eeState = EE_OFF; eeOutput = 1; eeLastClk = 0; eeLastData = 0
        eeBits = 0; eeRd = 0; eeAddr = 0; eeAddrBytes = 0
        spiCs = false; spiPhase = 0; spiAddr = 0; spiRxHead = 0; spiRxTail = 0
        crashed = false
        cycles = 0L; tsync = 0L
        t0 = 0; t0pre = 0; t1 = 0; t1pre = 0; t1Acc = 0L
        nmiPending = false; sleeping = false; wakeReq = 0; batchEnd = false
        tbhNext = TBH_PERIOD
        tblNext = TBL_PERIOD
        fpNext = FP_PERIOD
        t2kNext = T2K_PERIOD
        t8kNext = T8K_PERIOD
        keys = 0; prevRawBtnMask = 0; btnHoldFrames.fill(0); keyActCycles = 0L
        pendingTones.clear(); readyTones.clear()
        toneOn = false; toneHz = 0f; lastSoundWrite = 0L; lastSoundPeriod = 0L
        synthActive = false; synthHz = 0.0; synthPhase = 0.0; synthEnv = 0.0; synthTimeSec = 0.0
        pendingPcm = null
        linkTxSeen = false
        synchronized(linkRxLock) {
            linkRxPkts.clear()
            linkRxBytes.clear()
        }
        linkRxPendingPkt = null
        pc = romAt(fixedBase + 0x3FFC) or (romAt(fixedBase + 0x3FFD) shl 8)
    }

    private var sliceBtnUpdated: Boolean = false

    override fun beginSlicedFrame() {
        sliceBtnUpdated = false
    }

    override fun stepTimeSlice(
        sliceSecs: Double,
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean
    ) {
        if (!sliceBtnUpdated) {
            updateButtons(btnMask)
            sliceBtnUpdated = true
        }
        val mult = rtcMult.coerceIn(1, 4)
        val sliceCycles = (TG_CLOCK_HZ.toDouble() * sliceSecs * mult.toDouble()).toLong().coerceAtLeast(256L)
        if (keyActCycles > 0L) {
            keyActCycles = (keyActCycles - sliceCycles).coerceAtLeast(0L)
        }
        runCycles(sliceCycles)
    }

    override fun finishSlicedFrame(wallRelSec: Double, outPixels: IntArray): ByteArray {
        tryApplyPendingClockSync()
        renderFrame(outPixels)
        pendingPcm = renderAudioPcm(OUT_AUDIO_RATE / 60)
        return ByteArray(0)
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        updateButtons(btnMask)
        val mult = rtcMult.coerceIn(1, 4)
        val frameCycles = (TG_CLOCK_HZ / 60L) * mult.toLong()
        if (keyActCycles > 0L) {
            keyActCycles = (keyActCycles - frameCycles).coerceAtLeast(0L)
        }
        runCycles(frameCycles)
        tryApplyPendingClockSync()
        renderFrame(outPixels)
        pendingPcm = renderAudioPcm(OUT_AUDIO_RATE / 60)
        return ByteArray(0)
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int>? {
        val out = pendingPcm ?: return null
        pendingPcm = null
        return out to OUT_AUDIO_RATE
    }

    private fun writeClockRam(month: Int, day: Int, hour24: Int, minute: Int, second: Int) {
        // Exact TamaNest main/classic_game.c:1091-1112 T7 calendar & time RAM layout:
        // $0304 = month (1..12), $0305 = day (1..31), $0306 = hour (0..23), $0307 = minute (0..59),
        // $0136 (Friends) / $0396 (Tama-Go) = second (0..59)
        ram[0x0304] = month.coerceIn(1, 12).toByte()
        ram[0x0305] = day.coerceIn(1, 31).toByte()
        ram[0x0306] = (((hour24 % 24) + 24) % 24).toByte()
        ram[0x0307] = (((minute % 60) + 60) % 60).toByte()
        val secAddr = if (isFriends) 0x0136 else 0x0396
        ram[secAddr] = (((second % 60) + 60) % 60).toByte()
    }

    private fun isClockRamInitialized(): Boolean {
        val mo = ram[0x0304].toInt() and 0xFF
        val dy = ram[0x0305].toInt() and 0xFF
        val hr = ram[0x0306].toInt() and 0xFF
        val mn = ram[0x0307].toInt() and 0xFF
        // $0306 == 0xFF means fresh boot clock-setup prompt before user/firmware initialized time
        return hr != 0xFF && mo in 1..12 && dy in 1..31 && hr in 0..23 && mn in 0..59
    }

    private fun tryApplyPendingClockSync() {
        if (!pendingClockSync) return
        // Wait until cold-boot RAM clear finishes and firmware initializes calendar RAM
        if (cycles < TG_CLOCK_HZ / 4L) return
        if (!isClockRamInitialized()) return
        val elapsedSec = ((System.currentTimeMillis() - pendClockSetMs).coerceAtLeast(0L) / 1000L).toInt()
        val totalSec = pendClockHour * 3600 + pendClockMinute * 60 + pendClockSecond + elapsedSec
        val hr = (totalSec / 3600) % 24
        val mn = (totalSec / 60) % 60
        val sc = totalSec % 60
        writeClockRam(pendClockMonth, pendClockDay, hr, mn, sc)
        pendingClockSync = false
    }

    override fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {
        pendClockMonth = month.coerceIn(1, 12)
        pendClockDay = day.coerceIn(1, 31)
        pendClockHour = ((hour24 % 24) + 24) % 24
        pendClockMinute = ((minute % 60) + 60) % 60
        pendClockSecond = ((second % 60) + 60) % 60
        pendClockSetMs = System.currentTimeMillis()
        if (cycles >= TG_CLOCK_HZ / 4L && isClockRamInitialized()) {
            writeClockRam(pendClockMonth, pendClockDay, pendClockHour, pendClockMinute, pendClockSecond)
            pendingClockSync = false
        } else {
            // Also write immediately if already booted or for direct unit tests, while keeping deferred post-boot sync armed
            if (cycles > 0L) {
                writeClockRam(pendClockMonth, pendClockDay, pendClockHour, pendClockMinute, pendClockSecond)
            }
            pendingClockSync = true
        }
    }

    override fun attachVdp(vdpBytes: ByteArray?): Boolean {
        if (isFriends) return false
        figureBytes = vdpBytes?.takeIf { it.isNotEmpty() }?.copyOf()
        spiPhase = 0
        spiAddr = 0
        spiRxHead = 0
        spiRxTail = 0
        wakeReq = wakeReq or 2
        return true
    }

    override fun hasVdpAttached(): Boolean = figureBytes != null

    /** Exact TamaCube `tamago.cpp:389` Gotchi Figure binary header check (`xx AA 55`). */
    fun hasValidFigureHeader(bytes: ByteArray?): Boolean =
        bytes != null && bytes.size >= 0x40 &&
            (bytes[1].toInt() and 0xFF) == 0xAA &&
            (bytes[2].toInt() and 0xFF) == 0x55

    override fun setLinkPeer(peer: KotlinColorCore?) {
        linkPeer = peer
        linkOn = peer != null
        linkTxSeen = false
        synchronized(linkRxLock) {
            linkRxPkts.clear()
            linkRxBytes.clear()
        }
        linkRxPendingPkt = null
    }

    override fun receiveNfcPayload(data: ByteArray) {
        if (data.isEmpty()) return
        synchronized(linkRxLock) {
            if (!isFriends && data[0] == LINK_TAG_TAMAGO_PKT && data.size >= 33) {
                if (linkRxPkts.size < 8) {
                    linkRxPkts.addLast(data.copyOfRange(1, 33))
                }
            } else if (isFriends) {
                val start = if (data[0] == LINK_TAG_FRIENDS_BYTE) 1 else 0
                for (i in start until data.size) {
                    if (linkRxBytes.size < 128) {
                        linkRxBytes.addLast(data[i].toInt() and 0xFF)
                    }
                }
            }
        }
    }

    override fun exportStateBytes(): ByteArray? = runCatching {
        val baos = ByteArrayOutputStream(8192)
        val out = DataOutputStream(baos)
        out.write(STATE_MAGIC_V2)
        out.writeBoolean(isFriends)
        out.writeInt(a); out.writeInt(x); out.writeInt(y); out.writeInt(s); out.writeInt(pc)
        out.writeInt(fc); out.writeInt(fz); out.writeInt(fi); out.writeInt(fd); out.writeInt(fv); out.writeInt(fn)
        out.write(ram)
        out.write(dram)
        out.write(reg)
        out.write(eeprom)
        out.writeInt(bank)
        out.writeLong(cycles); out.writeLong(tsync)
        out.writeInt(t0); out.writeInt(t0pre); out.writeInt(t1); out.writeInt(t1pre); out.writeLong(t1Acc)
        out.writeLong(tbhNext); out.writeLong(tblNext); out.writeLong(fpNext); out.writeLong(t2kNext); out.writeLong(t8kNext)
        out.writeBoolean(nmiPending); out.writeBoolean(sleeping); out.writeInt(wakeReq)
        out.writeInt(eeState); out.writeInt(eeLastClk); out.writeInt(eeLastData)
        out.writeInt(eeBits); out.writeInt(eeRd); out.writeInt(eeAddr); out.writeInt(eeAddrBytes); out.writeInt(eeOutput)
        out.flush()
        baos.toByteArray()
    }.getOrNull()

    override fun importStateBytes(stateBytes: ByteArray): Boolean = runCatching {
        if (stateBytes.size < 8) return false
        val magic = stateBytes.copyOfRange(0, 8)
        if (magic.contentEquals(STATE_MAGIC_V2)) {
            val inp = DataInputStream(ByteArrayInputStream(stateBytes, 8, stateBytes.size - 8))
            if (inp.readBoolean() != isFriends) return false
            a = inp.readInt(); x = inp.readInt(); y = inp.readInt(); s = inp.readInt(); pc = inp.readInt()
            fc = inp.readInt(); fz = inp.readInt(); fi = inp.readInt(); fd = inp.readInt(); fv = inp.readInt(); fn = inp.readInt()
            inp.readFully(ram)
            inp.readFully(dram)
            inp.readFully(reg)
            inp.readFully(eeprom)
            bank = inp.readInt().coerceIn(0, bankCount - 1)
            cycles = inp.readLong(); tsync = inp.readLong()
            t0 = inp.readInt(); t0pre = inp.readInt(); t1 = inp.readInt(); t1pre = inp.readInt(); t1Acc = inp.readLong()
            tbhNext = inp.readLong(); tblNext = inp.readLong(); fpNext = inp.readLong(); t2kNext = inp.readLong(); t8kNext = inp.readLong()
            nmiPending = inp.readBoolean(); sleeping = inp.readBoolean(); wakeReq = inp.readInt()
            eeState = inp.readInt(); eeLastClk = inp.readInt(); eeLastData = inp.readInt()
            eeBits = inp.readInt(); eeRd = inp.readInt(); eeAddr = inp.readInt(); eeAddrBytes = inp.readInt(); eeOutput = inp.readInt()
            // Unstick Friends CONNECT state if saved mid-byte
            if (isFriends && (ram[0x169].toInt() and 3) != 0) ram[0x169] = 0x10
            crashed = false
            pendingTones.clear(); readyTones.clear()
            toneOn = false; synthActive = false; synthEnv = 0.0
            synthTimeSec = toySeconds(cycles)
            prevRawBtnMask = 0; btnHoldFrames.fill(0); keyActCycles = 0L
            return true
        }
        // Backward compatibility with legacy v1 save states: recover EEPROM & RAM cleanly
        if (magic.contentEquals(STATE_MAGIC_V1)) {
            val inp = DataInputStream(ByteArrayInputStream(stateBytes, 8, stateBytes.size - 8))
            if (inp.readBoolean() != isFriends) return false
            // Skip legacy CPU regs and load EEPROM so player's pet progress is preserved on boot
            repeat(6) { inp.readInt() }
            inp.skipBytes(0x600 + 0x200 + 0x100)
            inp.readFully(eeprom, 0, eeprom.size)
            eepromDirty = true
            reset()
            return true
        }
        false
    }.getOrDefault(false)

    override fun flushSave(savPath: String?): Boolean {
        val targetPath = savPath?.takeIf { it.isNotBlank() } ?: defaultSavPath ?: return false
        if (!eepromDirty && File(targetPath).isFile) return true
        return runCatching {
            val target = File(targetPath)
            target.parentFile?.mkdirs()
            val tmp = File("${target.absolutePath}.tmp")
            tmp.writeBytes(eeprom)
            if (!tmp.renameTo(target)) {
                target.writeBytes(eeprom)
                tmp.delete()
            }
            eepromDirty = false
            true
        }.getOrDefault(false)
    }

    override fun destroy() {
        setLinkPeer(null)
        flushSave(null)
    }
}
