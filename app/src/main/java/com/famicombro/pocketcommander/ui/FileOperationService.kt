package com.famicombro.pocketcommander.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.ServiceCompat
import com.famicombro.pocketcommander.AppLanguageSettings
import com.famicombro.pocketcommander.MainActivity
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.appText
import com.famicombro.pocketcommander.filesystem.AdbSession
import com.famicombro.pocketcommander.filesystem.FailureEvent
import com.famicombro.pocketcommander.filesystem.logOperationFailure
import com.famicombro.pocketcommander.filesystem.ReadMode
import com.famicombro.pocketcommander.filesystem.RootSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal class ForegroundFileOperation(
    val id: Int,
    val dialog: FileOperationDialog.Running,
    val progress: MutableStateFlow<OperationProgress>,
    val modes: Set<ReadMode>,
    val waitingForChoice: () -> Boolean,
    private val job: Job
) {
    val started = CompletableDeferred<Boolean>()
    val finished = CompletableDeferred<Unit>()

    fun cancel() {
        if (!finished.isCompleted && dialog.interrupt(requireConfirmation = false)) job.cancel()
    }
}

// Accessed only on the main thread. The worker keeps using the existing browser job and reporter.
internal object ForegroundFileOperations {
    private val current = MutableStateFlow<ForegroundFileOperation?>(null)
    val active = current.asStateFlow()
    private var sequence = 0
    private var rootStopDeferred = false
    private var adbStopDeferred = false

    fun reserve(
        dialog: FileOperationDialog.Running, progress: MutableStateFlow<OperationProgress>,
        modes: Set<ReadMode>, waitingForChoice: () -> Boolean, job: Job
    ): ForegroundFileOperation? {
        if (current.value != null) return null
        return ForegroundFileOperation(++sequence, dialog, progress, modes, waitingForChoice, job)
            .also { current.value = it }
    }

    fun finish(session: ForegroundFileOperation?) {
        if (session == null || current.value !== session) return
        current.value = null
        session.finished.complete(Unit)
        if (rootStopDeferred) RootSession.onStop()
        if (adbStopDeferred) AdbSession.disconnect()
        activityStarted()
    }

    fun activityStarted() {
        rootStopDeferred = false
        adbStopDeferred = false
    }

    fun activityStopped() {
        rootStopDeferred = current.value?.modes?.contains(ReadMode.SU) == true
        if (!rootStopDeferred) RootSession.onStop()
    }

    fun activityFinished() {
        val modes = current.value?.modes.orEmpty()
        if (ReadMode.SU in modes) rootStopDeferred = true else RootSession.disable()
        adbStopDeferred = modes.any { it != ReadMode.SU }
        if (!adbStopDeferred) AdbSession.disconnect()
    }
}

internal fun BrowserLocation.operationReadMode(): ReadMode? = when (this) {
    is BrowserLocation.Adb -> mode
    is BrowserLocation.Archive -> source.parent.operationReadMode()
    else -> null
}

class FileOperationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notifications: NotificationManager
    private var session: ForegroundFileOperation? = null
    private var watch: Job? = null
    private var foregroundReady = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        AppLanguageSettings.initialize(applicationContext)
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, appText(R.string.file_operation_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val request = ForegroundFileOperations.active.value?.takeIf { it.id == intent?.getIntExtra(EXTRA_ID, 0) }
        if (intent?.action == CANCEL) {
            request?.takeIf { it === session }?.cancel()
            if (session == null && ForegroundFileOperations.active.value == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (request != null && request === session) return START_NOT_STICKY
        if (request == null && session != null) return START_NOT_STICKY

        watch?.cancel()
        releaseWakeLock()
        session = request
        foregroundReady = false
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification(request),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            if (request == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            updateWakeLock(!request.waitingForChoice())
        } catch (error: RuntimeException) {
            logOperationFailure(FailureEvent.SERVICE_PROMOTE, error)
            request?.started?.complete(false)
            stopSelf()
            return START_NOT_STICKY
        }

        // Start observing only after promotion. No file mutation happens before this acknowledgement.
        watch = scope.launch {
            launch {
                val status = snapshotFlow { request.waitingForChoice() to request.dialog.cancelling }
                combine(request.progress, request.dialog.phase, status) { progress, phase, (waiting, cancelling) ->
                    NotificationState(progress.percent, phase, waiting, cancelling,
                        if (progress.combinedExtraction) R.string.pc_extracting_and_verifying else if (progress.checking) R.string.pc_verifying_extracted_files else progress.stage.label)
                }.collect { state ->
                    updateWakeLock(!state.waiting)
                    notifications.notify(NOTIFICATION, notification(request, state))
                }
            }
            request.finished.await()
            if (session === request) {
                session = null
                releaseWakeLock()
                ServiceCompat.stopForeground(this@FileOperationService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            coroutineContext.cancel()
        }
        foregroundReady = true
        request.started.complete(true)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        logOperationFailure(FailureEvent.SERVICE_TIMEOUT)
        session?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        session?.let {
            if (foregroundReady) it.cancel() else it.started.complete(false)
        }
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun updateWakeLock(needed: Boolean) {
        if (!needed) {
            releaseWakeLock()
            return
        }
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketCommander:FileOperation")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private data class NotificationState(
        val percent: Int? = null, val phase: OperationPhase = OperationPhase.WORK,
        val waiting: Boolean = false, val cancelling: Boolean = false, val stageLabel: Int? = null
    )

    private fun notification(request: ForegroundFileOperation?, state: NotificationState = NotificationState()): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val text = when {
            state.phase == OperationPhase.CLEANUP -> R.string.pc_cleaning_up_temporary_files
            state.cancelling -> R.string.pc_canceling_operation
            state.waiting -> R.string.file_operation_waiting_for_conflict
            state.phase == OperationPhase.PREPARING -> R.string.pc_preparing
            state.phase == OperationPhase.FINISHING -> R.string.file_operation_finishing
            else -> state.stageLabel
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_toolbar_sources)
            .setContentTitle(request?.dialog?.command ?: appText(R.string.file_operation_channel))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        text?.let { builder.setContentText(appText(it)) }
        if (!state.waiting) builder.setProgress(100, state.percent ?: 0, state.percent == null)
        if (request != null && !state.cancelling && state.phase != OperationPhase.CLEANUP) {
            val cancel = PendingIntent.getService(this, request.id,
                Intent(this, FileOperationService::class.java).setAction(CANCEL).putExtra(EXTRA_ID, request.id),
                PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, appText(R.string.file_operation_cancel), cancel).build())
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "file_operations"
        private const val EXTRA_ID = "file_operation_id"
        private const val CANCEL = "cancel_file_operation"
        private const val NOTIFICATION = 170

        internal fun start(context: Context, request: ForegroundFileOperation): Boolean = try {
            context.startForegroundService(
                Intent(context, FileOperationService::class.java).putExtra(EXTRA_ID, request.id)
            ) != null
        } catch (error: IllegalStateException) {
            logOperationFailure(FailureEvent.SERVICE_START, error)
            false
        } catch (error: SecurityException) {
            logOperationFailure(FailureEvent.SERVICE_START, error)
            false
        }
    }
}
