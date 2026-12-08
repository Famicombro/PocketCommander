package com.famicombro.pocketcommander.ui

import android.os.SystemClock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.famicombro.pocketcommander.filesystem.ConflictChoice
import com.famicombro.pocketcommander.filesystem.FileOperations
import com.famicombro.pocketcommander.filesystem.FileProgress
import com.famicombro.pocketcommander.filesystem.OperationFailure
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.TransferConflict
import com.famicombro.pocketcommander.filesystem.validateOperationName
import com.famicombro.pocketcommander.filesystem.VolumeUnavailableException
import com.famicombro.pocketcommander.filesystem.formatFileSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

internal class TransferConflictPolicy {
    private val choices = mutableMapOf<Pair<Boolean, Boolean>?, ConflictChoice>()

    suspend fun resolve(conflict: TransferConflict, ask: suspend () -> ConflictAnswer): ConflictChoice {
        // All self-copy conflicts expose the same choices, even in a mixed file/folder group.
        val kind = if (conflict.sameObject) null else conflict.source.isDirectory to conflict.existing.isDirectory
        val saved = choices[kind]
        val compatible = when (saved) {
            ConflictChoice.REPLACE -> conflict.canReplace
            ConflictChoice.MERGE -> conflict.canMerge
            else -> true
        }
        if (saved != null && compatible) return saved
        val answer = ask()
        if (answer.applyToAll && answer.choice != ConflictChoice.CANCEL) choices[kind] = answer.choice
        return answer.choice
    }
}

internal sealed interface FileOperationDialog {
    data class Confirm(val items: List<OperationSource>) : FileOperationDialog
    data class Running(
        val command: String, val total: Int, val counting: Boolean = false, val cancellable: Boolean = true
    ) : FileOperationDialog
    data class Message(val title: String, val lines: List<String>) : FileOperationDialog
    class InstallApk(val source: OperationSource, allowed: Boolean) : FileOperationDialog {
        var stage by mutableStateOf(if (allowed) ApkInstallStage.PREPARING else ApkInstallStage.PERMISSION)
            private set

        fun openSettings() = transition(ApkInstallStage.PERMISSION, ApkInstallStage.SETTINGS)

        fun settingsReturned(allowed: Boolean) = transition(
            ApkInstallStage.SETTINGS, if (allowed) ApkInstallStage.CONTINUE else ApkInstallStage.PERMISSION
        )

        fun continueInstall() = transition(ApkInstallStage.CONTINUE, ApkInstallStage.PREPARING)

        fun requirePermission() = transition(ApkInstallStage.PREPARING, ApkInstallStage.PERMISSION)

        private fun transition(from: ApkInstallStage, to: ApkInstallStage): Boolean {
            if (stage != from) return false
            stage = to
            return true
        }
    }
    class Name(
        val panel: PanelId,
        val directory: BrowserLocation,
        val source: OperationSource?
    ) : FileOperationDialog {
        val title = if (source == null) "Создать папку" else "Переименовать"
        private val initial = source?.item?.name.orEmpty()
        var value by mutableStateOf(TextFieldValue(initial,
            TextRange(0, if (source?.item?.isDirectory == false) extensionStart(initial) else initial.length)))
        var error by mutableStateOf<String?>(null)
        var confirmedExtension by mutableStateOf<String?>(null)
        var submitting by mutableStateOf(false)
    }
}

internal enum class ApkInstallStage { PERMISSION, SETTINGS, CONTINUE, PREPARING }

private fun extensionStart(name: String): Int =
    name.lastIndexOf('.').takeIf { it > 0 && it < name.lastIndex } ?: name.length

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
    var conflict by mutableStateOf<FileConflict?>(null)
        private set
    var notice by mutableStateOf<FileOperationNotice?>(null)
        private set
    val progress = MutableStateFlow(FileProgress())
    private var running: Job? = null

    fun stage(items: List<OperationSource>, move: Boolean) {
        if (items.isNotEmpty()) buffer = FileBuffer(items, move)
    }

    fun close() {
        when (val active = dialog) {
            is FileOperationDialog.Name -> if (!active.submitting) dialog = null
            is FileOperationDialog.Running -> if (active.cancellable) running?.cancel()
            else -> dialog = null
        }
    }

    fun editName(panel: PanelId, directory: BrowserLocation, source: OperationSource? = null) {
        dialog = FileOperationDialog.Name(panel, directory, source)
    }

    fun requestApkInstall(source: OperationSource, allowed: Boolean) {
        if (dialog == null) dialog = FileOperationDialog.InstallApk(source, allowed)
    }

    fun submitName(scope: CoroutineScope, storage: OperationStorage, browser: BrowserViewModel, edit: FileOperationDialog.Name) {
        if (dialog !== edit || edit.submitting) return
        val name = edit.value.text
        try {
            validateOperationName(name)
        } catch (error: Exception) {
            edit.error = describe(error)
            return
        }
        val source = edit.source
        if (source != null && !source.item.isDirectory &&
            name.substring(extensionStart(name)) != source.item.name.substring(extensionStart(source.item.name)) &&
            edit.confirmedExtension != name
        ) {
            edit.confirmedExtension = name
            edit.error = "Расширение файла изменится. Подтвердите новое имя ещё раз."
            return
        }
        if (!mutation.tryLock()) {
            edit.error = "Дождитесь завершения другой файловой операции."
            return
        }
        val snapshot = browser.state.value
        val locations = PanelId.entries.flatMap { id ->
            val panel = snapshot.panel(id)
            listOfNotNull(panel.location) + panel.history.map { it.location }
        }.distinct()
        notice = null
        edit.error = null
        edit.submitting = true
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    if (source == null) {
                        val created = withContext(Dispatchers.IO) { storage.createFolder(edit.directory, name) }
                        browser.folderCreated(edit.panel, edit.directory, created)
                    } else {
                        val (result, relocated) = withContext(Dispatchers.IO) {
                            val changed = storage.rename(source, name)
                            val updated = locations.mapNotNull { location ->
                                val resolved = try {
                                    storage.relocatedDirectory(location, source, changed)
                                } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
                                resolved?.let { location to it }
                            }.toMap()
                            changed to updated
                        }
                        browser.itemRenamed(source, result, relocated)
                    }
                    notice = FileOperationNotice(edit.title,
                        listOf(if (source == null) "Папка создана: $name" else "Новое имя: $name"), hasIssues = false)
                    dialog = null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                browser.refreshAfterOperations()
                edit.error = describe(error)
            } finally {
                edit.submitting = false
                mutation.unlock()
            }
        }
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
        val policy = TransferConflictPolicy()
        var cancelled = false
        var processed = 0
        var skipped = 0
        var mergedEntries = 0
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
                            if (delete) {
                                engine.delete(source)
                                completed.add(item)
                            } else {
                                val target = storage.directory(requireNotNull(destination))
                                val sameParent = storage.checkTransfer(source, target, destination)
                                timestampsSkipped += engine.copy(source, target, move, sameParent,
                                    onCompleted = { completed.add(item) },
                                    onConflict = { details ->
                                        policy.resolve(details) { awaitConflict(details, item.parent, destination) }
                                            .also { if (it == ConflictChoice.SKIP) skipped++ }
                                    },
                                    directoryIdentity = storage::transferIdentity,
                                    onMergedEntry = { mergedEntries++ }
                                ) { count ->
                                    bytes += count
                                    if (System.nanoTime() - lastUpdate > 100_000_000L) {
                                        lastUpdate = System.nanoTime()
                                        progress.value = FileProgress(item.item.name, processed, bytes)
                                    }
                                }
                            }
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
                    if (skipped > 0) add("Пропущено: $skipped")
                    if (mergedEntries > 0) add("При объединении обработано объектов: $mergedEntries")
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

    private suspend fun awaitConflict(
        details: TransferConflict, source: BrowserLocation, destination: BrowserLocation
    ): ConflictAnswer = withContext(Dispatchers.Main.immediate) {
        val request = FileConflict(details, source, destination)
        conflict = request
        try {
            request.answer.await()
        } finally {
            conflict = null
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
