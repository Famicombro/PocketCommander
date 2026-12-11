package com.famicombro.pocketcommander.input

import android.view.KeyEvent
import com.famicombro.pocketcommander.R

internal enum class HotkeyModifier { L2, R2 }

internal enum class HotkeyButton(val label: String, val key: Int) {
    UP("↑", KeyEvent.KEYCODE_DPAD_UP), DOWN("↓", KeyEvent.KEYCODE_DPAD_DOWN),
    LEFT("←", KeyEvent.KEYCODE_DPAD_LEFT), RIGHT("→", KeyEvent.KEYCODE_DPAD_RIGHT),
    A("A", KeyEvent.KEYCODE_BUTTON_A), B("B", KeyEvent.KEYCODE_BUTTON_B),
    X("X", KeyEvent.KEYCODE_BUTTON_X), Y("Y", KeyEvent.KEYCODE_BUTTON_Y),
    SELECT("SELECT", KeyEvent.KEYCODE_BUTTON_SELECT)
}

internal enum class HotkeyAction(val label: Int) {
    HOME(R.string.home_title), FAVORITES(R.string.favorite_menu), REFRESH(R.string.browser_refresh),
    SEARCH(R.string.browser_search), TOGGLE_PANELS(R.string.hotkey_toggle_panels),
    QUICK_COPY(R.string.hotkey_quick_copy), QUICK_MOVE(R.string.hotkey_quick_move),
    SELECT_EXTENSION(R.string.hotkey_select_extension), FOCUS_TOOLBAR(R.string.input_focus_toolbar),
    HISTORY_BACK(R.string.browser_history_back), HISTORY_FORWARD(R.string.browser_history_forward),
    PASTE(R.string.context_paste), CREATE_FOLDER(R.string.context_create_folder),
    RENAME(R.string.context_rename), DELETE(R.string.context_delete),
    APP_MENU(R.string.input_app_menu), CLEAR_SELECTION(R.string.context_clear_selection),
    SELECT_ALL(R.string.context_select_all), PROPERTIES(R.string.context_properties)
}

internal data class Hotkey(val modifier: HotkeyModifier, val button: HotkeyButton) {
    val label get() = "$modifier + ${button.label}"
    val storageKey get() = "${modifier.name}_${button.name}"

    val standard: HotkeyAction? get() = when (modifier) {
        HotkeyModifier.L2 -> when (button) {
            HotkeyButton.UP -> HotkeyAction.RENAME
            HotkeyButton.DOWN -> HotkeyAction.DELETE
            HotkeyButton.A -> HotkeyAction.PASTE
            HotkeyButton.B -> HotkeyAction.CREATE_FOLDER
            HotkeyButton.X -> HotkeyAction.QUICK_MOVE
            HotkeyButton.Y -> HotkeyAction.QUICK_COPY
            else -> null
        }
        HotkeyModifier.R2 -> when (button) {
            HotkeyButton.UP -> HotkeyAction.REFRESH
            HotkeyButton.DOWN -> HotkeyAction.PROPERTIES
            HotkeyButton.LEFT -> HotkeyAction.HISTORY_BACK
            HotkeyButton.RIGHT -> HotkeyAction.HISTORY_FORWARD
            HotkeyButton.A -> HotkeyAction.APP_MENU
            HotkeyButton.B -> HotkeyAction.CLEAR_SELECTION
            HotkeyButton.X -> HotkeyAction.SELECT_ALL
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

internal fun migrateFactoryHotkeys(version: Int, stored: Map<Hotkey, HotkeyAction?>): Map<Hotkey, HotkeyAction?> {
    val rename = Hotkey(HotkeyModifier.L2, HotkeyButton.UP)
    return if (version < 3 && stored[rename] == HotkeyAction.FOCUS_TOOLBAR) stored - rename else stored
}
