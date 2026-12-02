package com.perfcat.app.root

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

sealed class ThermalDecodeResult {
    data class PlainText(val text: String) : ThermalDecodeResult()
    data class Decrypted(val text: String) : ThermalDecodeResult()
    data class Unsupported(val reason: String) : ThermalDecodeResult()
}

data class ThermalKvEntry(
    val lineIndex: Int,
    val key: String,
    val separator: String,
    val value: String
)

data class ThermalSectionBlock(
    val name: String,
    val headerLineIndex: Int,
    val entries: List<ThermalKvEntry>
) {
    val isSsSection: Boolean
        get() = name.contains("-SS-", ignoreCase = true) ||
            entries.any { it.key.equals("algo_type", ignoreCase = true) && it.value.trim().equals("ss", ignoreCase = true) }
}

/**
 * Xiaomi /odm/etc/thermal-*.conf AES-128-CBC (PKCS#7) codec + lossless section parser & validator.
 * Key and IV are both the 16-byte US-ASCII string "thermalopenssl.h". No header/signature.
 */
object ThermalCrypto {
    private val KEY = "thermalopenssl.h".toByteArray(Charsets.US_ASCII)

    private fun cipher(mode: Int): Cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
        init(mode, SecretKeySpec(KEY, "AES"), IvParameterSpec(KEY))
    }

    // PKCS5Padding in Java is PKCS#7 for 16-byte AES blocks
    fun decrypt(data: ByteArray): String =
        String(cipher(Cipher.DECRYPT_MODE).doFinal(data), Charsets.UTF_8)

    fun encrypt(text: String): ByteArray =
        cipher(Cipher.ENCRYPT_MODE).doFinal(text.toByteArray(Charsets.UTF_8))

    private fun looksLikeValidConfigText(text: String): Boolean {
        if (text.isEmpty()) return false
        var bad = 0
        var printable = 0
        for (ch in text) {
            when {
                ch == '\n' || ch == '\r' || ch == '\t' -> printable++
                ch.code in 32..126 -> printable++
                ch == '\u0000' -> bad += 5
                ch == '\uFFFD' -> bad += 3
                ch.code < 32 -> bad += 2
                else -> bad++
            }
        }
        val total = text.length.coerceAtLeast(1)
        val okRatio = printable.toFloat() / total.toFloat()
        return okRatio >= 0.94f && bad < (total * 0.04f + 3f)
    }

    private fun isLikelyPlainBytes(raw: ByteArray): Boolean {
        if (raw.isEmpty()) return true
        val sampleLen = minOf(raw.size, 4096)
        var nonPrintable = 0
        for (i in 0 until sampleLen) {
            val b = raw[i].toInt() and 0xFF
            if (b == 0) return false
            if (b != 9 && b != 10 && b != 13 && b !in 32..126) {
                nonPrintable++
            }
        }
        return nonPrintable <= (sampleLen * 0.02f)
    }

    /**
     * Auto-detects plain-text vs AES-128-CBC encrypted Xiaomi thermal configs.
     * Never misinterprets unsupported binary / differently-keyed files (like chg-only).
     */
    fun decodeConfigBytes(raw: ByteArray): ThermalDecodeResult {
        if (raw.isEmpty()) return ThermalDecodeResult.PlainText("")
        if (isLikelyPlainBytes(raw)) {
            return ThermalDecodeResult.PlainText(String(raw, Charsets.UTF_8))
        }
        return try {
            val dec = decrypt(raw)
            if (looksLikeValidConfigText(dec)) {
                ThermalDecodeResult.Decrypted(dec)
            } else {
                ThermalDecodeResult.Unsupported("Decrypted output was not valid thermal config text (unsupported key/format).")
            }
        } catch (e: Throwable) {
            ThermalDecodeResult.Unsupported("Unsupported encrypted/binary thermal config (${e.javaClass.simpleName}). Editing disabled to protect file.")
        }
    }

    private val SECTION_RE = Regex("""^\s*\[([^\]]+)\]\s*$""")
    private val KV_RE = Regex("""^(\s*[A-Za-z0-9_.\-]+)([ \t]+)(.*)$""")

    /** Parses [SECTION] blocks and key<whitespace>values lines while retaining exact line indices & whitespace. */
    fun parseSections(text: String): List<ThermalSectionBlock> {
        val lines = text.split("\n")
        val sections = ArrayList<ThermalSectionBlock>(32)
        var curName: String? = null
        var curHeaderIdx = -1
        var curEntries = ArrayList<ThermalKvEntry>()

        fun flush() {
            val nm = curName ?: return
            sections.add(ThermalSectionBlock(nm, curHeaderIdx, curEntries.toList()))
        }

        lines.forEachIndexed { idx, rawLine ->
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) return@forEachIndexed
            val sm = SECTION_RE.matchEntire(line)
            if (sm != null) {
                flush()
                curName = sm.groupValues[1].trim()
                curHeaderIdx = idx
                curEntries = ArrayList()
                return@forEachIndexed
            }
            if (curName != null) {
                val km = KV_RE.matchEntire(line)
                if (km != null) {
                    curEntries.add(
                        ThermalKvEntry(
                            lineIndex = idx,
                            key = km.groupValues[1].trim(),
                            separator = km.groupValues[2],
                            value = km.groupValues[3]
                        )
                    )
                }
            }
        }
        flush()
        return sections
    }

    /** Losslessly rewrites ONLY the lines whose values changed, preserving unknown lines & original whitespace. */
    fun applyLineEdits(originalText: String, editsByLineIndex: Map<Int, String>): String {
        if (editsByLineIndex.isEmpty()) return originalText
        val hasCrLf = originalText.contains("\r\n")
        val lines = originalText.split("\n").toMutableList()
        for ((idx, newVal) in editsByLineIndex) {
            if (idx !in lines.indices) continue
            val origLine = lines[idx].trimEnd('\r')
            val km = KV_RE.matchEntire(origLine)
            if (km != null) {
                val rebuilt = "${km.groupValues[1]}${km.groupValues[2]}${newVal.trim()}"
                lines[idx] = if (hasCrLf) "$rebuilt\r" else rebuilt
            }
        }
        return lines.joinToString("\n")
    }

    private val WS_SPLIT = Regex("""\s+""")

    /**
     * Validates all SS-* sections in the thermal config:
     * - trig, clr, and target are parallel lists -> equal lengths
     * - trig values must ascend
     * - every clr[i] must be strictly less than trig[i]
     * Returns null when valid, or a clear error message explaining the exact section & rule violated.
     */
    fun validateConfig(text: String): String? {
        val sections = parseSections(text)
        for (sec in sections) {
            if (!sec.isSsSection) continue
            val trigStr = sec.entries.firstOrNull { it.key.equals("trig", ignoreCase = true) }?.value?.trim()
            val clrStr = sec.entries.firstOrNull { it.key.equals("clr", ignoreCase = true) }?.value?.trim()
            val targetStr = sec.entries.firstOrNull { it.key.equals("target", ignoreCase = true) }?.value?.trim()

            if (trigStr.isNullOrBlank() && clrStr.isNullOrBlank()) continue

            val trigs = trigStr?.split(WS_SPLIT)?.filter { it.isNotBlank() }?.map {
                it.toLongOrNull() ?: return "[${sec.name}]: invalid numeric value '$it' in trig"
            } ?: emptyList()

            val clrs = clrStr?.split(WS_SPLIT)?.filter { it.isNotBlank() }?.map {
                it.toLongOrNull() ?: return "[${sec.name}]: invalid numeric value '$it' in clr"
            } ?: emptyList()

            val targets = targetStr?.split(WS_SPLIT)?.filter { it.isNotBlank() } ?: emptyList()

            if (trigs.isNotEmpty() && clrs.isNotEmpty() && trigs.size != clrs.size) {
                return "[${sec.name}]: trig (${trigs.size}) and clr (${clrs.size}) must have equal lengths"
            }
            if (trigs.isNotEmpty() && targets.isNotEmpty() && trigs.size != targets.size) {
                return "[${sec.name}]: trig (${trigs.size}) and target (${targets.size}) must have equal lengths"
            }
            for (i in 1 until trigs.size) {
                if (trigs[i] <= trigs[i - 1]) {
                    return "[${sec.name}]: trig values must ascend (${trigs[i - 1]} -> ${trigs[i]})"
                }
            }
            val pairCount = minOf(trigs.size, clrs.size)
            for (i in 0 until pairCount) {
                if (clrs[i] >= trigs[i]) {
                    return "[${sec.name}]: clr[${i}] (${clrs[i]}) must be below trig[${i}] (${trigs[i]})"
                }
            }
        }
        return null
    }
}
