package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.R.string as Msg

import com.famicombro.pocketcommander.filesystem.OperationObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class ProgressStage(val label: Int?) {
    PREPARING(Msg.pc_preparing), DELETE_PREPARING(Msg.pc_preparing_to_delete), WORK(null), COPYING(Msg.pc_copying), VERIFY_SOURCE(Msg.pc_verifying_source), VERIFY_DESTINATION(Msg.pc_verifying_destination), REMOVE_SOURCE(Msg.pc_removing_sources), VERIFY_REMOVE_SOURCE(Msg.pc_verifying_and_removing_sources), DELETING(Msg.pc_deleting), ZIP_WRITE(Msg.pc_compressing), ZIP_READ(Msg.pc_reading_archive),
    ZIP_VERIFY(Msg.pc_verifying_archive), ZIP_SAVE(Msg.pc_writing_archive), ZIP_EXTRACT(Msg.pc_extracting_files),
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
    val fixture: Pair<Int, Int>? = null,
    val combinedExtraction: Boolean = false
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
    private var lastPublished = started
    private var lastWorkAt = started
    private var lastBytes = 0L
    private var lastFiles = 0L
    private var byteRate = 0.0
    private var fileRate = 0.0
    private data class CopySample(val time: Long, val bytes: Long, val files: Long)
    private val copyWindow = ArrayDeque<CopySample>()
    private var written = 0L
    private var verified = 0L
    private var checking = false
    private var sourceTotals: ProgressTotals? = null
    private var sourceBytes = 0L
    private var sourceFiles = 0L
    private var stallReported = false
    private var stage = ProgressStage.PREPARING
    private var workPhase = OperationPhase.WORK
    private var totals = ProgressTotals()
    private var countBased = false
    private var verifyExtraction = true
    private var parallelExtraction = false
    private var item = ""
    private var files = 0L
    private var bytes = 0L
    private var stopped = false
    private var cleanupTotal: Int? = null
    private var cleanupProcessed = 0
    private var fixture: Pair<Int, Int>? = null
    private var retainedOnCancel = 0
    private var mergeBatch = false
    private var batchCopyTotals: ProgressTotals? = null
    private var batchCopiedBytes = 0L
    private var batchWrittenFiles = 0L

    @Synchronized
    fun begin(stage: ProgressStage, totals: ProgressTotals = ProgressTotals(), item: String = "",
        countBased: Boolean = false, verifyExtraction: Boolean = true, aggregateCopies: Boolean = false,
        parallelExtraction: Boolean = false) {
        this.parallelExtraction = parallelExtraction
        mergeBatch = false
        batchCopyTotals = totals.takeIf { aggregateCopies && (it.files != null || it.bytes != null) }
        batchCopiedBytes = 0
        batchWrittenFiles = 0
        startPhase(stage, totals, item, countBased, verifyExtraction)
        emit(stageStarted)
    }

    private fun startPhase(stage: ProgressStage, totals: ProgressTotals = ProgressTotals(), item: String = this.item,
        countBased: Boolean = false, verifyExtraction: Boolean = this.verifyExtraction) {
        this.stage = stage
        this.totals = totals
        this.item = item
        this.countBased = countBased
        this.verifyExtraction = verifyExtraction
        workPhase = OperationPhase.WORK
        bytes = 0
        files = 0
        written = 0
        verified = 0
        checking = false
        sourceTotals = null
        cleanupTotal = null
        resetRate()
    }

    private fun measuredBytes() = when {
        sourceTotals != null -> sourceBytes
        stage == ProgressStage.ZIP_EXTRACT && parallelExtraction && verifyExtraction -> bytes + verified.coerceAtMost(Long.MAX_VALUE - bytes)
        stage == ProgressStage.ZIP_EXTRACT && checking -> verified
        else -> bytes
    }

    private fun measuredFiles() = when {
        sourceTotals != null -> sourceFiles
        stage == ProgressStage.ZIP_EXTRACT && parallelExtraction && verifyExtraction -> files
        stage == ProgressStage.ZIP_EXTRACT && !checking -> written
        else -> files
    }

    private fun resetRate() {
        stageStarted = clockMillis()
        lastSample = stageStarted
        lastWorkAt = stageStarted
        lastBytes = measuredBytes()
        lastFiles = measuredFiles()
        byteRate = 0.0
        fileRate = 0.0
        stallReported = false
        copyWindow.clear()
        if (stage == ProgressStage.COPYING && workPhase == OperationPhase.WORK)
            copyWindow.addLast(CopySample(stageStarted, lastBytes, lastFiles))
    }

    // Per-entry callbacks also surround journal commits. Only the end of the batch ends writing.
    private fun betweenCopyEntries(): Boolean {
        val batch = batchCopyTotals ?: return false
        if (stage != ProgressStage.COPYING || workPhase != OperationPhase.WORK) return false
        return batch.files?.let { files < it } ?: (bytes < (batch.bytes ?: 0L))
    }

    private fun sampleCopy(now: Long, currentBytes: Long, currentFiles: Long, weight: Double) {
        // Keep the last useful reading between writes. The next interval includes the entire pause.
        if (currentBytes == lastBytes && currentFiles == lastFiles) return
        while (copyWindow.size > 1 && copyWindow[1].time <= now - 5_000) copyWindow.removeFirst()
        val base = copyWindow.first()
        val elapsed = now - base.time
        if (elapsed <= 0) return
        fun smooth(rate: Double, delta: Long): Double {
            if (delta <= 0) return rate
            val measured = delta * 1_000.0 / elapsed
            return if (rate == 0.0) measured else rate + (measured - rate) * weight
        }
        byteRate = smooth(byteRate, currentBytes - base.bytes)
        fileRate = smooth(fileRate, currentFiles - base.files)
        copyWindow.addLast(CopySample(now, currentBytes, currentFiles))
    }

    @Synchronized override fun fileStarted(name: String) {
        item = name
        workPhase = OperationPhase.WORK
    }
    @Synchronized override fun mergeStarted(files: Long, bytes: Long?) {
        if (stage == ProgressStage.PREPARING && batchCopyTotals == null) {
            mergeBatch = true
            batchCopyTotals = ProgressTotals(files, bytes)
        }
    }

    // Read-back verifies the bytes already counted during writing.
    private fun batchVerification() = stage == ProgressStage.COPYING && (batchCopyTotals?.files ?: 0L) > 1

    @Synchronized override fun preparing() {
        if (mergeBatch) {
            mergeBatch = false
            batchCopyTotals = null
            batchWrittenFiles = 0
            batchCopiedBytes = 0
        }
        if (betweenCopyEntries()) return
        if (stage == ProgressStage.ZIP_EXTRACT || stage == ProgressStage.ZIP_SAVE) {
            workPhase = OperationPhase.PREPARING
            resetRate()
        } else startPhase(ProgressStage.PREPARING)
    }
    @Synchronized override fun copyingStarted(files: Long, bytes: Long?) {
        if (betweenCopyEntries()) return
        if (stage == ProgressStage.ZIP_EXTRACT || stage == ProgressStage.ZIP_SAVE) {
            workPhase = OperationPhase.WORK
            if (checking || sourceTotals != null) {
                checking = false
                sourceTotals = null
                resetRate()
            }
        } else {
            startPhase(ProgressStage.COPYING, batchCopyTotals ?: ProgressTotals(files, bytes))
            if (batchCopyTotals != null && (batchCopiedBytes != 0L || batchWrittenFiles != 0L)) {
                this.bytes = batchCopiedBytes
                this.files = batchWrittenFiles
                resetRate()
            }
        }
    }
    @Synchronized override fun finishing() {
        if (betweenCopyEntries()) return
        workPhase = OperationPhase.FINISHING
        resetRate()
    }
    @Synchronized override fun cleanupStarted() { startCleanup(null) }
    @Synchronized override fun cleanupStarted(objects: Int) { startCleanup(objects) }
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
        resetRate()
        emit(stageStarted)
    }
    @Synchronized fun deletionPreparing() { startPhase(ProgressStage.DELETE_PREPARING) }
    @Synchronized override fun deletionPrepared() { startPhase(ProgressStage.DELETING, totals, countBased = true) }
    @Synchronized override fun deletionPrepared(files: Long) {
        startPhase(ProgressStage.DELETING, ProgressTotals(files), countBased = true)
    }
    @Synchronized override fun sourceRemovalStarted(files: Long, verificationBytes: Long?, verifiesContents: Boolean) {
        startPhase(if (verifiesContents) ProgressStage.VERIFY_REMOVE_SOURCE else ProgressStage.REMOVE_SOURCE,
            ProgressTotals(files, verificationBytes.takeIf { verifiesContents }), countBased = !verifiesContents)
    }
    @Synchronized override fun sourceRemoved() { files++ }

    private fun resumeWriting() {
        if (checking || sourceTotals != null) {
            checking = false
            sourceTotals = null
            resetRate()
        }
    }

    @Synchronized override fun bytesProcessed(count: Long) {
        resumeWriting()
        bytes += count.coerceIn(0, Long.MAX_VALUE - bytes)
        if (stage == ProgressStage.COPYING && batchCopyTotals != null) batchCopiedBytes = bytes
    }
    @Synchronized override fun fileProcessed() {
        if (stage != ProgressStage.COPYING && stage != ProgressStage.ZIP_SAVE) files++
    }
    @Synchronized override fun fileWritten() {
        resumeWriting()
        if (stage == ProgressStage.ZIP_EXTRACT) written++
        else if (stage == ProgressStage.COPYING || stage == ProgressStage.ZIP_SAVE) {
            files++
            if (stage == ProgressStage.COPYING && batchCopyTotals != null) batchWrittenFiles = files
        }
    }
    @Synchronized override fun verificationStarted() {
        if (stage == ProgressStage.ZIP_EXTRACT && parallelExtraction && verifyExtraction && sourceTotals == null) return
        if (!checking || sourceTotals != null) {
            sourceTotals = null
            checking = true
            resetRate()
        }
    }
    @Synchronized override fun verificationStarted(files: Long, bytes: Long?) {
        if (batchVerification()) return
        if (stage == ProgressStage.ZIP_EXTRACT) verificationStarted()
        else startPhase(ProgressStage.VERIFY_DESTINATION, ProgressTotals(files, bytes))
    }
    @Synchronized override fun sourceVerificationStarted(files: Long, bytes: Long?) {
        if (batchVerification()) return
        if (stage == ProgressStage.ZIP_EXTRACT) {
            sourceTotals = ProgressTotals(files, bytes)
            sourceBytes = 0
            sourceFiles = 0
            checking = true
            resetRate()
        } else startPhase(ProgressStage.VERIFY_SOURCE, ProgressTotals(files, bytes))
    }
    @Synchronized override fun sourceBytesVerified(count: Long) {
        if (batchVerification()) return
        if (sourceTotals != null) sourceBytes += count.coerceIn(0, Long.MAX_VALUE - sourceBytes)
        else bytes += count.coerceIn(0, Long.MAX_VALUE - bytes)
    }
    @Synchronized override fun sourceFileVerified() {
        if (sourceTotals != null) sourceFiles++
        else if (stage == ProgressStage.VERIFY_SOURCE) files++
    }
    @Synchronized override fun bytesVerified(count: Long) {
        if (batchVerification()) return
        if (stage == ProgressStage.ZIP_EXTRACT) verified += count.coerceIn(0, Long.MAX_VALUE - verified)
        else bytes += count.coerceIn(0, Long.MAX_VALUE - bytes)
    }
    @Synchronized override fun discoveredTotals(files: Long, bytes: Long?) {
        if (stage == ProgressStage.COPYING && batchCopyTotals != null) return
        totals = ProgressTotals(totals.files ?: files, totals.bytes ?: bytes)
    }
    @Synchronized fun currentItem(): String = item

    @Synchronized
    fun sample() {
        val now = clockMillis()
        if (!stopped && now - lastPublished >= 250) emit(now)
    }

    @Synchronized
    fun finish(success: Boolean) {
        stopped = true
        emit(clockMillis(), success)
    }

    private fun emit(now: Long, success: Boolean = false) {
        val extracting = stage == ProgressStage.ZIP_EXTRACT
        val sourceCheck = sourceTotals
        val activeTotals = sourceCheck ?: if (extracting && parallelExtraction && verifyExtraction)
            totals.copy(bytes = totals.bytes?.takeIf { it <= Long.MAX_VALUE / 2 }?.times(2)) else totals
        val currentBytes = measuredBytes()
        val currentFiles = measuredFiles()
        val interval = now - lastSample
        val copying = stage == ProgressStage.COPYING && workPhase == OperationPhase.WORK && copyWindow.isNotEmpty()
        if (interval > 0) {
            if (currentBytes != lastBytes || currentFiles != lastFiles) lastWorkAt = now
            val weight = 1 - kotlin.math.exp(-interval / 1_500.0)
            if (copying) {
                sampleCopy(now, currentBytes, currentFiles, weight)
            } else {
                byteRate += ((currentBytes - lastBytes) * 1_000.0 / interval - byteRate) * weight
                fileRate += ((currentFiles - lastFiles) * 1_000.0 / interval - fileRate) * weight
            }
            lastBytes = currentBytes
            lastFiles = currentFiles
            lastSample = now
        }
        val byFiles = countBased || activeTotals.bytes == 0L
        val total = (if (byFiles) activeTotals.files else activeTotals.bytes).takeUnless {
            stage == ProgressStage.ZIP_READ || workPhase != OperationPhase.WORK ||
                (extracting && sourceCheck == null && checking && !verifyExtraction)
        }
        val done = if (byFiles) currentFiles else currentBytes
        val rate = if (byFiles) fileRate else byteRate
        val activeRate = !stopped && workPhase == OperationPhase.WORK && (copying || now - lastWorkAt <= 2_000)
        val estimate = if (!stopped && activeRate && now - stageStarted >= 1_000 && rate > 0) {
            total?.minus(done)?.takeIf { it > 0 }?.let { (it * 1_000.0 / rate).toLong() }
        } else null
        val fraction = if (total == null || total <= 0) null
            else if (extracting && sourceCheck == null) extractionWork(bytes, written, verified, files)
            else done.toDouble() / total
        val percent = if (success) 100 else fraction?.takeIf { it < 1 }
            ?.let { (it * 100).toInt().coerceIn(0, 99) }
        if (!stopped && !stallReported && now - lastWorkAt >= 15_000 && onStall != null) {
            stallReported = true
            onStall.invoke(stage)
        }
        onPhase(workPhase)
        lastPublished = now
        publish(OperationProgress(if (sourceCheck != null) ProgressStage.VERIFY_SOURCE else stage,
            item, currentFiles, currentBytes, activeTotals, now - started,
            byteRate.toLong().takeIf { activeRate && it > 0 },
            fileRate.takeIf { activeRate && it >= 0.1 }, estimate, percent,
            extracting && checking && sourceCheck == null,
            cleanupTotal?.takeIf { workPhase == OperationPhase.CLEANUP }?.let { CleanupProgress(cleanupProcessed, it) },
            fixture, extracting && parallelExtraction && verifyExtraction && sourceCheck == null))
    }

    private fun extractionWork(writtenBytes: Long, writtenFiles: Long, checkedBytes: Long, checkedFiles: Long): Double? {
        val size = totals.bytes ?: return null
        val count = totals.files ?: return null
        fun phase(bytes: Long, files: Long): Double {
            val byFile = if (count > 0) (files.toDouble() / count).coerceIn(0.0, 1.0) else 0.0
            if (size == 0L) return byFile
            val byByte = (bytes.toDouble() / size).coerceIn(0.0, 1.0)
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
