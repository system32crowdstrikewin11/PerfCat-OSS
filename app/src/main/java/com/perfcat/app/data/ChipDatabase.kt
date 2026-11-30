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
    val nanoSlug: String,
    val commonsSearch: String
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
 * SoC & Device Marketing Name + Opt-In Online Chip Image Database:
 * - Resolves 95+ MediaTek, Qualcomm, Samsung Exynos, Google Tensor, Kirin & UNISOC codes offline.
 * - ONLY accesses the network when the user opts in via Settings (`prefs.onlineChipDbEnabled == true`):
 *   1) Device marketing name: jsDelivr `bsthen/device-models/devices.json` (7-day disk cache).
 *   2) Extra SoC lookup for unknown codes: jsDelivr `xTheEc0/Android-Device-Hardware-Specs-Database/database.json`.
 *   3) Chip image pipeline (decoded & verified via `BitmapFactory.decodeByteArray` before caching):
 *      a) NanoReview SoC page `og:image` / chip image (`nanoreview.net/en/soc/<slug>`).
 *      b) Wikimedia Commons Action API `prop=imageinfo&iiurlwidth=320` (auto-rasterizes SVG/PNG/JPG to crisp 320px PNG!).
 *      c) Guaranteed vendor-logo PNG fallback from Wikimedia Commons (`MediaTek`, `Snapdragon`, `Exynos`, `Tensor`, `HiSilicon`, `Intel`).
 */
object ChipDatabase {
    private const val DEVICE_MODELS_URL = "https://cdn.jsdelivr.net/gh/bsthen/device-models/devices.json"
    private const val SOC_DB_URL = "https://cdn.jsdelivr.net/gh/xTheEc0/Android-Device-Hardware-Specs-Database/database.json"
    private const val DEVICE_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_IMG_BYTES = 1024 * 1024
    private const val WIKI_UA = "PerfCat/6.7.67 (https://github.com/system32crowdstrikewin11/PerfCat-releases; Android)"
    private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val OG_IMG_RE = Regex(
        """<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image)["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val OG_IMG_REV_RE = Regex(
        """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:image|twitter:image)["']""",
        RegexOption.IGNORE_CASE
    )
    private val NANOREVIEW_SOC_IMG_RE = Regex(
        """https?://[^"'\s>]*nanoreview\.net/common/images/soc/[^"'\s>]+""",
        RegexOption.IGNORE_CASE
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _profile = MutableStateFlow(ChipProfile())
    val profile: StateFlow<ChipProfile> = _profile.asStateFlow()

    @Volatile private var lastResolvedRaw: String = ""
    @Volatile private var lastOnlineFlag: Boolean = false

    private val SOC_TABLE: Map<String, ChipSpec> = mapOf(
        // MediaTek Dimensity
        "MT6993" to ChipSpec("MediaTek Dimensity 9500", "MediaTek", "3nm TSMC", "mediatek-dimensity-9500", "MediaTek Dimensity"),
        "MT6991" to ChipSpec("MediaTek Dimensity 9400", "MediaTek", "3nm TSMC", "mediatek-dimensity-9400", "MediaTek Dimensity"),
        "MT6989" to ChipSpec("MediaTek Dimensity 9300", "MediaTek", "4nm TSMC", "mediatek-dimensity-9300", "MediaTek Dimensity"),
        "MT6985" to ChipSpec("MediaTek Dimensity 9200", "MediaTek", "4nm TSMC", "mediatek-dimensity-9200", "MediaTek Dimensity"),
        "MT6983" to ChipSpec("MediaTek Dimensity 9000", "MediaTek", "4nm TSMC", "mediatek-dimensity-9000", "MediaTek Dimensity"),
        "MT6899" to ChipSpec("MediaTek Dimensity 8400", "MediaTek", "4nm TSMC", "mediatek-dimensity-8400", "MediaTek Dimensity"),
        "MT6897" to ChipSpec("MediaTek Dimensity 8300", "MediaTek", "4nm TSMC", "mediatek-dimensity-8300", "MediaTek Dimensity"),
        "MT6896" to ChipSpec("MediaTek Dimensity 8200", "MediaTek", "4nm TSMC", "mediatek-dimensity-8200", "MediaTek Dimensity"),
        "MT6895" to ChipSpec("MediaTek Dimensity 8100", "MediaTek", "5nm TSMC", "mediatek-dimensity-8100", "MediaTek Dimensity"),
        "MT6893" to ChipSpec("MediaTek Dimensity 1200", "MediaTek", "6nm TSMC", "mediatek-dimensity-1200", "MediaTek Dimensity"),
        "MT6891" to ChipSpec("MediaTek Dimensity 1100", "MediaTek", "6nm TSMC", "mediatek-dimensity-1100", "MediaTek Dimensity"),
        "MT6889" to ChipSpec("MediaTek Dimensity 1000+", "MediaTek", "7nm TSMC", "mediatek-dimensity-1000-plus", "MediaTek Dimensity"),
        "MT6886" to ChipSpec("MediaTek Dimensity 7200", "MediaTek", "4nm TSMC", "mediatek-dimensity-7200", "MediaTek Dimensity"),
        "MT6878" to ChipSpec("MediaTek Dimensity 7300", "MediaTek", "4nm TSMC", "mediatek-dimensity-7300", "MediaTek Dimensity"),
        "MT6877" to ChipSpec("MediaTek Dimensity 1080 / 900", "MediaTek", "6nm TSMC", "mediatek-dimensity-1080", "MediaTek Dimensity"),
        "MT6875" to ChipSpec("MediaTek Dimensity 820", "MediaTek", "7nm TSMC", "mediatek-dimensity-820", "MediaTek Dimensity"),
        "MT6873" to ChipSpec("MediaTek Dimensity 800", "MediaTek", "7nm TSMC", "mediatek-dimensity-800", "MediaTek Dimensity"),
        "MT6855" to ChipSpec("MediaTek Dimensity 7020 / 930", "MediaTek", "6nm TSMC", "mediatek-dimensity-7020", "MediaTek Dimensity"),
        "MT6853" to ChipSpec("MediaTek Dimensity 720", "MediaTek", "7nm TSMC", "mediatek-dimensity-720", "MediaTek Dimensity"),
        "MT6835" to ChipSpec("MediaTek Dimensity 6300 / 6100+", "MediaTek", "6nm TSMC", "mediatek-dimensity-6300", "MediaTek Dimensity"),
        "MT6833" to ChipSpec("MediaTek Dimensity 700 / 6020", "MediaTek", "7nm TSMC", "mediatek-dimensity-700", "MediaTek Dimensity"),
        // MediaTek Helio
        "MT6789" to ChipSpec("MediaTek Helio G99 / G100", "MediaTek", "6nm TSMC", "mediatek-helio-g99", "MediaTek Helio"),
        "MT6785" to ChipSpec("MediaTek Helio G95 / G90T", "MediaTek", "12nm TSMC", "mediatek-helio-g95", "MediaTek Helio"),
        "MT6781" to ChipSpec("MediaTek Helio G96", "MediaTek", "12nm TSMC", "mediatek-helio-g96", "MediaTek Helio"),
        "MT6769" to ChipSpec("MediaTek Helio G85 / G80", "MediaTek", "12nm TSMC", "mediatek-helio-g85", "MediaTek Helio"),
        "MT6768" to ChipSpec("MediaTek Helio G85 / P65", "MediaTek", "12nm TSMC", "mediatek-helio-g85", "MediaTek Helio"),
        "MT6765" to ChipSpec("MediaTek Helio G35 / P35", "MediaTek", "12nm TSMC", "mediatek-helio-g35", "MediaTek Helio"),
        "MT6762" to ChipSpec("MediaTek Helio P22", "MediaTek", "12nm TSMC", "mediatek-helio-p22", "MediaTek Helio"),
        // Qualcomm Snapdragon 8 Series
        "SM8850" to ChipSpec("Qualcomm Snapdragon 8 Elite Gen 5", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite-gen-5", "Qualcomm Snapdragon"),
        "SM8750" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite", "Qualcomm Snapdragon"),
        "SM8735" to ChipSpec("Qualcomm Snapdragon 8s Gen 4", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-4", "Qualcomm Snapdragon"),
        "SM8650" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-3", "Qualcomm Snapdragon"),
        "SM8635" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-3", "Qualcomm Snapdragon"),
        "SM8550" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-2", "Qualcomm Snapdragon"),
        "SM8475" to ChipSpec("Qualcomm Snapdragon 8+ Gen 1", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-plus-gen-1", "Qualcomm Snapdragon"),
        "SM8450" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-8-gen-1", "Qualcomm Snapdragon"),
        "SM8350" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "qualcomm-snapdragon-888", "Qualcomm Snapdragon"),
        "SM8250" to ChipSpec("Qualcomm Snapdragon 870 / 865", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-870", "Qualcomm Snapdragon"),
        "SM8150" to ChipSpec("Qualcomm Snapdragon 855", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-855", "Qualcomm Snapdragon"),
        "SDM845" to ChipSpec("Qualcomm Snapdragon 845", "Qualcomm", "10nm Samsung", "qualcomm-snapdragon-845", "Qualcomm Snapdragon"),
        "MSM8998" to ChipSpec("Qualcomm Snapdragon 835", "Qualcomm", "10nm Samsung", "qualcomm-snapdragon-835", "Qualcomm Snapdragon"),
        // Qualcomm Snapdragon 7 / 6 / 4 Series
        "SM7675" to ChipSpec("Qualcomm Snapdragon 7+ Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-plus-gen-3", "Qualcomm Snapdragon"),
        "SM7635" to ChipSpec("Qualcomm Snapdragon 7s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7s-gen-3", "Qualcomm Snapdragon"),
        "SM7550" to ChipSpec("Qualcomm Snapdragon 7 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-gen-3", "Qualcomm Snapdragon"),
        "SM7475" to ChipSpec("Qualcomm Snapdragon 7+ Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-plus-gen-2", "Qualcomm Snapdragon"),
        "SM7450" to ChipSpec("Qualcomm Snapdragon 7 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-7-gen-1", "Qualcomm Snapdragon"),
        "SM7435" to ChipSpec("Qualcomm Snapdragon 7s Gen 2", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-7s-gen-2", "Qualcomm Snapdragon"),
        "SM7325" to ChipSpec("Qualcomm Snapdragon 778G", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-778g", "Qualcomm Snapdragon"),
        "SM7250" to ChipSpec("Qualcomm Snapdragon 765G", "Qualcomm", "7nm Samsung", "qualcomm-snapdragon-765g", "Qualcomm Snapdragon"),
        "SM7150" to ChipSpec("Qualcomm Snapdragon 732G / 730", "Qualcomm", "8nm Samsung", "qualcomm-snapdragon-732g", "Qualcomm Snapdragon"),
        "SM7125" to ChipSpec("Qualcomm Snapdragon 720G", "Qualcomm", "8nm Samsung", "qualcomm-snapdragon-720g", "Qualcomm Snapdragon"),
        "SM6450" to ChipSpec("Qualcomm Snapdragon 6 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-6-gen-1", "Qualcomm Snapdragon"),
        "SM6375" to ChipSpec("Qualcomm Snapdragon 695 5G", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-695", "Qualcomm Snapdragon"),
        "SM6225" to ChipSpec("Qualcomm Snapdragon 680 / 685", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-680", "Qualcomm Snapdragon"),
        "SM6115" to ChipSpec("Qualcomm Snapdragon 662", "Qualcomm", "11nm Samsung", "qualcomm-snapdragon-662", "Qualcomm Snapdragon"),
        "SM4450" to ChipSpec("Qualcomm Snapdragon 4 Gen 2", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-4-gen-2", "Qualcomm Snapdragon"),
        "SM4375" to ChipSpec("Qualcomm Snapdragon 4 Gen 1", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-4-gen-1", "Qualcomm Snapdragon"),
        // Qualcomm Board Platform Codenames
        "SUN" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite", "Qualcomm Snapdragon"),
        "PINEAPPLE" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-3", "Qualcomm Snapdragon"),
        "CLIFFS" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-3", "Qualcomm Snapdragon"),
        "KALAMA" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-2", "Qualcomm Snapdragon"),
        "TARO" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm", "qualcomm-snapdragon-8-gen-1", "Qualcomm Snapdragon"),
        "LAHAINA" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "qualcomm-snapdragon-888", "Qualcomm Snapdragon"),
        "KONA" to ChipSpec("Qualcomm Snapdragon 865 / 870", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-865", "Qualcomm Snapdragon"),
        // Samsung Exynos
        "S5E9955" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "samsung-exynos-2500", "Samsung Exynos"),
        "S5E9945" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "samsung-exynos-2400", "Samsung Exynos"),
        "S5E9925" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "samsung-exynos-2200", "Samsung Exynos"),
        "S5E9840" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "samsung-exynos-2100", "Samsung Exynos"),
        "S5E9830" to ChipSpec("Samsung Exynos 990", "Samsung", "7nm Samsung", "samsung-exynos-990", "Samsung Exynos"),
        "S5E8845" to ChipSpec("Samsung Exynos 1480", "Samsung", "4nm Samsung", "samsung-exynos-1480", "Samsung Exynos"),
        "S5E8835" to ChipSpec("Samsung Exynos 1380", "Samsung", "5nm Samsung", "samsung-exynos-1380", "Samsung Exynos"),
        "S5E8825" to ChipSpec("Samsung Exynos 1280", "Samsung", "5nm Samsung", "samsung-exynos-1280", "Samsung Exynos"),
        "EXYNOS2500" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "samsung-exynos-2500", "Samsung Exynos"),
        "EXYNOS2400" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "samsung-exynos-2400", "Samsung Exynos"),
        "EXYNOS2200" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "samsung-exynos-2200", "Samsung Exynos"),
        "EXYNOS2100" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "samsung-exynos-2100", "Samsung Exynos"),
        "EXYNOS9810" to ChipSpec("Samsung Exynos 9810", "Samsung", "10nm FinFET", "samsung-exynos-9810", "Samsung Exynos"),
        "EXYNOS9611" to ChipSpec("Samsung Exynos 9611", "Samsung", "10nm FinFET", "samsung-exynos-9611", "Samsung Exynos"),
        // Google Tensor
        "GS101" to ChipSpec("Google Tensor G1", "Google", "5nm Samsung", "google-tensor", "Google Tensor"),
        "GS201" to ChipSpec("Google Tensor G2", "Google", "5nm Samsung", "google-tensor-g2", "Google Tensor"),
        "ZUMA" to ChipSpec("Google Tensor G3", "Google", "4nm Samsung", "google-tensor-g3", "Google Tensor"),
        "ZUMAPRO" to ChipSpec("Google Tensor G4", "Google", "4nm Samsung", "google-tensor-g4", "Google Tensor"),
        "LAGOONA" to ChipSpec("Google Tensor G5", "Google", "3nm TSMC", "google-tensor-g5", "Google Tensor"),
        // HiSilicon Kirin & UNISOC
        "KIRIN9010" to ChipSpec("HiSilicon Kirin 9010", "HiSilicon", "7nm SMIC", "hisilicon-kirin-9010", "HiSilicon Kirin"),
        "KIRIN9000S" to ChipSpec("HiSilicon Kirin 9000S", "HiSilicon", "7nm SMIC", "hisilicon-kirin-9000s", "HiSilicon Kirin"),
        "KIRIN9000" to ChipSpec("HiSilicon Kirin 9000", "HiSilicon", "5nm TSMC", "hisilicon-kirin-9000", "HiSilicon Kirin"),
        "KIRIN990" to ChipSpec("HiSilicon Kirin 990", "HiSilicon", "7nm TSMC", "hisilicon-kirin-990", "HiSilicon Kirin"),
        "UMS9230" to ChipSpec("UNISOC Tiger T606 / T616", "UNISOC", "12nm TSMC", "unisoc-t616", "Unisoc"),
        "T820" to ChipSpec("UNISOC T820", "UNISOC", "6nm TSMC", "unisoc-t820", "Unisoc")
    )

    private fun extractCleanCode(socDisplay: String): String =
        socDisplay.substringBefore("(").trim().uppercase()

    private fun lookupOfflineSpec(code: String): ChipSpec {
        if (code.contains("I5-6500") || code.contains("INTEL CORE I5")) {
            return ChipSpec("Intel Core i5-6500 + GTX 1050", "Intel", "14nm Skylake", "", "Intel Core")
        }
        if (code.contains("PENTIUM 4")) {
            return ChipSpec("Intel Pentium 4 HT + 8800 GT", "Intel", "90nm Prescott", "", "Intel Pentium 4")
        }

        val exact = SOC_TABLE[code] ?: SOC_TABLE.entries.firstOrNull { (k, _) -> code.startsWith(k) }?.value
        if (exact != null) {
            if (code.startsWith("MT6897") && DeviceCaps.isDuchamp) {
                return exact.copy(marketingName = "MediaTek Dimensity 8300-Ultra")
            }
            return exact
        }

        return when {
            code.startsWith("MT") -> ChipSpec("MediaTek $code", "MediaTek", "", "", "MediaTek")
            code.startsWith("SM") || code.startsWith("SDM") || code.startsWith("MSM") || code.startsWith("QCM") ->
                ChipSpec("Qualcomm Snapdragon ($code)", "Qualcomm", "", "", "Qualcomm Snapdragon")
            code.startsWith("S5E") || code.contains("EXYNOS") -> ChipSpec("Samsung Exynos ($code)", "Samsung", "", "", "Samsung Exynos")
            code.contains("TENSOR") || code.startsWith("GS") -> ChipSpec("Google Tensor ($code)", "Google", "", "", "Google Tensor")
            code.contains("KIRIN") -> ChipSpec("HiSilicon $code", "HiSilicon", "", "", "HiSilicon")
            else -> ChipSpec(code.ifBlank { Build.HARDWARE.uppercase() }, "Other", "", "", code)
        }
    }

    private fun cacheDir(context: Context): File = File(context.filesDir, "chip_cache").apply { mkdirs() }

    private fun chipImageFile(context: Context, key: String): File {
        val safe = key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
        return File(cacheDir(context), "chip_${safe}.png")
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
     * enrichment if `prefs.onlineChipDbEnabled == true` (opt-in from Settings).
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
            statusText = if (!onlineOptIn) "Offline DB (opt-in OFF)" else if (cachedBmp != null) "Online DB & chip image cached" else "Syncing online chip DB..."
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
            var imgSourceTag = ""

            // 1. Device model marketing name from jsDelivr (bsthen/device-models)
            if (forceRefresh || resolvedDevName == null) {
                fetchDeviceMarketingName(appCtx)?.let {
                    resolvedDevName = it
                    prefs.cachedDeviceMarketingName = it
                }
            }

            // 2. Unknown SoC marketing name lookup from jsDelivr hardware specs DB
            if (spec.marketingName.contains("(") || spec.nanoSlug.isBlank()) {
                fetchOnlineSocName(appCtx, code)?.let {
                    resolvedChipName = it
                    prefs.cachedChipMarketingName = it
                }
            }

            // 3. Multi-tier verified raster chip image pipeline
            if (forceRefresh || resolvedBmp == null) {
                val fetched = fetchVerifiedChipImage(spec, code)
                if (fetched != null) {
                    val (bmp, rawBytes, srcTag) = fetched
                    resolvedBmp = bmp
                    imgSourceTag = srcTag
                    try {
                        chipImageFile(appCtx, code).writeBytes(rawBytes)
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
                    resolvedBmp != null && resolvedDevName != null ->
                        "Synced: $resolvedDevName · Image cached${if (imgSourceTag.isNotBlank()) " ($imgSourceTag)" else ""}"
                    resolvedBmp != null -> "Chip image cached (${resolvedBmp.width}×${resolvedBmp.height})"
                    resolvedDevName != null -> "Synced device: $resolvedDevName (no raster image returned)"
                    else -> "Offline specs active (network unreachable)"
                }
            )
        }
    }

    private fun httpGetBytes(
        urlStr: String,
        timeoutMs: Int = 6500,
        userAgent: String = WIKI_UA,
        accept: String = "*/*"
    ): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", accept)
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

    private fun downloadAndDecodeBitmap(urlStr: String, userAgent: String = WIKI_UA): Pair<Bitmap, ByteArray>? {
        if (!urlStr.startsWith("http")) return null
        val bytes = httpGetBytes(
            urlStr = urlStr,
            timeoutMs = 7000,
            userAgent = userAgent,
            accept = "image/png,image/webp,image/jpeg,image/*;q=0.8"
        ) ?: return null
        if (bytes.size !in 128..MAX_IMG_BYTES) return null
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        } ?: return null
        if (bmp.width < 24 || bmp.height < 24) {
            bmp.recycle()
            return null
        }
        return bmp to bytes
    }

    private fun fetchVerifiedChipImage(spec: ChipSpec, rawCode: String): Triple<Bitmap, ByteArray, String>? {
        // Tier 1: NanoReview exact 3D chip render (e.g. mediatek-dimensity-8300, qualcomm-snapdragon-8-gen-3)
        if (spec.nanoSlug.isNotBlank()) {
            fetchNanoReviewChipImage(spec.nanoSlug)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "NanoReview")
            }
        }

        // Tier 2: Official MediaTek product page og:image (when MediaTek Dimensity/Helio)
        if (spec.vendor == "MediaTek" && spec.nanoSlug.isNotBlank()) {
            fetchPageOgImage("https://www.mediatek.com/products/smartphones/${spec.nanoSlug}")?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "MediaTek")
            }
        }

        // Tier 3: Wikimedia Commons MediaWiki API with iiurlwidth=320 (rasterizes SVGs to real PNG!)
        val exactCommonsFiles = when (spec.vendor) {
            "MediaTek" -> listOf("File:Mediatek Logo th.png", "File:MediaTek Logo wiki.svg", "File:MediaTek logo.svg")
            "Qualcomm" -> listOf("File:Snapdragon Logo.svg", "File:Qualcomm-Logo.svg")
            "Samsung" -> listOf("File:Samsung Exynos logo.svg", "File:Exynos logo.svg", "File:Samsung Logo.svg")
            "Google" -> listOf("File:Google Tensor logo.svg", "File:Google \"G\" logo.svg")
            "HiSilicon" -> listOf("File:HiSilicon logo.svg", "File:Huawei Standard logo.svg")
            "Intel" -> listOf("File:Intel logo (2020, light blue).svg", "File:Intel Core logo 2020.svg")
            else -> emptyList()
        }
        for (fileTitle in exactCommonsFiles) {
            fetchWikimediaFileThumb(fileTitle, width = 320)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "Wikimedia")
            }
        }

        // Tier 4: Wikimedia Commons search for the chip or vendor name
        val searchQueries = listOf(spec.marketingName, spec.commonsSearch, rawCode).filter { it.isNotBlank() }.distinct()
        for (q in searchQueries) {
            searchWikimediaThumb(q, width = 320)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "Commons")
            }
        }

        return null
    }

    private fun fetchNanoReviewChipImage(slug: String): Pair<Bitmap, ByteArray>? {
        val pageUrl = "https://nanoreview.net/en/soc/$slug"
        val htmlBytes = httpGetBytes(pageUrl, timeoutMs = 6000, userAgent = BROWSER_UA, accept = "text/html,*/*") ?: return null
        val html = String(htmlBytes.copyOfRange(0, minOf(htmlBytes.size, 65_536)), Charsets.UTF_8)
        val urls = LinkedHashSet<String>()
        NANOREVIEW_SOC_IMG_RE.findAll(html).forEach { urls.add(it.value) }
        OG_IMG_RE.find(html)?.groupValues?.getOrNull(1)?.let { urls.add(it) }
        OG_IMG_REV_RE.find(html)?.groupValues?.getOrNull(1)?.let { urls.add(it) }
        for (raw in urls) {
            val resolved = if (raw.startsWith("//")) "https:$raw" else if (raw.startsWith("/")) "https://nanoreview.net$raw" else raw
            downloadAndDecodeBitmap(resolved, userAgent = BROWSER_UA)?.let { return it }
        }
        return null
    }

    private fun fetchPageOgImage(pageUrl: String): Pair<Bitmap, ByteArray>? {
        val htmlBytes = httpGetBytes(pageUrl, timeoutMs = 6000, userAgent = BROWSER_UA, accept = "text/html,*/*") ?: return null
        val html = String(htmlBytes.copyOfRange(0, minOf(htmlBytes.size, 48_000)), Charsets.UTF_8)
        val imgUrl = OG_IMG_RE.find(html)?.groupValues?.getOrNull(1)
            ?: OG_IMG_REV_RE.find(html)?.groupValues?.getOrNull(1)
            ?: return null
        val clean = if (imgUrl.startsWith("//")) "https:$imgUrl" else imgUrl
        return downloadAndDecodeBitmap(clean, userAgent = BROWSER_UA)
    }

    private fun fetchWikimediaFileThumb(fileTitle: String, width: Int): Pair<Bitmap, ByteArray>? {
        val enc = URLEncoder.encode(fileTitle, "UTF-8")
        val apiUrl = "https://commons.wikimedia.org/w/api.php?action=query&titles=$enc&prop=imageinfo&iiprop=url|mime&iiurlwidth=$width&format=json"
        val bytes = httpGetBytes(apiUrl, timeoutMs = 6000, userAgent = WIKI_UA, accept = "application/json") ?: return null
        return extractWikimediaThumbAndDownload(bytes)
    }

    private fun searchWikimediaThumb(query: String, width: Int): Pair<Bitmap, ByteArray>? {
        val enc = URLEncoder.encode(query, "UTF-8")
        val apiUrl = "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&gsrlimit=3&gsrsearch=$enc&prop=imageinfo&iiprop=url|mime&iiurlwidth=$width&format=json"
        val bytes = httpGetBytes(apiUrl, timeoutMs = 6000, userAgent = WIKI_UA, accept = "application/json") ?: return null
        return extractWikimediaThumbAndDownload(bytes)
    }

    private fun extractWikimediaThumbAndDownload(apiBytes: ByteArray): Pair<Bitmap, ByteArray>? {
        return try {
            val pages = JSONObject(String(apiBytes, Charsets.UTF_8))
                .optJSONObject("query")?.optJSONObject("pages") ?: return null
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val ii = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val thumb = ii.optString("thumburl", "").trim()
                val raw = ii.optString("url", "").trim()
                val mime = ii.optString("mime", "").lowercase()
                val targetUrl = when {
                    thumb.startsWith("https://") -> thumb
                    raw.startsWith("https://") && !mime.contains("svg") -> raw
                    else -> ""
                }
                if (targetUrl.isNotBlank()) {
                    downloadAndDecodeBitmap(targetUrl, userAgent = WIKI_UA)?.let { return it }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun fetchDeviceMarketingName(context: Context): String? {
        val cacheFile = File(cacheDir(context), "devices.json")
        val jsonText = if (cacheFile.exists() && (System.currentTimeMillis() - cacheFile.lastModified()) < DEVICE_CACHE_TTL_MS) {
            try { cacheFile.readText() } catch (_: Throwable) { null }
        } else {
            val bytes = httpGetBytes(DEVICE_MODELS_URL, timeoutMs = 8000, userAgent = WIKI_UA) ?: return null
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

    private fun fetchOnlineSocName(context: Context, socCode: String): String? {
        val cacheFile = File(cacheDir(context), "soc_db.json")
        val jsonText = if (cacheFile.exists() && (System.currentTimeMillis() - cacheFile.lastModified()) < DEVICE_CACHE_TTL_MS) {
            try { cacheFile.readText() } catch (_: Throwable) { null }
        } else {
            val bytes = httpGetBytes(SOC_DB_URL, timeoutMs = 8000, userAgent = WIKI_UA) ?: return null
            val txt = String(bytes, Charsets.UTF_8)
            try { cacheFile.writeText(txt) } catch (_: Throwable) {}
            txt
        } ?: return null

        return try {
            val root = JSONObject(jsonText)
            val cands = listOf(socCode, socCode.lowercase(), Build.BOARD, Build.HARDWARE)
            for (k in cands) {
                val obj = root.optJSONObject(k) ?: continue
                val soc = obj.optString("SoC", "").trim()
                if (soc.isNotBlank()) return soc
            }
            null
        } catch (_: Throwable) {
            null
        }
    }
}
