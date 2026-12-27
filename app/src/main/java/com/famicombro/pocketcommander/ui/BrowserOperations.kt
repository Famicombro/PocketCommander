package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.filesystem.Compression
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.ui.theme.ImportedTheme
import com.famicombro.pocketcommander.workerError

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import com.famicombro.pocketcommander.filesystem.apkPermissionSettingsIntent
import com.famicombro.pocketcommander.filesystem.installIntent
import com.famicombro.pocketcommander.filesystem.isApkFile
import android.util.Log

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.famicombro.pocketcommander.filesystem.ConflictChoice
import com.famicombro.pocketcommander.filesystem.FileOperations
import com.famicombro.pocketcommander.filesystem.LocalOperationNode
import com.famicombro.pocketcommander.filesystem.FailureEvent
import com.famicombro.pocketcommander.filesystem.logOperationFailure
import com.famicombro.pocketcommander.filesystem.OperationFailure
import com.famicombro.pocketcommander.filesystem.OperationSource
import com.famicombro.pocketcommander.filesystem.OpenFileProvider
import com.famicombro.pocketcommander.filesystem.ShareIntentSpec
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.ReadMode
import com.famicombro.pocketcommander.filesystem.SafTransferListings
import com.famicombro.pocketcommander.filesystem.TransferOptions
import com.famicombro.pocketcommander.filesystem.TransferConflict
import com.famicombro.pocketcommander.filesystem.validateOperationName
import com.famicombro.pocketcommander.filesystem.VolumeUnavailableException
import com.famicombro.pocketcommander.filesystem.formatFileSize
import com.famicombro.pocketcommander.filesystem.OperationNode
import com.famicombro.pocketcommander.filesystem.ObjectAddress
import com.famicombro.pocketcommander.filesystem.Relation
import com.famicombro.pocketcommander.filesystem.hasImmutableZipSnapshot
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException

internal data class FileBuffer(val items: List<OperationSource>, val move: Boolean, val sourcePanel: PanelId? = null) {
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
    class Running(
        val command: String, val counting: Boolean = false, val cancellable: Boolean = true,
        val archive: Boolean = false
    ) : FileOperationDialog {
        var asking by mutableStateOf(false)
            private set
        var interruptFocused by mutableStateOf(false)
            private set
        var cancelling by mutableStateOf(false)
            private set
        val phase = MutableStateFlow(OperationPhase.WORK)

        fun ask() {
            if (!cancellable || asking || cancelling || phase.value == OperationPhase.CLEANUP) return
            interruptFocused = false
            asking = true
        }

        fun focusInterrupt(value: Boolean) { if (asking) interruptFocused = value }

        fun continueWork() { asking = false }

        fun interrupt(requireConfirmation: Boolean = true): Boolean {
            if (!cancellable || cancelling || requireConfirmation && !asking) return false
            asking = false
            cancelling = true
            return true
        }
    }
    data class Message(
        val title: String, val lines: List<String>, val propertyFile: OperationSource? = null
    ) : FileOperationDialog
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
        val source: OperationSource?,
        val archiveItems: List<OperationSource>? = null,
        val theme: ImportedTheme? = null,
        val settings: Boolean = false
    ) : FileOperationDialog {
        var seven by mutableStateOf(false)
        var level by mutableStateOf(Compression.NORMAL)
        val navigation = InputNavigation(if (archiveItems != null) 2 else 0, ::cycle)

        fun archiveName(text: String): String {
            val suffix = if (seven) ".7z" else ".zip"
            if (text.endsWith(suffix, true)) return text
            return (if (text.endsWith(".zip", true) || text.endsWith(".7z", true)) text.substringBeforeLast('.') else text) + suffix
        }

        fun cycle(row: Int, delta: Int) {
            if (row == 1) {
                seven = !seven
                val name = archiveName(value.text)
                value = TextFieldValue(name, TextRange(name.lastIndexOf('.')))
                error = null
            } else {
                val levels = Compression.entries
                level = levels[(level.ordinal + delta + levels.size) % levels.size]
            }
        }

        val title = when {
            settings -> appText(Msg.settings_export)
            theme != null -> appText(Msg.theme_export)
            archiveItems != null -> appText(Msg.pc_create_zip_archive)
            source == null -> appText(Msg.pc_new_folder)
            else -> appText(Msg.pc_rename)
        }
        private val initial = if (settings) "PocketCommander-settings-${java.time.LocalDate.now()}$SETTINGS_SUFFIX" else theme?.name?.replace(Regex("[^\\p{L}\\p{N} _-]"), "_")
            ?: source?.item?.name ?: if (archiveItems != null) appText(Msg.pc_archive_zip) else ""
        var value by mutableStateOf(TextFieldValue(initial,
            TextRange(0, if (settings || archiveItems != null || source?.item?.isDirectory == false) extensionStart(initial) else initial.length)))
        var error by mutableStateOf<String?>(null)
        var confirmedExtension by mutableStateOf<String?>(null)
        var pendingExtension by mutableStateOf<String?>(null)
        var submitting by mutableStateOf(false)
    }
}

internal enum class ApkInstallStage { PERMISSION, SETTINGS, CONTINUE, PREPARING }
internal enum class OperationPhase { WORK, PREPARING, FINISHING, CLEANUP }

private fun extensionStart(name: String): Int =
    name.lastIndexOf('.').takeIf { it > 0 && it < name.lastIndex } ?: name.length

private suspend fun totalsFor(items: List<OperationSource>): ProgressTotals {
    val context = currentCoroutineContext()
    val counter = ProgressTotalCounter()
    for (source in items) {
        context.ensureActive()
        if (source.item.isDirectory) return ProgressTotals()
        counter.file(source.item.size)
    }
    return counter.totals()
}

internal class FileOperationNotice(
    val title: String,
    val lines: List<String>,
    val hasIssues: Boolean
) {
    val durationMillis = if (hasIssues) 4_000L else 2_000L
    val expiresAt = SystemClock.elapsedRealtime() + durationMillis
}

internal class BrowserOperations(private val foregroundContext: Context? = null) {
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
    val progress = MutableStateFlow(OperationProgress())
    val keepScreenOn: Boolean
        get() = (dialog as? ChecksumDialog)?.busy == true || dialog is FileOperationDialog.Running || (dialog as? FileOperationDialog.Name)?.submitting == true
    var confirmFocused by mutableStateOf(true)
    private var focusDialog: FileOperationDialog? = null
    private var focusConflict: FileConflict? = null
    private var focusInstallStage: ApkInstallStage? = null
    private var running: Job? = null

    private class ForegroundUnavailable : Exception()

    private suspend fun reserveForeground(
        dialog: FileOperationDialog.Running, modes: Set<ReadMode>
    ): ForegroundFileOperation? {
        if (foregroundContext == null) return null
        return ForegroundFileOperations.reserve(dialog, progress, modes, { conflict != null },
            requireNotNull(currentCoroutineContext()[Job])) ?: throw ForegroundUnavailable()
    }

    private suspend fun awaitForeground(session: ForegroundFileOperation?) {
        val context = foregroundContext ?: return
        if (session == null || !FileOperationService.start(context, session)) throw ForegroundUnavailable()
        val started = withTimeoutOrNull(5_000) { session.started.await() }
        if (started == null) logOperationFailure(FailureEvent.SERVICE_ACK)
        if (started != true) throw ForegroundUnavailable()
    }

    fun updateFocusContext() {
        val stage = (dialog as? FileOperationDialog.InstallApk)?.stage
        if (focusDialog !== dialog || focusConflict !== conflict || focusInstallStage != stage) {
            confirmFocused = dialog !is FileOperationDialog.Confirm && dialog !is FileOperationDialog.InstallApk
            focusDialog = dialog
            focusConflict = conflict
            focusInstallStage = stage
        }
    }

    fun stage(items: List<OperationSource>, move: Boolean, sourcePanel: PanelId? = null) {
        if (items.isNotEmpty()) buffer = FileBuffer(items, move, sourcePanel)
    }

    fun close() {
        when (val active = dialog) {
            is ChecksumDialog -> {
                active.job?.cancel()
                dialog = active.parent
            }
            is FileOperationDialog.Name -> if (!active.submitting) dialog = null
            is FileOperationDialog.Running -> if (active.asking) active.continueWork() else active.ask()
            else -> dialog = null
        }
    }

    fun interrupt() {
        if ((dialog as? FileOperationDialog.Running)?.interrupt() == true) running?.cancel()
    }

    fun editBatch(items: List<OperationSource>) {
        if (items.any { it.parent != items.first().parent } || !canOfferContextWrite(items.first().parent)) {
            notifyFailure(appText(Msg.batch_title), appText(Msg.pc_folder_is_not_writable))
        } else dialog = BatchEdit(items.toList())
    }

    fun submitBatch(scope: CoroutineScope, storage: OperationStorage, browser: BrowserViewModel, edit: BatchEdit) {
        val plan = edit.currentPlan?.takeIf { it.valid && dialog === edit } ?: return
        val parent = edit.items.first().parent
        val ids = mutableMapOf<String, String>()
        val relocated = mutableMapOf<BrowserLocation, BrowserLocation>()
        val snapshot = browser.state.value
        val locations = (PanelId.entries.flatMap { id ->
            val panel = snapshot.panel(id)
            listOfNotNull(panel.location) + (panel.history + panel.forwardHistory).map { it.location }
        } + browser.search.anchoredLocations()).distinct()
        runTrackedWork(scope, storage, appText(Msg.batch_title), parent, parent, emptySet(),
            { browser.itemsRenamed(parent, ids, relocated) }, batch = true) {
            val checked = storage.renameDirectory(edit.items).plan(edit.inputs, plan.rules)
            if (checked != plan) throw java.io.IOException(appText(Msg.batch_changed))
            val total = checked.rows.count { it.old != it.new }
            reporter.begin(ProgressStage.WORK, ProgressTotals(total.toLong()), countBased = true)
            checked.execute { index, name ->
                val item = edit.items[index]
                reporter.fileStarted(item.item.name)
                // Cancellation is safe between renames, including provider copy/delete fallbacks.
                withContext(NonCancellable) {
                    val result = storage.rename(item, name)
                    ids[item.item.resource.id] = result.id
                    completed++
                    reporter.fileProcessed()
                    if (item.item.isDirectory) for (location in locations) {
                        val updated = try { storage.relocatedDirectory(location, item, result) }
                            catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
                        if (updated != null && updated != location) relocated[location] = updated
                    }
                    if (result.name != name) throw java.io.IOException(appText(Msg.batch_changed))
                }
            }
        }
    }

    fun editName(panel: PanelId, directory: BrowserLocation, source: OperationSource? = null) {
        dialog = FileOperationDialog.Name(panel, directory, source)
    }

    fun nameZip(panel: PanelId, directory: BrowserLocation, items: List<OperationSource>) {
        if (items.isNotEmpty()) dialog = FileOperationDialog.Name(panel, directory, null, items)
    }

    fun requestApkInstall(source: OperationSource, allowed: Boolean) {
        if (dialog == null) {
            confirmFocused = false
            dialog = FileOperationDialog.InstallApk(source, allowed)
        }
    }

    fun apkSettingsReturned(context: Context) {
        val request = dialog as? FileOperationDialog.InstallApk ?: return
        if (request.stage != ApkInstallStage.SETTINGS) return
        val allowed = context.packageManager.canRequestPackageInstalls()
        request.settingsReturned(allowed)
        if (!allowed) failApk(request, Msg.pc_android_denied_installation_from_pocket_commander)
    }

    fun advanceApkInstall(context: Context, request: FileOperationDialog.InstallApk, launchSettings: (Intent) -> Unit) {
        if (dialog !== request) return
        if (!request.openSettings()) {
            request.continueInstall()
            return
        }
        try {
            launchSettings(apkPermissionSettingsIntent(context))
        } catch (_: ActivityNotFoundException) {
            failApk(request, Msg.pc_install_permission_settings_are_unavailable_on)
        } catch (_: SecurityException) {
            failApk(request, Msg.pc_android_blocked_access_to_installation_settings)
        }
    }

    suspend fun prepareApkInstall(
        context: Context, storage: OperationStorage, request: FileOperationDialog.InstallApk,
        canLaunch: () -> Boolean, launch: (Intent) -> Unit
    ) {
        if (dialog !== request || request.stage != ApkInstallStage.PREPARING) return
        try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                request.requirePermission()
                return
            }
            val intent = withContext(Dispatchers.IO) {
                storage.openTarget(request.source, forInstallation = true).installIntent(context)
            }
            if (dialog !== request || !canLaunch()) return
            if (!context.packageManager.canRequestPackageInstalls()) {
                request.requirePermission()
                return
            }
            launch(intent)
            close()
        } catch (error: CancellationException) {
            throw error
        } catch (_: ActivityNotFoundException) {
            failApk(request, Msg.pc_android_package_installer_unavailable)
        } catch (_: Exception) {
            failApk(request, Msg.pc_apk_changed_unavailable_or_access_denied)
        }
    }

    private fun failApk(request: FileOperationDialog.InstallApk, message: Int) {
        if (dialog !== request) return
        close()
        notifyFailure(appText(Msg.pc_install_apk), appText(message))
    }

    fun share(
        scope: CoroutineScope, context: Context, storage: OperationStorage, items: List<OperationSource>,
        canLaunch: () -> Boolean, launch: (Intent) -> Unit
    ) {
        if (dialog != null || items.isEmpty() || items.any { it.item.isDirectory }) return
        val title = appText(Msg.context_share)
        val active = FileOperationDialog.Running(title)
        progress.value = OperationProgress()
        dialog = active
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val reporter = ProgressReporter(SystemClock::elapsedRealtime, { progress.value = it },
                onPhase = { active.phase.value = it })
            val batch = OpenFileProvider.Batch(context, reporter::bytesProcessed)
            val ticker = reporter.startSampling(scope)
            var sent = false
            try {
                val chooser = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    fun prepare(resolve: (OperationSource) -> OperationNode): Intent {
                        // Protected and archived streams are copied and then read back for verification.
                        val counter = ProgressTotalCounter()
                        for (source in items) {
                            job.ensureActive()
                            val snapshot = source.parent is BrowserLocation.Adb || source.parent is BrowserLocation.Archive
                            counter.file(if (snapshot) source.item.size?.takeIf { it <= Long.MAX_VALUE / 2 }?.times(2) else 0L)
                        }
                        val totals = counter.totals()
                        reporter.begin(ProgressStage.WORK, totals, countBased = (totals.bytes ?: 0L) == 0L)
                        val streams = items.map { item ->
                            job.ensureActive()
                            reporter.fileStarted(item.item.name)
                            val stream = storage.shareStream(resolve(item), batch) { job.ensureActive() }
                            reporter.fileProcessed()
                            stream
                        }
                        return ShareIntentSpec(streams).chooser(title)
                    }
                    val archive = items.first().parent as? BrowserLocation.Archive
                    val intent = if (archive == null) {
                        val listings = SafTransferListings()
                        prepare { storage.source(it, safListings = listings) }
                    } else {
                        reporter.begin(ProgressStage.ZIP_READ, ProgressTotals(bytes = archive.source.item.size),
                            archive.source.item.name)
                        storage.withArchive(archive.source, { reporter.bytesProcessed(it.toLong()) }) { root, node ->
                            prepare { source ->
                                require(source.parent == archive)
                                val entry = root.at(archive.segments + source.item.name)
                                require(entry.item().resource.id == source.item.resource.id &&
                                    entry.size == source.item.size && entry.modified == source.item.lastModified)
                                node(entry, source.item.name)
                            }
                        }
                    }
                    job.ensureActive()
                    batch.publish()
                    intent
                }
                currentCoroutineContext().ensureActive()
                if (canLaunch() && dialog === active) {
                    launch(chooser)
                    sent = true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: ActivityNotFoundException) {
                notifyFailure(title, appText(Msg.pc_no_compatible_app_found))
            } catch (_: Exception) {
                notifyFailure(title, appText(Msg.pc_file_unavailable_or_access_denied_by))
            } finally {
                ticker.cancel()
                reporter.finish(sent)
                if (!sent) withContext(NonCancellable + Dispatchers.IO) { batch.discard() }
                if (dialog === active) dialog = null
            }
        }
    }

    suspend fun openExternal(
        context: Context, storage: OperationStorage, source: OperationSource, chooser: Boolean,
        checkHandler: Boolean, chooserTitle: String, canLaunch: () -> Boolean, launch: (Intent) -> Unit
    ) {
        if (source.item.isApkFile() && source.parent !is BrowserLocation.Adb) {
            requestApkInstall(source, context.packageManager.canRequestPackageInstalls())
            return
        }
        try {
            val intent = withContext(Dispatchers.IO) {
                val view = storage.openTarget(source).viewIntent()
                if (chooser && checkHandler &&
                    context.packageManager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY).isEmpty()
                ) throw ActivityNotFoundException()
                if (chooser) Intent.createChooser(view, chooserTitle) else view
            }
            if (canLaunch()) launch(intent)
        } catch (error: CancellationException) {
            throw error
        } catch (_: ActivityNotFoundException) {
            notifyFailure(appText(Msg.pc_open_file), appText(Msg.pc_no_compatible_app_found))
        } catch (_: Exception) {
            notifyFailure(appText(Msg.pc_open_file), appText(Msg.pc_file_unavailable_or_access_denied_by))
        }
    }

    fun importPalette(scope: CoroutineScope, storage: OperationStorage, browser: BrowserViewModel, file: OperationSource) {
        if (dialog != null) return
        val title = appText(Msg.theme_import)
        val active = FileOperationDialog.Running(title)
        progress.value = OperationProgress()
        dialog = active
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val theme = withContext(Dispatchers.IO) { readThemeDocument(storage.source(file)) }
                browser.importTheme(theme)
                notifySuccess(title, appText(Msg.theme_imported))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notifyFailure(title, appText(Msg.theme_import_failed))
            } finally {
                if (dialog === active) dialog = null
            }
        }
    }

    var pendingRestore by mutableStateOf<SettingsSnapshot?>(null)
        private set
    var settingsRestored by mutableStateOf(false)
        private set

    fun nameSettings(panel: PanelId, directory: BrowserLocation) {
        dialog = FileOperationDialog.Name(panel, directory, source = null, settings = true)
    }

    fun readSettings(scope: CoroutineScope, storage: OperationStorage, file: OperationSource) {
        if (dialog != null) return
        val title = appText(Msg.settings_import)
        val active = FileOperationDialog.Running(title)
        progress.value = OperationProgress()
        dialog = active
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                pendingRestore = withContext(Dispatchers.IO) {
                    val node = storage.source(file)
                    require(!node.isDirectory && node.name.endsWith(SETTINGS_SUFFIX, true))
                    node.openRead().use(SettingsDocument::read)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: UnsupportedSettings) {
                message(title, appText(Msg.settings_version_error))
            } catch (_: Exception) {
                message(title, appText(Msg.settings_read_error))
            } finally {
                if (dialog === active) dialog = null
            }
        }
    }

    fun cancelRestore() { pendingRestore = null }

    fun confirmRestore(scope: CoroutineScope, browser: BrowserViewModel,
        devices: List<com.famicombro.pocketcommander.input.ConnectedController>) {
        val data = pendingRestore ?: return
        pendingRestore = null
        val title = appText(Msg.settings_import)
        if (!mutation.tryLock()) return message(title, appText(Msg.pc_wait_for_the_other_file_operation))
        val active = FileOperationDialog.Running(title, cancellable = false)
        dialog = active
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) {
                        browser.restoreSettings(SettingsStore(requireNotNull(foregroundContext)), data, devices)
                    }
                    settingsRestored = true
                }
            } catch (_: RollbackFailure) {
                message(title, appText(Msg.settings_rollback_error))
            } catch (_: Exception) {
                message(title, appText(Msg.settings_restore_error))
            } finally {
                mutation.unlock()
                if (dialog === active) dialog = null
            }
        }
    }

    fun nameTheme(panel: PanelId, directory: BrowserLocation, theme: ImportedTheme) {
        dialog = FileOperationDialog.Name(panel, directory, source = null, theme = theme)
    }

    private fun exportPalette(
        scope: CoroutineScope, storage: OperationStorage, browser: BrowserViewModel,
        edit: FileOperationDialog.Name, theme: ImportedTheme?, name: String
    ) {
        if (!mutation.tryLock()) {
            edit.error = appText(Msg.pc_wait_for_the_other_file_operation)
            return
        }
        val active = FileOperationDialog.Running(edit.title)
        progress.value = OperationProgress()
        dialog = active
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val written = withContext(Dispatchers.IO) {
                    if (edit.directory.zipWritableLocation() == null || !storage.canCreateIn(edit.directory))
                        throw SecurityException()
                    val resolve: suspend (TransferConflict) -> ConflictChoice = { details ->
                        awaitConflict(details, BrowserLocation.Private(), edit.directory).choice
                    }
                    val directory = storage.directory(edit.directory)
                    if (edit.settings) {
                        val bytes = browser.settingsBytes(SettingsStore(requireNotNull(foregroundContext)))
                        exportDocument(bytes, documentName(name, SETTINGS_SUFFIX), directory, storage.temporaryCache, resolve)
                    } else exportThemeDocument(requireNotNull(theme), name, directory, storage.temporaryCache, resolve)
                }
                if (written) {
                    browser.refreshAfterOperations()
                    notifySuccess(edit.title, appText(if (edit.settings) Msg.settings_exported else Msg.theme_exported))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (edit.settings) message(edit.title, appText(Msg.settings_export_error))
                else notifyFailure(edit.title, appText(Msg.theme_export_failed))
            } finally {
                mutation.unlock()
                if (dialog === active) dialog = null
            }
        }
    }

    fun submitName(scope: CoroutineScope, storage: OperationStorage, browser: BrowserViewModel, edit: FileOperationDialog.Name) {
        if (dialog !== edit || edit.submitting) return
        val name = edit.value.text
        try {
            if (edit.settings) documentName(name, SETTINGS_SUFFIX)
            else if (edit.theme != null) themeExportName(name) else validateOperationName(name)
        } catch (error: Exception) {
            edit.error = describe(error)
            return
        }
        if (edit.settings || edit.theme != null) return exportPalette(scope, storage, browser, edit, edit.theme, name)
        edit.archiveItems?.let { items ->
            val archiveName = edit.archiveName(name)
            val modes = items.mapNotNull { it.parent.operationReadMode() }.toSet()
            runTrackedWork(scope, storage, edit.title, edit.directory, edit.directory, modes, browser::refreshAfterOperations) {
                val nodes = items.map(storage::source)
                val protected = nodes.map { it.address }
                reporter.begin(ProgressStage.ZIP_WRITE, totalsFor(items))
                storage.withNewArchive(edit.level, archiveName, nodes, reporter, { reporter.begin(ProgressStage.ZIP_VERIFY, item = archiveName) }) { staged ->
                    reporter.begin(ProgressStage.ZIP_SAVE, ProgressTotals(1, staged.size), archiveName)
                    transfer(staged, protected)
                }
            }
            return
        }
        val source = edit.source
        if (source != null && !source.item.isDirectory &&
            name.substring(extensionStart(name)) != source.item.name.substring(extensionStart(source.item.name)) &&
            edit.confirmedExtension != name
        ) {
            edit.pendingExtension = name
            edit.error = null
            confirmFocused = false
            return
        }
        if (!mutation.tryLock()) {
            edit.error = appText(Msg.pc_wait_for_the_other_file_operation)
            return
        }
        val snapshot = browser.state.value
        val panelLocations = PanelId.entries.flatMap { id ->
            val panel = snapshot.panel(id)
            listOfNotNull(panel.location) + (panel.history + panel.forwardHistory).map { it.location }
        }
        val locations = (panelLocations + browser.search.anchoredLocations()).distinct()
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
                        listOf(if (source == null) appText(Msg.pc_folder_created, name) else appText(Msg.pc_new_name, name)), hasIssues = false)
                    dialog = null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logOperationFailure(if (source == null) FailureEvent.CREATE_FOLDER else FailureEvent.RENAME, error)
                browser.refreshAfterOperations()
                edit.error = describe(error)
            } finally {
                edit.submitting = false
                mutation.unlock()
            }
        }
    }

    fun confirm(items: List<OperationSource>) {
        if (items.isNotEmpty()) {
            confirmFocused = false
            dialog = FileOperationDialog.Confirm(items)
        }
    }

    fun message(title: String, line: String) {
        dialog = FileOperationDialog.Message(title, listOf(line))
    }

    fun notifyFailure(title: String, line: String) {
        notice = FileOperationNotice(title, listOf(line), hasIssues = true)
    }

    fun notifySuccess(title: String, line: String) {
        notice = FileOperationNotice(title, listOf(line), hasIssues = false)
    }

    fun dismissNotice(shown: FileOperationNotice) {
        if (notice === shown) notice = null
    }

    fun checksums(scope: CoroutineScope, storage: OperationStorage, parent: FileOperationDialog.Message) {
        val source = parent.propertyFile ?: return
        if (dialog !== parent || source.item.isDirectory) return
        val window = ChecksumDialog(parent)
        dialog = window
        window.job = scope.launch {
            try {
                window.result = withContext(Dispatchers.IO) { window.read(storage, source) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                window.failure = appText(when (error) {
                    is VolumeUnavailableException -> Msg.pc_storage_unavailable
                    is AccessDeniedException, is SecurityException -> Msg.pc_item_access_denied
                    is java.io.EOFException -> Msg.pc_file_changed
                    is java.util.zip.ZipException -> Msg.pc_zip_checksum_error
                    else -> Msg.checksum_failed
                })
            }
        }
    }

    fun properties(
        scope: CoroutineScope, storage: OperationStorage, items: List<OperationSource>, allowChecksums: Boolean = true
    ) {
        if (items.isEmpty()) return
        val title = appText(Msg.pc_properties)
        dialog = FileOperationDialog.Running(title, counting = true)
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var result: List<String>? = null
            var propertyFile: OperationSource? = null
            try {
                result = withContext(Dispatchers.IO) {
                    val archive = (items.first().parent as? BrowserLocation.Archive)?.source
                    val engine = FileOperations()
                    val properties = if (archive == null) {
                        engine.properties(items.map { storage.source(it, requireUnchanged = false) })
                    } else storage.withArchive(archive) { root, node ->
                        engine.properties(items.map { item ->
                            node(root.at(item.item.resource.id.split('/')), item.item.name)
                        })
                    }
                    val item = items.singleOrNull()?.item
                    buildList {
                        if (item != null) {
                            add(appText(Msg.pc_name, item.name))
                            add(if (item.isDirectory) appText(Msg.pc_type_folder) else appText(Msg.pc_type_file))
                            if (!item.isDirectory) {
                                add(appText(Msg.pc_extension, item.name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && !item.name.startsWith(".${it}") } ?: appText(Msg.pc_none)))
                            }
                            val modified = properties.modified?.let { displayDate(it) }
                            add(appText(Msg.pc_modified, modified ?: appText(Msg.pc_unavailable)))
                            properties.created?.let { add(appText(Msg.pc_created, displayDate(it))) }
                        } else add(appText(Msg.pc_items, items.size))
                        if (item?.isDirectory == false) {
                            add(appText(Msg.pc_size, formatFileSize(properties.size)))
                        } else {
                            add(appText(Msg.pc_total_size, formatFileSize(properties.size)))
                            add(appText(Msg.pc_files, properties.files))
                            add(appText(Msg.pc_subfolders, properties.folders))
                        }
                        if (properties.incomplete) add(appText(Msg.pc_partial_result_only_available_information_is))
                    }
                }
                if (allowChecksums) propertyFile = items.singleOrNull()?.takeUnless { it.item.isDirectory }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logOperationFailure(FailureEvent.PROPERTIES, error)
                result = listOf(appText(Msg.pc_could_not_load_properties, describe(error)))
            } finally {
                dialog = result?.let { FileOperationDialog.Message(title, it, propertyFile) }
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
        onCopied: (Set<OperationSource>) -> Unit = {},
        refresh: () -> Unit
    ) {
        if (items.isEmpty()) return
        val title = when {
            delete -> appText(Msg.pc_deleting)
            move -> appText(Msg.pc_moving)
            else -> appText(Msg.pc_copying)
        }
        if (!delete && destination == null) {
            notifyFailure(title, appText(Msg.pc_destination_folder_missing_or_unavailable))
            return
        }
        if (!mutation.tryLock()) {
            notifyFailure(title, appText(Msg.pc_wait_for_the_other_file_operation))
            return
        }
        val permits = com.famicombro.pocketcommander.filesystem.writePermits.state.value
        val writeToken = (destination as? BrowserLocation.Adb)?.let { permits[it.mode] }
        val originalBuffer = buffer
        val reportTreeTotals = items.singleOrNull()?.item?.isDirectory == true
        val completed = linkedSetOf<OperationSource>()
        val failures = mutableListOf<OperationFailure>()
        val policy = TransferConflictPolicy()
        var cancelled = false
        var firstFailure: Throwable? = null
        var skipped = 0
        var mergedEntries = 0
        notice = null
        progress.value = OperationProgress(stage = if (delete) ProgressStage.DELETE_PREPARING else ProgressStage.PREPARING)
        val runningDialog = FileOperationDialog.Running(title)
        dialog = runningDialog
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val reporter = ProgressReporter(SystemClock::elapsedRealtime, { progress.value = it },
                onPhase = { runningDialog.phase.value = it })
            val ticker = reporter.startSampling(scope)
            var foreground: ForegroundFileOperation? = null
            var foregroundFailed = false
            val operationIo = Dispatchers.IO
            try {
                val modes = items.mapNotNull { it.parent.operationReadMode() }.toMutableSet()
                destination?.operationReadMode()?.let(modes::add)
                foreground = reserveForeground(runningDialog, modes)
                awaitForeground(foreground)
                val engine = FileOperations()
                val safListings = SafTransferListings()
                withContext(operationIo) {
                    reporter.begin(if (delete) ProgressStage.DELETE_PREPARING else ProgressStage.WORK, totalsFor(items),
                        countBased = delete, aggregateCopies = !move && !delete)
                }
                val directDestination = destination is BrowserLocation.Private || destination is BrowserLocation.Shared
                val parallelDirect = !move && !delete && directDestination
                var batchHandled = false
                if (parallelDirect && items.size > 1 && items.all {
                        !it.item.isDirectory && (it.parent is BrowserLocation.Private || it.parent is BrowserLocation.Shared)
                    }) {
                    try {
                        reporter.preparing()
                        batchHandled = withContext(operationIo) {
                            val target: LocalOperationNode
                            val sources: List<LocalOperationNode>
                            try {
                                target = storage.copyDestination(requireNotNull(destination), writeToken) as? LocalOperationNode
                                    ?: return@withContext false
                                sources = items.map {
                                    val source = storage.source(it) as? LocalOperationNode ?: return@withContext false
                                    if (storage.checkTransfer(source, target, destination)) return@withContext false
                                    source
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                return@withContext false
                            }
                            engine.copyDirectFiles(sources, target, reporter) { completed.add(items[it]) }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        batchHandled = true
                        firstFailure = error
                        items.filterNot(completed::contains).forEach { failures += OperationFailure(it.item.name, describe(error)) }
                    }
                }
                if (!batchHandled) items.filterNot(completed::contains).forEach { item ->
                    reporter.fileStarted(item.item.name)
                    try {
                        withContext(operationIo) {
                            val raw = storage.source(item, safListings = safListings.takeUnless { move || delete })
                            val source = if ((delete || move) && raw is com.famicombro.pocketcommander.filesystem.AdbNode)
                                raw.forRemoval(permits[raw.mode]) else raw
                            if (delete) {
                                reporter.deletionPreparing()
                                engine.delete(source, reporter, reportTreeTotals)
                                if (!item.item.isDirectory) item.item.resource.size?.let(reporter::bytesProcessed)
                                completed.add(item)
                            } else {
                                val target = storage.copyDestination(requireNotNull(destination), writeToken, safListings)
                                try {
                                    val sameParent = storage.checkTransfer(source, target, destination)
                                    val options = TransferOptions(move = move, sameParent = sameParent,
                                        reportTreeTotals = reportTreeTotals, parallelDirect = parallelDirect)
                                    engine.copy(source, target, options,
                                        onCompleted = { completed.add(item) },
                                        onConflict = { details ->
                                            policy.resolve(details) {
                                                awaitConflict(details, item.parent, destination)
                                            }
                                                .also { if (it == ConflictChoice.SKIP) skipped++ }
                                        },
                                        directoryIdentity = storage::transferIdentity,
                                        onMergedEntry = { mergedEntries++ },
                                        observer = reporter
                                    )
                                } finally {
                                    (target as? com.famicombro.pocketcommander.filesystem.ProtectedTarget)?.release()
                                }
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (firstFailure == null) firstFailure = error
                        failures += OperationFailure(item.item.name, describe(error))
                    }
                }
            } catch (_: ForegroundUnavailable) {
                foregroundFailed = true
            } catch (error: CancellationException) {
                cancelled = true
                if (error.suppressed.isNotEmpty()) {
                    if (firstFailure == null) firstFailure = error.suppressed.firstOrNull { it !is CancellationException }
                    failures += OperationFailure(reporter.currentItem(), appText(Msg.pc_could_not_fully_remove_the_incomplete_detail))
                }
            } finally {
                ticker.cancel()
                firstFailure?.let { error ->
                    val event = when {
                        delete -> FailureEvent.DELETE
                        move -> FailureEvent.MOVE
                        else -> FailureEvent.COPY
                    }
                    logOperationFailure(event, error, failures.size)
                }
                reporter.finish(!cancelled && completed.size == items.size)
                ForegroundFileOperations.finish(foreground)
                mutation.unlock()
                if (useBuffer && move && buffer == originalBuffer) buffer = originalBuffer?.afterMove(completed)
                if (!move && !delete && completed.isNotEmpty()) onCopied(completed)
                refresh()
                dialog = null
                val lines = buildList {
                    if (completed.isEmpty()) add(appText(Msg.pc_failed_of, items.size, items.size))
                    else add(appText(Msg.pc_completed_of, completed.size, items.size))
                    if (skipped > 0) add(appText(Msg.pc_skipped, skipped))
                    if (mergedEntries > 0) add(appText(Msg.pc_items_processed_during_merge, mergedEntries))
                    if (reporter.filesRetainedOnCancel() > 0) add(appText(Msg.pc_copy_files_retained, reporter.filesRetainedOnCancel()))
                    if (cancelled) add(appText(Msg.pc_operation_canceled_check_the_source_and))
                    if (foregroundFailed) add(appText(Msg.file_operation_service_unavailable))
                    failures.forEach { add("${it.item} — ${it.reason}") }
                }
                notice = FileOperationNotice(
                    title, lines, hasIssues = cancelled || completed.size != items.size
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

    fun extractZip(
        scope: CoroutineScope, storage: OperationStorage, archive: OperationSource, destination: BrowserLocation?,
        separateFolder: Boolean, selected: List<OperationSource>?, verifyExtractedFiles: Boolean, refresh: () -> Unit
    ) {
        if (destination == null) {
            notifyFailure(appText(Msg.pc_extract_zip), appText(Msg.pc_destination_folder_missing_or_unavailable))
            return
        }
        val source = selected?.firstOrNull()?.parent ?: BrowserLocation.Archive(archive)
        val modes = setOfNotNull(archive.parent.operationReadMode())
        runTrackedWork(scope, storage, appText(Msg.pc_extract_zip), source, destination, modes, refresh) {
            val protected = listOf(storage.source(archive).address)
            reporter.begin(ProgressStage.ZIP_READ, ProgressTotals(bytes = archive.item.resource.size), archive.item.name)
            storage.withArchive(archive, { reporter.bytesProcessed(it.toLong()) }, reporter::cleanupStarted) { root, node ->
                val totals = ProgressTotalCounter()
                val entries = when {
                    separateFolder -> listOf(node(root, archive.item.name.substringBeforeLast('.').ifBlank { appText(Msg.pc_archive) }))
                    selected != null -> selected.map { entry ->
                        val indexed = root.at(entry.item.resource.id.split('/'))
                        totals.add(indexed.fileCount, indexed.totalBytes)
                        indexed
                    }.let { selection ->
                        if (!archive.item.name.endsWith(".zip", true)) selection.sortedBy { it.firstStream }
                        else selection
                    }.map { indexed ->
                        node(indexed, indexed.path.last())
                    }
                    else -> root.children.map { (name, entry) -> node(entry, name) }
                }
                val extractionTotals = if (separateFolder || selected == null) ProgressTotals(root.fileCount, root.totalBytes)
                    else totals.totals()
                val verify = verifyExtractedFiles || entries.any { !it.hasImmutableZipSnapshot() }
                val parallel = (archive.parent is BrowserLocation.Private || archive.parent is BrowserLocation.Shared) &&
                    target is LocalOperationNode && entries.all { it.hasImmutableZipSnapshot() } &&
                    (extractionTotals.files ?: 0) > 1
                reporter.begin(ProgressStage.ZIP_EXTRACT, extractionTotals, archive.item.name,
                    verifyExtraction = verify, parallelExtraction = parallel)
                val options = TransferOptions(verifyZipDestination = verify, keepCompletedOnCancel = true,
                    parallelZip = parallel)
                transferZip(entries, protected, options)
            }
        }
    }

    private inner class ArchiveWork(
        val storage: OperationStorage, val source: BrowserLocation, val destination: BrowserLocation,
        val target: OperationNode, val reporter: ProgressReporter
    ) {
        private val engine = FileOperations()
        private val policy = TransferConflictPolicy()
        var completed = 0
        var skipped = 0
        var merged = 0
        var timestampsSkipped = 0

        suspend fun transferZip(entries: List<OperationNode>, protected: List<ObjectAddress>, options: TransferOptions) {
            val done = hashSetOf<Int>()
            if (options.parallelZip && target is LocalOperationNode && entries.all { !it.isDirectory }) {
                if (engine.copyDirectFiles(entries, target, reporter, options, { timestampsSkipped += it }) { done.add(it); completed++ }) return
            }
            for ((index, entry) in entries.withIndex()) {
                if (index !in done) transfer(entry, protected, options)
            }
        }
        suspend fun transfer(node: OperationNode, protected: List<ObjectAddress>, options: TransferOptions = TransferOptions()) {
            reporter.fileStarted(node.name)
            timestampsSkipped += engine.copy(node, target, options, onCompleted = { completed++ },
                onConflict = { details ->
                    policy.resolve(details) {
                        awaitConflict(details, source, destination)
                    }
                        .also { if (it == ConflictChoice.SKIP) skipped++ }
                },
                directoryIdentity = storage::transferIdentity,
                onMergedEntry = { merged++ },
                canReplaceTarget = { targetNode ->
                    val address = targetNode.address
                    protected.all { it.relation(address) == Relation.DISTINCT }
                },
                observer = reporter)
        }
    }

    private fun runTrackedWork(
        scope: CoroutineScope, storage: OperationStorage, title: String, source: BrowserLocation,
        destination: BrowserLocation, sourceModes: Set<ReadMode>, refresh: () -> Unit,
        batch: Boolean = false, run: suspend ArchiveWork.() -> Unit
    ) {
        if (!mutation.tryLock()) {
            notifyFailure(title, appText(Msg.pc_wait_for_the_other_file_operation))
            return
        }
        notice = null
        progress.value = OperationProgress()
        val runningDialog = FileOperationDialog.Running(title, archive = !batch)
        dialog = runningDialog
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val reporter = ProgressReporter(SystemClock::elapsedRealtime, { progress.value = it },
                onPhase = { runningDialog.phase.value = it }) { stage ->
                if (conflict == null) Log.w("PocketFileOps", "No observed progress for 15 s, stage=${stage.name}")
            }
            val ticker = reporter.startSampling(scope)
            var work: ArchiveWork? = null
            var errorMessage: String? = null
            var foreground: ForegroundFileOperation? = null
            try {
                val modes = sourceModes + setOfNotNull(destination.operationReadMode())
                foreground = reserveForeground(runningDialog, modes)
                awaitForeground(foreground)
                withContext(Dispatchers.IO) {
                    val operation = ArchiveWork(storage, source, destination, storage.directory(destination), reporter)
                    work = operation
                    operation.run()
                }
            } catch (_: ForegroundUnavailable) {
                errorMessage = appText(Msg.file_operation_service_unavailable)
            } catch (error: CancellationException) {
                val cleanup = error.suppressed.filterNot { it is CancellationException }
                cleanup.firstOrNull()?.let { logOperationFailure(if (batch) FailureEvent.RENAME else FailureEvent.ARCHIVE_CLEANUP, it, cleanup.size) }
                errorMessage = if (error.suppressed.isEmpty()) appText(Msg.pc_operation_canceled_detail)
                    else appText(Msg.pc_operation_canceled_could_not_remove_the)
            } catch (error: Exception) {
                logOperationFailure(if (batch) FailureEvent.RENAME else FailureEvent.ARCHIVE, error)
                errorMessage = describe(error)
            } finally {
                ticker.cancel()
                reporter.finish(errorMessage == null && work?.skipped == 0)
                ForegroundFileOperations.finish(foreground)
                mutation.unlock()
                dialog = null
                refresh()
                val skipped = work?.skipped ?: 0
                val lines = buildList {
                    val retained = reporter.filesRetainedOnCancel()
                    val completed = work?.completed ?: 0
                    if (completed > 0 || retained == 0) add(appText(Msg.pc_completed, completed))
                    if (retained > 0) add(appText(Msg.pc_files_kept_on_cancel, retained))
                    if (skipped > 0) add(appText(Msg.pc_skipped, skipped))
                    work?.merged?.takeIf { it > 0 }?.let { add(appText(Msg.pc_items_processed_during_merge, it)) }
                    work?.timestampsSkipped?.takeIf { it > 0 }?.let { add(appText(Msg.pc_modification_times_not_preserved, it)) }
                    errorMessage?.let(::add)
                }
                notice = FileOperationNotice(title, lines, errorMessage != null || skipped > 0 || (work?.timestampsSkipped ?: 0) > 0)
            }
        }
    }

    private fun describe(error: Exception): String = when (error) {
        is FileAlreadyExistsException -> appText(Msg.pc_an_item_with_this_name_already)
        is java.util.zip.ZipException -> appText(Msg.pc_invalid_zip_structure_or_duplicate_entries)
        is AccessDeniedException -> appText(Msg.pc_item_access_denied)
        is VolumeUnavailableException -> appText(Msg.pc_storage_unavailable)
        is SecurityException -> error.message?.let(::workerError) ?: appText(Msg.pc_permission_denied)
        else -> error.message?.let(::workerError) ?: appText(Msg.pc_file_system_error)
    }
}
