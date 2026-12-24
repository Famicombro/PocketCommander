package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class ReplacementTimingsTest {
    @Test fun debugDisablesProductionRecording() = runBlocking {
        assertNull(ReplacementTimings.forCopy(false, false))
        val stats = ReplacementTimings()
        withContext(stats.ioContext) {
            assertSame(stats, ReplacementTimings.current.get())
            assertEquals(42, directMeasure(DirectMetric.STATUS) { 42 })
        }
        assertNull(ReplacementTimings.current.get())
        assertEquals(0, stats.other.count(DirectMetric.STATUS))
        assertNull(stats.summary())
    }

    @Test fun nestedCallsDoNotInflatePhaseTotals() {
        var now = 0L
        val stats = ReplacementTimings { now }
        fun spend(ms: Long) { now += ms * 1_000_000 }
        stats.timed(ReplacementStep.CREATE) {
            stats.measure(DirectMetric.NAME) { spend(1) }
            stats.measure(DirectMetric.NAME) { spend(2) }
            stats.measure(DirectMetric.ACCESS) {
                stats.measure(DirectMetric.READABLE) {
                    stats.measure(DirectMetric.STATUS) {
                        stats.measure(DirectMetric.MANAGER) { spend(4) }
                    }
                    stats.measure(DirectMetric.VOLUMES) {
                        stats.measure(DirectMetric.DESCRIPTION) { spend(1) }
                        stats.measure(DirectMetric.VOLUME_BUILD) { spend(2) }
                    }
                    stats.measure(DirectMetric.MANAGER_ROOT) { spend(1) }
                }
                stats.measure(DirectMetric.STATE) { spend(1) }
            }
            stats.measure(DirectMetric.CREATE_FILE) { spend(5) }
            spend(3)
        }
        stats.timed(ReplacementStep.PUBLISH) {
            stats.measure(DirectMetric.SEPARATE) { spend(2) }
            stats.measure(DirectMetric.RENAME) { spend(6) }
            stats.measure(DirectMetric.AFTER_RENAME) {
                stats.measure(DirectMetric.ACCESS) { spend(3) }
                stats.measure(DirectMetric.PATH) {
                    stats.measure(DirectMetric.REAL_PATH) { spend(2) }
                }
                stats.measure(DirectMetric.ATTRS) { spend(1) }
                spend(4)
            }
            spend(2)
        }
        stats.measure(DirectMetric.STATUS) { spend(7) }
        assertEquals(2, stats.create.count(DirectMetric.NAME))
        assertEquals(9_000_000L, stats.create[DirectMetric.ACCESS])
        assertEquals(10_000_000L, stats.publish[DirectMetric.AFTER_TOTAL])
        assertEquals(4_000_000L, stats.publish[DirectMetric.AFTER_RENAME])
        assertEquals(7_000_000L, stats.other[DirectMetric.STATUS])
        val lines = stats.details()
        assertTrue(lines[0].contains("createOtherMs=3.0"))
        assertTrue(lines[1].contains("publishOtherMs=2.0"))
        assertTrue(lines[2].contains("NAME=2/3000/1500000"))
        assertTrue(lines.all { it.length < 4000 })
        assertTrue(requireNotNull(stats.summary()).contains("createMs=20"))
        assertTrue(requireNotNull(stats.summary()).contains("publishMs=20 otherMs=7"))
    }

    @Test fun failedStepRestoresBucketAndCountsAttempt() {
        var now = 0L
        val stats = ReplacementTimings { now }
        assertThrows(IllegalStateException::class.java) {
            stats.timed(ReplacementStep.CREATE) {
                stats.measure(DirectMetric.CREATE_FILE) { now += 25; error("failure") }
            }
        }
        assertSame(stats.other, stats.active)
        assertEquals(1, stats.create.count(DirectMetric.CREATE_FILE))
        assertEquals(25L, stats.create[DirectMetric.CREATE_FILE])
    }

    @Test fun parallelWorkersKeepAllOtherCalls() = runBlocking {
        val stats = ReplacementTimings()
        withContext(stats.ioContext) {
            repeat(2) {
                launch {
                    repeat(1000) { ReplacementTimings.current.get()!!.measure(DirectMetric.ACCESS) { Unit } }
                }
            }
        }
        assertEquals(2000, stats.other.count(DirectMetric.ACCESS))
    }
}
