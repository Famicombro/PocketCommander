package com.famicombro.pocketcommander.input

import com.famicombro.pocketcommander.R

internal enum class InputAction(val label: Int, val repeatable: Boolean = false) {
    MOVE_UP(R.string.input_move_up, true),
    MOVE_DOWN(R.string.input_move_down, true),
    OPEN(R.string.input_open),
    BACK(R.string.input_back),
    CONTEXT_MENU(R.string.input_context),
    SELECT(R.string.input_select),
    PANEL_ONE(R.string.input_panel_one),
    PANEL_TWO(R.string.input_panel_two),
    PAGE_UP(R.string.input_page_up, true),
    PAGE_DOWN(R.string.input_page_down, true),
    OPEN_APP_MENU(R.string.input_app_menu),
    FOCUS_TOOLBAR(R.string.input_focus_toolbar)
}
