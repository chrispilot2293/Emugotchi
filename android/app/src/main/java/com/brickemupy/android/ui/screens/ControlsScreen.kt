package com.brickemupy.android.ui.screens

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.Wifi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Usb
import com.brickemupy.android.model.ControlDefaults
import com.brickemupy.android.model.ControlShape
import com.brickemupy.android.model.HapticStrength
import com.brickemupy.android.ui.EmulatorUiState
import com.brickemupy.android.ui.EmulatorViewModel
import com.brickemupy.android.ui.components.WearAdbInstallDialog
import com.brickemupy.android.util.BackgroundRestrictionHelper
import com.brickemupy.android.widget.BrickWidgetProvider
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControlsScreen(
    uiState: EmulatorUiState,
    viewModel: EmulatorViewModel,
    onShareWearApk: () -> Unit = {},
    onRequestNotificationPermission: () -> Unit = {},
    onExportSaveBackup: () -> Unit = {},
    onImportSaveBackup: () -> Unit = {},
    hasBottomFloatingNav: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val global = uiState.prefs.globalControls
    val profile = uiState.activeControlProfile
    var renamingButtonId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showWearAdbWizard by remember { mutableStateOf(false) }
    var touchOverlayExpanded by remember { mutableStateOf(false) }
    var keymapExpanded by remember { mutableStateOf(false) }
    var isUnrestrictedBackground by remember {
        mutableStateOf(BackgroundRestrictionHelper.isUnrestricted(context))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isUnrestrictedBackground = BackgroundRestrictionHelper.isUnrestricted(context)
                viewModel.refreshUsbIrdaDevices()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 14.dp,
            bottom = if (hasBottomFloatingNav) 104.dp else 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text("Controls & Settings", style = MaterialTheme.typography.displaySmall)
                Text(
                    text = "Watch companion, touch & keymap controls, USB IrDA hardware, background sync, and app updates.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant
                )
            }
        }

        // 1. Wear OS Companion & Watch Sync Card (Moved to top)
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Watch,
                                contentDescription = null,
                                tint = cs.primary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Wear OS Watch Companion", style = MaterialTheme.typography.titleMedium)
                        }
                        IconButton(onClick = { viewModel.refreshPairedWatches() }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh paired watches")
                        }
                    }

                    if (uiState.pairedWatches.isEmpty()) {
                        Text(
                            text = "No paired Wear OS watch detected right now. Connect your watch via Bluetooth/Wear OS app, or install the embedded signed Watch APK directly.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant
                        )
                    } else {
                        uiState.pairedWatches.forEach { watch ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(watch.displayName, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = if (watch.isCompanionInstalled) {
                                                "Companion installed • Ready to sync"
                                            } else {
                                                "Connected • Watch app not yet installed"
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (watch.isCompanionInstalled) cs.primary else cs.secondary
                                        )
                                    }
                                    if (!watch.isCompanionInstalled) {
                                        FilledTonalButton(
                                            onClick = { showWearAdbWizard = true },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text("Direct Install")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    val localIp = remember(uiState.pairedWatches) {
                        com.brickemupy.android.wearsync.NetworkMirrorServer.getLocalIpAddresses().firstOrNull()
                    }
                    val mirrorPort = com.brickemupy.android.wearsync.NetworkMirrorServer.currentPort()
                    val wifiClients = com.brickemupy.android.wearsync.NetworkMirrorServer.connectedClientCount()
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (wifiClients > 0) {
                                        "Wi-Fi / Mobile Mirror Active ($wifiClients watch)"
                                    } else {
                                        "Wi-Fi & Mobile Data Fallback Ready"
                                    },
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            Text(
                                text = if (localIp != null) {
                                    "When watch Bluetooth is off, the watch auto-connects over Wi-Fi ($localIp:$mirrorPort) or Wear Cloud Sync (Wi-Fi / Mobile Data)."
                                } else {
                                    "When watch Bluetooth is off, the watch auto-connects over Wear Cloud Sync (Wi-Fi / Mobile Data) or local Wi-Fi."
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    SettingToggleRow(
                        title = "Auto-Push ROM & State to Watch Storage",
                        subtitle = "Automatically copies active ROM, SVG, EEPROM, LCD colors, and state directly to watch internal storage on pause",
                        checked = uiState.prefs.autoSyncWearOs,
                        onCheckedChange = { viewModel.setAutoSyncWearOs(it) }
                    )

                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { showWearAdbWizard = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Direct Install to Watch (Wireless ADB)")
                    }

                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(
                        onClick = { viewModel.syncActiveGameToWatch() },
                        enabled = uiState.activeGame != null && !uiState.isSyncingToWatch,
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (uiState.isSyncingToWatch) "Pushing ROM to Watch Storage…" else "Push ROM & State to Watch Storage"
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onShareWearApk,
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Export / Share Embedded Watch APK")
                    }
                }
            }
        }

        // 2. Touch & Overlay Configuration Card (Collapsed by default)
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { touchOverlayExpanded = !touchOverlayExpanded }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.TouchApp,
                                contentDescription = null,
                                tint = cs.primary
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Touch & Overlay Input", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = if (touchOverlayExpanded) {
                                        "Faceplate touch, overlay layout, opacity & haptics"
                                    } else {
                                        "Tap to configure touch hitboxes, overlay & haptics"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            imageVector = if (touchOverlayExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (touchOverlayExpanded) "Collapse" else "Expand",
                            tint = cs.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = touchOverlayExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                        ) {
                            HorizontalDivider(modifier = Modifier.padding(bottom = 10.dp))

                            SettingToggleRow(
                                title = "Direct Faceplate Touch",
                                subtitle = "Tap buttons directly on the rendered handheld casing",
                                checked = global.directFaceplateTouch,
                                onCheckedChange = { v -> viewModel.updateGlobalControls { it.copy(directFaceplateTouch = v) } }
                            )

                            SettingToggleRow(
                                title = "On-Screen Arcade Overlay",
                                subtitle = "Floating customizable touch controls over the handheld",
                                checked = global.showOverlayControls,
                                onCheckedChange = { v -> viewModel.updateGlobalControls { it.copy(showOverlayControls = v) } }
                            )

                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = { viewModel.startOverlayLayoutEditor() },
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.large
                            ) {
                                Icon(Icons.Rounded.OpenWith, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Drag-and-Drop Overlay Layout Editor")
                            }

                            Spacer(Modifier.height(10.dp))
                            SettingToggleRow(
                                title = "Slide Across Directional Buttons",
                                subtitle = "Smoothly roll thumb between adjacent buttons",
                                checked = global.slideAcrossButtons,
                                onCheckedChange = { v -> viewModel.updateGlobalControls { it.copy(slideAcrossButtons = v) } }
                            )

                            SettingToggleRow(
                                title = "Show Faceplate Hitboxes",
                                subtitle = "Highlight touchable button regions on the SVG body",
                                checked = global.showFaceplateHitboxes,
                                onCheckedChange = { v -> viewModel.updateGlobalControls { it.copy(showFaceplateHitboxes = v) } }
                            )

                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Faceplate Hitbox Padding (${(global.faceplateHitboxPadding * 100).roundToInt()}%)",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Slider(
                                value = global.faceplateHitboxPadding,
                                onValueChange = { v -> viewModel.updateGlobalControls { it.copy(faceplateHitboxPadding = v) } },
                                valueRange = 0f..0.45f
                            )

                            Text(
                                text = "Overlay Opacity (${(global.overlayOpacity * 100).roundToInt()}%)",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Slider(
                                value = global.overlayOpacity,
                                onValueChange = { v -> viewModel.updateGlobalControls { it.copy(overlayOpacity = v) } },
                                valueRange = 0.25f..1.0f
                            )

                            Text(
                                text = "Overlay Global Scale (${(global.overlayScale * 100).roundToInt()}%)",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Slider(
                                value = global.overlayScale,
                                onValueChange = { v -> viewModel.updateGlobalControls { it.copy(overlayScale = v) } },
                                valueRange = 0.70f..1.50f
                            )

                            Spacer(Modifier.height(6.dp))
                            Text("Haptic Feedback", style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                HapticStrength.entries.forEach { h ->
                                    FilterChip(
                                        selected = global.hapticStrength == h,
                                        onClick = {
                                            viewModel.updateGlobalControls { it.copy(hapticStrength = h) }
                                            viewModel.triggerHaptic(h)
                                        },
                                        label = { Text(h.displayName) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Per-Game Buttons & Keymap Studio (Collapsed by default)
        if (profile != null && uiState.activeGame != null) {
            item {
                Card(
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { keymapExpanded = !keymapExpanded }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Gamepad,
                                    contentDescription = null,
                                    tint = cs.primary
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text("Buttons & Keymap", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = "${uiState.activeGame.displayName} • ${profile.buttons.size} buttons",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.primary
                                    )
                                }
                            }
                            Icon(
                                imageVector = if (keymapExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (keymapExpanded) "Collapse" else "Expand",
                                tint = cs.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = keymapExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                HorizontalDivider()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    OutlinedButton(
                                        onClick = { viewModel.resetActiveGameControls() },
                                        shape = MaterialTheme.shapes.large
                                    ) {
                                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Reset Bindings")
                                    }
                                }
                                profile.buttons.forEach { btn ->
                                    val boundCode = profile.keyBindings[btn.buttonId] ?: KeyEvent.KEYCODE_UNKNOWN
                                    ElevatedCard(
                                        shape = MaterialTheme.shapes.large,
                                        colors = CardDefaults.elevatedCardColors(containerColor = cs.surfaceContainerHigh)
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = "${btn.label}  (${btn.buttonId})",
                                                        style = MaterialTheme.typography.titleSmall
                                                    )
                                                    Text(
                                                        text = "Key/Gamepad: ${ControlDefaults.keyCodeDisplayName(boundCode)}",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = cs.primary
                                                    )
                                                }
                                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    IconButton(
                                                        onClick = {
                                                            renamingButtonId = btn.buttonId
                                                            renameText = btn.label
                                                        }
                                                    ) {
                                                        Icon(Icons.Rounded.Edit, contentDescription = "Rename label")
                                                    }
                                                    FilledTonalIconButton(
                                                        onClick = {
                                                            viewModel.updateOverlayButton(btn.buttonId) { it.copy(visible = !it.visible) }
                                                        }
                                                    ) {
                                                        Icon(
                                                            imageVector = if (btn.visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                                            contentDescription = "Toggle overlay visibility"
                                                        )
                                                    }
                                                    FilledTonalButton(
                                                        onClick = { viewModel.startKeyCapture(btn.buttonId) },
                                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.Keyboard, contentDescription = null, modifier = Modifier.size(16.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text("Bind")
                                                    }
                                                }
                                            }

                                            Spacer(Modifier.height(6.dp))
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                ControlShape.entries.forEach { sh ->
                                                    FilterChip(
                                                        selected = btn.shape == sh,
                                                        onClick = {
                                                            viewModel.updateOverlayButton(btn.buttonId) { it.copy(shape = sh) }
                                                        },
                                                        label = { Text(sh.displayName) }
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
        }

        // Device Clock & Date Alignment Card
        item {
            val nowFormatted = remember(uiState.statusMessage, uiState.prefs.autoSyncClock) {
                SimpleDateFormat("EEE, MMM d • h:mm a", Locale.getDefault()).format(Date())
            }
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = cs.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Device Clock & Date Sync", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Android clock: $nowFormatted",
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.primary
                    )
                    Spacer(Modifier.height(6.dp))

                    SettingToggleRow(
                        title = "Auto-Align with Android Clock",
                        subtitle = "Automatically keeps supported handheld clocks & dates (Tamagotchi Connection V3, P1/P2/Angel/Morino/Mothra, Digimon V1–V4) aligned on start, resume, and during play",
                        checked = uiState.prefs.autoSyncClock,
                        onCheckedChange = { viewModel.setAutoSyncClock(it) }
                    )

                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(
                        onClick = { viewModel.syncClockNow() },
                        enabled = uiState.activeGame != null,
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Rounded.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (uiState.clockSyncSupported) {
                                "Sync Clock & Date Now"
                            } else {
                                "Sync Clock Now (Unsupported on Active Core)"
                            }
                        )
                    }
                }
            }
        }

        // Unrestricted Background Execution & Live Home Screen Widgets Card
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (isUnrestrictedBackground) Icons.Rounded.CheckCircle else Icons.Rounded.BatteryChargingFull,
                            contentDescription = null,
                            tint = if (isUnrestrictedBackground) cs.primary else cs.tertiary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Background & Live Widgets", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (isUnrestrictedBackground) {
                                    "Unrestricted background execution is active"
                                } else {
                                    "Battery optimization is enabled — may throttle live widgets"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isUnrestrictedBackground) cs.primary else cs.tertiary
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Allowing unrestricted background usage keeps Phone-to-Watch Live Mirroring running smoothly in the background without Android pausing the emulator.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                    SettingToggleRow(
                        title = "Keep Running with Screen Off",
                        subtitle = "Keep the active handheld CPU & audio running while your phone screen is locked",
                        checked = uiState.prefs.keepRunningScreenOff,
                        onCheckedChange = { enabled ->
                            viewModel.setKeepRunningScreenOff(enabled)
                            if (enabled) onRequestNotificationPermission()
                        }
                    )

                    SettingToggleRow(
                        title = "Keep Color Tama Display Awake",
                        subtitle = "Prevent Color Tamagotchi screens (Plus Color, iD, iD L, P's, 4U/4U+, ON / Meets, Paradise) from turning black after inactivity",
                        checked = uiState.prefs.keepColorDisplayAwake,
                        onCheckedChange = { enabled ->
                            viewModel.setKeepColorDisplayAwake(enabled)
                        }
                    )

                    SettingToggleRow(
                        title = "Attention Call Notifications",
                        subtitle = "Send a push notification only when the Tamagotchi Attention icon is illuminated",
                        checked = uiState.prefs.attentionCallNotifications,
                        onCheckedChange = { enabled ->
                            viewModel.setAttentionCallNotifications(enabled)
                            if (enabled) onRequestNotificationPermission()
                        }
                    )

                    SettingToggleRow(
                        title = "Collapse Play UI into FABs",
                        subtitle = "Hide top & bottom bars in the Play tab and show floating menu FABs for Library, LCD, and Controls",
                        checked = uiState.prefs.playUiCollapsed,
                        onCheckedChange = { viewModel.setPlayUiCollapsed(it) }
                    )

                    Spacer(Modifier.height(10.dp))
                    if (!isUnrestrictedBackground) {
                        Button(
                            onClick = { BackgroundRestrictionHelper.requestUnrestrictedBackground(context) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Allow Unrestricted Background")
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { BrickWidgetProvider.refreshAllWidgets(context) },
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.Widgets, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Refresh Widgets")
                        }
                        OutlinedButton(
                            onClick = { BackgroundRestrictionHelper.openAppBatterySettings(context) },
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Text("App Settings")
                        }
                    }
                }
            }
        }

        // Audio & Material 3 Expressive Appearance Card
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Audio & Appearance", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))

                    SettingToggleRow(
                        title = "Mute Piezo Audio",
                        subtitle = "Silence handheld buzzer and sound ROM output",
                        checked = uiState.prefs.audioMuted,
                        onCheckedChange = { viewModel.toggleAudioMute() }
                    )

                    Text(
                        text = "Audio Volume (${(uiState.prefs.audioVolume * 100).roundToInt()}%)",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Slider(
                        value = uiState.prefs.audioVolume,
                        onValueChange = { viewModel.setAudioVolume(it) },
                        valueRange = 0f..1f
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    SettingToggleRow(
                        title = "Material You Dynamic Colors",
                        subtitle = "Adapt Material 3 Expressive palette to your Android wallpaper",
                        checked = uiState.prefs.useDynamicColor,
                        onCheckedChange = { viewModel.setUseDynamicColor(it) }
                    )

                    Spacer(Modifier.height(6.dp))
                    Text("Theme Mode", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (id, label) ->
                            FilterChip(
                                selected = uiState.prefs.themeMode == id,
                                onClick = { viewModel.setThemeMode(id) },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }
        }

        // Real Hardware USB IrDA Transceiver Card (Irdroid-USB / IR Toy / MCS7780 / Serial IrDA)
        item {
            val ir = uiState.usbIrdaState
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.SettingsRemote,
                                contentDescription = null,
                                tint = if (ir.connectedDevice != null) cs.primary else cs.secondary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("USB IrDA Hardware (Irdroid-USB)", style = MaterialTheme.typography.titleMedium)
                        }
                        IconButton(onClick = { viewModel.refreshUsbIrdaDevices() }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Scan USB IR transceivers")
                        }
                    }

                    Text(
                        text = ir.statusText,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (ir.connectedDevice != null) cs.primary else cs.onSurfaceVariant
                    )
                    Text(
                        text = "Connect real physical Tamagotchis (Connection V3, Uratama, Plus Color / Hexagontchi, iD, iD L, P's, M!x, ON / Meets / Some) using an Irdroid-USB, USB IR Toy, MosChip MCS7780, USB-UIRT, or Serial IrDA USB-OTG dongle.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant
                    )

                    if (ir.connectedDevice != null) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = cs.primaryContainer.copy(alpha = 0.6f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(ir.connectedDevice.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Driver: ${ir.connectedDevice.family.displayName} • FW: ${ir.firmwareInfo ?: "Ready"}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onPrimaryContainer
                                )
                                Text(
                                    text = "Live Telemetry — TX: ${ir.txCount} packets • RX: ${ir.rxCount} packets",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onPrimaryContainer
                                )
                                if (ir.connectedDevice.family == com.brickemupy.android.irda.UsbIrdaFamily.MCS7780 &&
                                    (ir.activeProtocol.contains("38kHz", ignoreCase = true) ||
                                        ir.activeProtocol.contains("Plus Color", ignoreCase = true) ||
                                        ir.activeProtocol.contains("Connection", ignoreCase = true))
                                ) {
                                    Text(
                                        text = "Hardware note: MCS7780 supports 38 kHz TX, but its SIR ASIC cannot receive unframed 38 kHz (+C / V3 / Uratama). Use Irdroid USB / IR Toy for bidirectional 38 kHz; MCS7780 is full-duplex for iD / iD L / P's / M!x / ON / Meets.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onPrimaryContainer.copy(alpha = 0.9f)
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { viewModel.sendTestUsbIrdaPulse() },
                                shape = CircleShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.SettingsRemote, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Test IR Pulse")
                            }
                            OutlinedButton(
                                onClick = { viewModel.disconnectUsbIrda() },
                                shape = CircleShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Disconnect")
                            }
                        }

                        // IrDA Signal Diagnostic Analyzer & Troubleshooting Log Exporter
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("IrDA Signal Analyzer", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = ir.activeProtocol,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.primary
                                    )
                                }
                                Text(
                                    text = ir.lastRxSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant
                                )
                                if (ir.connectedDevice.family == com.brickemupy.android.irda.UsbIrdaFamily.MCS7780 ||
                                    ir.connectedDevice.family == com.brickemupy.android.irda.UsbIrdaFamily.SERIAL_IRDA
                                ) {
                                    Text(
                                        text = "SIR Baud Override",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val baudChoices = listOf(
                                            null to "Auto",
                                            9_600 to "9.6k",
                                            19_200 to "19.2k",
                                            38_400 to "38.4k",
                                            57_600 to "57.6k",
                                            115_200 to "115.2k"
                                        )
                                        baudChoices.forEach { (baudVal, label) ->
                                            FilterChip(
                                                selected = ir.manualBaudOverride == baudVal,
                                                onClick = { viewModel.setUsbIrdaManualBaud(baudVal) },
                                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                                            )
                                        }
                                    }
                                    if (ir.connectedDevice.family == com.brickemupy.android.irda.UsbIrdaFamily.MCS7780) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = "TX Pulse:",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant
                                            )
                                            FilterChip(
                                                selected = ir.mcsSir16us,
                                                onClick = { viewModel.setUsbIrdaSir16us(true) },
                                                label = { Text("1.6µs", style = MaterialTheme.typography.labelSmall) }
                                            )
                                            FilterChip(
                                                selected = !ir.mcsSir16us,
                                                onClick = { viewModel.setUsbIrdaSir16us(false) },
                                                label = { Text("3/16 Std", style = MaterialTheme.typography.labelSmall) }
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = cs.surfaceContainerLowest,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        if (ir.diagnosticLogLines.isEmpty()) {
                                            Text(
                                                text = "Aim a physical Tamagotchi IR sensor at the USB transceiver and start a connection to capture pulses & bytes…",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant
                                            )
                                        } else {
                                            ir.diagnosticLogLines.takeLast(10).forEach { line ->
                                                Text(
                                                    text = line,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (line.contains("| RX |")) cs.primary else cs.onSurface
                                                )
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FilterChip(
                                        selected = ir.diagnosticEnabled,
                                        onClick = { viewModel.setUsbIrdaDiagnosticEnabled(!ir.diagnosticEnabled) },
                                        label = { Text(if (ir.diagnosticEnabled) "Capture ON" else "Paused") }
                                    )
                                    OutlinedButton(
                                        onClick = { viewModel.clearUsbIrdaDiagnosticLogs() },
                                        shape = CircleShape,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Clear", style = MaterialTheme.typography.labelMedium)
                                    }
                                    FilledTonalButton(
                                        onClick = { viewModel.saveUsbIrdaDiagnosticLog() },
                                        shape = CircleShape,
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Save Log", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    } else if (ir.discoveredDevices.isNotEmpty()) {
                        ir.discoveredDevices.forEach { dev ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(dev.displayName, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = "${dev.family.displayName} • USB ${dev.vidPidHex}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.primary
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = { viewModel.connectUsbIrdaDevice(dev) },
                                        shape = CircleShape,
                                        enabled = !ir.isConnecting,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Connect")
                                    }
                                }
                            }
                        }
                    } else {
                        FilledTonalButton(
                            onClick = { viewModel.connectFirstUsbIrdaDevice() },
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Scan & Connect USB IrDA")
                        }
                    }
                }
            }
        }

        // Save States Backup, ROM Pack Downloader & Setup Wizard Card
        item {
            var customPackUrl by remember(uiState.prefs.customRomPackUrl) {
                mutableStateOf(uiState.prefs.customRomPackUrl)
            }
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Save States Backup & ROM Pack", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Export all save states, EEPROMs, color flash saves, and custom sessions into a portable .zip backup so you can restore your Tamagotchis after clearing app data or switching phones.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onExportSaveBackup,
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export Saves")
                        }
                        FilledTonalButton(
                            onClick = onImportSaveBackup,
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Restore Saves")
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    androidx.compose.material3.OutlinedTextField(
                        value = customPackUrl,
                        onValueChange = {
                            customPackUrl = it
                            viewModel.setCustomRomPackUrl(it)
                        },
                        enabled = !uiState.romPackDownloadInProgress,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Custom ROM Pack URL (optional)") },
                        placeholder = { Text("Leave blank to use default ROM pack") }
                    )

                    if (uiState.romPackDownloadInProgress) {
                        LinearProgressIndicator(
                            progress = { (uiState.romPackDownloadPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "${uiState.romPackDownloadPercent}% • ${uiState.romPackDownloadStatus}",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary
                        )
                    } else {
                        FilledTonalButton(
                            onClick = {
                                viewModel.downloadArchiveRomPack(
                                    completeOnboardingAfter = false,
                                    customUrlOverride = customPackUrl
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Download ROM Pack")
                        }
                    }

                    OutlinedButton(
                        onClick = { viewModel.reopenOnboarding() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open First-Run Setup Wizard")
                    }
                }
            }
        }

        // App Updates Card (Silent Auto-Check on Launch + Manual Check & In-App Installer)
        item {
            val upd = uiState.appUpdate
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = if (upd.availableUpdate != null) cs.primary else cs.secondary
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("App Updates", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Installed: Emugotchi v${upd.currentVersion}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.primary
                                )
                            }
                        }
                    }

                    Text(
                        text = upd.statusText.ifBlank {
                            "Emugotchi silently checks for signed release updates every time the app opens."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (upd.availableUpdate != null) cs.primary else cs.onSurfaceVariant
                    )

                    if (upd.isDownloading) {
                        LinearProgressIndicator(
                            progress = { (upd.downloadPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    val avail = upd.availableUpdate
                    if (avail != null) {
                        Button(
                            onClick = { viewModel.downloadAndInstallAppUpdate() },
                            enabled = !upd.isDownloading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (upd.isDownloading) {
                                    "Downloading v${avail.versionName} (${upd.downloadPercent}%)…"
                                } else {
                                    "Download & Install v${avail.versionName}"
                                }
                            )
                        }
                    }

                    FilledTonalButton(
                        onClick = { viewModel.checkForAppUpdates(silent = false) },
                        enabled = !upd.isChecking && !upd.isDownloading,
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (upd.isChecking) "Checking for Updates…" else "Check for Updates")
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
    }

    // Interactive Hardware Key / Gamepad Capture Dialog
    uiState.capturingKeyForButtonId?.let { targetBtn ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelKeyCapture() },
            shape = MaterialTheme.shapes.extraLarge,
            icon = { Icon(Icons.Rounded.Gamepad, contentDescription = null) },
            title = { Text("Bind Hardware Input") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Press any key on a hardware keyboard or button on a Bluetooth / USB gamepad to bind it to:")
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = targetBtn,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.cancelKeyCapture() }) {
                    Text("Cancel")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.bindKeyToButton(targetBtn, KeyEvent.KEYCODE_UNKNOWN)
                        viewModel.cancelKeyCapture()
                    }
                ) {
                    Text("Clear Binding")
                }
            }
        )
    }

    // Rename Overlay Button Label Dialog
    renamingButtonId?.let { targetBtn ->
        AlertDialog(
            onDismissRequest = { renamingButtonId = null },
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("Button Label") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { if (it.length <= 8) renameText = it },
                    singleLine = true,
                    label = { Text("Short label (up to 8 chars)") }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = renameText.trim()
                        if (trimmed.isNotEmpty()) {
                            viewModel.updateOverlayButton(targetBtn) { it.copy(label = trimmed) }
                        }
                        renamingButtonId = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingButtonId = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showWearAdbWizard) {
        WearAdbInstallDialog(
            onDismiss = { showWearAdbWizard = false },
            onInstallSucceeded = {
                viewModel.refreshPairedWatches()
                if (uiState.activeGame != null) {
                    viewModel.syncActiveGameToWatch()
                }
            }
        )
    }
}
