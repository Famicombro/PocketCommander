package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedVolume
import kotlinx.coroutines.flow.first

internal sealed interface FavoriteSystemRow {
    data object DEVICE : FavoriteSystemRow
    data object SD : FavoriteSystemRow
    data class Usb(val id: String) : FavoriteSystemRow
}

internal data class FavoriteUsb(val id: String, val label: String)

internal data class FavoriteRow(
    val key: Any,
    val label: String,
    val icon: Int,
    val unavailable: Boolean = false
) {
    val target get() = key as? FavoriteTarget
}

internal enum class FavoriteCommand(val title: Int, val icon: Int) {
    UP(R.string.favorite_move_up, R.drawable.ic_favorite_up),
    DOWN(R.string.favorite_move_down, R.drawable.ic_favorite_down),
    RENAME(R.string.favorite_rename, R.drawable.ic_context_rename),
    REMOVE(R.string.favorite_remove, R.drawable.ic_favorite_off),
    REMOVE_SELECTED(R.string.favorite_remove_selected, R.drawable.ic_favorite_off),
    CLEAR(R.string.context_clear_selection, R.drawable.ic_context_clear_selection)
}

internal class FavoriteMenuState {
    var cursor by mutableStateOf<Any?>(null)
        private set
    var selected by mutableStateOf<Set<FavoriteTarget>>(emptySet())
        private set
    var commands by mutableStateOf<List<FavoriteCommand>>(emptyList())
        private set
    var commandIndex by mutableStateOf(0)
        private set
    var subjects: Set<FavoriteTarget> = emptySet()
        private set
    private var selecting: Boolean? = null

    fun index(rows: List<FavoriteRow>): Int = rows.indexOfFirst { it.key == cursor }.coerceAtLeast(0)

    fun point(row: FavoriteRow) { cursor = row.key }

    fun move(rows: List<FavoriteRow>, delta: Int) {
        if (rows.isEmpty()) return
        val row = rows[Math.floorMod(index(rows) + delta, rows.size)]
        point(row)
        val add = selecting
        if (add != null) row.target?.let { select(it, add) }
    }

    fun beginSelect(row: FavoriteRow?) {
        val target = row?.target ?: return
        if (selecting != null) return
        val add = target !in selected
        selecting = add
        select(target, add)
    }

    fun toggle(row: FavoriteRow) {
        point(row)
        endHold()
        row.target?.let { select(it, it !in selected) }
    }

    private fun select(target: FavoriteTarget, add: Boolean) {
        selected = if (add) selected + target else selected - target
    }

    fun endHold() { selecting = null }

    fun openCommands(rows: List<FavoriteRow>, entries: List<FavoriteFolder>) {
        endHold()
        val target = rows.getOrNull(index(rows))?.target
        if (target == null) return
        subjects = selected.takeIf { it.isNotEmpty() } ?: setOf(target)
        val index = entries.indexOfFirst { it.target == subjects.singleOrNull() }
        commands = if (subjects.size > 1) listOf(FavoriteCommand.REMOVE_SELECTED, FavoriteCommand.CLEAR)
        else buildList {
            if (index > 0) add(FavoriteCommand.UP)
            if (index in 0 until entries.lastIndex) add(FavoriteCommand.DOWN)
            add(FavoriteCommand.RENAME)
            add(FavoriteCommand.REMOVE)
        }
        commandIndex = 0
    }

    fun moveCommand(delta: Int) {
        if (commands.isNotEmpty()) commandIndex = Math.floorMod(commandIndex + delta, commands.size)
    }

    fun dismissCommands() { commands = emptyList() }

    fun clearSelection() { selected = emptySet() }

    fun removed(rows: List<FavoriteRow>, removed: Set<FavoriteTarget>) {
        val before = index(rows)
        selected = selected - removed
        if (removed.none { it == cursor }) return
        val next = rows.drop(before + 1).firstOrNull { it.target != null && it.target !in removed }
        val previous = rows.take(before).lastOrNull { it.target != null && it.target !in removed }
        cursor = (next ?: previous ?: rows.firstOrNull())?.key
    }
}

private val sdMarker = Regex("(?i)(?<![a-z])(?:micro\\s*)?sd(?:hc|xc|uc)?(?![a-z])")
private val usbMarker = Regex("(?i)(?<![a-z])usb(?![a-z])")

internal fun isFavoriteSdLabel(label: String): Boolean =
    sdMarker.containsMatchIn(label) && !usbMarker.containsMatchIn(label)

internal fun isFavoriteUsbLabel(label: String): Boolean = usbMarker.containsMatchIn(label)

internal fun findFavoriteSdCard(volumes: List<SharedVolume>): SharedVolume? =
    volumes.firstOrNull { !it.primary && isFavoriteSdLabel(it.label) }

internal fun SharedVolume.favoriteUsbId(): String = uuid?.lowercase() ?: root.path

internal fun favoriteUsbRows(volumes: List<SharedVolume>, detected: List<FavoriteUsb>): List<FavoriteUsb> =
    (volumes.filter { !it.primary && isFavoriteUsbLabel(it.label) }
        .map { FavoriteUsb(it.favoriteUsbId(), it.label) } + detected).distinctBy { it.id }

@Composable
internal fun FavoriteMenuContent(
    state: FavoriteMenuState, rows: List<FavoriteRow>, editable: Boolean,
    onOpen: (FavoriteRow) -> Unit, onToggle: (FavoriteRow) -> Unit,
    onContext: (FavoriteRow) -> Unit, onCommand: (FavoriteCommand) -> Unit
) {
    val commands = state.commands
    val focused = if (commands.isEmpty()) state.index(rows) else state.commandIndex
    val foldersList = rememberLazyListState()
    val commandsList = rememberLazyListState()
    val list = if (commands.isEmpty()) foldersList else commandsList
    LaunchedEffect(commands, focused, rows.size) {
        val info = snapshotFlow { list.layoutInfo }.first { it.viewportSize.height > 0 }
        val row = info.visibleItemsInfo.firstOrNull { it.index == focused }
        if (row == null) list.scrollToItem(focused)
        else {
            val delta = when {
                row.offset < info.viewportStartOffset -> row.offset - info.viewportStartOffset
                row.offset + row.size > info.viewportEndOffset -> row.offset + row.size - info.viewportEndOffset
                else -> 0
            }
            if (delta != 0) list.scrollBy(delta.toFloat())
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.favorite_menu), modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleLarge)
        LazyColumn(state = list, modifier = Modifier.weight(1f, fill = false)) {
            if (commands.isEmpty()) {
                itemsIndexed(rows, key = { _, row -> row.key.toString() }) { index, row ->
                    val target = row.target
                    val selected = target != null && target in state.selected
                    val canSelect = editable && target != null
                    FavoriteLine(
                        row.label, row.icon, index == focused, row.unavailable, { onOpen(row) },
                        folder = target != null, selected = selected,
                        toggle = if (canSelect) ({ onToggle(row) }) else null,
                        context = if (canSelect) ({ onContext(row) }) else null
                    )
                }
            } else {
                itemsIndexed(commands) { index, command ->
                    FavoriteLine(stringResource(command.title), command.icon, index == focused, false, { onCommand(command) })
                }
            }
        }
    }
}

@Composable
private fun FavoriteLine(
    label: String, icon: Int, focused: Boolean, unavailable: Boolean, open: () -> Unit,
    folder: Boolean = false, selected: Boolean = false, toggle: (() -> Unit)? = null, context: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(if (focused) colors.secondaryContainer else colors.surface),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Start) {
        val selectLabel = stringResource(R.string.browser_select_item, label)
        val iconModifier = if (toggle == null) Modifier else Modifier
            .combinedClickable(onClick = toggle, onLongClick = context)
            .semantics { contentDescription = selectLabel; this.selected = selected }
        Box(Modifier.size(48.dp).then(iconModifier), contentAlignment = Alignment.Center) {
            if (folder) EntryIcon(directory = true, selected = selected)
            else Icon(painterResource(icon), contentDescription = null)
        }
        val openModifier = if (context == null) Modifier.clickable(role = Role.Button, onClick = open)
        else Modifier.combinedClickable(role = Role.Button, onClick = open, onLongClick = context)
        Column(Modifier.weight(1f).then(openModifier).padding(vertical = 12.dp, horizontal = 4.dp)) {
            Text(label)
            if (unavailable) Text(stringResource(R.string.favorite_unavailable), color = colors.error,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
