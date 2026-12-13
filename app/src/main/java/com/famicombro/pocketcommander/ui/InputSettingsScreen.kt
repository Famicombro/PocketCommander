package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.AssignmentIssue
import com.famicombro.pocketcommander.input.AssignmentPlan
import com.famicombro.pocketcommander.input.ConnectedController
import com.famicombro.pocketcommander.input.ControllerProfile
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputBinding
import com.famicombro.pocketcommander.input.InputLayout
import com.famicombro.pocketcommander.input.InputMode
import com.famicombro.pocketcommander.input.Hotkey
import com.famicombro.pocketcommander.input.HotkeyAction
import com.famicombro.pocketcommander.input.HotkeyModifier
import com.famicombro.pocketcommander.input.requiredInputActions
import kotlinx.coroutines.launch

private enum class SettingsPage { HOME, CURRENT, LAYOUT, DEVICE, EDIT, RESTORE_ONE, RESET, HOTKEYS, HOTKEY_EDIT }

internal val standardControlActions = listOf(
    InputAction.MOVE_UP, InputAction.MOVE_DOWN, InputAction.PAGE_UP, InputAction.PAGE_DOWN,
    InputAction.OPEN, InputAction.BACK, InputAction.CONTEXT_MENU, InputAction.SELECT,
    InputAction.PANEL_ONE, InputAction.PANEL_TWO, InputAction.FOCUS_TOOLBAR
)

@Composable
internal fun InputSettingsScreen(input: AndroidInputAdapter, modifier: Modifier = Modifier) {
    var page by remember { mutableStateOf(SettingsPage.HOME) }
    var selected by remember { mutableStateOf<ConnectedController?>(null) }
    var sessionDevice by remember { mutableStateOf<ConnectedController?>(null) }
    var deviceParent by remember { mutableStateOf(SettingsPage.LAYOUT) }
    var edit by remember { mutableStateOf<InputAction?>(null) }
    var hotkeyEdit by remember { mutableStateOf<Hotkey?>(null) }
    val editParent = if (edit == InputAction.OPEN_APP_MENU) SettingsPage.HOTKEYS else SettingsPage.LAYOUT
    val pageStates = rememberSaveableStateHolder()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var savingAssignment by remember { mutableStateOf(false) }
    var savingReset by remember { mutableStateOf(false) }
    val devices = input.devices
    val preferred = selected ?: devices.firstOrNull { it.profile == input.activeProfile } ?: devices.firstOrNull()
    val device = if (page == SettingsPage.HOME || page == SettingsPage.DEVICE) preferred else sessionDevice
    val controller = devices.firstOrNull { it.profile == device?.profile }
    val profile = device?.profile
    val keyboard = device?.keyboard == true
    val deviceLabel = device?.name ?: stringResource(R.string.input_no_device)
    val missing = profile?.let { input.layout.missingRequired(it, keyboard) }.orEmpty()

    fun explainRequired(actions: Set<InputAction>) {
        val names = actions.joinToString(", ") { resources.getString(it.label) }
        Toast.makeText(context, resources.getString(R.string.input_required_missing, names), Toast.LENGTH_LONG).show()
    }

    fun open(target: SettingsPage) {
        sessionDevice = preferred
        page = target
    }

    if (input.mode == InputMode.DIAGNOSTICS) {
        InputDiagnosticsScreen(input, modifier)
        return
    }

    if (input.mode == InputMode.PRACTICE) {
        ControllerPlaygroundScreen(input, modifier)
        return
    }

    val learning = input.learning
    if (learning != null) {
        val candidate = input.candidate
        val plan = input.assignmentPlan()
        val capturedModifier = candidate?.binding?.modifier()
        LaunchedEffect(input.candidateReleased, input.captureReady, input.ambiguous) {
            if (input.candidateReleased && input.captureReady || input.ambiguous) input.show(InputMode.REVIEW)
        }
        fun cancel() {
            if (!savingAssignment) input.show(InputMode.SETTINGS)
        }
        fun accept() {
            if (savingAssignment) return
            savingAssignment = true
            scope.launch {
                val saved = try { input.confirmAssignment() } finally { savingAssignment = false }
                if (saved) page = editParent
                else Toast.makeText(context, R.string.input_assignment_failure, Toast.LENGTH_SHORT).show()
            }
        }
        if (plan is AssignmentPlan.Ready && plan.displaced != null && candidate != null) {
            val newButton = candidate.binding.confirmationKeyName()
            val previous = requireNotNull(plan.previous)
            val cancelLabel = input.cancelLabel()
            val trigger = capturedModifier ?: previous.modifier()
            ControllerConfirmationDialog(input, stringResource(R.string.input_swap_title),
                stringResource(R.string.input_swap), cancelLabel, ::accept, ::cancel,
                busyLabel = if (savingAssignment) stringResource(R.string.input_saving) else null) {
                Text(stringResource(R.string.input_swap_in_use, newButton))
                Text(stringResource(R.string.input_swap_assignments), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.input_swap_binding, newButton, stringResource(learning.label)))
                Text(stringResource(R.string.input_swap_binding, previous.confirmationKeyName(), stringResource(plan.displaced.label)))
                if (trigger != null) Text(stringResource(R.string.hotkey_trigger_tap, trigger.name))
            }
            return
        }
        ControlList(
            input,
            stringResource(if (candidate == null && input.captureReady && !input.ambiguous) R.string.input_new_button else learning.label),
            buildList {
                if (savingAssignment) {
                    add(ControlOption(stringResource(R.string.input_saving)))
                } else {
                    if (input.ambiguous) add(ControlOption(stringResource(R.string.input_ambiguous)))
                    if (candidate != null) add(ControlOption(candidate.binding.friendlyName()))
                    if (!input.ambiguous && input.mode == InputMode.LEARNING && !input.captureReady) {
                        add(ControlOption(stringResource(R.string.input_neutral)))
                    }
                    when (plan) {
                        is AssignmentPlan.Rejected -> {
                            val reason = when (plan.issue) {
                                AssignmentIssue.NO_OLD_BUTTON -> stringResource(R.string.input_swap_no_old_button)
                                AssignmentIssue.DUPLICATE -> stringResource(R.string.input_swap_duplicate)
                                AssignmentIssue.MODIFIER -> stringResource(R.string.input_swap_modifier)
                                AssignmentIssue.REQUIRED -> stringResource(R.string.input_required_missing,
                                    plan.required.map { stringResource(it.label) }.joinToString(", "))
                            }
                            add(ControlOption(reason))
                        }
                        AssignmentPlan.Unchanged -> {
                            add(ControlOption(stringResource(R.string.input_assignment_unchanged)))
                            add(ControlOption(stringResource(android.R.string.ok), icon = R.drawable.ic_input_done, choose = ::accept))
                        }
                        is AssignmentPlan.Ready -> {
                            if (capturedModifier != null) add(ControlOption(stringResource(
                                if (learning == InputAction.SELECT) R.string.hotkey_trigger_selection else R.string.hotkey_trigger_tap,
                                capturedModifier.name
                            )))
                            add(ControlOption(stringResource(R.string.input_confirm), icon = R.drawable.ic_input_done, choose = ::accept))
                        }
                        null -> Unit
                    }
                    if (candidate != null || input.ambiguous) {
                        add(ControlOption(appText(Msg.pc_retry), icon = R.drawable.ic_context_rename) { input.learn(learning, profile) })
                    }
                    add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder, choose = ::cancel))
                }
            },
            onBack = ::cancel,
            modifier = modifier,
            hint = stringResource(learning.label)
        )
        return
    }

    val selectedAction = edit
    if (page == SettingsPage.RESET || page == SettingsPage.RESTORE_ONE) {
        val reset = page == SettingsPage.RESET
        val conflict = if (!reset && profile != null && selectedAction != null)
            input.layout.restoreConflict(profile, selectedAction, keyboard) else null
        ControllerConfirmationDialog(
            input, if (reset) appText(Msg.pc_reset_controls) else appText(Msg.pc_default_binding),
            if (conflict == null) appText(Msg.pc_reset) else appText(Msg.pc_replace_binding), input.cancelLabel(),
            onConfirm = {
                if (profile != null && !savingReset) {
                    if (reset) {
                        savingReset = true
                        scope.launch {
                            val saved = try { input.resetController(profile) } finally { savingReset = false }
                            Toast.makeText(context, if (saved) R.string.input_reset_success else R.string.input_reset_failure,
                                Toast.LENGTH_SHORT).show()
                            if (saved) page = SettingsPage.HOME
                        }
                    } else if (selectedAction != null) {
                        val lost = input.restore(profile, selectedAction, keyboard)
                        if (lost.isEmpty()) page = editParent else explainRequired(lost)
                    }
                }
            },
            onCancel = { if (!savingReset) page = if (reset) SettingsPage.HOME else SettingsPage.EDIT },
            busyLabel = if (savingReset) stringResource(R.string.input_saving) else null
        ) {
            if (reset) {
                Text(deviceLabel)
                Text(appText(Msg.pc_default_actions_and_shortcuts_will_be))
            } else {
                if (selectedAction != null) Text(stringResource(selectedAction.label))
                if (conflict != null) Text(stringResource(R.string.input_conflict, stringResource(conflict.label)))
                else Text(appText(Msg.pc_the_default_button_for_this_action))
            }
        }
        return
    }
    val options = when (page) {
        SettingsPage.HOME -> buildList {
            add(ControlOption(appText(Msg.pc_current_controls), icon = R.drawable.ic_context_info) { open(SettingsPage.CURRENT) })
            add(ControlOption(appText(Msg.pc_edit_default_actions), icon = R.drawable.ic_context_rename) { open(SettingsPage.LAYOUT) })
            add(ControlOption(stringResource(R.string.hotkey_settings), icon = R.drawable.ic_input_bolt) {
                open(SettingsPage.HOTKEYS)
            })
            add(ControlOption(stringResource(R.string.input_diagnostics), icon = R.drawable.ic_toolbar_search) {
                input.show(InputMode.DIAGNOSTICS)
            })
            add(ControlOption(stringResource(R.string.input_reset), icon = R.drawable.ic_input_restart,
                choose = if (profile == null) null else ({ open(SettingsPage.RESET) })))
        }
        SettingsPage.DEVICE -> buildList {
            add(ControlOption(appText(Msg.pc_select_device_automatically), icon = R.drawable.ic_toolbar_settings) {
                selected = null
                sessionDevice = devices.firstOrNull { it.profile == input.activeProfile } ?: devices.firstOrNull()
                page = deviceParent
            })
            devices.forEach { connected ->
                add(ControlOption(connected.name, appText(Msg.pc_device, connected.deviceId), icon = R.drawable.ic_context_open_with) {
                    selected = connected
                    sessionDevice = connected
                    page = deviceParent
                })
            }
        }
        SettingsPage.CURRENT, SettingsPage.LAYOUT, SettingsPage.HOTKEYS -> buildList {
            val readOnly = page == SettingsPage.CURRENT
            if (readOnly) {
                add(ControlOption(deviceLabel, if (device != null && controller == null) appText(Msg.pc_device_disconnected) else null))
            } else {
                if (controller == null) add(ControlOption(stringResource(R.string.input_no_device)))
                if (devices.size > 1 || selected != null) {
                    add(ControlOption(stringResource(R.string.input_choose_device), icon = R.drawable.ic_context_open_with) {
                        deviceParent = page
                        page = SettingsPage.DEVICE
                    })
                }
            }
            if (page != SettingsPage.HOTKEYS) {
                if (missing.isNotEmpty()) add(ControlOption(
                    stringResource(R.string.input_required_repair, missing.map { stringResource(it.label) }.joinToString(", "))
                ))
                add(ControlOption(appText(Msg.pc_primary_actions)))
                for (action in standardControlActions) {
                    val label = stringResource(action.label)
                    add(ControlOption(label, bindingName(input.layout, profile, keyboard, action), action.settingsIcon(),
                        choose = if (readOnly || profile == null) null else ({ edit = action; page = SettingsPage.EDIT })))
                }
            }
            if (page != SettingsPage.LAYOUT) {
                add(ControlOption(appText(Msg.pc_additional_actions)))
                val action = InputAction.OPEN_APP_MENU
                add(ControlOption(stringResource(action.label), bindingName(input.layout, profile, keyboard, action),
                    action.settingsIcon(), choose = if (readOnly || profile == null) null else ({
                        edit = action; page = SettingsPage.EDIT
                    })))
                if (!keyboard) for (modifier in HotkeyModifier.entries) {
                    add(ControlOption(if (modifier == HotkeyModifier.L2) "L2 · Fn1" else "R2 · Fn2"))
                    val blocked = input.layout.hotkeyBlocked(profile, modifier)
                    if (blocked) {
                        add(ControlOption(stringResource(R.string.hotkey_trigger_selection, modifier.name)))
                    } else if (profile != null && input.layout.overrides(profile).values.any { it?.modifier() == modifier }) {
                        add(ControlOption(stringResource(R.string.hotkey_trigger_tap, modifier.name)))
                    }
                    for (hotkey in Hotkey.all.filter { it.modifier == modifier }) {
                        val actionForSlot = input.layout.hotkeyAction(profile, hotkey)
                        val slotLabel = when {
                            actionForSlot != null -> stringResource(actionForSlot.label)
                            input.layout.hotkeyDisabled(profile, hotkey) -> appText(Msg.pc_disabled)
                            else -> appText(Msg.pc_reserved)
                        }
                        val detail = if (blocked && actionForSlot != null) appText(Msg.pc_blocked, slotLabel) else slotLabel
                        add(ControlOption(hotkey.label, detail, actionForSlot.hotkeySettingsIcon(),
                            choose = if (readOnly || profile == null) null else ({
                                hotkeyEdit = hotkey; page = SettingsPage.HOTKEY_EDIT
                            })))
                    }
                }
            }
        }
        SettingsPage.EDIT -> buildList {
            if (profile != null && selectedAction != null) {
                if (controller != null) add(ControlOption(appText(Msg.pc_reassign), icon = R.drawable.ic_context_rename) {
                    input.learn(selectedAction, profile)
                })
                if (selectedAction in requiredInputActions) {
                    add(ControlOption(stringResource(R.string.input_required_binding)))
                } else {
                    add(ControlOption(stringResource(R.string.input_remove), icon = R.drawable.ic_input_reserve) {
                        val lost = input.remove(profile, selectedAction, keyboard)
                        if (lost.isEmpty()) page = editParent else explainRequired(lost)
                    })
                }
                if (controller != null) add(ControlOption(appText(Msg.pc_restore_default_binding), icon = R.drawable.ic_input_restart) { page = SettingsPage.RESTORE_ONE })
            }
            add(ControlOption(stringResource(android.R.string.cancel), icon = R.drawable.ic_context_go_to_folder) { page = editParent })
        }
        SettingsPage.RESTORE_ONE, SettingsPage.RESET -> emptyList()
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
    }

    val title = when (page) {
        SettingsPage.HOME -> stringResource(R.string.input_settings)
        SettingsPage.CURRENT -> appText(Msg.pc_current_controls)
        SettingsPage.LAYOUT -> appText(Msg.pc_edit_default_actions)
        SettingsPage.DEVICE -> stringResource(R.string.input_choose_device)
        SettingsPage.RESET -> stringResource(R.string.input_reset)
        SettingsPage.RESTORE_ONE -> appText(Msg.pc_default_binding)
        SettingsPage.EDIT -> if (selectedAction != null) stringResource(selectedAction.label) else appText(Msg.pc_binding)
        SettingsPage.HOTKEYS -> stringResource(R.string.hotkey_settings)
        SettingsPage.HOTKEY_EDIT -> hotkeyEdit?.label ?: stringResource(R.string.hotkey_settings)
    }
    pageStates.SaveableStateProvider(if (page == SettingsPage.EDIT) "edit-${edit?.name}" else page.name) {
        ControlList(input, title, options, onBack = {
            if (savingReset) return@ControlList
            page = when (page) {
                SettingsPage.HOME -> { input.show(InputMode.BROWSER); SettingsPage.HOME }
                SettingsPage.EDIT -> editParent
                SettingsPage.DEVICE -> deviceParent
                SettingsPage.RESTORE_ONE -> SettingsPage.EDIT
                SettingsPage.HOTKEY_EDIT -> SettingsPage.HOTKEYS
                else -> SettingsPage.HOME
            }
        }, modifier = modifier, stableFocus = true, readOnlyNavigation = page == SettingsPage.CURRENT)
    }
}

private fun InputAction.settingsIcon(): Int = when (this) {
    InputAction.MOVE_UP, InputAction.PAGE_UP -> R.drawable.ic_favorite_up
    InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> R.drawable.ic_favorite_down
    InputAction.OPEN -> R.drawable.ic_context_open_folder
    InputAction.BACK -> R.drawable.ic_input_back
    InputAction.CONTEXT_MENU, InputAction.OPEN_APP_MENU -> R.drawable.ic_toolbar_settings
    InputAction.SELECT -> R.drawable.ic_input_done
    InputAction.PANEL_ONE, InputAction.PANEL_TWO, InputAction.FOCUS_TOOLBAR -> R.drawable.ic_toolbar_display
}

private fun HotkeyAction?.hotkeySettingsIcon(): Int = when (this) {
    HotkeyAction.HOME -> R.drawable.ic_home
    HotkeyAction.FAVORITES -> R.drawable.ic_favorite_star
    HotkeyAction.REFRESH -> R.drawable.ic_input_refresh
    HotkeyAction.SEARCH -> R.drawable.ic_toolbar_search
    HotkeyAction.TOGGLE_PANELS, HotkeyAction.FOCUS_TOOLBAR -> R.drawable.ic_toolbar_display
    HotkeyAction.HISTORY_BACK -> R.drawable.ic_input_back
    HotkeyAction.HISTORY_FORWARD -> R.drawable.ic_input_forward
    HotkeyAction.QUICK_COPY -> R.drawable.ic_context_copy
    HotkeyAction.QUICK_MOVE -> R.drawable.ic_context_cut
    HotkeyAction.SELECT_EXTENSION -> R.drawable.ic_context_select_extension
    HotkeyAction.PASTE -> R.drawable.ic_context_paste
    HotkeyAction.CREATE_FOLDER -> R.drawable.ic_context_new_folder
    HotkeyAction.RENAME -> R.drawable.ic_context_rename
    HotkeyAction.DELETE -> R.drawable.ic_context_delete
    HotkeyAction.APP_MENU -> R.drawable.ic_toolbar_settings
    HotkeyAction.CLEAR_SELECTION -> R.drawable.ic_input_reserve
    HotkeyAction.SELECT_ALL -> R.drawable.ic_input_done
    HotkeyAction.PROPERTIES -> R.drawable.ic_context_info
    null -> R.drawable.ic_input_reserve
}

@Composable
internal fun bindingName(layout: InputLayout, profile: ControllerProfile?, keyboard: Boolean, action: InputAction): String {
    if (profile != null && action in requiredInputActions && action in layout.missingRequired(profile, keyboard)) {
        return stringResource(R.string.input_unassigned)
    }
    return layout.bindingFor(profile, keyboard, action)?.friendlyName() ?: stringResource(R.string.input_unassigned)
}

internal fun AndroidInputAdapter.cancelLabel(label: String = appText(Msg.pc_cancel)): String {
    val active = activeInput
    val fallback = devices.firstOrNull { !it.keyboard } ?: devices.firstOrNull()
    val button = layout.bindingFor(active?.profile ?: fallback?.profile,
        active?.keyboard ?: (fallback?.keyboard == true), InputAction.BACK)
    return confirmationButtonLabel(label, button)
}

internal fun InputBinding.friendlyName(): String {
    if (axis >= 0) {
        val sign = if (direction < 0) "−" else "+"
        return when (axis) {
            MotionEvent.AXIS_HAT_X -> if (direction < 0) appText(Msg.pc_d_pad_left) else appText(Msg.pc_d_pad_right)
            MotionEvent.AXIS_HAT_Y -> if (direction < 0) appText(Msg.pc_d_pad_up) else appText(Msg.pc_d_pad_down)
            MotionEvent.AXIS_LTRIGGER -> appText(Msg.pc_left_trigger)
            MotionEvent.AXIS_RTRIGGER -> appText(Msg.pc_right_trigger)
            MotionEvent.AXIS_X -> appText(Msg.pc_left_stick_horizontal, sign)
            MotionEvent.AXIS_Y -> appText(Msg.pc_left_stick_vertical, sign)
            MotionEvent.AXIS_Z -> appText(Msg.pc_right_stick_horizontal, sign)
            MotionEvent.AXIS_RZ -> appText(Msg.pc_right_stick_vertical, sign)
            else -> appText(Msg.pc_direction, sign)
        }
    }
    return when (key) {
        KeyEvent.KEYCODE_DPAD_UP -> "↑"
        KeyEvent.KEYCODE_DPAD_DOWN -> "↓"
        KeyEvent.KEYCODE_DPAD_LEFT -> "←"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "→"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> appText(Msg.pc_left_stick)
        KeyEvent.KEYCODE_BUTTON_THUMBR -> appText(Msg.pc_right_stick)
        KeyEvent.KEYCODE_PAGE_UP -> "Page Up"
        KeyEvent.KEYCODE_PAGE_DOWN -> "Page Down"
        KeyEvent.KEYCODE_ESCAPE -> "Esc"
        KeyEvent.KEYCODE_SPACE -> appText(Msg.pc_space)
        else -> KeyEvent.keyCodeToString(key).removePrefix("KEYCODE_").removePrefix("BUTTON_").replace('_', ' ')
    }
}

private fun InputBinding.confirmationKeyName(): String = hotkeyButton()?.label ?: modifier()?.name ?: friendlyName()

internal fun confirmationButtonLabel(label: String, binding: InputBinding?): String =
    binding?.let { "$label (${it.confirmationKeyName()})" } ?: label
