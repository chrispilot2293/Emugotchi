package com.brickemupy.android.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material.icons.rounded.FolderOpen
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.brickemupy.android.model.BrickGameEntry
import com.brickemupy.android.model.GameCategory
import com.brickemupy.android.renderer.SvgThumbnailCache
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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
    var newSessionDialogFamily by remember { mutableStateOf<TamaModelFamily?>(null) }
    var stateMenuGame by remember { mutableStateOf<BrickGameEntry?>(null) }
    var confirmClearStateGame by remember { mutableStateOf<BrickGameEntry?>(null) }
    var pendingBackupGame by remember { mutableStateOf<BrickGameEntry?>(null) }
    var pendingRestoreGame by remember { mutableStateOf<BrickGameEntry?>(null) }
    var romHistoryDialogGame by remember { mutableStateOf<BrickGameEntry?>(null) }

    val backupStateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val target = pendingBackupGame
        pendingBackupGame = null
        if (uri != null && target != null) {
            viewModel.backupSingleDeviceState(target, uri)
        }
    }

    val restoreStateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = pendingRestoreGame
        pendingRestoreGame = null
        if (uri != null && target != null) {
            viewModel.restoreSingleDeviceState(target, uri)
        }
    }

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

    // Currently stretch-expanded Tamagotchi device tile (null = all collapsed in grid)
    var expandedTamaGroupId by remember { mutableStateOf<String?>(null) }

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val tileColumns = if (screenWidthDp >= 600) 3 else 2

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

    fun handleStartNewTama(family: TamaModelFamily) {
        val builtins = family.entries.filter { !it.isCustomSession }
        if (builtins.size <= 1) {
            viewModel.startNewTamaSession(builtins.firstOrNull() ?: family.entries.first())
            expandedTamaGroupId = family.groupId
        } else {
            newSessionDialogFamily = family
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 14.dp,
            bottom = if (hasBottomFloatingNav) 104.dp else 20.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column {
                Text(
                    text = "Handheld Library",
                    style = MaterialTheme.typography.headlineMedium
                )
                Text(
                    text = "$playableCount ready to play • ${uiState.catalog.size} total entries",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // System Files Selector (Android SAF) Expressive Card
        item {
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                )
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.FolderShared,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "System Files & ROM Access",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Import .brick configs, .svg faceplates, or link a device folder with your ROMs (.bin / .srom).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenDocumentPicker,
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open File", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = onOpenFolderPicker,
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.large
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
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
                                    modifier = Modifier.size(32.dp)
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

        // Search Bar
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                singleLine = true,
                placeholder = { Text("Search Tamagotchi, editions, Digimon, or MCU cores…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                }
            )
        }

        // Expressive Filter Chips
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = onlyPlayable,
                        onClick = { onlyPlayable = !onlyPlayable },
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
                        label = { Text(cat.displayName) }
                    )
                }
            }
        }

        if (useGroupedSections) {
            groupedCategories.forEach { (category, gamesInGroup) ->
                val isExpanded = expandedGroups[category] ?: false
                val readyInGroup = gamesInGroup.count { it.isPlayable }
                val isTiledSection = category == GameCategory.TAMAGOTCHI || category == GameCategory.DIGIMON
                val tileFamilies = if (isTiledSection) groupTamaFamilies(gamesInGroup) else emptyList()
                val subtitle = when (category) {
                    GameCategory.TAMAGOTCHI -> "Tap any device tile to expand • ${tileFamilies.size} models • $readyInGroup ready"
                    GameCategory.DIGIMON -> "Tap any device tile to expand • ${tileFamilies.size} models • $readyInGroup ready"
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
                    if (isTiledSection) {
                        val rows = tileFamilies.chunked(tileColumns)
                        items(rows, key = { row -> "${category.name.lowercase()}_row_" + row.joinToString("_") { it.groupId } }) { rowFamilies ->
                            TamagotchiTileRow(
                                rowFamilies = rowFamilies,
                                tileColumns = tileColumns,
                                expandedGroupId = expandedTamaGroupId,
                                activeGameId = activeGameId,
                                shellOverrides = shellOverrides,
                                viewModel = viewModel,
                                onToggleExpand = { gid ->
                                    expandedTamaGroupId = if (expandedTamaGroupId == gid) null else gid
                                },
                                onPlay = { viewModel.loadGame(it) },
                                onAttachRom = { target ->
                                    val hist = uiState.prefs.romHistoryFor(target.id)
                                    if (hist.isNotEmpty()) {
                                        romHistoryDialogGame = target
                                    } else {
                                        onPickRomForGame(target, false)
                                    }
                                },
                                onStartNewTama = { handleStartNewTama(it) },
                                onDeleteSession = { viewModel.deleteCustomTamaSession(it) },
                                onLongPressDevice = { stateMenuGame = it }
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
                                onAttachRom = {
                                    val hist = uiState.prefs.romHistoryFor(game.id)
                                    if (hist.isNotEmpty()) {
                                        romHistoryDialogGame = game
                                    } else {
                                        onPickRomForGame(game, false)
                                    }
                                },
                                onLongPress = { stateMenuGame = game }
                            )
                        }
                    }
                }
            }
        } else if ((selectedCategory == GameCategory.TAMAGOTCHI || selectedCategory == GameCategory.DIGIMON) && query.isBlank()) {
            val tamaFamilies = groupTamaFamilies(filteredGames)
            val rows = tamaFamilies.chunked(tileColumns)
            items(rows, key = { row -> "tiled_only_row_" + row.joinToString("_") { it.groupId } }) { rowFamilies ->
                TamagotchiTileRow(
                    rowFamilies = rowFamilies,
                    tileColumns = tileColumns,
                    expandedGroupId = expandedTamaGroupId,
                    activeGameId = activeGameId,
                    shellOverrides = shellOverrides,
                    viewModel = viewModel,
                    onToggleExpand = { gid ->
                        expandedTamaGroupId = if (expandedTamaGroupId == gid) null else gid
                    },
                    onPlay = { viewModel.loadGame(it) },
                    onAttachRom = { target ->
                        val hist = uiState.prefs.romHistoryFor(target.id)
                        if (hist.isNotEmpty()) {
                            romHistoryDialogGame = target
                        } else {
                            onPickRomForGame(target, false)
                        }
                    },
                    onStartNewTama = { handleStartNewTama(it) },
                    onDeleteSession = { viewModel.deleteCustomTamaSession(it) },
                    onLongPressDevice = { stateMenuGame = it }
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
                    onAttachRom = {
                        val hist = uiState.prefs.romHistoryFor(game.id)
                        if (hist.isNotEmpty()) {
                            romHistoryDialogGame = game
                        } else {
                            onPickRomForGame(game, false)
                        }
                    },
                    onLongPress = { stateMenuGame = game }
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }

    // ROM Selector & History Dialog (1-tap revert to any previously loaded ROM, or browse new ROM file)
    romHistoryDialogGame?.let { targetGame ->
        val historyPaths = uiState.prefs.romHistoryFor(targetGame.id)
        val currentPath = uiState.prefs.romOverrides[targetGame.id]
        val dialogColors = MaterialTheme.colorScheme
        AlertDialog(
            onDismissRequest = { romHistoryDialogGame = null },
            title = { Text("Select ROM • ${targetGame.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            romHistoryDialogGame = null
                            onPickRomForGame(targetGame, false)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Browse New ROM File…")
                    }
                    if (historyPaths.isNotEmpty()) {
                        HorizontalDivider()
                        Text(
                            text = "ROM History (Tap to Switch / Revert)",
                            style = MaterialTheme.typography.labelLarge,
                            color = dialogColors.primary
                        )
                        historyPaths.forEach { path ->
                            val fileName = java.io.File(path).name
                            val isCurrent = path == currentPath
                            Surface(
                                onClick = {
                                    romHistoryDialogGame = null
                                    viewModel.selectHistoricalRom(targetGame, path)
                                },
                                shape = MaterialTheme.shapes.medium,
                                color = if (isCurrent) dialogColors.primaryContainer else dialogColors.surfaceContainerHigh,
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
                                        Text(
                                            text = fileName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (isCurrent) "Currently active" else "Tap to revert to this ROM",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isCurrent) dialogColors.primary else dialogColors.onSurfaceVariant
                                        )
                                    }
                                    if (isCurrent) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "Active",
                                            tint = dialogColors.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { romHistoryDialogGame = null }) {
                    Text("Close")
                }
            }
        )
    }

    // "+ Start New Tama" multi-session creation dialog (choose edition/variant + optional session name)
    newSessionDialogFamily?.let { family ->
        val builtins = remember(family) { family.entries.filter { !it.isCustomSession } }
        var selectedBase by remember(family) {
            mutableStateOf(builtins.firstOrNull { it.isPlayable } ?: builtins.firstOrNull() ?: family.entries.first())
        }
        var customName by remember(family) { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { newSessionDialogFamily = null },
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
                                label = { Text(variant.variantLabel ?: variant.displayName, maxLines = 1) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Session Name (optional)") },
                        placeholder = { Text("e.g. ${selectedBase.variantLabel ?: "Tama"} #2") }
                    )
                }
            },
            confirmButton = {
                Button(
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

    // Long-press Save State menu for any Library device edition or session
    stateMenuGame?.let { target ->
        val hasSave = remember(target.id, activeGameId) { viewModel.hasSavedStateFor(target.id) }
        AlertDialog(
            onDismissRequest = { stateMenuGame = null },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DeviceSvgThumbnail(
                        entry = target,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        width = 40.dp,
                        height = 46.dp
                    )
                    Column {
                        Text(
                            text = target.variantLabel ?: target.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (hasSave) "Saved state present" else "No saved state on disk yet",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(
                        onClick = {
                            val slug = (target.variantLabel ?: target.displayName)
                                .replace(Regex("[^A-Za-z0-9_-]+"), "_")
                                .trim('_')
                                .take(36)
                                .ifBlank { "device" }
                            val date = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.US)
                                .format(java.util.Date())
                            pendingBackupGame = target
                            stateMenuGame = null
                            backupStateLauncher.launch("${slug}_state_$date.zip")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Back Up Saved State")
                    }
                    FilledTonalButton(
                        onClick = {
                            pendingRestoreGame = target
                            stateMenuGame = null
                            restoreStateLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Restore Saved State")
                    }
                    OutlinedButton(
                        onClick = {
                            stateMenuGame = null
                            confirmClearStateGame = target
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Clear Saved State", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { stateMenuGame = null }) {
                    Text("Close")
                }
            }
        )
    }

    confirmClearStateGame?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmClearStateGame = null },
            title = { Text("Clear Saved State?") },
            text = {
                Text(
                    "Delete the saved state and flash/EEPROM save for \"${target.variantLabel ?: target.displayName}\"? Your ROM file will not be removed."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearSingleDeviceState(target)
                        confirmClearStateGame = null
                    }
                ) {
                    Text("Clear State")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearStateGame = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Renders one grid row of Tamagotchi device preview tiles.
 * When any tile in this row is tapped, that tile smoothly stretch-expands across the full width
 * with spring physics to reveal all editions and custom sessions (each with its exact SVG preview),
 * while any sibling tiles in the row smoothly tuck below it.
 */
@Composable
private fun TamagotchiTileRow(
    rowFamilies: List<TamaModelFamily>,
    tileColumns: Int,
    expandedGroupId: String?,
    activeGameId: String?,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onToggleExpand: (String) -> Unit,
    onPlay: (BrickGameEntry) -> Unit,
    onAttachRom: (BrickGameEntry) -> Unit,
    onStartNewTama: (TamaModelFamily) -> Unit,
    onDeleteSession: (String) -> Unit,
    onLongPressDevice: (BrickGameEntry) -> Unit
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
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (expandedFamily != null) {
            ExpandedTamagotchiTileCard(
                family = expandedFamily,
                activeGameId = activeGameId,
                shellOverrides = shellOverrides,
                viewModel = viewModel,
                onCollapse = { onToggleExpand(expandedFamily.groupId) },
                onPlay = onPlay,
                onAttachRom = onAttachRom,
                onStartNewTama = { onStartNewTama(expandedFamily) },
                onDeleteSession = onDeleteSession,
                onLongPressDevice = onLongPressDevice
            )
        }

        if (siblingFamilies.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                siblingFamilies.forEach { family ->
                    TamagotchiPreviewTile(
                        family = family,
                        activeGameId = activeGameId,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        onClick = { onToggleExpand(family.groupId) },
                        modifier = Modifier.weight(1f)
                    )
                }
                val emptySlots = tileColumns - siblingFamilies.size
                repeat(emptySlots.coerceAtLeast(0)) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TamagotchiPreviewTile(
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

    ElevatedCard(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (hasActive) {
                cs.secondaryContainer.copy(alpha = 0.72f)
            } else {
                cs.surfaceContainerLow
            }
        ),
        elevation = CardDefaults.elevatedCardElevation(
            defaultElevation = if (hasActive) 4.dp else 2.dp
        )
    ) {
        Surface(
            color = Color.Transparent,
            shape = RoundedCornerShape(24.dp),
            border = if (hasActive) BorderStroke(2.dp, cs.primary) else null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(118.dp),
                    contentAlignment = Alignment.Center
                ) {
                    DeviceSvgThumbnail(
                        entry = previewEntry,
                        shellOverrides = shellOverrides,
                        viewModel = viewModel,
                        width = 104.dp,
                        height = 116.dp
                    )
                    if (hasActive) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = cs.primary,
                            modifier = Modifier.align(Alignment.TopEnd)
                        ) {
                            Text(
                                text = "LIVE",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = cs.onPrimary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                Text(
                    text = family.title.removePrefix("Tamagotchi ").ifBlank { family.title },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(Modifier.height(4.dp))

                if (family.releaseYear.isNotBlank()) {
                    Text(
                        text = family.releaseYear,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.height(8.dp))

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (readyCount > 0) {
                        cs.primaryContainer.copy(alpha = 0.85f)
                    } else {
                        cs.surfaceContainerHighest
                    }
                ) {
                    val label = when {
                        readyCount > 0 && family.entries.size > 1 -> "$readyCount/${family.entries.size} ready"
                        readyCount > 0 -> "Ready"
                        family.entries.size > 1 -> "${family.entries.size} editions"
                        else -> "Needs ROM"
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (readyCount > 0) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExpandedTamagotchiTileCard(
    family: TamaModelFamily,
    activeGameId: String?,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onCollapse: () -> Unit,
    onPlay: (BrickGameEntry) -> Unit,
    onAttachRom: (BrickGameEntry) -> Unit,
    onStartNewTama: () -> Unit,
    onDeleteSession: (String) -> Unit,
    onLongPressDevice: (BrickGameEntry) -> Unit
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

    ElevatedCard(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (hasActive) {
                cs.secondaryContainer.copy(alpha = 0.62f)
            } else {
                cs.surfaceContainerLow
            }
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 5.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            color = Color.Transparent,
            shape = RoundedCornerShape(26.dp),
            border = BorderStroke(1.5.dp, if (hasActive) cs.primary else cs.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Expanded Hero Header (Tap to collapse back into tile)
                Surface(
                    onClick = onCollapse,
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DeviceSvgThumbnail(
                            entry = headerEntry,
                            shellOverrides = shellOverrides,
                            viewModel = viewModel,
                            width = 64.dp,
                            height = 72.dp
                        )

                        Spacer(Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = family.title,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (hasActive) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = cs.primary
                                    ) {
                                        Text(
                                            text = "PLAYING",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onPrimary,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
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
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = cs.secondaryContainer
                                    ) {
                                        Text(
                                            text = family.releaseYear,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = cs.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = cs.surfaceContainerHighest
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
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

                        Icon(
                            imageVector = Icons.Rounded.ExpandLess,
                            contentDescription = "Collapse ${family.title}",
                            tint = cs.onSurfaceVariant
                        )
                    }
                }

                AnimatedVisibility(
                    visible = revealed,
                    enter = expandVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            family.entries.forEach { variant ->
                                val isVariantActive = variant.id == activeGameId
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = if (isVariantActive) {
                                        cs.primaryContainer.copy(alpha = 0.78f)
                                    } else {
                                        cs.surfaceContainerHigh.copy(alpha = 0.82f)
                                    },
                                    border = if (isVariantActive) BorderStroke(1.5.dp, cs.primary) else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .combinedClickable(
                                            onClick = { if (variant.isPlayable) onPlay(variant) else onAttachRom(variant) },
                                            onLongClick = { onLongPressDevice(variant) }
                                        )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        // Exact edition/instance SVG preview
                                        DeviceSvgThumbnail(
                                            entry = variant,
                                            shellOverrides = shellOverrides,
                                            viewModel = viewModel,
                                            width = 48.dp,
                                            height = 56.dp
                                        )

                                        Spacer(Modifier.width(10.dp))

                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = variant.variantLabel ?: variant.displayName,
                                                    style = MaterialTheme.typography.titleSmall.copy(
                                                        fontWeight = if (isVariantActive) FontWeight.Bold else FontWeight.SemiBold
                                                    ),
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (variant.isCustomSession) {
                                                    Surface(
                                                        shape = RoundedCornerShape(50),
                                                        color = cs.tertiaryContainer
                                                    ) {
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
                                                    onClick = { onDeleteSession(variant.id) },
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
                                                        onClick = { onAttachRom(variant) },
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
                                                    onClick = { onPlay(variant) },
                                                    shape = MaterialTheme.shapes.medium,
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                                ) {
                                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(3.dp))
                                                    Text("Play", style = MaterialTheme.typography.labelLarge)
                                                }
                                            } else {
                                                OutlinedButton(
                                                    onClick = { onAttachRom(variant) },
                                                    shape = MaterialTheme.shapes.medium,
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

                            // "+ Start New Tama" button for co-current independent sessions of this model!
                            FilledTonalButton(
                                onClick = onStartNewTama,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp)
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
                    .clip(RoundedCornerShape(16.dp))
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
        shape = MaterialTheme.shapes.large,
        color = if (highlighted) {
            cs.secondaryContainer.copy(alpha = 0.55f)
        } else {
            cs.surfaceContainerHigh
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameLibraryCard(
    game: BrickGameEntry,
    isActive: Boolean,
    shellOverrides: Map<String, String>,
    viewModel: EmulatorViewModel,
    onPlay: () -> Unit,
    onAttachRom: () -> Unit,
    onLongPress: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    ElevatedCard(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (isActive) cs.secondaryContainer.copy(alpha = 0.65f) else cs.surfaceContainerLow
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .combinedClickable(
                onClick = { if (game.isPlayable) onPlay() else onAttachRom() },
                onLongClick = onLongPress
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DeviceSvgThumbnail(
                entry = game,
                shellOverrides = shellOverrides,
                viewModel = viewModel,
                width = 48.dp,
                height = 56.dp
            )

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
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = cs.primary
                        ) {
                            Text(
                                text = "PLAYING",
                                style = MaterialTheme.typography.labelMedium,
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
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = cs.secondaryContainer
                        ) {
                            Text(
                                text = game.releaseYear,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = cs.surfaceContainerHighest
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                                tint = cs.primary
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = game.core,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (game.isPlayable) {
                            cs.primaryContainer.copy(alpha = 0.7f)
                        } else {
                            cs.tertiaryContainer.copy(alpha = 0.7f)
                        }
                    ) {
                        Text(
                            text = if (game.isPlayable) "Ready" else "Needs ROM",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (game.isPlayable) cs.onPrimaryContainer else cs.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }

                if (game.credits.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = game.credits,
                        style = MaterialTheme.typography.bodyMedium,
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
                        shape = MaterialTheme.shapes.large,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play")
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onAttachRom,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.5.dp, cs.tertiary),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("ROM")
                }
            }
        }
    }
}
