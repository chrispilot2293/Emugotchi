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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Real hardware USB IR / IrDA transceiver driver & bridge for connecting Emugotchi with
 * physical Tamagotchi toys (Connection V3, Uratama, Plus Color / Hexagontchi, iD, iD L, P's,
 * M!x, ON / Meets / Some).
 *
 * Ported from `chrispilot2293/Irdroid-USB` (`IrToyDriver`, `Mcs7780Driver`, `UsbUirtAndSerialDriver`,
 * `IrdaSirFraming`, `UsbIrDeviceManager`) using pure Android SDK `android.hardware.usb` APIs
 * (Android 17 / API 37 compliant explicit PendingIntent & `RECEIVER_NOT_EXPORTED`).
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
    val statusText: String = "No USB IR transceiver attached"
)

/** Pure-Kotlin IR Toy / IrDA pulse & SIR codec utilities (unit-testable off-device). */
object IrdaPulseCodec {
    /** Irdroid USB / DP USB IR Toy v2 timer tick resolution (21.3333 µs). */
    const val IRTOY_TICK_US: Double = 21.3333

    const val SIR_BOF: Byte = 0xC0.toByte()
    const val SIR_EOF: Byte = 0xC1.toByte()
    const val SIR_CE: Byte = 0x7D.toByte()
    const val SIR_XOR: Int = 0x20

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
     * Encodes raw UART 8N1 bytes into 38 kHz modulated mark/space microsecond pulses (SIR-like 3/16
     * or full-bit active-low IR) so Irdroid-USB IR Toy can transmit UART-IR bytes to physical Tamagotchis.
     */
    fun encodeUartBytesToPulsesUs(bytes: ByteArray, baudRate: Int): IntArray {
        val baud = baudRate.coerceIn(1200, 115200)
        val bitUs = (1_000_000.0 / baud.toDouble()).roundToInt().coerceAtLeast(8)
        // Standard IrDA SIR pulse width is 3/16 of a bit period (active on 0-bits, idle on 1-bits)
        val pulseUs = ((bitUs * 3) / 16).coerceAtLeast(2)
        val restUs = (bitUs - pulseUs).coerceAtLeast(2)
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
        private const val USB_TIMEOUT_MS = 1200

        private val CMD_IRTOY_RESET = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00)
        private val CMD_IRTOY_VERSION = byteArrayOf('v'.code.toByte())
        private val CMD_IRTOY_SAMPLE = byteArrayOf('s'.code.toByte())
        private val CMD_IRTOY_TRANSMIT = byteArrayOf(0x03)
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
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "EmugotchiUsbIrdaTx").apply { isDaemon = true }
    }
    private val rxRunning = AtomicBoolean(false)
    @Volatile
    private var rxThread: Thread? = null

    private val connLock = Any()
    private var connection: UsbDeviceConnection? = null
    private val claimedInterfaces = CopyOnWriteArrayList<UsbInterface>()
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private var activeInfo: UsbIrdaDeviceInfo? = null
    private var lastBaudRate: Int = 115_200
    private var lastCarrierHz: Int = 38_000

    // Envelope accumulator for GPIO-IR devices (Plus Color, V3, Uratama) before flushing to IR Toy
    private val envLock = Any()
    private val envPulses = ArrayList<Int>(128)
    private var envLastFlushNs: Long = 0L

    private var state = UsbIrdaState()
    private var receiverRegistered = false
    private var pendingConnectAfterPermission: UsbDevice? = null

    val currentState: UsbIrdaState get() = state
    val isConnected: Boolean get() = connection != null && epOut != null && activeInfo != null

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
        ioExecutor.execute {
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
        rxThread?.interrupt()
        rxThread = null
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
        when (info.family) {
            UsbIrdaFamily.IRTOY -> initIrToy(conn, inEp, outEp)
            UsbIrdaFamily.MCS7780 -> initMcs7780(conn)
            UsbIrdaFamily.SERIAL_IRDA -> initSerialBridge(conn, info.vid, 115_200)
        }
    }

    private fun initIrToy(conn: UsbDeviceConnection, inEp: UsbEndpoint, outEp: UsbEndpoint): String {
        // CDC ACM 115200 8N1 + DTR/RTS
        val lineCoding = byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0x00, 0x00, 0x08)
        conn.controlTransfer(0x21, 0x20, 0, 0, lineCoding, lineCoding.size, USB_TIMEOUT_MS)
        conn.controlTransfer(0x21, 0x22, 0x03, 0, null, 0, USB_TIMEOUT_MS)
        conn.bulkTransfer(outEp, CMD_IRTOY_RESET, CMD_IRTOY_RESET.size, USB_TIMEOUT_MS)
        Thread.sleep(25)
        val scratch = ByteArray(64)
        conn.bulkTransfer(inEp, scratch, scratch.size, 60)
        conn.bulkTransfer(outEp, CMD_IRTOY_VERSION, 1, USB_TIMEOUT_MS)
        val vLen = conn.bulkTransfer(inEp, scratch, 16, 200)
        val ver = if (vLen > 0) String(scratch, 0, vLen, Charsets.US_ASCII).trim() else "IRToy"
        // Enter sampling mode ('s') + enable handshake/notify + 38 kHz carrier
        conn.bulkTransfer(outEp, CMD_IRTOY_SAMPLE, 1, USB_TIMEOUT_MS)
        conn.bulkTransfer(inEp, scratch, 16, 200)
        conn.bulkTransfer(outEp, CMD_IRTOY_HANDSHAKE, 1, USB_TIMEOUT_MS)
        conn.bulkTransfer(outEp, CMD_IRTOY_NOTIFY, 1, USB_TIMEOUT_MS)
        val pr2 = IrdaPulseCodec.computeIrToyPr2(38_000)
        val carrierCmd = byteArrayOf(0x06, pr2.toByte(), 0x00)
        conn.bulkTransfer(outEp, carrierCmd, carrierCmd.size, USB_TIMEOUT_MS)
        lastCarrierHz = 38_000
        return ver
    }

    private fun initMcs7780(conn: UsbDeviceConnection): String {
        // MosChip MCS7780 vendor control setup (9710:7780) for 115.2 kbps SIR mode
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
            0x0403 -> { // FTDI
                val div = (3_000_000 / baud).coerceIn(1, 0x3FFF)
                conn.controlTransfer(0x40, 0x00, 0x0000, 0, null, 0, USB_TIMEOUT_MS) // Reset
                conn.controlTransfer(0x40, 0x03, div, 0, null, 0, USB_TIMEOUT_MS)    // SetBaudRate
                conn.controlTransfer(0x40, 0x04, 0x0008, 0, null, 0, USB_TIMEOUT_MS) // 8N1
            }
            0x10C4 -> { // CP210x
                conn.controlTransfer(0x41, 0x00, 0x0001, 0, null, 0, USB_TIMEOUT_MS) // IFC_ENABLE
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
        val copy = bytes.copyOf()
        ioExecutor.execute {
            val conn: UsbDeviceConnection
            val outEp: UsbEndpoint
            val inEp: UsbEndpoint
            val info: UsbIrdaDeviceInfo
            synchronized(connLock) {
                conn = connection ?: return@execute
                outEp = epOut ?: return@execute
                inEp = epIn ?: return@execute
                info = activeInfo ?: return@execute
            }
            when (info.family) {
                UsbIrdaFamily.IRTOY -> {
                    val pulses = IrdaPulseCodec.encodeUartBytesToPulsesUs(copy, baudRate)
                    transmitIrToyPulses(conn, inEp, outEp, pulses, 38_000)
                }
                UsbIrdaFamily.MCS7780, UsbIrdaFamily.SERIAL_IRDA -> {
                    if (info.family == UsbIrdaFamily.SERIAL_IRDA && baudRate != lastBaudRate) {
                        configureSerialBaud(conn, info.vid, baudRate)
                        lastBaudRate = baudRate
                    }
                    conn.bulkTransfer(outEp, copy, copy.size, USB_TIMEOUT_MS)
                }
            }
            publishState(state.copy(txCount = state.txCount + copy.size.toLong()))
        }
    }

    override fun onEmulatedIrEnvelopeTx(gapUs: Int, markUs: Int, carrierHz: Int) {
        if (!isConnected) return
        var flushBatch: IntArray? = null
        synchronized(envLock) {
            if (gapUs > 0 && envPulses.isNotEmpty()) {
                envPulses.add(gapUs.coerceIn(20, 650_000))
            }
            if (markUs > 0) {
                envPulses.add(markUs.coerceIn(20, 650_000))
            }
            val nowNs = System.nanoTime()
            if (envPulses.size >= 64 || (gapUs >= 6000 && envPulses.size >= 4) || (nowNs - envLastFlushNs > 18_000_000L && envPulses.size >= 2)) {
                flushBatch = envPulses.toIntArray()
                envPulses.clear()
                envLastFlushNs = nowNs
            }
        }
        val batch = flushBatch ?: return
        ioExecutor.execute {
            val conn: UsbDeviceConnection
            val outEp: UsbEndpoint
            val inEp: UsbEndpoint
            val info: UsbIrdaDeviceInfo
            synchronized(connLock) {
                conn = connection ?: return@execute
                outEp = epOut ?: return@execute
                inEp = epIn ?: return@execute
                info = activeInfo ?: return@execute
            }
            if (info.family == UsbIrdaFamily.IRTOY) {
                transmitIrToyPulses(conn, inEp, outEp, batch, carrierHz)
            } else {
                // Convert pulse stream for raw SIR bridges if applicable
                val encoded = IrdaPulseCodec.encodeIrToyTimings(batch)
                conn.bulkTransfer(outEp, encoded, encoded.size, USB_TIMEOUT_MS)
            }
            publishState(state.copy(txCount = state.txCount + 1L))
        }
    }

    private fun transmitIrToyPulses(
        conn: UsbDeviceConnection,
        inEp: UsbEndpoint,
        outEp: UsbEndpoint,
        patternUs: IntArray,
        carrierHz: Int
    ) {
        if (patternUs.isEmpty()) return
        if (carrierHz != lastCarrierHz) {
            val pr2 = IrdaPulseCodec.computeIrToyPr2(carrierHz)
            val cmd = byteArrayOf(0x06, pr2.toByte(), 0x00)
            conn.bulkTransfer(outEp, cmd, cmd.size, USB_TIMEOUT_MS)
            lastCarrierHz = carrierHz
        }
        val encoded = IrdaPulseCodec.encodeIrToyTimings(patternUs)
        conn.bulkTransfer(outEp, CMD_IRTOY_TRANSMIT, 1, USB_TIMEOUT_MS)
        val hs = ByteArray(4)
        var off = 0
        while (off < encoded.size) {
            val chunk = minOf(62, encoded.size - off)
            conn.bulkTransfer(inEp, hs, 1, 80)
            conn.bulkTransfer(outEp, encoded, off, chunk, USB_TIMEOUT_MS)
            off += chunk
        }
        conn.bulkTransfer(inEp, hs, 4, 150)
    }

    private fun startRxLoop(family: UsbIrdaFamily) {
        rxRunning.set(true)
        val t = Thread({
            val buf = ByteArray(256)
            while (rxRunning.get()) {
                var conn: UsbDeviceConnection? = null
                var inEp: UsbEndpoint? = null
                synchronized(connLock) {
                    conn = connection
                    inEp = epIn
                }
                val activeConn = conn ?: break
                val activeInEp = inEp ?: break
                val n = runCatching { activeConn.bulkTransfer(activeInEp, buf, buf.size, 80) }.getOrDefault(-1)
                if (n > 0) {
                    if (family == UsbIrdaFamily.IRTOY) {
                        val pulses = IrdaPulseCodec.decodeIrToyTimings(buf, n)
                        var idx = 0
                        var lastGap = 0
                        while (idx < pulses.size) {
                            val mark = pulses[idx]
                            val space = if (idx + 1 < pulses.size) pulses[idx + 1] else 0
                            onHardwareIrEnvelopeRx(lastGap, mark)
                            lastGap = space
                            idx += 2
                        }
                    } else {
                        onHardwareIrUartRx(buf.copyOf(n))
                    }
                    publishState(state.copy(rxCount = state.rxCount + n.toLong()))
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
