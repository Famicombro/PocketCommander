package com.famicombro.pocketcommander.ui

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.FileSystemService
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

@RunWith(AndroidJUnit4::class)
class BrowserFileOperationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var fixture: File
    private lateinit var browser: BrowserViewModel
    private val source get() = File(fixture, "source/sample.txt")
    private val destination get() = File(fixture, "destination/sample.txt")

    @After
    fun removeFixture() {
        if (::fixture.isInitialized) fixture.deleteRecursively()
    }

    @Test
    fun touchCopyPastePropertiesAndConfirmedDeleteChangeTheRealFixture() {
        val sourceTime = FileTime.fromMillis(1_750_000_000_000)
        showBrowser { Files.setLastModifiedTime(source.toPath(), sourceTime) }
        compose.onNodeWithText(source.name).performTouchInput { longClick() }
        choose(ContextCommand.COPY)
        assertFalse(destination.exists())

        press(KeyEvent.KEYCODE_BUTTON_R1)
        openContext()
        choose(ContextCommand.PASTE)
        awaitSuccess()
        assertEquals("synthetic", destination.readText())
        assertEquals("synthetic", source.readText())
        assertEquals(sourceTime, Files.getLastModifiedTime(destination.toPath()))

        openDestinationItem()
        choose(ContextCommand.PROPERTIES)
        waitForText("Имя: sample.txt")
        compose.onNodeWithText("Размер: 9 B").assertExists()
        val attributes = compose.runOnIdle { browser.operations.dialog as FileOperationDialog.Message }
        assertTrue(attributes.lines.any { it.startsWith("Дата изменения:") && !it.endsWith("Недоступно") })
        press(KeyEvent.KEYCODE_BUTTON_B)

        openDestinationItem()
        choose(ContextCommand.DELETE)
        waitForText("Объекты будут удалены безвозвратно.")
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertTrue(destination.exists())
        choose(ContextCommand.DELETE)
        waitForText("Объекты будут удалены безвозвратно.")
        compose.onNodeWithText("Удалить").performClick()
        awaitSuccess()
        compose.waitUntil(5_000) { browser.state.value.second.files.isEmpty() }
        assertFalse(destination.exists())
        assertTrue(source.exists())
    }

    @Test
    fun physicalOpenCutsAndPastesWhileContextActionTransfersToTheOtherPanel() {
        showBrowser()
        openContext()
        press(KeyEvent.KEYCODE_BUTTON_X, heldRepeat = true)
        awaitSuccess()
        assertTrue(source.exists())
        assertEquals("synthetic", destination.readText())

        // Use the real delete command to free the destination for the following moves.
        press(KeyEvent.KEYCODE_BUTTON_R1)
        openDestinationItem()
        choose(ContextCommand.DELETE)
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        press(KeyEvent.KEYCODE_BUTTON_L1)

        openContext()
        repeat(ContextCommand.MOVE.ordinal) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_BUTTON_X)
        awaitSuccess()
        assertFalse(source.exists())
        assertEquals("synthetic", destination.readText())
        assertEquals(PanelId.FIRST, browser.state.value.active)

        press(KeyEvent.KEYCODE_BUTTON_R1)
        openDestinationItem()
        repeat(ContextCommand.MOVE.ordinal) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_BUTTON_A, heldRepeat = true)
        assertTrue(destination.exists())
        assertFalse(source.exists())

        press(KeyEvent.KEYCODE_BUTTON_L1)
        openContext()
        repeat(ContextCommand.PASTE.ordinal) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        assertFalse(destination.exists())
        assertEquals("synthetic", source.readText())
        compose.runOnIdle { assertNull(browser.operations.buffer) }
    }

    @Test
    fun practiceCommandsCannotMutateEvenExistingFixturePaths() {
        val simulated = mutableListOf<ContextCommand>()
        showBrowser(BrowserPracticeMode(report = { _, _, _ -> }, onCommand = { simulated.add(it) }))
        openContext()
        press(KeyEvent.KEYCODE_BUTTON_X)
        openContext()
        choose(ContextCommand.DELETE)
        compose.runOnIdle {
            assertEquals(listOf(ContextCommand.COPY, ContextCommand.DELETE), simulated)
            assertNull(browser.operations.buffer)
            assertNull(browser.operations.dialog)
        }
        assertTrue(source.exists())
        assertFalse(destination.exists())
    }

    @Test
    fun fractionalModificationTimesDoNotRejectFolderPropertiesOrDeletion() {
        lateinit var folder: File
        showBrowser {
            folder = File(source.parentFile, "Games")
            check(folder.mkdir())
            val nested = File(folder, "Nested/Deeper")
            check(nested.mkdirs())
            File(nested, "nested.bin").writeBytes(byteArrayOf(1, 2, 3, 4))
            val modified = FileTime.fromMillis(1_750_000_000_321)
            Files.setLastModifiedTime(folder.toPath(), modified)
            Files.setLastModifiedTime(source.toPath(), modified)
        }
        // The folder changed after it was listed, so properties must read its current contents.
        File(folder, "more.bin").writeBytes(byteArrayOf(5, 6))
        Files.setLastModifiedTime(folder.toPath(), FileTime.fromMillis(1_750_000_005_321))
        compose.onNodeWithText("Games").performTouchInput { longClick() }
        choose(ContextCommand.PROPERTIES)
        waitForText("Закрыть")
        val properties = compose.runOnIdle { browser.operations.dialog as FileOperationDialog.Message }
        assertTrue(properties.lines.joinToString("\n"), properties.lines.containsAll(
            listOf("Общий размер: 6 B", "Файлов: 2", "Вложенных папок: 2", "Тип: Папка")
        ))
        assertTrue(properties.lines.any { it.startsWith("Дата изменения:") && !it.endsWith("Недоступно") })
        press(KeyEvent.KEYCODE_BUTTON_B)

        compose.onNodeWithText(source.name).performTouchInput { longClick() }
        choose(ContextCommand.DELETE)
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        assertFalse(source.exists())
        assertTrue(folder.exists())
    }

    @Test
    fun folderPropertiesSkipSymbolicLinksAndKeepTheAccessibleTotals() {
        showBrowser {
            val folder = File(source.parentFile, "Games")
            check(folder.mkdir())
            File(folder, "visible.bin").writeBytes(byteArrayOf(1, 2, 3))
            Files.createSymbolicLink(File(folder, "outside.txt").toPath(), source.toPath())
        }
        compose.onNodeWithText("Games").performTouchInput { longClick() }
        choose(ContextCommand.PROPERTIES)
        waitForText("Закрыть")
        val properties = compose.runOnIdle { browser.operations.dialog as FileOperationDialog.Message }
        assertTrue(properties.lines.joinToString("\n"), properties.lines.containsAll(
            listOf("Общий размер: 3 B", "Файлов: 1", "Вложенных папок: 0",
                "Неполный результат. Учтены только доступные сведения.")
        ))
    }

    @Test
    fun sameDirectoryCopyRetriesOccupiedNamesForGroupAndQuickCopy() {
        lateinit var folder: File
        lateinit var reserved: File
        showBrowser(sameDirectory = true) {
            folder = File(source.parentFile, "Games")
            check(folder.mkdir())
            File(folder, "nested.bin").writeText("inside")
            reserved = File(source.parentFile, "sample (1).txt").apply { writeText("keep") }
        }
        press(KeyEvent.KEYCODE_BUTTON_Y)
        val selectFolder = compose.activity.getString(R.string.browser_select_item, folder.name)
        compose.onNodeWithContentDescription(selectFolder).performClick()
        openContext()
        val bounds = compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(bounds, compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot())
        choose(ContextCommand.COPY)
        openContext()
        choose(ContextCommand.PASTE)
        awaitSuccess(count = 2)
        assertEquals("keep", reserved.readText())
        assertEquals("synthetic", File(source.parentFile, "sample (2).txt").readText())
        assertEquals("inside", File(source.parentFile, "Games (1)/nested.bin").readText())

        openContext()
        compose.onNodeWithTag("quick-COPY").performClick()
        awaitSuccess(count = 2)
        assertEquals("synthetic", File(source.parentFile, "sample (3).txt").readText())
        assertEquals("inside", File(source.parentFile, "Games (2)/nested.bin").readText())

        openContext()
        repeat(ContextCommand.MOVE.ordinal) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_BUTTON_X)
        waitForText("Не выполнено: 2 из 2")
        assertTrue(source.exists())
        assertFalse(File(source.parentFile, "sample (4).txt").exists())
    }

    @Test
    fun deleteRejectsAFileChangedAfterItWasListed() {
        showBrowser()
        openContext()
        choose(ContextCommand.DELETE)
        source.appendText(" changed")
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Не выполнено: 1 из 1")
        val notice = compose.runOnIdle { requireNotNull(browser.operations.notice) }
        assertEquals(4_000L, notice.durationMillis)
        compose.onNodeWithText("Закрыть").assertDoesNotExist()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(PanelId.SECOND, browser.state.value.active)
        compose.waitUntil(6_000) { browser.operations.notice == null }
        assertEquals("synthetic changed", source.readText())
    }

    @Test
    fun physicalNavigationWrapsInRealMenuAndDeleteNoticeLeavesBrowserInteractive() {
        showBrowser()
        openContext()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Объекты будут удалены безвозвратно.")
        press(KeyEvent.KEYCODE_BUTTON_B)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_BUTTON_A)
        assertFalse(requireNotNull(compose.runOnIdle { browser.operations.buffer }).move)

        openContext()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_BUTTON_A)
        waitForText("Объекты будут удалены безвозвратно.")
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        assertFalse(source.exists())
        val notice = compose.runOnIdle { requireNotNull(browser.operations.notice) }
        assertEquals(2_000L, notice.durationMillis)
        compose.onNodeWithText("Закрыть").assertDoesNotExist()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(PanelId.SECOND, browser.state.value.active)
        compose.onNodeWithText(compose.activity.getString(R.string.browser_sources)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.choose_storage_folder)).assertExists()
        compose.waitUntil(4_000) { browser.operations.notice == null }
    }

    @Test
    fun partialCopyShowsFourSecondNoticeAndKeepsBothExistingAndNewFiles() {
        val extra = "extra.txt"
        showBrowser {
            destination.writeText("existing")
            File(source.parentFile, extra).writeText("new")
        }
        press(KeyEvent.KEYCODE_BUTTON_Y)
        val selectExtra = compose.activity.getString(R.string.browser_select_item, extra)
        compose.onNodeWithContentDescription(selectExtra).performClick()
        openContext()
        choose(ContextCommand.COPY)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        openContext()
        choose(ContextCommand.PASTE)
        waitForText("Успешно: 1 из 2")
        val notice = compose.runOnIdle { requireNotNull(browser.operations.notice) }
        assertEquals(4_000L, notice.durationMillis)
        compose.onNodeWithText("Закрыть").assertDoesNotExist()
        assertEquals("existing", destination.readText())
        assertEquals("new", File(destination.parentFile, extra).readText())
        compose.waitUntil(6_000) { browser.operations.notice == null }
    }

    @Test
    fun cursorMovesToNextObjectAfterDeletingTheCurrentFile() {
        lateinit var next: File
        showBrowser {
            File(source.parentFile, "aaa.txt").writeText("previous")
            next = File(source.parentFile, "zzz.txt").apply { writeText("next") }
        }
        openContext()
        choose(ContextCommand.DELETE)
        press(KeyEvent.KEYCODE_BUTTON_A)
        awaitSuccess()
        val expected = "file:${next.canonicalPath}"
        compose.waitUntil(5_000) { browser.state.value.first.cursorId == expected }
        assertFalse(source.exists())
    }

    @Test
    fun selectAllAndClearFromRealContextMenuKeepTheCursor() {
        showBrowser { File(source.parentFile, "Games").mkdir() }
        val cursor = browser.state.value.first.cursorId
        val ids = browser.state.value.first.files.map { it.resource.id }.toSet()
        openContext()
        choose(ContextCommand.SELECT_ALL)
        compose.runOnIdle {
            assertEquals(2, ids.size)
            assertEquals(ids, browser.state.value.first.selectedIds)
            assertEquals(cursor, browser.state.value.first.cursorId)
            assertTrue(browser.state.value.second.selectedIds.isEmpty())
        }
        openContext()
        choose(ContextCommand.CLEAR_SELECTION)
        compose.runOnIdle {
            assertTrue(browser.state.value.first.selectedIds.isEmpty())
            assertEquals(cursor, browser.state.value.first.cursorId)
        }
    }

    @Test
    fun holdSelectSelectsAllOnlyWithoutOtherInputAndReleaseKeepsSelection() {
        showBrowser {
            File(source.parentFile, "Games").mkdir()
            File(source.parentFile, "zzz.txt").writeText("next")
        }
        var start = SystemClock.uptimeMillis()
        compose.runOnIdle { dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_DOWN, start) }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.waitUntil(4_000) { SystemClock.uptimeMillis() >= start + 2_700 }
        compose.runOnIdle {
            assertEquals(2, browser.state.value.first.selectedIds.size)
            dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_UP, start)
        }
        openContext()
        choose(ContextCommand.CLEAR_SELECTION)
        start = SystemClock.uptimeMillis()
        compose.runOnIdle { dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_DOWN, start) }
        compose.waitUntil(3_800) { browser.state.value.first.selectedIds.size == 3 }
        compose.runOnIdle {
            assertTrue(SystemClock.uptimeMillis() >= start + 2_500)
            dispatchKey(KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.ACTION_UP, start)
            assertEquals(3, browser.state.value.first.selectedIds.size)
        }
    }

    @Test
    fun gamepadKeepsEachContextRowFullyVisibleInAShortBrowserWindow() {
        showBrowser(windowHeight = 250.dp)
        press(KeyEvent.KEYCODE_BUTTON_Y)
        openContext()
        val commands = ContextMenuState(ContextSubject.Selection(1)).commands
        val initial = compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag("file-context-commands")
        val last = commands.last()
        assertTrue(compose.onAllNodesWithTag("context-row-${last.name}").fetchSemanticsNodes().isEmpty())

        fun assertFullyVisible(command: ContextCommand) {
            val tag = "context-row-${command.name}"
            val row = compose.onNodeWithTag(tag)
            compose.waitUntil(4_000) {
                if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) false
                else {
                    val bounds = row.getUnclippedBoundsInRoot()
                    val visible = viewport.getUnclippedBoundsInRoot()
                    bounds.top >= visible.top - 1.dp && bounds.bottom <= visible.bottom + 1.dp
                }
            }
            row.assertIsSelected()
            val bounds = compose.onNodeWithTag("file-context-menu").getUnclippedBoundsInRoot()
            assertEquals(initial.bottom - initial.top, bounds.bottom - bounds.top)
        }

        for (command in commands.drop(1)) {
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            assertFullyVisible(command)
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFullyVisible(commands.first())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertFullyVisible(last)

        viewport.performTouchInput { swipeDown() }
        compose.waitUntil(4_000) {
            val rows = compose.onAllNodesWithTag("context-row-${last.name}").fetchSemanticsNodes()
            rows.isEmpty() || compose.onNodeWithTag("context-row-${last.name}").getUnclippedBoundsInRoot().bottom >
                viewport.getUnclippedBoundsInRoot().bottom
        }
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertFullyVisible(commands[commands.lastIndex - 1])
    }

    private fun showBrowser(
        practice: BrowserPracticeMode? = null,
        sameDirectory: Boolean = false,
        windowHeight: Dp? = null,
        populate: () -> Unit = {}
    ) {
        val activity = compose.activity
        val context = activity.applicationContext
        fixture = Files.createTempDirectory(context.filesDir.toPath(), "operation-test-").toFile()
        check(source.parentFile!!.mkdir())
        check(destination.parentFile!!.mkdir())
        source.writeText("synthetic")
        populate()
        val first = BrowserLocation.Private(listOf(fixture.name, "source"))
        val second = if (sameDirectory) first else BrowserLocation.Private(listOf(fixture.name, "destination"))
        val sourceCursor = "file:${source.canonicalPath}"
        compose.setContent {
            val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
            val files = remember { FileSystemService(context) }
            val model = remember {
                BrowserViewModel(
                    readDirectory = { files.listPrivateDirectory((it as BrowserLocation.Private).segments) },
                    discoverVolumes = { emptyList() },
                    checkAccess = { SharedAccessStatus.LEGACY_UNAVAILABLE },
                    hasSafAccess = { false },
                    testScope = scope
                )
            }
            val input = remember { AndroidInputAdapter(context) }
            DisposableEffect(input) {
                input.install(activity.window)
                if (practice != null) input.startPractice(null)
                onDispose {
                    input.dispose()
                    scope.cancel()
                }
            }
            LaunchedEffect(model) {
                browser = model
                model.navigate(PanelId.FIRST, first)
                model.setCursor(PanelId.FIRST, sourceCursor)
                model.state.first { it.first.location == first && it.first.status == ReadStatus.READY }
                model.navigate(PanelId.SECOND, second)
            }
            val modifier = if (windowHeight == null) Modifier else Modifier.height(windowHeight)
            MaterialTheme { FileManagerScreen(model, modifier = modifier, input = input, onExit = {}, practiceMode = practice) }
        }
        waitForText(source.name)
        // A quick operation only needs the hidden panel's destination, not a loaded listing.
        compose.waitUntil(8_000) {
            val panel = browser.state.value.second
            panel.location == second && (sameDirectory || panel.status == ReadStatus.READY)
        }
    }

    private fun openContext() = press(KeyEvent.KEYCODE_BUTTON_X)

    private fun openDestinationItem() {
        waitForText(destination.name)
        compose.onNodeWithText(destination.name).performTouchInput { longClick() }
    }

    private fun choose(command: ContextCommand) {
        val text = compose.activity.getString(command.label)
        compose.onNodeWithTag("file-context-commands").performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performClick()
    }

    private fun awaitSuccess(count: Int = 1) {
        val text = "Успешно: $count из $count"
        compose.waitUntil(8_000) { browser.operations.notice != null }
        val result = compose.runOnIdle { requireNotNull(browser.operations.notice) }
        assertEquals(result.lines.joinToString("\n"), text, result.lines.first())
        waitForText(text)
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun press(code: Int, heldRepeat: Boolean = false) {
        compose.runOnIdle {
            val now = SystemClock.uptimeMillis()
            assertTrue("Gamepad key ${KeyEvent.keyCodeToString(code)} was not routed", dispatchKey(code, KeyEvent.ACTION_DOWN, now))
            if (heldRepeat) assertTrue(dispatchKey(code, KeyEvent.ACTION_DOWN, now, repeat = 1))
            dispatchKey(code, KeyEvent.ACTION_UP, now)
        }
    }

    private fun dispatchKey(code: Int, action: Int, start: Long, repeat: Int = 0): Boolean =
        compose.activity.window.callback.dispatchKeyEvent(
            KeyEvent(start, SystemClock.uptimeMillis(), action, code, repeat, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_GAMEPAD)
        )
}
