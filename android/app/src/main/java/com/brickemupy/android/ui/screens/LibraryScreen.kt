package com.brickemupy.android.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.brickemupy.android.model.BrickGameEntry
import com.brickemupy.android.model.GameCategory
import com.brickemupy.android.renderer.SvgThumbnailCache
import com.brickemupy.android.ui.AppDestination
import com.brickemupy.android.ui.EmulatorUiState
import com.brickemupy.android.ui.EmulatorViewModel

private data class TamaModelFamily(
    val groupId: String,
    val title: String,
    val core: String,
    val releaseOrder: Int,
    val releaseYear: String,
    val entries: List<BrickGameEntry>
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    uiState: EmulatorUiState,
    viewModel: EmulatorViewModel,
    onOpenDocumentPicker: () -> Unit,
    onOpenFolderPicker: () -> Unit,
    onPickRomForGame: (BrickGameEntry, Boolean) -> Unit,
    hasBottomFloatingNav: Boolean = true,
    modifier: Modifier = Modifier
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(GameCategory.ALL) }
    var onlyPlayable by remember { mutableStateOf(false) }
    var showFilesCard by remember { mutableStateOf(false) }
    var newSessionDialogFamily by remember { mutableStateOf<TamaModelFamily?>(null) }

    // Only Tamagotchi starts expanded; Digimon and all other categories start collapsed by default!
    val expandedGroups = remember {
        mutableStateMapOf(
            GameCategory.TAMAGOTCHI to true,
            GameCategory.DIGIMON to false,
            GameCategory.VIRTUAL_PETS to false,
            GameCategory.BRICK_GAMES to false,
            GameCategory.LCD_GAMES to false,
            GameCategory.IMPORTED to false
        )
    }

    // Currently expanded circular device bubble -> organic expressive hero capsule
    var expandedTamaGroupId by remember { mutableStateOf<String?>(null) }

    val filteredGames = remember(uiState.catalog, query, selectedCategory, onlyPlayable) {
        val q = query.trim().lowercase()
        uiState.catalog.filter { g ->
            val catOk = selectedCategory == GameCategory.ALL || g.category == selectedCategory
            val playableOk = !onlyPlayable || g.isPlayable
            val queryOk = q.isEmpty() ||
                g.displayName.lowercase().contains(q) ||
                g.modelGroupTitle.lowercase().contains(q) ||
                (g.variantLabel?.lowercase()?.contains(q) == true) ||
                g.core.lowercase().contains(q) ||
                g.fileName.lowercase().contains(q) ||
                g.releaseYear.lowercase().contains(q)
            catOk && playableOk && queryOk
        }
    }

    fun groupTamaFamilies(entries: List<BrickGameEntry>): List<TamaModelFamily> {
        val map = LinkedHashMap<String, MutableList<BrickGameEntry>>()
        for (e in entries) {
            map.getOrPut(e.modelGroupId) { mutableListOf() }.add(e)
        }
        return map.entries.map { (gid, list) ->
            val first = list.first()
            TamaModelFamily(
                groupId = gid,
                title = first.modelGroupTitle,
                core = first.core,
                releaseOrder = list.minOf { it.releaseOrder },
                releaseYear = first.releaseYear,
                entries = list
            )
        }.sortedBy { it.releaseOrder }
    }

    val groupedCategories = remember(filteredGames) {
        val orderedCats = listOf(
            GameCategory.TAMAGOTCHI,
            GameCategory.DIGIMON,
            GameCategory.VIRTUAL_PETS,
            GameCategory.BRICK_GAMES,
            GameCategory.LCD_GAMES,
            GameCategory.IMPORTED
        )
        orderedCats.mapNotNull { cat ->
            val list = filteredGames.filter { it.category == cat }
            if (list.isNotEmpty()) cat to list else null
        }
    }

    val useGroupedSections = selectedCategory == GameCategory.ALL && query.isBlank()
    val playableCount = remember(uiState.catalog) { uiState.catalog.count { it.isPlayable } }
    val activeGameId = if (uiState.isStopped) null else uiState.activeGame?.id
    val shellOverrides = uiState.prefs.deviceShellOverrides
    val cs = MaterialTheme.colorScheme

    fun handleStartNewTama(family: TamaModelFamily) {
        val builtins = family.entries.filter { !it.isCustomSession }
        if (builtins.size <= 1) {
            viewModel.startNewTamaSession(builtins.firstOrNull() ?: family.entries.first())
            expandedTamaGroupId = family.groupId
        } else {
            newSessionDialogFamily = family
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isLargeScreen = maxWidth >= 600.dp
        val circleColumns = when {
            maxWidth >= 900.dp -> 5
            maxWidth >= 600.dp -> 4
            else -> 3
        }
        val horizontalPad = if (isLargeScreen) 24.dp else 16.dp
        val bottomPad = if (hasBottomFloatingNav) 104.dp else 24.dp

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = horizontalPad,
                end = horizontalPad,
                top = 12.dp,
                bottom = bottomPad
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. M3 Expressive "Your Mix" Inspired Hero Header + Big Circular Quick-Play FAB
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Your\nTamas",
                            style = MaterialTheme.typography.displayMedium,
                            color = cs.onBackground
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = uiState.activeGame?.let { g ->
                                if (uiState.isStopped) "$playableCount ready • ${uiState.catalog.size} handhelds"
                                else "Playing ${g.displayName}"
                            } ?: "$playableCount ready • ${uiState.catalog.size} handhelds",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(Modifier.width(12.dp))

                    // Big expressive circular Play / Resume button (matching Google's "Your Mix" concept!)
                    Surface(
                        onClick = {
                            val active = uiState.activeGame
                            if (active != null && !uiState.isStopped && active.isPlayable) {
                                viewModel.navigateTo(AppDestination.PLAY)
                            } else {
                                val firstReady = uiState.catalog.firstOrNull { it.isPlayable }
                                if (firstReady != null) viewModel.loadGame(firstReady)
                            }
                        },
                        shape = CircleShape,
                        color = cs.primaryContainer,
                        shadowElevation = 6.dp,
                        tonalElevation = 4.dp,
                        modifier = Modifier.size(if (isLargeScreen) 84.dp else 76.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Resume active handheld",
                                tint = cs.onPrimaryContainer,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }
            }

            // 2. Expressive Pill Utility Strip (Search + Quick File/Folder ROM Access)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier.weight(1f),
                            shape = CircleShape,
                            singleLine = true,
                            placeholder = { Text("Search devices, editions, cores…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            trailingIcon = {
                                if (query.isNotEmpty()) {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                    }
                                }
                            }
                        )
                        Surface(
                            onClick = { showFilesCard = !showFilesCard },
                            shape = CircleShape,
                            color = if (showFilesCard || uiState.prefs.systemFolderUri != null) {
                                cs.secondaryContainer
                            } else {
                                cs.surfaceContainerHigh
                            },
                            modifier = Modifier.size(54.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderShared,
                                    contentDescription = "System Files & ROM Access",
                                    tint = if (showFilesCard || uiState.prefs.systemFolderUri != null) {
                                        cs.onSecondaryContainer
                                    } else {
                                        cs.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = showFilesCard,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Card(
                            shape = RoundedCornerShape(30.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = cs.primaryContainer.copy(alpha = 0.45f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "System Files & ROM Access",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "Import .brick configs, .svg shells, or link a folder containing your ROMs (.bin / .srom / .tnx).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = onOpenDocumentPicker,
                                        modifier = Modifier.weight(1f),
                                        shape = CircleShape
                                    ) {
                                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Open File", maxLines = 1)
                                    }
                                    FilledTonalButton(
                                        onClick = onOpenFolderPicker,
                                        modifier = Modifier.weight(1f),
                                        shape = CircleShape
                                    ) {
                                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Link Folder", maxLines = 1)
                                    }
                                }

                                uiState.prefs.systemFolderUri?.let { uriStr ->
                                    val friendlyFolder = remember(uriStr) {
                                        runCatching {
                                            Uri.parse(uriStr).lastPathSegment?.substringAfter(':') ?: uriStr
                                        }.getOrDefault(uriStr)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Surface(
                                        shape = CircleShape,
                                        color = cs.surface.copy(alpha = 0.88f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Linked: $friendlyFolder",
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(
                                                onClick = { viewModel.clearSystemFolder() },
                                                modifier = Modifier.size(30.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.LinkOff,
                                                    contentDescription = "Unlink folder",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Expressive Pill Filter Chips
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = onlyPlayable,
                                onClick = { onlyPlayable = !onlyPlayable },
                                shape = CircleShape,
                                label = { Text("Ready Only") },
                                leadingIcon = if (onlyPlayable) {
                                    { Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null
                            )
                        }
                        items(GameCategory.entries) { cat ->
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                                shape = CircleShape,
                                label = { Text(cat.displayName) }
                            )
                        }
                    }
                }
            }

            // 3. Circular Expressive Bubbles & Dynamic Expanding Hero Capsules
            if (useGroupedSections) {
                groupedCategories.forEach { (category, gamesInGroup) ->
                    val isExpanded = expandedGroups[category] ?: false
                    val readyInGroup = gamesInGroup.count { it.isPlayable }
                    val isCircleSection = category == GameCategory.TAMAGOTCHI || category == GameCategory.DIGIMON
                    val families = if (isCircleSection) groupTamaFamilies(gamesInGroup) else emptyList()
                    val subtitle = when (category) {
                        GameCategory.TAMAGOTCHI -> "Tap any circle to expand • ${families.size} models • $readyInGroup ready"
                        GameCategory.DIGIMON -> "Tap any circle to expand • ${families.size} models • $readyInGroup ready"
                        else -> "$readyInGroup/${gamesInGroup.size} ready • Tap to ${if (isExpanded) "collapse" else "expand"}"
                    }

                    item(key = "hdr_${category.name}") {
                        LibraryGroupHeader(
                            title = category.displayName,
                            subtitle = subtitle,
                            expanded = isExpanded,
                            highlighted = category == GameCategory.TAMAGOTCHI,
                            onClick = { expandedGroups[category] = !isExpanded }
                        )
                    }

                    if (isExpanded) {
                        if (isCircleSection) {
                            val rows = families.chunked(circleColumns)
                            items(rows, key = { row -> "${category.name.lowercase()}_row_" + row.joinToString("_") { it.groupId } }) { rowFamilies ->
                                ExpressiveDeviceBubbleRow(
                                    rowFamilies = rowFamilies,
                                    columns = circleColumns,
                                    isLargeScreen = isLargeScreen,
                                    expandedGroupId = expandedTamaGroupId,
                                    activeGameId = activeGameId,
                                    shellOverrides = shellOverrides,
                                    viewModel = viewModel,
                                    onToggleExpand = { gid ->
                                        expandedTamaGroupId = if (expandedTamaGroupId == gid) null else gid
                                    },
                                    onPlay = { viewModel.loadGame(it) },
                                    onAttachRom = { onPickRomForGame(it, false) },
                                    onStartNewTama = { handleStartNewTama(it) },
                                    onDeleteSession = { viewModel.deleteCustomTamaSession(it) }
                                )
                            }
                        } else {
                            items(gamesInGroup, key = { it.id + "_" + it.fileName }) { game ->
                                val isActive = activeGameId == game.id
                                GameLibraryCard(
                                    game = game,
                                    isActive = isActive,
                                    shellOverrides = shellOverrides,
                                    viewModel = viewModel,
                                    onPlay = { viewModel.loadGame(game) },
                                    onAttachRom = { onPickRomForGame(game, false) }
                                )
                            }
                        }
                    }
                }
            } else if ((selectedCategory == GameCategory.TAMAGOTCHI || selectedCategory == GameCategory.DIGIMON) && query.isBlank()) {
                val families = groupTamaFamilies(filteredGames)
                val rows = families.chunked(circleColumns)
                items(rows, key = { row -> "circle_only_row_" + row.joinToString("_") { it.groupId } }) { rowFamilies ->
                    ExpressiveDeviceBubbleRow(
                        rowFamilies = rowFamilies,
                        columns = circleColumns,
                        isLargeScreen = isLargeScreen,
                        expandedGroupId = expandedTamaGroupId,
                        activeGameId = activeGameId,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        onToggleExpand = { gid ->
                            expandedTamaGroupId = if (expandedTamaGroupId == gid) null else gid
                        },
                        onPlay = { viewModel.loadGame(it) },
                        onAttachRom = { onPickRomForGame(it, false) },
                        onStartNewTama = { handleStartNewTama(it) },
                        onDeleteSession = { viewModel.deleteCustomTamaSession(it) }
                    )
                }
            } else {
                // Flat search or category-filtered view
                items(filteredGames, key = { it.id + "_" + it.fileName }) { game ->
                    val isActive = activeGameId == game.id
                    GameLibraryCard(
                        game = game,
                        isActive = isActive,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        onPlay = { viewModel.loadGame(game) },
                        onAttachRom = { onPickRomForGame(game, false) }
                    )
                }
            }
        }
    }

    // "+ Start New Tama" multi-session creation dialog
    newSessionDialogFamily?.let { family ->
        val builtins = remember(family) { family.entries.filter { !it.isCustomSession } }
        var selectedBase by remember(family) {
            mutableStateOf(builtins.firstOrNull { it.isPlayable } ?: builtins.firstOrNull() ?: family.entries.first())
        }
        var customName by remember(family) { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { newSessionDialogFamily = null },
            shape = RoundedCornerShape(32.dp),
            title = { Text("Start New ${family.title}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Create an independent co-current session with its own save, shell, and LCD colors.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("Edition / Language", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        builtins.forEach { variant ->
                            FilterChip(
                                selected = selectedBase.id == variant.id,
                                onClick = { selectedBase = variant },
                                shape = CircleShape,
                                label = { Text(variant.variantLabel ?: variant.displayName, maxLines = 1) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Session Name (optional)") },
                        placeholder = { Text("e.g. ${selectedBase.variantLabel ?: "Tama"} #2") }
                    )
                }
            },
            confirmButton = {
                Button(
                    shape = CircleShape,
                    onClick = {
                        viewModel.startNewTamaSession(selectedBase, customName.ifBlank { null })
                        expandedTamaGroupId = family.groupId
                        newSessionDialogFamily = null
                    }
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Start New Tama")
                }
            },
            dismissButton = {
                TextButton(onClick = { newSessionDialogFamily = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Google M3 Expressive "Your Mix" inspired device selector row:
 * Unselected handhelds appear as smaller circular SVG preview bubbles; tapping any circle
 * dynamically expands it with spring physics into an organic expressive hero capsule revealing
 * all editions, custom sessions, ROM attachment, and "+ Start New Tama" controls.
 */
@Composable
private fun ExpressiveDeviceBubbleRow(
    rowFamilies: List<TamaModelFamily>,
    columns: Int,
    isLargeScreen: Boolean,
    expandedGroupId: String?,
    activeGameId: String?,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onToggleExpand: (String) -> Unit,
    onPlay: (BrickGameEntry) -> Unit,
    onAttachRom: (BrickGameEntry) -> Unit,
    onStartNewTama: (TamaModelFamily) -> Unit,
    onDeleteSession: (String) -> Unit
) {
    val expandedFamily = rowFamilies.firstOrNull { it.groupId == expandedGroupId }
    val siblingFamilies = if (expandedFamily != null) {
        rowFamilies.filter { it.groupId != expandedFamily.groupId }
    } else {
        rowFamilies
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (expandedFamily != null) {
            ExpandedExpressiveHeroCapsule(
                family = expandedFamily,
                isLargeScreen = isLargeScreen,
                activeGameId = activeGameId,
                shellOverrides = shellOverrides,
                viewModel = viewModel,
                onCollapse = { onToggleExpand(expandedFamily.groupId) },
                onPlay = onPlay,
                onAttachRom = onAttachRom,
                onStartNewTama = { onStartNewTama(expandedFamily) },
                onDeleteSession = onDeleteSession
            )
        }

        if (siblingFamilies.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                siblingFamilies.forEach { family ->
                    ExpressiveDeviceCircleBubble(
                        family = family,
                        activeGameId = activeGameId,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        onClick = { onToggleExpand(family.groupId) },
                        modifier = Modifier.weight(1f)
                    )
                }
                val emptySlots = columns - siblingFamilies.size
                repeat(emptySlots.coerceAtLeast(0)) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ExpressiveDeviceCircleBubble(
    family: TamaModelFamily,
    activeGameId: String?,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val hasActive = family.entries.any { it.id == activeGameId }
    val readyCount = family.entries.count { it.isPlayable }
    val previewEntry = remember(family, activeGameId) {
        family.entries.firstOrNull { it.id == activeGameId }
            ?: family.entries.firstOrNull { it.isPlayable }
            ?: family.entries.first()
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .aspectRatio(1f),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = CircleShape,
                color = if (hasActive) {
                    cs.primaryContainer.copy(alpha = 0.82f)
                } else if (readyCount > 0) {
                    cs.surfaceContainerHigh
                } else {
                    cs.surfaceContainerLow
                },
                border = when {
                    hasActive -> BorderStroke(2.5.dp, cs.primary)
                    readyCount > 0 -> BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f))
                    else -> BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.22f))
                },
                shadowElevation = if (hasActive) 6.dp else 2.dp,
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colors = if (hasActive) {
                                    listOf(cs.primaryContainer, cs.secondaryContainer.copy(alpha = 0.7f))
                                } else {
                                    listOf(cs.surfaceContainerHighest.copy(alpha = 0.7f), Color.Transparent)
                                }
                            )
                        )
                        .padding(11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    DeviceSvgThumbnail(
                        entry = previewEntry,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        width = 74.dp,
                        height = 82.dp
                    )
                }
            }

            if (hasActive) {
                Surface(
                    shape = CircleShape,
                    color = cs.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp)
                ) {
                    Text(
                        text = "LIVE",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                        color = cs.onPrimary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            } else if (readyCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = cs.primaryContainer,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(2.dp)
                ) {
                    Text(
                        text = if (family.entries.size > 1) "$readyCount" else "✓",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        Text(
            text = family.title.removePrefix("Tamagotchi ").ifBlank { family.title },
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (hasActive) FontWeight.ExtraBold else FontWeight.Bold
            ),
            color = if (hasActive) cs.primary else cs.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ExpandedExpressiveHeroCapsule(
    family: TamaModelFamily,
    isLargeScreen: Boolean,
    activeGameId: String?,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onCollapse: () -> Unit,
    onPlay: (BrickGameEntry) -> Unit,
    onAttachRom: (BrickGameEntry) -> Unit,
    onStartNewTama: () -> Unit,
    onDeleteSession: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val hasActive = family.entries.any { it.id == activeGameId }
    val readyCount = family.entries.count { it.isPlayable }
    val customCount = family.entries.count { it.isCustomSession }
    val editionCount = family.entries.size - customCount
    val headerEntry = remember(family, activeGameId) {
        family.entries.firstOrNull { it.id == activeGameId }
            ?: family.entries.firstOrNull { it.isPlayable }
            ?: family.entries.first()
    }

    var revealed by remember(family.groupId) { mutableStateOf(false) }
    LaunchedEffect(family.groupId) { revealed = true }

    // Sculpted asymmetric organic capsule echoing Google's M3 Expressive "Your Mix" centerpiece!
    val organicShape = RoundedCornerShape(
        topStart = 44.dp,
        topEnd = 22.dp,
        bottomStart = 22.dp,
        bottomEnd = 44.dp
    )

    ElevatedCard(
        shape = organicShape,
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (hasActive) {
                cs.secondaryContainer.copy(alpha = 0.62f)
            } else {
                cs.surfaceContainerLow
            }
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 7.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            color = Color.Transparent,
            shape = organicShape,
            border = BorderStroke(1.8.dp, if (hasActive) cs.primary else cs.primary.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Organic Hero Header (tap to collapse back into a circle)
                Surface(
                    onClick = onCollapse,
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = cs.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.size(86.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(8.dp)) {
                                DeviceSvgThumbnail(
                                    entry = headerEntry,
                                    shellOverrides = shellOverrides,
                                    viewModel = viewModel,
                                    width = 68.dp,
                                    height = 74.dp
                                )
                            }
                        }

                        Spacer(Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = family.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (hasActive) {
                                    Surface(shape = CircleShape, color = cs.primary) {
                                        Text(
                                            text = "LIVE",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                                            color = cs.onPrimary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(6.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (family.releaseYear.isNotBlank()) {
                                    Surface(shape = CircleShape, color = cs.secondaryContainer) {
                                        Text(
                                            text = family.releaseYear,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = cs.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                                Surface(shape = CircleShape, color = cs.surfaceContainerHighest) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Memory,
                                            contentDescription = null,
                                            modifier = Modifier.size(12.dp),
                                            tint = cs.primary
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(text = family.core, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }

                            Spacer(Modifier.height(4.dp))

                            val summaryText = buildString {
                                if (readyCount > 0) append("$readyCount ready") else append("Needs ROM")
                                if (editionCount > 1) append(" • $editionCount editions")
                                if (customCount > 0) append(" • +$customCount Tama")
                            }
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (readyCount > 0) cs.primary else cs.onSurfaceVariant
                            )
                        }

                        Surface(
                            shape = CircleShape,
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.ExpandLess,
                                    contentDescription = "Collapse ${family.title}",
                                    tint = cs.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = revealed,
                    enter = expandVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) + fadeIn() + scaleIn(initialScale = 0.96f),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 18.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val variantRows = if (isLargeScreen && family.entries.size > 1) {
                                family.entries.chunked(2)
                            } else {
                                family.entries.map { listOf(it) }
                            }

                            variantRows.forEach { rowEntries ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowEntries.forEach { variant ->
                                        EditionOptionRowCard(
                                            variant = variant,
                                            isVariantActive = variant.id == activeGameId,
                                            shellOverrides = shellOverrides,
                                            viewModel = viewModel,
                                            onPlay = { onPlay(variant) },
                                            onAttachRom = { onAttachRom(variant) },
                                            onDeleteSession = { onDeleteSession(variant.id) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (isLargeScreen && family.entries.size > 1 && rowEntries.size == 1) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }

                            Spacer(Modifier.height(2.dp))

                            // Full-width pill "+ Start New Tama" button
                            FilledTonalButton(
                                onClick = onStartNewTama,
                                modifier = Modifier.fillMaxWidth(),
                                shape = CircleShape
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Start New Tama")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditionOptionRowCard(
    variant: BrickGameEntry,
    isVariantActive: Boolean,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onPlay: () -> Unit,
    onAttachRom: () -> Unit,
    onDeleteSession: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = { if (variant.isPlayable) onPlay() else onAttachRom() },
        shape = RoundedCornerShape(24.dp),
        color = if (isVariantActive) {
            cs.primaryContainer.copy(alpha = 0.78f)
        } else {
            cs.surfaceContainerHigh.copy(alpha = 0.85f)
        },
        border = if (isVariantActive) BorderStroke(1.5.dp, cs.primary) else null,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = cs.surface.copy(alpha = 0.72f),
                modifier = Modifier.size(54.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(4.dp)) {
                    DeviceSvgThumbnail(
                        entry = variant,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        width = 44.dp,
                        height = 48.dp
                    )
                }
            }

            Spacer(Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = variant.variantLabel ?: variant.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = if (isVariantActive) FontWeight.ExtraBold else FontWeight.SemiBold
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (variant.isCustomSession) {
                        Surface(shape = CircleShape, color = cs.tertiaryContainer) {
                            Text(
                                text = "Session",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                Text(
                    text = when {
                        isVariantActive -> "Playing now"
                        variant.isPlayable -> "Ready • Save isolated"
                        else -> "Needs ROM (.bin)"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (variant.isPlayable) cs.primary else cs.onSurfaceVariant
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (variant.isCustomSession) {
                    IconButton(
                        onClick = onDeleteSession,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete session",
                            tint = cs.error,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (variant.isPlayable) {
                    if (variant.romPathRaw != null) {
                        IconButton(
                            onClick = onAttachRom,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.UploadFile,
                                contentDescription = "Change ROM",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onPlay,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Play", style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    OutlinedButton(
                        onClick = onAttachRom,
                        shape = CircleShape,
                        border = BorderStroke(1.2.dp, cs.tertiary),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("ROM", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceSvgThumbnail(
    entry: BrickGameEntry,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier
) {
    val spec = remember(entry.id, entry.defaultShellAssetOverride, entry.facePathRaw, shellOverrides[entry.id]) {
        viewModel.resolveSvgPreviewSpec(entry)
    }
    val maxW = (width.value * 2.5f).toInt().coerceIn(96, 260)
    val maxH = (height.value * 2.5f).toInt().coerceIn(96, 300)
    val cacheKey = "$spec@${maxW}x${maxH}"

    var bitmap by remember(cacheKey) { mutableStateOf<ImageBitmap?>(SvgThumbnailCache.peek(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (bitmap == null && spec.isNotBlank()) {
            bitmap = SvgThumbnailCache.getOrRender(
                spec = spec,
                maxWidthPx = maxW,
                maxHeightPx = maxH,
                xmlProvider = { viewModel.readSvgPreviewXml(spec) }
            )
        }
    }

    Box(
        modifier = modifier.size(width = width, height = height),
        contentAlignment = Alignment.Center
    ) {
        val img = bitmap
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = entry.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier
                    .size(width * 0.72f, height * 0.78f)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun LibraryGroupHeader(
    title: String,
    subtitle: String,
    expanded: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (highlighted) {
            cs.secondaryContainer.copy(alpha = 0.62f)
        } else {
            cs.surfaceContainerHigh
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                    color = if (highlighted) cs.onSecondaryContainer else cs.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = cs.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun GameLibraryCard(
    game: BrickGameEntry,
    isActive: Boolean,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onPlay: () -> Unit,
    onAttachRom: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    ElevatedCard(
        onClick = { if (game.isPlayable) onPlay() else onAttachRom() },
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (isActive) cs.secondaryContainer.copy(alpha = 0.65f) else cs.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = cs.surfaceContainerHigh,
                modifier = Modifier.size(58.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(5.dp)) {
                    DeviceSvgThumbnail(
                        entry = game,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        width = 46.dp,
                        height = 50.dp
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = game.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActive) {
                        Surface(shape = CircleShape, color = cs.primary) {
                            Text(
                                text = "LIVE",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Black),
                                color = cs.onPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (game.releaseYear.isNotBlank()) {
                        Surface(shape = CircleShape, color = cs.secondaryContainer) {
                            Text(
                                text = game.releaseYear,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Surface(shape = CircleShape, color = cs.surfaceContainerHighest) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                                tint = cs.primary
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(text = game.core, style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = if (game.isPlayable) {
                            cs.primaryContainer.copy(alpha = 0.7f)
                        } else {
                            cs.tertiaryContainer.copy(alpha = 0.7f)
                        }
                    ) {
                        Text(
                            text = if (game.isPlayable) "Ready" else "Needs ROM",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (game.isPlayable) cs.onPrimaryContainer else cs.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                if (game.credits.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = game.credits,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            if (game.isPlayable) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (game.romPathRaw != null) {
                        IconButton(onClick = onAttachRom) {
                            Icon(
                                imageVector = Icons.Rounded.UploadFile,
                                contentDescription = "Change ROM file for ${game.displayName}",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onPlay,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play")
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onAttachRom,
                    shape = CircleShape,
                    border = BorderStroke(1.5.dp, cs.tertiary),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("ROM")
                }
            }
        }
    }
}
