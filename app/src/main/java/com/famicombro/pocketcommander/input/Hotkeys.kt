package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import com.famicombro.pocketcommander.R

internal enum class HotkeyModifier { L2, R2 }

internal enum class HotkeyButton(val label: String, val key: Int) {
    UP("↑", KeyEvent.KEYCODE_DPAD_UP), DOWN("↓", KeyEvent.KEYCODE_DPAD_DOWN),
    LEFT("←", KeyEvent.KEYCODE_DPAD_LEFT), RIGHT("→", KeyEvent.KEYCODE_DPAD_RIGHT),
    A("A", KeyEvent.KEYCODE_BUTTON_A), B("B", KeyEvent.KEYCODE_BUTTON_B),
    X("X", KeyEvent.KEYCODE_BUTTON_X), Y("Y", KeyEvent.KEYCODE_BUTTON_Y)
}

internal enum class HotkeyAction(val label: Int) {
    HOME(R.string.home_title), FAVORITES(R.string.favorite_menu), REFRESH(R.string.browser_refresh),
    SEARCH(R.string.browser_search), TOGGLE_PANELS(R.string.hotkey_toggle_panels),
    QUICK_COPY(R.string.hotkey_quick_copy), QUICK_MOVE(R.string.hotkey_quick_move),
    SELECT_EXTENSION(R.string.hotkey_select_extension), FOCUS_TOOLBAR(R.string.input_focus_toolbar),
    HISTORY_BACK(R.string.browser_history_back), HISTORY_FORWARD(R.string.browser_history_forward)
}

internal data class Hotkey(val modifier: HotkeyModifier, val button: HotkeyButton) {
    val label get() = "$modifier + ${button.label}"
    val storageKey get() = "${modifier.name}_${button.name}"

    val standard: HotkeyAction? get() = when (modifier) {
        HotkeyModifier.L2 -> when (button) {
            HotkeyButton.DOWN -> HotkeyAction.HOME
            HotkeyButton.A -> HotkeyAction.FAVORITES
            HotkeyButton.B -> HotkeyAction.REFRESH
            HotkeyButton.X -> HotkeyAction.SEARCH
            HotkeyButton.Y -> HotkeyAction.TOGGLE_PANELS
            else -> null
        }
        HotkeyModifier.R2 -> when (button) {
            HotkeyButton.LEFT -> HotkeyAction.QUICK_COPY
            HotkeyButton.RIGHT -> HotkeyAction.QUICK_MOVE
            HotkeyButton.Y -> HotkeyAction.SELECT_EXTENSION
            else -> null
        }
    }

    companion object {
        val all = HotkeyModifier.entries.flatMap { modifier -> HotkeyButton.entries.map { Hotkey(modifier, it) } }
    }
}

internal fun encodeHotkeys(overrides: Map<Hotkey, HotkeyAction?>): Map<String, String?> =
    overrides.mapKeys { (hotkey, _) -> hotkey.storageKey }.mapValues { (_, action) -> action?.name }

internal fun decodeHotkeys(values: Map<String, String?>): Map<Hotkey, HotkeyAction?> = buildMap {
    for (hotkey in Hotkey.all) {
        if (hotkey.storageKey !in values) continue
        val name = values[hotkey.storageKey]
        if (name == null) put(hotkey, null)
        else HotkeyAction.entries.firstOrNull { it.name == name }?.let { put(hotkey, it) }
    }
}
