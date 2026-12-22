package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import com.famicombro.pocketcommander.input.InputAction
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.ui.theme.PocketCommanderTheme
import com.famicombro.pocketcommander.ui.theme.LocalThemeMode
import kotlinx.coroutines.flow.first

internal class InputNavigation(private val optionCount: Int = 0, private val cycle: (Int, Int) -> Unit = { _, _ -> }) {
    var row by mutableStateOf(0)
        private set
    val option get() = row.takeIf { it in 1..optionCount }
    var editing: Boolean
        get() = row == 0
        set(value) { row = if (value) 0 else optionCount + 1 }
    var confirm by mutableStateOf(true)
        private set
    var showKeyboard: () -> Unit = {}
    var hideKeyboard: () -> Boolean = { false }

    fun handle(
        action: InputAction, value: () -> TextFieldValue, update: (TextFieldValue) -> Unit,
        accept: () -> Unit, cancel: () -> Unit
    ) {
        when (action) {
            InputAction.MOVE_UP -> row = (row - 1).coerceAtLeast(0)
            InputAction.MOVE_DOWN -> row = (row + 1).coerceAtMost(optionCount + 1)
            InputAction.PAGE_UP, InputAction.PAGE_DOWN -> {
                val right = action == InputAction.PAGE_DOWN
                option?.let { cycle(it, if (right) 1 else -1); return }
                if (!editing) {
                    confirm = right
                    return
                }
                val current = value()
                val range = current.selection
                val index = if (right) range.max else range.min
                val next = when {
                    !range.collapsed -> index
                    right && index < current.text.length -> current.text.offsetByCodePoints(index, 1)
                    !right && index > 0 -> current.text.offsetByCodePoints(index, -1)
                    else -> return
                }
                update(current.copy(selection = TextRange(next)))
            }
            InputAction.OPEN -> if (editing) showKeyboard() else if (option != null) cycle(row, 1) else if (confirm) accept() else cancel()
            InputAction.BACK -> if (!editing || !hideKeyboard()) cancel()
            else -> Unit
        }
    }
}

enum class InputMode { AUTO, FULLSCREEN, DIALOG, EXPANDED }

internal fun chooseInputMode(width: Float, height: Float, aspectRatio: Float = width / height): InputMode = when {
    height < 360f -> InputMode.FULLSCREEN
    width > 600f -> InputMode.EXPANDED
    aspectRatio in 0.75f..(4f / 3f) -> InputMode.FULLSCREEN
    else -> InputMode.DIALOG
}

internal fun shouldPromoteInput(base: InputMode, height: Float, imeHeight: Float): Boolean =
    base != InputMode.FULLSCREEN && imeHeight > 0 && height - imeHeight < 220f

internal data class InputWindow(val width: Float, val height: Float, val aspectRatio: Float)

internal fun measureInputWindow(
    width: Float, height: Float, horizontalInsets: Float, verticalInsets: Float
): InputWindow = InputWindow(
    (width - horizontalInsets).coerceAtLeast(0f),
    (height - verticalInsets).coerceAtLeast(0f),
    if (height > 0f) width / height else 0f
)

@Composable
fun rememberInputMode(mode: InputMode = InputMode.AUTO): InputMode =
    rememberInputMode(mode, dialogImeHeight = 0f)

@Composable
private fun rememberInputMode(mode: InputMode, dialogImeHeight: Float): InputMode {
    var promoted by rememberSaveable { mutableStateOf(false) }
    if (mode != InputMode.AUTO) return mode
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val direction = LocalLayoutDirection.current
    val ime = WindowInsets.ime
    val bottom = safe.getBottom(density)
    val horizontalInsets = with(density) {
        (safe.getLeft(this, direction) + safe.getRight(this, direction)).toDp().value
    }
    val verticalInsets = with(density) { (safe.getTop(this) + bottom).toDp().value }
    val window = with(density) {
        measureInputWindow(windowSize.width.toDp().value, windowSize.height.toDp().value, horizontalInsets, verticalInsets)
    }
    val base = chooseInputMode(window.width, window.height, window.aspectRatio)
    val imeHeight = maxOf(dialogImeHeight, with(density) {
        (ime.getBottom(this) - bottom).coerceAtLeast(0).toDp().value
    })
    LaunchedEffect(base, window.height, imeHeight) {
        if (shouldPromoteInput(base, window.height, imeHeight)) promoted = true
    }
    return if (promoted) InputMode.FULLSCREEN else base
}

@Composable
fun AdaptiveInputScreen(
    title: String,
    initialValue: String = "",
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    validation: ((String) -> String?)? = null,
    confirmLabel: String = androidx.compose.ui.res.stringResource(android.R.string.ok),
    cancelLabel: String = appText(Msg.pc_cancel),
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit,
    mode: InputMode = InputMode.AUTO,
    initialSelection: TextRange = TextRange(initialValue.length)
) {
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialValue, initialSelection))
    }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    AdaptiveInputScreen(
        title, value, { updated ->
            if (updated.text != value.text) error = null
            value = updated
        }, error, placeholder, keyboardType, singleLine, confirmLabel, cancelLabel,
        onConfirm = {
            if (!submitted) {
                val issue = validation?.invoke(value.text)
                error = issue
                if (issue == null) {
                    submitted = true
                    onConfirm(value.text)
                }
            }
        },
        onCancel = onCancel, mode = mode, enabled = !submitted
    )
}

@Composable
internal fun AdaptiveInputScreen(
    title: String,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    error: String?,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    confirmLabel: String = androidx.compose.ui.res.stringResource(android.R.string.ok),
    cancelLabel: String = appText(Msg.pc_cancel),
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    mode: InputMode = InputMode.AUTO,
    enabled: Boolean = true,
    submitting: Boolean = false,
    navigation: InputNavigation? = null,
    fieldLabel: String = "",
    input: AndroidInputAdapter? = null,
    options: (@Composable () -> Unit)? = null
) {
    var dialogImeHeight by remember { mutableFloatStateOf(0f) }
    val presentation = rememberInputMode(mode, dialogImeHeight)
    val fullscreen = presentation == InputMode.FULLSCREEN
    val canEdit = enabled && !submitting
    val cancelFromSystem = {
        input?.observeSystemBack()
        onCancel()
    }
    val content: @Composable () -> Unit = {
        val mode = LocalThemeMode.current
        PocketCommanderTheme(mode = mode, darkTheme = mode.isDark(systemDark = true)) {
            Surface(
                modifier = (if (fullscreen) Modifier.fillMaxSize()
                else Modifier.widthIn(max = if (presentation == InputMode.EXPANDED) 560.dp else 400.dp)
                    .fillMaxWidth()).pocketEnter(if (fullscreen) PocketMotion.Screen else PocketMotion.Dialog),
                shape = if (fullscreen) MaterialTheme.shapes.extraSmall else MaterialTheme.shapes.extraLarge,
                color = if (fullscreen) MaterialTheme.colorScheme.surface else AlertDialogDefaults.containerColor
            ) {
                val field = remember { FocusRequester() }
                val bringFieldIntoView = remember { BringIntoViewRequester() }
                val keyboard = LocalSoftwareKeyboardController.current
                val focusWindow = LocalWindowInfo.current
                val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
                val actions = remember { FocusRequester() }
                val editing = navigation?.editing != false
                DisposableEffect(navigation, keyboard, imeBottom) {
                    navigation?.showKeyboard = { keyboard?.show() }
                    navigation?.hideKeyboard = {
                        if (imeBottom > 0) keyboard?.hide()
                        imeBottom > 0
                    }
                    onDispose {
                        navigation?.showKeyboard = {}
                        navigation?.hideKeyboard = { false }
                    }
                }
                LaunchedEffect(focusWindow, canEdit, editing) {
                    if (canEdit && !editing) {
                        keyboard?.hide()
                        actions.requestFocus()
                    } else if (canEdit) {
                        field.requestFocus()
                        snapshotFlow { focusWindow.isWindowFocused }.first { it }
                        keyboard?.show()
                    }
                }
                LaunchedEffect(imeBottom, canEdit) {
                    if (imeBottom > 0 && canEdit && editing) bringFieldIntoView.bringIntoView()
                }
                Column(
                    (if (fullscreen) Modifier.safeDrawingPadding() else Modifier)
                        .pocketVerticalScroll(edgeInset = if (fullscreen) 0.dp else 22.dp).padding(
                        horizontal = if (fullscreen) 12.dp else 20.dp,
                        vertical = if (fullscreen) 4.dp else 16.dp
                    )
                ) {
                    if (fullscreen) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = onCancel, enabled = !submitting) { Text(appText(Msg.pc_back)) }
                            Text(title, style = MaterialTheme.typography.titleMedium)
                        }
                    } else {
                        Text(title, style = MaterialTheme.typography.titleLarge)
                    }
                    OutlinedTextField(
                        value = value,
                        onValueChange = { updated ->
                            // Ignore selection collapse sent by the editor when it loses focus.
                            if (navigation?.editing != false || updated.text != value.text) onValueChange(updated)
                        },
                        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(bringFieldIntoView)
                            .focusRequester(field).onFocusChanged { if (it.isFocused) navigation?.editing = true },
                        label = if (fieldLabel.isEmpty()) null else ({ Text(fieldLabel) }),
                        placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder) }),
                        enabled = canEdit,
                        isError = error != null,
                        supportingText = error?.let { message -> { Text(message) } },
                        singleLine = singleLine,
                        maxLines = if (singleLine) 1 else 4,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = keyboardType,
                            imeAction = if (singleLine) ImeAction.Done else ImeAction.Default
                        ),
                        keyboardActions = KeyboardActions(onDone = { if (singleLine && canEdit) onConfirm() })
                    )
                    options?.invoke()
                    if (submitting) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    InputActions(navigation, actions, submitting, canEdit, cancelLabel, confirmLabel, onCancel, onConfirm)
                }
            }
        }
    }
    if (fullscreen) {
        BackHandler(onBack = cancelFromSystem)
        content()
    } else {
        Dialog(
            onDismissRequest = cancelFromSystem,
            properties = DialogProperties(
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(input, window) {
                val detach = window?.let { input?.interceptWindowInput(it) }
                onDispose { detach?.invoke() }
            }
            val density = LocalDensity.current
            val ime = WindowInsets.ime.getBottom(density)
            val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val imeHeight = with(density) { (ime - safe.getBottom(this)).coerceAtLeast(0).toDp().value }
            SideEffect { dialogImeHeight = imeHeight }
            Box(Modifier.fillMaxSize().windowInsetsPadding(safe).imePadding().padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center) {
                content()
            }
        }
    }
}

@Composable
private fun InputActions(
    navigation: InputNavigation?, actions: FocusRequester, submitting: Boolean, canEdit: Boolean,
    cancelLabel: String, confirmLabel: String, onCancel: () -> Unit, onConfirm: () -> Unit
) {
    // Keep gamepad selection reads and cursor animation outside the editable text's scope.
    val selected = navigation?.takeUnless { it.editing || it.option != null }?.confirm
    InputActionButtons(selected, submitting, canEdit, cancelLabel, confirmLabel, onCancel, onConfirm,
        Modifier.focusRequester(actions).focusable(navigation != null))
}

@Composable
internal fun InputActionButtons(
    selected: Boolean?, submitting: Boolean, canEdit: Boolean, cancelLabel: String, confirmLabel: String,
    onCancel: () -> Unit, onConfirm: () -> Unit, modifier: Modifier = Modifier
) {
    val buttons = rememberPocketCursorGroup(selected, listOf(false, true))
    Row(Modifier.fillMaxWidth().graphicsLayer {}.then(modifier).pocketCursorGroup(buttons, pocketColors.cursor),
        horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onCancel, enabled = !submitting,
            modifier = Modifier.pocketCursorTarget(buttons, false), colors = inputButtonColors(selected == false)) {
            Text(cancelLabel)
        }
        TextButton(onClick = onConfirm, enabled = canEdit,
            modifier = Modifier.pocketCursorTarget(buttons, true), colors = inputButtonColors(selected == true)) {
            Text(confirmLabel)
        }
    }
}

@Composable
private fun inputButtonColors(highlighted: Boolean): ButtonColors =
    if (highlighted) ButtonDefaults.textButtonColors(
        contentColor = pocketColors.onCursor
    ) else ButtonDefaults.textButtonColors()
