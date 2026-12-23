package com.famicombro.pocketcommander.ui

import org.junit.Assert.*
import org.junit.Test

class OperationProgressTest {
    private var now = 0L
    private val updates = mutableListOf<OperationProgress>()
    private val reporter = ProgressReporter({ now }, updates::add)
    private val gib = 1L shl 30

    @Test
    fun parallelExtractionCountsCombinedIoWithoutCountingFilesTwice() {
        reporter.begin(ProgressStage.ZIP_EXTRACT, ProgressTotals(2, 200), parallelExtraction = true)
        reporter.bytesProcessed(100)
        reporter.fileWritten()
        reporter.verificationStarted()
        reporter.bytesVerified(50)
        reporter.bytesProcessed(100)
        reporter.fileWritten()
        now = 1000
        reporter.sample()
        assertEquals(250L, updates.last().bytes)
        assertEquals(400L, updates.last().totals.bytes)
        assertEquals(0L, updates.last().files)
        assertTrue(updates.last().combinedExtraction)
        reporter.bytesVerified(150)
        repeat(2) { reporter.fileProcessed() }
        now = 1250
        reporter.sample()
        assertNull(updates.last().percent)
        reporter.finish(true)
        assertEquals(100, updates.last().percent)
        assertEquals(2L, updates.last().files)
    }
    @Test
    fun cleanupReportsActualAttemptsAndResetsForUnknownCacheCleanup() {
        reporter.begin(ProgressStage.ZIP_EXTRACT)
        reporter.cleanupStarted(4)
        assertEquals(CleanupProgress(0, 4), updates.last().cleanup)
        reporter.cleanupStep()
        now = 249
        reporter.sample()
        assertEquals(CleanupProgress(0, 4), updates.last().cleanup)
        now = 250
        reporter.sample()
        assertEquals(CleanupProgress(1, 4), updates.last().cleanup)
        reporter.cleanupStarted()
        assertNull(updates.last().cleanup)
    }

    @Test
    fun confirmationDefaultsToContinueAndCannotReopenAfterInterrupt() {
        val dialog = FileOperationDialog.Running("Распаковка ZIP")
        assertFalse(dialog.interrupt())
        dialog.ask()
        assertTrue(dialog.asking)
        assertFalse(dialog.interruptFocused)
        dialog.focusInterrupt(true)
        dialog.ask()
        assertTrue(dialog.interruptFocused)
        dialog.continueWork()
        assertFalse(dialog.asking)
        dialog.ask()
        assertFalse(dialog.interruptFocused)
        assertTrue(dialog.interrupt())
        assertTrue(dialog.cancelling)
        dialog.phase.value = OperationPhase.CLEANUP
        dialog.ask()
        assertFalse(dialog.asking)
        assertFalse(dialog.interrupt())
    }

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
        assertNull(updates.last().percent)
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
        assertNull(updates.last().percent)
    }

    @Test
    fun extractionUsesOneProgressForWritingAndVerification() {
        reporter.begin(ProgressStage.ZIP_READ, ProgressTotals(bytes = gib))
        reporter.bytesProcessed(gib)
        now = 500
        reporter.sample()
        assertNull(updates.last().percent)
        assertNull(updates.last().remainingMillis)
        reporter.begin(ProgressStage.ZIP_EXTRACT, ProgressTotals(50_000, 10 * gib))
        repeat(41_742) { reporter.fileWritten() }
        reporter.bytesProcessed(10 * gib)
        now = 1_750
        reporter.sample()
        assertEquals(41_742L, updates.last().files)
        assertEquals(10 * gib, updates.last().bytes)
        assertEquals(45, updates.last().percent)
        // All writing bytes are counted, but remaining verification and file work have no reliable time estimate.
        assertNull(updates.last().remainingMillis)

        reporter.verificationStarted()
        now = 2_000
        reporter.sample()
        assertEquals(45, updates.last().percent)
        reporter.bytesVerified(10 * gib)
        repeat(41_742) { reporter.fileProcessed() }
        now = 2_250
        reporter.sample()
        assertEquals(91, updates.last().percent)
        assertTrue(updates.last().checking)
        repeat(8_258) { reporter.fileWritten(); reporter.fileProcessed() }
        now = 2_500
        reporter.sample()
        assertNull(updates.last().percent)
        reporter.finish(success = true)
        assertEquals(100, updates.last().percent)
    }

    @Test
    fun extractionWithoutReadbackUsesOnlyWritingForPercentage() {
        reporter.begin(ProgressStage.ZIP_EXTRACT, ProgressTotals(2, 100), verifyExtraction = false)
        reporter.bytesProcessed(50)
        reporter.fileWritten()
        now = 1_500
        reporter.sample()
        assertEquals(50, updates.last().percent)
        assertNotNull(updates.last().remainingMillis)
        reporter.verificationStarted()
        now = 1_750
        reporter.sample()
        assertNull(updates.last().percent)
        assertNull(updates.last().remainingMillis)
    }

    @Test
    fun largeMoveReportsActualReadbackAndRemovalWithFreshRates() {
        reporter.copyingStarted(1, 23 * gib)
        reporter.bytesProcessed(23 * gib)
        reporter.fileWritten()
        now = 300_000
        reporter.sample()
        assertNull(updates.last().percent)
        reporter.verificationStarted(1, 23 * gib)
        reporter.bytesVerified(10 * gib)
        now += 60_000
        reporter.sample()
        assertEquals(ProgressStage.VERIFY_DESTINATION, updates.last().stage)
        assertEquals(43, updates.last().percent)
        assertEquals(10 * gib, updates.last().bytes)
        assertNotNull(updates.last().remainingMillis)
        reporter.sourceVerificationStarted(1, 23 * gib)
        now += 1_000
        reporter.sample()
        assertEquals(ProgressStage.VERIFY_SOURCE, updates.last().stage)
        assertEquals(0, updates.last().percent)
        assertNull(updates.last().bytesPerSecond)
        reporter.sourceRemovalStarted(1, null, false)
        reporter.sourceRemoved()
        now += 250
        reporter.sample()
        assertNull(updates.last().percent)
        reporter.finish(true)
        assertEquals(100, updates.last().percent)
        assertEquals(now, updates.last().elapsedMillis)
    }

    @Test
    fun knownCopyBatchKeepsWritingProgressAcrossObjects() {
        reporter.begin(ProgressStage.WORK, ProgressTotals(2, 100), aggregateCopies = true)
        reporter.copyingStarted(1, 50)
        reporter.bytesProcessed(50)
        reporter.fileWritten()
        now = 250
        reporter.sample()
        assertEquals(50, updates.last().percent)
        reporter.finishing()
        reporter.preparing()
        reporter.copyingStarted(1, 50)
        reporter.bytesProcessed(25)
        now = 500
        reporter.sample()
        assertEquals(75, updates.last().percent)
        assertEquals(75L, updates.last().bytes)
        assertEquals(1L, updates.last().files)
    }

    @Test
    fun manySmallFilesKeepRatesAcrossPreparationAndBatchPauses() {
        val count = 1393
        reporter.begin(ProgressStage.WORK, ProgressTotals(count.toLong(), count * 1024L), aggregateCopies = true)
        repeat(count) { i ->
            reporter.preparing()
            reporter.copyingStarted(1, 1024)
            reporter.fileStarted("item")
            reporter.bytesProcessed(1024)
            reporter.fileWritten()
            reporter.finishing()
            now += 50
            reporter.sample()
            if (i > 20 && i < count - 1) {
                val current = updates.last()
                assertEquals(ProgressStage.COPYING, current.stage)
                assertNotNull(current.bytesPerSecond)
                assertNotNull(current.remainingMillis)
            }
            if (i == 63) {
                reporter.preparing()
                // First tick accounts for writes since the preceding 250 ms sample.
                now += 250
                reporter.sample()
                val before = updates.last()
                assertEquals(64 * 1024L, before.bytes)
                assertNotNull(before.remainingMillis)
                repeat(24) {
                    now += 250
                    reporter.sample()
                    assertEquals(before.bytesPerSecond, updates.last().bytesPerSecond)
                    assertEquals(before.remainingMillis, updates.last().remainingMillis)
                }
            }
        }
        now += 250
        reporter.sample()
        assertEquals(count * 1024L, updates.last().bytes)
        assertNull(updates.last().remainingMillis)
        assertNull(updates.last().bytesPerSecond)
        reporter.finish(true)
        assertEquals(100, updates.last().percent)
    }

    @Test
    fun longFileKeepsEstimateAcrossSilentTicksAndAdaptsToNewRate() {
        val chunk = 1024L * 1024
        reporter.copyingStarted(1, 100 * gib)
        repeat(2400) {
            now += 250
            reporter.bytesProcessed(chunk)
            reporter.sample()
        }
        assertEquals(4 * chunk, updates.last().bytesPerSecond)
        val eta = updates.last().remainingMillis
        assertNotNull(eta)
        repeat(12) {
            now += 250
            reporter.sample()
            assertEquals(eta, updates.last().remainingMillis)
        }
        now += 250
        reporter.bytesProcessed(13 * chunk)
        reporter.sample()
        assertEquals(4 * chunk, updates.last().bytesPerSecond)
        repeat(80) {
            now += 250
            reporter.bytesProcessed(2 * chunk)
            reporter.sample()
            assertNotNull(updates.last().remainingMillis)
        }
        assertTrue(requireNotNull(updates.last().bytesPerSecond) in (7 * chunk)..(8 * chunk))
        reporter.verificationStarted(1, 100 * gib)
        now += 250
        reporter.sample()
        assertNull(updates.last().bytesPerSecond)
        assertNull(updates.last().remainingMillis)
    }

    @Test
    fun unknownBatchHasSpeedButNeverInventsRemainingTime() {
        reporter.begin(ProgressStage.WORK, ProgressTotals(3, null), aggregateCopies = true)
        reporter.copyingStarted(1, 100)
        now = 1250
        reporter.bytesProcessed(100)
        reporter.fileWritten()
        reporter.finishing()
        reporter.preparing()
        reporter.discoveredTotals(1, 123)
        reporter.copyingStarted(1, 123)
        reporter.sample()
        assertNotNull(updates.last().bytesPerSecond)
        assertNull(updates.last().remainingMillis)
        assertNull(updates.last().percent)
    }

    @Test
    fun extractionWithUnknownSizeHasNoPercentOrEta() {
        reporter.begin(ProgressStage.ZIP_EXTRACT, ProgressTotals(files = 10))
        reporter.bytesProcessed(gib)
        reporter.fileWritten()
        now = 2_000
        reporter.sample()
        assertEquals(1L, updates.last().files)
        assertNull(updates.last().percent)
        assertNull(updates.last().remainingMillis)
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
