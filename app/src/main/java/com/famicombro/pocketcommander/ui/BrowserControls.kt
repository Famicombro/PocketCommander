package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.model.FileItem

internal sealed interface PanelEntry {
    val id: String

    data object Parent : PanelEntry {
        override val id = "parent"
    }

    data class File(val item: FileItem) : PanelEntry {
        override val id = "file:${item.resource.id}"
    }

    data class Volume(val volume: SharedVolume) : PanelEntry {
        override val id = "volume:${volume.root.path}"
    }

    data class HomeFolder(val entry: HomeEntry, val groupStart: Boolean) : PanelEntry {
        override val id = "home:${entry.id}"
    }
}

internal fun PanelState.entries(
    volumes: List<SharedVolume>, volumeStatus: ReadStatus, home: List<HomeEntry> = emptyList()
): List<PanelEntry> =
    buildList {
        if (location?.parent() != null) add(PanelEntry.Parent)
        if (location == BrowserLocation.Home) {
            home.forEachIndexed { index, entry ->
                add(PanelEntry.HomeFolder(entry, index == 0 || home[index - 1].group != entry.group))
            }
        } else if (location == BrowserLocation.Volumes) {
            if (volumeStatus == ReadStatus.READY) volumes.forEach { add(PanelEntry.Volume(it)) }
        } else if (status == ReadStatus.READY) {
            files.forEach { add(PanelEntry.File(it)) }
        }
    }

internal enum class BrowserCommand {
    UP, DOWN, PAGE_UP, PAGE_DOWN, OPEN, HISTORY, SELECT, FIRST, SECOND, MENU, CONTEXT_MENU,
    MENU_UP, MENU_DOWN, MENU_OPEN, MENU_CLOSE, FOCUS_TOOLBAR, NONE
}

internal fun browserCommand(action: InputAction, menuOpen: Boolean): BrowserCommand =
    if (menuOpen) {
        when (action) {
            InputAction.MOVE_UP, InputAction.PAGE_UP -> BrowserCommand.MENU_UP
            InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> BrowserCommand.MENU_DOWN
            InputAction.OPEN -> BrowserCommand.MENU_OPEN
            InputAction.BACK, InputAction.OPEN_APP_MENU -> BrowserCommand.MENU_CLOSE
            else -> BrowserCommand.NONE
        }
    } else {
        when (action) {
            InputAction.MOVE_UP -> BrowserCommand.UP
            InputAction.MOVE_DOWN -> BrowserCommand.DOWN
            InputAction.PAGE_UP -> BrowserCommand.PAGE_UP
            InputAction.PAGE_DOWN -> BrowserCommand.PAGE_DOWN
            InputAction.OPEN -> BrowserCommand.OPEN
            InputAction.BACK -> BrowserCommand.HISTORY
            InputAction.SELECT -> BrowserCommand.SELECT
            InputAction.PANEL_ONE -> BrowserCommand.FIRST
            InputAction.PANEL_TWO -> BrowserCommand.SECOND
            InputAction.OPEN_APP_MENU -> BrowserCommand.MENU
            InputAction.FOCUS_TOOLBAR -> BrowserCommand.FOCUS_TOOLBAR
            InputAction.CONTEXT_MENU -> BrowserCommand.CONTEXT_MENU
        }
    }

internal fun nextCursorIndex(current: Int, delta: Int, count: Int): Int? =
    if (count == 0) null else (current.coerceAtLeast(0) + delta).coerceIn(0, count - 1)

internal fun selectionThrough(
    selection: Set<String>, start: Int, end: Int, select: Boolean, keyAt: (Int) -> String?
): Set<String> = selection.toMutableSet().apply {
    for (index in minOf(start, end)..maxOf(start, end)) {
        val key = keyAt(index) ?: continue
        if (select) add(key) else remove(key)
    }
}

internal enum class ToolbarItem {
    HOME, FAVORITES, SEARCH, DISPLAY, SETTINGS, FIRST, SECOND;

    fun move(delta: Int, available: List<ToolbarItem> = entries): ToolbarItem =
        available[Math.floorMod(available.indexOf(this).coerceAtLeast(0) + delta, available.size)]
}

internal fun toggleToolbarItem(
    focused: ToolbarItem?, last: ToolbarItem, available: List<ToolbarItem>
): ToolbarItem? = if (focused != null) null else last.takeIf { it in available } ?: available.first()

internal fun entersToolbar(cursorIndex: Int, selectionPressed: Boolean): Boolean =
    cursorIndex <= 0 && !selectionPressed

private class IndexedPanelEntries(private val rows: List<PanelEntry>) : List<PanelEntry> by rows {
    val indicesById = rows.withIndex().associate { it.value.id to it.index }
}

internal fun List<PanelEntry>.cursorIndex(id: String?): Int = when {
    id == null -> -1
    this is IndexedPanelEntries -> indicesById[id] ?: -1
    else -> indexOfFirst { it.id == id }
}

internal fun cursorAfterTouchScroll(
    cursorAtStart: String?, currentCursor: String?, firstVisible: String?, cursorVisible: Boolean
): String? = firstVisible.takeIf {
    currentCursor == cursorAtStart && !cursorVisible
}

internal fun <T> cursorHighlight(
    requested: T?, previous: T?, requestedFits: Boolean, previousVisible: Boolean
): T? = if (requested != null && !requestedFits && previousVisible) previous else requested

internal fun cursorAcceptsAction(target: String?, presented: String?): Boolean =
    target == null || target == presented

internal fun cursorScrollAdjustment(rowTop: Int, rowSize: Int, viewportTop: Int, viewportBottom: Int): Int {
    val rowBottom = rowTop + rowSize
    return when {
        rowTop < viewportTop && rowBottom > viewportBottom -> 0
        rowTop < viewportTop -> rowTop - viewportTop
        rowBottom > viewportBottom -> minOf(rowBottom - viewportBottom, rowTop - viewportTop)
        else -> 0
    }
}

internal fun adjacentCursorOffset(
    targetIndex: Int, edgeIndex: Int, edgeTop: Int, edgeSize: Int, spacing: Int,
    viewportTop: Int, viewportBottom: Int
): Int? {
    val estimate = when (targetIndex - edgeIndex) {
        -1 -> edgeTop - edgeSize - spacing
        1 -> edgeTop + edgeSize + spacing
        else -> return null
    }
    return cursorScrollAdjustment(estimate, edgeSize, viewportTop, viewportBottom)
}

internal fun cursorArrivalOffset(above: Boolean, viewportSize: Int, estimatedRowSize: Int): Int =
    if (above) 0 else -(viewportSize - estimatedRowSize).coerceAtLeast(0)

internal class PanelEntriesCache {
    private data class Snapshot(
        val location: BrowserLocation?,
        val status: ReadStatus,
        val files: List<FileItem>,
        val volumes: List<SharedVolume>,
        val volumeStatus: ReadStatus,
        val home: List<HomeEntry>,
        val rows: List<PanelEntry>
    )

    private val entries = mutableMapOf<PanelId, Snapshot>()

    fun read(id: PanelId, state: BrowserState, home: List<HomeEntry> = emptyList()): List<PanelEntry> {
        val panel = state.panel(id)
        val homeRows = if (panel.location == BrowserLocation.Home) home else emptyList()
        val old = entries[id]
        if (old != null && old.location == panel.location && old.status == panel.status &&
            old.files === panel.files && old.volumes === state.volumes && old.volumeStatus == state.volumeStatus && old.home === homeRows
        ) return old.rows

        val rows = IndexedPanelEntries(panel.entries(state.volumes, state.volumeStatus, homeRows))
        entries[id] = Snapshot(panel.location, panel.status, panel.files, state.volumes, state.volumeStatus, homeRows, rows)
        return rows
    }
}
