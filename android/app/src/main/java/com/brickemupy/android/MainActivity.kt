package com.brickemupy.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.brickemupy.android.model.BrickGameEntry
import com.brickemupy.android.ui.AppDestination
import com.brickemupy.android.ui.EmulatorViewModel
import com.brickemupy.android.ui.screens.ControlsScreen
import com.brickemupy.android.ui.screens.LcdColorsScreen
import com.brickemupy.android.ui.screens.LibraryScreen
import com.brickemupy.android.ui.screens.OnboardingScreen
import com.brickemupy.android.ui.screens.PlayScreen
import com.brickemupy.android.ui.theme.BrickEmuExpressiveTheme
import com.brickemupy.android.widget.BrickWidgetProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: EmulatorViewModel by viewModels()

    private var pendingRomTarget: Pair<BrickGameEntry, Boolean>? = null

    // SAF: Import individual .brick / .svg / .bin / .srom document
    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.onImportSystemDocument(uri)
        }
    }

    // SAF: Link an entire system storage folder containing .brick / .svg / .bin / .srom files
    private val openFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.onSystemFolderSelected(uri)
        }
    }

    // SAF: Attach a ROM (.bin / .srom) to a specific handheld entry
    private val pickRomLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = pendingRomTarget
        pendingRomTarget = null
        if (uri != null && target != null) {
            viewModel.onAttachRomFile(target.first, uri, target.second)
        }
    }

    // SAF: Import a custom SVG shell for the active handheld
    private val pickShellSvgLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.onImportCustomShellForActiveGame(uri)
        }
    }

    // SAF: Attach one or more Virtual Deco Pierce files (.png / .jpg / .bin / .vdp / .zip) to Tamagotchi P's
    private val pickVdpLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            viewModel.onAttachVdpFilesForActiveGame(uris)
        }
    }

    // SAF: Export all save states, EEPROMs, color flash saves, and custom sessions as a portable ZIP
    private val exportSaveBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            viewModel.exportSaveBackup(uri)
        }
    }

    // SAF: Restore save states & saves from a previously exported Emugotchi backup ZIP
    private val importSaveBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importSaveBackup(uri)
        }
    }

    // Notification permission launcher (Android 13+ for Attention Call alerts)
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            viewModel.setStatusMessage("Notification permission denied — enable in Android Settings for attention alerts")
        }
    }

    // Camera permission launcher for Tamagotchi Pix live device camera feed
    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onCameraPermissionResult(granted)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun requestCameraPermissionIfNeeded() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.onCameraPermissionResult(true)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.brickemupy.android.widget.BrickWidgetLiveService.pauseForMainApp(applicationContext)
        enableEdgeToEdge()

        handleViewIntent(intent)

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            BrickEmuExpressiveTheme(
                themeMode = uiState.prefs.themeMode,
                useDynamicColor = uiState.prefs.useDynamicColor
            ) {
                BrickEmuRootScaffold(
                    viewModel = viewModel,
                    onOpenDocumentPicker = { openDocumentLauncher.launch(arrayOf("*/*")) },
                    onOpenFolderPicker = { openFolderLauncher.launch(null) },
                    onPickRomForGame = { entry, isSound ->
                        pendingRomTarget = entry to isSound
                        pickRomLauncher.launch(arrayOf("*/*"))
                    },
                    onPickCustomShellSvg = { pickShellSvgLauncher.launch(arrayOf("image/svg+xml", "*/*")) },
                    onPickVdpFile = { pickVdpLauncher.launch(arrayOf("*/*")) },
                    onExportSaveBackup = {
                        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                        exportSaveBackupLauncher.launch("Emugotchi-Saves-$stamp.zip")
                    },
                    onImportSaveBackup = {
                        importSaveBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                    onShareWearApk = {
                        val shareIntent = viewModel.createShareWearApkIntent()
                        if (shareIntent != null) {
                            startActivity(Intent.createChooser(shareIntent, "Install / Send Wear OS Companion APK"))
                        }
                    },
                    onRequestNotificationPermission = { requestNotificationPermissionIfNeeded() },
                    onRequestCameraPermission = { requestCameraPermissionIfNeeded() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        val widgetGameId = intent?.getStringExtra(BrickWidgetProvider.EXTRA_LAUNCH_GAME_ID)
        if (!widgetGameId.isNullOrBlank()) {
            viewModel.openGameById(widgetGameId)
        }
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { uri ->
                viewModel.onImportSystemDocument(uri)
            }
        }
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val usbDev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            viewModel.handleUsbDeviceAttachedIntent(usbDev)
        }
    }

    override fun onPause() {
        super.onPause()
        com.brickemupy.android.widget.BrickWidgetLiveService.setMainAppForeground(false)
        viewModel.onActivityPaused()
    }

    override fun onResume() {
        super.onResume()
        com.brickemupy.android.widget.BrickWidgetLiveService.pauseForMainApp(applicationContext)
        viewModel.onActivityResumed()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (viewModel.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

private data class NavDestSpec(
    val destination: AppDestination,
    val icon: ImageVector
)

private val ExpressiveNavDestinations = listOf(
    NavDestSpec(AppDestination.PLAY, Icons.Rounded.SportsEsports),
    NavDestSpec(AppDestination.LIBRARY, Icons.Rounded.Apps),
    NavDestSpec(AppDestination.COLORS, Icons.Rounded.Palette),
    NavDestSpec(AppDestination.CONTROLS, Icons.Rounded.Tune)
)

@Composable
private fun BrickEmuRootScaffold(
    viewModel: EmulatorViewModel,
    onOpenDocumentPicker: () -> Unit,
    onOpenFolderPicker: () -> Unit,
    onPickRomForGame: (BrickGameEntry, Boolean) -> Unit,
    onPickCustomShellSvg: () -> Unit,
    onPickVdpFile: () -> Unit,
    onExportSaveBackup: () -> Unit,
    onImportSaveBackup: () -> Unit,
    onShareWearApk: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    val showOnboarding = uiState.prefsLoaded && !uiState.prefs.onboardingCompleted
    val hideNav = uiState.isEditingOverlay ||
        (uiState.destination == AppDestination.PLAY && uiState.prefs.playUiCollapsed)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // Android 17 adaptive large-screen / foldable / desktop-windowing breakpoint
            val useSideRail = maxWidth >= 600.dp

            if (showOnboarding) {
                OnboardingScreen(
                    uiState = uiState,
                    viewModel = viewModel,
                    onOpenFolderPicker = onOpenFolderPicker,
                    onRequestNotificationPermission = onRequestNotificationPermission
                )
            } else if (useSideRail) {
                // Expanded / Foldable / Tablet layout: floating M3 Expressive vertical pill rail on the left
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    AnimatedVisibility(visible = !hideNav) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(start = 12.dp, top = 16.dp, bottom = 16.dp, end = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            ExpressiveFloatingPillNavRail(
                                current = uiState.destination,
                                onSelect = { viewModel.navigateTo(it) }
                            )
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        Crossfade(
                            targetState = uiState.destination,
                            modifier = Modifier.fillMaxSize(),
                            label = "navCrossfadeExpanded"
                        ) { dest ->
                            DestinationContent(
                                dest = dest,
                                uiState = uiState,
                                viewModel = viewModel,
                                isExpandedScreen = true,
                                onOpenDocumentPicker = onOpenDocumentPicker,
                                onOpenFolderPicker = onOpenFolderPicker,
                                onPickRomForGame = onPickRomForGame,
                                onPickCustomShellSvg = onPickCustomShellSvg,
                                onPickVdpFile = onPickVdpFile,
                                onExportSaveBackup = onExportSaveBackup,
                                onImportSaveBackup = onImportSaveBackup,
                                onShareWearApk = onShareWearApk,
                                onRequestNotificationPermission = onRequestNotificationPermission,
                                onRequestCameraPermission = onRequestCameraPermission
                            )
                        }
                    }
                }
            } else {
                // Compact phone layout: edge-to-edge canvas with Google M3 Expressive Floating Pill Bottom Nav Bar
                Box(modifier = Modifier.fillMaxSize()) {
                    Crossfade(
                        targetState = uiState.destination,
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                        label = "navCrossfadeCompact"
                    ) { dest ->
                        DestinationContent(
                            dest = dest,
                            uiState = uiState,
                            viewModel = viewModel,
                            isExpandedScreen = false,
                            onOpenDocumentPicker = onOpenDocumentPicker,
                            onOpenFolderPicker = onOpenFolderPicker,
                            onPickRomForGame = onPickRomForGame,
                            onPickCustomShellSvg = onPickCustomShellSvg,
                            onPickVdpFile = onPickVdpFile,
                            onExportSaveBackup = onExportSaveBackup,
                            onImportSaveBackup = onImportSaveBackup,
                            onShareWearApk = onShareWearApk,
                            onRequestNotificationPermission = onRequestNotificationPermission,
                            onRequestCameraPermission = onRequestCameraPermission
                        )
                    }

                    AnimatedVisibility(
                        visible = !hideNav,
                        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        ExpressiveFloatingPillBottomBar(
                            current = uiState.destination,
                            onSelect = { viewModel.navigateTo(it) }
                        )
                    }
                }
            }

            // Top-anchored SnackbarHost so Clock Sync & status toasts never cover bottom emulator controls!
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )

            // In-App Auto-Update Available Dialog (triggered by silent launch check or manual Check for Updates)
            val updateInfo = uiState.appUpdate.availableUpdate
            if (!showOnboarding &&
                updateInfo != null &&
                updateInfo.versionName != uiState.appUpdate.dismissedVersion
            ) {
                AlertDialog(
                    onDismissRequest = {
                        if (!uiState.appUpdate.isDownloading) {
                            viewModel.dismissAvailableUpdate()
                        }
                    },
                    shape = MaterialTheme.shapes.extraLarge,
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    title = { Text("Update Available") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Emugotchi v${updateInfo.versionName} is ready to install (you're on v${uiState.appUpdate.currentVersion}).",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (uiState.appUpdate.isDownloading) {
                                LinearProgressIndicator(
                                    progress = { (uiState.appUpdate.downloadPercent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = uiState.appUpdate.statusText.ifBlank {
                                        "Downloading (${uiState.appUpdate.downloadPercent}%)…"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else if (uiState.appUpdate.statusText.isNotBlank()) {
                                Text(
                                    text = uiState.appUpdate.statusText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = { viewModel.downloadAndInstallAppUpdate() },
                            enabled = !uiState.appUpdate.isDownloading
                        ) {
                            Text(if (uiState.appUpdate.isDownloading) "Downloading…" else "Download & Install")
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { viewModel.dismissAvailableUpdate() },
                            enabled = !uiState.appUpdate.isDownloading
                        ) {
                            Text("Later")
                        }
                    }
                )
            }

            // Wear OS Companion Version Mismatch Prompt (shown when paired watch version != phone app version)
            val wearMismatch = uiState.wearVersionMismatch
            if (wearMismatch != null && !showOnboarding && updateInfo == null) {
                AlertDialog(
                    onDismissRequest = { viewModel.dismissWearVersionMismatch() },
                    shape = MaterialTheme.shapes.extraLarge,
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    title = { Text("Update Wear OS Companion") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Your watch (${wearMismatch.watchName}) is running Emugotchi v${wearMismatch.watchVersionName}, while this phone is on v${wearMismatch.phoneVersionName}.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Update the Wear OS companion app so high-bitrate color mirroring, Convex/Concave display wrap, and Wear-optimized cores stay in sync.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    confirmButton = {
                        Button(onClick = { viewModel.openWearCompanionUpdater() }) {
                            Text("Update Watch App")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { viewModel.dismissWearVersionMismatch() }) {
                            Text("Later")
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun DestinationContent(
    dest: AppDestination,
    uiState: com.brickemupy.android.ui.EmulatorUiState,
    viewModel: EmulatorViewModel,
    isExpandedScreen: Boolean,
    onOpenDocumentPicker: () -> Unit,
    onOpenFolderPicker: () -> Unit,
    onPickRomForGame: (BrickGameEntry, Boolean) -> Unit,
    onPickCustomShellSvg: () -> Unit,
    onPickVdpFile: () -> Unit,
    onExportSaveBackup: () -> Unit,
    onImportSaveBackup: () -> Unit,
    onShareWearApk: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit
) {
    when (dest) {
        AppDestination.PLAY -> PlayScreen(
            uiState = uiState,
            viewModel = viewModel,
            onPickRomForGame = onPickRomForGame,
            onPickCustomShellSvg = onPickCustomShellSvg,
            onPickVdpFile = onPickVdpFile,
            onRequestCameraPermission = onRequestCameraPermission,
            hasBottomFloatingNav = !isExpandedScreen
        )
        AppDestination.LIBRARY -> LibraryScreen(
            uiState = uiState,
            viewModel = viewModel,
            onOpenDocumentPicker = onOpenDocumentPicker,
            onOpenFolderPicker = onOpenFolderPicker,
            onPickRomForGame = onPickRomForGame,
            hasBottomFloatingNav = !isExpandedScreen
        )
        AppDestination.COLORS -> LcdColorsScreen(
            uiState = uiState,
            viewModel = viewModel,
            modifier = Modifier.padding(bottom = if (isExpandedScreen) 0.dp else 88.dp)
        )
        AppDestination.CONTROLS -> ControlsScreen(
            uiState = uiState,
            viewModel = viewModel,
            onShareWearApk = onShareWearApk,
            onRequestNotificationPermission = onRequestNotificationPermission,
            onExportSaveBackup = onExportSaveBackup,
            onImportSaveBackup = onImportSaveBackup,
            hasBottomFloatingNav = !isExpandedScreen
        )
    }
}

/**
 * Material 3 Expressive Floating Pill Bottom Navigation Bar inspired by Google's M3 Expressive
 * concept design: sleek floating capsule with an expressive pill highlight behind the active icon.
 */
@Composable
private fun ExpressiveFloatingPillBottomBar(
    current: AppDestination,
    onSelect: (AppDestination) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = cs.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 8.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExpressiveNavDestinations.forEach { spec ->
                val selected = current == spec.destination
                val pillWidth by animateDpAsState(
                    targetValue = if (selected) 58.dp else 40.dp,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    ),
                    label = "pillWidth"
                )
                val pillColor by animateColorAsState(
                    targetValue = if (selected) cs.primaryContainer else Color.Transparent,
                    label = "pillColor"
                )
                val iconTint by animateColorAsState(
                    targetValue = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    label = "iconTint"
                )
                val labelColor by animateColorAsState(
                    targetValue = if (selected) cs.onSurface else cs.onSurfaceVariant,
                    label = "labelColor"
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(spec.destination) }
                        )
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(pillWidth)
                            .height(30.dp)
                            .clip(CircleShape)
                            .background(pillColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = spec.icon,
                            contentDescription = spec.destination.label,
                            tint = iconTint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = spec.destination.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Android 17 Foldable / Tablet M3 Expressive Vertical Floating Pill Navigation Rail.
 */
@Composable
private fun ExpressiveFloatingPillNavRail(
    current: AppDestination,
    onSelect: (AppDestination) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(36.dp),
        color = cs.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ExpressiveNavDestinations.forEach { spec ->
                val selected = current == spec.destination
                val pillColor by animateColorAsState(
                    targetValue = if (selected) cs.primaryContainer else Color.Transparent,
                    label = "railPillColor"
                )
                val iconTint by animateColorAsState(
                    targetValue = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    label = "railIconTint"
                )
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .clickable { onSelect(spec.destination) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 52.dp, height = 34.dp)
                            .clip(CircleShape)
                            .background(pillColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = spec.icon,
                            contentDescription = spec.destination.label,
                            tint = iconTint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = spec.destination.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (selected) cs.onSurface else cs.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
