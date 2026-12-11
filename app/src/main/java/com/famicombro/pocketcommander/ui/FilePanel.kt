package com.famicombro.pocketcommander.ui

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.formatFileSize
import com.famicombro.pocketcommander.model.FileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

internal fun panelColor(id: PanelId): Color =
    if (id == PanelId.FIRST) Color(0xFF2979D1) else Color(0xFFD7474D)

@Composable
internal fun FilePanel(
    id: PanelId,
    state: PanelState,
    active: Boolean,
    inputBlocked: Boolean,
    marqueeEnabled: Boolean,
    selectionEnabled: Boolean = true,
    showDates: Boolean,
    entries: List<PanelEntry>,
    volumes: List<SharedVolume>,
    volumeStatus: ReadStatus,
    legacyUnavailable: Boolean,
    onActivate: () -> Unit,
    onOpen: (PanelEntry) -> Unit,
    onToggleSelection: (PanelEntry.File) -> Unit,
    onContext: (PanelEntry.File) -> Unit,
    onKeepCursorVisible: (expected: String?, replacement: String, request: Long) -> Unit,
    onUserScroll: () -> Unit,
    onVisibleCount: (Long, Int) -> Unit,
    onCursorPresentation: (Long, (() -> String?)?) -> Unit,
    initialPosition: () -> ListPosition?,
    onPosition: (BrowserLocation, Long, ListPosition, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val location = state.location
    val isVolumes = location == BrowserLocation.Volumes
    val status = if (isVolumes) volumeStatus else state.status
    Column(
        modifier.fillMaxHeight()
            .border(if (active) 2.dp else 1.dp, panelColor(id))
            .padding(6.dp)
    ) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onActivate).padding(vertical = 4.dp)) {
            Text("№${id.number}  ", color = panelColor(id))
            Text(locationLabel(location), style = MaterialTheme.typography.titleSmall, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
        if (active && selectionEnabled && status == ReadStatus.READY && state.selectedIds.isNotEmpty()) {
            PanelSelectionDetails(state.files, state.selectedIds)
        }

        when (status) {
            ReadStatus.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
            ReadStatus.NO_ACCESS -> Text(stringResource(when {
                legacyUnavailable && isVolumes -> R.string.legacy_storage_unavailable
                isVolumes || location is BrowserLocation.Shared -> R.string.shared_storage_permission_required
                else -> R.string.browser_directory_no_access
            }))
            ReadStatus.UNAVAILABLE -> Text(stringResource(
                if (location is BrowserLocation.Shared) R.string.shared_volume_unavailable
                else R.string.browser_directory_unavailable
            ))
            ReadStatus.ERROR -> Text(stringResource(
                when {
                    isVolumes -> R.string.storage_discovery_error
                    location is BrowserLocation.Archive -> R.string.browser_archive_read_error
                    else -> R.string.browser_read_error
                }
            ))
            ReadStatus.READY -> Unit
        }
        if (status != ReadStatus.READY || location == null) {
            if (location?.parent() != null) {
                val reportCursorPresentation by rememberUpdatedState(onCursorPresentation)
                val activeNow by rememberUpdatedState(active)
                DisposableEffect(state.request) {
                    reportCursorPresentation(state.request) { PanelEntry.Parent.id.takeIf { activeNow } }
                    onDispose { reportCursorPresentation(state.request, null) }
                }
                BrowserRow("..", true) { onOpen(PanelEntry.Parent) }
            }
            return
        }

        key(location, state.request) {
            val position = remember { initialPosition() }
            val restoredIndex = remember(entries) { entries.cursorIndex(position?.firstVisibleId) }
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = restoredIndex.coerceAtLeast(0),
                initialFirstVisibleItemScrollOffset = if (restoredIndex >= 0) position?.offset ?: 0 else 0
            )
            val activeNow by rememberUpdatedState(active && !inputBlocked)
            LaunchedEffect(inputBlocked) { if (inputBlocked) listState.stopScroll() }
            val cursorNow by rememberUpdatedState(state.cursorId)
            val keepCursorVisible by rememberUpdatedState(onKeepCursorVisible)
            val userScroll by rememberUpdatedState(onUserScroll)
            val reportPosition by rememberUpdatedState(onPosition)
            val reportVisibleCount by rememberUpdatedState(onVisibleCount)
            var touchAnchor by remember { mutableStateOf<String?>(null) }
            val index = entries.cursorIndex(state.cursorId)
            val renderedCursor = if (index >= 0) index else restoredIndex.coerceAtLeast(0)
            val requestedHighlight by rememberUpdatedState(entries.getOrNull(renderedCursor)?.id.takeIf { active })
            val followCursor by rememberUpdatedState(active && !inputBlocked && index >= 0)
            var lastVisibleCursor by remember { mutableStateOf<String?>(null) }
            val highlightedId = remember(listState) {
                derivedStateOf {
                    val target = requestedHighlight
                    val previous = lastVisibleCursor
                    if (!followCursor || target == null || target == previous || previous == null) {
                        target
                    } else {
                        val layout = listState.layoutInfo
                        val row = layout.visibleItemsInfo.firstOrNull { it.key == target }
                        cursorHighlight(
                            target, previous,
                            requestedFits = row != null && cursorScrollAdjustment(
                                row.offset, row.size, layout.viewportStartOffset, layout.viewportEndOffset
                            ) == 0,
                            previousVisible = layout.visibleItemsInfo.any { it.key == previous }
                        )
                    }
                }
            }
            val reportCursorPresentation by rememberUpdatedState(onCursorPresentation)
            DisposableEffect(highlightedId) {
                reportCursorPresentation(state.request) { highlightedId.value }
                onDispose { reportCursorPresentation(state.request, null) }
            }
            LaunchedEffect(listState) {
                snapshotFlow {
                    val target = requestedHighlight ?: return@snapshotFlow null
                    val layout = listState.layoutInfo
                    val row = layout.visibleItemsInfo.firstOrNull { it.key == target } ?: return@snapshotFlow null
                    target.takeIf {
                        cursorScrollAdjustment(row.offset, row.size, layout.viewportStartOffset, layout.viewportEndOffset) == 0
                    }
                }.collect { if (it != null) lastVisibleCursor = it }
            }
            val selectedIds = rememberUpdatedState(state.selectedIds)
            val marqueeAllowed = rememberUpdatedState(marqueeEnabled)
            LaunchedEffect(listState, entries) {
                snapshotFlow {
                    val position = entries.getOrNull(listState.firstVisibleItemIndex)?.let {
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

            LaunchedEffect(active, inputBlocked, entries, state.cursorId) {
                if (!active || inputBlocked || entries.isEmpty()) return@LaunchedEffect
                val anchoredByTouch = touchAnchor == state.cursorId && touchAnchor != null
                touchAnchor = null
                if (anchoredByTouch) return@LaunchedEffect
                if (index < 0) {
                    entries.getOrNull(renderedCursor)?.let { keepCursorVisible(state.cursorId, it.id, state.request) }
                } else {
                    val target = entries[index].id
                    var viewport = snapshotFlow { listState.layoutInfo }
                        .first { it.visibleItemsInfo.isNotEmpty() }
                    var row = viewport.visibleItemsInfo.firstOrNull { it.key == target }
                    if (row == null) {
                        // Anchor at the target itself so the first layout after the move contains it.
                        val above = index < listState.firstVisibleItemIndex
                        val offset = cursorArrivalOffset(above, viewport.viewportEndOffset - viewport.viewportStartOffset,
                            viewport.visibleItemsInfo.last().size)
                        listState.scrollToItem(index, offset)
                        viewport = listState.layoutInfo
                        row = viewport.visibleItemsInfo.firstOrNull { it.key == target }
                    }
                    if (row != null) {
                        val adjustment = cursorScrollAdjustment(
                            row.offset, row.size, viewport.viewportStartOffset, viewport.viewportEndOffset
                        )
                        if (adjustment != 0) listState.scrollBy(adjustment.toFloat())
                    }
                }
            }

            LaunchedEffect(listState, entries) {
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
                        val firstVisible = entries.getOrNull(listState.firstVisibleItemIndex)?.id
                        val current = cursorNow
                        val anchor = cursorAfterTouchScroll(cursorAtDragStart, current, firstVisible,
                            visible.any { it.key == current })
                            ?: return@collectLatest
                        touchAnchor = anchor
                        keepCursorVisible(current, anchor, state.request)
                    }
                }
            }

            LazyColumn(state = listState) {
                items(entries, key = { it.id }, contentType = { it::class }) { entry ->
                    val cursor by remember(entry.id) { derivedStateOf { highlightedId.value == entry.id } }
                    when (entry) {
                        PanelEntry.Parent -> BrowserRow("..", true, cursor = cursor) { onOpen(entry) }
                        is PanelEntry.Volume -> {
                            val volume = entry.volume
                            val label = if (volume.readOnly) stringResource(R.string.read_only_volume, volume.label)
                            else volume.label
                            BrowserRow(label, true, cursor = cursor) { onOpen(entry) }
                        }
                        is PanelEntry.HomeFolder -> {
                            Column {
                                if (entry.groupStart) {
                                    if (entry != entries.firstOrNull()) HorizontalDivider(
                                        modifier = Modifier.padding(top = 8.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant
                                    )
                                    Text(stringResource(entry.entry.group.title),
                                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium)
                                }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(if (cursor) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                        .clickable { onOpen(entry) }.padding(horizontal = 8.dp, vertical = 6.dp),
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
                            val file = entry.item
                            val selected by remember(entry.id) { derivedStateOf { file.resource.id in selectedIds.value } }
                            val details = remember(file.size, file.lastModified, showDates) {
                                fileRowDetails(file.size, file.lastModified, showDates)
                            }
                            BrowserRow(
                                file.name, file.isDirectory, details, cursor,
                                selected = selected,
                                marquee = cursor && marqueeAllowed.value,
                                showIcon = true,
                                onToggleSelection = if (selectionEnabled) ({ onToggleSelection(entry) }) else null,
                                onLongPress = if (selectionEnabled) ({ onContext(entry) }) else null
                            ) { onOpen(entry) }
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

@Composable
private fun PanelSelectionDetails(items: List<FileItem>, selectedIds: Set<String>) {
    // Reset on a new selection so a completed calculation cannot label a newer selection.
    val result = remember(items, selectedIds) { mutableStateOf<SelectionSummary?>(null) }
    LaunchedEffect(result) {
        result.value = withContext(Dispatchers.Default) { summarizeSelection(items, selectedIds) }
    }
    val summary = result.value
    val label = if (summary == null) {
        stringResource(R.string.browser_selection_pending)
    } else {
        val files = pluralStringResource(R.plurals.browser_selected_files, summary.files, summary.files)
        val folders = pluralStringResource(R.plurals.browser_selected_folders, summary.folders, summary.folders)
        val bytes = summary.knownBytes
        val size = when {
            bytes == null || (summary.unknownFiles > 0 && summary.files == summary.unknownFiles) ->
                stringResource(R.string.browser_selection_unknown_size)
            summary.unknownFiles > 0 -> stringResource(R.string.browser_selection_partial_size, formatFileSize(bytes))
            else -> formatFileSize(bytes)
        }
        stringResource(R.string.browser_selection_details, files, folders, size)
    }
    Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun locationLabel(location: BrowserLocation?): String = when (location) {
    null -> ""
    BrowserLocation.Home -> stringResource(R.string.home_title)
    BrowserLocation.Volumes -> stringResource(R.string.shared_storage)
    is BrowserLocation.Private ->
        (listOf(stringResource(R.string.browser_private)) + location.segments).joinToString(" / ")
    is BrowserLocation.Archive -> (listOf(location.source.item.name) + location.segments).joinToString(" / ")
    is BrowserLocation.Shared -> (listOf(location.volume.root.path) + location.segments).joinToString("/")
    is BrowserLocation.Saf ->
        (listOf(stringResource(R.string.browser_saf_root)) + location.folders.map { it.name }).joinToString(" / ")
}

@Composable
private fun BrowserRow(
    title: String,
    directory: Boolean = false,
    details: String? = null,
    cursor: Boolean = false,
    selected: Boolean = false,
    marquee: Boolean = false,
    showIcon: Boolean = false,
    onToggleSelection: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val row = Modifier.fillMaxWidth()
        .then(if (cursor) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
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
                EntryIcon(directory, selected)
            }
        } else if (showIcon) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                EntryIcon(directory, selected = false)
            }
        }
        val content = Modifier.weight(1f)
        Row(
            (if (onClick == null) content else content.combinedClickable(
                onClick = onClick, onLongClick = onLongPress
            )).padding(horizontal = 4.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f).then(
                    if (marquee && LocalWindowInfo.current.isWindowFocused) {
                        Modifier.basicMarquee(
                            iterations = Int.MAX_VALUE,
                            initialDelayMillis = 2_000,
                            repeatDelayMillis = 2_000,
                            velocity = 24.dp
                        )
                    } else Modifier
                ),
                style = if (directory) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (details != null) {
                Text(details, Modifier.widthIn(max = 160.dp).padding(start = 4.dp),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun EntryIcon(directory: Boolean, selected: Boolean) {
    val ink = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(20.dp)) {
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
        drawPath(outline, ink, style = Stroke(if (selected) 2.4.dp.toPx() else 1.5.dp.toPx()))
    }
}
