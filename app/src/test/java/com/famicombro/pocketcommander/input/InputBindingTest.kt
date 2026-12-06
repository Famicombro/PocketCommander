package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.*
import org.junit.Test

class InputBindingTest {
    private val first = ControllerProfile("first", 1, 2)
    private val second = ControllerProfile("second", 1, 2)
    private val left = InputBinding(4, key = KeyEvent.KEYCODE_DPAD_LEFT, scan = 10)
    private val hatLeft = InputBinding(8, axis = MotionEvent.AXIS_HAT_X, direction = -1)

    @Test
    fun defaultPageAndMenuActionsAndFreeSelect() {
        val layout = InputLayout()
        assertEquals(11, defaultBindings.size)
        assertEquals(InputAction.PAGE_UP, layout.action(first, hatLeft))
        assertEquals(InputAction.PAGE_DOWN, layout.action(first, hatLeft.copy(direction = 1)))
        assertEquals(InputAction.OPEN_APP_MENU, layout.action(first, InputBinding(4, key = KeyEvent.KEYCODE_BUTTON_START)))
        assertNull(layout.action(first, InputBinding(4, key = KeyEvent.KEYCODE_BUTTON_SELECT)))
    }

    @Test
    fun conflictingAliasIsRemovedWithoutAffectingOtherProfiles() {
        val layout = InputLayout().assign(first, InputAction.OPEN_APP_MENU, hatLeft)
        assertEquals(InputAction.OPEN_APP_MENU, layout.action(first, left))
        assertEquals(InputAction.PAGE_UP, layout.action(second, left))
        assertTrue(InputAction.PAGE_UP in layout.overrides(first))
        assertNull(layout.overrides(first)[InputAction.PAGE_UP])

        val removed = layout.remove(first, InputAction.OPEN_APP_MENU)
        assertNull(removed.action(first, left))
        assertEquals(InputAction.PAGE_UP, removed.reset(first).action(first, left))
    }

    @Test
    fun physicalKeysWithSameKeyCodeCanLearnDifferentScanCodes() {
        val enter = InputBinding(5, key = KeyEvent.KEYCODE_ENTER, scan = 30)
        val other = enter.copy(scan = 31)
        val layout = InputLayout().assign(first, InputAction.OPEN, enter)
            .assign(first, InputAction.SELECT, other)
        assertEquals(InputAction.OPEN, layout.action(first, enter))
        assertEquals(InputAction.SELECT, layout.action(first, other))
        assertNull(layout.action(second, enter))
        assertFalse(isBindableKey(KeyEvent.KEYCODE_BACK))
        assertFalse(isBindableKey(KeyEvent.KEYCODE_HOME))
    }
}
