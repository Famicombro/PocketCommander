package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors
import com.famicombro.pocketcommander.ui.theme.LocalImportedTheme

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.ReadMode
import com.famicombro.pocketcommander.filesystem.formatFileSize
import com.famicombro.pocketcommander.model.FileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

internal val PanelId.shortName: Int
    get() = if (this == PanelId.FIRST) R.string.panel_blue else R.string.panel_red

@Composable
internal fun panelColor(id: PanelId): Color =
    if (id == PanelId.FIRST) pocketColors.firstPanel else pocketColors.secondPanel

@Composable
internal fun FilePanel(
    view: PanelView = PanelView(),
    frozen: Boolean = false,
    onGrid: (GridRows?) -> Unit = {},
    id: PanelId,
    state: PanelState,
    cursor: State<String?>,
    pageTarget: () -> PanelPageTarget?,
    active: Boolean,
    dual: Boolean,
    panelSwitch: State<Float>,
    inputBlocked: Boolean,
    cursorVisible: Boolean,
    selectionEnabled: Boolean = true,
    practice: Boolean = false,
    showDates: Boolean,
    entries: List<PanelEntry>,
    volumes: List<SharedVolume>,
    volumeStatus: ReadStatus,
    legacyUnavailable: Boolean,
    onAccess: (() -> Unit)? = null,
    onActivate: () -> Unit,
    onOpen: (PanelEntry) -> Unit,
    onToggleSelection: (PanelEntry.File) -> Unit,
    onContext: (PanelEntry.File) -> Unit,
    onKeepCursorVisible: (expected: String?, replacement: String, request: Long) -> Unit,
    onUserScroll: () -> Unit,
    onVisibleCount: (Long, Int) -> Unit,
    onCursorPresentation: (Long, ((String) -> Boolean)?) -> Unit,
    initialPosition: () -> ListPosition?,
    onPosition: (BrowserLocation, Long, ListPosition, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var width by remember(id) { mutableStateOf(0) }
    val location = state.location
    val displayLocation = if (practice && location is BrowserLocation.Private) {
        location.copy(segments = location.segments.map { segment ->
            PracticeFolder.entries.find { it.name == segment }?.let { stringResource(it.title) } ?: segment
        })
    } else location
    val isVolumes = location == BrowserLocation.Volumes
    val status = if (isVolumes) volumeStatus else state.status
    val openNow = rememberUpdatedState(onOpen)
    val toggleNow = rememberUpdatedState(onToggleSelection)
    val contextNow = rememberUpdatedState(onContext)
    val open = remember { { entry: PanelEntry -> openNow.value(entry) } }
    val toggle = remember { { entry: PanelEntry.File -> toggleNow.value(entry) } }
    val context = remember { { entry: PanelEntry.File -> contextNow.value(entry) } }
    Column(
        modifier.fillMaxHeight().pocketEnter(PocketMotion.Screen, location == BrowserLocation.Home, animateInitial = false)
            .filePanelOutline(id, active, dual, panelSwitch)
            .then(if (dual) Modifier else Modifier.pocketPanelSlide(id, panelSwitch))
            .padding(6.dp).onSizeChanged { width = it.width }
    ) {
        val heading = if (selectionEnabled && status == ReadStatus.READY && state.selectedIds.isNotEmpty()) {
            key(id, location) {
                val lookup = remember(entries) { entries::fileById }
                panelSelectionLabel(state.files, state.selectedIds, lookup)
            }
        } else locationLabel(displayLocation)
        PanelHeader(id, heading, Modifier.fillMaxWidth().clickable(onClick = onActivate))

        when (status) {
            ReadStatus.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
            ReadStatus.NO_ACCESS -> Text(stringResource(when {
                location is BrowserLocation.Adb -> R.string.adb_inaccessible
                location is BrowserLocation.Shared || location is BrowserLocation.Saf -> R.string.extended_hint
                legacyUnavailable && isVolumes -> R.string.legacy_storage_unavailable
                isVolumes -> R.string.shared_storage_permission_required
                else -> R.string.browser_directory_no_access
            }), modifier = if (onAccess != null && !inputBlocked) Modifier.clickable(onClick = onAccess)
                .padding(8.dp) else Modifier)
            ReadStatus.UNAVAILABLE -> Text(stringResource(
                if (location is BrowserLocation.Shared) R.string.shared_volume_unavailable
                else R.string.browser_directory_unavailable
            ))
            ReadStatus.ERROR -> Text(stringResource(
                when {
                    isVolumes -> R.string.storage_discovery_error
                    location is BrowserLocation.Shared || location is BrowserLocation.Saf -> R.string.extended_error
                    location is BrowserLocation.Adb -> R.string.adb_inaccessible
                    location is BrowserLocation.Archive -> R.string.browser_archive_read_error
                    else -> R.string.browser_read_error
                }
            ), modifier = if (onAccess != null && !inputBlocked) Modifier.clickable(onClick = onAccess)
                .padding(8.dp) else Modifier)
            ReadStatus.READY -> Unit
        }
        if (status != ReadStatus.READY || location == null) {
            if (location?.parent() != null) {
                val reportCursorPresentation by rememberUpdatedState(onCursorPresentation)
                val activeNow by rememberUpdatedState(active)
                DisposableEffect(state.request) {
                    reportCursorPresentation(state.request) { key -> activeNow && key == PanelEntry.Parent.id }
                    onDispose { reportCursorPresentation(state.request, null) }
                }
                BrowserRow("..", true) { onOpen(PanelEntry.Parent) }
            }
            return
        }

        val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val previews = remember(location, view.previews) {
            if (view.previews == 0) null else when (location) {
                is BrowserLocation.Shared -> PreviewSource(view.previews, location.volume.root)
                is BrowserLocation.Private -> PreviewSource(view.previews, app.filesDir)
                is BrowserLocation.Saf -> PreviewSource(view.previews, null)
                else -> null
            }
        }
        val tiled = view.grid && !isVolumes && location != BrowserLocation.Home && entries.isNotEmpty()
        val density = LocalDensity.current.density

        val columns = if (tiled) view.size.columns(width, density) else 0
        val grid = remember(entries, state.groups, columns) {
            if (!tiled) null else GridRows(entries.size, columns, state.groups?.let { groups ->
                { i: Int ->
                    val current = entries[i] as? PanelEntry.File
                    val previous = entries.getOrNull(i - 1) as? PanelEntry.File
                    current != null && groups.header(current.item.resource.id, previous?.item?.resource?.id) != null
                }
            })
        }
        val reportGrid by rememberUpdatedState(onGrid)
        DisposableEffect(grid, id) {
            reportGrid(grid)
            onDispose { reportGrid(null) }
        }
        WithPanelCursor(location, state.request, cursor, frozen) { cursorId ->
            val position = remember { initialPosition() }
            val restoredIndex = remember(entries) { entries.cursorIndex(position?.firstVisibleId) }
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = (grid?.row(restoredIndex) ?: restoredIndex).coerceAtLeast(0),
                initialFirstVisibleItemScrollOffset = if (restoredIndex >= 0) position?.offset ?: 0 else 0
            )
            val activeNow by rememberUpdatedState(active && !inputBlocked && !frozen)
            LaunchedEffect(inputBlocked, frozen) { if (inputBlocked || frozen) listState.stopScroll() }
            val cursorNow by rememberUpdatedState(cursorId)
            val keepCursorVisible by rememberUpdatedState(onKeepCursorVisible)
            val userScroll by rememberUpdatedState(onUserScroll)
            val reportPosition by rememberUpdatedState(onPosition)
            val reportVisibleCount by rememberUpdatedState(onVisibleCount)
            val groups = state.groups
            var touchAnchor by remember(groups, grid) { mutableStateOf<String?>(null) }
            val index = entries.cursorIndex(cursorId)
            val renderedCursor = if (index >= 0) index else restoredIndex.coerceAtLeast(0)
            val pageDirection = pageTarget()?.takeIf { it.cursor == cursorId }?.direction ?: 0
            val cursorRow = grid?.row(renderedCursor) ?: renderedCursor
            val navigation = rememberPocketListCursor(listState, cursorRow.takeIf { active && cursorVisible && entries.isNotEmpty() },
                grid = grid, cellIndex = renderedCursor,
                automatic = active && !frozen && !inputBlocked && index >= 0 && touchAnchor != cursorId,
                pageDirection = pageDirection,
                livePageTarget = {
                    if (!active || inputBlocked || !cursorVisible) null
                    else pageTarget()?.let { target ->
                        entries.cursorIndex(target.cursor).takeIf { it >= 0 }
                            ?.let { PageCursorTarget(it, target.direction) }
                    }
                })
            val reportCursorPresentation by rememberUpdatedState(onCursorPresentation)
            DisposableEffect(navigation, grid, entries) {
                reportCursorPresentation(state.request) { key ->
                    if (grid == null) navigation.canActivateKey(key)
                    else key == cursorNow && navigation.canActivate(grid.row(entries.cursorIndex(key)))
                }
                onDispose { reportCursorPresentation(state.request, null) }
            }
            val selectedIds = rememberUpdatedState(state.selectedIds)
            val marqueeAllowed = rememberUpdatedState(cursorVisible)
            val marqueeKey = remember(navigation, listState) {
                derivedStateOf(structuralEqualityPolicy()) {
                    if (marqueeAllowed.value && !listState.isScrollInProgress) navigation.presentedKey as? String else null
                }
            }
            LaunchedEffect(listState, entries, grid) {
                snapshotFlow {
                    val first = listState.firstVisibleItemIndex
                    val position = entries.getOrNull(grid?.start(first) ?: first)?.let {
                        ListPosition(it.id, listState.firstVisibleItemScrollOffset)
                    }
                    position to !listState.isScrollInProgress
                }.collect { (position, settled) ->
                    if (position != null) reportPosition(location, state.request, position, settled)
                }
            }
            LaunchedEffect(listState) {
                snapshotFlow {
                    val info = listState.layoutInfo
                    info.visibleItemsInfo.count {
                        it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset
                    }
                }.collect { reportVisibleCount(state.request, it) }
            }

            LaunchedEffect(active, inputBlocked, entries, cursorId) {
                if (touchAnchor != cursorId) touchAnchor = null
                if (active && !inputBlocked && index < 0) {
                    entries.getOrNull(renderedCursor)?.let { keepCursorVisible(cursorId, it.id, state.request) }
                }
            }

            LaunchedEffect(listState, entries, groups, grid) {
                var cursorAtDragStart: String? = null
                var trackingDrag = false
                listState.interactionSource.interactions.collectLatest { interaction ->
                    if (interaction is DragInteraction.Start) {
                        cursorAtDragStart = cursorNow
                        trackingDrag = true
                        userScroll()
                    }
                    if (trackingDrag && (interaction is DragInteraction.Stop || interaction is DragInteraction.Cancel)) {
                        trackingDrag = false
                        withFrameNanos { }
                        snapshotFlow { listState.isScrollInProgress }.first { !it }
                        if (!activeNow) return@collectLatest
                        val visible = listState.layoutInfo.visibleItemsInfo
                        val first = listState.firstVisibleItemIndex
                        val firstVisible = entries.getOrNull(grid?.start(first) ?: first)?.id
                        val current = cursorNow
                        val currentRow = grid?.row(entries.cursorIndex(current))
                        val anchor = cursorAfterTouchScroll(cursorAtDragStart, current, firstVisible,
                            visible.any { (if (grid == null) it.key == current else it.index == currentRow) &&
                                (groups == null || navigation.rowVisible(it)) })
                            ?: return@collectLatest
                        touchAnchor = anchor
                        keepCursorVisible(current, anchor, state.request)
                    }
                }
            }

            Box(Modifier.fillMaxWidth()
                .pocketScrollIndicator(listState, sideGutter = 4.dp)) {
                LazyColumn(
                    state = listState, userScrollEnabled = !frozen,
                    modifier = Modifier
                        .clipToBounds()
                        .pocketEdge(navigation, pocketColors.cursor, inset = if (grid == null) 0.dp else 2.dp)
                ) {
                    if (grid != null) {
                        items(grid.rows, key = { entries[grid.start(it)].id }) { line ->
                            val first = grid.start(line)
                            val head = entries[first]
                            val previous = entries.getOrNull(first - 1) as? PanelEntry.File
                            val file = head as? PanelEntry.File
                            FileGroupRow(if (file == null) null else groups, file?.item?.resource?.id.orEmpty(),
                                previous?.item?.resource?.id, head.id, navigation) {
                                Row(Modifier.fillMaxWidth()) {
                                    for (i in first until grid.start(line + 1)) {
                                        val entry = entries[i]
                                        GridCell(entry, previews, view.size, selectedIds.value, selectionEnabled,
                                            i == renderedCursor && navigation.accepts(line), !frozen, open, toggle, context,
                                            Modifier.weight(1f))
                                    }
                                    val spare = grid.columns - (grid.start(line + 1) - first)
                                    if (spare > 0) Box(Modifier.weight(spare.toFloat()))
                                }
                            }
                        }
                    } else itemsIndexed(entries, key = { _, entry -> entry.id }, contentType = { _, entry -> entry::class }) { rowIndex, entry ->
                        when (entry) {
                            PanelEntry.Parent -> BrowserRow("..", true) { open(entry) }
                            is PanelEntry.Volume -> {
                                val volume = entry.volume
                                val name = if (volume.primary) stringResource(R.string.primary_shared_storage) else volume.label
                                val label = if (volume.readOnly) stringResource(R.string.read_only_volume, name) else name
                                BrowserRow(label, true) { open(entry) }
                            }
                            is PanelEntry.HomeFolder -> {
                                Column {
                                    if (entry.groupStart) {
                                        if (entry != entries.firstOrNull()) HorizontalDivider(
                                            modifier = Modifier.padding(top = 8.dp),
                                            color = pocketColors.divider
                                        )
                                        Text(stringResource(entry.entry.group.title),
                                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .onSizeChanged { navigation.setHighlightHeight(entry.id, it.height) }
                                            .clickable { open(entry) }.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(painterResource(entry.entry.icon), contentDescription = null,
                                            modifier = Modifier.padding(end = 10.dp))
                                        Column {
                                            Text(entry.entry.name, style = MaterialTheme.typography.bodyMedium)
                                            entry.entry.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                        }
                                    }
                                }
                            }
                            is PanelEntry.File -> {
                                val previous = if (groups == null) null else
                                    (entries.getOrNull(rowIndex - 1) as? PanelEntry.File)?.item?.resource?.id
                                FileEntryRow(previews, entry, groups, previous, navigation, selectedIds, marqueeKey, showDates,
                                    selectionEnabled, open, toggle, context)
                            }
                        }
                    }
                    if (isVolumes && volumes.isEmpty()) {
                        item { BrowserRow(stringResource(R.string.no_shared_volumes)) }
                    } else if (!isVolumes && (if (location == BrowserLocation.Home) entries.isEmpty() else state.files.isEmpty())) {
                        item { BrowserRow(stringResource(R.string.browser_empty)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun WithPanelCursor(
    location: BrowserLocation, request: Long, cursor: State<String?>, frozen: Boolean, content: @Composable (String?) -> Unit
) {
    key(location, request) {
        var last by remember { mutableStateOf<String?>(null) }
        val current = if (frozen) last else cursor.value
        if (!frozen) androidx.compose.runtime.SideEffect { last = current }
        content(current)
    }
}

@Composable
private fun FileEntryRow(
    previews: PreviewSource?,
    entry: PanelEntry.File,
    groups: GroupIndex?,
    previous: String?,
    navigation: PocketListCursor,
    selectedIds: State<Set<String>>,
    marqueeKey: State<String?>,
    showDates: Boolean,
    selectionEnabled: Boolean,
    open: (PanelEntry) -> Unit,
    toggle: (PanelEntry.File) -> Unit,
    context: (PanelEntry.File) -> Unit
) {
    val file = entry.item
    val resourceId = file.resource.id
    val selected by remember(resourceId, selectedIds) {
        derivedStateOf(structuralEqualityPolicy()) { resourceId in selectedIds.value }
    }
    val marquee by remember(entry.id, marqueeKey) {
        derivedStateOf(structuralEqualityPolicy()) { marqueeKey.value == entry.id }
    }
    val locale = LocalConfiguration.current.locales[0]
    val details = remember(file.isDirectory, file.size, file.lastModified, showDates, locale) {
        fileRowDetails(file, showDates)
    }
    val extension = remember(file.name, file.isDirectory) { file.fileExtension() }
    FileGroupRow(groups, resourceId, previous, entry.id, navigation) {
        BrowserRow(file.name, file.isDirectory, details, extension, selected, marquee, showIcon = true,
            item = file, previews = previews,
            onToggleSelection = if (selectionEnabled) ({ toggle(entry) }) else null,
            onLongPress = if (selectionEnabled) ({ context(entry) }) else null
        ) { open(entry) }
    }
}

@Composable
internal fun PanelHeader(id: PanelId, title: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.titleSmall
    Row(modifier.padding(vertical = 4.dp)) {
        Text(stringResource(id.shortName), Modifier.alignByBaseline().padding(end = 8.dp),
            style = style, color = panelColor(id), maxLines = 1, softWrap = false)
        val motion = if (LocalWindowInfo.current.isWindowFocused) Modifier.basicMarquee(
            iterations = Int.MAX_VALUE, initialDelayMillis = 1_200,
            repeatDelayMillis = 1_800, velocity = 24.dp
        ) else Modifier
        Text(title, Modifier.weight(1f).alignByBaseline().clipToBounds().then(motion),
            style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun panelSelectionLabel(
    items: List<FileItem>, selectedIds: Set<String>, lookup: ((String) -> FileItem?)? = null
): String {
    // Keep the last complete label while the replacement is calculated. Leaving
    // selection mode disposes this state, and a newer request cancels the old one.
    val result = remember { mutableStateOf<SelectionSummary?>(null) }
    LaunchedEffect(items, selectedIds, lookup) {
        result.value = withContext(Dispatchers.Default) { summarizeSelection(items, selectedIds, lookup) }
    }
    val summary = result.value
    return if (summary == null) {
        stringResource(R.string.browser_selection_pending)
    } else {
        val files = pluralStringResource(R.plurals.browser_selected_files, summary.files, summary.files)
        val folders = pluralStringResource(R.plurals.browser_selected_folders, summary.folders, summary.folders)
        val bytes = summary.knownBytes
        val locale = LocalConfiguration.current.locales[0]
        val formatted = remember(bytes, locale) { bytes?.let(::formatFileSize) }
        val size = when {
            bytes == null || (summary.unknownFiles > 0 && summary.files == summary.unknownFiles) ->
                stringResource(R.string.browser_selection_unknown_size)
            summary.unknownFiles > 0 -> stringResource(R.string.browser_selection_partial_size, formatted.orEmpty())
            else -> formatted.orEmpty()
        }
        stringResource(R.string.browser_selection_details, files, folders, size)
    }
}

@Composable
internal fun locationLabel(location: BrowserLocation?): String = when (location) {
    null -> ""
    BrowserLocation.Home -> stringResource(R.string.home_title)
    BrowserLocation.Volumes -> stringResource(R.string.shared_storage)
    is BrowserLocation.Private -> {
        val root = stringResource(R.string.browser_private)
        remember(location, root) { (listOf(root) + location.segments).joinToString(" / ") }
    }
    is BrowserLocation.Adb -> remember(location) {
        val prefix = when (location.mode) {
            ReadMode.ADB -> "Shizuku · Android/"
            ReadMode.SHIZUKU_ROOT -> "Shizuku Root · /"
            ReadMode.SU -> "Root · /"
        }
        prefix + location.parts.joinToString("/")
    }
    is BrowserLocation.Archive -> remember(location) {
        (listOf(location.source.item.name) + location.segments).joinToString(" / ")
    }
    is BrowserLocation.Shared -> remember(location) {
        (listOf(location.volume.root.path) + location.segments).joinToString("/")
    }
    is BrowserLocation.Saf -> {
        val root = stringResource(R.string.browser_saf_root)
        remember(location, root) { (listOf(root) + location.folders.map { it.name }).joinToString(" / ") }
    }
}

@Composable
private fun BrowserRow(
    title: String,
    directory: Boolean = false,
    details: String? = null,
    extension: String? = null,
    selected: Boolean = false,
    marquee: Boolean = false,
    showIcon: Boolean = false,
    item: FileItem? = null,
    previews: PreviewSource? = null,
    onToggleSelection: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val row = Modifier.fillMaxWidth()
    Row(row, verticalAlignment = Alignment.CenterVertically) {
        if (onToggleSelection != null) {
            val label = stringResource(R.string.browser_select_item, title)
            Box(
                Modifier.size(48.dp)
                    .combinedClickable(onClick = onToggleSelection, onLongClick = onLongPress)
                    .semantics {
                        contentDescription = label
                        this.selected = selected
                    },
                contentAlignment = Alignment.Center
            ) {
                PanelIcon(item, previews, directory, selected, 20)
            }
        } else if (showIcon) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                PanelIcon(item, previews, directory, false, 20)
            }
        }
        val content = Modifier.weight(1f)
        Column(
            (if (onClick == null) content else content.combinedClickable(
                onClick = onClick, onLongClick = onLongPress
            )).padding(horizontal = 4.dp, vertical = if (details == null) 7.dp else 6.dp)
        ) {
            FileNameText(title, extension, marquee,
                if (directory) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
            if (details != null) {
                Text(details, style = MaterialTheme.typography.bodySmall,
                    color = pocketColors.secondaryText,
                    maxLines = LocalFontSize.current.detailLines, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun FileNameText(
    title: String, extension: String?, marquee: Boolean, style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier
) {
    val accent = pocketColors.extension
    val pinned = extension != null && extension.length <= 8
    val name = remember(title, extension, accent) {
        buildAnnotatedString {
            if (extension == null) append(title)
            else {
                append(title.dropLast(extension.length + 1))
                if (!pinned) withStyle(SpanStyle(color = accent)) { append(".$extension") }
            }
        }
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val animate = marquee && LocalWindowInfo.current.isWindowFocused
        val motion = if (animate) Modifier.basicMarquee(
            iterations = Int.MAX_VALUE, initialDelayMillis = 1_200,
            repeatDelayMillis = 1_800, velocity = 24.dp
        ) else Modifier
        val custom = LocalImportedTheme.current
        Text(name, Modifier.weight(1f, fill = false).clipToBounds().then(motion),
            color = custom?.pocket?.fileName ?: Color.Unspecified,
            style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        if (pinned) Text(remember(extension) { ".$extension" }, style = style, color = accent,
            maxLines = 1, softWrap = false)
    }
}

@Composable
private fun GridCell(
    entry: PanelEntry, previews: PreviewSource?, size: GridSize, selection: Set<String>, selectionEnabled: Boolean,
    focused: Boolean, enabled: Boolean, open: (PanelEntry) -> Unit, toggle: (PanelEntry.File) -> Unit,
    context: (PanelEntry.File) -> Unit, modifier: Modifier
) {
    val file = entry as? PanelEntry.File
    val item = file?.item
    val name = item?.name ?: ".."
    val directory = item?.isDirectory ?: true
    val selected = item?.resource?.id in selection
    val longClick: (() -> Unit)? = if (file != null && selectionEnabled) ({ context(file) }) else null
    Column(modifier.padding(2.dp)
        .combinedClickable(enabled = enabled, onLongClick = longClick, onClick = { open(entry) }).padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val icon = Modifier.size((size.iconDp + 12).coerceAtLeast(48).dp)
        val label = stringResource(R.string.browser_select_item, name)
        Box(if (file != null && selectionEnabled) icon.combinedClickable(enabled = enabled,
            onClick = { toggle(file) }, onLongClick = longClick
        ).semantics { contentDescription = label; this.selected = selected } else icon,
            contentAlignment = Alignment.Center) {
            when {
                selected -> EntryIcon(directory, true, size.iconDp)
                directory -> GridFolderIcon(size.iconDp, focused, entry == PanelEntry.Parent)
                else -> PanelIcon(item, previews, false, false, size.iconDp) {
                    GridDocumentIcon(requireNotNull(item), focused, size.iconDp)
                }
            }
        }
        val canScroll = enabled && focused && LocalWindowInfo.current.isWindowFocused
        var scrolling by remember(name, canScroll) { mutableStateOf(false) }
        if (canScroll) LaunchedEffect(name) {
            kotlinx.coroutines.delay(1200)
            scrolling = true
        }
        Text(name, if (scrolling)
            Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 0) else Modifier,
            style = if (directory) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = if (scrolling) TextOverflow.Clip else TextOverflow.Ellipsis)
    }
}

@Composable
private fun GridFolderIcon(iconDp: Int, focused: Boolean, parent: Boolean) {
    val palette = pocketColors
    val scheme = MaterialTheme.colorScheme
    val background = if (focused) palette.cursor else scheme.surface
    val ink = if (focused) palette.onCursor else scheme.onSurface
    val accent = lerp(scheme.primary, palette.fileIcon, 0.22f)
    Box(Modifier.size(iconDp.dp).drawWithCache {
        val bg = background.luminance()
        val fg = accent.luminance()
        val color = if ((maxOf(bg, fg) + 0.05f) / (minOf(bg, fg) + 0.05f) >= 3f) accent else ink
        val unit = size.minDimension / 48f
        val back = Path().apply {
            moveTo(3f, 35f)
            lineTo(3f, 11f)
            quadraticTo(3f, 7f, 7f, 7f)
            lineTo(18f, 7f)
            cubicTo(21f, 7f, 22f, 12f, 25f, 12f)
            lineTo(41f, 12f)
            quadraticTo(45f, 12f, 45f, 16f)
            lineTo(45f, 35f)
            close()
        }
        val front = Path().apply {
            moveTo(2f, 21f)
            quadraticTo(1.7f, 17f, 6f, 17f)
            lineTo(42f, 17f)
            quadraticTo(46.3f, 17f, 46f, 21f)
            lineTo(44.5f, 37f)
            quadraticTo(44f, 41f, 40f, 41f)
            lineTo(8f, 41f)
            quadraticTo(4f, 41f, 3.5f, 37f)
            close()
        }
        val shade = lerp(color, background, 0.24f)
        val arrow = if (parent) Path().apply {
            moveTo(24f, 19f)
            lineTo(34f, 29f)
            lineTo(31f, 32f)
            lineTo(26f, 27f)
            lineTo(26f, 38f)
            lineTo(22f, 38f)
            lineTo(22f, 27f)
            lineTo(17f, 32f)
            lineTo(14f, 29f)
            close()
        } else null
        val face = Brush.verticalGradient(listOf(lerp(color, scheme.surface, 0.1f), color), 17f, 41f)
        onDrawBehind {
            withTransform({ scale(unit, unit, androidx.compose.ui.geometry.Offset.Zero) }) {
                drawPath(back, shade)
                drawPath(front, face)
                if (arrow != null) drawPath(arrow, symbolInk(color))
            }
        }
    })
}

@Composable
internal fun EntryIcon(directory: Boolean, selected: Boolean, iconDp: Int = 20) {
    val ink = if (selected) pocketColors.selection else pocketColors.fileIcon
    Box(Modifier.size(iconDp.dp).drawWithCache {
        val w = size.width
        val h = size.height
        val outline = Path().apply {
            when {
                selected -> {
                    moveTo(w * 0.15f, h * 0.52f)
                    lineTo(w * 0.40f, h * 0.76f)
                    lineTo(w * 0.86f, h * 0.24f)
                }
                directory -> {
                    moveTo(w * 0.09f, h * 0.24f)
                    lineTo(w * 0.41f, h * 0.24f)
                    lineTo(w * 0.51f, h * 0.37f)
                    lineTo(w * 0.91f, h * 0.37f)
                    lineTo(w * 0.91f, h * 0.80f)
                    lineTo(w * 0.09f, h * 0.80f)
                    close()
                }
                else -> {
                    moveTo(w * 0.24f, h * 0.12f)
                    lineTo(w * 0.61f, h * 0.12f)
                    lineTo(w * 0.79f, h * 0.32f)
                    lineTo(w * 0.79f, h * 0.88f)
                    lineTo(w * 0.24f, h * 0.88f)
                    close()
                    moveTo(w * 0.60f, h * 0.12f)
                    lineTo(w * 0.60f, h * 0.33f)
                    lineTo(w * 0.79f, h * 0.33f)
                }
            }
        }
        val stroke = Stroke((if (selected) 2.4.dp else 1.5.dp).toPx() * (iconDp / 20f).coerceAtMost(1.7f))
        onDrawBehind { drawPath(outline, ink, style = stroke) }
    })
}
