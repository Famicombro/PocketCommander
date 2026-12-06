package com.famicombro.pocketcommander.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputMode
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedStorageAccess

@Composable
internal fun FileManagerScreen(
    browser: BrowserViewModel,
    modifier: Modifier = Modifier,
    input: AndroidInputAdapter,
    onExit: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val access = remember(context) { SharedStorageAccess(context) }
    val state by browser.state.collectAsState()
    var pickerPanel by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedLegacyPermission by rememberSaveable { mutableStateOf(false) }
    var sourceError by remember { mutableStateOf<Int?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val panel = pickerPanel?.let(PanelId::valueOf)
        pickerPanel = null
        if (uri != null && panel != null) {
            if (uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) {
                browser.navigate(panel, BrowserLocation.Saf(uri.toString(), DocumentsContract.getTreeDocumentId(uri)))
            } else {
                sourceError = R.string.browser_saf_error
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestedLegacyPermission = true
        browser.checkSources(openGrantedRoot = true)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        browser.checkSources(openGrantedRoot = true)
    }

    fun requestAccess() {
        sourceError = null
        browser.expectSharedAccess(state.active)
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !requestedLegacyPermission) {
                permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
            } else {
                try {
                    settings.launch(access.settingsIntent())
                } catch (e: ActivityNotFoundException) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw e
                    settings.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        } catch (_: ActivityNotFoundException) {
            browser.cancelSharedAccessRequest()
            sourceError = R.string.storage_settings_error
        } catch (_: SecurityException) {
            browser.cancelSharedAccessRequest()
            sourceError = R.string.storage_settings_error
        }
    }

    var menu by rememberSaveable { mutableStateOf<MenuPage?>(null) }
    var cursor by rememberSaveable { mutableIntStateOf(0) }
    var contextMenu by remember { mutableStateOf<ContextMenuState?>(null) }
    var restoreBrowserFocus by remember { mutableStateOf(false) }
    val browserFocus = remember { FocusRequester() }
    val rows = remember { PanelEntriesCache() }
    val visibleRows = remember { mutableMapOf<PanelId, Pair<Long, Int>>() }

    fun show(page: MenuPage?) {
        if (contextMenu != null) return
        input.stopRepeating()
        browser.endSelectionHold()
        menu = page
        cursor = 0
    }

    fun closeOrBack() {
        show(if (menu == MenuPage.MAIN) null else MenuPage.MAIN)
    }

    fun openContext(target: PanelEntry.File? = null, touchedPanel: PanelId? = null) {
        if (menu != null || contextMenu != null) return
        val snapshot = browser.state.value
        val active = snapshot.active
        val activePanel = snapshot.panel(active)
        val id = if (activePanel.selectedIds.isNotEmpty()) active else touchedPanel ?: active
        val touched = snapshot.panel(id)
        val panel = if (id == active) touched else touched.copy(selectedIds = emptySet())
        val entry = target ?: rows.read(id, snapshot).let { entries ->
            entries.firstOrNull { it.id == panel.cursorId } ?: entries.firstOrNull()
        }
        input.stopRepeating()
        browser.endSelectionHold()
        contextMenu = ContextMenuState(ContextSubject.from(panel, entry))
    }

    fun applyContext(result: ContextMenuResult) {
        if (contextMenu == null) return
        contextMenu = result.menu
        if (result.menu == null) {
            input.stopRepeating()
            restoreBrowserFocus = true
        }
        result.preview?.let {
            val label = resources.getString(it.command.label)
            Toast.makeText(context, resources.getString(R.string.context_test_result, label), Toast.LENGTH_SHORT).show()
        }
    }

    fun choices(page: MenuPage): List<MenuChoice> {
        val active = browser.state.value.active
        return when (page) {
            MenuPage.MAIN -> listOf(
                MenuChoice(R.string.browser_sources) { show(MenuPage.SOURCES) },
                MenuChoice(R.string.browser_settings) { show(MenuPage.SETTINGS) },
                MenuChoice(R.string.input_settings) { show(null); input.show(InputMode.SETTINGS) },
                MenuChoice(R.string.browser_display) { show(MenuPage.DISPLAY) },
                MenuChoice(R.string.browser_refresh) { show(null); browser.refresh(active) },
                MenuChoice(R.string.browser_exit) { show(null); onExit() }
            )
            MenuPage.SOURCES -> buildList {
                add(MenuChoice(R.string.shared_storage) {
                    show(null)
                    browser.navigate(active, BrowserLocation.Volumes)
                    browser.checkSources()
                })
                add(MenuChoice(R.string.browser_private) {
                    show(null)
                    browser.navigate(active, BrowserLocation.Private())
                })
                add(MenuChoice(R.string.choose_storage_folder) {
                    show(null)
                    sourceError = null
                    pickerPanel = active.name
                    try {
                        picker.launch(null)
                    } catch (_: ActivityNotFoundException) {
                        pickerPanel = null
                        sourceError = R.string.browser_saf_error
                    } catch (_: SecurityException) {
                        pickerPanel = null
                        sourceError = R.string.browser_saf_error
                    }
                })
                if (browser.state.value.access == SharedAccessStatus.PERMISSION_REQUIRED) {
                    add(MenuChoice(R.string.allow_shared_storage) { show(null); requestAccess() })
                }
                add(MenuChoice(R.string.browser_refresh) { show(null); browser.refresh(active) })
                add(MenuChoice(R.string.browser_history_back) { show(null); browser.goBack(active) })
            }
            MenuPage.DISPLAY -> listOf(
                DisplayMode.AUTO to R.string.browser_mode_auto,
                DisplayMode.SINGLE to R.string.browser_mode_single,
                DisplayMode.DUAL to R.string.browser_mode_dual
            ).map { (mode, label) ->
                MenuChoice(label, selected = mode == browser.state.value.mode) {
                    browser.setDisplay(mode)
                    show(null)
                }
            }
            MenuPage.SETTINGS -> listOf(
                MenuChoice(R.string.input_settings) { show(null); input.show(InputMode.SETTINGS) },
                MenuChoice(R.string.input_diagnostics) { show(null); input.show(InputMode.DIAGNOSTICS) },
                MenuChoice(R.string.input_reset) { show(MenuPage.RESET) },
                MenuChoice(R.string.browser_exit) { show(null); onExit() }
            )
            MenuPage.RESET -> listOf(
                MenuChoice(android.R.string.cancel) { show(MenuPage.SETTINGS) },
                MenuChoice(R.string.input_confirm_reset) { input.resetAllLayouts(); show(MenuPage.SETTINGS) }
            )
        }
    }

    val handleInput by rememberUpdatedState<(InputAction) -> Boolean> handler@{ action ->
        contextMenu?.let {
            applyContext(it.handle(action))
            return@handler true
        }
        val snapshot = browser.state.value
        val id = snapshot.active
        val panel = snapshot.panel(id)
        val page = menu
        val command = browserCommand(action, page != null)
        if (page != null) {
            val options = choices(page)
            when (command) {
                BrowserCommand.MENU_UP -> cursor = (cursor - 1).coerceAtLeast(0)
                BrowserCommand.MENU_DOWN -> cursor = (cursor + 1).coerceAtMost(options.lastIndex)
                BrowserCommand.MENU_OPEN -> options.getOrNull(cursor)?.choose?.invoke()
                BrowserCommand.MENU_CLOSE -> closeOrBack()
                else -> Unit
            }
        } else {
            when (command) {
                BrowserCommand.UP, BrowserCommand.DOWN, BrowserCommand.PAGE_UP, BrowserCommand.PAGE_DOWN,
                BrowserCommand.OPEN, BrowserCommand.SELECT -> {
                    val entries = rows.read(id, snapshot)
                    val current = entries.firstOrNull { it.id == panel.cursorId } ?: entries.firstOrNull()
                    val step = visibleRows[id]?.takeIf { it.first == panel.request }?.second?.coerceAtLeast(1) ?: 1
                    when (command) {
                        BrowserCommand.OPEN -> browser.openEntry(id, current)
                        BrowserCommand.SELECT -> browser.beginSelectionHold(id, current)
                        BrowserCommand.UP -> browser.moveCursor(entries, -1)
                        BrowserCommand.DOWN -> browser.moveCursor(entries, 1)
                        BrowserCommand.PAGE_UP -> browser.moveCursor(entries, -step)
                        BrowserCommand.PAGE_DOWN -> browser.moveCursor(entries, step)
                        else -> Unit
                    }
                }
                BrowserCommand.HISTORY -> browser.goBack(id)
                BrowserCommand.FIRST -> browser.activate(PanelId.FIRST)
                BrowserCommand.SECOND -> browser.activate(PanelId.SECOND)
                BrowserCommand.MENU -> show(MenuPage.MAIN)
                BrowserCommand.CONTEXT_MENU -> openContext()
                else -> Unit
            }
        }
        true
    }
    DisposableEffect(input) {
        input.browserHandler = { handleInput(it) }
        input.onSelectionEnded = browser::endSelectionHold
        onDispose {
            browser.endSelectionHold()
            input.browserHandler = null
            input.onSelectionEnded = null
        }
    }

    BackHandler(enabled = contextMenu != null || menu != null || state.panel(state.active).history.isNotEmpty()) {
        when {
            contextMenu != null -> applyContext(ContextMenuResult(null))
            menu != null -> closeOrBack()
            else -> browser.goBack(browser.state.value.active)
        }
    }
    LaunchedEffect(restoreBrowserFocus, contextMenu) {
        if (restoreBrowserFocus && contextMenu == null && menu == null) {
            browserFocus.requestFocus()
            restoreBrowserFocus = false
        }
    }
    Box(modifier.fillMaxSize()) {
        val underlying = if (contextMenu == null) Modifier else Modifier.clearAndSetSemantics { }
        Column(underlying.fillMaxSize().padding(horizontal = 4.dp)) {
            BrowserToolbar(
                state.active,
                onSources = { show(MenuPage.SOURCES) },
                onDisplay = { show(MenuPage.DISPLAY) },
                onSettings = { show(MenuPage.SETTINGS) },
                onPanel = { if (contextMenu == null) browser.activate(it) }
            )

            val page = menu
            if (page != null) {
                val options = choices(page)
                val menuList = rememberLazyListState()
                LaunchedEffect(page, cursor) {
                    val visible = menuList.layoutInfo.visibleItemsInfo
                    if (cursor !in visible.map { it.index }) menuList.scrollToItem(cursor)
                }
                Text(stringResource(page.title), style = MaterialTheme.typography.titleLarge)
                if (page == MenuPage.RESET) Text(stringResource(R.string.input_reset_all_confirm))
                LazyColumn(state = menuList, modifier = Modifier.weight(1f, fill = false)) {
                    itemsIndexed(options) { index, item ->
                        val background = if (index == cursor) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface
                        Text(
                            text = (if (item.selected) "✓ " else "") + stringResource(item.title),
                            modifier = Modifier.fillMaxWidth().background(background)
                                .clickable(onClick = item.choose).padding(12.dp)
                        )
                    }
                }
            } else {
                sourceError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }

                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(bottom = 4.dp).focusRequester(browserFocus).focusable()) {
                    val dual = showTwoPanels(state.mode, maxWidth.value, maxHeight.value)
                    LaunchedEffect(dual, state.volumeStatus) { if (dual) browser.showBoth() }
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (id in if (dual) PanelId.entries else listOf(state.active)) {
                            key(id) {
                                FilePanel(
                                    id = id,
                                    state = state.panel(id),
                                    active = state.active == id,
                                    entries = rows.read(id, state),
                                    volumes = state.volumes,
                                    volumeStatus = state.volumeStatus,
                                    legacyUnavailable = state.access == SharedAccessStatus.LEGACY_UNAVAILABLE,
                                    inputBlocked = contextMenu != null,
                                    onActivate = { if (contextMenu == null) browser.activate(id) },
                                    onOpen = { entry ->
                                        if (contextMenu == null) {
                                            browser.activate(id)
                                            browser.setCursor(id, entry.id)
                                            browser.openEntry(id, entry)
                                        }
                                    },
                                    onContext = { entry -> openContext(entry, id) },
                                    onToggleSelection = { entry -> if (contextMenu == null) browser.toggleSelection(id, entry) },
                                    onKeepCursorVisible = { if (contextMenu == null) browser.setCursor(id, it) },
                                    onVisibleCount = { visibleRows[id] = state.panel(id).request to it },
                                    onPosition = { location, request, position ->
                                        browser.rememberPosition(id, location, request, position)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
        contextMenu?.let { current ->
            BrowserContextMenu(
                current,
                onDismiss = { applyContext(ContextMenuResult(null)) },
                onChoose = { command ->
                    contextMenu?.let { applyContext(it.choose(command)) }
                }
            )
        }
    }
}

private data class MenuChoice(val title: Int, val selected: Boolean = false, val choose: () -> Unit)

private enum class MenuPage(val title: Int) {
    MAIN(R.string.input_app_menu),
    SOURCES(R.string.browser_sources),
    DISPLAY(R.string.browser_display),
    SETTINGS(R.string.browser_settings),
    RESET(R.string.input_reset)
}
