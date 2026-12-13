package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.ui.BrowserLocation
import com.famicombro.pocketcommander.ui.zipWritableLocation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.file.Files

class AdbStorageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun permissionsAndModeGateTheSession() {
        assertEquals(AdbStatus.MISSING, adbStatus(false, false, -1, -1, false, false, false))
        assertEquals(AdbStatus.STOPPED, adbStatus(true, false, 2000, 13, true, false, true))
        assertEquals(AdbStatus.ROOT, adbStatus(true, true, 0, 13, true, false, false))
        assertEquals(AdbStatus.READY, adbStatus(true, true, 0, 13, true, false, true))
        assertEquals(AdbStatus.DENIED, adbStatus(true, true, 0, 13, false, true, true))
        assertEquals(AdbStatus.UNSUPPORTED, adbStatus(true, true, 2000, 12, true, false, false))
        assertEquals(AdbStatus.NEED_PERMISSION, adbStatus(true, true, 2000, 13, false, false, false))
        assertEquals(AdbStatus.DENIED, adbStatus(true, true, 2000, 13, false, true, true))
        assertEquals(AdbStatus.AVAILABLE, adbStatus(true, true, 2000, 13, true, false, false))
        assertEquals(AdbStatus.READY, adbStatus(true, true, 2000, 13, true, false, true))
    }

    @Test fun onlyTwoRootsAndSingleComponentsAreAccepted() {
        for (invalid in listOf(emptyList(), listOf("private"), listOf("data", ".."),
            listOf("data", "/absolute"), listOf("obb", "one/two"), listOf("obb", ""))) {
            assertTrue(runCatching { validateAdbPath(invalid) }.isFailure)
        }
        validateAdbPath(listOf("data", "save (1)"))
        val nested = BrowserLocation.Adb(listOf("obb", "sample"))
        assertNull(nested.zipWritableLocation())
        assertEquals(BrowserLocation.Adb(listOf("obb")), nested.parent())
        assertEquals(BrowserLocation.Home, nested.parent()?.parent())
    }

    private class Reader(private val filename: String = "slot") : AdbReader {
        var connected = true
        var truncated = false
        override fun checkSession() {
            if (!connected) throw SecurityException()
        }
        override fun list(parts: List<String>, device: Long, inode: Long): InputStream {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use {
                val dir = parts.size == 1
                it.writeBoolean(true)
                it.writeUTF(if (dir) "game" else filename)
                it.writeBoolean(dir)
                it.writeLong(4)
                it.writeLong(0)
                it.writeLong(1)
                it.writeLong(parts.size.toLong())
                if (!truncated) it.writeBoolean(false)
            }
            return bytes.toByteArray().inputStream()
        }
        override fun read(parts: List<String>, device: Long, inode: Long): InputStream {
            assertEquals(listOf("data", "game", "slot"), parts)
            return "save".byteInputStream()
        }
    }

    @Test fun privilegedListingPreservesTheDirectoryEntry() {
        for (mode in ReadMode.entries) {
            for (name in listOf("sample.PcE", "sample.pce · additional text")) {
                val directory = AdbNode.directory(listOf("data", "sample"), Reader(name), mode)
                assertEquals(name, directory.children().single().name)
            }
        }
    }

    @Test fun readOnlyTreeSupportsPropertiesAndVerifiedExport() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val target = LocalOperationNode(root, root, volumeId = "primary")
        val source = AdbNode.directory(listOf("data"), Reader()).children().single()
        val engine = FileOperations()
        assertEquals(4L, engine.properties(listOf(source)).size)
        assertThrows(SecurityException::class.java) { source.deleteEmpty() }
        assertThrows(SecurityException::class.java) { source.create("other", false) }
        assertThrows(SecurityException::class.java) { source.children().single().openWrite() }
        assertTrue(runCatching { engine.copy(source, target, move = true) }.isFailure)
        assertTrue(target.children().isEmpty())
        engine.copy(source, target, move = false)
        assertEquals("save", Files.readString(root.resolve("game/slot")))
    }

    @Test fun lostConnectionRollsBackNewFilesAndTruncatedListIsNotEmpty() = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val reader = Reader()
        val folder = AdbNode.directory(listOf("data"), reader)
        reader.truncated = true
        assertThrows(EOFException::class.java) { folder.children() }
        reader.truncated = false
        val source = folder.children().single()
        val target = LocalOperationNode(root, root, volumeId = "primary")
        val failure = runCatching {
            FileOperations().copy(source, target, move = false) { reader.connected = false }
        }
        assertTrue(failure.isFailure)
        assertTrue(target.children().isEmpty())
    }

    @Test fun bothRootModesRejectMutationsAndVerifyCopies() = runBlocking {
        for (mode in listOf(ReadMode.SU, ReadMode.SHIZUKU_ROOT)) {
            val root = temporary.newFolder().toPath().toRealPath()
            val reader = Reader()
            val source = AdbNode.directory(listOf("data"), reader, mode).children().single()
            val target = LocalOperationNode(root, root, volumeId = "primary")
            val engine = FileOperations()
            assertEquals(4L, engine.properties(listOf(source)).size)
            for (ability in Ability.entries - Ability.LIST) assertFalse(source.capabilities()!!.allows(ability))
            assertTrue(runCatching { engine.delete(source) }.exceptionOrNull() is SecurityException)
            assertTrue(runCatching { engine.copy(source, target, true, targetName = "new") }.isFailure)
            assertTrue(runCatching { engine.copy(target, source, false) }.isFailure)
            assertThrows(SecurityException::class.java) { source.create("new", true) }
            assertThrows(SecurityException::class.java) { source.openWrite() }
            assertThrows(SecurityException::class.java) { source.checkDeletion() }
            assertThrows(SecurityException::class.java) { source.deleteEmpty() }
            engine.copy(source, target, false)
            val saved = root.resolve("game/slot")
            assertEquals("save", Files.readString(saved))
            Files.writeString(saved, "keep")
            val file = source.children().single()
            assertTrue(runCatching {
                engine.copy(file, target.children().single(), false, onConflict = {
                    assertFalse(it.canReplace)
                    ConflictChoice.REPLACE
                })
            }.isFailure)
            assertEquals("keep", Files.readString(saved))
            assertEquals("save", file.openRead().use { it.readBytes().decodeToString() })
            val empty = temporary.newFolder().toPath().toRealPath()
            assertTrue(runCatching {
                engine.copy(source, LocalOperationNode(empty, empty, volumeId = "primary"), false) {
                    reader.connected = false
                }
            }.isFailure)
            assertEquals(0L, Files.list(empty).use { it.count() })
        }
    }
}
