package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.key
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.writePermits
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.ZipArchive
import com.famicombro.pocketcommander.filesystem.archiveFormat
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
    SHARE(R.string.context_share),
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
        SHARE -> R.drawable.ic_context_share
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
        fun from(panel: PanelState, targets: List<OperationSource>): ContextSubject {
            if (panel.location == BrowserLocation.Volumes) return Volumes
            if (targets.isEmpty()) return Directory
            if (panel.selectedIds.isNotEmpty()) return Selection(targets.size)
            val item = targets.single().item
            return Item(item.name, item.fileExtension())
        }
    }
}

internal fun contextTargets(panel: PanelState, entry: PanelEntry?): List<OperationSource> {
    val directory = panel.location ?: return emptyList()
    if (panel.status != ReadStatus.READY || directory == BrowserLocation.Volumes) return emptyList()
    val selected = panel.selectedIds
    if (selected.isEmpty()) {
        val item = (entry as? PanelEntry.File)?.item ?: return emptyList()
        return listOf(OperationSource(directory, item))
    }
    return buildList {
        for (item in panel.files) {
            if (item.resource.id in selected) add(OperationSource(directory, item))
        }
    }
}

internal fun canShareTargets(items: List<OperationSource>): Boolean =
    items.isNotEmpty() && items.all { source ->
        val parent = source.parent
        !source.item.isDirectory && (parent !is BrowserLocation.Archive ||
            archiveFormat(parent.source.item.name) == ZipArchive)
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
    val canShare: Boolean = false,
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
    val lowerSlots get() = commands.size.coerceAtMost(4)
    val commands get() = if (archiveSubmenu) archiveActions.filter(::applicable)
        else ContextCommand.entries.filter { it !in topCommands && applicable(it) }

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

    private fun applicable(command: ContextCommand): Boolean {
        if (archiveSubmenu) return command in archiveActions && (command != ContextCommand.ZIP_CREATE || canCreate)
        if (insideArchive && command !in listOf(ContextCommand.SHARE, ContextCommand.ARCHIVER, ContextCommand.PROPERTIES,
                ContextCommand.SELECT_ALL, ContextCommand.CLEAR_SELECTION)) return false
        val hasItems = subject is ContextSubject.Item || subject is ContextSubject.Selection
        return when (command) {
            ContextCommand.COPY, ContextCommand.PROPERTIES -> hasItems
            ContextCommand.MOVE, ContextCommand.DELETE -> hasItems
            ContextCommand.PASTE -> !searchResults
            ContextCommand.SELECT_ALL -> canSelectAll
            ContextCommand.SELECT_EXTENSION -> canSelectExtension
            ContextCommand.CLEAR_SELECTION -> subject is ContextSubject.Selection
            ContextCommand.CREATE_FOLDER -> !searchResults && canCreate
            ContextCommand.QUICK_FOLDERS -> practice && !searchResults
            ContextCommand.GO_TO_FOLDER -> searchResults && canGoToFolder
            ContextCommand.ADD_FAVORITE -> canAddFavorite && !searchResults
            ContextCommand.RENAME -> hasItems && canRename
            ContextCommand.OPEN_WITH -> hasItems && canOpenWith
            ContextCommand.SHARE -> hasItems && !practice && canShare
            ContextCommand.ARCHIVER -> archiveActions.any { it != ContextCommand.ZIP_CREATE || canCreate }
            else -> false
        }
    }

    fun available(command: ContextCommand): Boolean = applicable(command) && when (command) {
        ContextCommand.MOVE -> practice || access.move
        ContextCommand.DELETE -> practice || access.delete
        ContextCommand.PASTE -> practice || access.paste
        ContextCommand.CREATE_FOLDER, ContextCommand.ZIP_CREATE -> practice || access.create
        ContextCommand.RENAME -> practice || access.rename
        else -> true
    }

    fun updateAccess(forSession: Long, available: ContextAccess): ContextMenuState {
        if (session != forSession) return this
        return copy(access = available, cursor = selected)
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
    val quickMove: Boolean = quick,
    val move: Boolean = delete
)

// One pass only: a refusal is reused just like a grant.
internal class ContextDirectoryAccess(private val probe: suspend (BrowserLocation) -> Boolean) {
    private val checked = mutableMapOf<BrowserLocation, Boolean>()

    suspend fun canWrite(location: BrowserLocation?): Boolean =
        location != null && checked.getOrPut(location) { probe(location) }
}

internal fun canOfferContextWrite(location: BrowserLocation?): Boolean = when (location) {
    is BrowserLocation.Private, is BrowserLocation.Saf -> true
    is BrowserLocation.Shared -> !location.volume.readOnly
    is BrowserLocation.Adb -> writePermits.canWriteIn(location.mode, location.parts)
    else -> false
}

internal suspend fun probeContextAccess(
    storage: OperationStorage, initial: ContextMenuState, items: List<OperationSource>,
    target: BrowserLocation?, oppositeLocation: BrowserLocation?, hasBuffer: Boolean,
    publish: (ContextAccess) -> Boolean
) {
    val knownCreate = target is BrowserLocation.Adb && canOfferContextWrite(target)
    val ready = ContextAccess(create = knownCreate, paste = knownCreate && hasBuffer)
    if (!publish(ready)) return
    val directories = ContextDirectoryAccess { location ->
        contextProbe { canOfferContextWrite(location) && storage.canCreateIn(location) }
    }
    val create = withContext(Dispatchers.IO) {
        target is BrowserLocation.Adb && knownCreate ||
            target !is BrowserLocation.Adb && directories.canWrite(target)
    }
    val destinationAccess = ready.copy(create = create, paste = hasBuffer && create)
    if (!publish(destinationAccess)) return
    val quick = withContext(Dispatchers.IO) {
        items.isNotEmpty() && !initial.insideArchive && if (oppositeLocation == target) {
            create
        } else {
            directories.canWrite(oppositeLocation)
        }
    }
    val transferAccess = destinationAccess.copy(quick = quick)
    if (!publish(transferAccess)) return
    val available = withContext(Dispatchers.IO) {
        val delete = items.isNotEmpty() && !initial.insideArchive &&
            contextProbe { storage.canRemoveSources(items) }
        val rename = initial.canRename && items.firstOrNull()?.let { source ->
            if (source.parent is BrowserLocation.Saf) contextProbe { storage.canRenameSafSources(items) }
            else delete && if (source.parent == target) create else directories.canWrite(source.parent)
        } == true
        val hasSafSource = items.any { it.parent is BrowserLocation.Saf }
        val move = delete || hasSafSource && !initial.insideArchive &&
            contextProbe { storage.canStageMoveSources(items) }
        val quickMove = quick && items.any { it.parent != oppositeLocation } &&
            (delete || move && contextProbe { storage.canStageMoveSources(items, oppositeLocation) })
        transferAccess.copy(delete = delete, rename = rename, move = move, quickMove = quickMove)
    }
    publish(available)
}

internal suspend fun canDispatchContext(
    storage: OperationStorage, choice: ContextInvocation, destination: BrowserLocation?,
    items: List<OperationSource>, hasBuffer: Boolean
): Boolean {
    return withContext(Dispatchers.IO) {
        contextProbe {
            when {
                choice.quick -> destination != null && storage.canPasteIn(destination) &&
                    (choice.command != ContextCommand.MOVE || (items.any { it.parent != destination } &&
                        storage.canStageMoveSources(items, destination)))
                choice.command == ContextCommand.PASTE -> hasBuffer && destination != null &&
                    storage.canPasteIn(destination)
                choice.command == ContextCommand.CREATE_FOLDER || choice.command == ContextCommand.ZIP_CREATE ->
                    destination != null && storage.canCreateIn(destination)
                choice.command == ContextCommand.RENAME -> items.firstOrNull()?.let {
                    if (it.parent is BrowserLocation.Saf) storage.canRenameSafSources(items)
                    else storage.canCreateIn(it.parent) && storage.canRemoveSources(items)
                } == true
                choice.command == ContextCommand.MOVE -> storage.canStageMoveSources(items)
                choice.command == ContextCommand.DELETE -> storage.canRemoveSources(items)
                else -> true
            }
        }
    }
}

private suspend fun contextProbe(check: suspend () -> Boolean): Boolean = try {
    check()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

internal data class ContextMenuResult(val menu: ContextMenuState?, val invocation: ContextInvocation? = null)

internal data class ContextInvocation(val command: ContextCommand, val quick: Boolean = false)

@Composable
private fun rememberContextList(archiveSubmenu: Boolean): LazyListState {
    val main = remember { LazyListState() }
    // Keep the parent's exact index and pixel offset while browsing archive actions.
    return if (archiveSubmenu) remember { LazyListState() } else main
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
    val list = rememberContextList(menu.archiveSubmenu)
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
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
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
                    else Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        Text(back, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
                val hint = if (menu.archiveSubmenu) null else if (menu.practice) stringResource(R.string.context_test_menu) else bufferLabel
                if (hint != null) Text(hint, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                if (menu.top.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().pocketCursorGroup(icons, pocketColors.cursor)) {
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
                            else pocketColors.divider)
                    }
                }
                if (menu.lowerSlots > 0) {
                    val rowHeight = with(LocalDensity.current) {
                        (MaterialTheme.typography.bodyLarge.lineHeight.toDp() + 16.dp).coerceAtLeast(48.dp)
                    }
                    LazyColumn(state = list, userScrollEnabled = interactive,
                        modifier = Modifier.weight(1f, fill = false).height(rowHeight * menu.lowerSlots)
                            .pocketEdge(navigation, pocketColors.cursor).pocketScrollIndicator(list, sideGutter = 4.dp)
                            .testTag("file-context-commands")) {
                        itemsIndexed(lower, key = { _, command -> command.name }) { index, command ->
                            val chosen by remember(navigation, index) { derivedStateOf { navigation.accepts(index) } }
                            val enabled = menu.available(command)
                            val color = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.35f) }
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = rowHeight)
                                    .testTag("context-row-${command.name}")
                                    .semantics { selected = chosen }
                                    .then(if (interactive) Modifier.clickable(enabled = enabled) { onChoose(command, false) } else Modifier)
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(painterResource(command.icon), null, Modifier.size(24.dp), tint = color)
                                Text(
                                    stringResource(command.label),
                                    Modifier.padding(start = 8.dp).then(if (chosen) Modifier.basicMarquee(
                                        iterations = Int.MAX_VALUE, initialDelayMillis = 850, repeatDelayMillis = 1_500
                                    ) else Modifier),
                                    color = color, maxLines = 1, overflow = TextOverflow.Ellipsis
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
