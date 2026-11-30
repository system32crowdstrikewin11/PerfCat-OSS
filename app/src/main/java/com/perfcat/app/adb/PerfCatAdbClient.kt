package com.perfcat.app.adb

import android.os.Build
import com.perfcat.app.adb.PerfCatAdbProtocol.ADB_AUTH_RSAPUBLICKEY
import com.perfcat.app.adb.PerfCatAdbProtocol.ADB_AUTH_SIGNATURE
import com.perfcat.app.adb.PerfCatAdbProtocol.ADB_AUTH_TOKEN
import com.perfcat.app.adb.PerfCatAdbProtocol.A_AUTH
import com.perfcat.app.adb.PerfCatAdbProtocol.A_CLSE
import com.perfcat.app.adb.PerfCatAdbProtocol.A_CNXN
import com.perfcat.app.adb.PerfCatAdbProtocol.A_MAXDATA
import com.perfcat.app.adb.PerfCatAdbProtocol.A_OKAY
import com.perfcat.app.adb.PerfCatAdbProtocol.A_OPEN
import com.perfcat.app.adb.PerfCatAdbProtocol.A_STLS
import com.perfcat.app.adb.PerfCatAdbProtocol.A_STLS_VERSION
import com.perfcat.app.adb.PerfCatAdbProtocol.A_VERSION
import com.perfcat.app.adb.PerfCatAdbProtocol.A_WRTE
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

/**
 * Full ADB protocol client supporting BOTH:
 * - Android 11+ Wireless Debugging TLS 1.3 (`A_STLS`)
 * - Legacy TCP/IP ADB (`A_AUTH` RSA signature / public key)
 */
class PerfCatAdbClient(
    private val host: String,
    private val port: Int,
    private val key: PerfCatAdbKey,
    private val fallbackHosts: List<String> = emptyList()
) : Closeable {

    private var socket: Socket? = null
    private var plainIn: DataInputStream? = null
    private var plainOut: DataOutputStream? = null

    private var useTls = false
    private var tlsSocket: SSLSocket? = null
    private var tlsIn: DataInputStream? = null
    private var tlsOut: DataOutputStream? = null

    private val inp: DataInputStream get() = if (useTls) tlsIn!! else plainIn!!
    private val out: DataOutputStream get() = if (useTls) tlsOut!! else plainOut!!

    fun connect() {
        PerfCatAdbPorts.requireUsable(port)
        val candidates = LinkedHashSet<String>().apply {
            if (host.isNotBlank()) add(host)
            add("127.0.0.1")
            for (h in fallbackHosts) if (h.isNotBlank()) add(h)
            add("::1")
        }
        var connectedSock: Socket? = null
        var connectedHost = host
        var lastConnErr: Throwable? = null
        for (cand in candidates) {
            try {
                val tmp = Socket()
                tmp.tcpNoDelay = true
                tmp.connect(java.net.InetSocketAddress(cand, port), 2500)
                tmp.soTimeout = 15_000
                connectedSock = tmp
                connectedHost = cand
                break
            } catch (e: Throwable) {
                lastConnErr = e
            }
        }
        val s = connectedSock ?: throw (lastConnErr ?: java.net.ConnectException("ECONNREFUSED on port $port"))
        socket = s
        plainIn = DataInputStream(s.getInputStream())
        plainOut = DataOutputStream(s.getOutputStream())

        write(A_CNXN, A_VERSION, A_MAXDATA, "host::")
        var msg = read()

        if (msg.command == A_STLS) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                throw PerfCatAdbException("ADB TLS requires Android 11+")
            }
            write(A_STLS, A_STLS_VERSION, 0)
            val ts = key.sslContext.socketFactory.createSocket(s, connectedHost, port, true) as SSLSocket
            ts.soTimeout = 15_000
            ts.startHandshake()
            tlsSocket = ts
            tlsIn = DataInputStream(ts.inputStream)
            tlsOut = DataOutputStream(ts.outputStream)
            useTls = true
            msg = read()
        } else if (msg.command == A_AUTH) {
            if (msg.arg0 != ADB_AUTH_TOKEN) throw PerfCatAdbException("Expected ADB_AUTH_TOKEN")
            write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(msg.data))
            msg = read()
            if (msg.command != A_CNXN) {
                write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                msg = read()
            }
        }

        if (msg.command != A_CNXN) {
            throw PerfCatAdbException("ADB handshake did not complete (cmd=${msg.command})")
        }
    }

    fun shellCommand(command: String, onOutput: ((ByteArray) -> Unit)? = null) {
        val localId = 1
        write(A_OPEN, localId, 0, "shell:$command")
        var msg = read()
        when (msg.command) {
            A_OKAY -> {
                while (true) {
                    msg = read()
                    val remoteId = msg.arg0
                    when (msg.command) {
                        A_WRTE -> {
                            if (msg.dataLength > 0 && msg.data != null) {
                                onOutput?.invoke(msg.data)
                            }
                            write(A_OKAY, localId, remoteId)
                        }
                        A_CLSE -> {
                            write(A_CLSE, localId, remoteId)
                            break
                        }
                        else -> throw PerfCatAdbException("Unexpected ADB packet cmd=${msg.command}")
                    }
                }
            }
            A_CLSE -> write(A_CLSE, localId, msg.arg0)
            else -> throw PerfCatAdbException("ADB shell open rejected (cmd=${msg.command})")
        }
    }

    private fun write(cmd: Int, arg0: Int, arg1: Int, data: ByteArray? = null) =
        writeMsg(PerfCatAdbMessage(cmd, arg0, arg1, data))

    private fun write(cmd: Int, arg0: Int, arg1: Int, data: String) =
        writeMsg(PerfCatAdbMessage(cmd, arg0, arg1, data))

    private fun writeMsg(m: PerfCatAdbMessage) {
        out.write(m.toByteArray())
        out.flush()
    }

    private fun read(): PerfCatAdbMessage {
        val buf = ByteBuffer.allocate(PerfCatAdbMessage.HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN)
        inp.readFully(buf.array(), 0, PerfCatAdbMessage.HEADER_LENGTH)
        val cmd = buf.int
        val a0 = buf.int
        val a1 = buf.int
        val len = buf.int
        val crc = buf.int
        val magic = buf.int
        val data = if (len > 0) ByteArray(len).also { inp.readFully(it, 0, len) } else null
        return PerfCatAdbMessage(cmd, a0, a1, len, crc, magic, data).also { it.validateOrThrow() }
    }

    override fun close() {
        try { plainIn?.close() } catch (_: Throwable) {}
        try { plainOut?.close() } catch (_: Throwable) {}
        try { socket?.close() } catch (_: Throwable) {}
        if (useTls) {
            try { tlsIn?.close() } catch (_: Throwable) {}
            try { tlsOut?.close() } catch (_: Throwable) {}
            try { tlsSocket?.close() } catch (_: Throwable) {}
        }
    }
}
