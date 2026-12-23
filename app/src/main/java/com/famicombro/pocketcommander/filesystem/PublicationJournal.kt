package com.famicombro.pocketcommander.filesystem

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.UUID

internal const val PUBLICATION_BATCH = 64
internal data class PendingFile(
    val parent: String, val name: String, val temporary: Boolean,
    val id: String = UUID.randomUUID().toString(),
    var identity: String = "", var marker: String = ""
) {
    val file get() = File(parent, name)
    fun matches(deviceKey: String, token: String, active: Boolean): Boolean =
        !active && temporary && name == ".pc-$id.tmp" && identity.isNotEmpty() &&
            identity == deviceKey && marker.isNotEmpty() && marker == token
}

internal interface PublicationLog {
    fun intend(files: List<PendingFile>)
    fun identify(files: List<PendingFile>)
    fun forget(files: List<PendingFile>)
}

internal class PublicationJournal(private val context: Context) : PublicationLog {
    private val session = UUID.randomUUID().toString()
    private val db by lazy {
        val path = File(context.noBackupFilesDir, "publication.db")
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or
            SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).apply {
            check(isWriteAheadLoggingEnabled)
            execSQL("PRAGMA synchronous=FULL")
            execSQL("CREATE TABLE IF NOT EXISTS pending(id TEXT PRIMARY KEY,session TEXT,parent TEXT,name TEXT,temp INTEGER,identity TEXT,marker TEXT)")
        }
    }

    private inline fun transaction(write: SQLiteDatabase.() -> Unit) {
        val writer = db
        writer.beginTransactionNonExclusive()
        try {
            // Validate the actual writer, not a pooled WAL reader.
            writer.rawQuery("PRAGMA journal_mode", null).use { check(it.moveToFirst() && it.getString(0).equals("wal", true)) }
            writer.rawQuery("PRAGMA synchronous", null).use { check(it.moveToFirst() && it.getInt(0) >= 2) }
            writer.write()
            writer.setTransactionSuccessful()
        } finally { writer.endTransaction() }
    }

    override fun intend(files: List<PendingFile>) = transaction {
        require(files.size in 1..PUBLICATION_BATCH)
        compileStatement("INSERT INTO pending VALUES(?,?,?,?,?,?,?)").use { statement ->
            statement.bindString(2, session)
            statement.bindString(6, "")
            statement.bindString(7, "")
            for (file in files) {
                statement.bindString(1, file.id)
                statement.bindString(3, file.parent)
                statement.bindString(4, file.name)
                statement.bindLong(5, if (file.temporary) 1L else 0L)
                statement.execute()
            }
        }
    }

    override fun identify(files: List<PendingFile>) = transaction {
        require(files.size in 1..PUBLICATION_BATCH)
        compileStatement("UPDATE pending SET identity=?, marker=? WHERE id=? AND session=?").use { statement ->
            statement.bindString(4, session)
            for (file in files) {
                statement.bindString(1, file.identity)
                statement.bindString(2, file.marker)
                statement.bindString(3, file.id)
                check(statement.executeUpdateDelete() == 1)
            }
        }
    }

    override fun forget(files: List<PendingFile>) {
        if (files.isEmpty()) return
        // Only completed records share this final commit. Intent and identity barriers stay separate.
        transaction {
            for (start in files.indices step PUBLICATION_BATCH) {
                val count = minOf(PUBLICATION_BATCH, files.size - start)
                val args = Array(count) { files[start + it].id }
                execSQL("DELETE FROM pending WHERE id IN (" + "?,".repeat(count - 1) + "?)", args)
            }
        }
    }
    data class Recovery(val verified: List<PendingFile>, val uncertain: List<PendingFile>)

    fun recoverable(): Recovery {
        val uncertain = mutableListOf<PendingFile>()
        val result = mutableListOf<PendingFile>()
        val expired = mutableListOf<PendingFile>()
        db.rawQuery("SELECT parent,name,temp,id,identity,marker FROM pending WHERE session<>?", arrayOf(session)).use { cursor ->
            while (cursor.moveToNext()) {
                val row = PendingFile(cursor.getString(0), cursor.getString(1), cursor.getInt(2) == 1,
                    cursor.getString(3), cursor.getString(4), cursor.getString(5))
                if (!row.temporary || !row.file.isAbsolute || row.name != ".pc-${row.id}.tmp") {
                    uncertain.add(row)
                    continue
                }
                try {
                    if (matchesFile(row)) result.add(row) else uncertain.add(row)
                } catch (e: android.system.ErrnoException) {
                    if (e.errno == OsConstants.ENOENT && File(row.parent).isDirectory) expired.add(row)
                    else uncertain.add(row)
                } catch (_: java.io.IOException) { uncertain.add(row) }
            }
        }
        forget(expired)
        return Recovery(result, uncertain)
    }

    fun cleanup(rows: List<PendingFile>): Int {
        val removed = cleanupConfirmed(rows, ::matchesFile) { Os.remove(it.file.path) }
        forget(removed)
        return removed.size
    }

    private fun matchesFile(row: PendingFile): Boolean {
        val file = row.file
        if (!file.isAbsolute || file.canonicalPath != file.path) return false
        val stat = Os.lstat(file.path)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L) return false
        if (row.marker.isEmpty()) return false
        val token = Os.getxattr(file.path, MARK).decodeToString()
        return row.matches("${stat.st_dev}:${stat.st_ino}", token, false)
    }
    companion object { const val MARK = "user.pocketcommander.temporary" }
}

internal fun cleanupConfirmed(
    rows: List<PendingFile>, verify: (PendingFile) -> Boolean, remove: (PendingFile) -> Unit
): List<PendingFile> = rows.filter { row ->
    try {
        if (!verify(row)) false else {
            remove(row)
            true
        }
    } catch (_: Exception) { false }
}
