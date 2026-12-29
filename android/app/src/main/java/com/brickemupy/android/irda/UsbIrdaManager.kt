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

    fun toHex(bytes: ByteArray, maxBytes: Int = 24): String {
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
        private const val USB_TIMEOUT_MS = 450
        private const val IRTOY_BUFFER_SIZE = 62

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
    private var lastBaudRate: Int = 115_200
    private var lastCarrierHz: Int = 38_000
    @Volatile
    private var lastActiveUartBaud: Int = 19_200
    @Volatile
    private var activeProtocolKey: String? = null

    // Live IrDA Diagnostic Analyzer ring buffer (for Controls tab & exportable troubleshooting logs)
    private val diagLock = Any()
    private val diagEntries = ArrayDeque<String>(240)
    @Volatile
    private var diagEnabled: Boolean = true
    private val diagTimeFmt = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)

    // Coalescing UART TX buffer (merges consecutive 1-byte core writes into one hardware IR frame)
    private val uartLock = Any()
    private val uartTxBuf = ByteArrayOutputStream(64)
    private var uartTxBaud = 19_200
    private var uartFlushFuture: ScheduledFuture<*>? = null

    // Envelope accumulator for GPIO-IR devices (Plus Color, V3, Uratama) with guaranteed tail flush
    private val envLock = Any()
    private val envPulses = ArrayList<Int>(128)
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
        val (label, defaultBaud) = when (protocolKey) {
            "SPLB32_V3", "SPLB32_URATAMA" -> "Connection Pulse-Width (38kHz)" to 9_600
            "S1C33_PLUS_COLOR" -> "Plus Color GPIO-IR (38kHz)" to 19_200
            "S1C33_ID", "S1C33_IDL", "S1C33_PS" -> "iD / iD L / P's IrDA SIR (19.2k)" to 19_200
            "IR_MIX_MEETS" -> "M!x / ON / Meets IrDA SIR (115.2k)" to 115_200
            else -> "Auto (19.2k SIR + Envelope)" to 19_200
        }
        lastActiveUartBaud = defaultBaud
        // Reconfigure serial IrDA bridge baud proactively when connected so real-device-first RX works
        val info = activeInfo
        val conn = connection
        if (info != null && conn != null && info.family == UsbIrdaFamily.SERIAL_IRDA && defaultBaud != lastBaudRate) {
            ioScheduler.execute {
                synchronized(usbIoLock) {
                    runCatching {
                        configureSerialBaud(conn, info.vid, defaultBaud)
                        lastBaudRate = defaultBaud
                    }
                }
            }
        }
        appendDiag("CFG", "Protocol -> $label (baud=$defaultBaud)")
        publishState(state.copy(activeProtocol = label))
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
            appendLine("Active Protocol: ${state.activeProtocol} | Baud: $lastActiveUartBaud | SeparateTXRX: $separateTxRxMode")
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
                UsbIrdaFamily.MCS7780 -> initMcs7780(conn)
                UsbIrdaFamily.SERIAL_IRDA -> initSerialBridge(conn, info.vid, 115_200)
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

    private fun initMcs7780(conn: UsbDeviceConnection): String {
        // MosChip MCS7780 vendor control setup (9710:7780) matching Irdroid-USB Mcs7780Driver.kt
        fun wrReg(reg: Int, value: Int) {
            conn.controlTransfer(0x40, 0x0F, value and 0xFFFF, reg and 0xFFFF, null, 0, USB_TIMEOUT_MS)
        }
        wrReg(0x04, 0x0000) // Reset mode
        wrReg(0x0A, 0x0001) // SIR 115200 divider
        wrReg(0x0C, 0x0007) // Max TX LED current
        wrReg(0x04, 0x0033) // Enable SIR TX + RX
        lastBaudRate = 115_200
        return "MCS7780 SIR"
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

    override fun onEmulatedIrUartTx(bytes: ByteArray, baudRate: Int) {
        if (bytes.isEmpty() || !isConnected) return
        lastActiveUartBaud = baudRate.coerceIn(1200, 115_200)
        var immediateFlush: Pair<ByteArray, Int>? = null
        synchronized(uartLock) {
            if (uartTxBuf.size() > 0 && uartTxBaud != baudRate) {
                immediateFlush = uartTxBuf.toByteArray() to uartTxBaud
                uartTxBuf.reset()
            }
            uartTxBaud = baudRate
            uartTxBuf.write(bytes)
            if (uartTxBuf.size() >= 48) {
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
                uartFlushFuture = ioScheduler.schedule({ flushUartTxBuffer() }, 6L, TimeUnit.MILLISECONDS)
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

    private fun transmitUartBatchNow(data: ByteArray, baudRate: Int) {
        if (data.isEmpty()) return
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
                        val pulses = if (isConnectionPulseWidthProtocol()) {
                            IrdaPulseCodec.encodeConnectionPulseWidthBytes(data)
                        } else {
                            IrdaPulseCodec.encodeUartBytesToPulsesUs(data, baudRate)
                        }
                        transmitIrToyPulsesLocked(conn, inEp, outEp, pulses, 38_000)
                    }
                    UsbIrdaFamily.MCS7780 -> {
                        val mcsPkt = IrdaPulseCodec.wrapMcsPacket(data)
                        conn.bulkTransfer(outEp, mcsPkt, mcsPkt.size, USB_TIMEOUT_MS)
                    }
                    UsbIrdaFamily.SERIAL_IRDA -> {
                        if (baudRate != lastBaudRate) {
                            configureSerialBaud(conn, info.vid, baudRate)
                            lastBaudRate = baudRate
                        }
                        conn.bulkTransfer(outEp, data, data.size, USB_TIMEOUT_MS)
                    }
                }
            }
            publishState(state.copy(txCount = state.txCount + data.size.toLong()))
            val modeTag = if (infoFamily == UsbIrdaFamily.IRTOY && isConnectionPulseWidthProtocol()) "CON-PW" else "${baudRate}bps"
            appendDiag("TX", "${infoFamily?.name ?: "USB"} $modeTag (${data.size}B): ${IrdaPulseCodec.toHex(data)}")
        } finally {
            txPending.set(false)
        }
    }

    override fun onEmulatedIrEnvelopeTx(gapUs: Int, markUs: Int, carrierHz: Int) {
        if (!isConnected) return
        var flushBatch: Pair<IntArray, Int>? = null
        synchronized(envLock) {
            envCarrierHz = carrierHz
            if (gapUs > 0 && envPulses.isNotEmpty()) {
                envPulses.add(gapUs.coerceIn(22, 650_000))
            }
            if (markUs > 0) {
                envPulses.add(markUs.coerceIn(22, 650_000))
            }
            if (envPulses.size >= 48 || (gapUs >= 6000 && envPulses.size >= 2)) {
                envFlushFuture?.cancel(false)
                envFlushFuture = null
                flushBatch = envPulses.toIntArray() to envCarrierHz
                envPulses.clear()
            } else if (envFlushFuture == null && envPulses.isNotEmpty()) {
                // Guaranteed tail flush within 8 ms so even single wake-up marks ALWAYS fire the IR LED!
                envFlushFuture = ioScheduler.schedule({ flushEnvelopeBuffer() }, 8L, TimeUnit.MILLISECONDS)
            }
        }
        flushBatch?.let { (batch, hz) ->
            txPending.set(true)
            ioScheduler.execute {
                try {
                    transmitEnvelopeBatchNow(batch, hz)
                } finally {
                    txPending.set(false)
                }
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
                        // Synthesize modulated marks into 38.4 kbps SIR zero-byte bursts with MCS7780 length header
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
            val buf = ByteArray(256)
            // IR Toy multi-packet frame reassembler (64-byte USB Full-Speed packets split long IR frames)
            val irToyAccum = ByteArrayOutputStream(512)
            var irToyLastChunkMs = 0L

            while (rxRunning.get()) {
                if (txPending.get()) {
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
                    n = runCatching { conn.bulkTransfer(inEp, buf, buf.size, 18) }.getOrDefault(-1)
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
                        // Strip optional 2-byte MCS7780 length header if present
                        val payload = if (n > 2 && ((buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)) == n) {
                            buf.copyOfRange(2, n)
                        } else {
                            buf.copyOf(n)
                        }
                        if (payload.isNotEmpty()) {
                            onHardwareIrUartRx(payload)
                            val hex = IrdaPulseCodec.toHex(payload)
                            appendDiag("RX", "MCS7780 (${payload.size}B): $hex", rxSummary = "MCS7780 RX ${payload.size}B: $hex")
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
