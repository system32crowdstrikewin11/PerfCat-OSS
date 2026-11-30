package com.perfcat.app.root

import com.perfcat.app.PerfCatApp
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

class SuChannel {
    private val lock = Any()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    fun isAlive(): Boolean = process?.isAlive == true

    private fun ensureShell(): Boolean {
        if (process != null && process!!.isAlive && writer != null && reader != null) return true
        closeLocked()
        return try {
            val pb = ProcessBuilder("su")
            pb.redirectErrorStream(true)
            val p = pb.start()
            process = p
            writer = BufferedWriter(OutputStreamWriter(p.outputStream))
            reader = BufferedReader(InputStreamReader(p.inputStream))
            true
        } catch (_: Exception) {
            closeLocked()
            false
        }
    }

    fun close() {
        synchronized(lock) { closeLocked() }
    }

    private fun closeLocked() {
        try { writer?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        writer = null; reader = null; process = null
    }

    fun exec(command: String): String {
        synchronized(lock) {
            if (!ensureShell()) return ""
            val sentinel = "__PC_${UUID.randomUUID().toString().replace("-", "").take(12)}__"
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
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
                sb.toString().trimEnd('\n', '\r')
            } catch (_: Exception) {
                closeLocked()
                ""
            }
        }
    }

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
}

object RootShell {
    private val frameworkCh = SuChannel()
    private val fpsCh = SuChannel()

    @Volatile private var hasRoot = false
    @Volatile private var lastRootProbeMs = 0L
    @Volatile private var cachedMode: PrivilegeMode = PrivilegeMode.BASIC

    private fun preferredMode(): String = try {
        PerfCatApp.instance.prefs.preferredMode
    } catch (_: Throwable) {
        "auto"
    }

    fun invalidatePrivilegeCache() {
        hasRoot = false
        lastRootProbeMs = 0L
        cachedMode = PrivilegeMode.BASIC
        NativeBridge.resetForModeSwitch()
        MtkHardware.resetProbe()
    }

    private fun probeRootInternal(): Boolean {
        if (hasRoot && (NativeBridge.requestRootOnly("READ /proc/uptime") != null || frameworkCh.isAlive())) {
            return true
        }
        val now = System.currentTimeMillis()
        if (!hasRoot && lastRootProbeMs > 0L && (now - lastRootProbeMs) < 4000L) {
            return false
        }
        lastRootProbeMs = now
        if (NativeBridge.requestRootOnly("READ /proc/uptime") != null) {
            hasRoot = true
            return true
        }
        val out = frameworkCh.exec("id -u")
        hasRoot = out.trim() == "0"
        return hasRoot
    }

    /**
     * Resolves active privilege backend respecting user preference:
     * - "basic": Forces zero-root / zero-Shizuku Basic Mode.
     * - "shizuku": Forces non-root Shizuku mode (falls back to Basic Mode until connected).
     * - "root": Root only (falls back to Basic Mode if su unavailable).
     * - "auto": Root -> Shizuku -> Basic Mode.
     */
    fun activeMode(): PrivilegeMode {
        val pref = preferredMode()
        val resolved = when (pref) {
            "basic" -> PrivilegeMode.BASIC
            "adb" -> if (AdbBridge.isConnected()) PrivilegeMode.ADB else PrivilegeMode.BASIC
            "shizuku" -> {
                if (ShizukuBridge.isConnected()) PrivilegeMode.SHIZUKU
                else {
                    ShizukuBridge.bindIfNeeded()
                    if (ShizukuBridge.isConnected()) PrivilegeMode.SHIZUKU else PrivilegeMode.BASIC
                }
            }
            "root" -> if (probeRootInternal()) PrivilegeMode.ROOT else PrivilegeMode.BASIC
            else -> {
                if (probeRootInternal()) {
                    PrivilegeMode.ROOT
                } else {
                    ShizukuBridge.bindIfNeeded()
                    when {
                        ShizukuBridge.isConnected() -> PrivilegeMode.SHIZUKU
                        AdbBridge.isConnected() -> PrivilegeMode.ADB
                        else -> PrivilegeMode.BASIC
                    }
                }
            }
        }
        if (resolved != cachedMode) {
            cachedMode = resolved
            MtkHardware.resetProbe()
        }
        return resolved
    }

    /** True ONLY when actual Root mode (UID 0, not forced Shizuku/Basic) is active. */
    fun isRootMode(): Boolean = activeMode() == PrivilegeMode.ROOT

    /** True when EITHER Root OR Shizuku is active (used by privileged telemetry, SurfaceFlinger FPS & tools). */
    fun isRootAvailable(): Boolean = activeMode() != PrivilegeMode.BASIC

    fun hasPrivilegedAccess(): Boolean = activeMode() != PrivilegeMode.BASIC

    fun exec(command: String): String = when (activeMode()) {
        PrivilegeMode.ROOT -> frameworkCh.exec(command)
        PrivilegeMode.SHIZUKU -> ShizukuBridge.exec(command)
        PrivilegeMode.ADB -> AdbBridge.exec(command)
        PrivilegeMode.BASIC -> ""
    }

    fun execWithExitCode(command: String): Pair<Int, String> = when (activeMode()) {
        PrivilegeMode.ROOT -> frameworkCh.execWithExitCode(command)
        PrivilegeMode.SHIZUKU -> ShizukuBridge.execWithExitCode(command)
        PrivilegeMode.ADB -> AdbBridge.execWithExitCode(command)
        PrivilegeMode.BASIC -> -1 to ""
    }

    fun execFps(command: String): String = when (activeMode()) {
        PrivilegeMode.ROOT -> fpsCh.exec(command)
        PrivilegeMode.SHIZUKU -> ShizukuBridge.execFps(command)
        PrivilegeMode.ADB -> AdbBridge.execFps(command)
        PrivilegeMode.BASIC -> ""
    }

    /** Strictly Root-only: master mount namespace (`su -mm -c`). Disabled in Shizuku & Basic modes. */
    fun execMasterMount(command: String): Pair<Int, String> {
        if (!isRootMode()) return -1 to "Root required"
        val variants = listOf(
            arrayOf("su", "-mm", "-c", command),
            arrayOf("su", "--mount-master", "-c", command),
            arrayOf("su", "-c", command)
        )
        for (argv in variants) {
            try {
                val pb = ProcessBuilder(*argv)
                pb.redirectErrorStream(true)
                val p = pb.start()
                val out = p.inputStream.bufferedReader().use { it.readText() }
                val code = p.waitFor()
                if (code == 0 || argv === variants.last()) return code to out.trim()
            } catch (_: Exception) {}
        }
        return -1 to "su -mm failed"
    }

    fun readFile(path: String): String {
        NativeBridge.readFile(path)?.let { if (it.isNotEmpty()) return it }
        return when (activeMode()) {
            PrivilegeMode.ROOT -> frameworkCh.exec("cat '$path' 2>/dev/null").trim()
            PrivilegeMode.SHIZUKU -> {
                val fast = ShizukuBridge.readFile(path)
                if (fast.isNotEmpty()) fast else ShizukuBridge.exec("cat '$path' 2>/dev/null").trim()
            }
            PrivilegeMode.ADB -> AdbBridge.readFile(path).ifEmpty { AdbBridge.exec("cat '$path' 2>/dev/null").trim() }
            PrivilegeMode.BASIC -> try {
                val f = File(path)
                if (f.canRead()) f.readText().trim() else ""
            } catch (_: Exception) { "" }
        }
    }

    /** Strictly Root-only: kernel/sysfs writes are blocked in Shizuku & Basic modes. */
    fun writeFile(path: String, value: String): Boolean {
        if (!isRootMode()) return false
        NativeBridge.writeFile(path, value)?.let { return it }
        val escaped = value.replace("'", "'\\''")
        val (rc, _) = frameworkCh.execWithExitCode("chmod 0644 '$path' 2>/dev/null; echo '$escaped' > '$path'")
        return rc == 0
    }

    fun grantOverlayPermissions(packageName: String) {
        if (!hasPrivilegedAccess()) return
        exec("""
            appops set '$packageName' SYSTEM_ALERT_WINDOW allow 2>/dev/null
            pm grant '$packageName' android.permission.POST_NOTIFICATIONS 2>/dev/null
        """.trimIndent())
    }
}
