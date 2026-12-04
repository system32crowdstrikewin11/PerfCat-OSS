package com.perfcat.app.adb

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.AdbBridge
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.ConnectException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLProtocolException

data class WirelessStartState(
    val running: Boolean = false,
    val succeeded: Boolean = false,
    val discoveredConnectPort: Int = -1,
    val log: String = ""
)

/**
 * On-device Wireless Debugging starter & instant self-reconnect engine (Shizuku-grade mDNS + TLS 1.3):
 * - Uses PerfCat's own `perfcat` RSA key and dedicated loopback daemon port range 47891..47899.
 * - When `WRITE_SECURE_SETTINGS` is granted (auto-granted on first ADB connect), automatically
 *   enables `adb_wifi_enabled`, `adb_enabled`, and disables 7-day key expiry (`adb_allowed_connection_time=0`),
 *   allowing zero-tap self-start on app launch/resume and after reboot (Android 13+).
 */
object PerfCatWirelessStarter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(WirelessStartState())
    val state: StateFlow<WirelessStartState> = _state.asStateFlow()

    @Volatile private var lastAutoAttemptMs = 0L

    private fun readPropInt(prop: String): Int {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("getprop", prop))
            val s = p.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
            p.waitFor()
            s.toIntOrNull() ?: -1
        } catch (_: Throwable) {
            -1
        }
    }

    fun getLegacyAdbTcpPort(): Int {
        val p1 = readPropInt("service.adb.tcp.port")
        if (p1 > 0) return p1
        return readPropInt("persist.adb.tcp.port")
    }

    fun hasWriteSecureSettings(context: Context): Boolean {
        return try {
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun isWirelessDebuggingEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Mirrors Shizuku's `AdbDialogFragment` / `BootCompleteReceiver`:
     * If `WRITE_SECURE_SETTINGS` is granted, turns Wireless Debugging ON and disables the 7-day key expiry.
     */
    fun enableWirelessDebuggingIfPermitted(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        return try {
            val cr = context.contentResolver
            Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
            Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
            Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun canAutoReconnectNow(context: Context): Boolean {
        val prefs = try { PerfCatApp.instance.prefs } catch (_: Throwable) { return false }
        if (!prefs.adbAutoReconnect) return false
        val prefMode = prefs.preferredMode
        if (prefMode != "auto" && prefMode != "adb") return false
        val everPaired = prefs.adbPairedOnce || PerfCatAdbKey.hasStoredKey(context)
        if (!everPaired) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && getLegacyAdbTcpPort() <= 0) return false
        return isWirelessDebuggingEnabled(context) || hasWriteSecureSettings(context) || getLegacyAdbTcpPort() > 0
    }

    /**
     * Instantly self-starts PerfCat's ADB daemon on app launch / resume when already paired
     * and Wireless Debugging is enabled (or can be auto-enabled via `WRITE_SECURE_SETTINGS`).
     * Returns true if an auto-reconnect attempt was kicked off.
     */
    fun maybeAutoReconnectAsync(
        context: Context,
        forceCheck: Boolean = false,
        onComplete: ((Boolean, String) -> Unit)? = null
    ): Boolean {
        val appCtx = context.applicationContext
        if (_state.value.running) return true
        val now = System.currentTimeMillis()
        if (!forceCheck && (now - lastAutoAttemptMs) < 12_000L) return false
        if (AdbBridge.isConnected()) return false
        if (RootShell.activeMode() != PrivilegeMode.BASIC) return false
        if (!canAutoReconnectNow(appCtx)) return false

        lastAutoAttemptMs = now
        startWirelessAsync(
            context = appCtx,
            explicitPort = -1,
            discoverTimeoutSec = 5L,
            autoEnableWadb = true,
            onComplete = onComplete
        )
        return true
    }

    /** Blocking helper for `BootReceiver` (`goAsync()`) mirroring Shizuku's `BootCompleteReceiver`. */
    fun startWirelessSyncForBoot(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (AdbBridge.probeNow()) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && hasWriteSecureSettings(appCtx)) {
            enableWirelessDebuggingIfPermitted(appCtx)
        }
        val wadbOn = isWirelessDebuggingEnabled(appCtx) || getLegacyAdbTcpPort() > 0
        if (!wadbOn) return false

        val latch = CountDownLatch(1)
        val okFlag = AtomicBoolean(false)
        startWirelessAsync(
            context = appCtx,
            explicitPort = -1,
            discoverTimeoutSec = 5L,
            autoEnableWadb = true
        ) { ok, _ ->
            okFlag.set(ok)
            latch.countDown()
        }
        try {
            latch.await(11, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {}
        return okFlag.get()
    }

    fun startWirelessAsync(
        context: Context,
        explicitPort: Int = -1,
        discoverTimeoutSec: Long = 7L,
        autoEnableWadb: Boolean = true,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        if (_state.value.running) return
        val appCtx = context.applicationContext
        val sb = StringBuilder()

        fun emit(running: Boolean, ok: Boolean = false, port: Int = _state.value.discoveredConnectPort) {
            _state.value = WirelessStartState(running, ok, port, sb.toString())
        }

        sb.appendLine("[PerfCat] Preparing on-device Wireless ADB start...")
        emit(running = true)

        scope.launch {
            val netCheck = PerfCatAdbPorts.checkNetworkSocketAccess(appCtx)
            if (!netCheck.allowed) {
                val msg = "${netCheck.reason} Open App Info -> Mobile data & Wi-Fi -> Allow network access, then retry."
                sb.appendLine("[PerfCat] ERROR: $msg")
                emit(running = false, ok = false)
                onComplete?.invoke(false, msg)
                return@launch
            }

            if (autoEnableWadb && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasWriteSecureSettings(appCtx)) {
                val wasOn = isWirelessDebuggingEnabled(appCtx)
                if (enableWirelessDebuggingIfPermitted(appCtx) && !wasOn) {
                    sb.appendLine("[PerfCat] Auto-enabled Wireless Debugging via WRITE_SECURE_SETTINGS")
                    emit(running = true)
                    try { Thread.sleep(650L) } catch (_: InterruptedException) {}
                }
            }

            var targetPort = explicitPort
            if (!PerfCatAdbPorts.isUsable(targetPort) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                sb.appendLine("[PerfCat] Searching mDNS for _adb-tls-connect._tcp...")
                emit(running = true)
                val found = AtomicReference<ResolvedAdbEndpoint?>(null)
                val latch = CountDownLatch(1)
                val mdns = PerfCatAdbMdns(appCtx, PerfCatAdbMdns.TLS_CONNECT, onEndpointChanged = { ep ->
                    if (ep != null && PerfCatAdbPorts.isUsable(ep.port) && found.compareAndSet(null, ep)) {
                        latch.countDown()
                    }
                })
                mdns.start()
                try {
                    latch.await(discoverTimeoutSec.coerceIn(2L, 12L), TimeUnit.SECONDS)
                } catch (_: InterruptedException) {}
                mdns.stop()
                targetPort = found.get()?.port ?: -1
            }

            if (!PerfCatAdbPorts.isUsable(targetPort)) {
                val tcpPort = getLegacyAdbTcpPort()
                if (PerfCatAdbPorts.isUsable(tcpPort)) {
                    targetPort = tcpPort
                    sb.appendLine("[PerfCat] Falling back to adbd TCP/IP port $targetPort")
                }
            }

            if (!PerfCatAdbPorts.isUsable(targetPort)) {
                val msg = "Wireless Debugging connect port not found. Connect to Wi-Fi and toggle Wireless Debugging ON in Developer Options."
                sb.appendLine("[PerfCat] ERROR: $msg")
                emit(running = false, ok = false)
                onComplete?.invoke(false, msg)
                return@launch
            }

            sb.appendLine("Starting with wireless adb in port $targetPort...")
            emit(running = true, port = targetPort)

            val scriptPath = AdbBridge.prepareStartScript(appCtx)
            val key = try {
                PerfCatAdbKey(appCtx, "perfcat")
            } catch (e: Throwable) {
                val msg = "KeyStore error: ${e.message}"
                sb.appendLine("[PerfCat] ERROR: $msg")
                emit(running = false, ok = false, port = targetPort)
                onComplete?.invoke(false, msg)
                return@launch
            }

            try {
                PerfCatAdbClient("127.0.0.1", targetPort, key, listOf(AdbBridge.getLocalWifiIp())).use { client ->
                    client.connect()
                    sb.appendLine("[PerfCat] TLS 1.3 handshake OK! Launching PerfCat ADB daemon...")
                    emit(running = true, port = targetPort)
                    client.shellCommand("sh '$scriptPath' --no-launch") { chunk ->
                        sb.append(String(chunk, Charsets.UTF_8))
                        emit(running = true, port = targetPort)
                    }
                }
                Thread.sleep(500L)
                val alive = AdbBridge.probeNow()
                if (alive) {
                    try { PerfCatApp.instance.prefs.adbPairedOnce = true } catch (_: Throwable) {}
                    enableWirelessDebuggingIfPermitted(appCtx)
                    RootShell.invalidatePrivilegeCache()
                    PerfCatApp.instance.repository.triggerImmediateRefresh()
                    val st = AdbBridge.state.value
                    val msg = "Connected! PerfCat ADB daemon active on 127.0.0.1:${st.port} (UID ${st.uid})"
                    sb.appendLine("[PerfCat] $msg")
                    emit(running = false, ok = true, port = targetPort)
                    onComplete?.invoke(true, msg)
                } else {
                    val msg = "ADB shell finished, but daemon did not answer yet. Tap 'Reconnect / Probe' to retry."
                    sb.appendLine("[PerfCat] WARN: $msg")
                    emit(running = false, ok = false, port = targetPort)
                    onComplete?.invoke(false, msg)
                }
            } catch (e: Throwable) {
                val friendly = when (e) {
                    is SSLProtocolException -> "Pairing required first! Tap 'Pair via Notification' and enter the 6-digit Wireless Debugging code."
                    is ConnectException -> "Could not connect to 127.0.0.1:$targetPort. Toggle Wireless Debugging OFF and ON again."
                    else -> e.message ?: e.javaClass.simpleName
                }
                sb.appendLine("[PerfCat] FAILED: $friendly")
                emit(running = false, ok = false, port = targetPort)
                onComplete?.invoke(false, friendly)
            }
        }
    }
}
