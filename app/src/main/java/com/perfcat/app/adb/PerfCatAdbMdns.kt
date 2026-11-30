package com.perfcat.app.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class ResolvedAdbEndpoint(
    val host: String,
    val port: Int
)

/**
 * High-reliability local Wireless Debugging mDNS discovery (`_adb-tls-pairing._tcp` & `_adb-tls-connect._tcp`):
 * - Acquires a Wi-Fi MulticastLock while scanning so power-saving Wi-Fi firmware never drops mDNS packets.
 * - Uses `NsdManager.registerServiceInfoCallback` on Android 14+ (API 34+) and a serialized queue on API 30–33.
 * - Matches local interfaces by raw address bytes and returns BOTH the resolved local IP and port so
 *   `PerfCatAdbPairingClient` & `PerfCatAdbClient` can connect whether `adbd` binds to `127.0.0.1`, `::1`, or the Wi-Fi IP.
 */
@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbMdns(
    context: Context,
    private val serviceType: String,
    private val onEndpointChanged: (ResolvedAdbEndpoint?) -> Unit
) {
    private val appContext = context.applicationContext
    private val nsdManager: NsdManager = appContext.getSystemService(NsdManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var registered = false
    @Volatile private var running = false
    @Volatile private var activeServiceName: String? = null
    @Volatile private var lastReported: ResolvedAdbEndpoint? = null

    private val infoCallbacks = ConcurrentHashMap<String, Any>()
    private val resolveLock = Any()
    private val pendingResolve = ArrayDeque<NsdServiceInfo>()
    private var resolvingLegacy = false

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {
            registered = true
        }

        override fun onStartDiscoveryFailed(regType: String, errorCode: Int) {
            Log.w(TAG, "onStartDiscoveryFailed($regType): $errorCode")
            registered = false
            running = false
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                registerApi34InfoCallback(serviceInfo)
            } else {
                enqueueLegacyResolve(serviceInfo)
            }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                unregisterApi34InfoCallback(serviceInfo.serviceName)
            }
            if (serviceInfo.serviceName == activeServiceName) {
                activeServiceName = null
                lastReported = null
                onEndpointChanged(null)
            }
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
        activeServiceName = null
        lastReported = null
        releaseMulticastLock()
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
                if (name == activeServiceName) {
                    activeServiceName = null
                    lastReported = null
                    onEndpointChanged(null)
                }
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
        val port = info.port
        if (port !in 1..65535) return

        val candidateAddrs = LinkedHashSet<InetAddress>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try { candidateAddrs.addAll(info.hostAddresses) } catch (_: Throwable) {}
        }
        @Suppress("DEPRECATION")
        info.host?.let { candidateAddrs.add(it) }

        val localAddrs = collectLocalInterfaceAddresses()
        // Prefer IPv4 local match, then any local match
        val matchedAddrs = candidateAddrs.filter { cand ->
            cand.isLoopbackAddress || localAddrs.any { local -> sameAddressBytes(local, cand) }
        }
        val bestAddr = matchedAddrs.firstOrNull { it is Inet4Address } ?: matchedAddrs.firstOrNull()
        val resolvedHost = bestAddr?.hostAddress?.substringBefore('%').orEmpty()

        if (bestAddr == null && !isLoopbackPortBound(port)) return
        val reachableHost = findReachableHost(port, resolvedHost)
        if (reachableHost != null) {
            activeServiceName = info.serviceName
            val ep = ResolvedAdbEndpoint(host = reachableHost, port = port)
            if (ep != lastReported) {
                lastReported = ep
                onEndpointChanged(ep)
            }
        }
    }

    private fun collectLocalInterfaceAddresses(): List<InetAddress> {
        val out = ArrayList<InetAddress>(8)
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

    private fun isLoopbackPortBound(port: Int): Boolean =
        tryBindFails("127.0.0.1", port) || tryBindFails("::1", port)

    private fun findReachableHost(port: Int, resolvedHost: String): String? {
        val hosts = LinkedHashSet<String>().apply {
            add("127.0.0.1")
            if (resolvedHost.isNotBlank()) add(resolvedHost)
            add("::1")
        }
        for (h in hosts) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(h, port), 350)
                    return h
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun tryBindFails(host: String, port: Int): Boolean = try {
        ServerSocket().use {
            it.bind(InetSocketAddress(host, port), 1)
            false
        }
    } catch (_: IOException) {
        true
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
        private const val TAG = "PerfCatAdbMdns"
    }
}
