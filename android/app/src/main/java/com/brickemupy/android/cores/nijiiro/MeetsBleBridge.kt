package com.brickemupy.android.cores.nijiiro

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Pure-Kotlin port of TamaCube's `meets_module.h` SPI2 Bluetooth module state machine for
 * **Tamagotchi ON / Meets / Some** <-> **MyMeets (PC)** and **Mixing Meets (Android)**.
 *
 * Emulates the toy's onboard BLE module connected over GPBT03 SPI2 (`0xC008_0000`):
 *  - Register `0x0A` status: `0x8040` booted -> `0x8400` running (on write to `0x00200384`, or after 4 writes),
 *    bit `0x0004` = central connected; CAMERA loader transitions `0x8040 -> 0x8000 -> 0x8400` on `0x00201F80`.
 *  - Register `0x08` pending length: `(remaining << 6)`
 *  - Frames `0xA0 | n`: message from firmware (`25 31` name, `25 3E` adv on/off, `25 5F` disconnect, `22 <n> <data>` notify)
 *  - Frames `0x60 | n`: message to firmware (`26 FF 11` connect, `26 FF 19` disconnect, `26 22 00` delivered, `22 <n> <data>` write)
 */
class MeetsBleModule(
    var onMessage: ((ByteArray, Int) -> Unit)? = null
) {
    companion object {
        const val QUEUE_CAP = 64
        const val MAX_MSG = 32
        val EVENT_CONNECTED = byteArrayOf(0x26, 0xFF.toByte(), 0x11)
        val EVENT_DISCONNECTED = byteArrayOf(0x26, 0xFF.toByte(), 0x19)
        val EVENT_DELIVERED = byteArrayOf(0x26, 0x22, 0x00)
    }

    private var pos = 0
    private var kind = 0
    private var n = 0
    private val msg = ByteArray(MAX_MSG)
    @Volatile
    var status: Int = 0x8040
        private set
    private var regval: Int = 0
    private var memWrites: Int = 0
    private var blockLeft: Int = 0

    private val qLock = Any()
    private val q = Array(QUEUE_CAP) { ByteArray(MAX_MSG) }
    private val qLen = IntArray(QUEUE_CAP)
    private var qHead = 0
    private var qTail = 0
    private var qPos = 0

    @Volatile
    var bytesExchanged: Long = 0L
        private set

    fun reset() {
        synchronized(qLock) {
            pos = 0; kind = 0; n = 0
            status = 0x8040
            memWrites = 0
            blockLeft = 0
            qHead = 0; qTail = 0; qPos = 0
        }
    }

    fun select() {
        pos = 0
        kind = 0
    }

    fun queueMessage(data: ByteArray, length: Int = data.size): Boolean {
        if (length <= 0 || length > MAX_MSG) return false
        synchronized(qLock) {
            if (length >= 3 && (data[0].toInt() and 0xFF) == 0x26 && (data[1].toInt() and 0xFF) == 0xFF) {
                when (data[2].toInt() and 0xFF) {
                    0x11 -> status = status or 0x0004
                    0x19, 0x10 -> status = status and 0x0004.inv()
                }
            }
            val next = (qTail + 1) % QUEUE_CAP
            if (next == qHead) return false
            System.arraycopy(data, 0, q[qTail], 0, length)
            qLen[qTail] = length
            qTail = next
            return true
        }
    }

    fun notifyDelivered() {
        queueMessage(EVENT_DELIVERED, 3)
    }

    fun onByte(outIn: Int): Int {
        val out = outIn and 0xFF
        var back = 0
        var length = 3
        bytesExchanged++

        if (pos == 0) {
            when {
                (out and 0xE0) == 0xA0 -> {
                    kind = 2
                    val cnt = out and 0x1F
                    n = if (cnt != 0) cnt else 32
                }
                (out and 0xE0) == 0x60 -> {
                    kind = 3
                    val cnt = out and 0x1F
                    n = if (cnt != 0) cnt else 32
                }
                (out and 0xE1) == 0x21 -> {
                    kind = 4
                }
                (out and 0xE1) == 0x01 -> {
                    val reg = out and 0x1E
                    kind = 1
                    regval = synchronized(qLock) {
                        when {
                            reg == 0x0A -> status
                            reg == 0x08 && qHead != qTail -> ((qLen[qHead] - qPos) shl 6) and 0xFFFF
                            else -> 0
                        }
                    }
                }
                else -> {
                    kind = 0
                    return 0
                }
            }
        } else if (kind == 1) {
            back = if (pos == 1) (regval ushr 8) and 0xFF else regval and 0xFF
        } else if (kind == 2) {
            if (pos - 1 in msg.indices) msg[pos - 1] = out.toByte()
            if (pos == n) {
                if (blockLeft > 0) {
                    blockLeft = if (blockLeft > n) blockLeft - n else 0
                } else {
                    if ((msg[0].toInt() and 0xFF) == 0x55 && n >= 8) {
                        val addr = (msg[4].toInt() and 0xFF) or
                            ((msg[5].toInt() and 0xFF) shl 8) or
                            ((msg[6].toInt() and 0xFF) shl 16) or
                            ((msg[7].toInt() and 0xFF) shl 24)
                        val state = status and 0x0004.inv()
                        val link = status and 0x0004
                        val words = msg[1].toInt() and 0xFF
                        val whole = 8 + 4 * words
                        if (whole > n) blockLeft = whole - n
                        if (words == 1) {
                            if (addr == 0x00201F80) {
                                if (state == 0x8040) status = 0x8000 or link
                                else if (state == 0x8000) status = 0x8400 or link
                            } else if (state == 0x8040) {
                                if (addr == 0x00200384 || ++memWrites >= 4) {
                                    status = 0x8400 or link
                                }
                            }
                        }
                    }
                    onMessage?.invoke(msg.copyOf(n), n)
                }
            }
        } else if (kind == 3) {
            synchronized(qLock) {
                if (qHead != qTail) {
                    back = q[qHead][qPos++].toInt() and 0xFF
                    if (qPos >= qLen[qHead]) {
                        qPos = 0
                        qHead = (qHead + 1) % QUEUE_CAP
                    }
                }
            }
        }

        if (kind == 2 || kind == 3) length = 1 + n
        if (++pos >= length) pos = 0
        return back
    }
}

data class MeetsBleUiState(
    val enabled: Boolean = false,
    val advertising: Boolean = false,
    val centralConnected: Boolean = false,
    val advertisedName: String = "TMGC_meets",
    val centralLabel: String = "",
    val txCount: Long = 0L,
    val rxCount: Long = 0L,
    val statusNote: String = "Off — enable to connect with MyMeets (PC) or Mixing Meets (Android)"
)

/**
 * Android BLE GATT Server + Advertiser implementing the exact Tamagotchi ON / Meets BLE service:
 *  - Service UUID: `0xFFF0`
 *  - Notify Characteristic: `0xFFF1` (with CCCD `0x2902`)
 *  - Write Characteristic: `0xFFF2` (Write & Write Without Response)
 *  - Advertised Name: `"TMGC_meets"` (or whatever name the firmware sends via `25 31`)
 */
class MeetsBleGattServer(private val context: Context) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /**
         * Primary advertisement carries ONLY the 16-bit 0xFFF0 service UUID (7 bytes total,
         * guaranteed to fit inside legacy 31-byte BLE ADV_IND packets regardless of phone name length).
         */
        fun buildPrimaryAdvertiseData(): AdvertiseData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        /**
         * Scan response carries the local device name ("TMGC_meets") in its own 31-byte payload
         * so Windows/MyMeets and Android/Mixing Meets scanners see "TMGC_meets" reliably.
         */
        fun buildScanResponseData(): AdvertiseData = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .setIncludeTxPowerLevel(false)
            .build()

        fun describeAdvertiseError(errorCode: Int): String = when (errorCode) {
            AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "DATA_TOO_LARGE (Bluetooth name too long)"
            AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "TOO_MANY_ADVERTISERS"
            AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "ALREADY_STARTED"
            AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "INTERNAL_ERROR"
            AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "FEATURE_UNSUPPORTED"
            else -> "code $errorCode"
        }
    }

    private val _state = MutableStateFlow(MeetsBleUiState())
    val state: StateFlow<MeetsBleUiState> = _state.asStateFlow()

    val module = MeetsBleModule { msg, len -> handleFirmwareMessage(msg, len) }

    @Volatile
    private var gattServer: BluetoothGattServer? = null
    @Volatile
    private var advertiser: BluetoothLeAdvertiser? = null
    @Volatile
    private var notifyChar: BluetoothGattCharacteristic? = null
    @Volatile
    private var connectedDevice: BluetoothDevice? = null
    @Volatile
    private var advertisedName: String = "TMGC_meets"
    @Volatile
    private var previousAdapterName: String? = null
    @Volatile
    private var isAdvertising: Boolean = false
    @Volatile
    private var isStarted: Boolean = false
    @Volatile
    private var retriedWithoutScanResponse: Boolean = false
    @Volatile
    private var cccdValue: ByteArray = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE

    private val pendingNotifies = ConcurrentLinkedQueue<ByteArray>()
    @Volatile
    private var notifyInFlight: Boolean = false

    fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (isStarted) return true
        if (!hasBlePermissions()) {
            _state.update {
                it.copy(
                    enabled = false,
                    statusNote = "Bluetooth Advertise & Connect permissions required — grant in Android Settings or Connect dialog."
                )
            }
            return false
        }
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        if (bm == null || adapter == null || !adapter.isEnabled) {
            _state.update {
                it.copy(enabled = false, statusNote = "Enable Bluetooth on your Android device first.")
            }
            return false
        }
        val adv = adapter.bluetoothLeAdvertiser
        if (adv == null) {
            _state.update {
                it.copy(enabled = false, statusNote = "This phone's Bluetooth chip does not support BLE peripheral advertising.")
            }
            return false
        }

        return try {
            module.reset()
            pendingNotifies.clear()
            notifyInFlight = false
            retriedWithoutScanResponse = false
            cccdValue = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE

            val server = bm.openGattServer(context, gattCallback) ?: run {
                _state.update { it.copy(enabled = false, statusNote = "Could not open Android BLE GATT server.") }
                return false
            }
            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val notifyC = BluetoothGattCharacteristic(
                NOTIFY_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            val cccd = BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
            notifyC.addDescriptor(cccd)
            val writeC = BluetoothGattCharacteristic(
                WRITE_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            service.addCharacteristic(notifyC)
            service.addCharacteristic(writeC)
            server.addService(service)

            gattServer = server
            advertiser = adv
            notifyChar = notifyC
            isStarted = true
            _state.update {
                it.copy(
                    enabled = true,
                    advertising = false,
                    centralConnected = false,
                    advertisedName = advertisedName,
                    statusNote = "Starting BLE advertising as \"$advertisedName\" (0xFFF0)..."
                )
            }
            // Start advertising immediately when enabled so "TMGC_meets" is discoverable right away
            // in MyMeets (Windows) and Mixing Meets (Android), and stays ready when firmware enters App mode.
            startAdvertisingInternal(includeScanResponse = true)
            true
        } catch (t: Throwable) {
            stop()
            _state.update {
                it.copy(enabled = false, statusNote = "BLE server error: ${t.message ?: t.javaClass.simpleName}")
            }
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        isStarted = false
        stopAdvertisingInternal()
        val dev = connectedDevice
        connectedDevice = null
        if (dev != null) {
            runCatching { gattServer?.cancelConnection(dev) }
        }
        runCatching { gattServer?.close() }
        gattServer = null
        advertiser = null
        notifyChar = null
        pendingNotifies.clear()
        notifyInFlight = false
        restoreAdapterNameIfNeeded()
        module.reset()
        _state.update {
            MeetsBleUiState(
                enabled = false,
                statusNote = "Off — enable to connect with MyMeets (PC) or Mixing Meets (Android)"
            )
        }
    }

    private fun handleFirmwareMessage(msg: ByteArray, len: Int) {
        if (len <= 0) return
        val op = msg[0].toInt() and 0xFF
        if (op == 0x22 && len >= 2) {
            val payloadLen = minOf(msg[1].toInt() and 0xFF, len - 2)
            if (payloadLen > 0) {
                val data = msg.copyOfRange(2, 2 + payloadLen)
                enqueueNotify(data)
            } else {
                module.notifyDelivered()
            }
            return
        }
        if (op != 0x25 || len < 3) return
        val sub = msg[1].toInt() and 0xFF
        when (sub) {
            0x31 -> {
                val nameLen = minOf(msg[2].toInt() and 0xFF, len - 3).coerceIn(1, 24)
                val name = String(msg, 3, nameLen, Charsets.US_ASCII).trim()
                if (name.isNotEmpty() && name != advertisedName) {
                    advertisedName = name
                    _state.update { it.copy(advertisedName = name) }
                    if (isStarted && isAdvertising) {
                        startAdvertisingInternal(includeScanResponse = true)
                    }
                }
            }
            0x3E -> {
                if (len >= 4) {
                    if ((msg[3].toInt() and 0xFF) != 0) {
                        if (!isAdvertising) {
                            startAdvertisingInternal(includeScanResponse = true)
                        }
                    } else if (connectedDevice == null) {
                        // Keep advertising ready while user has MyMeets switch enabled unless they turn it off;
                        // firmware sends 25 3E 01 00 briefly between retries and shutting down adv breaks MyMeets discovery.
                    }
                }
            }
            0x5F -> {
                disconnectCentralInternal()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertisingInternal(includeScanResponse: Boolean = true) {
        if (!isStarted || !hasBlePermissions()) return
        val adv = advertiser ?: return
        stopAdvertisingInternal()
        if (includeScanResponse) {
            retriedWithoutScanResponse = false
        }

        // Rename local Bluetooth adapter to "TMGC_meets" and wait briefly for the Android BT stack
        // to apply the name before starting advertising (otherwise scanResponse broadcasts the old phone name!).
        Thread({
            if (!isStarted) return@Thread
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bm?.adapter
            var nameMatched = false
            if (adapter != null) {
                runCatching {
                    val current = adapter.name
                    if (current != advertisedName) {
                        if (previousAdapterName == null && !current.isNullOrBlank()) {
                            previousAdapterName = current
                        }
                        adapter.name = advertisedName
                        // Poll briefly (up to ~350 ms) for Android Bluetooth HAL to commit the new name
                        for (attempt in 0 until 10) {
                            if (!isStarted) return@Thread
                            Thread.sleep(35L)
                            if (adapter.name == advertisedName) {
                                nameMatched = true
                                break
                            }
                        }
                    } else {
                        nameMatched = true
                    }
                }
            }
            if (!isStarted) return@Thread

            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setConnectable(true)
                .setTimeout(0)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .build()
            val primaryData = buildPrimaryAdvertiseData()
            val scanResponse = if (includeScanResponse) buildScanResponseData() else null

            runCatching {
                if (scanResponse != null) {
                    adv.startAdvertising(settings, primaryData, scanResponse, advertiseCallback)
                } else {
                    adv.startAdvertising(settings, primaryData, advertiseCallback)
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        advertising = false,
                        statusNote = "BLE advertise call failed: ${err.message ?: err.javaClass.simpleName}"
                    )
                }
            }
            if (!nameMatched && adapter != null) {
                val actualName = runCatching { adapter.name }.getOrNull().orEmpty()
                if (actualName.isNotBlank() && actualName != advertisedName) {
                    _state.update {
                        it.copy(
                            statusNote = "Advertising 0xFFF0 (Android kept phone BT name \"$actualName\" — rename phone Bluetooth to \"TMGC_meets\" in Android Settings if MyMeets does not detect it)."
                        )
                    }
                }
            }
        }, "Emugotchi-BLE-AdvStart").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertisingInternal() {
        if (!isAdvertising) return
        isAdvertising = false
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        _state.update {
            if (it.enabled) it.copy(advertising = false) else it
        }
    }

    @SuppressLint("MissingPermission")
    private fun disconnectCentralInternal() {
        val dev = connectedDevice ?: return
        runCatching { gattServer?.cancelConnection(dev) }
    }

    @SuppressLint("MissingPermission")
    private fun restoreAdapterNameIfNeeded() {
        val orig = previousAdapterName ?: return
        previousAdapterName = null
        if (!hasBlePermissions()) return
        runCatching {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter?.name = orig
        }
    }

    private fun enqueueNotify(data: ByteArray) {
        val dev = connectedDevice
        val srv = gattServer
        val ch = notifyChar
        if (dev == null || srv == null || ch == null) {
            // Nobody connected: confirm delivery so the game never hangs waiting for 26 22 00
            module.notifyDelivered()
            return
        }
        pendingNotifies.offer(data)
        drainNextNotify()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun drainNextNotify() {
        if (notifyInFlight) return
        val next = pendingNotifies.poll() ?: return
        val dev = connectedDevice
        val srv = gattServer
        val ch = notifyChar
        if (dev == null || srv == null || ch == null) {
            module.notifyDelivered()
            return
        }
        notifyInFlight = true
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                srv.notifyCharacteristicChanged(dev, ch, false, next) == BluetoothStatusCodesCompat.SUCCESS
            } else {
                ch.value = next
                srv.notifyCharacteristicChanged(dev, ch, false)
            }
        }.getOrDefault(false)
        _state.update { it.copy(txCount = it.txCount + 1L) }
        if (!ok) {
            notifyInFlight = false
            module.notifyDelivered()
            drainNextNotify()
        }
    }

    private object BluetoothStatusCodesCompat {
        const val SUCCESS = 0
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        @SuppressLint("MissingPermission")
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            isAdvertising = true
            val actualName = runCatching {
                val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                bm?.adapter?.name
            }.getOrNull().orEmpty().ifBlank { advertisedName }
            _state.update {
                it.copy(
                    advertising = true,
                    advertisedName = actualName,
                    statusNote = if (actualName == advertisedName) {
                        "Advertising as \"$advertisedName\" (0xFFF0) — open MyMeets / Mixing Meets, then enter App -> Download / Visit on your Meets/ON!"
                    } else {
                        "Advertising 0xFFF0 as \"$actualName\" — if MyMeets does not find it, temporarily set your phone's Bluetooth name to \"TMGC_meets\" in Android Settings."
                    }
                )
            }
        }

        override fun onStartFailure(errorCode: Int) {
            isAdvertising = false
            if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE && !retriedWithoutScanResponse && isStarted) {
                retriedWithoutScanResponse = true
                startAdvertisingInternal(includeScanResponse = false)
                return
            }
            _state.update {
                it.copy(
                    advertising = false,
                    statusNote = "BLE advertising failed (${describeAdvertiseError(errorCode)}). Ensure Bluetooth is on and Nearby Devices permission is granted."
                )
            }
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedDevice = device
                notifyInFlight = false
                val label = runCatching { device.name }.getOrNull().orEmpty().ifBlank { device.address }
                module.queueMessage(MeetsBleModule.EVENT_CONNECTED, 3)
                _state.update {
                    it.copy(
                        centralConnected = true,
                        centralLabel = label,
                        statusNote = "Connected to $label — transfer in progress!"
                    )
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (connectedDevice?.address == device.address) {
                    connectedDevice = null
                }
                notifyInFlight = false
                pendingNotifies.clear()
                module.queueMessage(MeetsBleModule.EVENT_DISCONNECTED, 3)
                _state.update {
                    it.copy(
                        centralConnected = false,
                        centralLabel = "",
                        statusNote = if (isAdvertising) {
                            "Disconnected — advertising as \"$advertisedName\" (0xFFF0)..."
                        } else {
                            "Disconnected — toggle switch or select App on your Meets/ON to advertise again."
                        }
                    )
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (characteristic.uuid == WRITE_UUID && value != null && value.isNotEmpty()) {
                var off = 0
                while (off < value.size) {
                    val part = minOf(MeetsBleModule.MAX_MSG - 2, value.size - off)
                    val frame = ByteArray(part + 2)
                    frame[0] = 0x22
                    frame[1] = part.toByte()
                    System.arraycopy(value, off, frame, 2, part)
                    module.queueMessage(frame, part + 2)
                    off += part
                }
                _state.update { it.copy(rxCount = it.rxCount + 1L) }
            }
            if (responseNeeded) {
                runCatching { gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null) }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (descriptor.uuid == CCCD_UUID && value != null) {
                cccdValue = value.copyOf()
            }
            if (responseNeeded) {
                runCatching { gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null) }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            val payload = if (descriptor.uuid == CCCD_UUID) cccdValue else ByteArray(0)
            runCatching { gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, payload) }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            runCatching { gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0)) }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            notifyInFlight = false
            module.notifyDelivered()
            drainNextNotify()
        }
    }
}
