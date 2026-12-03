package com.perfcat.app.root

import java.io.File

enum class TerminalBackend(val label: String, val prompt: String) {
    BUSYBOX_ROOT("BusyBox / Root", "root@busybox #"),
    SHIZUKU("Shizuku", "shell@shizuku \$"),
    ADB("ADB Shell", "shell@adb \$"),
    BASIC("Basic Shell", "app@basic \$")
}

data class BusyBoxInfo(
    val available: Boolean = false,
    val path: String = "",
    val versionLine: String = ""
)

object ShellTerminalEngine {
    private val BUSYBOX_PATHS = listOf(
        "/data/adb/magisk/busybox",
        "/data/adb/ksu/bin/busybox",
        "/data/adb/ap/bin/busybox",
        "/data/adb/modules/busybox-ndk/system/xbin/busybox",
        "/system/xbin/busybox",
        "/system/bin/busybox",
        "/vendor/bin/busybox"
    )

    @Volatile private var cachedBb: BusyBoxInfo? = null

    fun detectBusyBox(forceRefresh: Boolean = false): BusyBoxInfo {
        if (!forceRefresh && cachedBb != null) return cachedBb!!
        val info = if (RootShell.isRootMode()) {
            val probe = buildString {
                for (p in BUSYBOX_PATHS) appendLine("[ -x '$p' ] && echo '$p' && exit 0")
                appendLine("which busybox 2>/dev/null | head -n 1")
            }
            val found = RootShell.exec(probe).lines().firstOrNull { it.trim().startsWith("/") }?.trim().orEmpty()
            if (found.isNotEmpty()) {
                val ver = RootShell.exec("'$found' 2>&1 | head -n 1").trim()
                BusyBoxInfo(true, found, ver)
            } else {
                BusyBoxInfo(false, "", "")
            }
        } else {
            val local = BUSYBOX_PATHS.firstOrNull { f ->
                try { File(f).canExecute() } catch (_: Throwable) { false }
            }.orEmpty()
            if (local.isNotEmpty()) {
                val (_, ver) = execBasic("'$local' 2>&1 | head -n 1")
                BusyBoxInfo(true, local, ver.lines().firstOrNull().orEmpty())
            } else {
                BusyBoxInfo(false, "", "")
            }
        }
        cachedBb = info
        return info
    }

    /** Executes an unprivileged `/system/bin/sh` command inside the app's own sandbox (zero Root/Shizuku/ADB). */
    fun execBasic(command: String): Pair<Int, String> {
        return try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", command)
            pb.redirectErrorStream(true)
            val p = pb.start()
            val out = p.inputStream.bufferedReader().use { it.readText() }
            val rc = p.waitFor()
            rc to out.trimEnd('\n', '\r')
        } catch (e: Throwable) {
            -1 to "Error: ${e.message}"
        }
    }

    fun execute(backend: TerminalBackend, command: String): Pair<Int, String> {
        val cmd = command.trim()
        if (cmd.isEmpty()) return 0 to ""
        val withGlobalBin = "export PATH=\"/data/local/bin:\$PATH\"; $cmd"
        return when (backend) {
            TerminalBackend.BASIC -> execBasic(withGlobalBin)
            TerminalBackend.SHIZUKU -> {
                if (!ShizukuBridge.isConnected()) -1 to "Shizuku UserService is not connected. Start Shizuku and bind it in Settings."
                else ShizukuBridge.execWithExitCode(withGlobalBin)
            }
            TerminalBackend.ADB -> {
                if (!AdbBridge.isConnected()) -1 to "ADB shell daemon is not running. Open 'ADB / Wireless' in Menu to start it."
                else AdbBridge.execWithExitCode(withGlobalBin)
            }
            TerminalBackend.BUSYBOX_ROOT -> {
                if (!RootShell.isRootMode()) {
                    -1 to "Root access (su) is not active. Switch to Shizuku, ADB, or Basic Shell."
                } else {
                    val bb = detectBusyBox()
                    val wrapped = if (bb.available) {
                        val bbDir = bb.path.substringBeforeLast('/')
                        "export PATH=\"/data/local/bin:$bbDir:\$PATH\"; alias bb='${bb.path}'; $cmd"
                    } else {
                        withGlobalBin
                    }
                    RootShell.execWithExitCode(wrapped)
                }
            }
        }
    }
}
