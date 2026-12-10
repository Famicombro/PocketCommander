package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.*
import org.junit.Test

class BindingDraftTest {
    private val profile = ControllerProfile("test", 1, 2)
    private val other = ControllerProfile("other", 1, 2)
    private val fresh = InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_SELECT)
    private val press = InputPress(4, profile, fresh)

    @Test
    fun onlyAReleasedPressFromThisProfileAdvances() {
        val original = InputLayout()
        val draft = BindingDraft(profile, false, original)
        assertSame(draft, draft.accept(press, released = false))
        assertNull(draft.previousAssignment)
        assertSame(draft, draft.accept(press.copy(profile = other), released = true))
        val next = draft.accept(press, released = true)
        assertEquals(InputAction.MOVE_DOWN, next.current)
        assertEquals(InputAction.MOVE_UP, next.preview.action(profile, fresh))
        assertEquals(InputAction.MOVE_UP, next.previousAssignment?.action)
        assertEquals(fresh, next.previousAssignment?.binding)
        assertNull(next.skip().previousAssignment)
        assertNull(next.previous().previousAssignment)
        assertNull(original.action(profile, fresh))
    }

    @Test
    fun conflictRequiresExplicitReplacementAndRewindRestoresBothActions() {
        val draft = BindingDraft(profile, false, InputLayout())
        val open = InputPress(4, profile, InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(InputAction.OPEN, draft.conflict(open))
        assertSame(draft, draft.accept(open, released = true))
        val edited = draft.accept(open, released = true, replace = true)
        assertEquals(InputAction.MOVE_UP, edited.preview.action(profile, open.binding))
        assertNull(edited.preview.overrides(profile)[InputAction.OPEN])
        assertEquals(InputAction.OPEN, edited.previous().preview.action(profile, open.binding))
    }

    @Test
    fun skipPreservesAnExplicitlyDisabledBindingThroughTheFinalStep() {
        val base = InputLayout().remove(profile, InputAction.MOVE_UP)
        var draft = BindingDraft(profile, false, base)
        repeat(setupOrder.size) { draft = draft.skip() }
        assertTrue(draft.finished)
        assertTrue(InputAction.MOVE_UP in draft.preview.overrides(profile))
        assertNull(draft.preview.action(profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_UP)))
    }

    @Test
    fun wizardSupportsFocusAndKeepsLegacyMenuAsAnIndependentStep() {
        var draft = BindingDraft(profile, false, InputLayout())
        repeat(setupOrder.indexOf(InputAction.FOCUS_TOOLBAR)) { draft = draft.skip() }
        val start = InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_START)
        assertEquals(InputAction.FOCUS_TOOLBAR, draft.current)
        draft = draft.accept(InputPress(1, profile, start), released = true)
        assertEquals(InputAction.OPEN_APP_MENU, draft.current)
        assertEquals(InputAction.FOCUS_TOOLBAR, draft.preview.action(profile, start))
    }

    @Test
    fun profileSurvivesDeviceIdChangesAndKeyboardDefaultsRemainConfigurable() {
        val enter = InputBinding(257, key = KeyEvent.KEYCODE_ENTER)
        val store = InputLayout().assign(profile, InputAction.SELECT, enter, keyboard = true)
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(store) { actions.add(it) }
        router.handle(InputPress(6, profile, enter, true), true, 0, 0)
        router.reset(6)
        router.handle(InputPress(22, profile, enter, true), true, 0, 100)
        assertEquals(listOf(InputAction.SELECT, InputAction.SELECT), actions)
        assertEquals(InputAction.OPEN, store.restore(profile, InputAction.OPEN, true).action(profile, enter, true))
        assertEquals(InputAction.OPEN, store.action(other, enter, true))
        assertNull(store.action(other, enter, false))
    }

    @Test
    fun fastIndependentPressAfterACompleteKeyAndAxisPairStillExecutes() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }
        val key = InputPress(1, profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_LEFT))
        val axis = key.copy(binding = InputBinding(2, axis = MotionEvent.AXIS_HAT_X, direction = -1))
        router.handle(key, true, 0, 0)
        router.handle(axis, true, 0, 1)
        router.handle(key, false, 0, 3)
        router.handle(axis, false, 0, 4)
        router.handle(key, true, 0, 8)
        assertEquals(listOf(InputAction.PAGE_UP, InputAction.PAGE_UP), actions)
    }

    @Test
    fun textFocusDelegatesNewKeysAndPreservesOwnedRelease() {
        assertFalse(shouldRouteKey(eligible = true, textFocused = true, owned = false))
        assertTrue(shouldRouteKey(eligible = true, textFocused = true, owned = true))
        assertFalse(shouldRouteKey(eligible = false, textFocused = false, owned = true))
    }
}
