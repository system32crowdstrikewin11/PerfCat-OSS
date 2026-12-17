package com.perfcat.app.root

import android.os.SystemClock
import com.perfcat.app.data.ThreadStat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Synchronized 1-Second SurfaceFlinger FPS & Live Graphics API Tracker (Root, Shizuku & ADB):
 * - Accurate OpenGL ES / Vulkan Detection:
 *   * Inspects live process `/proc/<pid>/maps` across ALL PIDs sharing the foreground app's UID
 *     (catches multi-process launchers like MojoLauncher `:game` and emulators like Winlator/GameHub)
 *     to check whether a real vendor Vulkan ICD (`vulkan.*.so` / `libvulkan_*.so` / `zink` / `dxvk`)
 *     is mapped right now—never fooled by `/system/lib64/libvulkan.so` or stale cumulative `dumpsys gpu` flags!
 *   * Uses exact single-package `awk` block extraction on `dumpsys gpu` (stops at the first blank line,
 *     eliminating the `-A 40` cross-app bleed bug in Shizuku/ADB mode).
 * - Accurate FPS for Launchers (MojoLauncher TextureView) & Emulators (Winlator/GameHub):
 *   * Tracks full foreground component (`pkg/activity`) so launcher -> game transitions inside the same
 *     package immediately re-target the game surface and re-detect Graphics API.
 *   * Clock-domain-independent idle tracking (`elapsedRealtimeNanos` on observed frame advances) so
 *     deep-sleep offsets between `CLOCK_MONOTONIC` (`System.nanoTime()`) and SurfaceFlinger `CLOCK_BOOTTIME`
 *     never freeze stale FPS or falsely zero live games.
 *   * Deduplicates Android 15/16 duplicate `--timestats` layer buckets and tracks per-layer frame deltas.
 *   * Ranks & probes top candidate layers to pick the highest-FPS real buffer layer (avoiding WindowState
 *     container layers and slow touch-control overlays).
 */
object FpsTracker {
    private const val PENDING_TS = Long.MAX_VALUE

    private var timeStatsEnabled = false
    private var lastTimeStatsSampleNs = 0L
    private var lastTimeStatsCmdDurSec = 0.04
    private var prevTsLayerName: String? = null
    private val prevTsFramesByLayer = HashMap<String, Long>(16)

    private data class TsWindowEntry(val tNs: Long, val deltaFrames: Long, val elapsedSec: Double)

    private val retiredTs = ArrayDeque<Long>()
    private val gfxRetiredTs = ArrayDeque<Long>()
    private val tsWindow = ArrayDeque<TsWindowEntry>()
    private var timeStatsFallbackTicks = 0

    private var usingC2Fallback = false
    private var lastLatencyFps = 0f
    private var lastLatencyAdvanceBootNs = 0L
    private var lastGfxAdvanceBootNs = 0L
    private var lastTsFps = 0f
    private var lastTsFrameNs = 0L
    private var useTimeStatsForCurrentPkg = false

    private var currentTargetLayer: String? = null
    private var currentFgPkg: String? = null
    private var currentFgComponent: String? = null
    private var currentFgActivityShort: String = ""
    private var lastKnownAppPkg: String = ""
    private var currentGraphicsApi: String = ""
    private var currentRenderRes: String = ""
    private var zeroFpsCount = 0
    private var tickCounter = 0
    private var resProbeAttempts = 0

    private val FOCUS_COMP_RE = Regex("(?:mCurrentFocus|mFocusedApp)=.*?([a-zA-Z0-9._]+)/([a-zA-Z0-9._\\$]+)")
    private val RESUMED_COMP_RE = Regex("(?:topResumedActivity|mResumedActivity|ResumedActivity).*?([a-zA-Z0-9._]+)/([a-zA-Z0-9._\\$]+)")
    private val TOP_ACT_RE = Regex("ACTIVITY\\s+([a-zA-Z0-9._]+)/[a-zA-Z0-9._\\$]+")
    private val PKG_COMP_RE = Regex("([a-zA-Z0-9._]+)/([a-zA-Z0-9._\\$]+)")
    private val GLOBAL_FPS_RE = Regex("averageFPS\\s*=\\s*([0-9.]+)")
    private val ACTIVE_BUF_RE = Regex("activeBuffer=\\[\\s*(\\d+)\\s*x\\s*(\\d+)")
    private val SOURCE_CROP_BRACKET_RE = Regex("sourceCrop=\\[\\s*(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s*\\]")
    private val WHITESPACE = Regex("\\s+")
    private val WINDOW_HASH_PREFIX_RE = Regex("^[0-9a-fA-F]{6,8}\\s+")

    // Vendor Vulkan ICD / Mesa Desktop OpenGL (Freedreno & Panfrost) / GLES matchers
    private val VENDOR_VK_ICD_RE = Regex(
        """(?i)(?:^|/)(?:vulkan\.[^/]+\.so|libvulkan_[^/]+\.so|libvk_[^/]+\.so)$|/(?:vendor|odm)/lib(?:64)?/hw/(?:[^/]+/)?[^/]*vulkan[^/]*\.so$"""
    )
    // Actual API translation layers / native Vulkan game engine renderers (OpenGL/DirectX/Source -> Vulkan)
    private val VK_TRANSLATOR_RE = Regex(
        """(?i)(?:zink|dxvk|vkd3d|vortek|shaderapivk|libvulkansupport|libvkshader)"""
    )
    private val FRAMEWORK_VK_ENGINES = setOf(
        "", "android framework", "android", "skia", "hwui", "angle"
    )
    @Volatile var lastApiDecisionTrace: String = ""
        private set
    // OEM hardware Vulkan ICDs (excludes Mesa custom driver bundles like libvulkan_freedreno.so / libvulkan_panfrost.so)
    private val OEM_HW_VK_ICD_RE = Regex(
        """(?i)(?:/(?:vendor|odm)/lib(?:64)?/hw/(?:[^/]+/)?[^/]*vulkan[^/]*\.so$|libvulkan_adreno\.so$|libvulkan_mali\.so$)"""
    )
    private val MESA_DESKTOP_GL_RE = Regex(
        """(?i)(?:libegl_mesa\.so|libgallium_dri\.so|freedreno_dri\.so|panfrost_dri\.so|(?:^|/)libgl\.so(?:\.|$))"""
    )
    private val GL_WRAPPER_RE = Regex(
        """(?i)(?:libltw\.so|gl4es|mobileglues|libmg_|virgl)"""
    )
    private val GL_DRIVER_RE = Regex(
        """(?i)(?:libgles|libegl|angle)"""
    )
    // Strict matcher for actually loaded VulkanMod (ignores Sodium/Iris compatibility mentions)
    private val VULKANMOD_ACTIVE_RE = Regex(
        """(?i)(?:^\s*(?:\\--|-)+\s+vulkanmod\b|[\[(]vulkanmod[\])]|initializing\s+vulkanmod)"""
    )

    data class FpsSample(
        val foregroundPackage: String,
        val fps: Float,
        val graphicsApi: String,
        val renderResolution: String,
        val frameTimesMs: List<Float>,
        val maxFrameTimeMs: Float
    )

    fun startTracking() {
        if (!timeStatsEnabled && RootShell.hasPrivilegedAccess()) {
            timeStatsEnabled = true
            RootShell.execFps("dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null")
            lastTimeStatsSampleNs = SystemClock.elapsedRealtimeNanos()
        }
    }

    fun stopTracking() {
        if (timeStatsEnabled) {
            timeStatsEnabled = false
            if (RootShell.hasPrivilegedAccess()) {
                RootShell.execFps("dumpsys SurfaceFlinger --timestats -disable 2>/dev/null")
            }
        }
        lastTimeStatsSampleNs = 0L
        prevTsLayerName = null
        prevTsFramesByLayer.clear()
        currentTargetLayer = null
        currentFgPkg = null
        currentFgComponent = null
        currentFgActivityShort = ""
        currentGraphicsApi = ""
        currentRenderRes = ""
        resetLatencyState()
        gfxRetiredTs.clear()
        lastGfxAdvanceBootNs = 0L
        resetTimeStatsWindow()
        useTimeStatsForCurrentPkg = false
        zeroFpsCount = 0
        tickCounter = 0
        resProbeAttempts = 0
    }

    private fun resetLatencyState() {
        retiredTs.clear()
        usingC2Fallback = false
        lastLatencyFps = 0f
        lastLatencyAdvanceBootNs = 0L
    }

    private fun resetTimeStatsWindow() {
        tsWindow.clear()
        lastTsFps = 0f
        lastTsFrameNs = 0L
        lastTimeStatsSampleNs = 0L
        lastTimeStatsCmdDurSec = 0.04
        prevTsLayerName = null
        prevTsFramesByLayer.clear()
        timeStatsFallbackTicks = 0
    }

    private fun isTransientOverlay(pkg: String): Boolean {
        val low = pkg.lowercase()
        return pkg == "android" ||
            pkg == "com.perfcat.app" ||
            low.contains("systemui") ||
            low.contains("inputmethod") ||
            low.contains("keyboard") ||
            low.contains("permissioncontroller") ||
            low.contains("gamebooster") ||
            low.contains("gamespace") ||
            low.contains("gametools")
    }

    fun resolveForegroundPackageNow(): String {
        if (!RootShell.hasPrivilegedAccess()) return ""
        val fg = getForegroundComponent()
        if (fg != null && fg.first.isNotBlank()) {
            lastKnownAppPkg = fg.first
            return fg.first
        }
        val topOut = RootShell.exec("dumpsys activity top 2>/dev/null | grep -m 3 -E 'ACTIVITY '")
        for (line in topOut.lines()) {
            val p = TOP_ACT_RE.find(line)?.groupValues?.getOrNull(1)
            if (!p.isNullOrBlank() && !isTransientOverlay(p)) {
                lastKnownAppPkg = p
                return p
            }
        }
        return currentFgPkg?.takeIf { it.isNotBlank() } ?: lastKnownAppPkg
    }

    fun resolveRenderMetaNow(pkg: String): Pair<String, String> {
        if (!RootShell.hasPrivilegedAccess() || pkg.isBlank() || pkg == "unknown.app") return "" to ""
        val api = detectGraphicsApi(pkg)
        val res = detectRenderResolution(pkg, currentTargetLayer?.takeIf { it.contains(pkg) })
        return api to res
    }

    /**
     * Returns `(packageName, fullComponent)` for the focused foreground app.
     * Tracking full component (`pkg/activity`) lets PerfCat immediately detect launcher -> game
     * transitions inside MojoLauncher and emulators (Winlator/GameHub) even when `pkg` stays identical.
     */
    private fun getForegroundComponent(): Pair<String, String>? {
        val winOut = RootShell.execFps("dumpsys window 2>/dev/null | grep -m 2 -E 'mCurrentFocus|mFocusedApp'")
        for (line in winOut.lines()) {
            val m = FOCUS_COMP_RE.find(line)
            if (m != null) {
                val pkg = m.groupValues[1]
                val act = m.groupValues[2]
                if (!isTransientOverlay(pkg)) return pkg to "$pkg/$act"
            }
        }

        val actOut = RootShell.execFps("dumpsys activity activities 2>/dev/null | grep -m 3 -E 'topResumedActivity|mResumedActivity|ResumedActivity'")
        for (line in actOut.lines()) {
            val m = RESUMED_COMP_RE.find(line) ?: PKG_COMP_RE.find(line)
            if (m != null) {
                val pkg = m.groupValues[1]
                val act = m.groupValues[2]
                if (!isTransientOverlay(pkg)) return pkg to "$pkg/$act"
            }
        }
        return null
    }

    /**
     * Live Graphics API detector (`"VK"` vs `"GL"`):
     * 1. In Root mode, inspects `/proc/<pid>/maps` across ALL PIDs sharing the app's Linux UID
     *    (including `:game` processes in MojoLauncher and `wine`/`box64` child processes in emulators).
     *    Because Android only maps the vendor Vulkan ICD (e.g. `vulkan.mali.so`, `vulkan.adreno.so`,
     *    `libvulkan_freedreno.so`) when Vulkan is actually loaded in the live process, this completely
     *    avoids stale cumulative `dumpsys gpu` history when a game switches between Vulkan and OpenGL!
     * 2. In Shizuku / ADB mode (and as a cross-check on SkiaVK ROMs), extracts the EXACT single-package
     *    `dumpsys gpu` block using `awk` (stopping at the first blank line so neighboring apps never bleed in).
     */
    private fun buildGraphicsProbeShell(pkg: String): String {
        val esc = pkg.replace("'", "'\\''")
        return buildString {
            append("PKG='").append(esc).append("'; ")
            append("echo '@@HWUI@@'; ")
            append("getprop debug.hwui.renderer 2>/dev/null; ")
            append("getprop ro.hwui.use_vulkan 2>/dev/null; ")
            append("echo '@@GPU@@'; ")
            append("dumpsys gpu 2>/dev/null | awk -v p=\"appPackageName = \$PKG\" 'index(\$0, p){f=1} f{print; if(/^\$/){exit}}'; ")
            append("echo '@@PIDS@@'; ")
            append("ALL_PIDS=\$(pidof \"\$PKG\" 2>/dev/null); ")
            append("if [ -z \"\$ALL_PIDS\" ]; then ALL_PIDS=\$(grep -al \"\$PKG\" /proc/[0-9]*/cmdline 2>/dev/null | sed -nE 's|^/proc/([0-9]+)/cmdline\$|\\1|p'); fi; ")
            append("APP_UID=''; ")
            append("for P in \$ALL_PIDS; do U=\$(awk '/^Uid:/{print \$2; exit}' \"/proc/\$P/status\" 2>/dev/null); if [ -n \"\$U\" ] && [ \"\$U\" -ge 10000 ] 2>/dev/null; then APP_UID=\"\$U\"; break; fi; done; ")
            append("if [ -n \"\$APP_UID\" ]; then UID_PIDS=\$(grep -lE \"^Uid:[[:space:]]+\$APP_UID[[:space:]]\" /proc/[0-9]*/status 2>/dev/null | sed -nE 's|^/proc/([0-9]+)/status\$|\\1|p'); ALL_PIDS=\$(printf '%s\\n%s\\n' \"\$ALL_PIDS\" \"\$UID_PIDS\" | tr ' ' '\\n' | grep -E '^[0-9]+\$' | sort -u); fi; ")
            append("echo \"UID=\${APP_UID:-none} PIDS=\$(echo \$ALL_PIDS)\"; ")
            append("echo '@@MAPS@@'; ")
            append("for P in \$ALL_PIDS; do ")
            append("grep -iE 'vulkan|shaderapivk|libvk|gles|libgl\\.|libegl|mesa|gallium|panfrost|dri|angle|zink|ltw|gl4es|mobileglues|mg_|dxvk|vkd3d|vortek|virgl|turnip|freedreno' /proc/\$P/maps 2>/dev/null; ")
            append("done | awk '{print \$NF}' | sort -u | head -n 80; ")
            append("echo '@@FDS@@'; ")
            append("for P in \$ALL_PIDS; do ")
            append("ls -l /proc/\$P/fd 2>/dev/null | grep -iE 'sync_file|kgsl|mali|dri' | head -n 4; ")
            append("done | head -n 8; ")
            append("echo '@@MCLOG@@'; ")
            append("for LOGF in \"/sdcard/Android/data/\$PKG/files/latestlog.txt\" \"/storage/emulated/0/Android/data/\$PKG/files/latestlog.txt\"; do ")
            append("if [ -r \"\$LOGF\" ]; then ")
            append("grep -iE 'vulkanmod' \"\$LOGF\" 2>/dev/null | head -n 16; ")
            append("grep -iE 'Selected renderer:|Using graphics backend|Using graphics device:|Booting freedreno|OpenLTW|GL4ES|MobileGlues|opengles3_ltw' \"\$LOGF\" 2>/dev/null | tail -n 8; ")
            append("break; ")
            append("fi; ")
            append("done")
        }
    }

    private data class ApiEvalResult(
        val api: String,
        val reason: String,
        val rawDump: String,
        val summaryLine: String
    )

    private fun evaluateGraphicsApi(pkg: String): ApiEvalResult {
        val esc = pkg.replace("'", "'\\''")
        val raw = RootShell.execFps(buildGraphicsProbeShell(pkg))
        var sec = ""
        val hwuiLines = ArrayList<String>(4)
        val gpuLines = ArrayList<String>(24)
        val pidLines = ArrayList<String>(4)
        val mapPaths = ArrayList<String>(32)
        val fdLines = ArrayList<String>(8)
        val mcLogLines = ArrayList<String>(8)

        for (line in raw.lines()) {
            val t = line.trim()
            when (t) {
                "@@HWUI@@", "@@GPU@@", "@@PIDS@@", "@@MAPS@@", "@@FDS@@", "@@MCLOG@@" -> { sec = t; continue }
            }
            if (t.isEmpty()) continue
            when (sec) {
                "@@HWUI@@" -> hwuiLines.add(t)
                "@@GPU@@" -> gpuLines.add(t)
                "@@PIDS@@" -> pidLines.add(t)
                "@@MAPS@@" -> if (t.startsWith("/")) mapPaths.add(t)
                "@@FDS@@" -> fdLines.add(t)
                "@@MCLOG@@" -> mcLogLines.add(t)
            }
        }

        val hwuiVulkan = hwuiLines.any { it.equals("skiavk", true) || it.equals("true", true) }
        val gpuBlock = gpuLines.joinToString("\n")
        val gpuCreatedGles = gpuBlock.contains("createdGlesContext = 1") || gpuBlock.contains("gles1InUse = 1")
        val gpuCreatedVkDevice = gpuBlock.contains("createdVulkanDevice = 1")
        val gpuCreatedVkSwap = gpuBlock.contains("createdVulkanSwapchain = 1")
        val gpuHasGlLoadTime = gpuLines.any { l ->
            l.startsWith("glDriverLoadingTime:") && l.substringAfter(':').any { it.isDigit() }
        }
        val gpuHasVkLoadTime = gpuLines.any { l ->
            l.startsWith("vkDriverLoadingTime:") && l.substringAfter(':').any { it.isDigit() }
        }
        val vkEngines = gpuLines
            .filter { it.startsWith("vulkanEngineNames:") }
            .flatMap { it.substringAfter(':').split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val nonFrameworkVkEngines = vkEngines.filter { it.lowercase() !in FRAMEWORK_VK_ENGINES }
        val hasNonFrameworkVkEngine = nonFrameworkVkEngines.isNotEmpty()
        val gpuHasZinkEngine = vkEngines.any {
            it.contains("zink", ignoreCase = true) || it.contains("vulkanmod", ignoreCase = true)
        }

        fun finish(api: String, reason: String): ApiEvalResult {
            val summary = "api=$api reason=$reason hwuiVk=$hwuiVulkan maps=${mapPaths.size} " +
                "gles=$gpuCreatedGles vkDev=$gpuCreatedVkDevice vkSwap=$gpuCreatedVkSwap " +
                "vkEngines=${nonFrameworkVkEngines.joinToString("+").ifBlank { "none" }} pids=${pidLines.firstOrNull().orEmpty()}"
            lastApiDecisionTrace = summary
            return ApiEvalResult(api, reason, raw, summary)
        }

        // Launcher renderer telemetry (works in BOTH Root AND non-root Shizuku/ADB when in GameActivity)
        val inGameActivity = currentFgActivityShort.contains("Game", ignoreCase = true) ||
            currentFgActivityShort.contains("Pojav", ignoreCase = true) ||
            currentFgActivityShort.contains("Minecraft", ignoreCase = true)
        if (mcLogLines.isNotEmpty() && (inGameActivity || currentFgActivityShort.isBlank())) {
            val mcBlob = mcLogLines.joinToString("\n")
            val hasVulkanModLoaded = mcLogLines.any { VULKANMOD_ACTIVE_RE.containsMatchIn(it) }
            if (hasVulkanModLoaded ||
                mcBlob.contains("(zink/", ignoreCase = true) ||
                mcBlob.contains("Using graphics backend Vulkan", ignoreCase = true) ||
                mcBlob.contains("Selected renderer: vulkan", ignoreCase = true)
            ) {
                return finish("VK", "mclog_vulkan")
            }
            if (mcBlob.contains("OpenLTW", ignoreCase = true) ||
                mcBlob.contains("opengles3_ltw", ignoreCase = true) ||
                mcBlob.contains("GL4ES", ignoreCase = true) ||
                mcBlob.contains("MobileGlues", ignoreCase = true) ||
                mcBlob.contains("OpenGL ES", ignoreCase = true)
            ) {
                return finish("GL", "mclog_gles")
            }
            if (mcBlob.contains("Booting freedreno", ignoreCase = true) ||
                mcBlob.contains("(freedreno/", ignoreCase = true) ||
                mcBlob.contains("(Panfrost)", ignoreCase = true) ||
                Regex("""(?i)Selected renderer:.*(?:freedreno|panfrost)""").containsMatchIn(mcBlob) ||
                Regex("""(?i)Using graphics backend OpenGL.*Mesa""").containsMatchIn(mcBlob)
            ) {
                return finish("OPENGL", "mclog_mesa_opengl")
            }
        }

        // Primary truth: live process `/proc/<pid>/maps` (immune to stale dumpsys gpu history!)
        if (mapPaths.isNotEmpty()) {
            val hasMesaDesktopGl = mapPaths.any { MESA_DESKTOP_GL_RE.containsMatchIn(it) }
            val hasVkTranslator = mapPaths.any { VK_TRANSLATOR_RE.containsMatchIn(it) }
            val hasExplicitGlWrapper = mapPaths.any { GL_WRAPPER_RE.containsMatchIn(it) }
            val hasVendorVkIcd = mapPaths.any { path ->
                !path.endsWith("/libvulkan.so", ignoreCase = true) && VENDOR_VK_ICD_RE.containsMatchIn(path)
            }
            val hasOemHwVkIcd = mapPaths.any { path ->
                !path.endsWith("/libvulkan.so", ignoreCase = true) && OEM_HW_VK_ICD_RE.containsMatchIn(path)
            }
            val hasGlDriver = mapPaths.any { path ->
                !path.endsWith("/libegl_flags.so", ignoreCase = true) && GL_DRIVER_RE.containsMatchIn(path)
            }
            val hasVkSyncFds = fdLines.any { it.contains("sync_file", ignoreCase = true) }

            if (hasMesaDesktopGl && !hasVkTranslator && !hasOemHwVkIcd && !(hasVendorVkIcd && hasVkSyncFds)) {
                return finish("OPENGL", "maps_mesa_desktop_gl")
            }
            if (hasVkTranslator) return finish("VK", "maps_vk_translator")
            if (hasExplicitGlWrapper) return finish("GL", "maps_gl_wrapper")
            if (hasVendorVkIcd) {
                val probeOnlyOemVk = hasOemHwVkIcd &&
                    gpuLines.isNotEmpty() &&
                    !gpuCreatedVkDevice &&
                    !gpuCreatedVkSwap
                if (probeOnlyOemVk) return finish("GL", "maps_probe_only_vk")
                if (!hwuiVulkan) return finish("VK", "maps_vendor_vk_icd")
                if (gpuCreatedGles && !gpuCreatedVkSwap) return finish("GL", "maps_skiavk_gles_no_vkswap")
                return finish("VK", "maps_vendor_vk_icd_skiavk")
            }
            if (hasGlDriver) return finish("GL", "maps_gl_driver")
        }

        // Secondary truth (Shizuku / ADB where /proc/maps is SELinux-blocked): EXACT dumpsys gpu block
        if (gpuLines.isNotEmpty()) {
            if ((gpuHasZinkEngine || hasNonFrameworkVkEngine) && (gpuCreatedVkDevice || gpuCreatedVkSwap)) {
                return finish("VK", "dumpsys_gpu_vk_engine(${nonFrameworkVkEngines.joinToString(",")})")
            }
            val lowPkg = pkg.lowercase()
            val isDesktopGlLauncher = lowPkg.contains("mjlaunch") || lowPkg.contains("pojav") ||
                lowPkg.contains("amethyst") || lowPkg.contains("zalith") || lowPkg.contains("foldcraft")
            if (isDesktopGlLauncher && !gpuCreatedGles && !gpuCreatedVkDevice && !gpuCreatedVkSwap && !gpuHasVkLoadTime && gpuHasGlLoadTime) {
                return finish("OPENGL", "dumpsys_gpu_launcher_mesa")
            }
            if (gpuCreatedGles && !gpuCreatedVkSwap) return finish("GL", "dumpsys_gpu_gles_no_vkswap")
            if (gpuCreatedVkSwap && gpuHasVkLoadTime && !gpuCreatedGles) return finish("VK", "dumpsys_gpu_vkswap_only")
            if (gpuCreatedVkSwap && gpuHasVkLoadTime && !hwuiVulkan) return finish("VK", "dumpsys_gpu_vkswap_non_skiavk")
            if (gpuCreatedGles) return finish("GL", "dumpsys_gpu_gles_fallback")
            if (gpuCreatedVkSwap) return finish("VK", "dumpsys_gpu_vkswap_fallback")
        }

        val gfxOut = RootShell.execFps("dumpsys gfxinfo '$esc' 2>/dev/null | grep -m 1 -i 'Pipeline'")
        if (gfxOut.contains("OpenGL", ignoreCase = true)) return finish("GL", "gfxinfo_opengl")
        if (gfxOut.contains("Vulkan", ignoreCase = true) && !hwuiVulkan) return finish("VK", "gfxinfo_vulkan")
        return finish("GL", "default_gl")
    }

    fun detectGraphicsApi(pkg: String): String = evaluateGraphicsApi(pkg).api

    fun diagnoseGraphicsApi(pkg: String): String {
        val esc = pkg.replace("'", "'\\''")
        val eval = evaluateGraphicsApi(pkg)
        val gfxPipeline = RootShell.exec("dumpsys gfxinfo '$esc' 2>/dev/null | grep -iE 'Pipeline|Graphics info|Total frames' | head -n 6")
        return buildString {
            appendLine("Decision Summary: ${eval.summaryLine}")
            appendLine("Winning Branch  : ${eval.reason} -> ${eval.api}")
            appendLine()
            appendLine("--- GFXINFO PIPELINE ---")
            appendLine(gfxPipeline.ifBlank { "(none)" })
            appendLine()
            appendLine("--- RAW API PROBE ---")
            appendLine(eval.rawDump.ifBlank { "(empty)" })
        }
    }

    fun getRankedCandidateLayers(pkg: String): List<String> {
        val escPkg = pkg.replace("'", "'\\''")
        val listOut = RootShell.execFps("dumpsys SurfaceFlinger --list 2>/dev/null | grep -F '$escPkg' | tail -n 80")
        val listMatches = listOut.lines().map { cleanLayerName(it) }.filter { isRenderableLayer(it, pkg) }
        return rankLayerCandidates(listMatches)
    }

    fun diagnoseFpsLayers(pkg: String): String {
        val escPkg = pkg.replace("'", "'\\''")
        val rawList = RootShell.execFps("dumpsys SurfaceFlinger --list 2>/dev/null | grep -F '$escPkg' | tail -n 40")
        val ranked = getRankedCandidateLayers(pkg)
        return buildString {
            appendLine("=== RANKED CANDIDATE LAYERS (${ranked.size}) ===")
            if (ranked.isEmpty()) {
                appendLine("(no renderable layers matched $pkg)")
            } else {
                ranked.forEachIndexed { idx, l ->
                    appendLine("  #$idx [score=${scoreLayerCandidate(l, currentFgActivityShort)}] $l")
                }
            }
            appendLine()
            appendLine("=== RAW SURFACEFLINGER --LIST FOR $pkg ===")
            appendLine(rawList.ifBlank { "(none)" })
        }
    }

    fun getDebugStateSummary(): String =
        "fg=${currentFgComponent ?: currentFgPkg ?: "none"} targetLayer=${currentTargetLayer ?: "none"} " +
            "useTimeStats=$useTimeStatsForCurrentPkg latFps=${String.format(java.util.Locale.US, "%.2f", lastLatencyFps)} " +
            "tsFps=${String.format(java.util.Locale.US, "%.2f", lastTsFps)} api=$currentGraphicsApi " +
            "res=${currentRenderRes.ifBlank { "none" }} lastApiTrace=[$lastApiDecisionTrace]"

    private fun isGenericScreenDimension(w: Int, h: Int): Boolean {
        val lo = minOf(w, h)
        val hi = maxOf(w, h)
        return (lo == 1220 && hi == 2712) ||
            (lo == 1080 && hi in 1920..2520) ||
            (lo == 1440 && hi in 2560..3220) ||
            (lo == 720 && hi in 1280..1700)
    }

    fun detectRenderResolution(pkg: String, preferredLayer: String?): String {
        if (pkg.isBlank()) return ""
        val escPkg = pkg.replace("'", "'\\''")
        val dump = RootShell.execFps(
            "dumpsys SurfaceFlinger 2>/dev/null | grep -F -A 18 '$escPkg' | head -n 360"
        )
        if (dump.isBlank()) return ""

        val svCustom = mutableListOf<Pair<Int, Int>>()
        val svAny = mutableListOf<Pair<Int, Int>>()
        val anyCustom = mutableListOf<Pair<Int, Int>>()
        val anyAny = mutableListOf<Pair<Int, Int>>()

        var inTargetLayer = false
        var isSurfaceView = false
        var inOutputLayerSection = false
        var activeOutLayerIsSv = false
        val altBufRe = Regex("(?:buffer|Buffer|activeBuffer)\\s*[:=]\\s*\\[?\\s*(\\d+)\\s*[x×]\\s*(\\d+)")
        val hwcTableRowRe = Regex("\\|\\s*[^|]+\\|\\s*ROT_\\w+\\s*\\|\\s*[0-9. -]+\\|\\s*([0-9.]+)\\s+([0-9.]+)\\s+([0-9.]+)\\s+([0-9.]+)\\s*\\|")

        fun recordDims(w: Int, h: Int, sv: Boolean) {
            if (w < 240 || h < 240 || w > 4320 || h > 4320) return
            val pair = w to h
            val custom = !isGenericScreenDimension(w, h)
            if (sv) {
                if (custom) svCustom.add(pair) else svAny.add(pair)
            } else {
                if (custom) anyCustom.add(pair) else anyAny.add(pair)
            }
        }

        for (raw in dump.lines()) {
            val line = raw.trim()
            if (line == "--") {
                inTargetLayer = false
                isSurfaceView = false
                inOutputLayerSection = false
                activeOutLayerIsSv = false
                continue
            }
            if (line.startsWith("- Output Layer ")) {
                inOutputLayerSection = true
                activeOutLayerIsSv = line.contains("SurfaceView", ignoreCase = true) ||
                    (line.contains(pkg) && !line.contains("Background for") && !line.contains("Bounds for"))
            }
            if (line.contains(pkg)) {
                val skip = line.contains("Background for") ||
                    line.contains("Bounds for") ||
                    line.contains("ActivityRecord") ||
                    line.contains("InputSink") ||
                    line.contains("Dim layer") ||
                    line.contains("SnapshotStartingWindow") ||
                    line.contains("leash")
                if (!skip) {
                    inTargetLayer = true
                    isSurfaceView = line.contains("SurfaceView", ignoreCase = true) ||
                        (preferredLayer != null && line.contains(preferredLayer.substringBefore("#")))
                } else {
                    inTargetLayer = false
                    isSurfaceView = false
                }
            }

            if (line.startsWith("|") && line.endsWith("|")) {
                hwcTableRowRe.find(line)?.let { m ->
                    val l = m.groupValues[1].toFloatOrNull() ?: 0f
                    val t = m.groupValues[2].toFloatOrNull() ?: 0f
                    val r = m.groupValues[3].toFloatOrNull() ?: 0f
                    val b = m.groupValues[4].toFloatOrNull() ?: 0f
                    val w = abs(r - l).roundToInt()
                    val h = abs(b - t).roundToInt()
                    val rowSv = line.contains("SurfaceView", ignoreCase = true) || isSurfaceView
                    recordDims(w, h, rowSv)
                }
            }

            val allowCrop = inTargetLayer || (inOutputLayerSection && activeOutLayerIsSv)
            if (!allowCrop && !inTargetLayer) continue

            if (inTargetLayer) {
                val bufMatch = ACTIVE_BUF_RE.find(line) ?: altBufRe.find(line)
                if (bufMatch != null) {
                    val w = bufMatch.groupValues[1].toIntOrNull() ?: 0
                    val h = bufMatch.groupValues[2].toIntOrNull() ?: 0
                    recordDims(w, h, isSurfaceView)
                }
            }

            if (allowCrop) {
                SOURCE_CROP_BRACKET_RE.find(line)?.let { m ->
                    val l = m.groupValues[1].toFloatOrNull() ?: 0f
                    val t = m.groupValues[2].toFloatOrNull() ?: 0f
                    val r = m.groupValues[3].toFloatOrNull() ?: 0f
                    val b = m.groupValues[4].toFloatOrNull() ?: 0f
                    val w = abs(r - l).roundToInt()
                    val h = abs(b - t).roundToInt()
                    recordDims(w, h, isSurfaceView || activeOutLayerIsSv)
                }
            }
        }

        val best = svCustom.lastOrNull()
            ?: anyCustom.lastOrNull()
            ?: svAny.lastOrNull()
            ?: anyAny.lastOrNull()
            ?: return ""
        return "${best.first}×${best.second}"
    }
    private fun isRenderableLayer(layer: String, pkg: String): Boolean {
        if (layer.isEmpty() || !layer.contains(pkg)) return false
        return !(layer.contains("ActivityRecord") ||
            layer.contains("InputSink") ||
            layer.contains("InputConsumer") ||
            layer.contains("Background for") ||
            layer.contains("Bounds for") ||
            layer.contains("Dim layer") ||
            layer.contains("SnapshotStartingWindow") ||
            layer.contains("Transition") ||
            layer.contains("leash") ||
            layer.startsWith("Task="))
    }

    private fun isCandidateLayer(layer: String): Boolean {
        val low = layer.lowercase()
        return !(low.contains("systemui") || low.contains("navigationbar") || low.contains("statusbar") ||
            low.contains("notification") || low.contains("inputmethod") || low.contains("wallpaper") ||
            low.contains("screenshot") || low.contains("perfcat") || low.contains("activityrecord") ||
            low.contains("inputsink") || low.contains("inputconsumer") ||
            low.contains("bounds for") || low.contains("background for") || low.contains("dim layer") ||
            low.contains("snapshot") || low.contains("transition") || low.contains("leash") ||
            layer.startsWith("Task="))
    }

    private fun cleanLayerName(raw: String): String {
        var str = raw.trim()
        if (str.startsWith("RequestedLayerState{")) {
            str = str.removePrefix("RequestedLayerState{")
                .substringBefore(" parentId=").substringBefore(" relativeParentId=").substringBefore(" z=")
                .removeSuffix("}")
        } else if (str.startsWith("Layer [")) {
            str = str.substringAfter("] ").trim()
        }
        return str.trim()
    }

    private fun isWindowStateContainer(layer: String): Boolean {
        return !layer.contains("SurfaceView", true) &&
            !layer.contains("BLAST", true) &&
            !layer.contains("BBQ", true) &&
            WINDOW_HASH_PREFIX_RE.containsMatchIn(layer)
    }

    private fun isSurfaceViewBufferLayer(layer: String): Boolean {
        return layer.contains("SurfaceView", ignoreCase = true) &&
            !layer.contains("Background for", ignoreCase = true) &&
            !layer.contains("Bounds for", ignoreCase = true)
    }

    private fun scoreLayerCandidate(layer: String, activityHint: String): Int {
        var sc = 0
        if (layer.contains("SurfaceView", true) && layer.contains("BLAST", true)) sc += 100
        else if (layer.contains("SurfaceView", true)) sc += 80
        else if (layer.contains("BLAST", true) || layer.contains("BBQ", true)) sc += 65
        else if (!isWindowStateContainer(layer)) sc += 50
        else sc += 10

        if (activityHint.isNotBlank() && layer.contains(activityHint, ignoreCase = true)) sc += 25
        if (layer.contains("PopupWindow", true) || layer.contains("Dialog", true)) sc -= 30
        return sc
    }

    private fun rankLayerCandidates(rawLayers: List<String>, activityHint: String = currentFgActivityShort): List<String> {
        val uniq = rawLayers.distinct()
        if (uniq.size <= 1) return uniq
        return uniq.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<String>> { scoreLayerCandidate(it.value, activityHint) }
                    .thenByDescending { it.index }
            )
            .map { it.value }
    }

    private fun resolveActiveLayerForPackage(pkg: String, maxDisplayHz: Float): Triple<String?, Float, List<Float>> {
        val escPkg = pkg.replace("'", "'\\''")
        val listOut = RootShell.execFps("dumpsys SurfaceFlinger --list 2>/dev/null | grep -F '$escPkg' | tail -n 80")
        val listMatches = listOut.lines().map { cleanLayerName(it) }.filter { isRenderableLayer(it, pkg) }
        val ranked = rankLayerCandidates(listMatches)

        val hasSvBlastCandidate = ranked.any { isSurfaceViewBufferLayer(it) && it.contains("BLAST", true) }
        var bestLayer: String? = null
        var bestFps = -1f
        var bestFts: List<Float> = emptyList()
        var bestScore = Int.MIN_VALUE
        var bestIsSv = false

        for (cand in ranked.take(6)) {
            val (fps, fts) = probeLayerLatencyStateless(cand, maxDisplayHz)
            if (fps >= 0f) {
                val candScore = scoreLayerCandidate(cand, currentFgActivityShort)
                val candIsSv = isSurfaceViewBufferLayer(cand)
                val candSvActive = candIsSv && fps >= 0.5f
                val bestSvActive = bestIsSv && bestFps >= 0.5f
                val better = when {
                    bestLayer == null -> true
                    candSvActive && !bestSvActive -> true
                    bestSvActive && !candIsSv -> false
                    fps > bestFps + 1.5f -> true
                    abs(fps - bestFps) <= 1.5f && candScore > bestScore -> true
                    else -> false
                }
                if (better) {
                    bestLayer = cand
                    bestFps = fps
                    bestFts = fts
                    bestScore = candScore
                    bestIsSv = candIsSv
                }
            }
        }
        // If this app owns a BLAST SurfaceView (3D game swapchain) that returned no legacy
        // --latency timestamps, do not lock onto a faster non-SurfaceView HUD/UI window —
        // fall through to --timestats which tracks the SurfaceView(BLAST) directly.
        if (hasSvBlastCandidate && bestLayer != null && !bestIsSv) {
            bestLayer = null
            bestFps = -1f
            bestFts = emptyList()
        }
        if (bestLayer != null && bestFps >= 0.1f) {
            resetLatencyState()
            val (seededFps, seededFts) = measureLayerLatency(bestLayer, maxDisplayHz)
            return Triple(bestLayer, if (seededFps >= 0.1f) seededFps else bestFps, seededFts.ifEmpty { bestFts })
        }

        val sfOut = RootShell.execFps("dumpsys SurfaceFlinger 2>/dev/null | grep -E 'Output Layer.*$escPkg' | tail -n 20")
        val outLayers = mutableListOf<String>()
        for (raw in sfOut.lines()) {
            val lp = raw.indexOf('(')
            val rp = raw.lastIndexOf(')')
            if (lp >= 0 && rp > lp) {
                val cand = raw.substring(lp + 1, rp).trim()
                if (isRenderableLayer(cand, pkg)) outLayers.add(cand)
            }
        }
        for (cand in rankLayerCandidates(outLayers).take(3)) {
            if (cand in ranked) continue
            if (hasSvBlastCandidate && !isSurfaceViewBufferLayer(cand)) continue
            val (fps, fts) = probeLayerLatencyStateless(cand, maxDisplayHz)
            if (fps >= 0.1f) {
                resetLatencyState()
                val (seededFps, seededFts) = measureLayerLatency(cand, maxDisplayHz)
                return Triple(cand, if (seededFps >= 0.1f) seededFps else fps, seededFts.ifEmpty { fts })
            }
            if (fps >= 0f && bestLayer == null) {
                bestLayer = cand
                bestFps = 0f
            }
        }
        return Triple(bestLayer, bestFps, bestFts)
    }

    /**
     * Checks whether a SurfaceFlinger / gfxinfo timestamp `ts` is fresh (within the last ~2.8s)
     * regardless of whether SurfaceFlinger uses `CLOCK_MONOTONIC` (`System.nanoTime()`) OR
     * `CLOCK_BOOTTIME` (`SystemClock.elapsedRealtimeNanos()`).
     */
    private fun isTimestampFresh(tsNs: Long, monoNowNs: Long, bootNowNs: Long, maxAgeNs: Long = 2_800_000_000L): Boolean {
        val dMono = monoNowNs - tsNs
        if (dMono in -500_000_000L..maxAgeNs) return true
        val dBoot = bootNowNs - tsNs
        if (dBoot in -500_000_000L..maxAgeNs) return true
        return false
    }

    /**
     * Clean 1.000-second VSync sliding window with clock-domain-independent `gapNs`:
     * - Frame rate is computed strictly from differences between SurfaceFlinger timestamps (`ts_b - ts_a`).
     * - Idle decay uses `gapNs = elapsedRealtimeNanos() - lastAdvanceBootNs` so deep-sleep clock skew
     *   between `CLOCK_MONOTONIC` and `CLOCK_BOOTTIME` can NEVER freeze stale FPS!
     */
    private fun computeSyncedWindowFps(buf: ArrayDeque<Long>, gapNs: Long, prevFps: Float, maxAllowedFps: Float): Float {
        val n = buf.size
        if (n < 2) return 0f

        val idleLimitNs = if (prevFps in 0.1f..4.9f) 2_800_000_000L else 1_500_000_000L
        if (gapNs > idleLimitNs) return 0f

        val newest = buf.last()
        var anchorIdx = 0
        for (i in n - 2 downTo 0) {
            if (newest - buf[i] >= 985_000_000L) {
                anchorIdx = i
                break
            }
        }
        val spanNs = newest - buf[anchorIdx]
        val intervals = (n - 1) - anchorIdx
        if (spanNs < 50_000_000L || intervals < 1) return 0f

        var fps = (intervals * 1_000_000_000.0 / spanNs).toFloat()

        // Prevent tiny freshly-seeded bursts (<180ms / <4 intervals) from overshooting a 60 FPS cap
        if (spanNs < 180_000_000L && intervals < 4 && prevFps in 20f..61.5f && fps > 61.0f) {
            fps = minOf(fps, 60.8f)
        }

        // Enforce strict <=61.0 FPS upper tolerance on 60 FPS (and <=31.0 on 30 FPS) capped games on 120Hz panels
        if (intervals >= 4 && ((fps > 60.8f && fps < 74.0f) || (fps > 30.8f && fps < 36.0f))) {
            val deltas = ArrayList<Long>(intervals)
            for (i in anchorIdx + 1 until n) {
                deltas.add(buf[i] - buf[i - 1])
            }
            deltas.sort()
            val medianNs = deltas[deltas.size / 2]
            if (fps > 60.8f && fps < 74.0f && medianNs >= 15_500_000L) {
                fps = minOf(fps, 60.8f)
            } else if (fps > 30.8f && fps < 36.0f && medianNs >= 31_500_000L) {
                fps = minOf(fps, 30.8f)
            }
        }

        if (fps >= 5.0f && gapNs > 680_000_000L) {
            val liveSpanFps = (intervals * 1_000_000_000.0 / (spanNs + gapNs)).toFloat()
            fps = minOf(fps, liveSpanFps)
        }

        return fps.coerceIn(0f, maxAllowedFps)
    }

    private fun parseLatencyTimestamps(raw: String, maxDisplayHz: Float): Triple<List<Long>, Boolean, Float>? {
        val lines = raw.lines().filter { it.isNotBlank() }
        if (lines.size <= 1) return null

        val refreshPeriodNs = lines[0].trim().toLongOrNull() ?: 0L
        val layerMaxHz = if (refreshPeriodNs in 5_000_000L..40_000_000L) {
            minOf(maxDisplayHz, (1_000_000_000.0 / refreshPeriodNs).toFloat())
        } else {
            maxDisplayHz
        }
        val maxAllowedFps = layerMaxHz + 1.0f

        val c1List = ArrayList<Long>(128)
        val c2List = ArrayList<Long>(128)
        for (i in 1 until lines.size) {
            val parts = lines[i].trim().split(WHITESPACE)
            if (parts.size < 3) continue
            val c1 = parts[1].toLongOrNull() ?: 0L
            val c2 = parts[2].toLongOrNull() ?: 0L
            if (c1 > 0L && c1 != PENDING_TS) c1List.add(c1)
            if (c2 > 0L && c2 != PENDING_TS) c2List.add(c2)
        }
        return when {
            c1List.isNotEmpty() -> Triple(c1List.distinct().sorted(), false, maxAllowedFps)
            c2List.isNotEmpty() -> Triple(c2List.distinct().sorted(), true, maxAllowedFps)
            else -> null
        }
    }

    private fun probeLayerLatencyStateless(layer: String, maxDisplayHz: Float): Pair<Float, List<Float>> {
        val esc = layer.replace("'", "'\\''")
        val raw = RootShell.execFps("dumpsys SurfaceFlinger --latency '$esc' 2>/dev/null")
        val parsed = parseLatencyTimestamps(raw, maxDisplayHz) ?: return -1f to emptyList()
        val (tsList, _, maxAllowedFps) = parsed
        val curMax = tsList.last()
        val monoNow = System.nanoTime()
        val bootNow = SystemClock.elapsedRealtimeNanos()
        if (!isTimestampFresh(curMax, monoNow, bootNow)) return 0f to emptyList()

        val buf = ArrayDeque<Long>(tsList.size)
        val cutoff = curMax - 3_200_000_000L
        for (ts in tsList) if (ts >= cutoff) buf.addLast(ts)
        val fts = mutableListOf<Float>()
        for (i in 1 until buf.size) {
            val dtMs = (buf[i] - buf[i - 1]) / 1_000_000f
            if (dtMs in 2f..3000f) fts.add(dtMs)
        }
        val fps = computeSyncedWindowFps(buf, 0L, 0f, maxAllowedFps)
        return fps to fts.takeLast(16)
    }

    private fun measureLayerLatency(layer: String, maxDisplayHz: Float): Pair<Float, List<Float>> {
        val esc = layer.replace("'", "'\\''")
        val raw = RootShell.execFps("dumpsys SurfaceFlinger --latency '$esc' 2>/dev/null")
        val parsed = parseLatencyTimestamps(raw, maxDisplayHz) ?: return -1f to emptyList()
        val (tsList, nowUsingC2, maxAllowedFps) = parsed

        if (nowUsingC2 != usingC2Fallback) {
            resetLatencyState()
            usingC2Fallback = nowUsingC2
        }

        val monoNow = System.nanoTime()
        val bootNow = SystemClock.elapsedRealtimeNanos()
        val curMax = tsList.last()
        val fts = mutableListOf<Float>()

        if (retiredTs.isEmpty() || curMax < retiredTs.last() || tsList.first() > retiredTs.last()) {
            retiredTs.clear()
            if (!isTimestampFresh(curMax, monoNow, bootNow)) {
                retiredTs.addLast(curMax)
                lastLatencyFps = 0f
                lastLatencyAdvanceBootNs = 0L
                return 0f to emptyList()
            }
            val seedCutoff = curMax - 3_200_000_000L
            for (ts in tsList) {
                if (ts >= seedCutoff) retiredTs.addLast(ts)
            }
            for (i in 1 until retiredTs.size) {
                val dtMs = (retiredTs[i] - retiredTs[i - 1]) / 1_000_000f
                if (dtMs in 2f..3000f) fts.add(dtMs)
            }
            lastLatencyAdvanceBootNs = bootNow
            val fps = computeSyncedWindowFps(retiredTs, 0L, lastLatencyFps, maxAllowedFps)
            lastLatencyFps = fps
            return fps to fts.takeLast(16)
        }

        val prevLast = retiredTs.last()
        val newFrames = tsList.filter { it > prevLast }
        if (newFrames.isNotEmpty()) {
            lastLatencyAdvanceBootNs = bootNow
            for (ts in newFrames) {
                val dtMs = (ts - retiredTs.last()) / 1_000_000f
                if (dtMs in 2f..3000f) fts.add(dtMs)
                retiredTs.addLast(ts)
            }
            val trimCutoff = retiredTs.last() - 3_200_000_000L
            while (retiredTs.size > 2 && retiredTs.first() < trimCutoff) {
                retiredTs.removeFirst()
            }
        }

        val gapNs = if (lastLatencyAdvanceBootNs > 0L) {
            (bootNow - lastLatencyAdvanceBootNs).coerceAtLeast(0L)
        } else {
            3_000_000_000L
        }

        val calcBuf = if (tsList.size >= 2 && (tsList.last() - tsList.first()) >= 900_000_000L) {
            ArrayDeque<Long>(tsList.size).apply {
                val cutoff = curMax - 3_200_000_000L
                for (ts in tsList) if (ts >= cutoff) addLast(ts)
            }
        } else {
            retiredTs
        }
        val fps = computeSyncedWindowFps(calcBuf, gapNs, lastLatencyFps, maxAllowedFps)
        lastLatencyFps = fps
        return fps to fts
    }

    private data class TsLayer(val name: String, val frames: Long, val avgFps: Float)

    private fun computeRollingTimeStatsFps(
        deltaFrames: Long,
        avgFpsRaw: Float,
        tMidNs: Long,
        elapsedSec: Double,
        cmdDurSec: Double,
        prevCmdDurSec: Double,
        maxAllowedFps: Float
    ): Float {
        if (deltaFrames > 0L && elapsedSec > 0.15) {
            tsWindow.addLast(TsWindowEntry(tMidNs, deltaFrames, elapsedSec))
            lastTsFrameNs = tMidNs
        }
        val trimCutoff = tMidNs - 4_500_000_000L
        while (tsWindow.size > 1 && tsWindow.first().tNs < trimCutoff) {
            tsWindow.removeFirst()
        }

        val idleLimitNs = if (lastTsFps in 0.1f..4.9f) 2_800_000_000L else 1_600_000_000L
        if (lastTsFrameNs == 0L || (tMidNs - lastTsFrameNs) > idleLimitNs) {
            lastTsFps = 0f
            return 0f
        }

        var fps: Float = when {
            deltaFrames >= 5L && elapsedSec in 0.35..2.5 -> {
                val instFps = (deltaFrames / elapsedSec).toFloat()
                if (tsWindow.size >= 2) {
                    val prev = tsWindow[tsWindow.size - 2]
                    val prevFps = if (prev.elapsedSec > 0.1) (prev.deltaFrames / prev.elapsedSec).toFloat() else instFps
                    val recentSpan = prev.elapsedSec + elapsedSec
                    val diff = kotlin.math.abs(instFps - prevFps)
                    if (recentSpan in 0.7..3.5 && diff <= maxOf(14.0f, prevFps * 0.40f)) {
                        ((prev.deltaFrames + deltaFrames) / recentSpan).toFloat()
                    } else instFps
                } else instFps
            }
            deltaFrames > 0L && elapsedSec in 0.35..2.5 -> {
                val totalFrames = tsWindow.sumOf { it.deltaFrames }
                val spanSec = tsWindow.sumOf { it.elapsedSec }.coerceAtLeast(elapsedSec)
                (totalFrames / spanSec).toFloat()
            }
            tsWindow.isNotEmpty() && lastTsFps in 0.1f..4.9f -> {
                val totalFrames = tsWindow.sumOf { it.deltaFrames }
                val spanSec = (tsWindow.sumOf { it.elapsedSec } + 1.0).coerceAtLeast(1.0)
                minOf(lastTsFps, (totalFrames / spanSec).toFloat())
            }
            avgFpsRaw > 0.5f -> (1000.0 / ((1000.0 / avgFpsRaw) + 0.5)).toFloat()
            else -> 0f
        }

        // Guard against root shell execution-latency jitter inflating 60 FPS / 30 FPS capped games
        // (e.g. 60 frames measured over 0.93s = 64.4 FPS) without touching real 66/90/120 FPS games!
        if (deltaFrames >= 5L && elapsedSec in 0.35..2.5) {
            val winFrames = tsWindow.sumOf { it.deltaFrames }
            val winSpan = tsWindow.sumOf { it.elapsedSec }
            val winFps = if (winSpan > 0.1) (winFrames / winSpan).toFloat() else fps
            val errSec = (prevCmdDurSec + cmdDurSec) * 0.90 + 0.020

            if (fps > 60.5f && fps < 78.0f) {
                val lowBoundFps = (deltaFrames / (elapsedSec + errSec)).toFloat()
                val steady60 = (tsWindow.size >= 2 && winFps <= 61.5f) ||
                    (avgFpsRaw > 0.5f && avgFpsRaw <= 60.8f)
                if (lowBoundFps <= 61.0f && steady60) {
                    fps = minOf(fps, minOf(maxOf(winFps, 59.8f), 60.8f))
                } else if (tsWindow.size >= 3 && winFps <= 60.8f) {
                    fps = minOf(fps, 60.8f)
                }
            } else if (fps > 30.5f && fps < 40.0f) {
                val lowBoundFps = (deltaFrames / (elapsedSec + errSec)).toFloat()
                val steady30 = (tsWindow.size >= 2 && winFps <= 31.5f) ||
                    (avgFpsRaw > 0.5f && avgFpsRaw <= 30.8f)
                if (lowBoundFps <= 31.0f && steady30) {
                    fps = minOf(fps, minOf(maxOf(winFps, 29.8f), 30.8f))
                } else if (tsWindow.size >= 3 && winFps <= 30.8f) {
                    fps = minOf(fps, 30.8f)
                }
            }
        }

        val clamped = fps.coerceIn(0f, maxAllowedFps)
        lastTsFps = clamped
        return clamped
    }

    /**
     * Lossless cumulative TimeStats reader:
     * - Deduplicates duplicate `layerName` sections emitted by Android 15/16 (keeping max `totalFrames`).
     * - Tracks per-layer `prevTsFramesByLayer` so multi-layer games/emulators seamlessly follow whichever
     *   layer is actually submitting the most frames right now!
     */
    private fun sampleTimeStats(targetPkg: String?, maxDisplayHz: Float): Pair<Float, String?> {
        val tBefore = SystemClock.elapsedRealtimeNanos()
        val out = RootShell.execFps("dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | grep -E 'layerName =|totalFrames =|averageFPS =' | head -n 450")
        val tAfter = SystemClock.elapsedRealtimeNanos()
        val tMid = (tBefore + tAfter) / 2L
        val cmdDurSec = ((tAfter - tBefore).coerceAtLeast(0L)) / 1_000_000_000.0
        val prevCmdDurSec = lastTimeStatsCmdDurSec
        val elapsedSec = if (lastTimeStatsSampleNs > 0L) {
            (tMid - lastTimeStatsSampleNs) / 1_000_000_000.0
        } else 0.0
        lastTimeStatsSampleNs = tMid
        lastTimeStatsCmdDurSec = cmdDurSec

        val maxAllowedFps = maxDisplayHz + 1.0f
        if (out.isBlank()) {
            val decayed = computeRollingTimeStatsFps(0L, 0f, tMid, elapsedSec, cmdDurSec, prevCmdDurSec, maxAllowedFps)
            return decayed to targetPkg
        }

        val mergedByName = LinkedHashMap<String, TsLayer>(24)
        fun recordLayer(name: String?, frames: Long, avgFps: Float) {
            if (name.isNullOrBlank() || name == "none") return
            if (frames <= 0L && avgFps <= 0f) return
            val existing = mergedByName[name]
            if (existing == null || frames > existing.frames) {
                mergedByName[name] = TsLayer(name, frames, avgFps)
            }
        }

        var curName: String? = null
        var curFrames = 0L
        var curFps = 0f
        for (raw in out.lines()) {
            val t = raw.trim()
            when {
                t.startsWith("layerName =") -> {
                    recordLayer(curName, curFrames, curFps)
                    curName = t.substringAfter("layerName =").trim()
                    curFrames = 0L; curFps = 0f
                }
                t.startsWith("totalFrames =") -> curFrames = t.substringAfter("totalFrames =").trim().toLongOrNull() ?: 0L
                t.startsWith("averageFPS =") -> curFps = t.substringAfter("averageFPS =").trim().toFloatOrNull() ?: 0f
            }
        }
        recordLayer(curName, curFrames, curFps)

        val layers = mergedByName.values.toList()
        val pool: List<TsLayer> = if (!targetPkg.isNullOrBlank()) {
            val pkgMatches = layers.filter { it.name.contains(targetPkg, true) && isRenderableLayer(it.name, targetPkg) }
            if (pkgMatches.isNotEmpty()) pkgMatches
            else layers.filter { isCandidateLayer(it.name) && it.frames > 0L }
        } else {
            layers.filter { isCandidateLayer(it.name) && it.frames > 0L }
        }

        var bestSvActive: TsLayer? = null
        var bestSvDelta = -1L
        var bestSvScore = Int.MIN_VALUE

        var bestAnyActive: TsLayer? = null
        var bestAnyDelta = -1L

        for (l in pool) {
            val prev = prevTsFramesByLayer[l.name]
            val delta = if (prev != null && l.frames >= prev) l.frames - prev else -1L
            if (delta > bestAnyDelta) {
                bestAnyDelta = delta
                bestAnyActive = l
            }
            if (isSurfaceViewBufferLayer(l.name) && delta > 0L) {
                val sc = scoreLayerCandidate(l.name, currentFgActivityShort)
                if (bestSvActive == null || delta > bestSvDelta || (delta == bestSvDelta && sc > bestSvScore)) {
                    bestSvActive = l
                    bestSvDelta = delta
                    bestSvScore = sc
                }
            }
        }

        for (l in layers) {
            prevTsFramesByLayer[l.name] = l.frames
        }

        // Always prefer an actively rendering SurfaceView (3D game swapchain) over a higher-Hz
        // transparent UI/touch-controls MainActivity layer (e.g. 120Hz HUD over 51 FPS GTA 5).
        val bestActive: TsLayer?
        val bestDelta: Long
        if (bestSvActive != null && bestSvDelta > 0L) {
            bestActive = bestSvActive
            bestDelta = bestSvDelta
        } else {
            bestActive = bestAnyActive
            bestDelta = bestAnyDelta
        }

        val chosen: TsLayer? = if (bestActive != null && bestDelta > 0L) {
            bestActive
        } else {
            pool.firstOrNull { it.name == prevTsLayerName }
                ?: pool.firstOrNull { isSurfaceViewBufferLayer(it.name) && it.name.contains("BLAST", true) && it.frames > 0L }
                ?: pool.firstOrNull { isSurfaceViewBufferLayer(it.name) && it.frames > 0L }
                ?: pool.firstOrNull { it.name.contains("SurfaceView", true) && it.name.contains("BLAST", true) }
                ?: pool.firstOrNull { it.name.contains("SurfaceView", true) }
                ?: pool.maxByOrNull { it.frames }
        }

        var resolvedPkg: String? = targetPkg
        if (chosen != null && resolvedPkg.isNullOrBlank()) {
            resolvedPkg = PKG_COMP_RE.find(chosen.name)?.groupValues?.getOrNull(1)?.takeUnless { isTransientOverlay(it) }
        }

        if (chosen != null && (chosen.frames > 0L || chosen.avgFps > 0f)) {
            if (bestActive != null && bestActive.name == chosen.name && bestDelta >= 0L && elapsedSec > 0.1) {
                if (prevTsLayerName != chosen.name) {
                    tsWindow.clear()
                    prevTsLayerName = chosen.name
                }
                return computeRollingTimeStatsFps(bestDelta, chosen.avgFps, tMid, elapsedSec, cmdDurSec, prevCmdDurSec, maxAllowedFps) to resolvedPkg
            } else {
                prevTsLayerName = chosen.name
                val seedFps = if (chosen.avgFps > 0.5f) {
                    val est = if (chosen.avgFps > maxDisplayHz + 0.5f) maxDisplayHz else chosen.avgFps
                    est.coerceIn(0f, maxAllowedFps)
                } else 0f
                if (seedFps > 0f) {
                    lastTsFps = seedFps
                    lastTsFrameNs = tMid
                }
                return seedFps to resolvedPkg
            }
        }

        val gMatch = GLOBAL_FPS_RE.find(out)
        val gFps = gMatch?.groupValues?.getOrNull(1)?.toFloatOrNull() ?: 0f
        if (gFps > 0.5f) {
            val clamped = minOf(gFps, maxDisplayHz).coerceIn(0f, maxAllowedFps)
            lastTsFps = clamped
            lastTsFrameNs = tMid
            return clamped to targetPkg
        }

        val decayed = computeRollingTimeStatsFps(0L, 0f, tMid, elapsedSec, cmdDurSec, prevCmdDurSec, maxAllowedFps)
        return decayed to targetPkg
    }

    private fun onForegroundChanged(pkg: String, component: String) {
        val pkgChanged = pkg != currentFgPkg
        lastKnownAppPkg = pkg
        currentFgPkg = pkg
        currentFgComponent = component
        currentFgActivityShort = component.substringAfter('/', "").substringAfterLast('.')
        currentTargetLayer = null
        useTimeStatsForCurrentPkg = false
        currentGraphicsApi = detectGraphicsApi(pkg)
        currentRenderRes = ""
        resetLatencyState()
        gfxRetiredTs.clear()
        lastGfxAdvanceBootNs = 0L
        resetTimeStatsWindow()
        zeroFpsCount = 0
        resProbeAttempts = 0
        if (pkgChanged && timeStatsEnabled && RootShell.hasPrivilegedAccess()) {
            RootShell.execFps("dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null")
            lastTimeStatsSampleNs = SystemClock.elapsedRealtimeNanos()
        }
    }

    fun refreshMetadataAfterSample() {
        if (!RootShell.hasPrivilegedAccess()) return
        val needFocus = currentFgPkg == null || (tickCounter % 2 == 0)
        if (needFocus) {
            val detected = getForegroundComponent()
            if (detected != null && (detected.first != currentFgPkg || detected.second != currentFgComponent)) {
                onForegroundChanged(detected.first, detected.second)
                return
            }
        }
        val pkg = currentFgPkg ?: return
        if (currentGraphicsApi.isBlank()) {
            currentGraphicsApi = detectGraphicsApi(pkg)
        } else if (tickCounter % 5 == 0) {
            val api = detectGraphicsApi(pkg)
            if (api != currentGraphicsApi) {
                currentGraphicsApi = api
                currentTargetLayer = null
                useTimeStatsForCurrentPkg = false
                resetLatencyState()
                resProbeAttempts = 0
            }
        }
        val resProbeDue = if (currentRenderRes.isBlank()) (tickCounter % 2 == 0) else (tickCounter % 5 == 0)
        if (resProbeDue) {
            val res = detectRenderResolution(pkg, currentTargetLayer)
            if (res.isNotBlank()) currentRenderRes = res
        }
    }

    fun sampleFps(forceTimeStats: Boolean, maxDisplayHz: Float): FpsSample {
        if (!RootShell.hasPrivilegedAccess()) {
            return FpsSample("", 0f, "", "", emptyList(), 0f)
        }
        startTracking()
        val capHz = maxDisplayHz.coerceIn(30f, 165f)
        tickCounter++

        val fgPkg: String? = currentFgPkg ?: getForegroundComponent()?.also { (pkg, comp) ->
            onForegroundChanged(pkg, comp)
        }?.first

        val safeApi = currentGraphicsApi.ifBlank { "GL" }

        if (forceTimeStats) {
            val (tsFps, resolvedPkg) = sampleTimeStats(fgPkg, capHz)
            val effPkg = fgPkg ?: resolvedPkg ?: currentFgPkg.orEmpty()
            if (effPkg.isNotBlank()) {
                lastKnownAppPkg = effPkg
                if (currentGraphicsApi.isBlank()) currentGraphicsApi = detectGraphicsApi(effPkg)
            }
            val apiOut = currentGraphicsApi.ifBlank { safeApi }
            val ft = if (tsFps >= 0.1f) 1000f / tsFps else 0f
            return FpsSample(effPkg, tsFps, apiOut, currentRenderRes, if (ft > 0f) listOf(ft) else emptyList(), ft)
        }

        // If auto-latched to TimeStats during an early splash/loading screen, periodically re-check
        // whether the game's real SurfaceView layer is now active on SurfaceFlinger --latency.
        if (fgPkg != null && useTimeStatsForCurrentPkg) {
            timeStatsFallbackTicks++
            if (timeStatsFallbackTicks >= 20) {
                timeStatsFallbackTicks = 0
                val (probeLayer, probeFps, probeFts) = resolveActiveLayerForPackage(fgPkg, capHz)
                if (probeLayer != null && probeFps >= 0.5f) {
                    useTimeStatsForCurrentPkg = false
                    currentTargetLayer = probeLayer
                    zeroFpsCount = 0
                    val maxFt = probeFts.maxOrNull() ?: (1000f / probeFps)
                    return FpsSample(fgPkg, probeFps, safeApi, currentRenderRes, probeFts, maxFt)
                }
            }
        }

        var latencySupported = false
        if (fgPkg != null && !useTimeStatsForCurrentPkg) {
            var layer = currentTargetLayer
            if (layer == null) {
                val (resolved, seedFps, seedFts) = resolveActiveLayerForPackage(fgPkg, capHz)
                if (resolved != null) {
                    currentTargetLayer = resolved
                    layer = resolved
                    if (seedFps >= 0.1f) {
                        zeroFpsCount = 0
                        val maxFt = seedFts.maxOrNull() ?: (1000f / seedFps)
                        return FpsSample(fgPkg, seedFps, safeApi, currentRenderRes, seedFts, maxFt)
                    }
                } else {
                    useTimeStatsForCurrentPkg = true
                }
            } else if ((!layer.contains("SurfaceView", true) || lastLatencyFps < 1.0f) && tickCounter % 5 == 0) {
                val (cand, candFps, candFts) = resolveActiveLayerForPackage(fgPkg, capHz)
                val shouldSwitch = cand != null && cand != layer && (
                    (cand.contains("SurfaceView", true) && !layer.contains("SurfaceView", true) && candFps >= 0.1f) ||
                        (!layer.contains("SurfaceView", true) && candFps > lastLatencyFps + 5.0f) ||
                        (lastLatencyFps < 1.0f && candFps >= 1.0f)
                    )
                if (shouldSwitch && cand != null) {
                    currentTargetLayer = cand
                    currentRenderRes = ""
                    resProbeAttempts = 0
                    if (candFps >= 0.1f) {
                        zeroFpsCount = 0
                        val maxFt = candFts.maxOrNull() ?: (1000f / candFps)
                        return FpsSample(fgPkg, candFps, safeApi, currentRenderRes, candFts, maxFt)
                    }
                    layer = cand
                }
            }

            if (layer != null && !useTimeStatsForCurrentPkg) {
                val (latFps, fts) = measureLayerLatency(layer, capHz)
                if (latFps >= 0f) latencySupported = true
                if (latFps >= 0.1f) {
                    zeroFpsCount = 0
                    val maxFt = fts.maxOrNull() ?: (1000f / latFps)
                    return FpsSample(fgPkg, latFps, safeApi, currentRenderRes, fts, maxFt)
                }
                if (latFps < 0f) {
                    currentTargetLayer = null
                }
            }
        }

        if (latencySupported && zeroFpsCount < 2) {
            zeroFpsCount++
            return FpsSample(fgPkg ?: currentFgPkg.orEmpty(), 0f, safeApi, currentRenderRes, emptyList(), 0f)
        }

        // Engine 2: Deduplicated per-layer TimeStats fallback
        val (fbFps, fbPkg) = sampleTimeStats(fgPkg, capHz)
        if (fbFps >= 0.1f) {
            zeroFpsCount = 0
            val effPkg = fgPkg ?: fbPkg ?: currentFgPkg.orEmpty()
            if (effPkg.isNotBlank()) {
                lastKnownAppPkg = effPkg
                if (effPkg != currentFgPkg || currentGraphicsApi.isBlank()) {
                    currentFgPkg = effPkg
                    currentGraphicsApi = detectGraphicsApi(effPkg)
                }
            }
            val apiOut = currentGraphicsApi.ifBlank { safeApi }
            val ft = 1000f / fbFps
            return FpsSample(effPkg, fbFps, apiOut, currentRenderRes, listOf(ft), ft)
        }

        // Engine 3: Non-root Shizuku `dumpsys gfxinfo <pkg> framestats` fallback
        if (fgPkg != null && !latencySupported) {
            val (gfxFps, gfxFts) = measureGfxInfoFramestats(fgPkg, capHz)
            if (gfxFps >= 0.1f) {
                zeroFpsCount = 0
                val maxFt = gfxFts.maxOrNull() ?: (1000f / gfxFps)
                return FpsSample(fgPkg, gfxFps, safeApi, currentRenderRes, gfxFts, maxFt)
            }
        }

        zeroFpsCount++
        if (fgPkg != null && zeroFpsCount >= 3) {
            currentTargetLayer = null
            useTimeStatsForCurrentPkg = false
            resetLatencyState()
            zeroFpsCount = 0
        }
        return FpsSample(fgPkg ?: currentFgPkg.orEmpty(), 0f, safeApi, currentRenderRes, emptyList(), 0f)
    }

    private fun measureGfxInfoFramestats(pkg: String, maxDisplayHz: Float): Pair<Float, List<Float>> {
        val esc = pkg.replace("'", "'\\''")
        val raw = RootShell.execFps(
            "dumpsys gfxinfo '$esc' framestats 2>/dev/null | awk '/---PROFILEDATA---/{f=!f;next} f' | head -n 140"
        )
        if (raw.isBlank()) return 0f to emptyList()

        val lines = raw.lines().filter { it.isNotBlank() }
        if (lines.size < 3) return 0f to emptyList()

        val headerCols = lines[0].split(",").map { it.trim() }
        var tsCol = headerCols.indexOf("FrameCompleted")
        if (tsCol < 0) tsCol = headerCols.indexOf("Vsync")
        if (tsCol < 0) tsCol = headerCols.indexOf("IntendedVsync")
        if (tsCol < 0) return 0f to emptyList()

        val tsList = ArrayList<Long>(128)
        for (i in 1 until lines.size) {
            val cols = lines[i].split(",")
            if (cols.size <= tsCol) continue
            val flags = cols[0].trim().toLongOrNull() ?: continue
            if (flags != 0L) continue
            val ts = cols[tsCol].trim().toLongOrNull() ?: 0L
            if (ts > 1_000_000_000L && ts != PENDING_TS) tsList.add(ts)
        }
        if (tsList.size < 2) return 0f to emptyList()
        val sorted = tsList.distinct().sorted()
        val curMax = sorted.last()
        val monoNow = System.nanoTime()
        val bootNow = SystemClock.elapsedRealtimeNanos()
        if (!isTimestampFresh(curMax, monoNow, bootNow)) return 0f to emptyList()

        val maxAllowedFps = maxDisplayHz + 1.0f
        val fts = mutableListOf<Float>()
        if (gfxRetiredTs.isEmpty() || curMax < gfxRetiredTs.last()) {
            gfxRetiredTs.clear()
            val seedCutoff = curMax - 3_200_000_000L
            for (t in sorted) if (t >= seedCutoff) gfxRetiredTs.addLast(t)
            lastGfxAdvanceBootNs = bootNow
            return computeSyncedWindowFps(gfxRetiredTs, 0L, lastLatencyFps, maxAllowedFps) to emptyList()
        }

        val prevLast = gfxRetiredTs.last()
        val newFrames = sorted.filter { it > prevLast }
        if (newFrames.isNotEmpty()) {
            lastGfxAdvanceBootNs = bootNow
            for (t in newFrames) {
                val dtMs = (t - gfxRetiredTs.last()) / 1_000_000f
                if (dtMs in 2f..3000f) fts.add(dtMs)
                gfxRetiredTs.addLast(t)
            }
            val trimCutoff = gfxRetiredTs.last() - 3_200_000_000L
            while (gfxRetiredTs.size > 2 && gfxRetiredTs.first() < trimCutoff) {
                gfxRetiredTs.removeFirst()
            }
        }
        val gapNs = if (lastGfxAdvanceBootNs > 0L) (bootNow - lastGfxAdvanceBootNs).coerceAtLeast(0L) else 3_000_000_000L
        return computeSyncedWindowFps(gfxRetiredTs, gapNs, lastLatencyFps, maxAllowedFps) to fts
    }

    fun readForegroundThreads(pkg: String, limit: Int = 6): List<ThreadStat> {
        if (!RootShell.hasPrivilegedAccess() || pkg.isBlank()) return emptyList()
        val cleanPkg = pkg.trim().substringBefore(':')
        val raw = NativeBridge.request("THREADS_PKG $cleanPkg $limit")
            ?.takeIf { it.isNotBlank() }
            ?: run {
                val pidStr = NativeBridge.request("PIDOF $cleanPkg")?.trim()?.toIntOrNull()
                if (pidStr != null && pidStr > 0) NativeBridge.request("THREADS $pidStr $limit") else null
            }
        if (!raw.isNullOrBlank()) {
            return raw.lines().mapNotNull { line ->
                val p1 = line.indexOf('|'); if (p1 < 0) return@mapNotNull null
                val p2 = line.indexOf('|', p1 + 1); if (p2 < 0) return@mapNotNull null
                val tid = line.substring(0, p1).toIntOrNull() ?: return@mapNotNull null
                val cpu = (line.substring(p1 + 1, p2).toFloatOrNull() ?: 0f).coerceIn(0f, 100f)
                val name = line.substring(p2 + 1).trim()
                if (name.isBlank()) null else ThreadStat(tid, name, cpu)
            }
        }
        return emptyList()
    }
}
