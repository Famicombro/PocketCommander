package com.famicombro.pocketcommander.ui

import android.view.KeyEvent
import android.view.MotionEvent
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.input.BackKeyPair
import com.famicombro.pocketcommander.input.ControllerProfile
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputBinding
import com.famicombro.pocketcommander.input.InputLayout
import com.famicombro.pocketcommander.input.InputPress
import com.famicombro.pocketcommander.input.InputRouter
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class BrowserControlsTest {
    @Test
    fun pageRepeatKeepsOneRequestPerDirection() {
        val first = PageCursorTarget(12, 1)
        val next = PageCursorTarget(24, 1)
        assertNotEquals(first.scrollRequest(0), next.scrollRequest(0))
        assertEquals(first.scrollRequest(1), next.scrollRequest(1))
        assertNotEquals(first.scrollRequest(1), PageCursorTarget(12, -1).scrollRequest(-1))
        assertEquals(PageScrollRequest(1, 24), next.scrollRequest(-1))
        assertTrue(first.scrollRequest(1).accepts(next))
        assertFalse(first.scrollRequest(0).accepts(next))
        assertFalse(first.scrollRequest(1).accepts(PageCursorTarget(12, -1)))
        assertFalse(first.scrollRequest(0).accepts(PageCursorTarget(12, -1)))
    }

    @Test
    fun pageRepeatUsesViewportAndElapsedTimeAndStopsAtTarget() {
        assertEquals(100f, pageRepeatStep(600, 0.015f, 500f), 0.01f)
        assertEquals(50f, pageRepeatStep(600, 0.0075f, 500f), 0.01f)
        assertEquals(12f, pageRepeatStep(600, 0.015f, 12f), 0.01f)
    }

    @Test
    fun dangerousFileConfirmationsStartOnCancelAndBackIgnoresTheCursor() {
        val source = com.famicombro.pocketcommander.filesystem.OperationSource(
            BrowserLocation.Private(), FileItem(LocalResource("test", "test", false, null, null, null))
        )
        val operations = BrowserOperations()
        operations.confirm(listOf(source))
        operations.updateFocusContext()
        assertFalse(operations.confirmFocused)
        handleConfirmationAction(InputAction.MOVE_UP, operations.confirmFocused, { operations.confirmFocused = it },
            { fail("Unexpected confirmation") }, operations::close)
        assertTrue(operations.confirmFocused)
        handleConfirmationAction(InputAction.BACK, operations.confirmFocused, { operations.confirmFocused = it },
            { fail("Unexpected confirmation") }, operations::close)
        assertNull(operations.dialog)
        operations.requestApkInstall(source, allowed = false)
        operations.updateFocusContext()
        assertFalse(operations.confirmFocused)
    }
    @Test
    fun confirmationUsesTheCurrentButtonsAndDefaultsToCancel() {
        val profile = ControllerProfile("controller", 1, 2)
        val a = InputBinding(1, KeyEvent.KEYCODE_BUTTON_A)
        val b = InputBinding(1, KeyEvent.KEYCODE_BUTTON_B)
        val standard = InputLayout()
        val swapped = standard.assign(profile, InputAction.OPEN, b).assign(profile, InputAction.BACK, a)
        assertEquals("Отмена (B)", confirmationButtonLabel("Отмена", standard.bindingFor(profile, false, InputAction.BACK)))
        assertEquals("Отмена (A)", confirmationButtonLabel("Отмена", swapped.bindingFor(profile, false, InputAction.BACK)))
        assertEquals("Отмена (↓)", confirmationButtonLabel("Отмена", InputBinding(1, axis = MotionEvent.AXIS_HAT_Y, direction = 1)))

        var focused = false
        val calls = mutableListOf<String>()
        val router = InputRouter(standard) { action ->
            handleConfirmationAction(action, focused, { focused = it }, { calls += "confirm" }, { calls += "cancel" })
            true
        }
        fun press(binding: InputBinding, at: Long) {
            val press = InputPress(1, profile, binding)
            router.handle(press, true, 0, at)
            router.handle(press, true, 1, at + 1)
            router.handle(press, false, 0, at + 2)
        }
        press(a, 0)
        press(b, 10)
        press(InputBinding(1, KeyEvent.KEYCODE_DPAD_UP), 20)
        press(a, 30)
        router.layout = swapped
        press(a, 40)
        press(b, 50)
        assertEquals(listOf("cancel", "cancel", "confirm", "cancel", "confirm"), calls)
    }
    @Test
    fun cursorActionWaitsUntilTheLogicalTargetIsPresented() {
        assertFalse(cursorAcceptsAction("file:target", "file:previous"))
        assertFalse(cursorAcceptsAction("file:target", null))
        assertTrue(cursorAcceptsAction("file:target", "file:target"))
        assertTrue(cursorAcceptsAction(null, null))
    }
    @Test
    fun cursorKeepsItsVisibleHighlightUntilTheTargetIsLaidOut() {
        assertEquals("old", cursorHighlight("next", "old", requestedFits = false, previousVisible = true))
        assertEquals("next", cursorHighlight("next", "old", requestedFits = true, previousVisible = true))
        assertEquals("next", cursorHighlight("next", "old", requestedFits = false, previousVisible = false))
        assertNull(cursorHighlight(null, "old", requestedFits = false, previousVisible = true))
    }

    @Test
    fun cursorSlidesBetweenVisibleRowsButSnapsAcrossCyclicEnds() {
        assertTrue(cursorSlidesBetween(1, 2, 7))
        assertTrue(cursorSlidesBetween(2, 1, 7))
        assertFalse(cursorSlidesBetween(0, 6, 7))
        assertFalse(cursorSlidesBetween(6, 0, 7))
        assertFalse(cursorSlidesBetween(-1, 2, 7))
    }

    @Test
    fun repeatedScrollingKeepsPaceAcrossFramesAndCapsLateFrames() {
        val pace = CursorScrollPace(speed = 1_050f)
        pace.elapsed(1_000_000_000L)
        val frame = pace.elapsed(1_010_000_000L)
        assertEquals(5f, pace.displacement(45, 1, frame, 45), 0.001f)
        assertEquals(5f, pace.displacement(90, 1, frame, 85), 0.001f)
        assertEquals(2f, pace.displacement(2, 1, frame, 45), 0.001f)
        val late = pace.elapsed(1_510_000_000L)
        assertEquals(1f / 45, late, 0.001f)
        assertEquals(-5f, pace.displacement(-45, -1, frame, 45), 0.001f)
        assertEquals(-10.5f, pace.displacement(-40, 0, frame, 45), 0.001f)
    }

    @Test
    fun pagingAlignsTheFileRowAtTheRequestedEdgeIgnoringItsGroupHeader() {
        assertEquals(25, pageEdgeAdjustment(155, 70, 45, 0, 200, 1))
        assertEquals(-10, pageEdgeAdjustment(-35, 70, 45, 0, 200, -1))
        assertEquals(0, pageEdgeAdjustment(130, 70, 45, 0, 200, 1))
        assertEquals(0, pageEdgeAdjustment(-25, 70, 45, 0, 200, -1))
        assertEquals(0, pageEdgeAdjustment(0, 45, 45, 0, 200, -1))
    }

    @Test
    fun adjacentCursorEstimatesUseOnlyTheNearestViewportEdge() {
        assertEquals(48, adjacentCursorOffset(6, 5, 192, 48, 0, 0, 240))
        assertEquals(-48, adjacentCursorOffset(4, 5, 0, 48, 0, 0, 240))
        assertEquals(30, adjacentCursorOffset(6, 5, 170, 48, 4, 0, 240))
        assertNull(adjacentCursorOffset(50_000, 5, 192, 48, 0, 0, 240))
    }

    @Test
    fun cursorScrollFitsBothEdgesAndHandlesLargeRows() {
        assertEquals(-8, cursorScrollAdjustment(-8, 48, 0, 240))
        assertEquals(20, cursorScrollAdjustment(212, 48, 0, 240))
        assertEquals(0, cursorScrollAdjustment(192, 48, 0, 240))
        assertEquals(0, cursorScrollAdjustment(-8, 300, 0, 240))
        assertEquals(20, cursorScrollAdjustment(20, 300, 0, 240))
        assertEquals(0, cursorArrivalOffset(above = true, viewportSize = 240, estimatedRowSize = 48))
        assertEquals(-192, cursorArrivalOffset(above = false, viewportSize = 240, estimatedRowSize = 48))
        assertEquals(0, cursorArrivalOffset(above = false, viewportSize = 240, estimatedRowSize = 300))
    }

    @Test
    fun rapidMovementTransfersHighlightToTheLatestTargetInLargeLists() {
        for (size in listOf(10_000, 50_000)) {
            for (direction in listOf(-1, 1)) {
                var previous = if (direction > 0) 4 else size - 5
                repeat(100) {
                    val intermediate = requireNotNull(nextCursorIndex(previous, direction, size))
                    val latest = requireNotNull(nextCursorIndex(intermediate, direction, size))
                    assertEquals("$previous", cursorHighlight("$intermediate", "$previous", false, true))
                    assertEquals("$previous", cursorHighlight("$latest", "$previous", false, true))
                    assertEquals("$latest", cursorHighlight("$latest", "$previous", true, false))
                    previous = latest
                }
            }
        }
    }
    @Test
    fun largeListsReuseIndexedRowsWhenCursorOrSelectionChanges() {
        val cache = PanelEntriesCache()
        val id = PanelId.FIRST
        for (size in listOf(10_000, 50_000)) {
            val files = List(size) { index ->
                val name = "test-$index"
                FileItem(LocalResource(name, name, false, null, 1, null))
            }
            val location = BrowserLocation.Private(listOf("test"))
            val panel = PanelState(visit = BrowserVisit(location), files = files, status = ReadStatus.READY)
            val state = BrowserState(first = panel)
            val rows = cache.read(id, state)
            val opposite = cache.read(PanelId.SECOND, state)
            assertEquals(size + 1, rows.size)
            assertEquals(size, rows.cursorIndex("file:test-${size - 1}"))
            assertEquals(-1, rows.cursorIndex("file:missing"))
            var cursor = rows.cursorIndex("file:test-0")
            repeat(400) {
                val cursorId = rows[cursor].id
                val changed = state.withPanel(id, panel.copy(cursorId = cursorId, selectedIds = setOf("test-0")))
                assertSame(rows, cache.read(id, changed))
                assertSame(opposite, cache.read(PanelId.SECOND, changed))
                cursor = requireNotNull(nextCursorIndex(rows.cursorIndex(cursorId), 1, rows.size))
            }
            val sorted = cache.read(id, state.withPanel(id, panel.copy(files = files.reversed())))
            assertEquals(1, sorted.cursorIndex("file:test-${size - 1}"))
        }
    }

    @Test
    fun directoryRowsIgnoreVolumeAndHomeChangesButFollowListingAndAccess() {
        val id = PanelId.FIRST
        val cache = PanelEntriesCache()
        val location = BrowserLocation.Private(listOf("test"))
        fun listing(name: String): PreparedPanelFiles = PreparedPanelFiles.build(
            listOf(FileItem(LocalResource(name, name, false, null, 1, null))), location, true)
        val old = listing("old")
        val panel = PanelState(visit = BrowserVisit(location), status = ReadStatus.READY, files = old.files, prepared = old)
        val state = BrowserState(first = panel)
        assertSame(old.rows, cache.read(id, state.copy(volumeStatus = ReadStatus.NO_ACCESS)))
        assertSame(old.rows, cache.read(id, state.withPanel(id, panel.copy(cursorId = "file:old", selectedIds = setOf("old")))))
        val refreshed = listing("new")
        val updated = state.withPanel(id, panel.copy(files = refreshed.files, prepared = refreshed))
        assertNull(panel.copy(visit = BrowserVisit(BrowserLocation.Private(listOf("other")))).preparedRows())
        assertSame(refreshed.rows, cache.read(id, updated))
        assertNull(cache.read(id, updated).fileById("old"))
        assertNull(cache.read(id, updated.withPanel(id, updated.first.copy(status = ReadStatus.UNAVAILABLE))).fileById("new"))
    }

    @Test
    fun touchScrollReanchorsOnlyWhenItDidNotRaceWithCursorMovement() {
        assertEquals("file:b", cursorAfterTouchScroll("file:a", "file:a", "file:b", cursorVisible = false))
        assertNull(cursorAfterTouchScroll("file:a", "file:z", "file:b", cursorVisible = false))
        assertNull(cursorAfterTouchScroll("file:c", "file:c", "file:b", cursorVisible = true))
        assertNull(cursorAfterTouchScroll("file:a", "file:a", null, cursorVisible = false))
    }
    @Test
    fun toolbarFocusIsSeparateFromMenusAndMovementWraps() {
        assertEquals(BrowserCommand.FOCUS_TOOLBAR, browserCommand(InputAction.FOCUS_TOOLBAR, menuOpen = false))
        assertEquals(BrowserCommand.NONE, browserCommand(InputAction.FOCUS_TOOLBAR, menuOpen = true))
        assertEquals(BrowserCommand.MENU, browserCommand(InputAction.OPEN_APP_MENU, menuOpen = false))
        val expected = listOf(ToolbarItem.HOME, ToolbarItem.FAVORITES, ToolbarItem.SEARCH, ToolbarItem.DISPLAY, ToolbarItem.SETTINGS)
        assertEquals(expected, toolbarNavigationItems)
        for ((index, item) in expected.withIndex()) {
            assertEquals(expected[(index + 1) % expected.size], item.move(1))
            assertEquals(expected[Math.floorMod(index - 1, expected.size)], item.move(-1))
            assertEquals(item, toggleToolbarItem(null, item, toolbarNavigationItems))
        }
        for (invalid in listOf(ToolbarItem.FIRST, ToolbarItem.SECOND)) {
            assertEquals(ToolbarItem.HOME, toggleToolbarItem(null, invalid, toolbarNavigationItems))
            assertEquals(ToolbarItem.HOME, invalid.move(1))
            assertEquals(ToolbarItem.HOME, invalid.move(-1))
        }
        val picker = folderToolbarItems
        assertEquals(ToolbarItem.DISPLAY, ToolbarItem.FAVORITES.move(1, picker))
        assertNull(toggleToolbarItem(ToolbarItem.DISPLAY, ToolbarItem.DISPLAY, toolbarNavigationItems))
        assertEquals(ToolbarItem.DISPLAY, toggleToolbarItem(null, ToolbarItem.DISPLAY, toolbarNavigationItems))
        assertEquals(ToolbarItem.HOME, toggleToolbarItem(null, ToolbarItem.SEARCH, picker))
    }
    private val first = PanelId.FIRST
    private val second = PanelId.SECOND

    private fun directory(name: String) = FileItem(LocalResource(name, name, true, null, null, null))

    @Test
    fun distinctButtonsAreConsumedAndSelectDoesNotOpen() {
        val actions = mutableListOf<BrowserCommand>()
        val router = InputRouter(InputLayout()) {
            actions.add(browserCommand(it, menuOpen = false))
            true
        }
        val controller = ControllerProfile("Retroid", 8226, 12289)
        val keys = listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y)
        for ((i, key) in keys.withIndex()) {
            val press = InputPress(1, controller, InputBinding(0x501, key, 304 + i))
            assertTrue(router.handle(press, true, 0, i * 100L).consumed)
            assertTrue(router.handle(press, true, 1, i * 100L + 10).consumed)
            assertTrue(router.handle(press, false, 0, i * 100L + 20).consumed)
        }
        assertEquals(
            listOf(BrowserCommand.OPEN, BrowserCommand.HISTORY, BrowserCommand.CONTEXT_MENU, BrowserCommand.SELECT),
            actions
        )
    }

    @Test
    fun onlyAConfirmedHardwareBackAliasIsConsumed() {
        val pair = BackKeyPair()
        pair.remember(BackKeyPair.HardwareKey(8, 305, 100))
        assertFalse(pair.consume(BackKeyPair.HardwareKey(8, 158, 110), true))
        assertFalse(pair.consume(BackKeyPair.HardwareKey(2, 305, 110), true))
        assertTrue(pair.consume(BackKeyPair.HardwareKey(8, 305, 110), true))
        assertTrue(pair.consume(BackKeyPair.HardwareKey(8, 305, 400), false))
        assertFalse(pair.consume(BackKeyPair.HardwareKey(8, 305, 500), true))
    }

    @Test
    fun aRemappedTriggerWithDigitalAndAnalogEventsRunsOnce() {
        val profile = ControllerProfile("Retroid", 8226, 12289)
        val digital = InputBinding(0x501, KeyEvent.KEYCODE_BUTTON_R2, 313)
        val analog = InputBinding(0x1000010, axis = MotionEvent.AXIS_RTRIGGER, direction = 1)
        val actions = mutableListOf<InputAction>()
        val layout = InputLayout().assign(profile, InputAction.SELECT, analog)
        val router = InputRouter(layout) { actions.add(it) }
        val press = InputPress(4, profile, digital)
        assertTrue(router.handle(press, true, 0, 0).consumed)
        assertTrue(router.handle(press.copy(binding = analog), true, 0, 2).consumed)
        assertTrue(router.handle(press, false, 0, 4).consumed)
        assertTrue(router.handle(press.copy(binding = analog), false, 0, 6).consumed)
        assertEquals(listOf(InputAction.SELECT), actions)
    }

    @Test
    fun pagesClampAndMenuRoutesOnlyMenuCommands() {
        assertEquals(9, nextCursorIndex(7, 4, 10))
        assertEquals(0, nextCursorIndex(3, -6, 10))
        assertNull(nextCursorIndex(0, 5, 0))
        assertEquals(BrowserCommand.MENU_DOWN, browserCommand(InputAction.PAGE_DOWN, menuOpen = true))
        assertEquals(BrowserCommand.MENU_OPEN, browserCommand(InputAction.OPEN, menuOpen = true))
        assertEquals(BrowserCommand.MENU_CLOSE, browserCommand(InputAction.BACK, menuOpen = true))
        assertEquals(BrowserCommand.NONE, browserCommand(InputAction.SELECT, menuOpen = true))
        assertEquals(BrowserCommand.NONE, browserCommand(InputAction.PANEL_TWO, menuOpen = true))
    }

    @Test
    fun twoPanelsKeepTheirOwnCursorAndSelectionAndRefreshPrunesMissingEntries() = runBlocking {
        var items = listOf(directory("one"), directory("two"))
        val browser = BrowserViewModel(
            readDirectory = { Result.success(items) },
            discoverVolumes = { emptyList() },
            checkAccess = { SharedAccessStatus.PERMISSION_REQUIRED },
            hasSafAccess = { true },
            testScope = this
        )
        browser.navigate(first, BrowserLocation.Private())
        browser.navigate(second, BrowserLocation.Private())
        yield()
        val entry = PanelEntry.File(items[1])
        browser.setCursor(first, entry.id)
        browser.toggleSelection(first, entry)
        browser.toggleSelection(first, PanelEntry.Parent)
        browser.setCursor(second, PanelEntry.File(items[0]).id)
        assertEquals(setOf("two"), browser.state.value.first.selectedIds)
        assertEquals(emptySet<String>(), browser.state.value.second.selectedIds)
        assertEquals("file:two", browser.state.value.first.cursorId)
        assertEquals("file:one", browser.state.value.second.cursorId)

        items = items.take(1)
        browser.refresh(first)
        yield()
        assertTrue(browser.state.value.first.selectedIds.isEmpty())
        assertEquals("file:one", browser.state.value.second.cursorId)
    }

    @Test
    fun cursorReturnsWhenOpeningAVisitedDirectoryAgain() {
        val root = BrowserLocation.Private()
        val child = BrowserLocation.Private(listOf("folder"))
        val start = PanelState(visit = BrowserVisit(root), cursorId = "file:folder")
        val entered = start.navigate(child).copy(cursorId = "file:saved")
        val back = entered.goBack()!!
        assertEquals("file:folder", back.cursorId)
        assertEquals("file:saved", back.navigate(child).cursorId)
        assertNull(back.goBack())
    }
}
