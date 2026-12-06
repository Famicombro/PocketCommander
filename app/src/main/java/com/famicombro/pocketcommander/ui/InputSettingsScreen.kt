package com.famicombro.pocketcommander.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.ControllerProfile
import com.famicombro.pocketcommander.input.InputAction
import com.famicombro.pocketcommander.input.InputMode
import com.famicombro.pocketcommander.input.defaultBindings

@Composable
internal fun InputSettingsScreen(input: AndroidInputAdapter, modifier: Modifier = Modifier) {
    var selected by remember { mutableStateOf<ControllerProfile?>(null) }
    var chooseDevice by remember { mutableStateOf(false) }
    val devices = input.devices
    val current = devices.firstOrNull { it.profile == selected } ?: devices.firstOrNull()
    val profile = current?.profile
    val custom = profile?.let(input.layout::overrides).orEmpty()
    val learning = input.learning

    fun back() {
        when {
            input.learning != null -> input.show(InputMode.SETTINGS)
            chooseDevice -> chooseDevice = false
            else -> input.show(InputMode.BROWSER)
        }
    }

    BackHandler(onBack = ::back)
    DisposableEffect(input) {
        input.onSettingsBack = ::back
        onDispose { input.onSettingsBack = null }
    }

    if (chooseDevice) {
        Column(modifier.fillMaxSize().padding(8.dp)) {
            Text(stringResource(R.string.input_choose_device), style = MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(devices, key = { it.deviceId }) { device ->
                    TextButton(onClick = {
                        selected = device.profile
                        chooseDevice = false
                    }) { Text("${device.name} · ${device.deviceId}") }
                }
            }
            TextButton(onClick = { chooseDevice = false }) { Text(stringResource(android.R.string.cancel)) }
        }
        return
    }

    if (learning != null) {
        Surface(modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.input_wait), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(learning.label))
                val candidate = input.candidate
                when {
                    input.ambiguous -> Text(stringResource(R.string.input_ambiguous))
                    candidate == null -> Text(stringResource(R.string.input_neutral))
                    else -> {
                        Text(candidate.binding.label())
                        val capturedDevice = devices.firstOrNull { it.profile == candidate.profile }
                        Text(capturedDevice?.name ?: candidate.profile?.descriptor.orEmpty())
                        val conflict = input.conflict()
                        if (conflict != null) {
                            Text(stringResource(R.string.input_conflict, stringResource(conflict.label)))
                        }
                        TextButton(onClick = { selected = input.confirm() }) {
                            Text(stringResource(if (conflict == null) R.string.input_confirm else R.string.input_replace))
                        }
                    }
                }
                TextButton(onClick = { input.show(InputMode.SETTINGS) }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        }
        return
    }

    Column(modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.input_settings),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(vertical = 8.dp)
            )
            TextButton(onClick = { input.show(InputMode.DIAGNOSTICS) }) { Text(stringResource(R.string.input_diagnostics)) }
        }
        Column {
            TextButton(onClick = { chooseDevice = true }, enabled = devices.isNotEmpty()) {
                Text(current?.let { "${it.name} · ${it.deviceId}" } ?: stringResource(R.string.input_no_device))
            }
        }
        TextButton(onClick = { profile?.let(input::resetLayout) }, enabled = profile != null) {
            Text(stringResource(R.string.input_reset))
        }
        LazyColumn(Modifier.weight(1f)) {
            items(InputAction.entries, key = { it.name }) { action ->
                val binding = if (action in custom) custom[action] else defaultBindings[action]
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.input_settings),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(vertical = 8.dp)
            )
                    Column(Modifier.weight(1f)) {
                        TextButton(onClick = { input.learn(action) }) { Text(stringResource(action.label)) }
                        Text(
                            binding?.let {
                                if (action !in custom && (action == InputAction.PAGE_UP || action == InputAction.PAGE_DOWN)) {
                                    "${it.label()} / AXIS_HAT_X"
                                } else if (action !in custom &&
                                    (action == InputAction.MOVE_UP || action == InputAction.MOVE_DOWN)
                                ) {
                                    "${it.label()} / AXIS_HAT_Y"
                                } else it.label()
                            } ?: stringResource(R.string.input_unassigned),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 12.dp)
                        )
                    }
                    TextButton(onClick = { profile?.let { input.remove(it, action) } }, enabled = profile != null && binding != null) {
                        Text(stringResource(R.string.input_remove))
                    }
                }
            }
        }
    }
}
