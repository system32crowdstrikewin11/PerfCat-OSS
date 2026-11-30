package com.perfcat.app.adb

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

private const val PAIR_TAG = "PerfCatAdbPairClient"
private const val KEY_HEADER_VERSION: Byte = 1
private const val MAX_PEER_INFO_SIZE = 8192
private const val MAX_PAYLOAD_SIZE = MAX_PEER_INFO_SIZE * 2
private const val EXPORTED_KEY_LABEL = "adb-label\u0000"
private const val EXPORTED_KEY_SIZE = 64
private const val PACKET_HEADER_SIZE = 6

/** JNI wrapper around libperfcat_adb.so (BoringSSL SPAKE2 + HKDF-SHA256 + AES-128-GCM). */
class PerfCatPairingContext private constructor(private val nativePtr: Long) {
    val msg: ByteArray = nativeMsg(nativePtr)

    fun initCipher(theirMsg: ByteArray): Boolean = nativeInitCipher(nativePtr, theirMsg)
    fun encrypt(input: ByteArray): ByteArray? = nativeEncrypt(nativePtr, input)
    fun decrypt(input: ByteArray): ByteArray? = nativeDecrypt(nativePtr, input)
    fun destroy() = nativeDestroy(nativePtr)

    private external fun nativeMsg(nativePtr: Long): ByteArray
    private external fun nativeInitCipher(nativePtr: Long, theirMsg: ByteArray): Boolean
    private external fun nativeEncrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?
    private external fun nativeDecrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?
    private external fun nativeDestroy(nativePtr: Long)

    companion object {
        @Volatile private var libLoaded = false

        fun ensureLoaded(): Boolean {
            if (libLoaded) return true
            return try {
                System.loadLibrary("perfcat_adb")
                libLoaded = true
                true
            } catch (e: Throwable) {
                Log.e(PAIR_TAG, "Failed to load libperfcat_adb.so", e)
                false
            }
        }

        fun create(password: ByteArray): PerfCatPairingContext? {
            if (!ensureLoaded()) return null
            val ptr = nativeConstructor(true, password)
            return if (ptr != 0L) PerfCatPairingContext(ptr) else null
        }

        @JvmStatic
        private external fun nativeConstructor(isClient: Boolean, password: ByteArray): Long
    }
}

@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbPairingClient(
    private val host: String,
    private val port: Int,
    private val pairCode: String,
    private val key: PerfCatAdbKey,
    private val fallbackHosts: List<String> = emptyList()
) : Closeable {

    private var socket: Socket? = null
    private var inputStream: DataInputStream? = null
    private var outputStream: DataOutputStream? = null
    private var pairingContext: PerfCatPairingContext? = null

    fun start(): Boolean {
        PerfCatAdbPorts.requireUsable(port)
        setupTlsAndSpake2()
        if (!stage("spake2 exchange") { exchangeSpake2Msgs() }) {
            throw PerfCatPairingStageException("spake2 exchange: device rejected our message (wrong 6-digit code, or the pairing dialog was closed/regenerated)")
        }
        if (!stage("peer-info exchange") { exchangePeerInfo() }) {
            throw PerfCatPairingStageException("peer-info exchange: device rejected pairing (wrong code or dialog closed)")
        }
        return true
    }

    /** Runs [block]; any failure is rethrown with the stage name so the UI can show where it broke. */
    private inline fun <T> stage(name: String, block: () -> T): T {
        try {
            return block()
        } catch (e: PerfCatInvalidPairingCodeException) {
            throw e
        } catch (e: Throwable) {
            Log.w("PerfCatAdbPairClient", "stage '$name' failed", e)
            throw PerfCatPairingStageException("$name: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }

    private fun exportKeyingMaterial(sslSocket: SSLSocket): ByteArray {
        val cls = Class.forName("com.android.org.conscrypt.Conscrypt")
        val method = cls.getMethod(
            "exportKeyingMaterial",
            SSLSocket::class.java,
            String::class.java,
            ByteArray::class.java,
            Int::class.javaPrimitiveType
        )
        return method.invoke(null, sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE) as ByteArray
    }

    private fun setupTlsAndSpake2() {
        val candidates = LinkedHashSet<String>().apply {
            if (host.isNotBlank()) add(host)
            add("127.0.0.1")
            for (h in fallbackHosts) if (h.isNotBlank()) add(h)
            add("::1")
        }
        var connectedSock: Socket? = null
        var connectedHost = host
        var lastConnErr: Throwable? = null
        val connTrace = StringBuilder()
        for (cand in candidates) {
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(java.net.InetSocketAddress(cand, port), 2500)
                s.soTimeout = 10_000
                connectedSock = s
                connectedHost = cand
                break
            } catch (e: Throwable) {
                lastConnErr = e
                connTrace.append(cand).append('=').append(e.javaClass.simpleName).append(": ").append(e.message).append("; ")
            }
        }
        val rawSock = connectedSock ?: throw PerfCatPairingStageException(
            "connect to port $port failed (${connTrace.toString().trim()})", lastConnErr
        )
        socket = rawSock

        val sslSocket = stage("tls handshake with $connectedHost:$port") {
            val ss = key.sslContext.socketFactory.createSocket(rawSock, connectedHost, port, true) as SSLSocket
            ss.startHandshake()
            ss
        }

        inputStream = DataInputStream(sslSocket.inputStream)
        outputStream = DataOutputStream(sslSocket.outputStream)

        val codeBytes = pairCode.trim().toByteArray(Charsets.UTF_8)
        val keyMaterial = stage("export keying material") { exportKeyingMaterial(sslSocket) }
        val password = ByteArray(codeBytes.size + keyMaterial.size)
        codeBytes.copyInto(password, 0)
        keyMaterial.copyInto(password, codeBytes.size)

        pairingContext = PerfCatPairingContext.create(password)
            ?: throw PerfCatAdbException("Unable to initialize SPAKE2 native context (libperfcat_adb.so)")
    }

    private fun writePacket(type: Byte, payload: ByteArray) {
        val hdr = ByteBuffer.allocate(PACKET_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
            put(KEY_HEADER_VERSION)
            put(type)
            putInt(payload.size)
        }.array()
        val out = outputStream!!
        out.write(hdr)
        out.write(payload)
        out.flush()
    }

    private fun readPacket(): Pair<Byte, ByteArray>? {
        val inp = inputStream!!
        val hdrBytes = ByteArray(PACKET_HEADER_SIZE)
        inp.readFully(hdrBytes)
        val buf = ByteBuffer.wrap(hdrBytes).order(ByteOrder.BIG_ENDIAN)
        val ver = buf.get()
        val type = buf.get()
        val len = buf.int
        if (ver != KEY_HEADER_VERSION || len <= 0 || len > MAX_PAYLOAD_SIZE) return null
        val body = ByteArray(len)
        inp.readFully(body)
        return type to body
    }

    private fun exchangeSpake2Msgs(): Boolean {
        val ctx = pairingContext ?: return false
        writePacket(0.toByte(), ctx.msg)
        val (type, theirMsg) = readPacket() ?: return false
        if (type != 0.toByte()) return false
        return ctx.initCipher(theirMsg)
    }

    private fun exchangePeerInfo(): Boolean {
        val ctx = pairingContext ?: return false
        val peerBuf = ByteArray(MAX_PEER_INFO_SIZE)
        peerBuf[0] = 0.toByte() // ADB_RSA_PUB_KEY
        val pub = key.adbPublicKey
        pub.copyInto(peerBuf, 1, 0, pub.size.coerceAtMost(MAX_PEER_INFO_SIZE - 1))

        val encrypted = ctx.encrypt(peerBuf) ?: return false
        writePacket(1.toByte(), encrypted)

        val (type, theirEnc) = readPacket() ?: return false
        if (type != 1.toByte()) return false

        val decrypted = ctx.decrypt(theirEnc) ?: throw PerfCatInvalidPairingCodeException()
        return decrypted.size == MAX_PEER_INFO_SIZE
    }

    override fun close() {
        try { inputStream?.close() } catch (_: Throwable) {}
        try { outputStream?.close() } catch (_: Throwable) {}
        try { socket?.close() } catch (_: Throwable) {}
        try { pairingContext?.destroy() } catch (_: Throwable) {}
        pairingContext = null
    }
}

/** Pairing failure that names the stage (connect / tls / spake2 / peer-info) where it broke. */
class PerfCatPairingStageException(message: String, cause: Throwable? = null) : PerfCatAdbException(message, cause)
