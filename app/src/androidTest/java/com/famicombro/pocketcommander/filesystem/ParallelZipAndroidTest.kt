package com.famicombro.pocketcommander.filesystem

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ParallelZipAndroidTest {
    @Test fun insufficientSpaceStopsBeforeDecompression() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val secondary = context.getExternalFilesDirs(null).drop(1).firstOrNull { it != null }
        org.junit.Assume.assumeTrue(secondary != null)
        val destination = Files.createTempDirectory(requireNotNull(secondary).canonicalFile.toPath(), "zip-space-").toRealPath()
        val root = Files.createTempDirectory(context.cacheDir.canonicalFile.toPath(), "zip-space-").toRealPath()
        try {
            val free = destination.toFile().usableSpace
            org.junit.Assume.assumeTrue(free in 1..(1024L * 1024 * 1024))
            val archive = root.resolve("large.zip")
            val block = ByteArray(64 * 1024)
            val blocks = free / 2 / block.size + 16
            ZipOutputStream(Files.newOutputStream(archive)).use { output ->
                repeat(2) { index ->
                    output.putNextEntry(ZipEntry("$index.bin"))
                    repeat(blocks.toInt()) { output.write(block) }
                    output.closeEntry()
                }
            }
            val observer = object : OperationObserver {
                override fun fileStarted(name: String) { fail("Must reject before decompressing") }
                override fun bytesProcessed(count: Long) { fail("Must reject before writing") }
                override fun fileProcessed() {}
            }
            ZipArchive.withPrivateSnapshot(root.toFile(), { Files.newInputStream(archive) }) { index, node ->
                val entries = index.children.map { (name, entry) -> node(entry, name) }
                val error = runCatching {
                    FileOperations().copyDirectFiles(entries, LocalOperationNode(destination, destination, volumeId = "secondary"),
                        observer, TransferOptions(keepCompletedOnCancel = true, parallelZip = true)) {}
                }.exceptionOrNull()
                assertEquals(com.famicombro.pocketcommander.appText(com.famicombro.pocketcommander.R.string.pc_not_enough_space), error?.message)
                assertEquals(0, destination.toFile().list().orEmpty().size)
            }
            assertTrue(Files.exists(archive))
        } finally {
            root.toFile().deleteRecursively()
            destination.toFile().deleteRecursively()
        }
    }
    @Test fun extractIndependentEntriesInBothModes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.canonicalFile.toPath(), "zip-comparison-").toRealPath()
        try {
            for ((label, count) in listOf("mixed" to 24)) {
                fun data(i: Int) = ByteArray(if (label == "mixed" && i % 10 == 0) 512 * 1024 else 8192) { i.toByte() }
                val archive = root.resolve("$label.zip")
                var total = 0L
                ZipOutputStream(Files.newOutputStream(archive)).use { output ->
                    repeat(count) { i ->
                        val content = data(i)
                        output.putNextEntry(ZipEntry("$i.bin"))
                        output.write(content)
                        output.closeEntry()
                        total += content.size
                    }
                }
                for (parallel in listOf(false, true)) {
                    val destination = Files.createTempDirectory(root, "out-")
                    val cache = Files.createTempDirectory(root, "cache-")
                    ZipArchive.withPrivateSnapshot(cache.toFile(), { Files.newInputStream(archive) }) { index, node ->
                        val engine = FileOperations()
                        val target = LocalOperationNode(root, destination)
                        val entries = index.children.map { (name, entry) -> node(entry, name) }
                        val options = TransferOptions(keepCompletedOnCancel = true, parallelZip = parallel)
                        val observer = object : OperationObserver {
                            override fun fileStarted(name: String) {}
                            override fun bytesProcessed(count: Long) {}
                            override fun fileProcessed() {}
                        }
                        val cpu = Process.getElapsedCpuTime()
                        val start = SystemClock.elapsedRealtimeNanos()
                        if (parallel) assertTrue(engine.copyDirectFiles(entries, target, observer, options) {})
                        else entries.forEach { engine.copy(it, target, options, observer = observer) }
                        val ms = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                        println("018D_COMPARE $label parallel=$parallel count=$count bytes=$total ms=$ms cpuMs=${Process.getElapsedCpuTime()-cpu} pssKiB=${Debug.getPss()}")
                        repeat(count) { assertArrayEquals(data(it), Files.readAllBytes(destination.resolve("$it.bin"))) }
                    }
                    destination.toFile().deleteRecursively()
                    cache.toFile().deleteRecursively()
                }
            }
        } finally { root.toFile().deleteRecursively() }
    }
}
