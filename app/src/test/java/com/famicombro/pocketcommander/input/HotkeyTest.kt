package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.*
import org.junit.Test

class HotkeyTest {
    private val profile = ControllerProfile("pad", 1, 2)
    private fun key(code: Int, device: Int = 1) = InputPress(device, profile, InputBinding(1, key = code))
    private fun axis(axis: Int, direction: Int = 1) = InputPress(1, profile, InputBinding(2, axis = axis, direction = direction))
    private val l2 = key(KeyEvent.KEYCODE_BUTTON_L2)
    private val r2 = key(KeyEvent.KEYCODE_BUTTON_R2)
    private val a = key(KeyEvent.KEYCODE_BUTTON_A)

    @Test
    fun migrationRestoresRenameOnlyForTheStaleToolbarAssignment() {
        val rename = Hotkey(HotkeyModifier.L2, HotkeyButton.UP)
        val other = Hotkey(HotkeyModifier.L2, HotkeyButton.LEFT)
        val disabled = Hotkey(HotkeyModifier.R2, HotkeyButton.LEFT)
        val old = mapOf(rename to HotkeyAction.FOCUS_TOOLBAR, other to HotkeyAction.FOCUS_TOOLBAR, disabled to null)
        val migrated = migrateFactoryHotkeys(2, old)
        assertEquals(old - rename, migrated)
        assertEquals(HotkeyAction.RENAME, InputLayout(hotkeys = mapOf(profile to migrated)).hotkeyAction(profile, rename))
        assertEquals(old, migrateFactoryHotkeys(3, old))
        assertEquals(mapOf(rename to null), migrateFactoryHotkeys(2, mapOf(rename to null)))
        assertEquals(mapOf(rename to HotkeyAction.SEARCH),
            migrateFactoryHotkeys(2, mapOf(rename to HotkeyAction.SEARCH)))
    }

    @Test
    fun factoryPrimaryButtonsKeepTheirExistingActions() {
        val expected = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to InputAction.MOVE_UP, KeyEvent.KEYCODE_DPAD_DOWN to InputAction.MOVE_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to InputAction.PAGE_UP, KeyEvent.KEYCODE_DPAD_RIGHT to InputAction.PAGE_DOWN,
            KeyEvent.KEYCODE_BUTTON_A to InputAction.OPEN, KeyEvent.KEYCODE_BUTTON_B to InputAction.BACK,
            KeyEvent.KEYCODE_BUTTON_X to InputAction.CONTEXT_MENU, KeyEvent.KEYCODE_BUTTON_Y to InputAction.SELECT,
            KeyEvent.KEYCODE_BUTTON_L1 to InputAction.PANEL_ONE, KeyEvent.KEYCODE_BUTTON_R1 to InputAction.PANEL_TWO,
            KeyEvent.KEYCODE_BUTTON_START to InputAction.FOCUS_TOOLBAR
        )
        val layout = InputLayout()
        assertEquals(expected, defaultBindings.entries.associate { it.value.key to it.key })
        expected.forEach { (code, action) -> assertEquals(action, layout.action(profile, key(code).binding)) }
    }

    @Test
    fun historyHotkeysRoundTripWithoutChangingOtherProfilesOrDefaults() {
        val back = Hotkey(HotkeyModifier.L2, HotkeyButton.LEFT)
        val forward = Hotkey(HotkeyModifier.L2, HotkeyButton.RIGHT)
        val layout = InputLayout()
            .assignHotkey(profile, back, HotkeyAction.HISTORY_BACK)
            .assignHotkey(profile, forward, HotkeyAction.HISTORY_FORWARD)
        val restored = InputLayout(hotkeys = mapOf(profile to decodeHotkeys(encodeHotkeys(layout.hotkeyOverrides(profile)))))
        val calls = mutableListOf<HotkeyAction>()
        val router = InputRouter(restored) { fail("Ordinary action leaked: $it"); false }
        router.onHotkey = { calls.add(it) }
        router.handle(l2, true, 0, 0)
        for ((i, chord) in listOf(back, forward).withIndex()) {
            val button = key(chord.button.key)
            val time = 10L * (i + 1)
            router.handle(button, true, 0, time)
            router.handle(button, true, 1, time + 1)
            router.handle(button, false, 0, time + 2)
        }
        assertEquals(listOf(HotkeyAction.HISTORY_BACK, HotkeyAction.HISTORY_FORWARD), calls)
        val other = ControllerProfile("other", 3, 4)
        assertNull(restored.hotkeyAction(other, back))
        assertNull(restored.hotkeyAction(other, forward))
        assertEquals(HotkeyAction.DELETE, restored.hotkeyAction(profile, Hotkey(HotkeyModifier.L2, HotkeyButton.DOWN)))
    }

    @Test
    fun toolbarFocusCanBeAssignedToAFreeComboWithoutChangingOtherDefaults() {
        val chord = Hotkey(HotkeyModifier.L2, HotkeyButton.LEFT)
        val custom = InputLayout().assignHotkey(profile, chord, HotkeyAction.FOCUS_TOOLBAR)
        val restored = InputLayout(hotkeys = mapOf(profile to decodeHotkeys(encodeHotkeys(custom.hotkeyOverrides(profile)))))
        val calls = mutableListOf<HotkeyAction>()
        val router = InputRouter(restored) { fail("Ordinary action leaked"); false }
        router.onHotkey = { calls.add(it) }
        val left = key(KeyEvent.KEYCODE_DPAD_LEFT)
        router.handle(l2, true, 0, 0)
        router.handle(left, true, 0, 1)
        router.handle(left, true, 1, 600)
        router.handle(left, false, 0, 700)
        assertEquals(listOf(HotkeyAction.FOCUS_TOOLBAR), calls)
        assertEquals(HotkeyAction.DELETE, restored.hotkeyAction(profile, Hotkey(HotkeyModifier.L2, HotkeyButton.DOWN)))
    }

    @Test
    fun allEighteenSlotsConsumeTheButtonAndNeverRepeat() {
        val expected = listOf(
            HotkeyAction.RENAME, HotkeyAction.DELETE, null, null, HotkeyAction.PASTE, HotkeyAction.CREATE_FOLDER,
            HotkeyAction.QUICK_MOVE, HotkeyAction.QUICK_COPY, null,
            HotkeyAction.REFRESH, HotkeyAction.PROPERTIES, HotkeyAction.HISTORY_BACK, HotkeyAction.HISTORY_FORWARD,
            HotkeyAction.APP_MENU, HotkeyAction.CLEAR_SELECTION, HotkeyAction.SELECT_ALL, HotkeyAction.SELECT_EXTENSION, null
        )
        assertEquals(18, Hotkey.all.size)
        assertEquals(18, Hotkey.all.map { it.storageKey }.toSet().size)
        for ((chord, action) in Hotkey.all.zip(expected)) {
            val executed = mutableListOf<HotkeyAction>()
            val router = InputRouter(InputLayout()) { fail("Ordinary action leaked: $it"); false }
            router.onHotkey = { executed.add(it) }
            val modifier = if (chord.modifier == HotkeyModifier.L2) l2 else r2
            val button = key(chord.button.key)
            assertTrue(router.handle(modifier, true, 0, 0).consumed)
            assertTrue(router.handle(button, true, 0, 5).consumed)
            assertTrue(router.handle(button, true, 1, 100).consumed)
            router.repeat(500)
            assertTrue(router.handle(modifier, false, 0, 510).consumed)
            assertTrue(router.handle(button, false, 0, 520).consumed)
            assertEquals(listOfNotNull(action), executed)
        }
    }

    @Test
    fun triggerAndDpadAliasesShareOwnershipAndBothTriggersBlock() {
        val calls = mutableListOf<HotkeyAction>()
        val router = InputRouter(InputLayout()) { fail("Ordinary action leaked: $it"); false }
        router.onHotkey = { calls.add(it) }
        val analogR2 = axis(MotionEvent.AXIS_RTRIGGER)
        val left = key(KeyEvent.KEYCODE_DPAD_LEFT)
        val hat = axis(MotionEvent.AXIS_HAT_X, -1)
        router.handle(r2, true, 0, 0)
        router.handle(analogR2, true, 0, 1)
        router.handle(r2, false, 0, 2)
        router.handle(left, true, 0, 5)
        router.handle(hat, true, 0, 6)
        router.handle(left, false, 0, 10)
        router.handle(hat, false, 0, 11)
        router.handle(l2, true, 0, 20)
        assertTrue(router.handle(left, true, 0, 21).reason.contains("blocked"))
        router.handle(left, false, 0, 22)
        router.handle(l2, false, 0, 23)
        router.handle(analogR2, false, 0, 24)
        assertEquals(listOf(HotkeyAction.HISTORY_BACK), calls)
    }

    @Test
    fun blockedContextDiagnosticsAndResetCannotLeakCombos() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }
        var available = false
        val hotkeys = mutableListOf<HotkeyAction>()
        router.onHotkey = { available && hotkeys.add(it) }
        router.handle(l2, true, 0, 0)
        assertTrue(router.handle(a, true, 0, 1).reason.contains("blocked"))
        router.handle(a, false, 0, 2)
        available = true
        router.reset(1)
        router.handle(a, true, 0, 4)
        router.handle(a, false, 0, 5)
        router.handle(l2, true, 0, 6)
        router.handle(key(KeyEvent.KEYCODE_BUTTON_A, device = 2), true, 0, 7)
        router.reset()
        router.mode = InputMode.SETTINGS
        router.handle(l2, true, 0, 8)
        assertTrue(router.handle(a, true, 0, 9).reason.contains("blocked"))
        router.reset()
        router.mode = InputMode.DIAGNOSTICS
        router.handle(l2, true, 0, 10)
        assertTrue(router.handle(a, true, 0, 11).reason.contains("PASTE (diagnostics)"))
        assertTrue(hotkeys.isEmpty())
        assertEquals(listOf(InputAction.OPEN, InputAction.OPEN), actions)
    }

    @Test
    fun selectionOnEitherTriggerHasPriorityAndPreservesSavedHotkeys() {
        for ((modifier, trigger) in listOf(HotkeyModifier.L2 to l2, HotkeyModifier.R2 to r2)) {
            val shortcut = Hotkey(modifier, HotkeyButton.DOWN)
            val layout = InputLayout().assignHotkey(profile, shortcut, HotkeyAction.REFRESH)
                .assign(profile, InputAction.SELECT, trigger.binding)
            val actions = mutableListOf<InputAction>()
            val hotkeys = mutableListOf<HotkeyAction>()
            val router = InputRouter(layout) { actions.add(it) }
            router.onHotkey = { hotkeys.add(it) }
            val down = key(KeyEvent.KEYCODE_DPAD_DOWN)
            router.handle(trigger, true, 0, 0)
            assertTrue(router.isActionHeld(InputAction.SELECT))
            router.handle(down, true, 0, 10)
            router.handle(down, false, 0, 20)
            router.handle(trigger, false, 0, 30)
            assertFalse(router.isActionHeld(InputAction.SELECT))
            assertEquals(listOf(InputAction.SELECT, InputAction.MOVE_DOWN), actions)
            assertTrue(hotkeys.isEmpty())
            router.layout = layout.restore(profile, InputAction.SELECT, keyboard = false)
            router.handle(trigger, true, 0, 100)
            router.handle(down, true, 0, 110)
            assertEquals(listOf(HotkeyAction.REFRESH), hotkeys)
        }
    }

    @Test
    fun persistedOverridesDistinguishDisabledFromDefaultAndIgnoreUnknownValues() {
        val chord = Hotkey(HotkeyModifier.L2, HotkeyButton.A)
        val custom = Hotkey(HotkeyModifier.R2, HotkeyButton.B)
        val normal = Hotkey(HotkeyModifier.R2, HotkeyButton.RIGHT)
        val layout = InputLayout().assignHotkey(profile, chord, null).assignHotkey(profile, custom, HotkeyAction.REFRESH)
        val stored = encodeHotkeys(layout.hotkeyOverrides(profile))
        assertEquals(mapOf("L2_A" to null, "R2_B" to "REFRESH"), stored)
        val decoded = decodeHotkeys(stored + ("R2_RIGHT" to "FUTURE_ACTION"))
        val restored = InputLayout(hotkeys = mapOf(profile to decoded))
        assertNull(restored.hotkeyAction(profile, chord))
        assertEquals(HotkeyAction.REFRESH, restored.hotkeyAction(profile, custom))
        assertEquals(HotkeyAction.HISTORY_FORWARD, restored.hotkeyAction(profile, normal))
        assertEquals(HotkeyAction.PASTE, InputLayout(hotkeys = mapOf(profile to decodeHotkeys(emptyMap())))
            .hotkeyAction(profile, chord))
    }

    @Test
    fun explicitTriggerBindingIsKeptForStandaloneReleaseAndProfilesResetIndependently() {
        val chord = Hotkey(HotkeyModifier.L2, HotkeyButton.A)
        val another = Hotkey(HotkeyModifier.R2, HotkeyButton.UP)
        val otherProfile = ControllerProfile("other", 2, 3)
        val layout = InputLayout().assign(profile, InputAction.OPEN_APP_MENU, l2.binding)
            .assignHotkey(profile, chord, null).assignHotkey(profile, another, HotkeyAction.HOME)
            .assignHotkey(otherProfile, chord, HotkeyAction.SEARCH)
        assertNull(layout.hotkeyAction(profile, chord))
        assertEquals(HotkeyAction.HOME, layout.reset(profile).hotkeyAction(profile, another))
        val reset = layout.resetHotkeys(profile)
        assertEquals(HotkeyAction.PASTE, reset.hotkeyAction(profile, chord))
        assertEquals(HotkeyAction.REFRESH, reset.hotkeyAction(profile, another))
        assertEquals(HotkeyAction.SEARCH, reset.hotkeyAction(otherProfile, chord))
        assertEquals(InputAction.OPEN_APP_MENU, reset.action(profile, l2.binding))
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(layout) { actions.add(it) }
        router.handle(l2, true, 0, 0)
        router.handle(a, true, 0, 1)
        router.handle(a, false, 0, 2)
        router.handle(l2, false, 0, 3)
        assertTrue(actions.isEmpty())
        router.handle(l2, true, 0, 10)
        assertTrue(actions.isEmpty())
        router.handle(l2, false, 0, 11)
        assertEquals(listOf(InputAction.OPEN_APP_MENU), actions)
    }

    @Test
    fun selectSlotsAreReservedAndExplicitAssignmentsSurviveRoundTrip() {
        val select = key(KeyEvent.KEYCODE_BUTTON_SELECT)
        val left = Hotkey(HotkeyModifier.L2, HotkeyButton.SELECT)
        val right = Hotkey(HotkeyModifier.R2, HotkeyButton.SELECT)
        val factory = InputLayout()
        assertNull(factory.action(profile, select.binding))
        assertNull(factory.hotkeyAction(profile, left))
        assertNull(factory.hotkeyAction(profile, right))
        val chosen = factory.assignHotkey(profile, left, HotkeyAction.FAVORITES)
            .assignHotkey(profile, right, null)
        val stored = decodeHotkeys(encodeHotkeys(chosen.hotkeyOverrides(profile)))
        assertEquals(mapOf(left to HotkeyAction.FAVORITES, right to null), stored)
        val actions = mutableListOf<InputAction>()
        val calls = mutableListOf<HotkeyAction>()
        val layout = InputLayout(hotkeys = mapOf(profile to stored))
            .assign(profile, InputAction.OPEN_APP_MENU, select.binding)
        val router = InputRouter(layout) { actions.add(it) }
        router.onHotkey = { calls.add(it) }
        router.handle(l2, true, 0, 0)
        router.handle(select, true, 0, 1)
        router.handle(select, false, 0, 2)
        router.handle(l2, false, 0, 3)
        router.handle(select, true, 0, 4)
        assertEquals(listOf(HotkeyAction.FAVORITES), calls)
        assertEquals(listOf(InputAction.OPEN_APP_MENU), actions)
    }

    @Test
    fun buttonPressedFirstDoesNotRetroactivelyFireChordOrTriggerTap() {
        val actions = mutableListOf<InputAction>()
        val calls = mutableListOf<HotkeyAction>()
        val layout = InputLayout().assign(profile, InputAction.OPEN_APP_MENU, l2.binding)
        val router = InputRouter(layout) { actions.add(it) }
        router.onHotkey = { calls.add(it) }
        router.handle(a, true, 0, 0)
        router.handle(l2, true, 0, 1)
        router.handle(a, false, 0, 2)
        router.handle(l2, false, 0, 3)
        assertEquals(listOf(InputAction.OPEN), actions)
        assertTrue(calls.isEmpty())
    }
}
