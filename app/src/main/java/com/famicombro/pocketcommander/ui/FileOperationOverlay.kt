package com.famicombro.pocketcommander.ui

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
    cancelLabel: String = "Отмена",
    continueLabel: String = "Продолжить",
    stopInputRepeat: () -> Unit = {}
) {
    ConfirmationOverlayFrame {
        when (dialog) {
            is FileOperationDialog.Name -> Unit
            is FileOperationDialog.InstallApk -> {
                when (dialog.stage) {
                    ApkInstallStage.PERMISSION, ApkInstallStage.CONTINUE -> ConfirmationContent(
                        "Установка APK",
                        if (dialog.stage == ApkInstallStage.PERMISSION) "Открыть настройки" else "Продолжить установку",
                        cancelLabel, confirmFocused, { stopInputRepeat(); onInstallAction(dialog) },
                        { stopInputRepeat(); operations.close() }
                    ) {
                        Text(dialog.source.item.name)
                        Text(if (dialog.stage == ApkInstallStage.PERMISSION)
                            "Разрешите установку из неизвестных источников в настройках Android."
                        else "Продолжить установку выбранного приложения?")
                    }
                    ApkInstallStage.SETTINGS, ApkInstallStage.PREPARING -> {
                        Text("Установка APK", style = MaterialTheme.typography.titleLarge)
                        Text(dialog.source.item.name)
                        if (dialog.stage == ApkInstallStage.SETTINGS) Text("Ожидание возврата из настроек Android")
                        else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        OperationButton(cancelLabel, !confirmFocused, action = operations::close)
                    }
                }
            }
            is FileOperationDialog.Confirm -> {
                ConfirmationContent("Удаление", "Удалить", cancelLabel, confirmFocused,
                    onConfirm = { stopInputRepeat(); onConfirm(dialog.items) },
                    onCancel = { stopInputRepeat(); operations.close() }) {
                    Text(dialog.items.singleOrNull()?.item?.name ?: "Выбрано объектов: ${dialog.items.size}")
                    Text("Объекты будут удалены безвозвратно.")
                }
            }
            is FileOperationDialog.Running -> {
                if (dialog.asking) {
                    ConfirmationContent("Прервать операцию?", "Прервать", continueLabel,
                        dialog.interruptFocused, { stopInputRepeat(); operations.interrupt() },
                        { stopInputRepeat(); dialog.continueWork() }) {
                        Text(dialog.command)
                    }
                } else {
                    val phase by dialog.phase.collectAsState()
                    val status = when {
                        phase == OperationPhase.CLEANUP -> "Очистка временных файлов…"
                        dialog.cancelling -> "Отмена операции…"
                        phase == OperationPhase.FINISHING -> "Завершение операции…"
                        else -> null
                    }
                    Text(dialog.command, style = MaterialTheme.typography.titleLarge)
                    if (dialog.counting) {
                        Text(status ?: "Подсчёт…")
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    } else {
                        val progress by operations.progress.collectAsState()
                        RunningProgress(progress, status)
                    }
                    if (dialog.cancellable && !dialog.cancelling && phase != OperationPhase.CLEANUP) {
                        OperationButton(cancelLabel, true, action = operations::close)
                    }
                }
            }
            is FileOperationDialog.Message -> {
                Text(dialog.title, style = MaterialTheme.typography.titleLarge)
                dialog.lines.forEach { Text(it, Modifier.padding(top = 4.dp)) }
                OperationButton("Закрыть", true, action = operations::close)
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
            input.settingsHandler = handle
            input.stopRepeating()
            onDispose {
                if (input.settingsHandler === handle) input.settingsHandler = null
                input.stopRepeating()
                detach?.invoke()
            }
        }
        ConfirmationSurface {
            ConfirmationContent(title, confirmLabel, cancelLabel, confirmFocused, onConfirm, onCancel,
                busyLabel, information = information)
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
        Column(Modifier.pocketCursorGroup(indicators, MaterialTheme.colorScheme.secondaryContainer, 50.dp)) {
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
private fun RunningProgress(progress: OperationProgress, status: String?) {
    ProgressLine(status ?: if (progress.checking) "Проверка извлечённых файлов" else progress.stage.label.ifEmpty { "Выполнение" })
    ProgressLine(progress.item.ifEmpty { "—" })
    ProgressLine("Файлы: ${progress.files} / ${progress.totals.files ?: "—"}")
    val bytes = progress.bytes
    val data = if (bytes > 0 || progress.totals.bytes != null) formatFileSize(bytes) else "—"
    ProgressLine("Данные: $data / ${progress.totals.bytes?.let(::formatFileSize) ?: "—"}")
    val percent = progress.percent
    ProgressLine(percent?.let { "$it%" } ?: if (progress.stage == ProgressStage.ZIP_READ) "Подготовка архива"
        else "Общий объём неизвестен")
    val bar = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    if (percent == null) LinearProgressIndicator(bar, strokeCap = StrokeCap.Round, gapSize = 0.dp)
    else LinearProgressIndicator(progress = { percent / 100f }, modifier = bar,
        strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {})
    val speed = progress.bytesPerSecond?.let { "${formatFileSize(it)}/с" }
        ?: progress.filesPerSecond?.let { "${(it * 10).toLong() / 10.0} файл/с" } ?: "—"
    ProgressLine("Прошло: ${progressTime(progress.elapsedMillis)} · $speed")
    val remaining = progress.remainingMillis.takeIf { status == null }
    ProgressLine("Осталось: ${remaining?.let(::progressTime)?.let { "≈ $it" } ?: "—"}")
}

@Composable
private fun ProgressLine(text: String) {
    Text(text, Modifier.fillMaxWidth().heightIn(min = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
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
    val button = modifier.fillMaxWidth().pocketCursor(focused && showBackground, scheme.secondaryContainer,
        shape = MaterialTheme.shapes.extraLarge)
    if (interactive) {
        TextButton(onClick = action, modifier = button,
            colors = ButtonDefaults.textButtonColors(
                contentColor = if (focused) scheme.onSecondaryContainer else scheme.primary
            )) { Text(label) }
    } else {
        Box(button.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (focused) scheme.onSecondaryContainer else scheme.primary,
                style = MaterialTheme.typography.labelLarge)
        }
    }
}
