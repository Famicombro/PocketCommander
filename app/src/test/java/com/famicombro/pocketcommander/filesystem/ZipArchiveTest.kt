package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private val engine = FileOperations()

    @Test
    fun browsesAndExtractsTheSameCyrillicPathsInUtf8AndCp866() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val path = "Папка/Вложенная/Файл.txt"
        val segments = path.split('/')
        for ((index, charset) in listOf(Charsets.UTF_8, Charset.forName("IBM866")).withIndex()) {
            val archive = root.resolve("archive-$index.zip")
            ZipOutputStream(Files.newOutputStream(archive), charset).use { output ->
                output.putNextEntry(ZipEntry(path))
                output.write("payload".toByteArray())
                output.closeEntry()
            }

            val browsed = ZipArchive.read(archive.toFile()) { tree, _ -> tree.at(segments).path }
            assertEquals(segments, browsed)

            val destination = Files.createDirectory(root.resolve("output-$index"))
            ZipArchive.withPrivateSnapshot(root.toFile(), { Files.newInputStream(archive) }) { tree, node ->
                assertEquals(browsed, tree.at(segments).path)
                val entry = tree.children.getValue(segments.first())
                engine.copy(node(entry, segments.first()), LocalOperationNode(root, destination), move = false)
            }
            assertEquals("payload", Files.readString(destination.resolve(path)))
        }
    }

    @Test
    fun legacyFallbackStillHonorsTheUtf8FlagForEachEntry() = runBlocking {
        val archive = temporary.newFile("mixed.zip")
        val placeholder = "0000.txt"
        ZipOutputStream(archive.outputStream(), Charsets.UTF_8).use { output ->
            for (name in listOf(placeholder, "Юникод.txt")) {
                output.putNextEntry(ZipEntry(name))
                output.closeEntry()
            }
        }
        val bytes = archive.readBytes()
        val legacyName = "тест.txt"
        val encoded = legacyName.toByteArray(Charset.forName("IBM866"))
        assertEquals(placeholder.length, encoded.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val local = bytes.indices.first { it <= bytes.size - 4 && buffer.getInt(it) == 0x04034b50 }
        val central = bytes.indices.first { it <= bytes.size - 4 && buffer.getInt(it) == 0x02014b50 }
        encoded.copyInto(bytes, local + 30)
        encoded.copyInto(bytes, central + 46)
        buffer.putShort(local + 6, (buffer.getShort(local + 6).toInt() and 0x0800.inv()).toShort())
        buffer.putShort(central + 8, (buffer.getShort(central + 8).toInt() and 0x0800.inv()).toShort())
        archive.writeBytes(bytes)
        ZipArchive.read(archive) { tree, _ ->
            assertEquals(setOf(legacyName, "Юникод.txt"), tree.children.keys)
        }

        // If the same bytes explicitly claim UTF-8, they remain invalid under the fallback.
        buffer.putShort(local + 6, (buffer.getShort(local + 6).toInt() or 0x0800).toShort())
        buffer.putShort(central + 8, (buffer.getShort(central + 8).toInt() or 0x0800).toShort())
        archive.writeBytes(bytes)
        val error = runCatching { ZipArchive.read(archive) { _, _ -> fail("Invalid UTF-8 accepted") } }.exceptionOrNull()
        assertTrue(error is IOException)
    }

    @Test
    fun legacyZipStillRejectsTraversal() = runBlocking {
        val archive = temporary.newFile("unsafe.zip")
        ZipOutputStream(archive.outputStream(), Charset.forName("IBM866")).use { output ->
            output.putNextEntry(ZipEntry("../Файл.txt"))
            output.closeEntry()
        }
        val error = runCatching { ZipArchive.read(archive) { _, _ -> fail("Unsafe ZIP accepted") } }.exceptionOrNull()
        assertEquals(appText(Msg.pc_unsafe_zip_path), error?.message)
    }

    @Test
    fun privateZipDecompressesEachFileOnceAndOrdinaryZipRechecksItsSource() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.createDirectory(root.resolve("source"))
        Files.writeString(root.resolve("source/one.txt"), "hello")
        Files.writeString(root.resolve("source/two.txt"), "world")
        val cache = Files.createDirectory(root.resolve("cache"))
        Files.createDirectory(root.resolve("private-out"))
        Files.createDirectory(root.resolve("ordinary-out"))
        val archive = pack(root, "source")
        var sourceReads = 0
        var verified = 0
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) = Unit
            override fun bytesProcessed(count: Long) = Unit
            override fun fileProcessed() { verified++ }
            override fun sourceReadStarted() { sourceReads++ }
        }
        ZipArchive.withPrivateSnapshot(cache.toFile(), { Files.newInputStream(archive) }) { index, node ->
            val source = node(index.at(listOf("source")), "source")
            assertTrue(source.hasImmutableZipSnapshot())
            engine.copy(source, local(root, "private-out"), move = false, observer = observer)
        }
        assertEquals(2, sourceReads)
        assertEquals(2, verified)
        assertEquals("hello", Files.readString(root.resolve("private-out/source/one.txt")))
        assertEquals("world", Files.readString(root.resolve("private-out/source/two.txt")))
        assertEquals(0L, Files.list(cache).use { it.count() })

        sourceReads = 0
        verified = 0
        ZipArchive.read(archive.toFile()) { index, node ->
            val source = node(index.at(listOf("source")), "source")
            assertFalse(source.hasImmutableZipSnapshot())
            engine.copy(source, local(root, "ordinary-out"), move = false, observer = observer,
                verifyZipDestination = false)
        }
        assertEquals(4, sourceReads)
        assertEquals(2, verified)
    }

    @Test
    fun privateZipKeepsOriginalWhenReplacementCannotBeVerified() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.writeString(root.resolve("note.txt"), "new text")
        val out = Files.createDirectory(root.resolve("out"))
        val existing = Files.writeString(out.resolve("note.txt"), "original")
        val archive = pack(root, "note.txt")
        val observer = object : OperationObserver {
            override fun fileStarted(name: String) = Unit
            override fun bytesProcessed(count: Long) = Unit
            override fun fileProcessed() = fail("Corrupt output must fail verification")
            override fun verificationStarted() {
                val prepared = Files.list(out).use { entries ->
                    entries.filter { it.fileName.toString().startsWith(".pocket-commander-") }.findFirst().orElseThrow()
                }
                Files.writeString(prepared, "BAD text")
            }
        }
        val error = runCatching {
            ZipArchive.withPrivateSnapshot(root.toFile(), { Files.newInputStream(archive) }) { index, node ->
                engine.copy(node(index.at(listOf("note.txt")), "note.txt"), local(root, "out"), move = false,
                    onConflict = { assertTrue(it.canReplace); ConflictChoice.REPLACE }, observer = observer,
                    verifyZipDestination = false)
            }
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(error?.message.orEmpty().contains(appText(Msg.pc_file_content_verification_failed)))
        assertEquals("original", Files.readString(existing))
        assertEquals(1L, Files.list(out).use { it.count() })
    }

    @Test
    fun cancellationKeepsCompletedFilesAndRemovesUnfinishedFilesAndCacheInBothModes() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val archive = root.resolve("archive.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            for (name in listOf("first.txt", "second.txt")) {
                zip.putNextEntry(ZipEntry("folder/$name"))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
        for (verify in listOf(false, true)) {
            val out = Files.createDirectory(root.resolve("out-$verify"))
            val cache = Files.createDirectory(root.resolve("cache-$verify"))
            val phases = mutableListOf<String>()
            val job = launch {
                val operation = currentCoroutineContext().job
                val observer = object : OperationObserver {
                    var current = ""
                    override fun fileStarted(name: String) {
                        current = name
                        if (name == "second.txt" && !verify) operation.cancel()
                    }
                    override fun bytesProcessed(count: Long) = Unit
                    override fun fileProcessed() = Unit
                    override fun bytesVerified(count: Long) {
                        if (current == "second.txt") operation.cancel()
                    }
                    override fun cleanupStarted() { phases.add("destination") }
                }
                ZipArchive.withPrivateSnapshot(cache.toFile(), { Files.newInputStream(archive) },
                    onCleanup = { phases.add("cache") }) { index, node ->
                    engine.copy(node(index.at(listOf("folder")), "folder"), LocalOperationNode(root, out),
                        move = false, observer = observer, verifyZipDestination = verify, keepCompletedOnCancel = true)
                }
            }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(listOf("destination", "cache"), phases)
            assertEquals("first.txt", Files.readString(out.resolve("folder/first.txt")))
            assertFalse(Files.exists(out.resolve("folder/second.txt")))
            assertEquals(0L, Files.list(cache).use { it.count() })
        }
        assertTrue(Files.exists(archive))
    }

    @Test
    fun cancelTenThousandEntryArchiveDuringLargeWriteKeepsVerifiedPrefix() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val archive = root.resolve("archive.zip")
        val out = Files.createDirectory(root.resolve("out"))
        val cache = Files.createDirectory(root.resolve("cache"))
        val large = ByteArray(1024 * 1024) { 0x5a }
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            repeat(10_000) { index ->
                zip.putNextEntry(ZipEntry("folder/$index.bin"))
                if (index == 1_000) zip.write(large) else zip.write(42)
                zip.closeEntry()
            }
        }
        var verified = 0
        var cleanupTotal = 0
        var cleanupDone = 0
        var saved = 0
        val job = launch {
            val operation = currentCoroutineContext().job
            val observer = object : OperationObserver {
                var name = ""
                override fun fileStarted(name: String) { this.name = name }
                override fun bytesProcessed(count: Long) {
                    if (name == "1000.bin") operation.cancel()
                }
                override fun fileProcessed() { verified++ }
                override fun cleanupStarted(objects: Int) { cleanupTotal = objects }
                override fun cleanupStep() { cleanupDone++ }
                override fun filesKeptOnCancel(count: Int) { saved += count }
            }
            ZipArchive.withPrivateSnapshot(cache.toFile(), { Files.newInputStream(archive) }) { index, node ->
                engine.copy(node(index.at(listOf("folder")), "folder"), LocalOperationNode(root, out),
                    move = false, observer = observer, keepCompletedOnCancel = true)
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1_000, verified)
        assertEquals(verified, saved)
        assertEquals(1, cleanupTotal)
        assertEquals(cleanupTotal, cleanupDone)
        assertEquals(1_000L, Files.list(out.resolve("folder")).use { it.count() })
        assertFalse(Files.exists(out.resolve("folder/1000.bin")))
        assertFalse(Files.exists(out.resolve("folder/1001.bin")))
        assertEquals(0L, Files.list(cache).use { it.count() })
    }

    @Test
    fun optionalVerificationSkipsOnlyDestinationRereadOfPrivateZip() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.writeString(root.resolve("note.txt"), "payload")
        val archive = pack(root, "note.txt")
        for (verify in listOf(true, false)) {
            val name = "out-$verify"
            Files.createDirectory(root.resolve(name))
            var reads = 0
            var verified = 0L
            val observer = object : OperationObserver {
                override fun fileStarted(name: String) = Unit
                override fun bytesProcessed(count: Long) = Unit
                override fun fileProcessed() = Unit
                override fun sourceReadStarted() { reads++ }
                override fun bytesVerified(count: Long) { verified += count }
            }
            ZipArchive.withPrivateSnapshot(root.toFile(), { Files.newInputStream(archive) }) { index, node ->
                engine.copy(node(index.at(listOf("note.txt")), "note.txt"), local(root, name), move = false,
                    observer = observer, verifyZipDestination = verify)
            }
            assertEquals(1, reads)
            assertEquals(if (verify) 7L else 0L, verified)
            assertEquals("payload", Files.readString(root.resolve("$name/note.txt")))
        }
    }

    @Test
    fun privateZipRemovesIncompleteOutputOnWriteError() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        Files.writeString(root.resolve("note.txt"), "payload")
        val out = Files.createDirectory(root.resolve("out"))
        val destination = local(root, "out")
        val failingDestination = object : OperationNode by destination {
            override fun create(name: String, directory: Boolean): OperationNode {
                val child = destination.create(name, directory)
                return object : OperationNode by child {
                    override fun openWrite(): OutputStream = object : OutputStream() {
                        override fun write(value: Int) { throw IOException("write failed") }
                    }
                }
            }
        }
        val archive = pack(root, "note.txt")
        val failure = runCatching {
            ZipArchive.withPrivateSnapshot(root.toFile(), { Files.newInputStream(archive) }) { index, node ->
                engine.copy(node(index.at(listOf("note.txt")), "note.txt"), failingDestination, move = false,
                    verifyZipDestination = false)
            }
        }.exceptionOrNull()
        assertEquals("write failed", failure?.message)
        assertEquals(0L, Files.list(out).use { it.count() })
        assertTrue(Files.exists(archive))
    }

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
            assertEquals(1L, saves.fileCount)
            assertEquals(4L, saves.totalBytes)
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
        ZipArchive.withPrivateSnapshot(root.toFile(), { Files.newInputStream(archive) }) { index, node ->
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
    fun truncatedArchiveAndIncorrectDeclaredSizeNeverPublishAFile() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val data = "payload".toByteArray()
        val archive = root.resolve("archive.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use { output ->
            val entry = ZipEntry(".hidden")
            entry.method = ZipEntry.STORED
            entry.size = data.size.toLong()
            entry.crc = CRC32().apply { update(data) }.value
            output.putNextEntry(entry)
            output.write(data)
            output.closeEntry()
        }
        val original = Files.readAllBytes(archive)
        val directory = java.nio.ByteBuffer.wrap(original.copyOf()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val index = (0..original.size - 46).first { directory.getInt(it) == 0x02014b50 }
        directory.putInt(index + 24, data.size - 1)
        val out = Files.createDirectory(root.resolve("out"))
        for (invalid in listOf(original.copyOf(original.size - 10), directory.array())) {
            val error = runCatching {
                ZipArchive.withPrivateSnapshot(root.toFile(), { invalid.inputStream() }) { tree, node ->
                    engine.copy(node(tree.at(listOf(".hidden")), ".hidden"), local(root, "out"), move = false,
                        verifyZipDestination = false)
                }
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals(0L, Files.list(out).use { it.count() })
        }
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
            ZipArchive.withPrivateSnapshot(root.toFile(), { Files.newInputStream(zip) }) { index, node ->
                engine.copy(node(index.at(listOf("note.txt")), "note.txt"), local(root, "out"), move = false,
                    verifyZipDestination = false)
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
