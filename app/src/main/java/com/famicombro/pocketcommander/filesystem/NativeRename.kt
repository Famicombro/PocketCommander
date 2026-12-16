package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import java.io.IOException

internal object NativeRename {
    private const val UNAVAILABLE = 38

    val available: Boolean by lazy {
        // The public libc wrapper used by diagnostics was added in API 30.
        if (android.os.Build.VERSION.SDK_INT < 30) return@lazy false
        try {
            System.loadLibrary("pocket_rename")
            true
        } catch (_: LinkageError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun sameObject(first: LongArray, second: LongArray): Boolean =
        first[0] == second[0] && first[1] == second[1] && first[2] == second[2]

    fun move(fromParent: String, from: String, toParent: String, to: String, identity: LongArray): Int {
        if (!available) return UNAVAILABLE
        return try {
            renameNoReplace(fromParent.toByteArray(), from.toByteArray(), toParent.toByteArray(), to.toByteArray(), identity)
        } catch (_: UnsatisfiedLinkError) {
            UNAVAILABLE
        }
    }

    fun identity(path: String): LongArray = requireNotNull(readStamp(path, missingAllowed = false))

    fun destinationStamp(path: String): LongArray? = readStamp(path, missingAllowed = true)

    fun diagnosticStamp(path: String, role: String, missingAllowed: Boolean = false): LongArray? {
        val stamp = LongArray(8)
        val result = statNoFollow(path.toByteArray(), stamp)
        if (result == 2 && missingAllowed) return null
        if (result != 0) throw DiagnosticStatFailure(role, result)
        return stamp
    }

    fun trace(from: java.nio.file.Path, to: java.nio.file.Path, identity: LongArray): RenameTrace {
        if (!available) return RenameTrace("LIBRARY", UNAVAILABLE, null, null, null)
        val values = LongArray(4)
        val result = traceNoReplace(from.parent.toString().toByteArray(), from.fileName.toString().toByteArray(),
            to.parent.toString().toByteArray(), to.fileName.toString().toByteArray(), identity, values)
        return RenameTrace(stages[values[0].toInt()], result, values[1].toInt().takeUnless { it == -2 },
            values[2].toInt().takeUnless { values[1] == -2L }, values[3].takeIf { it >= 0 })
    }

    private val stages = listOf("ARGUMENTS", "FROM_PARENT", "TO_PARENT", "SOURCE_OPEN", "SYMBOL",
        "FROM_IDENTITY", "TO_IDENTITY", "SOURCE_IDENTITY", "SOURCE_ENTRY", "SYSCALL", "DESTINATION_ENTRY", "COMPLETE")

    external fun fileSystemMagic(path: ByteArray): Long

    private external fun traceNoReplace(
        fromParent: ByteArray, from: ByteArray, toParent: ByteArray, to: ByteArray, identity: LongArray, output: LongArray
    ): Int

    private fun readStamp(path: String, missingAllowed: Boolean): LongArray? {
        val stamp = LongArray(8)
        val errno = statNoFollow(path.toByteArray(), stamp)
        if (missingAllowed && errno == 2) return null
        if (errno != 0) throw IOException(appText(Msg.pc_native_move_validation_failed, errno))
        return stamp
    }

    private external fun statNoFollow(path: ByteArray, stamp: LongArray): Int

    private external fun renameNoReplace(
        fromParent: ByteArray, from: ByteArray, toParent: ByteArray, to: ByteArray, identity: LongArray
    ): Int
}

internal data class RenameTrace(val stage: String, val result: Int, val syscall: Int?, val errno: Int?, val nanos: Long?)
internal class DiagnosticStatFailure(val role: String, val errno: Int) : IOException()
