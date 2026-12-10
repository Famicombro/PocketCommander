package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.OperationObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class ProgressStage(val label: String) {
    PREPARING("Подготовка"), WORK(""), ZIP_WRITE("Сжатие"), ZIP_READ("Чтение архива"),
    ZIP_VERIFY("Проверка архива"), ZIP_SAVE("Запись архива"), ZIP_EXTRACT("Извлечение файлов")
}

internal data class ProgressTotals(val files: Long? = null, val bytes: Long? = null)

internal class ProgressTotalCounter {
    private var files = 0L
    private var bytes: Long? = 0

    fun file(size: Long?) {
        files++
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
    val writtenFiles: Long? = null,
    val verifiedBytes: Long? = null,
    val checking: Boolean = false
)

/** Workers update counters; one sampler publishes UI state regardless of file or buffer count. */
internal class ProgressReporter(
    private val clockMillis: () -> Long,
    private val publish: (OperationProgress) -> Unit,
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
    private var verifiedRate = 0.0
    private var writtenRate = 0.0
    private var lastVerified = 0L
    private var lastWritten = 0L
    private var written = 0L
    private var verified = 0L
    private var checking = false
    private var stallReported = false
    private var stage = ProgressStage.PREPARING
    private var totals = ProgressTotals()
    private var countBased = false
    private var item = ""
    private var files = 0L
    private var bytes = 0L
    private var stopped = false

    @Synchronized
    fun begin(stage: ProgressStage, totals: ProgressTotals = ProgressTotals(), item: String = "", countBased: Boolean = false) {
        this.stage = stage
        this.totals = totals
        this.item = item
        this.countBased = countBased
        stageStarted = clockMillis()
        lastSample = stageStarted
        lastWorkAt = stageStarted
        lastBytes = 0
        lastFiles = 0
        bytes = 0
        files = 0
        byteRate = 0.0
        fileRate = 0.0
        verifiedRate = 0.0
        writtenRate = 0.0
        lastVerified = 0
        lastWritten = 0
        written = 0
        verified = 0
        checking = false
        emit(stageStarted)
    }

    @Synchronized override fun fileStarted(name: String) { item = name }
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
        val interval = now - lastSample
        if (interval > 0) {
            if (bytes != lastBytes || files != lastFiles || written != lastWritten || verified != lastVerified) lastWorkAt = now
            val weight = 1 - kotlin.math.exp(-interval / 1_500.0)
            byteRate += ((bytes - lastBytes) * 1_000.0 / interval - byteRate) * weight
            fileRate += ((files - lastFiles) * 1_000.0 / interval - fileRate) * weight
            verifiedRate += ((verified - lastVerified) * 1_000.0 / interval - verifiedRate) * weight
            writtenRate += ((written - lastWritten) * 1_000.0 / interval - writtenRate) * weight
            lastBytes = bytes
            lastFiles = files
            lastVerified = verified
            lastWritten = written
            lastSample = now
        }
        val byFiles = countBased || totals.bytes == 0L
        val total = if (byFiles) totals.files else totals.bytes
        val done = if (byFiles) files else bytes
        val rate = if (byFiles) fileRate else byteRate
        val extracting = stage == ProgressStage.ZIP_EXTRACT
        fun eta(left: Long?, speed: Double): Long? =
            left?.takeIf { it > 0 && speed > 0 }?.let { (it * 1_000.0 / speed).toLong() }
        val estimate = if (!stopped && now - stageStarted >= 1_000 && now - lastWorkAt <= 2_000) {
            if (extracting) {
                val writing = maxOf(
                    eta(totals.bytes?.minus(bytes), byteRate) ?: 0,
                    eta(totals.files?.minus(written), writtenRate) ?: 0
                )
                val checking = maxOf(
                    eta(totals.bytes?.minus(verified), verifiedRate) ?: 0,
                    eta(totals.files?.minus(files), fileRate) ?: 0
                )
                maxOf(writing, checking).takeIf { it > 0 }
            } else eta(total?.minus(done), rate)
        } else null
        fun fraction(doneCount: Long, totalCount: Long): Double =
            if (totalCount == 0L) 0.0 else doneCount.toDouble() / totalCount
        val percent = total?.let {
            if (success) 100 else {
                val work = if (extracting) {
                    val byteFraction = fraction(verified, it)
                    totals.files?.takeIf { count -> count > 1 && !byFiles }
                        ?.let { count -> minOf(byteFraction, fraction(files, count)) }
                        ?: if (byFiles) fraction(files, it) else byteFraction
                } else fraction(done, it)
                (work * 100).toInt().coerceIn(0, 99)
            }
        }
        if (!stopped && !stallReported && now - lastWorkAt >= 15_000 && onStall != null) {
            stallReported = true
            onStall.invoke(stage)
        }
        publish(OperationProgress(stage, item, files, bytes, totals, now - started,
            (if (extracting && checking) verifiedRate else byteRate).toLong().takeIf { it > 0 },
            (if (extracting && !checking) writtenRate else fileRate).takeIf { it >= 0.1 }, estimate, percent,
            written.takeIf { extracting }, verified.takeIf { extracting }, extracting && checking))
    }

}

internal fun ProgressReporter.startSampling(scope: CoroutineScope) = scope.launch {
    while (true) {
        delay(250)
        sample()
    }
}
