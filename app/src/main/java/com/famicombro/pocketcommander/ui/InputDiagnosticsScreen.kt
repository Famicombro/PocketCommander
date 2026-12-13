package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter

@Composable
internal fun InputDiagnosticsScreen(input: AndroidInputAdapter, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val title = stringResource(R.string.input_diagnostics)
    BackHandler {
        input.observeSystemBack()
        input.closeDiagnostics()
    }
    Column(modifier.fillMaxSize().padding(horizontal = 8.dp).pocketEnter(PocketMotion.Screen), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.input_diagnostic_exit_hint), style = MaterialTheme.typography.titleLarge)
        DiagnosticDevice(input)
        DiagnosticLastPress(input)
        DiagnosticJournal(input, Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DiagnosticButton(R.string.input_clear, R.drawable.ic_input_sweep, Modifier.weight(1f), input::clearDiagnostics)
            DiagnosticButton(R.string.input_copy, R.drawable.ic_context_copy, Modifier.weight(1f)) {
                val report = input.diagnostics.joinToString("\n\n") { event ->
                    appText(Msg.diag_map, event.details, event.actions.joinToString { appText(it.label) }.ifEmpty { "—" })
                }
                val text = listOf(report, input.trace.snapshot().joinToString("\n\n"))
                    .filter(String::isNotBlank).joinToString("\n\n")
                if (text.isNotEmpty()) context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(title, text))
            }
            DiagnosticButton(R.string.input_diagnostic_exit, R.drawable.ic_input_back, Modifier.weight(1f), input::closeDiagnostics)
        }
    }
}

@Composable
private fun DiagnosticDevice(input: AndroidInputAdapter) {
    val device = input.devices.firstOrNull { it.deviceId == input.activeInput?.deviceId } ?: input.devices.firstOrNull()
    Text(device?.name ?: stringResource(R.string.input_no_device), style = MaterialTheme.typography.titleSmall,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (device != null) {
        Text("ID ${device.deviceId} · VID ${device.profile.vendor} · PID ${device.profile.product} · ${device.profile.descriptor}",
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DiagnosticLastPress(input: AndroidInputAdapter) {
    val press = input.lastDiagnosticPress
    Text(press?.binding?.friendlyName() ?: appText(Msg.pc_waiting_for_input), style = MaterialTheme.typography.headlineSmall,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    val label = (press?.hotkey?.label ?: press?.action?.label)?.let { stringResource(it) } ?: "—"
    Text(stringResource(R.string.input_mapping, label), style = MaterialTheme.typography.bodyMedium,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (press != null) Text("KeyCode ${press.binding.key} · ScanCode ${press.binding.scan} · 0x${press.binding.source.toString(16)}",
        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun DiagnosticJournal(input: AndroidInputAdapter, modifier: Modifier) {
    val log = input.diagnostics
    val list = rememberLazyListState()
    LazyColumn(modifier.fillMaxWidth().pocketScrollIndicator(list, sideGutter = 4.dp), state = list,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "journal-head") { Spacer(Modifier.height(1.dp)) }
        if (log.isEmpty()) item {
            Text(stringResource(R.string.input_diagnostic_hint), style = MaterialTheme.typography.bodySmall)
        }
        items(log.asReversed(), key = { it.id }) { event ->
            val actions = event.actions.map { stringResource(it.label) }.joinToString()
            if (actions.isNotEmpty()) Text(actions, style = MaterialTheme.typography.labelMedium)
            Text(event.details, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DiagnosticButton(label: Int, icon: Int, modifier: Modifier, onClick: () -> Unit) {
    TextButton(onClick, modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(2.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(icon), contentDescription = null)
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
        }
    }
}
