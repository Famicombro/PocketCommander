package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputAction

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
    val selectable = remember(options, readOnlyNavigation) {
        options.indices.filter { options[it].choose != null || readOnlyNavigation && options[it].detail != null }
    }
    val focused = cursor.coerceAtMost((selectable.size - 1).coerceAtLeast(0))
    val current = selectable.getOrNull(focused)
    val list = rememberLazyListState()
    val navigation = rememberPocketListCursor(list, current)
    val handle by rememberUpdatedState<(InputAction) -> Boolean> { action ->
        val index = cursor.coerceIn(0, selectable.lastIndex.coerceAtLeast(0))
        when (action) {
            InputAction.BACK -> onBack()
            InputAction.MOVE_UP, InputAction.PAGE_UP -> cursor = (index - 1).coerceAtLeast(0)
            InputAction.MOVE_DOWN, InputAction.PAGE_DOWN ->
                cursor = (index + 1).coerceAtMost(selectable.lastIndex.coerceAtLeast(0))
            InputAction.OPEN -> selectable.getOrNull(index)?.takeIf { navigation.canActivate(it) }
                ?.let { options[it].choose?.invoke() }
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


    Column(modifier.fillMaxSize().padding(horizontal = 8.dp).pocketEnter(PocketMotion.Screen, title)) {
        Text(title, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleLarge)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
        LazyColumn(state = list, modifier = Modifier.pocketEdge(navigation, pocketColors.cursor).pocketScrollIndicator(list, sideGutter = 4.dp)) {
            itemsIndexed(options, key = { index, _ -> index }) { index, item ->
                val focusedRow by remember(index, navigation) { derivedStateOf { navigation.accepts(index) } }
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
