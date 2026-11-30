package com.perfcat.app.adb

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException

data class NetworkAccessCheck(
    val allowed: Boolean,
    val runtimePermissionDenied: Boolean = false,
    val reason: String = ""
)

/**
 * Port policy & network-socket pre-flight checks for PerfCat's Wireless Debugging & optional Online Chip DB.
 *
 * 8765 is reserved for Shizuku and must never be selected, accepted from mDNS, typed manually,
 * paired against or connected to by PerfCat.
 */
object PerfCatAdbPorts {
    val BLOCKED_PORTS: Set<Int> = setOf(8765)
    const val REQ_CODE_NETWORK_PERMISSION = 6002

    fun isBlocked(port: Int): Boolean = port in BLOCKED_PORTS

    /** True when [port] is a valid TCP port and not on the blocklist. */
    fun isUsable(port: Int): Boolean = port in 1..65535 && !isBlocked(port)

    /**
     * Verifies whether PerfCat is actually allowed to create local/network TCP sockets.
     * Custom ROMs (LineageOS / GrapheneOS / HyperOS / AxionOS / Evolution X) can block `socket()`
     * via eBPF/netd per-app firewall (`SocketException: socket failed: ECONNREFUSED/EPERM/EACCES`),
     * especially after upgrading in-place from an older PerfCat build without `INTERNET`.
     */
    fun checkNetworkSocketAccess(context: Context): NetworkAccessCheck {
        val permGranted = try {
            ContextCompat.checkSelfPermission(context, Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            true
        }
        if (!permGranted) {
            return NetworkAccessCheck(
                allowed = false,
                runtimePermissionDenied = true,
                reason = "Network permission (INTERNET) is denied for PerfCat by this ROM."
            )
        }
        return try {
            ServerSocket().use { ss ->
                ss.bind(InetSocketAddress("127.0.0.1", 0), 1)
            }
            NetworkAccessCheck(allowed = true)
        } catch (e: SocketException) {
            NetworkAccessCheck(
                allowed = false,
                runtimePermissionDenied = false,
                reason = "ROM firewall is blocking PerfCat's network sockets (${e.message ?: "ECONNREFUSED"})."
            )
        } catch (e: SecurityException) {
            NetworkAccessCheck(
                allowed = false,
                runtimePermissionDenied = true,
                reason = "Network access denied (${e.message ?: "SecurityException"})."
            )
        } catch (_: Throwable) {
            NetworkAccessCheck(allowed = true)
        }
    }

    /**
     * Requests runtime INTERNET permission if the ROM exposes it as toggleable,
     * and opens PerfCat's App Info screen so the user can toggle "Allow network access".
     */
    fun requestOrOpenNetworkSettings(context: Context, openAppSettings: Boolean = true) {
        if (context is Activity) {
            try {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(
                        context,
                        arrayOf(Manifest.permission.INTERNET),
                        REQ_CODE_NETWORK_PERMISSION
                    )
                }
            } catch (_: Throwable) {}
        }
        if (openAppSettings) {
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Throwable) {}
        }
    }

    /**
     * Shizuku-style liveness check: ONLY returns true when `bind()` throws [BindException] (EADDRINUSE),
     * meaning `adbd` is genuinely bound to [port]. If `socket()` itself fails due to a ROM firewall
     * (`SocketException: socket failed: ECONNREFUSED`), returns false instead of a false positive.
     */
    fun isListeningLocally(port: Int, extraHost: String = ""): Boolean {
        val hosts = LinkedHashSet<String>().apply {
            add("127.0.0.1")
            if (extraHost.isNotBlank() && !extraHost.contains(':')) add(extraHost)
        }
        for (h in hosts) {
            try {
                ServerSocket().use { it.bind(InetSocketAddress(h, port), 1) }
            } catch (_: BindException) {
                return true
            } catch (_: Throwable) {
                return false
            }
        }
        return false
    }

    fun requireUsable(port: Int) {
        if (isBlocked(port)) throw IllegalArgumentException("Port $port is reserved for Shizuku and cannot be used by PerfCat")
        if (port !in 1..65535) throw IllegalArgumentException("Invalid port $port")
    }
}
