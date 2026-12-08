package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.isBindableKey
import kotlinx.coroutines.flow.collectLatest

internal enum class ContextCommand(val label: Int) {
    COPY(R.string.context_copy),
    PASTE(R.string.context_paste),
    MOVE(R.string.context_move),
    QUICK_FOLDERS(R.string.context_quick_folders),
    CREATE_FOLDER(R.string.context_create_folder),
    RENAME(R.string.context_rename),
    PROPERTIES(R.string.context_properties),
    SELECT_ALL(R.string.context_select_all),
    CLEAR_SELECTION(R.string.context_clear_selection),
    OPEN_WITH(R.string.context_open_with),
    DELETE(R.string.context_delete);

    val canQuickTransfer: Boolean get() = this == COPY || this == MOVE
    val implemented: Boolean get() = canQuickTransfer || this == PASTE || this == PROPERTIES || this == DELETE ||
        this == SELECT_ALL || this == CLEAR_SELECTION || this == CREATE_FOLDER || this == RENAME || this == OPEN_WITH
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

internal data class ContextMenuState(
    val subject: ContextSubject,
    val index: Int = 0,
    val practice: Boolean = false,
    val canSelectAll: Boolean = true,
    val canCreate: Boolean = true,
    val canRename: Boolean = true,
    val canOpenWith: Boolean = true
) {
    val commands: List<ContextCommand> get() = ContextCommand.entries.filter {
        it != ContextCommand.CLEAR_SELECTION || subject is ContextSubject.Selection
    }

    fun available(command: ContextCommand): Boolean = when (command) {
        ContextCommand.SELECT_ALL -> canSelectAll
        ContextCommand.CLEAR_SELECTION -> subject is ContextSubject.Selection
        ContextCommand.CREATE_FOLDER -> practice || canCreate
        ContextCommand.RENAME -> practice || canRename
        ContextCommand.OPEN_WITH -> practice || canOpenWith
        else -> practice || command.implemented
    }

    fun handle(action: InputAction): ContextMenuResult = when (action) {
        InputAction.MOVE_UP -> ContextMenuResult(copy(index = if (index == 0) commands.lastIndex else index - 1))
        InputAction.MOVE_DOWN -> ContextMenuResult(copy(index = (index + 1) % commands.size))
        InputAction.OPEN -> choose(commands[index])
        InputAction.CONTEXT_MENU -> commands[index].let {
            if (it.canQuickTransfer) choose(it, quick = true) else ContextMenuResult(this)
        }
        InputAction.BACK -> ContextMenuResult(null)
        else -> ContextMenuResult(this)
    }

    fun choose(command: ContextCommand, quick: Boolean = false): ContextMenuResult =
        if (available(command) && (!quick || command.canQuickTransfer)) {
            ContextMenuResult(null, ContextInvocation(command, quick))
        } else ContextMenuResult(this)
}

internal data class ContextMenuResult(val menu: ContextMenuState?, val invocation: ContextInvocation? = null)

internal data class ContextInvocation(val command: ContextCommand, val quick: Boolean = false)

@Composable
internal fun BrowserContextMenu(
    menu: ContextMenuState,
    bufferLabel: String?,
    quickBinding: String?,
    onDismiss: () -> Unit,
    onChoose: (ContextCommand, Boolean) -> Unit
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        focusManager.clearFocus(force = true)
        focus.requestFocus()
    }
    LaunchedEffect(menu.index, menu.commands.size) {
        snapshotFlow { list.layoutInfo.viewportSize.height }.collectLatest { height ->
            if (height <= 0) return@collectLatest
            val layout = list.layoutInfo
            val row = layout.visibleItemsInfo.firstOrNull { it.index == menu.index }
            if (row == null || row.size > layout.viewportEndOffset - layout.viewportStartOffset) {
                list.scrollToItem(menu.index)
            } else {
                val adjustment = when {
                    row.offset < layout.viewportStartOffset -> row.offset - layout.viewportStartOffset
                    row.offset + row.size > layout.viewportEndOffset -> row.offset + row.size - layout.viewportEndOffset
                    else -> 0
                }
                if (adjustment != 0) list.scrollBy(adjustment.toFloat())
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f))
                .clickable(onClickLabel = stringResource(R.string.context_close), onClick = onDismiss)
        )
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 360.dp).fillMaxWidth()
                .testTag("file-context-menu")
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
                val hint = if (menu.practice) stringResource(R.string.context_test_menu) else bufferLabel
                if (hint != null) Text(hint, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                LazyColumn(state = list, modifier = Modifier.weight(1f, fill = false).testTag("file-context-commands")) {
                    itemsIndexed(menu.commands) { index, command ->
                        val color = if (index == menu.index) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface
                        val available = menu.available(command)
                        Column(
                            Modifier.fillMaxWidth().background(color)
                                .testTag("context-row-${command.name}")
                                .semantics { selected = index == menu.index }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(command.label) + if (available) "" else " (недоступно)",
                                    Modifier.weight(1f).clickable(enabled = available) { onChoose(command, false) }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    color = if (available) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                )
                                if (!menu.practice && command.canQuickTransfer) {
                                    val label = stringResource(
                                        if (command == ContextCommand.COPY) R.string.context_quick_copy else R.string.context_quick_move
                                    )
                                    TextButton(
                                        onClick = { onChoose(command, true) },
                                        modifier = Modifier.weight(1.45f).testTag("quick-${command.name}")
                                    ) {
                                        Text(
                                            if (quickBinding == null) label else "$quickBinding $label",
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
