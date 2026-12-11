package com.famicombro.pocketcommander.ui

import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.BindingDraft
import com.famicombro.pocketcommander.input.ControllerProfile
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputBinding
import com.famicombro.pocketcommander.input.InputLayout
import com.famicombro.pocketcommander.input.InputMode
import com.famicombro.pocketcommander.input.Hotkey
import com.famicombro.pocketcommander.input.HotkeyAction
import com.famicombro.pocketcommander.input.HotkeyModifier
import com.famicombro.pocketcommander.input.defaultBindings
import com.famicombro.pocketcommander.input.keyboardBindings

private enum class SettingsPage { HOME, LAYOUT, PROFILES, EDIT, RESTORE_ONE, RESET, RESET_ALL, HOTKEYS, HOTKEY_EDIT, HOTKEY_RESET }

@Composable
internal fun InputSettingsScreen(input: AndroidInputAdapter, modifier: Modifier = Modifier) {
    var page by remember { mutableStateOf(SettingsPage.HOME) }
    var selected by remember { mutableStateOf<ControllerProfile?>(null) }
    var edit by remember { mutableStateOf<InputAction?>(null) }
    var hotkeyEdit by remember { mutableStateOf<Hotkey?>(null) }
    var draft by remember { mutableStateOf<BindingDraft?>(null) }
    val devices = input.devices
    val controller = devices.firstOrNull { it.profile == selected }
        ?: if (selected == null) devices.firstOrNull { it.profile == input.activeProfile }
            ?: devices.firstOrNull() else null
    val profile = selected ?: controller?.profile
    val keyboard = controller?.keyboard == true

    if (input.mode == InputMode.PRACTICE) {
        ControllerPlaygroundScreen(input, modifier)
        return
    }

    val setup = draft
    if (setup != null) {
        ControllerSetupScreen(
            input, setup, onDraft = { draft = it },
            onExit = {
                draft = null
                input.show(InputMode.SETTINGS)
            },
            modifier = modifier
        )
        return
    }

    val learning = input.learning
    if (learning != null) {
        val candidate = input.candidate
        val conflict = input.conflict()
        LaunchedEffect(input.candidateReleased, input.ambiguous) {
            if (input.candidateReleased || input.ambiguous) input.show(InputMode.REVIEW)
        }
        ControlList(
            input,
            stringResource(R.string.input_wait),
            buildList {
                if (input.ambiguous) add(ControlOption(stringResource(R.string.input_ambiguous)))
                if (candidate != null) add(ControlOption(candidate.binding.friendlyName()))
                else if (!input.ambiguous) add(ControlOption(stringResource(R.string.input_neutral)))
                if (conflict != null) add(ControlOption(
                    stringResource(R.string.input_conflict, stringResource(conflict.label))
                ))
                if (candidate != null && input.candidateReleased) {
                    add(ControlOption(stringResource(
                        if (conflict == null) R.string.input_confirm else R.string.input_replace
                    ), icon = R.drawable.ic_context_select_all) { input.confirm() })
                }
                add(ControlOption("Повторить", icon = R.drawable.ic_context_rename) { input.learn(learning, profile) })
                add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { input.show(InputMode.SETTINGS) })
            },
            onBack = { input.show(InputMode.SETTINGS) },
            modifier = modifier,
            hint = stringResource(learning.label)
        )
        return
    }

    val selectedAction = edit
    val options = when (page) {
        SettingsPage.HOME -> buildList {
            add(ControlOption(
                controller?.name ?: stringResource(R.string.input_no_device),
                if (profile != null && input.layout.overrides(profile).isNotEmpty()) "Пользовательская раскладка"
                else if (keyboard) "Стандартная клавиатура" else "Стандартный геймпад Android"
            ))
            if (controller != null) add(ControlOption("Быстрая настройка", icon = R.drawable.ic_toolbar_settings) {
                selected = controller.profile
                draft = BindingDraft(controller.profile, controller.keyboard, input.layout)
            })
            add(ControlOption("Раскладка кнопок", icon = R.drawable.ic_toolbar_display) { page = SettingsPage.LAYOUT })
            add(ControlOption(stringResource(R.string.hotkey_settings), icon = R.drawable.ic_context_select_all) {
                selected = profile
                page = SettingsPage.HOTKEYS
            })
            add(ControlOption("Проверка управления", icon = R.drawable.ic_context_open_with) { input.startPractice(null) })
            add(ControlOption("Профили контроллеров", icon = R.drawable.ic_context_open_folder) { page = SettingsPage.PROFILES })
            add(ControlOption(stringResource(R.string.input_reset), icon = R.drawable.ic_context_clear_selection) {
                page = SettingsPage.RESET
            })
            add(ControlOption(stringResource(R.string.input_diagnostics), icon = R.drawable.ic_toolbar_search) { input.show(InputMode.DIAGNOSTICS) })
        }
        SettingsPage.PROFILES -> buildList {
            add(ControlOption(stringResource(R.string.input_choose_device)))
            add(ControlOption("Выбирать устройство автоматически", icon = R.drawable.ic_toolbar_settings) { selected = null; page = SettingsPage.HOME })
            devices.forEach { device ->
                add(ControlOption(device.name, if (device.profile == profile) "Активный профиль" else null,
                    icon = R.drawable.ic_context_open_with) {
                    selected = device.profile
                    page = SettingsPage.HOME
                })
            }
            val offline = input.layout.profileIds().filter { saved -> devices.none { it.profile == saved } }
            offline.forEachIndexed { index, saved ->
                add(ControlOption("Сохранённый профиль ${index + 1}", "Устройство отключено", icon = R.drawable.ic_home_document) {
                    selected = saved
                    page = SettingsPage.HOME
                })
            }
        }
        SettingsPage.LAYOUT -> buildList {
            val groups = listOf(
                "Навигация" to listOf(InputAction.MOVE_UP, InputAction.MOVE_DOWN, InputAction.PAGE_UP, InputAction.PAGE_DOWN),
                "Действия с файлами" to listOf(InputAction.OPEN, InputAction.BACK, InputAction.CONTEXT_MENU, InputAction.SELECT),
                "Управление приложением" to listOf(InputAction.PANEL_ONE, InputAction.PANEL_TWO,
                    InputAction.FOCUS_TOOLBAR, InputAction.OPEN_APP_MENU)
            )
            for ((group, actions) in groups) {
                add(ControlOption(group))
                for (action in actions) {
                    val label = stringResource(action.label)
                    val value = bindingName(input.layout, profile, keyboard, action)
                    add(if (profile == null) ControlOption(label, value, action.settingsIcon()) else ControlOption(label, value, action.settingsIcon()) {
                        edit = action; page = SettingsPage.EDIT
                    })
                }
            }
        }
        SettingsPage.EDIT -> buildList {
            if (profile != null && selectedAction != null) {
                if (controller != null) add(ControlOption("Переназначить", icon = R.drawable.ic_context_rename) {
                    input.learn(selectedAction, profile)
                })
                add(ControlOption(stringResource(R.string.input_remove), icon = R.drawable.ic_context_clear_selection) {
                    input.remove(profile, selectedAction); page = SettingsPage.LAYOUT
                })
                if (controller != null) add(ControlOption("Вернуть стандартное назначение", icon = R.drawable.ic_toolbar_settings) { page = SettingsPage.RESTORE_ONE })
            }
            add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { page = SettingsPage.LAYOUT })
        }
        SettingsPage.RESTORE_ONE -> buildList {
            if (profile != null && selectedAction != null) {
                val conflict = input.layout.restoreConflict(profile, selectedAction, keyboard)
                if (conflict != null) add(ControlOption(stringResource(
                    R.string.input_conflict, stringResource(conflict.label)
                )))
                add(ControlOption(if (conflict == null) "Восстановить" else "Заменить назначение", icon = R.drawable.ic_toolbar_settings) {
                    input.restore(profile, selectedAction, keyboard); page = SettingsPage.LAYOUT
                })
            }
            add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { page = SettingsPage.EDIT })
        }
        SettingsPage.RESET -> buildList {
            if (profile != null) add(ControlOption(stringResource(R.string.input_reset_profile), icon = R.drawable.ic_toolbar_settings) {
                input.resetLayout(profile); page = SettingsPage.HOME
            })
            add(ControlOption(stringResource(R.string.input_reset_all), icon = R.drawable.ic_context_clear_selection) {
                page = SettingsPage.RESET_ALL
            })
            add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { page = SettingsPage.HOME })
        }
        SettingsPage.RESET_ALL -> buildList {
            add(ControlOption(stringResource(R.string.input_reset_all_confirm)))
            add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { page = SettingsPage.RESET })
            add(ControlOption(stringResource(R.string.input_confirm_reset), icon = R.drawable.ic_context_clear_selection) {
                input.resetAllLayouts()
                page = SettingsPage.HOME
            })
        }
        SettingsPage.HOTKEYS -> buildList {
            add(ControlOption(controller?.name ?: if (profile == null) stringResource(R.string.input_no_device)
                else stringResource(R.string.hotkey_offline_profile)))
            for (modifier in HotkeyModifier.entries) {
                add(ControlOption(if (modifier == HotkeyModifier.L2) "L2 · Fn1" else "R2 · Fn2"))
                val selectionUsesTrigger = profile != null &&
                    input.layout.overrides(profile)[InputAction.SELECT]?.modifier() == modifier
                if (selectionUsesTrigger) {
                    add(ControlOption(stringResource(R.string.hotkey_trigger_selection, modifier.name)))
                } else if (profile != null && input.layout.overrides(profile).values.any { it?.modifier() == modifier }) {
                    add(ControlOption(stringResource(R.string.hotkey_trigger_tap, modifier.name)))
                }
                for (hotkey in Hotkey.all.filter { it.modifier == modifier }) {
                    val action = input.layout.hotkeyAction(profile, hotkey)
                    val label = stringResource(action?.label ?: R.string.input_unassigned)
                    add(ControlOption(hotkey.label, label, R.drawable.ic_context_select_all, choose = if (profile == null || keyboard) null else ({
                        hotkeyEdit = hotkey
                        page = SettingsPage.HOTKEY_EDIT
                    })))
                }
            }
            if (profile != null && !keyboard) {
                add(ControlOption(stringResource(R.string.hotkey_reset), icon = R.drawable.ic_context_clear_selection) { page = SettingsPage.HOTKEY_RESET })
            }
        }
        SettingsPage.HOTKEY_EDIT -> buildList {
            val hotkey = hotkeyEdit
            if (profile != null && hotkey != null) {
                for (action in HotkeyAction.entries + listOf(null)) {
                    val label = stringResource(action?.label ?: R.string.input_unassigned)
                    val assigned = input.layout.hotkeyAction(profile, hotkey) == action
                    add(ControlOption(if (assigned) "✓ $label" else label, icon = action.hotkeySettingsIcon()) {
                        input.assignHotkey(profile, hotkey, action)
                        page = SettingsPage.HOTKEYS
                    })
                }
            }
            add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { page = SettingsPage.HOTKEYS })
        }
        SettingsPage.HOTKEY_RESET -> buildList {
            if (profile != null) add(ControlOption(stringResource(R.string.input_confirm_reset), icon = R.drawable.ic_context_clear_selection) {
                input.resetHotkeys(profile)
                page = SettingsPage.HOTKEYS
            })
            add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { page = SettingsPage.HOTKEYS })
        }
    }

    val title = when (page) {
        SettingsPage.HOME -> stringResource(R.string.input_settings)
        SettingsPage.LAYOUT -> "Раскладка кнопок"
        SettingsPage.PROFILES -> "Профили контроллеров"
        SettingsPage.RESET -> stringResource(R.string.input_reset)
        SettingsPage.RESET_ALL -> stringResource(R.string.input_reset_all)
        SettingsPage.RESTORE_ONE -> "Стандартное назначение"
        SettingsPage.EDIT -> if (selectedAction != null) stringResource(selectedAction.label) else "Назначение"
        SettingsPage.HOTKEYS -> stringResource(R.string.hotkey_settings)
        SettingsPage.HOTKEY_EDIT -> hotkeyEdit?.label ?: stringResource(R.string.hotkey_settings)
        SettingsPage.HOTKEY_RESET -> stringResource(R.string.hotkey_reset)
    }
    ControlList(input, title, options, onBack = {
        when (page) {
            SettingsPage.HOME -> input.show(InputMode.BROWSER)
            SettingsPage.EDIT -> page = SettingsPage.LAYOUT
            SettingsPage.RESTORE_ONE -> page = SettingsPage.EDIT
            SettingsPage.RESET_ALL -> page = SettingsPage.RESET
            SettingsPage.HOTKEY_EDIT, SettingsPage.HOTKEY_RESET -> page = SettingsPage.HOTKEYS
            else -> page = SettingsPage.HOME
        }
    }, modifier = modifier)
}

private fun InputAction.settingsIcon(): Int = when (this) {
    InputAction.MOVE_UP, InputAction.PAGE_UP -> R.drawable.ic_favorite_up
    InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> R.drawable.ic_favorite_down
    InputAction.OPEN -> R.drawable.ic_context_open_folder
    InputAction.BACK -> R.drawable.ic_context_go_to_folder
    InputAction.CONTEXT_MENU, InputAction.OPEN_APP_MENU -> R.drawable.ic_toolbar_settings
    InputAction.SELECT -> R.drawable.ic_context_select_all
    InputAction.PANEL_ONE, InputAction.PANEL_TWO, InputAction.FOCUS_TOOLBAR -> R.drawable.ic_toolbar_display
}

private fun HotkeyAction?.hotkeySettingsIcon(): Int = when (this) {
    HotkeyAction.HOME -> R.drawable.ic_home
    HotkeyAction.FAVORITES -> R.drawable.ic_favorite_star
    HotkeyAction.REFRESH -> R.drawable.ic_toolbar_sources
    HotkeyAction.SEARCH -> R.drawable.ic_toolbar_search
    HotkeyAction.TOGGLE_PANELS, HotkeyAction.FOCUS_TOOLBAR -> R.drawable.ic_toolbar_display
    HotkeyAction.HISTORY_BACK, HotkeyAction.HISTORY_FORWARD -> R.drawable.ic_context_go_to_folder
    HotkeyAction.QUICK_COPY -> R.drawable.ic_context_copy
    HotkeyAction.QUICK_MOVE -> R.drawable.ic_context_cut
    HotkeyAction.SELECT_EXTENSION -> R.drawable.ic_context_select_extension
    HotkeyAction.PASTE -> R.drawable.ic_context_paste
    HotkeyAction.CREATE_FOLDER -> R.drawable.ic_context_new_folder
    HotkeyAction.RENAME -> R.drawable.ic_context_rename
    HotkeyAction.DELETE -> R.drawable.ic_context_delete
    HotkeyAction.APP_MENU -> R.drawable.ic_toolbar_settings
    HotkeyAction.CLEAR_SELECTION -> R.drawable.ic_context_clear_selection
    HotkeyAction.SELECT_ALL -> R.drawable.ic_context_select_all
    HotkeyAction.PROPERTIES -> R.drawable.ic_context_info
    null -> R.drawable.ic_context_clear_selection
}

@Composable
internal fun bindingName(layout: InputLayout, profile: ControllerProfile?, keyboard: Boolean, action: InputAction): String {
    return layout.bindingFor(profile, keyboard, action)?.friendlyName() ?: stringResource(R.string.input_unassigned)
}

internal fun AndroidInputAdapter.cancelLabel(): String {
    val active = activeInput
    val fallback = devices.firstOrNull { !it.keyboard } ?: devices.firstOrNull()
    val button = layout.bindingFor(active?.profile ?: fallback?.profile,
        active?.keyboard ?: (fallback?.keyboard == true), InputAction.BACK)?.friendlyName()
    return button?.let { "Отмена ($it)" } ?: "Отмена"
}

internal fun InputLayout.bindingFor(profile: ControllerProfile?, keyboard: Boolean, action: InputAction): InputBinding? {
    val overrides = profile?.let(::overrides).orEmpty()
    return if (action in overrides) overrides[action]
    else (if (keyboard) keyboardBindings else defaultBindings)[action]
}

internal fun InputBinding.friendlyName(): String {
    if (axis >= 0) {
        val sign = if (direction < 0) "−" else "+"
        return when (axis) {
            MotionEvent.AXIS_HAT_X -> if (direction < 0) "Крестовина влево" else "Крестовина вправо"
            MotionEvent.AXIS_HAT_Y -> if (direction < 0) "Крестовина вверх" else "Крестовина вниз"
            MotionEvent.AXIS_LTRIGGER -> "Левый курок"
            MotionEvent.AXIS_RTRIGGER -> "Правый курок"
            MotionEvent.AXIS_X -> "Левый стик по горизонтали $sign"
            MotionEvent.AXIS_Y -> "Левый стик по вертикали $sign"
            MotionEvent.AXIS_Z -> "Правый стик по горизонтали $sign"
            MotionEvent.AXIS_RZ -> "Правый стик по вертикали $sign"
            else -> "Направление $sign"
        }
    }
    return when (key) {
        KeyEvent.KEYCODE_DPAD_UP -> "↑"
        KeyEvent.KEYCODE_DPAD_DOWN -> "↓"
        KeyEvent.KEYCODE_DPAD_LEFT -> "←"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "→"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "Левый стик"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "Правый стик"
        KeyEvent.KEYCODE_PAGE_UP -> "Page Up"
        KeyEvent.KEYCODE_PAGE_DOWN -> "Page Down"
        KeyEvent.KEYCODE_ESCAPE -> "Esc"
        KeyEvent.KEYCODE_SPACE -> "Пробел"
        else -> KeyEvent.keyCodeToString(key).removePrefix("KEYCODE_").removePrefix("BUTTON_").replace('_', ' ')
    }
}
