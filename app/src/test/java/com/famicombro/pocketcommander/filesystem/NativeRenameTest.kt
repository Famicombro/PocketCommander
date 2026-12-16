package com.famicombro.pocketcommander.filesystem

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeRenameTest {
    @Test
    fun hostWithoutNativeLibraryReportsUnavailable() {
        assertEquals(38, NativeRename.move("/from", "source", "/to", "target", longArrayOf()))
    }
}
