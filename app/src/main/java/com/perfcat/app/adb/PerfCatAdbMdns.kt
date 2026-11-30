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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * High-reliability local Wireless Debugging mDNS discovery (`_adb-tls-pairing._tcp` & `_adb-tls-connect._tcp`):
 * - Acquires a Wi-Fi MulticastLock while scanning so power-saving Wi-Fi firmware never drops mDNS packets.
 * - On Android 14+ (API 34+): uses `NsdManager.registerServiceInfoCallback` (immune to `FAILURE_ALREADY_ACTIVE`,
 *   receives all IPv4 + IPv6 `hostAddresses` and live `onServiceUpdated` port changes).
 * - On Android 11–13 (API 30–33): uses a serialized `resolveService` queue with retry on `FAILURE_ALREADY_ACTIVE`.
 * - Matches local interfaces by raw address bytes (handling IPv6 `%wlan0` scopes & IPv4-mapped IPv6) and verifies
 *   the port is actively listening on this device (`127.0.0.1` / `::1` / resolved local IP).
 */
@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbMdns(
    context: Context,
    private val serviceType: String,
    private val onPortChanged: (Int) -> Unit
) {
    private val appContext = context.applicationContext
    private val nsdManager: NsdManager = appContext.getSystemService(NsdManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var registered = false
    @Volatile private var running = false
    @Volatile private var activeServiceName: String? = null
    @Volatile private var lastReportedPort: Int = -1

    // API 34+ active ServiceInfoCallbacks keyed by serviceName
    private val infoCallbacks = ConcurrentHashMap<String, Any>()

    // API 30-33 serialized resolve queue (prevents FAILURE_ALREADY_ACTIVE = 3)
    private val resolveLock = Any()
    private val pendingResolve = ArrayDeque<NsdServiceInfo>()
    private var resolvingLegacy = false

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {
            Log.d(TAG, "onDiscoveryStarted: $regType")
            registered = true
        }

        override fun onStartDiscoveryFailed(regType: String, errorCode: Int) {
            Log.w(TAG, "onStartDiscoveryFailed($regType): $errorCode")
            registered = false
            running = false
        }

        override fun onDiscoveryStopped(regType: String) {
            Log.d(TAG, "onDiscoveryStopped: $regType")
            registered = false
        }

        override fun onStopDiscoveryFailed(regType: String, errorCode: Int) {
            Log.w(TAG, "onStopDiscoveryFailed($regType): $errorCode")
            registered = false
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            Log.d(TAG, "onServiceFound: ${serviceInfo.serviceName} (${serviceInfo.serviceType})")
            if (!running) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                registerApi34InfoCallback(serviceInfo)
            } else {
                enqueueLegacyResolve(serviceInfo)
            }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            Log.d(TAG, "onServiceLost: ${serviceInfo.serviceName}")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                unregisterApi34InfoCallback(serviceInfo.serviceName)
            }
            if (serviceInfo.serviceName == activeServiceName) {
                activeServiceName = null
                lastReportedPort = -1
                onPortChanged(-1)
            }
        }
    }

    fun start() {
        if (running) return
        running = true
        lastReportedPort = -1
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
        lastReportedPort = -1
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
            if (multicastLock?.isHeld != true) {
                multicastLock?.acquire()
            }
        } catch (e: Throwable) {
            Log.d(TAG, "MulticastLock unavailable: ${e.message}")
        }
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
                Log.w(TAG, "ServiceInfoCallback registration failed ($name): $errorCode")
                infoCallbacks.remove(name)
                // Fallback to legacy resolveService if callback registration failed
                enqueueLegacyResolve(info)
            }

            override fun onServiceUpdated(updated: NsdServiceInfo) {
                handleResolved(updated)
            }

            override fun onServiceLost() {
                if (name == activeServiceName) {
                    activeServiceName = null
                    lastReportedPort = -1
                    onPortChanged(-1)
                }
            }

            override fun onServiceInfoCallbackUnregistered() {
                infoCallbacks.remove(name)
            }
        }
        infoCallbacks[name] = cb
        try {
            nsdManager.registerServiceInfoCallback(info, executor, cb)
        } catch (e: Throwable) {
            Log.w(TAG, "registerServiceInfoCallback threw, falling back", e)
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
                    Log.w(TAG, "resolveService failed (${failedInfo.serviceName}): code=$errorCode")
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
        } catch (e: Throwable) {
            Log.w(TAG, "resolveService threw", e)
            resolvingLegacy = false
        }
    }

    private fun handleResolved(info: NsdServiceInfo) {
        if (!running) return
        val port = info.port
        if (port !in 1..65535) return

        val candidateAddrs = LinkedHashSet<InetAddress>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                candidateAddrs.addAll(info.hostAddresses)
            } catch (_: Throwable) {}
        }
        @Suppress("DEPRECATION")
        info.host?.let { candidateAddrs.add(it) }

        val localAddrs = collectLocalInterfaceAddresses()
        val matchedAddr = candidateAddrs.firstOrNull { cand ->
            cand.isLoopbackAddress || localAddrs.any { local -> sameAddressBytes(local, cand) }
        }

        // Verify this port is genuinely bound on THIS device (loopback IPv4/IPv6 or matched local iface)
        val listeningLocally = isLocalPortInUse(port, matchedAddr)
        Log.d(TAG, "Resolved ${info.serviceName} port=$port addrs=$candidateAddrs matched=$matchedAddr listening=$listeningLocally")

        if (listeningLocally && (matchedAddr != null || isLoopbackPortBound(port))) {
            activeServiceName = info.serviceName
            if (port != lastReportedPort) {
                lastReportedPort = port
                onPortChanged(port)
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
                while (addrs.hasMoreElements()) {
                    out.add(addrs.nextElement())
                }
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun sameAddressBytes(a: InetAddress, b: InetAddress): Boolean {
        val ba = normalizeBytes(a)
        val bb = normalizeBytes(b)
        return ba.contentEquals(bb)
    }

    /** Strips IPv6 scope IDs and unwraps IPv4-mapped IPv6 (`::ffff:a.b.c.d`) to 4 raw bytes */
    private fun normalizeBytes(addr: InetAddress): ByteArray {
        val raw = addr.address
        if (addr is Inet6Address && raw.size == 16) {
            var mapped = true
            for (i in 0..9) if (raw[i] != 0.toByte()) { mapped = false; break }
            if (mapped && raw[10] == 0xFF.toByte() && raw[11] == 0xFF.toByte()) {
                return raw.copyOfRange(12, 16)
            }
        }
        if (addr is Inet4Address) return raw
        return raw
    }

    private fun isLoopbackPortBound(port: Int): Boolean {
        return tryBindFails("127.0.0.1", port) || tryBindFails("::1", port)
    }

    private fun isLocalPortInUse(port: Int, matchedAddr: InetAddress?): Boolean {
        if (isLoopbackPortBound(port)) return true
        val host = matchedAddr?.hostAddress?.substringBefore('%')
        if (!host.isNullOrBlank() && tryBindFails(host, port)) return true
        return false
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
