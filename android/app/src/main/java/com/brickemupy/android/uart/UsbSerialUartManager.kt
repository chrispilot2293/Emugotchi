package com.brickemupy.android.uart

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
import com.brickemupy.android.cores.ExternalUartBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class UsbUartUiState(
    val detectedDeviceName: String = "",
    val driverLabel: String = "",
    val isConnected: Boolean = false,
    val baudRate: Int = 460_800,
    val txBytes: Long = 0L,
    val rxBytes: Long = 0L,
    val statusNote: String = "No USB-UART adapter detected — connect an FTDI, CP210x, CH340, PL2303, or CDC-ACM adapter via USB-OTG."
)

/**
 * Pure-Kotlin Android USB-Host UART driver for real hardware **Tamagotchi Paradise** & **My Lab**
 * serial connections (default **460,800 baud, 8N1** per `capybara/src/hw_bridge/uart_terminal.rs`,
 * with 115,200 baud selectable).
 *
 * Supports:
 *  - **FTDI** (`0x0403`: FT232R, FT2232, FT232H, FT230X) — strips 2-byte modem status header per 64-byte packet
 *  - **Silicon Labs CP210x** (`0x10C4`: CP2102/2104/2105)
 *  - **WCH CH340 / CH341 / CH9102** (`0x1A86`)
 *  - **Prolific PL2303** (`0x067B`)
 *  - **USB CDC-ACM** (Class 2 / Data Class 10)
 */
class UsbSerialUartManager(
    private val context: Context,
    private val onHardwareUartRx: (ByteArray) -> Unit
) : ExternalUartBridge {

    companion object {
        const val DEFAULT_BAUD = 460_800
        const val ALT_BAUD = 115_200
        private const val ACTION_USB_UART_PERMISSION = "com.brickemupy.android.USB_UART_PERMISSION"

        private const val VID_FTDI = 0x0403
        private const val VID_CP210X = 0x10C4
        private const val VID_CH34X = 0x1A86
        private const val VID_PL2303 = 0x067B
    }

    private enum class ChipDriver(val label: String) {
        FTDI("FTDI USB-UART"),
        CP210X("Silicon Labs CP210x"),
        CH34X("WCH CH340/CH341"),
        PL2303("Prolific PL2303"),
        CDC_ACM("USB CDC-ACM Serial")
    }

    private val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val _state = MutableStateFlow(UsbUartUiState())
    val state: StateFlow<UsbUartUiState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    @Volatile
    private var connection: UsbDeviceConnection? = null
    @Volatile
    private var claimedInterfaces: List<UsbInterface> = emptyList()
    @Volatile
    private var epIn: UsbEndpoint? = null
    @Volatile
    private var epOut: UsbEndpoint? = null
    @Volatile
    private var activeDriver: ChipDriver? = null
    @Volatile
    private var currentBaud: Int = DEFAULT_BAUD

    private val txQueue = LinkedBlockingQueue<ByteArray>(512)
    private var rxThread: Thread? = null
    private var txThread: Thread? = null
    private var receiverRegistered = false

    private val permReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_UART_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            if (granted && dev != null) {
                openDeviceInternal(dev)
            } else {
                _state.update { it.copy(statusNote = "USB permission denied for UART adapter.") }
            }
        }
    }

    init {
        registerReceiverSafe()
        scanDevices()
    }

    private fun registerReceiverSafe() {
        if (receiverRegistered) return
        val filter = IntentFilter(ACTION_USB_UART_PERMISSION)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(permReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(permReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    override fun isUartHardwareConnected(): Boolean = running.get() && connection != null

    override fun onEmulatedUartTx(bytes: ByteArray) {
        if (!isUartHardwareConnected() || bytes.isEmpty()) return
        txQueue.offer(bytes.copyOf())
    }

    fun setBaudRate(baud: Int) {
        val target = baud.coerceIn(9600, 921_600)
        currentBaud = target
        _state.update { it.copy(baudRate = target) }
        val conn = connection
        val drv = activeDriver
        if (conn != null && drv != null) {
            runCatching { configureSerial(conn, drv, target) }
        }
    }

    private fun classifyDevice(dev: UsbDevice): ChipDriver? {
        return when (dev.vendorId) {
            VID_FTDI -> ChipDriver.FTDI
            VID_CP210X -> if (dev.productId in setOf(0xEA60, 0xEA70, 0xEA71, 0xEA80)) ChipDriver.CP210X else null
            VID_CH34X -> if (dev.productId in setOf(0x7523, 0x5523, 0x55D4)) ChipDriver.CH34X else null
            VID_PL2303 -> ChipDriver.PL2303
            else -> {
                val hasCdc = dev.deviceClass == UsbConstants.USB_CLASS_COMM ||
                    (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_COMM }
                if (hasCdc) ChipDriver.CDC_ACM else null
            }
        }
    }

    fun scanDevices(): UsbDevice? {
        val mgr = usbManager ?: return null
        val devices = mgr.deviceList?.values ?: return null
        for (dev in devices) {
            val drv = classifyDevice(dev) ?: continue
            val name = runCatching { dev.productName }.getOrNull().orEmpty()
                .ifBlank { "${drv.label} (${"%04X:%04X".format(dev.vendorId, dev.productId)})" }
            _state.update {
                it.copy(
                    detectedDeviceName = name,
                    driverLabel = drv.label,
                    statusNote = if (it.isConnected) it.statusNote else "Detected $name — tap Connect to open at $currentBaud baud."
                )
            }
            return dev
        }
        if (!running.get()) {
            _state.update {
                it.copy(
                    detectedDeviceName = "",
                    driverLabel = "",
                    statusNote = "No USB-UART adapter detected — connect an FTDI, CP210x, CH340, PL2303, or CDC-ACM adapter via USB-OTG."
                )
            }
        }
        return null
    }

    fun connect(): Boolean {
        val mgr = usbManager ?: run {
            _state.update { it.copy(statusNote = "Android USB Host service unavailable on this device.") }
            return false
        }
        val dev = scanDevices() ?: return false
        if (!mgr.hasPermission(dev)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_UART_PERMISSION), flags)
            _state.update { it.copy(statusNote = "Requesting USB permission for ${it.detectedDeviceName}...") }
            mgr.requestPermission(dev, pi)
            return false
        }
        return openDeviceInternal(dev)
    }

    private fun openDeviceInternal(dev: UsbDevice): Boolean {
        disconnect()
        val mgr = usbManager ?: return false
        val drv = classifyDevice(dev) ?: return false
        val conn = mgr.openDevice(dev) ?: run {
            _state.update { it.copy(statusNote = "Failed to open USB device.") }
            return false
        }

        val claimed = ArrayList<UsbInterface>()
        var foundIn: UsbEndpoint? = null
        var foundOut: UsbEndpoint? = null
        for (i in 0 until dev.interfaceCount) {
            val intf = dev.getInterface(i)
            val isDataOrVendor = intf.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA ||
                intf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC ||
                intf.interfaceClass == UsbConstants.USB_CLASS_COMM
            if (isDataOrVendor && conn.claimInterface(intf, true)) {
                claimed.add(intf)
                for (e in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == UsbConstants.USB_DIR_IN && foundIn == null) foundIn = ep
                        if (ep.direction == UsbConstants.USB_DIR_OUT && foundOut == null) foundOut = ep
                    }
                }
            }
        }
        if (foundIn == null || foundOut == null) {
            claimed.forEach { runCatching { conn.releaseInterface(it) } }
            runCatching { conn.close() }
            _state.update { it.copy(statusNote = "USB device has no bulk IN/OUT serial endpoints.") }
            return false
        }

        runCatching { configureSerial(conn, drv, currentBaud) }

        connection = conn
        claimedInterfaces = claimed
        epIn = foundIn
        epOut = foundOut
        activeDriver = drv
        txQueue.clear()
        running.set(true)

        val name = runCatching { dev.productName }.getOrNull().orEmpty()
            .ifBlank { "${drv.label} (${"%04X:%04X".format(dev.vendorId, dev.productId)})" }
        _state.update {
            it.copy(
                detectedDeviceName = name,
                driverLabel = drv.label,
                isConnected = true,
                txBytes = 0L,
                rxBytes = 0L,
                statusNote = "Connected: $name @ $currentBaud baud 8N1 (Paradise / My Lab UART)"
            )
        }

        rxThread = Thread({ runRxLoop(conn, foundIn, drv) }, "Emugotchi-UsbUart-RX").apply {
            isDaemon = true
            start()
        }
        txThread = Thread({ runTxLoop(conn, foundOut) }, "Emugotchi-UsbUart-TX").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun configureSerial(conn: UsbDeviceConnection, drv: ChipDriver, baud: Int) {
        when (drv) {
            ChipDriver.FTDI -> {
                // Reset + 8N1 + DTR/RTS on + baud divisor (FTDI base clock 3,000,000 Hz)
                conn.controlTransfer(0x40, 0x00, 0x0000, 0, null, 0, 500)
                conn.controlTransfer(0x40, 0x04, 0x0008, 0, null, 0, 500) // 8N1
                conn.controlTransfer(0x40, 0x01, 0x0303, 0, null, 0, 500) // DTR+RTS
                val divisor8 = (24_000_000L / baud.coerceAtLeast(300)).toInt()
                val intDiv = (divisor8 ushr 3).coerceAtLeast(1)
                val fracMap = intArrayOf(0, 3, 2, 4, 1, 5, 6, 7)
                val frac = fracMap[divisor8 and 7]
                val wVal = (intDiv and 0x3FFF) or ((frac and 3) shl 14)
                val wIdx = (frac ushr 2) and 1
                conn.controlTransfer(0x40, 0x03, wVal, wIdx, null, 0, 500)
            }
            ChipDriver.CP210X -> {
                conn.controlTransfer(0x41, 0x00, 0x0001, 0, null, 0, 500) // IFC_ENABLE
                conn.controlTransfer(0x41, 0x03, 0x0800, 0, null, 0, 500) // 8N1
                val baudBytes = byteArrayOf(
                    (baud and 0xFF).toByte(),
                    ((baud ushr 8) and 0xFF).toByte(),
                    ((baud ushr 16) and 0xFF).toByte(),
                    ((baud ushr 24) and 0xFF).toByte()
                )
                conn.controlTransfer(0x41, 0x1E, 0, 0, baudBytes, 4, 500) // SET_BAUDRATE
                conn.controlTransfer(0x41, 0x07, 0x0303, 0, null, 0, 500) // DTR+RTS
            }
            ChipDriver.CH34X -> {
                conn.controlTransfer(0x40, 0xA1, 0, 0, null, 0, 500) // SERIAL_INIT
                // Compute CH340 clock factor/divisor (48 MHz base)
                var factor = 1532620800L / baud.coerceAtLeast(300)
                var divisor = 3
                while (factor > 0xFFF0L && divisor > 0) {
                    factor = factor ushr 3
                    divisor--
                }
                factor = 0x10000L - factor
                val a = ((factor and 0xFF00L) or divisor.toLong() or 0x80L).toInt()
                val b = (factor and 0xFFL).toInt()
                conn.controlTransfer(0x40, 0x9A, 0x1312, a, null, 0, 500)
                conn.controlTransfer(0x40, 0x9A, 0x0F2C, b, null, 0, 500)
                conn.controlTransfer(0x40, 0x9A, 0x2518, 0x00C3, null, 0, 500) // 8N1
                conn.controlTransfer(0x40, 0xA4, 0x009F, 0, null, 0, 500) // DTR+RTS
            }
            ChipDriver.PL2303, ChipDriver.CDC_ACM -> {
                val lineCoding = byteArrayOf(
                    (baud and 0xFF).toByte(),
                    ((baud ushr 8) and 0xFF).toByte(),
                    ((baud ushr 16) and 0xFF).toByte(),
                    ((baud ushr 24) and 0xFF).toByte(),
                    0x00, // 1 stop bit
                    0x00, // no parity
                    0x08  // 8 data bits
                )
                conn.controlTransfer(0x21, 0x20, 0, 0, lineCoding, 7, 500) // SET_LINE_CODING
                conn.controlTransfer(0x21, 0x22, 0x0003, 0, null, 0, 500) // SET_CONTROL_LINE_STATE (DTR+RTS)
            }
        }
    }

    private fun runRxLoop(conn: UsbDeviceConnection, inEp: UsbEndpoint, drv: ChipDriver) {
        val maxPkt = inEp.maxPacketSize.coerceAtLeast(64)
        val buf = ByteArray(maxOf(512, maxPkt))
        while (running.get()) {
            val n = try {
                conn.bulkTransfer(inEp, buf, buf.size, 80)
            } catch (_: Throwable) {
                -1
            }
            if (n <= 0) continue
            val payload: ByteArray? = if (drv == ChipDriver.FTDI) {
                // FTDI prepends 2 modem-status bytes at the start of every maxPacketSize USB packet
                if (n <= 2) null else {
                    val out = java.io.ByteArrayOutputStream(n)
                    var off = 0
                    while (off < n) {
                        val end = minOf(off + maxPkt, n)
                        if (end - off > 2) out.write(buf, off + 2, end - off - 2)
                        off = end
                    }
                    out.toByteArray().takeIf { it.isNotEmpty() }
                }
            } else {
                buf.copyOf(n)
            }
            if (payload != null && payload.isNotEmpty()) {
                _state.update { it.copy(rxBytes = it.rxBytes + payload.size) }
                onHardwareUartRx(payload)
            }
        }
    }

    private fun runTxLoop(conn: UsbDeviceConnection, outEp: UsbEndpoint) {
        while (running.get()) {
            val chunk = try {
                txQueue.poll(100L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            } ?: continue
            var off = 0
            while (off < chunk.size && running.get()) {
                val len = minOf(256, chunk.size - off)
                val slice = if (off == 0 && len == chunk.size) chunk else chunk.copyOfRange(off, off + len)
                val sent = try {
                    conn.bulkTransfer(outEp, slice, slice.size, 200)
                } catch (_: Throwable) {
                    -1
                }
                if (sent <= 0) break
                off += sent
                _state.update { it.copy(txBytes = it.txBytes + sent) }
            }
        }
    }

    fun disconnect() {
        running.set(false)
        txQueue.clear()
        rxThread?.interrupt(); rxThread = null
        txThread?.interrupt(); txThread = null
        val conn = connection
        connection = null
        val intfs = claimedInterfaces
        claimedInterfaces = emptyList()
        epIn = null
        epOut = null
        activeDriver = null
        if (conn != null) {
            intfs.forEach { runCatching { conn.releaseInterface(it) } }
            runCatching { conn.close() }
        }
        _state.update {
            it.copy(
                isConnected = false,
                statusNote = if (it.detectedDeviceName.isNotBlank()) {
                    "Disconnected (${it.detectedDeviceName}) — tap Connect to resume."
                } else {
                    "No USB-UART adapter detected — connect an FTDI, CP210x, CH340, PL2303, or CDC-ACM adapter via USB-OTG."
                }
            )
        }
    }

    fun shutdown() {
        disconnect()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(permReceiver) }
            receiverRegistered = false
        }
    }
}
