package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.ui.theme.pocketColors
import kotlinx.coroutines.*

private val marks = listOf("[N]", "[E]", "[C]", "[C:3]")
private val fields = mapOf(1 to Msg.batch_mask, 6 to Msg.batch_start, 7 to Msg.batch_step,
    8 to Msg.batch_find, 9 to Msg.batch_replace)
private val cases = listOf(Msg.batch_original, Msg.batch_lower, Msg.batch_upper)

internal class BatchEdit(val items: List<OperationSource>) : FileOperationDialog {
    val inputs = items.map { RenameInput(it.item.name, it.item.isDirectory) }
    val values = mutableStateMapOf(1 to TextFieldValue("[N]", TextRange(0, 3)),
        6 to TextFieldValue("1"), 7 to TextFieldValue("1"), 8 to TextFieldValue(), 9 to TextFieldValue())
    var keep by mutableStateOf(true)
    var casing by mutableIntStateOf(0)
    val rules get() = RenameRules(values.getValue(1).text, values.getValue(6).text, values.getValue(7).text,
        values.getValue(8).text, values.getValue(9).text, casing, keep)
    var plan by mutableStateOf<RenamePlan?>(null)
    val currentPlan get() = plan?.takeIf { it.rules == rules }
    var cursor by mutableIntStateOf(1)
    var editing by mutableStateOf(false)
    var help by mutableStateOf(false)
    var scrollHelp: (Int) -> Unit = {}
    val cancel get() = 12 + items.size
    val submit get() = cancel + 1

    fun back(close: () -> Unit) {
        when {
            help -> help = false
            editing -> editing = false
            else -> close()
        }
    }

    fun activate(row: Int, close: () -> Unit, confirm: () -> Unit) {
        cursor = row
        editing = row in fields
        when (row) {
            0 -> help = true
            in 2..5 -> {
                val value = values.getValue(1)
                val token = marks[row - 2]
                val start = value.selection.min
                val text = value.text.replaceRange(start, value.selection.max, token)
                if (text.length <= 256) values[1] = TextFieldValue(text, TextRange(start + token.length))
            }
            10 -> casing = (casing + 1) % cases.size
            11 -> keep = !keep
            cancel -> close()
            submit -> if (currentPlan?.valid == true) confirm()
        }
    }

    fun handle(action: InputAction, close: () -> Unit, confirm: () -> Unit) {
        if (help) {
            when (action) {
                InputAction.MOVE_UP, InputAction.PAGE_UP -> scrollHelp(-1)
                InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> scrollHelp(1)
                InputAction.BACK, InputAction.OPEN -> help = false
                else -> Unit
            }
            return
        }
        when (action) {
            InputAction.BACK -> back(close)
            InputAction.OPEN -> if (editing) editing = false else activate(cursor, close, confirm)
            InputAction.MOVE_UP, InputAction.MOVE_DOWN -> {
                editing = false
                cursor = (cursor + if (action == InputAction.MOVE_UP) -1 else 1).coerceIn(0, submit)
            }
            InputAction.PAGE_UP, InputAction.PAGE_DOWN -> {
                val right = action == InputAction.PAGE_DOWN
                if (editing) {
                    val value = values.getValue(cursor)
                    val at = if (right) value.selection.max else value.selection.min
                    val next = if (!value.selection.collapsed || right && at == value.text.length || !right && at == 0) at
                        else value.text.offsetByCodePoints(at, if (right) 1 else -1)
                    values[cursor] = value.copy(selection = TextRange(next))
                } else cursor = when (cursor) {
                    in 2..5 -> (cursor + if (right) 1 else -1).coerceIn(2, 5)
                    cancel, submit -> if (right) submit else cancel
                    else -> if (right) submit else 1
                }
            }
            else -> Unit
        }
    }
}

@Composable
internal fun BatchRenameScreen(edit: BatchEdit, storage: OperationStorage, cancelLabel: String, close: () -> Unit, confirm: () -> Unit) {
    val prefs = LocalContext.current.getSharedPreferences("batchRename", 0)
    val hint = remember(edit) { !prefs.getBoolean("helpSeen", false) }
    var directory by remember(edit) { mutableStateOf<RenameDirectory?>(null) }
    var failed by remember(edit) { mutableStateOf(false) }
    LaunchedEffect(edit) {
        if (hint) prefs.edit().putBoolean("helpSeen", true).apply()
        try {
            directory = withContext(Dispatchers.IO) { storage.renameDirectory(edit.items) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    val rules = edit.rules
    LaunchedEffect(directory, rules) {
        val dir = directory ?: return@LaunchedEffect
        edit.plan = withContext(Dispatchers.Default) { dir.plan(edit.inputs, rules) }
    }
    val focus = LocalFocusManager.current
    val ime = LocalSoftwareKeyboardController.current
    val settings = rememberLazyListState()
    val preview = rememberLazyListState()
    val help = rememberScrollState()
    val scope = rememberCoroutineScope()
    DisposableEffect(edit) {
        edit.scrollHelp = { direction -> scope.launch { help.animateScrollTo(
            (help.value + direction * (help.viewportSize / 2).coerceAtLeast(1)).coerceIn(0, help.maxValue)) } }
        onDispose { edit.scrollHelp = {} }
    }
    LaunchedEffect(edit.editing, edit.help) {
        if (!edit.editing || edit.help) { focus.clearFocus(); ime?.hide() }
    }
    val cursor = edit.cursor
    val plan = edit.currentPlan
    val colors = pocketColors
    @Composable fun Modifier.mark(index: Int) = pocketCursor(cursor == index, colors.cursor, 2.dp)
    fun click(index: Int) = edit.activate(index, close, confirm)
    Surface(Modifier.fillMaxSize().pocketEnter(PocketMotion.Screen)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Msg.batch_title) + " · " + edit.items.size, Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { if (edit.help) edit.help = false else click(0) }, modifier = Modifier.mark(0)) {
                    Icon(painterResource(R.drawable.ic_context_info), stringResource(Msg.batch_help_title))
                }
            }
            if (edit.help) {
                Text(stringResource(Msg.batch_help), Modifier.weight(1f).fillMaxWidth().pocketVerticalScroll(help)
                    .padding(8.dp).pocketEnter(PocketMotion.Screen), style = MaterialTheme.typography.bodyMedium)
                TextButton({ edit.help = false }, Modifier.align(Alignment.End).mark(0)) { Text(stringResource(Msg.pc_close)) }
                return@Column
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 4.dp)) {
                val wide = maxWidth >= 640.dp
                val rows = listOf(1, 2, 6, 7, 8, 9, 10, 11)
                val top = if (hint) 1 else 0
                val previewIndex = (cursor - 12 + 1).takeIf { cursor in 12 until edit.cancel }
                val settingsIndex = when {
                    cursor in 1..11 -> top + rows.indexOf(if (cursor in 2..5) 2 else cursor)
                    !wide && previewIndex != null -> top + rows.size + previewIndex
                    else -> null
                }
                val settingsCursor = rememberPocketListCursor(settings, settingsIndex)
                val previewCursor = rememberPocketListCursor(preview, previewIndex.takeIf { wide })
                val tint = colors.cursor.copy(alpha = 0.12f)
                val gutter = 8.dp
                val settingsTint = if (cursor in 1..9) androidx.compose.ui.graphics.Color.Transparent else tint
                fun LazyListScope.previewRows() {
                    item {
                        Text(stringResource(Msg.batch_preview), Modifier.padding(8.dp), style = MaterialTheme.typography.titleSmall)
                    }
                    items(edit.items.size) { i ->
                        val row = plan?.rows?.get(i)
                        val error = if (failed) stringResource(Msg.pc_folder_is_not_writable) else row?.error
                        Column(Modifier.fillMaxWidth().mark(i + 12).clickable { click(i + 12) }.padding(8.dp)) {
                            Text(edit.inputs[i].name, style = MaterialTheme.typography.bodySmall)
                            Text("→ " + (row?.new ?: "…"), style = MaterialTheme.typography.bodyMedium,
                                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                            if (error != null) Text(error, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LazyColumn(Modifier.weight(1f).fillMaxHeight().padding(end = gutter)
                        .pocketEdge(settingsCursor, settingsTint).pocketScrollIndicator(settings, sideGutter = gutter),
                        state = settings,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (hint) item { Text(stringResource(Msg.batch_hint), style = MaterialTheme.typography.bodySmall) }
                        items(rows) { row ->
                            when (row) {
                                2 -> Row {
                                    marks.forEachIndexed { index, token ->
                                        Box(Modifier.weight(1f).mark(index + 2).clickable { click(index + 2) }
                                            .heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                                            Text(token, color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                                10 -> TextButton({ click(10) }, Modifier.fillMaxWidth().mark(10)) {
                                    Text(stringResource(Msg.batch_case, stringResource(cases[edit.casing])))
                                }
                                11 -> Row(Modifier.fillMaxWidth().mark(11).clickable { click(11) }.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(Msg.batch_keep), Modifier.weight(1f))
                                    Checkbox(edit.keep, null)
                                }
                                else -> {
                                    val request = remember { FocusRequester() }
                                    val active = edit.editing && cursor == row
                                    LaunchedEffect(active) { if (active) { request.requestFocus(); ime?.show() } }
                                    OutlinedTextField(edit.values.getValue(row), {
                                        if (it.text.length <= 256) edit.values[row] = it
                                    }, Modifier.fillMaxWidth().focusRequester(request).onFocusChanged {
                                        if (it.isFocused) { edit.cursor = row; edit.editing = true }
                                    }, label = { Text(stringResource(fields.getValue(row))) }, singleLine = true,
                                        colors = if (cursor == row) OutlinedTextFieldDefaults.colors(
                                            unfocusedBorderColor = MaterialTheme.colorScheme.primary,
                                            unfocusedLabelColor = MaterialTheme.colorScheme.primary,
                                            unfocusedContainerColor = tint,
                                            focusedContainerColor = tint
                                        ) else OutlinedTextFieldDefaults.colors(),
                                        keyboardOptions = KeyboardOptions(keyboardType = if (row in 6..7)
                                            KeyboardType.Number else KeyboardType.Text, imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { edit.editing = false }))
                                }
                            }
                        }
                        if (!wide) previewRows()
                    }
                    if (wide) LazyColumn(Modifier.weight(1f).fillMaxHeight().padding(end = gutter)
                        .pocketEdge(previewCursor, tint).pocketScrollIndicator(preview, sideGutter = gutter),
                        state = preview) { previewRows() }
                }
            }
            val issue = if (failed) stringResource(Msg.pc_folder_is_not_writable)
                else plan?.takeUnless { it.valid }?.let { it.rows.firstNotNullOfOrNull { row -> row.error }
                    ?: stringResource(Msg.batch_unchanged) }
            if (issue != null && !edit.editing) Text(issue, style = MaterialTheme.typography.bodySmall,
                color = if (plan?.rows?.any { it.error != null } == true || failed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant)
            InputActionButtons(
                selected = when (cursor) {
                    edit.cancel -> false
                    edit.submit -> true
                    else -> null
                },
                submitting = false, canEdit = plan?.valid == true,
                cancelLabel = cancelLabel, confirmLabel = stringResource(Msg.pc_rename),
                onCancel = { click(edit.cancel) }, onConfirm = { click(edit.submit) }
            )
        }
    }
}
