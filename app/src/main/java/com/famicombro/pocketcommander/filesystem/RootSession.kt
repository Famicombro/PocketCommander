package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class RootStatus { OFF, MISSING, AVAILABLE, STARTING, READY, DENIED, LOST }

internal fun rootHandshake(magic: Int, uid: Int) = magic == ROOT_HELLO && uid == 0
private fun suPath(executable: (String) -> Boolean) =
    listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su").firstOrNull(executable)

internal fun probeRoot(executable: (String) -> Boolean): RootStatus =
    if (suPath(executable) == null) RootStatus.MISSING else RootStatus.AVAILABLE

internal object RootSession : RootConnection()

internal open class RootConnection(
    private val startProcess: (String) -> Process = ::startRootProcess,
    private val executable: (String) -> Boolean = { File(it).canExecute() }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow(RootStatus.OFF)
    val status = state.asStateFlow()
    private var generation = 0L
    @Volatile private var process: Process? = null
    @Volatile private var current: RootReader? = null

    private var timeout: Job? = null
    private var connection: Job? = null

    // Only inspect trusted executable locations. No su process is started by a probe.
    @Synchronized fun probe() {
        val token = generation
        scope.launch {
            val detected = probeRoot(executable)
            synchronized(this@RootConnection) {
                if (token == generation && state.value in listOf(RootStatus.OFF, RootStatus.MISSING, RootStatus.AVAILABLE))
                    state.value = detected
            }
        }
    }

    @Synchronized fun enable(apk: String) {
        if (state.value == RootStatus.STARTING || state.value == RootStatus.READY) return
        val token = ++generation
        state.value = RootStatus.STARTING
        timeout = scope.launch {
            delay(30000)
            synchronized(this@RootConnection) {
                if (generation == token && state.value == RootStatus.STARTING) end(token, RootStatus.DENIED)
            }
        }
        connection = scope.launch {
            try {
                require(apk.startsWith("/") && apk.endsWith(".apk") && apk.none { it.isISOControl() || it == ':' })
                val su = suPath(executable) ?: return@launch end(token, RootStatus.MISSING)
                val child = startProcess(su)
                val attached = synchronized(this@RootConnection) {
                    if (generation != token) false
                    else {
                        process = child
                        true
                    }
                }
                if (!attached) {
                    closeRootProcess(child)
                    return@launch
                }
                val output = DataOutputStream(child.outputStream.buffered())
                output.write((apk + "\n").toByteArray())
                output.flush()
                val input = DataInputStream(child.inputStream.buffered())
                if (!rootHandshake(input.readInt(), input.readInt())) return@launch end(token, RootStatus.DENIED)
                synchronized(this@RootConnection) {
                    if (generation != token) return@launch
                    timeout?.cancel()
                    timeout = null
                    current = RootReader(input, output, { process === child && child.isAlive },
                        { end(token, RootStatus.LOST) })
                    state.value = RootStatus.READY
                }
                child.waitFor()
                end(token, RootStatus.LOST)
            } catch (error: Exception) {
                synchronized(this@RootConnection) {
                    if (generation == token) logOperationFailure(FailureEvent.ROOT_CONNECT, error)
                    end(token, RootStatus.DENIED)
                }
            }
        }
    }

    @Synchronized private fun end(token: Long, reason: RootStatus) {
        if (generation != token) return
        writePermits.disable(ReadMode.SU)
        generation++
        timeout?.cancel()
        timeout = null
        connection?.cancel()
        connection = null
        val old = process
        current = null
        process = null
        state.value = reason
        if (old != null) scope.launch { closeRootProcess(old) }
    }

    @Synchronized fun disable() = end(generation, RootStatus.OFF)

    // External viewers use an independent, verified snapshot and never hold su open.
    @Synchronized fun onStop() {
        if (state.value == RootStatus.STARTING || current != null) disable()
    }

    fun reader(): RootReader = current?.also { it.checkSession() }
        ?: throw SecurityException(appText(Msg.pc_connect_to_root_in_advanced_access))
}

// The fixed bootstrap reads the installed APK location as data, then replaces the shell.
// No directory or file selected in the browser ever enters the command line.
private const val START = "IFS= read -r CLASSPATH || exit 1; export CLASSPATH; " +
        "exec /system/bin/app_process /system/bin com.famicombro.pocketcommander.filesystem.RootWorker"

private fun startRootProcess(su: String): Process =
    ProcessBuilder(su, "-c", START).redirectError(File("/dev/null")).start()

private fun closeRootProcess(process: Process) {
    runCatching { process.destroy() }
    runCatching { process.outputStream.close() }
    runCatching { process.inputStream.close() }
}
