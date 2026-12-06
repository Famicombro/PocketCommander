package com.famicombro.pocketcommander.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedStorageAccess

@Composable
internal fun FileManagerScreen(
    browser: BrowserViewModel,
    modifier: Modifier = Modifier,
    onInputSettings: () -> Unit,
    onDiagnostics: () -> Unit,
    onResetInput: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val access = remember(context) { SharedStorageAccess(context) }
    val state by browser.state.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }
    var modeOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var resetOpen by remember { mutableStateOf(false) }
    var pickerPanel by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedLegacyPermission by rememberSaveable { mutableStateOf(false) }
    var sourceError by remember { mutableStateOf<Int?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val panel = pickerPanel?.let(PanelId::valueOf)
        pickerPanel = null
        if (uri != null && panel != null) {
            if (uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) {
                browser.navigate(panel, BrowserLocation.Saf(uri.toString(), DocumentsContract.getTreeDocumentId(uri)))
            } else {
                sourceError = R.string.browser_saf_error
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestedLegacyPermission = true
        browser.checkSources(openGrantedRoot = true)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        browser.checkSources(openGrantedRoot = true)
    }

    fun requestAccess() {
        sourceError = null
        browser.expectSharedAccess(state.active)
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !requestedLegacyPermission) {
                permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
            } else {
                try {
                    settings.launch(access.settingsIntent())
                } catch (e: ActivityNotFoundException) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw e
                    settings.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        } catch (_: ActivityNotFoundException) {
            browser.cancelSharedAccessRequest()
            sourceError = R.string.storage_settings_error
        } catch (_: SecurityException) {
            browser.cancelSharedAccessRequest()
            sourceError = R.string.storage_settings_error
        }
    }

    if (resetOpen) {
        AlertDialog(
            onDismissRequest = { resetOpen = false },
            title = { Text(stringResource(R.string.input_reset)) },
            text = { Text(stringResource(R.string.input_reset_all_confirm)) },
            confirmButton = {
                TextButton(onClick = { resetOpen = false; onResetInput() }) {
                    Text(stringResource(R.string.input_confirm_reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { resetOpen = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }

    Column(modifier.fillMaxSize().padding(horizontal = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Row {
                Column {
                    TextButton(onClick = {
                        sourceError = null
                        menuOpen = true
                    }) { Text(stringResource(R.string.browser_sources)) }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.shared_storage)) },
                            onClick = {
                                menuOpen = false
                                browser.navigate(state.active, BrowserLocation.Volumes)
                                browser.checkSources()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_private)) },
                            onClick = {
                                menuOpen = false
                                browser.navigate(state.active, BrowserLocation.Private())
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.choose_storage_folder)) },
                            onClick = {
                                menuOpen = false
                                pickerPanel = state.active.name
                                try {
                                    picker.launch(null)
                                } catch (_: ActivityNotFoundException) {
                                    pickerPanel = null
                                    sourceError = R.string.browser_saf_error
                                } catch (_: SecurityException) {
                                    pickerPanel = null
                                    sourceError = R.string.browser_saf_error
                                }
                            }
                        )
                        if (state.access == SharedAccessStatus.PERMISSION_REQUIRED) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.allow_shared_storage)) },
                                onClick = {
                                    menuOpen = false
                                    requestAccess()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_history_back)) },
                            enabled = state.panel(state.active).history.isNotEmpty(),
                            onClick = {
                                menuOpen = false
                                browser.goBack(state.active)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browser_refresh)) },
                            onClick = {
                                menuOpen = false
                                browser.refresh(state.active)
                            }
                        )
                    }
                }
                Column {
                    TextButton(onClick = { modeOpen = true }) {
                        Text(stringResource(R.string.browser_display))
                    }
                    DropdownMenu(expanded = modeOpen, onDismissRequest = { modeOpen = false }) {
                        DisplayMode.entries.forEach { mode ->
                            val label = when (mode) {
                                DisplayMode.AUTO -> R.string.browser_mode_auto
                                DisplayMode.SINGLE -> R.string.browser_mode_single
                                DisplayMode.DUAL -> R.string.browser_mode_dual
                            }
                            DropdownMenuItem(
                                text = {
                                    val title = stringResource(label)
                                    Text(if (state.mode == mode) "✓ $title" else title)
                                },
                                onClick = {
                                    browser.setDisplay(mode)
                                    modeOpen = false
                                }
                            )
                        }
                    }
                }
                Column {
                    TextButton(onClick = { settingsOpen = true }) {
                        Text(stringResource(R.string.browser_settings))
                    }
                    DropdownMenu(expanded = settingsOpen, onDismissRequest = { settingsOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.input_settings)) },
                            onClick = { settingsOpen = false; onInputSettings() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.input_diagnostics)) },
                            onClick = { settingsOpen = false; onDiagnostics() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.input_reset)) },
                            onClick = { settingsOpen = false; resetOpen = true }
                        )
                    }
                }
            }
        }
            Row {
                PanelId.entries.forEach { id ->
                    val panelLabel = stringResource(R.string.browser_panel_number, id.number)
                    TextButton(
                        onClick = { browser.activate(id) },
                        modifier = Modifier.semantics { contentDescription = panelLabel }
                    ) {
                        Text(
                            "№${id.number}",
                            color = if (state.active == id) panelColor(id)
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        sourceError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(bottom = 4.dp)) {
            val dual = showTwoPanels(state.mode, maxWidth.value, maxHeight.value)
            LaunchedEffect(dual, state.volumeStatus) {
                if (dual) browser.showBoth()
            }
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val visible = if (dual) PanelId.entries else listOf(state.active)
                for (id in visible) {
                    key(id) {
                        FilePanel(
                            id = id,
                            state = state.panel(id),
                            active = state.active == id,
                            volumes = state.volumes,
                            volumeStatus = state.volumeStatus,
                            legacyUnavailable = state.access == SharedAccessStatus.LEGACY_UNAVAILABLE,
                            onActivate = { browser.activate(id) },
                            onParent = {
                                browser.activate(id)
                                browser.goToParent(id)
                            },
                            onDirectory = {
                                browser.activate(id)
                                browser.openDirectory(id, it)
                            },
                            onVolume = {
                                browser.activate(id)
                                browser.openVolume(id, it)
                            },
                            onPosition = { location, request, position ->
                                browser.rememberPosition(id, location, request, position)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}
