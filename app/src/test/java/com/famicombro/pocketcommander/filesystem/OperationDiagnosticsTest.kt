package com.famicombro.pocketcommander.filesystem

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class OperationDiagnosticsTest {
    @Test
    fun onlyWhitelistedInformationIsIncluded() {
        val secret = "content://private/Hidden Folder/game-save.zip"
        val error = AccessDeniedException("/private/game-save.zip", secret, "private note")
        error.initCause(IOException("nested secret"))
        error.addSuppressed(IOException("suppressed secret"))

        val line = safeFailureMessage(FailureEvent.MOVE, error, count = 4)
        assertEquals("component=files operation=MOVE type=access_denied count=4", line)
        assertEquals("component=zip operation=ARCHIVE type=zip_format count=1",
            safeFailureMessage(FailureEvent.ARCHIVE, ZipException(secret)))
        assertEquals("component=foreground operation=SERVICE_TIMEOUT type=system count=1",
            safeFailureMessage(FailureEvent.SERVICE_TIMEOUT, null))
    }

    @Test
    fun normalCancellationDoesNotProduceADiagnosticLine() {
        assertNull(safeFailureMessage(FailureEvent.COPY, CancellationException("private file")))
    }
}
