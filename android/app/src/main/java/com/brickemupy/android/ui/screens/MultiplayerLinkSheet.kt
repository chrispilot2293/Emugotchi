package com.brickemupy.android.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.brickemupy.android.model.BrickGameEntry
import com.brickemupy.android.multiplayer.BluetoothLinkTransport
import com.brickemupy.android.multiplayer.MultiplayerTransportKind
import com.brickemupy.android.multiplayer.RemoteLinkPhase
import com.brickemupy.android.multiplayer.RemoteLinkUiState
import com.brickemupy.android.ui.EmulatorUiState
import com.brickemupy.android.ui.EmulatorViewModel

/**
 * Unified Play-tab Link Sheet combining:
 *  0. Dual-Screen (This Phone) — existing concurrent local linking
 *  1. Nearby Phone (Wi-Fi LAN / Bluetooth RFCOMM — Experimental Trial)
 *  2. Online Room (Room Code WebSocket Relay — Experimental Trial)
 */
@Composable
fun UnifiedLinkBottomSheet(
    uiState: EmulatorUiState,
    viewModel: EmulatorViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val active = uiState.activeGame
    val remote = uiState.remoteLinkState

    var selectedTab by rememberSaveable {
        mutableIntStateOf(
            when (remote.transportKind) {
                MultiplayerTransportKind.WIFI_LAN, MultiplayerTransportKind.BLUETOOTH -> 1
                MultiplayerTransportKind.ONLINE_RELAY -> 2
                else -> 0
            }
        )
    }

    val compatiblePeers = remember(uiState.catalog, active) {
        if (active == null || !active.supportsLinking) emptyList()
        else uiState.catalog.filter { candidate ->
            candidate.isPlayable && active.canLinkWith(candidate)
        }
    }

    var manualWifiAddr by rememberSaveable { mutableStateOf("") }
    var relayUrlInput by rememberSaveable(uiState.prefs.onlineRelayUrl) {
        mutableStateOf(uiState.prefs.onlineRelayUrl)
    }
    var roomCodeInput by rememberSaveable { mutableStateOf(remote.roomCode) }
    var btPermissionHint by remember { mutableStateOf<String?>(null) }

    val btPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.all { it }
        if (granted) {
            btPermissionHint = null
            viewModel.refreshBluetoothMultiplayerPeers()
        } else {
            btPermissionHint = "Nearby Devices permission is needed for Bluetooth linking."
        }
    }

    fun requestBluetoothPermissionsIfNeeded(onGranted: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (!BluetoothLinkTransport.hasBluetoothConnectPermission(context) ||
                !BluetoothLinkTransport.hasBluetoothScanPermission(context))
        ) {
            btPermLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
        } else {
            onGranted()
        }
    }

    // Start Wi-Fi mDNS discovery & paired BT refresh while the Nearby tab is open
    DisposableEffect(selectedTab) {
        if (selectedTab == 1) {
            viewModel.startMultiplayerDiscovery()
        }
        onDispose {
            viewModel.stopMultiplayerDiscovery()
        }
    }

    val isNfcBumpModel = remember(active) {
        active != null && (active.is4uTama || (active.isMonochromeT7 && !active.isTamaGoTama))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp)
        ) {
            Text("Device Link", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))

            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Dual-Screen") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Nearby") }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("Online") }
                )
            }

            Spacer(Modifier.height(12.dp))

            // Active Remote Link Status Card (visible across Nearby & Online tabs)
            if (selectedTab != 0 && (remote.isActive || remote.statusNote.isNotBlank())) {
                RemoteLinkStatusCard(
                    remote = remote,
                    showBumpButton = remote.isConnected && isNfcBumpModel,
                    onCopyHint = { hint ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Emugotchi Link", hint))
                    },
                    onTriggerBump = { viewModel.triggerRemoteMultiplayerBump() },
                    onDisconnect = { viewModel.disconnectRemoteMultiplayer() }
                )
                Spacer(Modifier.height(12.dp))
            }

            when (selectedTab) {
                // ---------------------------------------------------------
                // TAB 0: Existing Dual-Screen Local Emulation
                // ---------------------------------------------------------
                0 -> {
                    Text(
                        text = if (uiState.linkedPeerGame != null) {
                            "Linked with ${uiState.linkedPeerGame.displayName} — both devices are running live on this phone."
                        } else {
                            "Run a second emulated handheld concurrently on this phone via virtual IR, NFC, UART, or 2-Pin link."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    if (uiState.linkedPeerGame != null) {
                        Button(
                            onClick = {
                                viewModel.stopLinkedPeerDevice()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Disconnect ${uiState.linkedPeerGame.displayName}")
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(10.dp))
                    }
                    if (compatiblePeers.isEmpty()) {
                        Text(
                            text = "No compatible playable handhelds found for ${active?.core ?: "this core"}. Attach ROMs in the Library tab first.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.tertiary
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(compatiblePeers, key = { "peer_" + it.id + "_" + it.fileName }) { peer ->
                                Surface(
                                    onClick = {
                                        viewModel.startLinkedPeerDevice(peer)
                                        onDismiss()
                                    },
                                    shape = MaterialTheme.shapes.large,
                                    color = colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(peer.displayName, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                text = "${peer.core} • Dual-Screen Link",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colorScheme.primary
                                            )
                                        }
                                        Icon(Icons.Rounded.Link, contentDescription = null, tint = colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }

                // ---------------------------------------------------------
                // TAB 1: Nearby Phone (Wi-Fi LAN + Bluetooth RFCOMM Trial)
                // ---------------------------------------------------------
                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ExperimentalTrialBadge(
                            text = "Experimental Trial — Test connecting two phones over Wi-Fi LAN / Hotspot or Bluetooth."
                        )

                        // Wi-Fi LAN Section
                        Text("Wi-Fi LAN / Hotspot", style = MaterialTheme.typography.titleSmall, color = colorScheme.primary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.startWifiMultiplayerHost() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Host Wi-Fi")
                            }
                            FilledTonalButton(
                                onClick = { viewModel.startMultiplayerDiscovery() }
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Scan", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Scan")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = manualWifiAddr,
                                onValueChange = { manualWifiAddr = it },
                                label = { Text("Direct IP:Port") },
                                placeholder = { Text("192.168.1.42:49152") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                onClick = { viewModel.connectWifiMultiplayerAddress(manualWifiAddr) },
                                enabled = manualWifiAddr.isNotBlank()
                            ) {
                                Text("Join")
                            }
                        }

                        val lanPeers = remote.discoveredPeers.filter { it.transport == MultiplayerTransportKind.WIFI_LAN }
                        if (lanPeers.isNotEmpty()) {
                            Text("Discovered on Wi-Fi", style = MaterialTheme.typography.labelMedium, color = colorScheme.onSurfaceVariant)
                            lanPeers.forEach { peer ->
                                Surface(
                                    onClick = { viewModel.connectDiscoveredMultiplayerPeer(peer) },
                                    shape = MaterialTheme.shapes.medium,
                                    color = colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(peer.displayName, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "${peer.modelLabel} • ${peer.address}:${peer.port}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colorScheme.primary
                                            )
                                        }
                                        Icon(Icons.Rounded.Wifi, contentDescription = null, tint = colorScheme.primary)
                                    }
                                }
                            }
                        }

                        HorizontalDivider()

                        // Bluetooth Classic RFCOMM Section
                        Text("Bluetooth (Paired Phones)", style = MaterialTheme.typography.titleSmall, color = colorScheme.primary)
                        if (btPermissionHint != null) {
                            Text(btPermissionHint!!, style = MaterialTheme.typography.bodySmall, color = colorScheme.error)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    requestBluetoothPermissionsIfNeeded {
                                        viewModel.startBluetoothMultiplayerHost()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Host Bluetooth")
                            }
                            FilledTonalButton(
                                onClick = {
                                    requestBluetoothPermissionsIfNeeded {
                                        viewModel.refreshBluetoothMultiplayerPeers()
                                    }
                                }
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Paired")
                            }
                        }

                        val btPeers = remote.discoveredPeers.filter { it.transport == MultiplayerTransportKind.BLUETOOTH }
                        if (btPeers.isEmpty()) {
                            Text(
                                text = "Pair both Android phones in system Bluetooth settings first, tap Host Bluetooth on one phone, then tap the paired phone here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant
                            )
                        } else {
                            btPeers.forEach { peer ->
                                Surface(
                                    onClick = {
                                        requestBluetoothPermissionsIfNeeded {
                                            viewModel.connectDiscoveredMultiplayerPeer(peer)
                                        }
                                    },
                                    shape = MaterialTheme.shapes.medium,
                                    color = colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(peer.displayName, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                peer.modelLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Icon(Icons.Rounded.Bluetooth, contentDescription = null, tint = colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }

                // ---------------------------------------------------------
                // TAB 2: Online Room Code Relay (Experimental Trial)
                // ---------------------------------------------------------
                2 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ExperimentalTrialBadge(
                            text = "Experimental Online Trial — E2E room-encrypted WebSocket relay. Both players enter the same Relay URL and 6-character Room Code."
                        )

                        OutlinedTextField(
                            value = relayUrlInput,
                            onValueChange = { relayUrlInput = it },
                            label = { Text("Relay Server URL (wss:// or ws://)") },
                            placeholder = { Text("wss://your-worker.workers.dev") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val created = viewModel.createAndJoinOnlineRoom(relayUrlInput)
                                    roomCodeInput = created
                                },
                                enabled = relayUrlInput.isNotBlank(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Create Room")
                            }
                            OutlinedButton(
                                onClick = { viewModel.saveOnlineRelayUrl(relayUrlInput) },
                                enabled = relayUrlInput.isNotBlank()
                            ) {
                                Text("Save URL")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = roomCodeInput,
                                onValueChange = { roomCodeInput = it.uppercase().take(12) },
                                label = { Text("Room Code") },
                                placeholder = { Text("K7P-4XM") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                onClick = { viewModel.joinOnlineRoom(relayUrlInput, roomCodeInput) },
                                enabled = relayUrlInput.isNotBlank() && roomCodeInput.length >= 4
                            ) {
                                Text("Join Room")
                            }
                        }

                        Text(
                            text = "Tip: Deploy the included tools/multiplayer-relay/cloudflare-worker.js (free Cloudflare Workers tier) or run node tools/multiplayer-relay/node-relay.mjs to test online rooms.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExperimentalTrialBadge(text: String) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colorScheme.tertiaryContainer.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, colorScheme.tertiary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun RemoteLinkStatusCard(
    remote: RemoteLinkUiState,
    showBumpButton: Boolean,
    onCopyHint: (String) -> Unit,
    onTriggerBump: () -> Unit,
    onDisconnect: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = when {
        remote.phase == RemoteLinkPhase.ERROR || !remote.isPeerCompatible -> colorScheme.errorContainer
        remote.isConnected -> colorScheme.primaryContainer
        else -> colorScheme.secondaryContainer
    }
    val contentColor = when {
        remote.phase == RemoteLinkPhase.ERROR || !remote.isPeerCompatible -> colorScheme.onErrorContainer
        remote.isConnected -> colorScheme.onPrimaryContainer
        else -> colorScheme.onSecondaryContainer
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val headline = when {
                        remote.isConnected -> {
                            val pingStr = if (remote.rttMs >= 0) " • ${remote.rttMs} ms" else ""
                            "${remote.transportKind.label}$pingStr"
                        }
                        remote.phase == RemoteLinkPhase.HOSTING -> "Hosting (${remote.transportKind.label})"
                        remote.phase == RemoteLinkPhase.CONNECTING -> "Connecting (${remote.transportKind.label})"
                        remote.phase == RemoteLinkPhase.ERROR -> "Link Error"
                        else -> "Link Status"
                    }
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor
                    )
                    if (remote.hostAddressHint.isNotBlank() && !remote.isConnected) {
                        Text(
                            text = remote.hostAddressHint,
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            color = contentColor
                        )
                    }
                    if (remote.statusNote.isNotBlank()) {
                        Text(
                            text = remote.statusNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor.copy(alpha = 0.9f)
                        )
                    }
                    if (remote.isConnected) {
                        Text(
                            text = "Packets TX: ${remote.txPackets}  •  RX: ${remote.rxPackets}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = contentColor.copy(alpha = 0.85f)
                        )
                    }
                }
                if (remote.hostAddressHint.isNotBlank() && !remote.isConnected) {
                    IconButton(onClick = { onCopyHint(remote.hostAddressHint) }) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy", tint = contentColor)
                    }
                }
            }
            if (remote.isActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (showBumpButton) {
                        FilledTonalButton(
                            onClick = onTriggerBump,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Nfc, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Remote Bump")
                        }
                    }
                    Button(
                        onClick = onDisconnect,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.error,
                            contentColor = colorScheme.onError
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Disconnect")
                    }
                }
            }
        }
    }
}
