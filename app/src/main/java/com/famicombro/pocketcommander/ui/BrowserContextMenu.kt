package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.isBindableKey

internal enum class ContextCommand(val label: Int) {
    COPY(R.string.context_copy),
    PASTE(R.string.context_paste),
    MOVE(R.string.context_move),
    QUICK_FOLDERS(R.string.context_quick_folders),
    CREATE_FOLDER(R.string.context_create_folder),
    RENAME(R.string.context_rename),
    PROPERTIES(R.string.context_properties),
    DELETE(R.string.context_delete)
}

internal sealed interface ContextSubject {
    data class Item(val name: String) : ContextSubject
    data class Selection(val count: Int) : ContextSubject
    data object Directory : ContextSubject
    data object Volumes : ContextSubject

    companion object {
        fun from(panel: PanelState, entry: PanelEntry?): ContextSubject {
            if (panel.location == BrowserLocation.Volumes) return Volumes
            if (panel.status != ReadStatus.READY) return Directory
            if (panel.selectedIds.isNotEmpty()) {
                val count = panel.files.count { it.resource.id in panel.selectedIds }
                if (count > 0) return Selection(count)
            }
            val item = (entry as? PanelEntry.File)?.item
            return if (item != null && panel.files.any { it.resource.id == item.resource.id }) {
                Item(item.name)
            } else Directory
        }
    }
}

internal data class ContextMenuState(val subject: ContextSubject, val index: Int = 0) {
    fun handle(action: InputAction): ContextMenuResult = when (action) {
        InputAction.MOVE_UP -> ContextMenuResult(copy(index = (index - 1).coerceAtLeast(0)))
        InputAction.MOVE_DOWN -> ContextMenuResult(copy(index = (index + 1).coerceAtMost(ContextCommand.entries.lastIndex)))
        InputAction.OPEN -> choose(ContextCommand.entries[index])
        InputAction.BACK -> ContextMenuResult(null)
        else -> ContextMenuResult(this)
    }

    fun choose(command: ContextCommand): ContextMenuResult =
        ContextMenuResult(null, ContextPreview(command, subject))
}

internal data class ContextMenuResult(val menu: ContextMenuState?, val preview: ContextPreview? = null)

/** A preview contains display data only. It cannot perform file or clipboard operations. */
internal data class ContextPreview(val command: ContextCommand, val subject: ContextSubject)

@Composable
internal fun BrowserContextMenu(
    menu: ContextMenuState,
    onDismiss: () -> Unit,
    onChoose: (ContextCommand) -> Unit
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        focusManager.clearFocus(force = true)
        focus.requestFocus()
    }
    LaunchedEffect(menu.index) {
        if (list.layoutInfo.visibleItemsInfo.none { it.index == menu.index }) list.scrollToItem(menu.index)
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f))
                .clickable(onClickLabel = stringResource(R.string.context_close), onClick = onDismiss)
        )
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 360.dp).fillMaxWidth()
                .focusRequester(focus)
                .onPreviewKeyEvent { isBindableKey(it.nativeKeyEvent.keyCode) }
                .focusable()
                .pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                },
            shape = MaterialTheme.shapes.medium,
            tonalElevation = 4.dp
        ) {
            Column(Modifier.padding(8.dp)) {
                val title = when (val subject = menu.subject) {
                    is ContextSubject.Item -> subject.name
                    is ContextSubject.Selection ->
                        pluralStringResource(R.plurals.context_selected_count, subject.count, subject.count)
                    ContextSubject.Directory -> stringResource(R.string.context_directory)
                    ContextSubject.Volumes -> stringResource(R.string.shared_storage)
                }
                Text(
                    title, Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    stringResource(R.string.context_test_menu), Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall
                )
                LazyColumn(state = list, modifier = Modifier.weight(1f, fill = false)) {
                    itemsIndexed(ContextCommand.entries) { index, command ->
                        val color = if (index == menu.index) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface
                        Text(
                            stringResource(command.label),
                            Modifier.fillMaxWidth().background(color)
                                .clickable { onChoose(command) }
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }
}
