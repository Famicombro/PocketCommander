package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class HomeNavigationTest {
    private val first = PanelId.FIRST
    private val second = PanelId.SECOND

    private class Startup(override var destination: StartupDestination) : BrowserStartup {
        val saved = mutableMapOf<PanelId, FavoriteTarget>()
        override fun lastDirectory(panel: PanelId) = saved[panel]
        override fun rememberDirectory(panel: PanelId, target: FavoriteTarget) {
            saved[panel] = target
        }
    }

    @Test
    fun startupRestoresEachPanelAndFallsBackOnlyForMissingDirectory() = runBlocking {
        val present = FavoriteTarget.Private(listOf("present"))
        val missing = FavoriteTarget.Private(listOf("missing"))
        val startup = Startup(StartupDestination.LAST_DIRECTORIES).apply {
            saved[first] = present
            saved[second] = missing
        }
        val browser = BrowserViewModel(
            readDirectory = { location ->
                if (location == missing.location(emptyList())) Result.failure(FileNotFoundException())
                else Result.success(emptyList())
            },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { false },
            startup = startup,
            testScope = this
        )
        browser.checkSources()
        yield()
        assertEquals(present.location(emptyList()), browser.state.value.first.location)
        assertEquals(ReadStatus.READY, browser.state.value.first.status)
        assertEquals(BrowserLocation.Home, browser.state.value.second.location)
        assertEquals(missing, startup.saved[second])
        assertNull(browser.operationDestination(second))
        browser.navigate(first, BrowserLocation.Home)
        assertEquals(present, startup.saved[first])
        assertTrue(browser.openSearch())
        assertEquals(first, (browser.search.session as SearchSession.Scope).panel)
    }

    @Test
    fun defaultHomeSkipsSavedFoldersAndBothTypesOfRootReturnToHome() = runBlocking {
        val shared = BrowserLocation.Shared(SharedVolume(File("storage"), "Device", false, true))
        val saf = BrowserLocation.Saf("content://example/tree/root", "root")
        val reads = mutableListOf<BrowserLocation>()
        val startup = Startup(StartupDestination.HOME).apply {
            saved[first] = FavoriteTarget.Private(listOf("saved"))
        }
        val browser = BrowserViewModel(
            readDirectory = { location -> reads.add(location); Result.success(emptyList()) },
            discoverVolumes = { listOf(shared.volume) },
            checkAccess = { SharedAccessStatus.ALLOWED },
            hasSafAccess = { true },
            startup = startup,
            testScope = this
        )
        browser.checkSources()
        yield()
        assertEquals(BrowserLocation.Home, browser.state.value.first.location)
        assertEquals(BrowserLocation.Home, browser.state.value.second.location)
        assertTrue(reads.isEmpty())

        browser.navigate(first, shared)
        browser.navigate(second, saf)
        yield()
        val secondBefore = browser.state.value.second
        browser.goBack(first)
        assertEquals(BrowserLocation.Home, browser.state.value.first.location)
        assertEquals(secondBefore, browser.state.value.second)
        browser.goToParent(second)
        assertEquals(BrowserLocation.Home, browser.state.value.second.location)
        assertEquals(listOf(shared, saf), reads)
    }
}
