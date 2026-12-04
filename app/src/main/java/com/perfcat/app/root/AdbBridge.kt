package com.perfcat.app.root

import android.content.Context
import com.perfcat.app.PerfCatApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

data class AdbDaemonState(
    val connected: Boolean = false,
    val uid: Int = -1,
    val port: Int = AdbBridge.BASE_PORT,
    val scriptPath: String = "",
    val localIp: String = ""
)

/**
 * Direct USB ADB & On-Device Wireless ADB elevation backend (UID 2000) without needing Shizuku or Root:
 * - Uses dedicated loopback port range `47891..47899` (auto-advances if busy) + per-install 24-char auth token
 *   so it NEVER conflicts with Shizuku, adbd, or other local services.
 */
object AdbBridge {
    const val BASE_PORT = 47891
    private const val PORT_RANGE_END = 47899

    private val lock = Any()
    private val _state = MutableStateFlow(AdbDaemonState())
    val state: StateFlow<AdbDaemonState> = _state.asStateFlow()

    @Volatile private var lastProbeMs = 0L
    @Volatile private var lastAlive = false
    @Volatile private var activePort = BASE_PORT
    @Volatile private var cachedUid = -1
    @Volatile private var scriptFilePath = "/sdcard/Android/data/com.perfcat.app/files/start_adb.sh"
    @Volatile private var portFilePath = "/sdcard/Android/data/com.perfcat.app/files/adb_port"

    fun getLocalWifiIp(): String {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress.orEmpty()
                        if (ip.isNotBlank()) return ip
                    }
                }
            }
            ""
        } catch (_: Throwable) {
            ""
        }
    }

    fun prepareStartScript(context: Context): String {
        val prefs = PerfCatApp.instance.prefs
        val token = prefs.adbAuthToken
        val nativeLib = File(context.applicationInfo.nativeLibraryDir, "libperfcat_native.so").absolutePath
        val extDir = context.getExternalFilesDir(null) ?: context.filesDir
        val outFile = File(extDir, "start_adb.sh")
        val pf = File(extDir, "adb_port")
        portFilePath = pf.absolutePath

        val script = """
            #!/system/bin/sh
            # PerfCat USB / Wireless ADB Elevation & Launcher Script (non-conflicting port 47891..47899)
            PKG="com.perfcat.app"
            PORT="$BASE_PORT"
            TOKEN="$token"
            SRC="$nativeLib"
            DST="/data/local/tmp/perfcat_adb_native"
            PFILE="$portFilePath"

            echo "[PerfCat] Granting overlay, notification & WRITE_SECURE_SETTINGS permissions..."
            appops set "${'$'}PKG" SYSTEM_ALERT_WINDOW allow 2>/dev/null
            pm grant "${'$'}PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null
            pm grant "${'$'}PKG" android.permission.WRITE_SECURE_SETTINGS 2>/dev/null
            settings put global adb_allowed_connection_time 0 2>/dev/null
            dumpsys deviceidle whitelist +"${'$'}PKG" >/dev/null 2>&1

            echo "[PerfCat] Starting ADB telemetry & shell daemon on 127.0.0.1:${'$'}PORT+ (uid=${'$'}(id -u))..."
            pkill -f "perfcat_adb_native" 2>/dev/null
            rm -f "${'$'}PFILE" 2>/dev/null
            if [ -f "${'$'}SRC" ]; then
              cp -f "${'$'}SRC" "${'$'}DST" && chmod 0755 "${'$'}DST"
            fi
            if [ -x "${'$'}DST" ]; then
              nohup "${'$'}DST" --adb-server "${'$'}PORT" "${'$'}TOKEN" "${'$'}PFILE" >/dev/null 2>&1 </dev/null &
              sleep 1
              BOUND="${'$'}(cat "${'$'}PFILE" 2>/dev/null)"
              echo "[PerfCat] ADB daemon started on 127.0.0.1:${'$'}{BOUND:-${'$'}PORT}!"
            else
              echo "[PerfCat] ERROR: Native binary not found at ${'$'}SRC"
            fi
            if [ "${'$'}1" != "--no-launch" ]; then
              am start -n "${'$'}PKG/.ui.MainActivity" >/dev/null 2>&1
            fi
            echo "[PerfCat] Done."
        """.trimIndent() + "\n"

        try {
            outFile.writeText(script)
            scriptFilePath = outFile.absolutePath
        } catch (_: Throwable) {}

        _state.value = _state.value.copy(scriptPath = scriptFilePath, localIp = getLocalWifiIp())
        return scriptFilePath
    }

    fun getUsbAdbCommand(): String = "adb shell sh $scriptFilePath"
    fun getLaunchOnlyCommand(): String = "adb shell am start -n com.perfcat.app/.ui.MainActivity"

    fun isConnected(): Boolean {
        if (lastAlive) return true
        val now = System.currentTimeMillis()
        if (now - lastProbeMs < 3500L) return false
        return probeNow()
    }

    private fun readPublishedPort(): Int? {
        return try {
            val f = File(portFilePath)
            if (f.exists() && f.canRead()) f.readText().trim().toIntOrNull()?.takeIf { it in BASE_PORT..PORT_RANGE_END } else null
        } catch (_: Throwable) {
            null
        }
    }

    fun probeNow(): Boolean {
        lastProbeMs = System.currentTimeMillis()
        val candidates = LinkedHashSet<Int>()
        readPublishedPort()?.let { candidates.add(it) }
        candidates.add(activePort)
        for (p in BASE_PORT..PORT_RANGE_END) candidates.add(p)

        var foundPort = -1
        var foundUid = -1
        for (p in candidates) {
            val out = sendCommandOnPort(p, "INIT", timeoutMs = 600)
            if (out != null && out.contains("uid=")) {
                foundPort = p
                foundUid = out.lines().firstOrNull { it.startsWith("uid=") }?.removePrefix("uid=")?.trim()?.toIntOrNull() ?: 2000
                break
            }
        }

        if (foundPort > 0) {
            activePort = foundPort
            lastAlive = true
            cachedUid = foundUid
            try { PerfCatApp.instance.prefs.adbPairedOnce = true } catch (_: Throwable) {}
        } else {
            lastAlive = false
            cachedUid = -1
        }
        _state.value = AdbDaemonState(
            connected = lastAlive,
            uid = cachedUid,
            port = activePort,
            scriptPath = scriptFilePath,
            localIp = getLocalWifiIp()
        )
        return lastAlive
    }

    fun stopDaemon(): Boolean {
        val out = sendCommandOnPort(activePort, "STOP_SERVER", timeoutMs = 1000)
        lastAlive = false
        cachedUid = -1
        _state.value = _state.value.copy(connected = false, uid = -1)
        return out != null
    }

    private fun sendCommandOnPort(port: Int, cmd: String, timeoutMs: Int): String? {
        val token = try { PerfCatApp.instance.prefs.adbAuthToken } catch (_: Throwable) { return null }
        synchronized(lock) {
            var sock: Socket? = null
            return try {
                sock = Socket()
                sock.connect(InetSocketAddress("127.0.0.1", port), 350)
                sock.soTimeout = timeoutMs
                val w = BufferedWriter(OutputStreamWriter(sock.getOutputStream()))
                val r = BufferedReader(InputStreamReader(sock.getInputStream()))
                w.write("AUTH $token\n")
                w.write("$cmd\n")
                w.write("QUIT\n")
                w.flush()
                val sb = StringBuilder(2048)
                while (true) {
                    val line = r.readLine() ?: break
                    if (line == "@@END@@") break
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
                sb.toString()
            } catch (_: Throwable) {
                null
            } finally {
                try { sock?.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun sendCommand(cmd: String, timeoutMs: Int = 3500): String? {
        val res = sendCommandOnPort(activePort, cmd, timeoutMs)
        if (res == null) lastAlive = false
        return res
    }

    fun nativeRequest(cmd: String): String? = sendCommand(cmd, timeoutMs = 2500)
    fun readFile(path: String): String = sendCommand("READ $path", timeoutMs = 1500)?.trim().orEmpty()

    fun exec(command: String): String {
        val singleLine = command.replace("\r", "").replace("\n", "; ")
        return sendCommand("EXEC $singleLine", timeoutMs = 6000)?.trimEnd('\n', '\r').orEmpty()
    }

    fun execFps(command: String): String = exec(command)

    fun execWithExitCode(command: String): Pair<Int, String> {
        val marker = "__RC__:"
        val raw = exec("$command; printf '\\n%s%d\\n' '$marker' \$?")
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

    fun toggleWirelessAdbViaRoot(enable: Boolean): Pair<Boolean, String> {
        if (!RootShell.isRootMode()) return false to "Root required to toggle adbd TCP/IP directly"
        val port = if (enable) "5555" else "-1"
        val (rc, _) = RootShell.execWithExitCode("setprop service.adb.tcp.port $port && stop adbd && start adbd")
        val ip = getLocalWifiIp().ifBlank { "<device-ip>" }
        return if (rc == 0) {
            true to if (enable) "Wireless ADB enabled at $ip:5555" else "Wireless ADB TCP/IP disabled"
        } else {
            false to "Failed to restart adbd"
        }
    }

    fun isWirelessAdbTcpActive(): Boolean {
        val port = if (RootShell.hasPrivilegedAccess()) {
            RootShell.exec("getprop service.adb.tcp.port 2>/dev/null").trim()
        } else ""
        return port.toIntOrNull()?.let { it > 0 } == true
    }
}
