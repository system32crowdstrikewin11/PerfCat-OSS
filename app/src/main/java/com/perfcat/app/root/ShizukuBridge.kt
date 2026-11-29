package com.perfcat.app.root

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

data class ShizukuState(
    val binderAlive: Boolean = false,
    val permissionGranted: Boolean = false,
    val serviceBound: Boolean = false,
    val uid: Int = -1
)

object ShizukuBridge {
    const val REQUEST_CODE_SHIZUKU = 6001

    private val _state = MutableStateFlow(ShizukuState())
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    @Volatile private var remoteBinder: IBinder? = null
    @Volatile private var binding: Boolean = false
    @Volatile private var listenersAttached: Boolean = false
    @Volatile private var appContext: Context? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshState()
        if (isPermissionGranted()) bindIfNeeded()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        remoteBinder = null
        binding = false
        _state.value = ShizukuState(binderAlive = false, permissionGranted = false, serviceBound = false, uid = -1)
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
        if (reqCode == REQUEST_CODE_SHIZUKU) {
            refreshState()
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                bindIfNeeded()
            }
        }
    }

    private val userServiceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binding = false
            if (service != null && service.pingBinder()) {
                remoteBinder = service
                val uid = queryRemoteUid(service)
                _state.value = ShizukuState(
                    binderAlive = true,
                    permissionGranted = true,
                    serviceBound = true,
                    uid = uid
                )
            } else {
                remoteBinder = null
                refreshState()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteBinder = null
            binding = false
            refreshState()
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (!listenersAttached) {
            listenersAttached = true
            try {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionListener)
            } catch (_: Throwable) {}
        }
        refreshState()
        if (isBinderAlive() && isPermissionGranted()) {
            bindIfNeeded()
        }
    }

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun isPermissionGranted(): Boolean = try {
        if (!isBinderAlive() || Shizuku.isPreV11()) false
        else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun isConnected(): Boolean {
        val b = remoteBinder ?: return false
        return try {
            b.isBinderAlive && b.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun refreshState() {
        val alive = isBinderAlive()
        val perm = if (alive) isPermissionGranted() else false
        val bound = alive && perm && isConnected()
        val uid = if (bound) _state.value.uid.takeIf { it >= 0 } ?: queryRemoteUid(remoteBinder) else -1
        _state.value = ShizukuState(alive, perm, bound, uid)
    }

    fun requestPermission(): Boolean {
        return try {
            if (!isBinderAlive()) return false
            if (Shizuku.isPreV11()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindIfNeeded()
                return true
            }
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun bindIfNeeded() {
        val ctx = appContext ?: return
        if (isConnected() || binding) return
        if (!isBinderAlive() || !isPermissionGranted()) return
        binding = true
        try {
            val args = Shizuku.UserServiceArgs(
                ComponentName(ctx.packageName, PerfCatShizukuService::class.java.name)
            )
                .daemon(false)
                .tag("perfcat_shizuku_v6")
                .processNameSuffix("shizuku_svc")
                .debuggable(true)
                .version(1)
            Shizuku.bindUserService(args, userServiceConn)
        } catch (_: Throwable) {
            binding = false
        }
    }

    private fun queryRemoteUid(binder: IBinder?): Int {
        if (binder == null) return -1
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(PerfCatShizukuService.DESCRIPTOR)
            binder.transact(PerfCatShizukuService.TX_GET_UID, data, reply, 0)
            reply.readException()
            reply.readInt()
        } catch (_: Throwable) {
            -1
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun transactString(txCode: Int, arg: String): String {
        val binder = remoteBinder ?: return ""
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(PerfCatShizukuService.DESCRIPTOR)
            data.writeString(arg)
            binder.transact(txCode, data, reply, 0)
            reply.readException()
            reply.readString().orEmpty()
        } catch (_: Throwable) {
            ""
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun exec(command: String): String = transactString(PerfCatShizukuService.TX_EXEC, command)

    fun execFps(command: String): String = transactString(PerfCatShizukuService.TX_EXEC_FPS, command)

    fun execWithExitCode(command: String): Pair<Int, String> {
        val marker = "__RC__:"
        val raw = exec("$command\nprintf '\\n%s%d\\n' '$marker' \$?")
        val lines = raw.lines()
        val last = lines.lastOrNull { it.startsWith(marker) }
        return if (last != null) {
            val code = last.removePrefix(marker).trim().toIntOrNull() ?: -1
            val idx = lines.lastIndexOf(last)
            code to lines.take(idx).joinToString("\n").trimEnd()
        } else {
            -1 to raw
        }
    }

    fun readFile(path: String): String = transactString(PerfCatShizukuService.TX_READ_FILE, path)

    fun nativeRequest(binPath: String, cmd: String): String? {
        val binder = remoteBinder ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(PerfCatShizukuService.DESCRIPTOR)
            data.writeString(binPath)
            data.writeString(cmd)
            binder.transact(PerfCatShizukuService.TX_NATIVE_REQ, data, reply, 0)
            reply.readException()
            if (reply.readInt() == 1) reply.readString() else null
        } catch (_: Throwable) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
