package com.perfcat.app.root

import com.perfcat.app.data.ThreadStat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Synchronized 1-Second SurfaceFlinger FPS Tracker (Root & Shizuku):
 * - Matches reference 1.0s sampling accuracy & smoothness across games, apps, AND Home Launchers:
 *   * Tracks all visible foreground apps (including launchers/app drawers) using exact hardware VSync
 *     timestamps (`--latency`), instead of wiping state on home screen and triggering noisy fallbacks.
 *   * Clean 1.000s sliding window (`>= 960ms` span) with zero erratic spikes or bogus drops.
 *   * Retains 3.2s of retired timestamps so low FPS (0.4 - 5.0 FPS) stays rock-solid without flashing 0 FPS.
 *   * Strict physical tolerances preserved: <= 61.0 FPS on 60 FPS games, <= maxDisplayHz + 1.0 FPS (121.0 at 120Hz).
 * - Rock-solid OGL / Vulkan Detection:
 *   * Never wipes `graphicsApi` on launcher or transient system overlays.
 *   * Inspects `dumpsys gpu` (`-A 40`) -> `dumpsys gfxinfo` (`Pipeline`) -> heuristics -> safe `GL` default.
 */
object FpsTracker {
    private const val PENDING_TS = Long.MAX_VALUE

    private var timeStatsEnabled = false
    private var lastTimeStatsSampleNs = 0L
    private var prevTsLayerName: String? = null
    private var prevTsTotalFrames: Long = -1L

    private val retiredTs = ArrayDeque<Long>()
    private val gfxRetiredTs = ArrayDeque<Long>()
    private val tsWindow = ArrayDeque<Pair<Long, Long>>() // (sampleMidNs, deltaFrames)

    private var usingC2Fallback = false
    private var lastLatencyFps = 0f
    private var lastTsFps = 0f
    private var lastTsFrameNs = 0L
    private var useTimeStatsForCurrentPkg = false

    private var currentTargetLayer: String? = null
    private var currentFgPkg: String? = null
    private var lastKnownAppPkg: String = ""
    private var currentGraphicsApi: String = ""
    private var currentRenderRes: String = ""
    private var zeroFpsCount = 0
    private var tickCounter = 0
    private var resProbeAttempts = 0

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
        if (!timeStatsEnabled && RootShell.hasPrivilegedAccess()) {
            timeStatsEnabled = true
            RootShell.execFps("dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null")
            lastTimeStatsSampleNs = System.nanoTime()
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
        prevTsTotalFrames = -1L
        currentTargetLayer = null
        currentFgPkg = null
        currentGraphicsApi = ""
        currentRenderRes = ""
        resetLatencyState()
        gfxRetiredTs.clear()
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
    }

    private fun resetTimeStatsWindow() {
        tsWindow.clear()
        lastTsFps = 0f
        lastTsFrameNs = 0L
        lastTimeStatsSampleNs = 0L
        prevTsLayerName = null
        prevTsTotalFrames = -1L
    }

    /**
     * Only ignore non-app transient overlays (PerfCat itself, SystemUI, keyboards, game sidebars).
     * Home launchers ARE valid renderable apps so scrolling home/app drawer measures exact 1.0s FPS
     * and preserves the OGL / VK indicator!
     */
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
        val pkg = getForegroundPackage()
        if (!pkg.isNullOrBlank()) {
            lastKnownAppPkg = pkg
            return pkg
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
     * Fast foreground package detection (`grep -m 2` closes pipe immediately).
     * Never wipes state when on Home Launcher or when a floating overlay is touched.
     */
    private fun getForegroundPackage(): String? {
        val winOut = RootShell.execFps("dumpsys window 2>/dev/null | grep -m 2 -E 'mCurrentFocus|mFocusedApp'")
        for (line in winOut.lines()) {
            val m = FOCUS_RE.find(line)
            if (m != null) {
                val pkg = m.groupValues[1]
                if (!isTransientOverlay(pkg)) return pkg
            }
        }

        val actOut = RootShell.execFps("dumpsys activity activities 2>/dev/null | grep -m 3 -E 'topResumedActivity|mResumedActivity|ResumedActivity'")
        for (line in actOut.lines()) {
            val m = RESUMED_RE.find(line) ?: PKG_RE.find(line)
            if (m != null) {
                val pkg = m.groupValues[1]
                if (!isTransientOverlay(pkg)) return pkg
            }
        }
        return null
    }

    fun detectGraphicsApi(pkg: String): String {
        val esc = pkg.replace("'", "'\\''")
        val gpuOut = RootShell.execFps("dumpsys gpu 2>/dev/null | grep -F -A 40 'appPackageName = $esc' | head -n 85")
        if (gpuOut.contains("createdVulkanSwapchain = 1") || gpuOut.contains("createdVulkanDevice = 1")) return "VK"
        if (gpuOut.contains("createdGlesContext = 1") || gpuOut.contains("gles1InUse = 1")) return "GL"
        val gfxOut = RootShell.execFps("dumpsys gfxinfo '$esc' 2>/dev/null | grep -m 1 -i 'Pipeline'")
        if (gfxOut.contains("Vulkan", ignoreCase = true)) return "VK"
        if (gfxOut.contains("OpenGL", ignoreCase = true)) return "GL"
        val low = pkg.lowercase()
        if (low.contains("genshin") || low.contains("hoyoverse") || low.contains("wuthering") ||
            low.contains("zenless") || low.contains("endfield")) return "VK"
        return "GL"
    }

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
            "dumpsys SurfaceFlinger 2>/dev/null | grep -F -A 22 '$escPkg' | head -n 260"
        )
        if (dump.isBlank()) return ""

        val svBuffers = mutableListOf<Pair<Int, Int>>()
        val anyBuffers = mutableListOf<Pair<Int, Int>>()
        var bestSvCrop: String? = null
        var bestAnyCrop: String? = null

        var inTargetLayer = false
        var isSurfaceView = false
        val altBufRe = Regex("(?:buffer|Buffer|activeBuffer)\\s*[:=]\\s*\\[?\\s*(\\d+)\\s*[x×]\\s*(\\d+)")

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

            val bufMatch = ACTIVE_BUF_RE.find(line) ?: altBufRe.find(line)
            if (bufMatch != null) {
                val w = bufMatch.groupValues[1].toIntOrNull() ?: 0
                val h = bufMatch.groupValues[2].toIntOrNull() ?: 0
                if (w >= 240 && h >= 240 && w <= 4320 && h <= 4320) {
                    if (isSurfaceView) svBuffers.add(w to h) else anyBuffers.add(w to h)
                }
            }

            SOURCE_CROP_BRACKET_RE.find(line)?.let { m ->
                val l = m.groupValues[1].toFloatOrNull() ?: 0f
                val t = m.groupValues[2].toFloatOrNull() ?: 0f
                val r = m.groupValues[3].toFloatOrNull() ?: 0f
                val b = m.groupValues[4].toFloatOrNull() ?: 0f
                val w = abs(r - l).roundToInt()
                val h = abs(b - t).roundToInt()
                if (w >= 240 && h >= 240) {
                    val res = "${w}×${h}"
                    if (isSurfaceView) bestSvCrop = res else if (bestAnyCrop == null) bestAnyCrop = res
                }
            }
        }

        svBuffers.lastOrNull { (w, h) -> !isGenericScreenDimension(w, h) }?.let {
            return "${it.first}×${it.second}"
        }
        svBuffers.lastOrNull()?.let { return "${it.first}×${it.second}" }
        anyBuffers.lastOrNull { (w, h) -> !isGenericScreenDimension(w, h) }?.let {
            return "${it.first}×${it.second}"
        }
        anyBuffers.lastOrNull()?.let { return "${it.first}×${it.second}" }
        return bestSvCrop ?: bestAnyCrop ?: ""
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

    private fun isCandidateLayer(layer: String): Boolean {
        val low = layer.lowercase()
        return !(low.contains("systemui") || low.contains("navigationbar") || low.contains("statusbar") ||
            low.contains("notification") || low.contains("inputmethod") || low.contains("wallpaper") ||
            low.contains("screenshot") || low.contains("perfcat") || low.contains("activityrecord") ||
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

    private fun rankLayerCandidates(rawLayers: List<String>): List<String> {
        val uniq = rawLayers.distinct()
        if (uniq.size <= 1) return uniq
        val out = ArrayList<String>(4)
        fun pick(pred: (String) -> Boolean) {
            uniq.lastOrNull { pred(it) && it !in out }?.let { out.add(it) }
        }
        pick { it.contains("SurfaceView", true) && it.contains("BLAST", true) }
        pick { it.contains("SurfaceView", true) }
        pick { it.contains("BLAST", true) || it.contains("BBQ", true) }
        pick { !it.contains("PopupWindow") }
        uniq.lastOrNull { it !in out }?.let { out.add(it) }
        return out
    }

    private fun resolveActiveLayerForPackage(pkg: String, maxDisplayHz: Float): Triple<String?, Float, List<Float>> {
        val escPkg = pkg.replace("'", "'\\''")
        val listOut = RootShell.execFps("dumpsys SurfaceFlinger --list 2>/dev/null | grep -F '$escPkg' | tail -n 60")
        val listMatches = listOut.lines().map { cleanLayerName(it) }.filter { isRenderableLayer(it, pkg) }
        val ranked = rankLayerCandidates(listMatches)

        var firstValidLayer: String? = null
        for (cand in ranked.take(3)) {
            resetLatencyState()
            val (fps, fts) = measureLayerLatency(cand, maxDisplayHz)
            if (fps >= 0.1f) return Triple(cand, fps, fts)
            if (fps >= 0f && firstValidLayer == null) firstValidLayer = cand
        }
        if (firstValidLayer != null) return Triple(firstValidLayer, 0f, emptyList())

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
        for (cand in rankLayerCandidates(outLayers).take(2)) {
            if (cand in ranked) continue
            resetLatencyState()
            val (fps, fts) = measureLayerLatency(cand, maxDisplayHz)
            if (fps >= 0.1f) return Triple(cand, fps, fts)
            if (fps >= 0f && firstValidLayer == null) firstValidLayer = cand
        }
        return Triple(firstValidLayer, -1f, emptyList())
    }

    /**
     * Clean 1.000-second VSync sliding window (matches reference FPS meter accuracy & stability):
     * - Smooth, rock-solid 1.0s window (`>= 960ms` span) with zero erratic micro-quantization spikes.
     * - Automatically widens up to 3.2s for low FPS (0.4 - 4.9 FPS) so slow frames NEVER flash 0 FPS!
     * - Cleanly drops to 0.0 FPS when truly static (> 1.5s idle for >= 5 FPS, > 2.8s idle for < 5 FPS).
     * - Enforces strict physical tolerances: <= 61.0 FPS on 60 FPS games, <= maxDisplayHz + 1.0 FPS.
     */
    private fun computeSyncedWindowFps(buf: ArrayDeque<Long>, nowNs: Long, prevFps: Float, maxAllowedFps: Float): Float {
        val n = buf.size
        if (n < 2) return 0f

        val newest = buf.last()
        val gapNs = (nowNs - newest).coerceAtLeast(0L)
        val idleLimitNs = if (prevFps in 0.1f..4.9f) 2_800_000_000L else 1_500_000_000L
        if (gapNs > idleLimitNs) return 0f

        var anchorIdx = 0
        for (i in n - 2 downTo 0) {
            if (newest - buf[i] >= 960_000_000L) {
                anchorIdx = i
                break
            }
        }
        val spanNs = newest - buf[anchorIdx]
        val intervals = (n - 1) - anchorIdx
        if (spanNs < 50_000_000L || intervals < 1) return 0f

        var fps = (intervals * 1_000_000_000.0 / spanNs).toFloat()

        // Enforce strict 61.0 FPS upper tolerance on 60 FPS-locked games running on 120Hz panels
        if (intervals >= 6 && fps > 61.0f && fps < 68.0f) {
            val deltas = ArrayList<Long>(intervals)
            for (i in anchorIdx + 1 until n) {
                deltas.add(buf[i] - buf[i - 1])
            }
            deltas.sort()
            val medianNs = deltas[deltas.size / 2]
            if (medianNs >= 15_900_000L) {
                fps = minOf(fps, 61.0f)
            }
        }

        // Only blend live wait when truly stalled (> 680ms with no new frame) so steady 60/120 FPS never dips!
        if (fps >= 5.0f && gapNs > 680_000_000L) {
            val liveSpanFps = (intervals * 1_000_000_000.0 / (spanNs + gapNs)).toFloat()
            fps = minOf(fps, liveSpanFps)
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

        if (retiredTs.isEmpty() || curMax < retiredTs.last() || tsList.first() > retiredTs.last()) {
            // Seed or cleanly recover from 127-frame ring-buffer wraparound (never stitch a fake gap!)
            retiredTs.clear()
            if (nowNs - curMax > 2_800_000_000L) {
                retiredTs.addLast(curMax)
                lastLatencyFps = 0f
                return 0f to emptyList()
            }
            val seedCutoff = curMax - 3_200_000_000L
            for (ts in tsList) {
                if (ts >= seedCutoff) retiredTs.addLast(ts)
            }
            // Compute real intra-ring frametimes so spikes aren't lost on wraparound
            for (i in 1 until retiredTs.size) {
                val dtMs = (retiredTs[i] - retiredTs[i - 1]) / 1_000_000f
                if (dtMs in 2f..3000f) fts.add(dtMs)
            }
            val fps = computeSyncedWindowFps(retiredTs, nowNs, lastLatencyFps, maxAllowedFps)
            lastLatencyFps = fps
            return fps to fts.takeLast(16)
        }

        val prevLast = retiredTs.last()
        val newFrames = tsList.filter { it > prevLast }
        if (newFrames.isNotEmpty()) {
            for (ts in newFrames) {
                val dtMs = (ts - retiredTs.last()) / 1_000_000f
                if (dtMs in 2f..3000f) fts.add(dtMs)
                retiredTs.addLast(ts)
            }
            val trimCutoff = maxOf(nowNs, retiredTs.last()) - 3_200_000_000L
            while (retiredTs.size > 2 && retiredTs.first() < trimCutoff) {
                retiredTs.removeFirst()
            }
        }

        // If the fresh hardware ring buffer itself spans >= 900ms (true for 0.5..135 FPS),
        // compute from a contiguous ArrayDeque view of tsList so zero poll gaps can ever skew FPS!
        val calcBuf = if (tsList.size >= 2 && (tsList.last() - tsList.first()) >= 900_000_000L) {
            ArrayDeque<Long>(tsList.size).apply {
                val cutoff = curMax - 3_200_000_000L
                for (ts in tsList) if (ts >= cutoff) addLast(ts)
            }
        } else {
            retiredTs
        }
        val fps = computeSyncedWindowFps(calcBuf, nowNs, lastLatencyFps, maxAllowedFps)
        lastLatencyFps = fps
        return fps to fts
    }

    private data class TsLayer(val name: String, val frames: Long, val avgFps: Float)

    /**
     * Exact 1.0s TimeStats FPS calculation:
     * - Uses clean `deltaFrames / elapsedSec` on steady ~1.0s polls (zero AOSP integer-ms floor inflation!).
     * - Keeps a 2.8s rolling buffer for low-FPS apps (< 5 FPS) so slow frames never flash 0 FPS.
     */
    private fun computeRollingTimeStatsFps(
        deltaFrames: Long,
        avgFpsRaw: Float,
        tMidNs: Long,
        elapsedSec: Double,
        maxAllowedFps: Float
    ): Float {
        if (deltaFrames > 0L) {
            tsWindow.addLast(tMidNs to deltaFrames)
            lastTsFrameNs = tMidNs
        }
        val trimCutoff = tMidNs - 2_800_000_000L
        while (tsWindow.size > 1 && tsWindow.first().first < trimCutoff) {
            tsWindow.removeFirst()
        }

        val idleLimitNs = if (lastTsFps in 0.1f..4.9f) 2_800_000_000L else 1_600_000_000L
        if (lastTsFrameNs == 0L || (tMidNs - lastTsFrameNs) > idleLimitNs) {
            lastTsFps = 0f
            return 0f
        }

        val fps: Float = when {
            deltaFrames >= 5L && elapsedSec in 0.45..2.5 -> (deltaFrames / elapsedSec).toFloat()
            deltaFrames > 0L && elapsedSec in 0.45..2.5 -> {
                val totalFrames = tsWindow.sumOf { it.second }
                val spanSec = if (tsWindow.size >= 2) {
                    (tMidNs - tsWindow.first().first) / 1_000_000_000.0 + elapsedSec
                } else {
                    elapsedSec
                }
                (totalFrames / spanSec).toFloat()
            }
            tsWindow.isNotEmpty() && lastTsFps in 0.1f..4.9f -> {
                val totalFrames = tsWindow.sumOf { it.second }
                val spanSec = ((tMidNs - tsWindow.first().first) / 1_000_000_000.0 + 1.0).coerceAtLeast(1.0)
                minOf(lastTsFps, (totalFrames / spanSec).toFloat())
            }
            avgFpsRaw > 0.5f -> (1000.0 / ((1000.0 / avgFpsRaw) + 0.5)).toFloat()
            else -> 0f
        }

        val clamped = fps.coerceIn(0f, maxAllowedFps)
        lastTsFps = clamped
        return clamped
    }

    /**
     * Lossless cumulative TimeStats reader:
     * - Reads `dumpsys SurfaceFlinger --timestats -dump` WITHOUT clearing every tick, eliminating the
     *   25–45 ms blind window between `-dump` and `-clear` that previously shaved 2–4 FPS off 60/120 FPS!
     * - Diffs cumulative `totalFrames` against `prevTsTotalFrames` over exact `(tMid - lastTimeStatsSampleNs)`.
     * - Only clears TimeStats on app switch (`resetTimeStatsOnAppSwitch`) to keep the layer list compact.
     */
    private fun sampleTimeStats(targetPkg: String?, maxDisplayHz: Float): Pair<Float, String?> {
        val tBefore = System.nanoTime()
        val out = RootShell.execFps("dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | grep -E 'layerName =|totalFrames =|averageFPS =' | head -n 450")
        val tAfter = System.nanoTime()
        val tMid = (tBefore + tAfter) / 2L
        val elapsedSec = if (lastTimeStatsSampleNs > 0L) {
            (tMid - lastTimeStatsSampleNs) / 1_000_000_000.0
        } else 0.0
        lastTimeStatsSampleNs = tMid

        val maxAllowedFps = maxDisplayHz + 1.0f
        if (out.isBlank()) {
            val decayed = computeRollingTimeStatsFps(0L, 0f, tMid, elapsedSec, maxAllowedFps)
            return decayed to targetPkg
        }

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

        var chosen: TsLayer? = null
        var resolvedPkg: String? = targetPkg
        if (!targetPkg.isNullOrBlank()) {
            val match = layers.filter { it.name.contains(targetPkg, true) && isRenderableLayer(it.name, targetPkg) }
            chosen = match.firstOrNull { it.name == prevTsLayerName }
                ?: match.firstOrNull { it.name.contains("SurfaceView", true) && it.name.contains("BLAST", true) }
                ?: match.firstOrNull { it.name.contains("SurfaceView", true) }
                ?: match.maxByOrNull { it.frames }
        }
        if (chosen == null) {
            val cands = layers.filter { isCandidateLayer(it.name) && it.frames > 0L }
            chosen = cands.firstOrNull { it.name == prevTsLayerName }
                ?: cands.firstOrNull { it.name.contains("SurfaceView", true) }
                ?: cands.maxByOrNull { it.frames }
            if (chosen != null) {
                resolvedPkg = PKG_RE.find(chosen.name)?.groupValues?.getOrNull(1)?.takeUnless { isTransientOverlay(it) } ?: targetPkg
            }
        }

        if (chosen != null && (chosen.frames > 0L || chosen.avgFps > 0f)) {
            val deltaFrames: Long
            if (chosen.name == prevTsLayerName && prevTsTotalFrames >= 0L && chosen.frames >= prevTsTotalFrames) {
                deltaFrames = chosen.frames - prevTsTotalFrames
                prevTsTotalFrames = chosen.frames
                return computeRollingTimeStatsFps(deltaFrames, chosen.avgFps, tMid, elapsedSec, maxAllowedFps) to resolvedPkg
            } else {
                // First tick for this layer (or counter reset): seed baseline and show clamped avgFps without +0.5ms over-penalty
                prevTsLayerName = chosen.name
                prevTsTotalFrames = chosen.frames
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

        val decayed = computeRollingTimeStatsFps(0L, 0f, tMid, elapsedSec, maxAllowedFps)
        return decayed to targetPkg
    }

    private fun onForegroundChanged(pkg: String) {
        lastKnownAppPkg = pkg
        currentFgPkg = pkg
        currentTargetLayer = null
        useTimeStatsForCurrentPkg = false
        currentGraphicsApi = detectGraphicsApi(pkg)
        currentRenderRes = ""
        resetLatencyState()
        gfxRetiredTs.clear()
        resetTimeStatsWindow()
        zeroFpsCount = 0
        resProbeAttempts = 0
        // Clear TimeStats once per app switch so cumulative layer table stays small & fresh
        if (timeStatsEnabled && RootShell.hasPrivilegedAccess()) {
            RootShell.execFps("dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null")
            lastTimeStatsSampleNs = System.nanoTime()
        }
    }

    /**
     * Runs periodic foreground focus, Graphics API, and real render resolution checks
     * AFTER the FPS sample has already been measured and published to overlays.
     */
    fun refreshMetadataAfterSample() {
        if (!RootShell.hasPrivilegedAccess()) return
        val needFocus = currentFgPkg == null || (tickCounter % 2 == 0)
        if (needFocus) {
            val detected = getForegroundPackage()
            if (detected != null && detected != currentFgPkg) {
                onForegroundChanged(detected)
                return
            }
        }
        val pkg = currentFgPkg ?: return
        if (currentGraphicsApi.isBlank()) {
            currentGraphicsApi = detectGraphicsApi(pkg)
        } else if (tickCounter % 6 == 0) {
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

        // Fast-path: only block before FPS measurement when we have NO foreground package yet!
        // Periodic focus / API / resolution checks run AFTER publishFpsImmediately() via refreshMetadataAfterSample()
        // so `--latency` and `--timestats` execute at rock-solid 1.000s intervals with zero alternating 1.33s/0.67s stalls!
        val fgPkg: String? = currentFgPkg ?: getForegroundPackage()?.also { pkg ->
            onForegroundChanged(pkg)
        }

        // Guarantee OGL / VK API indicator is populated in privileged modes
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
            } else if (!layer.contains("SurfaceView", true) && tickCounter % 4 == 0) {
                val (cand, candFps, candFts) = resolveActiveLayerForPackage(fgPkg, capHz)
                if (cand != null && cand != layer && cand.contains("SurfaceView", true)) {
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

        // Layer latency is healthy and simply reported 0 on a static screen -> clean 0.0 FPS
        if (latencySupported && zeroFpsCount < 2) {
            zeroFpsCount++
            return FpsSample(fgPkg ?: currentFgPkg.orEmpty(), 0f, safeApi, currentRenderRes, emptyList(), 0f)
        }

        // Engine 2: Exact 1.0s TimeStats fallback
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
        if (fgPkg != null && zeroFpsCount >= 4) {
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
        val nowNs = System.nanoTime()
        if (nowNs - curMax > 2_800_000_000L) return 0f to emptyList()

        val maxAllowedFps = maxDisplayHz + 1.0f
        val fts = mutableListOf<Float>()
        if (gfxRetiredTs.isEmpty() || curMax < gfxRetiredTs.last()) {
            gfxRetiredTs.clear()
            val seedCutoff = curMax - 3_200_000_000L
            for (t in sorted) if (t >= seedCutoff) gfxRetiredTs.addLast(t)
            return computeSyncedWindowFps(gfxRetiredTs, nowNs, lastLatencyFps, maxAllowedFps) to emptyList()
        }

        val prevLast = gfxRetiredTs.last()
        val newFrames = sorted.filter { it > prevLast }
        if (newFrames.isNotEmpty()) {
            for (t in newFrames) {
                val dtMs = (t - gfxRetiredTs.last()) / 1_000_000f
                if (dtMs in 2f..3000f) fts.add(dtMs)
                gfxRetiredTs.addLast(t)
            }
            val trimCutoff = maxOf(nowNs, gfxRetiredTs.last()) - 3_200_000_000L
            while (gfxRetiredTs.size > 2 && gfxRetiredTs.first() < trimCutoff) {
                gfxRetiredTs.removeFirst()
            }
        }
        return computeSyncedWindowFps(gfxRetiredTs, nowNs, lastLatencyFps, maxAllowedFps) to fts
    }

    fun readForegroundThreads(pkg: String, limit: Int = 6): List<ThreadStat> {
        if (!RootShell.hasPrivilegedAccess() || pkg.isBlank()) return emptyList()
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
