package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class InputBindingStoreTest {
    @Test
    fun savedLayoutPreservesExplicitRemovalAndNewActions() {
        val profile = ControllerProfile("controller", 1, 2)
        val select = InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_SELECT)
        val layout = InputLayout()
            .assign(profile, InputAction.OPEN_APP_MENU, select)
            .remove(profile, InputAction.PAGE_DOWN)
        val restored = InputBindingStore.decode(InputBindingStore.encode(layout))
        assertEquals(InputAction.OPEN_APP_MENU, restored.action(profile, select))
        assertNull(restored.action(profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_RIGHT)))
    }

    @Test
    fun badOrUnknownStorageFallsBackToDefaults() {
        val profile = ControllerProfile("controller", 1, 2)
        val start = InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_START)
        for (invalid in listOf("{", """{"version":55,"profiles":[]}""", """{"version":1,"profiles":[{}]}""")) {
            assertEquals(InputAction.FOCUS_TOOLBAR, InputBindingStore.decode(invalid).action(profile, start))
        }
    }
}
