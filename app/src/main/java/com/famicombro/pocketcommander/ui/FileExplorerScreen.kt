package com.famicombro.pocketcommander.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.FileSystemService
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedStorageAccess
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.VolumeUnavailableException
import com.famicombro.pocketcommander.model.FileItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

private sealed interface ExplorerSource {
    data object Private : ExplorerSource
    data class Saf(val uri: Uri) : ExplorerSource
    data class Shared(val volume: SharedVolume) : ExplorerSource
}

@Composable
fun FileManagerScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val fileSystemService = remember(context) { FileSystemService(context) }
    val access = remember(context) { SharedStorageAccess(context) }
    val activity = LocalActivity.current
    val lifecycle = (activity as? LifecycleOwner)?.lifecycle
    val directory = remember(context) { context.filesDir }
    var source by remember { mutableStateOf<ExplorerSource>(ExplorerSource.Private) }
    var reload by remember { mutableIntStateOf(0) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    var storageError by remember { mutableStateOf<Int?>(null) }
    var choosingStorage by remember { mutableStateOf(false) }
    var requestedLegacyPermission by remember { mutableStateOf(false) }
    var resumed by remember(lifecycle) {
        mutableStateOf(lifecycle == null || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    reload++
                    resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                }
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    val selectedSource = source
    val canReadSource = resumed || selectedSource !is ExplorerSource.Shared
    var result by remember(selectedSource, reload, canReadSource) {
        mutableStateOf<Result<List<FileItem>>?>(null)
    }
    val accessStatus = remember(access, reload, resumed) { access.status() }
    var volumes by remember(access, reload, resumed, accessStatus, choosingStorage) {
        mutableStateOf<Result<List<SharedVolume>>?>(null)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestedLegacyPermission = true
        reload++
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            source = ExplorerSource.Saf(uri)
            reload++
        }
    }

    LaunchedEffect(fileSystemService, selectedSource, reload, canReadSource) {
        if (canReadSource) {
            val loaded = when (selectedSource) {
                ExplorerSource.Private -> fileSystemService.listFiles(directory.absolutePath)
                is ExplorerSource.Saf -> fileSystemService.listTree(selectedSource.uri)
                is ExplorerSource.Shared -> fileSystemService.listSharedVolume(access, selectedSource.volume)
            }
            coroutineContext.ensureActive()
            result = loaded
        }
    }

    LaunchedEffect(access, reload, resumed, accessStatus, choosingStorage) {
        if (resumed && choosingStorage && accessStatus == SharedAccessStatus.ALLOWED) {
            try {
                val discovered = access.volumes()
                coroutineContext.ensureActive()
                volumes = Result.success(discovered)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                volumes = Result.failure(e)
            }
        }
    }

    fun openSafPicker() {
        pickerError = null
        try {
            picker.launch(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pickerError = e.localizedMessage ?: "Не удалось открыть выбор каталога"
        }
    }

    if (choosingStorage) {
        AlertDialog(
            onDismissRequest = { choosingStorage = false },
            title = { Text(stringResource(R.string.shared_storage)) },
            text = {
                val discovered = volumes
                when {
                    accessStatus == SharedAccessStatus.LEGACY_UNAVAILABLE ->
                        Text(stringResource(R.string.legacy_storage_unavailable))
                    accessStatus == SharedAccessStatus.PERMISSION_REQUIRED ->
                        Text(stringResource(R.string.shared_storage_permission_required))
                    discovered == null -> CircularProgressIndicator()
                    discovered.isFailure -> Text(stringResource(R.string.storage_discovery_error))
                    discovered.getOrThrow().isEmpty() -> Text(stringResource(R.string.no_shared_volumes))
                    else -> LazyColumn {
                        items(discovered.getOrThrow(), key = { it.root.path }) { volume ->
                            TextButton(onClick = {
                                source = ExplorerSource.Shared(volume)
                                reload++
                                choosingStorage = false
                            }) {
                                Text(
                                    if (volume.readOnly) stringResource(R.string.read_only_volume, volume.label)
                                    else volume.label
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (accessStatus == SharedAccessStatus.PERMISSION_REQUIRED) {
                    TextButton(onClick = {
                        storageError = null
                        try {
                            val openLegacySettings = requestedLegacyPermission &&
                                activity?.shouldShowRequestPermissionRationale(
                                    Manifest.permission.READ_EXTERNAL_STORAGE
                                ) == false
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !openLegacySettings) {
                                permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                            } else if (activity != null) {
                                try {
                                    activity.startActivity(access.settingsIntent())
                                } catch (e: ActivityNotFoundException) {
                                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw e
                                    activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                }
                            } else {
                                storageError = R.string.storage_settings_error
                                choosingStorage = false
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            storageError = R.string.storage_settings_error
                            choosingStorage = false
                        }
                    }) { Text(stringResource(R.string.allow_shared_storage)) }
                } else if (accessStatus == SharedAccessStatus.LEGACY_UNAVAILABLE) {
                    TextButton(onClick = {
                        choosingStorage = false
                        openSafPicker()
                    }) { Text(stringResource(R.string.choose_storage_folder)) }
                }
            },
            dismissButton = {
                TextButton(onClick = { choosingStorage = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Pocket Commander", style = MaterialTheme.typography.titleLarge)
        Button(onClick = ::openSafPicker) {
            Text(stringResource(R.string.choose_storage_folder))
        }
        pickerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = {
            storageError = null
            reload++
            choosingStorage = true
        }) { Text(stringResource(R.string.shared_storage)) }
        storageError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (selectedSource is ExplorerSource.Saf) {
            Text("Выбранный каталог", style = MaterialTheme.typography.titleMedium)
            Text("Доступ на текущий сеанс", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { source = ExplorerSource.Private }) { Text("Каталог приложения") }
        } else if (selectedSource is ExplorerSource.Shared) {
            Text(selectedSource.volume.label, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { source = ExplorerSource.Private }) { Text("Каталог приложения") }
        } else {
            Text("Каталог приложения", style = MaterialTheme.typography.titleMedium)
            Text(directory.absolutePath, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { reload++ }) { Text("Обновить") }

        val loaded = result
        when {
            loaded == null -> CircularProgressIndicator()
            selectedSource is ExplorerSource.Shared && loaded.exceptionOrNull() is SecurityException ->
                Text(stringResource(R.string.shared_storage_permission_required))
            loaded.exceptionOrNull() is VolumeUnavailableException ->
                Text(stringResource(R.string.shared_volume_unavailable))
            loaded.isFailure -> Text(
                text = "Ошибка чтения: ${loaded.exceptionOrNull()?.localizedMessage ?: "Неизвестная ошибка"}",
                color = MaterialTheme.colorScheme.error
            )
            else -> {
                val files = loaded.getOrThrow()
                if (files.isEmpty()) {
                    Text("Каталог пуст")
                } else {
                    Text("Элементов: ${files.size}", style = MaterialTheme.typography.bodySmall)
                    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        items(files) { file ->
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Text(file.name)
                                val details = if (file.isDirectory) {
                                    "Папка"
                                } else {
                                    file.size?.let { fileSystemService.formatFileSize(it) }
                                        ?: "Размер неизвестен"
                                }
                                Text(details, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
