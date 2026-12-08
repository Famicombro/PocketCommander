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
import com.famicombro.pocketcommander.filesystem.OperationSource
import org.junit.Assert.*
import org.junit.Test

class BrowserContextMenuTest {
    @Test
    fun allContextCommandsHaveIconsWithoutChangingCyclicNavigation() {
        assertTrue(ContextCommand.entries.all { it.icon != 0 })
        val menu = ContextMenuState(ContextSubject.Item("sample.zip"),
            archiveActions = listOf(ContextCommand.ZIP_OPEN, ContextCommand.ZIP_HERE))
        val submenu = menu.copy(archiveSubmenu = true)
        val last = requireNotNull(submenu.handle(InputAction.MOVE_UP).menu)
        assertEquals(ContextCommand.ZIP_HERE, last.commands[last.index])
        assertEquals(submenu, last.handle(InputAction.MOVE_DOWN).menu)
    }

    @Test
    fun archiveSubmenuReturnsToParentAndKeepsTheVirtualDirectoryReadOnly() {
        val menu = ContextMenuState(
            ContextSubject.Item("save"), insideArchive = true,
            archiveActions = listOf(ContextCommand.ZIP_SELECTED, ContextCommand.ZIP_ALL)
        )
        assertTrue(menu.available(ContextCommand.ARCHIVER))
        assertTrue(menu.available(ContextCommand.PROPERTIES))
        assertFalse(menu.available(ContextCommand.PASTE))
        assertFalse(menu.available(ContextCommand.DELETE))
        val submenu = menu.copy(archiveSubmenu = true)
        assertEquals(listOf(ContextCommand.ZIP_SELECTED, ContextCommand.ZIP_ALL), submenu.commands)
        assertFalse(submenu.available(ContextCommand.CREATE_FOLDER))
        val back = requireNotNull(submenu.handle(InputAction.BACK).menu)
        assertEquals(ContextCommand.ARCHIVER, back.commands[back.index])
    }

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
    fun navigationWrapsAndBackDismissesWithoutDispatch() {
        val menu = ContextMenuState(ContextSubject.Directory)
        val last = menu.copy(index = menu.commands.lastIndex)
        assertEquals(last, menu.handle(InputAction.MOVE_UP).menu)
        val moved = menu.handle(InputAction.MOVE_DOWN).menu!!
        assertEquals(1, moved.index)
        assertEquals(menu, last.handle(InputAction.MOVE_DOWN).menu)
        assertEquals(ContextMenuResult(null), moved.handle(InputAction.BACK))
    }

    @Test
    fun backgroundActionsAreIgnoredAndUnavailableCommandsKeepMenuOpen() {
        val menu = ContextMenuState(ContextSubject.Selection(2))
        for (blocked in listOf(
            InputAction.SELECT, InputAction.PANEL_ONE, InputAction.PANEL_TWO,
            InputAction.OPEN_APP_MENU, InputAction.PAGE_DOWN
        )) {
            assertEquals(ContextMenuResult(menu), menu.handle(blocked))
        }
        for (command in menu.commands) {
            val expected = if (command.implemented) {
                ContextMenuResult(null, ContextInvocation(command))
            } else ContextMenuResult(menu)
            assertEquals(expected, menu.choose(command))
            assertEquals(ContextMenuResult(null, ContextInvocation(command)), menu.copy(practice = true).choose(command))
        }
    }

    @Test
    fun contextActionRequestsQuickTransferOnlyOnCopyAndCut() {
        val initial = ContextMenuState(ContextSubject.Item("One"))
        for ((index, command) in initial.commands.withIndex()) {
            val menu = initial.copy(index = index)
            val result = menu.handle(InputAction.CONTEXT_MENU)
            if (command.canQuickTransfer) {
                assertEquals(ContextInvocation(command, quick = true), result.invocation)
            } else assertEquals(ContextMenuResult(menu), result)
        }
    }

    @Test
    fun clearSelectionOnlyAppearsForASelectionAndDeleteStillWraps() {
        val empty = ContextMenuState(ContextSubject.Item("One"))
        val selected = ContextMenuState(ContextSubject.Selection(2))
        assertFalse(ContextCommand.CLEAR_SELECTION in empty.commands)
        assertTrue(ContextCommand.CLEAR_SELECTION in selected.commands)
        assertEquals(ContextCommand.DELETE, selected.commands[selected.handle(InputAction.MOVE_UP).menu!!.index])
    }

    @Test
    fun namedCommandsRespectContextAndOpenWithRequiresOneFile() {
        val group = ContextMenuState(ContextSubject.Selection(2), canRename = false, canOpenWith = false)
        assertTrue(group.available(ContextCommand.CREATE_FOLDER))
        assertFalse(group.available(ContextCommand.RENAME))
        assertFalse(group.available(ContextCommand.OPEN_WITH))
        assertEquals(ContextMenuResult(group), group.choose(ContextCommand.OPEN_WITH))
    }

    @Test
    fun quickHintUsesCurrentControllerOrKeyboardBindingIncludingDisabledAction() {
        val controller = ControllerProfile("gamepad", 1, 2)
        val keyboard = ControllerProfile("keyboard", 3, 4)
        val action = InputAction.CONTEXT_MENU
        val replacement = InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_SELECT)
        val layout = InputLayout().assign(controller, action, replacement).remove(keyboard, action)
        assertEquals(replacement, layout.bindingFor(controller, false, action))
        assertNull(layout.bindingFor(keyboard, true, action))
        assertEquals(KeyEvent.KEYCODE_F8, InputLayout().bindingFor(keyboard, true, action)?.key)
        assertEquals(KeyEvent.KEYCODE_BUTTON_X, layout.bindingFor(null, false, action)?.key)
    }

    @Test
    fun cutBufferRetainsOnlyUnfinishedItems() {
        val source = OperationSource(BrowserLocation.Private(), first)
        val remaining = OperationSource(BrowserLocation.Private(), second)
        val buffer = FileBuffer(listOf(source, remaining), move = true)
        assertEquals(listOf(remaining), buffer.afterMove(setOf(source))?.items)
        assertNull(buffer.afterMove(setOf(source, remaining)))
    }

    @Test
    fun remappedActionOpensMenuAndHeldConfirmDoesNotReachBrowser() {
        val profile = ControllerProfile("test controller", 1, 2)
        val custom = InputBinding(0x501, KeyEvent.KEYCODE_BUTTON_SELECT, 314)
        val layout = InputLayout().assign(profile, InputAction.CONTEXT_MENU, custom)
        val selected = panel.copy(selectedIds = setOf("one", "two"))
        val browser = BrowserState(first = selected, second = panel.copy(cursorId = "file:two"))
        var menu: ContextMenuState? = null
        val commands = mutableListOf<ContextInvocation>()
        val routed = mutableListOf<BrowserCommand>()
        val router = InputRouter(layout) { action ->
            val current = menu
            if (current != null) {
                val result = current.handle(action)
                menu = result.menu
                result.invocation?.let(commands::add)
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
        assertEquals(listOf(ContextInvocation(ContextCommand.COPY)), commands)
        assertEquals(listOf(BrowserCommand.CONTEXT_MENU), routed)
        assertNull(menu)
        assertEquals(first.resource.id, browser.first.cursorId?.removePrefix("file:"))
        assertEquals(position, browser.first.visit?.position)
        assertEquals(setOf("one", "two"), browser.first.selectedIds)
        assertEquals("file:two", browser.second.cursorId)
    }
}
