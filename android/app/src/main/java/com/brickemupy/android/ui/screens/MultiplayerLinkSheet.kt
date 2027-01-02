package com.brickemupy.android.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.brickemupy.android.multiplayer.BluetoothLinkTransport
import com.brickemupy.android.multiplayer.EmbeddedRelayServer
import com.brickemupy.android.multiplayer.MultiplayerTransportKind
import com.brickemupy.android.multiplayer.RemoteLinkPhase
import com.brickemupy.android.multiplayer.RemoteLinkUiState
import com.brickemupy.android.uart.UsbSerialUartManager
import com.brickemupy.android.ui.EmulatorUiState
import com.brickemupy.android.ui.EmulatorViewModel

/**
 * Unified Play-tab Link Sheet combining:
 *  0. Dual-Screen (This Phone) — concurrent local linking
 *  1. Nearby Phone / Hardware (Wi-Fi LAN, Bluetooth RFCOMM, P's 3-Way, MyMeets/Mixing Meets BLE, Paradise USB-UART)
 *  2. Online Room (Local On-Device Server + Invite Codes & Custom WebSocket Relay)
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
    val embeddedSrv = uiState.embeddedRelayState
    val meetsBle = uiState.meetsBleState
    val usbUart = uiState.usbUartState

    var selectedTab by rememberSaveable {
        mutableIntStateOf(
            when {
                remote.transportKind == MultiplayerTransportKind.ONLINE_RELAY || embeddedSrv.isRunning -> 2
                remote.transportKind == MultiplayerTransportKind.WIFI_LAN ||
                    remote.transportKind == MultiplayerTransportKind.BLUETOOTH ||
                    meetsBle.enabled || usbUart.isConnected -> 1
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
    var inviteCodeInput by rememberSaveable { mutableStateOf("") }
    var publicHostInput by rememberSaveable(embeddedSrv.publicHostOverride) {
        mutableStateOf(embeddedSrv.publicHostOverride)
    }
    var localServerPortInput by rememberSaveable { mutableStateOf(EmbeddedRelayServer.DEFAULT_PORT.toString()) }
    var showMeetsSteps by rememberSaveable { mutableStateOf(false) }
    var btPermissionHint by remember { mutableStateOf<String?>(null) }

    val btPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.all { it }
        if (granted) {
            btPermissionHint = null
            viewModel.refreshBluetoothMultiplayerPeers()
        } else {
            btPermissionHint = "Nearby Devices permission is needed for Bluetooth / BLE linking."
        }
    }

    fun requestBluetoothPermissionsIfNeeded(needAdvertise: Boolean = false, onGranted: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed = mutableListOf<String>()
            if (!BluetoothLinkTransport.hasBluetoothConnectPermission(context)) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (!BluetoothLinkTransport.hasBluetoothScanPermission(context)) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (needAdvertise &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            if (needed.isNotEmpty()) {
                btPermLauncher.launch(needed.toTypedArray())
                return
            }
        }
        onGranted()
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun shareText(subject: String, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, subject)) }
    }

    // Start Wi-Fi mDNS discovery & paired BT refresh while the Nearby tab is open
    DisposableEffect(selectedTab) {
        if (selectedTab == 1) {
            viewModel.startMultiplayerDiscovery()
            if (active?.isParadiseTama == true) {
                viewModel.scanUsbUartDevices()
            }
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
                    onCopyHint = { hint -> copyToClipboard("Emugotchi Link", hint) },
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
                            "Run a second emulated handheld concurrently on this phone via virtual IR, NFC, UART, Sound Link, or 2-Pin link."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    if (active?.is4uTama == true) {
                        Spacer(Modifier.height(8.dp))
                        ExperimentalTrialBadge(
                            text = "4U / 4U+ Link Tip: Open and initialize the connection menu on ONE device only, and leave the other 4U/4U+ awake on its Home screen before tapping Bump."
                        )
                    }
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
                    if (active != null && active.supportsLinking && active.isPlayable) {
                        val isDigi = active.category == com.brickemupy.android.model.GameCategory.DIGIMON
                        FilledTonalButton(
                            onClick = {
                                viewModel.startNewLinkedSessionInLibrary(active)
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isDigi) "+ Start New Digimon in Library & Link" else "+ Start New Tama in Library & Link")
                        }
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
                                .height(250.dp),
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
                // TAB 1: Nearby Phone (Wi-Fi LAN, Bluetooth RFCOMM, P's 4-Way)
                //        + MyMeets / Mixing Meets BLE + Paradise USB-UART
                // ---------------------------------------------------------
                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ExperimentalTrialBadge(
                            text = when {
                                active?.isPsTama == true ->
                                    "Tamagotchi P's 4-Way Ready — Host on one phone and up to 3 friends can join (4 devices total) over Wi-Fi, Bluetooth, or an Online Internet Room!"
                                active?.is4uTama == true ->
                                    "4U / 4U+ Link Tip: Only open & initialize the connection menu on ONE device — leave the other 4U/4U+ awake on its Home screen, then tap Remote Bump."
                                else ->
                                    "Experimental Trial — Connect nearby phones over Wi-Fi LAN / Hotspot or Bluetooth."
                            }
                        )

                        // --- MyMeets (PC) / Mixing Meets (Android) BLE Peripheral Section ---
                        if (active?.isMeetsOrOnTama == true) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (meetsBle.centralConnected) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "MyMeets / Mixing Meets (BLE)",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colorScheme.primary
                                            )
                                            Text(
                                                text = meetsBle.statusNote,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = meetsBle.enabled,
                                            onCheckedChange = { wantOn ->
                                                if (wantOn) {
                                                    requestBluetoothPermissionsIfNeeded(needAdvertise = true) {
                                                        viewModel.toggleMeetsBleServer(true)
                                                    }
                                                } else {
                                                    viewModel.toggleMeetsBleServer(false)
                                                }
                                            }
                                        )
                                    }
                                    if (meetsBle.enabled) {
                                        Text(
                                            text = "Advertised: ${meetsBle.advertisedName} (0xFFF0) • TX: ${meetsBle.txCount} • RX: ${meetsBle.rxCount}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { showMeetsSteps = !showMeetsSteps },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (showMeetsSteps) "Hide Step-by-Step Instructions" else "Step-by-Step: Connect to MyMeets / Mixing Meets")
                                    }
                                    if (showMeetsSteps) {
                                        Text(
                                            text = """
1. Enable Bluetooth on this phone and turn ON the "MyMeets / Mixing Meets (BLE)" switch above (grant Nearby Devices / Bluetooth Advertise permission when prompted). Advertising begins immediately as "TMGC_meets" (BLE service 0xFFF0).
2. On your emulated Tamagotchi ON / Meets, open the Connect (heart) icon -> App -> Visit or Download.
3. For MyMeets (Windows PC):
   • Turn on Bluetooth on your Windows PC (do NOT pair in Windows Settings).
   • Open MyMeets, select the item/food/wallpaper/character you want to send, and click "Send" / "Get".
   • On your emulated Tamagotchi, press B when prompted to start receiving.
4. For Mixing Meets (Android App):
   • Install Mixing Meets on a second Android device (recommended — Android cannot reliably scan its own BLE peripheral on the same phone).
   • Open Mixing Meets -> Connect -> follow the prompts while your emulated ON/Meets is on the App -> Visit / Download screen.
5. Keep Emugotchi in the foreground during the transfer (downloads take ~45–90 seconds). When finished, toggle the switch off to restore your phone's Bluetooth name.
                                            """.trimIndent(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                            HorizontalDivider()
                        }

                        // --- Real Hardware USB-UART Bridge for Paradise & My Lab ---
                        if (active?.isParadiseTama == true) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (usbUart.isConnected) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Rounded.Usb, contentDescription = null, tint = colorScheme.primary)
                                        Text(
                                            "Real Paradise Hardware Link (USB-UART)",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colorScheme.primary
                                        )
                                    }
                                    Text(
                                        text = usbUart.statusNote,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Baud:", style = MaterialTheme.typography.labelMedium)
                                        FilterChip(
                                            selected = usbUart.baudRate == UsbSerialUartManager.DEFAULT_BAUD,
                                            onClick = { viewModel.setUsbUartBaud(UsbSerialUartManager.DEFAULT_BAUD) },
                                            label = { Text("460800 (Default)") }
                                        )
                                        FilterChip(
                                            selected = usbUart.baudRate == UsbSerialUartManager.ALT_BAUD,
                                            onClick = { viewModel.setUsbUartBaud(UsbSerialUartManager.ALT_BAUD) },
                                            label = { Text("115200") }
                                        )
                                    }
                                    if (usbUart.isConnected) {
                                        Text(
                                            text = "UART TX: ${usbUart.txBytes} B • RX: ${usbUart.rxBytes} B",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (usbUart.isConnected) {
                                            Button(
                                                onClick = { viewModel.disconnectUsbUart() },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = colorScheme.error,
                                                    contentColor = colorScheme.onError
                                                ),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Disconnect UART")
                                            }
                                        } else {
                                            Button(
                                                onClick = { viewModel.connectUsbUart() },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Connect USB-UART")
                                            }
                                            FilledTonalButton(onClick = { viewModel.scanUsbUartDevices() }) {
                                                Icon(Icons.Rounded.Refresh, contentDescription = "Scan", modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }
                                }
                            }
                            HorizontalDivider()
                        }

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
                // TAB 2: Online Room (Truly-Online Global Internet Relay + Invite Codes)
                // ---------------------------------------------------------
                2 -> {
                    var showAdvancedSelfHost by rememberSaveable { mutableStateOf(false) }
                    val activeGlobalInvite = remember(remote.roomCode, remote.hostAddressHint) {
                        if (remote.hostAddressHint.startsWith("EMUG1-", ignoreCase = true)) {
                            remote.hostAddressHint
                        } else if (remote.roomCode.isNotBlank()) {
                            com.brickemupy.android.multiplayer.EmugotchiLinkProtocol.encodeInviteCode(
                                com.brickemupy.android.multiplayer.PublicInternetRelayTransport.PUBLIC_RELAY_SENTINEL,
                                remote.roomCode
                            )
                        } else ""
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ExperimentalTrialBadge(
                            text = "Global Internet Room — Connects over ANY Wi-Fi or 4G/5G Mobile Data network worldwide (no port forwarding, end-to-end encrypted, supports up to 4 devices for P's)."
                        )

                        // --- Primary: Global Internet Room (Works on Wi-Fi & 4G/5G Mobile Data) ---
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (remote.transportKind == MultiplayerTransportKind.ONLINE_RELAY && remote.isActive) {
                                colorScheme.primaryContainer
                            } else {
                                colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.Public, contentDescription = null, tint = colorScheme.primary)
                                    Text(
                                        "Global Internet Room (Wi-Fi & Mobile Data)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colorScheme.primary
                                    )
                                }
                                Text(
                                    text = "Create an encrypted room over the internet and share the 6-letter Room Code or 1-tap Invite Code with friends anywhere.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = {
                                        val (formattedCode, _) = viewModel.createAndJoinGlobalOnlineRoom()
                                        roomCodeInput = formattedCode
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Create Internet Room")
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
                                        onClick = { viewModel.joinGlobalOnlineRoom(roomCodeInput) },
                                        enabled = roomCodeInput.filter { it.isLetterOrDigit() }.length >= 4
                                    ) {
                                        Text("Join")
                                    }
                                }

                                if (remote.transportKind == MultiplayerTransportKind.ONLINE_RELAY &&
                                    remote.isActive &&
                                    activeGlobalInvite.isNotBlank()
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = colorScheme.surface.copy(alpha = 0.72f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Text(
                                                text = "Room Code: ${remote.roomCode}",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = activeGlobalInvite,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilledTonalButton(
                                            onClick = { copyToClipboard("Emugotchi Invite Code", activeGlobalInvite) },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Copy Invite")
                                        }
                                        Button(
                                            onClick = {
                                                shareText(
                                                    "Emugotchi Online Room",
                                                    "Join my Emugotchi Internet Room (${remote.roomCode})!\nOpen Device Link -> Online -> Join Room Code ${remote.roomCode} or paste:\n$activeGlobalInvite"
                                                )
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Share Invite")
                                        }
                                    }
                                }
                            }
                        }

                        // --- Join with 1-Paste Invite Code ---
                        Text("Join Friend via Invite Code", style = MaterialTheme.typography.titleSmall, color = colorScheme.primary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = inviteCodeInput,
                                onValueChange = { inviteCodeInput = it.trim() },
                                label = { Text("Paste Invite Code") },
                                placeholder = { Text("EMUG1-...") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = { viewModel.joinWithInviteCode(inviteCodeInput) },
                                enabled = inviteCodeInput.startsWith("EMUG1-", ignoreCase = true)
                            ) {
                                Text("Join")
                            }
                        }

                        HorizontalDivider()

                        OutlinedButton(
                            onClick = { showAdvancedSelfHost = !showAdvancedSelfHost },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Dns, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (showAdvancedSelfHost) "Hide Advanced: Custom / Local Relay Server"
                                else "Advanced: Custom WebSocket or Local LAN Server"
                            )
                        }

                        if (showAdvancedSelfHost) {
                            // --- External WebSocket Relay Server (Cloudflare Worker / Custom) ---
                            Text("Custom External Relay Server", style = MaterialTheme.typography.titleSmall, color = colorScheme.primary)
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
                                    Text("Create Custom Room")
                                }
                                OutlinedButton(
                                    onClick = { viewModel.saveOnlineRelayUrl(relayUrlInput) },
                                    enabled = relayUrlInput.isNotBlank()
                                ) {
                                    Text("Save URL")
                                }
                            }

                            HorizontalDivider()

                            // --- On-Device Local LAN / Port-Forwarded Server ---
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (embeddedSrv.isRunning) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            "Local LAN / Port-Forwarded Server",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colorScheme.primary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Switch(
                                            checked = embeddedSrv.isRunning,
                                            onCheckedChange = { on ->
                                                if (on) {
                                                    val portNum = localServerPortInput.toIntOrNull() ?: EmbeddedRelayServer.DEFAULT_PORT
                                                    viewModel.startEmbeddedRelayServer(portNum, publicHostInput)
                                                } else {
                                                    viewModel.stopEmbeddedRelayServer()
                                                }
                                            }
                                        )
                                    }
                                    Text(
                                        text = embeddedSrv.statusNote,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = localServerPortInput,
                                            onValueChange = { localServerPortInput = it.filter(Char::isDigit).take(5) },
                                            label = { Text("Port") },
                                            singleLine = true,
                                            enabled = !embeddedSrv.isRunning,
                                            modifier = Modifier.width(96.dp)
                                        )
                                        OutlinedTextField(
                                            value = publicHostInput,
                                            onValueChange = {
                                                publicHostInput = it
                                                if (embeddedSrv.isRunning) viewModel.updateEmbeddedRelayHost(it)
                                            },
                                            label = { Text("Public Host / DDNS") },
                                            placeholder = { Text("myhost.ddns.net") },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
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
                            val multiStr = if (remote.connectedPeerCount >= 2) " • ${remote.connectedPeerCount} peers" else ""
                            "${remote.transportKind.label}$multiStr$pingStr"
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
