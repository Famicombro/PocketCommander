package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private val engine = FileOperations()

    @Test
    fun createsArchiveFromOneFile() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.writeString(root.resolve("note.txt"), "hello")
        val zip = pack(root, "note.txt")
        ZipArchive.verify(zip.toFile())
        ZipArchive.read(zip.toFile()) { index, node ->
            assertEquals(listOf("note.txt"), index.children.keys.toList())
            assertEquals("hello", node(index.at(listOf("note.txt")), "note.txt").openRead().bufferedReader().use { it.readText() })
        }
    }

    @Test
    fun createsAndBrowsesNestedAndEmptyFoldersAndExtractsAllOrSelected() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.createDirectories(root.resolve("Games/Save/Empty"))
        Files.writeString(root.resolve("Games/Save/state.bin"), "save")
        Files.writeString(root.resolve("README.txt"), "readme")
        Files.createDirectories(root.resolve("all"))
        Files.createDirectories(root.resolve("selected"))
        val zip = pack(root, "Games", "README.txt")
        ZipArchive.read(zip.toFile()) { index, node ->
            val saves = index.at(listOf("Games", "Save"))
            assertEquals(2L, index.fileCount)
            assertEquals(10L, index.totalBytes)
            assertTrue(saves.directory)
            assertTrue(saves.at(listOf("Empty")).directory)
            assertEquals("Games/Save/state.bin", saves.at(listOf("state.bin")).item().resource.id)
            index.children.forEach { (name, entry) -> engine.copy(node(entry, name), local(root, "all"), move = false) }
            engine.copy(node(saves, "Save"), local(root, "selected"), move = false)
        }
        assertEquals("readme", Files.readString(root.resolve("all/README.txt")))
        assertEquals("save", Files.readString(root.resolve("all/Games/Save/state.bin")))
        assertTrue(Files.isDirectory(root.resolve("selected/Save/Empty")))
        assertEquals("save", Files.readString(root.resolve("selected/Save/state.bin")))
        assertFalse(Files.exists(root.resolve("selected/README.txt")))
    }

    @Test
    fun mergesNestedFoldersAndResolvesFileConflictWithSequentialNumbering() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.createDirectories(root.resolve("Games/Save"))
        Files.writeString(root.resolve("Games/Save/state.bin"), "new")
        Files.writeString(root.resolve("Games/Save/unique.bin"), "unique")
        val target = Files.createDirectories(root.resolve("out/Games/Save"))
        Files.writeString(target.resolve("state.bin"), "original")
        Files.writeString(target.resolve("state (1).bin"), "reserved")
        val zip = pack(root, "Games")
        val conflicts = mutableListOf<TransferConflict>()
        ZipArchive.read(zip.toFile()) { index, node ->
            engine.copy(node(index.at(listOf("Games")), "Games"), local(root, "out"), move = false,
                onConflict = {
                    conflicts.add(it)
                    if (it.canMerge) ConflictChoice.MERGE else ConflictChoice.KEEP_BOTH
                })
        }
        assertEquals(listOf("Games", "state.bin"), conflicts.map { it.source.name })
        assertEquals(listOf("Games", "Save"), conflicts.last().sourceFolders)
        assertEquals("original", Files.readString(target.resolve("state.bin")))
        assertEquals("reserved", Files.readString(target.resolve("state (1).bin")))
        assertEquals("new", Files.readString(target.resolve("state (2).bin")))
        assertEquals("unique", Files.readString(target.resolve("unique.bin")))
    }

    @Test
    fun protectsOriginalArchiveFromReplacementAndPreservesItOnCancellation() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.createDirectory(root.resolve("source"))
        Files.write(source.resolve("package.zip"), ByteArray(150_000) { 12 })
        val archive = root.resolve("package.zip")
        Files.newOutputStream(archive).use { ZipArchive.write(it, listOf(local(root, "source/package.zip"))) {} }
        val original = Files.readAllBytes(archive)
        ZipArchive.read(archive.toFile()) { index, node ->
            val member = node(index.at(listOf("package.zip")), "package.zip")
            val directory = LocalOperationNode(root, root)
            engine.copy(member, directory, move = false,
                canReplaceTarget = { it.identity != archive },
                onConflict = {
                    assertFalse(it.canReplace)
                    ConflictChoice.SKIP
                })
            coroutineScope {
                val job = launch {
                    engine.copy(member, directory, move = false, onConflict = { ConflictChoice.KEEP_BOTH }) { cancel() }
                }
                job.join()
                assertTrue(job.isCancelled)
            }
        }
        assertArrayEquals(original, Files.readAllBytes(archive))
        assertFalse(Files.exists(root.resolve("package (1).zip")))
    }

    @Test
    fun rejectsUnsafePathsBeforeCopyingEvenValidEntries() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val out = Files.createDirectory(root.resolve("out"))
        for (invalid in listOf("../x", "/x", "dir/../x", "C:/x", "dir\\x", "dir//x")) {
            val zip = root.resolve("unsafe.zip")
            ZipOutputStream(Files.newOutputStream(zip)).use { output ->
                listOf("good", invalid).forEach {
                    output.putNextEntry(ZipEntry(it))
                    output.write(1)
                    output.closeEntry()
                }
            }
            assertTrue(runCatching {
                ZipArchive.read(zip.toFile()) { index, node ->
                    index.children.forEach { (name, entry) -> engine.copy(node(entry, name), local(root, "out"), move = false) }
                }
            }.exceptionOrNull() is IOException)
            assertTrue(Files.list(out).use { it.count() } == 0L)
            assertFalse(Files.exists(root.resolve("x")))
        }
    }

    @Test
    fun reportsReadAndWriteErrorsAndRejectsBadCrcBeforePublishingEntries() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val source = Files.writeString(root.resolve("note.txt"), "READ-ME-PAYLOAD")
        val deniedRead = object : OperationNode by local(root, "note.txt") {
            override fun openRead(): java.io.InputStream = throw IOException("read failed")
        }
        val deniedWrite = object : OutputStream() {
            override fun write(value: Int) { throw IOException("write failed") }
        }
        assertTrue(runCatching {
            ZipArchive.write(java.io.ByteArrayOutputStream(), listOf(deniedRead)) {}
        }.exceptionOrNull() is IOException)
        assertTrue(runCatching { ZipArchive.write(deniedWrite, listOf(local(root, "note.txt"))) {} }.exceptionOrNull() is IOException)

        val data = Files.readAllBytes(source)
        val zip = root.resolve("corrupt.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use { output ->
            val entry = ZipEntry("note.txt")
            entry.method = ZipEntry.STORED
            entry.size = data.size.toLong()
            entry.crc = CRC32().apply { update(data) }.value
            output.putNextEntry(entry)
            output.write(data)
            output.closeEntry()
        }
        val corrupt = Files.readAllBytes(zip)
        val payload = corrupt.indices.first { offset ->
            offset + data.size <= corrupt.size && data.indices.all { corrupt[offset + it] == data[it] }
        }
        corrupt[payload] = 0
        Files.write(zip, corrupt)
        Files.createDirectory(root.resolve("out"))
        assertTrue(runCatching {
            ZipArchive.read(zip.toFile()) { index, node ->
                engine.copy(node(index.at(listOf("note.txt")), "note.txt"), local(root, "out"), move = false)
            }
        }.exceptionOrNull() is IOException)
        assertFalse(Files.exists(root.resolve("out/note.txt")))
    }

    private fun local(root: Path, name: String) = LocalOperationNode(root, root.resolve(name))

    private suspend fun pack(root: Path, vararg names: String): Path {
        val file = root.resolve("archive.zip")
        Files.newOutputStream(file).use { ZipArchive.write(it, names.map { name -> local(root, name) }) {} }
        return file
    }
}
