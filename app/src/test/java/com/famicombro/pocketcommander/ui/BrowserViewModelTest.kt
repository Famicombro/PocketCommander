package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.ui.theme.ThemeMode
import com.famicombro.pocketcommander.ui.theme.ThemeStore
import com.famicombro.pocketcommander.ui.theme.ThemeFile
import com.famicombro.pocketcommander.AppLanguage
import com.famicombro.pocketcommander.LanguageSelection
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class BrowserViewModelTest {
    private val first = PanelId.FIRST
    private val second = PanelId.SECOND
    private val volume = SharedVolume(File("primary"), "Shared", false, true)
    private fun item(id: String) = FileItem(LocalResource(id, id, true, null, null, null))

    @Test
    fun customThemeSurvivesRestartAndDeletionRestoresBuiltIn() = runBlocking {
        val startup = object : BrowserStartup {
            override var destination = StartupDestination.HOME
            override var themeMode = ThemeMode.NORD
            override var importedThemeId: String? = null
            override var panelAppearance = PanelAppearance(false, 19)
            override var showDates = true
            override fun lastDirectory(panel: PanelId): FavoriteTarget? = null
            override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) = Unit
        }
        val root = java.nio.file.Files.createTempDirectory("themes").toFile()
        fun browser() = BrowserViewModel(
            readDirectory = { error("Unexpected read") }, discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED }, hasSafAccess = { true },
            testScope = this, startup = startup, themeStore = ThemeStore { root }
        )
        val model = browser()
        val before = model.state.value
        val theme = ThemeFile.read("""{"version":1,"name":"Nord","colors":{"extension":"#112233"}}""".byteInputStream())
        val first = model.importTheme(theme)
        assertNull(model.importedTheme.value)
        model.selectTheme(first)
        val copy = model.importTheme(ThemeFile.read(ThemeFile.encode(theme).byteInputStream()))
        assertNotEquals(first.id, copy.id)
        assertEquals(first, model.importedTheme.value)
        assertSame(before, model.state.value)
        val restored = browser()
        restored.awaitThemes()
        assertEquals(first.id, restored.importedTheme.value?.id)
        assertEquals(theme.pocket, restored.importedTheme.value?.palette?.pocket)
        restored.setThemeMode(ThemeMode.NORD)
        assertNull(startup.importedThemeId)
        restored.selectTheme(first)
        assertEquals(first.id, startup.importedThemeId)
        restored.deleteTheme(copy)
        assertEquals(first.id, restored.importedTheme.value?.id)
        restored.deleteTheme(first)
        assertNull(restored.importedTheme.value)
        assertNull(startup.importedThemeId)
        assertEquals(ThemeMode.NORD, restored.themeMode.value)
        assertEquals(PanelAppearance(false, 19), restored.appearance.value)
        assertTrue(restored.state.value.showDates)
        assertTrue(root.listFiles()!!.isEmpty())
        assertTrue(root.delete())
    }

    @Test
    fun fontSizeScalesTypographyAndRestoresWithoutPanelReload() = runBlocking {
        var stored = 100
        val startup = object : BrowserStartup {
            override var destination = StartupDestination.HOME
            override var fontSizeOption: FontSizeOption
                get() = FontSizeOption.restore(stored)
                set(value) { stored = value.percent }
            override var themeMode = ThemeMode.PZDT_DARK
            override fun lastDirectory(panel: PanelId): FavoriteTarget? = null
            override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) = Unit
        }
        var reads = 0
        fun browser() = BrowserViewModel(
            readDirectory = { reads++; Result.success(listOf(item("a"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true }, testScope = this, startup = startup
        )
        val model = browser()
        val base = com.famicombro.pocketcommander.ui.theme.Typography
        assertEquals(FontSizeOption.DEFAULT, model.fontSizeOption.value)
        assertEquals(FontSizeOption.DEFAULT, FontSizeOption.restore(0))
        assertSame(base, base.forFontSize(FontSizeOption.DEFAULT))
        assertEquals(listOf(80, 90, 100, 110, 120), FontSizeOption.entries.map { it.percent })
        for (id in PanelId.entries) model.navigate(id, BrowserLocation.Private())
        yield()
        model.setCursor(first, "file:a")
        model.toggleSelection(second, PanelEntry.File(item("a")))
        val before = model.state.value
        val initialReads = reads
        for (option in FontSizeOption.entries) {
            val scaled = base.forFontSize(option)
            assertEquals(base.bodyMedium.fontSize * option.factor, scaled.bodyMedium.fontSize)
            assertEquals(base.bodySmall.fontSize * option.factor, scaled.bodySmall.fontSize)
            assertEquals(base.titleLarge.lineHeight * option.factor, scaled.titleLarge.lineHeight)
            model.setFontSize(option)
            model.setThemeMode(ThemeMode.NORD)
            assertEquals(option, model.fontSizeOption.value)
            assertEquals(option, browser().fontSizeOption.value)
            assertSame(before, model.state.value)
        }
        yield()
        assertEquals(initialReads, reads)
    }

    @Test
    fun panelMotionRestoresEachModeWithoutReloadingPanels() = runBlocking {
        val startup = object : BrowserStartup {
            override var destination = StartupDestination.HOME
            override var panelMotion = PanelMotion()
            override fun lastDirectory(panel: PanelId): FavoriteTarget? = null
            override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) = Unit
        }
        var reads = 0
        fun browser() = BrowserViewModel(
            readDirectory = { reads++; Result.success(listOf(item("a"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true }, testScope = this, startup = startup
        )
        val model = browser()
        assertEquals(PanelMotion(), model.panelMotion.value)
        assertEquals(PanelMotion(), PanelMotion.restore(null, "unknown"))
        assertEquals(PanelMotion(dual = DualMotion.NEON), PanelMotion.restore("invalid", "NEON"))
        val local = BrowserLocation.Private()
        model.navigate(first, local)
        model.navigate(second, local)
        yield()
        val before = model.state.value
        val initialReads = reads
        for (one in SingleMotion.entries) {
            model.setPanelMotion(model.panelMotion.value.copy(single = one))
            for (two in DualMotion.entries) {
                model.setPanelMotion(model.panelMotion.value.copy(dual = two))
                val saved = startup.panelMotion
                assertEquals(PanelMotion(one, two), PanelMotion.restore(saved.single.name, saved.dual.name))
                assertEquals(saved, browser().panelMotion.value)
                assertSame(before, model.state.value)
            }
        }
        repeat(6) { model.activate(if (it % 2 == 0) second else first) }
        yield()
        assertEquals(first, model.state.value.active)
        assertEquals(initialReads, reads)
    }

    @Test
    fun themeChoicePreservesBothPanelsAndDoesNotReloadDirectories() = runBlocking {
        val startup = object : BrowserStartup {
            override var destination = StartupDestination.HOME
            override var themeMode = ThemeMode.SYSTEM
            override var panelAppearance = PanelAppearance(true, 12)
            override fun lastDirectory(panel: PanelId): FavoriteTarget? = null
            override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) = Unit
        }
        var reads = 0
        fun browser() = BrowserViewModel(
            readDirectory = { reads++; Result.success(listOf(item("a"), item("b"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this,
            startup = startup
        )
        val model = browser()
        val local = BrowserLocation.Private()
        val saf = BrowserLocation.Saf("content://example/tree/test", "test")
        model.navigate(first, local)
        model.navigate(second, saf)
        yield()
        model.toggleSelection(first, PanelEntry.File(item("a")))
        model.toggleSelection(second, PanelEntry.File(item("b")))
        model.setCursor(first, "file:a")
        model.setCursor(second, "file:b")
        model.rememberPosition(first, local, model.state.value.first.request, ListPosition("file:a", 5))
        model.rememberPosition(second, saf, model.state.value.second.request, ListPosition("file:b", 9))
        val before = model.state.value
        val readsBefore = reads
        for (mode in ThemeMode.entries) {
            model.setThemeMode(mode)
            assertEquals(mode, model.themeMode.value)
            assertEquals(mode, browser().themeMode.value)
            assertSame(before, model.state.value)
            assertEquals(PanelAppearance(true, 12), model.appearance.value)
        }
        assertEquals(readsBefore, reads)
        assertEquals(ListPosition("file:a", 5), model.panelPosition(first, before.first))
        assertEquals(ListPosition("file:b", 9), model.panelPosition(second, before.second))
        assertFalse(ThemeMode.SYSTEM.isDark(false))
        assertTrue(ThemeMode.SYSTEM.isDark(true))
        assertFalse(ThemeMode.LIGHT.isDark(true))
        assertTrue(ThemeMode.DARK.isDark(false))
    }

    @Test
    fun launchPreferencesPersistAndTheFirstAccessPromptRunsOnce() = runBlocking {
        var checked = false
        val preferences = object : BrowserLaunchSettings {
            override var showIconLabels = false
            override var verifyExtractedFiles = true
            override fun markFirstAccessCheck(): Boolean {
                if (checked) return false
                checked = true
                return true
            }
        }
        fun browser() = BrowserViewModel(
            readDirectory = { Result.success(emptyList()) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this,
            launchSettings = preferences
        )
        val original = browser()
        assertTrue(original.shouldPromptOnFirstAccess(SharedAccessStatus.PERMISSION_REQUIRED))
        original.toggleIconLabels()
        original.toggleVerifyExtractedFiles()
        val recreated = browser()
        assertTrue(recreated.showIconLabels.value)
        assertFalse(recreated.verifyExtractedFiles.value)
        assertFalse(recreated.shouldPromptOnFirstAccess(SharedAccessStatus.PERMISSION_REQUIRED))
    }

    @Test
    fun selectedSafTreeOpensOnlyInTheRequestedPanel() = runBlocking {
        val browser = BrowserViewModel(
            readDirectory = { Result.success(emptyList()) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        val originalFirst = browser.state.value.first
        assertFalse(browser.acceptSafSelection(second, null))
        assertNull(browser.state.value.second.location)
        val tree = BrowserLocation.Saf("content://test/tree/primary%3ADownload", "primary:Download")
        assertTrue(browser.acceptSafSelection(second, tree))
        assertEquals(tree, browser.state.value.second.location)
        assertSame(originalFirst, browser.state.value.first)
    }

    @Test
    fun scrollSamplesStayOutOfReactiveStateAndHistoryKeepsLatestUnsettledPosition() = runBlocking {
        val root = BrowserLocation.Private()
        val child = BrowserLocation.Private(listOf("child"))
        val browser = BrowserViewModel(
            readDirectory = { Result.success(listOf(item("a"), item("b"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, root)
        browser.navigate(second, child)
        yield()
        val before = browser.state.value
        val request = before.first.request
        val position = ListPosition("file:b", 24)
        repeat(24) { browser.rememberPosition(first, root, request, position.copy(offset = it), settled = false) }
        browser.rememberPosition(first, root, request, position, settled = false)
        assertSame(before, browser.state.value)
        assertEquals(position, browser.panelPosition(first, before.first))
        browser.navigate(first, child)
        yield()
        assertTrue(browser.moveHistory(first, forward = false))
        yield()
        val restored = browser.state.value
        assertEquals(position, restored.first.visit?.position)
        assertEquals(before.second, restored.second)
        browser.rememberPosition(first, root, request, position.copy(offset = 99))
        assertSame(restored, browser.state.value)
        val settled = position.copy(offset = 1)
        browser.rememberPosition(first, root, restored.first.request, settled)
        assertEquals(settled, browser.state.value.first.visit?.position)
    }

    @Test
    fun languageChangeKeepsBothPanelsTheirHistoryAndClipboardWithoutReloading() = runBlocking {
        var reads = 0
        val model = BrowserViewModel(
            readDirectory = { reads++; Result.success(listOf(item("a"), item("b"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true }, testScope = this
        )
        val language = LanguageSelection("ru", "en") {}
        for (panel in listOf(first, second)) {
            model.navigate(panel, BrowserLocation.Private())
            yield()
            val folder = BrowserLocation.Private(listOf(panel.name))
            model.navigate(panel, folder)
            yield()
            model.setCursor(panel, "file:b")
            model.toggleSelection(panel, PanelEntry.File(item("a")))
            model.rememberPosition(panel, folder, model.state.value.panel(panel).request, ListPosition("file:a", 8))
        }
        model.activate(second)
        model.operations.stage(listOf(OperationSource(model.state.value.first.location!!, item("a"))), false, first)
        val before = model.state.value
        val buffer = requireNotNull(model.operations.buffer)
        val readCount = reads
        language.select(AppLanguage.EN)
        yield()
        assertEquals(AppLanguage.EN, language.current)
        assertSame(before, model.state.value)
        assertSame(buffer, model.operations.buffer)
        assertEquals(readCount, reads)
        for (panel in listOf(first, second)) {
            val state = model.state.value.panel(panel)
            assertTrue(state.history.isNotEmpty())
            assertEquals(ListPosition("file:a", 8), model.panelPosition(panel, state))
        }
    }

    @Test
    fun panelRadiusPreviewPersistsOnlyWhenFinishedAndSurvivesDisabling() {
        var writes = 0
        val startup = object : BrowserStartup {
            override var destination = StartupDestination.HOME
            override var panelAppearance = PanelAppearance()
                set(value) {
                    field = value
                    writes++
                }
            override fun lastDirectory(panel: PanelId): FavoriteTarget? = null
            override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) = Unit
        }
        fun browser() = BrowserViewModel(
            readDirectory = { Result.success(emptyList()) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            startup = startup
        )
        val model = browser()
        val files = model.state.value
        assertEquals(PanelAppearance(rounded = true, radius = 8), model.appearance.value)
        model.previewPanelRadius(-1)
        assertEquals(0, model.appearance.value.radius)
        model.previewPanelRadius(90)
        assertEquals(32, model.appearance.value.radius)
        assertEquals(0, writes)
        model.savePanelAppearance()
        model.savePanelAppearance()
        assertEquals(1, writes)
        model.togglePanelRounding()
        model.previewPanelRadius(10)
        assertEquals(PanelAppearance(rounded = false, radius = 32), browser().appearance.value)
        model.togglePanelRounding()
        assertEquals(PanelAppearance(rounded = true, radius = 32), browser().appearance.value)
        assertSame(files, model.state.value)
    }

    @Test
    fun datePreferenceSurvivesRecreationWithoutChangingEitherPanelsSelectionOrPosition() = runBlocking {
        val startup = object : BrowserStartup {
            override var destination = StartupDestination.HOME
            override var showDates = false
            override fun lastDirectory(panel: PanelId): FavoriteTarget? = null
            override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) = Unit
        }
        fun browser() = BrowserViewModel(
            readDirectory = { Result.success(listOf(item("a"), item("b"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this,
            startup = startup
        )
        val model = browser()
        assertFalse(model.state.value.showDates)
        val local = BrowserLocation.Private()
        val saf = BrowserLocation.Saf("content://example/tree/test", "test")
        model.navigate(first, local)
        model.navigate(second, saf)
        yield()
        model.toggleSelection(first, PanelEntry.File(item("a")))
        model.toggleSelection(second, PanelEntry.File(item("b")))
        model.setCursor(first, "file:a")
        model.setCursor(second, "file:b")
        model.rememberPosition(first, local, model.state.value.first.request, ListPosition("file:a", 5))
        model.rememberPosition(second, saf, model.state.value.second.request, ListPosition("file:b", 9))
        val before = model.state.value
        assertEquals(SelectionSummary(0, 1, 0, 0), summarizeSelection(before.first.files, before.first.selectedIds))
        assertEquals(setOf("a"), before.first.selectedIds)
        assertEquals(setOf("b"), before.second.selectedIds)
        model.setShowDates(true)
        assertEquals(before.copy(showDates = true), model.state.value)
        assertTrue(browser().state.value.showDates)
        model.clearSelection(first)
        assertTrue(model.state.value.first.selectedIds.isEmpty())
        assertEquals(before.second, model.state.value.second)
        model.setShowDates(false)
        assertFalse(browser().state.value.showDates)
    }

    @Test
    fun historyRestoresBothAnchorsAndLeavesOtherPanelIntact() = runBlocking {
        val source = BrowserLocation.Private(listOf("source"))
        val zip = BrowserLocation.Archive(OperationSource(source, item("archive")))
        val saf = BrowserLocation.Saf("content://example/tree/root", "root")
        val browser = BrowserViewModel(
            readDirectory = { Result.success(listOf(item("a"), item("b"), item("c"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, source)
        browser.navigate(second, saf)
        yield()
        val other = browser.state.value.second
        browser.setCursor(first, "file:c")
        val scroll = ListPosition("file:b", 12)
        browser.rememberPosition(first, source, browser.state.value.first.request, scroll)
        browser.toggleSelection(first, PanelEntry.File(item("c")))
        assertEquals(setOf("c"), browser.state.value.first.selectedIds)
        browser.navigate(first, zip)
        yield()
        assertTrue(browser.moveHistory(first, forward = false))
        yield()
        assertEquals(source, browser.state.value.first.location)
        assertEquals("file:c", browser.state.value.first.cursorId)
        assertEquals(scroll, browser.state.value.first.visit?.position)
        assertTrue(browser.state.value.first.selectedIds.isEmpty())
        browser.navigate(first, source)
        assertTrue(browser.moveHistory(first, forward = true))
        yield()
        assertEquals(zip, browser.state.value.first.location)
        assertEquals(other, browser.state.value.second)
        assertFalse(browser.moveHistory(first, forward = true))
        assertTrue(browser.moveHistory(first, forward = false))
        yield()
        browser.openFavorite(first, saf)
        yield()
        assertFalse(browser.moveHistory(first, forward = true))
        assertTrue(browser.moveHistory(first, forward = false))
        yield()
        assertTrue(browser.moveHistory(first, forward = true))
        yield()
        assertEquals(saf, browser.state.value.first.location)
    }

    @Test
    fun unavailableHistoryEntryRemainsTraversableAndDeletedAnchorsUseTheirOldRank() = runBlocking {
        val source = BrowserLocation.Private(listOf("source"))
        val offline = BrowserLocation.Saf("content://example/tree/offline", "offline")
        var online = true
        var sourceItems = listOf(item("a"), item("b"), item("c"))
        val browser = BrowserViewModel(
            readDirectory = {
                when (it) {
                    source -> Result.success(sourceItems)
                    offline -> if (online) Result.success(emptyList()) else Result.failure(SecurityException())
                    else -> Result.success(emptyList())
                }
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, source)
        yield()
        browser.setCursor(first, "file:b")
        browser.rememberPosition(first, source, browser.state.value.first.request, ListPosition("file:b", 8))
        browser.navigate(first, offline)
        yield()
        browser.navigate(first, BrowserLocation.Home)
        online = false
        sourceItems = listOf(item("a"), item("c"))
        assertTrue(browser.moveHistory(first, forward = false))
        yield()
        assertEquals(ReadStatus.NO_ACCESS, browser.state.value.first.status)
        assertTrue(browser.moveHistory(first, forward = false))
        yield()
        assertEquals("file:c", browser.state.value.first.cursorId)
        assertEquals(ListPosition("file:c", 8), browser.state.value.first.visit?.position)
        assertTrue(browser.state.value.first.selectedIds.isEmpty())
        online = true
        assertTrue(browser.moveHistory(first, forward = true))
        yield()
        assertEquals(ReadStatus.READY, browser.state.value.first.status)
        assertTrue(browser.moveHistory(first, forward = true))
        assertEquals(BrowserLocation.Home, browser.state.value.first.location)
    }

    @Test
    fun favoriteOpensInRequestedPanelWithFirstSortedItemAndLeavesOtherPanelIntact() = runBlocking {
        val folder = BrowserLocation.Private(listOf("favorite"))
        val other = BrowserLocation.Private(listOf("other"))
        var favoriteReads = 0
        val browser = BrowserViewModel(
            readDirectory = { location ->
                if (location == folder) {
                    favoriteReads++
                    Result.success(listOf(item("z"), item("a")))
                } else Result.success(listOf(item("stay")))
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, other)
        yield()
        browser.setCursor(first, "file:stay")
        val untouched = browser.state.value.first
        browser.openFavorite(second, folder)
        yield()
        assertEquals(second, browser.state.value.active)
        assertEquals("file:a", browser.state.value.second.cursorId)
        assertEquals(untouched, browser.state.value.first)

        browser.setCursor(second, "file:z")
        browser.rememberPosition(second, folder, browser.state.value.second.request, ListPosition("file:z", 10))
        browser.openFavorite(second, folder)
        assertEquals("file:a", browser.state.value.second.cursorId)
        assertNull(browser.state.value.second.visit?.position)
        assertEquals(1, favoriteReads)
        assertEquals(untouched, browser.state.value.first)
    }

    @Test
    fun favoriteUsesParentForEmptySubfolderAndNoCursorForEmptyRoot() = runBlocking {
        val browser = BrowserViewModel(
            readDirectory = { Result.success(emptyList()) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.openFavorite(first, BrowserLocation.Private(listOf("empty")))
        yield()
        assertEquals(ReadStatus.READY, browser.state.value.first.status)
        assertEquals(PanelEntry.Parent.id, browser.state.value.first.cursorId)
        browser.openFavorite(first, BrowserLocation.Private())
        yield()
        assertEquals(ReadStatus.READY, browser.state.value.first.status)
        assertNull(browser.state.value.first.cursorId)
    }

    @Test
    fun archivePathsNavigateWithinTheActivePanelAndReturnToTheOriginalDirectory() = runBlocking {
        val directory = BrowserLocation.Private(listOf("Downloads"))
        val archiveItem = FileItem(LocalResource("archive", "test.zip", false, null, null, null))
        val root = BrowserLocation.Archive(OperationSource(directory, archiveItem))
        val nested = root.copy(segments = listOf("Games"))
        val browser = BrowserViewModel(
            readDirectory = { location ->
                Result.success(when (location) {
                    directory -> listOf(archiveItem)
                    root -> listOf(item("Games"))
                    nested -> listOf(item("Saves"))
                    else -> emptyList()
                })
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, directory)
        browser.navigate(second, BrowserLocation.Private())
        yield()
        val opposite = browser.state.value.second
        browser.setCursor(first, PanelEntry.File(archiveItem).id)
        browser.navigate(first, root)
        yield()
        assertNull(browser.operationDestination(first))
        browser.openDirectory(first, browser.state.value.first.files.single())
        yield()
        assertEquals(nested, browser.state.value.first.location)
        assertEquals(root, nested.parent())
        assertEquals(directory, root.parent())
        browser.goBack(first)
        browser.goBack(first)
        yield()
        assertEquals(directory, browser.state.value.first.location)
        assertEquals(PanelEntry.File(archiveItem).id, browser.state.value.first.cursorId)
        assertEquals(opposite, browser.state.value.second)
    }

    @Test
    fun hiddenPanelLoadsOnActivationAndAnAvailableListIsReused() = runBlocking {
        val reads = mutableListOf<BrowserLocation>()
        val browser = BrowserViewModel(
            readDirectory = { reads += it; Result.success(listOf(item("Games"))) },
            discoverVolumes = { listOf(volume) },
            checkAccess = { SharedAccessStatus.ALLOWED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.checkSources()
        yield()
        yield()
        assertEquals(BrowserLocation.Shared(volume), browser.state.value.first.location)
        assertNull(browser.state.value.second.location)
        assertEquals(BrowserLocation.Shared(volume), browser.operationDestination(second))
        assertEquals(first, browser.state.value.active)
        assertEquals(1, reads.size)
        browser.activate(second)
        yield()
        assertEquals(2, reads.size)
        val games = browser.state.value.first.files.single()
        browser.openDirectory(first, games)
        yield()
        assertEquals(BrowserLocation.Shared(volume, listOf("Games")), browser.state.value.first.location)
        assertEquals(BrowserLocation.Shared(volume), browser.state.value.second.location)
        browser.activate(first)
        browser.setDisplay(DisplayMode.DUAL)
        browser.activate(second)
        browser.showBoth()
        yield()
        assertEquals(3, reads.size)
    }

    @Test
    fun lateResultCannotReplaceNewDirectoryOrOtherPanel() = runBlocking {
        val slow = BrowserLocation.Private(listOf("slow"))
        val fast = BrowserLocation.Private(listOf("fast"))
        val slowStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val browser = BrowserViewModel(
            readDirectory = {
                if (it == slow) {
                    slowStarted.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
                Result.success(listOf(item(if (it == slow) "old" else if (it == fast) "new" else "other")))
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, slow)
        slowStarted.await()
        try {
            browser.navigate(second, BrowserLocation.Private())
            browser.navigate(first, fast)
            yield()
            assertEquals("new", browser.state.value.first.files.single().name)
            assertEquals("other", browser.state.value.second.files.single().name)
        } finally {
            release.complete(Unit)
        }
        yield()
        assertEquals("new", browser.state.value.first.files.single().name)
    }

    @Test
    fun queuedListPreparationCannotReplaceNewDirectoryOrOtherPanel() = runBlocking {
        val pending = ArrayDeque<Runnable>()
        val dispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                pending.addLast(block)
            }
        }
        val slow = BrowserLocation.Private(listOf("slow"))
        val fast = BrowserLocation.Private(listOf("fast"))
        val browser = BrowserViewModel(
            readDirectory = { location ->
                Result.success(when (location) {
                    slow -> List(256) { item("old-$it") }
                    fast -> listOf(item("new"))
                    else -> listOf(item("other"))
                })
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this,
            listDispatcher = dispatcher
        )
        browser.navigate(first, slow)
        withTimeout(3_000) { while (pending.isEmpty()) yield() }
        val obsolete = pending.removeFirst()
        browser.navigate(second, BrowserLocation.Private())
        browser.navigate(first, fast)
        yield()
        obsolete.run()
        yield()
        val state = browser.state.value
        val cache = PanelEntriesCache()
        assertEquals(fast, state.first.location)
        assertEquals("new", cache.read(first, state).fileById("new")?.name)
        assertNull(cache.read(first, state).fileById("old-0"))
        assertEquals("other", cache.read(second, state).fileById("other")?.name)
    }

    @Test
    fun revocationClearsOnlyAffectedPanel() = runBlocking {
        var access = SharedAccessStatus.ALLOWED
        val browser = BrowserViewModel(
            readDirectory = { Result.success(listOf(item("visible"))) },
            discoverVolumes = { listOf(volume) },
            checkAccess = { access },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, BrowserLocation.Shared(volume))
        browser.navigate(second, BrowserLocation.Private())
        yield()
        val cache = PanelEntriesCache()
        val before = browser.state.value
        val oppositeRows = cache.read(second, before)
        assertNotNull(cache.read(first, before).fileById("visible"))
        access = SharedAccessStatus.PERMISSION_REQUIRED
        browser.checkSources()
        assertNull(cache.read(first, browser.state.value).fileById("visible"))
        assertSame(oppositeRows, cache.read(second, browser.state.value))
        assertEquals(ReadStatus.NO_ACCESS, browser.state.value.first.status)
        assertTrue(browser.state.value.first.files.isEmpty())
        assertEquals(ReadStatus.READY, browser.state.value.second.status)
        assertEquals("visible", browser.state.value.second.files.single().name)
    }

    @Test
    fun hiddenVisibilityUpdatesBothPanelsAndDropsInvisibleSelectionWithoutReadingAgain() = runBlocking {
        val hidden = item(".secret")
        val visible = item("visible")
        var reads = 0
        val startup = object : BrowserStartup {
            override var destination = StartupDestination.HOME
            override var showHiddenFiles = false
            override fun lastDirectory(panel: PanelId): FavoriteTarget? = null
            override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) = Unit
        }
        val local = BrowserLocation.Shared(volume)
        val saf = BrowserLocation.Saf("content://test/tree/root", "root")
        val browser = BrowserViewModel(
            readDirectory = { reads++; Result.success(listOf(hidden, visible)) },
            discoverVolumes = { listOf(volume) },
            checkAccess = { SharedAccessStatus.ALLOWED },
            hasSafAccess = { true },
            testScope = this,
            startup = startup
        )
        browser.navigate(first, local)
        browser.navigate(second, saf)
        yield()
        assertEquals(listOf(visible), browser.state.value.first.files)
        assertEquals(listOf(visible), browser.state.value.second.files)
        browser.setShowHiddenFiles(true)
        assertTrue(startup.showHiddenFiles)
        for (panel in listOf(first, second)) {
            browser.selectAll(panel)
            browser.setCursor(panel, PanelEntry.File(hidden).id)
            val current = browser.state.value.panel(panel)
            browser.rememberPosition(panel, requireNotNull(current.location), current.request,
                ListPosition(PanelEntry.File(hidden).id, 12))
        }
        browser.setShowHiddenFiles(false)
        assertFalse(startup.showHiddenFiles)
        for (panel in listOf(first, second)) {
            val current = browser.state.value.panel(panel)
            assertEquals(listOf(visible), current.files)
            assertEquals(setOf(visible.resource.id), current.selectedIds)
            assertEquals(PanelEntry.File(visible).id, current.cursorId)
            assertEquals(ListPosition(PanelEntry.File(visible).id, 12), current.visit?.position)
            browser.toggleSelection(panel, PanelEntry.File(hidden))
            assertEquals(setOf(visible.resource.id), browser.state.value.panel(panel).selectedIds)
        }
        browser.navigate(second, BrowserLocation.Archive(OperationSource(local, item("example.zip"))))
        yield()
        assertEquals(listOf(visible), browser.state.value.second.files)
        browser.setShowHiddenFiles(true)
        assertTrue(hidden in browser.state.value.second.files)
        assertEquals(3, reads)
    }

    @Test
    fun permissionRecoveryAndRemountRestorePanelsWithoutRestoringStaleSelection() = runBlocking {
        var mounted = true
        var grant = true
        val shared = BrowserLocation.Shared(volume)
        val saf = BrowserLocation.Saf("content://test/tree/root", "root")
        val document = item("document")
        val browser = BrowserViewModel(
            readDirectory = {
                if (it == saf && !grant) Result.failure(SecurityException())
                else Result.success(listOf(document))
            },
            discoverVolumes = { if (mounted) listOf(volume) else emptyList() },
            checkAccess = { SharedAccessStatus.ALLOWED },
            hasSafAccess = { grant },
            testScope = this
        )
        browser.navigate(first, shared)
        browser.navigate(second, saf)
        yield()
        browser.selectAll(first)
        browser.selectAll(second)
        mounted = false
        grant = false
        browser.checkSources()
        yield()
        assertEquals(ReadStatus.UNAVAILABLE, browser.state.value.first.status)
        assertEquals(ReadStatus.NO_ACCESS, browser.state.value.second.status)
        assertTrue(browser.state.value.first.selectedIds.isEmpty())
        assertTrue(browser.state.value.second.selectedIds.isEmpty())
        mounted = true
        grant = true
        browser.checkSources()
        kotlinx.coroutines.withTimeout(3_000) {
            while (browser.state.value.first.status != ReadStatus.READY || browser.state.value.second.status != ReadStatus.READY) yield()
        }
        assertEquals(listOf(document), browser.state.value.first.files)
        assertEquals(listOf(document), browser.state.value.second.files)
        assertTrue(browser.state.value.first.selectedIds.isEmpty())
        assertTrue(browser.state.value.second.selectedIds.isEmpty())
    }

    @Test
    fun successfulCopyDeselectsOnlyCompletedSourcesInTheirOriginalPanel() = runBlocking {
        val copied = item("copied")
        val skipped = item("skipped")
        val location = BrowserLocation.Private()
        val browser = BrowserViewModel(
            readDirectory = { Result.success(listOf(copied, skipped)) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, location)
        browser.navigate(second, location)
        yield()
        browser.selectAll(first)
        browser.selectAll(second)
        val cursor = PanelEntry.File(copied).id
        browser.setCursor(first, cursor)
        val position = ListPosition(cursor, 17)
        browser.rememberPosition(first, location, browser.state.value.first.request, position)
        browser.clearCopiedSelection(first, emptySet())
        assertEquals(setOf("copied", "skipped"), browser.state.value.first.selectedIds)
        browser.clearCopiedSelection(first, setOf(OperationSource(location, copied)))
        assertEquals(setOf("skipped"), browser.state.value.first.selectedIds)
        assertEquals(setOf("copied", "skipped"), browser.state.value.second.selectedIds)
        assertEquals(cursor, browser.state.value.first.cursorId)
        assertEquals(position, browser.state.value.first.visit?.position)
    }

    @Test
    fun operationRefreshUpdatesBothOpenPanelsAndRetainsSurvivingPositionAndSelection() = runBlocking {
        var files = listOf(item("stay"), item("removed"))
        val directory = BrowserLocation.Private()
        val browser = BrowserViewModel(
            readDirectory = { Result.success(files) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, directory)
        browser.navigate(second, directory)
        yield()
        val position = ListPosition("file:stay", 10)
        browser.setCursor(first, "file:stay")
        browser.rememberPosition(first, directory, browser.state.value.first.request, position)
        files.forEach { browser.toggleSelection(first, PanelEntry.File(it)) }
        files = listOf(item("stay"), item("new"))
        browser.refreshAfterOperations()
        yield()
        assertEquals(listOf("new", "stay"), browser.state.value.first.files.map { it.name })
        assertEquals(listOf("new", "stay"), browser.state.value.second.files.map { it.name })
        assertEquals("file:stay", browser.state.value.first.cursorId)
        assertEquals(position, browser.state.value.first.visit?.position)
        assertEquals(setOf("stay"), browser.state.value.first.selectedIds)
        assertTrue(browser.state.value.second.selectedIds.isEmpty())
    }

    @Test
    fun operationRefreshUsesNextSurvivorThenPreviousWithoutMovingOtherPanel() = runBlocking {
        val directory = BrowserLocation.Private(listOf("target"))
        var files = listOf("a", "b", "c", "d", "e").map(::item)
        val browser = BrowserViewModel(
            readDirectory = { Result.success(if (it == directory) files else listOf(item("other"))) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        val other = BrowserLocation.Private(listOf("other"))
        browser.navigate(first, directory)
        browser.navigate(second, other)
        yield()
        browser.setCursor(first, "file:c")
        browser.rememberPosition(first, directory, browser.state.value.first.request, ListPosition("file:c", 9))
        browser.setCursor(second, "file:other")
        browser.rememberPosition(second, other, browser.state.value.second.request, ListPosition("file:other", 7))
        browser.selectAll(first)
        files = listOf("a", "b", "e").map(::item)
        browser.refreshAfterOperations()
        yield()
        assertEquals("file:e", browser.state.value.first.cursorId)
        assertEquals(ListPosition("file:e", 9), browser.state.value.first.visit?.position)
        assertEquals(setOf("a", "b", "e"), browser.state.value.first.selectedIds)
        files = listOf("a", "b").map(::item)
        browser.refreshAfterOperations()
        yield()
        assertEquals("file:b", browser.state.value.first.cursorId)
        assertEquals("file:other", browser.state.value.second.cursorId)
        assertEquals(ListPosition("file:other", 7), browser.state.value.second.visit?.position)
    }
}
