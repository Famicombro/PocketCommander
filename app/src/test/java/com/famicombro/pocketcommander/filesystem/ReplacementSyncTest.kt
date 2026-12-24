package com.famicombro.pocketcommander.filesystem

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files

class ReplacementSyncTest {
    @get:Rule val folder = TemporaryFolder()

    private enum class Fault { FLUSH, FORCE, CLOSE, UNSUPPORTED, CANCEL_BEFORE, CANCEL_IN_FORCE, FULL, VERIFY }

    @Test fun flushFailure() = fault(Fault.FLUSH)
    @Test fun forceFailure() = fault(Fault.FORCE, move = true)
    @Test fun delayedNoSpace() = fault(Fault.FULL, move = true)
    @Test fun closeFailure() = fault(Fault.CLOSE)
    @Test fun copySkipsUnsupportedForce() = fault(Fault.UNSUPPORTED)
    @Test fun cancelBeforeForce() = fault(Fault.CANCEL_BEFORE)
    @Test fun cancelDuringForce() = fault(Fault.CANCEL_IN_FORCE, move = true)
    @Test fun copyVerifiesAfterCloseWithoutForce() = fault(Fault.VERIFY)
    @Test fun moveReplacementDoesNotForceTwice() = fault(Fault.VERIFY, move = true)
    @Test fun moveCancelledBeforeForce() = fault(Fault.CANCEL_BEFORE, move = true)

    private fun fault(fault: Fault, move: Boolean = false) {
        val root = folder.root.toPath().toRealPath()
        val dir = Files.createDirectory(root.resolve("dest"))
        val source = LocalOperationNode(root, Files.write(root.resolve("item"), byteArrayOf(1, 2)))
        val old = Files.write(dir.resolve("item"), byteArrayOf(9))
        val parent = LocalOperationNode(root, dir)
        val events = mutableListOf<String>()
        val stats = ReplacementTimings()
        lateinit var job: Job
        lateinit var real: OutputStream
        val target = object : OperationNode by parent {
            override fun create(name: String, directory: Boolean): OperationNode {
                val child = parent.create(name, directory)
                return object : OperationNode by child {
                    override fun openWrite(): OutputStream {
                        real = child.openWrite()
                        return object : OutputStream() {
                            override fun write(b: Int) = real.write(b)
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                real.write(b, off, len)
                                events.add("write")
                                if (fault == Fault.CANCEL_BEFORE) job.cancel()
                            }
                            override fun flush() {
                                events.add("flush")
                                if (fault == Fault.FLUSH) throw IOException("EROFS")
                                real.flush()
                            }
                            override fun close() {
                                real.close()
                                events.add("close")
                                if (fault == Fault.CLOSE) throw IOException("EIO")
                            }
                        }
                    }
                    override fun syncMoveFile(output: OutputStream): Boolean {
                        events.add("force")
                        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(old))
                        when (fault) {
                            Fault.FORCE -> throw IOException("EIO")
                            Fault.FULL -> throw IOException("ENOSPC")
                            Fault.UNSUPPORTED -> return false
                            Fault.CANCEL_IN_FORCE -> job.cancel()
                            else -> Unit
                        }
                        return child.syncMoveFile(real)
                    }
                    override fun openRead(): java.io.InputStream {
                        events.add("verify")
                        throw IOException("stop before commit")
                    }
                }
            }
        }
        val error = runCatching {
            runBlocking {
                job = coroutineContext.job
                FileOperations(timings = stats).copy(source, target, TransferOptions(move = move),
                    onConflict = { ConflictChoice.REPLACE }, onCompleted = { fail("unexpected success") })
            }
        }.exceptionOrNull()
        val cancelled = fault == Fault.CANCEL_BEFORE || fault == Fault.CANCEL_IN_FORCE
        assertTrue(error.toString(), if (cancelled) error is CancellationException else error is IOException)
        val expected = mutableListOf("write")
        if (fault != Fault.CANCEL_BEFORE) expected.add("flush")
        if (move && fault != Fault.CANCEL_BEFORE && fault != Fault.FLUSH) expected.add("force")
        expected.add("close")
        if (fault == Fault.VERIFY || fault == Fault.UNSUPPORTED) expected.add("verify")
        assertEquals(expected, events)
        assertThrows(IOException::class.java) { real.write(42) }
        assertEquals(0, stats.published)
        assertArrayEquals(byteArrayOf(1, 2), Files.readAllBytes(source.path))
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(old))
        assertEquals(listOf("item"), dir.toFile().list()!!.toList())
        if (!move) assertTrue(stats.fileSync.report().contains("fileSyncCount=0 "))
    }

    @Test fun timingBreakdownIsExclusive() {
        var clock = 0L
        val stats = ReplacementTimings { clock }
        stats.nanos[ReplacementStep.CREATE.ordinal] = 1_000_000
        clock += 1_000_000
        for (ms in 1L..20L) stats.measureFileSync { clock += ms * 1_000_000 }
        clock += 5_000_000
        stats.nanos[ReplacementStep.WRITE.ordinal] = 215_000_000
        val report = requireNotNull(stats.summary())
        for (field in listOf("fileSyncCount=20", "fileSyncMs=210.0", "fileSyncAvgMs=10.5",
            "fileSyncMedianMs=10.5", "fileSyncP95Ms=19.0", "fileSyncMaxMs=20.0",
            "writeMs=5 ", "otherMs=0 ", "createWriteMs=216.0")) assertTrue(report, report.contains(field))
        for (failure in listOf(IOException(), UnsupportedOperationException())) {
            assertThrows(Exception::class.java) { stats.measureFileSync { throw failure } }
        }
        assertTrue(stats.fileSync.report().contains("fileSyncErrors=1 fileSyncUnsupported=1"))
    }
}
