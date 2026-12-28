package com.perfcat.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class ChipSpec(
    val marketingName: String,
    val vendor: String,
    val processNode: String,
    val nanoSlug: String,
    val modelTokens: List<String>,
    val officialUrl: String = ""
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
    val usingCustomImage: Boolean = false,
    val autoCropEnabled: Boolean = true,
    val zoom: Float = 1.0f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val onlineEnriched: Boolean = false,
    val loading: Boolean = false,
    val statusText: String = "Offline chip database"
)

/**
 * SoC & Device Marketing Name + Opt-In Official Chipset Graphic Database + User Framing/Custom Image Engine:
 * - Resolves 100+ MediaTek, Qualcomm Snapdragon, Samsung Exynos, Google Tensor, HiSilicon Kirin & UNISOC codes offline.
 * - ONLY accesses the network when the user opts in via Settings (`prefs.onlineChipDbEnabled == true`):
 *   - Tier 1 Official Vendor Pages:
 *     * MediaTek: `mediatek.com/brand-logos-chips` transparent front chip PNG
 *     * Qualcomm: `qualcomm.com/smartphones/products/<series>-series/<platform>` chip graphic
 *     * Samsung Exynos: `semiconductor.samsung.com/processor/mobile-processor/exynos-<num>/` glowing chip render
 *     * Google Tensor: Wikipedia `Google_Tensor` official chip illustration + NanoReview Tensor render
 *   - Tier 2: NanoReview exact SoC chip render (`nanoreview.net/en/soc/<slug>`)
 *   - Tier 3: Exact chipset marketing graphic CDN (`tse2.mm.bing.net/th`)
 *   - Tier 4: Wikimedia Commons rasterized vendor logo PNG (`iiurlwidth=320`)
 * - Smart Auto-Crop: detects uniform/transparent padding + faint lower reflections (like MediaTek's dark canvas
 *   reflection) and crops tightly around the square chip die automatically (toggleable + user zoom/pan/gallery override!).
 */
object ChipDatabase {
    private const val DEVICE_MODELS_URL = "https://cdn.jsdelivr.net/gh/bsthen/device-models/devices.json"
    private const val SOC_DB_URL = "https://cdn.jsdelivr.net/gh/xTheEc0/Android-Device-Hardware-Specs-Database/database.json"
    private const val MTK_BRAND_ASSETS_URL = "https://www.mediatek.com/brand-logos-chips"
    private const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_IMG_BYTES = 1536 * 1024
    private const val WIKI_UA = "PerfCat/6.7.67 (https://github.com/system32crowdstrikewin11/PerfCat-OSS; Android)"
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
    @Volatile private var lastSocDisplay: String = ""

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
        "MT6879" to ChipSpec("MediaTek Dimensity 7030", "MediaTek", "6nm TSMC", "mediatek-dimensity-7030", listOf("dimensity", "7030")),
        "MT6878" to ChipSpec("MediaTek Dimensity 7300", "MediaTek", "4nm TSMC", "mediatek-dimensity-7300", listOf("dimensity", "7300")),
        "MT6877" to ChipSpec("MediaTek Dimensity 7050", "MediaTek", "6nm TSMC", "mediatek-dimensity-7050", listOf("dimensity", "7050")),
        "MT6875" to ChipSpec("MediaTek Dimensity 820", "MediaTek", "7nm TSMC", "mediatek-dimensity-820", listOf("dimensity", "820")),
        "MT6873" to ChipSpec("MediaTek Dimensity 800", "MediaTek", "7nm TSMC", "mediatek-dimensity-800", listOf("dimensity", "800")),
        "MT6855" to ChipSpec("MediaTek Dimensity 7020", "MediaTek", "6nm TSMC", "mediatek-dimensity-7020", listOf("dimensity", "7020")),
        "MT6853" to ChipSpec("MediaTek Dimensity 720", "MediaTek", "7nm TSMC", "mediatek-dimensity-720", listOf("dimensity", "720")),
        "MT6835" to ChipSpec("MediaTek Dimensity 6300", "MediaTek", "6nm TSMC", "mediatek-dimensity-6300", listOf("dimensity", "6300")),
        "MT6833P" to ChipSpec("MediaTek Dimensity 6080", "MediaTek", "6nm TSMC", "mediatek-dimensity-6080", listOf("dimensity", "6080")),
        "MT6833GP" to ChipSpec("MediaTek Dimensity 6080", "MediaTek", "6nm TSMC", "mediatek-dimensity-6080", listOf("dimensity", "6080")),
        "MT6833" to ChipSpec("MediaTek Dimensity 700", "MediaTek", "7nm TSMC", "mediatek-dimensity-700", listOf("dimensity", "700")),
        // MediaTek Helio
        "MT6789" to ChipSpec("MediaTek Helio G99", "MediaTek", "6nm TSMC", "mediatek-helio-g99", listOf("helio", "g99")),
        "MT8781" to ChipSpec("MediaTek Helio G99", "MediaTek", "6nm TSMC", "mediatek-helio-g99", listOf("helio", "g99")),
        "MT6785" to ChipSpec("MediaTek Helio G95", "MediaTek", "12nm TSMC", "mediatek-helio-g95", listOf("helio", "g95")),
        "MT6781" to ChipSpec("MediaTek Helio G96", "MediaTek", "12nm TSMC", "mediatek-helio-g96", listOf("helio", "g96")),
        "MT6769" to ChipSpec("MediaTek Helio G85", "MediaTek", "12nm TSMC", "mediatek-helio-g85", listOf("helio", "g85")),
        "MT6768" to ChipSpec("MediaTek Helio G85", "MediaTek", "12nm TSMC", "mediatek-helio-g85", listOf("helio", "g85")),
        "MT6765" to ChipSpec("MediaTek Helio G35", "MediaTek", "12nm TSMC", "mediatek-helio-g35", listOf("helio", "g35")),
        "MT6762" to ChipSpec("MediaTek Helio P22", "MediaTek", "12nm TSMC", "mediatek-helio-p22", listOf("helio", "p22")),
        // Qualcomm Snapdragon 8 Series
        "SM8950" to ChipSpec("Qualcomm Snapdragon 8 Elite Gen 6", "Qualcomm", "2nm TSMC", "qualcomm-snapdragon-8-elite-gen-6", listOf("snapdragon", "elite", "6"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-elite-extreme-gen-6-mobile-platform"),
        "SM8850" to ChipSpec("Qualcomm Snapdragon 8 Elite Gen 5", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite-gen-5", listOf("snapdragon", "elite", "5"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-elite-gen-5-mobile-platform"),
        "SM8750" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite", listOf("snapdragon", "elite"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-elite-mobile-platform"),
        "SM8735" to ChipSpec("Qualcomm Snapdragon 8s Gen 4", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-4", listOf("snapdragon", "8s", "4"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8s-gen-4-mobile-platform"),
        "SM8650" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-3", listOf("snapdragon", "8", "3"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-gen-3-mobile-platform"),
        "SM8635" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-3", listOf("snapdragon", "8s", "3"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8s-gen-3-mobile-platform"),
        "SM8550" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-2", listOf("snapdragon", "8", "2"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-gen-2-mobile-platform"),
        "SM8475" to ChipSpec("Qualcomm Snapdragon 8+ Gen 1", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-plus-gen-1", listOf("snapdragon", "8", "1"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-plus-gen-1-mobile-platform"),
        "SM8450" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-8-gen-1", listOf("snapdragon", "8", "1"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-gen-1-mobile-platform"),
        "SM8350" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "qualcomm-snapdragon-888", listOf("snapdragon", "888"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-888-5g-mobile-platform"),
        "SM8250" to ChipSpec("Qualcomm Snapdragon 870", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-870", listOf("snapdragon", "870"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-870-5g-mobile-platform"),
        "SM8150" to ChipSpec("Qualcomm Snapdragon 855", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-855", listOf("snapdragon", "855"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-855-mobile-platform"),
        "SDM845" to ChipSpec("Qualcomm Snapdragon 845", "Qualcomm", "10nm Samsung", "qualcomm-snapdragon-845", listOf("snapdragon", "845"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-845-mobile-platform"),
        "MSM8998" to ChipSpec("Qualcomm Snapdragon 835", "Qualcomm", "10nm Samsung", "qualcomm-snapdragon-835", listOf("snapdragon", "835"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-835-mobile-platform"),
        // Qualcomm Snapdragon 7 / 6 / 4 Series
        "SM7675" to ChipSpec("Qualcomm Snapdragon 7+ Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-plus-gen-3", listOf("snapdragon", "7", "3"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-7-plus-gen-3-mobile-platform"),
        "SM7635" to ChipSpec("Qualcomm Snapdragon 7s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7s-gen-3", listOf("snapdragon", "7s", "3"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-7s-gen-3-mobile-platform"),
        "SM7550" to ChipSpec("Qualcomm Snapdragon 7 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-gen-3", listOf("snapdragon", "7", "3"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-7-gen-3-mobile-platform"),
        "SM7475" to ChipSpec("Qualcomm Snapdragon 7+ Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-7-plus-gen-2", listOf("snapdragon", "7", "2"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-7-plus-gen-2-mobile-platform"),
        "SM7450" to ChipSpec("Qualcomm Snapdragon 7 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-7-gen-1", listOf("snapdragon", "7", "1"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-7-gen-1-mobile-platform"),
        "SM7435" to ChipSpec("Qualcomm Snapdragon 7s Gen 2", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-7s-gen-2", listOf("snapdragon", "7s", "2"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-7s-gen-2-mobile-platform"),
        "SM7325" to ChipSpec("Qualcomm Snapdragon 778G", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-778g", listOf("snapdragon", "778g"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-778g-5g-mobile-platform"),
        "SM7250" to ChipSpec("Qualcomm Snapdragon 765G", "Qualcomm", "7nm Samsung", "qualcomm-snapdragon-765g", listOf("snapdragon", "765g"), "https://www.qualcomm.com/smartphones/products/7-series/snapdragon-765g-5g-mobile-platform"),
        "SM7150" to ChipSpec("Qualcomm Snapdragon 732G", "Qualcomm", "8nm Samsung", "qualcomm-snapdragon-732g", listOf("snapdragon", "732g")),
        "SM7125" to ChipSpec("Qualcomm Snapdragon 720G", "Qualcomm", "8nm Samsung", "qualcomm-snapdragon-720g", listOf("snapdragon", "720g")),
        "SM6450" to ChipSpec("Qualcomm Snapdragon 6 Gen 1", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-6-gen-1", listOf("snapdragon", "6", "1"), "https://www.qualcomm.com/smartphones/products/6-series/snapdragon-6-gen-1-mobile-platform"),
        "SM6375" to ChipSpec("Qualcomm Snapdragon 695 5G", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-695", listOf("snapdragon", "695"), "https://www.qualcomm.com/smartphones/products/6-series/snapdragon-695-5g-mobile-platform"),
        "SM6225" to ChipSpec("Qualcomm Snapdragon 680", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-680", listOf("snapdragon", "680"), "https://www.qualcomm.com/smartphones/products/6-series/snapdragon-680-4g-mobile-platform"),
        "SM6115" to ChipSpec("Qualcomm Snapdragon 662", "Qualcomm", "11nm Samsung", "qualcomm-snapdragon-662", listOf("snapdragon", "662")),
        "SM4450" to ChipSpec("Qualcomm Snapdragon 4 Gen 2", "Qualcomm", "4nm Samsung", "qualcomm-snapdragon-4-gen-2", listOf("snapdragon", "4", "2"), "https://www.qualcomm.com/smartphones/products/4-series/snapdragon-4-gen-2-mobile-platform"),
        "SM4375" to ChipSpec("Qualcomm Snapdragon 4 Gen 1", "Qualcomm", "6nm TSMC", "qualcomm-snapdragon-4-gen-1", listOf("snapdragon", "4", "1"), "https://www.qualcomm.com/smartphones/products/4-series/snapdragon-4-gen-1-mobile-platform"),
        // Qualcomm Board Platform Codenames
        "SUN" to ChipSpec("Qualcomm Snapdragon 8 Elite", "Qualcomm", "3nm TSMC", "qualcomm-snapdragon-8-elite", listOf("snapdragon", "elite"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-elite-mobile-platform"),
        "PINEAPPLE" to ChipSpec("Qualcomm Snapdragon 8 Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-3", listOf("snapdragon", "8", "3"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-gen-3-mobile-platform"),
        "CLIFFS" to ChipSpec("Qualcomm Snapdragon 8s Gen 3", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8s-gen-3", listOf("snapdragon", "8s", "3"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8s-gen-3-mobile-platform"),
        "KALAMA" to ChipSpec("Qualcomm Snapdragon 8 Gen 2", "Qualcomm", "4nm TSMC", "qualcomm-snapdragon-8-gen-2", listOf("snapdragon", "8", "2"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-gen-2-mobile-platform"),
        "TARO" to ChipSpec("Qualcomm Snapdragon 8 Gen 1", "Qualcomm", "4nm", "qualcomm-snapdragon-8-gen-1", listOf("snapdragon", "8", "1"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-8-gen-1-mobile-platform"),
        "LAHAINA" to ChipSpec("Qualcomm Snapdragon 888", "Qualcomm", "5nm Samsung", "qualcomm-snapdragon-888", listOf("snapdragon", "888"), "https://www.qualcomm.com/smartphones/products/8-series/snapdragon-888-5g-mobile-platform"),
        "KONA" to ChipSpec("Qualcomm Snapdragon 865", "Qualcomm", "7nm TSMC", "qualcomm-snapdragon-865", listOf("snapdragon", "865")),
        // Samsung Exynos (official semiconductor.samsung.com product pages!)
        "S5E9965" to ChipSpec("Samsung Exynos 2600", "Samsung", "2nm GAA", "samsung-exynos-2600", listOf("exynos", "2600"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2600/"),
        "S5E9955" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "samsung-exynos-2500", listOf("exynos", "2500"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2500/"),
        "S5E9945" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "samsung-exynos-2400", listOf("exynos", "2400"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2400/"),
        "S5E9925" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "samsung-exynos-2200", listOf("exynos", "2200"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2200/"),
        "S5E9840" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "samsung-exynos-2100", listOf("exynos", "2100"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2100/"),
        "S5E9830" to ChipSpec("Samsung Exynos 990", "Samsung", "7nm Samsung", "samsung-exynos-990", listOf("exynos", "990"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-990/"),
        "S5E8855" to ChipSpec("Samsung Exynos 1580", "Samsung", "4nm Samsung", "samsung-exynos-1580", listOf("exynos", "1580"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-1580/"),
        "S5E8845" to ChipSpec("Samsung Exynos 1480", "Samsung", "4nm Samsung", "samsung-exynos-1480", listOf("exynos", "1480"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-1480/"),
        "S5E8835" to ChipSpec("Samsung Exynos 1380", "Samsung", "5nm Samsung", "samsung-exynos-1380", listOf("exynos", "1380"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-1380/"),
        "S5E8825" to ChipSpec("Samsung Exynos 1280", "Samsung", "5nm Samsung", "samsung-exynos-1280", listOf("exynos", "1280"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-1280/"),
        "EXYNOS2600" to ChipSpec("Samsung Exynos 2600", "Samsung", "2nm GAA", "samsung-exynos-2600", listOf("exynos", "2600"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2600/"),
        "EXYNOS2500" to ChipSpec("Samsung Exynos 2500", "Samsung", "3nm GAA", "samsung-exynos-2500", listOf("exynos", "2500"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2500/"),
        "EXYNOS2400" to ChipSpec("Samsung Exynos 2400", "Samsung", "4nm Samsung", "samsung-exynos-2400", listOf("exynos", "2400"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2400/"),
        "EXYNOS2200" to ChipSpec("Samsung Exynos 2200", "Samsung", "4nm Samsung", "samsung-exynos-2200", listOf("exynos", "2200"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2200/"),
        "EXYNOS2100" to ChipSpec("Samsung Exynos 2100", "Samsung", "5nm Samsung", "samsung-exynos-2100", listOf("exynos", "2100"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-2100/"),
        "EXYNOS1680" to ChipSpec("Samsung Exynos 1680", "Samsung", "4nm Samsung", "samsung-exynos-1680", listOf("exynos", "1680"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-1680/"),
        "EXYNOS9810" to ChipSpec("Samsung Exynos 9810", "Samsung", "10nm FinFET", "samsung-exynos-9810", listOf("exynos", "9810"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-9810/"),
        "EXYNOS9611" to ChipSpec("Samsung Exynos 9611", "Samsung", "10nm FinFET", "samsung-exynos-9611", listOf("exynos", "9611"), "https://semiconductor.samsung.com/processor/mobile-processor/exynos-9611/"),
        // Google Tensor (G1 -> G6)
        "GS101" to ChipSpec("Google Tensor G1", "Google", "5nm Samsung", "google-tensor", listOf("tensor", "g1")),
        "GS201" to ChipSpec("Google Tensor G2", "Google", "5nm Samsung", "google-tensor-g2", listOf("tensor", "g2")),
        "ZUMA" to ChipSpec("Google Tensor G3", "Google", "4nm Samsung", "google-tensor-g3", listOf("tensor", "g3")),
        "ZUMAPRO" to ChipSpec("Google Tensor G4", "Google", "4nm Samsung", "google-tensor-g4", listOf("tensor", "g4")),
        "LAGOONA" to ChipSpec("Google Tensor G5", "Google", "3nm TSMC", "google-tensor-g5", listOf("tensor", "g5")),
        "LAGUNA" to ChipSpec("Google Tensor G5", "Google", "3nm TSMC", "google-tensor-g5", listOf("tensor", "g5")),
        "MALIBU" to ChipSpec("Google Tensor G6", "Google", "3nm TSMC", "google-tensor-g6", listOf("tensor", "g6")),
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


    private fun readSystemProp(prop: String): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("getprop", prop))
            val out = p.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
            p.waitFor()
            out
        } catch (_: Throwable) {
            ""
        }
    }

    private fun readFirstApiLevel(): Int {
        val v = readSystemProp("ro.product.first_api_level").toIntOrNull()
            ?: readSystemProp("ro.board.first_api_level").toIntOrNull()
            ?: 0
        return if (v > 0) v else Build.VERSION.SDK_INT
    }

    private fun resolveMediaTekRebrand(code: String): ChipSpec? {
        if (!code.startsWith("MT")) return null
        val maxCpuMhz = try { com.perfcat.app.root.MtkHardware.readAdvertisedMaxCpuMhz() } catch (_: Throwable) { 0 }
        val maxGpuMhz = try { com.perfcat.app.root.MtkHardware.readAdvertisedMaxGpuMhz() } catch (_: Throwable) { 0 }
        val firstApi = readFirstApiLevel()

        // MT6833 family: Dimensity 700 (2.2GHz 7nm) vs 6020 (2.2GHz 2023+) vs 810 (2.4GHz 6nm 2021) vs 6080 (2.4GHz 6nm 2023+)
        if (code.startsWith("MT6833")) {
            val isHighBin = code.startsWith("MT6833P") || code.startsWith("MT6833GP") ||
                code.contains("PNZA") || maxCpuMhz >= 2350
            if (isHighBin) {
                return if (code.startsWith("MT6833GP") || firstApi >= 33) {
                    ChipSpec("MediaTek Dimensity 6080", "MediaTek", "6nm TSMC", "mediatek-dimensity-6080", listOf("dimensity", "6080"))
                } else {
                    ChipSpec("MediaTek Dimensity 810", "MediaTek", "6nm TSMC", "mediatek-dimensity-810", listOf("dimensity", "810"))
                }
            }
            if (code.contains("/NZA") || code.contains("-NZA") || firstApi >= 33) {
                return ChipSpec("MediaTek Dimensity 6020", "MediaTek", "7nm TSMC", "mediatek-dimensity-6020", listOf("dimensity", "6020"))
            }
            return ChipSpec("MediaTek Dimensity 700", "MediaTek", "7nm TSMC", "mediatek-dimensity-700", listOf("dimensity", "700"))
        }

        // MT6835 / MT8755 family: Dimensity 6100+ (2.2GHz) vs 6300 (2.4GHz) vs 6400 (2.5GHz)
        if (code.startsWith("MT6835") || code.startsWith("MT8755")) {
            return when {
                code.contains("TTZB") || maxCpuMhz >= 2450 ->
                    ChipSpec("MediaTek Dimensity 6400", "MediaTek", "6nm TSMC", "mediatek-dimensity-6400", listOf("dimensity", "6400"))
                code.startsWith("MT6835T") || code.contains("/TZB") || code.contains("-TZB") || maxCpuMhz >= 2300 ->
                    ChipSpec("MediaTek Dimensity 6300", "MediaTek", "6nm TSMC", "mediatek-dimensity-6300", listOf("dimensity", "6300"))
                else ->
                    ChipSpec("MediaTek Dimensity 6100+", "MediaTek", "6nm TSMC", "mediatek-dimensity-6100-plus", listOf("dimensity", "6100"))
            }
        }

        // MT6855 family: Dimensity 930 (2.2GHz) vs 7020 (2.2GHz 2023+) vs 7025 (2.5GHz)
        if (code.startsWith("MT6855")) {
            return when {
                code.contains("ATZA") || maxCpuMhz >= 2400 ->
                    ChipSpec("MediaTek Dimensity 7025", "MediaTek", "6nm TSMC", "mediatek-dimensity-7025", listOf("dimensity", "7025"))
                firstApi >= 33 ->
                    ChipSpec("MediaTek Dimensity 7020", "MediaTek", "6nm TSMC", "mediatek-dimensity-7020", listOf("dimensity", "7020"))
                else ->
                    ChipSpec("MediaTek Dimensity 930", "MediaTek", "6nm TSMC", "mediatek-dimensity-930", listOf("dimensity", "930"))
            }
        }

        // MT6877 family: Dimensity 900 (2.4GHz) vs 920 (2.5GHz) vs 1080 (2.6GHz 2022) vs 7050 (2.6GHz 2023+)
        if (code.startsWith("MT6877")) {
            return when {
                code.contains("TTZA") || maxCpuMhz >= 2550 -> {
                    if (firstApi >= 33) ChipSpec("MediaTek Dimensity 7050", "MediaTek", "6nm TSMC", "mediatek-dimensity-7050", listOf("dimensity", "7050"))
                    else ChipSpec("MediaTek Dimensity 1080", "MediaTek", "6nm TSMC", "mediatek-dimensity-1080", listOf("dimensity", "1080"))
                }
                code.contains("/TZA") || code.contains("-TZA") || maxCpuMhz >= 2450 ->
                    ChipSpec("MediaTek Dimensity 920", "MediaTek", "6nm TSMC", "mediatek-dimensity-920", listOf("dimensity", "920"))
                else ->
                    ChipSpec("MediaTek Dimensity 900", "MediaTek", "6nm TSMC", "mediatek-dimensity-900", listOf("dimensity", "900"))
            }
        }

        // MT6878 family: Dimensity 7300 (2.5GHz / ~1047MHz GPU) vs 7400 (2.6GHz / ~1300MHz GPU)
        if (code.startsWith("MT6878")) {
            return if (maxCpuMhz >= 2550 || maxGpuMhz >= 1200) {
                ChipSpec("MediaTek Dimensity 7400", "MediaTek", "4nm TSMC", "mediatek-dimensity-7400", listOf("dimensity", "7400"))
            } else {
                ChipSpec("MediaTek Dimensity 7300", "MediaTek", "4nm TSMC", "mediatek-dimensity-7300", listOf("dimensity", "7300"))
            }
        }

        // MT6879 family: Dimensity 1050 vs 7030
        if (code.startsWith("MT6879")) {
            return if (firstApi >= 33) {
                ChipSpec("MediaTek Dimensity 7030", "MediaTek", "6nm TSMC", "mediatek-dimensity-7030", listOf("dimensity", "7030"))
            } else {
                ChipSpec("MediaTek Dimensity 1050", "MediaTek", "6nm TSMC", "mediatek-dimensity-1050", listOf("dimensity", "1050"))
            }
        }

        // MT6853 family: Dimensity 720 (2.0GHz) vs 800U (2.4GHz)
        if (code.startsWith("MT6853")) {
            return if (code.startsWith("MT6853T") || maxCpuMhz >= 2300) {
                ChipSpec("MediaTek Dimensity 800U", "MediaTek", "7nm TSMC", "mediatek-dimensity-800u", listOf("dimensity", "800u"))
            } else {
                ChipSpec("MediaTek Dimensity 720", "MediaTek", "7nm TSMC", "mediatek-dimensity-720", listOf("dimensity", "720"))
            }
        }

        // MT6891 family: Dimensity 1100 vs 8020
        if (code.startsWith("MT6891")) {
            return if (code.contains("Z_Z") || firstApi >= 33) {
                ChipSpec("MediaTek Dimensity 8020", "MediaTek", "6nm TSMC", "mediatek-dimensity-8020", listOf("dimensity", "8020"))
            } else {
                ChipSpec("MediaTek Dimensity 1100", "MediaTek", "6nm TSMC", "mediatek-dimensity-1100", listOf("dimensity", "1100"))
            }
        }

        // MT6893 family: Dimensity 1200 vs 1300 vs 8050
        if (code.startsWith("MT6893")) {
            return when {
                code.contains("Z_T") || firstApi >= 33 ->
                    ChipSpec("MediaTek Dimensity 8050", "MediaTek", "6nm TSMC", "mediatek-dimensity-8050", listOf("dimensity", "8050"))
                firstApi == 31 || firstApi == 32 ->
                    ChipSpec("MediaTek Dimensity 1300", "MediaTek", "6nm TSMC", "mediatek-dimensity-1300", listOf("dimensity", "1300"))
                else ->
                    ChipSpec("MediaTek Dimensity 1200", "MediaTek", "6nm TSMC", "mediatek-dimensity-1200", listOf("dimensity", "1200"))
            }
        }

        // MT6895 family: Dimensity 8000 (2.75GHz) vs 8100 (2.85GHz)
        if (code.startsWith("MT6895")) {
            return if (maxCpuMhz in 2650..2800) {
                ChipSpec("MediaTek Dimensity 8000", "MediaTek", "5nm TSMC", "mediatek-dimensity-8000", listOf("dimensity", "8000"))
            } else {
                ChipSpec("MediaTek Dimensity 8100", "MediaTek", "5nm TSMC", "mediatek-dimensity-8100", listOf("dimensity", "8100"))
            }
        }

        // MT6899 family: Dimensity 8400 (3.25GHz) vs 8450 (3.4GHz)
        if (code.startsWith("MT6899")) {
            return if (maxCpuMhz >= 3350) {
                ChipSpec("MediaTek Dimensity 8450", "MediaTek", "4nm TSMC", "mediatek-dimensity-8450", listOf("dimensity", "8450"))
            } else {
                ChipSpec("MediaTek Dimensity 8400", "MediaTek", "4nm TSMC", "mediatek-dimensity-8400", listOf("dimensity", "8400"))
            }
        }

        // Flagship Dimensity 9000+ / 9200+ / 9300+ / 9400+
        if (code.startsWith("MT6983") && (code.startsWith("MT6983W") || maxCpuMhz >= 3150)) {
            return ChipSpec("MediaTek Dimensity 9000+", "MediaTek", "4nm TSMC", "mediatek-dimensity-9000-plus", listOf("dimensity", "9000"))
        }
        if (code.startsWith("MT6985") && (code.startsWith("MT6985W") || maxCpuMhz >= 3250)) {
            return ChipSpec("MediaTek Dimensity 9200+", "MediaTek", "4nm TSMC", "mediatek-dimensity-9200-plus", listOf("dimensity", "9200"))
        }
        if (code.startsWith("MT6989") && (code.startsWith("MT6989W") || maxCpuMhz >= 3350)) {
            return ChipSpec("MediaTek Dimensity 9300+", "MediaTek", "4nm TSMC", "mediatek-dimensity-9300-plus", listOf("dimensity", "9300"))
        }
        if (code.startsWith("MT6991") && maxCpuMhz >= 3700) {
            return ChipSpec("MediaTek Dimensity 9400+", "MediaTek", "3nm TSMC", "mediatek-dimensity-9400-plus", listOf("dimensity", "9400"))
        }

        // MT6789 / MT8781 family: Helio G99 vs G100 vs G200
        if (code.startsWith("MT6789") || code.startsWith("MT8781")) {
            return when {
                maxGpuMhz >= 1050 && firstApi >= 35 ->
                    ChipSpec("MediaTek Helio G200", "MediaTek", "6nm TSMC", "mediatek-helio-g200", listOf("helio", "g200"))
                code.startsWith("MT6789H") || code.startsWith("MT6789I") || code.startsWith("MT6789J") || firstApi >= 34 ->
                    ChipSpec("MediaTek Helio G100", "MediaTek", "6nm TSMC", "mediatek-helio-g100", listOf("helio", "g100"))
                else ->
                    ChipSpec("MediaTek Helio G99", "MediaTek", "6nm TSMC", "mediatek-helio-g99", listOf("helio", "g99"))
            }
        }

        // MT6769 family: Helio G70 vs G80 vs G85 vs G88 vs G81
        if (code.startsWith("MT6769")) {
            return when {
                code.startsWith("MT6769H") ->
                    ChipSpec("MediaTek Helio G88", "MediaTek", "12nm TSMC", "mediatek-helio-g88", listOf("helio", "g88"))
                code.contains("/CU") || code.contains("-CU") ->
                    ChipSpec("MediaTek Helio G80", "MediaTek", "12nm TSMC", "mediatek-helio-g80", listOf("helio", "g80"))
                code.contains("/CB") || code.contains("/CT") ->
                    ChipSpec("MediaTek Helio G70", "MediaTek", "12nm TSMC", "mediatek-helio-g70", listOf("helio", "g70"))
                firstApi >= 34 ->
                    ChipSpec("MediaTek Helio G81", "MediaTek", "12nm TSMC", "mediatek-helio-g81", listOf("helio", "g81"))
                else ->
                    ChipSpec("MediaTek Helio G85", "MediaTek", "12nm TSMC", "mediatek-helio-g85", listOf("helio", "g85"))
            }
        }

        // MT6785 family: Helio G90T vs G95
        if (code.startsWith("MT6785")) {
            return if (code.startsWith("MT6785T")) {
                ChipSpec("MediaTek Helio G90T", "MediaTek", "12nm TSMC", "mediatek-helio-g90t", listOf("helio", "g90t"))
            } else {
                ChipSpec("MediaTek Helio G95", "MediaTek", "12nm TSMC", "mediatek-helio-g95", listOf("helio", "g95"))
            }
        }

        return null
    }

    private fun lookupOfflineSpec(code: String): ChipSpec {
        if (code.contains("I5-6500") || code.contains("INTEL CORE I5")) {
            return ChipSpec("Intel Core i5-6500", "Intel", "14nm Skylake", "", listOf("intel", "i5", "6500"))
        }
        if (code.contains("PENTIUM 4")) {
            return ChipSpec("Intel Pentium 4 HT", "Intel", "90nm Prescott", "", listOf("pentium", "4"))
        }

        // Handle shared-silicon MediaTek rebrands (Dimensity 6080/810/6020/700, 6100+/6300/6400, 7050/1080/920/900, etc.)
        resolveMediaTekRebrand(code)?.let { return it }

        // Exact match first, then longest-prefix match so variant suffixes never get shadowed by shorter base keys
        val exact = SOC_TABLE[code]
            ?: SOC_TABLE.entries.filter { (k, _) -> code.startsWith(k) }.maxByOrNull { it.key.length }?.value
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

    private fun chipImageFile(context: Context, key: String): File {
        val safe = key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
        return File(cacheDir(context), "chip_v2_${safe}.png")
    }

    private fun customImageFile(context: Context): File = File(cacheDir(context), "custom_chip.png")

    /**
     * Automatically trims excessive uniform/transparent borders AND faint bottom reflections
     * (such as MediaTek's official dark-canvas chip PNGs) so the square chip die fills the badge tightly.
     */
    fun smartAutoCropChipBitmap(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 48 || h < 48) return src

        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)

        // Sample 4 corners slightly inset to estimate background color/transparency
        val insetX = max(1, w / 40)
        val insetY = max(1, h / 40)
        val corners = intArrayOf(
            px[insetY * w + insetX],
            px[insetY * w + (w - 1 - insetX)],
            px[(h - 1 - insetY) * w + insetX],
            px[(h - 1 - insetY) * w + (w - 1 - insetX)]
        )
        val transparentBg = corners.count { Color.alpha(it) < 40 } >= 3
        val bgR = corners.map { Color.red(it) }.sorted()[2]
        val bgG = corners.map { Color.green(it) }.sorted()[2]
        val bgB = corners.map { Color.blue(it) }.sorted()[2]

        val rowFg = IntArray(h)
        val colFg = IntArray(w)
        val rowEnergy = LongArray(h)
        val thresh = if (transparentBg) 60 else 58

        for (y in 0 until h) {
            val rowOff = y * w
            var rSum = 0L
            for (x in 0 until w) {
                val c = px[rowOff + x]
                val a = Color.alpha(c)
                val sc = if (transparentBg) {
                    a
                } else {
                    if (a < 30) 0 else abs(Color.red(c) - bgR) + abs(Color.green(c) - bgG) + abs(Color.blue(c) - bgB)
                }
                rSum += sc
                if (sc >= thresh) {
                    rowFg[y]++
                    colFg[x]++
                }
            }
            rowEnergy[y] = rSum / w
        }

        val minRowPx = max(3, (w * 0.04f).toInt())
        val minColPx = max(3, (h * 0.04f).toInt())

        var y0 = -1; var y1 = -1
        for (y in 0 until h) {
            if (rowFg[y] >= minRowPx) {
                if (y0 < 0) y0 = y
                y1 = y
            }
        }
        var x0 = -1; var x1 = -1
        for (x in 0 until w) {
            if (colFg[x] >= minColPx) {
                if (x0 < 0) x0 = x
                x1 = x
            }
        }
        if (y0 < 0 || x0 < 0) return src

        // Trim faint bottom reflections (e.g. MediaTek's mirror reflection under the glowing chip)
        val bw0 = x1 - x0 + 1
        val bh0 = y1 - y0 + 1
        if (bh0 > (bw0 * 1.12f).toInt()) {
            val upperEnd = min(h - 1, y0 + max(1, (bw0 * 0.85f).toInt()))
            var peakRowEnergy = 1L
            for (y in y0..upperEnd) {
                if (rowEnergy[y] > peakRowEnergy) peakRowEnergy = rowEnergy[y]
            }
            // Walk up from bottom while row energy is weak reflection (< 38% of main chip peak)
            var trimY1 = y1
            val minStopY = y0 + (bw0 * 0.85f).toInt()
            while (trimY1 > minStopY && rowEnergy[trimY1] < (peakRowEnergy * 38L) / 100L) {
                trimY1--
            }
            // If still taller than a square die due to reflection glow, cap height near die width
            if (trimY1 - y0 + 1 > (bw0 * 1.18f).toInt()) {
                trimY1 = min(trimY1, y0 + (bw0 * 1.06f).toInt())
            }
            y1 = trimY1
        }

        val bw = x1 - x0 + 1
        val bh = y1 - y0 + 1
        if (bw < 28 || bh < 28) return src

        // Skip crop if the original image is already tightly framed (< 8% margin)
        val coverage = max(bw.toFloat() / w.toFloat(), bh.toFloat() / h.toFloat())
        if (coverage > 0.92f && abs(bw - bh) < max(bw, bh) * 0.15f) return src

        // Add tight 4% padding and make it a clean centered square
        val side = min(min(w, h), (max(bw, bh) * 1.06f).toInt().coerceAtLeast(32))
        val cx = (x0 + x1) / 2
        val cy = (y0 + y1) / 2
        val nx0 = (cx - side / 2).coerceIn(0, (w - side).coerceAtLeast(0))
        val ny0 = (cy - side / 2).coerceIn(0, (h - side).coerceAtLeast(0))
        val cropW = min(side, w - nx0)
        val cropH = min(side, h - ny0)
        if (cropW < 28 || cropH < 28) return src

        return try {
            Bitmap.createBitmap(src, nx0, ny0, cropW, cropH)
        } catch (_: Throwable) {
            src
        }
    }

    private fun loadDisplayBitmap(context: Context, key: String, prefs: PrefsStore): Pair<Bitmap?, Boolean> {
        val useCustom = prefs.chipUsingCustomImage
        val customFile = customImageFile(context)
        val sourceFile = if (useCustom && customFile.exists() && customFile.length() >= 128L) {
            customFile
        } else {
            chipImageFile(context, key)
        }
        val isCustom = (sourceFile == customFile && useCustom)
        if (!sourceFile.exists() || sourceFile.length() < 128L) return null to false
        val raw = try { BitmapFactory.decodeFile(sourceFile.absolutePath) } catch (_: Throwable) { null }
            ?: return null to false
        val out = if (prefs.chipAutoCrop && !isCustom) smartAutoCropChipBitmap(raw) else raw
        return out to isCustom
    }

    /** Saves a user-picked gallery image as the custom chipset graphic (scaled to <= 512px PNG). */
    fun saveCustomChipImage(context: Context, uri: Uri, onDone: (Boolean, String) -> Unit) {
        val appCtx = context.applicationContext
        val prefs = PerfCatApp.instance.prefs
        scope.launch {
            val res = runCatching {
                val rawBytes = appCtx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Could not read selected image")
                val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                    ?: error("Unsupported image format")
                val maxDim = max(decoded.width, decoded.height)
                val finalBmp = if (maxDim > 512) {
                    val scale = 512f / maxDim.toFloat()
                    Bitmap.createScaledBitmap(
                        decoded,
                        max(1, (decoded.width * scale).toInt()),
                        max(1, (decoded.height * scale).toInt()),
                        true
                    )
                } else decoded
                val baos = ByteArrayOutputStream()
                finalBmp.compress(Bitmap.CompressFormat.PNG, 95, baos)
                customImageFile(appCtx).writeBytes(baos.toByteArray())
                prefs.chipUsingCustomImage = true
                prefs.chipImageZoom = 1.0f
                prefs.chipImageOffsetX = 0f
                prefs.chipImageOffsetY = 0f
                finalBmp
            }
            res.onSuccess { bmp ->
                _profile.value = _profile.value.copy(
                    imageBitmap = bmp,
                    imageCached = true,
                    usingCustomImage = true,
                    zoom = 1.0f,
                    offsetX = 0f,
                    offsetY = 0f,
                    statusText = "Custom chipset graphic active"
                )
                onDone(true, "Custom chip graphic applied!")
            }.onFailure { err ->
                onDone(false, err.message ?: "Failed to load image")
            }
        }
    }

    fun clearCustomChipImage(context: Context) {
        val appCtx = context.applicationContext
        val prefs = PerfCatApp.instance.prefs
        try { customImageFile(appCtx).delete() } catch (_: Throwable) {}
        prefs.chipUsingCustomImage = false
        reloadFramingAndCustom(appCtx)
    }

    /** Updates live framing (auto-crop, zoom, pan X/Y, custom name) off the UI thread without hitting the network. */
    fun reloadFramingAndCustom(context: Context) {
        val appCtx = context.applicationContext
        val prefs = PerfCatApp.instance.prefs
        val cur = _profile.value
        val code = cur.rawSocCode.ifBlank { extractCleanCode(lastSocDisplay) }
        val spec = if (code.isNotBlank()) lookupOfflineSpec(code) else null

        val autoName = prefs.cachedChipMarketingName.takeIf { prefs.onlineChipDbEnabled && it.isNotBlank() }
            ?: spec?.marketingName ?: cur.marketingName
        val effectiveName = prefs.chipCustomName.trim().ifBlank { autoName }

        // Publish instant framing/label changes immediately without blocking UI thread on disk/bitmap decode
        _profile.value = cur.copy(
            marketingName = effectiveName,
            compactName = makeCompactChipName(effectiveName),
            autoCropEnabled = prefs.chipAutoCrop,
            zoom = prefs.chipImageZoom,
            offsetX = prefs.chipImageOffsetX,
            offsetY = prefs.chipImageOffsetY
        )

        val needBmp = code.isNotBlank() && (prefs.onlineChipDbEnabled || prefs.chipUsingCustomImage)
        if (!needBmp) {
            if (cur.imageBitmap != null) {
                _profile.value = _profile.value.copy(imageBitmap = null, imageCached = false, usingCustomImage = false)
            }
            return
        }
        scope.launch {
            val (bmp, isCustom) = loadDisplayBitmap(appCtx, code, prefs)
            val latest = _profile.value
            _profile.value = latest.copy(
                imageBitmap = bmp,
                imageCached = bmp != null,
                usingCustomImage = isCustom,
                statusText = when {
                    isCustom -> "Custom chipset graphic active"
                    bmp != null -> if (prefs.chipAutoCrop) "Chipset graphic auto-cropped" else "Original chipset graphic"
                    else -> latest.statusText
                }
            )
        }
    }

    fun clearCache(context: Context) {
        val appCtx = context.applicationContext
        try {
            cacheDir(appCtx).listFiles()?.forEach { it.delete() }
            val prefs = PerfCatApp.instance.prefs
            prefs.cachedChipMarketingName = ""
            prefs.cachedDeviceMarketingName = ""
            prefs.chipUsingCustomImage = false
            prefs.chipCustomName = ""
            prefs.resetChipFraming()
        } catch (_: Throwable) {}
        lastResolvedRaw = ""
        _profile.value = _profile.value.copy(
            imageBitmap = null,
            imageCached = false,
            usingCustomImage = false,
            onlineEnriched = false,
            autoCropEnabled = true,
            zoom = 1.0f,
            offsetX = 0f,
            offsetY = 0f,
            statusText = "Cache cleared"
        )
    }

    /**
     * Resolves chip marketing name + cached/custom image immediately offline, and ONLY performs online
     * enrichment if `prefs.onlineChipDbEnabled == true` (opt-in from Settings).
     */
    fun ensureResolved(context: Context, socDisplay: String, forceRefresh: Boolean = false) {
        val appCtx = context.applicationContext
        val prefs = PerfCatApp.instance.prefs
        val onlineOptIn = prefs.onlineChipDbEnabled
        lastSocDisplay = socDisplay
        val code = extractCleanCode(socDisplay)
        if (code.isBlank()) return
        if (!forceRefresh && code == lastResolvedRaw && onlineOptIn == lastOnlineFlag) return

        lastResolvedRaw = code
        lastOnlineFlag = onlineOptIn

        val spec = lookupOfflineSpec(code)
        val cachedChipName = if (onlineOptIn) prefs.cachedChipMarketingName.takeIf { it.isNotBlank() } else null
        val cachedDevName = if (onlineOptIn) prefs.cachedDeviceMarketingName.takeIf { it.isNotBlank() } else null
        val initChipName = prefs.chipCustomName.trim().ifBlank { cachedChipName ?: spec.marketingName }
        val wantLocalBmp = onlineOptIn || prefs.chipUsingCustomImage

        // Publish instant offline metadata on Main with ZERO synchronous disk I/O or Bitmap decoding!
        val prevBmp = _profile.value.imageBitmap.takeIf { _profile.value.rawSocCode == code && wantLocalBmp }
        val offlineProfile = ChipProfile(
            rawSocCode = code,
            marketingName = initChipName,
            compactName = makeCompactChipName(initChipName),
            vendor = spec.vendor,
            processNode = spec.processNode,
            deviceMarketingName = cachedDevName ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            imageBitmap = prevBmp,
            imageCached = prevBmp != null,
            usingCustomImage = prefs.chipUsingCustomImage,
            autoCropEnabled = prefs.chipAutoCrop,
            zoom = prefs.chipImageZoom,
            offsetX = prefs.chipImageOffsetX,
            offsetY = prefs.chipImageOffsetY,
            onlineEnriched = onlineOptIn && (prevBmp != null || cachedDevName != null),
            loading = onlineOptIn && (forceRefresh || (!prefs.chipUsingCustomImage && prevBmp == null) || cachedDevName == null),
            statusText = when {
                prefs.chipUsingCustomImage -> "Custom chipset graphic active"
                !onlineOptIn -> "Offline DB (opt-in OFF)"
                prevBmp != null -> "Chipset graphic cached locally"
                else -> "Loading chipset graphic..."
            }
        )
        _profile.value = offlineProfile

        if (!wantLocalBmp && !onlineOptIn) return

        scope.launch {
            val (cachedBmp, isCustom) = if (wantLocalBmp) {
                loadDisplayBitmap(appCtx, code, prefs)
            } else null to false
            if (cachedBmp != null || isCustom) {
                _profile.value = _profile.value.copy(
                    imageBitmap = cachedBmp,
                    imageCached = cachedBmp != null,
                    usingCustomImage = isCustom,
                    onlineEnriched = onlineOptIn && (cachedBmp != null || cachedDevName != null),
                    loading = onlineOptIn && (forceRefresh || (!isCustom && cachedBmp == null) || cachedDevName == null),
                    statusText = when {
                        isCustom -> "Custom chipset graphic active"
                        !onlineOptIn -> "Offline DB (opt-in OFF)"
                        cachedBmp != null -> "Chipset graphic cached locally"
                        else -> "Fetching exact chipset graphic..."
                    }
                )
            }
            if (!onlineOptIn) return@launch
            if (!forceRefresh && (cachedBmp != null || isCustom) && cachedDevName != null) return@launch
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

            // 3. Exact marketing chipset graphic pipeline (unless user explicitly set a custom gallery image)
            if (!prefs.chipUsingCustomImage && (forceRefresh || resolvedBmp == null)) {
                val effectiveSpec = spec.copy(marketingName = resolvedChipName)
                val fetched = fetchExactChipsetGraphic(appCtx, effectiveSpec, code)
                if (fetched != null) {
                    val (rawBmp, rawBytes, srcTag) = fetched
                    imgSourceTag = srcTag
                    try {
                        chipImageFile(appCtx, code).writeBytes(rawBytes)
                    } catch (_: Throwable) {}
                    resolvedBmp = if (prefs.chipAutoCrop) smartAutoCropChipBitmap(rawBmp) else rawBmp
                }
            }

            val finalName = prefs.chipCustomName.trim().ifBlank { resolvedChipName }
            _profile.value = _profile.value.copy(
                marketingName = finalName,
                compactName = makeCompactChipName(finalName),
                deviceMarketingName = resolvedDevName ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                imageBitmap = resolvedBmp,
                imageCached = resolvedBmp != null,
                usingCustomImage = prefs.chipUsingCustomImage,
                autoCropEnabled = prefs.chipAutoCrop,
                zoom = prefs.chipImageZoom,
                offsetX = prefs.chipImageOffsetX,
                offsetY = prefs.chipImageOffsetY,
                onlineEnriched = (resolvedBmp != null || resolvedDevName != null),
                loading = false,
                statusText = when {
                    prefs.chipUsingCustomImage -> "Custom chipset graphic active"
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
        // Tier 1: Official Vendor Product / Brand Asset Pages
        when (spec.vendor) {
            "MediaTek" -> {
                fetchMediaTekOfficialChipPng(context, spec)?.let { (bmp, bytes) ->
                    return Triple(bmp, bytes, "MediaTek Official")
                }
            }
            "Qualcomm" -> {
                fetchOfficialProductChipImage(spec, hostHint = "qualcomm", keywordHints = listOf("snapdragon", "badge", "chip", "platform"))?.let { (bmp, bytes) ->
                    return Triple(bmp, bytes, "Qualcomm Official")
                }
            }
            "Samsung" -> {
                fetchOfficialProductChipImage(spec, hostHint = "samsung", keywordHints = listOf("exynos", "image.semiconductor.samsung.com", "chip", "kv"))?.let { (bmp, bytes) ->
                    return Triple(bmp, bytes, "Samsung Official")
                }
            }
            "Google" -> {
                fetchWikipediaSummaryImage("Google_Tensor")?.let { (bmp, bytes) ->
                    return Triple(bmp, bytes, "Google Tensor")
                }
            }
        }

        // Tier 2: NanoReview exact SoC chip render (Snapdragon, Exynos, Tensor, Dimensity, Kirin, Helio, UNISOC)
        if (spec.nanoSlug.isNotBlank()) {
            fetchNanoReviewChipImage(spec.nanoSlug)?.let { (bmp, bytes) ->
                return Triple(bmp, bytes, "NanoReview")
            }
        }

        // Tier 3: Exact chipset marketing graphic via Bing Thumbnail CDN (covers EVERY Qualcomm, Exynos, Tensor, Kirin, Dimensity, Helio & UNISOC model!)
        val bingQueries = LinkedHashSet<String>().apply {
            val baseName = spec.marketingName.removeSuffix("-Ultra").trim()
            when (spec.vendor) {
                "Qualcomm" -> {
                    add("$baseName chip official badge")
                    add("$baseName processor chip image")
                }
                "Samsung" -> {
                    add("$baseName chip official processor")
                    add("$baseName soc chip image")
                }
                "Google" -> {
                    add("$baseName chip official processor")
                    add("Google Tensor chip official")
                }
                else -> {
                    add("$baseName chipset official chip image")
                    add("${spec.marketingName} processor chip")
                }
            }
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
     * Fetches official chip graphics from Qualcomm (`qualcomm.com/smartphones/products/...`)
     * or Samsung Semiconductor (`semiconductor.samsung.com/processor/mobile-processor/exynos-.../`).
     */
    private fun fetchOfficialProductChipImage(
        spec: ChipSpec,
        hostHint: String,
        keywordHints: List<String>
    ): Pair<Bitmap, ByteArray>? {
        val url = spec.officialUrl
        if (url.isBlank()) return null
        val htmlBytes = httpGetBytes(url, timeoutMs = 7000, userAgent = BROWSER_UA, accept = "text/html,*/*") ?: return null
        val html = String(htmlBytes.copyOfRange(0, minOf(htmlBytes.size, 140_000)), Charsets.UTF_8)

        val candidates = LinkedHashSet<String>()
        val numToken = spec.modelTokens.firstOrNull { it.any { ch -> ch.isDigit() } }.orEmpty()

        // Prefer exact chip/badge URLs containing the model token or vendor image CDN
        ABS_IMG_URL_RE.findAll(html).map { it.value.replace("&amp;", "&") }.forEach { u ->
            val low = u.lowercase()
            val goodHint = keywordHints.any { low.contains(it) }
            val notJunk = !low.contains("icon") && !low.contains("favicon") && !low.contains("avatar") && !low.contains("sprite")
            if (notJunk && (goodHint || (numToken.isNotBlank() && low.contains(numToken)))) {
                candidates.add(u)
            }
        }
        OG_IMG_RE.find(html)?.groupValues?.getOrNull(1)?.let { candidates.add(it.replace("&amp;", "&")) }
        OG_IMG_REV_RE.find(html)?.groupValues?.getOrNull(1)?.let { candidates.add(it.replace("&amp;", "&")) }

        val sorted = candidates.sortedByDescending { u ->
            val low = u.lowercase()
            (if (numToken.isNotBlank() && low.contains(numToken)) 5 else 0) +
                (if (low.contains("chip") || low.contains("badge")) 4 else 0) +
                (if (low.contains("image.semiconductor.samsung.com") || low.contains(hostHint)) 3 else 0) +
                (if (low.endsWith(".png")) 2 else 0)
        }
        for (raw in sorted.take(4)) {
            val resolved = if (raw.startsWith("//")) "https:$raw" else raw
            downloadAndDecodeBitmap(resolved, userAgent = BROWSER_UA, referer = url)?.let { return it }
        }
        return null
    }

    private fun fetchWikipediaSummaryImage(title: String): Pair<Bitmap, ByteArray>? {
        val enc = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
        val bytes = httpGetBytes("https://en.wikipedia.org/api/rest_v1/page/summary/$enc", timeoutMs = 6000, userAgent = WIKI_UA, accept = "application/json") ?: return null
        return try {
            val obj = JSONObject(String(bytes, Charsets.UTF_8))
            val thumb = obj.optJSONObject("thumbnail")?.optString("source", "").orEmpty()
                .ifBlank { obj.optJSONObject("originalimage")?.optString("source", "").orEmpty() }
            if (thumb.startsWith("https://")) downloadAndDecodeBitmap(thumb, userAgent = WIKI_UA) else null
        } catch (_: Throwable) {
            null
        }
    }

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
        val directUrls = listOf(
            "https://nanoreview.net/common/images/soc/$slug.webp",
            "https://nanoreview.net/common/images/soc/$slug.jpg",
            "https://nanoreview.net/common/images/soc/$slug.png"
        )
        for (u in directUrls) {
            downloadAndDecodeBitmap(u, userAgent = BROWSER_UA, referer = pageUrl)?.let { return it }
        }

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
