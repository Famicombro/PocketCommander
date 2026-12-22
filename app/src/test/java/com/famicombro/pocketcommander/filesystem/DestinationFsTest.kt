package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException

class DestinationFsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyConfirmedFat32HasTheLimit() {
        val fat = DestinationFs.classify("vfat", 65525L)
        assertEquals(DestinationFs.FAT32, fat)
        fat.checkSize(4_294_967_295L)
        fat.checkSize(null)
        assertThrows(IOException::class.java) { fat.checkSize(4_294_967_296L) }
        for (fs in listOf(DestinationFs.classify("exfat"), DestinationFs.classify("vfat", 65524L),
            DestinationFs.classify("vfat"), DestinationFs.classify("fuse"), DestinationFs.classify(null))) {
            fs.checkSize(4_294_967_296L)
        }
    }

    @Test fun mountMustMatchExactlyAndUnambiguously() {
        val line = "1 0 8:1 / /storage/test rw - exfat /dev/block/test rw"
        assertEquals("exfat", mountedType(sequenceOf(line), "/storage/test"))
        assertNull(mountedType(sequenceOf(line), "/storage/tes"))
        assertNull(mountedType(sequenceOf(line, line.replace("exfat", "vfat")), "/storage/test"))
    }

    @Test fun fatNamesAreValidatedWithoutRewriting() {
        for (fs in listOf(DestinationFs.FAT32, DestinationFs.EXFAT)) {
            fs.checkName("a".repeat(255))
            fs.checkName("Игра 01.iso")
            for (name in listOf("a".repeat(256), "file.", "file ", "a\u0001b") +
                "\"*/:<>?\\|".map { "a${it}b" }) {
                assertThrows(IOException::class.java) { fs.checkName(name) }
            }
        }
        DestinationFs.UNKNOWN.checkName("a:b")
    }

    @Test fun checksEachLeafBeforeCreatingTheFolder() = runBlocking {
        val root = folder.root.toPath().toRealPath()
        val source = LocalOperationNode(root, Files.createDirectory(root.resolve("source")))
        val target = LocalOperationNode(root, Files.createDirectory(root.resolve("target")),
            probe = lazyOf(DestinationFs.FAT32))
        val child = source.create("leaf", false)
        val large = object : OperationNode by child { override val size = FAT32_FILE_LIMIT + 1 }
        val tree = object : OperationNode by source {
            override fun children() = listOf(large)
        }
        val failure = runCatching { FileOperations().copy(tree, target) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertNull(target.namedChild("source"))
        assertNotNull(source.namedChild("leaf"))
    }

    @Test fun folderTotalMayExceedFat32Limit() = runBlocking {
        val root = folder.root.toPath().toRealPath()
        val source = LocalOperationNode(root, Files.createDirectory(root.resolve("source")))
        val target = LocalOperationNode(root, Files.createDirectory(root.resolve("target")))
        val leaves = listOf("first", "second").map { name ->
            object : OperationNode by source.create(name, false) {
                override val size = 2_147_483_648L
            }
        }
        val tree = object : OperationNode by source {
            override fun children() = leaves
        }
        // Stop after preflight. There is no need to allocate or write 4 GiB.
        var reachedCreate = false
        val destination = object : OperationNode by target {
            override val destinationFs = DestinationFs.FAT32
            override fun create(name: String, directory: Boolean): OperationNode {
                reachedCreate = directory && name == "source"
                throw IOException()
            }
        }
        val failure = runCatching { FileOperations().copy(tree, destination) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(reachedCreate)
    }

    @Test fun caseConflictUsesSkipAndKeepBothWithoutOverwrite() = runBlocking {
        val root = folder.root.toPath().toRealPath()
        val source = LocalOperationNode(root, Files.writeString(root.resolve("game.iso"), "new"))
        val target = LocalOperationNode(root, Files.createDirectory(root.resolve("target")))
        val existing = Files.writeString(target.path.resolve("Game.iso"), "old")
        val index = SafChildIndex(mapOf("original" to "Game.iso"))
        assertFalse(index.containsName("game.iso", DestinationFs.UNKNOWN))
        assertTrue(index.containsName("game.iso", DestinationFs.EXFAT))
        val insensitive = object : OperationNode by target {
            override val destinationFs = DestinationFs.FAT32
            override fun create(name: String, directory: Boolean): OperationNode {
                if (index.containsName(name, destinationFs)) throw FileAlreadyExistsException(name)
                return target.create(name, directory)
            }
            override fun namedChild(name: String) = target.children().singleOrNull { it.name.equals(name, true) }
        }
        var prompts = 0
        for (choice in listOf(ConflictChoice.SKIP, ConflictChoice.KEEP_BOTH)) {
            FileOperations().copy(source, insensitive, onConflict = { prompts++; choice })
            assertEquals("old", Files.readString(existing))
        }
        assertEquals(2, prompts)
        assertEquals("new", Files.readString(target.path.resolve("game (1).iso")))
    }
}
