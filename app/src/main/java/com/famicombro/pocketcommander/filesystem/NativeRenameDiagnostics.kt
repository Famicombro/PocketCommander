package com.famicombro.pocketcommander.filesystem

import android.os.Build
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CountDownLatch
import kotlin.math.abs

internal enum class RenameDiagnosticVolume { PRIVATE, PRIMARY, SD, USB, REMOVABLE }

internal object NativeRenameDiagnostics {
    private const val LARGE_DIRECTORY_FILES = 1_000
    val scenarios = listOf("file_rename", "case_only", "empty_directory", "directory_$LARGE_DIRECTORY_FILES",
        "file_move", "directory_move", "file_conflict", "directory_conflict", "concurrent_create")

    // Called on the IO dispatcher. Publish in finally so a cancelled caller can retain the report.
    suspend fun run(
        parent: () -> Path, volume: RenameDiagnosticVolume, observer: OperationObserver, publish: (String) -> Unit
    ) {
        val report = StringBuilder()
        report.appendLine("Pocket Commander 017A.4.1 | renameat2(RENAME_NOREPLACE)")
        report.appendLine("volume=${volume.name} android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} " +
            "abi=${Build.SUPPORTED_ABIS.joinToString(",")} kernel=${Os.uname().release}")
        var fixture: Fixture? = null
        var phase = "setup"
        try {
            if (!NativeRename.available) {
                report.appendLine("status=JNI_UNAVAILABLE")
                return
            }
            val base = parent().toRealPath()
            val fs = NativeRename.fileSystemMagic(base.toString().toByteArray())
            report.appendLine(if (fs >= 0) "statfs_magic=0x${fs.toString(16)}" else "statfs_error=${errno(-fs.toInt())}")
            val scratch = Fixture(Files.createTempDirectory(base, ".pc-rename-test-"))
            fixture = scratch
            for ((index, name) in scenarios.withIndex()) {
                currentCoroutineContext().ensureActive()
                phase = name
                observer.fileStarted("")
                val start = System.nanoTime()
                val folder = scratch.directory(scratch.root.resolve("scenario-$index"))
                report.appendLine("[$name]")
                try {
                    if (index == scenarios.lastIndex) {
                        repeat(12) { attempt ->
                            currentCoroutineContext().ensureActive()
                            val attemptStart = System.nanoTime()
                            val area = scratch.directory(folder.resolve("race-$attempt"))
                            val source = scratch.file(area.resolve("source"))
                            val target = area.resolve("target")
                            scratch.requireOwned(source)
                            val before = stamp(source, target)
                            report.appendLine("attempt=${attempt + 1} mode=${if (attempt == 0) "after_preflight" else "race"} " +
                                "prepare_ns=${System.nanoTime() - attemptStart}")
                            report.appendLine(preflight(before))
                            val ready = CountDownLatch(1)
                            val trace = coroutineScope {
                                val competitor = async(Dispatchers.IO) {
                                    ready.await()
                                    try {
                                        scratch.file(target, 7)
                                        true
                                    } catch (_: FileAlreadyExistsException) {
                                        false
                                    }
                                }
                                ready.countDown()
                                val planted = if (attempt == 0) competitor.await() else null
                                val actual = NativeRename.trace(source, target, before.expected)
                                report.appendLine(raw(actual))
                                val created = planted ?: competitor.await()
                                val checked = outcome(source, target, before, actual, created)
                                report.appendLine("attempt=${attempt + 1} competitor_created=$created $checked")
                                actual
                            }
                            // A race that did not result in a recognized conflict is evidence, not a feature flag.
                            if (trace.syscall == null) break
                        }
                    } else {
                        val isDirectory = index in listOf(2, 3, 5, 7)
                        val from = if (index == 4 || index == 5) scratch.directory(folder.resolve("from")) else folder
                        val to = if (index == 4 || index == 5) scratch.directory(folder.resolve("to")) else folder
                        val source = from.resolve(if (index == 1) "sample (2).apk" else "source")
                        if (isDirectory) scratch.directory(source) else scratch.file(source)
                        val children = when (index) { 3 -> LARGE_DIRECTORY_FILES; 5 -> 2; else -> 0 }
                        repeat(children) {
                            currentCoroutineContext().ensureActive()
                            scratch.file(source.resolve("entry-$it"))
                        }
                        val target = to.resolve(if (index == 1) "SAMPLE (2).apk" else "target")
                        if (index == 6) scratch.file(target, 7)
                        if (index == 7) scratch.directory(target)
                        scratch.requireOwned(source)
                        scratch.requireOwned(target.parent)
                        val before = stamp(source, target)
                        report.appendLine("prepare_ns=${System.nanoTime() - start}")
                        report.appendLine(preflight(before))
                        currentCoroutineContext().ensureActive()
                        val trace = NativeRename.trace(source, target, before.expected)
                        report.appendLine(raw(trace))
                        report.appendLine(outcome(source, target, before, trace, index == 6 || index == 7))
                        if (children > 0) {
                            val actual = if (trace.result == 0) target else source
                            val count = if (Files.isDirectory(actual, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                                Files.newDirectoryStream(actual).use { entries ->
                                    var found = 0
                                    for (entry in entries) {
                                        currentCoroutineContext().ensureActive()
                                        found++
                                    }
                                    found
                                }
                            } else -1
                            report.appendLine("children=$count/$children")
                        }
                        if (index == 1) {
                            // An independent fixture reproduces the two hops used for a case alias.
                            val area = scratch.directory(folder.resolve("case-hops"))
                            val lower = scratch.file(area.resolve("sample (2).apk"))
                            val temporary = area.resolve("temporary.apk")
                            val upper = area.resolve("SAMPLE (2).apk")
                            val hops = listOf(lower to temporary, temporary to upper)
                            for ((hop, pair) in hops.withIndex()) {
                                currentCoroutineContext().ensureActive()
                                val (hopSource, hopTarget) = pair
                                scratch.requireOwned(hopSource)
                                val beforeHop = stamp(hopSource, hopTarget)
                                report.appendLine("case_hop=${hop + 1} ${preflight(beforeHop)}")
                                val result = NativeRename.trace(hopSource, hopTarget, beforeHop.expected)
                                report.appendLine(raw(result))
                                report.appendLine(outcome(hopSource, hopTarget, beforeHop, result, false))
                                if (result.result != 0) break
                            }
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: DiagnosticStatFailure) {
                    report.appendLine("check_error=${error.role} stat_errno=${errno(error.errno)}")
                } catch (error: Exception) {
                    // Exception messages can contain absolute paths.
                    report.appendLine("check_error=${error.javaClass.simpleName}")
                }
                observer.fileProcessed()
            }
            report.appendLine("status=FINISHED")
        } catch (_: CancellationException) {
            report.appendLine("status=CANCELLED phase=$phase")
        } catch (_: LinkageError) {
            report.appendLine("status=JNI_UNAVAILABLE phase=$phase")
        } catch (error: Exception) {
            report.appendLine("status=FAILED phase=$phase error=${error.javaClass.simpleName}")
        } finally {
            if (fixture != null) {
                observer.cleanupStarted()
                val start = System.nanoTime()
                val cleaned = runCatching {
                    fixture.clean { index, nanos ->
                        report.appendLine("scenario_cleanup=${scenarios[index]} cleanup_ns=$nanos")
                    }
                }.getOrDefault(false)
                report.appendLine("cleanup=${if (cleaned) "OK" else "INCOMPLETE"} cleanup_ns=${System.nanoTime() - start}")
            }
            publish(report.toString())
        }
    }

    private data class Before(val source: LongArray, val target: LongArray?, val expected: LongArray)

    private fun stamp(from: Path, to: Path): Before {
        val source = requireNotNull(NativeRename.diagnosticStamp(from.toString(), "pre_source"))
        val a = requireNotNull(NativeRename.diagnosticStamp(from.parent.toString(), "pre_source_parent"))
        val b = requireNotNull(NativeRename.diagnosticStamp(to.parent.toString(), "pre_target_parent"))
        return Before(source, NativeRename.diagnosticStamp(to.toString(), "pre_target", true),
            longArrayOf(a[0], a[1], b[0], b[1], source[0], source[1], source[2]))
    }

    private fun outcome(from: Path, to: Path, before: Before, trace: RenameTrace, collision: Boolean): String {
        val exact = Files.newDirectoryStream(from.parent).use { entries -> entries.any { it.fileName == from.fileName } }
        val exactTarget = Files.newDirectoryStream(to.parent).use { entries -> entries.any { it.fileName == to.fileName } }
        val source = NativeRename.diagnosticStamp(from.toString(), "post_source", true)
        val target = NativeRename.diagnosticStamp(to.toString(), "post_target", true)
        val unchanged = before.source.contentEquals(source)
        val moved = target != null && NativeRename.sameObject(before.source, target)
        val targetUnchanged = before.target.contentEquals(target)
        val collisionIntact = if (before.target != null) targetUnchanged
            else exactTarget && !moved && Files.isRegularFile(to, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                Files.newInputStream(to, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { it.read() == 7 && it.read() == -1 }
        val check = if (collision) {
            if (trace.errno == OsConstants.EEXIST && unchanged && collisionIntact) "CONFLICT_PRESERVED" else "CONFLICT_UNCONFIRMED"
        } else if (trace.result == 0 && !exact && exactTarget && moved) "MOVED"
        else if (unchanged && targetUnchanged) "UNCHANGED" else "UNEXPECTED_STATE"
        return "source_present=${source != null} source_exact=$exact " +
            "source_unchanged=$unchanged target_present=${target != null} target_exact=$exactTarget " +
            "target_is_source=$moved target_unchanged=$targetUnchanged check=$check"
    }

    private fun preflight(before: Before): String =
        "pre=identity_ok target_before=${when {
            before.target == null -> "absent"
            NativeRename.sameObject(before.source, before.target) -> "source_alias"
            else -> "occupied"
        }} same_device=${before.expected[0] == before.expected[2]}"

    private fun raw(trace: RenameTrace): String =
        "stage=${trace.stage} jni_result=${trace.result} jni_errno=${errno(abs(trace.result))} " +
            "syscall=${trace.syscall ?: "not_called"} syscall_errno=${trace.errno?.let(::errno) ?: "-"} " +
            "syscall_ns=${trace.nanos ?: "-"}"

    fun errno(number: Int): String =
        if (number == 0) "0(OK)" else "$number(${OsConstants.errnoName(number) ?: "UNKNOWN"}: ${Os.strerror(number)})"

    internal class Fixture(val root: Path) {
        private val owned = hashSetOf<ObjectId>()
        init { remember(root) }

        fun directory(path: Path): Path {
            requireOwned(path.parent)
            return Files.createDirectory(path).also(::remember)
        }
        fun file(path: Path, marker: Int = 42): Path {
            requireOwned(path.parent)
            Files.newOutputStream(path, java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS).use {
                remember(path)
                it.write(marker)
            }
            return path
        }

        private data class ObjectId(val device: Long, val inode: Long, val type: Long)
        private fun id(path: Path): ObjectId = NativeRename.identity(path.toString()).let { ObjectId(it[0], it[1], it[2]) }
        private fun remember(path: Path) { owned.add(id(path)) }

        fun requireOwned(path: Path) { check(stillOwned(path)) }

        private fun stillOwned(path: Path): Boolean {
            var current = path
            while (true) {
                if (id(current) !in owned) return false
                if (current == root) return true
                current = current.parent ?: return false
            }
        }

        fun clean(onScenario: (Int, Long) -> Unit): Boolean {
            var complete = true
            var scenarioStart = 0L
            fun deleteOwned(path: Path) {
                if (!stillOwned(path)) { complete = false; return }
                val idBeforeDelete = id(path)
                if (idBeforeDelete !in owned) { complete = false; return }
                if (runCatching { Files.delete(path) }.isFailure) complete = false
                else owned.remove(idBeforeDelete)
            }
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (stillOwned(dir)) {
                        if (dir.parent == root) scenarioStart = System.nanoTime()
                        return FileVisitResult.CONTINUE
                    }
                    complete = false
                    return FileVisitResult.SKIP_SUBTREE
                }
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    deleteOwned(file)
                    return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                    if (exc == null) deleteOwned(dir) else complete = false
                    if (dir.parent == root) {
                        dir.fileName.toString().removePrefix("scenario-").toIntOrNull()
                            ?.takeIf { it in scenarios.indices }?.let { onScenario(it, System.nanoTime() - scenarioStart) }
                    }
                    return FileVisitResult.CONTINUE
                }
            })
            return complete
        }
    }
}

internal fun benchmarkHeader(scope: String): StringBuilder = StringBuilder()
    .appendLine("Pocket Commander 017B.2 | Android rename comparison")
    .appendLine("$scope android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} " +
        "abi=${Build.SUPPORTED_ABIS.joinToString(",")} kernel=${Os.uname().release}")
