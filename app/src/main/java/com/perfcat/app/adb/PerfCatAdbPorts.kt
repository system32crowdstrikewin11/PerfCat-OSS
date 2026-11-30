package com.perfcat.app.adb

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Port policy for PerfCat's Wireless Debugging pairing / connect flow.
 *
 * 8765 is reserved for Shizuku and must never be selected, accepted from mDNS, typed manually,
 * paired against or connected to by PerfCat.
 */
object PerfCatAdbPorts {
    val BLOCKED_PORTS: Set<Int> = setOf(8765)

    fun isBlocked(port: Int): Boolean = port in BLOCKED_PORTS

    /** True when [port] is a valid TCP port and not on the blocklist. */
    fun isUsable(port: Int): Boolean = port in 1..65535 && !isBlocked(port)

    /**
     * Shizuku-style liveness check: if we cannot bind 127.0.0.1:[port], something is really
     * listening there (adbd). A port we CAN bind is stale / not in use.
     */
    fun isListeningLocally(port: Int): Boolean = try {
        ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", port), 1) }
        false
    } catch (_: IOException) {
        true
    }

    fun requireUsable(port: Int) {
        if (isBlocked(port)) throw IllegalArgumentException("Port $port is reserved for Shizuku and cannot be used by PerfCat")
        if (port !in 1..65535) throw IllegalArgumentException("Invalid port $port")
    }
}
