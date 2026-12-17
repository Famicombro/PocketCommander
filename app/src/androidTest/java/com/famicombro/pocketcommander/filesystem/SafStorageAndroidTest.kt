package com.famicombro.pocketcommander.filesystem

import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.famicombro.pocketcommander.model.DocumentResource
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.ui.BrowserLocation
import com.famicombro.pocketcommander.ui.SafFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SafStorageAndroidTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("test.pocket.saf", "root")
    private val root = BrowserLocation.Saf(tree.toString(), "root")

    @Test
    fun renameUsesReturnedIdForFilesFoldersAndCaseChanges() = runBlocking {
        withProvider { provider, storage ->
            val file = provider.add("root", "file.txt").also { it.file.writeText("test") }
            provider.add("root", "occupied.txt")
            val conflict = runCatching { storage.rename(file.source(root), "occupied.txt") }
            assertTrue(conflict.exceptionOrNull() is FileAlreadyExistsException)
            assertEquals(0, provider.renames)
            val named = storage.rename(file.source(root), "FILE.txt")
            assertEquals("FILE.txt", named.name)
            assertNotEquals(file.id, named.documentId)
            assertEquals("test", provider.byName("root", "FILE.txt").file.readText())

            val folder = provider.add("root", "folder", Document.MIME_TYPE_DIR)
            provider.add(folder.id, "child.txt")
            val renamed = storage.rename(folder.source(root), "renamed")
            assertEquals("child.txt", provider.children(requireNotNull(renamed.documentId)).single().name)
            assertEquals(0, provider.opens)
            assertEquals(3, provider.renames)
        }
    }

    @Test
    fun moveUsesProviderAndFallsBackOnlyWithoutSupport() = runBlocking {
        withProvider { provider, storage ->
            val folder = provider.add("root", "target", Document.MIME_TYPE_DIR)
            val destination = root.copy(folders = listOf(SafFolder(folder.id, folder.name)))
            val file = provider.add("root", "moved.txt", flags = Document.FLAG_SUPPORTS_MOVE)
            val target = storage.directory(destination)
            FileOperations().copy(storage.source(file.source(root)), target, TransferOptions(move = true))
            assertEquals(1, provider.moves)
            assertEquals(0, provider.opens)
            assertTrue(provider.children(folder.id).any { it.name == "moved.txt" })

            val conflicting = provider.add("root", "moved.txt", flags = Document.FLAG_SUPPORTS_MOVE)
            val conflict = runCatching { FileOperations().copy(storage.source(conflicting.source(root)), target, TransferOptions(move = true)) }
            assertTrue(conflict.exceptionOrNull() is FileAlreadyExistsException)
            assertEquals(1, provider.moves)
            assertEquals(0, provider.opens)

            val copy = provider.add("root", "fallback.txt", flags = Document.FLAG_SUPPORTS_DELETE)
            copy.file.writeText("fallback")
            FileOperations().copy(storage.source(copy.source(root)), target, TransferOptions(move = true))
            assertEquals(1, provider.moves)
            assertFalse(provider.children("root").any { it.name == "fallback.txt" })
            assertEquals("fallback", provider.byName(folder.id, "fallback.txt").file.readText())
        }
    }

    @Test
    fun ambiguousMoveIsNeverRetriedByCopying() = runBlocking {
        withProvider { provider, storage ->
            val folder = provider.add("root", "target", Document.MIME_TYPE_DIR)
            val destination = root.copy(folders = listOf(SafFolder(folder.id, folder.name)))
            val file = provider.add("root", "old.txt")
            provider.failAfterMove = true
            val result = runCatching {
                FileOperations().copy(storage.source(file.source(root)), storage.directory(destination), TransferOptions(move = true))
            }
            assertTrue(result.exceptionOrNull() is IOException)
            assertEquals(1, provider.moves)
            assertEquals(0, provider.opens)
            assertEquals("old.txt", provider.children(folder.id).single().name)
        }
    }

    @Test
    fun ambiguousRenameIsNeverRetriedByCopying() = runBlocking {
        withProvider { provider, storage ->
            val file = provider.add("root", "old.txt")
            provider.failAfterRename = true
            val result = runCatching { storage.rename(file.source(root), "new.txt") }
            assertTrue(result.exceptionOrNull() is IOException)
            assertEquals(1, provider.renames)
            assertEquals(0, provider.opens)
            assertEquals("new.txt", provider.children("root").single().name)
        }
    }

    @Test
    fun copyingManySmallFilesReusesListingsAndKeepsNameConflicts() = runBlocking {
        withProvider { provider, storage ->
            val folder = provider.add("root", "target", Document.MIME_TYPE_DIR)
            val destination = root.copy(folders = listOf(SafFolder(folder.id, folder.name)))
            val files = List(120) { provider.add("root", "file-$it.txt").source(root) }
            val listings = SafTransferListings()
            for (file in files) {
                FileOperations().copy(storage.source(file, safListings = listings),
                    storage.copyDestination(destination, null, listings))
            }
            assertEquals(1, provider.listings["root"])
            assertEquals(1, provider.listings[folder.id])
            assertEquals(120, provider.children(folder.id).size)
            val conflict = runCatching {
                storage.copyDestination(destination, null, listings).create(files.first().item.name, false)
            }
            assertTrue(conflict.exceptionOrNull() is FileAlreadyExistsException)
            assertEquals(120, provider.children(folder.id).size)
        }
    }

    private suspend fun withProvider(test: suspend (TestProvider, OperationStorage) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "saf-storage-").toFile()
        try {
            val provider = TestProvider(directory)
            provider.attachInfo(context, ProviderInfo().apply {
                authority = tree.authority
                packageName = context.packageName
                applicationInfo = context.applicationInfo
                exported = true
                grantUriPermissions = true
                readPermission = "android.permission.MANAGE_DOCUMENTS"
                writePermission = readPermission
            })
            val wrapped = object : ContextWrapper(context) {
                private val resolver = ContentResolver.wrap(provider)
                override fun getContentResolver() = resolver
                override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
                    if (uri.authority == tree.authority) PackageManager.PERMISSION_GRANTED
                    else super.checkUriPermission(uri, pid, uid, modeFlags)
            }
            test(provider, OperationStorage(wrapped))
        } finally {
            directory.deleteRecursively()
        }
    }

    private data class Entry(
        val id: String, val parent: String?, val name: String, val mime: String, val flags: Int, val file: File
    ) {
        fun source(location: BrowserLocation.Saf) = OperationSource(
            location, FileItem(DocumentResource(
                DocumentsContract.buildDocumentUriUsingTree(Uri.parse(location.treeUri), id).toString(),
                name, mime == Document.MIME_TYPE_DIR, mime, null, null, id
            ))
        )
    }

    private class TestProvider(private val directory: File) : DocumentsProvider() {
        private val entries = linkedMapOf("root" to Entry("root", null, "root", Document.MIME_TYPE_DIR, 0, directory))
        private var nextId = 0
        val listings = mutableMapOf<String, Int>()
        var opens = 0
        var moves = 0
        var renames = 0
        var failAfterRename = false
        var failAfterMove = false

        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: emptyArray())
        private fun entry(id: String) = entries[id] ?: throw FileNotFoundException(id)

        fun children(parent: String) = entries.values.filter { it.parent == parent }
        fun byName(parent: String, name: String) = children(parent).single { it.name == name }
        fun add(parent: String, name: String, mime: String = "text/plain",
            flags: Int = Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_MOVE
        ): Entry {
            val id = "item-${nextId++}"
            val file = File(directory, id).apply { createNewFile() }
            return Entry(id, parent, name, mime, flags, file).also { entries[id] = it }
        }

        private fun cursor(projection: Array<out String>?, rows: List<Entry>): MatrixCursor {
            val columns = projection?.toList()?.toTypedArray() ?: arrayOf(Document.COLUMN_DOCUMENT_ID)
            return MatrixCursor(columns).apply {
                for (row in rows) addRow(columns.map { column ->
                    when (column) {
                        Document.COLUMN_DOCUMENT_ID -> row.id
                        Document.COLUMN_DISPLAY_NAME -> row.name
                        Document.COLUMN_MIME_TYPE -> row.mime
                        Document.COLUMN_SIZE -> if (row.mime == Document.MIME_TYPE_DIR) null else row.file.length()
                        Document.COLUMN_FLAGS -> row.flags or if (row.mime == Document.MIME_TYPE_DIR)
                            Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
                        else -> null
                    }
                })
            }
        }

        override fun queryDocument(documentId: String, projection: Array<out String>?) =
            cursor(projection, listOf(entry(documentId)))

        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): MatrixCursor {
            listings[parentDocumentId] = (listings[parentDocumentId] ?: 0) + 1
            return cursor(projection, children(parentDocumentId))
        }

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
            generateSequence(entries[documentId]?.parent) { entries[it]?.parent }.any { it == parentDocumentId }

        override fun findDocumentPath(parentDocumentId: String?, childDocumentId: String): DocumentsContract.Path {
            val path = generateSequence(entry(childDocumentId)) { it.parent?.let(::entry) }
                .map { it.id }.toList().asReversed()
            return DocumentsContract.Path(null, path.dropWhile { parentDocumentId != null && it != parentDocumentId })
        }

        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String =
            add(parentDocumentId, displayName, mimeType).id

        override fun deleteDocument(documentId: String) {
            entries.remove(documentId)?.file?.delete()
        }

        override fun renameDocument(documentId: String, displayName: String): String {
            renames++
            val old = entry(documentId)
            val id = "item-${nextId++}"
            entries.remove(documentId)
            entries[id] = old.copy(id = id, name = displayName)
            for (child in children(documentId)) entries[child.id] = child.copy(parent = id)
            if (failAfterRename) throw FileNotFoundException("synthetic acknowledgement failure")
            return id
        }

        override fun moveDocument(sourceDocumentId: String, sourceParentDocumentId: String, targetParentDocumentId: String): String {
            moves++
            val old = entry(sourceDocumentId)
            check(old.parent == sourceParentDocumentId)
            entries[sourceDocumentId] = old.copy(parent = targetParentDocumentId)
            if (failAfterMove) throw FileNotFoundException("synthetic acknowledgement failure")
            return sourceDocumentId
        }

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            opens++
            return ParcelFileDescriptor.open(entry(documentId).file, ParcelFileDescriptor.parseMode(mode))
        }
    }
}
