package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.BindingDraft
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputMode
import com.famicombro.pocketcommander.input.setupOrder

@Composable
internal fun ControllerSetupScreen(
    input: AndroidInputAdapter,
    draft: BindingDraft,
    onDraft: (BindingDraft) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val action = draft.current
    val device = input.devices.firstOrNull { it.profile == draft.profile }
    var controllerName by remember(draft.profile) { mutableStateOf(device?.name) }
    val connected = device != null
    val candidate = input.candidate
    val conflict = candidate?.let(draft::conflict)

    LaunchedEffect(action, device?.deviceId) {
        if (device != null) controllerName = device.name
        if (action != null && connected) input.learn(action, draft.profile)
        else input.show(InputMode.SETTINGS)
    }
    LaunchedEffect(candidate, input.candidateReleased, input.ambiguous, action, connected) {
        if (action == null || !connected || input.learning != action || input.candidate != candidate) return@LaunchedEffect
        if (input.ambiguous) {
            input.show(InputMode.REVIEW)
        } else if (candidate != null && input.candidateReleased) {
            if (conflict == null) {
                val next = draft.accept(candidate, released = true)
                if (next != draft) {
                    input.show(InputMode.SETTINGS)
                    onDraft(next)
                }
            } else {
                input.show(InputMode.REVIEW)
            }
        }
    }

    val replace = if (connected && candidate != null && conflict != null && input.candidateReleased) {
        SetupButton(stringResource(R.string.input_replace)) {
            input.show(InputMode.SETTINGS)
            onDraft(draft.accept(candidate, released = true, replace = true))
        }
    } else null

    val previous = SetupButton(stringResource(R.string.setup_previous), enabled = draft.index > 0) {
        input.show(InputMode.SETTINGS)
        onDraft(draft.previous())
    }
    val cancel = SetupButton(stringResource(android.R.string.cancel), onClick = onExit)
    val footer = if (draft.finished) {
        listOf(
            previous,
            SetupButton(stringResource(R.string.setup_test)) { input.startPractice(draft.preview) },
            SetupButton(stringResource(R.string.setup_save)) { input.applyDraft(draft); onExit() },
            cancel
        )
    } else {
        listOf(
            previous,
            SetupButton(stringResource(R.string.setup_retry), enabled = connected) {
                action?.let { input.learn(it, draft.profile) }
            },
            SetupButton(stringResource(R.string.setup_skip), enabled = connected) {
                input.show(InputMode.SETTINGS)
                onDraft(draft.skip())
            },
            cancel
        )
    }

    val actions = (listOfNotNull(replace) + footer).filter { it.enabled }
    var focus by remember(draft.index, replace != null, input.mode) { mutableIntStateOf(0) }
    val focusedIndex = focus.coerceAtMost(actions.lastIndex)
    val focused = actions[focusedIndex].label.takeIf { input.mode != InputMode.LEARNING }
    val handle by rememberUpdatedState<(InputAction) -> Boolean> { command ->
        when (command) {
            InputAction.BACK -> onExit()
            InputAction.MOVE_UP, InputAction.PAGE_UP -> focus = (focusedIndex - 1).coerceAtLeast(0)
            InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> focus = (focusedIndex + 1).coerceAtMost(actions.lastIndex)
            InputAction.OPEN -> actions[focusedIndex].onClick()
            else -> Unit
        }
        true
    }
    DisposableEffect(input) {
        input.settingsHandler = { handle(it) }
        onDispose { input.settingsHandler = null }
    }
    BackHandler {
        input.observeSystemBack()
        onExit()
    }

    val header: @Composable () -> Unit = {
        val total = setupOrder.size
        Column(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.titleLarge)
            Text(
                controllerName ?: stringResource(R.string.input_no_device),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                if (draft.finished) stringResource(R.string.setup_review)
                else stringResource(R.string.setup_progress, draft.index + 1, total),
                style = MaterialTheme.typography.labelLarge
            )
            LinearProgressIndicator(
                progress = { draft.index.toFloat() / total },
                modifier = Modifier.widthIn(max = 300.dp).fillMaxWidth()
            )
        }
    }

    val indicators = rememberPocketCursorGroup(focused, actions.map { it.label })
    val body: @Composable (Boolean) -> Unit = { compact ->
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            draft.previousAssignment?.let { accepted ->
                Text(
                    stringResource(
                        R.string.setup_accepted,
                        stringResource(accepted.action.label),
                        accepted.binding.friendlyName()
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center
                )
            }
            if (action != null) {
                Text(
                    stringResource(action.label),
                    style = MaterialTheme.typography.headlineLarge.copy(fontSize = (if (compact) 28.sp else 32.sp) * LocalFontSize.current.factor),
                    textAlign = TextAlign.Center
                )
            }
            when {
                draft.finished -> setupOrder.forEach { step ->
                    Text(
                        stringResource(
                            R.string.setup_review_binding,
                            stringResource(step.label),
                            bindingName(draft.preview, draft.profile, draft.keyboard, step)
                        ),
                        textAlign = TextAlign.Center
                    )
                }
                !connected -> SetupFeedback(
                    SetupSignal.WAITING, "○", stringResource(R.string.setup_disconnected),
                    stringResource(R.string.setup_reconnect)
                )
                input.ambiguous -> SetupFeedback(
                    SetupSignal.CONFLICT, "!", stringResource(R.string.setup_ambiguous_title),
                    stringResource(R.string.input_ambiguous)
                )
                candidate != null && conflict != null -> {
                    SetupFeedback(
                        SetupSignal.CONFLICT, "!", stringResource(R.string.setup_conflict_title),
                        stringResource(R.string.input_conflict, stringResource(conflict.label)),
                        candidate.binding.friendlyName()
                    )
                    if (!input.candidateReleased) Text(
                        stringResource(if (candidate.binding.axis < 0) R.string.setup_release_button else R.string.setup_release_axis),
                        textAlign = TextAlign.Center
                    )
                    if (replace != null) SetupAction(replace, replace.label == focused,
                        Modifier.pocketCursorTarget(indicators, replace.label))
                }
                candidate != null -> SetupFeedback(
                    SetupSignal.DETECTED, "●",
                    stringResource(if (candidate.binding.axis < 0) R.string.setup_button_detected else R.string.setup_axis_detected),
                    stringResource(if (candidate.binding.axis < 0) R.string.setup_release_button else R.string.setup_release_axis),
                    candidate.binding.friendlyName()
                )
                else -> SetupFeedback(
                    SetupSignal.WAITING, "○", stringResource(R.string.setup_wait),
                    stringResource(R.string.input_neutral)
                )
            }
        }
    }

    SetupLayout(modifier, header, body, footer, focused, indicators)
}

private data class SetupButton(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

private enum class SetupSignal { WAITING, DETECTED, CONFLICT }

@Composable
private fun SetupFeedback(signal: SetupSignal, indicator: String, heading: String, hint: String, name: String? = null) {
    val scheme = MaterialTheme.colorScheme
    val (background, foreground) = when (signal) {
        SetupSignal.WAITING -> scheme.surfaceVariant to scheme.onSurfaceVariant
        SetupSignal.DETECTED -> pocketColors.detectedBackground to pocketColors.detectedText
        SetupSignal.CONFLICT -> scheme.errorContainer to scheme.onErrorContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = background,
        contentColor = foreground
    ) {
        Column(
            Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text("$indicator  $heading", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            if (name != null) Text(name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Text(hint, textAlign = TextAlign.Center)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupLayout(
    modifier: Modifier,
    header: @Composable () -> Unit,
    body: @Composable (Boolean) -> Unit,
    footer: List<SetupButton>,
    focused: String?,
    indicators: PocketCursorGroup
) {
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)
        .pocketEnter(PocketMotion.Screen)
        .pocketCursorGroup(indicators, pocketColors.cursor)) {
        val fontScale = LocalDensity.current.fontScale * LocalFontSize.current.factor
        val compact = maxHeight < (350 * fontScale).dp || maxWidth < 360.dp
        val scrollWholeScreen = maxHeight < (275 * fontScale).dp
        val height = maxHeight
        Column(
            if (scrollWholeScreen) Modifier.fillMaxWidth().pocketVerticalScroll(sideGutter = 4.dp).heightIn(min = height)
            else Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            header()
            if (scrollWholeScreen) {
                body(compact)
            } else {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val bodyHeight = maxHeight
                    Column(
                        Modifier.fillMaxWidth().pocketVerticalScroll(sideGutter = 4.dp).heightIn(min = bodyHeight),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) { body(compact) }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                footer.forEach { button -> SetupAction(button, button.label == focused,
                    Modifier.pocketCursorTarget(indicators, button.label)) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SetupAction(button: SetupButton, focused: Boolean, modifier: Modifier) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(focused) { if (focused) requester.bringIntoView() }
    TextButton(
        onClick = button.onClick,
        enabled = button.enabled,
        modifier = modifier.bringIntoViewRequester(requester),
        colors = if (focused) ButtonDefaults.textButtonColors(
            contentColor = pocketColors.onCursor
        ) else ButtonDefaults.textButtonColors()
    ) {
        Text(button.label)
    }
}
