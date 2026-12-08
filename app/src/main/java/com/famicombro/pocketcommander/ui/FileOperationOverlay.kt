package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.formatFileSize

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
    onInstallAction: (FileOperationDialog.InstallApk) -> Unit
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f))
            .clickable(onClick = {}).clearAndSetSemantics { })
        Surface(
            modifier = Modifier.imePadding().padding(12.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.large
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                when (dialog) {
                    is FileOperationDialog.Name -> Unit
                    is FileOperationDialog.InstallApk -> {
                        Text("Установка APK", style = MaterialTheme.typography.titleLarge)
                        Text(dialog.source.item.name)
                        when (dialog.stage) {
                            ApkInstallStage.PERMISSION -> {
                                Text("Разрешите установку из Pocket Commander в настройках Android.")
                                OperationButton("Открыть настройки", confirmFocused) { onInstallAction(dialog) }
                            }
                            ApkInstallStage.CONTINUE ->
                                OperationButton("Продолжить установку", confirmFocused) { onInstallAction(dialog) }
                            ApkInstallStage.SETTINGS -> Text("Ожидание возврата из настроек Android")
                            ApkInstallStage.PREPARING ->
                                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        }
                        OperationButton("Отмена", !confirmFocused, operations::close)
                    }
                    is FileOperationDialog.Confirm -> {
                        Text("Удаление", style = MaterialTheme.typography.titleLarge)
                        Text(dialog.items.singleOrNull()?.item?.name ?: "Выбрано объектов: ${dialog.items.size}")
                        Text("Объекты будут удалены безвозвратно.")
                        OperationButton("Удалить", confirmFocused) { onConfirm(dialog.items) }
                        OperationButton("Отмена", !confirmFocused, operations::close)
                    }
                    is FileOperationDialog.Running -> {
                        val progress by operations.progress.collectAsState()
                        Text(dialog.command, style = MaterialTheme.typography.titleLarge)
                        if (dialog.counting) {
                            Text("Подсчёт…")
                        } else {
                            if (progress.item.isNotEmpty()) Text(progress.item)
                            Text("Обработано: ${progress.completed} из ${dialog.total}")
                            if (progress.bytes > 0) Text("Передано: ${formatFileSize(progress.bytes)}")
                        }
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        if (dialog.cancellable) OperationButton("Отмена", true, operations::close)
                    }
                    is FileOperationDialog.Message -> {
                        Text(dialog.title, style = MaterialTheme.typography.titleLarge)
                        dialog.lines.forEach { Text(it, Modifier.padding(top = 4.dp)) }
                        OperationButton("Закрыть", true, operations::close)
                    }
                }
            }
        }
    }
}

@Composable
private fun OperationButton(label: String, focused: Boolean, action: () -> Unit) {
    TextButton(onClick = action, modifier = Modifier.fillMaxWidth(),
        colors = if (focused) ButtonDefaults.textButtonColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        ) else ButtonDefaults.textButtonColors()) { Text(label) }
}
