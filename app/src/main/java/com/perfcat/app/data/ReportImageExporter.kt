package com.perfcat.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Renders a recorded session to PNG images:
 *  - [exportFullReport]  : the whole benchmark log (stats + FPS / frametime / CPU / GPU / temps / power charts)
 *  - [exportQuickSummary]: a compact "quick FPS summary" card for sharing
 *
 * Pure android.graphics (no Compose / no View), so it is safe to call from Dispatchers.IO.
 */
class ReportImageExporter(private val context: Context) {

    private class ChartSeries(val label: String, val color: Int, val values: List<Float>)

    private val colBg = Color.parseColor("#0E1116")
    private val colCard = Color.parseColor("#171B22")
    private val colGrid = Color.parseColor("#2A303A")
    private val colText = Color.parseColor("#F2F4F8")
    private val colMuted = Color.parseColor("#8A93A3")
    private val colOrange = Color.parseColor("#FF7A00")
    private val colCyan = Color.parseColor("#22E0EE")
    private val colGreen = Color.parseColor("#5BE37D")
    private val colPurple = Color.parseColor("#BD80FA")
    private val colRed = Color.parseColor("#EC8686")
    private val colAmber = Color.parseColor("#FFB300")
    private val colBlue = Color.parseColor("#229CFF")

    private val canvasW = 1080
    private val margin = 40f

    // ---------------------------------------------------------------- public API

    fun exportFullReport(s: RecordedSession): File {
        val chartH = 300f
        val gap = 24f
        val headerH = 290f
        val tileH = 150f
        val charts = buildCharts(s)
        val height = (headerH + 2 * tileH + gap * 2 + charts.size * (chartH + gap) + 110f).toInt()

        val bmp = Bitmap.createBitmap(canvasW, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(colBg)

        drawHeader(c, s, 0f)
        var y = headerH
        drawStatTiles(c, s, y, tileH, gap)
        y += 2 * tileH + gap * 2

        val dur = s.durationMs / 1000f
        for ((title, unit, series, minZero) in charts) {
            val r = RectF(margin, y, canvasW - margin, y + chartH)
            drawChart(c, r, title, unit, dur, series, minZero)
            y += chartH + gap
        }
        drawFooter(c, height.toFloat())
        return savePng(bmp, s, "report")
    }

    fun exportQuickSummary(s: RecordedSession): File {
        val gap = 24f
        val headerH = 210f
        val bigH = 330f
        val chartH = 300f
        val height = (headerH + bigH + gap + chartH + 130f).toInt()

        val bmp = Bitmap.createBitmap(canvasW, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(colBg)

        // Compact header: app + date/duration only
        val title = textPaint(54f, colText, bold = true)
        c.drawText(ellipsize(s.appLabel.ifBlank { s.packageName }, title, canvasW - 2 * margin), margin, 84f, title)
        val sub = textPaint(28f, colMuted)
        c.drawText(metaLine(s), margin, 130f, sub)
        val sub2 = textPaint(28f, colMuted)
        c.drawText(envLine(s), margin, 172f, sub2)

        // Big average FPS card (left) + 4 small tiles (right)
        val bigTop = headerH
        val bigRect = RectF(margin, bigTop, margin + 470f, bigTop + bigH)
        c.drawRoundRect(bigRect, 24f, 24f, cardPaint())
        c.drawText("AVG FPS", bigRect.left + 28f, bigRect.top + 54f, textPaint(28f, colMuted, bold = true))
        val big = textPaint(136f, colOrange, bold = true)
        c.drawText(String.format(Locale.US, "%.1f", s.avgFps), bigRect.left + 28f, bigRect.top + 210f, big)
        c.drawText("frames per second", bigRect.left + 28f, bigRect.top + 270f, textPaint(28f, colMuted))

        val tx = bigRect.right + gap
        val tw = (canvasW - margin - tx - gap) / 2f
        val th = (bigH - gap) / 2f
        drawTile(c, RectF(tx, bigTop, tx + tw, bigTop + th), "MIN", fmt1(s.minFps), "FPS", colRed)
        drawTile(c, RectF(tx + tw + gap, bigTop, tx + 2 * tw + gap, bigTop + th), "MAX", fmt1(s.maxFps), "FPS", colGreen)
        drawTile(c, RectF(tx, bigTop + th + gap, tx + tw, bigTop + 2 * th + gap), "5% LOW", fmt1(s.fivePercentLowFps), "FPS", colAmber)
        drawTile(c, RectF(tx + tw + gap, bigTop + th + gap, tx + 2 * tw + gap, bigTop + 2 * th + gap), "SMOOTH ≥45", fmt1(s.smoothnessGe45Pct), "%", colCyan)

        val chartTop = bigTop + bigH + gap
        val fps = s.samples.map { it.fps }
        drawChart(
            c, RectF(margin, chartTop, canvasW - margin, chartTop + chartH),
            "FPS over time", "fps", s.durationMs / 1000f,
            listOf(ChartSeries("FPS", colOrange, bucket(fps, 300, useMax = false))), true
        )
        drawFooter(c, height.toFloat())
        return savePng(bmp, s, "summary")
    }

    /**
     * Best effort copy into the public gallery (Pictures/PerfCat) on Android 10+.
     * Returns true when the image is now visible in the gallery.
     */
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

    // ---------------------------------------------------------------- content

    private data class ChartSpec(val title: String, val unit: String, val series: List<ChartSeries>, val minZero: Boolean)

    private fun buildCharts(s: RecordedSession): List<ChartSpec> {
        val n = 300
        val out = ArrayList<ChartSpec>()
        out.add(ChartSpec("FPS", "fps", listOf(ChartSeries("FPS", colOrange, bucket(s.samples.map { it.fps }, n, false))), true))
        out.add(ChartSpec("Frame time (peak per sample)", "ms", listOf(ChartSeries("Frame time", colCyan, bucket(s.samples.map { it.maxFrameTimeMs }, n, true))), true))
        out.add(
            ChartSpec(
                "CPU load", "%",
                listOf(
                    ChartSeries("Total", colText, bucket(s.samples.map { it.cpuTotalPct.toFloat() }, n, false)),
                    ChartSeries("C0", colGreen, bucket(s.samples.map { it.cpuC0Pct.toFloat() }, n, false)),
                    ChartSeries("C1", colAmber, bucket(s.samples.map { it.cpuC1Pct.toFloat() }, n, false)),
                    ChartSeries("C2", colRed, bucket(s.samples.map { it.cpuC2Pct.toFloat() }, n, false))
                ), true
            )
        )
        out.add(ChartSpec("GPU load", "%", listOf(ChartSeries("GPU", colPurple, bucket(s.samples.map { it.gpuPct.toFloat() }, n, false))), true))
        out.add(
            ChartSpec(
                "GPU / DDR clock", "MHz",
                listOf(
                    ChartSeries("GPU", colPurple, bucket(s.samples.map { it.gpuMhz.toFloat() }, n, false)),
                    ChartSeries("DDR", colBlue, bucket(s.samples.map { it.ddrMhz.toFloat() }, n, false))
                ), true
            )
        )
        out.add(
            ChartSpec(
                "Temperatures", "°C",
                listOf(
                    ChartSeries("CPU", colRed, bucket(s.samples.map { it.cpuTempC }, n, false)),
                    ChartSeries("Battery", colAmber, bucket(s.samples.map { it.batTempC }, n, false))
                ), false
            )
        )
        out.add(ChartSpec("Power draw", "W", listOf(ChartSeries("Power", colGreen, bucket(s.samples.map { abs(it.powerW) }, n, false))), true))
        return out
    }

    private fun drawHeader(c: Canvas, s: RecordedSession, top: Float) {
        val title = textPaint(58f, colText, bold = true)
        c.drawText(ellipsize(s.appLabel.ifBlank { s.packageName }, title, canvasW - 2 * margin), margin, top + 96f, title)
        c.drawText(ellipsize(s.packageName, textPaint(28f, colMuted), canvasW - 2 * margin), margin, top + 142f, textPaint(28f, colMuted))
        c.drawText(metaLine(s), margin, top + 200f, textPaint(30f, colText))
        c.drawText(envLine(s), margin, top + 246f, textPaint(30f, colMuted))
    }

    private fun drawStatTiles(c: Canvas, s: RecordedSession, top: Float, tileH: Float, gap: Float) {
        val cols = 4
        val tw = (canvasW - 2 * margin - gap * (cols - 1)) / cols
        val avgPower = s.avgPowerW
        val tiles = listOf(
            arrayOf("AVG FPS", fmt1(s.avgFps), "FPS", colOrange),
            arrayOf("MAX FPS", fmt1(s.maxFps), "FPS", colGreen),
            arrayOf("MIN FPS", fmt1(s.minFps), "FPS", colRed),
            arrayOf("5% LOW", fmt1(s.fivePercentLowFps), "FPS", colAmber),
            arrayOf("SMOOTH ≥45", fmt1(s.smoothnessGe45Pct), "%", colCyan),
            arrayOf("VARIANCE", fmt1(s.varianceFps), "", colText),
            arrayOf("MAX TEMP", fmt1(s.maxTempC), "°C", colRed),
            arrayOf("AVG POWER", String.format(Locale.US, "%.2f", abs(avgPower)), "W", colGreen)
        )
        for ((i, t) in tiles.withIndex()) {
            val row = i / cols
            val col = i % cols
            val l = margin + col * (tw + gap)
            val tp = top + row * (tileH + gap)
            drawTile(c, RectF(l, tp, l + tw, tp + tileH), t[0] as String, t[1] as String, t[2] as String, t[3] as Int)
        }
    }

    private fun drawTile(c: Canvas, r: RectF, label: String, value: String, unit: String, accent: Int) {
        c.drawRoundRect(r, 20f, 20f, cardPaint())
        c.drawText(label, r.left + 22f, r.top + 40f, textPaint(22f, colMuted, bold = true))
        val vp = textPaint(52f, accent, bold = true)
        c.drawText(value, r.left + 22f, r.bottom - 32f, vp)
        if (unit.isNotEmpty()) {
            val w = vp.measureText(value)
            c.drawText(unit, r.left + 22f + w + 8f, r.bottom - 32f, textPaint(24f, colMuted))
        }
    }

    private fun drawFooter(c: Canvas, totalH: Float) {
        val p = textPaint(24f, colMuted)
        p.textAlign = Paint.Align.CENTER
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        c.drawText("Generated by PerfCat • $stamp", canvasW / 2f, totalH - 44f, p)
    }

    // ---------------------------------------------------------------- chart

    private fun drawChart(
        c: Canvas,
        r: RectF,
        title: String,
        unit: String,
        durationSec: Float,
        series: List<ChartSeries>,
        minZero: Boolean
    ) {
        c.drawRoundRect(r, 24f, 24f, cardPaint())
        val heading = if (unit.isNotEmpty()) "$title ($unit)" else title
        c.drawText(heading, r.left + 28f, r.top + 48f, textPaint(30f, colText, bold = true))

        // legend (right aligned, only when more than one series)
        if (series.size > 1) {
            val lp = textPaint(24f, colMuted, bold = true)
            lp.textAlign = Paint.Align.RIGHT
            var lx = r.right - 28f
            for (sr in series.reversed()) {
                lp.color = sr.color
                c.drawText(sr.label, lx, r.top + 46f, lp)
                lx -= lp.measureText(sr.label) + 26f
            }
        }

        val pl = r.left + 100f
        val pr = r.right - 28f
        val pt = r.top + 80f
        val pb = r.bottom - 52f

        val all = series.flatMap { it.values }.filter { it.isFinite() }
        if (all.isEmpty()) {
            val p = textPaint(26f, colMuted)
            p.textAlign = Paint.Align.CENTER
            c.drawText("No data", (pl + pr) / 2f, (pt + pb) / 2f, p)
            return
        }

        val dMax = all.maxOrNull() ?: 1f
        val dMin = all.minOrNull() ?: 0f
        val yMin: Float
        val yMax: Float
        if (minZero) {
            yMin = 0f
            yMax = niceMax(dMax * 1.08f)
        } else {
            val lo = floor(dMin / 5f) * 5f - 5f
            val hi = ceil(dMax / 5f) * 5f + 5f
            yMin = max(0f, lo)
            yMax = max(yMin + 10f, hi)
        }
        val range = (yMax - yMin).coerceAtLeast(0.0001f)

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colGrid; strokeWidth = 2f }
        val yLabel = textPaint(22f, colMuted)
        yLabel.textAlign = Paint.Align.RIGHT
        for (i in 0..4) {
            val gy = pb - (pb - pt) * i / 4f
            c.drawLine(pl, gy, pr, gy, gridPaint)
            c.drawText(fmtAxis(yMin + range * i / 4f), pl - 12f, gy + 8f, yLabel)
        }

        val xLabel = textPaint(22f, colMuted)
        xLabel.textAlign = Paint.Align.CENTER
        for (i in 0..4) {
            val gx = pl + (pr - pl) * i / 4f
            c.drawText(fmtTime(durationSec * i / 4f), gx, r.bottom - 16f, xLabel)
        }

        for (sr in series) {
            val vals = sr.values
            if (vals.isEmpty()) continue
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3.5f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
                color = sr.color
            }
            val path = Path()
            val n = vals.size
            for (i in 0 until n) {
                val x = if (n == 1) (pl + pr) / 2f else pl + (pr - pl) * i / (n - 1f)
                val v = vals[i].coerceIn(yMin, yMax)
                val y = pb - (v - yMin) / range * (pb - pt)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (n == 1) {
                val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = sr.color }
                c.drawCircle((pl + pr) / 2f, pb - (vals[0].coerceIn(yMin, yMax) - yMin) / range * (pb - pt), 6f, dot)
            } else {
                c.drawPath(path, line)
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun cardPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colCard; style = Paint.Style.FILL }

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

    private fun metaLine(s: RecordedSession): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(s.startedAtMs))
        val secs = s.durationMs / 1000L
        val dur = if (secs >= 60) "${secs / 60}m ${secs % 60}s" else "${secs}s"
        return "$date  •  $dur  •  ${s.samples.size} samples"
    }

    private fun envLine(s: RecordedSession): String {
        val parts = ArrayList<String>()
        if (s.graphicsApi.isNotBlank()) parts.add(s.graphicsApi)
        if (s.renderResolution.isNotBlank()) parts.add(s.renderResolution)
        if (s.model.isNotBlank()) parts.add(s.model)
        if (s.platform.isNotBlank()) parts.add(s.platform)
        return parts.joinToString("  •  ")
    }

    /** Downsample to at most [buckets] points; peak-preserving for frame time, averaged otherwise. */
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

    private fun niceMax(v: Float): Float {
        if (v <= 0f) return 1f
        val exp = floor(log10(v.toDouble()))
        val base = 10.0.pow(exp)
        val f = v / base
        val nf = when {
            f <= 1.0 -> 1.0
            f <= 2.0 -> 2.0
            f <= 2.5 -> 2.5
            f <= 5.0 -> 5.0
            else -> 10.0
        }
        return (nf * base).toFloat()
    }

    private fun fmt1(v: Float) = String.format(Locale.US, "%.1f", v)

    private fun fmtAxis(v: Float): String =
        if (abs(v) >= 10f) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.1f", v)

    private fun fmtTime(sec: Float): String =
        if (sec >= 120f) String.format(Locale.US, "%.1fm", sec / 60f) else String.format(Locale.US, "%ds", sec.toInt())

    private fun savePng(bmp: Bitmap, s: RecordedSession, kind: String): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(s.startedAtMs))
        val safePkg = s.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val out = File(dir, "PerfCat_${safePkg}_${stamp}_$kind.png")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return out
    }
}
