package com.famicombro.pocketcommander.filesystem

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DirectAccessTest {
    private val primary = SharedVolume(File("primary"), "", false, true)
    private val card = SharedVolume(File("card"), "", false, false, "A")
    private var mounted = listOf(primary, card)
    private var allowPrimary = true
    private var allowCard = true
    private val calls = mutableListOf<File?>()

    private fun check(expected: SharedVolume = card, write: Boolean = false) =
        checkDirectVolume(expected, mounted, write, {
            calls.add(it)
            allowPrimary
        }, {
            calls.add(it)
            allowCard
        })

    @Test fun primaryIsCheckedOnceButSecondaryRequiresBothPaths() {
        check(primary)
        check(card, true)
        assertEquals(listOf(primary.root, primary.root, card.root), calls)
    }

    @Test fun revocationOfEitherPermissionIsImmediate() {
        check()
        allowPrimary = false
        assertThrows(SecurityException::class.java) { check() }
        assertThrows(SecurityException::class.java) { check(primary) }
        allowPrimary = true
        allowCard = false
        assertThrows(SecurityException::class.java) { check(write = true) }
    }

    @Test fun disconnectAndReplacementMustNotReuseOldMount() {
        check()
        mounted = listOf(primary)
        assertThrows(VolumeUnavailableException::class.java) { check() }
        mounted = listOf(primary, card.copy(uuid = "B"))
        assertThrows(VolumeUnavailableException::class.java) { check() }
        mounted = listOf(primary, card.copy(root = File("other")))
        assertThrows(VolumeUnavailableException::class.java) { check() }
        mounted = listOf(primary, card.copy())
        assertSame(mounted.last(), check())
    }

    @Test fun freshMountStateControlsWritesOnly() {
        check(write = true)
        mounted = listOf(primary, card.copy(readOnly = true))
        assertTrue(check().readOnly)
        assertThrows(SecurityException::class.java) { check(write = true) }
        mounted = listOf(primary, card)
        assertFalse(check(card.copy(readOnly = true), true).readOnly)
    }

    @Test fun missingOrAmbiguousPrimaryUsesPlatformFallbackPlusTarget() {
        mounted = listOf(card)
        check()
        mounted = listOf(primary, primary.copy(root = File("extra")), card)
        check()
        assertEquals(listOf(null, card.root, null, card.root), calls)
        allowPrimary = false
        assertThrows(SecurityException::class.java) { check() }
    }

    @Test fun diagnosticsCountOnlyDirectApiCallsAndKeepOldSummary() {
        var clock = 0L
        val stats = ReplacementTimings { clock }
        stats.timed(ReplacementStep.CREATE) { clock += 8_000_000 }
        stats.waitNs = 2_000_000
        stats.create.add(DirectMetric.MANAGER_PRIMARY, 1)
        stats.create.add(DirectMetric.VOLUME_LIST, 1)
        stats.create.add(DirectMetric.SKIP_ROOT, 0)
        stats.create.add(DirectMetric.TEMP_OPEN, 0)
        stats.other.add(DirectMetric.TEMP_CLOSE, 1)
        stats.publish.add(DirectMetric.MANAGER_ROOT, 1)
        stats.publish.add(DirectMetric.SKIP_STATE, 0)
        stats.other.add(DirectMetric.ACCESS, 3_000_000)
        stats.other.add(DirectMetric.STATUS, 1)
        val line = requireNotNull(stats.summary())
        assertTrue(line.contains("netMs=6 accessMs=3.0 apiCalls=3"))
        assertTrue(line.contains("tempOpens=1 tempCloses=1 createWriteMs=8.0"))
        assertTrue(line.endsWith("managerCalls=2 volumeLists=1 stateCalls=0 skipped=2"))
    }
}
