package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.R.string as Msg
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import com.famicombro.pocketcommander.appText

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.formatFileSize
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.AndroidInputAdapter

@Composable
internal fun FileOperationNoticeBar(notice: FileOperationNotice, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val background = if (notice.hasIssues) scheme.errorContainer else scheme.inverseSurface
    val foreground = if (notice.hasIssues) scheme.onErrorContainer else scheme.inverseOnSurface
    Column(
        modifier.padding(8.dp).widthIn(max = 420.dp).fillMaxWidth()
            .background(background, MaterialTheme.shapes.medium)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(notice.title, color = foreground, style = MaterialTheme.typography.labelLarge)
        Text(notice.lines.first(), color = foreground, style = MaterialTheme.typography.bodyMedium)
        if (notice.lines.size > 1) {
            Text(notice.lines.drop(1).joinToString("\n"), color = foreground,
                style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun FileOperationOverlay(
    dialog: FileOperationDialog,
    operations: BrowserOperations,
    confirmFocused: Boolean,
    onConfirm: (List<OperationSource>) -> Unit,
    onInstallAction: (FileOperationDialog.InstallApk) -> Unit,
    cancelLabel: String = appText(Msg.pc_cancel),
    continueLabel: String = appText(Msg.pc_continue),
    stopInputRepeat: () -> Unit = {},
    onChecksums: (FileOperationDialog.Message) -> Unit
) {
    ConfirmationOverlayFrame {
        when (dialog) {
            is BatchEdit, is FileOperationDialog.Name -> Unit
            is FileOperationDialog.InstallApk -> {
                when (dialog.stage) {
                    ApkInstallStage.PERMISSION, ApkInstallStage.CONTINUE -> ConfirmationContent(
                        appText(Msg.pc_install_apk),
                        if (dialog.stage == ApkInstallStage.PERMISSION) appText(Msg.pc_open_settings) else appText(Msg.pc_continue_installation),
                        cancelLabel, confirmFocused, { stopInputRepeat(); onInstallAction(dialog) },
                        { stopInputRepeat(); operations.close() }
                    ) {
                        Text(dialog.source.item.name)
                        Text(if (dialog.stage == ApkInstallStage.PERMISSION)
                            appText(Msg.pc_allow_installation_from_unknown_sources_in)
                        else appText(Msg.pc_continue_installing_the_selected_app))
                    }
                    ApkInstallStage.SETTINGS, ApkInstallStage.PREPARING -> {
                        Text(appText(Msg.pc_install_apk), style = MaterialTheme.typography.titleLarge)
                        Text(dialog.source.item.name)
                        if (dialog.stage == ApkInstallStage.SETTINGS) Text(appText(Msg.pc_waiting_for_you_to_return_from))
                        else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        OperationButton(cancelLabel, !confirmFocused, action = operations::close)
                    }
                }
            }
            is FileOperationDialog.Confirm -> {
                ConfirmationContent(appText(Msg.pc_deleting), appText(Msg.pc_delete), cancelLabel, confirmFocused,
                    onConfirm = { stopInputRepeat(); onConfirm(dialog.items) },
                    onCancel = { stopInputRepeat(); operations.close() }) {
                    Text(dialog.items.singleOrNull()?.item?.name ?: appText(Msg.pc_selected_items, dialog.items.size))
                    Text(appText(Msg.pc_these_items_will_be_permanently_deleted))
                }
            }
            is FileOperationDialog.Running -> {
                if (dialog.asking) {
                    ConfirmationContent(appText(Msg.pc_stop_operation), appText(Msg.pc_stop), continueLabel,
                        dialog.interruptFocused, { stopInputRepeat(); operations.interrupt() },
                        { stopInputRepeat(); dialog.continueWork() }) {
                        Text(dialog.command)
                    }
                } else {
                    val phase by dialog.phase.collectAsState()
                    val status = when {
                        phase == OperationPhase.CLEANUP -> appText(Msg.pc_cleaning_up_temporary_files)
                        dialog.cancelling -> appText(Msg.pc_canceling_operation)
                        phase == OperationPhase.PREPARING -> appText(Msg.pc_preparing)
                        phase == OperationPhase.FINISHING -> appText(Msg.pc_finishing_operation)
                        else -> null
                    }
                    Text(dialog.command, style = MaterialTheme.typography.titleLarge)
                    if (dialog.counting) {
                        Text(status ?: appText(Msg.pc_counting))
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    } else {
                        val progress by operations.progress.collectAsState()
                        val elapsedLabel = if (dialog.archive) Msg.pc_zip_elapsed else Msg.pc_elapsed
                        if (dialog.cancelling || phase == OperationPhase.CLEANUP) {
                            if (dialog.cancelling) ProgressLine(appText(Msg.pc_canceling_operation))
                            if (phase == OperationPhase.CLEANUP) ProgressLine(appText(Msg.pc_cleaning_up_temporary_files))
                            val cleanup = progress.cleanup.takeIf { phase == OperationPhase.CLEANUP }
                            val bar = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                            if (cleanup == null) LinearProgressIndicator(bar, strokeCap = StrokeCap.Round, gapSize = 0.dp)
                            else {
                                ProgressLine(appText(Msg.pc_cleanup_objects, cleanup.processed, cleanup.total))
                                LinearProgressIndicator(progress = { cleanup.processed.toFloat() / cleanup.total },
                                    modifier = bar, strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {})
                            }
                            ProgressLine(appText(elapsedLabel, progressTime(progress.elapsedMillis), "—"))
                        } else RunningProgress(progress, status, elapsedLabel)
                    }
                    if (dialog.cancellable && !dialog.cancelling && phase != OperationPhase.CLEANUP) {
                        OperationButton(cancelLabel, true, action = operations::close)
                    }
                }
            }
            is FileOperationDialog.Message -> {
                Text(dialog.title, style = MaterialTheme.typography.titleLarge)
                dialog.lines.forEach { Text(it, Modifier.padding(top = 4.dp)) }
                if (dialog.propertyFile == null) OperationButton(appText(Msg.pc_close), true, action = operations::close)
                else ChecksumActions(
                    listOf(ChecksumAction(Msg.checksums, R.drawable.ic_access_shield), closeChecksumAction),
                    if (confirmFocused) 0 else 1
                ) { index ->
                    if (index == 0) onChecksums(dialog) else operations.close()
                }
            }
            is ChecksumDialog -> {
                ChecksumContent(dialog, operations::close)
            }
        }
    }
}

@Composable
internal fun ConfirmationOverlayFrame(content: @Composable () -> Unit) {
    val interactive = LocalPocketInteractive.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().pocketScrim().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f))
            .then(if (interactive) Modifier.clickable(onClick = {}) else Modifier).clearAndSetSemantics { })
        ConfirmationSurface(content)
    }
}

@Composable
private fun ConfirmationSurface(content: @Composable () -> Unit) {
    Box(Modifier.imePadding().padding(12.dp).widthIn(max = 420.dp).fillMaxWidth().pocketOverlaySurface()
        .clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.pocketVerticalScroll(enabled = LocalPocketInteractive.current, edgeInset = 14.dp).padding(16.dp)) { content() }
    }
}

@Composable
internal fun ControllerConfirmationDialog(
    input: AndroidInputAdapter, title: String, confirmLabel: String, cancelLabel: String,
    onConfirm: () -> Unit, onCancel: () -> Unit, busyLabel: String? = null,
    information: @Composable () -> Unit
) {
    var confirmFocused by remember { mutableStateOf(false) }
    val dispatch by rememberUpdatedState<(InputAction) -> Boolean> { action ->
        if (busyLabel == null) {
            handleConfirmationAction(action, confirmFocused, { confirmFocused = it }, onConfirm, onCancel)
        }
        true
    }
    Dialog(onDismissRequest = { if (busyLabel == null) onCancel() },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(input, window) {
            val detach = window?.let(input::interceptWindowInput)
            val handle: (InputAction) -> Boolean = { dispatch(it) }
            input.confirmationHandler = handle
            input.stopRepeating()
            onDispose {
                if (input.confirmationHandler === handle) input.confirmationHandler = null
                input.stopRepeating()
                detach?.invoke()
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface
        ) {
            ConfirmationSurface {
                ConfirmationContent(title, confirmLabel, cancelLabel, confirmFocused, onConfirm, onCancel,
                    busyLabel, information = information)
            }
        }
    }
}

@Composable
internal fun ConfirmationContent(
    title: String, confirmLabel: String, cancelLabel: String, confirmFocused: Boolean,
    onConfirm: () -> Unit, onCancel: () -> Unit, busyLabel: String? = null,
    revealFocused: Boolean = true,
    information: @Composable () -> Unit
) {
    Text(title, style = MaterialTheme.typography.titleLarge)
    information()
    Spacer(Modifier.height(8.dp))
    if (busyLabel != null) {
        Text(busyLabel)
    } else {
        val confirm = remember { BringIntoViewRequester() }
        val cancel = remember { BringIntoViewRequester() }
        val interactive = LocalPocketInteractive.current
        LaunchedEffect(confirmFocused, revealFocused, interactive) {
            if (interactive && revealFocused) (if (confirmFocused) confirm else cancel).bringIntoView()
        }
        val indicators = rememberPocketCursorGroup(confirmFocused, listOf(true, false))
        Column(Modifier.pocketCursorGroup(indicators, pocketColors.cursor)) {
            OperationButton(confirmLabel, confirmFocused,
                Modifier.pocketCursorTarget(indicators, true)
                    .then(if (revealFocused) Modifier.bringIntoViewRequester(confirm) else Modifier),
                showBackground = false, action = onConfirm)
            OperationButton(cancelLabel, !confirmFocused,
                Modifier.pocketCursorTarget(indicators, false)
                    .then(if (revealFocused) Modifier.bringIntoViewRequester(cancel) else Modifier),
                showBackground = false, action = onCancel)
        }
    }
}

internal fun handleConfirmationAction(
    action: InputAction, confirmFocused: Boolean, onFocus: (Boolean) -> Unit,
    onConfirm: () -> Unit, onCancel: () -> Unit, beforeDecision: () -> Unit = {}
) {
    when (action) {
        InputAction.MOVE_UP, InputAction.PAGE_UP -> onFocus(true)
        InputAction.MOVE_DOWN, InputAction.PAGE_DOWN -> onFocus(false)
        InputAction.OPEN -> {
            beforeDecision()
            if (confirmFocused) onConfirm() else onCancel()
        }
        InputAction.BACK -> {
            beforeDecision()
            onCancel()
        }
        else -> Unit
    }
}

@Composable
private fun RunningProgress(progress: OperationProgress, status: String?, elapsedLabel: Int) {
    ProgressLine(status ?: if (progress.combinedExtraction) appText(Msg.pc_extracting_and_verifying) else if (progress.checking) appText(Msg.pc_verifying_extracted_files) else appText(progress.stage.label ?: Msg.pc_in_progress))
    ProgressLine(progress.item.ifEmpty { "—" })
    ProgressLine(appText(Msg.pc_files_detail, progress.files, progress.totals.files ?: "—"))
    val bytes = progress.bytes
    val data = if (bytes > 0 || progress.totals.bytes != null) formatFileSize(bytes) else "—"
    ProgressLine(appText(Msg.pc_data, data, progress.totals.bytes?.let(::formatFileSize) ?: "—"))
    val percent = progress.percent
    ProgressLine(percent?.let {
        if (progress.stage == ProgressStage.ZIP_EXTRACT) appText(Msg.pc_overall_percent, it)
        else appText(Msg.pc_phase_percent, it)
    } ?: status ?: when {
        progress.stage == ProgressStage.ZIP_READ -> appText(Msg.pc_preparing_archive)
        progress.totals.bytes == null && progress.stage !in setOf(ProgressStage.DELETING, ProgressStage.REMOVE_SOURCE) ->
            appText(Msg.pc_total_size_unknown)
        else -> "—"
    })
    val bar = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    if (percent == null) LinearProgressIndicator(bar, strokeCap = StrokeCap.Round, gapSize = 0.dp)
    else LinearProgressIndicator(progress = { percent / 100f }, modifier = bar,
        strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {})
    val speed = progress.bytesPerSecond?.let { appText(Msg.pc_s, formatFileSize(it)) }
        ?: progress.filesPerSecond?.let { appText(Msg.pc_files_s, it) } ?: "—"
    ProgressLine(appText(elapsedLabel, progressTime(progress.elapsedMillis), speed))
    val remaining = progress.remainingMillis.takeIf { status == null }
    ProgressLine(appText(Msg.pc_phase_remaining, remaining?.let(::progressTime)?.let { "≈ ${it}" } ?: "—"))
}

@Composable
private fun ProgressLine(text: String) {
    Text(text, Modifier.fillMaxWidth().heightIn(min = 16.dp),
        maxLines = LocalFontSize.current.detailLines, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium)
}

private fun progressTime(millis: Long): String {
    val seconds = millis / 1_000
    val minutes = (seconds / 60 % 60).toString().padStart(2, '0')
    val fraction = (seconds % 60).toString().padStart(2, '0')
    return if (seconds >= 3_600) "${seconds / 3_600}:$minutes:$fraction" else "$minutes:$fraction"
}

@Composable
private fun OperationButton(label: String, focused: Boolean, modifier: Modifier = Modifier,
    showBackground: Boolean = true, action: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val interactive = LocalPocketInteractive.current
    val button = modifier.fillMaxWidth().pocketCursor(focused && showBackground, pocketColors.cursor)
    if (interactive) {
        TextButton(onClick = action, modifier = button,
            colors = ButtonDefaults.textButtonColors(
                contentColor = if (focused) pocketColors.onCursor else scheme.primary
            )) { Text(label) }
    } else {
        Box(button.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (focused) pocketColors.onCursor else scheme.primary,
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

private data class ChecksumAction(
    val title: Int, val icon: Int? = null, val detail: String? = null, val algorithm: String? = null
)

private val closeChecksumAction = ChecksumAction(Msg.pc_close, R.drawable.ic_close)

@Composable
private fun ChecksumActions(actions: List<ChecksumAction>, cursor: Int, choose: (Int) -> Unit) {
    val interactive = LocalPocketInteractive.current
    val indicators = rememberPocketCursorGroup(cursor, actions.indices.toList())
    Column(Modifier.pocketCursorGroup(indicators, pocketColors.cursor)) {
        actions.forEachIndexed { index, action ->
            val reveal = remember { BringIntoViewRequester() }
            val focused = cursor == index
            LaunchedEffect(interactive, focused) {
                if (interactive && focused) reveal.bringIntoView()
            }
            SettingsMenuRow(
                action.algorithm ?: stringResource(action.title), action.icon, focused,
                modifier = Modifier.pocketCursorTarget(indicators, index).bringIntoViewRequester(reveal),
                detail = action.detail, onChoose = if (interactive) ({ choose(index) }) else null
            )
        }
    }
}

@Composable
private fun ChecksumContent(dialog: ChecksumDialog, close: () -> Unit) {
    val context = LocalContext.current
    val sums = dialog.result
    val failure = dialog.failure
    Text(stringResource(Msg.checksums), style = MaterialTheme.typography.titleLarge)
    Text(requireNotNull(dialog.parent.propertyFile).item.name, style = MaterialTheme.typography.bodyMedium)
    when {
        sums != null -> {
            val names = stringArrayResource(R.array.checksum_names)
            val values = listOf(sums.crc32, sums.md5, sums.sha1, sums.sha256)
            Text(stringResource(Msg.checksum_hint), style = MaterialTheme.typography.bodySmall,
                color = pocketColors.secondaryText, modifier = Modifier.padding(vertical = 6.dp))
            val actions = values.mapIndexed { index, value ->
                ChecksumAction(Msg.checksums, R.drawable.ic_context_copy, value, names[index])
            } + listOf(ChecksumAction(Msg.checksum_copy_all, R.drawable.ic_context_copy), closeChecksumAction)
            ChecksumActions(actions, dialog.cursor) { index ->
                if (index == actions.lastIndex) close() else {
                    dialog.cursor = index
                    dialog.copy(context, index)
                }
            }
        }
        failure != null -> {
            Text(failure, color = MaterialTheme.colorScheme.error)
            ChecksumActions(listOf(closeChecksumAction), 0) { close() }
        }
        else -> {
            val progress by dialog.progress.collectAsState()
            val total = progress.total
            Text(stringResource(if (progress.preparing) Msg.pc_preparing_archive else Msg.checksum_calculating))
            val bar = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            if (total != null && total > 0) {
                val ratio = (progress.bytes.toDouble() / total).coerceIn(0.0, 1.0)
                LinearProgressIndicator(progress = { ratio.toFloat() }, modifier = bar)
                Text(stringResource(Msg.checksum_progress, formatFileSize(progress.bytes), formatFileSize(total),
                    (ratio * 100).toInt()))
            } else {
                LinearProgressIndicator(bar)
                Text(formatFileSize(progress.bytes))
            }
            OperationButton(stringResource(Msg.pc_cancel), true, action = close)
        }
    }
}
