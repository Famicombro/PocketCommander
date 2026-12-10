package com.famicombro.pocketcommander.ui

import org.junit.Assert.*
import org.junit.Test

class OperationProgressTest {
    private var now = 0L
    private val updates = mutableListOf<OperationProgress>()
    private val reporter = ProgressReporter({ now }, updates::add)
    private val gib = 1L shl 30

    @Test
    fun largeFilesUseLongAndReachFullProgressOnlyAfterSuccess() {
        reporter.begin(ProgressStage.WORK, ProgressTotals(2, 10 * gib))
        reporter.fileStarted("large.bin")
        reporter.bytesProcessed(5 * gib)
        now = 1_000
        reporter.sample()
        val halfway = updates.last()
        assertEquals(5 * gib, halfway.bytes)
        assertEquals(50, halfway.percent)
        assertTrue(requireNotNull(halfway.bytesPerSecond) > Int.MAX_VALUE.toLong())
        assertTrue(requireNotNull(halfway.remainingMillis) > 0)
        reporter.bytesProcessed(5 * gib)
        repeat(2) { reporter.fileProcessed() }
        now = 1_250
        reporter.sample()
        assertEquals(99, updates.last().percent)
        reporter.finish(success = true)
        assertEquals(100, updates.last().percent)
    }

    @Test
    fun unknownBytesAndCancellationDoNotInventPercentOrEta() {
        reporter.begin(ProgressStage.WORK, ProgressTotals(3, null))
        reporter.bytesProcessed(700)
        reporter.fileProcessed()
        now = 1_250
        reporter.sample()
        assertNull(updates.last().percent)
        assertNull(updates.last().remainingMillis)
        assertEquals(3L, updates.last().totals.files)
        reporter.finish(success = false)
        now = 10_000
        reporter.sample()
        assertNull(updates.last().percent)
        assertEquals(1_250L, updates.last().elapsedMillis)
    }

    @Test
    fun filesDoNotCauseExtraPublishesAndCancelledKnownOperationStaysBelowFull() {
        reporter.begin(ProgressStage.WORK, ProgressTotals(50_000), countBased = true)
        repeat(50_000) {
            reporter.fileStarted("file")
            reporter.fileProcessed()
            reporter.sample()
        }
        assertEquals(1, updates.size)
        now = 249
        reporter.sample()
        assertEquals(1, updates.size)
        now = 250
        reporter.sample()
        assertEquals(2, updates.size)
        assertEquals(50_000L, updates.last().files)
        reporter.finish(success = false)
        assertEquals(99, updates.last().percent)
    }

    @Test
    fun extractionSeparatesWriteAndVerificationAndStaysBelowFileFraction() {
        reporter.begin(ProgressStage.ZIP_EXTRACT, ProgressTotals(50_000, 10 * gib))
        repeat(41_742) { reporter.fileWritten() }
        reporter.bytesProcessed(10 * gib)
        now = 1_000
        reporter.sample()
        assertEquals(41_742L, updates.last().writtenFiles)
        assertEquals(0L, updates.last().verifiedBytes)
        assertEquals(0, updates.last().percent)
        assertNotNull(updates.last().remainingMillis)

        reporter.verificationStarted()
        reporter.bytesVerified(10 * gib)
        repeat(41_742) { reporter.fileProcessed() }
        now = 1_250
        reporter.sample()
        assertEquals(83, updates.last().percent)
        assertNotNull(updates.last().remainingMillis)
        assertTrue(updates.last().checking)
        assertEquals(10 * gib, updates.last().verifiedBytes)
        reporter.finish(success = false)
        assertEquals(83, updates.last().percent)
    }

    @Test
    fun phasesKeepElapsedTimeAndResetRatesAndUnits() {
        reporter.begin(ProgressStage.ZIP_WRITE, ProgressTotals(2, 10 * gib))
        reporter.bytesProcessed(5 * gib)
        now = 1_000
        reporter.sample()
        now = 1_001
        reporter.begin(ProgressStage.ZIP_VERIFY)
        assertNull(updates.last().percent)
        now = 1_002
        reporter.begin(ProgressStage.ZIP_SAVE, ProgressTotals(1, gib))
        assertEquals(1_002L, updates.last().elapsedMillis)
        assertEquals(0L, updates.last().bytes)
        assertNull(updates.last().bytesPerSecond)

        val counter = ProgressTotalCounter()
        counter.file(Long.MAX_VALUE)
        counter.file(1)
        assertEquals(ProgressTotals(2, null), counter.totals())
    }
}
