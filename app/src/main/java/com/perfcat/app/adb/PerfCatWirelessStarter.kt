package com.perfcat.app.adb

import android.content.Context
import android.os.Build
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.AdbBridge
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
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLProtocolException

data class WirelessStartState(
    val running: Boolean = false,
    val succeeded: Boolean = false,
    val discoveredConnectPort: Int = -1,
    val log: String = ""
)

/**
 * On-device Wireless Debugging starter (Shizuku-grade mDNS + TLS 1.3 ADB client,
 * using PerfCat's own `perfcat` RSA key and dedicated loopback daemon port range 47891..47899).
 */
object PerfCatWirelessStarter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(WirelessStartState())
    val state: StateFlow<WirelessStartState> = _state.asStateFlow()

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

    fun startWirelessAsync(context: Context, explicitPort: Int = -1, onComplete: ((Boolean, String) -> Unit)? = null) {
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
                    latch.await(7, TimeUnit.SECONDS)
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

            sb.appendLine("[PerfCat] Found local adbd on 127.0.0.1:$targetPort — connecting with 'perfcat' key...")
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
                    sb.appendLine("[PerfCat] TLS 1.3 handshake OK! Running start script...")
                    emit(running = true, port = targetPort)
                    client.shellCommand("sh '$scriptPath'") { chunk ->
                        sb.append(String(chunk, Charsets.UTF_8))
                        emit(running = true, port = targetPort)
                    }
                }
                Thread.sleep(600L)
                val alive = AdbBridge.probeNow()
                if (alive) {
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
