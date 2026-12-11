package com.famicombro.pocketcommander.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputAction
import kotlinx.coroutines.flow.first

internal data class ControlOption(
    val label: String, val detail: String? = null, val icon: Int? = null, val checked: Boolean? = null,
    val choose: (() -> Unit)? = null
)

@Composable
internal fun ControlList(
    input: AndroidInputAdapter,
    title: String,
    options: List<ControlOption>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    stableFocus: Boolean = false,
    readOnlyNavigation: Boolean = false
) {
    var cursor by rememberSaveable(title) { mutableIntStateOf(0) }
    val selectable = options.indices.filter { options[it].choose != null || readOnlyNavigation && options[it].detail != null }
    val focused = cursor.coerceAtMost((selectable.size - 1).coerceAtLeast(0))
    val current = selectable.getOrNull(focused)
    val list = rememberLazyListState()
    val requested by rememberUpdatedState(current)
    var lastVisible by remember(title) { mutableStateOf<Int?>(null) }
    val highlight = remember(list, stableFocus) {
        derivedStateOf {
            val target = requested
            val previous = lastVisible
            if (!stableFocus || target == null || previous == null || target == previous) target
            else {
                val layout = list.layoutInfo
                val row = layout.visibleItemsInfo.firstOrNull { it.index == target }
                if (row != null && cursorScrollAdjustment(row.offset, row.size, layout.viewportStartOffset,
                        layout.viewportEndOffset) == 0) target
                else previous.takeIf { layout.visibleItemsInfo.any { rowInfo -> rowInfo.index == previous } } ?: target
            }
        }
    }
    val handle by rememberUpdatedState<(InputAction) -> Boolean> { action ->
        when (action) {
            InputAction.BACK -> onBack()
            InputAction.MOVE_UP, InputAction.PAGE_UP -> cursor = (focused - 1).coerceAtLeast(0)
            InputAction.MOVE_DOWN, InputAction.PAGE_DOWN ->
                cursor = (focused + 1).coerceAtMost((selectable.size - 1).coerceAtLeast(0))
            InputAction.OPEN -> current?.takeIf { !stableFocus || it == highlight.value }?.let { options[it].choose?.invoke() }
            else -> Unit
        }
        true
    }
    DisposableEffect(input) {
        input.settingsHandler = { handle(it) }
        onDispose { input.settingsHandler = null }
    }
    BackHandler {
        input.observeSystemBack()
        onBack()
    }
    LaunchedEffect(title) { input.stopRepeating() }
    LaunchedEffect(current, title, stableFocus) {
        if (current == null) return@LaunchedEffect
        if (!stableFocus) {
            if (list.layoutInfo.visibleItemsInfo.none { it.index == current }) list.scrollToItem(current)
            return@LaunchedEffect
        }
        var viewport = snapshotFlow { list.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
        var row = viewport.visibleItemsInfo.firstOrNull { it.index == current }
        if (row == null) {
            list.scrollToItem(current, cursorArrivalOffset(current < list.firstVisibleItemIndex,
                viewport.viewportEndOffset - viewport.viewportStartOffset, viewport.visibleItemsInfo.last().size))
            viewport = list.layoutInfo
            row = viewport.visibleItemsInfo.firstOrNull { it.index == current }
        }
        if (row != null) {
            val offset = cursorScrollAdjustment(row.offset, row.size, viewport.viewportStartOffset, viewport.viewportEndOffset)
            if (offset != 0) list.scrollBy(offset.toFloat())
            lastVisible = current
        }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Text(title, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleLarge)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
        LazyColumn(state = list) {
            itemsIndexed(options, key = if (stableFocus) ({ index, _ -> index }) else null) { index, item ->
                val focusedRow by remember(index, highlight) { derivedStateOf { index == highlight.value } }
                val choose = item.choose?.let { command ->
                    if (stableFocus) ({
                        selectable.indexOf(index).takeIf { it >= 0 }?.let { cursor = it }
                        command()
                    }) else command
                }
                SettingsMenuRow(item.label, item.icon, focused = focusedRow, detail = item.detail,
                    checked = item.checked, onChoose = choose)
            }
        }
    }
}
