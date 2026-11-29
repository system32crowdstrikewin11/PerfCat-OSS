package com.perfcat.app.root

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process as AndroidProcess
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import kotlin.system.exitProcess

/**
 * Shizuku UserService running inside Shizuku's privileged process (ADB Shell UID 2000 or Root UID 0).
 * Implemented directly on top of android.os.Binder so zero external `aidl` build-tool binary is needed.
 */
class PerfCatShizukuService() : Binder() {

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    private class ShChannel {
        private val lock = Any()
        private var proc: java.lang.Process? = null
        private var writer: BufferedWriter? = null
        private var reader: BufferedReader? = null

        private fun ensure(): Boolean {
            if (proc?.isAlive == true && writer != null && reader != null) return true
            closeLocked()
            return try {
                val pb = ProcessBuilder("sh")
                pb.redirectErrorStream(true)
                val p = pb.start()
                proc = p
                writer = BufferedWriter(OutputStreamWriter(p.outputStream))
                reader = BufferedReader(InputStreamReader(p.inputStream))
                true
            } catch (_: Exception) {
                closeLocked()
                false
            }
        }

        fun closeLocked() {
            try { writer?.close() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            try { proc?.destroy() } catch (_: Exception) {}
            writer = null; reader = null; proc = null
        }

        fun exec(command: String): String {
            synchronized(lock) {
                if (!ensure()) return ""
                val sentinel = "__PCS_${UUID.randomUUID().toString().replace("-", "").take(12)}__"
                return try {
                    val w = writer!!
                    val r = reader!!
                    w.write(command)
                    w.newLine()
                    w.write("printf '\\n%s\\n' '$sentinel'")
                    w.newLine()
                    w.flush()
                    val sb = StringBuilder(2048)
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line == sentinel) break
                        // Cap Binder IPC payload at 180 KB so large dumpsys outputs never trigger TransactionTooLargeException!
                        if (sb.length < MAX_IPC_CHARS) {
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(line)
                        }
                    }
                    sb.toString().trimEnd('\n', '\r')
                } catch (_: Exception) {
                    closeLocked()
                    ""
                }
            }
        }
    }

    private val mainSh = ShChannel()
    private val fpsSh = ShChannel()

    private val nativeLock = Any()
    private var nativeProc: java.lang.Process? = null
    private var nativeWriter: BufferedWriter? = null
    private var nativeReader: BufferedReader? = null
    private var nativeFailed = false

    private fun closeNativeLocked() {
        try { nativeWriter?.close() } catch (_: Exception) {}
        try { nativeReader?.close() } catch (_: Exception) {}
        try { nativeProc?.destroy() } catch (_: Exception) {}
        nativeWriter = null; nativeReader = null; nativeProc = null
    }

    private fun requestNative(binPath: String, cmd: String): String? {
        synchronized(nativeLock) {
            if (nativeFailed || binPath.isBlank()) return null
            if (nativeProc?.isAlive != true || nativeWriter == null || nativeReader == null) {
                closeNativeLocked()
                try {
                    val staged = "/data/local/tmp/perfcat_native_shizuku"
                    val launch = "if [ -x '$binPath' ]; then exec '$binPath'; fi; cp -f '$binPath' '$staged' 2>/dev/null; chmod 0755 '$staged' 2>/dev/null; exec '$staged'"
                    val pb = ProcessBuilder("sh", "-c", launch)
                    pb.redirectErrorStream(false)
                    val p = pb.start()
                    val w = BufferedWriter(OutputStreamWriter(p.outputStream))
                    val r = BufferedReader(InputStreamReader(p.inputStream))
                    w.write("INIT\n")
                    w.flush()
                    var ok = false
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line == "@@END@@") { ok = true; break }
                    }
                    if (!ok || !p.isAlive) {
                        try { p.destroy() } catch (_: Exception) {}
                        nativeFailed = true
                        return null
                    }
                    nativeProc = p; nativeWriter = w; nativeReader = r
                } catch (_: Exception) {
                    closeNativeLocked()
                    nativeFailed = true
                    return null
                }
            }
            return try {
                val w = nativeWriter!!
                val r = nativeReader!!
                w.write(cmd)
                w.newLine()
                w.flush()
                val sb = StringBuilder(2048)
                while (true) {
                    val line = r.readLine() ?: run {
                        closeNativeLocked()
                        return null
                    }
                    if (line == "@@END@@") break
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
                sb.toString()
            } catch (_: Exception) {
                closeNativeLocked()
                null
            }
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return when (code) {
            TX_DESTROY -> {
                mainSh.closeLocked()
                fpsSh.closeLocked()
                closeNativeLocked()
                reply?.writeNoException()
                Thread {
                    try { Thread.sleep(40) } catch (_: Exception) {}
                    exitProcess(0)
                }.start()
                true
            }
            TX_GET_UID -> {
                data.enforceInterface(DESCRIPTOR)
                reply?.writeNoException()
                reply?.writeInt(AndroidProcess.myUid())
                true
            }
            TX_EXEC -> {
                data.enforceInterface(DESCRIPTOR)
                val cmd = data.readString().orEmpty()
                val out = mainSh.exec(cmd)
                reply?.writeNoException()
                reply?.writeString(out)
                true
            }
            TX_EXEC_FPS -> {
                data.enforceInterface(DESCRIPTOR)
                val cmd = data.readString().orEmpty()
                val out = fpsSh.exec(cmd)
                reply?.writeNoException()
                reply?.writeString(out)
                true
            }
            TX_READ_FILE -> {
                data.enforceInterface(DESCRIPTOR)
                val path = data.readString().orEmpty()
                val out = try {
                    val f = File(path)
                    if (f.canRead()) f.readText().trim() else ""
                } catch (_: Exception) {
                    ""
                }
                reply?.writeNoException()
                reply?.writeString(out)
                true
            }
            TX_NATIVE_REQ -> {
                data.enforceInterface(DESCRIPTOR)
                val binPath = data.readString().orEmpty()
                val cmd = data.readString().orEmpty()
                val out = requestNative(binPath, cmd)
                reply?.writeNoException()
                if (out != null) {
                    reply?.writeInt(1)
                    reply?.writeString(out)
                } else {
                    reply?.writeInt(0)
                }
                true
            }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    companion object {
        const val DESCRIPTOR = "com.perfcat.app.root.IPerfCatShizukuService"
        const val MAX_IPC_CHARS = 180_000
        const val TX_GET_UID = IBinder.FIRST_CALL_TRANSACTION + 0
        const val TX_EXEC = IBinder.FIRST_CALL_TRANSACTION + 1
        const val TX_EXEC_FPS = IBinder.FIRST_CALL_TRANSACTION + 2
        const val TX_READ_FILE = IBinder.FIRST_CALL_TRANSACTION + 3
        const val TX_NATIVE_REQ = IBinder.FIRST_CALL_TRANSACTION + 4
        // Shizuku UserService destroy transaction code = FIRST_CALL_TRANSACTION + 16777114 = 16777115
        const val TX_DESTROY = IBinder.FIRST_CALL_TRANSACTION + 16777114
    }
}
