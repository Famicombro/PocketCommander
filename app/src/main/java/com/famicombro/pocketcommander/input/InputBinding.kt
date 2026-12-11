package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import android.view.MotionEvent

internal data class ControllerProfile(val descriptor: String, val vendor: Int, val product: Int)

internal data class InputBinding(
    val source: Int,
    val key: Int = 0,
    val scan: Int = 0,
    val axis: Int = -1,
    val direction: Int = 0
) {
    private val dpad: Int?
        get() = when {
            axis == MotionEvent.AXIS_HAT_X && direction < 0 -> KeyEvent.KEYCODE_DPAD_LEFT
            axis == MotionEvent.AXIS_HAT_X && direction > 0 -> KeyEvent.KEYCODE_DPAD_RIGHT
            axis == MotionEvent.AXIS_HAT_Y && direction < 0 -> KeyEvent.KEYCODE_DPAD_UP
            axis == MotionEvent.AXIS_HAT_Y && direction > 0 -> KeyEvent.KEYCODE_DPAD_DOWN
            axis == -1 && key in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT -> key
            else -> null
        }

    fun equivalent(other: InputBinding): Boolean = this == other ||
        (dpad != null && dpad == other.dpad) ||
        (modifier() != null && modifier() == other.modifier())

    fun modifier(): HotkeyModifier? = when {
        axis == MotionEvent.AXIS_LTRIGGER && direction > 0 || axis == -1 && key == KeyEvent.KEYCODE_BUTTON_L2 -> HotkeyModifier.L2
        axis == MotionEvent.AXIS_RTRIGGER && direction > 0 || axis == -1 && key == KeyEvent.KEYCODE_BUTTON_R2 -> HotkeyModifier.R2
        else -> null
    }

    fun hotkeyButton(): HotkeyButton? = HotkeyButton.entries.firstOrNull {
        it.key == (dpad ?: key.takeIf { axis == -1 })
    }

    fun matchesDefault(other: InputBinding): Boolean =
        equivalent(other) || (axis == -1 && other.axis == -1 && key == other.key)

    // A moved factory key has no source or scan code. Keep matching it across events from this profile.
    fun matchesAssignment(press: InputBinding): Boolean =
        equivalent(press) || (source == 0 && scan == 0 && axis == -1 && matchesDefault(press))

    fun label(): String = if (axis >= 0) {
        "${MotionEvent.axisToString(axis)} ${if (direction < 0) "−" else "+"} · source 0x${source.toString(16)}"
    } else {
        "${KeyEvent.keyCodeToString(key)} · scan $scan · source 0x${source.toString(16)}"
    }
}

internal fun isBindableKey(code: Int): Boolean = when (code) {
    KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_BACK,
    KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP,
    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
    KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_RECENT_APPS, KeyEvent.KEYCODE_ASSIST,
    KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_CALL,
    KeyEvent.KEYCODE_ENDCALL, KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_SYSRQ,
    KeyEvent.KEYCODE_BRIGHTNESS_DOWN, KeyEvent.KEYCODE_BRIGHTNESS_UP -> false
    else -> code in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE || code in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 || code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER ||
        code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ||
        code in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 || code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_ENTER ||
        code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_SPACE || code == KeyEvent.KEYCODE_TAB ||
        code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_PAGE_DOWN
}

internal val defaultBindings = mapOf(
    InputAction.MOVE_UP to KeyEvent.KEYCODE_DPAD_UP,
    InputAction.MOVE_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
    InputAction.OPEN to KeyEvent.KEYCODE_BUTTON_A,
    InputAction.BACK to KeyEvent.KEYCODE_BUTTON_B,
    InputAction.CONTEXT_MENU to KeyEvent.KEYCODE_BUTTON_X,
    InputAction.SELECT to KeyEvent.KEYCODE_BUTTON_Y,
    InputAction.PANEL_ONE to KeyEvent.KEYCODE_BUTTON_L1,
    InputAction.PANEL_TWO to KeyEvent.KEYCODE_BUTTON_R1,
    InputAction.PAGE_UP to KeyEvent.KEYCODE_DPAD_LEFT,
    InputAction.PAGE_DOWN to KeyEvent.KEYCODE_DPAD_RIGHT,
    InputAction.FOCUS_TOOLBAR to KeyEvent.KEYCODE_BUTTON_START
).mapValues { InputBinding(0, key = it.value) }

internal val keyboardBindings = mapOf(
    InputAction.MOVE_UP to KeyEvent.KEYCODE_DPAD_UP,
    InputAction.MOVE_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
    InputAction.PAGE_UP to KeyEvent.KEYCODE_PAGE_UP,
    InputAction.PAGE_DOWN to KeyEvent.KEYCODE_PAGE_DOWN,
    InputAction.OPEN to KeyEvent.KEYCODE_ENTER,
    InputAction.BACK to KeyEvent.KEYCODE_ESCAPE,
    InputAction.SELECT to KeyEvent.KEYCODE_SPACE,
    InputAction.CONTEXT_MENU to KeyEvent.KEYCODE_F8,
    InputAction.PANEL_ONE to KeyEvent.KEYCODE_F1,
    InputAction.PANEL_TWO to KeyEvent.KEYCODE_F2,
    InputAction.OPEN_APP_MENU to KeyEvent.KEYCODE_F10
).mapValues { InputBinding(0, key = it.value) }

internal val requiredInputActions = setOf(InputAction.MOVE_UP, InputAction.MOVE_DOWN, InputAction.OPEN, InputAction.BACK)

internal enum class AssignmentIssue { NO_OLD_BUTTON, DUPLICATE, MODIFIER, REQUIRED }

internal sealed interface AssignmentPlan {
    data object Unchanged : AssignmentPlan
    data class Rejected(val issue: AssignmentIssue, val required: Set<InputAction> = emptySet()) : AssignmentPlan
    data class Ready(
        val layout: InputLayout, val displaced: InputAction? = null, val previous: InputBinding? = null
    ) : AssignmentPlan
}

internal fun migrateLegacyStart(overrides: Map<InputAction, InputBinding?>): Map<InputAction, InputBinding?> {
    val oldMenu = InputAction.OPEN_APP_MENU
    val toolbar = InputAction.FOCUS_TOOLBAR
    // Missing overrides used the old default. Explicit assignments and disables are user choices.
    if (toolbar in overrides) return overrides
    val startIsAssigned = overrides.values.any { it?.axis == -1 && it.key == KeyEvent.KEYCODE_BUTTON_START }
    return if (startIsAssigned || oldMenu in overrides) overrides + (toolbar to null) else overrides
}

internal class InputLayout(
    private val profiles: Map<ControllerProfile, Map<InputAction, InputBinding?>> = emptyMap(),
    private val hotkeys: Map<ControllerProfile, Map<Hotkey, HotkeyAction?>> = emptyMap()
) {
    fun overrides(profile: ControllerProfile): Map<InputAction, InputBinding?> = profiles[profile].orEmpty()

    fun action(profile: ControllerProfile?, binding: InputBinding, keyboard: Boolean = false): InputAction? {
        val custom = profiles[profile].orEmpty()
        return custom.entries.firstOrNull { it.value?.matchesAssignment(binding) == true }?.key
            ?: (if (keyboard) keyboardBindings else defaultBindings).entries.firstOrNull { it.key !in custom && binding.matchesDefault(it.value) }?.key
    }

    fun assign(profile: ControllerProfile, action: InputAction, binding: InputBinding, keyboard: Boolean = false): InputLayout {
        val conflict = action(profile, binding, keyboard)
        val changes = overrides(profile).toMutableMap()
        if (conflict != null && conflict != action) changes[conflict] = null
        changes[action] = binding
        return InputLayout(profiles + (profile to changes), hotkeys)
    }

    fun remove(profile: ControllerProfile, action: InputAction): InputLayout =
        InputLayout(profiles + (profile to (overrides(profile) + (action to null))), hotkeys)

    fun restoreConflict(profile: ControllerProfile, action: InputAction, keyboard: Boolean): InputAction? {
        val standard = (if (keyboard) keyboardBindings else defaultBindings)[action] ?: return null
        return overrides(profile).entries.firstOrNull {
            it.key != action && it.value?.matchesDefault(standard) == true
        }?.key
    }

    fun restore(profile: ControllerProfile, action: InputAction, keyboard: Boolean): InputLayout {
        val changes = (overrides(profile) - action).toMutableMap()
        restoreConflict(profile, action, keyboard)?.let { changes[it] = null }
        return InputLayout(profiles + (profile to changes), hotkeys)
    }

    fun replaceProfile(profile: ControllerProfile, source: InputLayout): InputLayout =
        InputLayout(profiles + (profile to source.overrides(profile)), hotkeys)

    fun reset(profile: ControllerProfile): InputLayout = InputLayout(profiles - profile, hotkeys)

    fun snapshots(): Map<ControllerProfile, Map<InputAction, InputBinding?>> = profiles

    fun profileIds(): Set<ControllerProfile> = profiles.keys + hotkeys.keys

    fun hotkeyOverrides(profile: ControllerProfile): Map<Hotkey, HotkeyAction?> = hotkeys[profile].orEmpty()

    fun hotkeyAction(profile: ControllerProfile?, hotkey: Hotkey): HotkeyAction? {
        val changes = hotkeys[profile].orEmpty()
        return if (hotkey in changes) changes[hotkey] else hotkey.standard
    }

    fun assignHotkey(profile: ControllerProfile, hotkey: Hotkey, action: HotkeyAction?): InputLayout =
        InputLayout(profiles, hotkeys + (profile to (hotkeyOverrides(profile) + (hotkey to action))))

    fun resetHotkeys(profile: ControllerProfile): InputLayout = InputLayout(profiles, hotkeys - profile)

    fun resetController(profile: ControllerProfile): InputLayout = InputLayout(profiles - profile, hotkeys - profile)

    fun hotkeyBlocked(profile: ControllerProfile?, modifier: HotkeyModifier): Boolean =
        profiles[profile]?.get(InputAction.SELECT)?.modifier() == modifier

    fun hotkeyDisabled(profile: ControllerProfile?, hotkey: Hotkey): Boolean =
        hotkeys[profile]?.let { hotkey in it && it[hotkey] == null } == true

    fun missingRequired(profile: ControllerProfile, keyboard: Boolean): Set<InputAction> {
        val custom = overrides(profile)
        val defaults = if (keyboard) keyboardBindings else defaultBindings
        return requiredInputActions.filterTo(mutableSetOf()) { action ->
            if (action in custom) custom[action]?.let { this.action(profile, it, keyboard) } != action
            else defaults[action] == null || restoreConflict(profile, action, keyboard) != null
        }
    }

    fun recoverRequired(profile: ControllerProfile, keyboard: Boolean): InputLayout {
        var result = this
        for (action in missingRequired(profile, keyboard)) {
            if (result.restoreConflict(profile, action, keyboard) == null) {
                result = result.restore(profile, action, keyboard)
            }
        }
        return result
    }

    fun lostRequired(next: InputLayout, profile: ControllerProfile, keyboard: Boolean): Set<InputAction> =
        next.missingRequired(profile, keyboard) - missingRequired(profile, keyboard)

    fun bindingFor(profile: ControllerProfile?, keyboard: Boolean, action: InputAction): InputBinding? {
        val custom = profiles[profile].orEmpty()
        return if (action in custom) custom[action] else (if (keyboard) keyboardBindings else defaultBindings)[action]
    }

    fun planAssignment(
        profile: ControllerProfile, target: InputAction, binding: InputBinding, keyboard: Boolean
    ): AssignmentPlan {
        val occupied = action(profile, binding, keyboard)
        if (occupied == target) return AssignmentPlan.Unchanged
        val previous = bindingFor(profile, keyboard, target)
        val next = if (occupied == null) {
            assign(profile, target, binding, keyboard)
        } else {
            if (previous == null || action(profile, previous, keyboard) != target) {
                return AssignmentPlan.Rejected(AssignmentIssue.NO_OLD_BUTTON)
            }
            val changes = overrides(profile) + mapOf(target to binding, occupied to previous)
            InputLayout(profiles + (profile to changes), hotkeys)
        }
        val assigned = next.overrides(profile).values.filterNotNull()
        if (assigned.indices.any { i ->
                assigned.take(i).any { it.matchesAssignment(assigned[i]) || assigned[i].matchesAssignment(it) }
            }) return AssignmentPlan.Rejected(AssignmentIssue.DUPLICATE)
        val missing = if (occupied == null) lostRequired(next, profile, keyboard)
            else next.missingRequired(profile, keyboard)
        if (missing.isNotEmpty()) return AssignmentPlan.Rejected(AssignmentIssue.REQUIRED, missing)
        if (!keyboard && HotkeyModifier.entries.any { modifier ->
                hotkeyBlocked(profile, modifier) != next.hotkeyBlocked(profile, modifier) &&
                    Hotkey.all.any { it.modifier == modifier && hotkeyAction(profile, it) != null }
            }) return AssignmentPlan.Rejected(AssignmentIssue.MODIFIER)
        return AssignmentPlan.Ready(next, occupied, previous.takeIf { occupied != null })
    }
}
