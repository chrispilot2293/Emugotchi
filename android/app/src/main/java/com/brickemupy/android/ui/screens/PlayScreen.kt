package com.brickemupy.android.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.brickemupy.android.data.DeviceShellOption
import com.brickemupy.android.model.BrickGameEntry
import com.brickemupy.android.model.LcdColorPresets
import com.brickemupy.android.model.toComposeColor
import com.brickemupy.android.renderer.BrickHandheldView
import com.brickemupy.android.ui.AppDestination
import com.brickemupy.android.ui.EmulatorUiState
import com.brickemupy.android.ui.EmulatorViewModel
import com.brickemupy.android.ui.components.CustomizableOverlayControls
import kotlin.math.roundToInt

@Composable
fun PlayScreen(
    uiState: EmulatorUiState,
    viewModel: EmulatorViewModel,
    onPickRomForGame: (BrickGameEntry, Boolean) -> Unit,
    onPickCustomShellSvg: () -> Unit,
    onPickVdpFile: () -> Unit,
    onRequestCameraPermission: () -> Unit = {},
    hasBottomFloatingNav: Boolean = true,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val dynamicPixelArgb = colorScheme.onPrimaryContainer.toArgb()
    val dynamicReflectorArgb = colorScheme.primaryContainer.toArgb()
    val uiCollapsed = uiState.prefs.playUiCollapsed && !uiState.isEditingOverlay && uiState.missingRomPrompt == null
    var showShellSheet by remember { mutableStateOf(false) }
    var showLinkSheet by remember { mutableStateOf(false) }
    var showVdpSheet by remember { mutableStateOf(false) }
    var show4uNfcSheet by remember { mutableStateOf(false) }
    var showUsbIrdaSheet by remember { mutableStateOf(false) }
    var showModsSheet by remember { mutableStateOf(false) }
    var controlsFabExpanded by remember { mutableStateOf(false) }
    val pick4uNfcLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.stage4uNfcFile(uri)
    }
    val pickTamaGoFigureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importAndAttachTamaGoFigure(uri)
    }
    val pickSmaCardLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.onAttachVdpFilesForActiveGame(listOf(uri))
    }
    val pickTmodLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importCustomTmod(uri)
    }

    val bottomFabLift = if (hasBottomFloatingNav) 96.dp else 18.dp
    val canvasBottomPad = when {
        uiCollapsed -> 10.dp
        hasBottomFloatingNav -> 92.dp
        else -> 14.dp
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        colorScheme.surfaceContainerLowest,
                        colorScheme.surfaceContainer,
                        colorScheme.surfaceContainerLow
                    )
                )
            )
    ) {
        // Reusable collapsible swipeable FAB rendered INSIDE the main handheld viewbox
        val mainViewboxFab: @Composable (Boolean) -> Unit = { insideDualPane ->
            if (!uiState.isEditingOverlay && !uiCollapsed && uiState.missingRomPrompt == null) {
                var fabDockedRight by remember { mutableStateOf(true) }
                var fabDragOffsetPx by remember { mutableFloatStateOf(0f) }
                var fabIsDragging by remember { mutableStateOf(false) }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            bottom = if (insideDualPane) 8.dp else 10.dp,
                            top = if (insideDualPane) 34.dp else 10.dp
                        )
                ) {
                    val density = LocalDensity.current
                    val edgePadPx = with(density) { (if (insideDualPane) 8.dp else 12.dp).toPx() }
                    val fabSizeDp = if (insideDualPane) 44.dp else 52.dp
                    val fabWidthPx = with(density) { fabSizeDp.toPx() }
                    val maxX = (constraints.maxWidth.toFloat() - fabWidthPx - edgePadPx * 2f).coerceAtLeast(0f)
                    val baseTargetX = if (fabDockedRight) maxX else 0f
                    val targetX = if (fabIsDragging) {
                        (baseTargetX + fabDragOffsetPx).coerceIn(0f, maxX)
                    } else {
                        baseTargetX
                    }
                    val animatedX by animateFloatAsState(
                        targetValue = targetX,
                        animationSpec = if (fabIsDragging) {
                            spring(stiffness = Spring.StiffnessHigh)
                        } else {
                            spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
                        },
                        label = "playMainFabDockX"
                    )

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .offset { IntOffset((edgePadPx + animatedX).roundToInt(), 0) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)
                    ) {
                        AnimatedVisibility(
                            visible = controlsFabExpanded,
                            enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SmallFloatingActionButton(
                                    onClick = {
                                        controlsFabExpanded = false
                                        viewModel.toggleEditOverlayMode()
                                    },
                                    shape = CircleShape,
                                    containerColor = colorScheme.surfaceContainerHigh,
                                    contentColor = colorScheme.onSurface
                                ) {
                                    Icon(Icons.Rounded.OpenWith, contentDescription = "Edit overlay layout")
                                }
                                val overlayOn = uiState.prefs.globalControls.showOverlayControls
                                SmallFloatingActionButton(
                                    onClick = {
                                        viewModel.updateGlobalControls { it.copy(showOverlayControls = !overlayOn) }
                                    },
                                    shape = CircleShape,
                                    containerColor = if (overlayOn) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                    contentColor = if (overlayOn) colorScheme.onPrimaryContainer else colorScheme.onSurface
                                ) {
                                    Icon(Icons.Rounded.Gamepad, contentDescription = "Toggle overlay controls")
                                }
                                val fullLcdOn = uiState.prefs.fullScreenLcdMode
                                SmallFloatingActionButton(
                                    onClick = { viewModel.setFullScreenLcdMode(!fullLcdOn) },
                                    shape = CircleShape,
                                    containerColor = if (fullLcdOn) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                    contentColor = if (fullLcdOn) colorScheme.onPrimaryContainer else colorScheme.onSurface
                                ) {
                                    Icon(
                                        imageVector = if (fullLcdOn) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                                        contentDescription = "Full-Screen LCD mode"
                                    )
                                }
                                SmallFloatingActionButton(
                                    onClick = {
                                        controlsFabExpanded = false
                                        viewModel.setShowQuickLcdSheet(true)
                                    },
                                    shape = CircleShape,
                                    containerColor = colorScheme.surfaceContainerHigh,
                                    contentColor = colorScheme.onSurface
                                ) {
                                    Icon(Icons.Rounded.Palette, contentDescription = "LCD pixel colors")
                                }
                                SmallFloatingActionButton(
                                    onClick = { viewModel.toggleAudioMute() },
                                    shape = CircleShape,
                                    containerColor = if (uiState.prefs.audioMuted) colorScheme.tertiaryContainer else colorScheme.surfaceContainerHigh,
                                    contentColor = if (uiState.prefs.audioMuted) colorScheme.onTertiaryContainer else colorScheme.onSurface
                                ) {
                                    Icon(
                                        imageVector = if (uiState.prefs.audioMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = "Toggle audio"
                                    )
                                }
                                SmallFloatingActionButton(
                                    onClick = { viewModel.cycleSpeed() },
                                    shape = CircleShape,
                                    containerColor = if (kotlin.math.abs(uiState.prefs.emulationSpeed - 1.0f) > 0.05f) {
                                        colorScheme.secondaryContainer
                                    } else {
                                        colorScheme.surfaceContainerHigh
                                    },
                                    contentColor = if (kotlin.math.abs(uiState.prefs.emulationSpeed - 1.0f) > 0.05f) {
                                        colorScheme.onSecondaryContainer
                                    } else {
                                        colorScheme.onSurface
                                    }
                                ) {
                                    Icon(Icons.Rounded.Speed, contentDescription = "Speed ${uiState.prefs.emulationSpeed}x")
                                }
                                SmallFloatingActionButton(
                                    onClick = { viewModel.resetEmulation() },
                                    shape = CircleShape,
                                    containerColor = colorScheme.surfaceContainerHigh,
                                    contentColor = colorScheme.onSurface
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Reset")
                                }
                                if (!uiState.isStopped && uiState.activeGame != null) {
                                    SmallFloatingActionButton(
                                        onClick = {
                                            controlsFabExpanded = false
                                            viewModel.stopEmulation()
                                        },
                                        shape = CircleShape,
                                        containerColor = colorScheme.errorContainer,
                                        contentColor = colorScheme.onErrorContainer
                                    ) {
                                        Icon(Icons.Rounded.Stop, contentDescription = "Stop ROM")
                                    }
                                }
                                SmallFloatingActionButton(
                                    onClick = { viewModel.togglePause() },
                                    shape = CircleShape,
                                    containerColor = if (uiState.isPaused || uiState.isStopped) {
                                        colorScheme.primaryContainer
                                    } else {
                                        colorScheme.surfaceContainerHigh
                                    },
                                    contentColor = if (uiState.isPaused || uiState.isStopped) {
                                        colorScheme.onPrimaryContainer
                                    } else {
                                        colorScheme.onSurface
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isPaused || uiState.isStopped) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                        contentDescription = when {
                                            uiState.isStopped -> "Power On"
                                            uiState.isPaused -> "Resume"
                                            else -> "Pause"
                                        }
                                    )
                                }
                            }
                        }

                        FloatingActionButton(
                            onClick = { controlsFabExpanded = !controlsFabExpanded },
                            shape = CircleShape,
                            containerColor = if (controlsFabExpanded) colorScheme.primary else colorScheme.primaryContainer,
                            contentColor = if (controlsFabExpanded) colorScheme.onPrimary else colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .size(fabSizeDp)
                                .pointerInput(maxX) {
                                    detectHorizontalDragGestures(
                                        onDragStart = {
                                            fabIsDragging = true
                                            fabDragOffsetPx = 0f
                                        },
                                        onHorizontalDrag = { change, dragAmount ->
                                            change.consume()
                                            fabDragOffsetPx += dragAmount
                                        },
                                        onDragEnd = {
                                            val curX = (if (fabDockedRight) maxX else 0f) + fabDragOffsetPx
                                            fabDockedRight = when {
                                                fabDragOffsetPx < -42f -> false
                                                fabDragOffsetPx > 42f -> true
                                                else -> curX >= maxX * 0.5f
                                            }
                                            fabIsDragging = false
                                            fabDragOffsetPx = 0f
                                        },
                                        onDragCancel = {
                                            fabIsDragging = false
                                            fabDragOffsetPx = 0f
                                        }
                                    )
                                }
                        ) {
                            Icon(
                                imageVector = if (controlsFabExpanded) Icons.Rounded.Close else Icons.Rounded.MoreVert,
                                contentDescription = if (controlsFabExpanded) "Collapse actions" else "Expand play actions"
                            )
                        }
                    }
                }
            }
        }

        // 1. Hardware-Accelerated 60 FPS Handheld SVG + LCD Canvas (Single or Dual Linked Split-Screen!)
        if (uiState.activeScene != null && uiState.missingRomPrompt == null) {
            val isDualActive = uiState.linkedPeerGame != null && uiState.linkedPeerScene != null
            val primaryIsSmart = uiState.activeGame?.isTouchScreenTama == true
            val peerIsSmart = uiState.linkedPeerGame?.isTouchScreenTama == true
            val primaryIsPix = uiState.activeGame?.isPixTama == true
            val peerIsPix = uiState.linkedPeerGame?.isPixTama == true
            val primaryIsParadise = uiState.activeGame?.isParadiseTama == true
            val peerIsParadise = uiState.linkedPeerGame?.isParadiseTama == true
            val primaryTapToPet = uiState.tapToPetEnabled && uiState.tapToPetSupported

            if (isDualActive) {
                var peerFabExpanded by remember { mutableStateOf(false) }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            top = if (uiCollapsed) 8.dp else 62.dp,
                            bottom = canvasBottomPad,
                            start = 6.dp,
                            end = 6.dp
                        )
                ) {
                    val sideBySide = maxWidth > maxHeight || maxWidth >= 600.dp

                    val primaryPane: @Composable (Modifier) -> Unit = { paneModifier ->
                        Surface(
                            modifier = paneModifier,
                            shape = RoundedCornerShape(18.dp),
                            color = colorScheme.surfaceContainerLow.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { ctx ->
                                        BrickHandheldView(ctx).apply {
                                            onButtonPressed = { id -> viewModel.pressButton(id) }
                                            onButtonReleased = { id -> viewModel.releaseButton(id) }
                                            onTouchMaskChanged = { mask -> viewModel.setSmartTouchMask(mask) }
                                            onDialSwipe = { dir -> viewModel.triggerDialZoomStep(dir) }
                                            onPetCall = { viewModel.onTapToPetCall() }
                                            onPetStroke = { c -> viewModel.onTapToPetStroke(c) }
                                            viewModel.attachHandheldView(this)
                                        }
                                    },
                                    update = { view ->
                                        view.resolvedDynamicPixelColor = dynamicPixelArgb
                                        view.resolvedDynamicReflectorColor = dynamicReflectorArgb
                                        view.lcdStyle = uiState.activeLcdStyle
                                        view.fullScreenLcdMode = uiState.prefs.fullScreenLcdMode
                                        view.controlSettings = uiState.prefs.globalControls
                                        view.isTouchScreenMode = primaryIsSmart
                                        view.isPixMode = primaryIsPix
                                        view.isTapToPetMode = primaryTapToPet
                                        view.onDialSwipe = if (primaryIsParadise) {
                                            { dir -> viewModel.triggerDialZoomStep(dir) }
                                        } else {
                                            null
                                        }
                                        view.scene = uiState.activeScene
                                        viewModel.attachHandheldView(view)
                                    }
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colorScheme.primaryContainer.copy(alpha = 0.88f),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(8.dp)
                                ) {
                                    Text(
                                        text = "1 • ${uiState.activeGame?.displayName ?: "Primary"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                // Main device FAB lives directly inside the main device viewbox!
                                mainViewboxFab(true)
                            }
                        }
                    }

                    val peerPane: @Composable (Modifier) -> Unit = { paneModifier ->
                        Surface(
                            modifier = paneModifier,
                            shape = RoundedCornerShape(18.dp),
                            color = colorScheme.surfaceContainerLow.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, colorScheme.tertiary.copy(alpha = 0.45f))
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { ctx ->
                                        BrickHandheldView(ctx).apply {
                                            onButtonPressed = { id -> viewModel.pressPeerButton(id) }
                                            onButtonReleased = { id -> viewModel.releasePeerButton(id) }
                                            onTouchMaskChanged = { mask -> viewModel.setPeerSmartTouchMask(mask) }
                                            onDialSwipe = { dir -> viewModel.triggerPeerDialZoomStep(dir) }
                                            viewModel.attachPeerHandheldView(this)
                                        }
                                    },
                                    update = { view ->
                                        view.resolvedDynamicPixelColor = dynamicPixelArgb
                                        view.resolvedDynamicReflectorColor = dynamicReflectorArgb
                                        view.lcdStyle = uiState.prefs.lcdStyleFor(uiState.linkedPeerGame?.id)
                                        view.fullScreenLcdMode = uiState.prefs.fullScreenLcdMode
                                        view.controlSettings = uiState.prefs.globalControls
                                        view.isTouchScreenMode = peerIsSmart
                                        view.isPixMode = peerIsPix
                                        view.onDialSwipe = if (peerIsParadise) {
                                            { dir -> viewModel.triggerPeerDialZoomStep(dir) }
                                        } else {
                                            null
                                        }
                                        view.scene = uiState.linkedPeerScene
                                        viewModel.attachPeerHandheldView(view)
                                    }
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colorScheme.tertiaryContainer.copy(alpha = 0.88f),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(8.dp)
                                ) {
                                    Text(
                                        text = "2 • ${uiState.linkedPeerGame?.displayName ?: "Linked"}${if (uiState.linkedPeerPaused) " (PAUSED)" else " (LINKED)"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }

                                // 2nd Collapsible FAB (Link + Menu icon) inside the linked 2nd device viewbox
                                if (!uiState.isEditingOverlay && !uiCollapsed) {
                                    var peerFabDockedRight by remember { mutableStateOf(true) }
                                    var peerFabDragOffsetPx by remember { mutableFloatStateOf(0f) }
                                    var peerFabIsDragging by remember { mutableStateOf(false) }

                                    BoxWithConstraints(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(bottom = 8.dp, top = 34.dp)
                                    ) {
                                        val density = LocalDensity.current
                                        val edgePadPx = with(density) { 8.dp.toPx() }
                                        val fabWidthPx = with(density) { 44.dp.toPx() }
                                        val maxX = (constraints.maxWidth.toFloat() - fabWidthPx - edgePadPx * 2f).coerceAtLeast(0f)
                                        val baseTargetX = if (peerFabDockedRight) maxX else 0f
                                        val targetX = if (peerFabIsDragging) {
                                            (baseTargetX + peerFabDragOffsetPx).coerceIn(0f, maxX)
                                        } else {
                                            baseTargetX
                                        }
                                        val animatedX by animateFloatAsState(
                                            targetValue = targetX,
                                            animationSpec = if (peerFabIsDragging) {
                                                spring(stiffness = Spring.StiffnessHigh)
                                            } else {
                                                spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
                                            },
                                            label = "peerFabDockX"
                                        )

                                        Column(
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .offset { IntOffset((edgePadPx + animatedX).roundToInt(), 0) },
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)
                                        ) {
                                            AnimatedVisibility(
                                                visible = peerFabExpanded,
                                                enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                                                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
                                                modifier = Modifier.weight(1f, fill = false)
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(vertical = 2.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    val peerCanBump = uiState.linkedPeerGame?.is4uTama == true ||
                                                        (uiState.linkedPeerGame?.isMonochromeT7 == true && uiState.linkedPeerGame.isTamaGoTama != true)
                                                    if (peerCanBump) {
                                                        SmallFloatingActionButton(
                                                            onClick = { viewModel.triggerLinkedPeerNfcBump() },
                                                            shape = CircleShape,
                                                            containerColor = colorScheme.tertiaryContainer,
                                                            contentColor = colorScheme.onTertiaryContainer
                                                        ) {
                                                            Icon(Icons.Rounded.Nfc, contentDescription = "NFC / BUMP linked device")
                                                        }
                                                    }
                                                    SmallFloatingActionButton(
                                                        onClick = { viewModel.syncLinkedPeerClockNow() },
                                                        shape = CircleShape,
                                                        containerColor = colorScheme.surfaceContainerHigh,
                                                        contentColor = colorScheme.onSurface
                                                    ) {
                                                        Icon(Icons.Rounded.Schedule, contentDescription = "Sync clock on linked device")
                                                    }
                                                    SmallFloatingActionButton(
                                                        onClick = { viewModel.resetLinkedPeer() },
                                                        shape = CircleShape,
                                                        containerColor = colorScheme.surfaceContainerHigh,
                                                        contentColor = colorScheme.onSurface
                                                    ) {
                                                        Icon(Icons.Rounded.Refresh, contentDescription = "Reset linked device")
                                                    }
                                                    SmallFloatingActionButton(
                                                        onClick = { viewModel.toggleLinkedPeerPause() },
                                                        shape = CircleShape,
                                                        containerColor = if (uiState.linkedPeerPaused) colorScheme.tertiaryContainer else colorScheme.surfaceContainerHigh,
                                                        contentColor = if (uiState.linkedPeerPaused) colorScheme.onTertiaryContainer else colorScheme.onSurface
                                                    ) {
                                                        Icon(
                                                            imageVector = if (uiState.linkedPeerPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                                            contentDescription = if (uiState.linkedPeerPaused) "Resume linked device" else "Pause linked device"
                                                        )
                                                    }
                                                    SmallFloatingActionButton(
                                                        onClick = {
                                                            peerFabExpanded = false
                                                            viewModel.stopLinkedPeerDevice()
                                                        },
                                                        shape = CircleShape,
                                                        containerColor = colorScheme.errorContainer,
                                                        contentColor = colorScheme.onErrorContainer
                                                    ) {
                                                        Icon(Icons.Rounded.LinkOff, contentDescription = "Disconnect linked device")
                                                    }
                                                }
                                            }

                                            FloatingActionButton(
                                                onClick = { peerFabExpanded = !peerFabExpanded },
                                                shape = CircleShape,
                                                containerColor = if (peerFabExpanded) colorScheme.tertiary else colorScheme.tertiaryContainer,
                                                contentColor = if (peerFabExpanded) colorScheme.onTertiary else colorScheme.onTertiaryContainer,
                                                modifier = Modifier
                                                    .size(44.dp)
                                                    .pointerInput(maxX) {
                                                        detectHorizontalDragGestures(
                                                            onDragStart = {
                                                                peerFabIsDragging = true
                                                                peerFabDragOffsetPx = 0f
                                                            },
                                                            onHorizontalDrag = { change, dragAmount ->
                                                                change.consume()
                                                                peerFabDragOffsetPx += dragAmount
                                                            },
                                                            onDragEnd = {
                                                                val curX = (if (peerFabDockedRight) maxX else 0f) + peerFabDragOffsetPx
                                                                peerFabDockedRight = when {
                                                                    peerFabDragOffsetPx < -36f -> false
                                                                    peerFabDragOffsetPx > 36f -> true
                                                                    else -> curX >= maxX * 0.5f
                                                                }
                                                                peerFabIsDragging = false
                                                                peerFabDragOffsetPx = 0f
                                                            },
                                                            onDragCancel = {
                                                                peerFabIsDragging = false
                                                                peerFabDragOffsetPx = 0f
                                                            }
                                                        )
                                                    }
                                            ) {
                                                if (peerFabExpanded) {
                                                    Icon(Icons.Rounded.Close, contentDescription = "Collapse linked device menu", modifier = Modifier.size(20.dp))
                                                } else {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.Center
                                                    ) {
                                                        Icon(Icons.Rounded.Link, contentDescription = "Linked device menu", modifier = Modifier.size(16.dp))
                                                        Icon(Icons.Rounded.MoreVert, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (sideBySide) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            primaryPane(Modifier.weight(1f).fillMaxHeight())
                            peerPane(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            primaryPane(Modifier.weight(1f).fillMaxWidth())
                            peerPane(Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                }
                DisposableEffect(Unit) {
                    onDispose {
                        viewModel.attachHandheldView(null)
                        viewModel.attachPeerHandheldView(null)
                    }
                }
            } else {
                // Single-Device Main Handheld Viewbox (hosts both the handheld canvas AND its docked main FAB)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            top = if (uiCollapsed) 8.dp else 58.dp,
                            bottom = canvasBottomPad
                        )
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            BrickHandheldView(ctx).apply {
                                onButtonPressed = { id -> viewModel.pressButton(id) }
                                onButtonReleased = { id -> viewModel.releaseButton(id) }
                                onTouchMaskChanged = { mask -> viewModel.setSmartTouchMask(mask) }
                                onDialSwipe = { dir -> viewModel.triggerDialZoomStep(dir) }
                                onPetCall = { viewModel.onTapToPetCall() }
                                onPetStroke = { c -> viewModel.onTapToPetStroke(c) }
                                viewModel.attachHandheldView(this)
                            }
                        },
                        update = { view ->
                            view.resolvedDynamicPixelColor = dynamicPixelArgb
                            view.resolvedDynamicReflectorColor = dynamicReflectorArgb
                            view.lcdStyle = uiState.activeLcdStyle
                            view.fullScreenLcdMode = uiState.prefs.fullScreenLcdMode
                            view.controlSettings = uiState.prefs.globalControls
                            view.isTouchScreenMode = primaryIsSmart
                            view.isPixMode = primaryIsPix
                            view.isTapToPetMode = primaryTapToPet
                            view.onDialSwipe = if (primaryIsParadise) {
                                { dir -> viewModel.triggerDialZoomStep(dir) }
                            } else {
                                null
                            }
                            view.scene = uiState.activeScene
                            viewModel.attachHandheldView(view)
                        }
                    )
                    mainViewboxFab(false)
                }
                DisposableEffect(Unit) {
                    onDispose { viewModel.attachHandheldView(null) }
                }
            }
        }

        // 2. Top Expressive Game Header Pill (hidden when UI is collapsed or while drag-editing overlay)
        AnimatedVisibility(
            visible = !uiState.isEditingOverlay && !uiCollapsed,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .widthIn(max = 780.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                    tonalElevation = 5.dp,
                    shadowElevation = 3.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = uiState.activeGame?.displayName ?: "Emugotchi",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val coreText = uiState.activeGame?.let { g ->
                                val khz = if (g.clockHz >= 1_000_000) {
                                    String.format("%.1f MHz", g.clockHz / 1_000_000.0)
                                } else {
                                    "${g.clockHz / 1000} kHz"
                                }
                                val runState = when {
                                    uiState.isStopped -> "Stopped"
                                    uiState.isPaused -> "Paused"
                                    uiState.linkedPeerGame != null -> "Linked"
                                    uiState.usbIrdaState.connectedDevice != null && g.supportsHardwareIrda -> "USB IrDA"
                                    else -> "${uiState.prefs.emulationSpeed}x"
                                }
                                "${g.core} • $khz • $runState"
                            } ?: "Select a handheld from Library"
                            Text(
                                text = coreText,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Shell Switcher button right alongside Watch Sync & Time Sync!
                            if (uiState.activeGame != null) {
                                IconButton(
                                    onClick = {
                                        viewModel.refreshShellOptionsForActiveGame()
                                        showShellSheet = true
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Style,
                                        contentDescription = "Switch device shell",
                                        tint = if (uiState.activeShellSpec.isNotBlank()) colorScheme.tertiary else colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            // Tamagotchi P's VDP / Tama-Go Gotchi Figure / Smart TamaSmaCard button
                            if ((uiState.activeGame?.isPsTama == true ||
                                    uiState.activeGame?.isTamaGoTama == true ||
                                    uiState.activeGame?.isTouchScreenTama == true) && !uiState.isStopped
                            ) {
                                IconButton(
                                    onClick = { showVdpSheet = true },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Extension,
                                        contentDescription = when {
                                            uiState.activeGame?.isTamaGoTama == true -> "Gotchi Figure"
                                            uiState.activeGame?.isTouchScreenTama == true -> "TamaSmaCard"
                                            else -> "Virtual Deco Pierce (VDP)"
                                        },
                                        tint = if (uiState.activeVdpName != null) colorScheme.primary else colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            // TamaCube Mods button (Ezgotchi, Tap to Pet, .tmod ROM patches)
                            if ((uiState.ezgotchiSupported || uiState.tmodSupported || uiState.tapToPetSupported) && !uiState.isStopped) {
                                val anyModActive = uiState.tapToPetEnabled || uiState.availableMods.any { it.isApplied }
                                IconButton(
                                    onClick = {
                                        viewModel.refreshModsState()
                                        showModsSheet = true
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoFixHigh,
                                        contentDescription = "Mods (Ezgotchi / .tmod)",
                                        tint = if (anyModActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            // Tamagotchi 4U / 4U+ NFC, BUMP & Touch Card button
                            if (uiState.activeGame?.is4uTama == true && !uiState.isStopped) {
                                IconButton(
                                    onClick = { show4uNfcSheet = true },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Nfc,
                                        contentDescription = "4U / 4U+ NFC, BUMP & Touch Card",
                                        tint = if (uiState.active4uNfcName != null || uiState.active4uTouchSpot) {
                                            colorScheme.primary
                                        } else {
                                            colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            // Real Hardware USB IrDA (Irdroid-USB) button for IR-capable Tamagotchis
                            if (uiState.activeGame?.supportsHardwareIrda == true && !uiState.isStopped) {
                                val irConnected = uiState.usbIrdaState.connectedDevice != null
                                val irDetected = uiState.usbIrdaState.discoveredDevices.isNotEmpty()
                                IconButton(
                                    onClick = {
                                        viewModel.refreshUsbIrdaDevices()
                                        showUsbIrdaSheet = true
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SettingsRemote,
                                        contentDescription = "USB IrDA hardware link",
                                        tint = when {
                                            irConnected -> colorScheme.primary
                                            irDetected -> colorScheme.tertiary
                                            else -> colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            // Device Link (Dual-Screen, Nearby Wi-Fi/BT, or Online Room) — only shown for link-capable devices
                            if (uiState.activeGame?.supportsLinking == true && !uiState.isStopped) {
                                val anyLinkActive = uiState.linkedPeerGame != null || uiState.remoteLinkState.isActive
                                IconButton(
                                    onClick = { showLinkSheet = true },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = if (anyLinkActive) Icons.Rounded.Link else Icons.Rounded.Link,
                                        contentDescription = "Link emulated device (Dual-Screen / Nearby / Online)",
                                        tint = when {
                                            uiState.remoteLinkState.isConnected -> colorScheme.primary
                                            anyLinkActive -> colorScheme.tertiary
                                            else -> colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            if (uiState.pairedWatches.isNotEmpty()) {
                                IconButton(
                                    onClick = { viewModel.syncActiveGameToWatch() },
                                    enabled = !uiState.isSyncingToWatch,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Watch,
                                        contentDescription = "Sync device & state to Wear OS watch",
                                        tint = colorScheme.secondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            if (uiState.clockSyncSupported && !uiState.isStopped) {
                                IconButton(
                                    onClick = { viewModel.syncClockNow() },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Schedule,
                                        contentDescription = "Align device clock & date with Android",
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = { viewModel.setPlayUiCollapsed(true) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.UnfoldLess,
                                    contentDescription = "Collapse UI into FABs",
                                    tint = colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // Tamagotchi Pix Camera Shutter (4th topCap button — tap to snap, long-press to open camera)
                // + Live Android Camera2 toggle + Rear/Front camera switcher
                if (uiState.activeGame?.isPixTama == true && !uiState.isStopped && uiState.missingRomPrompt == null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val shutterPressed = "topCap" in uiState.pressedButtonIds
                        Surface(
                            shape = CircleShape,
                            color = if (shutterPressed) colorScheme.primary else colorScheme.primaryContainer.copy(alpha = 0.94f),
                            shadowElevation = 3.dp,
                            modifier = Modifier.pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        val startMs = android.os.SystemClock.uptimeMillis()
                                        viewModel.pressPixShutter()
                                        try {
                                            tryAwaitRelease()
                                        } finally {
                                            val heldMs = android.os.SystemClock.uptimeMillis() - startMs
                                            if (heldMs >= 380L && heldMs < 1_800L) {
                                                // Latch shutter hold so Pix opens its camera app reliably
                                                viewModel.triggerPixShutterLongPress()
                                            } else {
                                                viewModel.releasePixShutter()
                                            }
                                        }
                                    }
                                )
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CameraAlt,
                                    contentDescription = "Pix Shutter Button (Hold to open camera)",
                                    tint = if (shutterPressed) colorScheme.onPrimary else colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Shutter",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (shutterPressed) colorScheme.onPrimary else colorScheme.onPrimaryContainer
                                )
                            }
                        }

                        Surface(
                            onClick = { viewModel.togglePixLiveCamera(onRequestCameraPermission) },
                            shape = CircleShape,
                            color = if (uiState.pixCameraLive) {
                                colorScheme.tertiaryContainer.copy(alpha = 0.95f)
                            } else {
                                colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
                            },
                            shadowElevation = 2.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (uiState.pixCameraLive) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                                    contentDescription = "Toggle Live Phone Camera",
                                    tint = if (uiState.pixCameraLive) colorScheme.onTertiaryContainer else colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = when {
                                        uiState.pixCameraLive -> "Live Cam"
                                        uiState.pixCameraPermissionGranted -> "Cam Off"
                                        else -> "Enable Cam"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (uiState.pixCameraLive) colorScheme.onTertiaryContainer else colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (uiState.pixHasMultipleCameras) {
                            Surface(
                                onClick = { viewModel.switchPixCameraFacing() },
                                shape = CircleShape,
                                color = if (uiState.pixUseFrontCamera) {
                                    colorScheme.secondaryContainer.copy(alpha = 0.95f)
                                } else {
                                    colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
                                },
                                shadowElevation = 2.dp
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Cameraswitch,
                                        contentDescription = "Switch Rear / Front Camera",
                                        tint = if (uiState.pixUseFrontCamera) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = if (uiState.pixUseFrontCamera) "Front" else "Rear",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (uiState.pixUseFrontCamera) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Customizable Floating On-Screen Overlay Controls (Play Mode & Drag-to-Edit Mode)
        val profile = uiState.activeControlProfile
        if (profile != null &&
            (uiState.prefs.globalControls.showOverlayControls || uiState.isEditingOverlay) &&
            uiState.missingRomPrompt == null &&
            !uiState.isLoadingGame &&
            !uiState.isStopped
        ) {
            CustomizableOverlayControls(
                profile = profile,
                settings = uiState.prefs.globalControls,
                pressedButtonIds = uiState.pressedButtonIds,
                isEditMode = uiState.isEditingOverlay,
                selectedButtonId = uiState.selectedEditButtonId,
                onPress = { viewModel.pressButton(it) },
                onRelease = { viewModel.releaseButton(it) },
                onSelectEditButton = { viewModel.selectEditButton(it) },
                onUpdateButton = { id, fn -> viewModel.updateOverlayButton(id, fn) },
                onFinishEdit = { viewModel.toggleEditOverlayMode() },
                onResetLayout = { viewModel.resetActiveGameControls() }
            )
        }

        // 4. Expressive Morphing Loading Indicator
        AnimatedVisibility(
            visible = uiState.isLoadingGame,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = colorScheme.surfaceContainerHighest,
                tonalElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    LoadingIndicator(modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = uiState.loadingStatusText,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // 4b. Handheld Stopped Card (shown when user taps Stop to kill the running ROM)
        if (uiState.isStopped && !uiState.isLoadingGame && uiState.missingRomPrompt == null && uiState.errorMessage == null) {
            Card(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
                elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(
                        shape = CircleShape,
                        color = colorScheme.secondaryContainer,
                        modifier = Modifier.size(64.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = uiState.activeGame?.displayName ?: "Handheld Stopped",
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Emulation is stopped and the ROM process has been shut down. Your progress was saved.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(20.dp))
                    uiState.activeGame?.let { stoppedGame ->
                        Button(
                            onClick = { viewModel.loadGame(stoppedGame) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Power On")
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    FilledTonalButton(
                        onClick = { viewModel.navigateTo(AppDestination.LIBRARY) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Text("Choose Handheld in Library")
                    }
                }
            }
        }

        // 5. Missing ROM Interactive Card (for ROM-less bundled titles like Tamagotchi/Digimon/Zelda/Mario)
        uiState.missingRomPrompt?.let { prompt ->
            Card(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(
                        shape = CircleShape,
                        color = colorScheme.secondaryContainer,
                        modifier = Modifier.size(64.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = prompt.entry.displayName,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "This handheld is distributed without a ROM dump. Select \"${prompt.expectedFileName}\" from your device storage to play.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = { onPickRomForGame(prompt.entry, false) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Select ROM File (.bin)")
                    }
                    val missingHistory = uiState.prefs.romHistoryFor(prompt.entry.id)
                    if (missingHistory.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Previously Loaded ROMs",
                            style = MaterialTheme.typography.labelMedium,
                            color = colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))
                        missingHistory.take(4).forEach { histPath ->
                            val histName = java.io.File(histPath).name
                            OutlinedButton(
                                onClick = { viewModel.selectHistoricalRom(prompt.entry, histPath) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                shape = MaterialTheme.shapes.large
                            ) {
                                Text(histName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (prompt.entry.soundRomPathRaw != null) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onPickRomForGame(prompt.entry, true) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Attach Sound ROM (.srom)")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(
                        onClick = { viewModel.navigateTo(AppDestination.LIBRARY) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Text("Back to Library")
                    }
                }
            }
        }

        // 6. Error Banner (if core reports an issue)
        uiState.errorMessage?.let { err ->
            Card(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = colorScheme.errorContainer)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "Emulation Notice",
                        style = MaterialTheme.typography.titleMedium,
                        color = colorScheme.onErrorContainer
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onErrorContainer
                    )
                    Spacer(Modifier.height(12.dp))
                    FilledTonalButton(onClick = { viewModel.clearError() }) {
                        Text("Dismiss")
                    }
                }
            }
        }

        // (Main device collapsible FAB now lives inside the main device viewbox alongside the
        //  2nd linked-device FAB when linked, so each handheld pane owns its own controls.)

        // 8. Collapsed Minimal-UI FABs for all 3 menu sections (Library, LCD Colors, Controls) + Expand UI
        AnimatedVisibility(
            visible = uiCollapsed,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 12.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.End
            ) {
                SmallFloatingActionButton(
                    onClick = { viewModel.setPlayUiCollapsed(false) },
                    containerColor = colorScheme.primaryContainer.copy(alpha = 0.92f),
                    contentColor = colorScheme.onPrimaryContainer
                ) {
                    Icon(Icons.Rounded.UnfoldMore, contentDescription = "Expand Play UI")
                }
                SmallFloatingActionButton(
                    onClick = { viewModel.navigateTo(AppDestination.LIBRARY) },
                    containerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
                    contentColor = colorScheme.onSurface
                ) {
                    Icon(Icons.Rounded.Apps, contentDescription = "Library")
                }
                SmallFloatingActionButton(
                    onClick = { viewModel.navigateTo(AppDestination.COLORS) },
                    containerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
                    contentColor = colorScheme.onSurface
                ) {
                    Icon(Icons.Rounded.Palette, contentDescription = "LCD Colors")
                }
                SmallFloatingActionButton(
                    onClick = { viewModel.navigateTo(AppDestination.CONTROLS) },
                    containerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
                    contentColor = colorScheme.onSurface
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = "Controls & Settings")
                }
            }
        }

        // Compact live indicator pill when App-to-App Multiplayer (Wi-Fi / Bluetooth / Online) is active
        if (uiState.remoteLinkState.isActive && !uiCollapsed) {
            val remote = uiState.remoteLinkState
            val activeGame = uiState.activeGame
            val isNfcBump = activeGame != null && (activeGame.is4uTama || (activeGame.isMonochromeT7 && !activeGame.isTamaGoTama))
            Surface(
                onClick = { showLinkSheet = true },
                shape = RoundedCornerShape(50),
                color = if (remote.isConnected) colorScheme.primaryContainer.copy(alpha = 0.94f)
                else colorScheme.secondaryContainer.copy(alpha = 0.94f),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp, start = 14.dp, end = 14.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = if (remote.isConnected) colorScheme.onPrimaryContainer else colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                    val label = if (remote.isConnected) {
                        val ping = if (remote.rttMs >= 0) " • ${remote.rttMs}ms" else ""
                        val peerLabel = remote.peerModelName.ifBlank { remote.peerDeviceName.ifBlank { remote.transportKind.label } }
                        "$peerLabel$ping (TX:${remote.txPackets} RX:${remote.rxPackets})"
                    } else {
                        "${remote.transportKind.label}: ${remote.hostAddressHint.ifBlank { "Waiting…" }}"
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (remote.isConnected) colorScheme.onPrimaryContainer else colorScheme.onSecondaryContainer,
                        maxLines = 1
                    )
                    if (remote.isConnected && isNfcBump) {
                        Surface(
                            onClick = { viewModel.triggerRemoteMultiplayerBump() },
                            shape = RoundedCornerShape(50),
                            color = colorScheme.primary
                        ) {
                            Text(
                                text = "Bump",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // Quick Live LCD Pixel Color Bottom Sheet right over the running game!
    if (uiState.showQuickLcdSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { viewModel.setShowQuickLcdSheet(false) },
            sheetState = sheetState,
            shape = MaterialTheme.shapes.extraLarge
        ) {
            QuickLcdColorSheet(
                uiState = uiState,
                viewModel = viewModel,
                onOpenFullStudio = {
                    viewModel.setShowQuickLcdSheet(false)
                    viewModel.navigateTo(AppDestination.COLORS)
                }
            )
        }
    }

    // Device Shell Switcher Sheet (built-in custom shells + Import Custom .svg)
    if (showShellSheet) {
        val shellSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showShellSheet = false },
            sheetState = shellSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Device Shells", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "${uiState.activeGame?.displayName ?: "Handheld"} • ${uiState.availableShells.size} options",
                            style = MaterialTheme.typography.labelMedium,
                            color = colorScheme.primary
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            showShellSheet = false
                            onPickCustomShellSvg()
                        }
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import SVG")
                    }
                }
                Spacer(Modifier.height(12.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.availableShells, key = { it.spec.ifEmpty { "default" } }) { opt ->
                        val selected = uiState.activeShellSpec == opt.spec
                        Surface(
                            onClick = {
                                viewModel.selectShellForActiveGame(opt.spec)
                                showShellSheet = false
                            },
                            shape = MaterialTheme.shapes.large,
                            color = if (selected) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                            border = if (selected) BorderStroke(1.5.dp, colorScheme.primary) else null,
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
                                    Text(
                                        text = opt.name,
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        color = if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurface
                                    )
                                    if (opt.isCustomImported) {
                                        Text(
                                            text = "Imported Custom Shell",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colorScheme.secondary
                                        )
                                    }
                                }
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Tamagotchi 4U / 4U+ NFC, BUMP & Touch Card Sheet (TamaNest tn4u)
    if (show4uNfcSheet) {
        val nfcSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { show4uNfcSheet = false },
            sheetState = nfcSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Tamagotchi 4U / 4U+ NFC, BUMP & Touch Card", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = when {
                        uiState.active4uNfcName != null -> "Staged: ${uiState.active4uNfcName}"
                        uiState.active4uTouchSpot -> "Built-in Type 2 Touch Spot is active."
                        else -> "Trigger native 4U BUMP from the home room, toggle Touch Spot, or stage a .jpeg / .jpg Touch Card, TC01 binary card, TAMAGO download item, or NDEF file."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            viewModel.trigger4uBump()
                            show4uNfcSheet = false
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Nfc, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("BUMP")
                    }
                    FilledTonalButton(
                        onClick = {
                            viewModel.toggle4uTouchSpot()
                            show4uNfcSheet = false
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (uiState.active4uTouchSpot) "Stop Touch Spot" else "Touch Spot")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            show4uNfcSheet = false
                            pick4uNfcLauncher.launch(arrayOf("*/*"))
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Load Touch Card (.jpeg / TC01)")
                    }
                    if (uiState.active4uNfcName != null || uiState.active4uTouchSpot) {
                        OutlinedButton(
                            onClick = {
                                viewModel.clear4uNfc()
                                show4uNfcSheet = false
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }
        }
    }

    // Tamagotchi P's VDP / TamaTown Tama-Go Gotchi Figure / Smart TamaSmaCard Sheet
    if (showVdpSheet) {
        val vdpSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isTamaGo = uiState.activeGame?.isTamaGoTama == true
        val isSmart = uiState.activeGame?.isTouchScreenTama == true
        ModalBottomSheet(
            onDismissRequest = { showVdpSheet = false },
            sheetState = vdpSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (isSmart) {
                    Text("Tamagotchi Smart — TamaSmaCard", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = if (uiState.activeVdpName != null) {
                            "Inserted Card: ${uiState.activeVdpName}\nOpen Connect -> TamaSmaCard on your Tamagotchi Smart to download content. Header writes stay in RAM so your card has unlimited uses!"
                        } else {
                            "No TamaSmaCard inserted. Select a TamaSmaCard .bin dump (128 KB–4 MB, e.g. 1996 Friends, NiziU, Sanrio, Marine Change, Kei-Tama, etc.) to insert into the SPI card slot."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                showVdpSheet = false
                                pickSmaCardLauncher.launch(arrayOf("*/*"))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (uiState.activeVdpName != null) "Swap TamaSmaCard" else "Insert TamaSmaCard (.bin)")
                        }
                        if (uiState.activeVdpName != null) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.ejectVdpForActiveGame()
                                    showVdpSheet = false
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Eject Card")
                            }
                        }
                    }
                } else if (isTamaGo) {
                    Text("TamaTown Tama-Go Gotchi Figure", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = if (uiState.activeVdpName != null) {
                            "Attached Figure: ${uiState.activeVdpName}\nSelect the top-right Figure icon on your Tama-Go to access its bonus shops & games, or swap/remove below."
                        } else {
                            "No Gotchi Figure attached. Pick a scanned Gotchi Figure below or browse for a .bin / .fig Gotchi Figure dump."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    if (uiState.availableTamaGoFigures.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (figFile in uiState.availableTamaGoFigures) {
                                val figLabel = figFile.nameWithoutExtension
                                val isCurrent = uiState.activeVdpName.equals(figLabel, ignoreCase = true)
                                Surface(
                                    onClick = {
                                        viewModel.attachTamaGoFigure(figFile)
                                        showVdpSheet = false
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isCurrent) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Extension,
                                            contentDescription = null,
                                            tint = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = figLabel,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isCurrent) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = if (isCurrent) "Attached" else "Swap",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                showVdpSheet = false
                                pickTamaGoFigureLauncher.launch(arrayOf("*/*"))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (uiState.activeVdpName != null) "Swap Figure File" else "Attach Figure File")
                        }
                        if (uiState.activeVdpName != null) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.ejectVdpForActiveGame()
                                    showVdpSheet = false
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Remove Figure")
                            }
                        }
                    }
                } else {
                    Text("Tamagotchi P's Virtual Deco Pierce (VDP)", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = if (uiState.activeVdpName != null) {
                            "Attached Pierce(s): ${uiState.activeVdpName}\nYou can add additional .png / .jpg / .bin / .vdp / .zip parts to combine multi-file VDPs."
                        } else {
                            "No Virtual Deco Pierce attached. Select one or more .png, .jpg, .bin, .vdp, or .zip Deco Pierce files to link with your Tamagotchi P's."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                showVdpSheet = false
                                onPickVdpFile()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Extension, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (uiState.activeVdpName != null) "Add VDP / PNG(s)" else "Attach VDP / PNG(s)")
                        }
                        if (uiState.activeVdpName != null) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.ejectVdpForActiveGame()
                                    showVdpSheet = false
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Eject / Clear")
                            }
                        }
                    }
                }
            }
        }
    }

    // TamaCube Mods Sheet (Ezgotchi +9,999 GP, Tap to Pet, Bundled & Custom .tmod Patches)
    if (showModsSheet) {
        val modsSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showModsSheet = false },
            sheetState = modsSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Mods", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { viewModel.refreshModsState() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh mods")
                    }
                }

                // 1. Ezgotchi (+9,999 Gotchi Points)
                if (uiState.ezgotchiSupported) {
                    val pts = uiState.ezgotchiPoints
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Ezgotchi — Gotchi Points",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.primary
                            )
                            Text(
                                text = if (pts != null) {
                                    "Current Balance: %,d / %,d GP".format(pts.current, pts.max)
                                } else {
                                    "Load into your Tamagotchi's room (past title/clock setup) to add Gotchi Points."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { viewModel.giveEzgotchiPoints() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add +9,999 GP")
                            }
                        }
                    }
                }

                // 2. Tap to Pet
                if (uiState.tapToPetSupported) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Tap to Pet",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Enable interactive petting gestures on supported models (+C, Hexa, Tama-Go, Friends, Meets/ON).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.tapToPetEnabled,
                                onCheckedChange = { viewModel.toggleTapToPet(it) }
                            )
                        }
                    }
                }

                // 3. TamaCube `.tmod` ROM Patches (Bundled + User Imported)
                if (uiState.tmodSupported) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "ROM Patches (.tmod)",
                            style = MaterialTheme.typography.titleSmall,
                            color = colorScheme.primary
                        )
                        FilledTonalButton(
                            onClick = { pickTmodLauncher.launch(arrayOf("*/*")) }
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import .tmod")
                        }
                    }
                    if (uiState.availableMods.isEmpty()) {
                        Text(
                            "No .tmod files installed yet. Import any TamaCube .tmod patch above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    } else {
                        for (mod in uiState.availableMods) {
                            val compatible = mod.fit == com.brickemupy.android.cores.mods.TamaModsManager.ModFit.FITS || mod.isApplied
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (mod.isApplied) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${mod.name} ${if (mod.version.isNotBlank()) "v${mod.version}" else ""}".trim(),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        if (mod.about.isNotBlank()) {
                                            Text(
                                                text = mod.about,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(
                                            text = "${mod.author} • ${if (mod.isApplied) "Active" else mod.fit.label}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (compatible) colorScheme.primary else colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = mod.isApplied,
                                        enabled = compatible,
                                        onCheckedChange = { viewModel.toggleTmodPatch(mod.fileName) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Unified Device Link Sheet (Dual-Screen, Nearby Wi-Fi/Bluetooth Trial, Online Room Trial)
    if (showLinkSheet) {
        UnifiedLinkBottomSheet(
            uiState = uiState,
            viewModel = viewModel,
            onDismiss = { showLinkSheet = false }
        )
    }

    // Real Hardware USB IrDA Transceiver Sheet (Irdroid-USB / USB IR Toy / MCS7780 / Serial IrDA)
    if (showUsbIrdaSheet) {
        val irSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val ir = uiState.usbIrdaState
        ModalBottomSheet(
            onDismissRequest = { showUsbIrdaSheet = false },
            sheetState = irSheetState,
            shape = MaterialTheme.shapes.extraLarge
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.SettingsRemote, contentDescription = null, tint = colorScheme.primary)
                        Text("USB IrDA Hardware Link", style = MaterialTheme.typography.titleLarge)
                    }
                    IconButton(onClick = { viewModel.refreshUsbIrdaDevices() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Scan USB devices")
                    }
                }
                Text(
                    text = ir.statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (ir.connectedDevice != null) colorScheme.primary else colorScheme.onSurfaceVariant
                )
                if (ir.connectedDevice != null) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = colorScheme.primaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(ir.connectedDevice.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "Firmware: ${ir.firmwareInfo ?: ir.connectedDevice.family.displayName} • TX: ${ir.txCount} • RX: ${ir.rxCount}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colorScheme.onPrimaryContainer
                            )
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
                } else if (ir.discoveredDevices.isEmpty()) {
                    Text(
                        text = "Connect an Irdroid-USB, Dangerous Prototypes USB IR Toy, MosChip MCS7780, USB-UIRT, or Serial IrDA adapter via USB-OTG to communicate directly with physical Tamagotchi toys (V3, Uratama, +C, iD, iD L, P's, M!x, ON/Meets/Some).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                } else {
                    ir.discoveredDevices.forEach { dev ->
                        Surface(
                            onClick = { viewModel.connectUsbIrdaDevice(dev) },
                            shape = RoundedCornerShape(20.dp),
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
                                    Text(dev.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "${dev.family.displayName} • USB ${dev.vidPidHex}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.primary
                                    )
                                }
                                Icon(Icons.Rounded.Usb, contentDescription = null, tint = colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickLcdColorSheet(
    uiState: EmulatorUiState,
    viewModel: EmulatorViewModel,
    onOpenFullStudio: () -> Unit
) {
    val style = uiState.activeLcdStyle

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Quick LCD Pixel Colors", style = MaterialTheme.typography.titleLarge)
                uiState.activeGame?.let { g ->
                    Text(
                        text = "${g.displayName} (Per-Device)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            FilledTonalButton(onClick = onOpenFullStudio) {
                Text("Full Picker")
            }
        }

        Spacer(Modifier.height(14.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 4.dp)
        ) {
            items(LcdColorPresets.all, key = { it.id }) { preset ->
                val selected = style.presetId == preset.id
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier
                        .width(126.dp)
                        .clickable {
                            viewModel.updateLcdStyle { cur -> preset.toConfig(cur) }
                        }
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(preset.reflectorColor.toComposeColor()),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                repeat(3) { idx ->
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(
                                                preset.activePixelColor.toComposeColor()
                                                    .copy(alpha = if (idx == 2) 0.25f else 1f)
                                            )
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Custom Backlight / Reflector", style = MaterialTheme.typography.titleSmall)
            Switch(
                checked = style.useCustomReflector,
                onCheckedChange = { checked ->
                    viewModel.updateLcdStyle { it.copy(useCustomReflector = checked) }
                }
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "Motion Blur ${(style.motionBlur * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelLarge
        )
        Slider(
            value = style.motionBlur,
            onValueChange = { v -> viewModel.updateLcdStyle { it.copy(motionBlur = v) } },
            valueRange = 0f..0.90f
        )

        Text(
            text = "Ghost Segments ${(style.ghostOpacity * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelLarge
        )
        Slider(
            value = style.ghostOpacity,
            onValueChange = { v -> viewModel.updateLcdStyle { it.copy(ghostOpacity = v) } },
            valueRange = 0f..0.30f
        )
    }
}
