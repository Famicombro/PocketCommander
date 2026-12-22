package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.filesystem.DestinationFs
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class BatchRenameTest {
    private val files = listOf(RenameInput("Mario.nes"), RenameInput("Zelda.NES"))
    private val dir = RenameDirectory(files.map { it.name }, DestinationFs.UNKNOWN, direct = true)

    @Test fun masksAndFrozenOrder() = runBlocking {
        suspend fun names(mask: String) = dir.plan(files, RenameRules(mask)).rows.map { it.new }
        assertEquals(listOf("Mario.nes", "Zelda.NES"), names("[N]"))
        assertEquals(listOf("screenshot 1.nes", "screenshot 2.NES"), names("screenshot [C]"))
        assertEquals("screenshot_001.nes", names("screenshot_[C:3]").first())
        assertEquals("NES_Mario.nes", names("NES_[N]").first())
        assertEquals("Mario_backup.nes", names("[N]_backup").first())
        assertEquals("001_Mario.nes", names("[C:3]_[N]").first())
        val rules = RenameRules("[C:4]-[N]", "7", "3")
        assertEquals(listOf("0007-Zelda.NES", "0010-Mario.nes"), dir.plan(files.reversed(), rules).rows.map { it.new })
    }

    @Test fun extensionsAndLiteralReplacement() = runBlocking {
        val inputs = listOf(RenameInput("d.v1", true), RenameInput(".config"), RenameInput("plain"),
            RenameInput("a.b.zip"), RenameInput("x.txt.txt"))
        assertEquals(listOf("d.v1_", ".config_", "plain_", "a.b_.zip", "x.txt_.txt"),
            dir.plan(inputs, RenameRules("[N]_")).rows.map { it.new })
        assertEquals("x.txt.txt", dir.plan(inputs, RenameRules()).rows.last().new)
        assertEquals("X.TXT.txt", dir.plan(inputs, RenameRules(casing = 2)).rows.last().new)
        assertEquals("plain", dir.plan(inputs, RenameRules("[N].[E]", keep = false)).rows[2].new)
        for (keep in listOf(true, false)) assertEquals("Mario.nes",
            dir.plan(files, RenameRules("[N].[E]", keep = keep)).rows.first().new)
        assertEquals("MARIO.nes", dir.plan(files, RenameRules(casing = 2)).rows.first().new)
        val changed = RenameRules("A.[N]", find = "A.", replacement = "Game_", casing = 1)
        assertEquals("game_zelda.NES", dir.plan(files, changed).rows.last().new)
        assertEquals("Zelda", dir.plan(files, RenameRules(keep = false)).rows.last().new)
    }

    @Test fun invalidCountersPathsAndMasks() = runBlocking {
        for (mask in listOf("", "[C:0]", "[C:19]", "[X]", "[N", "../[N]", ".", "..")) {
            assertFalse(dir.plan(files, RenameRules(mask, keep = false)).valid)
        }
        assertFalse(dir.plan(files, RenameRules("[C]", step = "0")).valid)
        assertFalse(dir.plan(files, RenameRules("[C]", start = Long.MAX_VALUE.toString())).valid)
        assertFalse(dir.plan(files, RenameRules(find = "Mario")).valid)
    }

    @Test fun conflictsCyclesAndCaseOnly() = runBlocking {
        assertTrue(dir.plan(files, RenameRules("same")).rows.all { it.error != null })
        assertFalse(dir.plan(files, RenameRules("Zelda")).valid)
        val swap = listOf(RenameInput("2"), RenameInput("1"))
        assertTrue(RenameDirectory(listOf("1", "2"), DestinationFs.UNKNOWN).plan(swap, RenameRules("[C]"))
            .rows.all { it.error != null })
        assertTrue(dir.plan(files, RenameRules(casing = 1)).valid)
        assertFalse(RenameDirectory(files.map { it.name }, DestinationFs.UNKNOWN)
            .plan(files, RenameRules(casing = 1)).valid)
        assertFalse(RenameDirectory(listOf("Mario.nes", "MARIO.NES"), DestinationFs.UNKNOWN, true)
            .plan(files, RenameRules(casing = 2)).valid)
    }

    @Test fun fatNamesAndExternalCollisions() = runBlocking {
        for (fs in listOf(DestinationFs.FAT32, DestinationFs.EXFAT)) {
            val volume = RenameDirectory(listOf("GAME1.nes"), fs)
            assertFalse(volume.plan(files, RenameRules("game[C]")).valid)
            assertFalse(volume.plan(files, RenameRules("x?[C]")).valid)
            assertFalse(volume.plan(files, RenameRules("[C].", keep = false)).valid)
        }
    }

    @Test fun partialFailureStopsWithoutReplacingOrRollingBack() = runBlocking {
        val root = Files.createTempDirectory("batch-test")
        try {
            files.forEach { Files.write(root.resolve(it.name), it.name.toByteArray()) }
            val plan = dir.plan(files, RenameRules("[C]"))
            Files.write(root.resolve("2.NES"), byteArrayOf(123))
            val failure = runCatching { plan.execute { i, name -> Files.move(root.resolve(files[i].name), root.resolve(name)) } }
            assertTrue(failure.exceptionOrNull() is IOException)
            assertTrue(Files.exists(root.resolve("1.nes")))
            assertTrue(Files.exists(root.resolve("Zelda.NES")))
            assertArrayEquals(byteArrayOf(123), Files.readAllBytes(root.resolve("2.NES")))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun cancellationStopsBetweenItems() = runBlocking {
        val plan = dir.plan(files, RenameRules("[C]"))
        var count = 0
        val job = launch { plan.execute { _, _ -> count++; cancel() } }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, count)
    }
}
