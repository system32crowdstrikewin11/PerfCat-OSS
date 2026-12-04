package com.perfcat.app.adb

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.Key
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * PerfCat's dedicated ADB RSA-2048 identity & TLS 1.3 X.509 certificate manager.
 * Uses distinct KeyStore alias (`_perfcat_adb_enc_key_`), prefs (`perfcat_adb_keystore_v1`),
 * and ADB peer name (`perfcat`) so it never collides with Shizuku.
 */
class PerfCatAdbKey(context: Context, name: String = "perfcat") {
    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ENCRYPTION_KEY_ALIAS = "_perfcat_adb_enc_key_"
        private const val PREF_FILE = "perfcat_adb_keystore_v1"
        private const val PREF_KEY = "perfcat_adbkey"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
        private const val TAG_SIZE = 16

        fun hasStoredKey(context: Context): Boolean {
            return try {
                !context.applicationContext
                    .getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                    .getString(PREF_KEY, null)
                    .isNullOrBlank()
            } catch (_: Throwable) {
                false
            }
        }

        private const val MODULUS_BYTES = 2048 / 8
        private const val MODULUS_WORDS = MODULUS_BYTES / 4
        private const val RSA_PUBKEY_WIRE_SIZE = 524

        private val PADDING = byteArrayOf(
            0x00, 0x01, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, 0x00,
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00,
            0x04, 0x14
        )
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
    private val encryptionKey: Key = getOrCreateEncryptionKey()
    private val privateKey: RSAPrivateKey = getOrCreatePrivateKey()
    private val publicKey: RSAPublicKey = KeyFactory.getInstance("RSA")
        .generatePublic(RSAPublicKeySpec(privateKey.modulus, RSAKeyGenParameterSpec.F4)) as RSAPublicKey
    private val certificate: X509Certificate = buildSelfSignedX509Cert(privateKey, publicKey)

    val adbPublicKey: ByteArray by lazy { encodeAdbPublicKey(publicKey, name) }

    private fun getOrCreateEncryptionKey(): Key {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        return ks.getKey(ENCRYPTION_KEY_ALIAS, null) ?: run {
            val spec = KeyGenParameterSpec.Builder(
                ENCRYPTION_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            gen.init(spec)
            gen.generateKey()
        }
    }

    private fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val out = ByteArray(IV_SIZE + plaintext.size + TAG_SIZE)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey)
        cipher.updateAAD(aad)
        cipher.doFinal(plaintext, 0, plaintext.size, out, IV_SIZE)
        System.arraycopy(cipher.iv, 0, out, 0, IV_SIZE)
        return out
    }

    private fun decrypt(ciphertext: ByteArray, aad: ByteArray): ByteArray? {
        if (ciphertext.size < IV_SIZE + TAG_SIZE) return null
        val params = GCMParameterSpec(8 * TAG_SIZE, ciphertext, 0, IV_SIZE)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey, params)
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext, IV_SIZE, ciphertext.size - IV_SIZE)
    }

    private fun getOrCreatePrivateKey(): RSAPrivateKey {
        val aad = ByteArray(16)
        "perfcat_adbkey".toByteArray().copyInto(aad)

        val storedB64 = prefs.getString(PREF_KEY, null)
        if (!storedB64.isNullOrBlank()) {
            try {
                val ct = Base64.decode(storedB64, Base64.NO_WRAP)
                val pt = decrypt(ct, aad)
                if (pt != null) {
                    return KeyFactory.getInstance("RSA")
                        .generatePrivate(PKCS8EncodedKeySpec(pt)) as RSAPrivateKey
                }
            } catch (_: Throwable) {}
        }

        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA)
        kpg.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
        val priv = kpg.generateKeyPair().private as RSAPrivateKey
        val ct = encrypt(priv.encoded, aad)
        prefs.edit().putString(PREF_KEY, Base64.encodeToString(ct, Base64.NO_WRAP)).apply()
        return priv
    }

    fun sign(data: ByteArray?): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        cipher.update(PADDING)
        return cipher.doFinal(data)
    }

    /** Zero-dependency pure-DER X.509 v3 self-signed cert (CN=00, SHA256withRSA) accepted by Android adbd TLS 1.3 */
    private fun buildSelfSignedX509Cert(priv: RSAPrivateKey, pub: RSAPublicKey): X509Certificate {
        fun derLen(n: Int): ByteArray {
            if (n < 128) return byteArrayOf(n.toByte())
            val tmp = ByteArrayOutputStream()
            var v = n
            val stack = IntArray(4)
            var cnt = 0
            while (v > 0) { stack[cnt++] = v and 0xFF; v = v ushr 8 }
            tmp.write(0x80 or cnt)
            for (i in cnt - 1 downTo 0) tmp.write(stack[i])
            return tmp.toByteArray()
        }
        fun tlv(tag: Int, content: ByteArray): ByteArray {
            val baos = ByteArrayOutputStream(content.size + 6)
            baos.write(tag)
            baos.write(derLen(content.size))
            baos.write(content)
            return baos.toByteArray()
        }
        fun concat(vararg parts: ByteArray): ByteArray {
            val baos = ByteArrayOutputStream()
            for (p in parts) baos.write(p)
            return baos.toByteArray()
        }

        val algId = tlv(0x30, byteArrayOf(
            0x06, 0x09, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b,
            0x05, 0x00
        ))
        val cnName = tlv(0x30, tlv(0x31, tlv(0x30, concat(
            byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03),
            tlv(0x0C, "00".toByteArray(Charsets.UTF_8))
        ))))
        val validity = tlv(0x30, concat(
            tlv(0x17, "700101000000Z".toByteArray(Charsets.US_ASCII)),
            tlv(0x17, "480101000000Z".toByteArray(Charsets.US_ASCII))
        ))
        val version = tlv(0xA0, tlv(0x02, byteArrayOf(2)))
        val serial = tlv(0x02, byteArrayOf(1))
        val spki = pub.encoded

        val tbs = tlv(0x30, concat(version, serial, algId, cnName, validity, cnName, spki))
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(priv)
            update(tbs)
        }.sign()

        val sigBits = ByteArray(sig.size + 1)
        sigBits[0] = 0
        System.arraycopy(sig, 0, sigBits, 1, sig.size)
        val certDer = tlv(0x30, concat(tbs, algId, tlv(0x03, sigBits)))

        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun encodeAdbPublicKey(pub: RSAPublicKey, name: String): ByteArray {
        fun BigInteger.toAdbWords(): IntArray {
            val out = IntArray(MODULUS_WORDS)
            val r32 = BigInteger.ZERO.setBit(32)
            var tmp = this
            for (i in 0 until MODULUS_WORDS) {
                val qr = tmp.divideAndRemainder(r32)
                tmp = qr[0]
                out[i] = qr[1].toInt()
            }
            return out
        }

        val r32 = BigInteger.ZERO.setBit(32)
        val n0inv = pub.modulus.remainder(r32).modInverse(r32).negate()
        val r = BigInteger.ZERO.setBit(MODULUS_BYTES * 8)
        val rr = r.modPow(BigInteger.valueOf(2), pub.modulus)

        val buf = ByteBuffer.allocate(RSA_PUBKEY_WIRE_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MODULUS_WORDS)
        buf.putInt(n0inv.toInt())
        pub.modulus.toAdbWords().forEach { buf.putInt(it) }
        rr.toAdbWords().forEach { buf.putInt(it) }
        buf.putInt(pub.publicExponent.toInt())

        val b64 = Base64.encode(buf.array(), Base64.NO_WRAP)
        val suffix = " $name\u0000".toByteArray(Charsets.UTF_8)
        return ByteArray(b64.size + suffix.size).also {
            b64.copyInto(it, 0)
            suffix.copyInto(it, b64.size)
        }
    }

    private val keyManager = object : X509ExtendedKeyManager() {
        private val alias = "perfcat_adb"
        override fun chooseClientAlias(keyTypes: Array<out String>, issuers: Array<out Principal>?, socket: Socket?): String? =
            if (keyTypes.any { it == "RSA" }) alias else null
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == this.alias) arrayOf(certificate) else null
        override fun getPrivateKey(alias: String?): PrivateKey? =
            if (alias == this.alias) privateKey else null
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    @get:RequiresApi(Build.VERSION_CODES.R)
    private val trustManager by lazy {
        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    @get:RequiresApi(Build.VERSION_CODES.R)
    val sslContext: SSLContext by lazy {
        SSLContext.getInstance("TLSv1.3").apply {
            init(arrayOf(keyManager), arrayOf(trustManager), SecureRandom())
        }
    }
}
