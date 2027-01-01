package com.brickemupy.android.cores.pix

import com.brickemupy.android.cores.KotlinColorCore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.CRC32

/**
 * Pure Kotlin (ART) port of `maragotchi/tamacube/firmware/pix/pc_core/`
 * (`pix_machine.c`, `pix_hw.c`, `pix_ppu.c`, `pix_audio.c`, `arm_core.c`) for
 * **Tamagotchi Pix (Wave 2 / v3)** and **Tamagotchi Pix Party** on Sonix SNC7320A.
 *
 * - 128x128 ARGB8888 output from [PixPpu]
 * - 44.1 kHz PCM audio from Timer 6 PWM channel 1 ([PixAudio])
 * - Live PCF8563 RTC synced to Android wall clock (supports sleep/wake alarms & timers)
 * - Full camera capture + scaler + JPEG encoder/decoder pipeline (with synthetic color pattern feed)
 * - Compact dirty-sector `.sav` flash overlay persistence & complete snapshot save states (`PXTC0001`)
 */
class PixMachineCore private constructor(
    flashBytes: ByteArray,
    private val defaultSavPath: String?
) : KotlinColorCore {

    companion object {
        const val PIX_W = 128
        const val PIX_H = 128
        private const val PIX_CAM_W = 320
        private const val PIX_CAM_H = 240
        private const val CAM_BYTES = PIX_CAM_W * PIX_CAM_H * 2
        private const val CAM_LINES = 240
        private const val CAM_FPS = 15
        private const val FPS = 75
        private const val PIX_TICKS_PER_SECOND: Long = 1L shl 22 // 4,194,304
        private const val PIX_FRAME_TICKS: Long = 55924L
        private const val AUDIO_RATE = 44_100

        // Known TamaCube Pix ROM CRC-32 IDs (CRC-32 of flash 0x1000..0x20FFF)
        const val PIX_ROM_ID_PARTY = 0x58DB_BBD0
        const val PIX_ROM_ID_V3 = 0x8145_0A54
        private const val IDLE_LOOP_PARTY = 0x6258
        private const val IDLE_LOOP_V3 = 0x6338
        private const val DELETED_PARTY = 0x3000_12E8
        private const val DELETED_V3 = 0x3000_11E4

        private const val DISP = 0x4005_0000
        private const val FLASHCTL = 0x4002_2000
        private const val CAP = 0x4002_5000
        private const val SC = 0x4002_6000
        private const val ENC = 0x4002_7000
        private const val JDEC = 0x4002_8000
        private const val ADC = 0x4003_A000

        private val SAV_MAGIC = "PXSV0001".encodeToByteArray()
        private val STATE_MAGIC = "PXTC0001".encodeToByteArray()

        // JPEG ZigZag & Huffman tables (T.81 Annex K.3, exact pix_hw.c)
        private val ZIGZAG = intArrayOf(
            0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5,
            12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
            35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
            58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63
        )
        private val HUFF_DC0 = intArrayOf(
            0x20000, 0x30002, 0x30003, 0x30004, 0x30005, 0x30006,
            0x4000e, 0x5001e, 0x6003e, 0x7007e, 0x800fe, 0x901fe
        )
        private val HUFF_DC1 = intArrayOf(
            0x20000, 0x20001, 0x20002, 0x30006, 0x4000e, 0x5001e,
            0x6003e, 0x7007e, 0x800fe, 0x901fe, 0xa03fe, 0xb07fe
        )
        private val HB_DC0 = intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0)
        private val HB_DC1 = intArrayOf(0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0)
        private val HB_AC0 = intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d)
        private val HB_AC1 = intArrayOf(0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77)
        private val HV_DC = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
        private val HV_AC0 = intArrayOf(
            0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
            0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0,
            0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
            0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
            0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
            0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
            0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
            0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5,
            0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
            0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
            0xf9, 0xfa
        )
        private val HV_AC1 = intArrayOf(
            0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
            0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0,
            0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26,
            0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
            0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
            0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
            0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5,
            0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3,
            0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda,
            0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
            0xf9, 0xfa
        )
        private val HUFF_AC0: IntArray by lazy { buildEncTable(HB_AC0, HV_AC0) }
        private val HUFF_AC1: IntArray by lazy { buildEncTable(HB_AC1, HV_AC1) }

        private fun buildEncTable(bits: IntArray, vals: IntArray): IntArray {
            val out = IntArray(256)
            var code = 0
            var k = 0
            for (len in 1..16) {
                val n = bits[len - 1]
                for (i in 0 until n) {
                    val sym = vals[k++]
                    out[sym] = (len shl 16) or code
                    code++
                }
                code = code shl 1
            }
            return out
        }

        private class HuffDec(bits: IntArray, val vals: IntArray) {
            val mincode = IntArray(17)
            val maxcode = IntArray(17) { -1 }
            val valptr = IntArray(17)
            init {
                var code = 0
                var k = 0
                for (len in 1..16) {
                    val n = bits[len - 1]
                    if (n > 0) {
                        valptr[len] = k
                        mincode[len] = code
                        code += n
                        k += n
                        maxcode[len] = code - 1
                    }
                    code = code shl 1
                }
            }
        }

        private val HDEC: Array<HuffDec> by lazy {
            arrayOf(
                HuffDec(HB_DC0, HV_DC),
                HuffDec(HB_AC0, HV_AC0),
                HuffDec(HB_DC1, HV_DC),
                HuffDec(HB_AC1, HV_AC1)
            )
        }

        fun create(romPath: String, savPath: String): PixMachineCore? {
            val f = File(romPath)
            if (!f.isFile || f.length() < 0x20_000L) return null
            val raw = runCatching { f.readBytes() }.getOrNull() ?: return null
            // Reject GeneralPlus Wave 1 Pix dumps ("PGps") cleanly
            if (raw.size >= 4 && raw[0] == 'P'.code.toByte() && raw[1] == 'G'.code.toByte() &&
                raw[2] == 'p'.code.toByte() && raw[3] == 's'.code.toByte()
            ) {
                return null
            }
            val flash = ByteArray(PixMemory.PIX_FLASH_BYTES) { 0xFF.toByte() }
            raw.copyInto(flash, 0, 0, minOf(raw.size, flash.size))
            val core = PixMachineCore(flash, savPath.takeIf { it.isNotBlank() })
            core.loadFlashOverlay(savPath)
            core.reset()
            return core
        }
    }

    override val panelWidth: Int = PIX_W
    override val panelHeight: Int = PIX_H
    override val coreTag: String = "tamacube-pix"

    private val mem = PixMemory(flashBytes)
    private val ioMap = HashMap<Int, Int>(512)
    private val audio = PixAudio(AUDIO_RATE)
    private val cpu = PixArmCpu(mem, ::mmioRead, ::mmioWrite)
    private val ppu = PixPpu(mem, ::ioGet)

    val romId: Int = computeRomId(flashBytes)

    // Machine state
    private var powerOn = true
    private var clockTicks: Long = 0L
    private var downButtons = 0
    private var shutterHeld = false
    private var shutterDialHeld = false
    private var prevShutterRaw = false
    private var shutterHoldFrames = 0
    private var dispBlank = false
    private var frameAccum = 0.0
    private val adcLevel = IntArray(8) { 0x3FF }

    // PCF8563 RTC
    private val rtcRegs = ByteArray(16)
    private var rtcPtr = 0
    private var rtcFirst = false
    private var rtcSetting = false
    private var rtcOffset: Long = 0L
    private var rtcHasTimerFrom = false
    private var rtcTimerFrom: Long = 0L
    private var rtcHasAlarmChecked = false
    private var rtcAlarmChecked: Long = 0L

    // GC0308 Camera Sensor + live Android Camera2 YUYV feed (fallback to synthetic color pattern)
    private val sensorRegs = ByteArray(256)
    private var sensorPtr = 0
    private var sensorFirst = false
    private val syntheticCamera: ByteArray by lazy { buildSyntheticCameraYuyv() }
    private val liveCameraLock = Any()
    private val liveCameraBuf = ByteArray(CAM_BYTES)
    @Volatile
    private var hasLiveCameraFrame = false
    @Volatile
    private var cameraActiveRecentFrames = 0

    // I2C controllers (0 = sensor 0x21, 1 = RTC 0x51, 2 = unused)
    private class I2cBus {
        var ctrl = 0; var stat = 0; var rx = 0; var dev = -1; var phase = 0
    }
    private val i2c = Array(3) { I2cBus() }

    // LCD Panel (ILI9163/ST7735 command/data + 0x2E pixel readback)
    private var panelCmd = 0
    private var panelNargs = 0
    private val panelArgs = IntArray(16)
    private var panelX0 = 0; private var panelX1 = 127; private var panelY0 = 0; private var panelY1 = 127
    private var panelX = 0; private var panelY = 0
    private var panelHasHalf = false
    private var panelRd = false
    private var panelRdK = 0; private var panelRdX = 0; private var panelRdY = 0
    private var panelRowY = -1
    private val panelRow565 = IntArray(PIX_W)

    // Timers 0..7
    private class PixTimer { var running = false; var base = 0L; var t0 = 0L }
    private val timers = Array(8) { PixTimer() }

    // Camera capture (0x40025000)
    private var capPtr = 0
    private var capLine = 0
    private var capHasStarted = false
    private var capStarted = 0L
    private var capHasFrameAt = false
    private var capFrameAt = 0L

    // Scaler (0x40026000)
    private val scInp = ByteArray(CAM_BYTES)
    private var scInpLen = 0
    private var scOutLine = 0
    private var scPending = false
    private var scPendDst = 0
    private var scPendN = 0
    private var scM3In = false; private var scM3Out = false
    private var scM3Src = 0; private var scM3SrcN = 0; private var scM3Dst = 0; private var scM3DstN = 0

    // JPEG Encoder (0x40027000)
    private val encTable = IntArray(128)
    private var encTpos = 0
    private val encDc = IntArray(3)
    private var encBits = 0; private var encNbits = 0
    private val encFifo = ByteArray(4096)
    private var encFifoPos = 0; private var encFifoLen = 0
    private var encInp = false; private var encInAddr = 0; private var encInLen = 0; private var encPos = 0
    private var encOut = false; private var encOutAddr = 0; private var encOutLen = 0; private var encWritten = 0
    private var encFinished = false; private var encDone = false

    // JPEG Decoder (0x40028000)
    private val jdTable = IntArray(128)
    private var jdTpos = 0
    private val jdBuf = ByteArray(16384)
    private var jdBp = 0; private var jdBlen = 0; private var jdCur = 0; private var jdNb = 0
    private val jdDc = IntArray(3)
    private var jdMarker = false; private var jdInp = false; private var jdInAddr = 0; private var jdInLen = 0
    private var jdOut = false; private var jdOutAddr = 0; private var jdOutLen = 0; private var jdMx = 0
    private var jdDone = false; private var jdError = false

    private var pendingPcm: ShortArray? = null
    private val pcmScratch = ShortArray(2048)

    private fun computeRomId(flash: ByteArray): Int {
        val crc = CRC32()
        val end = minOf(0x21000, flash.size)
        if (end > 0x1000) crc.update(flash, 0x1000, end - 0x1000)
        return crc.value.toInt()
    }

    private fun buildSyntheticCameraYuyv(): ByteArray {
        val out = ByteArray(CAM_BYTES)
        // Gentle pastel sky/grass/rainbow gradient so Pix camera & cooking color-detection work cleanly
        for (y in 0 until PIX_CAM_H) {
            for (x in 0 until PIX_CAM_W step 2) {
                val r = ((x * 255) / PIX_CAM_W).coerceIn(0, 255)
                val g = (((PIX_CAM_H - 1 - y) * 255) / PIX_CAM_H).coerceIn(0, 255)
                val b = (((x + y) * 180) / (PIX_CAM_W + PIX_CAM_H)).coerceIn(0, 255)
                val yy = ((77 * r + 150 * g + 29 * b + 128) shr 8).coerceIn(0, 255)
                val cb = (128 + ((144 * (b - yy)) shr 8)).coerceIn(0, 255)
                val cr = (128 + ((183 * (r - yy)) shr 8)).coerceIn(0, 255)
                val o = (y * PIX_CAM_W + x) * 2
                out[o] = yy.toByte(); out[o + 1] = cb.toByte()
                out[o + 2] = yy.toByte(); out[o + 3] = cr.toByte()
            }
        }
        return out
    }

    // ---- IO Register Backing Store ----

    private fun ioGet(a: Int): Int = ioMap[a] ?: 0
    private fun ioSet(a: Int, v: Int) {
        if (v == 0) ioMap.remove(a) else ioMap[a] = v
    }

    private fun cpuHz(): Long {
        val rvr = cpu.stRvr.toLong() and 0xFFFFFFL
        return if (rvr != 0L) (rvr + 1L) * 1000L else 96_000_000L
    }

    // ---- PCF8563 RTC ----

    private fun floorDiv(a: Long, b: Long): Long = Math.floorDiv(a, b)
    private fun bcd(n: Int): Int = ((n / 10) shl 4) or (n % 10)
    private fun unbcd(v: Int): Int = ((v ushr 4) * 10) + (v and 15)

    private fun rtcTime(): Long = clockTicks + rtcOffset

    private fun civilFromSecs(secs: Long): IntArray {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = secs * 1000L
        val y = cal.get(Calendar.YEAR)
        val mon = cal.get(Calendar.MONTH) + 1
        val mday = cal.get(Calendar.DAY_OF_MONTH)
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        val s = cal.get(Calendar.SECOND)
        val dowSun0 = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY).coerceIn(0, 6)
        return intArrayOf(y, mon, mday, h, m, s, dowSun0)
    }

    private fun secsFromCivil(y: Int, mon: Int, day: Int, h: Int, m: Int, s: Int): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.set(y, (mon - 1).coerceIn(0, 11), day.coerceIn(1, 31), h.coerceIn(0, 23), m.coerceIn(0, 59), s.coerceIn(0, 59))
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis / 1000L
    }

    private fun rtcTimerUpdate() {
        if (!rtcHasTimerFrom) return
        val r0e = rtcRegs[0x0E].toInt() and 0xFF
        val r0f = rtcRegs[0x0F].toInt() and 0xFF
        if ((r0e and 0x80) == 0 || r0f == 0) return
        val per = when (r0e and 3) {
            0 -> PIX_TICKS_PER_SECOND / 4096L
            1 -> PIX_TICKS_PER_SECOND / 64L
            2 -> PIX_TICKS_PER_SECOND
            else -> 60L * PIX_TICKS_PER_SECOND
        }
        val period = r0f.toLong() * per
        val d = clockTicks - rtcTimerFrom
        if (d >= period && period > 0L) {
            rtcRegs[1] = ((rtcRegs[1].toInt() and 0xFF) or 0x04).toByte()
            rtcTimerFrom += period * (d / period)
        }
    }

    private fun rtcAlarmUpdate() {
        val t = rtcTime()
        val minute = floorDiv(t, 60L * PIX_TICKS_PER_SECOND)
        if (rtcHasAlarmChecked && minute == rtcAlarmChecked) return
        rtcHasAlarmChecked = true
        rtcAlarmChecked = minute
        val c = civilFromSecs(floorDiv(t, PIX_TICKS_PER_SECOND))
        val now = intArrayOf(bcd(c[4]), bcd(c[3]), bcd(c[2]), c[6])
        var used = false
        var all = true
        for (i in 0 until 4) {
            val reg = rtcRegs[9 + i].toInt() and 0xFF
            if ((reg and 0x80) == 0) {
                used = true
                if ((reg and 0x7F) != now[i]) all = false
            }
        }
        if (used && all) rtcRegs[1] = ((rtcRegs[1].toInt() and 0xFF) or 0x08).toByte()
    }

    private fun rtcInterruptPending(): Boolean {
        rtcTimerUpdate()
        rtcAlarmUpdate()
        val f = rtcRegs[1].toInt() and 0xFF
        return ((f and 0x04) != 0 && (f and 0x01) != 0) || ((f and 0x08) != 0 && (f and 0x02) != 0)
    }

    private fun rtcStart(reading: Boolean) {
        rtcFirst = !reading
        rtcTimerUpdate()
        rtcAlarmUpdate()
        if (reading) {
            val c = civilFromSecs(floorDiv(rtcTime(), PIX_TICKS_PER_SECOND))
            rtcRegs[2] = bcd(c[5]).toByte()
            rtcRegs[3] = bcd(c[4]).toByte()
            rtcRegs[4] = bcd(c[3]).toByte()
            rtcRegs[5] = bcd(c[2]).toByte()
            rtcRegs[6] = c[6].toByte()
            rtcRegs[7] = bcd(c[1]).toByte()
            rtcRegs[8] = bcd(c[0] % 100).toByte()
        }
    }

    private fun rtcWrite(b: Int): Boolean {
        if (rtcFirst) {
            rtcPtr = b and 15
            rtcFirst = false
            return true
        }
        rtcRegs[rtcPtr] = (b and 0xFF).toByte()
        if (rtcPtr == 0x0E || rtcPtr == 0x0F) {
            rtcHasTimerFrom = true
            rtcTimerFrom = clockTicks
        }
        if (rtcPtr in 2..8) rtcSetting = true
        rtcPtr = (rtcPtr + 1) and 15
        return true
    }

    private fun rtcRead(): Int {
        val b = rtcRegs[rtcPtr].toInt() and 0xFF
        rtcPtr = (rtcPtr + 1) and 15
        return b
    }

    private fun rtcStop() {
        if (!rtcSetting) return
        rtcSetting = false
        val mon = unbcd(rtcRegs[7].toInt() and 0x1F)
        if (mon !in 1..12) return
        val secs = secsFromCivil(
            2000 + unbcd(rtcRegs[8].toInt() and 0xFF),
            mon,
            unbcd(rtcRegs[5].toInt() and 0x3F),
            unbcd(rtcRegs[4].toInt() and 0x3F),
            unbcd(rtcRegs[3].toInt() and 0x7F),
            unbcd(rtcRegs[2].toInt() and 0x7F)
        )
        rtcOffset = secs * PIX_TICKS_PER_SECOND - clockTicks
        rtcHasAlarmChecked = false
    }

    // ---- I2C ----

    private fun i2cRead(n: Int, a: Int): Int {
        val b = i2c[n]
        return when (a and 0xFFC) {
            0 -> b.ctrl
            4 -> b.stat
            0xC -> b.rx
            else -> ioGet(a)
        }
    }

    private fun i2cWrite(n: Int, a: Int, v: Int) {
        val b = i2c[n]
        when (a and 0xFFC) {
            0 -> {
                b.ctrl = v and 0x36.inv()
                if ((v and 0x20) != 0) { b.phase = 1; b.stat = 0x30 }
                if ((v and 0x06) != 0 && b.phase == 3) {
                    b.rx = when (b.dev) {
                        1 -> rtcRead()
                        0 -> {
                            val res = if (sensorPtr == 0) 0x9B else sensorRegs[sensorPtr].toInt() and 0xFF
                            sensorPtr = (sensorPtr + 1) and 0xFF
                            res
                        }
                        else -> 0xFF
                    }
                    b.stat = 0x21
                }
                if ((v and 0x10) != 0) {
                    if (b.dev == 1) rtcStop()
                    b.dev = -1; b.phase = 0; b.stat = 0x08
                }
            }
            8 -> {
                if (b.phase == 1) {
                    val addr7 = (v ushr 1) and 0x7F
                    b.dev = when {
                        n == 0 && addr7 == 0x21 -> 0
                        n == 1 && addr7 == 0x51 -> 1
                        else -> -1
                    }
                    if (b.dev < 0) {
                        b.stat = 0x24; b.phase = 0
                    } else {
                        val reading = (v and 1) != 0
                        if (b.dev == 1) rtcStart(reading) else sensorFirst = !reading
                        b.stat = 0x22
                        b.phase = if (reading) 3 else 2
                    }
                } else if (b.phase == 2) {
                    val ok = when (b.dev) {
                        1 -> rtcWrite(v and 0xFF)
                        0 -> {
                            if (sensorFirst) { sensorPtr = v and 0xFF; sensorFirst = false }
                            else { sensorRegs[sensorPtr] = (v and 0xFF).toByte(); sensorPtr = (sensorPtr + 1) and 0xFF }
                            true
                        }
                        else -> false
                    }
                    b.stat = if (ok) 0x22 else 0x24
                }
            }
            else -> ioSet(a, v)
        }
    }

    // ---- LCD Panel ----

    private fun panelCommand(c: Int) {
        panelCmd = c; panelNargs = 0; panelHasHalf = false; panelRd = false
        when (c) {
            0x2C -> { panelX = panelX0; panelY = panelY0 }
            0x2E -> { panelRd = true; panelRdK = -1; panelRdX = panelX0; panelRdY = panelY0; panelRowY = -1 }
        }
    }

    private fun panelRead(): Int {
        if (!panelRd) return 0
        if (panelRdK < 0) { panelRdK = 0; return 0 }
        val px = panelRdX - 2
        val py = panelRdY - 1
        var v = 0
        if (px in 0 until PIX_W && py in 0 until PIX_H) {
            if (panelRowY != py) {
                ppu.renderRow565(py, panelRow565)
                panelRowY = py
            }
            val c = panelRow565[px]
            v = when (panelRdK) {
                0 -> (((c ushr 11) shl 1) or (c ushr 15)) shl 2
                1 -> ((c ushr 5) and 63) shl 2
                else -> (((c and 31) shl 1) or ((c ushr 4) and 1)) shl 2
            }
        }
        panelRdK++
        if (panelRdK == 3) {
            panelRdK = 0
            panelRdX++
            if (panelRdX > panelX1) {
                panelRdX = panelX0
                panelRdY++
                if (panelRdY > panelY1) panelRdY = panelY0
            }
        }
        return v and 0xFF
    }

    private fun panelData(b: Int) {
        if (panelCmd == 0x2C) {
            if (!panelHasHalf) { panelHasHalf = true; return }
            panelHasHalf = false
            panelX++
            if (panelX > panelX1) { panelX = panelX0; panelY++; if (panelY > panelY1) panelY = panelY0 }
            return
        }
        if (panelNargs < 16) panelArgs[panelNargs++] = b
        if (panelCmd == 0x2A && panelNargs == 4) {
            panelX0 = (panelArgs[0] shl 8) or panelArgs[1]
            panelX1 = (panelArgs[2] shl 8) or panelArgs[3]
        } else if (panelCmd == 0x2B && panelNargs == 4) {
            panelY0 = (panelArgs[0] shl 8) or panelArgs[1]
            panelY1 = (panelArgs[2] shl 8) or panelArgs[3]
        }
    }

    private fun displayWrite(a: Int, vIn: Int) {
        var v = vIn
        val off = a and 0xFFC
        if (off == 0xC0 && (v and 1) != 0) {
            val d = ioGet(DISP + 0xC8)
            val n = ((v ushr 3) and 3) + 1
            if ((v and 4) != 0) {
                for (i in 0 until n) {
                    val b = (d ushr (8 * (n - 1 - i))) and 0xFF
                    if ((v and 2) != 0) panelData(b) else panelCommand(b)
                }
            } else {
                var r = 0
                for (i in 0 until n) r = (r shl 8) or panelRead()
                ioSet(DISP + 0xC8, r)
            }
            v = v and 1.inv()
        }
        if (off == 0x54) v = v and 0x8000.inv()
        if (off == 0xB4) {
            ioSet(a, ioGet(a) and v.inv())
            return
        }
        ioSet(a, v)
    }

    // ---- Timers 0..7 ----

    private fun timerCount(n: Int): Long {
        val t = timers[n]
        if (!t.running) return t.base
        val d = (ioGet(0x4000_0000 + 0x1000 * n + 8).toLong() and 0xFFFF_FFFFL) + 1L
        return t.base + (cpu.currentCycles() - t.t0) / d
    }

    private fun timerRead(n: Int, a: Int): Int {
        val base = 0x4000_0000 + 0x1000 * n
        if ((a and 0xFFC) == 4) {
            var c = timerCount(n)
            val m = ioGet(base + 0x18).toLong() and 0xFFFF_FFFFL
            if ((ioGet(base + 0x14) and 2) != 0 && m != 0L) c %= (m + 1L)
            return (c and 0xFFFFL).toInt()
        }
        return ioGet(a)
    }

    private fun timerWrite(n: Int, a: Int, vIn: Int) {
        val t = timers[n]
        val off = a and 0xFFC
        val given = vIn
        var v = vIn
        val was = (ioGet(a and 0xFFFF_F000.toInt()) and 1) != 0
        if (off == 0) {
            if ((v and 2) != 0) { t.base = 0L; t.t0 = cpu.currentCycles(); v = v and 2.inv() }
            val run = (v and 1) != 0
            if (run != t.running) { t.base = timerCount(n); t.t0 = cpu.currentCycles(); t.running = run }
        } else if (off == 4) {
            t.base = v.toLong() and 0xFFFF_FFFFL
            t.t0 = cpu.currentCycles()
        }
        ioSet(a, v)
        if (n == 6) audio.onTimer6Write(off, given, was, cpu.currentCycles(), cpuHz(), ::ioGet)
    }

    // ---- Camera Capture (0x40025000) ----

    private fun capOn(): Boolean = (ioGet(CAP) and 0x8000) != 0 && (ioGet(CAP + 0x118) and 1) != 0

    private fun capWrite(a: Int, v: Int) {
        val off = a and 0xFFC
        if (off == 4) capPtr = v
        if (off == 0x118 && (v and 1) != 0 && (ioGet(CAP + 0x118) and 1) == 0) {
            capLine = 0
            capHasStarted = false
        }
        ioSet(a, v)
    }

    private fun capEmitLine() {
        cameraActiveRecentFrames = 30
        val w = ioGet(CAP + 0x10).let { if (it != 0) it else PIX_CAM_W }
        val n = w * 2
        val at = capLine * n
        val cam = if (hasLiveCameraFrame) liveCameraBuf else syntheticCamera
        if (at + n <= CAM_BYTES) {
            if ((ioGet(CAP) and 0x200) != 0 && (n % 32) == 0) {
                val base = capPtr - (capLine and 7) * n
                val r8 = (capLine and 7) * 8
                val blk = ByteArray(8)
                for (p in 0 until n / 32) {
                    val q = at + 32 * p
                    val to = base + 256 * p + r8
                    for (j in 0 until 8) blk[j] = cam[q + 2 * j]
                    mem.hostWrite(to, blk, 0, 8)
                    for (j in 0 until 8) blk[j] = cam[q + 16 + 2 * j]
                    mem.hostWrite(to + 64, blk, 0, 8)
                    for (j in 0 until 8) blk[j] = cam[q + 4 * j + 1]
                    mem.hostWrite(to + 128, blk, 0, 8)
                    for (j in 0 until 8) blk[j] = cam[q + 4 * j + 3]
                    mem.hostWrite(to + 192, blk, 0, 8)
                }
            } else {
                mem.hostWrite(capPtr, cam, at, n)
            }
        }
        capPtr += n
        capLine++
        cpu.setIrq(11, true)
        val total = ioGet(CAP + 0x114)
        if (total > 0 && capLine * n >= total) {
            ioSet(CAP + 0x118, ioGet(CAP + 0x118) and 1.inv())
            capLine = 0
            capHasStarted = false
            cpu.setIrq(10, true)
        }
    }

    private fun capRun(budget: Long): Int {
        val end = cpu.cycles + budget
        while (true) {
            val now = cpu.cycles
            if (now >= end) return 0
            if (!capOn()) return cpu.run(end - now)
            val period = (cpuHz() / (CAM_FPS * CAM_LINES)).coerceAtLeast(1L)
            if (!capHasStarted) {
                val whole = period * CAM_LINES
                var t = if (capHasFrameAt) capFrameAt else now
                if (t < now && whole > 0L) t += ((now - t + whole - 1L) / whole) * whole
                capFrameAt = t; capStarted = t; capHasFrameAt = true; capHasStarted = true
            }
            val due = capStarted + capLine.toLong() * period
            if (due >= end) return cpu.run(end - now)
            if (due > now) {
                val why = cpu.run(due - now)
                if (why != 0) return why
            }
            if (capOn()) capEmitLine()
        }
    }

    // ---- Scaler (0x40026000) ----

    private fun yuv565(y: Int, cbIn: Int, crIn: Int): Int {
        val cb = cbIn - 128
        val cr = crIn - 128
        val r = (y + ((359 * cr) shr 8)).coerceIn(0, 255)
        val g = (y - ((88 * cb + 183 * cr) shr 8)).coerceIn(0, 255)
        val b = (y + ((454 * cb) shr 8)).coerceIn(0, 255)
        return ((r ushr 3) shl 11) or ((g ushr 2) shl 5) or (b ushr 3)
    }

    private fun scTake(toOff: Int, src: Int, n: Int, k: Int, mapped: Boolean) {
        if (k <= 0) return
        if (!mapped) { scInp.fill(0, toOff, toOff + k); return }
        if (n % 256 != 0) { mem.hostRead(src, scInp, toOff, k); return }
        val w = n / 16
        val b = ByteArray(256)
        val ln = ByteArray(32)
        for (p in 0 until w / 16) {
            mem.hostRead(src + 256 * p, b, 0, 256)
            for (r in 0 until 8) {
                val o = r * 2 * w + 32 * p
                if (o >= k) continue
                for (j in 0 until 8) {
                    ln[2 * j] = b[8 * r + j]
                    ln[16 + 2 * j] = b[64 + 8 * r + j]
                    ln[4 * j + 1] = b[128 + 8 * r + j]
                    ln[4 * j + 3] = b[192 + 8 * r + j]
                }
                val cnt = minOf(32, k - o)
                ln.copyInto(scInp, toOff + o, 0, cnt)
            }
        }
    }

    private fun scOutput() {
        val dst = scPendDst
        val n = scPendN
        val iw = ioGet(SC + 0x50).let { if (it != 0) it else PIX_CAM_W }
        val ih = ioGet(SC + 0x54).let { if (it != 0) it else PIX_CAM_H }
        val ow = ioGet(SC + 0x2C).let { if (it != 0) it else 192 }
        val oh = ioGet(SC + 0x30).let { if (it != 0) it else 144 }
        val lines = (n / (2 * ow)).coerceAtLeast(1)
        val last = minOf(scOutLine + lines, oh)
        val need = (((last.toLong() * ih + oh - 1) / oh).toInt()).coerceAtMost(ih)
        if (scInpLen < need * iw * 2) return
        val buf = ByteArray(256)
        var done = 0
        for (y in scOutLine until last) {
            if (done >= n) break
            val row = ((y * ih) / oh) * iw * 2
            var x = 0
            while (x < ow && done < n) {
                var k = 0
                while (x < ow && k < buf.size) {
                    val sx = (x * iw) / ow
                    val yi = if (row + 2 * sx < CAM_BYTES) scInp[row + 2 * sx].toInt() and 0xFF else 0
                    val cbi = if (row + 4 * (sx ushr 1) + 1 < CAM_BYTES) scInp[row + 4 * (sx ushr 1) + 1].toInt() and 0xFF else 128
                    val cri = if (row + 4 * (sx ushr 1) + 3 < CAM_BYTES) scInp[row + 4 * (sx ushr 1) + 3].toInt() and 0xFF else 128
                    val px = yuv565(yi, cbi, cri)
                    buf[k] = (px and 0xFF).toByte()
                    buf[k + 1] = ((px ushr 8) and 0xFF).toByte()
                    x++; k += 2
                }
                val chunk = minOf(k, n - done)
                mem.hostWrite(dst + done, buf, 0, chunk)
                done += chunk
            }
        }
        buf.fill(0)
        while (done < n) {
            val chunk = minOf(buf.size, n - done)
            mem.hostWrite(dst + done, buf, 0, chunk)
            done += chunk
        }
        scOutLine = last
        scPending = false
        ioSet(SC + 0x118, ioGet(SC + 0x118) and 1.inv())
        cpu.setIrq(51, true)
    }

    private fun scMode3(off: Int) {
        if (off == 0x108) {
            scM3In = true; scM3Src = ioGet(SC + 0x100); scM3SrcN = ioGet(SC + 0x104)
            ioSet(SC + 0x108, ioGet(SC + 0x108) and 1.inv())
            cpu.setIrq(50, true)
        } else {
            scM3Out = true
            scM3Dst = (ioGet(SC + 0x20) and 0xFFFF) or ((ioGet(SC + 0x24) and 0xFFFF) shl 16)
            scM3DstN = ioGet(SC + 0x114)
        }
        if (!scM3In || !scM3Out) return
        scM3In = false; scM3Out = false
        val w = ioGet(SC + 0x28).let { if (it != 0) it else 128 }
        val n = scM3DstN
        val ok = mem.isMapped(scM3Src, scM3SrcN)
        val bands = scM3SrcN / (2 * w) / 8
        val px = ByteArray(32)
        val buf = ByteArray(256)
        var done = 0
        for (band in 0 until bands) {
            for (m in 0 until w / 16) {
                if (done >= n) break
                val srcBase = scM3Src + band * 16 * w + 32 * m
                for (y in 0 until 8) {
                    if (ok) mem.hostRead(srcBase + 2 * w * y, px, 0, 32) else px.fill(0)
                    for (j in 0 until 8) {
                        val v0 = (px[4 * j].toInt() and 0xFF) or ((px[4 * j + 1].toInt() and 0xFF) shl 8)
                        val v1 = (px[4 * j + 2].toInt() and 0xFF) or ((px[4 * j + 3].toInt() and 0xFF) shl 8)
                        var r0 = v0 ushr 11; var g0 = (v0 ushr 5) and 63; var b0 = v0 and 31
                        var r1 = v1 ushr 11; var g1 = (v1 ushr 5) and 63; var b1 = v1 and 31
                        r0 = (r0 shl 3) or (r0 ushr 2); g0 = (g0 shl 2) or (g0 ushr 4); b0 = (b0 shl 3) or (b0 ushr 2)
                        r1 = (r1 shl 3) or (r1 ushr 2); g1 = (g1 shl 2) or (g1 ushr 4); b1 = (b1 shl 3) or (b1 ushr 2)
                        val yOff = 8 * y + if (j < 4) 2 * j else 64 + 2 * (j - 4)
                        buf[yOff] = ((77 * r0 + 150 * g0 + 29 * b0 + 128) shr 8).toByte()
                        buf[yOff + 1] = ((77 * r1 + 150 * g1 + 29 * b1 + 128) shr 8).toByte()
                        val r = r0 + r1; val g = g0 + g1; val b = b0 + b1
                        val cb = ((-43 * r - 85 * g + 128 * b + 256 + 65536) shr 9).coerceIn(0, 255)
                        val cr = ((128 * r - 107 * g - 21 * b + 256 + 65536) shr 9).coerceIn(0, 255)
                        buf[128 + 8 * y + j] = cb.toByte()
                        buf[192 + 8 * y + j] = cr.toByte()
                    }
                }
                val chunk = minOf(256, n - done)
                mem.hostWrite(scM3Dst + done, buf, 0, chunk)
                done += chunk
            }
        }
        buf.fill(0)
        while (done < n) {
            val chunk = minOf(buf.size, n - done)
            mem.hostWrite(scM3Dst + done, buf, 0, chunk)
            done += chunk
        }
        ioSet(SC + 0x118, ioGet(SC + 0x118) and 1.inv())
        cpu.setIrq(51, true)
    }

    private fun scPlain(off: Int) {
        if (off == 0x108) {
            val src = (ioGet(SC + 0x18) and 0xFFFF) or ((ioGet(SC + 0x1C) and 0xFFFF) shl 16)
            val n = ioGet(SC + 0x104)
            val room = (CAM_BYTES - scInpLen).coerceAtLeast(0)
            val k = minOf(n, room)
            scTake(scInpLen, src, n, k, mem.isMapped(src, n))
            scInpLen += k
            ioSet(SC + 0x108, ioGet(SC + 0x108) and 1.inv())
            cpu.setIrq(50, true)
        } else {
            scPending = true; scPendDst = ioGet(SC + 0x110); scPendN = ioGet(SC + 0x114)
        }
        if (!scPending || scInpLen < scPendN) return
        val dst = scPendDst; val n = scPendN
        val pairs = n / 4
        val buf = ByteArray(256)
        var done = 0
        scPending = false
        var i = 0
        while (i < pairs) {
            var k = 0
            while (i < pairs && k < buf.size) {
                val p = 4 * i
                val cb = scInp[p + 1].toInt() and 0xFF
                val cr = scInp[p + 3].toInt() and 0xFF
                val v0 = yuv565(scInp[p].toInt() and 0xFF, cb, cr)
                val v1 = yuv565(scInp[p + 2].toInt() and 0xFF, cb, cr)
                buf[k] = (v0 and 0xFF).toByte(); buf[k + 1] = ((v0 ushr 8) and 0xFF).toByte()
                buf[k + 2] = (v1 and 0xFF).toByte(); buf[k + 3] = ((v1 ushr 8) and 0xFF).toByte()
                i++; k += 4
            }
            mem.hostWrite(dst + done, buf, 0, k)
            done += k
        }
        if (n < scInpLen) scInp.copyInto(scInp, 0, n, scInpLen)
        scInpLen = (scInpLen - n).coerceAtLeast(0)
        ioSet(SC + 0x118, ioGet(SC + 0x118) and 1.inv())
        cpu.setIrq(51, true)
    }

    private fun scWrite(a: Int, v: Int) {
        val off = a and 0xFFC
        if (off == 0 && (v and 0x8000) != 0 && (ioGet(SC) and 0x8000) == 0) {
            scInpLen = 0; scOutLine = 0; scPending = false; scM3In = false; scM3Out = false
        }
        if (off == 0 && (ioGet(SC) and 0x40) != 0 && (v and 0x40) == 0) {
            scInpLen = 0; scOutLine = 0; scPending = false; scM3In = false; scM3Out = false
            ioSet(SC + 0x118, ioGet(SC + 0x118) and 1.inv())
        }
        ioSet(a, v)
        if (((ioGet(SC) ushr 12) and 3) == 3 && (off == 0x108 || off == 0x118) && (v and 1) != 0) { scMode3(off); return }
        if ((ioGet(SC) and 0x3040) == 0x2000 && (off == 0x108 || off == 0x118) && (v and 1) != 0) { scPlain(off); return }
        if (off == 0x108 && (v and 1) != 0) {
            val src = (ioGet(SC + 0x18) and 0xFFFF) or ((ioGet(SC + 0x1C) and 0xFFFF) shl 16)
            val len = ioGet(SC + 0x104)
            if (mem.isMapped(src, len)) {
                if (scInpLen < CAM_BYTES) {
                    val k = minOf(CAM_BYTES - scInpLen, len)
                    scTake(scInpLen, src, len, k, true)
                }
                scInpLen += len
            }
            ioSet(SC + 0x108, v and 1.inv())
            cpu.setIrq(50, true)
            if (scPending) scOutput()
        } else if (off == 0x118 && (v and 1) != 0) {
            scPending = true; scPendDst = ioGet(SC + 0x110); scPendN = ioGet(SC + 0x114)
            scOutput()
        }
    }

    // ---- JPEG Encoder (0x40027000) ----

    private fun descale(x: Int, n: Int): Int = (x + (1 shl (n - 1))) shr n

    private fun fdctIslow(d: IntArray) {
        fun pass(base: Int, st: Int, isCol: Boolean) {
            val sh = if (isCol) 15 else 11
            val t0 = d[base] + d[base + 7 * st]; val t7 = d[base] - d[base + 7 * st]
            val t1 = d[base + st] + d[base + 6 * st]; val t6 = d[base + st] - d[base + 6 * st]
            val t2 = d[base + 2 * st] + d[base + 5 * st]; val t5 = d[base + 2 * st] - d[base + 5 * st]
            val t3 = d[base + 3 * st] + d[base + 4 * st]; val t4 = d[base + 3 * st] - d[base + 4 * st]
            val t10 = t0 + t3; val t13 = t0 - t3; val t11 = t1 + t2; val t12 = t1 - t2
            d[base] = if (isCol) descale(t10 + t11, 2) else (t10 + t11) * 4
            d[base + 4 * st] = if (isCol) descale(t10 - t11, 2) else (t10 - t11) * 4
            var z1 = (t12 + t13) * 4433
            d[base + 2 * st] = descale(z1 + t13 * 6270, sh)
            d[base + 6 * st] = descale(z1 - t12 * 15137, sh)
            z1 = t4 + t7
            val z2 = t5 + t6; var z3 = t4 + t6; var z4 = t5 + t7
            val z5 = (z3 + z4) * 9633
            val m4 = t4 * 2446; val m5 = t5 * 16819; val m6 = t6 * 25172; val m7 = t7 * 12299
            z1 *= -7373; val mz2 = z2 * -20995; z3 = z3 * -16069 + z5; z4 = z4 * -3196 + z5
            d[base + 7 * st] = descale(m4 + z1 + z3, sh)
            d[base + 5 * st] = descale(m5 + mz2 + z4, sh)
            d[base + 3 * st] = descale(m6 + mz2 + z3, sh)
            d[base + st] = descale(m7 + z1 + z4, sh)
        }
        for (i in 0 until 8) pass(8 * i, 1, false)
        for (i in 0 until 8) pass(i, 8, true)
    }

    private fun encPutBits(code: Int, size: Int) {
        if (size <= 0) return
        encBits = (encBits shl size) or (code and ((1 shl size) - 1))
        encNbits += size
        while (encNbits >= 8) {
            encNbits -= 8
            val b = ((encBits ushr encNbits) and 0xFF).toByte()
            if (encFifoLen < encFifo.size - 2) {
                encFifo[encFifoLen++] = b
                if (b == 0xFF.toByte()) encFifo[encFifoLen++] = 0
            }
        }
        encBits = encBits and ((1 shl encNbits) - 1)
    }

    private fun encMcu(data: ByteArray) {
        val compOf = intArrayOf(0, 0, 1, 2)
        val d = IntArray(64)
        for (blk in 0 until 4) {
            val comp = compOf[blk]
            for (k in 0 until 64) d[k] = (data[64 * blk + k].toInt() and 0xFF) - 128
            fdctIslow(d)
            val qOff = if (comp != 0) 64 else 0
            val dct = if (comp != 0) HUFF_DC1 else HUFF_DC0
            val act = if (comp != 0) HUFF_AC1 else HUFF_AC0
            // DC
            val q0 = (encTable[qOff].coerceAtLeast(1)) shl 3
            val c0 = d[0]
            val v0 = if (c0 < 0) -(((-c0) + (q0 ushr 1)) / q0) else (c0 + (q0 ushr 1)) / q0
            val diff = (v0 - encDc[comp]).coerceIn(-2047, 2047)
            encDc[comp] = v0
            val m0 = if (diff < 0) -diff else diff
            val nb0 = 32 - Integer.numberOfLeadingZeros(m0)
            val h0 = dct[nb0]
            encPutBits(h0 and 0xFFFF, h0 ushr 16)
            if (nb0 > 0) encPutBits(if (diff >= 0) diff else diff - 1, nb0)
            // AC
            var run = 0
            for (k in 1 until 64) {
                val c = d[ZIGZAG[k]]
                val qk = (encTable[qOff + k].coerceAtLeast(1)) shl 3
                val mag = ((if (c < 0) -c else c) + (qk ushr 1)) / qk
                if (mag == 0) { run++; continue }
                val v = mag.coerceAtMost(1023)
                val nb = 32 - Integer.numberOfLeadingZeros(v)
                val sv = if (c < 0) -v else v
                while (run > 15) {
                    val hz = act[0xF0]; encPutBits(hz and 0xFFFF, hz ushr 16); run -= 16
                }
                val h = act[(run shl 4) or nb]
                encPutBits(h and 0xFFFF, h ushr 16)
                encPutBits(if (sv >= 0) sv else sv - 1, nb)
                run = 0
            }
            if (run > 0) {
                val he = act[0]; encPutBits(he and 0xFFFF, he ushr 16)
            }
        }
    }

    private fun encDrain() {
        if (encFifoPos >= encFifoLen || !encOut || (ioGet(ENC + 0x118) and 1) == 0) return
        val room = (encOutLen - encWritten).coerceAtLeast(0)
        val k = minOf(encFifoLen - encFifoPos, room)
        if (k > 0) {
            mem.hostWrite(encOutAddr + encWritten, encFifo, encFifoPos, k)
            encFifoPos += k
            encWritten += k
        }
        if (encFifoPos >= encFifoLen) { encFifoPos = 0; encFifoLen = 0 }
        if (encWritten >= encOutLen) {
            ioSet(ENC + 0x114, encWritten)
            ioSet(ENC + 0x118, ioGet(ENC + 0x118) and 1.inv())
            cpu.setIrq(56, true)
        }
    }

    private fun encStep() {
        val mcuBuf = ByteArray(256)
        while (true) {
            encDrain()
            if (encFifoLen > 0) return
            if (encFinished) {
                if (!encDone) {
                    encDone = true
                    ioSet(ENC + 4, ioGet(ENC + 4) or 0x8000)
                    if ((ioGet(ENC + 0x118) and 1) != 0) {
                        ioSet(ENC + 0x114, encWritten)
                        ioSet(ENC + 0x118, ioGet(ENC + 0x118) and 1.inv())
                    }
                }
                return
            }
            val ctrl = ioGet(ENC)
            if ((ctrl and 0x8000) == 0) return
            if (encInp) {
                if (encPos + 256 <= encInLen) {
                    if (mem.isMapped(encInAddr + encPos, 256)) mem.hostRead(encInAddr + encPos, mcuBuf, 0, 256)
                    else mcuBuf.fill(0)
                    encMcu(mcuBuf)
                    encPos += 256
                    continue
                }
                encInp = false
                ioSet(ENC + 0x108, ioGet(ENC + 0x108) and 1.inv())
                cpu.setIrq(55, true)
                continue
            }
            if ((ctrl and 0x400) != 0) {
                if (encNbits > 0) encPutBits((1 shl (8 - encNbits)) - 1, 8 - encNbits)
                encFifo[encFifoLen++] = 0xFF.toByte()
                encFifo[encFifoLen++] = 0xD9.toByte()
                encFinished = true
                continue
            }
            return
        }
    }

    private fun encWrite(a: Int, v: Int) {
        val off = a and 0xFFC
        val old = ioGet(a)
        if (off == 0x10) {
            if ((ioGet(ENC) and 0x800) != 0) { encTable[encTpos and 127] = v and 0xFF; encTpos++ }
            ioSet(a, v); return
        }
        ioSet(a, v)
        when (off) {
            0 -> {
                if ((v and 0x800) != 0 && (old and 0x800) == 0) encTpos = 0
                if ((v and 0x8000) != 0 && (old and 0x8000) == 0) {
                    encDc.fill(0); encBits = 0; encNbits = 0; encFifoLen = 0; encFifoPos = 0
                    encInp = false; encPos = 0; encFinished = false; encDone = false
                    ioSet(ENC + 4, ioGet(ENC + 4) and 0x8000.inv())
                }
            }
            0x108 -> if ((v and 1) != 0) { encInp = true; encInAddr = ioGet(ENC + 0x100); encInLen = ioGet(ENC + 0x104); encPos = 0 }
            0x118 -> if ((v and 1) != 0) { encOut = true; encOutAddr = ioGet(ENC + 0x110); encOutLen = ioGet(ENC + 0x114); encWritten = 0 }
            else -> return
        }
        encStep()
    }

    // ---- JPEG Decoder (0x40028000) ----

    private var jdSt = 0 // 0 OK, 1 UNDER, 2 MARKER

    private fun jdBit(): Int {
        if (jdNb == 0) {
            var p = jdBp
            if (p >= jdBlen) { jdSt = 1; return 0 }
            val v = jdBuf[p].toInt() and 0xFF
            if (v == 0xFF) {
                if (p + 1 >= jdBlen) { jdSt = 1; return 0 }
                if (jdBuf[p + 1].toInt() != 0) { jdSt = 2; return 0 }
                p++
            }
            jdBp = p + 1; jdCur = v; jdNb = 8
        }
        jdNb--
        return (jdCur ushr jdNb) and 1
    }

    private fun jdBits(n: Int): Int {
        var v = 0
        for (i in 0 until n) {
            if (jdSt != 0) break
            v = (v shl 1) or jdBit()
        }
        return v
    }

    private fun jdSymbol(t: HuffDec): Int {
        var code = 0
        for (len in 1..16) {
            code = (code shl 1) or jdBit()
            if (jdSt != 0) return 0
            if (code <= t.maxcode[len]) return t.vals[t.valptr[len] + code - t.mincode[len]]
        }
        return 0
    }

    private fun idctIslow(c: LongArray, out: ByteArray, outOff: Int) {
        fun pass(base: Int, st: Int, sh: Int) {
            val z2 = c[base + 2 * st]; val z3 = c[base + 6 * st]
            var z1 = (z2 + z3) * 4433L
            val t2 = z1 - z3 * 15137L; val t3 = z1 + z2 * 6270L
            val t0 = (c[base] + c[base + 4 * st]) * 8192L; val t1 = (c[base] - c[base + 4 * st]) * 8192L
            val t10 = t0 + t3; val t13 = t0 - t3; val t11 = t1 + t2; val t12 = t1 - t2
            var o0 = c[base + 7 * st]; var o1 = c[base + 5 * st]; var o2 = c[base + 3 * st]; var o3 = c[base + st]
            z1 = o0 + o3; val oz2 = o1 + o2; var oz3 = o0 + o2; var oz4 = o1 + o3
            val z5 = (oz3 + oz4) * 9633L
            o0 *= 2446L; o1 *= 16819L; o2 *= 25172L; o3 *= 12299L
            z1 *= -7373L; val mz2 = oz2 * -20995L; oz3 = oz3 * -16069L + z5; oz4 = oz4 * -3196L + z5
            o0 += z1 + oz3; o1 += mz2 + oz4; o2 += mz2 + oz3; o3 += z1 + oz4
            val r = 1L shl (sh - 1)
            c[base] = (t10 + o3 + r) shr sh; c[base + st] = (t11 + o2 + r) shr sh
            c[base + 2 * st] = (t12 + o1 + r) shr sh; c[base + 3 * st] = (t13 + o0 + r) shr sh
            c[base + 4 * st] = (t13 - o0 + r) shr sh; c[base + 5 * st] = (t12 - o1 + r) shr sh
            c[base + 6 * st] = (t11 - o2 + r) shr sh; c[base + 7 * st] = (t10 - o3 + r) shr sh
        }
        for (x in 0 until 8) pass(x, 8, 11)
        for (y in 0 until 8) {
            pass(8 * y, 1, 18)
            for (x in 0 until 8) {
                out[outOff + 8 * y + x] = (c[8 * y + x] + 128L).coerceIn(0L, 255L).toInt().toByte()
            }
        }
    }

    private fun jdMcu(out: ByteArray): Int {
        val compOf = intArrayOf(0, 0, 1, 2)
        val sbp = jdBp; val scur = jdCur; val snb = jdNb
        val sdc0 = jdDc[0]; val sdc1 = jdDc[1]; val sdc2 = jdDc[2]
        jdSt = 0
        if (jdBp < jdBlen && (jdBuf[jdBp].toInt() and 0xFF) == 0xFF) {
            if (jdBp + 1 >= jdBlen) return 1
            val nx = jdBuf[jdBp + 1].toInt() and 0xFF
            if (nx in 0xD0..0xD7) { jdBp += 2; jdNb = 0; jdDc.fill(0) }
        }
        val c = LongArray(64)
        for (blk in 0 until 4) {
            if (jdSt != 0) break
            val comp = compOf[blk]
            val t = if (comp != 0) 1 else 0
            val qOff = 64 * t
            c.fill(0L)
            val s = jdSymbol(HDEC[2 * t])
            var diff = if (s != 0) jdBits(s) else 0
            if (jdSt != 0) break
            if (s != 0 && diff < (1 shl (s - 1))) diff -= (1 shl s) - 1
            val v = (jdDc[comp] + diff).coerceIn(-32768, 32767)
            jdDc[comp] = v
            c[0] = v.toLong() * jdTable[qOff].toLong()
            var k = 1
            while (k < 64) {
                val rs = jdSymbol(HDEC[2 * t + 1])
                if (jdSt != 0) break
                val run = rs ushr 4
                val sz = rs and 15
                if (sz == 0) {
                    if (run != 15) break
                    k += 16; continue
                }
                k += run
                var a = jdBits(sz)
                if (jdSt != 0) break
                if (a < (1 shl (sz - 1))) a -= (1 shl sz) - 1
                if (k < 64) c[ZIGZAG[k]] = a.toLong() * jdTable[qOff + k].toLong()
                k++
            }
            if (jdSt != 0) break
            idctIslow(c, out, 64 * blk)
        }
        if (jdSt == 1) {
            jdBp = sbp; jdCur = scur; jdNb = snb; jdDc[0] = sdc0; jdDc[1] = sdc1; jdDc[2] = sdc2
        }
        return jdSt
    }

    private fun jdTake() {
        if (!jdInp || (ioGet(JDEC) and 0x8000) == 0) return
        val left = jdBlen - jdBp
        var n = jdInLen
        if (left > 0 && left + n > jdBuf.size) return
        if (n > jdBuf.size - left) n = jdBuf.size - left
        if (left > 0 && jdBp > 0) jdBuf.copyInto(jdBuf, 0, jdBp, jdBlen)
        jdBp = 0; jdBlen = left
        if (mem.isMapped(jdInAddr, n)) mem.hostRead(jdInAddr, jdBuf, left, n) else jdBuf.fill(0, left, left + n)
        jdBlen += n
        jdInp = false
        ioSet(JDEC + 0x108, ioGet(JDEC + 0x108) and 1.inv())
        cpu.setIrq(13, true)
    }

    private fun jdEnd(): Int {
        if (jdMarker) return 1
        val p = jdBp
        if (p >= jdBlen) return -1
        if ((jdBuf[p].toInt() and 0xFF) != 0xFF) return 0
        if (p + 1 >= jdBlen) return -1
        val nx = jdBuf[p + 1].toInt() and 0xFF
        return if (nx == 0 || nx in 0xD0..0xD7) 0 else 1
    }

    private fun jdStep() {
        val mcuOut = ByteArray(256)
        while (true) {
            jdTake()
            if (jdDone || jdError || (ioGet(JDEC) and 0x8000) == 0 || !jdOut) return
            val per = jdOutLen / 256
            if (per <= 0) { jdError = true; ioSet(JDEC + 4, ioGet(JDEC + 4) or 1); return }
            if (jdMx < per) {
                var got = false
                if (!jdMarker) {
                    val st = jdMcu(mcuOut)
                    if (st == 1) return
                    if (st == 2) jdMarker = true else got = true
                }
                if (!got) mcuOut.fill(0x80.toByte())
                mem.hostWrite(jdOutAddr + 256 * jdMx, mcuOut, 0, 256)
                jdMx++
                continue
            }
            val last = jdEnd()
            if (last < 0) return
            jdOut = false
            ioSet(JDEC + 0x118, ioGet(JDEC + 0x118) and 1.inv())
            if (last != 0) { jdDone = true; ioSet(JDEC + 4, ioGet(JDEC + 4) or 0x8000) }
            cpu.setIrq(14, true)
            return
        }
    }

    private fun jdWrite(a: Int, v: Int) {
        val off = a and 0xFFC
        val old = ioGet(a)
        if (off == 0x10) {
            if ((ioGet(JDEC) and 0x800) != 0) { jdTable[jdTpos and 127] = v and 0xFF; jdTpos++ }
            ioSet(a, v); return
        }
        ioSet(a, v)
        when (off) {
            0 -> {
                if ((v and 0x800) != 0 && (old and 0x800) == 0) jdTpos = 0
                if ((v and 0x8000) != 0 && (old and 0x8000) == 0) {
                    jdBp = 0; jdBlen = 0; jdCur = 0; jdNb = 0; jdDc.fill(0)
                    jdMarker = false; jdInp = false; jdOut = false; jdMx = 0; jdDone = false; jdError = false
                    ioSet(JDEC + 4, ioGet(JDEC + 4) and 0x8001.inv())
                    if ((v and 0x1000) == 0) { jdError = true; ioSet(JDEC + 4, ioGet(JDEC + 4) or 1) }
                }
            }
            0x108 -> {
                jdInp = (v and 1) != 0
                if (jdInp) { jdInAddr = ioGet(JDEC + 0x100); jdInLen = ioGet(JDEC + 0x104) }
            }
            0x118 -> {
                jdOut = (v and 1) != 0
                if (jdOut) { jdOutAddr = ioGet(JDEC + 0x110); jdOutLen = ioGet(JDEC + 0x114); jdMx = 0 }
            }
            else -> return
        }
        jdStep()
    }

    // ---- DMA (0x40020000) & FlashCtl (0x40022000) ----

    private fun dmaWrite(a: Int, v: Int) {
        val off = a and 0xFFC
        ioSet(a, v)
        if ((off == 0x08 || off == 0x18) && (v and 1) != 0) {
            val b = (a and 0xFFFF_F000.toInt()) + off - 8
            val dst = ioGet(b)
            val n = ioGet(b + 4)
            val src = ioGet(b + 0xC)
            if (n > 0 && n <= 0x100_0000 && mem.isMapped(dst, n)) {
                val sok = mem.isMapped(src, n)
                val buf = ByteArray(4096)
                var i = 0
                while (i < n) {
                    val k = minOf(buf.size, n - i)
                    if (!sok) buf.fill(0, 0, k) else mem.hostRead(src + i, buf, 0, k)
                    mem.hostWrite(dst + i, buf, 0, k)
                    i += k
                }
            }
            ioSet(a, v and 1.inv())
        }
    }

    private fun flashCtlWrite(a: Int, vIn: Int) {
        var v = vIn
        if ((a and 0xFFC) == 4) {
            val size = when {
                (v and 0x400) != 0 -> 0x1000
                (v and 0x200) != 0 -> 0x10000
                (v and 0x100) != 0 -> PixMemory.PIX_FLASH_BYTES
                else -> 0
            }
            if (size != 0) {
                val rawAddr = (((ioGet(FLASHCTL + 8) shl 16) or (ioGet(FLASHCTL + 0xC) and 0xFFFF)) shl 1) and 0xFFFFFF
                mem.flashErase(rawAddr and (size - 1).inv(), size)
            }
            if ((v and 0x4000) != 0) ioSet(FLASHCTL + 0x14, 0)
            v = v and 0x5F02.inv()
        }
        ioSet(a, v)
    }

    // ---- MMIO Routing ----

    private fun wordRead(w: Int): Int {
        if (w == 0x4001_A000) return (ioGet(w) and 7.inv()) or (downButtons and 7)
        if (w == 0x4500_0300) return (ioGet(w) and 0x8000.inv()) or (if (shutterHeld) 0 else 0x8000)
        val pg = w ushr 12
        return when {
            pg in 0x40000..0x40007 -> timerRead(pg - 0x40000, w)
            pg in 0x40010..0x40012 -> i2cRead(pg - 0x40010, w)
            pg == 0x4003A -> {
                if ((w and 0xFFC) == 8) cpu.setLine(9, false)
                ioGet(w)
            }
            pg == 0x40040 -> {
                val forced = when (w and 0xFFC) {
                    0x00 -> 0x0002_0000
                    0x18 -> 0x0300_0000
                    0xE0 -> 0x0000_0002
                    0xEC -> Int.MIN_VALUE
                    else -> 0
                }
                ioGet(w) or forced
            }
            pg == 0x40050 -> if ((w and 0xFFC) == 0xB4) ioGet(w) or (if (dispBlank) 2 else 0) else ioGet(w)
            pg in 0x40051..0x40057 -> mem.tryRead32Fast(w).toInt()
            else -> ioGet(w)
        }
    }

    private fun wordWrite(w: Int, valIn: Int, mask: Int) {
        val v = if (mask != -1) (wordRead(w) and mask.inv()) or (valIn and mask) else valIn
        if (w == 0x4001_C000) {
            ioSet(w, v)
            if ((v and 0x400) != 0 && powerOn) {
                powerOn = false
                cpu.stop(PixArmCpu.STOP_HOST, w)
            }
            return
        }
        val pg = w ushr 12
        when {
            pg in 0x40000..0x40007 -> timerWrite(pg - 0x40000, w, v)
            pg in 0x40010..0x40012 -> i2cWrite(pg - 0x40010, w, v)
            pg == 0x40020 -> dmaWrite(w, v)
            pg == 0x40022 -> flashCtlWrite(w, v)
            pg == 0x40025 -> capWrite(w, v)
            pg == 0x40026 -> scWrite(w, v)
            pg == 0x40027 -> encWrite(w, v)
            pg == 0x40028 -> jdWrite(w, v)
            pg == 0x4003A -> {
                var mv = v
                if ((w and 0xFFC) == 4 && (mv and 1) != 0) {
                    val ch = (ioGet(ADC) ushr 13) and 7
                    ioSet(ADC + 8, (adcLevel[ch] and 0x3FF) shl 6)
                    mv = mv and 1.inv()
                    cpu.setLine(9, true)
                }
                ioSet(w, mv)
            }
            pg == 0x40050 -> displayWrite(w, v)
            pg in 0x40051..0x40057 -> mem.tryWrite32(w, v)
            else -> ioSet(w, v)
        }
    }

    private fun sizeMask(size: Int): Int = if (size >= 4) -1 else (1 shl (8 * size)) - 1

    private fun mmioRead(a: Int, size: Int): Int {
        val w = a and 3.inv()
        val sh = 8 * (a and 3)
        var v = (wordRead(w).toLong() and 0xFFFF_FFFFL) ushr sh
        if ((a and 3) + size > 4) {
            v = v or ((wordRead(w + 4).toLong() and 0xFFFF_FFFFL) shl (32 - sh))
        }
        return (v.toInt()) and sizeMask(size)
    }

    private fun mmioWrite(a: Int, size: Int, v: Int) {
        val w = a and 3.inv()
        val sh = 8 * (a and 3)
        val m = (sizeMask(size).toLong() and 0xFFFF_FFFFL) shl sh
        val x = (v.toLong() and 0xFFFF_FFFFL) shl sh
        wordWrite(w, x.toInt(), m.toInt())
        if ((m ushr 32) != 0L) wordWrite(w + 4, (x ushr 32).toInt(), (m ushr 32).toInt())
    }

    // ---- Power-up & Idle Hooks ----

    private fun applyIdleHooks() {
        cpu.clearIdlePoints()
        if (romId.toLong() == PIX_ROM_ID_V3.toLong()) {
            cpu.idlePc = IDLE_LOOP_V3
            cpu.idleUnless = DELETED_V3
            cpu.addIdlePoint(0xC8A)
            cpu.addIdlePoint(0x9BA)
        } else {
            cpu.idlePc = IDLE_LOOP_PARTY
            cpu.idleUnless = DELETED_PARTY
            cpu.addIdlePoint(0xC92)
            cpu.addIdlePoint(0x9BA)
        }
    }

    private fun hwReset() {
        ioMap.clear()
        ioSet(0x4500_0004, 16 shl 4) // 96 MHz boot clock
        ioSet(0x4500_000C, 4)
        for (b in i2c) { b.ctrl = 0; b.stat = 0; b.rx = 0; b.dev = -1; b.phase = 0 }
        sensorRegs.fill(0); sensorPtr = 0; sensorFirst = false
        panelCmd = 0; panelNargs = 0; panelHasHalf = false; panelRd = false; panelRowY = -1
        capPtr = 0; capLine = 0; capHasStarted = false; capHasFrameAt = false
        scInpLen = 0; scOutLine = 0; scPending = false; scM3In = false; scM3Out = false
        encDc.fill(0); encBits = 0; encNbits = 0; encFifoPos = 0; encFifoLen = 0
        encInp = false; encOut = false; encFinished = false; encDone = false
        jdBp = 0; jdBlen = 0; jdCur = 0; jdNb = 0; jdDc.fill(0)
        jdMarker = false; jdInp = false; jdOut = false; jdMx = 0; jdDone = false; jdError = false
        for (t in timers) { t.running = false; t.base = 0L; t.t0 = 0L }
        powerOn = true
    }

    private fun powerUp() {
        cpu.init()
        mem.clearAllRam()
        mem.loadBootFromFlash()
        hwReset()
        audio.reset()
        applyIdleHooks()
        cpu.reset(0)
    }

    // TamaCube 0.9.13 Quick Taps (pix_machine.c): make A/B/C register in ~0.05s instead of 0.16s release lag
    private val quickTapScratch = ByteArray(18)
    private val quickPadScratch = ByteArray(32)

    private fun tapSooner() {
        val isV3 = romId.toLong() == PIX_ROM_ID_V3.toLong()
        val isParty = romId.toLong() == PIX_ROM_ID_PARTY.toLong()
        if (!isV3 && !isParty) return
        val tapsAddr = if (isV3) 0x3000_27DC else 0x3000_29E0
        val padsAddr = if (isV3) 0x3000_2854 else 0x3000_2A64
        if (!mem.isMapped(tapsAddr, 18) || !mem.isMapped(padsAddr, 32)) return
        mem.hostRead(tapsAddr, quickTapScratch, 0, 18)
        var anyStep = 0
        for (i in 0 until 3) {
            val s = (quickTapScratch[i * 6].toInt() and 0xFF) or ((quickTapScratch[i * 6 + 1].toInt() and 0xFF) shl 8)
            anyStep = anyStep or s
        }
        if (anyStep == 0) return
        mem.hostRead(padsAddr, quickPadScratch, 0, 32)
        fun u32Pad(idx: Int): Int {
            val o = idx * 4
            return (quickPadScratch[o].toInt() and 0xFF) or
                ((quickPadScratch[o + 1].toInt() and 0xFF) shl 8) or
                ((quickPadScratch[o + 2].toInt() and 0xFF) shl 16) or
                ((quickPadScratch[o + 3].toInt() and 0xFF) shl 24)
        }
        val down = (if (u32Pad(1) != 0) 1 else 0) + (if (u32Pad(2) != 0) 1 else 0) + (if (u32Pad(3) != 0) 1 else 0)
        for (i in 0 until 3) {
            val o = i * 6
            var t0 = (quickTapScratch[o].toInt() and 0xFF) or ((quickTapScratch[o + 1].toInt() and 0xFF) shl 8)
            val t1 = (quickTapScratch[o + 2].toInt() and 0xFF) or ((quickTapScratch[o + 3].toInt() and 0xFF) shl 8)
            var t2 = (quickTapScratch[o + 4].toInt() and 0xFF) or ((quickTapScratch[o + 5].toInt() and 0xFF) shl 8)
            if (t0 == 1 && down == 0 && u32Pad(5 + i) == 0 && t1 >= 2) {
                t0 = 2
            } else if ((t0 == 1 || t0 == 2) && down == 1 && u32Pad(1 + i) != 0 && t1 >= 4) {
                t0 = 3
                t2 = t2 or 2
            } else if (t0 == 3 && (t2 and 2) == 0) {
                t2 = t2 or 2
            } else {
                continue
            }
            quickTapScratch[o] = (t0 and 0xFF).toByte()
            quickTapScratch[o + 1] = ((t0 ushr 8) and 0xFF).toByte()
            quickTapScratch[o + 4] = (t2 and 0xFF).toByte()
            quickTapScratch[o + 5] = ((t2 ushr 8) and 0xFF).toByte()
            mem.hostWrite(tapsAddr + o, quickTapScratch, o, 6)
        }
    }

    /**
     * TamaCube 0.9.13 `pix_since_save`: prevents Pix v3 from hanging on the loading screen if the host clock
     * is earlier than the timestamp saved in flash (the toy otherwise ticks second-by-second until caught up).
     */
    private fun savedFlashTimestampSec(): Long {
        if (romId.toLong() != PIX_ROM_ID_V3.toLong()) return 0L
        val most = 40L * 366L * 86400L
        var saved = 0L
        val tmp = ByteArray(4)
        for (addr in intArrayOf(0x607F_E020, 0x607F_F020)) {
            if (!mem.isMapped(addr, 4)) continue
            mem.hostRead(addr, tmp, 0, 4)
            val s = ((tmp[0].toLong() and 0xFFL) or
                ((tmp[1].toLong() and 0xFFL) shl 8) or
                ((tmp[2].toLong() and 0xFFL) shl 16) or
                ((tmp[3].toLong() and 0xFFL) shl 24))
            if (s in 1 until most && s > saved) saved = s
        }
        return if (saved > 0L) saved + 1_609_459_200L else 0L
    }

    private fun stepOnePixFrame() {
        clockTicks += PIX_FRAME_TICKS
        if (!powerOn) {
            if (downButtons == 0 && !shutterHeld && !rtcInterruptPending()) {
                audio.frameOff()
                return
            }
            powerUp()
        }
        tapSooner()
        val n = cpuHz() / FPS
        if ((ioGet(DISP + 0xB0) and 2) == 0) ioSet(DISP + 0xB4, ioGet(DISP + 0xB4) and 2.inv())
        dispBlank = false
        val why1 = capRun(n - n / 16)
        ioSet(DISP + 0xB4, ioGet(DISP + 0xB4) or 2)
        dispBlank = true
        if ((ioGet(DISP + 0xB0) and 2) != 0) cpu.setIrq(4, true)
        if (why1 == 0 && powerOn) capRun(n / 16)
        dispBlank = false
        audio.trim(cpu.cycles, cpuHz())
    }

    // ---- KotlinColorCore Implementation ----

    override val isCameraActive: Boolean
        get() = capOn() || cameraActiveRecentFrames > 0

    override fun updateCameraFrameYuyv(yuyv: ByteArray) {
        if (yuyv.size < CAM_BYTES) return
        synchronized(liveCameraLock) {
            yuyv.copyInto(liveCameraBuf, 0, 0, CAM_BYTES)
            hasLiveCameraFrame = true
        }
    }

    override fun reset() {
        adcLevel.fill(0x3FF)
        rtcRegs.fill(0)
        rtcPtr = 0; rtcFirst = false; rtcSetting = false
        rtcOffset = 0L; rtcHasTimerFrom = false; rtcHasAlarmChecked = false
        val nowSec = System.currentTimeMillis() / 1000L
        clockTicks = nowSec * PIX_TICKS_PER_SECOND
        frameAccum = 0.0
        downButtons = 0; shutterHeld = false; shutterDialHeld = false
        prevShutterRaw = false; shutterHoldFrames = 0
        cameraActiveRecentFrames = 0
        pendingPcm = null
        powerUp()
    }

    override fun stepFrame(
        btnMask: Int,
        rtcMult: Int,
        stayAwake: Boolean,
        wallRelSec: Double,
        outPixels: IntArray
    ): ByteArray {
        downButtons = btnMask and 7
        val rawShutter = ((btnMask and 8) != 0) || shutterDialHeld
        // TamaCube INPUT_TAP_MS (~150ms = 9 frames at 60Hz): Pix polls shutter 3x in a row
        if (rawShutter && !prevShutterRaw) {
            shutterHoldFrames = 9
        }
        prevShutterRaw = rawShutter
        if (rawShutter) {
            shutterHeld = true
            if (shutterHoldFrames > 0) shutterHoldFrames--
        } else if (shutterHoldFrames > 0) {
            shutterHeld = true
            shutterHoldFrames--
        } else {
            shutterHeld = false
        }
        if (cameraActiveRecentFrames > 0 && !capOn()) {
            cameraActiveRecentFrames--
        }
        val mult = rtcMult.coerceIn(1, 4)
        // Pix runs natively at 75 Hz; advance 75/60 = 1.25 Pix frames per 60 Hz Android frame
        frameAccum += (FPS.toDouble() / 60.0) * mult.toDouble()
        val deadlineNs = System.nanoTime() + 22_000_000L
        var stepped = 0
        while (frameAccum >= 1.0 && stepped < 4) {
            stepOnePixFrame()
            frameAccum -= 1.0
            stepped++
            if (System.nanoTime() >= deadlineNs) {
                frameAccum = frameAccum.coerceAtMost(1.0)
                break
            }
        }
        ppu.renderArgb(powerOn, outPixels)
        val nSamples = audio.take(pcmScratch, powerOn, cpu.cycles, cpuHz())
        if (nSamples > 0) {
            pendingPcm = pcmScratch.copyOf(nSamples)
        }
        return ByteArray(0)
    }

    override fun drainPcmSamples(): Pair<ShortArray, Int>? {
        val out = pendingPcm ?: return null
        pendingPcm = null
        return out to AUDIO_RATE
    }

    override fun syncClock(year: Int, month: Int, day: Int, dow: Int, hour24: Int, minute: Int, second: Int) {
        var secs = secsFromCivil(year, month, day, hour24, minute, second)
        val savedMin = savedFlashTimestampSec()
        if (savedMin > 0L && secs < savedMin) {
            secs = savedMin
        }
        rtcOffset = secs * PIX_TICKS_PER_SECOND - clockTicks
        rtcHasAlarmChecked = false
    }

    internal fun isPoweredOn(): Boolean = powerOn

    internal fun readHostMemory(addr: Int, dst: ByteArray, len: Int = dst.size): Boolean {
        if (!mem.isMapped(addr, len)) return false
        mem.hostRead(addr, dst, 0, len)
        return true
    }

    internal fun writeHostMemory(addr: Int, src: ByteArray, len: Int = src.size): Boolean {
        if (!mem.isMapped(addr, len)) return false
        mem.hostWrite(addr, src, 0, len)
        return true
    }

    override fun setDialEvent(delta: Int, pressed: Boolean) {
        // Shutter button on Pix top shell can also be triggered via dial-press / shutter input
        shutterDialHeld = pressed
        if (pressed) shutterHoldFrames = maxOf(shutterHoldFrames, 9)
    }

    // ---- Flash Overlay (.sav) & Save State Serialization ----

    private fun loadFlashOverlay(savPath: String?) {
        if (savPath.isNullOrBlank()) return
        val f = File(savPath)
        if (!f.isFile || f.length() < 12L) return
        runCatching {
            val inp = DataInputStream(ByteArrayInputStream(f.readBytes()))
            val magic = ByteArray(SAV_MAGIC.size)
            inp.readFully(magic)
            if (!magic.contentEquals(SAV_MAGIC)) return
            val savedRomId = inp.readInt()
            if (savedRomId != romId) return
            val pageCount = inp.readInt().coerceIn(0, PixMemory.PIX_FLASH_PAGES)
            val buf = ByteArray(4096)
            for (i in 0 until pageCount) {
                val pg = inp.readInt()
                inp.readFully(buf)
                if (pg in 0 until PixMemory.PIX_FLASH_PAGES) {
                    buf.copyInto(mem.flash, pg shl 12)
                    mem.flashDirty[pg] = true
                }
            }
        }
    }

    override fun flushSave(savPath: String?): Boolean {
        val targetPath = savPath?.takeIf { it.isNotBlank() } ?: defaultSavPath ?: return false
        var dirtyCount = 0
        for (d in mem.flashDirty) if (d) dirtyCount++
        if (dirtyCount == 0) return true
        return runCatching {
            val baos = ByteArrayOutputStream(16 + dirtyCount * 4100)
            val out = DataOutputStream(baos)
            out.write(SAV_MAGIC)
            out.writeInt(romId)
            out.writeInt(dirtyCount)
            for (pg in 0 until PixMemory.PIX_FLASH_PAGES) {
                if (mem.flashDirty[pg]) {
                    out.writeInt(pg)
                    out.write(mem.flash, pg shl 12, 4096)
                }
            }
            out.flush()
            val target = File(targetPath)
            target.parentFile?.mkdirs()
            val tmp = File("${target.absolutePath}.tmp")
            tmp.writeBytes(baos.toByteArray())
            if (!tmp.renameTo(target)) {
                target.writeBytes(baos.toByteArray())
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    override fun exportStateBytes(): ByteArray? = runCatching {
        val baos = ByteArrayOutputStream(256 * 1024)
        val out = DataOutputStream(baos)
        out.write(STATE_MAGIC)
        out.writeInt(romId)
        out.writeBoolean(powerOn)
        out.writeLong(clockTicks)
        out.write(rtcRegs)
        out.writeInt(rtcPtr); out.writeBoolean(rtcFirst); out.writeBoolean(rtcSetting)
        out.writeLong(rtcOffset); out.writeBoolean(rtcHasTimerFrom); out.writeLong(rtcTimerFrom)
        out.writeBoolean(rtcHasAlarmChecked); out.writeLong(rtcAlarmChecked)
        out.writeInt(ioMap.size)
        for ((k, v) in ioMap) { out.writeInt(k); out.writeInt(v) }
        for (t in timers) { out.writeBoolean(t.running); out.writeLong(t.base); out.writeLong(t.t0) }
        for (b in i2c) { out.writeInt(b.ctrl); out.writeInt(b.stat); out.writeInt(b.rx); out.writeInt(b.dev); out.writeInt(b.phase) }
        cpu.writeState(out)
        audio.writeState(out)
        mem.writeState(out)
        out.flush()
        baos.toByteArray()
    }.getOrNull()

    override fun importStateBytes(stateBytes: ByteArray): Boolean = runCatching {
        if (stateBytes.size < STATE_MAGIC.size + 4) return false
        val inp = DataInputStream(ByteArrayInputStream(stateBytes))
        val magic = ByteArray(STATE_MAGIC.size)
        inp.readFully(magic)
        if (!magic.contentEquals(STATE_MAGIC)) return false
        if (inp.readInt() != romId) return false
        powerOn = inp.readBoolean()
        clockTicks = inp.readLong()
        inp.readFully(rtcRegs)
        rtcPtr = inp.readInt(); rtcFirst = inp.readBoolean(); rtcSetting = inp.readBoolean()
        rtcOffset = inp.readLong(); rtcHasTimerFrom = inp.readBoolean(); rtcTimerFrom = inp.readLong()
        rtcHasAlarmChecked = inp.readBoolean(); rtcAlarmChecked = inp.readLong()
        ioMap.clear()
        val ioCount = inp.readInt().coerceIn(0, 8192)
        for (i in 0 until ioCount) {
            val k = inp.readInt(); val v = inp.readInt()
            ioMap[k] = v
        }
        for (t in timers) { t.running = inp.readBoolean(); t.base = inp.readLong(); t.t0 = inp.readLong() }
        for (b in i2c) { b.ctrl = inp.readInt(); b.stat = inp.readInt(); b.rx = inp.readInt(); b.dev = inp.readInt(); b.phase = inp.readInt() }
        cpu.readState(inp)
        audio.readState(inp)
        mem.readState(inp)
        applyIdleHooks()
        frameAccum = 0.0
        true
    }.getOrDefault(false)

    override fun destroy() {
        flushSave(null)
    }
}
