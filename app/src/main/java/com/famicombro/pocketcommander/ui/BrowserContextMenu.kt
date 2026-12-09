package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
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
    SELECT_EXTENSION(R.string.hotkey_select_extension),
    CLEAR_SELECTION(R.string.context_clear_selection),
    OPEN_WITH(R.string.context_open_with),
    ADD_FAVORITE(R.string.favorite_add_context),
    DELETE(R.string.context_delete),
    GO_TO_FOLDER(R.string.context_go_to_folder),
    ARCHIVER(R.string.context_archiver),
    ZIP_CREATE(R.string.context_zip_create),
    ZIP_OPEN(R.string.context_zip_open),
    ZIP_HERE(R.string.context_zip_here),
    ZIP_FOLDER(R.string.context_zip_folder),
    ZIP_OTHER(R.string.context_zip_other),
    ZIP_SELECTED(R.string.context_zip_selected),
    ZIP_ALL(R.string.context_zip_all);

    val canQuickTransfer: Boolean get() = this == COPY || this == MOVE
    val implemented: Boolean get() = canQuickTransfer || this == PASTE || this == PROPERTIES || this == DELETE ||
        this == SELECT_ALL || this == CLEAR_SELECTION || this == CREATE_FOLDER || this == RENAME || this == OPEN_WITH
    val icon: Int get() = when (this) {
        COPY -> R.drawable.ic_context_copy
        PASTE -> R.drawable.ic_context_paste
        MOVE -> R.drawable.ic_context_cut
        QUICK_FOLDERS -> R.drawable.ic_toolbar_sources
        CREATE_FOLDER, ZIP_FOLDER -> R.drawable.ic_context_new_folder
        RENAME -> R.drawable.ic_context_rename
        PROPERTIES -> R.drawable.ic_context_info
        SELECT_ALL -> R.drawable.ic_context_select_all
        SELECT_EXTENSION -> R.drawable.ic_context_select_extension
        CLEAR_SELECTION -> R.drawable.ic_context_clear_selection
        OPEN_WITH -> R.drawable.ic_context_open_with
        DELETE -> R.drawable.ic_context_delete
        ADD_FAVORITE -> R.drawable.ic_favorite_star
        GO_TO_FOLDER -> R.drawable.ic_context_go_to_folder
        ARCHIVER -> R.drawable.ic_zip_archive
        ZIP_CREATE -> R.drawable.ic_context_zip_file
        ZIP_OPEN -> R.drawable.ic_context_open_folder
        ZIP_OTHER -> R.drawable.ic_toolbar_display
        ZIP_HERE, ZIP_SELECTED, ZIP_ALL -> R.drawable.ic_zip_unarchive
    }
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
    val canOpenWith: Boolean = true,
    val searchResults: Boolean = false,
    val canGoToFolder: Boolean = false,
    val insideArchive: Boolean = false,
    val archiveActions: List<ContextCommand> = emptyList(),
    val archiveSubmenu: Boolean = false,
    val canAddFavorite: Boolean = false,
    val canSelectExtension: Boolean = false
) {
    val commands: List<ContextCommand> get() = if (archiveSubmenu) archiveActions else ContextCommand.entries.filter {
        if (insideArchive && it !in listOf(ContextCommand.ARCHIVER, ContextCommand.PROPERTIES,
                ContextCommand.SELECT_ALL, ContextCommand.CLEAR_SELECTION)) return@filter false
        when (it) {
            ContextCommand.CLEAR_SELECTION -> subject is ContextSubject.Selection
            ContextCommand.PASTE, ContextCommand.CREATE_FOLDER, ContextCommand.QUICK_FOLDERS -> !searchResults
            ContextCommand.GO_TO_FOLDER -> searchResults
            ContextCommand.ADD_FAVORITE -> !searchResults && canAddFavorite
            ContextCommand.SELECT_EXTENSION -> canSelectExtension
            ContextCommand.ARCHIVER -> archiveActions.isNotEmpty()
            else -> it.ordinal < ContextCommand.ZIP_CREATE.ordinal
        }
    }

    fun available(command: ContextCommand): Boolean {
        if (archiveSubmenu || insideArchive) {
            if (command !in commands) return false
        }
        return when (command) {
            ContextCommand.SELECT_ALL -> canSelectAll
            ContextCommand.SELECT_EXTENSION -> canSelectExtension
            ContextCommand.CLEAR_SELECTION -> subject is ContextSubject.Selection
            ContextCommand.CREATE_FOLDER -> !searchResults && (practice || canCreate)
            ContextCommand.PASTE, ContextCommand.QUICK_FOLDERS -> !searchResults && (practice || command.implemented)
            ContextCommand.GO_TO_FOLDER -> searchResults && canGoToFolder
            ContextCommand.ADD_FAVORITE -> canAddFavorite && !searchResults && !insideArchive
            ContextCommand.RENAME -> practice || canRename
            ContextCommand.OPEN_WITH -> practice || canOpenWith
            ContextCommand.ARCHIVER -> archiveActions.isNotEmpty() && !archiveSubmenu
            ContextCommand.ZIP_CREATE, ContextCommand.ZIP_OPEN, ContextCommand.ZIP_HERE, ContextCommand.ZIP_FOLDER,
            ContextCommand.ZIP_OTHER, ContextCommand.ZIP_SELECTED, ContextCommand.ZIP_ALL -> archiveSubmenu
            else -> practice || command.implemented
        }
    }

    fun handle(action: InputAction): ContextMenuResult = when (action) {
        InputAction.MOVE_UP -> ContextMenuResult(copy(index = if (index == 0) commands.lastIndex else index - 1))
        InputAction.MOVE_DOWN -> ContextMenuResult(copy(index = (index + 1) % commands.size))
        InputAction.OPEN -> choose(commands[index])
        InputAction.CONTEXT_MENU -> commands[index].let {
            if (it.canQuickTransfer) choose(it, quick = true) else ContextMenuResult(this)
        }
        InputAction.BACK -> if (archiveSubmenu) {
            val parent = copy(archiveSubmenu = false)
            ContextMenuResult(parent.copy(index = parent.commands.indexOf(ContextCommand.ARCHIVER).coerceAtLeast(0)))
        } else ContextMenuResult(null)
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
            modifier = Modifier.padding(12.dp).widthIn(max = 416.dp).fillMaxWidth()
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
                val title = if (menu.archiveSubmenu) stringResource(R.string.context_archiver) else when (val subject = menu.subject) {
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
                if (menu.archiveSubmenu) TextButton(onClick = onDismiss) { Text(stringResource(R.string.browser_menu_back)) }
                val hint = if (menu.archiveSubmenu) null else if (menu.practice) stringResource(R.string.context_test_menu) else bufferLabel
                if (hint != null) Text(hint, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                val rowHeight = with(LocalDensity.current) { (MaterialTheme.typography.bodyLarge.lineHeight.toDp() + 16.dp).coerceAtLeast(48.dp) }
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
                            Row(Modifier.height(rowHeight), verticalAlignment = Alignment.CenterVertically) {
                                Row(Modifier.weight(1f).clickable(enabled = available) { onChoose(command, false) }
                                    .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    val ink = if (available) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                    Icon(painterResource(command.icon), null, Modifier.padding(end = 8.dp).size(24.dp), tint = ink)
                                    val marquee = index == menu.index && LocalWindowInfo.current.isWindowFocused
                                    key(marquee) {
                                        Text(stringResource(command.label) + if (available) "" else " (недоступно)",
                                            modifier = if (marquee) Modifier.basicMarquee(
                                                iterations = Int.MAX_VALUE, initialDelayMillis = 850, repeatDelayMillis = 1_500
                                            ) else Modifier,
                                            color = ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (!menu.practice && command.canQuickTransfer) {
                                    val label = stringResource(
                                        if (command == ContextCommand.COPY) R.string.context_quick_copy else R.string.context_quick_move
                                    )
                                    TextButton(
                                        onClick = { onChoose(command, true) },
                                        modifier = Modifier.weight(0.9f).testTag("quick-${command.name}")
                                    ) {
                                        Text(
                                            if (quickBinding == null) label else "$quickBinding $label",
                                            textAlign = TextAlign.Center,
                                            maxLines = 1,
                                            softWrap = false,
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
