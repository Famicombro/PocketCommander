package com.famicombro.pocketcommander.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter

@Composable
internal fun InputDiagnosticsScreen(input: AndroidInputAdapter, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val log = input.diagnostics
    val trace = input.trace.snapshot()
    val reportTitle = stringResource(R.string.input_diagnostics)
    val options = buildList {
        add(ControlOption(if (input.trace.enabled) "Выключить трассировку" else "Включить трассировку") {
            input.trace.enabled = !input.trace.enabled
        })
        add(ControlOption(stringResource(R.string.input_clear)) {
            input.clearDiagnostics()
            input.trace.clear()
        })
        if (log.isNotEmpty() || trace.isNotEmpty()) {
            add(ControlOption(stringResource(R.string.input_copy)) {
                val report = log.joinToString("\n\n") { event ->
                    "${event.details}\nAction mapping: ${event.actions.joinToString { it.name }.ifEmpty { "—" }}"
                }
                val text = listOf(report, trace.joinToString("\n\n")).filter { it.isNotBlank() }.joinToString("\n\n")
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(reportTitle, text))
            })
        }
        if (log.isEmpty() && trace.isEmpty()) add(ControlOption(stringResource(R.string.input_diagnostic_hint)))
        trace.asReversed().forEach { add(ControlOption("Трассировка", it)) }
        log.asReversed().forEach { event ->
            val actions = event.actions.map { stringResource(it.label) }.joinToString().ifEmpty { "—" }
            add(ControlOption(stringResource(R.string.input_mapping, actions), event.details))
        }
    }
    ControlList(
        input, reportTitle, options,
        onBack = input::closeDiagnostics,
        modifier = modifier,
        hint = if (input.trace.enabled) "Трассировка действует и в файловом браузере." else null
    )
}
