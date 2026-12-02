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
import com.perfcat.app.data.PrefsStore
import kotlin.math.abs

/**
 * Authentic MSI Afterburner / RivaTuner Statistics Server (RTSS) HUD overlay:
 * - Loads bundled squared geometric condensed font `assets/fonts/rtss_afterburner.ttf`.
 * - Supports live 0.1% Low FPS, proper `OpenGLES` / `Vulkan` / `D3D9` API labels,
 *   and real-time customization (scale, text size, background opacity, per-stat toggles).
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

    /** True mixed-case condensed font for `0.1% lows`, `OpenGLES`, `OpenGL`, `Vulkan` (rtss_afterburner.ttf forces all-caps). */
    private val mixedCaseTypeface: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)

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
        color = Color.argb(225, 14, 19, 26)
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

    // Customization state (synced from PrefsStore)
    private var uiScale = 1.0f
    private var textScale = 1.0f
    private var bgAlphaPct = 88
    private var showGpu = true
    private var showCpu = true
    private var showSoc = true
    private var showBat = true
    private var showRam = true
    private var showDdr = true
    private var showFps = true
    private var showLow01 = true
    private var showGraphPref = true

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
    private val colLow = Color.parseColor("#F472B6")
    private val colVal = Color.parseColor("#FF7A00")
    private val colNa  = Color.parseColor("#A5ACB8")
    private val colRes = Color.parseColor("#FFA64D")

    private val mainTextPx get() = 11.4f * scaledDensity * uiScale * textScale
    private val unitTextPx get() = 8.4f * scaledDensity * uiScale * textScale
    private val smallTextPx get() = 8.6f * scaledDensity * uiScale * textScale

    private val padH get() = 7.5f * density * uiScale
    private val padV get() = 6.0f * density * uiScale
    private val rowH get() = 14.8f * density * uiScale * maxOf(1.0f, textScale * 0.94f)
    private val graphH get() = 26f * density * uiScale
    private val graphGap get() = 4.5f * density * uiScale

    private val widthFactor get() = uiScale * maxOf(1.0f, textScale * 0.96f)
    private val col1Right get() = 92f * density * widthFactor
    private val col2Right get() = 142f * density * widthFactor
    private val col3Right get() = 206f * density * widthFactor
    private val totalWidthPx get() = (col3Right + padH).toInt()

    fun applyCustomization(prefs: PrefsStore) {
        uiScale = prefs.overlayScale
        textScale = prefs.overlayTextScale
        bgAlphaPct = prefs.overlayBgAlphaPct
        showGpu = prefs.ovShowGpu
        showCpu = prefs.ovShowCpu
        showSoc = prefs.ovShowSoc
        showBat = prefs.ovShowBat
        showRam = prefs.ovShowRam
        showDdr = prefs.ovShowDdr
        showFps = prefs.ovShowFps
        showLow01 = prefs.ovShowLow01
        showGraphPref = prefs.ovShowGraph
        val alpha = ((bgAlphaPct * 255) / 100).coerceIn(0, 255)
        bgPaint.color = Color.argb(alpha, 14, 19, 26)
        bgBorderPaint.color = Color.argb((alpha / 6).coerceIn(0, 48), 255, 255, 255)
        graphLinePaint.strokeWidth = 1.45f * density * uiScale
        requestLayout()
        invalidate()
    }

    private fun activeRowCount(): Int {
        var c = 0
        if (showGpu) c++
        if (showCpu) c++
        if (showSoc) c++
        if (showBat) c++
        if (showRam) c++
        if (showDdr) c++
        if (showFps) c++
        if (showFps && showLow01) c++
        return c.coerceAtLeast(1)
    }

    private fun shouldDrawGraph(): Boolean = displayStyle == 1 && showGraphPref

    fun updateTelemetry(s: LiveTelemetry) {
        snapshot = s
        if (s.fps >= 0.1f) {
            idleStreak = 0
            val ft = if (s.maxFrameTimeMs > 0.5f) s.maxFrameTimeMs else (1000f / s.fps)
            lastGoodFt = ft.coerceIn(4f, 66.7f)
            ftHistory.addLast(lastGoodFt)
            while (ftHistory.size > 44) ftHistory.removeFirst()
        } else if (ftHistory.isNotEmpty()) {
            idleStreak++
            ftHistory.addLast(if (idleStreak <= 2 && lastGoodFt > 0f) lastGoodFt else 0f)
            while (ftHistory.size > 44) ftHistory.removeFirst()
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rows = activeRowCount()
        val showGraph = shouldDrawGraph()
        val h = (padV * 2f + rows * rowH + if (showGraph) (graphGap + graphH) else 0f).toInt()
        setMeasuredDimension(totalWidthPx, h)
    }

    private fun drawOsdText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        color: Int,
        textSizePx: Float,
        align: Paint.Align,
        useMixedCase: Boolean = false
    ) {
        val tf = if (useMixedCase) mixedCaseTypeface else rtssTypeface
        strokePaint.typeface = tf
        fillPaint.typeface = tf
        if (displayStyle == 2 || bgAlphaPct < 15) {
            strokePaint.textSize = textSizePx
            strokePaint.textAlign = align
            strokePaint.strokeWidth = (if (textSizePx >= mainTextPx * 0.9f) 2.2f else 1.6f) * density * uiScale
            canvas.drawText(text, x, y, strokePaint)
        } else {
            fillPaint.textSize = textSizePx
            fillPaint.textAlign = align
            fillPaint.color = Color.parseColor("#B0000000")
            canvas.drawText(text, x + 0.8f * density * uiScale, y + 0.8f * density * uiScale, fillPaint)
        }

        fillPaint.textSize = textSizePx
        fillPaint.textAlign = align
        fillPaint.color = color
        canvas.drawText(text, x, y, fillPaint)
        if (useMixedCase) {
            strokePaint.typeface = rtssTypeface
            fillPaint.typeface = rtssTypeface
        }
    }

    private fun drawValueWithUnit(canvas: Canvas, value: String, unit: String, rightX: Float, baselineY: Float, valColor: Int = colVal) {
        if (unit.isEmpty()) {
            drawOsdText(canvas, value, rightX, baselineY, valColor, mainTextPx, Paint.Align.RIGHT)
            return
        }
        fillPaint.textSize = unitTextPx
        val unitW = fillPaint.measureText(unit)
        val gap = 2.0f * density * uiScale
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

        if (displayStyle != 2 && bgAlphaPct > 0) {
            bgRect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density)
            val rad = 4f * density * uiScale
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
            val y = padV + (rowIdx + 1) * rowH - 2.6f * density * uiScale
            rowIdx++
            return y
        }

        if (showGpu) {
            val y = nextBaseline()
            drawOsdText(canvas, "GPU", xLabel, y, colGpu, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.gpuC > 0.5f) drawValueWithUnit(canvas, "${s.thermals.gpuC.toInt()}", "°C", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.gpuFreqMhz > 0 || s.gpuLoadPercent > 0) drawValueWithUnit(canvas, "${s.gpuLoadPercent}", "%", xC2, y)
            else drawNa(canvas, xC2, y)
            if (s.gpuFreqMhz > 0) drawValueWithUnit(canvas, "${s.gpuFreqMhz}", "MHz", xC3, y)
            else drawNa(canvas, xC3, y)
        }

        if (showCpu) {
            val y = nextBaseline()
            drawOsdText(canvas, "CPU", xLabel, y, colCpu, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.cpuC > 0.5f) drawValueWithUnit(canvas, "${s.thermals.cpuC.toInt()}", "°C", xC1, y)
            else drawNa(canvas, xC1, y)
            drawValueWithUnit(canvas, "${s.cpuTotalPercent}", "%", xC2, y)
            if (topCpuMhz > 0) drawValueWithUnit(canvas, "$topCpuMhz", "MHz", xC3, y)
            else drawNa(canvas, xC3, y)
        }

        if (showSoc) {
            val y = nextBaseline()
            drawOsdText(canvas, "SOC", xLabel, y, colSoc, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.socC > 0.5f) drawValueWithUnit(canvas, String.format("%.1f", s.thermals.socC), "°C", xC1, y)
            else drawNa(canvas, xC1, y)
        }

        if (showBat) {
            val y = nextBaseline()
            drawOsdText(canvas, if (s.boomerModeActive) "PSU" else "BAT", xLabel, y, colBat, mainTextPx, Paint.Align.LEFT)
            if (s.thermals.batteryC > 0.5f) drawValueWithUnit(canvas, String.format("%.1f", s.thermals.batteryC), "°C", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.batteryPercent > 0) drawValueWithUnit(canvas, "${s.batteryPercent}", "%", xC2, y)
            else drawNa(canvas, xC2, y)
            if (wattsAbs > 0.05f) drawValueWithUnit(canvas, String.format("%.1f", wattsAbs), "W", xC3, y)
            else drawNa(canvas, xC3, y)
        }

        if (showRam) {
            val y = nextBaseline()
            drawOsdText(canvas, "RAM", xLabel, y, colRam, mainTextPx, Paint.Align.LEFT)
            if (s.ramUsedMb > 0L) drawValueWithUnit(canvas, "${s.ramUsedMb}", "MB", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.ramTotalMb > 0L) drawValueWithUnit(canvas, "${s.ramPercent}", "%", xC2, y)
        }

        if (showDdr) {
            val y = nextBaseline()
            drawOsdText(canvas, when (s.boomerPreset) { 1 -> "DDR4"; 2 -> "DDR2"; else -> "DDR" }, xLabel, y, colDdr, mainTextPx, Paint.Align.LEFT)
            if (s.ddrFreqMhz > 0) drawValueWithUnit(canvas, "${s.ddrFreqMhz}", "MHz", xC1, y)
            else drawNa(canvas, xC1, y)
            if (s.thermals.ddrC > 0.5f) drawValueWithUnit(canvas, "${s.thermals.ddrC.toInt()}", "°C", xC2, y)
        }

        if (showFps || rowIdx == 0) {
            val y = nextBaseline()
            val apiUpper = s.graphicsApi.uppercase()
            val isVulkan = apiUpper == "VK" || apiUpper == "VULKAN"
            val isDesktopOpenGl = apiUpper == "OPENGL"
            val isOpenGlEs = apiUpper == "GL" || apiUpper == "GLES" || apiUpper == "OGL" || apiUpper == "OPENGLES" || apiUpper == "OPENGL ES"
            val isAnyOpenGl = isDesktopOpenGl || isOpenGlEs
            val isD3d = apiUpper.startsWith("D3D") || apiUpper.startsWith("DIRECTX")
            val isD3d11 = apiUpper == "D3D11" || apiUpper.contains("11")
            val apiLabel = when {
                isD3d11 -> "D3D11"
                isD3d -> "D3D9"
                isVulkan -> "VK"
                isAnyOpenGl -> "OGL"
                else -> "FPS"
            }
            val apiFull = when {
                isD3d11 -> "DirectX 11"
                isD3d -> "DirectX 9"
                isVulkan -> "Vulkan"
                isDesktopOpenGl -> "OpenGL"
                isOpenGlEs -> "OpenGLES"
                else -> ""
            }
            val apiColor = when {
                isD3d -> Color.parseColor("#20E858")
                isVulkan -> Color.parseColor("#FF6D40")
                isAnyOpenGl -> Color.parseColor("#4FC3F7")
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
                } else if (apiFull.isNotEmpty()) {
                    drawOsdText(canvas, apiFull, xC3, y, apiColor, smallTextPx * 1.05f, Paint.Align.RIGHT, useMixedCase = true)
                }
            } else {
                drawValueWithUnit(canvas, "0.0", "FPS", xC1, y, colNa)
                drawNa(canvas, xC2, y)
                if (apiFull.isNotEmpty()) {
                    drawOsdText(canvas, apiFull, xC3, y, apiColor, smallTextPx * 1.05f, Paint.Align.RIGHT, useMixedCase = true)
                }
            }

            if (showLow01) {
                val yLow = nextBaseline()
                drawOsdText(canvas, "0.1%", xLabel, yLow, colLow, mainTextPx, Paint.Align.LEFT)
                if (s.fpsPointOneLow >= 0.1f) {
                    drawValueWithUnit(canvas, String.format("%.1f", s.fpsPointOneLow), "FPS", xC1, yLow)
                    drawOsdText(canvas, "0.1% lows", xC2, yLow, colNa, unitTextPx * 1.05f, Paint.Align.RIGHT, useMixedCase = true)
                    if (s.renderResolution.isNotBlank() && apiFull.isNotEmpty()) {
                        drawOsdText(canvas, apiFull, xC3, yLow, apiColor, smallTextPx * 1.05f, Paint.Align.RIGHT, useMixedCase = true)
                    }
                } else {
                    drawNa(canvas, xC1, yLow)
                    drawOsdText(canvas, "0.1% lows", xC2, yLow, colNa, unitTextPx * 1.05f, Paint.Align.RIGHT, useMixedCase = true)
                    if (s.renderResolution.isNotBlank() && apiFull.isNotEmpty()) {
                        drawOsdText(canvas, apiFull, xC3, yLow, apiColor, smallTextPx * 1.05f, Paint.Align.RIGHT, useMixedCase = true)
                    }
                }
            }
        }

        if (shouldDrawGraph()) {
            val gTop = padV + rowIdx * rowH + graphGap
            val gBot = gTop + graphH
            val gLeft = padH
            val gRight = xC3
            graphRect.set(gLeft, gTop, gRight, gBot)
            canvas.drawRoundRect(graphRect, 3f * density * uiScale, 3f * density * uiScale, graphBgPaint)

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
                fun flushLoneDot() {
                    if (started && segLen == 1) {
                        canvas.drawCircle(lastX, lastY, graphLinePaint.strokeWidth * 0.75f, graphDotPaint)
                    }
                }
                for (i in ftHistory.indices) {
                    val ft = ftHistory[i]
                    if (ft <= 0f) { flushLoneDot(); started = false; segLen = 0; continue }
                    val x = gLeft + (startIdx + i) * stepX
                    val y = gBot - (ft.coerceIn(0f, 50f) / 50f) * (graphH - 2f * density * uiScale) - 1f * density * uiScale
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
