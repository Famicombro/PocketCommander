package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.*
import org.junit.Test

class InputRouterTest {
    private val profile = ControllerProfile("controller", 1, 2)
    private val left = InputPress(1, profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_LEFT))
    private val hatLeft = InputPress(1, profile, InputBinding(2, axis = MotionEvent.AXIS_HAT_X, direction = -1))

    @Test
    fun horizontalAliasesShareOnePressAndOneRepeatTimer() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }
        assertTrue(router.handle(left, true, 0, 0).consumed)
        assertTrue(router.handle(hatLeft, true, 0, 1).consumed)
        router.handle(left, true, 1, 50)
        router.repeat(350)
        router.handle(left, false, 0, 355)
        router.repeat(440)
        assertTrue(router.handle(hatLeft, false, 0, 450).consumed)
        router.repeat(540)
        assertEquals(List(3) { InputAction.PAGE_UP }, actions)
    }

    @Test
    fun alternatingAliasesAroundReleaseDoNotDoubleFire() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }
        router.handle(left, true, 0, 0)
        router.handle(left, false, 0, 30)
        router.handle(hatLeft, true, 0, 35)
        assertEquals(listOf(InputAction.PAGE_UP), actions)
    }

    @Test
    fun startNeverRepeatsAndADeviceResetEndsDirectionalRepeat() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }
        val start = left.copy(binding = InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_START))
        router.handle(start, true, 0, 0)
        router.handle(start, true, 1, 600)
        router.repeat(650)
        router.handle(start, false, 0, 700)
        router.handle(left, true, 0, 800)
        router.reset(1)
        router.repeat(1200)
        assertFalse(router.hasRepeat())
        assertEquals(listOf(InputAction.OPEN_APP_MENU, InputAction.PAGE_UP), actions)
        router.handle(left.copy(device = 27), true, 0, 1300)
        assertEquals(InputAction.PAGE_UP, actions.last())
    }

    @Test
    fun captureAndDiagnosticsOnlyObserveAndOwnReleaseAfterConfirmation() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }
        router.mode = InputMode.SETTINGS
        router.handle(left, true, 0, 0)
        router.mode = InputMode.LEARNING
        assertNull(router.handle(left, true, 1, 1).candidate)
        router.handle(left, false, 0, 2)
        assertEquals(left, router.handle(left, true, 0, 3).candidate)
        router.mode = InputMode.BROWSER
        assertTrue(router.handle(left, false, 0, 4).consumed)
        router.mode = InputMode.DIAGNOSTICS
        val recording = router.handle(left, true, 0, 20)
        assertTrue(recording.consumed)
        assertEquals(InputAction.PAGE_UP, recording.action)
        assertNull(recording.candidate)
        assertTrue(actions.isEmpty())
    }

    @Test
    fun axisNeedsNeutralAndUsesHysteresis() {
        val axis = AxisLatch()
        assertEquals(0, axis.sample(0.9f))
        axis.sample(0f)
        assertEquals(0, axis.sample(0.5f))
        assertEquals(1, axis.sample(0.75f))
        assertEquals(1, axis.sample(0.45f))
        assertEquals(0, axis.sample(0.1f))
        axis.requireNeutral()
        assertEquals(0, axis.sample(-0.9f))
        axis.sample(0f)
        assertEquals(-1, axis.sample(-0.9f))
    }
}
