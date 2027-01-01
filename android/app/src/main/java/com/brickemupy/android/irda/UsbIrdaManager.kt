package com.brickemupy.android.irda

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.brickemupy.android.cores.ExternalIrBridge
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Real hardware USB IR / IrDA transceiver driver & bidirectional live link bridge for connecting
 * Emugotchi with physical Tamagotchi toys (Connection V3, Uratama, Plus Color / Hexagontchi,
 * iD, iD L, P's, M!x, ON / Meets / Some).
 *
 * Ported from `chrispilot2293/Irdroid-USB` (`IrToyDriver`, `Mcs7780Driver`, `UsbUirtAndSerialDriver`,
 * `IrdaSirFraming`, `UsbIrDeviceManager`) using pure Android SDK `android.hardware.usb` APIs:
 *  - Exclusive TX/RX USB endpoint arbitration (RX polling never steals IR Toy `0x3E` handshakes!)
 *  - Firmware rev > 224 automatic separate TX (`'n'`) / RX (`'m'`) mode switching on Irdroid-USB
 *  - Byte-stream coalescing & envelope tail-flush timer so 1-byte / 1-pulse core TX calls fire
 *    complete, hardware-timed IR LED bursts immediately
 *  - MCS7780 2-byte length header framing & CIR/SIR carrier synthesis
 *  - Bidirectional IR RX decoding (both raw GPIO-IR envelopes AND 8N1 UART-IR bytes)
 */
enum class UsbIrdaFamily(val displayName: String) {
    IRTOY("Irdroid USB / IR Toy"),
    MCS7780("MosChip MCS7780 Fast IrDA"),
    SERIAL_IRDA("Serial IrDA / USB-UIRT")
}

data class UsbIrdaDeviceInfo(
    val deviceId: Int,
    val usbDevice: UsbDevice,
    val vid: Int,
    val pid: Int,
    val displayName: String,
    val family: UsbIrdaFamily,
    val hasPermission: Boolean
) {
    val vidPidHex: String get() = "%04X:%04X".format(vid, pid)
}

data class UsbIrdaState(
    val discoveredDevices: List<UsbIrdaDeviceInfo> = emptyList(),
    val connectedDevice: UsbIrdaDeviceInfo? = null,
    val firmwareInfo: String? = null,
    val isConnecting: Boolean = false,
    val txCount: Long = 0L,
    val rxCount: Long = 0L,
    val statusText: String = "No USB IR transceiver attached",
    val activeProtocol: String = "Auto",
    val diagnosticEnabled: Boolean = true,
    val manualBaudOverride: Int? = null,
    val mcsSir16us: Boolean = true,
    val lastRxSummary: String = "Waiting for incoming IR signal…",
    val diagnosticLogLines: List<String> = emptyList()
)

/** Pure-Kotlin IR Toy / MCS7780 / IrDA pulse & SIR codec utilities (unit-testable off-device). */
object IrdaPulseCodec {
    /** Irdroid USB / DP USB IR Toy v2 timer tick resolution (21.3333 µs). */
    const val IRTOY_TICK_US: Double = 21.3333333

    const val SIR_BOF: Byte = 0xC0.toByte()
    const val SIR_EOF: Byte = 0xC1.toByte()
    const val SIR_CE: Byte = 0x7D.toByte()
    const val SIR_XOR: Int = 0x20

    // Tamagotchi Connection V3 / Uratama exact pulse-width IR timings (4.096 MHz SPLB32 CON_V3_IR)
    private const val CON_AGC_MARK_US = 9334
    private const val CON_AGC_SPACE_US = 2419
    private const val CON_BIT_MARK_US = 432
    private const val CON_BIT0_SPACE_US = 754
    private const val CON_BIT1_SPACE_US = 1345
    private const val CON_BIT_THRESHOLD_US = 1050
    private const val CON_AGC_MIN_MARK_US = 1200

    /** Computes PIC18F2550 Timer2 PR2 value for a given IR carrier frequency (default 38 kHz). */
    fun computeIrToyPr2(frequencyHz: Int): Int {
        val clamped = frequencyHz.coerceIn(12_000, 100_000)
        return ((48_000_000.0 / (16.0 * clamped)) - 1.0).roundToInt().coerceIn(10, 255)
    }

    /** Encodes alternating mark/space microsecond durations into IR Toy 16-bit big-endian ticks + `FF FF`. */
    fun encodeIrToyTimings(patternUs: IntArray): ByteArray {
        val out = ByteArrayOutputStream(patternUs.size * 2 + 2)
        for (us in patternUs) {
            if (us <= 0 || us >= 1_397_861) continue
            val ticks = (us / IRTOY_TICK_US).roundToInt().coerceIn(1, 0xFFFE)
            out.write((ticks ushr 8) and 0xFF)
            out.write(ticks and 0xFF)
        }
        out.write(0xFF)
        out.write(0xFF)
        return out.toByteArray()
    }

    /** Decodes IR Toy big-endian 16-bit tick pairs into microsecond durations until `FF FF` sentinel. */
    fun decodeIrToyTimings(raw: ByteArray, length: Int = raw.size): IntArray {
        val out = ArrayList<Int>(length / 2)
        var i = 0
        while (i + 1 < length) {
            val ticks = ((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF)
            i += 2
            if (ticks == 0xFFFF || ticks == 0) break
            out.add((ticks * IRTOY_TICK_US).roundToInt().coerceAtLeast(1))
        }
        return out.toIntArray()
    }

    /**
     * Encodes Tamagotchi Connection V3 / Uratama packet bytes into exact 38 kHz pulse-width IR
     * timings (AGC header 9334/2419 µs + LSB-first 432 µs marks with 754/1345 µs bit spaces).
     */
    fun encodeConnectionPulseWidthBytes(bytes: ByteArray): IntArray {
        if (bytes.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>(2 + bytes.size * 16 + 1)
        out.add(CON_AGC_MARK_US)
        out.add(CON_AGC_SPACE_US)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            for (bit in 0 until 8) {
                out.add(CON_BIT_MARK_US)
                out.add(if (((v ushr bit) and 1) != 0) CON_BIT1_SPACE_US else CON_BIT0_SPACE_US)
            }
        }
        out.add(CON_BIT_MARK_US) // Final stop burst
        return out.toIntArray()
    }

    /**
     * Decodes alternating mark/space microsecond pulses from a physical Tamagotchi Connection V3 /
     * Uratama toy back into packet bytes (inverse of [encodeConnectionPulseWidthBytes]).
     */
    fun decodeConnectionPulseWidthBytes(pulsesUs: IntArray): ByteArray {
        if (pulsesUs.size < 16) return ByteArray(0)
        val out = ByteArrayOutputStream(pulsesUs.size / 16 + 2)
        var curByte = 0
        var bitCount = 0
        var i = 0
        while (i + 1 < pulsesUs.size) {
            val mark = pulsesUs[i]
            val space = pulsesUs[i + 1]
            i += 2
            if (mark >= CON_AGC_MIN_MARK_US) {
                // AGC header or packet boundary resets bit accumulator
                curByte = 0
                bitCount = 0
                continue
            }
            if (space > 6000) {
                // Inter-packet silence
                curByte = 0
                bitCount = 0
                continue
            }
            curByte = curByte ushr 1
            if (space > CON_BIT_THRESHOLD_US) {
                curByte = curByte or 0x80
            }
            bitCount++
            if (bitCount == 8) {
                out.write(curByte and 0xFF)
                curByte = 0
                bitCount = 0
            }
        }
        return out.toByteArray()
    }

    /** Strips mandatory 2-byte FTDI modem-status headers from every 64-byte USB bulk-IN packet. */
    fun stripFtdiStatusHeaders(raw: ByteArray, length: Int = raw.size, packetSize: Int = 64): ByteArray {
        if (length <= 2) return ByteArray(0)
        val out = ByteArrayOutputStream(length)
        var off = 0
        while (off < length) {
            val chunkEnd = minOf(off + packetSize, length)
            val dataStart = off + 2
            if (dataStart < chunkEnd) {
                out.write(raw, dataStart, chunkEnd - dataStart)
            }
            off = chunkEnd
        }
        return out.toByteArray()
    }

    /**
     * Encodes raw UART 8N1 bytes into 38 kHz modulated mark/space microsecond pulses (IrDA SIR
     * active-low 0-bits) so Irdroid-USB IR Toy can transmit UART-IR bytes to physical Tamagotchis.
     */
    fun encodeUartBytesToPulsesUs(bytes: ByteArray, baudRate: Int): IntArray {
        val baud = baudRate.coerceIn(1200, 115200)
        val bitUs = (1_000_000.0 / baud.toDouble()).roundToInt().coerceAtLeast(9)
        // Use a robust minimum mark width (>= 22 us / 1 IR Toy tick) so PIC18F2550 IR Toy LED always fires
        val pulseUs = ((bitUs * 3) / 16).coerceAtLeast(22).coerceAtMost(bitUs - 4)
        val restUs = (bitUs - pulseUs).coerceAtLeast(4)
        val pulses = ArrayList<Int>(bytes.size * 18)
        var pendingSpace = 0

        fun emitZeroBit() {
            if (pulses.isNotEmpty() && pendingSpace > 0) {
                pulses.add(pendingSpace)
                pendingSpace = 0
            }
            pulses.add(pulseUs)
            pendingSpace = restUs
        }

        fun emitOneBit() {
            pendingSpace += bitUs
        }

        for (b in bytes) {
            val v = b.toInt() and 0xFF
            // Start bit (0)
            emitZeroBit()
            // 8 data bits LSB-first
            for (bit in 0 until 8) {
                if (((v ushr bit) and 1) == 0) emitZeroBit() else emitOneBit()
            }
            // Stop bit (1)
            emitOneBit()
        }
        if (pulses.isNotEmpty() && pendingSpace > 0) {
            pulses.add(pendingSpace)
        }
        return pulses.toIntArray()
    }

    /**
     * Best-effort decoder from alternating mark/space microsecond pulse trains back to 8N1 UART-IR
     * bytes (inverse of [encodeUartBytesToPulsesUs]) for physical Tamagotchi -> IR Toy RX.
     */
    fun decodePulsesUsToUartBytes(pulsesUs: IntArray, baudRate: Int): ByteArray {
        if (pulsesUs.size < 2) return ByteArray(0)
        val baud = baudRate.coerceIn(1200, 115200)
        val bitUs = 1_000_000.0 / baud.toDouble()
        val out = ByteArrayOutputStream(pulsesUs.size / 4 + 4)

        // Build mark timestamps relative to start
        val markStarts = ArrayList<Double>(pulsesUs.size / 2 + 1)
        var t = 0.0
        var i = 0
        while (i < pulsesUs.size) {
            val mark = pulsesUs[i].toDouble()
            val space = if (i + 1 < pulsesUs.size) pulsesUs[i + 1].toDouble() else bitUs * 2.0
            markStarts.add(t)
            t += mark + space
            i += 2
        }
        if (markStarts.isEmpty()) return ByteArray(0)

        var mIdx = 0
        while (mIdx < markStarts.size) {
            // Start bit is at markStarts[mIdx]
            val startT = markStarts[mIdx]
            mIdx++
            var byteVal = 0xFF
            while (mIdx < markStarts.size) {
                val delta = markStarts[mIdx] - startT
                val slot = (delta / bitUs).roundToInt()
                if (slot in 1..8) {
                    byteVal = byteVal and (1 shl (slot - 1)).inv()
                    mIdx++
                } else if (slot >= 9) {
                    break
                } else {
                    mIdx++
                }
            }
            out.write(byteVal and 0xFF)
        }
        return out.toByteArray()
    }

    /** Snaps any UART baud rate to the nearest standard MosChip MCS7780 SIR baud rate. */
    fun snapMcs7780Baud(baudRate: Int): Int = when {
        baudRate <= 4_800 -> 2_400
        baudRate <= 14_400 -> 9_600
        baudRate <= 28_800 -> 19_200
        baudRate <= 48_000 -> 38_400
        baudRate <= 86_400 -> 57_600
        else -> 115_200
    }

    /** Encodes a SIR baud rate into MCS7780 `MCS_MODE_REG` bits `[7:5]` (`MCS_SPEED_MASK = 0x00E0`). */
    fun mcs7780SpeedBits(baudRate: Int): Int = when (snapMcs7780Baud(baudRate)) {
        2_400 -> 0 shl 5
        9_600 -> 1 shl 5
        19_200 -> 2 shl 5
        38_400 -> 3 shl 5
        57_600 -> 4 shl 5
        else -> 5 shl 5 // 115200
    }

    /**
     * Verifies an IrDA SIR 1.1 frame body (with `0x7D` CE escaping, without outer BOF `0xC0` / EOF `0xC1`)
     * against the standard CRC-16/X.25 residue (`GOOD_FCS = 0xF0B8`).
     */
    fun verifySirFcs(escapedBody: ByteArray): Boolean {
        if (escapedBody.size < 4) return false
        var fcs = 0xFFFF
        var escaped = false
        var unescapedCount = 0
        for (raw in escapedBody) {
            val u = raw.toInt() and 0xFF
            if (escaped) {
                fcs = crc16Step(fcs, u xor SIR_XOR)
                escaped = false
                unescapedCount++
            } else if (u == 0x7D) {
                escaped = true
            } else {
                fcs = crc16Step(fcs, u)
                unescapedCount++
            }
        }
        return unescapedCount >= 4 && fcs == 0xF0B8
    }

    /**
     * Per Linux `drivers/net/irda/mcs7780.c` (`mcs_receive_irq`) and `Irdroid-USB` `Mcs7780Driver.kt`,
     * the MCS7780 hardware SIR framer strips BOF (`0xC0`) and EOF (`0xC1`) before delivering a received
     * frame over USB Bulk-IN. Emulated Tamagotchi UARTs read raw serial bytes and expect `0xC0`...`0xC1`,
     * so restore them when absent.
     */
    fun restoreMcsSirFraming(payload: ByteArray): ByteArray {
        if (payload.isEmpty()) return payload
        val last = payload[payload.size - 1].toInt() and 0xFF
        var firstNonFf = 0
        while (firstNonFf < payload.size && (payload[firstNonFf].toInt() and 0xFF) == 0xFF) {
            firstNonFf++
        }
        val alreadyFramed = firstNonFf < payload.size &&
            (payload[firstNonFf].toInt() and 0xFF) == 0xC0 &&
            last == 0xC1
        if (alreadyFramed) {
            if (firstNonFf >= 4) return payload
            val pad = 4 - firstNonFf
            val out = ByteArray(pad + payload.size)
            for (i in 0 until pad) out[i] = 0xFF.toByte()
            System.arraycopy(payload, 0, out, pad, payload.size)
            return out
        }
        // Prepend 4 leading 0xFF XBOF wake bytes so an emulated Tamagotchi in Stand-By wakes
        // cleanly on the first XBOF while keeping 0xC0..0xC1 completely intact for UART RX.
        val xbofCount = 4
        val out = ByteArray(xbofCount + payload.size + 2)
        for (i in 0 until xbofCount) out[i] = 0xFF.toByte()
        out[xbofCount] = SIR_BOF
        System.arraycopy(payload, 0, out, xbofCount + 1, payload.size)
        out[out.size - 1] = SIR_EOF
        return out
    }

    /** Wraps raw SIR bytes with MosChip MCS7780's mandatory 2-byte little-endian packet length header. */
    fun wrapMcsPacket(sirBytes: ByteArray): ByteArray {
        val totalLen = sirBytes.size + 2
        val packet = ByteArray(totalLen)
        packet[0] = (totalLen and 0xFF).toByte()
        packet[1] = ((totalLen ushr 8) and 0xFF).toByte()
        System.arraycopy(sirBytes, 0, packet, 2, sirBytes.size)
        return packet
    }

    /** Wraps an IrDA payload with SIR BOF (`0xC0`), CE (`0x7D`) escaping, CRC-16/X.25, and EOF (`0xC1`). */
    fun wrapSirFrame(payload: ByteArray, xbofCount: Int = 6): ByteArray {
        val out = ByteArrayOutputStream(payload.size * 2 + xbofCount + 6)
        repeat(xbofCount.coerceIn(1, 16)) { out.write(0xFF) }
        out.write(SIR_BOF.toInt() and 0xFF)
        var fcs = 0xFFFF
        fun writeEscaped(b: Int) {
            val u = b and 0xFF
            if (u == 0xC0 || u == 0xC1 || u == 0x7D) {
                out.write(0x7D)
                out.write(u xor SIR_XOR)
            } else {
                out.write(u)
            }
        }
        for (raw in payload) {
            val u = raw.toInt() and 0xFF
            fcs = crc16Step(fcs, u)
            writeEscaped(u)
        }
        val finalFcs = fcs.inv() and 0xFFFF
        writeEscaped(finalFcs and 0xFF)
        writeEscaped((finalFcs ushr 8) and 0xFF)
        out.write(SIR_EOF.toInt() and 0xFF)
        return out.toByteArray()
    }

    /** Analyzes an incoming IR pulse train and produces a human-readable diagnostic signature. */
    fun analyzePulseFrame(pulsesUs: IntArray): String {
        if (pulsesUs.isEmpty()) return "Empty pulse frame"
        val marks = ArrayList<Int>(pulsesUs.size / 2 + 1)
        val spaces = ArrayList<Int>(pulsesUs.size / 2 + 1)
        for (i in pulsesUs.indices) {
            if ((i and 1) == 0) marks.add(pulsesUs[i]) else spaces.add(pulsesUs[i])
        }
        val minMark = marks.minOrNull() ?: 0
        val maxMark = marks.maxOrNull() ?: 0
        val firstPairs = pulsesUs.take(12).joinToString(",")
        val conBytes = decodeConnectionPulseWidthBytes(pulsesUs)
        val kind = when {
            maxMark in 6500..13000 && conBytes.isNotEmpty() ->
                "Connection V3/Uratama Pulse-Width (${conBytes.size}B: ${toHex(conBytes, 16)})"
            maxMark in 600..5500 && minMark >= 180 ->
                "GPIO-IR Envelope (+C / Vintage, marks ${minMark}-${maxMark}us)"
            minMark <= 180 && pulsesUs.size >= 4 -> {
                val u19 = decodePulsesUsToUartBytes(pulsesUs, 19_200)
                val u96 = decodePulsesUsToUartBytes(pulsesUs, 9_600)
                "IrDA SIR UART (19.2k:${toHex(u19, 10)} | 9.6k:${toHex(u96, 10)})"
            }
            else -> "Raw IR burst (${pulsesUs.size} edges, marks ${minMark}-${maxMark}us)"
        }
        return "$kind | us=[$firstPairs${if (pulsesUs.size > 12) ",…" else ""}]"
    }

    fun toHex(bytes: ByteArray, maxBytes: Int = 64): String {
        if (bytes.isEmpty()) return "[]"
        val n = minOf(bytes.size, maxBytes)
        val sb = StringBuilder(n * 3 + 4)
        for (i in 0 until n) {
            if (i > 0) sb.append(' ')
            sb.append("%02X".format(bytes[i].toInt() and 0xFF))
        }
        if (bytes.size > maxBytes) sb.append("…(+${bytes.size - maxBytes})")
        return sb.toString()
    }

    /** Parsed IrDA 1.1 IrLAP control frame metadata for automatic SIR baud tracking. */
    data class IrLapFrameInfo(
        val kind: String,
        val negotiatedBaud: Int? = null
    )

    /**
     * Inspects a SIR-framed (`FF..C0..C1`) or MCS7780-stripped raw IrLAP frame to identify
     * discovery (`XID`), connection negotiation (`SNRM` / `UA` TLV PI=0x01 baud rate bitmask),
     * or disconnect (`DISC` / `DM`) frames for ON / Meets / M!x / iD hardware IrDA speed control.
     */
    fun inspectIrLapFrame(frame: ByteArray): IrLapFrameInfo? {
        if (frame.size < 4) return null
        // Skip leading 0xFF XBOFs and optional 0xC0 BOF
        var start = 0
        while (start < frame.size && (frame[start].toInt() and 0xFF) == 0xFF) start++
        if (start < frame.size && (frame[start].toInt() and 0xFF) == 0xC0) start++
        var end = frame.size
        if (end > start && (frame[end - 1].toInt() and 0xFF) == 0xC1) end--
        if (end - start < 4) return null

        // Unescape 0x7D CE bytes into clean IrLAP frame bytes (strip trailing 2-byte FCS)
        val unescaped = ByteArray(end - start)
        var uLen = 0
        var esc = false
        for (i in start until end) {
            val b = frame[i].toInt() and 0xFF
            if (esc) {
                unescaped[uLen++] = (b xor SIR_XOR).toByte()
                esc = false
            } else if (b == 0x7D) {
                esc = true
            } else {
                unescaped[uLen++] = b.toByte()
            }
        }
        val bodyLen = (uLen - 2).coerceAtLeast(0)
        if (bodyLen < 2) return null

        val ctrl = unescaped[1].toInt() and 0xEF // clear P/F bit (bit 4)
        return when (ctrl) {
            0x2F, 0xAF -> IrLapFrameInfo("XID", 9_600)
            0x43, 0x0F -> IrLapFrameInfo("DISC", 9_600)
            0x83 -> {
                // SNRM: [0]=addr [1]=ctrl(0x93) [2..5]=src [6..9]=dst [10]=connAddr [11..]=NegParams TLVs
                val baud = parseIrLapBaudTlv(unescaped, 11, bodyLen)
                IrLapFrameInfo("SNRM", baud)
            }
            0x63 -> {
                // UA: [0]=addr [1]=ctrl(0x73) [2..5]=src [6..9]=dst [10..]=NegParams TLVs
                val baud = parseIrLapBaudTlv(unescaped, 10, bodyLen)
                IrLapFrameInfo("UA", baud)
            }
            else -> null
        }
    }

    private fun parseIrLapBaudTlv(buf: ByteArray, tlvStart: Int, bodyLen: Int): Int? {
        var i = tlvStart
        while (i + 2 <= bodyLen) {
            val pi = buf[i].toInt() and 0xFF
            val pl = buf[i + 1].toInt() and 0xFF
            if (i + 2 + pl > bodyLen) break
            if (pi == 0x01 && pl >= 1) {
                val mask = buf[i + 2].toInt() and 0xFF
                return when {
                    (mask and 0x20) != 0 -> 115_200
                    (mask and 0x10) != 0 -> 57_600
                    (mask and 0x08) != 0 -> 38_400
                    (mask and 0x04) != 0 -> 19_200
                    (mask and 0x02) != 0 -> 9_600
                    (mask and 0x01) != 0 -> 2_400
                    else -> null
                }
            }
            i += 2 + pl
        }
        return null
    }

    private fun crc16Step(crcIn: Int, byteVal: Int): Int {
        var crc = crcIn xor (byteVal and 0xFF)
        repeat(8) {
            crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8408 else (crc ushr 1)
        }
        return crc and 0xFFFF
    }
}

class UsbIrdaManager(
    private val context: Context,
    private val onStateChanged: (UsbIrdaState) -> Unit,
    private val onHardwareIrUartRx: (ByteArray) -> Unit,
    private val onHardwareIrEnvelopeRx: (gapUs: Int, markUs: Int) -> Unit
) : ExternalIrBridge {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.brickemupy.android.ACTION_USB_IRDA_PERMISSION"
        private const val USB_TIMEOUT_MS = 500
        private const val IRTOY_BUFFER_SIZE = 62

        // Authentic MosChip / ASIX MCS7780 (9710:7780) register map (Linux mcs7780.h + Irdroid-USB Mcs7780Driver.kt)
        private const val MCS_RD_RTYPE = 0xC0
        private const val MCS_WR_RTYPE = 0x40
        private const val MCS_RDREQ = 0x0F
        private const val MCS_WRREQ = 0x0E
        private const val MCS_MODE_REG = 0x00
        private const val MCS_FIR = 0x0001
        private const val MCS_SIR16US = 0x0002
        private const val MCS_BBTG = 0x0004
        private const val MCS_ASK = 0x0008
        private const val MCS_SPEED_MASK = 0x00E0
        private const val MCS_PLLPWDN = 0x0100
        private const val MCS_DRIVER = 0x0200
        private const val MCS_DTD = 0x0400
        private const val MCS_SIPEN = 0x1000
        private const val MCS_RESET = 0x8000
        private const val MCS_XCVR_REG = 0x02
        private const val MCS_MODE0 = 0x0001
        private const val MCS_STFIR = 0x0002
        private const val MCS_XCVR_CONF = 0x0004
        private const val MCS_RXFAST = 0x0008
        private const val MCS_TXCUR_SHIFT = 4
        private const val MCS_TXCUR_MASK = 0x0070
        private const val MCS_MODE1 = 0x0080
        private const val MCS_MINRXPW_REG = 0x04
        private const val MCS_RESV_REG = 0x07
        private const val MCS_IRINTX = 0x0001

        private val CMD_IRTOY_RESET = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00)
        private val CMD_IRTOY_VERSION = byteArrayOf('v'.code.toByte())
        private val CMD_IRTOY_SAMPLE = byteArrayOf('s'.code.toByte())
        private val CMD_IRTOY_REC_MODE = byteArrayOf('m'.code.toByte())
        private val CMD_IRTOY_TX_MODE = byteArrayOf('n'.code.toByte())
        private val CMD_IRTOY_TRANSMIT = byteArrayOf(0x03)
        private val CMD_IRTOY_BYTE_COUNT = byteArrayOf(0x24)
        private val CMD_IRTOY_NOTIFY = byteArrayOf(0x25)
        private val CMD_IRTOY_HANDSHAKE = byteArrayOf(0x26)

        fun classifyDevice(device: UsbDevice): Pair<String, UsbIrdaFamily>? {
            val vid = device.vendorId
            val pid = device.productId
            return when {
                vid == 0x04D8 && (pid == 0xFD08 || pid == 0xF58B) ->
                    "Irdroid USB / IR Toy (%04X:%04X)".format(vid, pid) to UsbIrdaFamily.IRTOY
                vid == 0x9710 && pid == 0x7780 ->
                    "MosChip MCS7780 Fast IrDA" to UsbIrdaFamily.MCS7780
                vid == 0x0403 && pid == 0xF850 ->
                    "USB-UIRT IR Transceiver" to UsbIrdaFamily.SERIAL_IRDA
                vid == 0x0403 && pid in listOf(0x6001, 0x6010, 0x6014, 0x6015) ->
                    "FTDI Serial IrDA Bridge" to UsbIrdaFamily.SERIAL_IRDA
                vid == 0x10C4 && pid == 0xEA60 ->
                    "CP210x Serial IrDA Bridge" to UsbIrdaFamily.SERIAL_IRDA
                vid == 0x1A86 && (pid == 0x7523 || pid == 0x55D4) ->
                    "CH340 Serial IrDA Bridge" to UsbIrdaFamily.SERIAL_IRDA
                vid == 0x067B && pid == 0x2303 ->
                    "PL2303 Serial IrDA Bridge" to UsbIrdaFamily.SERIAL_IRDA
                device.deviceClass == UsbConstants.USB_CLASS_COMM ->
                    (device.productName?.takeIf { it.isNotBlank() } ?: "USB CDC IrDA Adapter") to UsbIrdaFamily.IRTOY
                else -> null
            }
        }
    }

    private val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val ioScheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "EmugotchiUsbIrdaTx").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
    }
    private val rxRunning = AtomicBoolean(false)
    private val txPending = AtomicBoolean(false)
    private val mcsConfigPending = AtomicBoolean(false)
    @Volatile
    private var rxThread: Thread? = null

    private val connLock = Any()
    private val usbIoLock = Any()
    private var connection: UsbDeviceConnection? = null
    private val claimedInterfaces = CopyOnWriteArrayList<UsbInterface>()
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private var activeInfo: UsbIrdaDeviceInfo? = null
    private var separateTxRxMode: Boolean = false
    private var irToyInTxMode: Boolean = false
    private var lastBaudRate: Int = 9_600
    private var lastCarrierHz: Int = 38_000
    @Volatile
    private var lastActiveUartBaud: Int = 9_600
    @Volatile
    private var activeProtocolKey: String? = null
    @Volatile
    private var irLapActiveBaud: Int = 9_600
    @Volatile
    private var irLapPendingBaud: Int? = null
    @Volatile
    private var lastTxUptimeMs: Long = 0L
    @Volatile
    private var manualBaudOverride: Int? = null
    @Volatile
    private var mcsSir16usEnabled: Boolean = true

    // Live IrDA Diagnostic Analyzer ring buffer (for Controls tab & exportable troubleshooting logs)
    private val diagLock = Any()
    private val diagEntries = ArrayDeque<String>(240)
    @Volatile
    private var diagEnabled: Boolean = true
    private val diagTimeFmt = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)

    // Coalescing UART TX buffer (merges consecutive 1-byte core writes into one hardware IR frame)
    private val uartLock = Any()
    private val uartTxBuf = ByteArrayOutputStream(2048)
    private var uartTxBaud = 9_600
    private var uartFlushFuture: ScheduledFuture<*>? = null

    // Envelope accumulator for GPIO-IR devices (Plus Color, V3, Uratama) with guaranteed tail flush
    private val envLock = Any()
    private val envPulses = ArrayList<Int>(512)
    private var envCarrierHz = 38_000
    private var envFlushFuture: ScheduledFuture<*>? = null

    private var state = UsbIrdaState()
    private var receiverRegistered = false
    private var pendingConnectAfterPermission: UsbDevice? = null

    val currentState: UsbIrdaState get() = state
    val isConnected: Boolean get() = connection != null && epOut != null && activeInfo != null

    /**
     * Configures expected IR modulation & baud rate from the active emulated handheld so incoming
     * signals are decoded properly even when the physical Tamagotchi initiates communication first.
     */
    fun setActiveDeviceProtocol(protocolKey: String?) {
        activeProtocolKey = protocolKey
        irLapActiveBaud = 9_600
        irLapPendingBaud = null
        val (label, defaultBaud) = when (protocolKey) {
            "SPLB32_V3", "SPLB32_URATAMA" -> "Connection Pulse-Width (38kHz)" to 38_400
            "S1C33_PLUS_COLOR" -> "Plus Color GPIO-IR (38kHz)" to 38_400
            "S1C33_ID", "S1C33_IDL", "S1C33_PS" -> "iD / iD L / P's IrDA SIR (9.6k/115.2k)" to 9_600
            "IR_MIX_MEETS" -> "M!x / ON / Meets IrDA SIR (9.6k->Neg)" to 9_600
            else -> "Auto (9.6k SIR + Envelope)" to 9_600
        }
        val targetBaud = manualBaudOverride ?: defaultBaud
        lastActiveUartBaud = targetBaud
        applyLiveHardwareBaudAsync(targetBaud, reason = if (manualBaudOverride != null) "manual" else "protocol")
        appendDiag("CFG", "Protocol -> $label (baud=$targetBaud${if (manualBaudOverride != null) " MANUAL" else ""})")
        publishState(state.copy(activeProtocol = label))
    }

    /** Manually locks MCS7780 / Serial IrDA to a steady SIR baud rate (null = Auto). */
    fun setManualBaudOverride(baud: Int?) {
        val normalized = baud?.let { IrdaPulseCodec.snapMcs7780Baud(it) }
        manualBaudOverride = normalized
        publishState(state.copy(manualBaudOverride = normalized))
        if (normalized != null) {
            lastActiveUartBaud = normalized
            irLapActiveBaud = normalized
            irLapPendingBaud = null
            appendDiag("CFG", "Manual baud lock -> ${normalized}bps")
            applyLiveHardwareBaudAsync(normalized, reason = "manual", forceReapply = true)
        } else {
            appendDiag("CFG", "Manual baud lock -> Auto")
            setActiveDeviceProtocol(activeProtocolKey)
        }
    }

    /** Toggles MCS7780 SIR TX pulse width between 1.6us tweak (`true`) and standard 3/16 bit-time (`false`). */
    fun setMcsSir16us(enabled: Boolean) {
        if (mcsSir16usEnabled == enabled) return
        mcsSir16usEnabled = enabled
        publishState(state.copy(mcsSir16us = enabled))
        val target = manualBaudOverride ?: lastBaudRate
        appendDiag("CFG", "MCS7780 TX pulse -> ${if (enabled) "1.6us (SIR16US)" else "3/16 standard"}")
        applyLiveHardwareBaudAsync(target, reason = if (enabled) "pulse-1.6us" else "pulse-3/16", forceReapply = true)
    }

    override fun onEmulatedIrDiag(message: String) {
        if (message.isNotBlank()) {
            appendDiag("REG", message)
        }
    }

    override fun onEmulatedIrBaudChanged(baudRate: Int) {
        val clamped = baudRate.coerceIn(1200, 115_200)
        if (manualBaudOverride != null) {
            appendDiag("CFG", "ROM baud hint=${clamped}bps ignored (manual lock=${manualBaudOverride}bps)")
            return
        }
        // For ON / Meets / M!x (IR_MIX_MEETS), IrLAP frame negotiation (XID @ 9600 -> SNRM/UA TLV -> DISC @ 9600)
        // is authoritative — GPBT03's raw UART divisor register reports 115200 even during 9600 bps XID discovery!
        if (activeProtocolKey == "IR_MIX_MEETS") {
            appendDiag("CFG", "GPBT03 raw baud hint=${clamped}bps ignored (IrLAP active=${irLapActiveBaud}bps)")
            return
        }
        if (clamped == lastActiveUartBaud) return
        lastActiveUartBaud = clamped
        applyLiveHardwareBaudAsync(clamped, reason = "ROM")
    }

    private fun applyLiveHardwareBaudAsync(targetBaud: Int, reason: String, forceReapply: Boolean = false) {
        val info = activeInfo ?: return
        val conn = connection ?: return
        if (info.family != UsbIrdaFamily.MCS7780 && info.family != UsbIrdaFamily.SERIAL_IRDA) return
        val effectiveBaud = if (info.family == UsbIrdaFamily.MCS7780) {
            IrdaPulseCodec.snapMcs7780Baud(targetBaud)
        } else {
            targetBaud
        }
        if (!forceReapply && effectiveBaud == lastBaudRate) return
        txPending.set(true)
        mcsConfigPending.set(true)
        ioScheduler.execute {
            try {
                // Flush any queued frame (e.g. UA at 9600 bps) BEFORE changing hardware speed!
                flushUartTxBuffer()
                synchronized(usbIoLock) {
                    val activeConn = synchronized(connLock) { connection } ?: return@synchronized
                    val activeInf = synchronized(connLock) { activeInfo } ?: return@synchronized
                    if (activeConn !== conn) return@synchronized
                    runCatching {
                        when (activeInf.family) {
                            UsbIrdaFamily.MCS7780 -> {
                                val fw = switchMcs7780SpeedLocked(activeConn, effectiveBaud, forceReapply = forceReapply)
                                publishState(state.copy(firmwareInfo = fw))
                                appendDiag("CFG", "MCS7780 speed -> ${effectiveBaud}bps ($reason) | $fw")
                            }
                            UsbIrdaFamily.SERIAL_IRDA -> {
                                configureSerialBaud(activeConn, activeInf.vid, effectiveBaud)
                                lastBaudRate = effectiveBaud
                                appendDiag("CFG", "Serial IrDA speed -> ${effectiveBaud}bps ($reason)")
                            }
                            else -> Unit
                        }
                    }.onFailure { err ->
                        appendDiag("ERR", "Baud switch to ${effectiveBaud}bps failed: ${err.message}")
                    }
                }
            } finally {
                mcsConfigPending.set(false)
                txPending.set(false)
            }
        }
    }

    fun setDiagnosticEnabled(enabled: Boolean) {
        diagEnabled = enabled
        publishState(state.copy(diagnosticEnabled = enabled))
    }

    fun clearDiagnosticLogs() {
        synchronized(diagLock) {
            diagEntries.clear()
        }
        publishState(
            state.copy(
                diagnosticLogLines = emptyList(),
                lastRxSummary = "Log cleared — waiting for incoming IR signal…"
            )
        )
    }

    fun exportDiagnosticLogText(): String {
        val header = buildString {
            appendLine("=== Emugotchi USB IrDA Diagnostic Log ===")
            appendLine("Generated: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(java.util.Date())}")
            appendLine("Device: ${state.connectedDevice?.displayName ?: "Not connected"} (${state.connectedDevice?.vidPidHex ?: "N/A"})")
            appendLine("Driver: ${state.connectedDevice?.family?.displayName ?: "N/A"} | Firmware: ${state.firmwareInfo ?: "N/A"}")
            appendLine("Active Protocol: ${state.activeProtocol} | Baud: $lastActiveUartBaud (Manual: ${manualBaudOverride ?: "Auto"}) | Pulse: ${if (mcsSir16usEnabled) "1.6us" else "3/16"} | SeparateTXRX: $separateTxRxMode")
            appendLine("Counters: TX=${state.txCount} | RX=${state.rxCount}")
            appendLine("=========================================")
        }
        val lines = synchronized(diagLock) { diagEntries.toList() }
        return if (lines.isEmpty()) {
            "$header\n(No IR packets captured yet)\n"
        } else {
            header + "\n" + lines.joinToString("\n") + "\n"
        }
    }

    private fun appendDiag(dir: String, detail: String, rxSummary: String? = null) {
        if (!diagEnabled) return
        val ts = synchronized(diagTimeFmt) { diagTimeFmt.format(java.util.Date()) }
        val line = "[$ts] $dir | $detail"
        val snapshot: List<String>
        synchronized(diagLock) {
            if (diagEntries.size >= 200) diagEntries.removeFirst()
            diagEntries.addLast(line)
            snapshot = diagEntries.takeLast(60)
        }
        publishState(
            state.copy(
                diagnosticLogLines = snapshot,
                lastRxSummary = rxSummary ?: state.lastRxSummary
            )
        )
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    refreshDevices()
                    val pending = pendingConnectAfterPermission
                    pendingConnectAfterPermission = null
                    if (granted && dev != null && (pending == null || pending.deviceId == dev.deviceId)) {
                        connectDevice(dev)
                    } else if (!granted) {
                        publishState(state.copy(isConnecting = false, statusText = "USB permission denied"))
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    refreshDevices()
                    if (dev != null && classifyDevice(dev) != null && !isConnected) {
                        if (usbManager?.hasPermission(dev) == true) {
                            connectDevice(dev)
                        }
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (dev != null && activeInfo?.deviceId == dev.deviceId) {
                        disconnect()
                    }
                    refreshDevices()
                }
            }
        }
    }

    fun register() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        refreshDevices()
    }

    fun unregister() {
        disconnect()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(usbReceiver) }
            receiverRegistered = false
        }
    }

    fun refreshDevices(): List<UsbIrdaDeviceInfo> {
        val mgr = usbManager ?: return emptyList()
        val found = ArrayList<UsbIrdaDeviceInfo>()
        for (dev in mgr.deviceList.values) {
            val (name, family) = classifyDevice(dev) ?: continue
            found.add(
                UsbIrdaDeviceInfo(
                    deviceId = dev.deviceId,
                    usbDevice = dev,
                    vid = dev.vendorId,
                    pid = dev.productId,
                    displayName = name,
                    family = family,
                    hasPermission = mgr.hasPermission(dev)
                )
            )
        }
        val status = when {
            activeInfo != null -> "Connected: ${activeInfo!!.displayName}"
            found.isEmpty() -> "No USB IR/IrDA transceiver attached"
            else -> "${found.size} USB IR transceiver(s) ready"
        }
        publishState(state.copy(discoveredDevices = found, statusText = status))
        return found
    }

    fun connectOrRequestPermission(info: UsbIrdaDeviceInfo) {
        val mgr = usbManager ?: return
        if (mgr.hasPermission(info.usbDevice)) {
            connectDevice(info.usbDevice)
        } else {
            pendingConnectAfterPermission = info.usbDevice
            publishState(state.copy(isConnecting = true, statusText = "Requesting USB permission..."))
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(
                context,
                info.deviceId,
                Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
                flags
            )
            mgr.requestPermission(info.usbDevice, pi)
        }
    }

    fun connectDevice(device: UsbDevice) {
        val (name, family) = classifyDevice(device) ?: return
        val info = UsbIrdaDeviceInfo(
            deviceId = device.deviceId,
            usbDevice = device,
            vid = device.vendorId,
            pid = device.productId,
            displayName = name,
            family = family,
            hasPermission = usbManager?.hasPermission(device) == true
        )
        publishState(state.copy(isConnecting = true, statusText = "Connecting to ${info.displayName}..."))
        ioScheduler.execute {
            val result = openInternal(info)
            if (result.isSuccess) {
                val fw = result.getOrNull() ?: info.family.displayName
                publishState(
                    state.copy(
                        connectedDevice = info,
                        firmwareInfo = fw,
                        isConnecting = false,
                        statusText = "Connected: ${info.displayName} ($fw)"
                    )
                )
                startRxLoop(info.family)
            } else {
                publishState(
                    state.copy(
                        connectedDevice = null,
                        firmwareInfo = null,
                        isConnecting = false,
                        statusText = "Connect failed: ${result.exceptionOrNull()?.message ?: "USB error"}"
                    )
                )
            }
        }
    }

    fun disconnect() {
        rxRunning.set(false)
        txPending.set(false)
        mcsConfigPending.set(true)
        irLapActiveBaud = 9_600
        irLapPendingBaud = null
        synchronized(uartLock) {
            uartFlushFuture?.cancel(false)
            uartFlushFuture = null
            uartTxBuf.reset()
        }
        synchronized(envLock) {
            envFlushFuture?.cancel(false)
            envFlushFuture = null
            envPulses.clear()
        }
        rxThread?.interrupt()
        rxThread = null
        try {
            synchronized(usbIoLock) {
                synchronized(connLock) {
                    val conn = connection
                    if (conn != null) {
                        for (intf in claimedInterfaces) {
                            runCatching { conn.releaseInterface(intf) }
                        }
                        runCatching { conn.close() }
                    }
                    claimedInterfaces.clear()
                    connection = null
                    epIn = null
                    epOut = null
                    activeInfo = null
                    separateTxRxMode = false
                    irToyInTxMode = false
                }
            }
        } finally {
            mcsConfigPending.set(false)
        }
        publishState(
            state.copy(
                connectedDevice = null,
                firmwareInfo = null,
                isConnecting = false,
                statusText = if (state.discoveredDevices.isEmpty()) "No USB IR transceiver attached" else "Disconnected"
            )
        )
    }

    /** Fires a visible 38 kHz test burst through the USB IR LED so users can verify hardware TX on camera. */
    fun sendTestIrPulse() {
        if (!isConnected) return
        // 10 crisp 1.5 ms marks / 1.5 ms spaces (~30 ms burst clearly visible through any phone camera)
        val testPattern = IntArray(20) { 1500 }
        txPending.set(true)
        ioScheduler.execute {
            try {
                transmitEnvelopeBatchNow(testPattern, 38_000)
            } finally {
                txPending.set(false)
            }
        }
    }

    private fun openInternal(info: UsbIrdaDeviceInfo): Result<String> = runCatching {
        disconnect()
        val mgr = usbManager ?: throw IllegalStateException("USB Host unavailable")
        val conn = mgr.openDevice(info.usbDevice)
            ?: throw IllegalStateException("Could not open USB device")
        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        val claimed = ArrayList<UsbInterface>()
        for (i in 0 until info.usbDevice.interfaceCount) {
            val intf = info.usbDevice.getInterface(i)
            if (conn.claimInterface(intf, true)) {
                claimed.add(intf)
                for (e in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == UsbConstants.USB_DIR_IN && inEp == null) inEp = ep
                        if (ep.direction == UsbConstants.USB_DIR_OUT && outEp == null) outEp = ep
                    }
                }
            }
        }
        if (inEp == null || outEp == null) {
            for (intf in claimed) runCatching { conn.releaseInterface(intf) }
            conn.close()
            throw IllegalStateException("No USB bulk endpoints found")
        }
        synchronized(connLock) {
            connection = conn
            claimedInterfaces.addAll(claimed)
            epIn = inEp
            epOut = outEp
            activeInfo = info
        }
        synchronized(usbIoLock) {
            when (info.family) {
                UsbIrdaFamily.IRTOY -> initIrToy(conn, inEp, outEp)
                UsbIrdaFamily.MCS7780 -> initMcs7780(conn, inEp, outEp)
                UsbIrdaFamily.SERIAL_IRDA -> initSerialBridge(conn, info.vid, lastActiveUartBaud)
            }
        }
    }

    private fun drainInput(conn: UsbDeviceConnection, inEp: UsbEndpoint) {
        val scratch = ByteArray(256)
        repeat(4) {
            if (conn.bulkTransfer(inEp, scratch, scratch.size, 25) <= 0) return
        }
    }

    private fun initIrToy(conn: UsbDeviceConnection, inEp: UsbEndpoint, outEp: UsbEndpoint): String {
        // CDC ACM 115200 8N1 + DTR/RTS asserted (matching Irdroid-USB IrToyDriver.kt)
        val lineCoding = byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0x00, 0x00, 0x08)
        conn.controlTransfer(0x21, 0x20, 0, 0, lineCoding, lineCoding.size, USB_TIMEOUT_MS)
        conn.controlTransfer(0x21, 0x22, 0x03, 0, null, 0, USB_TIMEOUT_MS)

        conn.bulkTransfer(outEp, CMD_IRTOY_RESET, CMD_IRTOY_RESET.size, USB_TIMEOUT_MS)
        Thread.sleep(50)
        drainInput(conn, inEp)

        conn.bulkTransfer(outEp, CMD_IRTOY_VERSION, 1, USB_TIMEOUT_MS)
        Thread.sleep(40)
        val scratch = ByteArray(64)
        val vLen = conn.bulkTransfer(inEp, scratch, scratch.size, 200)
        val ver = if (vLen >= 4) String(scratch, 0, vLen, Charsets.US_ASCII).trim() else "IRToy"
        val revNum = ver.drop(1).filter { it.isDigit() }.toIntOrNull() ?: 0
        separateTxRxMode = revNum > 224

        // Enter sampling/TX mode & configure byte-count + notify + handshake + 38 kHz carrier
        enterIrToyTxMode(conn, inEp, outEp)
        if (separateTxRxMode) {
            // Switch into RX listen mode when idle; TX switches briefly to 'n' on demand
            enterIrToyRxMode(conn, inEp, outEp)
        }
        return if (separateTxRxMode) "$ver (TX/RX)" else "$ver (Sample)"
    }

    private fun enterIrToyTxMode(conn: UsbDeviceConnection, inEp: UsbEndpoint, outEp: UsbEndpoint) {
        val scratch = ByteArray(64)
        if (separateTxRxMode) {
            conn.bulkTransfer(outEp, CMD_IRTOY_RESET, CMD_IRTOY_RESET.size, USB_TIMEOUT_MS)
            Thread.sleep(20)
            drainInput(conn, inEp)
            conn.bulkTransfer(outEp, CMD_IRTOY_TX_MODE, 1, USB_TIMEOUT_MS)
            Thread.sleep(45)
            conn.bulkTransfer(inEp, scratch, scratch.size, 120)
        } else {
            conn.bulkTransfer(outEp, CMD_IRTOY_SAMPLE, 1, USB_TIMEOUT_MS)
            Thread.sleep(50)
            conn.bulkTransfer(inEp, scratch, scratch.size, 150)
        }
        conn.bulkTransfer(outEp, CMD_IRTOY_BYTE_COUNT, 1, USB_TIMEOUT_MS)
        Thread.sleep(10)
        conn.bulkTransfer(outEp, CMD_IRTOY_NOTIFY, 1, USB_TIMEOUT_MS)
        Thread.sleep(10)
        conn.bulkTransfer(outEp, CMD_IRTOY_HANDSHAKE, 1, USB_TIMEOUT_MS)
        Thread.sleep(10)
        val pr2 = IrdaPulseCodec.computeIrToyPr2(38_000)
        conn.bulkTransfer(outEp, byteArrayOf(0x06, pr2.toByte(), 0x00), 3, USB_TIMEOUT_MS)
        lastCarrierHz = 38_000
        irToyInTxMode = true
    }

    private fun enterIrToyRxMode(conn: UsbDeviceConnection, inEp: UsbEndpoint, outEp: UsbEndpoint) {
        if (!separateTxRxMode) return
        val scratch = ByteArray(64)
        conn.bulkTransfer(outEp, CMD_IRTOY_RESET, CMD_IRTOY_RESET.size, USB_TIMEOUT_MS)
        Thread.sleep(20)
        drainInput(conn, inEp)
        conn.bulkTransfer(outEp, CMD_IRTOY_REC_MODE, 1, USB_TIMEOUT_MS)
        Thread.sleep(45)
        conn.bulkTransfer(inEp, scratch, scratch.size, 120)
        irToyInTxMode = false
    }

    private fun mcsGetReg(conn: UsbDeviceConnection, reg: Int): Int {
        val buf = ByteArray(2)
        val ret = conn.controlTransfer(MCS_RD_RTYPE, MCS_RDREQ, 0, reg and 0xFFFF, buf, 2, USB_TIMEOUT_MS)
        if (ret != 2) {
            throw IllegalStateException("MCS7780 read reg 0x%02X failed (ret=$ret)".format(reg))
        }
        return (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)
    }

    private fun mcsSetReg(conn: UsbDeviceConnection, reg: Int, value: Int) {
        val ret = conn.controlTransfer(MCS_WR_RTYPE, MCS_WRREQ, value and 0xFFFF, reg and 0xFFFF, null, 0, USB_TIMEOUT_MS)
        if (ret < 0) {
            throw IllegalStateException("MCS7780 write reg 0x%02X=0x%04X failed (ret=$ret)".format(reg, value and 0xFFFF))
        }
    }

    private fun mcsWaitTxIdle(conn: UsbDeviceConnection) {
        repeat(40) {
            val status = runCatching { mcsGetReg(conn, MCS_RESV_REG) }.getOrDefault(0)
            if ((status and MCS_IRINTX) == 0) return
            Thread.sleep(2L)
        }
    }

    private fun initMcs7780(conn: UsbDeviceConnection, inEp: UsbEndpoint, outEp: UsbEndpoint): String {
        // Match Linux drivers/net/irda/mcs7780.c (mcs_net_open + mcs_setup_transceiver) & Irdroid-USB Mcs7780Driver.kt
        // Clear any stale USB endpoint halts before configuring chip registers
        runCatching {
            conn.controlTransfer(0x02, 0x01, 0, inEp.address, null, 0, USB_TIMEOUT_MS)
            conn.controlTransfer(0x02, 0x01, 0, outEp.address, null, 0, USB_TIMEOUT_MS)
        }

        val initialBaud = IrdaPulseCodec.snapMcs7780Baud(manualBaudOverride ?: lastActiveUartBaud)

        // 1. Put MCS7780 into driver configuration mode
        var mode = mcsGetReg(conn, MCS_MODE_REG)
        mode = mode or MCS_DRIVER
        mcsSetReg(conn, MCS_MODE_REG, mode)

        // 2. Min RX pulse width = 0 for SIR
        mcsSetReg(conn, MCS_MINRXPW_REG, 0)

        // 3. Configure SIR mode, optional 1.6us pulse tweak, speed bits [7:5], PLL active, DTD + SIPEN
        mode = mcsGetReg(conn, MCS_MODE_REG)
        mode = mode and MCS_FIR.inv()
        mode = if (mcsSir16usEnabled) (mode or MCS_SIR16US) else (mode and MCS_SIR16US.inv())
        mode = mode and (MCS_BBTG or MCS_ASK or MCS_PLLPWDN).inv()
        mode = (mode and MCS_SPEED_MASK.inv()) or IrdaPulseCodec.mcs7780SpeedBits(initialBaud)
        mode = mode or MCS_DTD or MCS_SIPEN
        mcsSetReg(conn, MCS_MODE_REG, mode)

        // 4. Vishay TFDU optical transceiver 3-step handshake + max TX current (7) + RXFAST
        var xcvr = mcsGetReg(conn, MCS_XCVR_REG)
        xcvr = (xcvr or MCS_MODE0 or MCS_XCVR_CONF) and MCS_STFIR.inv() and MCS_MODE1.inv()
        mcsSetReg(conn, MCS_XCVR_REG, xcvr)
        xcvr = xcvr and MCS_MODE0.inv()
        mcsSetReg(conn, MCS_XCVR_REG, xcvr)
        xcvr = xcvr and MCS_XCVR_CONF.inv()
        mcsSetReg(conn, MCS_XCVR_REG, xcvr)

        xcvr = mcsGetReg(conn, MCS_XCVR_REG)
        xcvr = (xcvr and MCS_TXCUR_MASK.inv()) or ((7 shl MCS_TXCUR_SHIFT) and MCS_TXCUR_MASK)
        xcvr = xcvr or MCS_RXFAST
        mcsSetReg(conn, MCS_XCVR_REG, xcvr)

        // 5. Clear MCS_RESET so transceiver & receiver settings take effect
        mode = mcsGetReg(conn, MCS_MODE_REG) and MCS_RESET.inv()
        mcsSetReg(conn, MCS_MODE_REG, mode)

        val modeReadback = runCatching { mcsGetReg(conn, MCS_MODE_REG) }.getOrDefault(mode)
        val xcvrReadback = runCatching { mcsGetReg(conn, MCS_XCVR_REG) }.getOrDefault(xcvr)
        lastBaudRate = initialBaud
        val pulseTag = if (mcsSir16usEnabled) "1.6us" else "3/16"
        val fw = "MCS7780 (MODE=0x%04X XCVR=0x%04X, %d bps, %s)".format(modeReadback, xcvrReadback, initialBaud, pulseTag)
        appendDiag("CFG", "MCS7780 init OK: $fw | EP_IN=0x%02X EP_OUT=0x%02X".format(inEp.address, outEp.address))
        return fw
    }

    private fun switchMcs7780SpeedLocked(
        conn: UsbDeviceConnection,
        newBaud: Int,
        forceReapply: Boolean = false
    ): String {
        val snapped = IrdaPulseCodec.snapMcs7780Baud(newBaud)
        if (!forceReapply && snapped == lastBaudRate) {
            return state.firmwareInfo ?: "MCS7780 (${snapped} bps)"
        }
        mcsWaitTxIdle(conn)
        var mode = mcsGetReg(conn, MCS_MODE_REG)
        mode = mode and MCS_FIR.inv()
        mode = if (mcsSir16usEnabled) (mode or MCS_SIR16US) else (mode and MCS_SIR16US.inv())
        mcsSetReg(conn, MCS_MINRXPW_REG, 0)
        mode = (mode and MCS_SPEED_MASK.inv()) or IrdaPulseCodec.mcs7780SpeedBits(snapped)
        mode = mode or MCS_DTD or MCS_SIPEN
        mcsSetReg(conn, MCS_MODE_REG, mode)

        mode = mcsGetReg(conn, MCS_MODE_REG) and MCS_RESET.inv()
        mcsSetReg(conn, MCS_MODE_REG, mode)
        lastBaudRate = snapped
        val xcvr = runCatching { mcsGetReg(conn, MCS_XCVR_REG) }.getOrDefault(0)
        val pulseTag = if (mcsSir16usEnabled) "1.6us" else "3/16"
        return "MCS7780 (MODE=0x%04X XCVR=0x%04X, %d bps, %s)".format(mode, xcvr, snapped, pulseTag)
    }

    private fun initSerialBridge(conn: UsbDeviceConnection, vid: Int, baudRate: Int): String {
        configureSerialBaud(conn, vid, baudRate)
        lastBaudRate = baudRate
        return "SIR ${baudRate}bps"
    }

    private fun configureSerialBaud(conn: UsbDeviceConnection, vid: Int, baudRate: Int) {
        val baud = baudRate.coerceIn(1200, 115200)
        when (vid) {
            0x0403 -> { // FTDI (index = 1, reset + purge + baud + 8N1 + DTR/RTS)
                val div = (48_000_000 / 16 / baud).coerceIn(1, 0x3FFF)
                conn.controlTransfer(0x40, 0x00, 0x0000, 1, null, 0, USB_TIMEOUT_MS) // Reset
                conn.controlTransfer(0x40, 0x00, 0x0001, 1, null, 0, USB_TIMEOUT_MS) // Purge RX
                conn.controlTransfer(0x40, 0x00, 0x0002, 1, null, 0, USB_TIMEOUT_MS) // Purge TX
                conn.controlTransfer(0x40, 0x01, 0x0303, 1, null, 0, USB_TIMEOUT_MS) // DTR+RTS high
                conn.controlTransfer(0x40, 0x02, 0x0000, 1, null, 0, USB_TIMEOUT_MS) // No flow ctl
                conn.controlTransfer(0x40, 0x03, div, 1, null, 0, USB_TIMEOUT_MS)    // SetBaudRate
                conn.controlTransfer(0x40, 0x04, 0x0008, 1, null, 0, USB_TIMEOUT_MS) // 8N1
            }
            0x10C4 -> { // CP210x
                conn.controlTransfer(0x41, 0x00, 0x0001, 0, null, 0, USB_TIMEOUT_MS) // IFC_ENABLE
                conn.controlTransfer(0x41, 0x07, 0x0303, 0, null, 0, USB_TIMEOUT_MS) // DTR+RTS
                val b = byteArrayOf(
                    (baud and 0xFF).toByte(),
                    ((baud ushr 8) and 0xFF).toByte(),
                    ((baud ushr 16) and 0xFF).toByte(),
                    ((baud ushr 24) and 0xFF).toByte()
                )
                conn.controlTransfer(0x41, 0x1E, 0, 0, b, 4, USB_TIMEOUT_MS)
            }
            else -> { // Generic CDC ACM / CH340 / PL2303 line coding
                val lc = byteArrayOf(
                    (baud and 0xFF).toByte(),
                    ((baud ushr 8) and 0xFF).toByte(),
                    ((baud ushr 16) and 0xFF).toByte(),
                    ((baud ushr 24) and 0xFF).toByte(),
                    0x00, 0x00, 0x08
                )
                conn.controlTransfer(0x21, 0x20, 0, 0, lc, lc.size, USB_TIMEOUT_MS)
                conn.controlTransfer(0x21, 0x22, 0x03, 0, null, 0, USB_TIMEOUT_MS)
            }
        }
    }

    // ---- ExternalIrBridge TX Hooks (called from emulated cores) ----

    override fun isIrHardwareConnected(): Boolean = isConnected

    override fun onEmulatedIrUartTx(bytes: ByteArray, baudRate: Int) {
        if (bytes.isEmpty() || !isConnected) return
        val effectiveRate = manualBaudOverride ?: if (activeProtocolKey == "IR_MIX_MEETS") {
            irLapActiveBaud
        } else {
            baudRate.coerceIn(1200, 115_200)
        }
        lastActiveUartBaud = effectiveRate
        val endsWithSirEof = bytes[bytes.size - 1] == IrdaPulseCodec.SIR_EOF
        var immediateFlush: Pair<ByteArray, Int>? = null
        synchronized(uartLock) {
            if (uartTxBuf.size() > 0 && uartTxBaud != effectiveRate) {
                immediateFlush = uartTxBuf.toByteArray() to uartTxBaud
                uartTxBuf.reset()
            }
            uartTxBaud = effectiveRate
            uartTxBuf.write(bytes)
            // Keep complete IrDA SIR / OBEX PUT frames intact (up to 2048B) and flush immediately on SIR EOF (0xC1)
            if (endsWithSirEof || uartTxBuf.size() >= 2048) {
                uartFlushFuture?.cancel(false)
                uartFlushFuture = null
                val full = uartTxBuf.toByteArray() to uartTxBaud
                uartTxBuf.reset()
                if (immediateFlush == null) {
                    immediateFlush = full
                } else {
                    val prev = immediateFlush!!
                    scheduleUartSend(prev.first, prev.second)
                    immediateFlush = full
                }
            } else if (uartFlushFuture == null) {
                uartFlushFuture = ioScheduler.schedule({ flushUartTxBuffer() }, 12L, TimeUnit.MILLISECONDS)
            }
        }
        immediateFlush?.let { (arr, b) -> scheduleUartSend(arr, b) }
    }

    private fun flushUartTxBuffer() {
        val batch: Pair<ByteArray, Int>? = synchronized(uartLock) {
            uartFlushFuture = null
            if (uartTxBuf.size() == 0) null
            else {
                val data = uartTxBuf.toByteArray()
                uartTxBuf.reset()
                data to uartTxBaud
            }
        }
        if (batch != null) {
            transmitUartBatchNow(batch.first, batch.second)
        }
    }

    private fun scheduleUartSend(data: ByteArray, baudRate: Int) {
        txPending.set(true)
        ioScheduler.execute {
            try {
                transmitUartBatchNow(data, baudRate)
            } finally {
                txPending.set(false)
            }
        }
    }

    private fun isConnectionPulseWidthProtocol(): Boolean {
        val k = activeProtocolKey
        return k == "SPLB32_V3" || k == "SPLB32_URATAMA"
    }

    private fun is38kHzEnvelopeProtocol(): Boolean {
        val k = activeProtocolKey
        return k == "S1C33_PLUS_COLOR" || k == "SPLB32_V3" || k == "SPLB32_URATAMA"
    }

    private fun transmitUartBatchNow(data: ByteArray, baudRate: Int) {
        if (data.isEmpty()) return
        txPending.set(true)
        lastTxUptimeMs = android.os.SystemClock.uptimeMillis()
        try {
            var infoFamily: UsbIrdaFamily? = null
            var txErr: String? = null
            var updatedFw: String? = null
            val snapshotConn: UsbDeviceConnection
            val snapshotOutEp: UsbEndpoint
            val snapshotInEp: UsbEndpoint
            val snapshotInfo: UsbIrdaDeviceInfo
            synchronized(connLock) {
                snapshotConn = connection ?: return
                snapshotOutEp = epOut ?: return
                snapshotInEp = epIn ?: return
                snapshotInfo = activeInfo ?: return
            }
            infoFamily = snapshotInfo.family

            // IrLAP frame-aware baud control for ON / Meets / M!x (skipped when manual baud lock is active):
            //  - XID is ALWAYS sent at 9600 bps
            //  - SNRM is sent at 9600 bps and declares negotiated speed in TLV PI=0x01
            //  - UA is sent at 9600 bps, then MCS7780 switches to negotiated speed AFTER UA finishes
            //  - DISC / DM switches back to 9600 bps AFTER finishing
            val irLapTx = if (activeProtocolKey == "IR_MIX_MEETS") IrdaPulseCodec.inspectIrLapFrame(data) else null
            val lockedBaud = manualBaudOverride
            var txBaud = lockedBaud ?: baudRate
            var postTxBaudSwitch: Int? = null
            if (irLapTx != null && lockedBaud == null) {
                when (irLapTx.kind) {
                    "XID" -> {
                        txBaud = 9_600
                        irLapActiveBaud = 9_600
                        irLapPendingBaud = null
                    }
                    "SNRM" -> {
                        txBaud = 9_600
                        irLapActiveBaud = 9_600
                        if (irLapTx.negotiatedBaud != null) {
                            irLapPendingBaud = irLapTx.negotiatedBaud
                        }
                    }
                    "UA" -> {
                        txBaud = 9_600
                        val target = irLapTx.negotiatedBaud ?: irLapPendingBaud
                        if (target != null && target != 9_600) {
                            postTxBaudSwitch = target
                        }
                    }
                    "DISC" -> {
                        postTxBaudSwitch = 9_600
                        irLapPendingBaud = null
                    }
                }
            }

            if (snapshotInfo.family == UsbIrdaFamily.MCS7780) {
                val snapped = IrdaPulseCodec.snapMcs7780Baud(txBaud)
                if (snapped != lastBaudRate) {
                    mcsConfigPending.set(true)
                    try {
                        synchronized(usbIoLock) {
                            updatedFw = runCatching { switchMcs7780SpeedLocked(snapshotConn, snapped) }.getOrNull()
                        }
                    } finally {
                        mcsConfigPending.set(false)
                    }
                }
                val mcsPkt = IrdaPulseCodec.wrapMcsPacket(data)
                var sent = snapshotConn.bulkTransfer(snapshotOutEp, mcsPkt, mcsPkt.size, USB_TIMEOUT_MS)
                if (sent < 0) {
                    // Recover once from a stalled Bulk-OUT endpoint
                    runCatching { snapshotConn.controlTransfer(0x02, 0x01, 0, snapshotOutEp.address, null, 0, 200) }
                    sent = snapshotConn.bulkTransfer(snapshotOutEp, mcsPkt, mcsPkt.size, USB_TIMEOUT_MS)
                }
                lastTxUptimeMs = android.os.SystemClock.uptimeMillis()
                if (sent < 0) txErr = "bulk OUT failed (ret=$sent)"

                // Apply post-UA or post-DISC IrLAP baud switch once MCS7780 hardware TX shifts out
                val nextSpeed = postTxBaudSwitch
                if (nextSpeed != null && sent >= 0) {
                    val snappedNext = IrdaPulseCodec.snapMcs7780Baud(nextSpeed)
                    irLapActiveBaud = snappedNext
                    lastActiveUartBaud = snappedNext
                    if (snappedNext != lastBaudRate) {
                        mcsConfigPending.set(true)
                        try {
                            synchronized(usbIoLock) {
                                updatedFw = runCatching { switchMcs7780SpeedLocked(snapshotConn, snappedNext) }.getOrNull()
                            }
                            appendDiag("CFG", "MCS7780 IrLAP ${irLapTx?.kind} -> ${snappedNext}bps")
                        } finally {
                            mcsConfigPending.set(false)
                        }
                    }
                }
            } else {
                synchronized(usbIoLock) {
                    val conn: UsbDeviceConnection
                    val outEp: UsbEndpoint
                    val inEp: UsbEndpoint
                    val info: UsbIrdaDeviceInfo
                    synchronized(connLock) {
                        conn = connection ?: return
                        outEp = epOut ?: return
                        inEp = epIn ?: return
                        info = activeInfo ?: return
                    }
                    when (info.family) {
                        UsbIrdaFamily.IRTOY -> {
                            val pulses = if (isConnectionPulseWidthProtocol()) {
                                IrdaPulseCodec.encodeConnectionPulseWidthBytes(data)
                            } else {
                                IrdaPulseCodec.encodeUartBytesToPulsesUs(data, txBaud)
                            }
                            transmitIrToyPulsesLocked(conn, inEp, outEp, pulses, 38_000)
                        }
                        UsbIrdaFamily.SERIAL_IRDA -> {
                            if (txBaud != lastBaudRate) {
                                configureSerialBaud(conn, info.vid, txBaud)
                                lastBaudRate = txBaud
                            }
                            val sent = conn.bulkTransfer(outEp, data, data.size, USB_TIMEOUT_MS)
                            if (sent < 0) txErr = "bulk OUT failed (ret=$sent)"
                            val nextSpeed = postTxBaudSwitch
                            if (nextSpeed != null && sent >= 0 && nextSpeed != lastBaudRate) {
                                irLapActiveBaud = nextSpeed
                                lastActiveUartBaud = nextSpeed
                                configureSerialBaud(conn, info.vid, nextSpeed)
                                lastBaudRate = nextSpeed
                            }
                        }
                        UsbIrdaFamily.MCS7780 -> Unit
                    }
                }
            }
            publishState(
                state.copy(
                    txCount = state.txCount + data.size.toLong(),
                    firmwareInfo = updatedFw ?: state.firmwareInfo
                )
            )
            val effectiveBaud = if (infoFamily == UsbIrdaFamily.MCS7780) IrdaPulseCodec.snapMcs7780Baud(txBaud) else txBaud
            val modeTag = if (infoFamily == UsbIrdaFamily.IRTOY && isConnectionPulseWidthProtocol()) "CON-PW" else "${effectiveBaud}bps"
            val lapTag = irLapTx?.let { " [${it.kind}]" } ?: ""
            if (txErr != null) {
                appendDiag("ERR", "${infoFamily?.name ?: "USB"} TX $modeTag $txErr")
            } else {
                appendDiag("TX", "${infoFamily?.name ?: "USB"} $modeTag$lapTag (${data.size}B): ${IrdaPulseCodec.toHex(data)}")
            }
        } finally {
            txPending.set(false)
        }
    }

    override fun onEmulatedIrEnvelopeTx(gapUs: Int, markUs: Int, carrierHz: Int) {
        if (!isConnected) return
        val proto = activeProtocolKey
        // Never emit synthetic 38 kHz envelope bursts on SIR UART models (iD/iDL/P's/M!x/ON/Meets)
        if (proto == "S1C33_ID" || proto == "S1C33_IDL" || proto == "S1C33_PS" || proto == "IR_MIX_MEETS") return
        // On MCS7780, allow 38.4 kHz synthetic envelope TX ONLY for 38 kHz models (+C, Connection V3, Uratama)
        if (activeInfo?.family == UsbIrdaFamily.MCS7780 && !is38kHzEnvelopeProtocol()) return
        var flushBatch: Pair<IntArray, Int>? = null
        synchronized(envLock) {
            envCarrierHz = carrierHz
            // Flush the completed previous packet BEFORE starting the new packet after an inter-frame silence gap
            if (gapUs >= 6000 && envPulses.size >= 2) {
                envFlushFuture?.cancel(false)
                envFlushFuture = null
                flushBatch = envPulses.toIntArray() to envCarrierHz
                envPulses.clear()
            } else if (gapUs > 0 && envPulses.isNotEmpty()) {
                envPulses.add(gapUs.coerceIn(22, 650_000))
            }
            if (markUs > 0) {
                envPulses.add(markUs.coerceIn(22, 650_000))
            }
            // Keep full +C packets (~250-350 edges) intact in one burst instead of splitting every 48 edges
            if (envPulses.size >= 512) {
                envFlushFuture?.cancel(false)
                envFlushFuture = null
                val full = envPulses.toIntArray() to envCarrierHz
                envPulses.clear()
                if (flushBatch == null) {
                    flushBatch = full
                } else {
                    val prev = flushBatch!!
                    scheduleEnvelopeSend(prev.first, prev.second)
                    flushBatch = full
                }
            } else if (envFlushFuture == null && envPulses.isNotEmpty()) {
                // 16 ms tail flush keeps multi-frame +C packets together while firing wake-up marks promptly
                envFlushFuture = ioScheduler.schedule({ flushEnvelopeBuffer() }, 16L, TimeUnit.MILLISECONDS)
            }
        }
        flushBatch?.let { (batch, hz) -> scheduleEnvelopeSend(batch, hz) }
    }

    private fun scheduleEnvelopeSend(batch: IntArray, hz: Int) {
        txPending.set(true)
        ioScheduler.execute {
            try {
                transmitEnvelopeBatchNow(batch, hz)
            } finally {
                txPending.set(false)
            }
        }
    }

    private fun flushEnvelopeBuffer() {
        val batch: Pair<IntArray, Int>? = synchronized(envLock) {
            envFlushFuture = null
            if (envPulses.isEmpty()) null
            else {
                val arr = envPulses.toIntArray()
                envPulses.clear()
                arr to envCarrierHz
            }
        }
        if (batch != null) {
            transmitEnvelopeBatchNow(batch.first, batch.second)
        }
    }

    private fun transmitEnvelopeBatchNow(batch: IntArray, carrierHz: Int) {
        if (batch.isEmpty()) return
        txPending.set(true)
        try {
            var infoFamily: UsbIrdaFamily? = null
            synchronized(usbIoLock) {
                val conn: UsbDeviceConnection
                val outEp: UsbEndpoint
                val inEp: UsbEndpoint
                val info: UsbIrdaDeviceInfo
                synchronized(connLock) {
                    conn = connection ?: return
                    outEp = epOut ?: return
                    inEp = epIn ?: return
                    info = activeInfo ?: return
                }
                infoFamily = info.family
                when (info.family) {
                    UsbIrdaFamily.IRTOY -> {
                        transmitIrToyPulsesLocked(conn, inEp, outEp, batch, carrierHz)
                    }
                    UsbIrdaFamily.MCS7780 -> {
                        // Switch MCS7780 to 38400 bps (SIR_38400_DIRECT = 26.04us/bit -> 38.4kHz carrier)
                        val prevBaud = lastBaudRate
                        if (prevBaud != 38_400) {
                            runCatching { switchMcs7780SpeedLocked(conn, 38_400) }
                        }
                        val out = ByteArrayOutputStream(batch.size * 4)
                        var idx = 0
                        while (idx < batch.size) {
                            val markUs = batch[idx]
                            val nBytes = ((markUs / 260.4).roundToInt()).coerceIn(1, 128)
                            repeat(nBytes) { out.write(0x00) }
                            val pkt = IrdaPulseCodec.wrapMcsPacket(out.toByteArray())
                            out.reset()
                            conn.bulkTransfer(outEp, pkt, pkt.size, USB_TIMEOUT_MS)
                            val spaceUs = if (idx + 1 < batch.size) batch[idx + 1] else 0
                            if (spaceUs >= 1000) {
                                Thread.sleep((spaceUs / 1000L).coerceAtMost(50L))
                            }
                            idx += 2
                        }
                        val restoreBaud = IrdaPulseCodec.snapMcs7780Baud(manualBaudOverride ?: lastActiveUartBaud)
                        if (restoreBaud != lastBaudRate) {
                            runCatching { switchMcs7780SpeedLocked(conn, restoreBaud) }
                        }
                    }
                    UsbIrdaFamily.SERIAL_IRDA -> {
                        val encoded = IrdaPulseCodec.encodeIrToyTimings(batch)
                        conn.bulkTransfer(outEp, encoded, encoded.size, USB_TIMEOUT_MS)
                    }
                }
            }
            publishState(state.copy(txCount = state.txCount + 1L))
            appendDiag("TX", "${infoFamily?.name ?: "USB"} ENV ${carrierHz}Hz (${batch.size} edges): [${batch.take(10).joinToString(",")}]")
        } finally {
            txPending.set(false)
        }
    }

    /**
     * Exact Irdroid-USB / DP IR Toy v2 transmit sequence (must be called holding [usbIoLock]):
     *  1. Switch to TX mode if firmware uses separate TX/RX (`rev > 224`)
     *  2. Program PR2 carrier if changed
     *  3. Send `0x03`, read initial `0x3E` (62-byte) credit handshake BEFORE chunk 0
     *  4. Send each <= 62-byte chunk of big-endian ticks (`FF FF`-terminated), reading `0x3E` after each chunk
     *  5. Wait for `'C'` completion byte ONLY (stopping immediately so physical toy replies are NEVER eaten!)
     *  6. Return to RX mode if `separateTxRxMode`
     */
    private fun transmitIrToyPulsesLocked(
        conn: UsbDeviceConnection,
        inEp: UsbEndpoint,
        outEp: UsbEndpoint,
        patternUs: IntArray,
        carrierHz: Int
    ) {
        if (patternUs.isEmpty()) return
        if (separateTxRxMode && !irToyInTxMode) {
            enterIrToyTxMode(conn, inEp, outEp)
        }
        if (carrierHz != lastCarrierHz) {
            val pr2 = IrdaPulseCodec.computeIrToyPr2(carrierHz)
            val cmd = byteArrayOf(0x06, pr2.toByte(), 0x00)
            conn.bulkTransfer(outEp, cmd, cmd.size, USB_TIMEOUT_MS)
            Thread.sleep(10)
            lastCarrierHz = carrierHz
        }
        val encoded = IrdaPulseCodec.encodeIrToyTimings(patternUs)
        conn.bulkTransfer(outEp, CMD_IRTOY_TRANSMIT, 1, USB_TIMEOUT_MS)
        val hs = ByteArray(16)
        // Read initial 0x3E handshake credit BEFORE sending first 62-byte chunk
        conn.bulkTransfer(inEp, hs, hs.size, 220)

        var off = 0
        var sawComplete = false
        while (off < encoded.size) {
            val chunkLen = minOf(IRTOY_BUFFER_SIZE, encoded.size - off)
            val slice = encoded.copyOfRange(off, off + chunkLen)
            conn.bulkTransfer(outEp, slice, slice.size, USB_TIMEOUT_MS)
            off += chunkLen
            // Read credit byte (0x3E) after each chunk; check if 'C' already bundled with last chunk
            val got = conn.bulkTransfer(inEp, hs, hs.size, 180)
            if (got > 0) {
                for (i in 0 until got) {
                    if (hs[i] == 'C'.code.toByte()) sawComplete = true
                }
            }
        }
        // Wait briefly for 'C' completion confirmation ONLY if not already received,
        // stopping immediately on 'C' so we NEVER swallow a real Tamagotchi's immediate RX reply!
        var tries = 0
        while (!sawComplete && tries < 3) {
            val got = conn.bulkTransfer(inEp, hs, hs.size, 65)
            if (got <= 0) break
            for (i in 0 until got) {
                if (hs[i] == 'C'.code.toByte()) sawComplete = true
            }
            tries++
        }

        if (separateTxRxMode) {
            enterIrToyRxMode(conn, inEp, outEp)
        }
    }

    private fun processIrToyFrame(rawFrame: ByteArray) {
        val pulses = IrdaPulseCodec.decodeIrToyTimings(rawFrame, rawFrame.size)
        if (pulses.isEmpty()) return

        // 1. Always deliver raw (gapUs, markUs) envelopes for +C GPIO-IR & dual-mode cores
        var idx = 0
        var lastGap = 0
        while (idx < pulses.size) {
            val mark = pulses[idx]
            val space = if (idx + 1 < pulses.size) pulses[idx + 1] else 0
            onHardwareIrEnvelopeRx(lastGap, mark)
            lastGap = space
            idx += 2
        }

        // 2. Protocol-aware byte decode: Connection V3/Uratama pulse-width OR IrDA SIR UART
        val conBytes = IrdaPulseCodec.decodeConnectionPulseWidthBytes(pulses)
        val uartBytes = if (isConnectionPulseWidthProtocol() && conBytes.isNotEmpty()) {
            conBytes
        } else {
            val decoded = IrdaPulseCodec.decodePulsesUsToUartBytes(pulses, lastActiveUartBaud)
            if (decoded.isNotEmpty()) decoded else conBytes
        }
        if (uartBytes.isNotEmpty()) {
            onHardwareIrUartRx(uartBytes)
        }

        val summary = IrdaPulseCodec.analyzePulseFrame(pulses)
        appendDiag(
            dir = "RX",
            detail = "IRTOY (${rawFrame.size}B, ${pulses.size} edges) -> $summary",
            rxSummary = summary
        )
    }

    private fun startRxLoop(family: UsbIrdaFamily) {
        rxRunning.set(true)
        val t = Thread({
            // MCS7780 delivers complete IrDA SIR frames up to 4096 bytes per Bulk-IN URB (Linux mcs7780.c).
            // A 508-byte OBEX PUT frame at 115200 bps takes ~45 ms on the wire (and up to ~180 ms for 2048B),
            // so MCS7780 MUST use a generous URB timeout (350 ms) to avoid usbfs canceling URBs mid-frame!
            val buf = ByteArray(if (family == UsbIrdaFamily.MCS7780) 4096 else 256)
            val rxTimeoutMs = if (family == UsbIrdaFamily.MCS7780) 350 else 18
            // IR Toy multi-packet frame reassembler (64-byte USB Full-Speed packets split long IR frames)
            val irToyAccum = ByteArrayOutputStream(512)
            var irToyLastChunkMs = 0L

            while (rxRunning.get()) {
                val shouldYield = if (family == UsbIrdaFamily.MCS7780) {
                    mcsConfigPending.get()
                } else {
                    txPending.get()
                }
                if (shouldYield) {
                    // Flush any partial IR Toy RX frame before yielding to TX
                    if (family == UsbIrdaFamily.IRTOY && irToyAccum.size() >= 2) {
                        val assembled = irToyAccum.toByteArray()
                        irToyAccum.reset()
                        processIrToyFrame(assembled)
                    }
                    runCatching { Thread.sleep(2L) }
                    continue
                }
                var n = -1
                var devVid = 0
                if (family == UsbIrdaFamily.MCS7780) {
                    // On MCS7780, EP_IN / EP_OUT / EP0 are independent USB pipes (matching Linux mcs7780.c):
                    // do NOT hold usbIoLock across the 350 ms Bulk-IN wait so Bulk-OUT TX & EP0 baud switches
                    // execute with 0 ms lock contention!
                    var activeConn: UsbDeviceConnection? = null
                    var activeInEp: UsbEndpoint? = null
                    synchronized(connLock) {
                        activeConn = connection
                        activeInEp = epIn
                        devVid = activeInfo?.vid ?: 0
                    }
                    val conn = activeConn
                    val inEp = activeInEp
                    if (conn != null && inEp != null && !mcsConfigPending.get()) {
                        n = runCatching { conn.bulkTransfer(inEp, buf, buf.size, rxTimeoutMs) }.getOrDefault(-1)
                    } else {
                        runCatching { Thread.sleep(5L) }
                        continue
                    }
                } else {
                    synchronized(usbIoLock) {
                        if (txPending.get()) return@synchronized
                        var activeConn: UsbDeviceConnection? = null
                        var activeInEp: UsbEndpoint? = null
                        synchronized(connLock) {
                            activeConn = connection
                            activeInEp = epIn
                            devVid = activeInfo?.vid ?: 0
                        }
                        val conn = activeConn ?: return@synchronized
                        val inEp = activeInEp ?: return@synchronized
                        n = runCatching { conn.bulkTransfer(inEp, buf, buf.size, rxTimeoutMs) }.getOrDefault(-1)
                    }
                }
                val nowMs = android.os.SystemClock.uptimeMillis()
                if (n > 0) {
                    if (family == UsbIrdaFamily.IRTOY) {
                        irToyAccum.write(buf, 0, n)
                        irToyLastChunkMs = nowMs
                        val raw = irToyAccum.toByteArray()
                        // Check for IR Toy end-of-frame sentinel (FF FF) aligned on 16-bit tick boundary
                        var foundSentinel = false
                        var p = 0
                        while (p + 1 < raw.size) {
                            if ((raw[p].toInt() and 0xFF) == 0xFF && (raw[p + 1].toInt() and 0xFF) == 0xFF) {
                                foundSentinel = true
                                break
                            }
                            p += 2
                        }
                        if (foundSentinel || raw.size >= 480) {
                            irToyAccum.reset()
                            processIrToyFrame(raw)
                        }
                    } else if (family == UsbIrdaFamily.MCS7780) {
                        // Linux mcs7780.c mcs_receive_irq: MCS7780 NEVER prepends a 2-byte length header on RX
                        // (only TX Bulk-OUT uses a 2-byte length prefix). Stripping it would corrupt valid 527B
                        // IrLAP frames starting with `0F 02` (0x020F == 527)!
                        val rawPayload = buf.copyOf(n)
                        if (rawPayload.isNotEmpty()) {
                            // MCS7780 hardware strips BOF (0xC0) & EOF (0xC1) on SIR RX; restore them for Tamagotchi UART RX
                            val fcsOk = IrdaPulseCodec.verifySirFcs(rawPayload)
                            val framed = IrdaPulseCodec.restoreMcsSirFraming(rawPayload)
                            onHardwareIrUartRx(framed)

                            // Track IrLAP speed negotiation on RX for ON / Meets / M!x cleanly (skipped when manual baud lock is set)
                            val irLapRx = if (activeProtocolKey == "IR_MIX_MEETS") IrdaPulseCodec.inspectIrLapFrame(rawPayload) else null
                            if (irLapRx != null && manualBaudOverride == null) {
                                when (irLapRx.kind) {
                                    "SNRM" -> if (irLapRx.negotiatedBaud != null) {
                                        irLapPendingBaud = irLapRx.negotiatedBaud
                                    }
                                    "UA" -> {
                                        val target = irLapRx.negotiatedBaud ?: irLapPendingBaud
                                        if (target != null && target != lastBaudRate) {
                                            irLapActiveBaud = target
                                            lastActiveUartBaud = target
                                            applyLiveHardwareBaudAsync(target, reason = "IrLAP-UA-RX")
                                        }
                                    }
                                    "DISC" -> {
                                        irLapActiveBaud = 9_600
                                        irLapPendingBaud = null
                                        lastActiveUartBaud = 9_600
                                        if (lastBaudRate != 9_600) {
                                            applyLiveHardwareBaudAsync(9_600, reason = "IrLAP-DISC-RX")
                                        }
                                    }
                                }
                            }

                            val hex = IrdaPulseCodec.toHex(rawPayload)
                            val tag = if (fcsOk) "SIR FCS OK" else "SIR raw"
                            val lapTag = irLapRx?.let { " [${it.kind}]" } ?: ""
                            appendDiag(
                                dir = "RX",
                                detail = "MCS7780 ${lastBaudRate}bps ($tag$lapTag, ${rawPayload.size}B->${framed.size}B): $hex",
                                rxSummary = "MCS7780 ${lastBaudRate}bps ($tag$lapTag, ${rawPayload.size}B): $hex"
                            )
                        }
                    } else {
                        // Strip FTDI's mandatory 2-byte modem status header per 64-byte USB packet!
                        val payload = if (devVid == 0x0403) {
                            IrdaPulseCodec.stripFtdiStatusHeaders(buf, n)
                        } else {
                            buf.copyOf(n)
                        }
                        if (payload.isNotEmpty()) {
                            onHardwareIrUartRx(payload)
                            val hex = IrdaPulseCodec.toHex(payload)
                            appendDiag("RX", "SERIAL ${lastBaudRate}bps (${payload.size}B): $hex", rxSummary = "Serial RX ${payload.size}B: $hex")
                        }
                    }
                    publishState(state.copy(rxCount = state.rxCount + n.toLong()))
                } else if (family == UsbIrdaFamily.IRTOY && irToyAccum.size() >= 2 && (nowMs - irToyLastChunkMs) >= 18L) {
                    // Flush completed IR Toy burst after brief idle gap even if FF FF sentinel hasn't fired yet
                    val assembled = irToyAccum.toByteArray()
                    irToyAccum.reset()
                    processIrToyFrame(assembled)
                }
            }
        }, "EmugotchiUsbIrdaRx").apply {
            isDaemon = true
            start()
        }
        rxThread = t
    }

    private fun publishState(next: UsbIrdaState) {
        state = next
        onStateChanged(next)
    }
}
