package com.famicombro.pocketcommander.ui

import android.view.KeyEvent
import com.famicombro.pocketcommander.input.ControllerProfile
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputBinding
import com.famicombro.pocketcommander.input.InputLayout
import com.famicombro.pocketcommander.input.InputPress
import com.famicombro.pocketcommander.input.InputRouter
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.model.LocalResource
import org.junit.Assert.*
import org.junit.Test

class BrowserContextMenuTest {
    private val first = FileItem(LocalResource("one", "One", false, null, null, null))
    private val second = FileItem(LocalResource("two", "Two", true, null, null, null))
    private val position = ListPosition("file:one", 12)
    private val panel = PanelState(
        visit = BrowserVisit(BrowserLocation.Private(), position),
        files = listOf(first, second),
        status = ReadStatus.READY,
        cursorId = "file:one"
    )

    @Test
    fun derivesContextFromCursorSelectionAndServiceRows() {
        assertEquals(ContextSubject.Item("One"), ContextSubject.from(panel, PanelEntry.File(first)))
        val selected = panel.copy(selectedIds = setOf("one", "two"))
        assertEquals(ContextSubject.Selection(2), ContextSubject.from(selected, PanelEntry.File(first)))
        assertEquals(ContextSubject.Directory, ContextSubject.from(panel, PanelEntry.Parent))
        assertEquals(ContextSubject.Directory, ContextSubject.from(panel.copy(files = emptyList()), null))
        assertEquals(ContextSubject.Volumes, ContextSubject.from(
            panel.copy(visit = BrowserVisit(BrowserLocation.Volumes)), null
        ))
    }

    @Test
    fun navigationClampsAndBackDismissesWithoutPreview() {
        val menu = ContextMenuState(ContextSubject.Directory)
        assertEquals(menu, menu.handle(InputAction.MOVE_UP).menu)
        val moved = menu.handle(InputAction.MOVE_DOWN).menu!!
        assertEquals(1, moved.index)
        val last = menu.copy(index = ContextCommand.entries.lastIndex)
        assertEquals(last, last.handle(InputAction.MOVE_DOWN).menu)
        assertEquals(ContextMenuResult(null), moved.handle(InputAction.BACK))
    }

    @Test
    fun backgroundActionsAreIgnoredAndEveryCommandOnlyCreatesAPreview() {
        val menu = ContextMenuState(ContextSubject.Selection(2))
        for (blocked in listOf(
            InputAction.SELECT, InputAction.PANEL_ONE, InputAction.PANEL_TWO,
            InputAction.OPEN_APP_MENU, InputAction.CONTEXT_MENU, InputAction.PAGE_DOWN
        )) {
            assertEquals(ContextMenuResult(menu), menu.handle(blocked))
        }
        for (command in ContextCommand.entries) {
            assertEquals(ContextMenuResult(null, ContextPreview(command, menu.subject)), menu.choose(command))
        }
    }

    @Test
    fun remappedActionOpensMenuAndHeldConfirmDoesNotReachBrowser() {
        val profile = ControllerProfile("test controller", 1, 2)
        val custom = InputBinding(0x501, KeyEvent.KEYCODE_BUTTON_SELECT, 314)
        val layout = InputLayout().assign(profile, InputAction.CONTEXT_MENU, custom)
        val selected = panel.copy(selectedIds = setOf("one", "two"))
        val browser = BrowserState(first = selected, second = panel.copy(cursorId = "file:two"))
        var menu: ContextMenuState? = null
        val previews = mutableListOf<ContextPreview>()
        val routed = mutableListOf<BrowserCommand>()
        val router = InputRouter(layout) { action ->
            val current = menu
            if (current != null) {
                val result = current.handle(action)
                menu = result.menu
                result.preview?.let(previews::add)
            } else {
                val command = browserCommand(action, menuOpen = false)
                routed.add(command)
                if (command == BrowserCommand.CONTEXT_MENU) {
                    menu = ContextMenuState(ContextSubject.from(browser.first, PanelEntry.File(first)))
                }
            }
            true
        }

        val open = InputPress(4, profile, custom)
        val confirm = InputPress(4, profile, InputBinding(0x501, KeyEvent.KEYCODE_BUTTON_A, 304))
        val switch = InputPress(4, profile, InputBinding(0x501, KeyEvent.KEYCODE_BUTTON_R1, 311))
        assertTrue(router.handle(open, true, 0, 0).consumed)
        router.handle(open, false, 0, 1)
        assertEquals(ContextSubject.Selection(2), menu?.subject)
        router.handle(switch, true, 0, 2)
        router.handle(switch, false, 0, 3)
        assertTrue(router.handle(confirm, true, 0, 4).consumed)
        assertTrue(router.handle(confirm, true, 1, 500).consumed)
        router.repeat(700)
        assertTrue(router.handle(confirm, false, 0, 800).consumed)
        assertEquals(listOf(ContextPreview(ContextCommand.COPY, ContextSubject.Selection(2))), previews)
        assertEquals(listOf(BrowserCommand.CONTEXT_MENU), routed)
        assertNull(menu)
        assertEquals(first.resource.id, browser.first.cursorId?.removePrefix("file:"))
        assertEquals(position, browser.first.visit?.position)
        assertEquals(setOf("one", "two"), browser.first.selectedIds)
        assertEquals("file:two", browser.second.cursorId)
    }
}
