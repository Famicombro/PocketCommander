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
    private const val REQUEST = 153
    private val main = Handler(Looper.getMainLooper())
    private val state = MutableStateFlow(AdbStatus.STOPPED)
    val status = state.asStateFlow()
    private val launchMode = MutableStateFlow(ReadMode.ADB)
    val mode = launchMode.asStateFlow()
    private var requested = ReadMode.ADB
    private lateinit var packages: PackageManager
    private lateinit var args: Shizuku.UserServiceArgs
    private var binding: ServiceConnection? = null
    private var asking = false
    private var denied = false
    @Volatile private var remote: IReadStorage? = null

    fun initialize(context: Context) {
        if (::packages.isInitialized) return
        packages = context.applicationContext.packageManager
        args = Shizuku.UserServiceArgs(ComponentName(context, AdbReadService::class.java))
            .daemon(false).processNameSuffix("storage").version(4)
        Shizuku.addBinderDeadListener { disconnect(AdbStatus.STOPPED) }
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addRequestPermissionResultListener { code, result ->
            if (code == REQUEST && asking) {
                asking = false
                denied = result != PackageManager.PERMISSION_GRANTED
                refresh()
                if (!denied && requested == launchMode.value && allowed(requested)) bind()
            }
        }
        refresh()
    }

    // The high-level SDK can cache a positive result. Ask the live server on every operation.
    private fun allowed(expected: ReadMode): Boolean = try {
        expected != ReadMode.SU && Shizuku.pingBinder() && Shizuku.getUid() == expected.uid &&
            IShizukuService.Stub.asInterface(Shizuku.getBinder()).checkSelfPermission()
    } catch (_: Exception) { false }

    fun refresh() {
        val next = try {
            val running = Shizuku.pingBinder()
            val installed = running || try {
                packages.getApplicationInfo("moe.shizuku.privileged.api", 0)
                true
            } catch (_: PackageManager.NameNotFoundException) { false }
            val uid = if (running && android.os.Process.myUid() in 10000..19999) Shizuku.getUid() else -1
            val actual = if (uid == 0) ReadMode.SHIZUKU_ROOT else ReadMode.ADB
            if (launchMode.value != actual) {
                disconnect()
                denied = false
                launchMode.value = actual
            }
            adbStatus(installed, running, uid,
                if (running) Shizuku.getVersion() else -1, running && allowed(actual), denied,
                remote?.asBinder()?.isBinderAlive == true)
        } catch (_: Exception) { AdbStatus.STOPPED }
        if (next == AdbStatus.READY) state.value = next
        else if ((next == AdbStatus.AVAILABLE || next == AdbStatus.ROOT && allowed(requested)) &&
            binding != null && remote == null)
            state.value = AdbStatus.CONNECTING
        else if (binding != null) disconnect(next)
        else state.value = next
    }

    // Rebind an already authorized ADB session without ever requesting permission or Root.
    fun resumeGrantedAdb() {
        refresh()
        if (state.value != AdbStatus.AVAILABLE || launchMode.value != ReadMode.ADB || binding != null) return
        requested = ReadMode.ADB
        bind()
    }

    fun connect(expected: ReadMode) {
        refresh()
        if (asking || binding != null || expected != launchMode.value) return
        requested = expected
        if (state.value == AdbStatus.ROOT && allowed(expected)) return bind()
        when (state.value) {
            AdbStatus.ROOT, AdbStatus.NEED_PERMISSION, AdbStatus.DENIED -> try {
                if (Shizuku.shouldShowRequestPermissionRationale()) {
                    denied = true
                    state.value = AdbStatus.DENIED
                } else {
                    asking = true
                    Shizuku.requestPermission(REQUEST)
                }
            } catch (_: Exception) { disconnect(AdbStatus.FAILED) }
            AdbStatus.AVAILABLE -> bind()
            else -> Unit
        }
    }

    private fun bind() {
        if (!allowed(requested)) return disconnect(AdbStatus.DENIED)
        state.value = AdbStatus.CONNECTING
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (binding !== this) return
                if (!allowed(requested)) return disconnect(AdbStatus.DENIED)
                try {
                    val worker = IReadStorage.Stub.asInterface(binder)
                    if (worker.uid() != requested.uid) return disconnect(AdbStatus.FAILED)
                    remote = worker
                    binder.linkToDeath({ main.post { if (binding === this) disconnect(AdbStatus.FAILED) } }, 0)
                    state.value = AdbStatus.READY
                } catch (_: Exception) { disconnect(AdbStatus.FAILED) }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                if (binding === this) disconnect(AdbStatus.FAILED)
            }
        }
        binding = connection
        try {
            Shizuku.bindUserService(args, connection)
            main.postDelayed({
                if (binding === connection && remote == null) disconnect(AdbStatus.FAILED)
            }, 10000)
        } catch (_: Exception) { disconnect(AdbStatus.FAILED) }
    }

    fun disconnect(reason: AdbStatus = AdbStatus.STOPPED) {
        writePermits.disable(ReadMode.ADB)
        writePermits.disable(ReadMode.SHIZUKU_ROOT)
        val old = binding
        binding = null
        remote = null
        asking = false
        state.value = reason
        if (old != null && Shizuku.pingBinder()) {
            try { Shizuku.unbindUserService(args, old, true) } catch (_: Exception) { }
        }
    }

    fun service(expected: ReadMode): IReadStorage {
        val current = remote ?: throw SecurityException(appText(Msg.pc_shizuku_disconnected))
        if (expected != launchMode.value) throw SecurityException(appText(Msg.pc_shizuku_mode_changed))
        if (!current.asBinder().isBinderAlive || !allowed(expected)) {
            main.post { if (remote === current) disconnect(AdbStatus.DENIED) }
            throw SecurityException(appText(Msg.pc_shizuku_access_lost))
        }
        return current
    }
}
