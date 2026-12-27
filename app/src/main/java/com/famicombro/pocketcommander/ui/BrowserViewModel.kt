package com.famicombro.pocketcommander.ui

import android.content.Context
import com.famicombro.pocketcommander.ui.theme.ThemeMode
import com.famicombro.pocketcommander.ui.theme.ImportedTheme
import com.famicombro.pocketcommander.ui.theme.SavedTheme
import com.famicombro.pocketcommander.ui.theme.ThemeStore
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.NameChange
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.ReadMode
import com.famicombro.pocketcommander.filesystem.VolumeUnavailableException
import com.famicombro.pocketcommander.model.FileItem
import java.io.FileNotFoundException
import java.nio.file.AccessDeniedException
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope

internal class BrowserViewModel(
    private val readDirectory: suspend (BrowserLocation) -> Result<List<FileItem>>,
    private val discoverVolumes: suspend () -> List<SharedVolume>,
    private val checkAccess: () -> SharedAccessStatus,
    private val hasSafAccess: (BrowserLocation.Saf) -> Boolean,
    private val testScope: CoroutineScope? = null,
    private val sortPreferences: PanelSortPreferences? = null,
    private val readSearchDirectory: suspend (BrowserLocation) -> Result<List<FileItem>> = readDirectory,
    private val startup: BrowserStartup? = null,
    private val listDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val launchSettings: BrowserLaunchSettings? = startup,
    foregroundContext: Context? = null,
    private val themeStore: ThemeStore? = null
) : ViewModel() {
    private val scope get() = testScope ?: viewModelScope
    private val mutableState = MutableStateFlow(BrowserState(
        first = PanelState(sort = sortPreferences?.read(PanelId.FIRST) ?: PanelSort()),
        second = PanelState(sort = sortPreferences?.read(PanelId.SECOND) ?: PanelSort()),
        showHiddenFiles = startup?.showHiddenFiles ?: false,
        showDates = startup?.showDates ?: false
    ))
    val state = mutableState.asStateFlow()
    private val mutableStartupDestination = MutableStateFlow(startup?.destination ?: StartupDestination.HOME)
    val startupDestination = mutableStartupDestination.asStateFlow()

    private val mutableIconLabels = MutableStateFlow(launchSettings?.showIconLabels ?: false)
    val showIconLabels = mutableIconLabels.asStateFlow()
    private val mutableVerifyExtracted = MutableStateFlow(launchSettings?.verifyExtractedFiles ?: true)
    val verifyExtractedFiles = mutableVerifyExtracted.asStateFlow()

    fun toggleIconLabels() {
        val value = !mutableIconLabels.value
        launchSettings?.showIconLabels = value
        mutableIconLabels.value = value
    }

    fun toggleVerifyExtractedFiles() {
        val value = !mutableVerifyExtracted.value
        launchSettings?.verifyExtractedFiles = value
        mutableVerifyExtracted.value = value
    }

    fun shouldPromptOnFirstAccess(status: SharedAccessStatus): Boolean =
        launchSettings?.markFirstAccessCheck() == true && status == SharedAccessStatus.PERMISSION_REQUIRED

    fun acceptSafSelection(id: PanelId, location: BrowserLocation.Saf?): Boolean {
        if (location == null) return false
        val current = state.value.panel(id)
        val requested = current.location?.sharedOrigin()
        if (requested != null && current.status != ReadStatus.READY && location.covers(requested)) {
            refresh(id)
        } else navigate(id, location)
        return true
    }

    private val mutableFontSize = MutableStateFlow(startup?.fontSizeOption ?: FontSizeOption.DEFAULT)
    val fontSizeOption = mutableFontSize.asStateFlow()

    fun setFontSize(option: FontSizeOption) {
        startup?.fontSizeOption = option
        mutableFontSize.value = option
    }

    private val mutablePanelMotion = MutableStateFlow(startup?.panelMotion ?: PanelMotion())
    val panelMotion = mutablePanelMotion.asStateFlow()

    fun setPanelMotion(value: PanelMotion) {
        startup?.panelMotion = value
        mutablePanelMotion.value = value
    }

    private val mutableThemeMode = MutableStateFlow(startup?.themeMode ?: ThemeMode.SYSTEM)
    val themeMode = mutableThemeMode.asStateFlow()

    private val mutableImported = MutableStateFlow<SavedTheme?>(null)
    val importedTheme = mutableImported.asStateFlow()
    private val mutableThemes = MutableStateFlow<List<SavedTheme>>(emptyList())
    val savedThemes = mutableThemes.asStateFlow()
    private val themeLock = kotlinx.coroutines.sync.Mutex()
    private val loadingThemes = themeStore?.let { store ->
        scope.launch {
            val themes = withContext(Dispatchers.IO) { store.load() }
            mutableThemes.value = themes
            val selected = startup?.importedThemeId
            mutableImported.value = themes.firstOrNull { it.id == selected }
        }
    }

    suspend fun settingsBytes(store: SettingsStore): ByteArray {
        awaitThemes()
        return themeLock.withLock { store.export(savedThemes.value) }
    }

    suspend fun restoreSettings(store: SettingsStore, data: SettingsSnapshot, devices: List<com.famicombro.pocketcommander.input.ConnectedController>) {
        awaitThemes()
        themeLock.withLock { store.restore(data, devices) }
    }

    suspend fun awaitThemes() { loadingThemes?.join() }

    fun setThemeMode(mode: ThemeMode) {
        startup?.themeMode = mode
        startup?.importedThemeId = null
        mutableImported.value = null
        mutableThemeMode.value = mode
    }

    fun selectTheme(theme: SavedTheme) {
        val stored = savedThemes.value.firstOrNull { it.id == theme.id } ?: return
        startup?.importedThemeId = stored.id
        mutableImported.value = stored
    }

    suspend fun importTheme(palette: ImportedTheme): SavedTheme {
        awaitThemes()
        return themeLock.withLock {
            val existing = savedThemes.value
            val names = existing.mapTo(mutableSetOf()) { it.palette.name }
            var name = palette.name
            var number = 2
            while (name in names) {
                val suffix = " (" + number++ + ")"
                name = palette.name.take(64 - suffix.length).trimEnd().dropLastWhile { it.isHighSurrogate() } + suffix
            }
            withContext(kotlinx.coroutines.NonCancellable) {
                val saved = withContext(Dispatchers.IO) { requireNotNull(themeStore).save(palette.copy(name = name)) }
                mutableThemes.value = (existing + saved).sortedBy { it.palette.name }
                saved
            }
        }
    }

    suspend fun deleteTheme(theme: SavedTheme) = themeLock.withLock {
        require(savedThemes.value.any { it.id == theme.id })
        withContext(kotlinx.coroutines.NonCancellable) {
            withContext(Dispatchers.IO) { requireNotNull(themeStore).remove(theme.id) }
            if (importedTheme.value?.id == theme.id) {
                startup?.importedThemeId = null
                mutableImported.value = null
            }
            mutableThemes.value = savedThemes.value.filterNot { it.id == theme.id }
        }
    }

    private var savedAppearance = startup?.panelAppearance ?: PanelAppearance()
    private val mutableAppearance = MutableStateFlow(savedAppearance)
    val appearance = mutableAppearance.asStateFlow()

    fun togglePanelRounding() {
        val current = appearance.value
        mutableAppearance.value = current.copy(rounded = !current.rounded)
        savePanelAppearance()
    }

    fun previewPanelRadius(radius: Int) {
        val current = appearance.value
        if (current.rounded) mutableAppearance.value = current.copy(radius = radius.coerceIn(0, MAX_PANEL_RADIUS))
    }

    fun savePanelAppearance() {
        val current = appearance.value
        if (current == savedAppearance) return
        startup?.panelAppearance = current
        savedAppearance = current
    }

    fun setStartupDestination(value: StartupDestination) {
        startup?.destination = value
        mutableStartupDestination.value = value
    }

    private var visibilityJob: Job? = null

    fun setShowHiddenFiles(value: Boolean) {
        visibilityJob?.cancel()
        if (state.value.showHiddenFiles == value) return
        visibilityJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            while (true) {
                val snapshot = state.value
                val first = withTrackedPosition(PanelId.FIRST, snapshot.first)
                val second = withTrackedPosition(PanelId.SECOND, snapshot.second)
                val firstUpdated = changeVisibility(first, value)
                val secondUpdated = changeVisibility(second, value)
                ensureActive()
                val current = state.value
                if (!sameListing(snapshot.first, current.first) || !sameListing(snapshot.second, current.second)) continue
                if (firstUpdated != null && (current.first !== snapshot.first ||
                        withTrackedPosition(PanelId.FIRST, current.first).visit?.position != first.visit?.position)) continue
                if (secondUpdated != null && (current.second !== snapshot.second ||
                        withTrackedPosition(PanelId.SECOND, current.second).visit?.position != second.visit?.position)) continue
                endSelectionHold()
                startup?.showHiddenFiles = value
                mutableState.value = current.copy(showHiddenFiles = value,
                    first = firstUpdated ?: current.first, second = secondUpdated ?: current.second)
                if (firstUpdated != null) trackedPositions.remove(PanelId.FIRST)
                if (secondUpdated != null) trackedPositions.remove(PanelId.SECOND)
                break
            }
        }
    }

    private fun sameListing(old: PanelState, current: PanelState): Boolean =
        old.request == current.request && old.location == current.location && old.status == current.status &&
            old.prepared === current.prepared

    fun setShowDates(value: Boolean) {
        val current = state.value
        if (current.showDates == value) return
        startup?.showDates = value
        mutableState.value = current.copy(showDates = value)
    }
    private val reads = mutableMapOf<PanelId, Job>()
    private val sorts = mutableMapOf<PanelId, Job>()
    private data class TrackedPosition(val location: BrowserLocation, val request: Long, val value: ListPosition)
    private val trackedPositions = mutableMapOf<PanelId, TrackedPosition>()
    private var discovery: Job? = null
    private var discoveryRequest = 0L
    private data class SelectionHold(val panel: PanelId, val location: BrowserLocation, val select: Boolean)
    private var selectionHold: SelectionHold? = null
    private val selectionEditors = PanelId.entries.associateWith { SelectionEditor() }
    private var pendingAccess: PanelId? = null
    val operations = BrowserOperations(foregroundContext)
    var themePicker by mutableStateOf<ThemePicker?>(null)
        private set

    fun confirmRestore(devices: List<com.famicombro.pocketcommander.input.ConnectedController>) =
        operations.confirmRestore(scope, this, devices)

    fun pickThemePath(export: ImportedTheme? = null, settings: SettingsPath? = null) {
        if (themePicker != null || zipDestination != null || operations.dialog != null) return
        endSelectionHold()
        themePicker = ThemePicker(export, settings)
    }

    fun finishThemePicker(request: ThemePicker, storage: OperationStorage, file: OperationSource? = null,
        folder: BrowserLocation? = null) {
        if (themePicker !== request) return
        themePicker = null
        if (request.settings == SettingsPath.IMPORT && file != null && request.accepts(file.item)) {
            operations.readSettings(scope, storage, file)
        } else if (request.settings == SettingsPath.EXPORT && folder?.zipWritableLocation() != null) {
            operations.nameSettings(state.value.active, folder)
        } else if (request.settings == null && request.export == null && file != null && file.item.isThemeDocument()) {
            operations.importPalette(scope, storage, this, file)
        } else if (request.export != null && folder?.zipWritableLocation() != null) {
            operations.nameTheme(state.value.active, folder, request.export)
        }
    }

    var zipDestination by mutableStateOf<ZipDestinationRequest?>(null)
        private set

    fun requestZipDestination(
        panel: PanelId, archive: OperationSource, selected: List<OperationSource>? = null,
        separateFolder: Boolean = false, preferOpposite: Boolean = false
    ) {
        if (zipDestination != null) return
        val other = if (panel == PanelId.FIRST) PanelId.SECOND else PanelId.FIRST
        endSelectionHold()
        zipDestination = ZipDestinationRequest(archive, selected, separateFolder, state.value.panel(other).location, preferOpposite)
    }

    fun openZipPicker(request: ZipDestinationRequest) {
        if (zipDestination === request) request.browsing = true
    }

    fun createFolderBrowser(pickerScope: CoroutineScope, includeThemes: Boolean = false, documents: ThemePicker? = null): BrowserViewModel {
        val snapshot = state.value
        return BrowserViewModel(
            readDirectory = { location -> readSearchDirectory(location).map { files ->
                val visible = files.filter { it.isDirectory || documents?.accepts(it) == true || (includeThemes && it.isThemeDocument()) }
                if (files is RoutedFiles) RoutedFiles(files.parent, visible) else visible
            } },
            discoverVolumes = discoverVolumes,
            checkAccess = checkAccess,
            hasSafAccess = hasSafAccess,
            testScope = pickerScope,
            launchSettings = launchSettings
        ).also { picker ->
            picker.mutableAppearance.value = appearance.value
            picker.mutableState.value = snapshot.copy(
                first = PanelState(sort = snapshot.first.sort),
                second = PanelState(sort = snapshot.second.sort)
            )
        }
    }

    fun initializeFolderBrowser(picker: BrowserViewModel, fallback: BrowserLocation? = null) {
        val original = state.value
        PanelId.entries.forEach { id ->
            val current = original.panel(id).location
            val target = when (current) {
                is BrowserLocation.Archive -> current.source.parent
                null -> if (id == original.active) fallback ?: BrowserLocation.Volumes else BrowserLocation.Volumes
                else -> current
            }
            picker.navigate(id, target)
        }
    }

    fun backFromZipDestination(request: ZipDestinationRequest) {
        if (zipDestination === request) zipDestination = null
    }

    fun confirmZipDestination(request: ZipDestinationRequest, storage: OperationStorage, location: BrowserLocation,
        verifyExtractedFiles: Boolean = true) {
        if (zipDestination !== request || location.zipWritableLocation() == null) return
        zipDestination = null
        extractZip(storage, request.archive, location, request.separateFolder, request.selected, verifyExtractedFiles)
    }

    val search = BrowserSearch(readSearchDirectory) { state.value.panel(it).sort }

    fun openSearch(): Boolean {
        val snapshot = state.value
        val root = snapshot.panel(snapshot.active).location ?: return false
        if (root == BrowserLocation.Volumes || root is BrowserLocation.Archive) return false
        endSelectionHold()
        search.open(snapshot.active, root)
        return true
    }

    fun submitSearch(draft: SearchSession.Draft) = search.submit(draft, scope)

    fun openSearchMatch(results: SearchSession.Results, match: SearchMatch) {
        if (search.session !== results) return
        search.close()
        val id = results.panel
        val panel = state.value.panel(id)
        if (panel.location != match.parent) navigate(id, match.parent, readSearchDirectory)
        else if (panel.unfilteredFiles.none { it.resource.id == match.item.resource.id }) load(id, reader = readSearchDirectory)
        if (!state.value.showHiddenFiles && match.item.name.startsWith('.')) return
        setCursor(id, PanelEntry.File(match.item).id)
        val current = state.value.panel(id)
        update(id, current.copy(selectedIds = current.selectedIds + match.id))
    }

    fun openSearchDirectory(results: SearchSession.Results, match: SearchMatch) {
        if (search.session !== results) return
        val directory = match.parent.child(match.item) ?: return
        search.close()
        navigate(results.panel, directory, readSearchDirectory)
    }

    fun submitBatch(storage: OperationStorage, edit: BatchEdit) =
        operations.submitBatch(scope, storage, this, edit)

    fun submitName(storage: OperationStorage, edit: FileOperationDialog.Name) {
        operations.submitName(scope, storage, this, edit)
    }

    fun properties(storage: OperationStorage, items: List<OperationSource>, allowChecksums: Boolean = true) =
        operations.properties(scope, storage, items, allowChecksums)

    fun checksums(storage: OperationStorage, parent: FileOperationDialog.Message) =
        operations.checksums(scope, storage, parent)

    fun delete(storage: OperationStorage, items: List<OperationSource>) =
        operations.execute(scope, storage, items, destination = null, delete = true, refresh = ::refreshAfterOperations)

    fun transfer(
        storage: OperationStorage, items: List<OperationSource>, destination: BrowserLocation?,
        move: Boolean, useBuffer: Boolean = false, sourcePanel: PanelId? = null
    ) {
        operations.execute(scope, storage, items, destination, move = move, useBuffer = useBuffer,
            onCopied = { copied -> sourcePanel?.let { clearCopiedSelection(it, copied) } },
            refresh = ::refreshAfterOperations)
    }

    fun clearCopiedSelection(id: PanelId, copied: Set<OperationSource>) {
        if (copied.isEmpty()) return
        val panel = state.value.panel(id)
        if (panel.selectedIds.isNotEmpty()) {
            val copiedIds = copied.asSequence().filter { it.parent == panel.location }.map { it.item.resource.id }.toSet()
            if (copiedIds.isNotEmpty()) update(id, panel.copy(selectedIds = panel.selectedIds - copiedIds))
        }
        (search.session as? SearchSession.Results)?.takeIf { it.panel == id }?.clearCopiedSelection(copied)
    }

    fun activate(id: PanelId) {
        if (id != state.value.active) endSelectionHold()
        mutableState.value = state.value.copy(active = id)
        initialize(id)
    }

    fun setDisplay(mode: DisplayMode) {
        mutableState.value = state.value.copy(mode = mode)
    }

    fun setSort(id: PanelId, sort: PanelSort) {
        val panel = state.value.panel(id)
        if (panel.sort == sort) return
        sortPreferences?.write(id, sort)
        update(id, panel.copy(sort = sort))
        sorts.remove(id)?.cancel()
        search.sortChanged(id)
        if (panel.unfilteredFiles.isEmpty()) return
        sorts[id] = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var order: FileOrder<FileItem>? = null
            while (true) {
                val showHidden = state.value.showHiddenFiles
                val (ordered, listing) = prepareSorted(panel.unfilteredFiles, panel.location, sort, showHidden, order)
                order = ordered
                ensureActive()
                val current = state.value.panel(id)
                if (current.sort != sort || current.request != panel.request ||
                    current.unfilteredFiles !== panel.unfilteredFiles
                ) return@launch
                if (state.value.showHiddenFiles != showHidden) continue
                update(id, current.copy(files = listing.files, unfilteredFiles = ordered.items,
                    groups = ordered.groups, prepared = listing))
                break
            }
        }
    }

    fun showBoth() {
        PanelId.entries.forEach(::initialize)
    }

    fun expectSharedAccess(id: PanelId) {
        pendingAccess = id
    }

    fun cancelSharedAccessRequest() {
        pendingAccess = null
    }

    fun checkSources(openGrantedRoot: Boolean = false) {
        val access = checkAccess()
        discovery?.cancel()
        val request = ++discoveryRequest
        val previous = state.value
        mutableState.value = previous.copy(
            access = access,
            volumes = if (access == SharedAccessStatus.ALLOWED) previous.volumes else emptyList(),
            volumeStatus = if (access == SharedAccessStatus.ALLOWED) ReadStatus.LOADING else ReadStatus.NO_ACCESS
        )
        PanelId.entries.forEach { id ->
            when (val location = state.value.panel(id).location) {
                is BrowserLocation.Shared -> if (access != SharedAccessStatus.ALLOWED) {
                    invalidate(id, ReadStatus.NO_ACCESS)
                }
                is BrowserLocation.Saf -> when {
                    !hasSafAccess(location) -> invalidate(id, ReadStatus.NO_ACCESS)
                    state.value.panel(id).status == ReadStatus.NO_ACCESS -> load(id)
                }
                else -> Unit
            }
        }
        if (access != SharedAccessStatus.ALLOWED) {
            if (openGrantedRoot) pendingAccess = null
            initializeAfterDiscovery()
            return
        }

        discovery = scope.launch {
            val volumes = try {
                discoverVolumes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (request == discoveryRequest) {
                    mutableState.value = state.value.copy(volumeStatus = ReadStatus.ERROR)
                    initializeAfterDiscovery()
                }
                return@launch
            }
            ensureActive()
            if (request != discoveryRequest) return@launch
            if (checkAccess() != SharedAccessStatus.ALLOWED) {
                checkSources(openGrantedRoot)
                return@launch
            }
            mutableState.value = state.value.copy(volumes = volumes, volumeStatus = ReadStatus.READY)
            PanelId.entries.forEach { id ->
                val location = state.value.panel(id).location as? BrowserLocation.Shared
                    ?: return@forEach
                if (volumes.none { it.matches(location.volume) }) {
                    invalidate(id, ReadStatus.UNAVAILABLE)
                } else if (state.value.panel(id).status in setOf(ReadStatus.NO_ACCESS, ReadStatus.UNAVAILABLE)) {
                    load(id)
                }
            }

            val requested = pendingAccess
            pendingAccess = null
            if (requested != null) {
                navigate(requested, defaultLocation())
            }
            initializeAfterDiscovery()
        }
    }

    fun openVolume(id: PanelId, volume: SharedVolume) {
        if (state.value.volumes.any { it.matches(volume) }) {
            navigate(id, BrowserLocation.Shared(volume))
        }
    }

    fun openDirectory(id: PanelId, item: FileItem) {
        val panel = state.value.panel(id)
        val currentItem = panel.preparedRows()?.fileById(item.resource.id) ?: return
        panel.location?.child(currentItem)?.let { navigate(id, it) }
    }

    fun navigate(id: PanelId, target: BrowserLocation) = navigate(id, target, readDirectory)

    fun openFavorite(id: PanelId, target: BrowserLocation) {
        endSelectionHold()
        val snapshot = state.value
        val panel = withTrackedPosition(id, snapshot.panel(id))
        val sameDirectory = panel.location == target
        val next = if (sameDirectory) panel else panel.navigate(target)
        val fromStart = next.copy(cursorId = null, visit = next.visit?.copy(position = null, cursorId = null))
        val ready = sameDirectory && panel.status == ReadStatus.READY
        trackedPositions.remove(id)
        mutableState.value = snapshot.copy(active = id).withPanel(id, if (ready) {
            fromStart.withFirstFavoriteCursor()
        } else fromStart)
        if (!ready) load(id, startAtFavoriteCursor = true)
    }

    private fun PanelState.withFirstFavoriteCursor(): PanelState = copy(
        cursorId = files.firstOrNull()?.let { PanelEntry.File(it).id }
            ?: PanelEntry.Parent.id.takeIf { location?.parent() != null }
    )

    private fun navigate(
        id: PanelId, target: BrowserLocation, reader: suspend (BrowserLocation) -> Result<List<FileItem>>
    ) {
        val panel = state.value.panel(id)
        if (panel.location == target) return
        if (id == state.value.active) endSelectionHold()
        update(id, withTrackedPosition(id, panel).navigate(target))
        load(id, reader = reader)
    }

    fun goToParent(id: PanelId) {
        state.value.panel(id).location?.parent()?.let { navigate(id, it) }
    }

    fun goBack(id: PanelId) {
        if (id == state.value.active) endSelectionHold()
        val current = state.value.panel(id)
        if (current.location.isHomeRoot()) {
            navigate(id, BrowserLocation.Home)
            return
        }
        val panel = withTrackedPosition(id, current).goBack() ?: return
        update(id, panel)
        load(id)
    }

    fun refresh(id: PanelId) {
        if (id == state.value.active) endSelectionHold()
        checkSources()
        load(id)
    }

    fun moveHistory(id: PanelId, forward: Boolean): Boolean {
        val panel = withTrackedPosition(id, state.value.panel(id)).stepHistory(forward) ?: return false
        if (id == state.value.active) endSelectionHold()
        update(id, panel)
        load(id, restoreHistoryAnchors = true)
        return true
    }

    fun selectByExtension(id: PanelId, itemId: String): Boolean {
        val panel = state.value.panel(id)
        val item = panel.preparedRows()?.fileById(itemId)
        if (!panel.canSelectExtensionOf(item)) return false
        val extension = item?.fileExtension()
        val ids = panel.files.filter { it.fileExtension()?.equals(extension, ignoreCase = true) == true }
            .mapTo(mutableSetOf()) { it.resource.id }
        endSelectionHold()
        update(id, panel.copy(selectedIds = ids))
        return true
    }

    fun moveCursor(rows: List<PanelEntry>, delta: Int) {
        val id = state.value.active
        val panel = state.value.panel(id)
        val index = rows.cursorIndex(panel.cursorId)
        val next = nextCursorIndex(index, delta, rows.size) ?: return
        val hold = selectionHold
        if (hold == null || hold.panel != id || hold.location != panel.location || panel.status != ReadStatus.READY) {
            setCursor(id, rows[next].id)
            return
        }
        val start = index.coerceAtLeast(0)
        val selection = selectionEditors.getValue(id).through(panel.selectedIds, start, next, hold.select) {
            (rows[it] as? PanelEntry.File)?.item?.resource?.id
        }
        update(id, panel.copy(cursorId = rows[next].id, selectedIds = selection))
    }

    fun setCursor(id: PanelId, key: String) {
        val panel = state.value.panel(id)
        if (panel.cursorId != key) update(id, panel.copy(cursorId = key))
    }

    fun openEntry(id: PanelId, entry: PanelEntry?) {
        when (entry) {
            PanelEntry.Parent -> goToParent(id)
            is PanelEntry.Volume -> openVolume(id, entry.volume)
            is PanelEntry.HomeFolder -> Unit
            is PanelEntry.File -> openDirectory(id, entry.item)
            null -> Unit
        }
    }

    fun beginSelectionHold(id: PanelId, entry: PanelEntry?, rows: List<PanelEntry>? = null) {
        if (id != state.value.active || selectionHold != null) return
        val panel = state.value.panel(id)
        val location = panel.location ?: return
        if (panel.status != ReadStatus.READY || location == BrowserLocation.Volumes || location == BrowserLocation.Home) return
        val file = (entry as? PanelEntry.File)?.item
        if (file != null && !panel.containsSelectionFile(file.resource.id, rows)) return
        val select = file == null || file.resource.id !in panel.selectedIds
        selectionHold = SelectionHold(id, location, select)
        if (file != null) applySelection(id, file.resource.id, select)
    }

    fun endSelectionHold() {
        selectionHold = null
    }

    fun selectAllFromHold() {
        val hold = selectionHold ?: return
        val snapshot = state.value
        if (snapshot.active == hold.panel && snapshot.panel(hold.panel).location == hold.location) {
            endSelectionHold()
            selectAll(hold.panel)
        }
    }

    fun selectAll(id: PanelId) {
        val panel = state.value.panel(id)
        if (panel.status == ReadStatus.READY && panel.location != BrowserLocation.Volumes && panel.location != BrowserLocation.Home) {
            update(id, panel.copy(selectedIds = panel.files.mapTo(mutableSetOf()) { it.resource.id }))
        }
    }

    fun clearSelection(id: PanelId) {
        val panel = state.value.panel(id)
        if (panel.selectedIds.isNotEmpty()) update(id, panel.copy(selectedIds = emptySet()))
    }

    fun toggleSelection(id: PanelId, entry: PanelEntry?, rows: List<PanelEntry>? = null) {
        val file = (entry as? PanelEntry.File)?.item ?: return
        val panel = state.value.panel(id)
        val key = file.resource.id
        if (panel.status != ReadStatus.READY || !panel.containsSelectionFile(key, rows)) return
        applySelection(id, key, key !in panel.selectedIds)
    }

    private fun PanelState.containsSelectionFile(id: String, rows: List<PanelEntry>?): Boolean =
        if (rows != null) rows.fileById(id) != null else files.any { it.resource.id == id }

    private fun applySelection(id: PanelId, key: String, selected: Boolean) {
        val panel = state.value.panel(id)
        val selection = selectionEditors.getValue(id).set(panel.selectedIds, key, selected)
        update(id, panel.copy(selectedIds = selection))
    }

    fun rememberPosition(
        id: PanelId, location: BrowserLocation, request: Long, position: ListPosition, settled: Boolean = true
    ) {
        val panel = state.value.panel(id)
        val visit = panel.visit ?: return
        if (visit.location == location && panel.request == request && panel.status == ReadStatus.READY) {
            if (settled) {
                trackedPositions.remove(id)
                if (position != visit.position) update(id, panel.copy(visit = visit.copy(position = position)))
            } else {
                trackedPositions[id] = TrackedPosition(location, request, position)
            }
        }
    }

    fun panelPosition(id: PanelId, panel: PanelState): ListPosition? =
        trackedPositions[id]?.takeIf { it.location == panel.location && it.request == panel.request }?.value
            ?: panel.visit?.position

    private fun withTrackedPosition(id: PanelId, panel: PanelState): PanelState {
        val visit = panel.visit ?: return panel
        val position = panelPosition(id, panel)
        return if (position == visit.position) panel else panel.copy(visit = visit.copy(position = position))
    }

    private fun initialize(id: PanelId) {
        if (state.value.panel(id).location != null) return
        if (state.value.access == null || state.value.volumeStatus == ReadStatus.LOADING) return
        if (startup == null) {
            navigate(id, defaultLocation())
            return
        }
        val saved = startup.lastDirectory(id).takeIf { startupDestination.value == StartupDestination.LAST_DIRECTORIES }
            ?.location(state.value.volumes)
        val target = saved.takeUnless { it is BrowserLocation.Saf && !hasSafAccess(it) } ?: BrowserLocation.Home
        val panel = state.value.panel(id)
        update(id, panel.copy(visit = BrowserVisit(target)))
        load(id, fallbackHome = true)
    }

    private fun initializeAfterDiscovery() {
        if (startup == null) initialize(state.value.active) else PanelId.entries.forEach(::initialize)
    }

    private fun defaultLocation(): BrowserLocation =
        state.value.volumes.firstOrNull { it.primary }?.let { BrowserLocation.Shared(it) }
            ?: BrowserLocation.Volumes

    fun operationDestination(id: PanelId): BrowserLocation? =
        (state.value.panel(id).location ?: defaultLocation().takeIf { startup == null }).takeUnless {
            it == BrowserLocation.Home || it == BrowserLocation.Volumes || it is BrowserLocation.Archive
        }

    fun retrySharedAccess() {
        PanelId.entries.forEach { id ->
            val panel = state.value.panel(id)
            val shared = panel.location?.sharedOrigin() ?: return@forEach
            if (panel.status != ReadStatus.READY || shared.segments == listOf("Android") ||
                shared.adbPath() != null) load(id, preserveOperationPosition = true)
        }
    }

    fun invalidateAdb(mode: ReadMode) {
        fun affected(location: BrowserLocation?): Boolean =
            (location as? BrowserLocation.Adb)?.mode == mode ||
                location is BrowserLocation.Archive && (location.source.parent as? BrowserLocation.Adb)?.mode == mode
        val results = search.session as? SearchSession.Results
        if (results?.roots?.any(::affected) == true) search.close()
        PanelId.entries.forEach { id ->
            val location = state.value.panel(id).location
            if (affected(location))
                invalidate(id, ReadStatus.NO_ACCESS)
        }
    }

    fun extractZip(
        storage: OperationStorage, archive: OperationSource, destination: BrowserLocation?,
        separateFolder: Boolean = false, selected: List<OperationSource>? = null, verifyExtractedFiles: Boolean = true
    ) {
        operations.extractZip(scope, storage, archive, destination, separateFolder, selected, verifyExtractedFiles,
            ::refreshAfterOperations)
    }

    fun refreshAfterOperations() {
        search.refresh(scope)
        // The same directory may be open through two different access mechanisms.
        PanelId.entries.forEach { id ->
            if (state.value.panel(id).location != null) load(id, preserveOperationPosition = true)
        }
    }

    fun folderCreated(id: PanelId, location: BrowserLocation, created: NameChange) {
        refreshAfterOperations()
        if (state.value.panel(id).location == location) setCursor(id, "file:${created.id}")
    }

    fun itemRenamed(source: OperationSource, result: NameChange, locations: Map<BrowserLocation, BrowserLocation>) {
        itemsRenamed(source.parent, mapOf(source.item.resource.id to result.id), locations)
    }

    fun itemsRenamed(parent: BrowserLocation, ids: Map<String, String>, locations: Map<BrowserLocation, BrowserLocation>) {
        val single = ids.entries.singleOrNull()
        search.refresh(scope, single?.let { it.key to it.value }, locations)
        PanelId.entries.forEach { id ->
            val before = withTrackedPosition(id, state.value.panel(id))
            val mapped = before.remapRenames(parent, ids, locations)
            trackedPositions.remove(id)
            update(id, mapped)
            if (mapped.location != null) load(id, preserveOperationPosition = true,
                matchNames = mapped.location != before.location)
        }
    }

    private fun invalidate(id: PanelId, status: ReadStatus) {
        if (id == state.value.active) endSelectionHold()
        reads.remove(id)?.cancel()
        sorts.remove(id)?.cancel()
        val panel = withTrackedPosition(id, state.value.panel(id))
        trackedPositions.remove(id)
        update(id, panel.copy(request = panel.request + 1, status = status, files = emptyList(),
            unfilteredFiles = emptyList(), prepared = null, groups = null, selectedIds = if (status == ReadStatus.LOADING) panel.selectedIds else emptySet()))
    }

    private fun load(
        id: PanelId, preserveOperationPosition: Boolean = false, matchNames: Boolean = false,
        reader: suspend (BrowserLocation) -> Result<List<FileItem>> = readDirectory,
        startAtFavoriteCursor: Boolean = false,
        fallbackHome: Boolean = false,
        restoreHistoryAnchors: Boolean = false
    ) {
        val panel = withTrackedPosition(id, state.value.panel(id))
        val location = panel.location ?: return
        if (location == BrowserLocation.Volumes || location == BrowserLocation.Home) {
            invalidate(id, ReadStatus.READY)
            return
        }
        invalidate(id, ReadStatus.LOADING)
        val request = state.value.panel(id).request
        reads[id] = scope.launch {
            val result = try {
                reader(location)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            ensureActive()
            val status = when (val error = result.exceptionOrNull()) {
                null -> ReadStatus.READY
                is CancellationException -> throw error
                is SecurityException, is AccessDeniedException -> ReadStatus.NO_ACCESS
                is VolumeUnavailableException, is FileNotFoundException, is NoSuchFileException -> ReadStatus.UNAVAILABLE
                else -> ReadStatus.ERROR
            }
            var current = state.value.panel(id)
            if (current.request != request) return@launch
            if (fallbackHome && status != ReadStatus.READY) {
                update(id, current.copy(visit = BrowserVisit(BrowserLocation.Home), status = ReadStatus.READY))
                return@launch
            }
            val returned = result.getOrDefault(emptyList())
            val routed = returned as? RoutedFiles
            val items = routed?.entries ?: returned
            val parent = routed?.parent ?: location
            val previous = if (matchNames && status == ReadStatus.READY) {
                prepareListWork(items.size + panel.files.size) { remapChildren(panel, items, it) }
            } else panel
            var sortedFor: PanelSort? = null
            var preparedForVisibility: Boolean? = null
            var prepared: Pair<FileOrder<FileItem>, PreparedPanelFiles>? = null
            while (true) {
                val snapshot = state.value
                current = snapshot.panel(id)
                if (current.request != request) return@launch
                val sort = current.sort
                val showHidden = snapshot.showHiddenFiles
                val cached = prepared?.takeIf { sortedFor == sort && preparedForVisibility == showHidden }
                val ready = cached ?: prepareLoadSort(id, items.size) {
                    prepareSorted(items, parent, sort, showHidden, prepared?.first?.takeIf { sortedFor == sort })
                } ?: continue
                val (ordered, listing) = ready
                prepared = ready
                sortedFor = sort
                preparedForVisibility = showHidden
                ensureActive()
                current = state.value.panel(id)
                if (current.request != request) return@launch
                if (current.sort != sort || state.value.showHiddenFiles != showHidden) continue
                val latest = current
                val routedPanel = routed?.let { latest.copy(visit = latest.visit?.copy(location = it.parent)) } ?: latest
                val source = if (matchNames) routedPanel.copy(selectedIds = previous.selectedIds) else routedPanel
                val reconciliationSize = if (preserveOperationPosition) maxOf(source.selectedIds.size, previous.files.size)
                    else source.selectedIds.size
                val loaded = prepareListWork(reconciliationSize) { checkpoint ->
                    val completed = source.complete(ordered.items, listing, status, ordered.groups, checkpoint)
                    when {
                        status != ReadStatus.READY -> completed
                        preserveOperationPosition -> completed.restoreOperationPosition(previous, checkpoint).let { restored ->
                            if (latest.cursorId != panel.cursorId && listing.rows.cursorIndex(latest.cursorId) >= 0)
                                restored.copy(cursorId = latest.cursorId)
                            else restored
                        }
                        startAtFavoriteCursor -> completed.withFirstFavoriteCursor()
                        restoreHistoryAnchors -> completed.restoreHistoryPosition()
                        else -> completed
                    }
                }
                ensureActive()
                if (state.value.panel(id) !== latest || state.value.showHiddenFiles != showHidden) continue
                update(id, loaded)
                if (status == ReadStatus.READY) FavoriteTarget.from(location)?.let { startup?.rememberDirectory(id, it) }
                break
            }
        }
    }

    private suspend fun <T> prepareLoadSort(id: PanelId, size: Int, work: suspend () -> T): T? {
        if (size < 256) return work()
        return supervisorScope {
            val task = async { work() }
            sorts[id] = task
            try {
                task.await()
            } catch (cancelled: CancellationException) {
                ensureActive()
                null
            } finally {
                if (sorts[id] === task) sorts.remove(id)
            }
        }
    }

    private suspend fun <T> prepareListWork(size: Int, work: (() -> Unit) -> T): T {
        if (size < 256) return work {}
        return withContext(listDispatcher) { work { ensureActive() } }
    }

    private suspend fun changeVisibility(panel: PanelState, showHidden: Boolean): PanelState? {
        if (panel.status != ReadStatus.READY || panel.prepared?.hasHidden != true) return null
        return prepareListWork(panel.unfilteredFiles.size) { checkpoint ->
            val listing = PreparedPanelFiles.build(panel.unfilteredFiles, panel.location,
                showHidden, checkpoint)
            panel.withHiddenVisibility(showHidden, listing, checkpoint)
        }
    }

    private suspend fun prepareSorted(items: List<FileItem>, location: BrowserLocation?, sort: PanelSort,
        showHidden: Boolean, existing: FileOrder<FileItem>?) =
        prepareListWork(items.size) { checkpoint ->
            var calls = 0
            val order = existing ?: sort.arrange(items) {
                if (++calls % 1024 == 0) checkpoint()
                it
            }
            order to PreparedPanelFiles.build(order.items, location, showHidden, checkpoint)
        }

    private fun remapChildren(panel: PanelState, items: List<FileItem>, checkpoint: () -> Unit): PanelState {
        val byName = HashMap<String, FileItem?>(items.size)
        items.forEachIndexed { index, item ->
            if (index % 1024 == 0) checkpoint()
            byName[item.name] = if (byName.containsKey(item.name)) null else item
        }
        val ids = HashMap<String, String>(panel.files.size)
        panel.files.forEachIndexed { index, old ->
            if (index % 1024 == 0) checkpoint()
            byName[old.name]?.let { ids[old.resource.id] = it.resource.id }
        }
        fun renamed(key: String) = ids[key.removePrefix("file:")]?.let { "file:$it" } ?: key
        val visit = panel.visit ?: return panel
        return panel.copy(
            cursorId = panel.cursorId?.let(::renamed),
            selectedIds = panel.selectedIds.mapTo(mutableSetOf()) { ids[it] ?: it },
            visit = visit.copy(position = visit.position?.let { it.copy(firstVisibleId = renamed(it.firstVisibleId)) })
        )
    }

    private fun update(id: PanelId, panel: PanelState) {
        selectionEditors.getValue(id).clearIfReplaced(panel.selectedIds)
        mutableState.value = state.value.withPanel(id, panel)
    }
}
