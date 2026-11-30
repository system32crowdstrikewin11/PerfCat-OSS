package com.perfcat.app.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

/**
 * Discovers local Android Wireless Debugging mDNS services (`_adb-tls-pairing._tcp` & `_adb-tls-connect._tcp`)
 * strictly bound on this device (matching Shizuku's local-interface + loopback-port check).
 */
@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbMdns(
    context: Context,
    private val serviceType: String,
    private val onPortChanged: (Int) -> Unit
) {
    private val nsdManager: NsdManager = context.getSystemService(NsdManager::class.java)
    @Volatile private var registered = false
    @Volatile private var running = false
    @Volatile private var activeServiceName: String? = null

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {
            registered = true
        }
        override fun onStartDiscoveryFailed(regType: String, errorCode: Int) {
            Log.w(TAG, "onStartDiscoveryFailed($regType): $errorCode")
            registered = false
        }
        override fun onDiscoveryStopped(regType: String) {
            registered = false
        }
        override fun onStopDiscoveryFailed(regType: String, errorCode: Int) {
            Log.w(TAG, "onStopDiscoveryFailed($regType): $errorCode")
        }
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (!running) return
            try {
                @Suppress("DEPRECATION")
                nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        handleResolved(resolved)
                    }
                })
            } catch (e: Throwable) {
                Log.w(TAG, "resolveService failed", e)
            }
        }
        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            if (serviceInfo.serviceName == activeServiceName) {
                activeServiceName = null
                onPortChanged(-1)
            }
        }
    }

    fun start() {
        if (running) return
        running = true
        if (!registered) {
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            } catch (e: Throwable) {
                Log.w(TAG, "discoverServices failed", e)
                running = false
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        if (registered) {
            try {
                nsdManager.stopServiceDiscovery(discoveryListener)
            } catch (_: Throwable) {}
            registered = false
        }
    }

    private fun handleResolved(info: NsdServiceInfo) {
        if (!running) return
        @Suppress("DEPRECATION")
        val resolvedAddr = info.host?.hostAddress ?: return
        val port = info.port
        if (port !in 1..65535) return

        val matchesLocalIface = try {
            NetworkInterface.getNetworkInterfaces()?.asSequence()?.any { iface ->
                iface.inetAddresses.asSequence().any { it.hostAddress == resolvedAddr }
            } == true
        } catch (_: Throwable) {
            false
        }

        if (matchesLocalIface && isLocalPortListening(port)) {
            activeServiceName = info.serviceName
            onPortChanged(port)
        }
    }

    private fun isLocalPortListening(port: Int): Boolean = try {
        ServerSocket().use {
            it.bind(InetSocketAddress("127.0.0.1", port), 1)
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
