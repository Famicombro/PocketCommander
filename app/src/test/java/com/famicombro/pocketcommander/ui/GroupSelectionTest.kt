package com.famicombro.pocketcommander.ui

import android.view.KeyEvent
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.input.ControllerProfile
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputBinding
import com.famicombro.pocketcommander.input.InputLayout
import com.famicombro.pocketcommander.input.InputPress
import com.famicombro.pocketcommander.input.InputRouter
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class GroupSelectionTest {
    private val first = PanelId.FIRST
    private val second = PanelId.SECOND
    private val profile = ControllerProfile("controller", 1, 2)
    private val files = ('a'..'e').map { char ->
        val name = char.toString()
        PanelEntry.File(FileItem(LocalResource(name, name, true, null, null, null)))
    }
    private val rows = listOf(PanelEntry.Parent) + files

    private suspend fun browser(scope: CoroutineScope): BrowserViewModel {
        val browser = BrowserViewModel(
            readDirectory = { Result.success(files.map { it.item }) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = scope
        )
        browser.navigate(first, BrowserLocation.Private(listOf("one")))
        browser.navigate(second, BrowserLocation.Private(listOf("two")))
        yield()
        return browser
    }

    private fun BrowserViewModel.selectAt(index: Int) {
        setCursor(first, rows[index].id)
        beginSelectionHold(first, rows[index])
    }

    private fun BrowserViewModel.selected(panel: PanelId = first) = state.value.panel(panel).selectedIds

    @Test
    fun shortPressSelectsThenDeselectsAndTouchUsesSameState() = runBlocking {
        val browser = browser(this)
        browser.selectAt(1)
        browser.endSelectionHold()
        assertEquals(setOf("a"), browser.selected())
        browser.selectAt(1)
        browser.endSelectionHold()
        assertTrue(browser.selected().isEmpty())
        browser.toggleSelection(first, files[0])
        browser.toggleSelection(first, files[1])
        assertEquals(setOf("a", "b"), browser.selected())
    }

    @Test
    fun holdMovesUpDownAndRevisitingDoesNotToggle() = runBlocking {
        val browser = browser(this)
        browser.selectAt(3)
        browser.moveCursor(rows, 1)
        browser.moveCursor(rows, -1)
        browser.moveCursor(rows, -1)
        assertEquals(setOf("b", "c", "d"), browser.selected())
        browser.endSelectionHold()
        browser.moveCursor(rows, -1)
        assertEquals(setOf("b", "c", "d"), browser.selected())
    }

    @Test
    fun pageSelectionFillsEveryRowThenGroupDeselectUsesFixedMode() = runBlocking {
        val browser = browser(this)
        browser.selectAt(1)
        browser.moveCursor(rows, 4)
        browser.endSelectionHold()
        assertEquals(setOf("a", "b", "c", "d", "e"), browser.selected())
        browser.selectAt(4)
        browser.moveCursor(rows, -4)
        browser.moveCursor(rows, 2)
        assertEquals(setOf("e"), browser.selected())
    }

    @Test
    fun preparedTargetsAndLargeSelectionSnapshotSurviveFurtherEdits() = runBlocking {
        val browser = browser(this)
        browser.selectAt(1)
        browser.moveCursor(rows, 2)
        val snapshot = browser.state.value.panel(first)
        val buffer = FileBuffer(contextTargets(snapshot, rows[3]), move = false)
        browser.moveCursor(rows, 2)
        browser.endSelectionHold()
        browser.selectAt(3)
        browser.moveCursor(rows, -2)
        assertEquals(setOf("d", "e"), browser.selected())
        assertEquals(setOf("a", "b", "c"), snapshot.selectedIds)
        assertEquals(listOf("a", "b", "c"), buffer.items.map { it.item.resource.id })

        val editor = SelectionEditor()
        val initial = (0 until 50_000).mapTo(hashSetOf(), Int::toString)
        val next = editor.set(initial, "49999", false)
        assertSame(next, editor.set(next, "49999", false))
        val restored = editor.set(next, "49999", true)
        assertEquals(50_000, restored.size)
        assertFalse("49999" in next)
    }

    @Test
    fun serviceRowsStayUnselectedAndPanelSwitchStopsAnActiveHold() = runBlocking {
        val browser = browser(this)
        browser.selectAt(0)
        assertTrue(browser.selected().isEmpty())
        browser.moveCursor(rows, 2)
        assertEquals(setOf("a", "b"), browser.selected())
        browser.activate(second)
        browser.moveCursor(rows, 1)
        assertTrue(browser.selected(second).isEmpty())
        browser.activate(first)
        browser.moveCursor(rows, 2)
        assertEquals(setOf("a", "b"), browser.selected())
    }

    @Test
    fun folderChangeAndExplicitContextResetDoNotKeepASelectionHold() = runBlocking {
        val browser = browser(this)
        browser.selectAt(1)
        browser.endSelectionHold()
        browser.moveCursor(rows, 1)
        assertEquals(setOf("a"), browser.selected())
        browser.selectAt(2)
        browser.navigate(first, BrowserLocation.Private(listOf("one", "child")))
        yield()
        browser.moveCursor(rows, 2)
        assertTrue(browser.selected().isEmpty())
    }

    @Test
    fun remappedSelectUsesLogicalLifetimeAndDeviceResetStopsSelection() = runBlocking {
        val browser = browser(this)
        val custom = InputBinding(0x501, key = KeyEvent.KEYCODE_BUTTON_R2, scan = 313)
        val direction = InputBinding(0x501, key = KeyEvent.KEYCODE_DPAD_DOWN, scan = 1)
        val selectPress = InputPress(4, profile, custom)
        val downPress = InputPress(4, profile, direction)
        browser.setCursor(first, rows[1].id)
        val router = InputRouter(InputLayout().assign(profile, InputAction.SELECT, custom)) { action ->
            when (action) {
                InputAction.SELECT -> browser.beginSelectionHold(
                    first, rows.firstOrNull { it.id == browser.state.value.first.cursorId }
                )
                InputAction.MOVE_DOWN -> browser.moveCursor(rows, 1)
                else -> Unit
            }
            true
        }
        router.onActionReleased = { if (it == InputAction.SELECT) browser.endSelectionHold() }

        assertTrue(router.handle(selectPress, true, 0, 0).consumed)
        router.handle(selectPress, true, 1, 10)
        router.handle(downPress, true, 0, 15)
        router.repeat(370)
        assertEquals(setOf("a", "b", "c"), browser.selected())
        assertTrue(router.handle(selectPress, false, 0, 375).consumed)
        router.repeat(470)
        assertEquals(setOf("a", "b", "c"), browser.selected())
        router.handle(downPress, false, 0, 480)

        router.handle(selectPress, true, 0, 600)
        assertEquals(setOf("a", "b", "c", "d"), browser.selected())
        router.reset(4)
        browser.moveCursor(rows, 1)
        assertEquals(setOf("a", "b", "c", "d"), browser.selected())
    }
}
