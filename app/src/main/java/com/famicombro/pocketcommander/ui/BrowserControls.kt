package com.famicombro.pocketcommander.ui

import androidx.compose.runtime.mutableStateSetOf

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

/** Compose exposes immutable, structurally shared snapshots through toSet(). */
internal class SelectionEditor {
    private val ids = mutableStateSetOf<String>()
    private var published: Set<String> = emptySet()

    fun clearIfReplaced(selection: Set<String>) {
        if (selection !== published) {
            if (ids.isNotEmpty()) ids.clear()
            published = emptySet()
        }
    }

    fun through(
        selection: Set<String>, start: Int, end: Int, select: Boolean, keyAt: (Int) -> String?
    ): Set<String> {
        if (selection !== published) {
            ids.clear()
            ids.addAll(selection)
            published = selection
        }
        var changed = false
        for (index in minOf(start, end)..maxOf(start, end)) {
            val key = keyAt(index) ?: continue
            if (if (select) ids.add(key) else ids.remove(key)) changed = true
        }
        if (changed) published = ids.toSet()
        return published
    }

    fun set(selection: Set<String>, key: String, selected: Boolean): Set<String> =
        through(selection, 0, 0, selected) { key }
}

internal enum class ToolbarItem {
    HOME, FAVORITES, SEARCH, DISPLAY, SETTINGS, FIRST, SECOND;

    fun move(delta: Int, available: List<ToolbarItem> = toolbarNavigationItems): ToolbarItem {
        val index = available.indexOf(this)
        return if (index < 0) available.first() else available[Math.floorMod(index + delta, available.size)]
    }
}

internal val toolbarNavigationItems = listOf(ToolbarItem.HOME, ToolbarItem.FAVORITES, ToolbarItem.SEARCH,
    ToolbarItem.DISPLAY, ToolbarItem.SETTINGS)
internal val folderToolbarItems = toolbarNavigationItems.filterNot { it == ToolbarItem.SEARCH }

internal fun toggleToolbarItem(
    focused: ToolbarItem?, last: ToolbarItem, available: List<ToolbarItem>
): ToolbarItem? = if (focused != null) null else last.takeIf { it in available } ?: available.first()

internal fun entersToolbar(cursorIndex: Int, selectionPressed: Boolean): Boolean =
    cursorIndex <= 0 && !selectionPressed

private class IndexedPanelEntries(
    private val rows: List<PanelEntry>,
    val indicesById: Map<String, Int> = HashMap<String, Int>(rows.size).apply {
        rows.forEachIndexed { index, row -> put(row.id, index) }
    }
) : List<PanelEntry> by rows

internal class PreparedPanelFiles private constructor(
    val location: BrowserLocation?, val files: List<FileItem>, val rows: List<PanelEntry>, val hasHidden: Boolean
) {
    companion object {
        fun build(items: List<FileItem>, location: BrowserLocation?, showHidden: Boolean,
            checkpoint: () -> Unit = {}): PreparedPanelFiles {
            val hasParent = location?.parent() != null
            val offset = if (hasParent) 1 else 0
            val rows = ArrayList<PanelEntry>(items.size + offset)
            val index = HashMap<String, Int>(items.size)
            var hasHidden = false
            if (hasParent) rows.add(PanelEntry.Parent)
            items.forEachIndexed { i, file ->
                if (i % 1024 == 0) checkpoint()
                val hidden = file.name.startsWith('.')
                hasHidden = hasHidden || hidden
                if (showHidden || !hidden) {
                    val row = PanelEntry.File(file)
                    index[row.id] = rows.size
                    rows.add(row)
                }
            }
            if (hasParent) index[PanelEntry.Parent.id] = 0
            val visible = if (rows.size - offset == items.size) items else object : AbstractList<FileItem>() {
                override val size get() = rows.size - offset
                override fun get(index: Int): FileItem {
                    if (index !in indices) throw IndexOutOfBoundsException(index.toString())
                    return (rows[index + offset] as PanelEntry.File).item
                }
            }
            return PreparedPanelFiles(location, visible, IndexedPanelEntries(rows, index), hasHidden)
        }
    }
}

internal fun List<PanelEntry>.currentEntry(id: String?): PanelEntry? = getOrNull(cursorIndex(id))

internal fun List<PanelEntry>.fileById(id: String): FileItem? = (currentEntry("file:$id") as? PanelEntry.File)?.item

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

    fun read(id: PanelId, state: BrowserState, home: List<HomeEntry> = emptyList()): List<PanelEntry> =
        read(id, state.panel(id), state.volumes, state.volumeStatus, home)

    fun read(id: PanelId, panel: PanelState, allVolumes: List<SharedVolume>, sharedStatus: ReadStatus,
        home: List<HomeEntry>): List<PanelEntry> {
        panel.preparedRows()?.let {
            entries.remove(id)
            return it
        }
        val homeRows = if (panel.location == BrowserLocation.Home) home else emptyList()
        val showsVolumes = panel.location == BrowserLocation.Volumes
        val volumes = if (showsVolumes) allVolumes else emptyList()
        val volumeStatus = if (showsVolumes) sharedStatus else ReadStatus.READY
        val old = entries[id]
        if (old != null && old.location == panel.location && old.status == panel.status &&
            old.files === panel.files && old.volumes === volumes && old.volumeStatus == volumeStatus && old.home === homeRows
        ) return old.rows

        val rows = IndexedPanelEntries(panel.entries(volumes, volumeStatus, homeRows))
        entries[id] = Snapshot(panel.location, panel.status, panel.files, volumes, volumeStatus, homeRows, rows)
        return rows
    }
}
