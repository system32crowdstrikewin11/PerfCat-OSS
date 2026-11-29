package com.perfcat.app.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.perfcat.app.data.LiveTelemetry
import kotlin.math.abs

/**
 * Authentic MSI Afterburner / RivaTuner Statistics Server (RTSS) HUD overlay:
 * - Loads bundled squared geometric condensed font `assets/fonts/rtss_afterburner.ttf`.
 * - Default Style 0 = Opaque dark RTSS box (#DE10151C) matching classic Afterburner/MangoHud panels.
 * - Tap the overlay to cycle 3 styles:
 *     0 = Opaque Dark RTSS Box (default)
 *     1 = Opaque Dark RTSS Box + Live Frametime Graph
 *     2 = Transparent RTSS OSD (outlined text, no backdrop)
 */
class AfterburnerOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val rtssTypeface: Typeface = try {
        Typeface.createFromAsset(context.assets, "fonts/rtss_afterburner.ttf")
    } catch (_: Throwable) {
        Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = rtssTypeface
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#E6000000")
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = rtssTypeface
        style = Paint.Style.FILL
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E30E131A")
    }

    private val bgBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.6f * density
        color = Color.parseColor("#22FFFFFF")
    }

    private val graphBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#66000000")
    }

    private val graphGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.65f * density
        color = Color.parseColor("#38FFFFFF")
    }

    private val graphLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.45f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#FF7A00")
    }

    private val graphDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF7A00")
    }

    private val bgRect = RectF()
    private val graphRect = RectF()
    private val graphPath = Path()

    private val ftHistory = ArrayDeque<Float>(48)
    private var idleStreak = 0
    private var lastGoodFt = 0f
    private var snapshot: LiveTelemetry = LiveTelemetry()

    /** 0 = Opaque Dark Box (default), 1 = Opaque Dark Box + Frametime Graph, 2 = Transparent OSD */
    var displayStyle: Int = 0
        set(value) {
            field = value.coerceIn(0, 2)
            requestLayout()
            invalidate()
        }

    // Authentic MSI Afterburner / RTSS palette
    private val colGpu = Color.parseColor("#20D84A")
    private val colCpu = Color.parseColor("#229CFF")
    private val colSoc = Color.parseColor("#22E0EE")
    private val colBat = Color.parseColor("#FFB300")
    private val colRam = Color.parseColor("#229CFF")
    private val colDdr = Color.parseColor("#BD80FA")
    private val colFps = Color.parseColor("#EC8686")
    private val colVal = Color.parseColor("#FF7A00")
    private val colNa  = Color.parseColor("#A5ACB8")
    private val colRes = Color.parseColor("#FFA64D")

    private val mainTextPx = 11.4f * scaledDensity
    private val unitTextPx = 8.4f * scaledDensity
    private val smallTextPx = 8.6f * scaledDensity

    private val padH = 7.5f * density
    private val padV = 6.0f * density
    private val rowH = 14.8f * density
    private val rowCount = 7
    private val graphH = 26f * density
    private val graphGap = 4.5f * density

    // Cleanly spaced right-aligned RTSS columns
    private val col1Right = 88f * density
    private val col2Right = 136f * density
    private val col3Right = 198f * density
    private val totalWidthPx = (col3Right + padH).toInt()

    fun updateTelemetry(s: LiveTelemetry) {
        snapshot = s
        if (s.fps >= 0.1f) {
            idleStreak = 0
            val ft = if (s.maxFrameTimeMs > 0.5f) s.maxFrameTimeMs else (1000f / s.fps)
            lastGoodFt = ft.coerceIn(4f, 66.7f)
            ftHistory.addLast(lastGoodFt)
            while (ftHistory.size > 44) ftHistory.removeFirst()
        } else if (ftHistory.isNotEmpty()) {
            // A momentary 0 FPS sample (latency poll hiccup) must not tear the line apart:
            // hold the last good value for up to 2 ticks, only then break the line.
            idleStreak++
            ftHistory.addLast(if (idleStreak <= 2 && lastGoodFt > 0f) lastGoodFt else 0f)
            while (ftHistory.size > 44) ftHistory.removeFirst()
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val showGraph = displayStyle == 1
        val h = (padV * 2f + rowCount * rowH + if (showGraph) (graphGap + graphH) else 0f).toInt()
        setMeasuredDimension(totalWidthPx, h)
    }

    private fun drawOsdText(canvas: Canvas, text: String, x: Float, y: Float, color: Int, textSizePx: Float, align: Paint.Align) {
        if (displayStyle == 2) {
            // Transparent OSD mode: crisp black outline around letters
            strokePaint.textSize = textSizePx
            strokePaint.textAlign = align
            strokePaint.strokeWidth = (if (textSizePx >= mainTextPx * 0.9f) 2.2f else 1.6f) * density
            canvas.drawText(text, x, y, strokePaint)
        } else {
            // Opaque dark RTSS box mode: subtle 1px crisp dark shadow matching classic Afterburner panel
            fillPaint.textSize = textSizePx
            fillPaint.textAlign = align
            fillPaint.color = Color.parseColor("#B0000000")
            canvas.drawText(text, x + 0.8f * density, y + 0.8f * density, fillPaint)
        }

        fillPaint.textSize = textSizePx
        fillPaint.textAlign = align
        fillPaint.color = color
        canvas.drawText(text, x, y, fillPaint)
    }

    private fun drawValueWithUnit(canvas: Canvas, value: String, unit: String, rightX: Float, baselineY: Float, valColor: Int = colVal) {
        if (unit.isEmpty()) {
            drawOsdText(canvas, value, rightX, baselineY, valColor, mainTextPx, Paint.Align.RIGHT)
            return
        }
        fillPaint.textSize = unitTextPx
        val unitW = fillPaint.measureText(unit)
        val gap = 2.0f * density
        drawOsdText(canvas, unit, rightX, baselineY, valColor, unitTextPx, Paint.Align.RIGHT)
        drawOsdText(canvas, value, rightX - unitW - gap, baselineY, valColor, mainTextPx, Paint.Align.RIGHT)
    }

    private fun drawNa(canvas: Canvas, rightX: Float, baselineY: Float) {
        drawOsdText(canvas, "N/A", rightX, baselineY, colNa, mainTextPx * 0.94f, Paint.Align.RIGHT)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = snapshot
        val w = width.toFloat()
        val h = height.toFloat()

        // Default Styles 0 & 1: Opaque dark RTSS panel (matches reference 58436.png bottom box)
        if (displayStyle != 2) {
            bgRect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density)
            val rad = 4f * density
            canvas.drawRoundRect(bgRect, rad, rad, bgPaint)
            canvas.drawRoundRect(bgRect, rad, rad, bgBorderPaint)
        }

        val topCpuMhz = s.cores.maxOfOrNull { it.curFreqMhz } ?: 0
        val wattsAbs = if (s.bypass.bypassActive && s.bypass.cableDrawW > 0f) s.bypass.cableDrawW else abs(s.powerWatts)

        val xLabel = padH
        val xC1 = col1Right
        val xC2 = col2Right
        val xC3 = col3Right

        var rowIdx = 0
        fun nextBaseline(): Float {
            val y = padV + (rowIdx + 1) * rowH - 2.6f * density
            rowIdx++
            return y
        }

        // Row 1: GPU  |  temp °C  |  load %  |  clock MHz
        run {
            val y = nextBaseline()
            drawOsdText(canvas, "GPU", xLabel, y, colGpu, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.gpuC > 0.5f) drawValueWithUnit(canvas, "${s.thermals.gpuC.toInt()}", "°C", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.gpuFreqMhz > 0 || s.gpuLoadPercent > 0) drawValueWithUnit(canvas, "${s.gpuLoadPercent}", "%", xC2, y)
            else drawNa(canvas, xC2, y)
            if (s.gpuFreqMhz > 0) drawValueWithUnit(canvas, "${s.gpuFreqMhz}", "MHz", xC3, y)
            else drawNa(canvas, xC3, y)
        }

        // Row 2: CPU  |  temp °C  |  load %  |  top clock MHz
        run {
            val y = nextBaseline()
            drawOsdText(canvas, "CPU", xLabel, y, colCpu, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.cpuC > 0.5f) drawValueWithUnit(canvas, "${s.thermals.cpuC.toInt()}", "°C", xC1, y)
            else drawNa(canvas, xC1, y)
            drawValueWithUnit(canvas, "${s.cpuTotalPercent}", "%", xC2, y)
            if (topCpuMhz > 0) drawValueWithUnit(canvas, "$topCpuMhz", "MHz", xC3, y)
            else drawNa(canvas, xC3, y)
        }

        // Row 3: SOC  |  soc temp °C
        run {
            val y = nextBaseline()
            drawOsdText(canvas, "SOC", xLabel, y, colSoc, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.socC > 0.5f) drawValueWithUnit(canvas, String.format("%.1f", s.thermals.socC), "°C", xC1, y)
            else drawNa(canvas, xC1, y)
        }

        // Row 4: BAT  |  bat temp °C  |  level %  |  power W
        run {
            val y = nextBaseline()
            drawOsdText(canvas, "BAT", xLabel, y, colBat, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.batteryC > 0.5f) drawValueWithUnit(canvas, String.format("%.1f", s.thermals.batteryC), "°C", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.batteryPercent > 0) drawValueWithUnit(canvas, "${s.batteryPercent}", "%", xC2, y)
            else drawNa(canvas, xC2, y)
            if (wattsAbs > 0.05f) drawValueWithUnit(canvas, String.format("%.1f", wattsAbs), "W", xC3, y)
            else drawNa(canvas, xC3, y)
        }

        // Row 5: RAM  |  used MB  |  usage %
        run {
            val y = nextBaseline()
            drawOsdText(canvas, "RAM", xLabel, y, colRam, mainTextPx, Paint.Align.LEFT)
            if (s.ramUsedMb > 0L) drawValueWithUnit(canvas, "${s.ramUsedMb}", "MB", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.ramTotalMb > 0L) drawValueWithUnit(canvas, "${s.ramPercent}", "%", xC2, y)
        }

        // Row 6: DDR  |  ddr speed MHz  |  ddr temp °C (when exposed)
        run {
            val y = nextBaseline()
            drawOsdText(canvas, "DDR", xLabel, y, colDdr, mainTextPx, Paint.Align.LEFT)
            if (s.ddrFreqMhz > 0) drawValueWithUnit(canvas, "${s.ddrFreqMhz}", "MHz", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.thermals.ddrC > 0.5f) drawValueWithUnit(canvas, "${s.thermals.ddrC.toInt()}", "°C", xC2, y)
        }

        // Row 7: OGL / VK / FPS  |  FPS  |  frametime ms  |  render viewport WxH (or VULKAN / OPENGLES)
        run {
            val y = nextBaseline()
            val apiUpper = s.graphicsApi.uppercase()
            val isVulkan = apiUpper == "VK" || apiUpper == "VULKAN"
            val isOpenGl = apiUpper == "GL" || apiUpper == "GLES" || apiUpper == "OGL" || apiUpper == "OPENGL" || apiUpper == "OPENGLES" || apiUpper == "OPENGL ES"
            val apiLabel = when {
                isVulkan -> "VK"
                isOpenGl -> "OGL"
                else -> "FPS"
            }
            val apiColor = when {
                isVulkan -> Color.parseColor("#FF6D40") // Vibrant Vulkan orange-coral
                isOpenGl -> Color.parseColor("#4FC3F7") // Crisp OpenGL ES sky-blue
                else -> colFps
            }
            drawOsdText(canvas, apiLabel, xLabel, y, apiColor, mainTextPx, Paint.Align.LEFT)
            if (s.fps >= 0.1f) {
                val ftMs = if (s.maxFrameTimeMs >= 1f) s.maxFrameTimeMs else (1000f / s.fps)
                drawValueWithUnit(canvas, String.format("%.1f", s.fps), "FPS", xC1, y)
                val ftStr = if (ftMs >= 100f) "${ftMs.toInt()}" else String.format("%.1f", ftMs)
                drawValueWithUnit(canvas, ftStr, "ms", xC2, y)
                if (s.renderResolution.isNotBlank()) {
                    drawOsdText(canvas, s.renderResolution, xC3, y, colRes, smallTextPx, Paint.Align.RIGHT)
                } else if (isVulkan || isOpenGl) {
                    drawOsdText(canvas, if (isVulkan) "VULKAN" else "OPENGLES", xC3, y, apiColor, smallTextPx, Paint.Align.RIGHT)
                }
            } else {
                drawValueWithUnit(canvas, "0.0", "FPS", xC1, y, colNa)
                drawNa(canvas, xC2, y)
                if (isVulkan || isOpenGl) {
                    drawOsdText(canvas, if (isVulkan) "VULKAN" else "OPENGLES", xC3, y, apiColor, smallTextPx, Paint.Align.RIGHT)
                }
            }
        }

        // Optional RTSS Live Frametime Graph (Style 1)
        if (displayStyle == 1) {
            val gTop = padV + rowCount * rowH + graphGap
            val gBot = gTop + graphH
            val gLeft = padH
            val gRight = xC3
            graphRect.set(gLeft, gTop, gRight, gBot)
            canvas.drawRoundRect(graphRect, 3f * density, 3f * density, graphBgPaint)

            val y16 = gBot - (16.67f / 50f) * graphH
            val y33 = gBot - (33.33f / 50f) * graphH
            canvas.drawLine(gLeft, y16, gRight, y16, graphGridPaint)
            canvas.drawLine(gLeft, y33, gRight, y33, graphGridPaint)

            if (ftHistory.size >= 2) {
                graphPath.reset()
                val gw = (gRight - gLeft).coerceAtLeast(1f)
                val stepX = gw / 43f
                val startIdx = (44 - ftHistory.size).coerceAtLeast(0)
                var started = false
                var segLen = 0
                var lastX = 0f
                var lastY = 0f
                // A segment of exactly one point draws nothing with a Path, so render it as a dot
                fun flushLoneDot() {
                    if (started && segLen == 1) {
                        canvas.drawCircle(lastX, lastY, graphLinePaint.strokeWidth * 0.75f, graphDotPaint)
                    }
                }
                for (i in ftHistory.indices) {
                    val ft = ftHistory[i]
                    if (ft <= 0f) { flushLoneDot(); started = false; segLen = 0; continue }
                    val x = gLeft + (startIdx + i) * stepX
                    val y = gBot - (ft.coerceIn(0f, 50f) / 50f) * (graphH - 2f * density) - 1f * density
                    if (!started) {
                        graphPath.moveTo(x, y)
                        started = true
                        segLen = 1
                    } else {
                        graphPath.lineTo(x, y)
                        segLen++
                    }
                    lastX = x
                    lastY = y
                }
                flushLoneDot()
                canvas.drawPath(graphPath, graphLinePaint)
            }
        }
    }
}
