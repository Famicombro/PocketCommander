package com.famicombro.pocketcommander.input

internal val setupOrder = listOf(
    InputAction.MOVE_UP, InputAction.MOVE_DOWN, InputAction.PAGE_UP, InputAction.PAGE_DOWN,
    InputAction.OPEN, InputAction.BACK, InputAction.SELECT, InputAction.CONTEXT_MENU,
    InputAction.PANEL_ONE, InputAction.PANEL_TWO, InputAction.FOCUS_TOOLBAR, InputAction.OPEN_APP_MENU
)

/** Snapshots are kept per completed step so rewinding also undoes any conflict replacement. */
internal data class AssignmentFeedback(val action: InputAction, val binding: InputBinding)

@ConsistentCopyVisibility
internal data class BindingDraft private constructor(
    val profile: ControllerProfile,
    val keyboard: Boolean,
    private val stages: List<Stage>
) {
    constructor(profile: ControllerProfile, keyboard: Boolean, initial: InputLayout) :
        this(profile, keyboard, listOf(Stage(initial)))

    val index: Int get() = stages.lastIndex
    val current: InputAction? get() = setupOrder.getOrNull(index)
    private data class Stage(val layout: InputLayout, val feedback: AssignmentFeedback? = null)

    val preview: InputLayout get() = stages.last().layout
    val previousAssignment: AssignmentFeedback? get() = stages.last().feedback
    val finished: Boolean get() = current == null

    fun conflict(press: InputPress): InputAction? =
        if (press.profile != profile || finished) null
        else preview.action(profile, press.binding, keyboard)?.takeIf { it != current }

    fun accept(press: InputPress, released: Boolean, replace: Boolean = false): BindingDraft {
        val action = current ?: return this
        if (!released || press.profile != profile || (!replace && conflict(press) != null)) return this
        return copy(stages = stages + Stage(
            preview.assign(profile, action, press.binding, keyboard),
            AssignmentFeedback(action, press.binding)
        ))
    }

    fun skip(): BindingDraft = if (finished) this else copy(stages = stages + Stage(preview))

    fun previous(): BindingDraft = if (index == 0) this else copy(stages = stages.dropLast(1))
}
