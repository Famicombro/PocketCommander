package com.famicombro.pocketcommander.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputAction

internal data class ControlOption(val label: String, val detail: String? = null, val choose: (() -> Unit)? = null)

@Composable
internal fun ControlList(
    input: AndroidInputAdapter,
    title: String,
    options: List<ControlOption>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null
) {
    var cursor by remember(title) { mutableIntStateOf(0) }
    val selectable = options.indices.filter { options[it].choose != null }
    val focused = cursor.coerceAtMost((selectable.size - 1).coerceAtLeast(0))
    val current = selectable.getOrNull(focused)
    val list = rememberLazyListState()
    val handle by rememberUpdatedState<(InputAction) -> Boolean> { action ->
        when (action) {
            InputAction.BACK -> onBack()
            InputAction.MOVE_UP, InputAction.PAGE_UP -> cursor = (focused - 1).coerceAtLeast(0)
            InputAction.MOVE_DOWN, InputAction.PAGE_DOWN ->
                cursor = (focused + 1).coerceAtMost((selectable.size - 1).coerceAtLeast(0))
            InputAction.OPEN -> current?.let { options[it].choose?.invoke() }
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
    LaunchedEffect(current, title) {
        if (current != null && list.layoutInfo.visibleItemsInfo.none { it.index == current }) {
            list.scrollToItem(current)
        }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Text(title, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleLarge)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
        LazyColumn(state = list) {
            itemsIndexed(options) { index, item ->
                val row = Modifier.fillMaxWidth()
                    .background(if (index == current) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surface)
                Column(
                    (item.choose?.let { row.clickable(onClick = it) } ?: row)
                        .padding(horizontal = 8.dp, vertical = 9.dp)
                ) {
                    Text(item.label, style = if (item.choose == null) MaterialTheme.typography.titleSmall
                    else MaterialTheme.typography.bodyLarge)
                    item.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
