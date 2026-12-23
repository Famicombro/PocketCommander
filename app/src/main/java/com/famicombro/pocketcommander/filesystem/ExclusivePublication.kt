package com.famicombro.pocketcommander.filesystem

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.*
import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import java.io.IOException
import java.nio.file.FileAlreadyExistsException

internal class PublicationUnavailable : IOException(appText(Msg.pc_publish_unavailable))

internal object NativePublish {
    init { System.loadLibrary("pocketpublish") }
    external fun renameExclusive(from: ByteArray, to: ByteArray): Int
}

internal fun publishExclusive(from: String, to: String, sync: () -> Unit, check: (String) -> Unit) {
    fun path(value: String): ByteArray = value.encodeToByteArray(throwOnInvalidSequence = true).let { it.copyOf(it.size + 1) }
    check(from)
    // An app_process worker may not have the APK native library search path.
    val code = try { NativePublish.renameExclusive(path(from), path(to)) }
        catch (_: LinkageError) { ENOSYS }
    when (code) {
        0 -> { check(to); return }
        EEXIST -> throw FileAlreadyExistsException(appText(Msg.pc_item_already_exists))
        ENOSYS, EOPNOTSUPP, EINVAL, EPERM -> Unit
        else -> throw IOException(appText(Msg.pc_file_system_error_errno, code))
    }
    check(from)
    try {
        Os.link(from, to)
    } catch (error: ErrnoException) {
        when (error.errno) {
            EEXIST -> throw FileAlreadyExistsException(appText(Msg.pc_item_already_exists))
            ENOSYS, EOPNOTSUPP, EINVAL, EPERM, EACCES, EXDEV -> throw PublicationUnavailable()
            else -> throw IOException(appText(Msg.pc_file_system_error_errno, error.errno), error)
        }
    }
    // Never retry a publication once either name could already refer to the committed file.
    finishLink(sync, { check(to); check(from) }, { Os.remove(from) })
}

internal fun finishLink(sync: () -> Unit, validate: () -> Unit, unlink: () -> Unit) {
    validate()
    sync()
    validate()
    unlink()
    sync()
}
