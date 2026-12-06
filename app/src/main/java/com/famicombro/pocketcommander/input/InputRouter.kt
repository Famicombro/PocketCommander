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
        var nextRepeat: Long?,
        val executed: Boolean = false
    )

    private data class Released(val press: InputPress, val consumed: Boolean, val time: Long)

    private val held = mutableListOf<Held>()
    private val released = mutableListOf<Released>()
    var onActionReleased: ((InputAction) -> Unit)? = null
    var mode: InputMode = InputMode.BROWSER
        set(value) {
            if (value != field) stopRepeating()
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
                notifyRelease(active)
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

        val canExecute = mode == InputMode.BROWSER ||
            ((mode == InputMode.SETTINGS || mode == InputMode.DIAGNOSTICS) && action == InputAction.BACK)
        if (canExecute && action == InputAction.SELECT &&
            held.any { it.executed && it.action == InputAction.SELECT }
        ) {
            held.add(Held(press, mutableSetOf(press.binding), action, consumed = true, nextRepeat = null, executed = true))
            return InputResult(true, action)
        }
        val executed = canExecute && action != null && perform(action)
        val consumed = isolated || executed
        val next = if (executed && action?.repeatable == true) time + 350 else null
        held.add(Held(press, mutableSetOf(press.binding), action, consumed, next, executed))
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

    fun stopRepeating() = held.forEach { it.nextRepeat = null }

    fun hasRepeat(): Boolean = held.any { it.nextRepeat != null }

    fun reset(device: Int? = null) {
        val removed = held.filter { device == null || it.press.device == device }
        held.removeAll(removed.toSet())
        released.removeAll { device == null || it.press.device == device }
        removed.distinctBy { it.action to it.executed }.forEach(::notifyRelease)
    }

    private fun notifyRelease(press: Held) {
        val action = press.action ?: return
        if (press.executed && held.none { it.executed && it.action == action }) {
            onActionReleased?.invoke(action)
        }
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

/** Only a matching hardware scan can be an alias of an already handled Back press. */
internal class BackKeyPair {
    private var original: HardwareKey? = null
    private var alias: HardwareKey? = null

    data class HardwareKey(val device: Int, val scan: Int, val time: Long)

    fun remember(key: HardwareKey) {
        if (key.scan != 0) original = key
    }

    fun consume(key: HardwareKey, down: Boolean): Boolean {
        fun HardwareKey.matches() = device == key.device && scan != 0 && scan == key.scan
        if (!down) {
            if (alias?.matches() != true) return false
            alias = null
            return true
        }
        if (alias?.matches() == true) return true
        val earlier = original ?: return false
        if (!earlier.matches() || key.time - earlier.time !in 0L..150L) return false
        original = null
        alias = key
        return true
    }

    fun reset(device: Int?) {
        if (device == null || original?.device == device) original = null
        if (device == null || alias?.device == device) alias = null
    }
}