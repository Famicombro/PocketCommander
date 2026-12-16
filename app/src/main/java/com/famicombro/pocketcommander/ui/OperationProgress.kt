package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg

import com.famicombro.pocketcommander.filesystem.OperationObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class ProgressStage(val label: Int?) {
    PREPARING(Msg.pc_preparing), DELETE_PREPARING(Msg.pc_preparing_to_delete), WORK(null), ZIP_WRITE(Msg.pc_compressing), ZIP_READ(Msg.pc_reading_archive),
    ZIP_VERIFY(Msg.pc_verifying_archive), ZIP_SAVE(Msg.pc_writing_archive), ZIP_EXTRACT(Msg.pc_extracting_files),
    RENAME_DIAGNOSTICS(Msg.rename_diagnostics)
}

internal data class ProgressTotals(val files: Long? = null, val bytes: Long? = null)

internal class ProgressTotalCounter {
    private var files = 0L
    private var bytes: Long? = 0

    fun file(size: Long?) = add(1, size)

    fun add(count: Long, size: Long?) {
        files += count
        bytes = bytes?.takeIf { size != null && size >= 0 && it <= Long.MAX_VALUE - size }?.plus(size ?: 0)
    }

    fun totals() = ProgressTotals(files, bytes)
}

internal data class OperationProgress(
    val stage: ProgressStage = ProgressStage.PREPARING,
    val item: String = "",
    val files: Long = 0,
    val bytes: Long = 0,
    val totals: ProgressTotals = ProgressTotals(),
    val elapsedMillis: Long = 0,
    val bytesPerSecond: Long? = null,
    val filesPerSecond: Double? = null,
    val remainingMillis: Long? = null,
    val percent: Int? = null,
    val checking: Boolean = false,
    val cleanup: CleanupProgress? = null,
    val fixture: Pair<Int, Int>? = null
)

internal data class CleanupProgress(val processed: Int, val total: Int)

/** Workers update counters; one sampler publishes UI state regardless of file or buffer count. */
internal class ProgressReporter(
    private val clockMillis: () -> Long,
    private val publish: (OperationProgress) -> Unit,
    private val onPhase: (OperationPhase) -> Unit = {},
    private val onStall: ((ProgressStage) -> Unit)? = null
) : OperationObserver {
    private val started = clockMillis()
    private var stageStarted = started
    private var lastSample = started
    private var lastWorkAt = started
    private var lastBytes = 0L
    private var lastFiles = 0L
    private var byteRate = 0.0
    private var fileRate = 0.0
    private var workRate = 0.0
    private var writtenRate = 0.0
    private var lastVerified = 0L
    private var lastWritten = 0L
    private var written = 0L
    private var verified = 0L
    private var checking = false
    private var stallReported = false
    private var stage = ProgressStage.PREPARING
    private var workPhase = OperationPhase.WORK
    private var totals = ProgressTotals()
    private var countBased = false
    private var verifyExtraction = true
    private var item = ""
    private var files = 0L
    private var bytes = 0L
    private var stopped = false
    private var cleanupTotal: Int? = null
    private var cleanupProcessed = 0
    private var fixture: Pair<Int, Int>? = null
    private var retainedOnCancel = 0

    @Synchronized
    fun begin(stage: ProgressStage, totals: ProgressTotals = ProgressTotals(), item: String = "",
        countBased: Boolean = false, verifyExtraction: Boolean = true) {
        this.stage = stage
        workPhase = OperationPhase.WORK
        this.totals = totals
        this.item = item
        this.countBased = countBased
        this.verifyExtraction = verifyExtraction
        stageStarted = clockMillis()
        lastSample = stageStarted
        lastWorkAt = stageStarted
        lastBytes = 0
        lastFiles = 0
        bytes = 0
        files = 0
        byteRate = 0.0
        fileRate = 0.0
        workRate = 0.0
        writtenRate = 0.0
        lastVerified = 0
        lastWritten = 0
        written = 0
        verified = 0
        checking = false
        emit(stageStarted)
    }

    @Synchronized override fun fileStarted(name: String) {
        item = name
        workPhase = OperationPhase.WORK
    }
    @Synchronized override fun finishing() { workPhase = OperationPhase.FINISHING }
    @Synchronized override fun cleanupStarted() {
        startCleanup(null)
    }
    @Synchronized override fun cleanupStarted(objects: Int) {
        startCleanup(objects)
    }
    @Synchronized override fun cleanupStep() { cleanupProcessed++ }
    @Synchronized override fun fixtureProgress(created: Int, total: Int) {
        fixture = if (total > 0) created to total else null
    }
    @Synchronized override fun filesKeptOnCancel(count: Int) { retainedOnCancel += count }
    @Synchronized fun filesRetainedOnCancel(): Int = retainedOnCancel
    private fun startCleanup(objects: Int?) {
        cleanupTotal = objects
        cleanupProcessed = 0
        workPhase = OperationPhase.CLEANUP
        emit(clockMillis())
    }
    @Synchronized fun deletionPreparing() { stage = ProgressStage.DELETE_PREPARING }
    @Synchronized override fun deletionPrepared() { stage = ProgressStage.WORK }
    @Synchronized override fun bytesProcessed(count: Long) {
        checking = false
        bytes += count.coerceIn(0, Long.MAX_VALUE - bytes)
    }
    @Synchronized override fun fileProcessed() { files++ }
    @Synchronized override fun fileWritten() {
        checking = false
        if (stage == ProgressStage.ZIP_EXTRACT) written++
    }
    @Synchronized override fun verificationStarted() { checking = true }
    @Synchronized override fun bytesVerified(count: Long) {
        if (stage == ProgressStage.ZIP_EXTRACT) verified += count.coerceIn(0, Long.MAX_VALUE - verified)
    }
    @Synchronized override fun discoveredTotals(files: Long, bytes: Long?) {
        totals = ProgressTotals(totals.files ?: files, totals.bytes ?: bytes)
    }
    @Synchronized fun currentItem(): String = item

    @Synchronized
    fun sample() {
        val now = clockMillis()
        if (!stopped && now - lastSample >= 250) emit(now)
    }

    @Synchronized
    fun finish(success: Boolean) {
        stopped = true
        emit(clockMillis(), success)
    }

    private fun emit(now: Long, success: Boolean = false) {
        val extracting = stage == ProgressStage.ZIP_EXTRACT
        val work = if (extracting) extractionWork(bytes, written, verified, files) else null
        val interval = now - lastSample
        if (interval > 0) {
            if (bytes != lastBytes || files != lastFiles || written != lastWritten || verified != lastVerified) lastWorkAt = now
            val weight = 1 - kotlin.math.exp(-interval / 1_500.0)
            byteRate += ((bytes - lastBytes) * 1_000.0 / interval - byteRate) * weight
            fileRate += ((files - lastFiles) * 1_000.0 / interval - fileRate) * weight
            if (work != null) {
                val previous = requireNotNull(extractionWork(lastBytes, lastWritten, lastVerified, lastFiles))
                workRate += ((work - previous) * 1_000.0 / interval - workRate) * weight
            }
            writtenRate += ((written - lastWritten) * 1_000.0 / interval - writtenRate) * weight
            lastBytes = bytes
            lastFiles = files
            lastVerified = verified
            lastWritten = written
            lastSample = now
        }
        val byFiles = countBased || totals.bytes == 0L
        val total = (if (byFiles) totals.files else totals.bytes).takeUnless { stage == ProgressStage.ZIP_READ }
        val done = if (byFiles) files else bytes
        val rate = if (byFiles) fileRate else byteRate
        fun eta(left: Long?, speed: Double): Long? =
            left?.takeIf { it > 0 && speed > 0 }?.let { (it * 1_000.0 / speed).toLong() }
        val estimate = if (!stopped && now - stageStarted >= 1_000 && now - lastWorkAt <= 2_000) {
            if (extracting) {
                work?.takeIf { it >= 0.01 && it < 1 && workRate > 0 && (verifyExtraction || !checking) }
                    ?.let { ((1 - it) * 1_000.0 / workRate).toLong() }?.takeIf { it >= 1_000 }
            } else eta(total?.minus(done), rate)
        } else null
        fun fraction(doneCount: Long, totalCount: Long): Double =
            if (totalCount == 0L) 0.0 else doneCount.toDouble() / totalCount
        val percent = total?.let {
            if (success) 100 else {
                ((work ?: fraction(done, it)) * 100).toInt().coerceIn(0, 99)
            }
        }
        if (!stopped && !stallReported && now - lastWorkAt >= 15_000 && onStall != null) {
            stallReported = true
            onStall.invoke(stage)
        }
        onPhase(workPhase)
        publish(OperationProgress(stage, item, if (extracting) written else files, bytes, totals, now - started,
            byteRate.toLong().takeIf { it > 0 },
            (if (extracting) writtenRate else fileRate).takeIf { it >= 0.1 }, estimate, percent,
            extracting && checking, cleanupTotal?.takeIf { workPhase == OperationPhase.CLEANUP }
                ?.let { CleanupProgress(cleanupProcessed, it) }, fixture))
    }

    private fun extractionWork(writtenBytes: Long, writtenFiles: Long, checkedBytes: Long, checkedFiles: Long): Double? {
        val size = totals.bytes ?: return null
        val count = totals.files ?: return null
        fun phase(bytes: Long, files: Long): Double {
            val byFile = if (count > 0) (files.toDouble() / count).coerceIn(0.0, 1.0) else 0.0
            if (size == 0L) return byFile
            val byByte = (bytes.toDouble() / size).coerceIn(0.0, 1.0)
            // Both measures matter in a tree: one large file must not hide thousands of small ones.
            return if (count > 1) (byByte + byFile) / 2 else byByte
        }
        val writing = phase(writtenBytes, writtenFiles)
        return if (verifyExtraction) (writing + phase(checkedBytes, checkedFiles)) / 2 else writing
    }
}

internal fun ProgressReporter.startSampling(scope: CoroutineScope) = scope.launch {
    while (true) {
        delay(250)
        sample()
    }
}
