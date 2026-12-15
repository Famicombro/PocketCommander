package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.ui.BrowserLocation
import com.famicombro.pocketcommander.ui.zipWritableLocation
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import kotlin.concurrent.thread

class RootWireTest {
    @Test fun stoppingDuringRootLaunchDiscardsLateProcess() {
        val starting = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val destroyed = java.util.concurrent.CountDownLatch(1)
        val output = ByteArrayOutputStream()
        val hello = ByteArrayOutputStream().also {
            DataOutputStream(it).apply { writeInt(ROOT_HELLO); writeInt(0) }
        }.toByteArray()
        val child = object : Process() {
            override fun getOutputStream(): OutputStream = output
            override fun getInputStream(): InputStream = hello.inputStream()
            override fun getErrorStream(): InputStream = byteArrayOf().inputStream()
            override fun waitFor(): Int = 0
            override fun exitValue(): Int = 0
            override fun destroy() { destroyed.countDown() }
        }
        val root = RootConnection(startProcess = {
            starting.countDown()
            release.await(3, java.util.concurrent.TimeUnit.SECONDS)
            child
        }, executable = { true })
        root.enable("/test.apk")
        try {
            assertTrue(starting.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(RootStatus.STARTING, root.status.value)
            root.onStop()
        } finally {
            release.countDown()
        }
        assertTrue(destroyed.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(RootStatus.OFF, root.status.value)
        assertEquals(0, output.size())
    }


    @Test fun noRootWhenMissingDeniedOrWrongIdentity() {
        assertEquals(RootStatus.MISSING, probeRoot { false })
        assertEquals(RootStatus.AVAILABLE, probeRoot { true })
        assertFalse(rootHandshake(0, 0))
        assertFalse(rootHandshake(ROOT_HELLO, 2000))
        assertTrue(rootHandshake(ROOT_HELLO, 0))
        var lost = false
        val reader = RootReader(DataInputStream(byteArrayOf().inputStream()),
            DataOutputStream(ByteArrayOutputStream()), { true }, { lost = true })
        assertThrows(IOException::class.java) { reader.list(emptyList(), -1, -1).use { it.read() } }
        assertTrue(lost)
    }

    @Test fun rootNavigationNeverExtendsAdbAndRejectsTraversal() {
        val user = listOf("data", "user", "0")
        for (mode in listOf(ReadMode.SU, ReadMode.SHIZUKU_ROOT)) {
            validateReadPath(mode, emptyList())
            validateReadPath(mode, user)
            assertThrows(SecurityException::class.java) { validateReadPath(mode, listOf("data", "user", "10")) }
            val root = BrowserLocation.Adb(emptyList(), mode)
            assertEquals(BrowserLocation.Home, root.parent())
            assertEquals(root, BrowserLocation.Adb(listOf("data"), mode).parent())
            assertNull(root.zipWritableLocation())
            for (bad in listOf("..", ".", "", "nested/file", "/absolute", "ab\\cd", "bad\u0000name")) {
                assertTrue(runCatching { validateReadPath(mode, user + bad) }.isFailure)
            }
            for (path in listOf("proc", "dev", "sys")) {
                assertThrows(SecurityException::class.java) { validateReadPath(mode, listOf(path)) }
            }
        }
        assertThrows(SecurityException::class.java) { validateReadPath(ReadMode.ADB, emptyList()) }
        assertTrue(runCatching { validateReadPath(ReadMode.ADB, listOf("data", "..", "user")) }.isFailure)
    }

    @Test fun aliasesAndUncertainMountsAreNotDistinct() {
        val target = ObjectAddress(external = ExternalAddress("primary", listOf("sample")))
        for (prefix in listOf(listOf("data", "media", "0"), listOf("storage", "emulated", "0"))) {
            assertEquals(Relation.DESCENDANT, privilegedAddress(ReadMode.SU, prefix).relation(target))
            assertEquals(Relation.SAME, privilegedAddress(ReadMode.SHIZUKU_ROOT, prefix + "Sample").relation(target))
        }
        assertEquals(Relation.UNKNOWN, privilegedAddress(ReadMode.SU, listOf("mnt")).relation(target))
        assertEquals(Relation.UNKNOWN, privilegedAddress(ReadMode.SU, listOf("data")).relation(target))
        assertEquals(Relation.UNKNOWN, privilegedAddress(ReadMode.SU, listOf("data","data")).relation(ObjectAddress()))
    }

    @Test(timeout = 10000) fun framedReadHandlesCancelDenialAndLiteralNames() {
        val requests = PipedInputStream()
        val out = DataOutputStream(PipedOutputStream(requests))
        val replies = PipedInputStream(8192)
        val server = DataOutputStream(PipedOutputStream(replies))
        val data = ByteArray(170000) { it.toByte() }
        val name = "test ' ; $ ( ) | sample"
        val worker = thread(isDaemon = true) {
            server.use {
                serveReads(DataInputStream(requests), server, { it.reversedArray() }) { _, parts, _, _, sink ->
                    if (parts.single() == "missing") throw java.io.FileNotFoundException()
                    if (parts.single() != name) throw SecurityException()
                    sink.write(data)
                }
            }
        }
        val reader = RootReader(DataInputStream(replies), out, { true }, { fail("Unexpected disconnect") })
        out.use {
            reader.read(listOf(name), 1, 2).use { assertEquals(0, it.read()) }
            val block = data.copyOf(WRITE_CHUNK)
            assertArrayEquals(block.reversedArray(), reader.writeCommand(block))
            assertThrows(SecurityException::class.java) { reader.read(listOf("denied"), 1, 3).use { it.read() } }
            assertThrows(java.io.FileNotFoundException::class.java) { reader.list(listOf("missing"), 1, 3).use { it.read() } }
            assertArrayEquals(data, reader.read(listOf(name), 1, 2).use { it.readBytes() })
        }
        worker.join(2000)
        assertFalse(worker.isAlive)
    }
}
