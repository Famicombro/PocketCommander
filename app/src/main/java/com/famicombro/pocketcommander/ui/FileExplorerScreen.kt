package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.AppLanguage
import com.famicombro.pocketcommander.AppLanguageSettings
import com.famicombro.pocketcommander.ui.theme.ThemeMode
import com.famicombro.pocketcommander.ui.theme.SavedTheme
import com.famicombro.pocketcommander.ui.theme.ThemeCategory
import com.famicombro.pocketcommander.ui.theme.themeSources
import com.famicombro.pocketcommander.ui.theme.licenseBlocks
import kotlinx.coroutines.withContext
import com.famicombro.pocketcommander.ui.theme.DefaultFirstPanel
import com.famicombro.pocketcommander.ui.theme.DefaultSecondPanel
import androidx.compose.ui.graphics.Color

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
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
import com.famicombro.pocketcommander.input.HotkeyAction
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.widget.Toast
import android.os.Build
import android.os.SystemClock
import com.famicombro.pocketcommander.filesystem.writePermits
import com.famicombro.pocketcommander.filesystem.TREE_MODES
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.famicombro.pocketcommander.BuildConfig
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.ConflictChoice
import com.famicombro.pocketcommander.filesystem.isSupportedArchive
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedStorageAccess
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.AdbSession
import com.famicombro.pocketcommander.filesystem.AdbStatus
import com.famicombro.pocketcommander.filesystem.ReadMode
import com.famicombro.pocketcommander.filesystem.RootSession
import com.famicombro.pocketcommander.filesystem.RootStatus
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun FileManagerScreen(
    browser: BrowserViewModel,
    modifier: Modifier = Modifier,
    input: AndroidInputAdapter,
    onExit: () -> Unit,
    practiceMode: BrowserPracticeMode? = null,
    launchExternal: ((Intent) -> Unit)? = null
) {
    val stateHolder = rememberSaveableStateHolder()
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val favorites = remember(context) { FavoriteFolders.get(context) }
    val favoriteAccess = remember(context) { FavoriteAccess(context) }
    fun addFavorite(folder: BrowserLocation) {
        scope.launch {
            val title = resources.getString(R.string.favorite_folders)
            try {
                if (favoriteAccess.add(favorites, folder, resources.getString(R.string.browser_private))) {
                    browser.operations.notifySuccess(title, resources.getString(R.string.favorite_added))
                } else browser.operations.notifyFailure(title, resources.getString(R.string.favorite_duplicate))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                browser.operations.notifyFailure(title, resources.getString(R.string.favorite_unavailable))
            }
        }
    }
    val request = browser.zipDestination?.takeIf { it.browsing }
    var warnExport by remember { mutableStateOf(false) }
    if (browser.operations.pendingRestore != null) {
        ControllerConfirmationDialog(input, appText(R.string.settings_confirm),
            appText(R.string.settings_restore), input.cancelLabel(),
            onConfirm = { browser.confirmRestore(input.devices) }, onCancel = browser.operations::cancelRestore) {
            Text(appText(R.string.settings_replace))
        }
    }
    if (warnExport) {
        ControllerConfirmationDialog(input, appText(R.string.settings_export),
            appText(R.string.pc_confirm), input.cancelLabel(), onConfirm = {
                warnExport = false
                browser.pickThemePath(settings = SettingsPath.EXPORT)
            }, onCancel = { warnExport = false }) {
            Text(appText(R.string.settings_private))
        }
    }
    val themeRequest = browser.themePicker
    if (request == null && themeRequest == null) {
        stateHolder.SaveableStateProvider("files") {
            FileExplorerContent(browser, modifier, input, onExit, practiceMode, launchExternal,
                onAddFavorite = ::addFavorite, onBackup = { warnExport = true })
        }
    } else {
        key(request, themeRequest) {
            val pickerScope = rememberCoroutineScope()
            val storage = remember(context) { OperationStorage(context) }
            val picker = remember(browser) { browser.createFolderBrowser(pickerScope, documents = themeRequest) }
            LaunchedEffect(picker) { browser.initializeFolderBrowser(picker, request?.archive?.parent) }
            FileExplorerContent(picker, modifier, input, onExit = {
                input.stopRepeating()
                if (themeRequest != null) browser.finishThemePicker(themeRequest, storage)
                else browser.backFromZipDestination(requireNotNull(request))
            }, onChooseDestination = { folder ->
                input.stopRepeating()
                if (themeRequest != null) browser.finishThemePicker(themeRequest, storage, folder = folder)
                else browser.confirmZipDestination(requireNotNull(request), storage, folder, browser.verifyExtractedFiles.value)
            }, themePicker = themeRequest, onChooseTheme = { file ->
                input.stopRepeating()
                if (themeRequest != null) browser.finishThemePicker(themeRequest, storage, file = file)
            })
        }
    }
}

@Composable
private fun FileExplorerContent(
    browser: BrowserViewModel,
    modifier: Modifier,
    input: AndroidInputAdapter,
    onExit: () -> Unit,
    practiceMode: BrowserPracticeMode? = null,
    launchExternal: ((Intent) -> Unit)? = null,
    onChooseDestination: ((BrowserLocation) -> Unit)? = null,
    themePicker: ThemePicker? = null,
    onBackup: () -> Unit = {},
    onChooseTheme: ((OperationSource) -> Unit)? = null,
    onAddFavorite: ((BrowserLocation) -> Unit)? = null
) {
    val activityContext = LocalContext.current
    val context = activityContext.applicationContext
    val resources = LocalResources.current
    val practice = practiceMode != null
    val choosingFolder = onChooseDestination != null
    val importingTheme = themePicker?.importing == true
    val access = remember(context) { SharedStorageAccess(context) }
    val operationStorage = remember(context) { OperationStorage(context) }
    val favoriteAccess = remember(context) { FavoriteAccess(context) }
    val homeCatalog = remember(favoriteAccess) { HomeCatalog(favoriteAccess) }
    val operations = browser.operations
    val operationScope = rememberCoroutineScope()
    val updates = remember(context) { UpdateHistory(context) }
    var updateResult by remember { mutableStateOf<UpdateResult?>(null) }
    var checking by remember { mutableStateOf(false) }
    val browserSnapshot = browser.state.collectAsState()
    val state by remember(browserSnapshot) {
        derivedStateOf(structuralEqualityPolicy()) { BrowserChrome.from(browserSnapshot.value) }
    }
    val appearance by browser.appearance.collectAsState()
    val fontSize = LocalFontSize.current
    val motion by browser.panelMotion.collectAsState()
    val startupDestination by browser.startupDestination.collectAsState()
    var pickerPanel by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedLegacyPermission by rememberSaveable { mutableStateOf(false) }
    var sourceError by remember { mutableStateOf<Int?>(null) }
    val showIconLabels by browser.showIconLabels.collectAsState()
    val verifyExtractedFiles by browser.verifyExtractedFiles.collectAsState()
    var twoPanelsVisible by remember { mutableStateOf(false) }
    val searchSession = browser.search.session
    val zipDestination = browser.zipDestination
    var permissionPrompt by rememberSaveable { mutableStateOf(false) }
    var grantFocused by rememberSaveable { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val panel = pickerPanel?.let(PanelId::valueOf)
        pickerPanel = null
        if (result.resultCode == android.app.Activity.RESULT_OK && panel != null && !practice) {
            operationScope.launch {
                val location = access.selectedTree(result.data, requireWrite = choosingFolder && !importingTheme)
                if (!browser.acceptSafSelection(panel, location)) {
                    sourceError = R.string.browser_saf_error
                }
            }
        }
    }

    fun writableDestination(panel: BrowserPanelChrome): BrowserLocation? =
        panel.location.zipWritableLocation()?.takeIf {
            panel.status == ReadStatus.READY && access.hasDestinationWriteAccess(it)
        }

    fun chooseCurrentDestination() {
        if (importingTheme) return
        writableDestination(BrowserPanelChrome.from(browser.state.value.let { it.panel(it.active) }))?.let { onChooseDestination?.invoke(it) }
    }
    fun chooseZipDestination(request: ZipDestinationRequest, choice: ZipDestinationChoice) {
        if (browser.zipDestination !== request || !request.enabled(choice)) return
        input.stopRepeating()
        if (choice == ZipDestinationChoice.PICK) browser.openZipPicker(request)
        else request.location(choice)?.let { browser.confirmZipDestination(request, operationStorage, it, verifyExtractedFiles) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requestedLegacyPermission = true
        browser.checkSources(openGrantedRoot = true)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        browser.checkSources(openGrantedRoot = true)
    }
    val apkSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        operations.apkSettingsReturned(context)
    }

    fun launchFileIntent(intent: Intent) {
        if (launchExternal != null) launchExternal(intent) else activityContext.startActivity(intent)
    }

    fun advanceApkInstall(request: FileOperationDialog.InstallApk) {
        operations.advanceApkInstall(context, request) { apkSettings.launch(it) }
    }

    val apkRequest = operations.dialog as? FileOperationDialog.InstallApk
    LaunchedEffect(apkRequest, apkRequest?.stage) {
        if (apkRequest != null) operations.prepareApkInstall(
            context, operationStorage, apkRequest, { input.mode == InputMode.BROWSER }, ::launchFileIntent
        )
    }

    LaunchedEffect(browser, practice) { if (!practice) browser.checkSources() }

    fun requestAccess(panel: PanelId = state.active, openRoot: Boolean = true) {
        if (practice) return
        sourceError = null
        if (openRoot) browser.expectSharedAccess(panel)
        try {
            val legacyRequest = access.legacyPermissionRequest(requestedLegacyPermission)
            if (legacyRequest != null) {
                permission.launch(legacyRequest)
            } else {
                try {
                    settings.launch(access.settingsIntent())
                } catch (e: ActivityNotFoundException) {
                    settings.launch(access.fallbackSettingsIntent() ?: throw e)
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
    LaunchedEffect(menu) {
        if (menu == MenuPage.UPDATES && !checking && updateResult == null) {
            val saved = withContext(Dispatchers.IO) { updates.last() }
            if (!checking && updateResult == null) updateResult = saved
        }
    }
    var cursor by rememberSaveable { mutableIntStateOf(0) }
    val licenseAsset = menu?.licenseAsset
    var licenseRows by remember(licenseAsset) { mutableStateOf(emptyList<MenuChoice>()) }
    LaunchedEffect(licenseAsset) {
        if (licenseAsset != null) {
            licenseRows = try {
                withContext(Dispatchers.IO) {
                    context.assets.licenseBlocks(licenseAsset).map { block ->
                        MenuChoice(R.string.theme_credits, detailText = block) {}
                    }
                }
            } catch (_: java.io.IOException) {
                listOf(MenuChoice(R.string.theme_license_error) {})
            }
        }
    }
    var menuTrail by rememberSaveable(
        stateSaver = listSaver<List<Int>, Int>(save = { it }, restore = { it.toList() })
    ) { mutableStateOf(emptyList()) }
    var toolbarFocus by rememberSaveable { mutableStateOf<ToolbarItem?>(null) }
    var lastToolbarFocus by rememberSaveable { mutableStateOf(ToolbarItem.HOME) }
    var contextMenu by remember { mutableStateOf<ContextMenuState?>(null) }
    var nextContextSession by remember { mutableLongStateOf(0L) }
    var contextAccessRevision by remember { mutableLongStateOf(0L) }
    var contextDispatch by remember { mutableStateOf<Job?>(null) }
    var contextItems by remember { mutableStateOf(emptyList<OperationSource>()) }
    var contextPanel by remember { mutableStateOf(PanelId.FIRST) }
    var contextDirectory by remember { mutableStateOf<BrowserLocation?>(null) }
    var contextExtensionItem by remember { mutableStateOf<String?>(null) }
    val favorites = remember(context) { FavoriteFolders.get(context) }
    val favoriteEntries by favorites.entries.collectAsState()
    var favoriteAvailability by remember { mutableStateOf<Map<FavoriteTarget, Boolean>>(emptyMap()) }
    var favoritePanel by rememberSaveable { mutableStateOf<PanelId?>(null) }
    var settingsPanel by rememberSaveable { mutableStateOf<PanelId?>(null) }
    val adbStatus by AdbSession.status.collectAsState()
    var pendingAdb by rememberSaveable { mutableStateOf<String?>(null) }
    val shizukuMode by AdbSession.mode.collectAsState()
    val rootStatus by RootSession.status.collectAsState()
    val writing by writePermits.state.collectAsState()
    LaunchedEffect(writing) {
        if (!practice && !choosingFolder && writing.isNotEmpty()) browser.retrySharedAccess()
    }
    var writePrompt by remember { mutableStateOf<ReadMode?>(null) }
    var rootPrompt by remember { mutableStateOf<ReadMode?>(null) }
    var favoriteMenu by remember { mutableStateOf(FavoriteMenuState()) }
    var favoriteEdit by remember { mutableStateOf<FavoriteNameDraft?>(null) }
    var favoriteRemoval by remember { mutableStateOf<Set<FavoriteTarget>?>(null) }
    var removeFavoriteFocused by remember { mutableStateOf(false) }
    var favoriteOpenJob by remember { mutableStateOf<Job?>(null) }
    var sdPresent by remember { mutableStateOf(false) }
    var usbDetected by remember { mutableStateOf<List<FavoriteUsb>>(emptyList()) }
    var mountRevision by remember { mutableIntStateOf(0) }
    val showingHome = state.first.location == BrowserLocation.Home || state.second.location == BrowserLocation.Home
    val observeMounts = (favoritePanel != null || showingHome) && !practice
    DisposableEffect(observeMounts) {
        val receiver = if (observeMounts) object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                mountRevision++
                browser.checkSources()
            }
        } else null
        if (receiver != null) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_REMOVED)
                addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
                addDataScheme("file")
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        onDispose { if (receiver != null) context.unregisterReceiver(receiver) }
    }
    var homeEntries by remember(homeCatalog) { mutableStateOf<List<HomeEntry>>(emptyList()) }
    LaunchedEffect(homeCatalog, showingHome, state.volumes, state.volumeStatus, favoriteEntries, mountRevision) {
        if (showingHome && !practice) homeEntries = homeCatalog.entries(state.volumes, favoriteEntries)
    }
    fun searchScopes() = searchScopeOptions(
        homeEntries, browser.state.value.volumes, resources.getString(R.string.browser_search_all_drives)
    )
    LaunchedEffect(favoritePanel, state.volumes, state.volumeStatus, state.access, mountRevision) {
        if (favoritePanel != null && !practice) {
            val (sd, usb) = favoriteAccess.removableVolumes()
            sdPresent = sd
            usbDetected = usb
        }
    }
    LaunchedEffect(favoritePanel, favoriteEntries, state.access, state.volumes, state.volumeStatus) {
        if (favoritePanel == null) return@LaunchedEffect
        val volumes = if (favoriteEntries.any { it.target is FavoriteTarget.Shared }) favoriteAccess.mountedVolumes() else emptyList()
        for (entry in favoriteEntries) {
            favoriteAvailability = favoriteAvailability + (entry.target to (favoriteAccess.resolve(entry.target, volumes) != null))
        }
    }
    var restoreBrowserFocus by remember { mutableStateOf(false) }
    var restoreFavoriteFocus by remember { mutableStateOf(false) }
    val favoriteFocus = remember { FocusRequester() }
    val browserFocus = remember { FocusRequester() }
    val rows = remember { PanelEntriesCache() }
    val viewPrefs = remember(context) { PanelSortPreferences(context) }
    val views = remember(practice) {
        PanelId.entries.associateWith { mutableStateOf(if (practice) PanelView() else viewPrefs.readView(it)) }
    }
    val grids = remember { mutableMapOf<PanelId, GridRows>() }
    val visibleRows = remember { mutableMapOf<PanelId, Pair<Long, Int>>() }
    val pageTargets = remember { PanelId.entries.associateWith { mutableStateOf<PanelPageTarget?>(null) } }
    val listCursors = remember { mutableMapOf<BrowserList, PocketListCursor>() }
    fun reportList(which: BrowserList, cursor: PocketListCursor?) {
        if (cursor == null) listCursors.remove(which) else listCursors[which] = cursor
    }
    fun listReady(which: BrowserList, index: Int, key: Any? = null) = listCursors[which]?.canActivate(index, key) == true

    val presentedCursors = remember { mutableMapOf<PanelId, Pair<Long, (String) -> Boolean>>() }

    fun cursorReady(id: PanelId, request: Long, target: String?): Boolean {
        val presented = presentedCursors[id]?.takeIf { it.first == request }?.second
        return target == null || presented?.invoke(target) == true
    }
    val promptVisible = !practice && (writePrompt != null || rootPrompt != null ||
        permissionPrompt && state.access == SharedAccessStatus.PERMISSION_REQUIRED)

    LaunchedEffect(practice, state.access) {
        val status = state.access ?: return@LaunchedEffect
        if (practice || choosingFolder) return@LaunchedEffect
        if (browser.shouldPromptOnFirstAccess(status)) {
            input.stopRepeating()
            browser.endSelectionHold()
            permissionPrompt = true
        } else if (status != SharedAccessStatus.PERMISSION_REQUIRED) {
            permissionPrompt = false
        }
    }

    fun finishPermissionPrompt(grant: Boolean) {
        input.stopRepeating()
        writePrompt?.let { mode ->
            writePrompt = null
            grantFocused = false
            val connected = if (mode == ReadMode.SU) RootSession.status.value == RootStatus.READY
                else AdbSession.status.value == AdbStatus.READY && AdbSession.mode.value == mode
            if (grant && connected) writePermits.enable(mode)
            return
        }
        val mode = rootPrompt
        if (mode != null) {
            rootPrompt = null
            grantFocused = false
            if (grant && mode == ReadMode.SU) RootSession.enable(context.applicationInfo.sourceDir)
            if (grant && mode == ReadMode.SHIZUKU_ROOT) AdbSession.connect(mode)
            return
        }
        permissionPrompt = false
        if (grant && access.status() == SharedAccessStatus.PERMISSION_REQUIRED) requestAccess(openRoot = false)
    }

    fun changeMenu(page: MenuPage?, item: Int) {
        if (contextMenu != null) return
        if (page != MenuPage.SHIZUKU) pendingAdb = null
        if (menu == MenuPage.APPEARANCE) browser.savePanelAppearance()
        if (page == MenuPage.EXTENDED || page == MenuPage.ROOT) RootSession.probe()
        input.stopRepeating()
        browser.endSelectionHold()
        if (menu != null && page == null) restoreBrowserFocus = true
        menu = page
        cursor = item
    }

    fun show(page: MenuPage?, nested: Boolean = false) {
        if (contextMenu != null) return
        if (page == MenuPage.SETTINGS) settingsPanel = browser.state.value.active
        val parent = menu
        menuTrail = if (nested && parent != null) menuTrail + listOf(parent.ordinal, cursor)
        else emptyList()
        changeMenu(page, when (page) {
            MenuPage.FONT_SIZE -> browser.fontSizeOption.value.ordinal
            MenuPage.SINGLE_MOTION -> browser.panelMotion.value.single.ordinal
            MenuPage.DUAL_MOTION -> browser.panelMotion.value.dual.ordinal
            MenuPage.LANGUAGE -> AppLanguageSettings.current.ordinal
            MenuPage.THEME -> if (browser.importedTheme.value != null) themePages.size
                else ThemeCategory.entries.indexOfFirst { browser.themeMode.value in it.modes }
            MenuPage.USER_THEMES -> browser.savedThemes.value.indexOfFirst { it.id == browser.importedTheme.value?.id }
                .let { if (it < 0) 0 else it + 2 }
            MenuPage.STANDARD, MenuPage.LIGHTS, MenuPage.DARKS ->
                requireNotNull(page.category).initialCursor(browser.themeMode.value)
            else -> 0
        })
    }

    fun closeOrBack() {
        if (menuTrail.isEmpty()) show(null)
        else {
            changeMenu(MenuPage.entries[menuTrail[menuTrail.lastIndex - 1]], menuTrail.last())
            menuTrail = menuTrail.dropLast(2)
        }
    }

    var removingTheme by rememberSaveable { mutableStateOf<String?>(null) }
    val exportPalette = currentThemeForExport()

    fun activatePanel(id: PanelId) {
        if (browser.state.value.active != id) input.stopVerticalRepeating()
        browser.activate(id)
    }

    fun extendedAccess(id: PanelId) {
        activatePanel(id)
        settingsPanel = id
        AdbSession.refresh()
        show(MenuPage.EXTENDED)
    }

    LaunchedEffect(adbStatus, shizukuMode) {
        if (writePrompt != ReadMode.SU && (adbStatus != AdbStatus.READY || writePrompt != shizukuMode))
            writePrompt = null
        if (practice || choosingFolder) return@LaunchedEffect
        if (adbStatus == AdbStatus.AVAILABLE && shizukuMode == ReadMode.ADB) AdbSession.resumeGrantedAdb()
        if (adbStatus == AdbStatus.READY) browser.retrySharedAccess()
        for (mode in listOf(ReadMode.ADB, ReadMode.SHIZUKU_ROOT)) {
            if (mode != shizukuMode || adbStatus != AdbStatus.READY) browser.invalidateAdb(mode)
        }
        if (shizukuMode != ReadMode.ADB) pendingAdb = null
        if (menu == MenuPage.SHIZUKU && adbStatus != AdbStatus.READY) cursor = 0
    }

    LaunchedEffect(rootStatus) {
        if (rootStatus != RootStatus.READY && writePrompt == ReadMode.SU) writePrompt = null
        if (practice || choosingFolder) return@LaunchedEffect
        if (rootStatus == RootStatus.READY) {
            browser.retrySharedAccess()
            return@LaunchedEffect
        }
        browser.invalidateAdb(ReadMode.SU)
        if (menu == MenuPage.ROOT) cursor = 0
    }

    LaunchedEffect(adbStatus, pendingAdb, menu) {
        if (practice || choosingFolder || adbStatus != AdbStatus.READY || shizukuMode != ReadMode.ADB)
            return@LaunchedEffect
        val folder = pendingAdb ?: return@LaunchedEffect
        if (menu == MenuPage.SHIZUKU) {
            val id = settingsPanel ?: browser.state.value.active
            val requested = browser.state.value.panel(id).location?.sharedOrigin()
            val target = requested?.takeIf { it.adbPath()?.firstOrNull() == folder } ?: BrowserLocation.Adb(listOf(folder))
            show(null)
            if (browser.state.value.panel(id).location == target) browser.refresh(id)
            else browser.navigate(id, target)
        }
    }

    fun focusToolbar(item: ToolbarItem?) {
        if ((toolbarFocus == null) != (item == null)) {
            input.stopRepeating()
            browser.endSelectionHold()
            if (item == null) restoreBrowserFocus = true
        }
        if (item != null) lastToolbarFocus = item
        toolbarFocus = item
    }

    LaunchedEffect(toolbarFocus, choosingFolder) {
        val available = if (choosingFolder) folderToolbarItems else toolbarNavigationItems
        if (toolbarFocus != null && toolbarFocus !in available) focusToolbar(ToolbarItem.HOME)
    }

    fun toggleToolbarFocus() {
        val available = if (choosingFolder) folderToolbarItems else toolbarNavigationItems
        focusToolbar(toggleToolbarItem(toolbarFocus, lastToolbarFocus, available))
    }

    fun activateToolbar(item: ToolbarItem) {
        if (contextMenu != null || browser.search.session != null || browser.zipDestination != null) return
        if (choosingFolder && item == ToolbarItem.SEARCH) return
        input.cancelSelectionTimer()
        when (item) {
            ToolbarItem.HOME -> {
                show(null)
                focusToolbar(null)
                browser.navigate(browser.state.value.active, BrowserLocation.Home)
                restoreBrowserFocus = true
            }
            ToolbarItem.FAVORITES -> {
                input.stopRepeating()
                browser.endSelectionHold()
                favoriteMenu = FavoriteMenuState()
                if (menu == null) focusToolbar(ToolbarItem.FAVORITES)
                favoritePanel = browser.state.value.active
            }
            ToolbarItem.SEARCH -> {
                show(null)
                input.stopRepeating()
                if (browser.state.value.panel(browser.state.value.active).location == BrowserLocation.Home) focusToolbar(null)
                if (!browser.openSearch()) operations.notifyFailure(
                    resources.getString(R.string.browser_search), resources.getString(R.string.browser_search_choose_folder)
                )
            }
            ToolbarItem.DISPLAY -> show(MenuPage.DISPLAY)
            ToolbarItem.SETTINGS -> show(MenuPage.SETTINGS)
            ToolbarItem.FIRST -> if (menu == null) activatePanel(PanelId.FIRST)
            ToolbarItem.SECOND -> if (menu == null) activatePanel(PanelId.SECOND)
        }
    }

    fun closeSearch() {
        input.stopRepeating()
        browser.search.close()
        restoreBrowserFocus = true
    }

    fun openSearchContext(results: SearchSession.Results, target: SearchMatch? = null) {
        if (contextMenu != null || operations.dialog != null) return
        target?.let(results::pointTo)
        val matches = results.targets()
        if (matches.isEmpty()) return
        input.stopRepeating()
        results.endSelectionHold()
        contextPanel = results.panel
        contextDirectory = null
        contextItems = matches.map { it.source() }
        val single = matches.singleOrNull()
        contextMenu = ContextMenuState(
            session = ++nextContextSession,
            subject = if (results.selectedIds.isNotEmpty()) ContextSubject.Selection(matches.size)
                else matches.first().item.let { ContextSubject.Item(it.name, it.fileExtension()) },
            practice = practice,
            canRename = contextItems.all { it.parent == contextItems.first().parent } && canOfferContextWrite(contextItems.first().parent),
            canShare = canShareTargets(contextItems),
            canOpenWith = single?.item?.isDirectory == false,
            searchResults = true,
            canGoToFolder = single != null,
            archiveActions = if (!practice && single?.item?.isSupportedArchive() == true) zipFileActions else emptyList()
        )
    }

    fun favoriteContextFolder(): BrowserLocation? {
        val directory = contextDirectory ?: return null
        val folder = contextItems.singleOrNull()?.item?.takeIf { it.isDirectory }
        return folder?.let(directory::child) ?: directory
    }

    fun openContext(target: PanelEntry.File? = null, touchedPanel: PanelId? = null) {
        if (choosingFolder || browser.search.session != null || browser.zipDestination != null) return
        if (menu != null || contextMenu != null) return
        val snapshot = browser.state.value
        val active = snapshot.active
        if (snapshot.panel(touchedPanel ?: active).location == BrowserLocation.Home) return
        val activePanel = snapshot.panel(active)
        val id = if (activePanel.selectedIds.isNotEmpty()) active else touchedPanel ?: active
        val touched = snapshot.panel(id)
        val panel = if (id == active) touched else touched.copy(selectedIds = emptySet())
        val entries = rows.read(id, snapshot, homeEntries)
        val entry = if (target != null && id == touchedPanel) entries.currentEntry(target.id)
            else entries.currentEntry(panel.cursorId) ?: entries.firstOrNull()
        val item = (entry as? PanelEntry.File)?.item
        input.stopRepeating()
        browser.endSelectionHold()
        focusToolbar(null)
        if (id != active) activatePanel(id)
        contextPanel = id
        contextExtensionItem = item?.resource?.id
        contextDirectory = panel.location.takeIf { it != BrowserLocation.Volumes && panel.status == ReadStatus.READY }
        val parent = contextDirectory
        val canWriteHere = canOfferContextWrite(parent)
        contextItems = contextTargets(panel, entry)
        val insideArchive = parent is BrowserLocation.Archive
        val archiveActions = if (practice || parent is BrowserLocation.Adb) emptyList() else if (insideArchive) {
            listOfNotNull(ContextCommand.ZIP_SELECTED.takeIf { contextItems.isNotEmpty() }, ContextCommand.ZIP_ALL)
        } else if (contextItems.isNotEmpty()) {
            listOfNotNull(ContextCommand.ZIP_CREATE.takeIf { canWriteHere }) +
                if (contextItems.singleOrNull()?.item?.isSupportedArchive() == true) zipFileActions else emptyList()
        } else emptyList()
        contextMenu = ContextMenuState(
            ContextSubject.from(panel, contextItems),
            session = ++nextContextSession,
            practice = practice,
            canSelectAll = contextDirectory != null && panel.files.isNotEmpty(),
            canCreate = canWriteHere,
            canRename = canWriteHere && (contextItems.size == 1 || !practice && contextItems.isNotEmpty()),
            canShare = canShareTargets(contextItems),
            canOpenWith = contextItems.singleOrNull()?.item?.isDirectory == false,
            canAddFavorite = !practice && FavoriteTarget.from(favoriteContextFolder()) != null,
            canSelectExtension = !practice && panel.canSelectExtensionOf(item),
            insideArchive = insideArchive,
            archiveActions = archiveActions,
            access = ContextAccess(create = parent is BrowserLocation.Adb && canWriteHere,
                paste = parent is BrowserLocation.Adb && canWriteHere && operations.buffer != null)
        )
    }


    fun openExternal(source: OperationSource, chooser: Boolean) {
        if (practice) return
        operationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            operations.openExternal(context, operationStorage, source, chooser,
                checkHandler = launchExternal == null, chooserTitle = resources.getString(R.string.context_open_with),
                canLaunch = { input.mode == InputMode.BROWSER }, launch = ::launchFileIntent)
        }
    }

    fun openEntry(id: PanelId, entry: PanelEntry?) {
        input.stopVerticalRepeating()
        if (entry is PanelEntry.HomeFolder) {
            val shortcut = entry.entry
            if (shortcut.primary && access.status() == SharedAccessStatus.PERMISSION_REQUIRED) {
                requestAccess(id)
                return
            }
            operationScope.launch {
                val location = if (shortcut.favorite != null) {
                    val volumes = if (shortcut.favorite is FavoriteTarget.Shared) favoriteAccess.mountedVolumes() else emptyList()
                    favoriteAccess.resolve(shortcut.favorite, volumes)
                } else shortcut.location?.let { favoriteAccess.resolveLocation(it) }
                if (browser.state.value.active != id || browser.state.value.panel(id).location != BrowserLocation.Home) return@launch
                if (location == null) operations.notifyFailure(
                    resources.getString(R.string.home_title), resources.getString(R.string.favorite_unavailable)
                ) else {
                    focusToolbar(null)
                    browser.openFavorite(id, location)
                    restoreBrowserFocus = true
                }
            }
            return
        }
        if (choosingFolder) {
            if (importingTheme && entry is PanelEntry.File && !entry.item.isDirectory) {
                val panel = browser.state.value.panel(id)
                val location = panel.location ?: return
                if (panel.status == ReadStatus.READY && themePicker?.accepts(entry.item) == true &&
                    panel.files.any { it.resource.id == entry.item.resource.id }) {
                    onChooseTheme?.invoke(OperationSource(location, entry.item))
                }
                return
            }
            browser.openEntry(id, entry)
            return
        }
        if (practice && entry is PanelEntry.File && entry.item.isDirectory) {
            val panel = browser.state.value.panel(id)
            val parent = panel.location as? BrowserLocation.Private ?: return
            if (panel.files.any { it.resource.id == entry.item.resource.id }) {
                browser.navigate(id, parent.copy(segments = parent.segments + entry.item.resource.id.substringAfterLast('/')))
            }
            return
        }
        if (entry is PanelEntry.File && !entry.item.isDirectory) {
            val parent = browser.state.value.panel(id).location ?: return
            if (practice) return
            val source = OperationSource(parent, entry.item)
            when {
                parent is BrowserLocation.Archive -> browser.properties(operationStorage, listOf(source))
                entry.item.isSupportedArchive() -> browser.navigate(id, BrowserLocation.Archive(source))
                else -> openExternal(source, chooser = false)
            }
        } else browser.openEntry(id, entry)
    }

    fun openResult(results: SearchSession.Results, match: SearchMatch) {
        if (contextMenu != null || operations.dialog != null) return
        input.stopRepeating()
        results.endSelectionHold()
        results.pointTo(match)
        if (match.item.isDirectory) {
            browser.openSearchDirectory(results, match)
            focusToolbar(null)
            restoreBrowserFocus = true
        } else if (!practice && match.item.isSupportedArchive()) {
            closeSearch()
            focusToolbar(null)
            browser.navigate(results.panel, BrowserLocation.Archive(match.source()))
        } else openExternal(match.source(), chooser = false)
    }

    fun quickTransfer(id: PanelId, sources: List<OperationSource>, move: Boolean) {
        val other = if (id == PanelId.FIRST) PanelId.SECOND else PanelId.FIRST
        val destination = browser.operationDestination(other)
        if ((destination as? BrowserLocation.Shared)?.volume?.readOnly == true) {
            operations.notifyFailure(resources.getString(if (move) R.string.hotkey_quick_move else R.string.hotkey_quick_copy),
                appText(Msg.pc_the_other_panel_is_read_only))
            return
        }
        browser.transfer(operationStorage, sources, destination, move, sourcePanel = id)
    }

    fun performFileCommand(command: ContextCommand, id: PanelId, directory: BrowserLocation?, items: List<OperationSource>) {
        val label = resources.getString(command.label)
        when (command) {
            ContextCommand.PASTE -> {
                val buffer = operations.buffer
                if (buffer == null) operations.notifyFailure(label, appText(Msg.pc_file_clipboard_is_empty))
                else browser.transfer(operationStorage, buffer.items, directory,
                    move = buffer.move, useBuffer = true, sourcePanel = buffer.sourcePanel)
            }
            ContextCommand.CREATE_FOLDER -> {
                if (directory == null) operations.notifyFailure(label, appText(Msg.pc_folder_is_not_writable))
                else operations.editName(id, directory)
            }
            ContextCommand.RENAME -> {
                val source = items.singleOrNull()
                if (items.size > 1 && !practice) operations.editBatch(items)
                else if (source == null) operations.notifyFailure(label, appText(Msg.pc_select_one_file_or_folder))
                else operations.editName(id, source.parent, source)
            }
            ContextCommand.DELETE -> {
                if (items.isEmpty()) operations.notifyFailure(label, appText(Msg.pc_select_a_file_or_folder))
                else operations.confirm(items)
            }
            ContextCommand.PROPERTIES -> {
                if (items.isEmpty()) operations.message(label, appText(Msg.pc_select_a_file_or_folder))
                else browser.properties(operationStorage, items,
                    allowChecksums = browser.search.session != null || browser.state.value.panel(id).selectedIds.size <= 1)
            }
            else -> Unit
        }
    }

    fun contextDestination(): BrowserLocation? {
        val other = if (contextPanel == PanelId.FIRST) PanelId.SECOND else PanelId.FIRST
        val status = browser.state.value.panel(other).status
        if (status == ReadStatus.NO_ACCESS || status == ReadStatus.UNAVAILABLE || status == ReadStatus.ERROR) return null
        return browser.operationDestination(other)
    }

    val contextSession = contextMenu?.session
    val currentDirectory = state.panel(contextPanel).location
    val contextSearch = browser.search.session
    val oppositeLocation = contextDestination()
    val currentBuffer = operations.buffer
    val contextDialog = operations.dialog
    val sharedAccess = state.access
    val currentStatus = state.panel(contextPanel).status
    LaunchedEffect(writing, contextSession, currentDirectory, currentStatus, contextSearch, oppositeLocation,
        currentBuffer, state.volumes, sharedAccess, contextDialog, contextAccessRevision) {
        if (practice || contextSession == null || contextDialog != null) return@LaunchedEffect
        val initial = contextMenu ?: return@LaunchedEffect
        if (!initial.searchResults && contextDirectory != null && currentDirectory != contextDirectory) {
            contextMenu = null
            restoreBrowserFocus = true
            return@LaunchedEffect
        }
        val items = contextItems
        val target = contextDirectory
        val volumes = browser.state.value.volumes
        val accessRevision = contextAccessRevision
        val writeState = writing
        fun publish(access: ContextAccess): Boolean {
            val current = contextMenu
            val latest = browser.state.value
            if (current?.session != contextSession || contextDestination() != oppositeLocation ||
                latest.panel(contextPanel).location != currentDirectory ||
                latest.panel(contextPanel).status != currentStatus ||
                latest.access != sharedAccess || latest.volumes != volumes ||
                browser.search.session !== contextSearch || operations.buffer !== currentBuffer ||
                operations.dialog != null || contextAccessRevision != accessRevision ||
                writePermits.state.value != writeState
            ) return false
            contextMenu = current.updateAccess(contextSession, access)
            return true
        }

        probeContextAccess(operationStorage, initial, items, target, oppositeLocation, currentBuffer != null, ::publish)
    }

    fun dispatchContext(result: ContextMenuResult) {
        if (contextMenu == null) return
        val previous = contextMenu
        if (result.invocation?.command == ContextCommand.ARCHIVER && previous != null) {
            input.stopRepeating()
            contextMenu = previous.copy(cursor = null, archiveSubmenu = true)
            return
        }
        contextMenu = result.menu
        if (result.menu == null) {
            input.stopRepeating()
            restoreBrowserFocus = true
        }
        result.invocation?.let { choice ->
            val search = browser.search.session as? SearchSession.Results
            when (choice.command) {
                ContextCommand.ADD_FAVORITE -> {
                    favoriteContextFolder()?.let { onAddFavorite?.invoke(it) }
                    return
                }
                ContextCommand.SELECT_ALL -> {
                    if (search != null) search.selectAll()
                    else if (browser.state.value.panel(contextPanel).location == contextDirectory) browser.selectAll(contextPanel)
                    return
                }
                ContextCommand.SELECT_EXTENSION -> {
                    if (browser.state.value.panel(contextPanel).location == contextDirectory) {
                        contextExtensionItem?.let { browser.selectByExtension(contextPanel, it) }
                    }
                    return
                }
                ContextCommand.CLEAR_SELECTION -> {
                    if (search != null) search.clearSelection()
                    else if (browser.state.value.panel(contextPanel).location == contextDirectory) browser.clearSelection(contextPanel)
                    return
                }
                ContextCommand.GO_TO_FOLDER -> {
                    if (search != null) contextItems.singleOrNull()?.let { target ->
                        browser.openSearchMatch(search, SearchMatch(target.item, target.parent))
                        focusToolbar(null)
                    }
                    return
                }
                ContextCommand.ZIP_CREATE -> {
                    contextDirectory?.let { operations.nameZip(contextPanel, it, contextItems) }
                    return
                }
                ContextCommand.ZIP_OPEN, ContextCommand.ZIP_HERE, ContextCommand.ZIP_FOLDER, ContextCommand.ZIP_OTHER -> {
                    val zip = contextItems.singleOrNull()?.takeIf { it.item.isSupportedArchive() } ?: return
                    if (choice.command == ContextCommand.ZIP_OPEN) {
                        if (search != null) closeSearch()
                        browser.navigate(contextPanel, BrowserLocation.Archive(zip))
                    } else {
                        browser.requestZipDestination(contextPanel, zip,
                            separateFolder = choice.command == ContextCommand.ZIP_FOLDER,
                            preferOpposite = choice.command == ContextCommand.ZIP_OTHER)
                    }
                    return
                }
                ContextCommand.ZIP_SELECTED, ContextCommand.ZIP_ALL -> {
                    val archive = (contextDirectory as? BrowserLocation.Archive)?.source ?: return
                    val selected = if (choice.command == ContextCommand.ZIP_SELECTED) contextItems else null
                    browser.requestZipDestination(contextPanel, archive, selected = selected)
                    return
                }
                else -> Unit
            }
            if (practiceMode != null) {
                practiceMode.onCommand(choice.command)
                return
            }
            if (choice.command == ContextCommand.CREATE_FOLDER) {
                performFileCommand(choice.command, contextPanel, contextDirectory, emptyList())
                return
            }
            val group = if (search == null) contextItems else contextItems.withoutSelectedDescendants()
            val label = resources.getString(choice.command.label)
            if (choice.command != ContextCommand.PASTE && contextItems.isEmpty()) {
                if (choice.command == ContextCommand.PROPERTIES) operations.message(label, appText(Msg.pc_select_a_file_or_folder))
                else operations.notifyFailure(label, appText(Msg.pc_select_a_file_or_folder))
                return
            }
            when (choice.command) {
                ContextCommand.COPY, ContextCommand.MOVE -> {
                    val move = choice.command == ContextCommand.MOVE
                    if (choice.quick) {
                        quickTransfer(contextPanel, group, move)
                    } else {
                        operations.stage(group, move, contextPanel)
                        Toast.makeText(context, appText(Msg.pc_on_clipboard, group.size), Toast.LENGTH_SHORT).show()
                    }
                }
                ContextCommand.PASTE, ContextCommand.PROPERTIES ->
                    performFileCommand(choice.command, contextPanel, contextDirectory, group)
                ContextCommand.RENAME ->
                    performFileCommand(choice.command, contextPanel, contextDirectory, contextItems)
                ContextCommand.DELETE -> {
                    contextMenu = previous
                    performFileCommand(choice.command, contextPanel, contextDirectory, group)
                }
                ContextCommand.SHARE -> operations.share(operationScope, context, operationStorage, contextItems,
                    canLaunch = { input.mode == InputMode.BROWSER }, launch = ::launchFileIntent)
                ContextCommand.OPEN_WITH -> contextItems.singleOrNull()?.let { openExternal(it, chooser = true) }
                else -> Unit
            }
        }
    }

    fun reportBlockedQuickCopy(menu: ContextMenuState) {
        val target = contextDestination() as? BrowserLocation.Adb ?: return
        val reason = when {
            target.mode !in writing -> appText(Msg.pc_writing_disabled_check_advanced_access)
            !writePermits.canWriteIn(target.mode, target.parts) ->
                appText(Msg.pc_writing_is_allowed_only_in_android_detail)
            else -> appText(Msg.pc_still_checking_whether_copying_is_available)
        }
        operations.notifyFailure(resources.getString(R.string.hotkey_quick_copy), reason)
    }

    fun applyContext(result: ContextMenuResult) {
        val current = contextMenu ?: return
        val choice = result.invocation
        if (choice == null) {
            if (result.menu == null || result.menu.archiveSubmenu != current.archiveSubmenu) contextDispatch?.cancel()
            dispatchContext(result)
            return
        }
        if (practice || (!choice.quick && choice.command !in contextWriteCommands)) {
            dispatchContext(result)
            return
        }
        if (contextDispatch?.isActive == true) return
        val destination = if (choice.quick) contextDestination() else contextDirectory
        val items = contextItems
        val buffer = operations.buffer
        val location = browser.state.value.panel(contextPanel).location
        val search = browser.search.session
        contextDispatch = operationScope.launch(Dispatchers.Main.immediate) {
            val allowed = canDispatchContext(operationStorage, choice, destination, items, buffer != null)
            val latest = contextMenu
            if (latest?.session != current.session || latest.archiveSubmenu != current.archiveSubmenu ||
                operations.dialog != null || browser.search.session !== search ||
                browser.state.value.panel(contextPanel).location != location ||
                (choice.quick && contextDestination() != destination) ||
                (choice.command == ContextCommand.PASTE && operations.buffer !== buffer)
            ) return@launch
            if (allowed) dispatchContext(result)
            else {
                contextMenu = latest.updateAccess(current.session, ContextAccess())
                contextAccessRevision++
                operations.notifyFailure(resources.getString(choice.command.label), appText(Msg.pc_action_no_longer_available))
            }
        }
    }

    fun confirmDelete(items: List<OperationSource>) {
        contextMenu = null
        browser.delete(operationStorage, items)
    }

    val installStage = (operations.dialog as? FileOperationDialog.InstallApk)?.stage
    LaunchedEffect(operations.dialog, operations.conflict, installStage) {
        operations.updateFocusContext()
        input.stopRepeating()
    }
    val askingToInterrupt = (operations.dialog as? FileOperationDialog.Running)?.asking == true
    LaunchedEffect(askingToInterrupt) { if (askingToInterrupt) input.stopRepeating() }

    fun submitFavoriteName(draft: FavoriteNameDraft) {
        val name = draft.value.text.trim()
        if (name.isBlank()) {
            draft.invalid = true
        } else {
            favorites.rename(draft.target, name)
            favoriteEdit = null
        }
    }

    fun favoriteRows(snapshot: BrowserState = browser.state.value): List<FavoriteRow> = buildList {
        fun system(key: FavoriteSystemRow, title: Int, icon: Int, unavailable: Boolean = false) {
            add(FavoriteRow(key, resources.getString(title), icon, unavailable))
        }
        if (practice) {
            system(FavoriteSystemRow.DEVICE, R.string.favorite_device, R.drawable.ic_toolbar_sources)
            return@buildList
        }
        val card = findFavoriteSdCard(snapshot.volumes)
        if (card != null || sdPresent) {
            system(FavoriteSystemRow.SD, R.string.favorite_sd, R.drawable.ic_toolbar_sources, card == null)
        }
        val usbVolumes = snapshot.volumes.filter { !it.primary && isFavoriteUsbLabel(it.label) }
        for (drive in favoriteUsbRows(usbVolumes, usbDetected)) {
            add(FavoriteRow(FavoriteSystemRow.Usb(drive.id), drive.label, R.drawable.ic_toolbar_sources,
                unavailable = usbVolumes.none { it.favoriteUsbId() == drive.id }))
        }
        favoriteEntries.forEach {
            add(FavoriteRow(it.target, it.name, R.drawable.ic_favorite_star, favoriteAvailability[it.target] == false))
        }
    }

    fun closeFavorites() {
        input.stopRepeating()
        favoriteOpenJob?.cancel()
        favoriteMenu.endHold()
        favoriteRemoval = null
        favoritePanel = null
    }

    fun backFromFavorites() {
        input.stopRepeating()
        if (favoriteMenu.commands.isNotEmpty()) favoriteMenu.dismissCommands() else {
            closeFavorites()
            restoreFavoriteFocus = true
        }
    }

    fun openFavoriteRow(row: FavoriteRow) {
        val panel = favoritePanel ?: return
        input.stopRepeating()
        favoriteMenu.endHold()
        favoriteMenu.point(row)
        favoriteOpenJob?.cancel()

        fun navigate(location: BrowserLocation) {
            // This callback can run in favoriteOpenJob, so do not cancel that job from closeFavorites.
            favoritePanel = null
            show(null)
            focusToolbar(null)
            browser.openFavorite(panel, location)
            restoreBrowserFocus = true
        }

        val key = row.key
        if (practice) {
            navigate(BrowserLocation.Private())
            return
        }
        if (key is FavoriteSystemRow && access.status() == SharedAccessStatus.PERMISSION_REQUIRED) {
            closeFavorites()
            show(null)
            requestAccess(panel)
            return
        }
        favoriteOpenJob = operationScope.launch {
            val volumes = if (key is FavoriteTarget.Shared || key is FavoriteSystemRow)
                favoriteAccess.mountedVolumes() else emptyList()
            val location = when (key) {
                FavoriteSystemRow.DEVICE -> volumes.firstOrNull { it.primary }?.let { BrowserLocation.Shared(it) }
                FavoriteSystemRow.SD -> findFavoriteSdCard(volumes)?.let { BrowserLocation.Shared(it) }
                is FavoriteSystemRow.Usb -> volumes.firstOrNull {
                    !it.primary && isFavoriteUsbLabel(it.label) && it.favoriteUsbId() == key.id
                }?.let { BrowserLocation.Shared(it) }
                is FavoriteTarget -> key.location(volumes)
                else -> null
            }
            val folder = location?.let { favoriteAccess.resolveLocation(it) }
            if (key is FavoriteTarget) favoriteAvailability = favoriteAvailability + (key to (folder != null))
            if (favoritePanel != panel) return@launch
            if (folder == null) operations.notifyFailure(
                resources.getString(R.string.favorite_menu), resources.getString(R.string.favorite_unavailable)
            ) else navigate(folder)
        }
    }

    fun openFavoriteCommands(row: FavoriteRow? = null) {
        if (practice || choosingFolder) return
        input.stopRepeating()
        favoriteOpenJob?.cancel()
        row?.let(favoriteMenu::point)
        favoriteMenu.openCommands(favoriteRows(), favorites.entries.value)
    }

    fun runFavoriteCommand(command: FavoriteCommand) {
        input.stopRepeating()
        val subject = favoriteMenu.subjects
        val single = subject.singleOrNull()
        favoriteMenu.dismissCommands()
        when (command) {
            FavoriteCommand.UP, FavoriteCommand.DOWN -> if (single != null) {
                favorites.entries.value.firstOrNull { it.target == single }?.let { entry ->
                    favoriteMenu.point(FavoriteRow(entry.target, entry.name, R.drawable.ic_favorite_star))
                    favorites.move(single, if (command == FavoriteCommand.UP) -1 else 1)
                }
            }
            FavoriteCommand.RENAME -> favorites.entries.value.firstOrNull { it.target == single }?.let {
                favoriteEdit = FavoriteNameDraft(it.target, it.name)
            }
            FavoriteCommand.REMOVE, FavoriteCommand.REMOVE_SELECTED -> if (subject.isNotEmpty()) {
                removeFavoriteFocused = false
                favoriteRemoval = subject.toSet()
            }
            FavoriteCommand.CLEAR -> favoriteMenu.clearSelection()
        }
    }

    fun finishFavoriteRemoval(confirmed: Boolean) {
        val targets = favoriteRemoval ?: return
        favoriteRemoval = null
        input.stopRepeating()
        if (confirmed) {
            val before = favoriteRows()
            if (favorites.remove(targets)) favoriteMenu.removed(before, targets)
        }
    }

    fun finishExtensionChange(edit: FileOperationDialog.Name, confirmed: Boolean) {
        val name = edit.pendingExtension ?: return
        edit.pendingExtension = null
        operations.confirmFocused = true
        input.stopRepeating()
        if (confirmed && edit.value.text == name) {
            edit.confirmedExtension = name
            browser.submitName(operationStorage, edit)
        }
    }

    fun choices(page: MenuPage, snapshot: BrowserChrome = BrowserChrome.from(browser.state.value),
        panelAppearance: PanelAppearance = browser.appearance.value,
        themeMode: ThemeMode = browser.themeMode.value,
        saved: List<SavedTheme> = browser.savedThemes.value,
        imported: SavedTheme? = browser.importedTheme.value): List<MenuChoice> {
        val active = snapshot.active
        val shizukuRoot = shizukuMode == ReadMode.SHIZUKU_ROOT
        val view = views.getValue(active)
        fun changeView(value: PanelView) {
            view.value = value
            pageTargets.getValue(active).value = null
            if (!practice) viewPrefs.writeView(active, value)
        }
        fun writeChoice(mode: ReadMode) = MenuChoice(R.string.allow_write, selected = mode in writing,
            toggle = true, icon = R.drawable.ic_context_rename, detail = R.string.write_scope) {
            if (mode in writing) writePermits.disable(mode)
            else {
                input.stopRepeating()
                grantFocused = false
                writePrompt = mode
            }
        }
        fun rootChoices(mode: ReadMode): List<MenuChoice> = buildList {
            val su = mode == ReadMode.SU
            val ready = if (su) rootStatus == RootStatus.READY else adbStatus == AdbStatus.READY
            val starting = if (su) rootStatus == RootStatus.STARTING else adbStatus == AdbStatus.CONNECTING
            val detail = if (su) rootStatus.description() else adbStatus.description(true)
            val action = when {
                ready -> R.string.root_disable
                starting -> R.string.root_cancel
                su && rootStatus == RootStatus.MISSING -> R.string.adb_refresh
                else -> R.string.root_enable
            }
            add(MenuChoice(action, icon = R.drawable.ic_access_lock, detail = detail) {
                when {
                    ready || starting -> {
                        cursor = 0
                        if (su) RootSession.disable() else {
                            AdbSession.disconnect()
                            AdbSession.refresh()
                        }
                    }
                    action == R.string.adb_refresh -> RootSession.probe()
                    else -> {
                        input.stopRepeating()
                        grantFocused = false
                        rootPrompt = mode
                    }
                }
            })
            if (ready) add(writeChoice(mode))
            if (ready) for ((label, parts) in rootFolders) {
                add(MenuChoice(label, icon = R.drawable.ic_context_open_folder) {
                    val id = settingsPanel ?: active
                    val target = BrowserLocation.Adb(parts, mode)
                    show(null)
                    if (browser.state.value.panel(id).location == target) browser.refresh(id)
                    else browser.navigate(id, target)
                })
            }
        }
        return when (page) {
            MenuPage.MAIN -> buildList {
                if (choosingFolder && !importingTheme) add(MenuChoice(R.string.zip_extract_choose_current) { chooseCurrentDestination() })
                add(MenuChoice(R.string.favorite_menu, icon = R.drawable.ic_favorite_star) { activateToolbar(ToolbarItem.FAVORITES) })
                add(MenuChoice(R.string.browser_settings) { show(MenuPage.SETTINGS, nested = true) })
                add(MenuChoice(R.string.browser_refresh) { show(null); browser.refresh(active) })
                add(MenuChoice(if (choosingFolder) android.R.string.cancel else R.string.browser_exit) { show(null); onExit() })
            }
            MenuPage.FILE_VIEW -> listOf(
                MenuChoice(R.string.view_list, selected = !view.value.grid) {
                    changeView(view.value.copy(grid = false))
                },
                MenuChoice(R.string.view_grid, selected = view.value.grid) {
                    changeView(view.value.copy(grid = true))
                }
            )
            MenuPage.PREVIEWS -> Preview.entries.map { category ->
                MenuChoice(category.title, selected = view.value.previews and category.bit != 0, toggle = true) {
                    changeView(view.value.copy(previews = view.value.previews xor category.bit))
                }
            }
            MenuPage.GRID_SIZE -> GridSize.entries.map { size ->
                MenuChoice(size.title, selected = view.value.size == size) {
                    changeView(view.value.copy(size = size))
                }
            }
            MenuPage.DISPLAY -> listOf(
                MenuChoice(R.string.browser_display_panels) { show(MenuPage.PANELS, nested = true) },
                MenuChoice(R.string.file_view) { show(MenuPage.FILE_VIEW, nested = true) },
                MenuChoice(R.string.grid_size) { show(MenuPage.GRID_SIZE, nested = true) },
                MenuChoice(R.string.file_previews) { show(MenuPage.PREVIEWS, nested = true) },
                MenuChoice(R.string.browser_display_sort) { show(MenuPage.SORT, nested = true) },
                MenuChoice(R.string.browser_display_group) { show(MenuPage.GROUP, nested = true) },
                MenuChoice(R.string.browser_sort_folders_first, selected = snapshot.panel(active).sort.foldersFirst, toggle = true) {
                    val current = browser.state.value.panel(active).sort
                    browser.setSort(active, current.copy(foldersFirst = !current.foldersFirst))
                }
            ) + if (choosingFolder) emptyList() else listOf(
                MenuChoice(R.string.browser_toolbar_labels, selected = showIconLabels, toggle = true) {
                    browser.toggleIconLabels()
                },
                MenuChoice(R.string.browser_show_hidden, selected = snapshot.showHiddenFiles, toggle = true) {
                    input.cancelSelectionTimer()
                    browser.setShowHiddenFiles(!browser.state.value.showHiddenFiles)
                },
                MenuChoice(R.string.browser_show_dates, selected = snapshot.showDates, toggle = true) {
                    browser.setShowDates(!browser.state.value.showDates)
                }
            )
            MenuPage.FONT_SIZE -> FontSizeOption.entries.map { option ->
                MenuChoice(option.title, selected = fontSize == option, icon = R.drawable.ic_font_size) {
                    browser.setFontSize(option)
                }
            }
            MenuPage.MOTION -> listOf(MenuPage.SINGLE_MOTION, MenuPage.DUAL_MOTION).map { child ->
                MenuChoice(child.title) { show(child, nested = true) }
            }
            MenuPage.SINGLE_MOTION -> SingleMotion.entries.map { effect ->
                MenuChoice(effect.title, selected = motion.single == effect, icon = R.drawable.ic_toolbar_display) {
                    browser.setPanelMotion(browser.panelMotion.value.copy(single = effect))
                }
            }
            MenuPage.DUAL_MOTION -> DualMotion.entries.map { effect ->
                MenuChoice(effect.title, selected = motion.dual == effect, icon = R.drawable.ic_toolbar_display) {
                    browser.setPanelMotion(browser.panelMotion.value.copy(dual = effect))
                }
            }
            MenuPage.APPEARANCE -> listOf(
                MenuChoice(R.string.theme_title) { show(MenuPage.THEME, nested = true) },
                MenuChoice(R.string.motion_title) { show(MenuPage.MOTION, nested = true) },
                MenuChoice(R.string.font_size, icon = R.drawable.ic_font_size) { show(MenuPage.FONT_SIZE, nested = true) },
                MenuChoice(R.string.panel_rounding, selected = panelAppearance.rounded, toggle = true) {
                    browser.togglePanelRounding()
                },
                MenuChoice(R.string.panel_corner_radius, enabled = panelAppearance.rounded) {}
            )
            MenuPage.CREDITS -> buildList {
                add(MenuChoice(R.string.project_license, icon = R.drawable.ic_home_document,
                    detail = R.string.project_author) { show(MenuPage.PROJECT_LICENSE, nested = true) })
                add(MenuChoice(R.string.theme_mit) { show(MenuPage.MIT, nested = true) })
                add(MenuChoice(R.string.theme_apache) { show(MenuPage.APACHE, nested = true) })
                add(MenuChoice(R.string.unrar_license) { show(MenuPage.UNRAR, nested = true) })
                add(MenuChoice(R.string.archive_licenses) { show(MenuPage.ARCHIVE_LICENSES, nested = true) })
                add(MenuChoice(R.string.shizuku_license) { show(MenuPage.SHIZUKU_LICENSE, nested = true) })
                add(MenuChoice(R.string.project_themes, icon = R.drawable.ic_theme_palette, detail = R.string.pzdt_credit) {})
                for (source in themeSources) {
                    val hostPath = "github.com/" + source.repository
                    add(MenuChoice(source.title, icon = R.drawable.ic_access_link,
                        detailText = appText(R.string.theme_source_detail, source.author, source.license, hostPath)) {
                        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://" + hostPath))
                        try {
                            launchFileIntent(intent)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, appText(R.string.theme_source_error), Toast.LENGTH_SHORT).show()
                        } catch (_: SecurityException) {
                            Toast.makeText(context, appText(R.string.theme_source_error), Toast.LENGTH_SHORT).show()
                        }
                    })
                }
            }
            MenuPage.MIT, MenuPage.APACHE, MenuPage.ARCHIVE_LICENSES, MenuPage.UNRAR,
            MenuPage.SHIZUKU_LICENSE, MenuPage.PROJECT_LICENSE -> licenseRows
            MenuPage.THEME -> (themePages + MenuPage.USER_THEMES).map { child ->
                MenuChoice(child.title) { show(child, nested = true) }
            }
            MenuPage.USER_THEMES -> buildList {
                add(MenuChoice(R.string.theme_import, icon = R.drawable.ic_home_download) {
                    input.stopRepeating()
                    browser.pickThemePath()
                })
                add(MenuChoice(R.string.theme_export, icon = R.drawable.ic_favorite_up) {
                    input.stopRepeating()
                    browser.pickThemePath(exportPalette)
                })
                for (theme in saved) {
                    add(MenuChoice(R.string.theme_users, label = theme.palette.name,
                        selected = theme.id == imported?.id) { browser.selectTheme(theme) })
                }
                if (saved.isNotEmpty()) add(MenuChoice(R.string.theme_remove, icon = R.drawable.ic_context_delete) {
                    show(MenuPage.DELETE_THEME, nested = true)
                })
            }
            MenuPage.DELETE_THEME -> saved.map { theme ->
                MenuChoice(R.string.theme_users, label = theme.palette.name) {
                    removingTheme = theme.id
                    show(MenuPage.CONFIRM_THEME, nested = true)
                }
            }
            MenuPage.CONFIRM_THEME -> buildList {
                add(MenuChoice(R.string.pc_cancel, icon = R.drawable.ic_context_go_to_folder) { closeOrBack() })
                val theme = saved.firstOrNull { it.id == removingTheme }
                if (theme != null) add(MenuChoice(R.string.pc_delete, icon = R.drawable.ic_context_delete,
                    detail = R.string.theme_delete_copy) {
                    closeOrBack()
                    closeOrBack()
                    cursor = 0
                    operationScope.launch {
                        try {
                            browser.deleteTheme(theme)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            operations.notifyFailure(appText(R.string.theme_remove), appText(R.string.theme_delete_failed))
                        }
                    }
                })
            }
            MenuPage.STANDARD, MenuPage.LIGHTS, MenuPage.DARKS -> requireNotNull(page.category).modes.map { mode ->
                MenuChoice(mode.title, selected = imported == null && themeMode == mode) { browser.setThemeMode(mode) }
            }
            MenuPage.PANELS -> listOf(
                DisplayMode.AUTO to R.string.browser_mode_auto,
                DisplayMode.SINGLE to R.string.browser_mode_single,
                DisplayMode.DUAL to R.string.browser_mode_dual
            ).map { (mode, label) ->
                MenuChoice(label, selected = mode == snapshot.mode) {
                    browser.setDisplay(mode)
                    closeOrBack()
                }
            }
            MenuPage.GROUP -> FileGrouping.entries.map { mode ->
                MenuChoice(mode.title, selected = snapshot.panel(active).sort.grouping == mode) {
                    val current = browser.state.value.panel(active).sort
                    browser.setSort(active, current.copy(grouping = mode))
                }
            }
            MenuPage.SORT -> {
                val sort = snapshot.panel(active).sort
                listOf(
                    SortKey.NAME to R.string.browser_sort_name,
                    SortKey.EXTENSION to R.string.browser_sort_extension,
                    SortKey.SIZE to R.string.browser_sort_size,
                    SortKey.MODIFIED to R.string.browser_sort_modified
                ).map { (key, label) ->
                    MenuChoice(label, selected = sort.key == key) {
                        browser.setSort(active, browser.state.value.panel(active).sort.copy(key = key))
                    }
                } + listOf(
                    MenuChoice(R.string.browser_sort_ascending, selected = sort.ascending) {
                        browser.setSort(active, browser.state.value.panel(active).sort.copy(ascending = true))
                    },
                    MenuChoice(R.string.browser_sort_descending, selected = !sort.ascending) {
                        browser.setSort(active, browser.state.value.panel(active).sort.copy(ascending = false))
                    }
                )
            }
            MenuPage.SETTINGS -> buildList {
                if (!practice && !choosingFolder) {
                    add(MenuChoice(R.string.input_settings) { input.show(InputMode.SETTINGS) })
                }
                add(MenuChoice(R.string.browser_display) { show(MenuPage.DISPLAY, nested = true) })
                if (!practice && !choosingFolder) add(MenuChoice(R.string.appearance_title) { show(MenuPage.APPEARANCE, nested = true) })
                if (!practice) add(MenuChoice(R.string.language) { show(MenuPage.LANGUAGE, nested = true) })
                if (!practice) {
                    add(MenuChoice(R.string.extended_access) {
                        AdbSession.refresh()
                        show(MenuPage.EXTENDED, nested = true)
                    })
                    if (!choosingFolder || snapshot.access == SharedAccessStatus.PERMISSION_REQUIRED ||
                        access.legacyWriteMissing(snapshot.access))
                        add(MenuChoice(R.string.browser_other) { show(MenuPage.OTHER, nested = true) })
                    if (!choosingFolder) {
                        add(MenuChoice(R.string.settings_backup, icon = R.drawable.ic_settings_backup) {
                            show(MenuPage.BACKUP, nested = true)
                        })
                        add(MenuChoice(R.string.theme_credits) { show(MenuPage.CREDITS, nested = true) })
                        add(MenuChoice(R.string.app_updates, icon = R.drawable.ic_input_refresh) {
                            show(MenuPage.UPDATES, nested = true)
                        })
                        add(MenuChoice(R.string.about, icon = R.drawable.ic_context_info) {
                            show(MenuPage.ABOUT, nested = true)
                        })
                    }
                }
            }
            MenuPage.BACKUP -> listOf(
                MenuChoice(R.string.settings_export, icon = R.drawable.ic_favorite_up) {
                    input.stopRepeating()
                    onBackup()
                },
                MenuChoice(R.string.settings_import, icon = R.drawable.ic_home_download) {
                    input.stopRepeating()
                    browser.pickThemePath(settings = SettingsPath.IMPORT)
                }
            )
            MenuPage.UPDATES -> buildList {
                val last = updateResult
                val resultText = when (last?.status) {
                    null -> appText(R.string.update_never)
                    UpdateStatus.NEW -> appText(R.string.update_available, last.tag)
                    UpdateStatus.CURRENT -> appText(R.string.update_current)
                    UpdateStatus.EMPTY -> appText(R.string.update_empty)
                    UpdateStatus.INACCESSIBLE -> appText(R.string.update_private)
                    UpdateStatus.OFFLINE -> appText(R.string.update_offline)
                    UpdateStatus.UNAVAILABLE -> appText(R.string.update_unavailable)
                    UpdateStatus.INVALID -> appText(R.string.update_invalid)
                }
                val date = last?.let { java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT, java.text.DateFormat.SHORT
                ).format(java.util.Date(it.time)) }
                val info = appText(R.string.update_installed, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) +
                    "\n" + (date?.let { appText(R.string.update_last, it) + "\n" }.orEmpty()) + resultText
                add(MenuChoice(if (checking) R.string.update_wait else R.string.update_check,
                    icon = R.drawable.ic_input_refresh, detailText = info) {
                    if (!checking) {
                        checking = true
                        operationScope.launch {
                            try {
                                updateResult = withContext(Dispatchers.IO) { updates.check() }
                                if (menu == MenuPage.UPDATES) cursor = 0
                            } finally { checking = false }
                        }
                    }
                })
                if (last?.status == UpdateStatus.NEW) {
                    fun openReleaseLink(url: String) {
                        try {
                            launchFileIntent(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, appText(R.string.theme_source_error), Toast.LENGTH_SHORT).show()
                        } catch (_: SecurityException) {
                            Toast.makeText(context, appText(R.string.theme_source_error), Toast.LENGTH_SHORT).show()
                        }
                    }
                    last.downloadUrl(BuildConfig.VERSION_CODE)?.let { url ->
                        add(MenuChoice(R.string.update_download, icon = R.drawable.ic_home_download) {
                            openReleaseLink(url)
                        })
                    }
                    add(MenuChoice(R.string.update_open, icon = R.drawable.ic_access_link,
                        detailText = last.notes.ifBlank { appText(R.string.update_no_notes) }) {
                        openReleaseLink(RELEASES_PAGE)
                    })
                }
            }
            MenuPage.ABOUT -> listOf(
                MenuChoice(R.string.app_name, detailText = appText(
                    R.string.about_details, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.BUILD_DATE
                )) {}
            )
            MenuPage.LANGUAGE -> AppLanguage.entries.map { language ->
                MenuChoice(language.title, selected = AppLanguageSettings.current == language) {
                    AppLanguageSettings.select(context, language)
                    closeOrBack()
                }
            }
            MenuPage.OTHER -> buildList {
                if (!choosingFolder) add(MenuChoice(R.string.home_startup) { show(MenuPage.STARTUP, nested = true) })
                if (!choosingFolder) add(MenuChoice(R.string.zip_verify_extracted, selected = verifyExtractedFiles,
                    toggle = true, detail = R.string.zip_verify_extracted_description) {
                    browser.toggleVerifyExtractedFiles()
                })
                if (snapshot.access == SharedAccessStatus.PERMISSION_REQUIRED ||
                    access.legacyWriteMissing(snapshot.access)
                ) add(MenuChoice(R.string.allow_shared_storage) {
                    val panel = settingsPanel ?: active
                    show(null)
                    requestAccess(panel)
                })
            }
            MenuPage.EXTENDED -> buildList {
                add(MenuChoice(R.string.browser_saf_advanced,
                    detail = R.string.saf_limits.takeIf { Build.VERSION.SDK_INT >= 30 }) {
                    val panel = settingsPanel ?: active
                    show(null)
                    sourceError = null
                    pickerPanel = panel.name
                    try {
                        picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                            TREE_MODES or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
                    } catch (_: ActivityNotFoundException) {
                        pickerPanel = null
                        sourceError = R.string.browser_saf_error
                    } catch (_: SecurityException) {
                        pickerPanel = null
                        sourceError = R.string.browser_saf_error
                    }
                })
                if (!choosingFolder) {
                    add(MenuChoice(R.string.shizuku_title, detail = adbStatus.description(shizukuRoot)) {
                        AdbSession.refresh()
                        show(MenuPage.SHIZUKU, nested = true)
                    })
                    add(MenuChoice(R.string.root_title, detail = rootStatus.description()) {
                        show(MenuPage.ROOT, nested = true)
                    })
                }
                add(MenuChoice(R.string.browser_private) {
                    val panel = settingsPanel ?: active
                    show(null)
                    browser.navigate(panel, BrowserLocation.Private())
                })
            }
            MenuPage.ROOT -> rootChoices(ReadMode.SU)
            MenuPage.SHIZUKU -> if (shizukuRoot) rootChoices(ReadMode.SHIZUKU_ROOT) else buildList {
                if (adbStatus == AdbStatus.READY) add(writeChoice(ReadMode.ADB))
                for ((folder, title) in listOf("data" to R.string.adb_data, "obb" to R.string.adb_obb)) {
                    add(MenuChoice(title, icon = R.drawable.ic_context_open_folder, detail = adbStatus.description()) {
                        AdbSession.connect(ReadMode.ADB) { status ->
                            if (menu == MenuPage.SHIZUKU) {
                                if (status in setOf(AdbStatus.READY, AdbStatus.CONNECTING, AdbStatus.NEED_PERMISSION, AdbStatus.DENIED)) {
                                    pendingAdb = folder
                                } else operations.notifyFailure("Shizuku", resources.getString(status.description()))
                            }
                        }
                    })
                }
                add(MenuChoice(R.string.adb_refresh, icon = R.drawable.ic_zip_unarchive, detail = adbStatus.description()) {
                    pendingAdb = null
                    AdbSession.refresh()
                })
            }
            MenuPage.STARTUP -> listOf(
                StartupDestination.HOME to R.string.home_title,
                StartupDestination.LAST_DIRECTORIES to R.string.home_last_directories
            ).map { (destination, title) ->
                MenuChoice(title, selected = startupDestination == destination) {
                    browser.setStartupDestination(destination)
                    closeOrBack()
                }
            }
        }
    }

    val handleInput by rememberUpdatedState<(InputAction) -> Boolean> handler@{ action ->
        if (favoriteRemoval != null) {
            handleConfirmationAction(action, removeFavoriteFocused, { removeFavoriteFocused = it },
                { finishFavoriteRemoval(true) }, { finishFavoriteRemoval(false) })
            return@handler true
        }
        favoriteEdit?.let { edit ->
            edit.navigation.handle(action, { edit.value }, { edit.value = it },
                { submitFavoriteName(edit) }, { favoriteEdit = null })
            return@handler true
        }
        if (favoritePanel != null) {
            val menuRows = favoriteRows()
            val current = menuRows.getOrNull(favoriteMenu.index(menuRows))
            val commands = favoriteMenu.commands
            when (action) {
                InputAction.MOVE_UP, InputAction.PAGE_UP -> if (commands.isEmpty()) favoriteMenu.move(menuRows, -1) else favoriteMenu.moveCommand(-1)
                InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> if (commands.isEmpty()) favoriteMenu.move(menuRows, 1) else favoriteMenu.moveCommand(1)
                InputAction.OPEN -> if (listReady(BrowserList.FAVORITES,
                        if (commands.isEmpty()) favoriteMenu.index(menuRows) else favoriteMenu.commandIndex)) {
                    if (commands.isEmpty()) current?.let(::openFavoriteRow)
                    else commands.getOrNull(favoriteMenu.commandIndex)?.let(::runFavoriteCommand)
                }
                InputAction.SELECT -> if (commands.isEmpty() && !practice && !choosingFolder &&
                    listReady(BrowserList.FAVORITES, favoriteMenu.index(menuRows))) favoriteMenu.beginSelect(current)
                InputAction.CONTEXT_MENU -> if (commands.isEmpty() &&
                    listReady(BrowserList.FAVORITES, favoriteMenu.index(menuRows))) openFavoriteCommands()
                InputAction.BACK -> backFromFavorites()
                else -> Unit
            }
            return@handler true
        }
        if (promptVisible) {
            handleConfirmationAction(action, grantFocused, { grantFocused = it },
                { finishPermissionPrompt(true) }, { finishPermissionPrompt(false) })
            return@handler true
        }
        val running = operations.dialog as? FileOperationDialog.Running
        if (running?.asking == true) {
            handleConfirmationAction(action, running.interruptFocused, running::focusInterrupt,
                operations::interrupt, running::continueWork)
            input.stopRepeating()
            return@handler true
        }
        if (running?.cancelling == true) return@handler true
        operations.conflict?.let { conflict ->
            when (action) {
                InputAction.MOVE_UP -> conflict.move(-1)
                InputAction.MOVE_DOWN -> conflict.move(1)
                InputAction.OPEN -> if (listReady(BrowserList.CONFLICT, conflict.displayedIndex())) {
                    if (conflict.selected == ConflictChoice.CANCEL) operations.close() else conflict.choose(conflict.selected)
                }
                InputAction.BACK -> operations.close()
                InputAction.SELECT -> {
                    input.stopRepeating()
                    conflict.applyToAll = !conflict.applyToAll
                }
                else -> Unit
            }
            return@handler true
        }
        operations.dialog?.let { dialog ->
            if (dialog is BatchEdit) {
                dialog.handle(action, operations::close) { browser.submitBatch(operationStorage, dialog) }
                return@handler true
            }
            if (dialog is FileOperationDialog.Name && dialog.pendingExtension != null) {
                handleConfirmationAction(action, operations.confirmFocused, { operations.confirmFocused = it },
                    { finishExtensionChange(dialog, true) }, { finishExtensionChange(dialog, false) })
                return@handler true
            }
            if (dialog is FileOperationDialog.InstallApk &&
                (dialog.stage == ApkInstallStage.PERMISSION || dialog.stage == ApkInstallStage.CONTINUE)
            ) {
                handleConfirmationAction(action, operations.confirmFocused, { operations.confirmFocused = it },
                    { advanceApkInstall(dialog) }, operations::close, input::stopRepeating)
                return@handler true
            }
            if (dialog is FileOperationDialog.Name) {
                if (!dialog.submitting) dialog.navigation.handle(action, { dialog.value }, { dialog.value = it },
                    { browser.submitName(operationStorage, dialog) }, operations::close)
                return@handler true
            }
            if (dialog is ChecksumDialog) {
                when (action) {
                    InputAction.MOVE_UP, InputAction.PAGE_UP -> dialog.move(-1)
                    InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> dialog.move(1)
                    InputAction.OPEN -> if (dialog.cursor == dialog.lastIndex) operations.close()
                        else dialog.copy(context, dialog.cursor)
                    InputAction.BACK -> operations.close()
                    else -> Unit
                }
                return@handler true
            }
            if (dialog is FileOperationDialog.Confirm) {
                handleConfirmationAction(action, operations.confirmFocused, { operations.confirmFocused = it },
                    { confirmDelete(dialog.items) }, operations::close, input::stopRepeating)
                return@handler true
            }
            when (action) {
                InputAction.MOVE_UP, InputAction.PAGE_UP -> operations.confirmFocused = true
                InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> operations.confirmFocused = false
                InputAction.OPEN -> when (dialog) {
                    is BatchEdit, is FileOperationDialog.Name, is FileOperationDialog.Confirm -> Unit // Handled above.
                    is FileOperationDialog.InstallApk -> if (operations.confirmFocused) advanceApkInstall(dialog) else operations.close()
                    is FileOperationDialog.Message -> if (dialog.propertyFile != null && operations.confirmFocused)
                        browser.checksums(operationStorage, dialog) else operations.close()
                    is FileOperationDialog.Running -> operations.close()
                    is ChecksumDialog -> Unit
                }
                InputAction.BACK -> operations.close()
                else -> Unit
            }
            return@handler true
        }
        browser.zipDestination?.let { request ->

            when (action) {
                InputAction.MOVE_UP, InputAction.PAGE_UP -> request.move(-1)
                InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> request.move(1)
                InputAction.OPEN -> if (listReady(BrowserList.ZIP_DESTINATION, request.cursor))
                    chooseZipDestination(request, ZipDestinationChoice.entries[request.cursor])
                InputAction.BACK -> {
                    input.stopRepeating()
                    browser.backFromZipDestination(request)
                }
                else -> Unit
            }
            return@handler true
        }
        contextMenu?.let {
            val row = it.commands.indexOf(it.selected)
            if (action == InputAction.OPEN && row >= 0 && !listReady(BrowserList.CONTEXT, row, it.selected?.name)) return@handler true
            val result = it.handle(action)
            if (action == InputAction.CONTEXT_MENU && it.selected == ContextCommand.COPY && result.invocation == null)
                reportBlockedQuickCopy(it)
            applyContext(result)
            practiceMode?.report?.invoke(action, result.menu != it, false)
            return@handler true
        }
        when (val search = browser.search.session) {
            is SearchSession.Scope -> {
                val searchScopes = searchScopes()
                val index = searchScopes.indexOfFirst { it.id == search.focusedId }.coerceAtLeast(0)
                when (action) {
                    InputAction.MOVE_UP, InputAction.PAGE_UP, InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> {
                        val direction = if (action == InputAction.MOVE_UP || action == InputAction.PAGE_UP) -1 else 1
                        search.focusedId = nextCursorIndex(index, direction, searchScopes.size)
                            ?.let { searchScopes[it].id }
                    }
                    InputAction.OPEN -> searchScopes.getOrNull(index)?.takeIf { listReady(BrowserList.SEARCH_SCOPE, index, it.id) }?.let {
                        if (it.roots.isNotEmpty()) {
                            input.stopRepeating()
                            browser.search.chooseScope(search, it.roots)
                        }
                    }
                    InputAction.BACK -> closeSearch()
                    else -> Unit
                }
                return@handler true
            }
            is SearchSession.Draft -> {
                if (action == InputAction.SELECT) {
                    input.stopRepeating()
                    search.recursive = !search.recursive
                } else search.navigation.handle(action, { search.value }, { search.value = it },
                    { browser.submitSearch(search) }, ::closeSearch)
                return@handler true
            }
            is SearchSession.Results -> {
                when (action) {
                    InputAction.MOVE_UP -> search.move(-1)
                    InputAction.MOVE_DOWN -> search.move(1)
                    InputAction.PAGE_UP -> search.move(-search.pageSize)
                    InputAction.PAGE_DOWN -> search.move(search.pageSize)
                    InputAction.OPEN -> if (listReady(BrowserList.SEARCH_RESULTS, search.cursor, search.matches.getOrNull(search.cursor)?.id))
                        search.matches.getOrNull(search.cursor)?.let { openResult(search, it) }
                    InputAction.SELECT -> if (listReady(BrowserList.SEARCH_RESULTS, search.cursor, search.matches.getOrNull(search.cursor)?.id)) search.beginSelectionHold()
                    InputAction.CONTEXT_MENU -> if (listReady(BrowserList.SEARCH_RESULTS, search.cursor, search.matches.getOrNull(search.cursor)?.id)) openSearchContext(search)
                    InputAction.BACK -> closeSearch()
                    else -> Unit
                }
                return@handler true
            }
            null -> Unit
        }
        val snapshot = browser.state.value
        val id = snapshot.active
        val panel = snapshot.panel(id)
        val page = menu
        val previousToolbar = toolbarFocus?.let { item ->
            val available = if (choosingFolder) folderToolbarItems else toolbarNavigationItems
            item.takeIf { it in available } ?: ToolbarItem.HOME
        }
        val command = browserCommand(action, page != null)
        val previousMenuCursor = cursor
        if (page != null) {
            val options = choices(page)
            val choice = options.getOrNull(cursor)
            val delta = when (action) {
                InputAction.PAGE_UP -> -1
                InputAction.PAGE_DOWN -> 1
                else -> 0
            }
            if (choice?.title == R.string.panel_corner_radius && delta != 0) {
                browser.previewPanelRadius(browser.appearance.value.radius + delta)
            } else when (command) {
                BrowserCommand.MENU_UP, BrowserCommand.MENU_DOWN -> {
                    val step = if (command == BrowserCommand.MENU_UP) -1 else 1
                    var next = cursor + step
                    while (next in options.indices && !options[next].enabled) next += step
                    if (next in options.indices) cursor = next
                }
                BrowserCommand.MENU_OPEN -> if (choice?.enabled == true && listReady(BrowserList.MAIN_MENU, cursor)) choice.choose()
                BrowserCommand.MENU_CLOSE -> closeOrBack()
                else -> Unit
            }
        } else if (previousToolbar != null) {
            fun moveToolbar(delta: Int) = previousToolbar.move(delta,
                if (choosingFolder) folderToolbarItems else toolbarNavigationItems)
            when (action) {
                InputAction.PAGE_UP -> focusToolbar(moveToolbar(-1))
                InputAction.PAGE_DOWN -> focusToolbar(moveToolbar(1))
                InputAction.MOVE_DOWN -> focusToolbar(null)
                InputAction.BACK -> focusToolbar(null)
                InputAction.FOCUS_TOOLBAR -> toggleToolbarFocus()
                InputAction.SELECT -> if (choosingFolder) chooseCurrentDestination()
                InputAction.OPEN -> activateToolbar(previousToolbar)
                InputAction.PANEL_ONE -> activatePanel(PanelId.FIRST)
                InputAction.PANEL_TWO -> activatePanel(PanelId.SECOND)
                InputAction.OPEN_APP_MENU -> show(MenuPage.MAIN)
                else -> Unit
            }
        } else {
            when (command) {
                BrowserCommand.UP, BrowserCommand.DOWN, BrowserCommand.PAGE_UP, BrowserCommand.PAGE_DOWN,
                BrowserCommand.OPEN, BrowserCommand.SELECT -> {
                    val entries = rows.read(id, snapshot, homeEntries)
                    val index = entries.cursorIndex(panel.cursorId)
                    val target = entries.getOrNull(index.coerceAtLeast(0))
                    val step = visibleRows[id]?.takeIf { it.first == panel.request }?.second?.coerceAtLeast(1) ?: 1
                    val grid = grids[id]?.takeIf { it.count == entries.size }
                    fun GridRows.moveGrid(direction: Int, horizontal: Boolean) {
                        pageTargets.getValue(id).value = null
                        val next = move(index, direction, horizontal)
                        if (next != index) browser.moveCursor(entries, next - index.coerceAtLeast(0))
                    }
                    when (command) {
                        BrowserCommand.OPEN -> if (!practice && !choosingFolder &&
                            panel.status in setOf(ReadStatus.NO_ACCESS, ReadStatus.ERROR) &&
                            (panel.location is BrowserLocation.Shared || panel.location is BrowserLocation.Adb ||
                                panel.location is BrowserLocation.Saf)) extendedAccess(id)
                        else if (cursorReady(id, panel.request, target?.id)) openEntry(id, target)
                        BrowserCommand.SELECT -> if (choosingFolder) chooseCurrentDestination()
                            else if (cursorReady(id, panel.request, target?.id)) browser.beginSelectionHold(id, target, entries)
                        BrowserCommand.UP -> {
                            pageTargets.getValue(id).value = null
                            if (entersToolbar(grid?.row(index) ?: index, input.isSelectionPressed())) toggleToolbarFocus()
                            else if (grid != null) grid.moveGrid(-1, false)
                            else browser.moveCursor(entries, -1)
                        }
                        BrowserCommand.DOWN -> {
                            pageTargets.getValue(id).value = null
                            if (grid != null) grid.moveGrid(1, false) else browser.moveCursor(entries, 1)
                        }
                        BrowserCommand.PAGE_UP, BrowserCommand.PAGE_DOWN -> {
                            val direction = if (command == BrowserCommand.PAGE_UP) -1 else 1
                            input.stopOppositePageRepeating(direction)
                            if (grid != null) grid.moveGrid(direction, true) else {
                                browser.moveCursor(entries, direction * step)
                                val next = browser.state.value.panel(id).cursorId
                                if (next != null && next != panel.cursorId)
                                    pageTargets.getValue(id).value = PanelPageTarget(panel.request, next, direction)
                                else if (pageTargets.getValue(id).value?.direction != direction)
                                    pageTargets.getValue(id).value = null
                            }
                        }
                        else -> Unit
                    }
                }
                BrowserCommand.HISTORY -> {
                    input.stopVerticalRepeating()
                    if (choosingFolder) onExit() else browser.goBack(id)
                }
                BrowserCommand.FIRST -> activatePanel(PanelId.FIRST)
                BrowserCommand.SECOND -> activatePanel(PanelId.SECOND)
                BrowserCommand.MENU -> show(MenuPage.MAIN)
                BrowserCommand.FOCUS_TOOLBAR -> toggleToolbarFocus()
                BrowserCommand.CONTEXT_MENU -> {
                    if (panel.selectedIds.isNotEmpty() || cursorReady(id, panel.request, panel.cursorId)) openContext()
                }
                else -> Unit
            }
        }
        val updated = browser.state.value
        practiceMode?.report?.invoke(action,
            updated != snapshot || menu != page || contextMenu != null || toolbarFocus != previousToolbar ||
                (page != null && (cursor != previousMenuCursor || command == BrowserCommand.MENU_OPEN)),
            command in setOf(BrowserCommand.UP, BrowserCommand.DOWN, BrowserCommand.PAGE_UP, BrowserCommand.PAGE_DOWN) &&
                updated.panel(id).selectedIds != panel.selectedIds)
        true
    }
    val handleHotkey by rememberUpdatedState<(HotkeyAction) -> Boolean> shortcut@{ action ->
        if (practice || choosingFolder || promptVisible || favoritePanel != null || menu != null ||
            contextMenu != null || operations.dialog != null || operations.conflict != null ||
            browser.search.session != null || browser.zipDestination != null
        ) return@shortcut false
        val snapshot = browser.state.value
        val id = snapshot.active
        val panel = snapshot.panel(id)
        val cursorItem = (rows.read(id, snapshot, homeEntries).currentEntry(panel.cursorId) as? PanelEntry.File)?.item
        val usesCursor = when (action) {
            HotkeyAction.SELECT_EXTENSION, HotkeyAction.PROPERTIES -> true
            HotkeyAction.RENAME, HotkeyAction.DELETE, HotkeyAction.QUICK_COPY, HotkeyAction.QUICK_MOVE ->
                panel.selectedIds.isEmpty()
            else -> false
        }
        if (usesCursor && !cursorReady(id, panel.request, panel.cursorId)) return@shortcut true
        when (action) {
            HotkeyAction.HOME -> activateToolbar(ToolbarItem.HOME)
            HotkeyAction.FAVORITES -> activateToolbar(ToolbarItem.FAVORITES)
            HotkeyAction.REFRESH -> browser.refresh(id)
            HotkeyAction.SEARCH -> activateToolbar(ToolbarItem.SEARCH)
            HotkeyAction.FOCUS_TOOLBAR -> toggleToolbarFocus()
            HotkeyAction.APP_MENU -> show(MenuPage.MAIN)
            HotkeyAction.SELECT_ALL, HotkeyAction.CLEAR_SELECTION -> {
                browser.endSelectionHold()
                if (action == HotkeyAction.SELECT_ALL) browser.selectAll(id) else browser.clearSelection(id)
            }
            HotkeyAction.PASTE, HotkeyAction.CREATE_FOLDER, HotkeyAction.RENAME, HotkeyAction.DELETE, HotkeyAction.PROPERTIES -> {
                val directory = panel.location.takeIf { panel.status == ReadStatus.READY }
                val command = when (action) {
                    HotkeyAction.PASTE -> ContextCommand.PASTE
                    HotkeyAction.CREATE_FOLDER -> ContextCommand.CREATE_FOLDER
                    HotkeyAction.RENAME -> ContextCommand.RENAME
                    HotkeyAction.DELETE -> ContextCommand.DELETE
                    else -> ContextCommand.PROPERTIES
                }
                val realDirectory = if (directory is BrowserLocation.Adb)
                    directory else directory?.zipWritableLocation()
                val source = if (command == ContextCommand.PROPERTIES) directory else realDirectory
                val items = if (source == null || command == ContextCommand.PASTE || command == ContextCommand.CREATE_FOLDER) emptyList()
                    else if (command == ContextCommand.PROPERTIES) listOfNotNull(cursorItem)
                    else if (panel.selectedIds.isEmpty()) listOfNotNull(cursorItem)
                    else panel.files.filter { it.resource.id in panel.selectedIds }
                browser.endSelectionHold()
                performFileCommand(command, id, realDirectory, source?.let { parent ->
                    items.map { OperationSource(parent, it) }
                }.orEmpty())
            }
            HotkeyAction.HISTORY_BACK, HotkeyAction.HISTORY_FORWARD -> {
                if (browser.moveHistory(id, forward = action == HotkeyAction.HISTORY_FORWARD)) focusToolbar(null)
            }
            HotkeyAction.TOGGLE_PANELS -> browser.setDisplay(
                if (twoPanelsVisible || snapshot.mode == DisplayMode.DUAL) DisplayMode.SINGLE else DisplayMode.DUAL
            )
            HotkeyAction.SELECT_EXTENSION -> return@shortcut cursorItem?.let {
                browser.selectByExtension(id, it.resource.id)
            } == true
            HotkeyAction.QUICK_COPY, HotkeyAction.QUICK_MOVE -> {
                val location = panel.location?.zipWritableLocation()
                    ?: (panel.location as? BrowserLocation.Adb)
                    ?: return@shortcut false
                if (panel.status != ReadStatus.READY) return@shortcut false
                val items = if (panel.selectedIds.isEmpty()) listOfNotNull(cursorItem)
                    else panel.files.filter { it.resource.id in panel.selectedIds }
                if (items.isEmpty()) return@shortcut false
                browser.endSelectionHold()
                quickTransfer(id, items.map { OperationSource(location, it) }, action == HotkeyAction.QUICK_MOVE)
            }
        }
        true
    }
    DisposableEffect(input) {
        input.browserHandler = { handleInput(it) }
        input.browserHotkeyHandler = { handleHotkey(it) }
        input.browserTextEntry = { favoriteEdit != null || (operations.dialog as? BatchEdit)?.editing == true ||
            (operations.dialog as? FileOperationDialog.Name)?.let { it.pendingExtension == null } == true ||
            browser.search.session is SearchSession.Draft }
        input.onPageDirectionReleased = browser::savePanelAppearance
        input.onSelectionEnded = {
            favoriteMenu.endHold()
            (browser.search.session as? SearchSession.Results)?.endSelectionHold()
            browser.endSelectionHold()
        }
        input.onSelectionHeld = {
            val search = browser.search.session as? SearchSession.Results
            if (search == null) browser.selectAllFromHold() else search.selectAllFromHold()
        }
        input.browserTraceContext = {
            val overlay = when {
                favoritePanel != null -> "favorites"
                contextMenu != null -> "context"
                else -> menu?.name ?: toolbarFocus?.let { "toolbar:$it" } ?: "list"
            }
            "panel=${resources.getString(browser.state.value.active.shortName)} overlay=$overlay"
        }
        onDispose {
            browser.endSelectionHold()
            input.browserHandler = null
            input.browserHotkeyHandler = null
            input.browserTextEntry = null
            input.browserTraceContext = null
            input.onPageDirectionReleased = null
            browser.savePanelAppearance()
            input.onSelectionEnded = null
            input.onSelectionHeld = null
            input.cancelSelectionTimer()
        }
    }

    BackHandler(enabled = favoritePanel != null || choosingFolder || practice || promptVisible || operations.dialog != null || zipDestination != null || searchSession != null || contextMenu != null || menu != null || toolbarFocus != null ||
        state.panel(state.active).hasHistory || state.panel(state.active).location.isHomeRoot()) {
        input.observeSystemBack()
        when {
            favoriteRemoval != null -> finishFavoriteRemoval(false)
            favoriteEdit != null -> favoriteEdit = null
            favoritePanel != null -> backFromFavorites()
            promptVisible -> finishPermissionPrompt(false)
            operations.dialog is BatchEdit -> (operations.dialog as BatchEdit).back(operations::close)
            operations.dialog != null -> {
                val name = operations.dialog as? FileOperationDialog.Name
                if (name?.pendingExtension != null) finishExtensionChange(name, false) else operations.close()
            }
            zipDestination != null -> {
                input.stopRepeating()
                browser.backFromZipDestination(zipDestination)
            }
            contextMenu != null -> contextMenu?.let { applyContext(it.handle(InputAction.BACK)) }
            browser.search.session != null -> closeSearch()
            menu != null -> closeOrBack()
            toolbarFocus != null -> focusToolbar(null)
            choosingFolder -> onExit()
            practice && browser.state.value.panel(browser.state.value.active).history.isEmpty() -> onExit()
            else -> {
                input.stopVerticalRepeating()
                browser.goBack(browser.state.value.active)
            }
        }
    }
    LaunchedEffect(restoreBrowserFocus, contextMenu, operations.dialog, searchSession, zipDestination, favoritePanel, menu) {
        if (restoreBrowserFocus && contextMenu == null && menu == null && operations.dialog == null &&
            searchSession == null && zipDestination == null && favoritePanel == null) {
            browserFocus.requestFocus()
            restoreBrowserFocus = false
        }
    }
    LaunchedEffect(restoreFavoriteFocus, favoritePanel, menu) {
        if (restoreFavoriteFocus && favoritePanel == null && menu == null) {
            browserFocus.requestFocus()
            restoreFavoriteFocus = false
        }
    }
    val notice = operations.notice
    LaunchedEffect(notice) {
        if (notice != null) {
            delay((notice.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            operations.dismissNotice(notice)
        }
    }
    Box(modifier.fillMaxSize()) {
        val operationDialog = operations.dialog
        val searchResults = searchSession as? SearchSession.Results
        val paneResults = searchResults?.takeIf { it.fromHome }
        val showSearchResults: @Composable (SearchSession.Results) -> Unit = { results ->
            key(results) {
                FileSearchResults(
                    results,
                    blocked = contextMenu != null || operationDialog != null || promptVisible || zipDestination != null,
                    onOpen = { openResult(results, it) },
                    onContext = { openSearchContext(results, it) },
                    onClose = ::closeSearch,
                    onNavigation = { reportList(BrowserList.SEARCH_RESULTS, it) }
                )
            }
        }
        val underlying = if (favoriteEdit == null && favoriteRemoval == null && contextMenu == null && !promptVisible && operationDialog == null &&
            (searchSession == null || paneResults != null) && zipDestination == null)
            Modifier else Modifier.clearAndSetSemantics { }
        if (searchSession is SearchSession.Scope) {
            SearchScopeMenu(searchSession, searchScopes(), onCancel = ::closeSearch,
                onNavigation = { reportList(BrowserList.SEARCH_SCOPE, it) }) {
                input.stopRepeating()
                searchScopes().firstOrNull { current -> current.id == it.id }?.let { current ->
                    browser.search.chooseScope(searchSession, current.roots)
                }
            }
        } else if (searchResults != null && paneResults == null) {
            showSearchResults(searchResults)
        } else Column(underlying.fillMaxSize().padding(horizontal = 4.dp)) {
            if (choosingFolder) {
                val activeInput = input.activeInput
                val fallback = input.devices.firstOrNull { !it.keyboard } ?: input.devices.firstOrNull()
                fun command(action: InputAction, label: String): String {
                    val key = input.layout.bindingFor(activeInput?.profile ?: fallback?.profile, activeInput?.keyboard ?: (fallback?.keyboard == true), action)
                    return if (key == null) label else "${key.friendlyName()} — $label"
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val buttonPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(appText(when {
                                themePicker?.settings == SettingsPath.IMPORT -> R.string.settings_import
                                themePicker?.settings == SettingsPath.EXPORT -> R.string.settings_export
                                importingTheme -> R.string.theme_import
                                themePicker != null -> R.string.theme_export
                                else -> R.string.zip_extract_title
                            }), style = MaterialTheme.typography.titleMedium)
                            Text(appText(if (themePicker?.settings == SettingsPath.IMPORT) R.string.settings_choose_file
                                else if (importingTheme) R.string.theme_choose_file else R.string.zip_extract_pick_destination),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(
                            modifier = Modifier.widthIn(max = this@BoxWithConstraints.maxWidth * 0.39f),
                            contentPadding = buttonPadding,
                            enabled = if (importingTheme) toolbarFocus == null
                                else writableDestination(state.panel(state.active)) != null,
                            onClick = {
                                if (importingTheme) handleInput(InputAction.OPEN) else chooseCurrentDestination()
                            }
                        ) {
                            Text(
                                if (importingTheme) command(InputAction.OPEN, appText(R.string.theme_picker_open))
                                else command(InputAction.SELECT, appText(R.string.zip_extract_choose_current)),
                                textAlign = TextAlign.Center
                            )
                        }
                        TextButton(
                            modifier = Modifier.widthIn(max = this@BoxWithConstraints.maxWidth * 0.26f),
                            contentPadding = buttonPadding,
                            onClick = onExit
                        ) {
                            Text(command(InputAction.BACK, appText(R.string.pc_cancel)), textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            if (favoritePanel == null) BrowserToolbar(
                state.active,
                focused = toolbarFocus.takeIf { menu == null && contextMenu == null },
                panelsEnabled = menu == null && searchSession == null,
                showLabels = showIconLabels,
                folderPicker = choosingFolder,
                onAction = ::activateToolbar
            )

            val page = menu
            if (favoritePanel != null) {
                FavoriteMenuContent(
                    favoriteMenu, favoriteRows(), showHint = !practice && favoriteEntries.isEmpty(),
                    editable = !practice && !choosingFolder,
                    interactive = favoriteEdit == null && favoriteRemoval == null && !promptVisible && operationDialog == null,
                    onOpen = ::openFavoriteRow, onToggle = favoriteMenu::toggle,
                    onContext = { openFavoriteCommands(it) }, onCommand = ::runFavoriteCommand,
                    onNavigation = { reportList(BrowserList.FAVORITES, it) }
                )
            } else if (page != null) {
                val themeMode by browser.themeMode.collectAsState()
                val imported by browser.importedTheme.collectAsState()
                val saved by browser.savedThemes.collectAsState()
                val options = choices(page, state, appearance, themeMode, saved, imported)
                if (page == MenuPage.USER_THEMES || page == MenuPage.DELETE_THEME) {
                    LaunchedEffect(page, options.size) {
                        if (menu == page && options.isNotEmpty() && cursor > options.lastIndex) cursor = options.lastIndex
                    }
                }
                val menuList = rememberLazyListState()
                val navigation = rememberPocketListCursor(menuList,
                    cursor.takeIf { it in options.indices && !promptVisible && operationDialog == null })
                ReportPocketListCursor(navigation) { reportList(BrowserList.MAIN_MENU, it) }
                val target = if (page == MenuPage.CONFIRM_THEME) saved.firstOrNull { it.id == removingTheme } else null
                val title = if (target != null) stringResource(R.string.theme_confirm_remove, target.palette.name)
                    else stringResource(page.title)
                if (page == MenuPage.DISPLAY || page == MenuPage.SORT || page == MenuPage.GROUP ||
                    page == MenuPage.FILE_VIEW || page == MenuPage.GRID_SIZE || page == MenuPage.PREVIEWS) {
                    val code = stringResource(state.active.shortName)
                    val heading = stringResource(R.string.panel_menu_title, title, code)
                    Text(panelHeading(heading, code, state.active, panelColor(state.active)), style = MaterialTheme.typography.titleLarge)
                } else {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                }
                LazyColumn(state = menuList, modifier = Modifier.weight(1f, fill = false)
                    .pocketEnter(PocketMotion.Screen, page)
                    .pocketEdge(navigation, pocketColors.cursor).pocketScrollIndicator(menuList, sideGutter = 4.dp)) {
                    itemsIndexed(options) { index, item ->
                        if (page.licenseAsset != null) {
                            Text(item.detailText ?: stringResource(item.title),
                                modifier = Modifier.fillMaxWidth().pocketCursor(navigation.accepts(index), pocketColors.cursor)
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                            return@itemsIndexed
                        }
                        if (item.title == R.string.panel_corner_radius) {
                            PanelRadiusRow(appearance, state.active, navigation.accepts(index),
                                onValueChange = { radius ->
                                    cursor = index
                                    browser.previewPanelRadius(radius)
                                },
                                onFinished = browser::savePanelAppearance)
                            return@itemsIndexed
                        }
                        val favorite = item.title == R.string.favorite_menu
                        if (favorite && restoreFavoriteFocus) LaunchedEffect(Unit) {
                            favoriteFocus.requestFocus()
                            restoreFavoriteFocus = false
                        }
                        SettingsMenuRow(
                            item.label ?: stringResource(item.title), item.icon, focused = navigation.accepts(index),
                            modifier = if (favorite) Modifier.focusRequester(favoriteFocus) else Modifier,
                            detail = item.detailText ?: item.detail?.let { stringResource(it) },
                            trailing = when (item.title) {
                                R.string.motion_single -> stringResource(motion.single.title)
                                R.string.motion_dual -> stringResource(motion.dual.title)
                                R.string.theme_title -> imported?.palette?.name ?: stringResource(themeMode.title)
                                else -> null
                            },
                            singleChoice = page == MenuPage.FONT_SIZE || page == MenuPage.SINGLE_MOTION || page == MenuPage.DUAL_MOTION ||
                                page == MenuPage.LANGUAGE || page == MenuPage.GROUP || page.category != null ||
                                (page == MenuPage.USER_THEMES && item.label != null),
                            checked = item.selected.takeIf { item.toggle }, selected = item.selected,
                            onChoose = if (page == MenuPage.ABOUT || item.title == R.string.project_themes) null else ({ cursor = index; item.choose() })
                        )
                    }
                }
            } else {
                sourceError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }

                ExplorerPanels(
                    mode = state.mode,
                    active = state.active,
                    singlePanel = paneResults?.panel ?: state.active,
                    motion = motion,
                    volumeStatus = state.volumeStatus,
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(bottom = 4.dp)
                        .focusRequester(browserFocus).focusable(),
                    onLayout = { dual ->
                        twoPanelsVisible = dual
                        if (dual) browser.showBoth()
                    }
                ) { id, dual, panelSwitch ->
                    if (paneResults?.panel == id) {
                        Box(Modifier.weight(1f)) { showSearchResults(paneResults) }
                    } else ObserveBrowserPanel(browserSnapshot, id) { live, cursorId ->
                        val view = views.getValue(id).value
                        // Keep the last grid inert during short directory reads. Never defer READY or errors.
                        var previous by remember(id, view.grid) { mutableStateOf<PanelState?>(null, androidx.compose.runtime.referentialEqualityPolicy()) }
                        var expired by remember(live.request, live.status) { mutableStateOf(false) }
                        val pending = view.grid && live.status == ReadStatus.LOADING && !expired &&
                            live.location != BrowserLocation.Home && live.location != BrowserLocation.Volumes
                        val retained = if (pending) previous?.takeIf { it.location != live.location } else null
                        if (retained != null) {
                            LaunchedEffect(live.request) {
                                delay(120)
                                expired = true
                            }
                        } else {
                            androidx.compose.runtime.SideEffect {
                                previous = live.takeIf {
                                    view.grid && it.status == ReadStatus.READY && it.location != null &&
                                        it.location != BrowserLocation.Home && it.location != BrowserLocation.Volumes
                                }
                            }
                        }
                        val panel = retained ?: live
                        FilePanel(
                            view = view, frozen = retained != null,
                            onGrid = { grid -> if (grid == null) grids.remove(id) else grids[id] = grid },
                            id = id,
                            state = panel,
                            cursor = cursorId,
                            pageTarget = {
                                val current = browser.state.value
                                val livePanel = current.panel(id)
                                pageTargets.getValue(id).value?.takeIf {
                                    current.active == id && it.request == panel.request &&
                                        it.request == livePanel.request && it.cursor == livePanel.cursorId
                                }
                            },
                            active = state.active == id,
                            dual = dual,
                            panelSwitch = panelSwitch,
                            practice = practice,
                            entries = rows.read(id, panel, state.volumes, state.volumeStatus, homeEntries),
                            volumes = state.volumes,
                            volumeStatus = state.volumeStatus,
                            legacyUnavailable = state.access == SharedAccessStatus.LEGACY_UNAVAILABLE,
                            onAccess = if (!practice && panel.location != BrowserLocation.Volumes)
                                ({ extendedAccess(id) }) else null,
                            inputBlocked = contextMenu != null || promptVisible || operationDialog != null || searchSession != null || zipDestination != null,
                            cursorVisible = toolbarFocus == null && contextMenu == null && !promptVisible && operationDialog == null && searchSession == null && zipDestination == null,
                            selectionEnabled = !choosingFolder,
                            showDates = state.showDates,
                            onActivate = {
                                if (contextMenu == null && browser.search.session == null && browser.zipDestination == null) {
                                    input.cancelSelectionTimer()
                                    focusToolbar(null)
                                    activatePanel(id)
                                }
                            },
                            onOpen = { entry ->
                                if (contextMenu == null && browser.search.session == null && browser.zipDestination == null) {
                                    pageTargets.getValue(id).value = null
                                    input.cancelSelectionTimer()
                                    focusToolbar(null)
                                    activatePanel(id)
                                    browser.setCursor(id, entry.id)
                                    openEntry(id, entry)
                                }
                            },
                            onContext = { entry -> openContext(entry, id) },
                            onToggleSelection = { entry ->
                                if (contextMenu == null && browser.search.session == null && browser.zipDestination == null) {
                                    input.cancelSelectionTimer()
                                    focusToolbar(null)
                                    browser.toggleSelection(id, entry, rows.read(id, browser.state.value, homeEntries))
                                }
                            },
                            onKeepCursorVisible = { expected, replacement, request ->
                                val current = browser.state.value
                                val panel = current.panel(id)
                                if (contextMenu == null && browser.search.session == null && browser.zipDestination == null &&
                                    current.active == id && panel.request == request && panel.cursorId == expected
                                ) {
                                    browser.setCursor(id, replacement)
                                }
                            },
                            onUserScroll = {
                                pageTargets.getValue(id).value = null
                                input.cancelSelectionTimer()
                            },
                            onVisibleCount = { request, count -> visibleRows[id] = request to count },
                            onCursorPresentation = { request, read ->
                                if (read != null) presentedCursors[id] = request to read
                                else if (presentedCursors[id]?.first == request) presentedCursors.remove(id)
                            },
                            initialPosition = { browser.panelPosition(id, panel) },
                            onPosition = { location, request, position, settled ->
                                browser.rememberPosition(id, location, request, position, settled)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        PocketOverlay(contextMenu.takeIf { operationDialog == null }, PocketMotion.Menu,
            retainOnExit = operationDialog == null) { current, interactive ->
            val active = input.activeInput
            val fallback = input.devices.firstOrNull()
            val quickBinding = input.layout.bindingFor(
                active?.profile ?: fallback?.profile,
                active?.keyboard ?: (fallback?.keyboard == true),
                InputAction.CONTEXT_MENU
            )?.friendlyName()
            BrowserContextMenu(
                current,
                bufferLabel = operations.buffer?.let {
                    appText(if (it.move) Msg.clipboard_move else Msg.clipboard_copy, it.items.size)
                },
                quickBinding = quickBinding,
                interactive = interactive,
                onNavigation = { reportList(BrowserList.CONTEXT, it) },
                onDismiss = { if (interactive) contextMenu?.let { applyContext(it.handle(InputAction.BACK)) } },
                onChoose = { command, quick ->
                    if (interactive) contextMenu?.let {
                        val result = it.choose(command, quick)
                        if (quick && command == ContextCommand.COPY && result.invocation == null) reportBlockedQuickCopy(it)
                        applyContext(result)
                    }
                }
            )
        }
        val conflict = operations.conflict
        val edit = favoriteEdit
        if (edit != null) {
            AdaptiveInputScreen(
                title = stringResource(R.string.favorite_rename),
                value = edit.value,
                onValueChange = { edit.value = it; edit.invalid = false },
                error = if (edit.invalid) stringResource(R.string.favorite_name_required) else null,
                fieldLabel = stringResource(R.string.favorite_name),
                confirmLabel = stringResource(android.R.string.ok),
                cancelLabel = input.cancelLabel(),
                navigation = edit.navigation,
                onConfirm = { submitFavoriteName(edit) },
                onCancel = { favoriteEdit = null },
                input = input
            )
        } else if (searchSession is SearchSession.Draft) {
            AdaptiveInputScreen(
                title = stringResource(R.string.browser_search),
                value = searchSession.value,
                onValueChange = { searchSession.value = it; searchSession.invalid = false },
                error = if (searchSession.invalid) stringResource(R.string.browser_search_query_required) else null,
                fieldLabel = stringResource(R.string.browser_search_query),
                confirmLabel = stringResource(R.string.browser_search_submit),
                cancelLabel = input.cancelLabel(),
                navigation = searchSession.navigation,
                onConfirm = { browser.submitSearch(searchSession) },
                onCancel = ::closeSearch,
                input = input
            ) {
                Row(
                    Modifier.fillMaxWidth().toggleable(searchSession.recursive, role = Role.Checkbox) {
                        searchSession.recursive = it
                    }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = searchSession.recursive, onCheckedChange = null)
                    Text(stringResource(R.string.browser_search_recursive), Modifier.padding(start = 12.dp))
                }
            }
        } else if (conflict != null && (operationDialog as? FileOperationDialog.Running)?.let { it.asking || it.cancelling } != true) {
            FileConflictScreen(conflict, input, operations::close) { reportList(BrowserList.CONFLICT, it) }
        } else if (operationDialog is BatchEdit) {
            BatchRenameScreen(operationDialog, operationStorage, input.cancelLabel(), operations::close) {
                browser.submitBatch(operationStorage, operationDialog)
            }
        } else if (operationDialog is FileOperationDialog.Name && operationDialog.pendingExtension != null) {
            ConfirmationOverlayFrame {
                ConfirmationContent(appText(Msg.pc_change_extension), appText(Msg.pc_rename), input.cancelLabel(),
                    operations.confirmFocused, { finishExtensionChange(operationDialog, true) },
                    { finishExtensionChange(operationDialog, false) }, revealFocused = true) {
                    Text(appText(Msg.pc_the_file_extension_will_change))
                    Text(operationDialog.pendingExtension.orEmpty())
                }
            }
        } else if (operationDialog is FileOperationDialog.Name) {
            AdaptiveInputScreen(
                title = operationDialog.title,
                value = operationDialog.value,
                onValueChange = {
                    if (it.text != operationDialog.value.text) {
                        operationDialog.error = null
                        operationDialog.confirmedExtension = null
                    }
                    operationDialog.value = it
                },
                error = operationDialog.error,
                confirmLabel = appText(Msg.pc_confirm),
                cancelLabel = input.cancelLabel(),
                onConfirm = { browser.submitName(operationStorage, operationDialog) },
                onCancel = operations::close,
                submitting = operationDialog.submitting,
                navigation = operationDialog.navigation,
                options = if (operationDialog.archiveItems == null) null else ({
                    ArchiveOptions(operationDialog)
                }),
                fieldLabel = appText(Msg.pc_name_detail),
                input = input
            )
        }
        PocketOverlay(operationDialog?.takeUnless { it is BatchEdit || it is FileOperationDialog.Name ||
            edit != null || searchSession is SearchSession.Draft ||
            (conflict != null && (it as? FileOperationDialog.Running)?.let { running -> running.asking || running.cancelling } != true)
        }, PocketMotion.Dialog) { displayed, _ ->
            FileOperationOverlay(displayed, operations, operations.confirmFocused, ::confirmDelete, ::advanceApkInstall,
                input.cancelLabel(), input.cancelLabel(appText(Msg.pc_continue)), input::stopRepeating,
                onChecksums = { browser.checksums(operationStorage, it) })
        }
        if (zipDestination != null && operationDialog == null) {
            ZipDestinationScreen(zipDestination,
                onNavigation = { reportList(BrowserList.ZIP_DESTINATION, it) },
                onChoose = { chooseZipDestination(zipDestination, it) },
                onBack = { input.stopRepeating(); browser.backFromZipDestination(zipDestination) })
        }
        if (!practice && operationDialog == null && favoriteRemoval == null && zipDestination == null && searchSession !is SearchSession.Draft && notice != null &&
            notice.expiresAt > SystemClock.elapsedRealtime()
        ) {
            FileOperationNoticeBar(notice, Modifier.align(Alignment.BottomCenter))
        }
        PocketOverlay(favoriteRemoval, PocketMotion.Dialog) { targets, _ ->
            ConfirmationOverlayFrame {
                ConfirmationContent(appText(Msg.pc_remove_from_favorites), stringResource(R.string.favorite_remove),
                    input.cancelLabel(), removeFavoriteFocused, { finishFavoriteRemoval(true) },
                    { finishFavoriteRemoval(false) }, revealFocused = true) {
                    Text(appText(Msg.pc_favorites_to_remove_files_and_folders, targets.size))
                }
            }
        }
        PocketOverlay(writePrompt, PocketMotion.Dialog) { _, _ ->
            ConfirmationOverlayFrame {
                ConfirmationContent(stringResource(R.string.allow_write), stringResource(R.string.allow_write),
                    input.cancelLabel(), grantFocused, { finishPermissionPrompt(true) },
                    { finishPermissionPrompt(false) }, revealFocused = true) {
                    Text(stringResource(R.string.write_warning))
                }
            }
        }
        PocketOverlay(rootPrompt, PocketMotion.Dialog) { mode, _ ->
            ConfirmationOverlayFrame {
                ConfirmationContent(stringResource(R.string.root_confirm, if (mode == ReadMode.SU) "su" else "Shizuku Root"),
                    stringResource(R.string.root_enable), input.cancelLabel(), grantFocused,
                    { finishPermissionPrompt(true) }, { finishPermissionPrompt(false) }, revealFocused = true) {
                    Text(stringResource(R.string.root_warning))
                }
            }
        }
        PocketOverlay(Unit.takeIf { promptVisible && rootPrompt == null && writePrompt == null }, PocketMotion.Dialog) { _, _ ->
            ConfirmationOverlayFrame {
                ConfirmationContent(stringResource(R.string.first_access_title), stringResource(R.string.first_access_grant),
                    input.cancelLabel(stringResource(R.string.first_access_later)), grantFocused,
                    { finishPermissionPrompt(true) }, { finishPermissionPrompt(false) }, revealFocused = true) {
                    Text(appText(Msg.pc_permission_is_required_to_access_shared))
                }
            }
        }
    }
}

@Composable
private fun ExplorerPanels(
    mode: DisplayMode, active: PanelId, singlePanel: PanelId, volumeStatus: ReadStatus, motion: PanelMotion,
    modifier: Modifier, onLayout: (Boolean) -> Unit,
    content: @Composable RowScope.(PanelId, Boolean, State<Float>) -> Unit
) {
    BoxWithConstraints(modifier) {
        val dual = showTwoPanels(mode, maxWidth.value, maxHeight.value)
        LaunchedEffect(dual, volumeStatus) { onLayout(dual) }
        PocketPanelLayout(active, singlePanel, dual, motion, content)
    }
}

@Composable
private fun ObserveBrowserPanel(
    snapshot: State<BrowserState>, id: PanelId,
    content: @Composable (PanelState, State<String?>) -> Unit
) {
    val panel by remember(snapshot, id) {
        derivedStateOf(structuralEqualityPolicy()) {
            val current = snapshot.value.panel(id)
            if (current.cursorId == null) current else current.copy(cursorId = null)
        }
    }
    val cursor = remember(snapshot, id) {
        derivedStateOf(structuralEqualityPolicy()) { snapshot.value.panel(id).cursorId }
    }
    content(panel, cursor)
}

internal data class PanelPageTarget(val request: Long, val cursor: String, val direction: Int)

@Composable
internal fun ArchiveOptions(operationDialog: FileOperationDialog.Name) {
    val selected = operationDialog.navigation.option
    val cursor = rememberPocketCursorGroup(selected, listOf(1, 2))
    val levels = listOf(Msg.compress_none, Msg.compress_fast, Msg.compress_normal, Msg.compress_max)
    Column(Modifier.fillMaxWidth().pocketCursorGroup(cursor, pocketColors.cursor)) {
        for (row in 1..2) {
            TextButton(onClick = { operationDialog.cycle(row, 1) },
                modifier = Modifier.fillMaxWidth().pocketCursorTarget(cursor, row)) {
                val label = if (row == 1) appText(Msg.archive_format,
                    if (operationDialog.seven) "7z" else "ZIP")
                else appText(Msg.archive_level, appText(levels[operationDialog.level.ordinal]))
                Text(label, color = if (selected == row) pocketColors.onCursor else MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private data class MenuChoice(
    val title: Int, val selected: Boolean = false, val toggle: Boolean = false,
    val icon: Int = browserMenuIcon(title), val detail: Int? = null, val enabled: Boolean = true,
    val detailText: String? = null, val label: String? = null, val choose: () -> Unit
)

private fun browserMenuIcon(title: Int): Int = when (title) {
    R.string.file_previews, R.string.preview_images, R.string.preview_video, R.string.preview_apk -> R.drawable.ic_group_files
    R.string.file_view, R.string.view_list -> R.drawable.ic_toolbar_display
    R.string.view_grid, R.string.grid_size, R.string.grid_small,
    R.string.grid_medium, R.string.grid_large -> R.drawable.ic_group_files
    R.string.language, R.string.language_ru, R.string.language_en -> R.drawable.ic_language
    R.string.extended_access -> R.drawable.ic_access_shield
    R.string.shizuku_title -> R.drawable.ic_access_link
    R.string.root_title -> R.drawable.ic_access_lock
    R.string.browser_settings, R.string.browser_other -> R.drawable.ic_toolbar_settings
    R.string.input_settings, R.string.browser_mode_auto -> R.drawable.ic_context_open_with
    R.string.motion_title, R.string.motion_single, R.string.motion_dual,
    R.string.browser_display, R.string.browser_display_panels, R.string.browser_mode_dual -> R.drawable.ic_toolbar_display
    R.string.browser_mode_single, R.string.browser_toolbar_labels, R.string.browser_sort_name -> R.drawable.ic_home_document
    R.string.browser_display_sort -> R.drawable.ic_sort
    R.string.browser_display_group -> R.drawable.ic_group_files
    R.string.group_none -> R.drawable.ic_group_none
    R.string.group_type -> R.drawable.ic_context_select_extension
    R.string.group_date, R.string.browser_sort_modified -> R.drawable.ic_settings_date
    R.string.group_size -> R.drawable.ic_toolbar_sources
    R.string.browser_sort_ascending -> R.drawable.ic_favorite_up
    R.string.browser_sort_descending -> R.drawable.ic_favorite_down
    R.string.browser_sort_extension -> R.drawable.ic_context_select_extension
    R.string.browser_show_hidden -> R.drawable.ic_toolbar_search
    R.string.browser_show_dates -> R.drawable.ic_settings_date
    R.string.theme_users -> R.drawable.ic_theme_palette
    R.string.theme_lights -> R.drawable.ic_theme_sun
    R.string.theme_darks -> R.drawable.ic_theme_moon
    R.string.theme_credits, R.string.theme_mit, R.string.theme_apache, R.string.archive_licenses, R.string.unrar_license -> R.drawable.ic_home_document
    R.string.theme_standard, R.string.appearance_title, R.string.theme_title, R.string.theme_system, R.string.theme_light, R.string.theme_dark -> R.drawable.ic_theme_palette
    R.string.panel_rounding, R.string.panel_corner_radius -> R.drawable.ic_panel_rounded
    R.string.browser_sort_size, R.string.browser_private -> R.drawable.ic_toolbar_sources
    R.string.home_last_directories -> R.drawable.ic_context_info
    R.string.browser_sort_folders_first, R.string.browser_saf_advanced, R.string.zip_extract_choose_current ->
        R.drawable.ic_context_open_folder
    R.string.home_startup, R.string.home_title -> R.drawable.ic_home
    R.string.zip_verify_extracted -> R.drawable.ic_zip_archive
    R.string.allow_shared_storage -> R.drawable.ic_context_select_all
    R.string.browser_exit, android.R.string.cancel -> R.drawable.ic_context_go_to_folder
    R.string.browser_refresh -> R.drawable.ic_zip_unarchive
    else -> R.drawable.ic_context_info
}


private class FavoriteNameDraft(val target: FavoriteTarget, name: String) {
    var value by mutableStateOf(TextFieldValue(name, TextRange(0, name.length)))
    var invalid by mutableStateOf(false)
    val navigation = InputNavigation()
}

private enum class BrowserList { CONFLICT, FAVORITES, ZIP_DESTINATION, CONTEXT, SEARCH_SCOPE, SEARCH_RESULTS, MAIN_MENU }

private val zipFileActions = listOf(ContextCommand.ZIP_OPEN, ContextCommand.ZIP_HERE, ContextCommand.ZIP_FOLDER, ContextCommand.ZIP_OTHER)

internal fun panelHeading(heading: String, code: String, panel: PanelId,
    color: Color = if (panel == PanelId.FIRST) DefaultFirstPanel else DefaultSecondPanel) = buildAnnotatedString {
    append(heading)
    val start = heading.lastIndexOf(code)
    if (start >= 0) addStyle(SpanStyle(color = color), start, start + code.length)
}

private enum class MenuPage(val title: Int, val category: ThemeCategory? = null, val licenseAsset: String? = null) {
    MAIN(R.string.input_app_menu),
    DISPLAY(R.string.browser_display),
    SETTINGS(R.string.browser_settings),
    OTHER(R.string.browser_other),
    STARTUP(R.string.home_startup),
    PANELS(R.string.browser_display_panels),
    FILE_VIEW(R.string.file_view),
    PREVIEWS(R.string.file_previews),
    GRID_SIZE(R.string.grid_size),
    SORT(R.string.browser_display_sort),
    GROUP(R.string.browser_display_group),
    EXTENDED(R.string.extended_access),
    SHIZUKU(R.string.shizuku_title),
    ROOT(R.string.root_title),
    LANGUAGE(R.string.language),
    FONT_SIZE(R.string.font_size),
    MOTION(R.string.motion_title),
    SINGLE_MOTION(R.string.motion_single),
    DUAL_MOTION(R.string.motion_dual),
    APPEARANCE(R.string.appearance_title),
    THEME(R.string.theme_title),
    STANDARD(ThemeCategory.STANDARD.title, ThemeCategory.STANDARD),
    LIGHTS(ThemeCategory.LIGHT.title, ThemeCategory.LIGHT),
    DARKS(ThemeCategory.DARK.title, ThemeCategory.DARK),
    CREDITS(R.string.theme_credits),
    BACKUP(R.string.settings_backup),
    UPDATES(R.string.app_updates),
    ABOUT(R.string.about),
    MIT(R.string.theme_mit, licenseAsset = "theme-licenses.txt"),
    UNRAR(R.string.unrar_license, licenseAsset = "unrar-license.txt"),
    ARCHIVE_LICENSES(R.string.archive_licenses, licenseAsset = "archive-licenses.txt"),
    SHIZUKU_LICENSE(R.string.shizuku_license, licenseAsset = "shizuku-LICENSE.txt"),
    APACHE(R.string.theme_apache, licenseAsset = "tokyonight-LICENSE.txt"),
    USER_THEMES(R.string.theme_users),
    DELETE_THEME(R.string.theme_remove),
    CONFIRM_THEME(R.string.theme_remove),
    PROJECT_LICENSE(R.string.project_license, licenseAsset = "pocket-commander-LICENSE.txt"),
}

private val themePages = MenuPage.entries.filter { it.category != null }

private val rootFolders = listOf(
    R.string.root_fs to emptyList(),
    R.string.adb_data to listOf("storage", "emulated", "0", "Android", "data"),
    R.string.adb_obb to listOf("storage", "emulated", "0", "Android", "obb"),
    R.string.root_data to listOf("data", "data"),
    R.string.root_user to listOf("data", "user", "0")
)

private fun RootStatus.description() = when (this) {
    RootStatus.OFF -> R.string.root_off
    RootStatus.MISSING -> R.string.root_unavailable
    RootStatus.AVAILABLE -> R.string.root_available
    RootStatus.STARTING -> R.string.root_connecting
    RootStatus.READY -> R.string.root_ready
    RootStatus.DENIED -> R.string.root_denied
    RootStatus.LOST -> R.string.root_lost
}

private fun AdbStatus.description(root: Boolean = false) = when (this) {
    AdbStatus.MISSING -> R.string.adb_missing
    AdbStatus.STOPPED -> R.string.adb_stopped
    AdbStatus.ROOT -> R.string.adb_root
    AdbStatus.UNSUPPORTED -> R.string.adb_unsupported
    AdbStatus.NEED_PERMISSION -> R.string.adb_permission
    AdbStatus.DENIED -> if (root) R.string.adb_root_denied else R.string.adb_denied
    AdbStatus.AVAILABLE -> R.string.adb_available
    AdbStatus.CONNECTING -> R.string.adb_connecting
    AdbStatus.READY -> if (root) R.string.root_ready else R.string.adb_only
    AdbStatus.FAILED -> R.string.adb_failed
}

private val contextWriteCommands = setOf(ContextCommand.PASTE, ContextCommand.CREATE_FOLDER,
    ContextCommand.ZIP_CREATE, ContextCommand.RENAME, ContextCommand.MOVE, ContextCommand.DELETE)
