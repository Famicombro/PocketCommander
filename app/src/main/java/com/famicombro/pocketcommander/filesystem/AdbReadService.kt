package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.content.Context
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.annotation.Keep
import java.io.DataOutputStream
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

internal fun validateAdbPath(parts: List<String>) {
    if (parts.size !in 1..256 || parts.first() !in listOf("data", "obb")) throw SecurityException()
    parts.forEach(::validateOperationName)
}

// Constructed by Shizuku 13 in a separate process. No intent, command or absolute path input.
@Keep
class AdbReadService(context: Context) : IReadStorage.Stub() {
    private val writer = PrivilegedWriter()
    override fun writeCommand(request: ByteArray) = writer.execute(mode(), request)
    private val owner = context.applicationInfo.uid
    private val workers = ThreadPoolExecutor(0, 4, 15, TimeUnit.SECONDS, SynchronousQueue())

    override fun uid(): Int {
        val uid = Process.myUid()
        if (uid !in listOf(0, 2000) || Binder.getCallingUid() != owner || owner !in 10000..19999)
            throw SecurityException(appText(Msg.pc_shizuku_mode_unavailable))
        return uid
    }

    private fun mode() = if (uid() == 0) ReadMode.SHIZUKU_ROOT else ReadMode.ADB

    private fun resolve(parts: Array<String>, dir: Boolean, device: Long, inode: Long) = try {
        PrivilegedFiles.resolve(mode(), parts.asList(), dir, device, inode)
    } catch (_: java.io.FileNotFoundException) {
        throw IllegalStateException(MISSING_ENTRY)
    } catch (_: Exception) {
        throw SecurityException(appText(Msg.pc_item_changed_or_unavailable))
    }

    override fun read(parts: Array<String>, device: Long, inode: Long): ParcelFileDescriptor {
        val access = mode()
        val file = resolve(parts, false, device, inode)
        if (access == ReadMode.ADB) return file
        // Keep the private file descriptor in the privileged process.
        return stream(file) { input, out ->
            ParcelFileDescriptor.AutoCloseInputStream(input).use { it.copyTo(out, 65536) }
        }
    }

    override fun list(parts: Array<String>, device: Long, inode: Long): ParcelFileDescriptor {
        val access = mode()
        val folder = resolve(parts, true, device, inode)
        return stream(folder) { fd, out -> PrivilegedFiles.list(fd, out, access, parts.asList()) }
    }

    private fun stream(source: ParcelFileDescriptor,
                       send: (ParcelFileDescriptor, DataOutputStream) -> Unit): ParcelFileDescriptor {
        val pipe = try { ParcelFileDescriptor.createReliablePipe() } catch (_: Exception) {
            source.close()
            throw IllegalStateException(appText(Msg.pc_no_read_channel))
        }
        try {
            workers.execute {
                try {
                    source.use {
                        val output = DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).buffered())
                        send(it, output)
                        output.flush()
                    }
                    pipe[1].close()
                } catch (_: Exception) {
                    runCatching { pipe[1].closeWithError(appText(Msg.pc_read_error)) }
                }
            }
        } catch (_: Exception) {
            source.close()
            pipe.forEach { it.close() }
            throw IllegalStateException(appText(Msg.pc_service_busy))
        }
        return pipe[0]
    }

    override fun destroy() {
        if (Binder.getCallingUid() == 0 || Binder.getCallingUid() == 2000 || Binder.getCallingUid() == owner) exitProcess(0)
    }
}
