package com.perfcat.app.root

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Manages the persistent pure-C telemetry binary (libperfcat_native.so).
 * - In Root mode: launches directly via `su -c`.
 * - In Shizuku mode: routes through ShizukuBridge's privileged UserService (UID 2000).
 */
object NativeBridge {
    private val lock = Any()
    @Volatile private var binSrcPath: String? = null
    @Volatile private var activeRoot: Boolean = false
    @Volatile private var activeShizuku: Boolean = false
    @Volatile private var rootFailedOnce: Boolean = false

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    fun init(nativeLibDir: String?) {
        if (nativeLibDir.isNullOrBlank()) return
        val f = File(nativeLibDir, "libperfcat_native.so")
        if (f.exists()) binSrcPath = f.absolutePath
    }

    fun isUsingNative(): Boolean = when (RootShell.activeMode()) {
        PrivilegeMode.ROOT -> activeRoot && process?.isAlive == true
        PrivilegeMode.SHIZUKU -> activeShizuku && ShizukuBridge.isConnected()
        PrivilegeMode.ADB -> AdbBridge.isConnected()
        PrivilegeMode.BASIC -> false
    }

    fun resetForModeSwitch() {
        synchronized(lock) {
            closeRootLocked()
            activeShizuku = false
            rootFailedOnce = false
        }
    }

    private fun ensureRootStarted(): Boolean {
        if (process?.isAlive == true && writer != null && reader != null) return true
        if (rootFailedOnce) return false
        val src = binSrcPath ?: return false
        closeRootLocked()

        val staged = "/data/local/tmp/perfcat_native"
        val launchCmd = "if [ -x '$src' ]; then exec '$src'; fi; cp -f '$src' '$staged' 2>/dev/null; chmod 0755 '$staged' 2>/dev/null; exec '$staged'"
        return try {
            val pb = ProcessBuilder("su", "-c", launchCmd)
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
            if (ok && p.isAlive) {
                process = p; writer = w; reader = r; activeRoot = true
                true
            } else {
                try { p.destroy() } catch (_: Exception) {}
                rootFailedOnce = true
                activeRoot = false
                false
            }
        } catch (_: Exception) {
            closeRootLocked()
            rootFailedOnce = true
            activeRoot = false
            false
        }
    }

    private fun closeRootLocked() {
        try { writer?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        writer = null; reader = null; process = null; activeRoot = false
    }

    fun requestRootOnly(cmd: String): String? {
        synchronized(lock) {
            if (!ensureRootStarted()) return null
            return try {
                val w = writer!!
                val r = reader!!
                w.write(cmd)
                w.newLine()
                w.flush()
                val sb = StringBuilder(2048)
                while (true) {
                    val line = r.readLine() ?: run {
                        closeRootLocked()
                        return null
                    }
                    if (line == "@@END@@") break
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
                sb.toString()
            } catch (_: Exception) {
                closeRootLocked()
                null
            }
        }
    }

    fun request(cmd: String): String? {
        return when (RootShell.activeMode()) {
            PrivilegeMode.ROOT -> requestRootOnly(cmd)
            PrivilegeMode.SHIZUKU -> {
                val src = binSrcPath ?: return null
                val out = ShizukuBridge.nativeRequest(src, cmd)
                activeShizuku = out != null
                out
            }
            PrivilegeMode.ADB -> AdbBridge.nativeRequest(cmd)
            PrivilegeMode.BASIC -> null
        }
    }

    fun readFile(path: String): String? = request("READ $path")?.trim()

    fun writeFile(path: String, value: String): Boolean? {
        if (!RootShell.isRootMode()) return false
        val resp = requestRootOnly("WRITE $path $value") ?: return null
        return resp.trim() == "OK"
    }
}
