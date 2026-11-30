package com.perfcat.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.perfcat.app.PerfCatApp
import com.perfcat.app.adb.PerfCatAdbPorts
import com.perfcat.app.root.DeviceCaps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ChipSpec(
    val marketingName: String,
    val vendor: String,
    val processNode: String,
    val wikiTitle: String
)

data class ChipProfile(
    val rawSocCode: String = "",
    val marketingName: String = "",
    val vendor: String = "Other",
    val processNode: String = "",
    val deviceMarketingName: String = "",
    val imageBitmap: Bitmap? = null,
    val imageCached: Boolean = false,
    val onlineEnriched: Boolean = false,
    val loading: Boolean = false,
    val statusText: String = "Offline chip database"
)

/**
 * SoC & Device Marketing Name + Optional Opt-In Online Chip Image Database:
 * - Always resolves 95+ MediaTek, Qualcomm, Samsung Exynos, Google Tensor, Kirin & UNISOC codes offline.
 * - ONLY accesses the network when the user explicitly opts in (`prefs.onlineChipDbEnabled == true`):
 *   1) Device model -> Marketing name from jsDelivr `bsthen/device-models/devices.json` (7-day disk cache).
 *   2) Chip marketing name & official chip artwork from Wikipedia REST API / Wikimedia Commons (local image cache).
 */
object ChipDatabase {
    private const val DEVICE_MODELS_URL = "https://cdn.jsdelivr.net/gh/bsthen/device-models/devices.json"
    private const val DEVICE_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_IMG_BYTES = 768 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _profile = MutableStateFlow(ChipProfile())
    val profile: StateFlow<ChipProfile> = _profile.asStateFlow()

    @Volatile private var lastResolvedRaw: String = ""
    @Volatile private var lastOnlineFlag: Boolean = false

    private val SOC_TABLE: Map<String, ChipSpec> = mapOf(
        // MediaTek Dimensity
        "MT6993" to ChipSpec("MediaTek Dimensity 9500", "MediaTek", "3nm TSMC", "MediaTek_Dimensity_9500"),
        "MT6991" to ChipSpec("MediaTek Dimensity 9400", "MediaTek", "3nm TSMC", "MediaTek_Dimensity_9400"),
        "MT6989" to ChipSpec("MediaTek Dimensity 9300", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_9300"),
        "MT6985" to ChipSpec("MediaTek Dimensity 9200", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_9200"),
        "MT6983" to ChipSpec("MediaTek Dimensity 9000", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_9000"),
        "MT6899" to ChipSpec("MediaTek Dimensity 8400", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_8400"),
        "MT6897" to ChipSpec("MediaTek Dimensity 8300", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_8300"),
        "MT6896" to ChipSpec("MediaTek Dimensity 8200", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_8200"),
        "MT6895" to ChipSpec("MediaTek Dimensity 8100", "MediaTek", "5nm TSMC", "MediaTek_Dimensity_8100"),
        "MT6893" to ChipSpec("MediaTek Dimensity 1200", "MediaTek", "6nm TSMC", "MediaTek_Dimensity_1200"),
        "MT6891" to ChipSpec("MediaTek Dimensity 1100", "MediaTek", "6nm TSMC", "MediaTek_Dimensity_1100"),
        "MT6889" to ChipSpec("MediaTek Dimensity 1000+", "MediaTek", "7nm TSMC", "MediaTek_Dimensity_1000"),
        "MT6886" to ChipSpec("MediaTek Dimensity 7200", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_7200"),
        "MT6878" to ChipSpec("MediaTek Dimensity 7300", "MediaTek", "4nm TSMC", "MediaTek_Dimensity_7300"),
        "MT6877" to ChipSpec("MediaTek Dimensity 1080 / 900", "MediaTek", "6nm TSMC", "MediaTek_Dimensity_900"),
        "MT6875" to ChipSpec("MediaTek Dimensity 820", "MediaTek", "7nm TSMC", "MediaTek_Dimensity_800"),
        "MT6873" to ChipSpec("MediaTek Dimensity 800", "MediaTek", "7nm TSMC", "MediaTek_Dimensity_800"),
        "MT6855" to ChipSpec("MediaTek Dimensity 7020 / 930", "MediaTek", "6nm TSMC", "MediaTek"),
        "MT6853" to ChipSpec("MediaTek Dimensity 720", "MediaTek", "7nm TSMC", "MediaTek"),
        "MT6835" to ChipSpec("MediaTek Dimensity 6300 / 6100+", "MediaTek", "6nm TSMC", "MediaTek"),
        "MT6833" to ChipSpec("MediaTek Dimensity 700 / 6020", "MediaTek", "7nm TSMC", "MediaTek"),
        // MediaTek Helio
        "MT6789" to ChipSpec("MediaTek Helio G99 / G100", "MediaTek", "6nm TSMC", "MediaTek"),
        "MT6785" to ChipSpec("MediaTek Helio G95 / G90T", "MediaTek", "12nm TSMC", "MediaTek"),
        "MT6781" to ChipSpec("MediaTek Helio G96", "MediaTek", "12nm TSMC", "MediaTek"),
        "MT6769" to ChipSpec("MediaTek Helio G85 / G80", "MediaTek", "12nm TSMC", "MediaTek"),
        "MT6768" to ChipSpec("MediaTek Helio G85 / P65", "MediaTek", "12nm TSMC", "MediaTek"),
        "MT6765" to ChipSpec("MediaTek Helio G35 / P35", "MediaTek", "12nm TSMC", "MediaTek"),
        "MT6762" to ChipSpec("MediaTek Helio P22", "MediaTek", "12nm TSMC", "MediaTek"),
        // Qualcomm Snapdragon 8 Series
        "SM8850" to ChipSpec("Qualcomm Snapdragon 8 Elite Gen 5", "Qualcomm", "3nm TSMC", "Qualcomm_Snapdragon"),
        "SM8750" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "Qualcomm_Snapdragon"),
        "SM8735" to ChipSpec("Qualcomm Snapdragon 8s Gen 4", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM8650" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM8635" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM8550" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM8475" to ChipSpec("Qualcomm Snapdragon 8+ Gen 1", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM8450" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm Samsung", "Qualcomm_Snapdragon"),
        "SM8350" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "Qualcomm_Snapdragon"),
        "SM8250" to ChipSpec("Qualcomm Snapdragon 870 / 865", "Qualcomm", "7nm TSMC", "Qualcomm_Snapdragon"),
        "SM8150" to ChipSpec("Qualcomm Snapdragon 855", "Qualcomm", "7nm TSMC", "Qualcomm_Snapdragon"),
        "SDM845" to ChipSpec("Qualcomm Snapdragon 845", "Qualcomm", "10nm Samsung", "Qualcomm_Snapdragon"),
        "MSM8998" to ChipSpec("Qualcomm Snapdragon 835", "Qualcomm", "10nm Samsung", "Qualcomm_Snapdragon"),
        // Qualcomm Snapdragon 7 / 6 / 4 Series
        "SM7675" to ChipSpec("Qualcomm Snapdragon 7+ Gen 3", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM7635" to ChipSpec("Qualcomm Snapdragon 7s Gen 3", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM7550" to ChipSpec("Qualcomm Snapdragon 7 Gen 3", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM7475" to ChipSpec("Qualcomm Snapdragon 7+ Gen 2", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "SM7450" to ChipSpec("Qualcomm Snapdragon 7 Gen 1", "Qualcomm", "4nm Samsung", "Qualcomm_Snapdragon"),
        "SM7435" to ChipSpec("Qualcomm Snapdragon 7s Gen 2", "Qualcomm", "4nm Samsung", "Qualcomm_Snapdragon"),
        "SM7325" to ChipSpec("Qualcomm Snapdragon 778G", "Qualcomm", "6nm TSMC", "Qualcomm_Snapdragon"),
        "SM7250" to ChipSpec("Qualcomm Snapdragon 765G", "Qualcomm", "7nm Samsung", "Qualcomm_Snapdragon"),
        "SM7150" to ChipSpec("Qualcomm Snapdragon 732G / 730", "Qualcomm", "8nm Samsung", "Qualcomm_Snapdragon"),
        "SM7125" to ChipSpec("Qualcomm Snapdragon 720G", "Qualcomm", "8nm Samsung", "Qualcomm_Snapdragon"),
        "SM6450" to ChipSpec("Qualcomm Snapdragon 6 Gen 1", "Qualcomm", "4nm Samsung", "Qualcomm_Snapdragon"),
        "SM6375" to ChipSpec("Qualcomm Snapdragon 695 5G", "Qualcomm", "6nm TSMC", "Qualcomm_Snapdragon"),
        "SM6225" to ChipSpec("Qualcomm Snapdragon 680 / 685", "Qualcomm", "6nm TSMC", "Qualcomm_Snapdragon"),
        "SM6115" to ChipSpec("Qualcomm Snapdragon 662", "Qualcomm", "11nm Samsung", "Qualcomm_Snapdragon"),
        "SM4450" to ChipSpec("Qualcomm Snapdragon 4 Gen 2", "Qualcomm", "4nm Samsung", "Qualcomm_Snapdragon"),
        "SM4375" to ChipSpec("Qualcomm Snapdragon 4 Gen 1", "Qualcomm", "6nm TSMC", "Qualcomm_Snapdragon"),
        // Qualcomm Board Platform Codenames
        "SUN" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "Qualcomm_Snapdragon"),
        "PINEAPPLE" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "CLIFFS" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "KALAMA" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "Qualcomm_Snapdragon"),
        "TARO" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm", "Qualcomm_Snapdragon"),
        "LAHAINA" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "Qualcomm_Snapdragon"),
        "KONA" to ChipSpec("Qualcomm Snapdragon 865 / 870", "Qualcomm", "7nm TSMC", "Qualcomm_Snapdragon"),
        // Samsung Exynos
        "S5E9955" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "Exynos"),
        "S5E9945" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "Exynos"),
        "S5E9925" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "Exynos"),
        "S5E9840" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "Exynos"),
        "S5E9830" to ChipSpec("Samsung Exynos 990", "Samsung", "7nm Samsung", "Exynos"),
        "S5E8845" to ChipSpec("Samsung Exynos 1480", "Samsung", "4nm Samsung", "Exynos"),
        "S5E8835" to ChipSpec("Samsung Exynos 1380", "Samsung", "5nm Samsung", "Exynos"),
        "S5E8825" to ChipSpec("Samsung Exynos 1280", "Samsung", "5nm Samsung", "Exynos"),
        "EXYNOS2500" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "Exynos"),
        "EXYNOS2400" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "Exynos"),
        "EXYNOS2200" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "Exynos"),
        "EXYNOS2100" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "Exynos"),
        "EXYNOS9810" to ChipSpec("Samsung Exynos 9810", "Samsung", "10nm FinFET", "Exynos"),
        "EXYNOS9611" to ChipSpec("Samsung Exynos 9611", "Samsung", "10nm FinFET", "Exynos"),
        // Google Tensor
        "GS101" to ChipSpec("Google Tensor G1", "Google", "5nm Samsung", "Google_Tensor"),
        "GS201" to ChipSpec("Google Tensor G2", "Google", "5nm Samsung", "Google_Tensor"),
        "ZUMA" to ChipSpec("Google Tensor G3", "Google", "4nm Samsung", "Google_Tensor"),
        "ZUMAPRO" to ChipSpec("Google Tensor G4", "Google", "4nm Samsung", "Google_Tensor"),
        "LAGOONA" to ChipSpec("Google Tensor G5", "Google", "3nm TSMC", "Google_Tensor"),
        // HiSilicon Kirin & UNISOC
        "KIRIN9010" to ChipSpec("HiSilicon Kirin 9010", "HiSilicon", "7nm SMIC", "HiSilicon"),
        "KIRIN9000S" to ChipSpec("HiSilicon Kirin 9000S", "HiSilicon", "7nm SMIC", "HiSilicon"),
        "KIRIN9000" to ChipSpec("HiSilicon Kirin 9000", "HiSilicon", "5nm TSMC", "HiSilicon"),
        "KIRIN990" to ChipSpec("HiSilicon Kirin 990", "HiSilicon", "7nm TSMC", "HiSilicon"),
        "UMS9230" to ChipSpec("UNISOC Tiger T606 / T616", "UNISOC", "12nm TSMC", "Unisoc"),
        "T820" to ChipSpec("UNISOC T820", "UNISOC", "6nm TSMC", "Unisoc")
    )

    private fun extractCleanCode(socDisplay: String): String {
        return socDisplay.substringBefore("(").trim().uppercase()
    }

    private fun lookupOfflineSpec(code: String): ChipSpec {
        // PC Sim presets
        if (code.contains("I5-6500") || code.contains("INTEL CORE I5")) {
            return ChipSpec("Intel Core i5-6500 + GTX 1050", "Intel", "14nm Skylake", "Skylake_(microarchitecture)")
        }
        if (code.contains("PENTIUM 4")) {
            return ChipSpec("Intel Pentium 4 HT + 8800 GT", "Intel", "90nm Prescott", "Pentium_4")
        }

        // Exact match first, then prefix match (e.g. SM8650-AB -> SM8650, MT6897Z -> MT6897)
        val exact = SOC_TABLE[code] ?: SOC_TABLE.entries.firstOrNull { (k, _) -> code.startsWith(k) }?.value
        if (exact != null) {
            if (code.startsWith("MT6897") && DeviceCaps.isDuchamp) {
                return exact.copy(marketingName = "MediaTek Dimensity 8300-Ultra")
            }
            return exact
        }

        return when {
            code.startsWith("MT") -> ChipSpec("MediaTek $code", "MediaTek", "", "MediaTek")
            code.startsWith("SM") || code.startsWith("SDM") || code.startsWith("MSM") || code.startsWith("QCM") ->
                ChipSpec("Qualcomm Snapdragon ($code)", "Qualcomm", "", "Qualcomm_Snapdragon")
            code.startsWith("S5E") || code.contains("EXYNOS") -> ChipSpec("Samsung Exynos ($code)", "Samsung", "", "Exynos")
            code.contains("TENSOR") || code.startsWith("GS") -> ChipSpec("Google Tensor ($code)", "Google", "", "Google_Tensor")
            code.contains("KIRIN") -> ChipSpec("HiSilicon $code", "HiSilicon", "", "HiSilicon")
            else -> ChipSpec(code.ifBlank { Build.HARDWARE.uppercase() }, "Other", "", code)
        }
    }

    private fun cacheDir(context: Context): File = File(context.filesDir, "chip_cache").apply { mkdirs() }

    private fun chipImageFile(context: Context, key: String): File {
        val safe = key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
        return File(cacheDir(context), "chip_${safe}.img")
    }

    private fun loadCachedBitmap(context: Context, key: String): Bitmap? {
        val f = chipImageFile(context, key)
        if (!f.exists() || f.length() < 128L) return null
        return try {
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (_: Throwable) {
            null
        }
    }

    fun clearCache(context: Context) {
        try {
            cacheDir(context).listFiles()?.forEach { it.delete() }
            val prefs = PerfCatApp.instance.prefs
            prefs.cachedChipMarketingName = ""
            prefs.cachedDeviceMarketingName = ""
        } catch (_: Throwable) {}
        lastResolvedRaw = ""
        _profile.value = _profile.value.copy(
            imageBitmap = null,
            imageCached = false,
            onlineEnriched = false,
            statusText = "Cache cleared"
        )
    }

    /**
     * Resolves chip marketing name + cached image immediately offline, and ONLY performs online
     * enrichment if `prefs.onlineChipDbEnabled == true` (strictly opt-in!).
     */
    fun ensureResolved(context: Context, socDisplay: String, forceRefresh: Boolean = false) {
        val appCtx = context.applicationContext
        val prefs = PerfCatApp.instance.prefs
        val onlineOptIn = prefs.onlineChipDbEnabled
        val code = extractCleanCode(socDisplay)
        if (code.isBlank()) return
        if (!forceRefresh && code == lastResolvedRaw && onlineOptIn == lastOnlineFlag) return

        lastResolvedRaw = code
        lastOnlineFlag = onlineOptIn

        val spec = lookupOfflineSpec(code)
        val cachedBmp = if (onlineOptIn) loadCachedBitmap(appCtx, code) else null
        val cachedChipName = if (onlineOptIn) prefs.cachedChipMarketingName.takeIf { it.isNotBlank() } else null
        val cachedDevName = if (onlineOptIn) prefs.cachedDeviceMarketingName.takeIf { it.isNotBlank() } else null

        val offlineProfile = ChipProfile(
            rawSocCode = code,
            marketingName = cachedChipName ?: spec.marketingName,
            vendor = spec.vendor,
            processNode = spec.processNode,
            deviceMarketingName = cachedDevName ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            imageBitmap = cachedBmp,
            imageCached = cachedBmp != null,
            onlineEnriched = onlineOptIn && (cachedBmp != null || cachedDevName != null),
            loading = onlineOptIn && (forceRefresh || cachedBmp == null || cachedDevName == null),
            statusText = if (!onlineOptIn) "Offline chip database (Online DB opt-in OFF)" else if (cachedBmp != null) "Online DB cached locally" else "Fetching online chip DB..."
        )
        _profile.value = offlineProfile

        if (!onlineOptIn) return
        if (!forceRefresh && cachedBmp != null && cachedDevName != null) return

        scope.launch {
            val netCheck = PerfCatAdbPorts.checkNetworkSocketAccess(appCtx)
            if (!netCheck.allowed) {
                _profile.value = _profile.value.copy(
                    loading = false,
                    statusText = "Network blocked by ROM firewall — allow network access in App Info"
                )
                return@launch
            }

            var resolvedDevName = cachedDevName
            var resolvedChipName = cachedChipName ?: spec.marketingName
            var resolvedBmp = cachedBmp

            // 1. Device model marketing name from jsDelivr (bsthen/device-models)
            if (forceRefresh || resolvedDevName == null) {
                fetchDeviceMarketingName(appCtx)?.let {
                    resolvedDevName = it
                    prefs.cachedDeviceMarketingName = it
                }
            }

            // 2. Wikipedia REST summary + official chip image/logo thumbnail
            if (forceRefresh || resolvedBmp == null) {
                val (wikiTitle, imgBytes) = fetchWikiChipSummaryAndImage(spec, code)
                if (!wikiTitle.isNullOrBlank() && spec.marketingName.contains("(")) {
                    resolvedChipName = wikiTitle
                    prefs.cachedChipMarketingName = wikiTitle
                }
                if (imgBytes != null && imgBytes.size in 128..MAX_IMG_BYTES) {
                    val f = chipImageFile(appCtx, code)
                    try {
                        f.writeBytes(imgBytes)
                        resolvedBmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.size)
                    } catch (_: Throwable) {}
                }
            }

            _profile.value = _profile.value.copy(
                marketingName = resolvedChipName,
                deviceMarketingName = resolvedDevName ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                imageBitmap = resolvedBmp,
                imageCached = resolvedBmp != null,
                onlineEnriched = (resolvedBmp != null || resolvedDevName != null),
                loading = false,
                statusText = when {
                    resolvedBmp != null && resolvedDevName != null -> "Synced: $resolvedDevName · Chip image cached"
                    resolvedBmp != null -> "Chip image cached locally"
                    resolvedDevName != null -> "Synced device: $resolvedDevName"
                    else -> "Offline specs active (no online image found)"
                }
            )
        }
    }

    private fun httpGetBytes(urlStr: String, timeoutMs: Int = 6000): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "PerfCat/6.7.67 (Android Hardware Monitor)")
            }
            if (conn.responseCode !in 200..299) return null
            val len = conn.contentLength
            if (len > 4 * 1024 * 1024) return null
            conn.inputStream.use { it.readBytes() }
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun fetchDeviceMarketingName(context: Context): String? {
        val cacheFile = File(cacheDir(context), "devices.json")
        val jsonText = if (cacheFile.exists() && (System.currentTimeMillis() - cacheFile.lastModified()) < DEVICE_CACHE_TTL_MS) {
            try { cacheFile.readText() } catch (_: Throwable) { null }
        } else {
            val bytes = httpGetBytes(DEVICE_MODELS_URL, timeoutMs = 8000) ?: return null
            val txt = String(bytes, Charsets.UTF_8)
            try { cacheFile.writeText(txt) } catch (_: Throwable) {}
            txt
        } ?: return null

        return try {
            val root = JSONObject(jsonText)
            val candidates = listOf(Build.MODEL, Build.MODEL.uppercase(), Build.DEVICE, Build.PRODUCT)
            for (key in candidates) {
                val entry = root.optJSONObject(key) ?: continue
                val name = entry.optString("name", "").trim()
                val brand = entry.optString("brand", "").trim()
                if (name.isNotBlank()) {
                    return if (brand.isNotBlank() && !name.startsWith(brand, ignoreCase = true)) "$brand $name" else name
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun fetchWikiChipSummaryAndImage(spec: ChipSpec, rawCode: String): Pair<String?, ByteArray?> {
        val titlesToTry = LinkedHashSet<String>().apply {
            if (spec.wikiTitle.isNotBlank()) add(spec.wikiTitle)
            if (spec.marketingName.isNotBlank()) add(spec.marketingName.replace(" ", "_"))
            when (spec.vendor) {
                "MediaTek" -> add("MediaTek")
                "Qualcomm" -> add("Qualcomm_Snapdragon")
                "Samsung" -> add("Exynos")
                "Google" -> add("Google_Tensor")
                "HiSilicon" -> add("HiSilicon")
                "Intel" -> add("Intel_Core")
            }
        }

        var bestTitle: String? = null
        for (title in titlesToTry) {
            val enc = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
            val bytes = httpGetBytes("https://en.wikipedia.org/api/rest_v1/page/summary/$enc", timeoutMs = 5500) ?: continue
            val obj = try { JSONObject(String(bytes, Charsets.UTF_8)) } catch (_: Throwable) { continue }
            val pageTitle = obj.optString("title", "").trim()
            if (bestTitle == null && pageTitle.isNotBlank() && !pageTitle.equals("Not found.", true)) {
                bestTitle = pageTitle
            }
            val thumbUrl = obj.optJSONObject("thumbnail")?.optString("source", "").orEmpty()
                .ifBlank { obj.optJSONObject("originalimage")?.optString("source", "").orEmpty() }
            if (thumbUrl.startsWith("https://")) {
                val img = httpGetBytes(thumbUrl, timeoutMs = 6000)
                if (img != null && img.size in 128..MAX_IMG_BYTES) {
                    return bestTitle to img
                }
            }
        }

        // Fallback search for unknown SoC codes
        if (rawCode.length >= 4) {
            val q = URLEncoder.encode("$rawCode mobile SoC", "UTF-8")
            val bytes = httpGetBytes("https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$q&format=json&srlimit=1", timeoutMs = 5000)
            if (bytes != null) {
                try {
                    val arr = JSONObject(String(bytes, Charsets.UTF_8)).optJSONObject("query")?.optJSONArray("search")
                    val hit = arr?.optJSONObject(0)?.optString("title", "")?.trim()
                    if (!hit.isNullOrBlank()) return hit to null
                } catch (_: Throwable) {}
            }
        }
        return bestTitle to null
    }
}
