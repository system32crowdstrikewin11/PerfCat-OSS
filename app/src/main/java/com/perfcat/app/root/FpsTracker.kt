package com.perfcat.app.root

import com.perfcat.app.data.ThreadStat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dual-Engine SurfaceFlinger FPS Tracker (Layer Latency + TimeStats fallback):
 * - Fixes BLAST layer name extraction (preserves `(BLAST)#1234` instead of truncating at `)`).
 * - Uses pure retired hardware VSync timestamps (`c1 = actualPresentTime`) over a 1.0s sliding window,
 *   never mixing pending `c2` (`frameReadyTime`) frames that caused phantom double-counting.
 * - Computes TimeStats fallback from exact `totalFrames / elapsedSec` instead of AOSP's integer-ms
 *   floor-truncated `averageFPS` (which systematically inflated 60 FPS -> 62.5-66 FPS and 120 FPS -> 125 FPS).
 * - Enforces strict physical tolerances: <= 61.0 FPS on 60 FPS / 60 Hz, <= 121.0 FPS on 120 Hz.
 */
object FpsTracker {
    private const val PENDING_TS = Long.MAX_VALUE

    private var timeStatsEnabled = false
    private var lastTimeStatsClearNs = 0L
    private val retiredTs = ArrayDeque<Long>()
    private var usingC2Fallback = false
    private var lastNewFrameWallNs = 0L
    private var lastLatencyFps = 0f

    private var currentTargetLayer: String? = null
    private var currentFgPkg: String? = null
    private var lastKnownAppPkg: String = ""
    private var currentGraphicsApi: String = ""
    private var currentRenderRes: String = ""
    private var zeroFpsCount = 0
    private var metaCheckCounter = 0

    private val FOCUS_RE = Regex("(?:mCurrentFocus|mFocusedApp)=.*?([a-zA-Z0-9._]+)/[a-zA-Z0-9._\\$]+")
    private val RESUMED_RE = Regex("(?:topResumedActivity|mResumedActivity|ResumedActivity).*?([a-zA-Z0-9._]+)/[a-zA-Z0-9._\\$]+")
    private val TOP_ACT_RE = Regex("ACTIVITY\\s+([a-zA-Z0-9._]+)/[a-zA-Z0-9._\\$]+")
    private val PKG_RE = Regex("([a-zA-Z0-9._]+)/[a-zA-Z0-9._\\$]+")
    private val GLOBAL_FPS_RE = Regex("averageFPS\\s*=\\s*([0-9.]+)")
    private val ACTIVE_BUF_RE = Regex("activeBuffer=\\[\\s*(\\d+)\\s*x\\s*(\\d+)")
    private val SOURCE_CROP_BRACKET_RE = Regex("sourceCrop=\\[\\s*(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s*\\]")
    private val FLOAT_QUAD_RE = Regex("(-?\\d+\\.\\d+)\\s+(-?\\d+\\.\\d+)\\s+(-?\\d+\\.\\d+)\\s+(-?\\d+\\.\\d+)")
    private val WHITESPACE = Regex("\\s+")

    data class FpsSample(
        val foregroundPackage: String,
        val fps: Float,
        val graphicsApi: String,
        val renderResolution: String,
        val frameTimesMs: List<Float>,
        val maxFrameTimeMs: Float
    )

    fun startTracking() {
        if (!timeStatsEnabled) {
            timeStatsEnabled = true
            RootShell.execFps("dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null")
            lastTimeStatsClearNs = System.nanoTime()
        }
    }

    fun stopTracking() {
        if (timeStatsEnabled) {
            timeStatsEnabled = false
            RootShell.execFps("dumpsys SurfaceFlinger --timestats -disable 2>/dev/null")
        }
        lastTimeStatsClearNs = 0L
        currentTargetLayer = null
        currentFgPkg = null
        currentGraphicsApi = ""
        currentRenderRes = ""
        resetLatencyState()
        zeroFpsCount = 0
    }

    private fun resetLatencyState() {
        retiredTs.clear()
        usingC2Fallback = false
        lastNewFrameWallNs = 0L
        lastLatencyFps = 0f
    }

    private fun isSystemOrLauncher(pkg: String): Boolean {
        return pkg == "android" ||
            pkg == "com.perfcat.app" ||
            pkg.contains("systemui", ignoreCase = true) ||
            pkg.contains("launcher", ignoreCase = true) ||
            pkg.contains("quickstep", ignoreCase = true) ||
            pkg.contains("inputmethod", ignoreCase = true)
    }

    fun resolveForegroundPackageNow(): String {
        val (pkg, _) = getForegroundState()
        if (!pkg.isNullOrBlank()) {
            lastKnownAppPkg = pkg
            return pkg
        }
        val topOut = RootShell.exec("dumpsys activity top 2>/dev/null | grep -E 'ACTIVITY ' | head -n 3")
        for (line in topOut.lines()) {
            val p = TOP_ACT_RE.find(line)?.groupValues?.getOrNull(1)
            if (!p.isNullOrBlank() && !isSystemOrLauncher(p)) {
                lastKnownAppPkg = p
                return p
            }
        }
        return currentFgPkg?.takeIf { it.isNotBlank() } ?: lastKnownAppPkg
    }

    fun resolveRenderMetaNow(pkg: String): Pair<String, String> {
        if (pkg.isBlank() || pkg == "unknown.app") return "" to ""
        val api = detectGraphicsApi(pkg)
        val res = detectRenderResolution(pkg, currentTargetLayer?.takeIf { it.contains(pkg) })
        return api to res
    }

    private fun getForegroundState(): Pair<String?, Boolean> {
        val winOut = RootShell.execFps("(dumpsys window displays 2>/dev/null || dumpsys window 2>/dev/null) | grep -E 'mCurrentFocus|mFocusedApp' | head -n 6")
        var sawSystemFocus = false
        for (line in winOut.lines()) {
            val m = FOCUS_RE.find(line)
            if (m != null) {
                val pkg = m.groupValues[1]
                if (!isSystemOrLauncher(pkg)) return pkg to false
                sawSystemFocus = true
            }
        }
        val actOut = RootShell.execFps("dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity' | head -n 4")
        for (line in actOut.lines()) {
            val m = RESUMED_RE.find(line) ?: PKG_RE.find(line)
            if (m != null) {
                val pkg = m.groupValues[1]
                if (!isSystemOrLauncher(pkg)) return pkg to false
            }
        }
        val topOut = RootShell.execFps("dumpsys activity top 2>/dev/null | grep -E 'ACTIVITY ' | head -n 2")
        for (line in topOut.lines()) {
            val p = TOP_ACT_RE.find(line)?.groupValues?.getOrNull(1)
            if (!p.isNullOrBlank() && !isSystemOrLauncher(p)) return p to false
        }
        return null to sawSystemFocus
    }

    fun detectGraphicsApi(pkg: String): String {
        val gpuOut = RootShell.execFps("dumpsys gpu 2>/dev/null | grep -A 8 'appPackageName = $pkg'")
        if (gpuOut.contains("createdVulkanSwapchain = 1") || gpuOut.contains("createdVulkanDevice = 1")) return "VK"
        if (gpuOut.contains("createdGlesContext = 1") || gpuOut.contains("gles1InUse = 1")) return "GL"
        val gfxOut = RootShell.execFps("dumpsys gfxinfo '$pkg' 2>/dev/null | grep -i 'Pipeline' | head -n 1")
        if (gfxOut.contains("Vulkan", ignoreCase = true)) return "VK"
        if (gfxOut.contains("OpenGL", ignoreCase = true)) return "GL"
        val low = pkg.lowercase()
        if (low.contains("genshin") || low.contains("hoyoverse") || low.contains("wuthering")) return "VK"
        return "GL"
    }

    fun detectRenderResolution(pkg: String, preferredLayer: String?): String {
        if (pkg.isBlank()) return ""
        val escPkg = pkg.replace("'", "'\\''")
        val dump = RootShell.execFps(
            "dumpsys SurfaceFlinger 2>/dev/null | grep -F -A 14 '$escPkg' | head -n 180"
        )
        if (dump.isBlank()) return ""

        var bestSvBuf: String? = null
        var bestSvCrop: String? = null
        var bestAnyBuf: String? = null
        var bestAnyCrop: String? = null

        var inTargetLayer = false
        var isSurfaceView = false

        for (raw in dump.lines()) {
            val line = raw.trim()
            if (line == "--") {
                inTargetLayer = false
                isSurfaceView = false
                continue
            }
            if (line.contains(pkg)) {
                val skip = line.contains("Background for") ||
                    line.contains("Bounds for") ||
                    line.contains("ActivityRecord") ||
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

            if (!inTargetLayer) continue

            ACTIVE_BUF_RE.find(line)?.let { m ->
                val w = m.groupValues[1].toIntOrNull() ?: 0
                val h = m.groupValues[2].toIntOrNull() ?: 0
                if (w >= 120 && h >= 120) {
                    val res = "${w}×${h}"
                    if (isSurfaceView) bestSvBuf = res else if (bestAnyBuf == null) bestAnyBuf = res
                }
            }

            SOURCE_CROP_BRACKET_RE.find(line)?.let { m ->
                val l = m.groupValues[1].toFloatOrNull() ?: 0f
                val t = m.groupValues[2].toFloatOrNull() ?: 0f
                val r = m.groupValues[3].toFloatOrNull() ?: 0f
                val b = m.groupValues[4].toFloatOrNull() ?: 0f
                val w = abs(r - l).roundToInt()
                val h = abs(b - t).roundToInt()
                if (w >= 120 && h >= 120) {
                    val res = "${w}×${h}"
                    if (isSurfaceView) bestSvCrop = res else if (bestAnyCrop == null) bestAnyCrop = res
                }
            }

            if (line.contains("|")) {
                FLOAT_QUAD_RE.find(line)?.let { m ->
                    val l = m.groupValues[1].toFloatOrNull() ?: 0f
                    val t = m.groupValues[2].toFloatOrNull() ?: 0f
                    val r = m.groupValues[3].toFloatOrNull() ?: 0f
                    val b = m.groupValues[4].toFloatOrNull() ?: 0f
                    val w = abs(r - l).roundToInt()
                    val h = abs(b - t).roundToInt()
                    if (w >= 120 && h >= 120) {
                        val res = "${w}×${h}"
                        if (isSurfaceView && bestSvCrop == null) bestSvCrop = res
                        else if (bestAnyCrop == null) bestAnyCrop = res
                    }
                }
            }
        }

        return bestSvBuf ?: bestSvCrop ?: bestAnyBuf ?: bestAnyCrop ?: ""
    }

    private fun isRenderableLayer(layer: String, pkg: String): Boolean {
        if (layer.isEmpty() || !layer.contains(pkg)) return false
        return !(layer.contains("ActivityRecord") ||
            layer.contains("Background for") ||
            layer.contains("Bounds for") ||
            layer.contains("Dim layer") ||
            layer.contains("SnapshotStartingWindow") ||
            layer.contains("Transition") ||
            layer.contains("leash") ||
            layer.startsWith("Task="))
    }

    private fun isCandidateGameLayer(layer: String): Boolean {
        val low = layer.lowercase()
        return !(low.contains("systemui") || low.contains("navigationbar") || low.contains("statusbar") ||
            low.contains("notification") || low.contains("inputmethod") || low.contains("wallpaper") ||
            low.contains("screenshot") || low.contains("launcher") || low.contains("quickstep") ||
            low.contains("perfcat") || low.contains("activityrecord") || low.contains("bounds for") ||
            low.contains("background for") || low.contains("dim layer") || low.contains("snapshot") ||
            low.contains("transition") || low.contains("leash") || layer.startsWith("Task="))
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

    /**
     * Extracts exact SurfaceFlinger layer names — preserving nested `(BLAST)#1234` parentheses!
     */
    private fun resolveLayerForPackage(pkg: String, preferListOnly: Boolean = false): String? {
        if (!preferListOnly) {
            val sfOut = RootShell.execFps("dumpsys SurfaceFlinger 2>/dev/null | grep -E 'Output Layer.*$pkg'")
            val outLayers = mutableListOf<String>()
            for (raw in sfOut.lines()) {
                val lp = raw.indexOf('(')
                val rp = raw.lastIndexOf(')')
                if (lp >= 0 && rp > lp) {
                    val cand = raw.substring(lp + 1, rp).trim()
                    if (isRenderableLayer(cand, pkg)) outLayers.add(cand)
                }
            }
            if (outLayers.isNotEmpty()) {
                return outLayers.lastOrNull { it.contains("SurfaceView", true) && it.contains("BLAST", true) }
                    ?: outLayers.lastOrNull { it.contains("SurfaceView", true) }
                    ?: outLayers.lastOrNull()
            }
        }

        val escPkg = pkg.replace("'", "'\\''")
        val listOut = RootShell.execFps("dumpsys SurfaceFlinger --list 2>/dev/null | grep -F '$escPkg' | tail -n 80")
        val matching = listOut.lines().map { cleanLayerName(it) }.filter { isRenderableLayer(it, pkg) }
        if (matching.isEmpty()) return null
        return matching.lastOrNull { it.contains("SurfaceView", true) && it.contains("BLAST", true) }
            ?: matching.lastOrNull { it.contains("SurfaceView", true) }
            ?: matching.lastOrNull { it.contains("BLAST", true) || it.contains("BBQ", true) }
            ?: matching.lastOrNull { !it.contains("PopupWindow") }
            ?: matching.lastOrNull()
    }

    private fun computeWindowFps(maxAllowedFps: Float): Float {
        val n = retiredTs.size
        if (n < 2) return 0f
        val newest = retiredTs.last()
        var anchorIdx = 0
        for (i in n - 2 downTo 0) {
            if (newest - retiredTs[i] >= 980_000_000L) {
                anchorIdx = i
                break
            }
        }
        val spanNs = newest - retiredTs[anchorIdx]
        val intervals = (n - 1) - anchorIdx
        if (spanNs < 50_000_000L || intervals < 1) return 0f

        var fps = (intervals * 1_000_000_000.0 / spanNs).toFloat()

        // If median frame interval over this window is >= 15.9ms (i.e. 60 FPS capped game on a 120Hz panel),
        // enforce the strict 61.0 FPS upper tolerance against 120Hz VSync phase jitter!
        if (intervals >= 6 && fps > 61.0f && fps < 68.0f) {
            val deltas = ArrayList<Long>(intervals)
            for (i in anchorIdx + 1 until n) {
                deltas.add(retiredTs[i] - retiredTs[i - 1])
            }
            deltas.sort()
            val medianNs = deltas[deltas.size / 2]
            if (medianNs >= 15_900_000L) {
                fps = minOf(fps, 61.0f)
            }
        }

        return fps.coerceIn(0f, maxAllowedFps)
    }

    private fun measureLayerLatency(layer: String, maxDisplayHz: Float): Pair<Float, List<Float>> {
        val esc = layer.replace("'", "'\\''")
        val raw = RootShell.execFps("dumpsys SurfaceFlinger --latency '$esc' 2>/dev/null")
        val lines = raw.lines().filter { it.isNotBlank() }
        if (lines.size <= 1) return -1f to emptyList()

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

        val tsList: List<Long>
        val nowUsingC2: Boolean
        if (c1List.isNotEmpty()) {
            tsList = c1List.distinct().sorted()
            nowUsingC2 = false
        } else if (c2List.isNotEmpty()) {
            tsList = c2List.distinct().sorted()
            nowUsingC2 = true
        } else {
            return -1f to emptyList()
        }

        if (nowUsingC2 != usingC2Fallback) {
            resetLatencyState()
            usingC2Fallback = nowUsingC2
        }

        val nowNs = System.nanoTime()
        val curMax = tsList.last()
        val fts = mutableListOf<Float>()

        if (retiredTs.isEmpty() || curMax < retiredTs.last()) {
            retiredTs.clear()
            if (nowNs - curMax > 1_500_000_000L) {
                retiredTs.addLast(curMax)
                lastLatencyFps = 0f
                return 0f to emptyList()
            }
            val seedCutoff = curMax - 1_500_000_000L
            for (ts in tsList) {
                if (ts >= seedCutoff) retiredTs.addLast(ts)
            }
            lastNewFrameWallNs = nowNs
            val fps = computeWindowFps(maxAllowedFps)
            lastLatencyFps = fps
            return fps to emptyList()
        }

        val prevLast = retiredTs.last()
        val newFrames = tsList.filter { it > prevLast }
        if (newFrames.isNotEmpty()) {
            for (ts in newFrames) {
                val dtMs = (ts - retiredTs.last()) / 1_000_000f
                if (dtMs in 2f..2000f) fts.add(dtMs)
                retiredTs.addLast(ts)
            }
            val trimCutoff = retiredTs.last() - 2_200_000_000L
            while (retiredTs.size > 2 && retiredTs.first() < trimCutoff) {
                retiredTs.removeFirst()
            }
            lastNewFrameWallNs = nowNs
            val fps = computeWindowFps(maxAllowedFps)
            lastLatencyFps = fps
            return fps to fts
        }

        if (lastLatencyFps in 0.5f..8f && (nowNs - lastNewFrameWallNs) < 1_600_000_000L) {
            return lastLatencyFps to emptyList()
        }
        lastLatencyFps = 0f
        return 0f to emptyList()
    }

    private data class TsLayer(val name: String, val frames: Long, val avgFps: Float)

    /**
     * Converts AOSP TimeStats layer data into accurate FPS without AOSP's integer-ms floor bias
     * (`floor(16.67ms) = 16ms -> 62.5-66 FPS`, `floor(8.33ms) = 8ms -> 125 FPS`).
     * Uses exact `totalFrames / elapsedSec` whenever the sampling window is cleanly bounded.
     */
    private fun computeTimeStatsFps(layer: TsLayer, elapsedSec: Double, maxAllowedFps: Float): Float {
        if (layer.frames <= 0L) return 0f
        val fps = if (elapsedSec in 0.35..2.5) {
            (layer.frames / elapsedSec).toFloat()
        } else if (layer.avgFps > 1f) {
            // Correct AOSP floor(ns/1e6) truncation bias (+0.5ms midpoint) on uncalibrated first tick
            (1000.0 / ((1000.0 / layer.avgFps) + 0.5)).toFloat()
        } else {
            layer.avgFps
        }
        return fps.coerceIn(0f, maxAllowedFps)
    }

    private fun sampleTimeStats(targetPkg: String?, maxDisplayHz: Float): Pair<Float, String?> {
        val tBefore = System.nanoTime()
        val out = RootShell.execFps("dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | grep -E 'layerName =|totalFrames =|averageFPS =' | head -n 450; dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null")
        val tAfter = System.nanoTime()
        val elapsedSec = if (lastTimeStatsClearNs > 0L) {
            (((tBefore + tAfter) / 2L) - lastTimeStatsClearNs) / 1_000_000_000.0
        } else 0.0
        lastTimeStatsClearNs = tAfter

        if (out.isBlank()) return 0f to null
        val maxAllowedFps = maxDisplayHz + 1.0f

        val layers = mutableListOf<TsLayer>()
        var curName: String? = null
        var curFrames = 0L
        var curFps = 0f
        for (raw in out.lines()) {
            val t = raw.trim()
            when {
                t.startsWith("layerName =") -> {
                    if (curName != null && (curFrames > 0L || curFps > 0f)) layers.add(TsLayer(curName, curFrames, curFps))
                    curName = t.substringAfter("layerName =").trim()
                    curFrames = 0L; curFps = 0f
                }
                t.startsWith("totalFrames =") -> curFrames = t.substringAfter("totalFrames =").trim().toLongOrNull() ?: 0L
                t.startsWith("averageFPS =") -> curFps = t.substringAfter("averageFPS =").trim().toFloatOrNull() ?: 0f
            }
        }
        if (curName != null && (curFrames > 0L || curFps > 0f)) layers.add(TsLayer(curName, curFrames, curFps))

        if (!targetPkg.isNullOrBlank()) {
            val match = layers.filter { it.name.contains(targetPkg, true) && isRenderableLayer(it.name, targetPkg) }
            val best = match.firstOrNull { it.name.contains("SurfaceView", true) && it.name.contains("BLAST", true) }
                ?: match.firstOrNull { it.name.contains("SurfaceView", true) }
                ?: match.maxByOrNull { it.frames }
            if (best != null && (best.frames > 0L || best.avgFps > 0f)) {
                return computeTimeStatsFps(best, elapsedSec, maxAllowedFps) to targetPkg
            }
        }

        val cands = layers.filter { isCandidateGameLayer(it.name) && it.frames > 0L }
        val bestCand = cands.firstOrNull { it.name.contains("SurfaceView", true) } ?: cands.maxByOrNull { it.frames }
        if (bestCand != null && (bestCand.frames > 0L || bestCand.avgFps > 0f)) {
            val pkg = PKG_RE.find(bestCand.name)?.groupValues?.getOrNull(1)?.takeUnless { isSystemOrLauncher(it) }
            return computeTimeStatsFps(bestCand, elapsedSec, maxAllowedFps) to pkg
        }

        val gMatch = GLOBAL_FPS_RE.find(out)
        val gFps = gMatch?.groupValues?.getOrNull(1)?.toFloatOrNull() ?: 0f
        if (gFps > 1f) {
            val corrected = (1000.0 / ((1000.0 / gFps) + 0.5)).toFloat().coerceIn(0f, maxAllowedFps)
            return corrected to targetPkg
        }

        return 0f to null
    }

    fun sampleFps(forceTimeStats: Boolean, maxDisplayHz: Float): FpsSample {
        startTracking()
        val capHz = maxDisplayHz.coerceIn(30f, 165f)

        val (rawPkg, isHome) = getForegroundState()
        val fgPkg = if (isHome) {
            currentFgPkg = null; currentTargetLayer = null; currentGraphicsApi = ""; currentRenderRes = ""
            resetLatencyState(); zeroFpsCount = 0
            null
        } else rawPkg

        if (fgPkg != null) {
            lastKnownAppPkg = fgPkg
            if (fgPkg != currentFgPkg) {
                currentFgPkg = fgPkg
                currentTargetLayer = resolveLayerForPackage(fgPkg)
                currentGraphicsApi = detectGraphicsApi(fgPkg)
                currentRenderRes = detectRenderResolution(fgPkg, currentTargetLayer)
                resetLatencyState(); zeroFpsCount = 0; metaCheckCounter = 0
            } else {
                metaCheckCounter++
                if (metaCheckCounter >= 5 || currentRenderRes.isBlank()) {
                    metaCheckCounter = 0
                    val api = detectGraphicsApi(fgPkg)
                    if (api != currentGraphicsApi) {
                        currentGraphicsApi = api
                        currentTargetLayer = null
                        resetLatencyState()
                    }
                    val res = detectRenderResolution(fgPkg, currentTargetLayer)
                    if (res.isNotBlank()) currentRenderRes = res
                }
            }
        }

        if (forceTimeStats) {
            val (tsFps, resolvedPkg) = sampleTimeStats(fgPkg, capHz)
            val effPkg = fgPkg ?: resolvedPkg ?: currentFgPkg.orEmpty()
            if (effPkg.isNotBlank()) {
                lastKnownAppPkg = effPkg
                if (currentRenderRes.isBlank()) currentRenderRes = detectRenderResolution(effPkg, currentTargetLayer)
                if (currentGraphicsApi.isBlank()) currentGraphicsApi = detectGraphicsApi(effPkg)
            }
            val ft = if (tsFps > 1f) 1000f / tsFps else 0f
            return FpsSample(effPkg, tsFps, currentGraphicsApi, currentRenderRes, if (ft > 0f) listOf(ft) else emptyList(), ft)
        }

        if (fgPkg != null) {
            var layer = currentTargetLayer
            if (layer == null) {
                layer = resolveLayerForPackage(fgPkg)
                currentTargetLayer = layer
                resetLatencyState(); zeroFpsCount = 0
            } else if (!layer.contains("SurfaceView", true)) {
                val cand = resolveLayerForPackage(fgPkg)
                if (cand != null && cand != layer && cand.contains("SurfaceView", true)) {
                    layer = cand
                    currentTargetLayer = cand
                    currentRenderRes = detectRenderResolution(fgPkg, cand)
                    resetLatencyState()
                }
            }

            if (layer != null) {
                var (latFps, fts) = measureLayerLatency(layer, capHz)
                // If Output Layer format wasn't accepted by --latency, retry once using exact --list name
                if (latFps < 0f) {
                    val listLayer = resolveLayerForPackage(fgPkg, preferListOnly = true)
                    if (listLayer != null && listLayer != layer) {
                        currentTargetLayer = listLayer
                        resetLatencyState()
                        val retry = measureLayerLatency(listLayer, capHz)
                        latFps = retry.first
                        fts = retry.second
                    }
                }
                if (latFps > 0.5f) {
                    zeroFpsCount = 0
                    val maxFt = fts.maxOrNull() ?: (1000f / latFps)
                    return FpsSample(fgPkg, latFps, currentGraphicsApi, currentRenderRes, fts, maxFt)
                }
            }
        }

        val (fbFps, fbPkg) = sampleTimeStats(fgPkg, capHz)
        if (fbFps > 0.5f) {
            zeroFpsCount = 0
            val effPkg = fgPkg ?: fbPkg ?: currentFgPkg.orEmpty()
            if (effPkg.isNotBlank()) {
                lastKnownAppPkg = effPkg
                if (effPkg != currentFgPkg) {
                    currentFgPkg = effPkg
                    currentGraphicsApi = detectGraphicsApi(effPkg)
                    currentRenderRes = detectRenderResolution(effPkg, currentTargetLayer)
                }
            }
            val ft = 1000f / fbFps
            return FpsSample(effPkg, fbFps, currentGraphicsApi, currentRenderRes, listOf(ft), ft)
        }

        // Engine 3 (Non-Root Shizuku proof): official Android `dumpsys gfxinfo <pkg> framestats`
        if (fgPkg != null) {
            val (gfxFps, gfxFts) = measureGfxInfoFramestats(fgPkg, capHz)
            if (gfxFps > 0.5f) {
                zeroFpsCount = 0
                val maxFt = gfxFts.maxOrNull() ?: (1000f / gfxFps)
                return FpsSample(fgPkg, gfxFps, currentGraphicsApi, currentRenderRes, gfxFts, maxFt)
            }
        }

        zeroFpsCount++
        if (fgPkg != null && zeroFpsCount >= 2) {
            currentTargetLayer = null; resetLatencyState(); zeroFpsCount = 0
        }
        return FpsSample(fgPkg ?: currentFgPkg.orEmpty(), 0f, currentGraphicsApi, currentRenderRes, emptyList(), 0f)
    }

    /**
     * Engine 3 fallback for non-root Shizuku devices where SurfaceFlinger --latency / --timestats
     * are restricted by OEM SELinux: parses `dumpsys gfxinfo <pkg> framestats` (public ADB shell API)
     * and feeds nanosecond FrameCompleted timestamps into our exact 1.0s sliding window.
     */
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
        val nowNs = System.nanoTime()

        // Ignore stale gfxinfo buffers if no frame completed in the last 1.5s
        if (nowNs - curMax > 1_500_000_000L) return 0f to emptyList()

        val maxAllowedFps = maxDisplayHz + 1.0f
        val fts = mutableListOf<Float>()
        if (retiredTs.isEmpty() || curMax < retiredTs.last()) {
            retiredTs.clear()
            val seedCutoff = curMax - 1_500_000_000L
            for (t in sorted) if (t >= seedCutoff) retiredTs.addLast(t)
            lastNewFrameWallNs = nowNs
            val fps = computeWindowFps(maxAllowedFps)
            lastLatencyFps = fps
            return fps to emptyList()
        }

        val prevLast = retiredTs.last()
        val newFrames = sorted.filter { it > prevLast }
        if (newFrames.isNotEmpty()) {
            for (t in newFrames) {
                val dtMs = (t - retiredTs.last()) / 1_000_000f
                if (dtMs in 2f..2000f) fts.add(dtMs)
                retiredTs.addLast(t)
            }
            val trimCutoff = retiredTs.last() - 2_200_000_000L
            while (retiredTs.size > 2 && retiredTs.first() < trimCutoff) {
                retiredTs.removeFirst()
            }
            lastNewFrameWallNs = nowNs
            val fps = computeWindowFps(maxAllowedFps)
            lastLatencyFps = fps
            return fps to fts
        }
        return 0f to emptyList()
    }

    fun readForegroundThreads(pkg: String, limit: Int = 6): List<ThreadStat> {
        if (pkg.isBlank()) return emptyList()
        val pidStr = NativeBridge.request("PIDOF $pkg")?.trim()?.toIntOrNull()
        if (pidStr != null && pidStr > 0) {
            val out = NativeBridge.request("THREADS $pidStr $limit") ?: return emptyList()
            return out.lines().mapNotNull { line ->
                val p1 = line.indexOf('|'); if (p1 < 0) return@mapNotNull null
                val p2 = line.indexOf('|', p1 + 1); if (p2 < 0) return@mapNotNull null
                val tid = line.substring(0, p1).toIntOrNull() ?: return@mapNotNull null
                val cpu = line.substring(p1 + 1, p2).toFloatOrNull() ?: 0f
                val name = line.substring(p2 + 1)
                ThreadStat(tid, name, cpu)
            }
        }
        return emptyList()
    }
}
