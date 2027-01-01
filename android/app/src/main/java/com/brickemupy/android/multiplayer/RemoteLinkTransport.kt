package com.brickemupy.android.multiplayer

enum class MultiplayerTransportKind(val label: String) {
    NONE("None"),
    WIFI_LAN("Wi-Fi LAN"),
    BLUETOOTH("Bluetooth"),
    ONLINE_RELAY("Online Relay")
}

enum class RemoteLinkPhase {
    IDLE,
    HOSTING,
    DISCOVERING,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class DiscoveredPeer(
    val id: String,
    val displayName: String,
    val modelLabel: String,
    val transport: MultiplayerTransportKind,
    val address: String,
    val port: Int = 0
)

data class RemoteLinkUiState(
    val phase: RemoteLinkPhase = RemoteLinkPhase.IDLE,
    val transportKind: MultiplayerTransportKind = MultiplayerTransportKind.NONE,
    val hostAddressHint: String = "",
    val roomCode: String = "",
    val peerDeviceName: String = "",
    val peerModelName: String = "",
    val peerModelId: String = "",
    val isPeerCompatible: Boolean = true,
    val rttMs: Int = -1,
    val txPackets: Long = 0L,
    val rxPackets: Long = 0L,
    val connectedPeerCount: Int = 0,
    val connectedPeerNames: List<String> = emptyList(),
    val discoveredPeers: List<DiscoveredPeer> = emptyList(),
    val statusNote: String = ""
) {
    val isActive: Boolean
        get() = phase == RemoteLinkPhase.HOSTING ||
            phase == RemoteLinkPhase.CONNECTING ||
            phase == RemoteLinkPhase.CONNECTED

    val isConnected: Boolean
        get() = phase == RemoteLinkPhase.CONNECTED
}

interface RemoteLinkTransportListener {
    fun onTransportReady(hostHint: String) {}
    fun onTransportConnected(remoteLabel: String)
    fun onPacketReceived(packet: EmugotchiLinkProtocol.LinkPacket)
    fun onTransportClosed(reason: String)
    fun onTransportError(message: String)
}

interface RemoteLinkTransport {
    val kind: MultiplayerTransportKind
    fun sendPacket(type: Int, payload: ByteArray): Boolean
    fun close()
}
