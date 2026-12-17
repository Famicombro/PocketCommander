package com.famicombro.pocketcommander.filesystem

import com.famicombro.pocketcommander.R.string as Msg
import com.famicombro.pocketcommander.appText

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

internal enum class AdbStatus {
    MISSING, STOPPED, ROOT, UNSUPPORTED, NEED_PERMISSION, DENIED, AVAILABLE, CONNECTING, READY, FAILED
}

internal fun adbStatus(installed: Boolean, running: Boolean, uid: Int, version: Int,
                       granted: Boolean, denied: Boolean, connected: Boolean): AdbStatus = when {
    !running -> if (installed) AdbStatus.STOPPED else AdbStatus.MISSING
    uid != 0 && uid != 2000 || version < 13 -> AdbStatus.UNSUPPORTED
    uid == 0 && connected && granted -> AdbStatus.READY
    uid == 0 && !granted && denied -> AdbStatus.DENIED
    uid == 0 -> AdbStatus.ROOT
    !granted -> if (denied) AdbStatus.DENIED else AdbStatus.NEED_PERMISSION
    connected -> AdbStatus.READY
    else -> AdbStatus.AVAILABLE
}

internal object AdbSession {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ipc = Dispatchers.IO.limitedParallelism(1)
    private val state = MutableStateFlow(AdbStatus.STOPPED)
    val status = state.asStateFlow()
    private val launchMode = MutableStateFlow(ReadMode.ADB)
    val mode = launchMode.asStateFlow()
    private lateinit var packages: PackageManager
    private lateinit var args: Shizuku.UserServiceArgs
    private var binding: Connection? = null
    private var epoch = 0L
    private var nextRequest = 153
    private var asking: Int? = null
    private var denied = false
    private var refreshJob: Job? = null
    private var connectJob: Job? = null
    private data class ReadyConnection(val worker: IReadStorage, val server: IBinder, val mode: ReadMode)
    @Volatile private var remote: ReadyConnection? = null

    fun initialize(context: Context) {
        if (::packages.isInitialized) return
        packages = context.applicationContext.packageManager
        args = Shizuku.UserServiceArgs(ComponentName(context, AdbReadService::class.java))
            .daemon(false).processNameSuffix("storage").version(4)
        Shizuku.addBinderDeadListener {
            val server = liveServer()
            if (server == null || binding?.server !== server) {
                disconnect(AdbStatus.STOPPED)
                if (server != null) refresh()
            }
        }
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addRequestPermissionResultListener { code, result ->
            scope.launch {
                connectJob?.join()
                if (code == asking) {
                    asking = null
                    denied = result != PackageManager.PERMISSION_GRANTED
                    if (denied) refresh() else connect(launchMode.value, requestPermission = false)
                }
            }
        }
        refresh()
    }

    // The high-level SDK can cache a positive result. Ask the live server on every operation.
    private fun allowed(expected: ReadMode, server: IBinder? = Shizuku.getBinder()): Boolean = try {
        expected != ReadMode.SU && server != null && server === Shizuku.getBinder() &&
            server.pingBinder() && Shizuku.getUid() == expected.uid &&
            IShizukuService.Stub.asInterface(server).checkSelfPermission()
    } catch (_: Exception) { false }

    private data class Probe(val server: IBinder?, val installed: Boolean, val uid: Int,
        val version: Int, val granted: Boolean) {
        val mode get() = if (uid == 0) ReadMode.SHIZUKU_ROOT else ReadMode.ADB
    }

    private fun liveServer(): IBinder? = Shizuku.getBinder()?.takeIf { it.isBinderAlive }

    private suspend fun probe(): Probe = withContext(ipc) {
        try {
            val server = Shizuku.getBinder()?.takeIf { it.pingBinder() }
            val installed = server != null || try {
                packages.getApplicationInfo("moe.shizuku.privileged.api", 0)
                true
            } catch (_: PackageManager.NameNotFoundException) { false }
            val uid = if (server != null && android.os.Process.myUid() in 10000..19999) Shizuku.getUid() else -1
            val version = if (server != null) Shizuku.getVersion() else -1
            Probe(server, installed, uid, version, server != null &&
                allowed(if (uid == 0) ReadMode.SHIZUKU_ROOT else ReadMode.ADB, server))
        } catch (_: Exception) {
            Probe(null, true, -1, -1, false)
        }
    }

    private fun applyProbe(info: Probe) {
        if (launchMode.value != info.mode || binding?.let { it.server !== info.server } == true) {
            clearConnection()
            denied = false
            launchMode.value = info.mode
        }
        val next = adbStatus(info.installed, info.server != null, info.uid, info.version, info.granted,
            denied, remote?.worker?.asBinder()?.isBinderAlive == true)
        state.value = when {
            next == AdbStatus.READY -> next
            info.granted && (next == AdbStatus.AVAILABLE || next == AdbStatus.ROOT) &&
                binding != null && remote == null -> AdbStatus.CONNECTING
            else -> {
                if (binding != null) clearConnection()
                next
            }
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val token = epoch
            val info = probe()
            if (token == epoch && info.server === liveServer()) applyProbe(info)
        }
    }

    // Rebind an already authorized ADB session without ever requesting permission or Root.
    fun resumeGrantedAdb() {
        if (state.value == AdbStatus.AVAILABLE) connect(ReadMode.ADB, requestPermission = false)
    }

    fun connect(expected: ReadMode, requestPermission: Boolean = true, onState: (AdbStatus) -> Unit = {}) {
        if (connectJob?.isActive == true || asking != null || binding != null) {
            onState(state.value)
            return
        }
        refreshJob?.cancel()
        connectJob = scope.launch {
            val token = epoch
            val info = probe()
            if (token != epoch || info.server !== liveServer()) return@launch
            applyProbe(info)
            val server = info.server
            if (server != null && expected == info.mode &&
                state.value in setOf(AdbStatus.AVAILABLE, AdbStatus.ROOT, AdbStatus.NEED_PERMISSION, AdbStatus.DENIED)
            ) {
                if (info.granted) bind(server, expected)
                else if (requestPermission) {
                    val request = ++nextRequest
                    asking = request
                    val rationale = withContext(ipc) {
                        runCatching {
                            if (server !== Shizuku.getBinder()) null
                            else Shizuku.shouldShowRequestPermissionRationale().also {
                                if (!it) Shizuku.requestPermission(request)
                            }
                        }.onFailure { logOperationFailure(FailureEvent.SHIZUKU_PERMISSION, it) }.getOrNull()
                    }
                    if (asking == request && rationale != false) {
                        asking = null
                        denied = rationale == true
                        state.value = if (denied) AdbStatus.DENIED else AdbStatus.FAILED
                    }
                }
            }
            onState(state.value)
        }
    }

    private class Connection(val server: IBinder, val expected: ReadMode) : ServiceConnection {
        var timeout: Job? = null
        var watchedBinder: IBinder? = null
        private var validating = false
        val death = IBinder.DeathRecipient { main.post { failIfCurrent() } }

        fun failIfCurrent() {
            if (binding === this) disconnect(AdbStatus.FAILED)
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (binding !== this || validating || watchedBinder != null) return
            validating = true
            scope.launch {
                val worker = IReadStorage.Stub.asInterface(binder)
                val failure = withContext(ipc) {
                    try {
                        when {
                            !allowed(expected, server) -> AdbStatus.DENIED
                            worker.uid() != expected.uid -> AdbStatus.FAILED
                            else -> {
                                binder.linkToDeath(death, 0)
                                null
                            }
                        }
                    } catch (error: Exception) {
                        logOperationFailure(FailureEvent.SHIZUKU_VALIDATE, error)
                        AdbStatus.FAILED
                    }
                }
                if (binding !== this@Connection) {
                    if (failure == null) withContext(ipc) { unlink(binder) }
                    return@launch
                }
                if (failure != null) disconnect(failure)
                else {
                    watchedBinder = binder
                    if (!binder.isBinderAlive || server !== Shizuku.getBinder()) failIfCurrent()
                    else {
                        timeout?.cancel()
                        timeout = null
                        remote = ReadyConnection(worker, server, expected)
                        state.value = AdbStatus.READY
                    }
                }
            }
        }

        fun unlink(binder: IBinder) {
            runCatching { binder.unlinkToDeath(death, 0) }
        }

        override fun onServiceDisconnected(name: ComponentName) = failIfCurrent()
    }

    private fun bind(server: IBinder, expected: ReadMode) {
        val connection = Connection(server, expected)
        epoch++
        binding = connection
        state.value = AdbStatus.CONNECTING
        connection.timeout = scope.launch {
            delay(10_000)
            connection.failIfCurrent()
        }
        scope.launch {
            val bound = withContext(ipc) {
                runCatching {
                    if (!allowed(expected, server)) false
                    else {
                        Shizuku.bindUserService(args, connection)
                        true
                    }
                }.onFailure { logOperationFailure(FailureEvent.SHIZUKU_BIND, it) }.getOrDefault(false)
            }
            if (!bound) connection.failIfCurrent()
        }
    }

    private fun clearConnection() {
        epoch++
        writePermits.disable(ReadMode.ADB)
        writePermits.disable(ReadMode.SHIZUKU_ROOT)
        val old = binding
        binding = null
        remote = null
        asking = null
        old?.timeout?.cancel()
        old?.timeout = null
        if (old != null) {
            val watched = old.watchedBinder
            old.watchedBinder = null
            scope.launch {
                withContext(ipc) {
                    watched?.let(old::unlink)
                    if (old.server === liveServer()) {
                        runCatching { Shizuku.unbindUserService(args, old, true) }
                    }
                    // Release an SDK callback even if binding failed before a worker attached.
                    if (watched == null && (liveServer() == null || old.server === liveServer())) {
                        runCatching { Shizuku.unbindUserService(args, old, false) }
                    }
                }
            }
        }
    }

    fun disconnect(reason: AdbStatus = AdbStatus.STOPPED) {
        refreshJob?.cancel()
        connectJob?.cancel()
        clearConnection()
        state.value = reason
    }

    fun service(expected: ReadMode): IReadStorage {
        val current = remote ?: throw SecurityException(appText(Msg.pc_shizuku_disconnected))
        if (expected != current.mode || expected != launchMode.value) throw SecurityException(appText(Msg.pc_shizuku_mode_changed))
        if (!current.worker.asBinder().isBinderAlive || !allowed(expected, current.server) || current !== remote) {
            main.post { if (remote === current) disconnect(AdbStatus.DENIED) }
            throw SecurityException(appText(Msg.pc_shizuku_access_lost))
        }
        return current.worker
    }
}
