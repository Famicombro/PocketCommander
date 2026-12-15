package com.famicombro.pocketcommander.filesystem

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeRenameTest {
    @Test
    fun onlyExplicitlyRetryableResultsPermitFallback() {
        assertEquals(NativeMoveOutcome.MOVED, NativeRename.outcome(0))
        assertEquals(NativeMoveOutcome.CONFLICT, NativeRename.outcome(17))
        for (errno in listOf(18, 22, 38, 95)) assertEquals(NativeMoveOutcome.FALLBACK, NativeRename.outcome(errno))
        for (errno in listOf(-22, -95, -116, 2, 5, 13, 30, 116)) assertEquals(NativeMoveOutcome.FAILED, NativeRename.outcome(errno))
    }

    @Test
    fun hostWithoutNativeLibraryFallsBack() {
        assertEquals(NativeMoveOutcome.FALLBACK, NativeRename.outcome(
            NativeRename.move("/from", "source", "/to", "target", longArrayOf())
        ))
    }
}
