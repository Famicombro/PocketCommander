package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.*
import org.junit.Test

class InputRouterTest {
    @Test
    fun pageRepeatStartsAfterTapAndStopsOnReleaseOrDirectionChange() {
        val profile = ControllerProfile("test", 1, 2)
        val right = InputPress(1, profile, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_RIGHT))
        val left = right.copy(binding = InputBinding(1, key = KeyEvent.KEYCODE_DPAD_LEFT))
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }

        router.handle(right, true, 0, 0)
        assertEquals(0, router.pageRepeatDirection())
        router.repeat(350)
        assertEquals(1, router.pageRepeatDirection())
        router.stopOppositePageRepeating(-1)
        router.handle(left, true, 0, 360)
        assertEquals(0, router.pageRepeatDirection())
        router.repeat(710)
        assertEquals(-1, router.pageRepeatDirection())
        router.handle(left, false, 0, 720)
        router.repeat(900)
        assertEquals(0, router.pageRepeatDirection())
        assertEquals(listOf(InputAction.PAGE_DOWN, InputAction.PAGE_DOWN, InputAction.PAGE_UP, InputAction.PAGE_UP), actions)
    }

    @Test
    fun openingPressAndOtherHeldButtonsCannotBecomeTheAssignment() {
        val profile = ControllerProfile("test", 1, 2)
        fun press(key: Int) = InputPress(1, profile, InputBinding(1, key))
        val opener = press(KeyEvent.KEYCODE_BUTTON_A)
        val next = press(KeyEvent.KEYCODE_BUTTON_B)
        lateinit var router: InputRouter
        router = InputRouter(InputLayout()) {
            router.mode = InputMode.LEARNING
            true
        }
        router.mode = InputMode.SETTINGS
        router.settingsNavigation = true
        assertNull(router.handle(opener, true, 0, 0).candidate)
        assertFalse(router.captureIdle())
        assertNull(router.handle(opener, true, 1, 1).candidate)
        assertNull(router.handle(next, true, 0, 2).candidate)
        assertNull(router.handle(opener, false, 0, 3).candidate)
        assertFalse(router.captureIdle())
        assertNull(router.handle(next, false, 0, 4).candidate)
        assertTrue(router.captureIdle())
        assertEquals(next, router.handle(next, true, 0, 5).candidate)
    }

    @Test
    fun captureExitDrainsHeldAxisAndItsLateDigitalAlias() {
        val profile = ControllerProfile("test", 1, 2)
        val hat = InputPress(1, profile, InputBinding(1, axis = MotionEvent.AXIS_HAT_Y, direction = -1))
        val digital = hat.copy(binding = InputBinding(1, KeyEvent.KEYCODE_DPAD_UP))
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it) }
        router.mode = InputMode.LEARNING
        assertNull(router.handle(hat, true, 0, 0, allowCapture = false).candidate)
        router.disarmHeldInputs()
        router.mode = InputMode.SETTINGS
        router.settingsNavigation = true
        assertTrue(router.handle(hat, false, 0, 1).consumed)
        assertTrue(router.handle(digital, true, 0, 2).consumed)
        router.handle(digital, false, 0, 3)
        assertTrue(actions.isEmpty())
        router.handle(digital, true, 0, 50)
        assertEquals(listOf(InputAction.MOVE_UP), actions)
    }
    @Test
    fun unassignedNavigationCannotReachNativeFocusOrExecuteAgain() {
        val profile = ControllerProfile("controller", 1, 2)
        val cursorActions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout().remove(profile, InputAction.MOVE_UP)) {
            cursorActions.add(it)
        }
        val up = InputPress(1, profile, InputBinding(0, key = KeyEvent.KEYCODE_DPAD_UP))
        val hat = InputPress(1, profile, InputBinding(0, axis = MotionEvent.AXIS_HAT_Y, direction = -1))
        assertTrue(router.handle(up, true, 0, 0).consumed)
        assertTrue(router.handle(hat, true, 0, 1).consumed)
        assertTrue(router.handle(up, true, 1, 2).consumed)
        assertTrue(router.handle(up, false, 0, 3).consumed)
        assertTrue(router.handle(hat, false, 0, 4).consumed)
        router.repeat(500)
        assertTrue(cursorActions.isEmpty())
        val letter = InputPress(1, profile, InputBinding(0, key = KeyEvent.KEYCODE_A), keyboard = true)
        assertFalse(router.handle(letter, true, 0, 501).consumed)
        val shiftedTab = letter.copy(binding = InputBinding(0, key = KeyEvent.KEYCODE_TAB), allowSystemShortcut = true)
        assertFalse(router.handle(shiftedTab, true, 0, 502).consumed)
    }
    @Test
    fun remappedSelectionHoldFiresOnceAndAnyOtherPressCancelsIt() {
        val device = ControllerProfile("custom", 1, 2)
        val custom = InputBinding(1, key = KeyEvent.KEYCODE_BUTTON_SELECT)
        val press = InputPress(1, device, custom)
        val other = press.copy(binding = InputBinding(1, key = KeyEvent.KEYCODE_DPAD_DOWN))
        val router = InputRouter(InputLayout().assign(device, InputAction.SELECT, custom)) { true }
        var fires = 0
        router.onSelectionHeld = { fires++ }
        router.handle(press, true, 0, 100)
        router.fireSelectionTimer(2_599)
        assertEquals(0, fires)
        router.handle(press, true, 1, 2_599)
        router.fireSelectionTimer(2_600)
        router.fireSelectionTimer(8_000)
        assertEquals(1, fires)
        router.handle(press, false, 0, 8_100)

        router.handle(press, true, 0, 9_000)
        router.handle(other, true, 0, 9_100)
        router.handle(other, false, 0, 9_200)
        router.fireSelectionTimer(14_000)
        assertEquals(1, fires)
        router.handle(press, false, 0, 14_100)

        router.handle(press, true, 0, 15_000)
        router.reset(1)
        router.fireSelectionTimer(20_000)
        assertEquals(1, fires)
    }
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
    fun changingVerticalDirectionReplacesThePreviousRepeat() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it); true }
        val down = InputPress(1, null, InputBinding(1, KeyEvent.KEYCODE_DPAD_DOWN))
        val up = InputPress(1, null, InputBinding(1, KeyEvent.KEYCODE_DPAD_UP))
        router.handle(down, true, 0, 0)
        assertEquals(0, router.verticalRepeatDirection())
        router.repeat(350)
        assertEquals(440L, router.nextRepeatAt())
        assertEquals(1, router.verticalRepeatDirection())
        router.handle(up, true, 0, 400)
        assertEquals(490L, router.nextRepeatAt())
        router.repeat(440)
        router.repeat(490)
        router.handle(up, false, 0, 491)
        assertNull(router.nextRepeatAt())
        assertEquals(0, router.verticalRepeatDirection())
        router.handle(down, true, 1, 770)
        router.repeat(1000)
        router.handle(down, false, 0, 1001)
        assertEquals(listOf(InputAction.MOVE_DOWN, InputAction.MOVE_DOWN, InputAction.MOVE_UP, InputAction.MOVE_UP), actions)
        assertFalse(router.hasRepeat())
    }

    @Test
    fun touchOrPanelSwitchStopsVerticalRepeatUntilASeparatePress() {
        val actions = mutableListOf<InputAction>()
        val router = InputRouter(InputLayout()) { actions.add(it); true }
        val down = InputPress(1, null, InputBinding(1, KeyEvent.KEYCODE_DPAD_DOWN))
        router.handle(down, true, 0, 0)
        router.repeat(350)
        router.stopVerticalRepeating()
        router.repeat(440)
        router.handle(down, true, 1, 450)
        assertEquals(0, router.verticalRepeatDirection())
        assertFalse(router.hasRepeat())
        assertEquals(listOf(InputAction.MOVE_DOWN, InputAction.MOVE_DOWN), actions)
        router.handle(down, false, 0, 460)
        router.handle(down, true, 0, 500)
        router.repeat(850)
        assertEquals(1, router.verticalRepeatDirection())
        router.reset(1)
        assertEquals(0, router.verticalRepeatDirection())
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
        assertEquals(listOf(InputAction.FOCUS_TOOLBAR, InputAction.PAGE_UP), actions)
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
        axis.beginCapture()
        assertEquals(-1, axis.sample(-0.9f))
        axis.beginCapture()
        assertEquals(-1, axis.sample(-0.9f))
        assertEquals(0, axis.sample(0.9f))
        axis.sample(0f)
        assertEquals(-1, axis.sample(-0.9f))
    }

    @Test
    fun hatLearningKeepsObservedNeutralAcrossStepsAndMergesKeyAndAxis() {
        val profile = ControllerProfile("hat", 1, 2)
        val axis = AxisLatch()
        val router = InputRouter(InputLayout()) { error("Learning must isolate input") }
        val released = mutableListOf<InputPress>()
        router.onPhysicalReleased = { released.add(it) }
        router.mode = InputMode.LEARNING
        axis.sample(0f)
        var draft = BindingDraft(profile, false, InputLayout())
        listOf(-1, 1).forEachIndexed { index, direction ->
            axis.beginCapture()
            val time = index * 10L
            val hat = InputPress(1, profile, InputBinding(2, axis = MotionEvent.AXIS_HAT_Y, direction = direction))
            val key = hat.copy(binding = InputBinding(1, key = if (direction < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN))
            assertEquals(direction, axis.sample(direction.toFloat()))
            val capture = router.handle(hat, true, 0, time).candidate
            assertEquals(hat, capture)
            assertNull(router.handle(key, true, 0, time + 1).candidate)
            assertEquals(direction, axis.sample(direction.toFloat()))
            router.handle(key, false, 0, time + 2)
            assertEquals(index, released.size)
            assertEquals(0, axis.sample(0f))
            router.handle(hat, false, 0, time + 3)
            assertEquals(hat, released.last())
            draft = draft.accept(requireNotNull(capture), released = true)
            assertEquals(index + 1, draft.index)
        }
    }

    @Test
    fun crossingUiRegionsStopsRepeatEvenWhenTheTransitionIsTheFirstDispatch() {
        var executions = 0
        lateinit var router: InputRouter
        router = InputRouter(InputLayout()) {
            executions++
            router.stopRepeating()
            true
        }
        val up = InputPress(1, null, InputBinding(1, key = KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(router.handle(up, true, 0, 0).consumed)
        router.repeat(500)
        assertEquals(1, executions)
        assertTrue(router.handle(up, false, 0, 501).consumed)
    }
}
