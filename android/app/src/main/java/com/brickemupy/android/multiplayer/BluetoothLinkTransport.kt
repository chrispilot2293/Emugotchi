package com.brickemupy.android.multiplayer

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local Bluetooth Classic RFCOMM (SPP) transport for side-by-side phone-to-phone Tamagotchi
 * linking without requiring Wi-Fi.
 */
class BluetoothLinkTransport private constructor(
    private val context: Context,
    private val listener: RemoteLinkTransportListener
) : RemoteLinkTransport {

    override val kind: MultiplayerTransportKind = MultiplayerTransportKind.BLUETOOTH

    private val closed = AtomicBoolean(false)
    private val writeLock = Any()

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var outStream: DataOutputStream? = null

    private var workerThread: Thread? = null

    @SuppressLint("MissingPermission")
    private fun startHosting() {
        workerThread = Thread({
            try {
                if (!hasBluetoothConnectPermission(context)) {
                    listener.onTransportError("Bluetooth permission required (grant Nearby Devices permission).")
                    return@Thread
                }
                val adapter = getBluetoothAdapter(context)
                if (adapter == null || !adapter.isEnabled) {
                    listener.onTransportError("Bluetooth is turned off. Enable Bluetooth on both phones.")
                    return@Thread
                }
                val ss = adapter.listenUsingRfcommWithServiceRecord(SDP_NAME, SERVICE_UUID)
                serverSocket = ss
                val adapterName = runCatching { adapter.name }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: LanLinkTransport.localDeviceLabel()
                listener.onTransportReady("Bluetooth: $adapterName")

                val sock = ss.accept()
                runCatching { ss.close() }
                serverSocket = null
                if (closed.get()) {
                    runCatching { sock.close() }
                    return@Thread
                }
                val remoteName = runCatching { sock.remoteDevice?.name }.getOrNull() ?: "Bluetooth Peer"
                attachSocket(sock, remoteName)
                readLoop(sock)
            } catch (e: Exception) {
                if (!closed.get()) {
                    listener.onTransportError("Bluetooth host stopped: ${e.message ?: e::class.java.simpleName}")
                }
            }
        }, "Emugotchi-BT-Host").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startConnecting(deviceAddress: String) {
        workerThread = Thread({
            try {
                if (!hasBluetoothConnectPermission(context)) {
                    listener.onTransportError("Bluetooth permission required (grant Nearby Devices permission).")
                    return@Thread
                }
                val adapter = getBluetoothAdapter(context)
                if (adapter == null || !adapter.isEnabled) {
                    listener.onTransportError("Bluetooth is turned off. Enable Bluetooth first.")
                    return@Thread
                }
                val device = adapter.getRemoteDevice(deviceAddress)
                val sock = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
                socket = sock
                runCatching {
                    if (hasBluetoothScanPermission(context)) {
                        adapter.cancelDiscovery()
                    }
                }
                sock.connect()
                if (closed.get()) {
                    runCatching { sock.close() }
                    return@Thread
                }
                val remoteName = runCatching { device.name }.getOrNull() ?: deviceAddress
                attachSocket(sock, remoteName)
                readLoop(sock)
            } catch (e: Exception) {
                if (!closed.get()) {
                    listener.onTransportError("Bluetooth connect failed: ${e.message ?: "Ensure host is listening on the other phone"}")
                }
            }
        }, "Emugotchi-BT-Client").apply {
            isDaemon = true
            start()
        }
    }

    private fun attachSocket(sock: BluetoothSocket, remoteLabel: String) {
        socket = sock
        synchronized(writeLock) {
            outStream = DataOutputStream(BufferedOutputStream(sock.outputStream, 4096))
        }
        listener.onTransportConnected(remoteLabel)
    }

    private fun readLoop(sock: BluetoothSocket) {
        try {
            val inp = DataInputStream(BufferedInputStream(sock.inputStream, 8192))
            while (!closed.get()) {
                val pkt = EmugotchiLinkProtocol.readFrameFromStream(inp) ?: break
                listener.onPacketReceived(pkt)
            }
            if (!closed.get()) {
                listener.onTransportClosed("Bluetooth peer disconnected")
            }
        } catch (e: Exception) {
            if (!closed.get()) {
                listener.onTransportClosed("Bluetooth connection closed: ${e.message ?: "EOF"}")
            }
        } finally {
            close()
        }
    }

    override fun sendPacket(type: Int, payload: ByteArray): Boolean {
        if (closed.get()) return false
        return synchronized(writeLock) {
            val out = outStream ?: return@synchronized false
            try {
                EmugotchiLinkProtocol.writeFrameToStream(out, type, payload)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(writeLock) {
            runCatching { outStream?.close() }
            outStream = null
        }
        runCatching { socket?.close() }
        socket = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    companion object {
        private const val SDP_NAME = "EmugotchiLink"
        val SERVICE_UUID: UUID = UUID.fromString("7e4a8c10-5b2e-4f91-9a3d-6c1b8e2f4a01")

        fun hasBluetoothConnectPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        fun hasBluetoothScanPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        fun getBluetoothAdapter(context: Context): BluetoothAdapter? {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            return bm?.adapter
        }

        @SuppressLint("MissingPermission")
        fun listPairedPeers(context: Context): List<DiscoveredPeer> {
            if (!hasBluetoothConnectPermission(context)) return emptyList()
            val adapter = getBluetoothAdapter(context) ?: return emptyList()
            if (!adapter.isEnabled) return emptyList()
            val bonded = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
            return bonded.mapNotNull { dev ->
                val addr = dev.address ?: return@mapNotNull null
                val name = runCatching { dev.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: addr
                DiscoveredPeer(
                    id = "bt:$addr",
                    displayName = name,
                    modelLabel = "Paired Bluetooth ($addr)",
                    transport = MultiplayerTransportKind.BLUETOOTH,
                    address = addr,
                    port = 0
                )
            }.sortedBy { it.displayName.lowercase() }
        }

        fun host(context: Context, listener: RemoteLinkTransportListener): BluetoothLinkTransport =
            BluetoothLinkTransport(context.applicationContext, listener).apply { startHosting() }

        fun connect(
            context: Context,
            deviceAddress: String,
            listener: RemoteLinkTransportListener
        ): BluetoothLinkTransport =
            BluetoothLinkTransport(context.applicationContext, listener).apply { startConnecting(deviceAddress) }
    }
}
