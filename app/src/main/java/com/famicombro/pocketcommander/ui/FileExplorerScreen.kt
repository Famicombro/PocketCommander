package com.famicombro.pocketcommander.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.filesystem.FileSystemService
import com.famicombro.pocketcommander.model.FileItem

/** Build 002: чтение выбранного корня SAF без изменения пользовательских файлов. */
@Composable
fun FileManagerScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val fileSystemService = remember(context) { FileSystemService(context) }
    val directory = context.filesDir
    var treeUri by remember { mutableStateOf<Uri?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var pickerError by remember { mutableStateOf<String?>(null) }
    val selectedTree = treeUri
    var result by remember(selectedTree, reload) { mutableStateOf<Result<List<FileItem>>?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            treeUri = uri
            reload++
        }
    }

    LaunchedEffect(fileSystemService, directory, selectedTree, reload) {
        result = if (selectedTree == null) {
            fileSystemService.listFiles(directory.absolutePath)
        } else {
            fileSystemService.listTree(selectedTree)
        }
    }

    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Pocket Commander", style = MaterialTheme.typography.titleLarge)
        Button(onClick = {
            pickerError = null
            try {
                picker.launch(null)
            } catch (e: Exception) {
                pickerError = e.localizedMessage ?: "Не удалось открыть выбор каталога"
            }
        }) {
            Text("Выбрать каталог")
        }
        pickerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (selectedTree != null) {
            Text("Выбранный каталог", style = MaterialTheme.typography.titleMedium)
            Text("Доступ на текущий сеанс", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { treeUri = null }) { Text("Каталог приложения") }
        } else {
            Text("Каталог приложения", style = MaterialTheme.typography.titleMedium)
            Text(directory.absolutePath, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { reload++ }) { Text("Обновить") }

        val loaded = result
        when {
            loaded == null -> CircularProgressIndicator()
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
