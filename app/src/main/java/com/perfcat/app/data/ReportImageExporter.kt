package com.perfcat.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.provider.MediaStore
import androidx.core.graphics.drawable.toBitmap
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Renders recorded benchmark sessions to PNG images matching PerfCat's exact Miuix Dark UI:
 *  - [exportFullReport]  : App icon + meta pill bar + 3x3 sky-blue KPI grid (incl. 0.1% Low)
 *                          + all 8 app-consistent Canvas charts (exact Y-axes, dual-axis lines, frame-time bars).
 *  - [exportQuickSummary]: Compact Miuix dark summary card with app icon, badges, AVG/MIN/MAX/5% Low/0.1% Low
 *                          and dual-axis FPS & Temperature chart.
 */
class ReportImageExporter(private val context: Context) {

    private data class SeriesSpec(
        val label: String,
        val color: Int,
        val values: List<Float>,
        val useRightAxis: Boolean = false,
        val asBars: Boolean = false
    )

    private data class ChartBlock(
        val title: String,
        val legend: String,
        val series: List<SeriesSpec>,
        val leftRange: Pair<Float, Float>,
        val rightRange: Pair<Float, Float>? = null,
        val heightPx: Float = 310f
    )

    // Exact PerfCat Miuix Dark palette (matches SessionDetailScreen + TelemetryChart)
    private val colBg = Color.parseColor("#0A0B0F")
    private val colCard = Color.parseColor("#16181F")
    private val colCardBorder = Color.parseColor("#252936")
    private val colPillBg = Color.parseColor("#1F2330")
    private val colGrid = Color.parseColor("#2A2F3D")
    private val colText = Color.parseColor("#F3F4F6")
    private val colMuted = Color.parseColor("#9CA3AF")
    private val colSky = Color.parseColor("#38BDF8")
    private val colGreen = Color.parseColor("#22C55E")
    private val colOrange = Color.parseColor("#F97316")
    private val colTempOrange = Color.parseColor("#EA580C")
    private val colWhite = Color.parseColor("#E5E7EB")
    private val colBarBlue = Color.parseColor("#60A5FA")
    private val colPurple = Color.parseColor("#A855F7")
    private val colCyan = Color.parseColor("#22D3EE")
    private val colLightBlue = Color.parseColor("#93C5FD")
    private val colDeepBlue = Color.parseColor("#2563EB")
    private val colIceBlue = Color.parseColor("#7DD3FC")

    @Volatile var lastExportPublicPath: String = ""
        private set

    private val canvasW = 1080
    private val margin = 36f
    private val cardRad = 28f

    private fun loadAppIcon(pkg: String, sizePx: Int): Bitmap? {
        if (pkg.isBlank() || pkg == "unknown.app" || pkg == "manual.session") return null
        return try {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationIcon(ai).toBitmap(sizePx, sizePx)
        } catch (_: Throwable) {
            null
        }
    }

    fun exportFullReport(s: RecordedSession): File {
        val gap = 24f
        val metaH = 310f
        val noteH = if (s.note.isNotBlank()) 92f + gap else 0f
        val kpiH = 355f
        val charts = buildAppConsistentCharts(s)
        val chartsTotalH = charts.sumOf { (it.heightPx + gap).toDouble() }.toFloat()
        val totalH = (margin + metaH + gap + noteH + kpiH + gap + chartsTotalH + 92f).toInt()

        val bmp = Bitmap.createBitmap(canvasW, totalH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(colBg)

        var y = margin
        drawMetaCard(c, s, y, metaH)
        y += metaH + gap

        if (s.note.isNotBlank()) {
            val nr = RectF(margin, y, canvasW - margin, y + 92f)
            drawMiuixCard(c, nr)
            c.drawText(ellipsize("Note: ${s.note}", textPaint(26f, colText), nr.width() - 56f), nr.left + 28f, nr.top + 56f, textPaint(26f, colText))
            y += 92f + gap
        }

        drawKpiGridCard(c, s, y, kpiH)
        y += kpiH + gap

        val durSec = (s.durationMs / 1000f).coerceAtLeast(1f)
        for (ch in charts) {
            val r = RectF(margin, y, canvasW - margin, y + ch.heightPx)
            drawMiuixChartCard(c, r, ch, durSec)
            y += ch.heightPx + gap
        }

        drawFooter(c, totalH.toFloat())
        return savePng(bmp, s, "report")
    }

    fun exportQuickSummary(s: RecordedSession): File {
        val gap = 24f
        val metaH = 260f
        val heroH = 320f
        val chartH = 320f
        val totalH = (margin + metaH + gap + heroH + gap + chartH + 92f).toInt()

        val bmp = Bitmap.createBitmap(canvasW, totalH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(colBg)

        var y = margin
        drawMetaCard(c, s, y, metaH, compact = true)
        y += metaH + gap

        // Miuix-styled Hero AVG FPS card + 6 compact stat pills (incl. 0.1% Low!)
        val leftW = 390f
        val heroRect = RectF(margin, y, margin + leftW, y + heroH)
        drawMiuixCard(c, heroRect)
        c.drawText("AVG FPS", heroRect.left + 28f, heroRect.top + 52f, textPaint(24f, colMuted, bold = true))
        c.drawText(fmt1(s.avgFps), heroRect.left + 28f, heroRect.top + 188f, textPaint(120f, colSky, bold = true))
        c.drawText(String.format(Locale.US, "MAX %.1f  •  MIN %.1f", s.maxFps, s.minFps), heroRect.left + 28f, heroRect.top + 244f, textPaint(25f, colText))
        c.drawText("frames per second", heroRect.left + 28f, heroRect.top + 284f, textPaint(22f, colMuted))

        val rx = heroRect.right + gap
        val rw = (canvasW - margin - rx - gap) / 2f
        val rh = (heroH - gap * 2f) / 3f
        val items = listOf(
            Triple("5% LOW", fmt1(s.fivePercentLowFps) + " FPS", colSky),
            Triple("0.1% LOWS", fmt1(s.pointOnePercentLowFps) + " FPS", colOrange),
            Triple("SMOOTH ≥45", fmt1(s.smoothnessGe45Pct) + "%", colGreen),
            Triple("VARIANCE", fmt1(s.varianceFps) + " FPS", colText),
            Triple("MAX TEMP", fmt1(s.maxTempC) + " °C", colTempOrange),
            Triple("AVG POWER", String.format(Locale.US, "%.2f W", abs(s.avgPowerW)), colIceBlue)
        )
        for ((idx, item) in items.withIndex()) {
            val row = idx / 2
            val col = idx % 2
            val tr = RectF(rx + col * (rw + gap), y + row * (rh + gap), rx + col * (rw + gap) + rw, y + row * (rh + gap) + rh)
            drawMiuixCard(c, tr)
            c.drawText(item.first, tr.left + 20f, tr.top + 32f, textPaint(19f, colMuted, bold = true))
            c.drawText(item.second, tr.left + 20f, tr.bottom - 18f, textPaint(32f, item.third, bold = true))
        }
        y += heroH + gap

        // Dual-axis FPS & Temperature chart matching app UI
        val samples = s.samples
        val peakFps = samples.maxOfOrNull { it.fps } ?: 60f
        val fpsCap = maxOf(60f, ceil(peakFps / 10f) * 10f)
        val tempMax = maxOf(50f, ceil(((samples.maxOfOrNull { it.batTempC } ?: 40f) + 2f) / 5f) * 5f)
        val fpsChart = ChartBlock(
            title = "FPS & Temperature (°C)",
            legend = "■ FPS (White)   ■ Temp °C (Orange)",
            series = listOf(
                SeriesSpec("FPS", colWhite, bucket(samples.map { it.fps }, 260, false)),
                SeriesSpec("Temp", colTempOrange, bucket(samples.map { it.batTempC }, 260, false), useRightAxis = true)
            ),
            leftRange = 0f to fpsCap,
            rightRange = 20f to tempMax,
            heightPx = chartH
        )
        drawMiuixChartCard(c, RectF(margin, y, canvasW - margin, y + chartH), fpsChart, (s.durationMs / 1000f).coerceAtLeast(1f))

        drawFooter(c, totalH.toFloat())
        return savePng(bmp, s, "summary")
    }

    fun saveToGallery(file: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PerfCat")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false
            context.contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: return false
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun drawMiuixCard(c: Canvas, r: RectF) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colCard; style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colCardBorder; style = Paint.Style.STROKE; strokeWidth = 1.5f }
        c.drawRoundRect(r, cardRad, cardRad, fill)
        c.drawRoundRect(r, cardRad, cardRad, stroke)
    }

    private fun drawMetaCard(c: Canvas, s: RecordedSession, top: Float, height: Float, compact: Boolean = false) {
        val r = RectF(margin, top, canvasW - margin, top + height)
        drawMiuixCard(c, r)

        val iconSize = 84
        val iconRect = RectF(r.left + 28f, r.top + 26f, r.left + 28f + iconSize, r.top + 26f + iconSize)
        val iconBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colPillBg; style = Paint.Style.FILL }
        c.drawRoundRect(iconRect, 20f, 20f, iconBg)
        val appBmp = loadAppIcon(s.packageName, iconSize - 10)
        if (appBmp != null) {
            c.drawBitmap(appBmp, iconRect.left + 5f, iconRect.top + 5f, null)
            appBmp.recycle()
        } else {
            val p = textPaint(36f, colSky, bold = true).apply { textAlign = Paint.Align.CENTER }
            c.drawText("PC", iconRect.centerX(), iconRect.centerY() + 13f, p)
        }

        val tx = iconRect.right + 22f
        val maxTw = r.right - tx - 28f
        val titleP = textPaint(42f, colText, bold = true)
        c.drawText(ellipsize(s.appLabel.ifBlank { s.packageName }, titleP, maxTw), tx, r.top + 66f, titleP)
        val pkgP = textPaint(24f, colMuted)
        c.drawText(ellipsize(s.packageName, pkgP, maxTw), tx, r.top + 102f, pkgP)

        if (!compact) {
            val rowY = r.top + 152f
            val cols = listOf("Platform" to s.platform, "Model" to s.model, "OS" to "SDK(${s.sdkInt})", "Samples" to "${s.samples.size}")
            val colW = (r.width() - 56f) / cols.size
            cols.forEachIndexed { idx, (k, v) ->
                val cx = r.left + 28f + colW * idx + colW / 2f
                val kp = textPaint(21f, colMuted).apply { textAlign = Paint.Align.CENTER }
                val vp = textPaint(25f, colText, bold = true).apply { textAlign = Paint.Align.CENTER }
                c.drawText(k, cx, rowY, kp)
                c.drawText(ellipsize(v, vp, colW - 12f), cx, rowY + 32f, vp)
            }
        }

        // Bottom Miuix info pill: Graphics API | Render Viewport | Duration
        val pillTop = r.bottom - 96f
        val pill = RectF(r.left + 26f, pillTop, r.right - 26f, r.bottom - 22f)
        c.drawRoundRect(pill, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colPillBg; style = Paint.Style.FILL })

        val durSec = s.durationMs / 1000L
        val durLabel = if (durSec >= 60) "${durSec / 60}m ${durSec % 60}s" else "${durSec}s"
        val apiRaw = s.graphicsApi.ifBlank { "Unknown" }
        val apiDisplay = when {
            apiRaw.equals("Vulkan", true) -> "Vulkan"
            apiRaw.equals("OpenGL", true) -> "OpenGL"
            apiRaw.contains("OpenGL", true) || apiRaw.equals("GL", true) -> "OpenGLES"
            else -> apiRaw
        }
        val apiColor = when {
            apiDisplay == "Vulkan" -> colOrange
            apiDisplay == "OpenGL" || apiDisplay == "OpenGLES" -> colSky
            else -> colMuted
        }
        val vpDisplay = s.renderResolution.ifBlank { "N/A" }

        val third = pill.width() / 3f
        val triples = listOf(
            Triple("Graphics API", apiDisplay, apiColor),
            Triple("Render Viewport", vpDisplay, if (s.renderResolution.isNotBlank()) colGreen else colMuted),
            Triple("Duration", durLabel, colText)
        )
        triples.forEachIndexed { idx, (lbl, v, col) ->
            val cx = pill.left + third * idx + third / 2f
            val lp = textPaint(20f, colMuted).apply { textAlign = Paint.Align.CENTER }
            val vp = textPaint(26f, col, bold = true).apply { textAlign = Paint.Align.CENTER }
            c.drawText(lbl, cx, pill.top + 28f, lp)
            c.drawText(v, cx, pill.bottom - 14f, vp)
        }
    }

    private fun drawKpiGridCard(c: Canvas, s: RecordedSession, top: Float, height: Float) {
        val r = RectF(margin, top, canvasW - margin, top + height)
        drawMiuixCard(c, r)

        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(s.startedAtMs))
        c.drawText(dateStr, r.left + 28f, r.top + 44f, textPaint(23f, colMuted))

        val kpis = listOf(
            Triple("MAX", fmt1(s.maxFps), "FPS"),
            Triple("MIN", fmt1(s.minFps), "FPS"),
            Triple("AVG", fmt1(s.avgFps), "FPS"),
            Triple("5% LOW", fmt1(s.fivePercentLowFps), "FPS"),
            Triple("0.1% LOWS", fmt1(s.pointOnePercentLowFps), "FPS"),
            Triple("≥45FPS", fmt1(s.smoothnessGe45Pct) + "%", "Smoothness"),
            Triple("VARIANCE", fmt1(s.varianceFps), "FPS"),
            Triple("MAX", fmt1(s.maxTempC), "Temp °C"),
            Triple("AVG", String.format(Locale.US, "%.2f", abs(s.avgPowerW)), "Power(W)")
        )

        val gridTop = r.top + 66f
        val rowH = (r.bottom - gridTop - 16f) / 3f
        val colW = (r.width() - 40f) / 3f
        for ((idx, kpi) in kpis.withIndex()) {
            val row = idx / 3
            val col = idx % 3
            val cx = r.left + 20f + col * colW + colW / 2f
            val baseTop = gridTop + row * rowH
            val pTop = textPaint(19f, colMuted).apply { textAlign = Paint.Align.CENTER }
            val pBig = textPaint(38f, colSky, bold = true).apply { textAlign = Paint.Align.CENTER }
            val pBot = textPaint(19f, colMuted).apply { textAlign = Paint.Align.CENTER }
            c.drawText(kpi.first, cx, baseTop + 22f, pTop)
            c.drawText(kpi.second, cx, baseTop + 62f, pBig)
            c.drawText(kpi.third, cx, baseTop + 86f, pBot)
        }
    }

    private fun buildAppConsistentCharts(s: RecordedSession): List<ChartBlock> {
        val samples = s.samples
        if (samples.isEmpty()) return emptyList()
        val maxPts = 280
        val out = ArrayList<ChartBlock>(8)

        // 1. FPS & Temperature (°C) — Dual Axis (matches app!)
        val peakFps = samples.maxOf { it.fps }
        val fpsCap = maxOf(60f, ceil(peakFps / 10f) * 10f)
        val validBatT = samples.map { it.batTempC }.filter { it > 0.5f }
        val avgBatT = if (validBatT.isEmpty()) 0f else validBatT.average().toFloat()
        val tempMax = maxOf(50f, ceil((samples.maxOf { it.batTempC } + 2f) / 5f) * 5f)
        out.add(
            ChartBlock(
                "FPS & Temperature (°C)",
                String.format(Locale.US, "■ FPS AVG %.1f / MAX %.1f   ■ Temp AVG %.1f°C / MAX %.1f°C", s.avgFps, s.maxFps, avgBatT, s.maxTempC),
                listOf(
                    SeriesSpec("FPS", colWhite, bucket(samples.map { it.fps }, maxPts, false)),
                    SeriesSpec("Temp", colTempOrange, bucket(samples.map { it.batTempC }, maxPts, false), useRightAxis = true)
                ),
                0f to fpsCap, 20f to tempMax, 310f
            )
        )

        // 2. Frame Time (ms) — Vertical Blue Bars (matches app!)
        val spikes = samples.flatMap { it.frameTimeSpikes.ifEmpty { listOf(it.maxFrameTimeMs) } }
        val validSpikes = spikes.filter { it > 0.1f }
        val maxFt = validSpikes.maxOrNull() ?: 0f
        val avgFt = if (validSpikes.isEmpty()) 0f else validSpikes.average().toFloat()
        out.add(
            ChartBlock(
                "Frame Time (ms)", String.format(Locale.US, "AVG: %.2f ms   ·   MAX: %.2f ms", avgFt, maxFt),
                listOf(SeriesSpec("FT", colBarBlue, bucket(spikes, 180, true), asBars = true)),
                0f to maxOf(50f, maxFt.coerceAtMost(160f)), null, 285f
            )
        )

        // 3. CPU Usage (%) — Strict 0..100% with PEAK + AVG for all clusters
        val hasC2 = s.hasCluster2 || s.maxC2Mhz > 0
        val pC0Pct = samples.maxOf { it.cpuC0Pct }
        val pC1Pct = samples.maxOf { it.cpuC1Pct }
        val pC2Pct = samples.maxOf { it.cpuC2Pct }
        val aC0Pct = samples.map { it.cpuC0Pct }.average().toInt()
        val aC1Pct = samples.map { it.cpuC1Pct }.average().toInt()
        val aC2Pct = samples.map { it.cpuC2Pct }.average().toInt()
        val cpuPctLegend = if (hasC2) {
            "PEAK C0 $pC0Pct% C1 $pC1Pct% C2 $pC2Pct%  ·  AVG C0 $aC0Pct% C1 $aC1Pct% C2 $aC2Pct%"
        } else {
            "PEAK C0 $pC0Pct% C1 $pC1Pct%  ·  AVG C0 $aC0Pct% C1 $aC1Pct%"
        }
        out.add(
            ChartBlock(
                "CPU Usage (%)", cpuPctLegend,
                buildList {
                    add(SeriesSpec("C0", colPurple, bucket(samples.map { it.cpuC0Pct.toFloat() }, maxPts, false)))
                    add(SeriesSpec("C1", colCyan, bucket(samples.map { it.cpuC1Pct.toFloat() }, maxPts, false)))
                    if (hasC2) add(SeriesSpec("C2", colOrange, bucket(samples.map { it.cpuC2Pct.toFloat() }, maxPts, false)))
                },
                0f to 100f, null, 300f
            )
        )

        // 4. CPU Frequency (MHz) — Dynamic advertised chip max + all cluster PEAK & AVG clocks
        val peakC0 = s.maxC0Mhz
        val peakC1 = s.maxC1Mhz
        val peakC2 = s.maxC2Mhz
        val avgC0Mhz = samples.map { it.cpuC0Mhz }.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
        val avgC1Mhz = samples.map { it.cpuC1Mhz }.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
        val avgC2Mhz = samples.map { it.cpuC2Mhz }.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
        val peakCpu = maxOf(peakC0, peakC1, peakC2)
        val cpuCap = if (s.maxCpuMhz > 0) {
            maxOf(s.maxCpuMhz, peakCpu).toFloat()
        } else {
            maxOf(1000f, ceil(peakCpu / 200f) * 200f)
        }
        val clusterFreqsLabel = if (hasC2) {
            "PEAK $peakC0/$peakC1/$peakC2  ·  AVG $avgC0Mhz/$avgC1Mhz/$avgC2Mhz MHz"
        } else {
            "PEAK $peakC0/$peakC1  ·  AVG $avgC0Mhz/$avgC1Mhz MHz"
        }
        out.add(
            ChartBlock(
                "CPU Frequency (MHz)", clusterFreqsLabel,
                buildList {
                    add(SeriesSpec("C0 ($peakC0)", colPurple, bucket(samples.map { it.cpuC0Mhz.toFloat() }, maxPts, false)))
                    add(SeriesSpec("C1 ($peakC1)", colCyan, bucket(samples.map { it.cpuC1Mhz.toFloat() }, maxPts, false)))
                    if (hasC2) add(SeriesSpec("C2 ($peakC2)", colOrange, bucket(samples.map { it.cpuC2Mhz.toFloat() }, maxPts, false)))
                },
                0f to cpuCap, null, 300f
            )
        )

        // 5. GPU Frequency (MHz) & Usage (%) — Dynamic advertised chip max, strict 0..100% right axis
        val gFreqs = samples.map { it.gpuMhz }
        val gPcts = samples.map { it.gpuPct }
        val peakGpu = gFreqs.maxOrNull() ?: 0
        val avgGpu = gFreqs.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
        val peakLoad = gPcts.maxOrNull() ?: 0
        val avgLoad = if (gPcts.isEmpty()) 0 else gPcts.average().toInt()
        val gpuCap = if (s.maxGpuMhz > 0) {
            maxOf(s.maxGpuMhz, peakGpu).toFloat()
        } else {
            maxOf(500f, ceil(peakGpu / 100f) * 100f)
        }
        out.add(
            ChartBlock(
                "GPU Frequency (MHz) & Usage (%)",
                "■ Freq MAX $peakGpu / AVG $avgGpu MHz   ■ Load PEAK $peakLoad% / AVG $avgLoad%",
                listOf(
                    SeriesSpec("Freq", colLightBlue, bucket(gFreqs.map { it.toFloat() }, maxPts, false)),
                    SeriesSpec("Usage", colDeepBlue, bucket(gPcts.map { it.toFloat() }, maxPts, false), useRightAxis = true)
                ),
                0f to gpuCap, 0f to 100f, 300f
            )
        )

        // 6. DDR (MHz) — Dynamic advertised chip max or observed ceiling
        val dFreqs = samples.map { it.ddrMhz }
        val peakDdr = dFreqs.maxOrNull() ?: 0
        val avgDdr = if (dFreqs.isEmpty()) 0 else dFreqs.average().toInt()
        val ddrCap = if (s.maxDdrMhz > 0) {
            maxOf(s.maxDdrMhz, peakDdr).toFloat()
        } else {
            maxOf(1600f, ceil(peakDdr / 400f) * 400f)
        }
        out.add(
            ChartBlock(
                "DDR (MHz)", "■ DDR   MAX $peakDdr MHz · AVG $avgDdr MHz",
                listOf(SeriesSpec("DDR", colIceBlue, bucket(dFreqs.map { it.toFloat() }, maxPts, false))),
                0f to ddrCap, null, 275f
            )
        )

        // 7. Power (W) & Capacity (%) — Dual Axis
        val absP = samples.map { abs(it.powerW) }
        val maxP = absP.maxOrNull() ?: 0f
        val minP = absP.minOrNull() ?: 0f
        val avgP = if (absP.isEmpty()) 0f else absP.average().toFloat()
        out.add(
            ChartBlock(
                "Power (W) & Capacity (%)",
                String.format(Locale.US, "MAX: %.2fW   MIN: %.2fW   AVG: %.2fW", maxP, minP, avgP),
                listOf(
                    SeriesSpec("Power", colLightBlue, bucket(absP, maxPts, false)),
                    SeriesSpec("Cap", colDeepBlue, bucket(samples.map { it.batteryPct.toFloat() }, maxPts, false), useRightAxis = true)
                ),
                0f to maxOf(10f, ceil(maxP + 2f)), 0f to 100f, 300f
            )
        )

        // 8. CPU Temperature (°C)
        val ct = samples.map { it.cpuTempC }
        val maxCt = ct.maxOrNull() ?: 0f
        val minCt = ct.minOrNull() ?: 0f
        val avgCt = if (ct.isEmpty()) 0f else ct.average().toFloat()
        out.add(
            ChartBlock(
                "CPU Temperature (°C)",
                String.format(Locale.US, "MAX: %.1f°C   MIN: %.1f°C   AVG: %.1f°C", maxCt, minCt, avgCt),
                listOf(SeriesSpec("CPU", colIceBlue, bucket(ct, maxPts, false))),
                0f to maxOf(100f, ceil(maxCt + 10f)), null, 285f
            )
        )

        return out
    }

    private fun drawMiuixChartCard(c: Canvas, r: RectF, ch: ChartBlock, durationSec: Float) {
        drawMiuixCard(c, r)
        c.drawText(ch.title, r.left + 28f, r.top + 46f, textPaint(28f, colText, bold = true))

        val hasRight = ch.rightRange != null
        val pl = r.left + 84f
        val pr = r.right - if (hasRight) 74f else 28f
        val pt = r.top + 74f
        val pb = r.bottom - 76f
        val cw = (pr - pl).coerceAtLeast(10f)
        val chH = (pb - pt).coerceAtLeast(10f)

        val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colGrid
            strokeWidth = 1.6f
            pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
        }
        val axisP = textPaint(20f, colMuted)

        val (lMin, lMax) = ch.leftRange
        val (rMin, rMax) = ch.rightRange ?: (0f to 100f)
        for (i in 0..4) {
            val frac = i / 4f
            val gy = pb - chH * frac
            c.drawLine(pl, gy, pr, gy, gridP)
            axisP.textAlign = Paint.Align.RIGHT
            c.drawText(fmtTick(lMin + (lMax - lMin) * frac), pl - 10f, gy + 7f, axisP)
            if (hasRight) {
                axisP.textAlign = Paint.Align.LEFT
                c.drawText(fmtTick(rMin + (rMax - rMin) * frac), pr + 10f, gy + 7f, axisP)
            }
        }

        axisP.textAlign = Paint.Align.CENTER
        for (i in 0..4) {
            val frac = i / 4f
            val gx = pl + cw * frac
            val sec = (durationSec * frac).toInt()
            val lbl = if (sec >= 60) "${sec / 60}m${sec % 60}s" else "${sec}s"
            c.drawText(lbl, gx, pb + 26f, axisP)
        }

        for (sr in ch.series) {
            val vals = sr.values
            if (vals.isEmpty()) continue
            val minV = if (sr.useRightAxis && hasRight) rMin else lMin
            val maxV = if (sr.useRightAxis && hasRight) rMax else lMax
            val span = (maxV - minV).coerceAtLeast(0.001f)

            if (sr.asBars) {
                val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sr.color; style = Paint.Style.FILL }
                val step = cw / vals.size.coerceAtLeast(1)
                val bw = max(2.5f, step * 0.65f)
                for (i in vals.indices) {
                    val norm = ((vals[i] - minV) / span).coerceIn(0f, 1f)
                    val bx = pl + i * step
                    val topY = pb - chH * norm
                    c.drawRect(bx, topY, bx + bw, pb, bp)
                }
            } else {
                val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = sr.color
                    style = Paint.Style.STROKE
                    strokeWidth = 3.2f
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                val path = Path()
                val denom = (vals.size - 1).coerceAtLeast(1)
                for (i in vals.indices) {
                    val norm = ((vals[i] - minV) / span).coerceIn(0f, 1f)
                    val x = pl + (i / denom.toFloat()) * cw
                    val y = pb - chH * norm
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                c.drawPath(path, lp)
            }
        }

        c.drawText(ellipsize(ch.legend, textPaint(21f, colMuted), r.width() - 56f), r.left + 28f, r.bottom - 20f, textPaint(21f, colMuted))
    }

    private fun drawFooter(c: Canvas, totalH: Float) {
        val p = textPaint(22f, colMuted).apply { textAlign = Paint.Align.CENTER }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        c.drawText("PerfCat Benchmark Report  •  $stamp", canvasW / 2f, totalH - 36f, p)
    }

    private fun textPaint(sizePx: Float, color: Int, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = sizePx
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private fun ellipsize(text: String, p: Paint, maxW: Float): String {
        if (p.measureText(text) <= maxW) return text
        var t = text
        while (t.length > 1 && p.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }

    private fun bucket(values: List<Float>, buckets: Int, useMax: Boolean): List<Float> {
        if (values.size <= buckets) return values
        val out = ArrayList<Float>(buckets)
        val step = values.size.toDouble() / buckets
        for (b in 0 until buckets) {
            val from = (b * step).toInt()
            val to = max(from + 1, min(values.size, ((b + 1) * step).toInt()))
            var sum = 0f
            var mx = Float.NEGATIVE_INFINITY
            for (i in from until to) {
                sum += values[i]
                if (values[i] > mx) mx = values[i]
            }
            out.add(if (useMax) mx else sum / (to - from))
        }
        return out
    }

    private fun fmt1(v: Float) = String.format(Locale.US, "%.1f", v)

    private fun fmtTick(v: Float): String =
        if (abs(v) >= 100f || v % 1f == 0f) v.toInt().toString() else String.format(Locale.US, "%.1f", v)

    private fun savePng(bmp: Bitmap, s: RecordedSession, kind: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(s.startedAtMs))
        val safePkg = s.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val fileName = "PerfCat_${safePkg}_${stamp}_$kind.png"
        val staged = PerfCatStorage.prepareStagedFile(context, PerfCatStorage.SUB_PHOTOS, fileName)
        FileOutputStream(staged).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        val res = PerfCatStorage.publishStagedFile(context, PerfCatStorage.SUB_PHOTOS, fileName, staged, "image/png")
        lastExportPublicPath = res.publicPath
        return res.shareFile
    }
}
