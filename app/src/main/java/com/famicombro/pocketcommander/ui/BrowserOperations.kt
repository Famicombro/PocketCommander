package com.famicombro.pocketcommander.ui

import android.os.SystemClock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.famicombro.pocketcommander.filesystem.FileOperations
import com.famicombro.pocketcommander.filesystem.FileProgress
import com.famicombro.pocketcommander.filesystem.OperationFailure
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.VolumeUnavailableException
import com.famicombro.pocketcommander.filesystem.formatFileSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException

internal data class FileBuffer(val items: List<OperationSource>, val move: Boolean) {
    fun afterMove(completed: Set<OperationSource>): FileBuffer? =
        copy(items = items.filterNot(completed::contains)).takeIf { it.items.isNotEmpty() }
}

internal sealed interface FileOperationDialog {
    data class Confirm(val items: List<OperationSource>) : FileOperationDialog
    data class Running(val command: String, val total: Int, val counting: Boolean = false) : FileOperationDialog
    data class Message(val title: String, val lines: List<String>) : FileOperationDialog
}

internal class FileOperationNotice(
    val title: String,
    val lines: List<String>,
    val hasIssues: Boolean
) {
    val durationMillis = if (hasIssues) 4_000L else 2_000L
    val expiresAt = SystemClock.elapsedRealtime() + durationMillis
}

internal class BrowserOperations {
    companion object {
        private val mutation = Mutex()
    }

    var buffer by mutableStateOf<FileBuffer?>(null)
        private set
    var dialog by mutableStateOf<FileOperationDialog?>(null)
        private set
    var notice by mutableStateOf<FileOperationNotice?>(null)
        private set
    val progress = MutableStateFlow(FileProgress())
    private var running: Job? = null

    fun stage(items: List<OperationSource>, move: Boolean) {
        if (items.isNotEmpty()) buffer = FileBuffer(items, move)
    }

    fun close() {
        if (dialog is FileOperationDialog.Running) running?.cancel()
        else dialog = null
    }

    fun confirm(items: List<OperationSource>) {
        if (items.isNotEmpty()) dialog = FileOperationDialog.Confirm(items)
    }

    fun message(title: String, line: String) {
        dialog = FileOperationDialog.Message(title, listOf(line))
    }

    fun notifyFailure(title: String, line: String) {
        notice = FileOperationNotice(title, listOf(line), hasIssues = true)
    }

    fun dismissNotice(shown: FileOperationNotice) {
        if (notice === shown) notice = null
    }

    fun properties(scope: CoroutineScope, storage: OperationStorage, items: List<OperationSource>) {
        if (items.isEmpty()) return
        val title = "Свойства"
        progress.value = FileProgress()
        dialog = FileOperationDialog.Running(title, items.size, counting = true)
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var result: List<String>? = null
            try {
                result = withContext(Dispatchers.IO) {
                    val properties = FileOperations().properties(items.map { storage.source(it, requireUnchanged = false) })
                    val item = items.singleOrNull()?.item
                    buildList {
                        if (item != null) {
                            add("Имя: ${item.name}")
                            add(if (item.isDirectory) "Тип: Папка" else "Тип: Файл")
                            if (!item.isDirectory) {
                                add("Расширение: ${item.name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && !item.name.startsWith(".$it") } ?: "Нет"}")
                            }
                            val format = java.text.DateFormat.getDateTimeInstance()
                            val modified = properties.modified?.let { format.format(java.util.Date(it)) }
                            add("Дата изменения: ${modified ?: "Недоступно"}")
                            properties.created?.let { add("Дата создания: ${format.format(java.util.Date(it))}") }
                        } else add("Объектов: ${items.size}")
                        if (item?.isDirectory == false) {
                            add("Размер: ${formatFileSize(properties.size)}")
                        } else {
                            add("Общий размер: ${formatFileSize(properties.size)}")
                            add("Файлов: ${properties.files}")
                            add("Вложенных папок: ${properties.folders}")
                        }
                        if (properties.incomplete) add("Неполный результат. Учтены только доступные сведения.")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                result = listOf("Не удалось получить свойства. ${describe(error)}")
            } finally {
                dialog = result?.let { FileOperationDialog.Message(title, it) }
            }
        }
    }

    fun execute(
        scope: CoroutineScope,
        storage: OperationStorage,
        items: List<OperationSource>,
        destination: BrowserLocation?,
        move: Boolean = false,
        delete: Boolean = false,
        useBuffer: Boolean = false,
        refresh: () -> Unit
    ) {
        if (items.isEmpty()) return
        val title = when {
            delete -> "Удаление"
            move -> "Перемещение"
            else -> "Копирование"
        }
        if (!delete && destination == null) {
            notifyFailure(title, "Каталог назначения отсутствует или недоступен.")
            return
        }
        if (!mutation.tryLock()) {
            notifyFailure(title, "Дождитесь завершения другой файловой операции.")
            return
        }
        val originalBuffer = buffer
        val completed = linkedSetOf<OperationSource>()
        val failures = mutableListOf<OperationFailure>()
        var cancelled = false
        var processed = 0
        var timestampsSkipped = 0
        notice = null
        progress.value = FileProgress()
        dialog = FileOperationDialog.Running(title, items.size)
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                var bytes = 0L
                var lastUpdate = 0L
                val engine = FileOperations()
                items.forEach { item ->
                    progress.value = FileProgress(item.item.name, processed, bytes)
                    try {
                        withContext(Dispatchers.IO) {
                            val source = storage.source(item)
                            if (delete) engine.delete(source)
                            else {
                                val target = storage.directory(requireNotNull(destination))
                                val sameParent = storage.checkTransfer(source, target, destination)
                                timestampsSkipped += engine.copy(source, target, move, sameParent) { count ->
                                    bytes += count
                                    if (System.nanoTime() - lastUpdate > 100_000_000L) {
                                        lastUpdate = System.nanoTime()
                                        progress.value = FileProgress(item.item.name, processed, bytes)
                                    }
                                }
                            }
                            // Record completion before returning across a cancellable dispatcher boundary.
                            completed.add(item)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        failures += OperationFailure(item.item.name, describe(error))
                    }
                    processed++
                }
            } catch (error: CancellationException) {
                cancelled = true
                if (error.suppressed.isNotEmpty()) {
                    failures += OperationFailure(progress.value.item, "Не удалось полностью убрать незавершённую копию.")
                }
            } finally {
                mutation.unlock()
                if (useBuffer && move && buffer == originalBuffer) buffer = originalBuffer?.afterMove(completed)
                refresh()
                dialog = null
                val lines = buildList {
                    if (completed.isEmpty()) add("Не выполнено: ${items.size} из ${items.size}")
                    else add("Успешно: ${completed.size} из ${items.size}")
                    if (cancelled) add("Операция отменена. Для текущего объекта проверьте состояние источника и назначения.")
                    if (timestampsSkipped > 0) add("Не удалось сохранить дату изменения для объектов: $timestampsSkipped.")
                    failures.forEach { add("${it.item} — ${it.reason}") }
                }
                notice = FileOperationNotice(
                    title, lines, hasIssues = cancelled || completed.size != items.size || timestampsSkipped > 0
                )
            }
        }
    }

    private fun describe(error: Exception): String = when (error) {
        is FileAlreadyExistsException -> "Объект с таким именем уже существует."
        is AccessDeniedException -> "Нет доступа к объекту."
        is VolumeUnavailableException -> "Накопитель недоступен."
        is SecurityException -> error.message ?: "Нет разрешения на операцию."
        else -> error.message ?: "Ошибка файловой системы."
    }
}
