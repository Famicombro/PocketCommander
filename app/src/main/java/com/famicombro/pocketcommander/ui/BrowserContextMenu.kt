package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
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
    data class Item(val name: String, val extension: String? = null) : ContextSubject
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
                Item(item.name, item.fileExtension())
            } else Directory
        }
    }
}

internal data class ContextMenuState(
    val subject: ContextSubject,
    val cursor: ContextCommand? = null,
    val lastTop: ContextCommand? = null,
    val session: Long = 0,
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
    val canSelectExtension: Boolean = false,
    val access: ContextAccess = ContextAccess()
) {
    val top get() = if (archiveSubmenu) emptyList() else topCommands
    val lowerSlots get() = copy(access = ContextAccess(create = true, rename = true)).commands.size.coerceAtMost(4)
    val commands get() = if (archiveSubmenu) archiveActions.filter(::available)
        else ContextCommand.entries.filter { it !in topCommands && available(it) }

    val selected: ContextCommand?
        get() {
            val upper = top.filter(::available)
            val lower = commands
            val previous = cursor ?: return upper.firstOrNull() ?: lower.firstOrNull()
            if (previous in upper || previous in lower) return previous
            return if (previous in topCommands) {
                nearest(previous, upper, topCommands) ?: lower.firstOrNull()
            } else nearest(previous, lower, ContextCommand.entries) ?: upper.firstOrNull()
        }

    private fun nearest(command: ContextCommand, options: List<ContextCommand>, order: List<ContextCommand>) =
        options.firstOrNull { order.indexOf(it) >= order.indexOf(command) } ?: options.lastOrNull()

    fun available(command: ContextCommand): Boolean {
        if (archiveSubmenu) return command in archiveActions && (command != ContextCommand.ZIP_CREATE || access.create)
        if (insideArchive && command !in listOf(ContextCommand.ARCHIVER, ContextCommand.PROPERTIES,
                ContextCommand.SELECT_ALL, ContextCommand.CLEAR_SELECTION)) return false
        val hasItems = subject is ContextSubject.Item || subject is ContextSubject.Selection
        return when (command) {
            ContextCommand.COPY, ContextCommand.PROPERTIES -> hasItems
            ContextCommand.MOVE, ContextCommand.DELETE -> hasItems && (practice || access.delete)
            ContextCommand.PASTE -> !searchResults && (practice || access.paste)
            ContextCommand.SELECT_ALL -> canSelectAll
            ContextCommand.SELECT_EXTENSION -> canSelectExtension
            ContextCommand.CLEAR_SELECTION -> subject is ContextSubject.Selection
            ContextCommand.CREATE_FOLDER -> !searchResults && canCreate && (practice || access.create)
            ContextCommand.QUICK_FOLDERS -> practice && !searchResults
            ContextCommand.GO_TO_FOLDER -> searchResults && canGoToFolder
            ContextCommand.ADD_FAVORITE -> canAddFavorite && !searchResults
            ContextCommand.RENAME -> hasItems && canRename && (practice || access.rename)
            ContextCommand.OPEN_WITH -> hasItems && canOpenWith
            ContextCommand.ARCHIVER -> archiveActions.any { it != ContextCommand.ZIP_CREATE || access.create }
            else -> false
        }
    }

    fun updateAccess(forSession: Long, available: ContextAccess): ContextMenuState {
        if (session != forSession) return this
        val updated = copy(access = available)
        return if (cursor == null) updated else updated.copy(cursor = updated.selected)
    }

    fun quickAvailable(command: ContextCommand) =
        !practice && available(command) && access.quick && command.canQuickTransfer &&
            (command != ContextCommand.MOVE || access.quickMove)

    fun handle(action: InputAction): ContextMenuResult {
        val current = selected
        val lower = commands
        val upper = top.filter(::available)
        val topIndex = upper.indexOf(current)
        val lowerIndex = lower.indexOf(current)
        val next = when (action) {
            InputAction.PAGE_UP, InputAction.PAGE_DOWN -> if (topIndex < 0) current else {
                val step = if (action == InputAction.PAGE_UP) -1 else 1
                upper[(topIndex + step + upper.size) % upper.size]
            }
            InputAction.MOVE_UP -> when {
                lowerIndex > 0 -> lower[lowerIndex - 1]
                lowerIndex == 0 -> lastTop?.let { nearest(it, upper, topCommands) } ?: upper.firstOrNull()
                    ?: lower.lastOrNull().takeIf { archiveSubmenu } ?: current
                else -> current
            }
            InputAction.MOVE_DOWN -> when {
                topIndex >= 0 -> lower.firstOrNull() ?: current
                lowerIndex in 0 until lower.lastIndex -> lower[lowerIndex + 1]
                archiveSubmenu -> lower.firstOrNull()
                else -> current
            }
            InputAction.OPEN -> return current?.let { choose(it) } ?: ContextMenuResult(this)
            InputAction.CONTEXT_MENU -> return current?.let { choose(it, quick = true) } ?: ContextMenuResult(this)
            InputAction.BACK -> return if (archiveSubmenu) {
                ContextMenuResult(copy(archiveSubmenu = false, cursor = ContextCommand.ARCHIVER))
            } else ContextMenuResult(null)
            else -> current
        }
        return if (next == current) ContextMenuResult(this)
        else ContextMenuResult(copy(cursor = next,
            lastTop = next?.takeIf { it in upper } ?: current?.takeIf { it in upper } ?: lastTop))
    }

    fun choose(command: ContextCommand, quick: Boolean = false): ContextMenuResult =
        if (if (quick) quickAvailable(command) else available(command)) {
            ContextMenuResult(null, ContextInvocation(command, quick))
        } else ContextMenuResult(this)

    companion object {
        val topCommands = listOf(ContextCommand.COPY, ContextCommand.MOVE, ContextCommand.PASTE,
            ContextCommand.DELETE, ContextCommand.PROPERTIES)
    }
}

internal data class ContextAccess(
    val create: Boolean = false,
    val paste: Boolean = false,
    val delete: Boolean = false,
    val rename: Boolean = false,
    val quick: Boolean = false,
    val quickMove: Boolean = quick
)

internal data class ContextMenuResult(val menu: ContextMenuState?, val invocation: ContextInvocation? = null)

internal data class ContextInvocation(val command: ContextCommand, val quick: Boolean = false)

private class ContextOpeningAnchor(var firstCommand: ContextCommand?) {
    var active = true
}

@Composable
private fun rememberContextList(menu: ContextMenuState, opening: ContextOpeningAnchor,
    firstCommand: ContextCommand?): LazyListState {
    // Before interaction, a newly prepended command must be at offset zero on
    // its first measure. Never let LazyColumn anchor to the old first key.
    val initial = opening.active && menu.cursor == null && !menu.archiveSubmenu
    val anchor = if (initial) firstCommand else opening.firstCommand
    val main = remember(anchor) { LazyListState() }
    SideEffect {
        opening.firstCommand = anchor
        if (!initial) opening.active = false
    }
    LaunchedEffect(main) {
        snapshotFlow { main.isScrollInProgress }.first { it }
        opening.active = false
    }
    // Keep the parent's exact index and pixel offset while browsing archive actions.
    return if (menu.archiveSubmenu) remember { LazyListState() } else main
}

@Composable
internal fun BrowserContextMenu(
    menu: ContextMenuState,
    bufferLabel: String?,
    quickBinding: String?,
    interactive: Boolean,
    onDismiss: () -> Unit,
    onNavigation: (PocketListCursor?) -> Unit,
    onChoose: (ContextCommand, Boolean) -> Unit
) = key(menu.session) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(interactive, menu.session) {
        if (!interactive) return@LaunchedEffect
        focusManager.clearFocus(force = true)
        focus.requestFocus()
    }
    val current = menu.selected
    val lower = menu.commands
    val firstCommand = lower.firstOrNull()
    val opening = remember { ContextOpeningAnchor(firstCommand) }
    val list = rememberContextList(menu, opening, firstCommand)
    val rowIndex = lower.indexOf(current)
    val focusedIcon = current?.takeIf { it in menu.top }
    val icons = rememberPocketCursorGroup(focusedIcon, menu.top.filter(menu::available))
    var tooltip by remember(menu.session, focusedIcon) { mutableStateOf(false) }
    LaunchedEffect(menu.session, focusedIcon, interactive) {
        if (interactive && focusedIcon != null) {
            delay(3_000)
            tooltip = true
        }
    }
    val navigation = rememberPocketListCursor(list, rowIndex.takeIf { it >= 0 }, interactive)
    ReportPocketListCursor(navigation, onNavigation)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize().pocketScrim()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f))
                .then(if (interactive) Modifier.clickable(onClickLabel = stringResource(R.string.context_close), onClick = onDismiss) else Modifier)
        )
        Box(
            modifier = Modifier.padding(12.dp).widthIn(max = 416.dp).fillMaxWidth().pocketOverlaySurface()
                .clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceColorAtElevation(4.dp))
                .then(if (interactive) Modifier.testTag("file-context-menu") else Modifier)
                .then(if (interactive) Modifier.focusRequester(focus)
                    .onPreviewKeyEvent { isBindableKey(it.nativeKeyEvent.keyCode) }
                    .focusable().pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.pressed }) opening.active = false
                            }
                        }
                    } else Modifier)
        ) {
            Column(Modifier.padding(8.dp).pocketEnter(PocketMotion.Screen, menu.archiveSubmenu, animateInitial = false)) {
                val title = if (menu.archiveSubmenu) stringResource(R.string.context_archiver) else when (val subject = menu.subject) {
                    is ContextSubject.Item -> subject.name
                    is ContextSubject.Selection ->
                        pluralStringResource(R.plurals.context_selected_count, subject.count, subject.count)
                    ContextSubject.Directory -> stringResource(R.string.context_directory)
                    ContextSubject.Volumes -> stringResource(R.string.shared_storage)
                }
                if (!menu.archiveSubmenu && menu.subject is ContextSubject.Item) {
                    FileNameText(title, menu.subject.extension, interactive,
                        MaterialTheme.typography.titleMedium, Modifier.padding(horizontal = 8.dp))
                } else Text(
                    title, Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (menu.archiveSubmenu) {
                    val back = stringResource(R.string.browser_menu_back)
                    if (interactive) TextButton(onClick = onDismiss) { Text(back) }
                    else Box(Modifier.height(48.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        Text(back, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
                val hint = if (menu.archiveSubmenu) null else if (menu.practice) stringResource(R.string.context_test_menu) else bufferLabel
                if (hint != null) Text(hint, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                if (menu.top.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().pocketCursorGroup(icons, MaterialTheme.colorScheme.secondaryContainer)) {
                        menu.top.forEach { command ->
                            val enabled = menu.available(command)
                            val chosen = current == command
                            val label = stringResource(command.label)
                            Box(
                                Modifier.weight(1f).height(48.dp)
                                    .pocketCursorTarget(icons, command)
                                    .testTag("context-row-${command.name}")
                                    .semantics { selected = chosen }
                                    .then(if (interactive) Modifier.combinedClickable(
                                        enabled = enabled,
                                        onClickLabel = label,
                                        onLongClick = if (!menu.practice && command.canQuickTransfer) {
                                            { onChoose(command, true) }
                                        } else null,
                                        onClick = { onChoose(command, false) }
                                    ) else Modifier),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(painterResource(command.icon), label, Modifier.size(24.dp),
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.35f))
                            }
                        }
                    }
                    if (menu.lowerSlots > 0) {
                        HorizontalDivider(color = if (lower.isEmpty()) androidx.compose.ui.graphics.Color.Transparent
                            else MaterialTheme.colorScheme.outlineVariant)
                    }
                }
                if (menu.lowerSlots > 0) {
                    val rowHeight = with(LocalDensity.current) {
                        (MaterialTheme.typography.bodyLarge.lineHeight.toDp() + 16.dp).coerceAtLeast(48.dp)
                    }
                    LazyColumn(state = list, userScrollEnabled = interactive,
                        modifier = Modifier.weight(1f, fill = false).height(rowHeight * menu.lowerSlots)
                            .pocketEdge(navigation, MaterialTheme.colorScheme.secondaryContainer).pocketScrollIndicator(list, sideGutter = 4.dp)
                            .testTag("file-context-commands")) {
                        itemsIndexed(lower, key = { _, command -> command.name }) { index, command ->
                            val chosen by remember(navigation, index) { derivedStateOf { navigation.accepts(index) } }
                            Row(
                                Modifier.fillMaxWidth().height(rowHeight)
                                    .testTag("context-row-${command.name}")
                                    .semantics { selected = chosen }
                                    .then(if (interactive) Modifier.clickable { onChoose(command, false) } else Modifier)
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(painterResource(command.icon), null, Modifier.size(24.dp))
                                Text(
                                    stringResource(command.label),
                                    Modifier.padding(start = 8.dp).then(if (chosen) Modifier.basicMarquee(
                                        iterations = Int.MAX_VALUE, initialDelayMillis = 850, repeatDelayMillis = 1_500
                                    ) else Modifier),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
        if (interactive && tooltip && focusedIcon != null) {
            val label = stringResource(focusedIcon.label)
            val quickLabel = if (quickBinding != null && menu.quickAvailable(focusedIcon)) {
                val operation = stringResource(if (focusedIcon == ContextCommand.COPY)
                    R.string.context_quick_copy else R.string.context_quick_move).lowercase()
                " · $quickBinding — $operation"
            } else ""
            Text(label + quickLabel,
                Modifier.align(Alignment.BottomCenter).padding(12.dp).testTag("context-tooltip")
                    .background(MaterialTheme.colorScheme.inverseSurface, MaterialTheme.shapes.small)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.bodySmall)
        }
    }
}
