package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import java.io.IOException

internal enum class NativeMoveOutcome { MOVED, CONFLICT, FALLBACK, FAILED }

internal object NativeRename {
    // Linux errno values shared by Android's supported ABIs.
    private const val UNAVAILABLE = 38
    private const val EXISTS = 17
    private const val CROSS_DEVICE = 18
    const val INVALID_ARGUMENT = 22
    private const val NOT_SUPPORTED = 95

    val available: Boolean by lazy {
        // The public libc wrapper was added in API 30. Older Android uses the existing transfer path.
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

    fun outcome(errno: Int): NativeMoveOutcome = when (errno) {
        0 -> NativeMoveOutcome.MOVED
        EXISTS -> NativeMoveOutcome.CONFLICT
        UNAVAILABLE, CROSS_DEVICE, INVALID_ARGUMENT, NOT_SUPPORTED -> NativeMoveOutcome.FALLBACK
        else -> NativeMoveOutcome.FAILED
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
