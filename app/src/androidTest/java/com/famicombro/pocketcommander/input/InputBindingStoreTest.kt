package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class InputBindingStoreTest {
    @Test
    fun exchangedFactoryButtonIsRecognizedAfterReloadWithHardwareSourceAndScan() {
        val profile = ControllerProfile("controller", 1, 2)
        val a = InputBinding(1025, KeyEvent.KEYCODE_BUTTON_A, 304)
        val b = InputBinding(1025, KeyEvent.KEYCODE_BUTTON_B, 305)
        val original = InputLayout()
        val plan = original.planAssignment(profile, InputAction.OPEN, b, false) as AssignmentPlan.Ready
        val reloaded = InputBindingStore.decode(InputBindingStore.encode(plan.layout))
        assertEquals(InputAction.OPEN, reloaded.action(profile, b))
        assertEquals(InputAction.BACK, reloaded.action(profile, a))
        assertEquals(InputAction.OPEN, original.action(profile, a))
        assertEquals(InputAction.OPEN, reloaded.resetController(profile).action(profile, a))
        assertTrue(reloaded.missingRequired(profile, false).isEmpty())
    }
    @Test
    fun legacyDisabledDirectionRecoversWithoutDiscardingTheRestOfTheProfile() {
        val profile = ControllerProfile("controller", 1, 2)
        val stored = """{"version":2,"profiles":[{"descriptor":"controller","vendor":1,"product":2,
            "actions":{"MOVE_UP":null,"PAGE_DOWN":null},"hotkeys":{"R2_LEFT":null}}]}"""
        val restored = InputBindingStore.decode(stored).recoverRequired(profile, keyboard = false)
        assertTrue(restored.missingRequired(profile, keyboard = false).isEmpty())
        assertEquals(InputAction.MOVE_UP, restored.action(profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_UP)))
        assertNull(restored.action(profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertTrue(restored.hotkeyDisabled(profile, Hotkey(HotkeyModifier.R2, HotkeyButton.LEFT)))
    }
    @Test
    fun versionTwoProfilesKeepOverridesAndDisabledSlotsWhileInheritingNewDefaults() {
        val saved = """{"version":2,"profiles":[{"descriptor":"controller","vendor":1,"product":2,
            "actions":{"PAGE_DOWN":null},"hotkeys":{"L2_A":"FAVORITES","R2_LEFT":null}}]}"""
        val profile = ControllerProfile("controller", 1, 2)
        val disabled = Hotkey(HotkeyModifier.R2, HotkeyButton.LEFT)
        val customized = Hotkey(HotkeyModifier.L2, HotkeyButton.A)
        val inherited = Hotkey(HotkeyModifier.L2, HotkeyButton.B)
        val restored = InputBindingStore.decode(InputBindingStore.encode(InputBindingStore.decode(saved)))
        assertEquals(HotkeyAction.FAVORITES, restored.hotkeyAction(profile, customized))
        assertNull(restored.hotkeyAction(profile, disabled))
        assertEquals(HotkeyAction.CREATE_FOLDER, restored.hotkeyAction(profile, inherited))
        assertNull(restored.action(profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_RIGHT)))
        val reset = restored.resetHotkeys(profile)
        assertEquals(HotkeyAction.PASTE, reset.hotkeyAction(profile, customized))
        assertEquals(HotkeyAction.HISTORY_BACK, reset.hotkeyAction(profile, disabled))
        assertNull(reset.action(profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_RIGHT)))

        val other = ControllerProfile("another", 2, 3)
        val withAnotherProfile = restored.assignHotkey(other, inherited, null)
        val reloaded = InputBindingStore.decode(InputBindingStore.encode(withAnotherProfile.resetController(profile)))
        assertEquals(HotkeyAction.PASTE, reloaded.hotkeyAction(profile, customized))
        assertEquals(InputAction.PAGE_DOWN, reloaded.action(profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertNull(reloaded.hotkeyAction(other, inherited))
        assertTrue(reloaded.hotkeyDisabled(other, inherited))
    }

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
