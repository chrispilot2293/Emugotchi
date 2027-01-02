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

    private class PeerConn(
        val socket: BluetoothSocket,
        val label: String,
        val writeLock: Any = Any()
    ) {
        val out = socket.outputStream
        fun sendFrame(frame: ByteArray): Boolean = synchronized(writeLock) {
            try {
                out.write(frame)
                out.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
        fun closeQuietly() {
            runCatching { out.close() }
            runCatching { socket.close() }
        }
    }

    private val closed = AtomicBoolean(false)
    private val peers = java.util.concurrent.CopyOnWriteArrayList<PeerConn>()

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null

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
                val ss = runCatching {
                    adapter.listenUsingInsecureRfcommWithServiceRecord(SDP_NAME, SERVICE_UUID)
                }.getOrElse {
                    adapter.listenUsingRfcommWithServiceRecord(SDP_NAME, SERVICE_UUID)
                }
                serverSocket = ss
                val adapterName = runCatching { adapter.name }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: LanLinkTransport.localDeviceLabel()
                listener.onTransportReady("Bluetooth: $adapterName")

                // Accept up to 3 simultaneous RFCOMM peers (supports 2-player AND Tamagotchi P's 3-way & 4-way link!)
                while (!closed.get()) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    if (closed.get()) {
                        runCatching { sock.close() }
                        break
                    }
                    if (peers.size >= MAX_PEERS) {
                        runCatching { sock.close() }
                        continue
                    }
                    val remoteName = runCatching { sock.remoteDevice?.name }.getOrNull() ?: "Bluetooth Peer"
                    val conn = PeerConn(sock, remoteName)
                    peers.add(conn)
                    listener.onTransportConnected(remoteName)
                    Thread({ readLoop(conn, isHostHub = true) }, "Emugotchi-BT-Peer-${peers.size}").apply {
                        isDaemon = true
                        start()
                    }
                }
            } catch (e: Exception) {
                if (!closed.get() && peers.isEmpty()) {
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
                runCatching {
                    if (hasBluetoothScanPermission(context)) {
                        adapter.cancelDiscovery()
                    }
                }
                var sock: BluetoothSocket? = null
                try {
                    val insecure = device.createInsecureRfcommSocketToServiceRecord(SERVICE_UUID)
                    insecure.connect()
                    sock = insecure
                } catch (_: Exception) {
                    runCatching { sock?.close() }
                    val secure = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
                    secure.connect()
                    sock = secure
                }
                val connectedSock = sock ?: throw IllegalStateException("Could not open Bluetooth RFCOMM socket")
                if (closed.get()) {
                    runCatching { connectedSock.close() }
                    return@Thread
                }
                val remoteName = runCatching { device.name }.getOrNull() ?: deviceAddress
                val conn = PeerConn(connectedSock, remoteName)
                peers.add(conn)
                listener.onTransportConnected(remoteName)
                readLoop(conn, isHostHub = false)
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

    private fun readLoop(conn: PeerConn, isHostHub: Boolean) {
        try {
            val inp = DataInputStream(BufferedInputStream(conn.socket.inputStream, 4096))
            while (!closed.get()) {
                val pkt = EmugotchiLinkProtocol.readFrameFromStream(inp) ?: break
                // Multi-peer hub relay (P's 3-way): broadcast link traffic to all other connected peers!
                if (isHostHub && peers.size > 1 && isBroadcastTraffic(pkt.type)) {
                    val frame = EmugotchiLinkProtocol.encodeFrame(pkt.type, pkt.payload)
                    for (other in peers) {
                        if (other !== conn) other.sendFrame(frame)
                    }
                }
                listener.onPacketReceived(pkt)
            }
        } catch (_: Exception) {
        } finally {
            peers.remove(conn)
            conn.closeQuietly()
            if (!closed.get() && peers.isEmpty()) {
                listener.onTransportClosed("Bluetooth peer disconnected")
                close()
            }
        }
    }

    private fun isBroadcastTraffic(type: Int): Boolean =
        type == EmugotchiLinkProtocol.TYPE_IR_UART ||
            type == EmugotchiLinkProtocol.TYPE_IR_GPIO ||
            type == EmugotchiLinkProtocol.TYPE_NFC_BUMP ||
            type == EmugotchiLinkProtocol.TYPE_UART_RAW ||
            type == EmugotchiLinkProtocol.TYPE_CLASSIC_IR ||
            type == EmugotchiLinkProtocol.TYPE_CLASSIC_PIN ||
            type == EmugotchiLinkProtocol.TYPE_SOUND_LINK_TONES ||
            type == EmugotchiLinkProtocol.TYPE_HELLO

    override fun sendPacket(type: Int, payload: ByteArray): Boolean {
        if (closed.get() || peers.isEmpty()) return false
        val frame = EmugotchiLinkProtocol.encodeFrame(type, payload)
        var anySent = false
        for (p in peers) {
            if (p.sendFrame(frame)) anySent = true
        }
        return anySent
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        for (p in peers) p.closeQuietly()
        peers.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    companion object {
        private const val MAX_PEERS = 3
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
