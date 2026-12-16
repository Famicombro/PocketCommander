package com.famicombro.pocketcommander.input

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.view.KeyEvent

internal const val DIRECTION_REPEAT_INTERVAL_MS = 90L

internal enum class InputMode { BROWSER, SETTINGS, DIAGNOSTICS, LEARNING, REVIEW, PRACTICE }

internal data class InputPress(
    val device: Int, val profile: ControllerProfile?, val binding: InputBinding,
    val keyboard: Boolean = false, val allowSystemShortcut: Boolean = false
)

// Keep resource references until the diagnostic is displayed. The router never
// needs to format translated text while a key is held.
internal class DiagnosticText(val id: Int, private vararg val arguments: Any) {
    override fun toString(): String = appText(id, *arguments)
}

internal data class InputResult(val consumed: Boolean, val action: InputAction?, val candidate: InputPress? = null,
    val reason: DiagnosticText = DiagnosticText(Msg.diag_unmapped), val hotkey: HotkeyAction? = null
)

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
        val executed: Boolean = false,
        var repeating: Boolean = false,
        var dualRepresentation: Boolean = false,
        val modifier: HotkeyModifier? = null,
        var modifierTapContext: Long? = null,
        val route: DiagnosticText = DiagnosticText(Msg.diag_held)
    )

    private data class Released(val press: InputPress, val consumed: Boolean, val time: Long)

    private val held = mutableListOf<Held>()
    private val released = mutableListOf<Released>()
    private var repeatContext = 0L
    var settingsNavigation = false
    var onPhysicalReleased: ((InputPress) -> Unit)? = null
    var onActionReleased: ((InputAction) -> Unit)? = null
    var onSelectionHeld: (() -> Unit)? = null
    var onHotkey: ((HotkeyAction) -> Boolean)? = null
    var selectionAt: Long? = null
        private set
    var mode: InputMode = InputMode.BROWSER
        set(value) {
            if (value != field) stopRepeating()
            field = value
        }

    fun captureIdle(): Boolean = held.isEmpty()

    fun handle(press: InputPress, down: Boolean, repeat: Int, time: Long, allowCapture: Boolean = captureIdle()): InputResult {
        val origin = mode
        released.removeAll { time - it.time > 35 }
        val active = held.firstOrNull {
            it.press.device == press.device && it.press.binding.equivalent(press.binding)
        }
        val action = layout.action(press.profile, press.binding, press.keyboard)
        val isolated = mode == InputMode.DIAGNOSTICS || mode == InputMode.LEARNING
        val managedNavigation = !press.allowSystemShortcut && press.binding.ownsUiNavigation()
        if (!down) {
            if (active == null) return InputResult(isolated || managedNavigation, action)
            if (active.bindings.remove(press.binding) && active.bindings.isEmpty()) {
                held.remove(active)
                if (active.action == InputAction.SELECT) cancelSelectionTimer()
                if (!active.dualRepresentation) released.add(Released(press, active.consumed, time))
                notifyRelease(active)
                onPhysicalReleased?.invoke(active.press)
                val tap = active.action
                if (active.modifier != null && active.modifierTapContext == repeatContext &&
                    tap != null && mode != InputMode.DIAGNOSTICS && hotkeysEnabled() &&
                    perform(tap) && held.none { it.executed && it.action == tap }
                ) onActionReleased?.invoke(tap)
            }
            return InputResult(active.consumed || isolated, active.action, reason = DiagnosticText(Msg.diag_release, active.route))
        }
        if (active != null) {
            if (active.press.binding.crossesAxis(press.binding)) active.dualRepresentation = true
            active.bindings.add(press.binding)
            return InputResult(active.consumed || isolated, active.action, reason = active.route)
        }
        if (repeat > 0) return InputResult(isolated || managedNavigation, action, reason = DiagnosticText(Msg.diag_repeat))
        val alias = released.lastOrNull {
            it.press.device == press.device && it.press.binding.crossesAxis(press.binding) &&
                it.press.binding.equivalent(press.binding)
        }
        if (alias != null) {
            released.remove(alias)
            val modifier = press.binding.modifier().takeIf { action != InputAction.SELECT && !press.keyboard && hotkeysEnabled() }
            held.add(Held(press, mutableSetOf(press.binding), action, alias.consumed, null,
                dualRepresentation = true, modifier = modifier))
            return InputResult(alias.consumed || isolated, action, reason = DiagnosticText(Msg.diag_duplicate))
        }
        cancelSelectionTimer()
        if (!press.keyboard && hotkeysEnabled()) {
            val modifier = press.binding.modifier().takeUnless { action == InputAction.SELECT }
            if (modifier != null) {
                val alreadyHeld = held.filter { it.press.device == press.device && it.modifier != null }
                val buttonHeld = held.any { it.press.device == press.device && it.press.binding.hotkeyButton() != null }
                alreadyHeld.forEach { it.modifierTapContext = null }
                stopRepeating()
                val route = if (action == null) DiagnosticText(Msg.diag_modifier, modifier)
                    else DiagnosticText(Msg.diag_tap, modifier, DiagnosticText(action.label))
                held.add(Held(press, mutableSetOf(press.binding), action, true, null,
                    modifier = modifier, modifierTapContext = repeatContext.takeIf { alreadyHeld.isEmpty() && !buttonHeld },
                    route = route))
                return InputResult(true, action, reason = route)
            }
            val button = press.binding.hotkeyButton()
            val modifiers = held.filter { it.press.device == press.device && it.modifier != null }
            if (button != null && modifiers.isNotEmpty()) {
                modifiers.forEach { it.modifierTapContext = null }
                val hotkey = modifiers.singleOrNull()?.modifier?.let { Hotkey(it, button) }
                val shortcut = hotkey?.let { layout.hotkeyAction(press.profile, it) }
                val detail = when {
                    hotkey == null -> DiagnosticText(Msg.diag_blocked)
                    shortcut == null -> DiagnosticText(Msg.diag_empty, hotkey.label)
                    mode == InputMode.DIAGNOSTICS -> DiagnosticText(Msg.diag_test, hotkey.label, DiagnosticText(shortcut.label))
                    mode == InputMode.BROWSER && onHotkey?.invoke(shortcut) == true -> DiagnosticText(Msg.diag_run, hotkey.label, DiagnosticText(shortcut.label))
                    else -> DiagnosticText(Msg.diag_denied, hotkey.label, DiagnosticText(shortcut.label))
                }
                held.add(Held(press, mutableSetOf(press.binding), null, true, null, route = detail))
                return InputResult(true, null, reason = detail, hotkey = shortcut)
            }
        }

        val canExecute = when (mode) {
            InputMode.BROWSER, InputMode.PRACTICE -> true
            InputMode.SETTINGS, InputMode.REVIEW -> settingsNavigation || action == InputAction.BACK
            InputMode.DIAGNOSTICS, InputMode.LEARNING -> false
        }
        if (canExecute && action == InputAction.SELECT &&
            held.any { it.executed && it.action == InputAction.SELECT }
        ) {
            held.add(Held(press, mutableSetOf(press.binding), action, consumed = true, nextRepeat = null, executed = true))
            return InputResult(true, action)
        }
        val context = repeatContext
        val executed = canExecute && action != null && perform(action)
        if (mode != origin) {
            held.add(Held(press, mutableSetOf(press.binding), null, true, null, route = DiagnosticText(Msg.diag_mode_guard)))
            return InputResult(true, action, reason = DiagnosticText(Msg.diag_mode))
        }
        val consumed = isolated || executed || managedNavigation
        var next: Long? = null
        if (context == repeatContext && executed && action?.repeatable == true) {
            val reversing = action.isVerticalNavigation() && held.any {
                it.action != action && it.action.isVerticalNavigation() && it.nextRepeat != null
            }
            next = time + if (reversing) DIRECTION_REPEAT_INTERVAL_MS else 350L
            if (action.isVerticalNavigation()) {
                held.forEach { if (it.action.isVerticalNavigation()) it.nextRepeat = null }
            }
        }
        if (executed && action == InputAction.SELECT && held.isEmpty() && context == repeatContext &&
            onSelectionHeld != null && (mode == InputMode.BROWSER || mode == InputMode.PRACTICE)
        ) selectionAt = time + 2_500
        held.add(Held(press, mutableSetOf(press.binding), action, consumed, next, executed))
        val candidate = if (origin == InputMode.LEARNING && allowCapture && press.profile != null) press else null
        return InputResult(consumed, action, candidate, when {
            executed -> DiagnosticText(Msg.diag_executed)
            isolated -> DiagnosticText(Msg.diag_isolated)
            managedNavigation -> DiagnosticText(Msg.diag_ignored)
            action == null -> DiagnosticText(Msg.diag_unmapped)
            else -> DiagnosticText(Msg.diag_delegated)
        })
    }

    private fun InputAction?.isVerticalNavigation() = this == InputAction.MOVE_UP || this == InputAction.MOVE_DOWN

    private fun hotkeysEnabled(): Boolean = mode != InputMode.LEARNING

    fun repeat(time: Long) {
        if (mode != InputMode.BROWSER && mode != InputMode.PRACTICE && mode != InputMode.SETTINGS && mode != InputMode.REVIEW) return
        held.forEach {
            val due = it.nextRepeat
            if (due != null && due <= time && it.action != null) {
                val context = repeatContext
                val executed = perform(it.action)
                it.nextRepeat = if (executed && context == repeatContext) time + DIRECTION_REPEAT_INTERVAL_MS else null
                it.repeating = it.nextRepeat != null
            }
        }
    }

    fun owns(press: InputPress): Boolean = held.any {
        it.consumed && it.press.device == press.device && it.press.binding.equivalent(press.binding)
    }

    fun isActionHeld(action: InputAction): Boolean = held.any { it.executed && it.action == action }

    fun cancelSelectionTimer() {
        selectionAt = null
    }

    fun fireSelectionTimer(time: Long) {
        val due = selectionAt ?: return
        if (due <= time) {
            cancelSelectionTimer()
            onSelectionHeld?.invoke()
        }
    }

    fun stopRepeating() {
        repeatContext++
        cancelSelectionTimer()
        held.forEach { it.nextRepeat = null }
    }

    fun verticalRepeatDirection(): Int {
        for (press in held) {
            if (press.nextRepeat != null && press.repeating) {
                when (press.action) {
                    InputAction.MOVE_UP -> return -1
                    InputAction.MOVE_DOWN -> return 1
                    else -> Unit
                }
            }
        }
        return 0
    }

    fun pageRepeatDirection(): Int = when (held.lastOrNull {
        it.nextRepeat != null && it.repeating && (it.action == InputAction.PAGE_UP || it.action == InputAction.PAGE_DOWN)
    }?.action) {
        InputAction.PAGE_UP -> -1
        InputAction.PAGE_DOWN -> 1
        else -> 0
    }

    fun stopOppositePageRepeating(direction: Int) {
        val opposite = if (direction > 0) InputAction.PAGE_UP else InputAction.PAGE_DOWN
        held.forEach { if (it.action == opposite) it.nextRepeat = null }
    }

    fun stopVerticalRepeating() {
        held.forEach { if (it.action.isVerticalNavigation()) it.nextRepeat = null }
    }

    fun hasRepeat(): Boolean = nextRepeatAt() != null

    fun nextRepeatAt(): Long? {
        var next: Long? = null
        for (press in held) {
            val deadline = press.nextRepeat ?: continue
            if (next == null || deadline < next) next = deadline
        }
        return next
    }

    fun reset(device: Int? = null) {
        cancelSelectionTimer()
        val removed = held.filter { device == null || it.press.device == device }
        held.removeAll(removed.toSet())
        released.removeAll { device == null || it.press.device == device }
        removed.distinctBy { it.action to it.executed }.forEach(::notifyRelease)
    }

    // Keep ownership across an editor exit until physical release, without executing the old action.
    fun disarmHeldInputs() {
        stopRepeating()
        for (index in held.indices) {
            val press = held[index]
            held[index] = Held(press.press, press.bindings, null, true, null,
                dualRepresentation = press.dualRepresentation, route = DiagnosticText(Msg.diag_guard))
        }
    }

    private fun InputBinding.crossesAxis(other: InputBinding): Boolean = (axis >= 0) != (other.axis >= 0)

    private fun notifyRelease(press: Held) {
        val action = press.action ?: return
        if (press.executed && held.none { it.executed && it.action == action }) {
            onActionReleased?.invoke(action)
        }
    }
}

private fun InputBinding.ownsUiNavigation(): Boolean = hotkeyButton() != null ||
    key in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
    key in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 ||
    key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_TAB ||
    key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER ||
    key == KeyEvent.KEYCODE_PAGE_UP || key == KeyEvent.KEYCODE_PAGE_DOWN || key == KeyEvent.KEYCODE_SPACE

internal class DiagnosticExitChord {
    private val held = mutableMapOf<Int, MutableSet<Int>>()
    private val armed = mutableSetOf<Int>()

    fun handle(device: Int, key: Int, down: Boolean, repeated: Boolean): Boolean {
        if (key != android.view.KeyEvent.KEYCODE_BUTTON_START && key != android.view.KeyEvent.KEYCODE_BUTTON_SELECT) return false
        if (down) {
            if (!repeated && held.getOrPut(device, ::mutableSetOf).apply { add(key) }.size == 2) armed.add(device)
            return false
        }
        val keys = held[device] ?: return false
        keys.remove(key)
        if (keys.isNotEmpty()) return false
        held.remove(device)
        return armed.remove(device)
    }

    fun reset(device: Int? = null) {
        if (device == null) {
            held.clear()
            armed.clear()
        } else {
            held.remove(device)
            armed.remove(device)
        }
    }
}

/** A direction is armed only after a sample in its neutral zone. */
internal class AxisLatch {
    private var armed = false
    private var neutral = false
    val awaitingNeutral: Boolean get() = !armed
    var deflected: Boolean = false
        private set
    var direction: Int = 0
        private set

    fun beginCapture() {
        // A neutral sample already observed still applies until the axis leaves neutral.
        if (!neutral) armed = false
    }

    fun sample(value: Float): Int {
        if (!value.isFinite()) return direction
        neutral = value in -0.35f..0.35f
        deflected = !neutral
        if (direction != 0 && value * direction > 0.35f) return direction
        if (neutral) {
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
