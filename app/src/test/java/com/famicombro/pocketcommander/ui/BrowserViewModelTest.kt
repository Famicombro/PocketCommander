package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class BrowserViewModelTest {
    private val first = PanelId.FIRST
    private val second = PanelId.SECOND
    private val volume = SharedVolume(File("primary"), "Shared", false, true)
    private fun item(id: String) = FileItem(LocalResource(id, id, true, null, null, null))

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
        access = SharedAccessStatus.PERMISSION_REQUIRED
        browser.checkSources()
        assertEquals(ReadStatus.NO_ACCESS, browser.state.value.first.status)
        assertTrue(browser.state.value.first.files.isEmpty())
        assertEquals(ReadStatus.READY, browser.state.value.second.status)
        assertEquals("visible", browser.state.value.second.files.single().name)
    }
}
