package com.famicombro.pocketcommander.input

internal enum class InputMode { BROWSER, SETTINGS, DIAGNOSTICS, LEARNING }

internal data class InputPress(val device: Int, val profile: ControllerProfile?, val binding: InputBinding)

internal data class InputResult(val consumed: Boolean, val action: InputAction?, val candidate: InputPress? = null)

internal class InputRouter(
    var layout: InputLayout,
    private val perform: (InputAction) -> Boolean
) {
    private data class Held(
        val press: InputPress,
        val bindings: MutableSet<InputBinding>,
        val action: InputAction?,
        val consumed: Boolean,
        var nextRepeat: Long?
    )

    private data class Released(val press: InputPress, val consumed: Boolean, val time: Long)

    private val held = mutableListOf<Held>()
    private val released = mutableListOf<Released>()
    var mode: InputMode = InputMode.BROWSER
        set(value) {
            if (value != field) held.forEach { it.nextRepeat = null }
            field = value
        }

    fun handle(press: InputPress, down: Boolean, repeat: Int, time: Long): InputResult {
        released.removeAll { time - it.time > 35 }
        val active = held.firstOrNull {
            it.press.device == press.device && it.press.binding.equivalent(press.binding)
        }
        val action = layout.action(press.profile, press.binding)
        val isolated = mode == InputMode.DIAGNOSTICS || mode == InputMode.LEARNING
        if (!down) {
            if (active == null) return InputResult(isolated, action)
            if (active.bindings.remove(press.binding) && active.bindings.isEmpty()) {
                held.remove(active)
                released.add(Released(press, active.consumed, time))
            }
            return InputResult(active.consumed || isolated, active.action)
        }
        if (active != null) {
            active.bindings.add(press.binding)
            return InputResult(active.consumed || isolated, active.action)
        }
        if (repeat > 0) return InputResult(isolated, action)
        val alias = released.lastOrNull {
            it.press.device == press.device && it.press.binding != press.binding &&
                it.press.binding.equivalent(press.binding)
        }
        if (alias != null) {
            held.add(Held(press, mutableSetOf(press.binding), action, alias.consumed, null))
            return InputResult(alias.consumed || isolated, action)
        }

        val executed = mode == InputMode.BROWSER && action != null && perform(action)
        val consumed = isolated || executed
        val next = if (executed && action?.repeatable == true) time + 350 else null
        held.add(Held(press, mutableSetOf(press.binding), action, consumed, next))
        val candidate = if (mode == InputMode.LEARNING && press.profile != null) press else null
        return InputResult(consumed, action, candidate)
    }

    fun repeat(time: Long) {
        if (mode != InputMode.BROWSER) return
        held.forEach {
            val due = it.nextRepeat
            if (due != null && due <= time && it.action != null) {
                it.nextRepeat = if (perform(it.action)) time + 90 else null
            }
        }
    }

    fun hasRepeat(): Boolean = held.any { it.nextRepeat != null }

    fun reset(device: Int? = null) {
        held.removeAll { device == null || it.press.device == device }
        released.removeAll { device == null || it.press.device == device }
    }
}

/** A direction is armed only after a sample in its neutral zone. */
internal class AxisLatch {
    private var armed = false
    var direction: Int = 0
        private set

    fun requireNeutral() {
        armed = false
    }

    fun sample(value: Float): Int {
        if (!value.isFinite()) return direction
        if (direction != 0 && value * direction > 0.35f) return direction
        if (value in -0.35f..0.35f) {
            armed = true
            direction = 0
        } else if (armed && value >= 0.65f) {
            direction = 1
        } else if (armed && value <= -0.65f) {
            direction = -1
        } else {
            direction = 0
        }
        return direction
    }
}
