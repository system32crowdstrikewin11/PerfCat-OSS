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
    val modelTokens: List<String>
)

data class ChipProfile(
    val rawSocCode: String = "",
    val marketingName: String = "",
    val compactName: String = "",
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
 * SoC & Device Marketing Name + Opt-In Online Exact Chipset Graphic Database:
 * - Resolves 95+ MediaTek, Qualcomm, Samsung Exynos, Google Tensor, Kirin & UNISOC codes offline.
 * - ONLY accesses the network when the user opts in via Settings (`prefs.onlineChipDbEnabled == true`):
 *   1) Device marketing name from jsDelivr `bsthen/device-models/devices.json` (7-day disk cache).
 *   2) Exact marketing chipset graphic (decoded & verified via `BitmapFactory.decodeByteArray` before caching):
 *      - Tier 1: Official MediaTek Brand Assets (`mediatek.com/brand-logos-chips`) transparent front PNG
 *        matching the exact chipset model (e.g. `Dimensity_8300_EN_Transparent_Front_*.png`).
 *      - Tier 2: NanoReview SoC chip render (direct `/common/images/soc/<slug>` + HTML scan for relative & full URLs).
 *      - Tier 3: Exact chipset marketing graphic via Bing thumbnail CDN (`tse2.mm.bing.net/th?q=<chip>+chipset+logo`)
 *        — works for every Dimensity, Snapdragon, Exynos, Tensor, Kirin, Helio, UNISOC & PC GPU/CPU!
 *      - Tier 4: Wikimedia Commons rasterized vendor logo PNG (`iiurlwidth=320`) as last-resort fallback.
 */
object ChipDatabase {
    private const val DEVICE_MODELS_URL = "https://cdn.jsdelivr.net/gh/bsthen/device-models/devices.json"
    private const val SOC_DB_URL = "https://cdn.jsdelivr.net/gh/xTheEc0/Android-Device-Hardware-Specs-Database/database.json"
    private const val MTK_BRAND_ASSETS_URL = "https://www.mediatek.com/brand-logos-chips"
    private const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_IMG_BYTES = 1536 * 1024
    private const val WIKI_UA = "PerfCat/6.7.67 (https://github.com/system32crowdstrikewin11/PerfCat-releases; Android)"
    private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val ABS_IMG_URL_RE = Regex(
        """https?://[^"'\s<>()\\]+\.(?:png|webp|jpg|jpeg)(?:\?[^"'\s<>()\\]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val REL_SOC_IMG_RE = Regex(
        """(?:/common/images/soc/|/assets/images/soc/|/images/soc/)[^"'\s<>()\\]+\.(?:png|webp|jpg|jpeg)""",
        RegexOption.IGNORE_CASE
    )
    private val OG_IMG_RE = Regex(
        """<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image)["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val OG_IMG_REV_RE = Regex(
        """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:image|twitter:image)["']""",
        RegexOption.IGNORE_CASE
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _profile = MutableStateFlow(ChipProfile())
    val profile: StateFlow<ChipProfile> = _profile.asStateFlow()

    @Volatile private var lastResolvedRaw: String = ""
    @Volatile private var lastOnlineFlag: Boolean = false

    private val SOC_TABLE: Map<String, ChipSpec> = mapOf(
        // MediaTek Dimensity
        "MT6993" to ChipSpec("MediaTek Dimensity 9500", "MediaTek", "3nm TSMC", "mediatek-dimensity-9500", listOf("dimensity", "9500")),
        "MT6991" to ChipSpec("MediaTek Dimensity 9400", "MediaTek", "3nm TSMC", "mediatek-dimensity-9400", listOf("dimensity", "9400")),
        "MT6989" to ChipSpec("MediaTek Dimensity 9300", "MediaTek", "4nm TSMC", "mediatek-dimensity-9300", listOf("dimensity", "9300")),
        "MT6985" to ChipSpec("MediaTek Dimensity 9200", "MediaTek", "4nm TSMC", "mediatek-dimensity-9200", listOf("dimensity", "9200")),
        "MT6983" to ChipSpec("MediaTek Dimensity 9000", "MediaTek", "4nm TSMC", "mediatek-dimensity-9000", listOf("dimensity", "9000")),
        "MT6899" to ChipSpec("MediaTek Dimensity 8400", "MediaTek", "4nm TSMC", "mediatek-dimensity-8400", listOf("dimensity", "8400")),
        "MT6897" to ChipSpec("MediaTek Dimensity 8300", "MediaTek", "4nm TSMC", "mediatek-dimensity-8300", listOf("dimensity", "8300")),
        "MT6896" to ChipSpec("MediaTek Dimensity 8200", "MediaTek", "4nm TSMC", "mediatek-dimensity-8200", listOf("dimensity", "8200")),
        "MT6895" to ChipSpec("MediaTek Dimensity 8100", "MediaTek", "5nm TSMC", "mediatek-dimensity-8100", listOf("dimensity", "8100")),
        "MT6893" to ChipSpec("MediaTek Dimensity 1200", "MediaTek", "6nm TSMC", "mediatek-dimensity-1200", listOf("dimensity", "1200")),
        "MT6891" to ChipSpec("MediaTek Dimensity 1100", "MediaTek", "6nm TSMC", "mediatek-dimensity-1100", listOf("dimensity", "1100")),
        "MT6889" to ChipSpec("MediaTek Dimensity 1000+", "MediaTek", "7nm TSMC", "mediatek-dimensity-1000-plus", listOf("dimensity", "1000")),
        "MT6886" to ChipSpec("MediaTek Dimensity 7200", "MediaTek", "4nm TSMC", "mediatek-dimensity-7200", listOf("dimensity", "7200")),
        "MT6878" to ChipSpec("MediaTek Dimensity 7300", "MediaTek", "4nm TSMC", "mediatek-dimensity-7300", listOf("dimensity", "7300")),
        "MT6877" to ChipSpec("MediaTek Dimensity 1080", "MediaTek", "6nm TSMC", "mediatek-dimensity-1080", listOf("dimensity", "1080")),
        "MT6875" to ChipSpec("MediaTek Dimensity 820", "MediaTek", "7nm TSMC", "mediatek-dimensity-820", listOf("dimensity", "820")),
        "MT6873" to ChipSpec("MediaTek Dimensity 800", "MediaTek", "7nm TSMC", "mediatek-dimensity-800", listOf("dimensity", "800")),
        "MT6855" to ChipSpec("MediaTek Dimensity 7020", "MediaTek", "6nm TSMC", "mediatek-dimensity-7020", listOf("dimensity", "7020")),
        "MT6853" to ChipSpec("MediaTek Dimensity 720", "MediaTek", "7nm TSMC", "mediatek-dimensity-720", listOf("dimensity", "720")),
        "MT6835" to ChipSpec("MediaTek Dimensity 6300", "MediaTek", "6nm TSMC", "mediatek-dimensity-6300", listOf("dimensity", "6300")),
        "MT6833" to ChipSpec("MediaTek Dimensity 700", "MediaTek", "7nm TSMC", "mediatek-dimensity-700", listOf("dimensity", "700")),
        // MediaTek Helio
        "MT6789" to ChipSpec("MediaTek Helio G99", "MediaTek", "6nm TSMC", "mediatek-helio-g99", listOf("helio", "g99")),
        "MT6785" to ChipSpec("MediaTek Helio G95", "MediaTek", "12nm TSMC", "mediatek-helio-g95", listOf("helio", "g95")),
        "MT6781" to ChipSpec("MediaTek Helio G96", "MediaTek", "12nm TSMC", "mediatek-helio-g96", listOf("helio", "g96")),
        "MT6769" to ChipSpec("MediaTek Helio G85", "MediaTek", "12nm TSMC", "mediatek-helio-g85", listOf("helio", "g85")),
        "MT6768" to ChipSpec("MediaTek Helio G85", "MediaTek", "12nm TSMC", "mediatek-helio-g85", listOf("helio", "g85")),
        "MT6765" to ChipSpec("MediaTek Helio G35", "MediaTek", "12nm TSMC", "mediatek-helio-g35", listOf("helio", "g35")),
        "MT6762" to ChipSpec("MediaTek Helio P22", "MediaTek", "12nm TSMC", "mediatek-helio-p22", listOf("helio", "p22")),
        // Qualcomm Snapdragon 8 Series
        "SM8850" to ChipSpec("Qualcomm Snapdragon 8 Elite Gen 5", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite-gen-5", listOf("snapdragon", "elite", "gen", "5")),
        "SM8750" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite", listOf("snapdragon", "8", "elite")),
        "SM8735" to ChipSpec("Qualcomm Snapdragon 8s Gen 4", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-4", listOf("snapdragon", "8s", "4")),
        "SM8650" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-3", listOf("snapdragon", "8", "3")),
        "SM8635" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-3", listOf("snapdragon", "8s", "3")),
        "SM8550" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-2", listOf("snapdragon", "8", "2")),
        "SM8475" to ChipSpec("Qualcomm Snapdragon 8+ Gen 1", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-plus-gen-1", listOf("snapdragon", "8", "1")),
        "SM8450" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-8-gen-1", listOf("snapdragon", "8", "1")),
        "SM8350" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "qualcomm-snapdragon-888", listOf("snapdragon", "888")),
        "SM8250" to ChipSpec("Qualcomm Snapdragon 870", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-870", listOf("snapdragon", "870")),
        "SM8150" to ChipSpec("Qualcomm Snapdragon 855", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-855", listOf("snapdragon", "855")),
        "SDM845" to ChipSpec("Qualcomm Snapdragon 845", "Qualcomm", "10nm Samsung", "qualcomm-snapdragon-845", listOf("snapdragon", "845")),
        "MSM8998" to ChipSpec("Qualcomm Snapdragon 835", "Qualcomm", "10nm Samsung", "qualcomm-snapdragon-835", listOf("snapdragon", "835")),
        // Qualcomm Snapdragon 7 / 6 / 4 Series
        "SM7675" to ChipSpec("Qualcomm Snapdragon 7+ Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-plus-gen-3", listOf("snapdragon", "7", "3")),
        "SM7635" to ChipSpec("Qualcomm Snapdragon 7s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7s-gen-3", listOf("snapdragon", "7s", "3")),
        "SM7550" to ChipSpec("Qualcomm Snapdragon 7 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-gen-3", listOf("snapdragon", "7", "3")),
        "SM7475" to ChipSpec("Qualcomm Snapdragon 7+ Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-plus-gen-2", listOf("snapdragon", "7", "2")),
        "SM7450" to ChipSpec("Qualcomm Snapdragon 7 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-7-gen-1", listOf("snapdragon", "7", "1")),
        "SM7435" to ChipSpec("Qualcomm Snapdragon 7s Gen 2", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-7s-gen-2", listOf("snapdragon", "7s", "2")),
        "SM7325" to ChipSpec("Qualcomm Snapdragon 778G", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-778g", listOf("snapdragon", "778g")),
        "SM7250" to ChipSpec("Qualcomm Snapdragon 765G", "Qualcomm", "7nm Samsung", "qualcomm-snapdragon-765g", listOf("snapdragon", "765g")),
        "SM7150" to ChipSpec("Qualcomm Snapdragon 732G", "Qualcomm", "8nm Samsung", "qualcomm-snapdragon-732g", listOf("snapdragon", "732g")),
        "SM7125" to ChipSpec("Qualcomm Snapdragon 720G", "Qualcomm", "8nm Samsung", "qualcomm-snapdragon-720g", listOf("snapdragon", "720g")),
        "SM6450" to ChipSpec("Qualcomm Snapdragon 6 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-6-gen-1", listOf("snapdragon", "6", "1")),
        "SM6375" to ChipSpec("Qualcomm Snapdragon 695 5G", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-695", listOf("snapdragon", "695")),
        "SM6225" to ChipSpec("Qualcomm Snapdragon 680", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-680", listOf("snapdragon", "680")),
        "SM6115" to ChipSpec("Qualcomm Snapdragon 662", "Qualcomm", "11nm Samsung", "qualcomm-snapdragon-662", listOf("snapdragon", "662")),
        "SM4450" to ChipSpec("Qualcomm Snapdragon 4 Gen 2", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-4-gen-2", listOf("snapdragon", "4", "2")),
        "SM4375" to ChipSpec("Qualcomm Snapdragon 4 Gen 1", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-4-gen-1", listOf("snapdragon", "4", "1")),
        // Qualcomm Board Platform Codenames
        "SUN" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite", listOf("snapdragon", "8", "elite")),
        "PINEAPPLE" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-3", listOf("snapdragon", "8", "3")),
        "CLIFFS" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-3", listOf("snapdragon", "8s", "3")),
        "KALAMA" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-2", listOf("snapdragon", "8", "2")),
        "TARO" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm", "qualcomm-snapdragon-8-gen-1", listOf("snapdragon", "8", "1")),
        "LAHAINA" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "qualcomm-snapdragon-888", listOf("snapdragon", "888")),
        "KONA" to ChipSpec("Qualcomm Snapdragon 865", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-865", listOf("snapdragon", "865")),
        // Samsung Exynos
        "S5E9955" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "samsung-exynos-2500", listOf("exynos", "2500")),
        "S5E9945" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "samsung-exynos-2400", listOf("exynos", "2400")),
        "S5E9925" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "samsung-exynos-2200", listOf("exynos", "2200")),
        "S5E9840" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "samsung-exynos-2100", listOf("exynos", "2100")),
        "S5E9830" to ChipSpec("Samsung Exynos 990", "Samsung", "7nm Samsung", "samsung-exynos-990", listOf("exynos", "990")),
        "S5E8845" to ChipSpec("Samsung Exynos 1480", "Samsung", "4nm Samsung", "samsung-exynos-1480", listOf("exynos", "1480")),
        "S5E8835" to ChipSpec("Samsung Exynos 1380", "Samsung", "5nm Samsung", "samsung-exynos-1380", listOf("exynos", "1380")),
        "S5E8825" to ChipSpec("Samsung Exynos 1280", "Samsung", "5nm Samsung", "samsung-exynos-1280", listOf("exynos", "1280")),
        "EXYNOS2500" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "samsung-exynos-2500", listOf("exynos", "2500")),
        "EXYNOS2400" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "samsung-exynos-2400", listOf("exynos", "2400")),
        "EXYNOS2200" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "samsung-exynos-2200", listOf("exynos", "2200")),
        "EXYNOS2100" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "samsung-exynos-2100", listOf("exynos", "2100")),
        "EXYNOS9810" to ChipSpec("Samsung Exynos 9810", "Samsung", "10nm FinFET", "samsung-exynos-9810", listOf("exynos", "9810")),
        "EXYNOS9611" to ChipSpec("Samsung Exynos 9611", "Samsung", "10nm FinFET", "samsung-exynos-9611", listOf("exynos", "9611")),
        // Google Tensor
        "GS101" to ChipSpec("Google Tensor G1", "Google", "5nm Samsung", "google-tensor", listOf("tensor", "g1")),
        "GS201" to ChipSpec("Google Tensor G2", "Google", "5nm Samsung", "google-tensor-g2", listOf("tensor", "g2")),
        "ZUMA" to ChipSpec("Google Tensor G3", "Google", "4nm Samsung", "google-tensor-g3", listOf("tensor", "g3")),
        "ZUMAPRO" to ChipSpec("Google Tensor G4", "Google", "4nm Samsung", "google-tensor-g4", listOf("tensor", "g4")),
        "LAGOONA" to ChipSpec("Google Tensor G5", "Google", "3nm TSMC", "google-tensor-g5", listOf("tensor", "g5")),
        // HiSilicon Kirin & UNISOC
        "KIRIN9010" to ChipSpec("HiSilicon Kirin 9010", "HiSilicon", "7nm SMIC", "hisilicon-kirin-9010", listOf("kirin", "9010")),
        "KIRIN9000S" to ChipSpec("HiSilicon Kirin 9000S", "HiSilicon", "7nm SMIC", "hisilicon-kirin-9000s", listOf("kirin", "9000s")),
        "KIRIN9000" to ChipSpec("HiSilicon Kirin 9000", "HiSilicon", "5nm TSMC", "hisilicon-kirin-9000", listOf("kirin", "9000")),
        "KIRIN990" to ChipSpec("HiSilicon Kirin 990", "HiSilicon", "7nm TSMC", "hisilicon-kirin-990", listOf("kirin", "990")),
        "UMS9230" to ChipSpec("UNISOC Tiger T616", "UNISOC", "12nm TSMC", "unisoc-t616", listOf("unisoc", "t616")),
        "T820" to ChipSpec("UNISOC T820", "UNISOC", "6nm TSMC", "unisoc-t820", listOf("unisoc", "t820"))
    )

    private fun extractCleanCode(socDisplay: String): String =
        socDisplay.substringBefore("(").trim().uppercase()

    private fun makeCompactChipName(full: String): String {
        return full
            .removePrefix("MediaTek ")
            .removePrefix("Qualcomm ")
            .removePrefix("Samsung ")
            .removePrefix("HiSilicon ")
            .trim()
            .ifBlank { full }
    }

    private fun lookupOfflineSpec(code: String): ChipSpec {
        if (code.contains("I5-6500") || code.contains("INTEL CORE I5")) {
            return ChipSpec("Intel Core i5-6500", "Intel", "14nm Skylake", "", listOf("intel", "i5", "6500"))
        }
        if (code.contains("PENTIUM 4")) {
            return ChipSpec("Intel Pentium 4 HT", "Intel", "90nm Prescott", "", listOf("pentium", "4"))
        }

        val exact = SOC_TABLE[code] ?: SOC_TABLE.entries.firstOrNull { (k, _) -> code.startsWith(k) }?.value
        if (exact != null) {
            if (code.startsWith("MT6897") && DeviceCaps.isDuchamp) {
                return exact.copy(marketingName = "MediaTek Dimensity 8300-Ultra")
            }
            return exact
        }

        return when {
            code.startsWith("MT") -> ChipSpec("MediaTek $code", "MediaTek", "", "", listOf("mediatek", code.lowercase()))
            code.startsWith("SM") || code.startsWith("SDM") || code.startsWith("MSM") || code.startsWith("QCM") ->
                ChipSpec("Qualcomm Snapdragon ($code)", "Qualcomm", "", "", listOf("snapdragon", code.lowercase()))
            code.startsWith("S5E") || code.contains("EXYNOS") -> ChipSpec("Samsung Exynos ($code)", "Samsung", "", "", listOf("exynos", code.lowercase()))
            code.contains("TENSOR") || code.startsWith("GS") -> ChipSpec("Google Tensor ($code)", "Google", "", "", listOf("tensor", code.lowercase()))
            code.contains("KIRIN") -> ChipSpec("HiSilicon $code", "HiSilicon", "", "", listOf("kirin", code.lowercase()))
            else -> ChipSpec(code.ifBlank { Build.HARDWARE.uppercase() }, "Other", "", "", listOf(code.lowercase()))
        }
    }

    private fun cacheDir(context: Context): File = File(context.filesDir, "chip_cache").apply { mkdirs() }

    /** v2 prefix automatically invalidates old generic vendor-logo caches from earlier builds */
    private fun chipImageFile(context: Context, key: String): File {
        val safe = key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
        return File(cacheDir(context), "chip_v2_${safe}.png")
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
        val initChipName = cachedChipName ?: spec.marketingName

        val offlineProfile = ChipProfile(
            rawSocCode = code,
            marketingName = initChipName,
            compactName = makeCompactChipName(initChipName),
            vendor = spec.vendor,
            processNode = spec.processNode,
            deviceMarketingName = cachedDevName ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            imageBitmap = cachedBmp,
            imageCached = cachedBmp != null,
            onlineEnriched = onlineOptIn && (cachedBmp != null || cachedDevName != null),
            loading = onlineOptIn && (forceRefresh || cachedBmp == null || cachedDevName == null),
            statusText = if (!onlineOptIn) "Offline DB (opt-in OFF)" else if (cachedBmp != null) "Chipset graphic cached locally" else "Fetching exact chipset graphic..."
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
            var resolvedChipName = initChipName
            var resolvedBmp = cachedBmp
            var imgSourceTag = ""

            // 1. Device marketing name from jsDelivr (bsthen/device-models)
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

            // 3. Exact marketing chipset graphic pipeline
            if (forceRefresh || resolvedBmp == null) {
                val effectiveSpec = spec.copy(marketingName = resolvedChipName)
                val fetched = fetchExactChipsetGraphic(appCtx, effectiveSpec, code)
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
                compactName = makeCompactChipName(resolvedChipName),
                deviceMarketingName = resolvedDevName ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                imageBitmap = resolvedBmp,
                imageCached = resolvedBmp != null,
                onlineEnriched = (resolvedBmp != null || resolvedDevName != null),
                loading = false,
                statusText = when {
                    resolvedBmp != null && resolvedDevName != null ->
                        "Synced: $resolvedDevName · Graphic cached${if (imgSourceTag.isNotBlank()) " ($imgSourceTag)" else ""}"
                    resolvedBmp != null -> "Chipset graphic cached ($imgSourceTag)"
                    resolvedDevName != null -> "Synced device: $resolvedDevName (chip graphic unavailable)"
                    else -> "Offline specs active (network unreachable)"
                }
            )
        }
    }

    private fun httpGetBytes(
        urlStr: String,
        timeoutMs: Int = 7000,
        userAgent: String = BROWSER_UA,
        accept: String = "*/*",
        referer: String? = null
    ): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", accept)
                if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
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

    private fun downloadAndDecodeBitmap(
        urlStr: String,
        userAgent: String = BROWSER_UA,
        referer: String? = null
    ): Pair<Bitmap, ByteArray>? {
        if (!urlStr.startsWith("http")) return null
        val bytes = httpGetBytes(
            urlStr = urlStr,
            timeoutMs = 7000,
            userAgent = userAgent,
            accept = "image/png,image/webp,image/jpeg,image/*;q=0.8",
            referer = referer
        ) ?: return null
        if (bytes.size !in 256..MAX_IMG_BYTES) return null
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        } ?: return null
        if (bmp.width < 32 || bmp.height < 32) {
            bmp.recycle()
            return null
        }
        return bmp to bytes
    }

    private fun fetchExactChipsetGraphic(context: Context, spec: ChipSpec, rawCode: String): Triple<Bitmap, ByteArray, String>? {
        // Tier 1: Official MediaTek Brand Assets (exact transparent front chip PNG, e.g. Dimensity_8300_EN_Transparent_Front_0823.png)
        if (spec.vendor == "MediaTek") {
            fetchMediaTekOfficialChipPng(context, spec)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "MediaTek Official")
            }
        }

        // Tier 2: NanoReview exact SoC chip render (direct CDN paths + HTML scan for relative/full URLs)
        if (spec.nanoSlug.isNotBlank()) {
            fetchNanoReviewChipImage(spec.nanoSlug)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "NanoReview")
            }
        }

        // Tier 3: Exact chipset marketing graphic via Bing Thumbnail CDN (works for ALL Dimensity, Snapdragon, Exynos, Tensor, Kirin, Helio, UNISOC!)
        val bingQueries = LinkedHashSet<String>().apply {
            val baseName = spec.marketingName.removeSuffix("-Ultra").trim()
            add("$baseName chipset official chip image")
            add("${spec.marketingName} processor chip")
            if (spec.vendor == "Qualcomm") add("$baseName badge chip")
        }
        for (q in bingQueries) {
            fetchBingChipThumbnail(q)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "Chipset Graphic")
            }
        }

        // Tier 4: Wikimedia Commons last-resort vendor logo fallback (auto-rasterized PNG)
        val exactCommonsFiles = when (spec.vendor) {
            "MediaTek" -> listOf("File:Mediatek Logo th.png", "File:MediaTek logo.svg")
            "Qualcomm" -> listOf("File:Snapdragon Logo.svg", "File:Qualcomm-Logo.svg")
            "Samsung" -> listOf("File:Samsung Exynos logo.svg", "File:Exynos logo.svg")
            "Google" -> listOf("File:Google Tensor logo.svg")
            "HiSilicon" -> listOf("File:HiSilicon logo.svg")
            "Intel" -> listOf("File:Intel Core logo 2020.svg", "File:Intel logo (2020, light blue).svg")
            else -> emptyList()
        }
        for (fileTitle in exactCommonsFiles) {
            fetchWikimediaFileThumb(fileTitle, width = 320)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "Wikimedia")
            }
        }
        return null
    }

    /**
     * Parses MediaTek's official Brand Assets page (`mediatek.com/brand-logos-chips`, cached 7 days)
     * and product page for the exact official transparent front chip PNG (e.g. `Dimensity_8300_EN_Transparent_Front_*.png`).
     */
    private fun fetchMediaTekOfficialChipPng(context: Context, spec: ChipSpec): Pair<Bitmap, ByteArray>? {
        val tokens = spec.modelTokens.filter { it.isNotBlank() }
        val numToken = tokens.firstOrNull { it.any { ch -> ch.isDigit() } } ?: return null
        val famToken = tokens.firstOrNull { it == "dimensity" || it == "helio" } ?: "dimensity"

        val cacheFile = File(cacheDir(context), "mtk_brand_assets.html")
        val html = if (cacheFile.exists() && (System.currentTimeMillis() - cacheFile.lastModified()) < CACHE_TTL_MS) {
            try { cacheFile.readText() } catch (_: Throwable) { null }
        } else {
            val bytes = httpGetBytes(MTK_BRAND_ASSETS_URL, timeoutMs = 8000, userAgent = BROWSER_UA, accept = "text/html,*/*")
            val txt = bytes?.let { String(it, Charsets.UTF_8) }
            if (!txt.isNullOrBlank() && txt.length > 4000) {
                try { cacheFile.writeText(txt) } catch (_: Throwable) {}
            }
            txt
        }

        if (!html.isNullOrBlank()) {
            val allImgs = ABS_IMG_URL_RE.findAll(html).map { it.value.replace("&amp;", "&") }.distinct().toList()
            val bestExact = allImgs.filter { url ->
                val low = url.lowercase()
                low.contains(famToken) && low.contains(numToken) && !low.contains("banner") && !low.contains("hero")
            }.sortedByDescending { url ->
                val low = url.lowercase()
                (if (low.contains("transparent")) 4 else 0) +
                    (if (low.contains("front")) 3 else 0) +
                    (if (low.endsWith(".png")) 2 else 0)
            }
            for (u in bestExact.take(3)) {
                downloadAndDecodeBitmap(u, userAgent = BROWSER_UA, referer = MTK_BRAND_ASSETS_URL)?.let { return it }
            }
        }

        // Fallback: MediaTek product page chip image matching family + model number
        if (spec.nanoSlug.isNotBlank()) {
            val prodUrl = "https://www.mediatek.com/products/smartphones/${spec.nanoSlug}"
            val pBytes = httpGetBytes(prodUrl, timeoutMs = 6500, userAgent = BROWSER_UA, accept = "text/html,*/*")
            if (pBytes != null) {
                val pHtml = String(pBytes, Charsets.UTF_8)
                val pImgs = ABS_IMG_URL_RE.findAll(pHtml).map { it.value.replace("&amp;", "&") }.distinct().filter { url ->
                    val low = url.lowercase()
                    low.contains(numToken) && (low.contains("chip") || low.contains(famToken) || low.contains("transparent"))
                }.toList()
                for (u in pImgs.take(3)) {
                    downloadAndDecodeBitmap(u, userAgent = BROWSER_UA, referer = prodUrl)?.let { return it }
                }
            }
        }
        return null
    }

    private fun fetchNanoReviewChipImage(slug: String): Pair<Bitmap, ByteArray>? {
        val pageUrl = "https://nanoreview.net/en/soc/$slug"
        // Fast direct CDN guesses first
        val directUrls = listOf(
            "https://nanoreview.net/common/images/soc/$slug.webp",
            "https://nanoreview.net/common/images/soc/$slug.jpg",
            "https://nanoreview.net/common/images/soc/$slug.png"
        )
        for (u in directUrls) {
            downloadAndDecodeBitmap(u, userAgent = BROWSER_UA, referer = pageUrl)?.let { return it }
        }

        // Parse HTML for relative or absolute `/common/images/soc/...` or `og:image`
        val htmlBytes = httpGetBytes(pageUrl, timeoutMs = 6500, userAgent = BROWSER_UA, accept = "text/html,*/*") ?: return null
        val html = String(htmlBytes.copyOfRange(0, minOf(htmlBytes.size, 96_000)), Charsets.UTF_8)
        val urls = LinkedHashSet<String>()
        REL_SOC_IMG_RE.findAll(html).forEach { urls.add("https://nanoreview.net${it.value}") }
        ABS_IMG_URL_RE.findAll(html).forEach { m ->
            val u = m.value
            if (u.contains("/soc/", ignoreCase = true) || u.contains(slug, ignoreCase = true)) urls.add(u)
        }
        OG_IMG_RE.find(html)?.groupValues?.getOrNull(1)?.let { urls.add(it) }
        OG_IMG_REV_RE.find(html)?.groupValues?.getOrNull(1)?.let { urls.add(it) }

        for (raw in urls.take(5)) {
            val resolved = when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("/") -> "https://nanoreview.net$raw"
                else -> raw
            }
            downloadAndDecodeBitmap(resolved, userAgent = BROWSER_UA, referer = pageUrl)?.let { return it }
        }
        return null
    }

    private fun fetchBingChipThumbnail(query: String): Pair<Bitmap, ByteArray>? {
        val enc = URLEncoder.encode(query, "UTF-8")
        val url = "https://tse2.mm.bing.net/th?q=$enc&w=256&h=256&c=7&rs=1&p=0"
        return downloadAndDecodeBitmap(url, userAgent = BROWSER_UA)
    }

    private fun fetchWikimediaFileThumb(fileTitle: String, width: Int): Pair<Bitmap, ByteArray>? {
        val enc = URLEncoder.encode(fileTitle, "UTF-8")
        val apiUrl = "https://commons.wikimedia.org/w/api.php?action=query&titles=$enc&prop=imageinfo&iiprop=url|mime&iiurlwidth=$width&format=json"
        val bytes = httpGetBytes(apiUrl, timeoutMs = 6000, userAgent = WIKI_UA, accept = "application/json") ?: return null
        return try {
            val pages = JSONObject(String(bytes, Charsets.UTF_8))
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
        val jsonText = if (cacheFile.exists() && (System.currentTimeMillis() - cacheFile.lastModified()) < CACHE_TTL_MS) {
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
        val jsonText = if (cacheFile.exists() && (System.currentTimeMillis() - cacheFile.lastModified()) < CACHE_TTL_MS) {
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
