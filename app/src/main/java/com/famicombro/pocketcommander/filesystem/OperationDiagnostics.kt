package com.famicombro.pocketcommander.filesystem

import android.system.ErrnoException
import android.util.Log
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException

internal enum class FailureEvent(val component: String) {
    COPY("files"), MOVE("files"), DELETE("files"), RENAME("files"), CREATE_FOLDER("files"), PROPERTIES("files"),
    LIST_LOCAL("direct"), LIST_DOCUMENTS("saf"), SELECT_TREE("saf"),
    ROOT_CONNECT("root"), SHIZUKU_BIND("shizuku"), SHIZUKU_VALIDATE("shizuku"), SHIZUKU_PERMISSION("shizuku"),
    ARCHIVE("zip"), ARCHIVE_INDEX("zip"), ARCHIVE_CLEANUP("zip"),
    CACHE_TRIM("cache"), STAGE_RELEASE("cache"), SNAPSHOT_RELEASE("cache"),
    SERVICE_START("foreground"), SERVICE_PROMOTE("foreground"), SERVICE_TIMEOUT("foreground"), SERVICE_ACK("foreground")
}

internal fun safeFailureMessage(event: FailureEvent, error: Throwable?, count: Int = 1): String? {
    val type = when (error) {
        null -> "system"
        is CancellationException -> return null
        is ErrnoException -> "errno_${error.errno}"
        is ZipException -> "zip_format"
        is VolumeUnavailableException -> "volume_unavailable"
        is AccessDeniedException, is SecurityException -> "access_denied"
        is FileNotFoundException, is NoSuchFileException -> "not_found"
        is FileAlreadyExistsException -> "already_exists"
        is IOException -> "io"
        is IllegalStateException -> "invalid_state"
        else -> "unexpected"
    }
    return "component=${event.component} operation=${event.name} type=$type count=$count"
}

private val lastRepeatedLog = mutableMapOf<FailureEvent, Long>()

internal fun logOperationFailure(event: FailureEvent, error: Throwable? = null, count: Int = 1) {
    val message = safeFailureMessage(event, error, count) ?: return
    if (event == FailureEvent.LIST_LOCAL || event == FailureEvent.LIST_DOCUMENTS ||
        event == FailureEvent.ARCHIVE_INDEX || event == FailureEvent.CACHE_TRIM ||
        event == FailureEvent.STAGE_RELEASE || event == FailureEvent.SNAPSHOT_RELEASE
    ) {
        synchronized(lastRepeatedLog) {
            val now = System.nanoTime()
            if (lastRepeatedLog[event]?.let { now - it < 5_000_000_000L } == true) return
            lastRepeatedLog[event] = now
        }
    }
    // A diagnostic must not break an existing error path, including JVM tests without Android Logcat.
    try {
        Log.w("PocketCommander", message)
    } catch (_: RuntimeException) {
        Unit
    }
}
