package com.famicombro.pocketcommander.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputMode

@Composable
internal fun InputDiagnosticsScreen(input: AndroidInputAdapter, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val log = input.diagnostics
    val reportTitle = stringResource(R.string.input_diagnostics)
    BackHandler {
        input.observeSystemBack()
        input.show(InputMode.SETTINGS)
    }

    Column(modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Row {
            TextButton(onClick = { input.show(InputMode.SETTINGS) }) { Text(stringResource(R.string.input_back)) }
            TextButton(onClick = input::clearDiagnostics, enabled = log.isNotEmpty()) {
                Text(stringResource(R.string.input_clear))
            }
            TextButton(
                enabled = log.isNotEmpty(),
                onClick = {
                    val text = log.joinToString("\n\n") { event ->
                        "${event.details}\nAction mapping: ${event.actions.joinToString { it.name }.ifEmpty { "—" }}"
                    }
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(reportTitle, text))
                }
            ) { Text(stringResource(R.string.input_copy)) }
        }
        if (log.isEmpty()) Text(stringResource(R.string.input_diagnostic_hint))
        LazyColumn {
            items(log.asReversed()) { event ->
                val actions = event.actions.map { stringResource(it.label) }.joinToString().ifEmpty { "—" }
                SelectionContainer {
                    Text(
                        "${event.details}\n${stringResource(R.string.input_mapping, actions)}",
                        Modifier.padding(vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
