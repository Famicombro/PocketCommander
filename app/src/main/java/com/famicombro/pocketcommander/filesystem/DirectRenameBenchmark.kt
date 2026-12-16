package com.famicombro.pocketcommander.filesystem

import android.os.SystemClock
import android.system.Os
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path

internal object DirectRenameBenchmark {
    private enum class Api {
        OS_RENAME, FILES_MOVE, ATOMIC_MOVE, FILE_RENAME_TO;

        fun rename(source: Path, target: Path): Boolean = when (this) {
            OS_RENAME -> { Os.rename(source.toString(), target.toString()); true }
            FILES_MOVE -> { Files.move(source, target); true }
            ATOMIC_MOVE -> { Files.move(source, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE); true }
            FILE_RENAME_TO -> source.toFile().renameTo(target.toFile())
        }
    }

    fun size(stress: Boolean): Long = (Api.entries.size * comparisonCases(stress).size).toLong()

    private fun comparisonCases(stress: Boolean): List<String> = if (stress) listOf("directory_10000", "file_1gib")
        else listOf("file", "directory_0", "directory_10", "directory_1000", "file_conflict", "directory_conflict",
            "case_only", "concurrent_create", "racing_create", "missing_source")

    suspend fun run(
        parent: () -> Path, volume: RenameDiagnosticVolume, stress: Boolean,
        observer: OperationObserver, publish: (String) -> Unit
    ) {
        val report = benchmarkHeader("volume=${volume.name} mode=${if (stress) "stress" else "standard"}")
        try {
            if (!NativeRename.available) {
                report.appendLine("status=FIXTURE_JNI_UNAVAILABLE")
                return
            }
            val base = parent().toRealPath()
            report.appendLine("statfs_magic=0x${NativeRename.fileSystemMagic(base.toString().toByteArray()).toString(16)}")
            for (api in Api.entries) {
                for (test in comparisonCases(stress)) {
                    currentCoroutineContext().ensureActive()
                    observer.fileStarted("")
                    report.appendLine("[${api.name} $test]")
                    val root = Files.createTempDirectory(base, ".pc-rename-benchmark-")
                    val fixture = NativeRenameDiagnostics.Fixture(root)
                    try {
                        compareDirectCase(api, test, fixture, report, observer)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        report.appendLine("check_error=${error.javaClass.simpleName}")
                    } finally {
                        val cleanup = SystemClock.elapsedRealtimeNanos()
                        val cleaned = runCatching { fixture.clean { _, _ -> } }.getOrDefault(false)
                        report.appendLine("cleanup=${if (cleaned) "OK" else "INCOMPLETE"} cleanup_ns=${SystemClock.elapsedRealtimeNanos() - cleanup}")
                    }
                    observer.fileProcessed()
                }
            }
            report.appendLine("status=FINISHED")
        } catch (_: CancellationException) {
            report.appendLine("status=CANCELLED")
        } catch (error: Exception) {
            report.appendLine("status=FAILED error=${error.javaClass.simpleName}")
        } finally {
            publish(report.toString())
        }
    }

    private suspend fun compareDirectCase(api: Api, test: String, fixture: NativeRenameDiagnostics.Fixture, report: StringBuilder,
        observer: OperationObserver) {
        val started = SystemClock.elapsedRealtimeNanos()
        val source = fixture.root.resolve(if (test == "case_only") "sample.txt" else "source")
        val target = fixture.root.resolve(if (test == "case_only") "SAMPLE.txt" else "target")
        val count = test.removePrefix("directory_").toIntOrNull()
        if (count != null || test == "directory_conflict") fixture.directory(source)
        else if (test != "missing_source") fixture.file(source)
        repeat(count ?: 0) {
            currentCoroutineContext().ensureActive()
            fixture.file(source.resolve("entry-$it"))
            if (it % 32 == 0) observer.fixtureProgress(it + 1, requireNotNull(count))
        }
        observer.fixtureProgress(0, 0)
        if (test == "file_1gib") {
            val size = 1L shl 30
            if (fixture.root.toFile().usableSpace < size + 64 * 1024 * 1024L) {
                report.appendLine("status=SKIPPED_INSUFFICIENT_SPACE")
                return
            }
            Files.newByteChannel(source, java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS).use {
                it.position(size - 1)
                it.write(java.nio.ByteBuffer.wrap(byteArrayOf(42)))
            }
        }
        if (test == "file_conflict") fixture.file(target, 7)
        if (test == "directory_conflict") fixture.directory(target)
        val beforeSource = NativeRename.destinationStamp(source.toString())
        if (beforeSource != null) fixture.requireOwned(source)
        val beforeTarget = NativeRename.destinationStamp(target.toString())
        if (test == "concurrent_create") coroutineScope { async(Dispatchers.IO) { fixture.file(target, 7) }.await() }
        val contender = NativeRename.destinationStamp(target.toString())
        currentCoroutineContext().ensureActive()
        report.appendLine("prepare_ns=${SystemClock.elapsedRealtimeNanos() - started} " +
            "target_before=${if (beforeTarget == null) "absent" else "present"} target_at_call=${if (contender == null) "absent" else "present"}")
        fun timedCall(): Pair<Result<Boolean>, Long> {
            val began = SystemClock.elapsedRealtimeNanos()
            val result = runCatching { api.rename(source, target) }
            return result to (SystemClock.elapsedRealtimeNanos() - began)
        }
        var competitorCreated: Boolean? = null
        val (result, duration) = if (test == "racing_create") coroutineScope {
            val writer = async(Dispatchers.IO) {
                try {
                    fixture.file(target, 7)
                    true
                } catch (_: FileAlreadyExistsException) {
                    false
                }
            }
            val measured = timedCall()
            competitorCreated = writer.await()
            measured
        } else timedCall()
        val error = result.exceptionOrNull()
        report.appendLine("result=${result.getOrNull() ?: error?.javaClass?.simpleName} " +
            "errno=${(error as? android.system.ErrnoException)?.errno?.let(NativeRenameDiagnostics::errno) ?: "-"} call_ns=$duration")
        val from = NativeRename.destinationStamp(source.toString())
        val to = NativeRename.destinationStamp(target.toString())
        val exact = Files.newDirectoryStream(fixture.root).use { entries -> entries.any { it.fileName == target.fileName } }
        val moved = exact && to != null && beforeSource != null && NativeRename.sameObject(beforeSource, to)
        val differentTarget = contender != null && beforeSource != null && !NativeRename.sameObject(contender, beforeSource)
        report.appendLine("moved=$moved source_present=${from != null} source_unchanged=${beforeSource.contentEquals(from)} " +
            "target_present=${to != null} target_exact=$exact competitor_created=${competitorCreated ?: "-"} " +
            "target_unchanged=${contender.contentEquals(to)} " +
            "incumbent_replaced=${(differentTarget || competitorCreated == true) && moved}")
        if (moved && count != null) {
            val actual = Files.newDirectoryStream(target).use { entries ->
                var found = 0
                for (entry in entries) {
                    currentCoroutineContext().ensureActive()
                    found++
                }
                found
            }
            report.appendLine("children=$actual/$count")
        }
        if (moved && test == "file_1gib") report.appendLine("bytes=${Files.size(target)}")
    }

}
