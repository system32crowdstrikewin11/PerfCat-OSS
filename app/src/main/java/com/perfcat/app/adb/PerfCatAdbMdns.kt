package com.perfcat.app.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class ResolvedAdbEndpoint(
    val host: String,
    val port: Int
)

/**
 * Local Wireless Debugging mDNS discovery (`_adb-tls-pairing._tcp` & `_adb-tls-connect._tcp`):
 * - Acquires a Wi-Fi MulticastLock while scanning so mDNS packets aren't dropped.
 * - Uses `NsdManager.registerServiceInfoCallback` on API 34+ and a serialized queue on API 30–33.
 * - Does NOT drop an already-discovered port on noisy mDNS `onServiceLost` callbacks — keeps the
 *   detected port sticky until `stop()` or a newer valid port is resolved, and lets the pairing/ADB
 *   client attempt connecting directly across `127.0.0.1` + local IPs + `::1`.
 */
@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbMdns(
    context: Context,
    private val serviceType: String,
    private val onEndpointChanged: (ResolvedAdbEndpoint?) -> Unit,
    private val onDiag: ((String) -> Unit)? = null
) {
    @Volatile private var seenCount = 0
    @Volatile private var resolvedCount = 0
    @Volatile private var discoveryRetries = 0

    private fun diag(msg: String) {
        Log.i(TAG, msg)
        onDiag?.invoke("seen=$seenCount resolved=$resolvedCount last=$msg")
    }

    private val appContext = context.applicationContext
    private val nsdManager: NsdManager = appContext.getSystemService(NsdManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var registered = false
    @Volatile private var running = false
    @Volatile private var lastReported: ResolvedAdbEndpoint? = null
    @Volatile private var reportedName: String? = null

    private val infoCallbacks = ConcurrentHashMap<String, Any>()
    private val resolveLock = Any()
    private val pendingResolve = ArrayDeque<NsdServiceInfo>()
    private var resolvingLegacy = false

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {
            registered = true
            diag("discovery started")
        }

        override fun onStartDiscoveryFailed(regType: String, errorCode: Int) {
            Log.w(TAG, "onStartDiscoveryFailed($regType): $errorCode")
            registered = false
            diag("discovery failed code=$errorCode")
            if (running && discoveryRetries < 3) {
                discoveryRetries++
                executor.execute {
                    try { Thread.sleep(1000L) } catch (_: InterruptedException) {}
                    if (running) {
                        try {
                            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, this)
                        } catch (e: Throwable) {
                            Log.w(TAG, "discoverServices retry failed", e)
                        }
                    }
                }
            } else {
                running = false
            }
        }

        override fun onDiscoveryStopped(regType: String) {
            registered = false
        }

        override fun onStopDiscoveryFailed(regType: String, errorCode: Int) {
            Log.w(TAG, "onStopDiscoveryFailed($regType): $errorCode")
            registered = false
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (!running) return
            seenCount++
            diag("service found: ${serviceInfo.serviceName}")
            // Shizuku-proven legacy resolve ALWAYS runs; the API 34 callback is an extra path.
            // Both feed handleResolved(), which de-duplicates identical endpoints.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                registerApi34InfoCallback(serviceInfo)
            }
            enqueueLegacyResolve(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                unregisterApi34InfoCallback(serviceInfo.serviceName)
            }
            clearIfGone(serviceInfo.serviceName)
        }
    }

    fun start() {
        if (running) return
        running = true
        lastReported = null
        acquireMulticastLock()
        if (!registered) {
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            } catch (e: Throwable) {
                Log.w(TAG, "discoverServices failed", e)
                running = false
                releaseMulticastLock()
            }
        }
    }

    fun stop() {
        if (!running && !registered) return
        running = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            for (name in infoCallbacks.keys.toList()) {
                unregisterApi34InfoCallback(name)
            }
        }
        synchronized(resolveLock) {
            pendingResolve.clear()
            resolvingLegacy = false
        }
        if (registered) {
            try {
                nsdManager.stopServiceDiscovery(discoveryListener)
            } catch (_: Throwable) {}
            registered = false
        }
        lastReported = null
        releaseMulticastLock()
    }

    /** Drop the reported endpoint only if its port is really no longer listening (ignores mDNS noise). */
    private fun clearIfGone(name: String?) {
        val last = lastReported ?: return
        if (name != null && name != reportedName) return
        if (PerfCatAdbPorts.isListeningLocally(last.port)) return
        lastReported = null
        reportedName = null
        if (running) onEndpointChanged(null)
    }

    private fun acquireMulticastLock() {
        try {
            val wm = appContext.getSystemService(WifiManager::class.java) ?: return
            if (multicastLock == null) {
                multicastLock = wm.createMulticastLock("PerfCatAdbMdns").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld != true) multicastLock?.acquire()
        } catch (_: Throwable) {}
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Throwable) {}
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerApi34InfoCallback(info: NsdServiceInfo) {
        val name = info.serviceName ?: return
        unregisterApi34InfoCallback(name)
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                infoCallbacks.remove(name)
                enqueueLegacyResolve(info)
            }

            override fun onServiceUpdated(updated: NsdServiceInfo) {
                handleResolved(updated)
            }

            override fun onServiceLost() {
                clearIfGone(name)
            }

            override fun onServiceInfoCallbackUnregistered() {
                infoCallbacks.remove(name)
            }
        }
        infoCallbacks[name] = cb
        try {
            nsdManager.registerServiceInfoCallback(info, executor, cb)
        } catch (_: Throwable) {
            infoCallbacks.remove(name)
            enqueueLegacyResolve(info)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterApi34InfoCallback(name: String?) {
        if (name.isNullOrEmpty()) return
        val cb = infoCallbacks.remove(name) as? NsdManager.ServiceInfoCallback ?: return
        try {
            nsdManager.unregisterServiceInfoCallback(cb)
        } catch (_: Throwable) {}
    }

    private fun enqueueLegacyResolve(info: NsdServiceInfo) {
        synchronized(resolveLock) {
            pendingResolve.addLast(info)
            if (!resolvingLegacy) drainLegacyResolveLocked()
        }
    }

    private fun drainLegacyResolveLocked() {
        if (!running) {
            pendingResolve.clear()
            resolvingLegacy = false
            return
        }
        val next = pendingResolve.removeFirstOrNull()
        if (next == null) {
            resolvingLegacy = false
            return
        }
        resolvingLegacy = true
        try {
            @Suppress("DEPRECATION")
            nsdManager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(failedInfo: NsdServiceInfo, errorCode: Int) {
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && running) {
                        executor.execute {
                            try { Thread.sleep(250L) } catch (_: InterruptedException) {}
                            synchronized(resolveLock) {
                                pendingResolve.addFirst(failedInfo)
                                drainLegacyResolveLocked()
                            }
                        }
                    } else {
                        synchronized(resolveLock) { drainLegacyResolveLocked() }
                    }
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    executor.execute { handleResolved(resolved) }
                    synchronized(resolveLock) { drainLegacyResolveLocked() }
                }
            })
        } catch (_: Throwable) {
            resolvingLegacy = false
        }
    }

    private fun handleResolved(info: NsdServiceInfo) {
        if (!running) return
        resolvedCount++
        val port = info.port
        if (!PerfCatAdbPorts.isUsable(port)) {
            Log.w(TAG, "Ignoring service ${info.serviceName} on unusable/blocked port $port")
            return
        }

        val candidateAddrs = LinkedHashSet<InetAddress>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try { candidateAddrs.addAll(info.hostAddresses) } catch (_: Throwable) {}
        }
        @Suppress("DEPRECATION")
        info.host?.let { candidateAddrs.add(it) }

        val localAddrs = collectLocalInterfaceAddresses()
        val matchedAddrs = candidateAddrs.filter { cand ->
            cand.isLoopbackAddress || localAddrs.any { local -> sameAddressBytes(local, cand) }
        }
        val bestAddr = matchedAddrs.firstOrNull { it is Inet4Address } ?: matchedAddrs.firstOrNull()
        val resolvedHost = bestAddr?.hostAddress?.substringBefore('%').orEmpty()

        val hostText = candidateAddrs.joinToString { it.hostAddress ?: "?" }
        if (candidateAddrs.isNotEmpty() && bestAddr == null) {
            // Android often hides our own interfaces from apps (NetworkInterface comes back empty/partial),
            // so the address match can fail even for this device's own Wi-Fi IP. Fall back to hard proof:
            // if something is genuinely listening on this port on loopback, the service is local.
            if (!PerfCatAdbPorts.isListeningLocally(port)) {
                diag("port $port rejected: host $hostText not local and port not listening on loopback")
                return
            }
            val v4 = candidateAddrs.firstOrNull { it is Inet4Address && !it.isLinkLocalAddress }
            val useHost = v4?.hostAddress ?: "127.0.0.1"
            diag("accepted port $port (listening on loopback; address match unavailable, host $hostText)")
            report(ResolvedAdbEndpoint(useHost, port), info.serviceName)
            return
        }
        // Shizuku-style: only trust a port that is genuinely listening on this device.
        if (!PerfCatAdbPorts.isListeningLocally(port, resolvedHost)) {
            diag("port $port rejected: nothing listening (stale)")
            return
        }
        diag("accepted port $port host=$resolvedHost")
        report(ResolvedAdbEndpoint(host = resolvedHost.ifBlank { "127.0.0.1" }, port = port), info.serviceName)
    }

    private fun report(ep: ResolvedAdbEndpoint, name: String?) {
        if (ep != lastReported) {
            lastReported = ep
            reportedName = name
            onEndpointChanged(ep)
        }
    }

    private fun collectLocalInterfaceAddresses(): List<InetAddress> {
        val out = ArrayList<InetAddress>(8)
        // Android hides our own interfaces from NetworkInterface on newer releases, so also ask
        // ConnectivityManager for the addresses of every active network (Wi-Fi IP etc.).
        try {
            val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java)
            cm?.allNetworks?.forEach { net ->
                cm.getLinkProperties(net)?.linkAddresses?.forEach { out.add(it.address) }
            }
        } catch (_: Throwable) {}
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return out
            while (ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) out.add(addrs.nextElement())
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun sameAddressBytes(a: InetAddress, b: InetAddress): Boolean =
        normalizeBytes(a).contentEquals(normalizeBytes(b))

    private fun normalizeBytes(addr: InetAddress): ByteArray {
        val raw = addr.address
        if (addr is Inet6Address && raw.size == 16) {
            var mapped = true
            for (i in 0..9) if (raw[i] != 0.toByte()) { mapped = false; break }
            if (mapped && raw[10] == 0xFF.toByte() && raw[11] == 0xFF.toByte()) {
                return raw.copyOfRange(12, 16)
            }
        }
        return raw
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        private const val TAG = "PerfCatAdbMdns"
    }
}
