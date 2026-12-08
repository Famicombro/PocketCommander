package com.famicombro.pocketcommander.filesystem

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.UUID

internal data class OpenTarget(val uri: Uri, val mime: String) {
    fun viewIntent(): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

class OpenFileProvider : ContentProvider() {
    private data class Grant(
        val node: LocalOperationNode,
        val size: Long?,
        val mime: String,
        val expires: Long
    )

    companion object {
        private val grants = LinkedHashMap<String, Grant>()

        internal fun register(context: Context, node: LocalOperationNode, mime: String): Uri {
            val token = UUID.randomUUID().toString()
            val now = SystemClock.elapsedRealtime()
            val grant = Grant(node, node.size, mime, now + 60 * 60 * 1_000L)
            synchronized(grants) {
                grants.values.removeAll { it.expires <= now }
                if (grants.size >= 128) grants.remove(grants.keys.first())
                grants[token] = grant
            }
            return Uri.Builder().scheme("content").authority("${context.packageName}.open")
                .appendPath(token).build()
        }
    }

    override fun onCreate() = true

    private fun grant(uri: Uri): Grant {
        val token = uri.pathSegments.singleOrNull()
        return synchronized(grants) { grants[token] }?.takeIf { it.expires > SystemClock.elapsedRealtime() }
            ?: throw FileNotFoundException("File grant is unavailable")
    }

    override fun getType(uri: Uri): String? =
        try { grant(uri).mime } catch (_: FileNotFoundException) { null }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = grant(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> file.node.name
                    OpenableColumns.SIZE -> file.size
                    else -> null
                }
            })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only file grant")
        return try {
            grant(uri).node.openReadDescriptor()
        } catch (error: Exception) {
            throw FileNotFoundException("The selected file is unavailable").apply { initCause(error) }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
