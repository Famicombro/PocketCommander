package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files

class TransferIntegrityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun shortMove() = transfer()
    @Test fun shortFolderMove() = transfer(folder = true)
    @Test fun shortReplacementMove() = transfer(replace = true)
    @Test fun shortReplacementCopy() = transfer(move = false, replace = true)
    @Test fun shortCopy() = transfer(move = false)
    @Test fun unknownSizeMove() = transfer(length = 60, known = false, truncate = false)
    @Test fun completeMove() = transfer(length = 100, truncate = false)
    @Test fun emptyMove() = transfer(length = 0, truncate = false)

    private fun transfer(
        move: Boolean = true, folder: Boolean = false, replace: Boolean = false,
        length: Int = 100, known: Boolean = true, truncate: Boolean = true
    ) = runBlocking {
        val root = temporary.root.toPath().toRealPath()
        val dest = Files.createDirectory(root.resolve("dest"))
        val parent = if (folder) Files.createDirectory(root.resolve("group")) else root
        val data = ByteArray(length) { it.toByte() }
        val original = Files.write(parent.resolve("item"), data)
        val old = byteArrayOf(42)
        val target = dest.resolve(root.relativize(original))
        if (replace) Files.write(target, old)
        var reads = 0
        var completed = 0
        var conflicts = 0
        // Delegate a real file but force the streaming path and the same early EOF on every open.
        val leaf = object : OperationNode by LocalOperationNode(root, original) {
            override val size = if (known) length.toLong() else null
            override fun propertyInfo() = PropertyInfo(false, size)
            override fun openRead() = data.inputStream(0, if (truncate) 60 else length).also { reads++ }
        }
        val source = if (!folder) leaf else object : OperationNode by LocalOperationNode(root, parent) {
            override fun children(): List<OperationNode> = listOf(leaf)
        }
        val failure = runCatching {
            FileOperations().copy(source, LocalOperationNode(root, dest), TransferOptions(move = move),
                onCompleted = { completed++ }, onConflict = {
                    assertTrue(it.canReplace)
                    conflicts++
                    ConflictChoice.REPLACE
                })
        }.exceptionOrNull()
        assertEquals(if (replace) 1 else 0, conflicts)
        if (known && truncate) {
            assertTrue(failure is IOException)
            assertEquals(appText(Msg.pc_copy_size_mismatch), failure?.message)
            assertEquals(0, completed)
            assertArrayEquals(data, Files.readAllBytes(original))
            if (replace) assertArrayEquals(old, Files.readAllBytes(target))
            assertEquals(if (replace) listOf("item") else emptyList<String>(), dest.toFile().list()!!.toList())
            assertEquals(1, reads)
        } else {
            assertNull(failure)
            assertEquals(1, completed)
            assertFalse(Files.exists(original))
            assertArrayEquals(data, Files.readAllBytes(target))
            assertEquals(2, reads)
        }
    }
}
