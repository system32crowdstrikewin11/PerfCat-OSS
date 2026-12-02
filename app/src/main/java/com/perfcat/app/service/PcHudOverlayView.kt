package com.perfcat.app.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.perfcat.app.data.LiveTelemetry
import com.perfcat.app.data.PrefsStore
import kotlin.math.abs

/**
 * Mobile-adapted PC Vertical Stacked Overlay (inspired by classic desktop MangoHud / RTSS vertical panels):
 * - Section 1 (Green): GPU Vendor + Model + Load %, Temp, Clock, DDR/VRAM
 * - Section 2 (Red-Orange): SoC / CPU Vendor + Model + Load %, Temp, Power, Top Clock, RAM, Battery
 * - Section 3 (Bright Green): Graphics API (Vulkan / OpenGLES / D3D9), big FPS readout, 0.1% Low,
 *   Frametime ms, and bottom live bright-green frametime bar graph.
 * - Fully customizable via Overlay Settings (size, text scale, background transparency, stat toggles).
 */
class PcHudOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val hudTypeface: Typeface = try {
        Typeface.createFromAsset(context.assets, "fonts/rtss_afterburner.ttf")
    } catch (_: Throwable) {
        Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }

    private val mixedCaseTypeface: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = hudTypeface
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = hudTypeface
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#E0000000")
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(200, 10, 14, 19)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.7f * density
        color = Color.argb(38, 255, 255, 255)
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#22E858")
    }

    private val barBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
        color = Color.parseColor("#5522E858")
    }

    private val bgRect = RectF()
    private val ftHistory = ArrayDeque<Float>(48)
    private var snapshot: LiveTelemetry = LiveTelemetry()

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
    private var showGraph = true

    private val colGreen = Color.parseColor("#20E858")
    private val colRed = Color.parseColor("#FF4D2E")
    private val colVal = Color.parseColor("#FACC15")
    private val colWhite = Color.parseColor("#F8FAFC")
    private val colMuted = Color.parseColor("#9AA4B2")
    private val colBlue = Color.parseColor("#4FC3F7")
    private val colOrange = Color.parseColor("#FF6D40")

    private val subTextPx get() = 7.4f * scaledDensity * uiScale * textScale
    private val headerTextPx get() = 13.8f * scaledDensity * uiScale * textScale
    private val rowTextPx get() = 10.8f * scaledDensity * uiScale * textScale
    private val unitTextPx get() = 7.8f * scaledDensity * uiScale * textScale
    private val fpsBigPx get() = 14.5f * scaledDensity * uiScale * textScale

    private val padH get() = 8.0f * density * uiScale
    private val padV get() = 6.5f * density * uiScale
    private val subH get() = 10.0f * density * uiScale * maxOf(1.0f, textScale * 0.92f)
    private val hdrH get() = 16.5f * density * uiScale * maxOf(1.0f, textScale * 0.94f)
    private val rowH get() = 13.6f * density * uiScale * maxOf(1.0f, textScale * 0.94f)
    private val sectionGap get() = 6.5f * density * uiScale
    private val graphH get() = 24.0f * density * uiScale

    private val totalWidthPx get() = (146f * density * uiScale * maxOf(1.0f, textScale * 0.96f)).toInt()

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
        showGraph = prefs.ovShowGraph
        val alpha = ((bgAlphaPct * 255) / 100).coerceIn(0, 255)
        bgPaint.color = Color.argb(alpha, 10, 14, 19)
        borderPaint.color = Color.argb((alpha / 6).coerceIn(0, 44), 255, 255, 255)
        requestLayout()
        invalidate()
    }

    fun toggleGraph() {
        showGraph = !showGraph
        requestLayout()
        invalidate()
    }

    fun updateTelemetry(s: LiveTelemetry) {
        snapshot = s
        if (s.fps >= 0.1f) {
            val ft = if (s.maxFrameTimeMs >= 1f) s.maxFrameTimeMs else (1000f / s.fps)
            ftHistory.addLast(ft.coerceIn(4f, 66.7f))
            while (ftHistory.size > 38) ftHistory.removeFirst()
        } else if (ftHistory.isNotEmpty()) {
            ftHistory.addLast(0f)
            while (ftHistory.size > 38) ftHistory.removeFirst()
        }
        invalidate()
    }

    private fun computeTotalHeightPx(): Int {
        var h = padV * 2f
        var sections = 0
        if (showGpu) {
            sections++
            h += subH + hdrH + rowH * 2f // temp + clock
            if (showDdr) h += rowH       // DDR / VRAM
        }
        if (showCpu || showBat || showRam) {
            if (sections > 0) h += sectionGap
            sections++
            h += subH + hdrH
            if (showCpu) h += rowH * 2f  // temp + clock
            if (showBat) h += rowH * 2f  // power + bat
            if (showRam) h += rowH       // RAM
        }
        if (showFps || sections == 0) {
            if (sections > 0) h += sectionGap
            h += subH + hdrH + rowH // API sub + FPS hdr + frametime
            if (showLow01) h += rowH
            if (showGraph) h += 5f * density * uiScale + graphH
        }
        return h.toInt().coerceAtLeast(48)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(totalWidthPx, computeTotalHeightPx())
    }

    private fun drawTxt(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        color: Int,
        sizePx: Float,
        align: Paint.Align,
        useMixedCase: Boolean = false
    ) {
        val tf = if (useMixedCase) mixedCaseTypeface else hudTypeface
        strokePaint.typeface = tf
        fillPaint.typeface = tf
        if (bgAlphaPct < 18) {
            strokePaint.textSize = sizePx
            strokePaint.textAlign = align
            strokePaint.strokeWidth = 2.0f * density * uiScale
            canvas.drawText(text, x, y, strokePaint)
        } else {
            fillPaint.textSize = sizePx
            fillPaint.textAlign = align
            fillPaint.color = Color.parseColor("#B8000000")
            canvas.drawText(text, x + 0.8f * density * uiScale, y + 0.8f * density * uiScale, fillPaint)
        }
        fillPaint.textSize = sizePx
        fillPaint.textAlign = align
        fillPaint.color = color
        canvas.drawText(text, x, y, fillPaint)
        if (useMixedCase) {
            strokePaint.typeface = hudTypeface
            fillPaint.typeface = hudTypeface
        }
    }

    private fun drawRowVal(canvas: Canvas, value: String, unit: String, rightX: Float, y: Float, color: Int = colVal, valSize: Float = rowTextPx) {
        if (unit.isEmpty()) {
            drawTxt(canvas, value, rightX, y, color, valSize, Paint.Align.RIGHT)
            return
        }
        fillPaint.textSize = unitTextPx
        val uw = fillPaint.measureText(unit)
        val gap = 2.0f * density * uiScale
        drawTxt(canvas, unit, rightX, y, color, unitTextPx, Paint.Align.RIGHT)
        drawTxt(canvas, value, rightX - uw - gap, y, color, valSize, Paint.Align.RIGHT)
    }

    private fun splitGpuName(s: LiveTelemetry): Pair<String, String> {
        if (s.boomerPreset == 1) return "NVIDIA GEFORCE GTX" to "1050"
        if (s.boomerModeActive) return "NVIDIA GEFORCE" to "8800 GT"
        val r = s.gpuRenderer.trim()
        return when {
            r.contains("Mali", true) -> "ARM MALI" to r.substringAfter("Mali-", r.substringAfter("Mali", r)).trim().take(11)
            r.contains("Adreno", true) -> "QUALCOMM ADRENO" to r.substringAfter("Adreno", r).replace("(TM)", "").trim().take(11)
            r.contains("Xclipse", true) -> "SAMSUNG XCLIPSE" to r.substringAfter("Xclipse", r).trim().take(11)
            r.contains("PowerVR", true) -> "POWERVR" to r.substringAfter("PowerVR", r).trim().take(11)
            else -> "MOBILE GPU" to r.take(11).ifBlank { "GPU" }
        }
    }

    private fun splitSocName(s: LiveTelemetry): Pair<String, String> {
        if (s.boomerPreset == 1) return "INTEL CORE i5" to "6500"
        if (s.boomerModeActive) return "INTEL PENTIUM 4" to "3.4G HT"
        val raw = s.socName.substringBefore("(").trim()
        val up = raw.uppercase()
        return when {
            up.startsWith("MT") -> "MEDIATEK" to raw.take(11)
            up.startsWith("SM") || up.startsWith("SDM") || up.startsWith("QCM") -> "SNAPDRAGON" to raw.take(11)
            up.contains("EXYNOS") || up.startsWith("S5E") -> "SAMSUNG EXYNOS" to raw.replace("EXYNOS", "", true).trim().ifBlank { raw }.take(11)
            up.contains("TENSOR") -> "GOOGLE TENSOR" to raw.replace("TENSOR", "", true).trim().ifBlank { raw }.take(11)
            else -> "SYSTEM SOC" to raw.take(11).ifBlank { "CPU" }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = snapshot
        val w = width.toFloat()
        val h = height.toFloat()

        if (bgAlphaPct > 0) {
            bgRect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density)
            val rad = 5f * density * uiScale
            canvas.drawRoundRect(bgRect, rad, rad, bgPaint)
            canvas.drawRoundRect(bgRect, rad, rad, borderPaint)
        }

        val xL = padH
        val xR = w - padH
        var curY = padV
        var sections = 0

        fun stepY(delta: Float): Float {
            curY += delta
            return curY - 2.2f * density * uiScale
        }

        // ---- SECTION 1: GPU (Green Header + Gold Values) ----
        if (showGpu) {
            sections++
            val (gpuVendorLbl, gpuShort) = splitGpuName(s)
            drawTxt(canvas, gpuVendorLbl, xL, stepY(subH), colMuted, subTextPx, Paint.Align.LEFT)
            val yHdr = stepY(hdrH)
            drawTxt(canvas, gpuShort, xL, yHdr, colGreen, headerTextPx, Paint.Align.LEFT)
            if (s.gpuFreqMhz > 0 || s.gpuLoadPercent > 0) {
                drawRowVal(canvas, "${s.gpuLoadPercent}", "%", xR, yHdr, colVal, headerTextPx)
            } else {
                drawTxt(canvas, "N/A", xR, yHdr, colMuted, rowTextPx, Paint.Align.RIGHT)
            }

            val yTemp = stepY(rowH)
            drawTxt(canvas, "temp", xL, yTemp, colGreen, rowTextPx, Paint.Align.LEFT)
            if (s.thermals.gpuC > 0.5f) drawRowVal(canvas, "${s.thermals.gpuC.toInt()}", "°C", xR, yTemp)
            else drawTxt(canvas, "N/A", xR, yTemp, colMuted, rowTextPx, Paint.Align.RIGHT)

            val yClk = stepY(rowH)
            drawTxt(canvas, "clock", xL, yClk, colGreen, rowTextPx, Paint.Align.LEFT)
            if (s.gpuFreqMhz > 0) drawRowVal(canvas, "${s.gpuFreqMhz}", "MHz", xR, yClk)
            else drawTxt(canvas, "N/A", xR, yClk, colMuted, rowTextPx, Paint.Align.RIGHT)

            if (showDdr) {
                val yDdr = stepY(rowH)
                drawTxt(canvas, if (s.boomerModeActive) "VRAM" else "DDR", xL, yDdr, colGreen, rowTextPx, Paint.Align.LEFT)
                if (s.boomerModeActive) {
                    drawRowVal(canvas, "${s.simVramUsedMb.takeIf { it > 0 } ?: 482}", "MB", xR, yDdr)
                } else if (s.ddrFreqMhz > 0) {
                    drawRowVal(canvas, "${s.ddrFreqMhz}", "MHz", xR, yDdr)
                } else {
                    drawTxt(canvas, "N/A", xR, yDdr, colMuted, rowTextPx, Paint.Align.RIGHT)
                }
            }
        }

        // ---- SECTION 2: CPU / SoC / Power / RAM (Red-Orange Header + Gold Values) ----
        if (showCpu || showBat || showRam) {
            if (sections > 0) curY += sectionGap
            sections++
            val (socVendorLbl, socShort) = splitSocName(s)
            drawTxt(canvas, socVendorLbl, xL, stepY(subH), colMuted, subTextPx, Paint.Align.LEFT)
            val yHdr = stepY(hdrH)
            drawTxt(canvas, socShort, xL, yHdr, colRed, headerTextPx, Paint.Align.LEFT)
            drawRowVal(canvas, "${s.cpuTotalPercent}", "%", xR, yHdr, colVal, headerTextPx)

            if (showCpu) {
                val yTemp = stepY(rowH)
                drawTxt(canvas, "temp", xL, yTemp, colRed, rowTextPx, Paint.Align.LEFT)
                val cTemp = if (s.thermals.cpuC > 0.5f) s.thermals.cpuC else s.thermals.socC
                if (cTemp > 0.5f) drawRowVal(canvas, "${cTemp.toInt()}", "°C", xR, yTemp)
                else drawTxt(canvas, "N/A", xR, yTemp, colMuted, rowTextPx, Paint.Align.RIGHT)

                val yClk = stepY(rowH)
                val topMhz = s.cores.maxOfOrNull { it.curFreqMhz } ?: 0
                drawTxt(canvas, "clock", xL, yClk, colRed, rowTextPx, Paint.Align.LEFT)
                if (topMhz > 0) drawRowVal(canvas, "$topMhz", "MHz", xR, yClk)
                else drawTxt(canvas, "N/A", xR, yClk, colMuted, rowTextPx, Paint.Align.RIGHT)
            }

            if (showBat) {
                val wattsAbs = when {
                    s.boomerModeActive && s.simCpuPowerW > 0.5f -> s.simCpuPowerW
                    s.bypass.bypassActive && s.bypass.cableDrawW > 0f -> s.bypass.cableDrawW
                    else -> abs(s.powerWatts)
                }
                val yPwr = stepY(rowH)
                drawTxt(canvas, "power", xL, yPwr, colRed, rowTextPx, Paint.Align.LEFT)
                if (wattsAbs > 0.05f) drawRowVal(canvas, String.format("%.1f", wattsAbs), "W", xR, yPwr)
                else drawTxt(canvas, "N/A", xR, yPwr, colMuted, rowTextPx, Paint.Align.RIGHT)

                val yBat = stepY(rowH)
                drawTxt(canvas, if (s.boomerModeActive) "CASE" else "BAT", xL, yBat, colRed, rowTextPx, Paint.Align.LEFT)
                val batStr = if (s.thermals.batteryC > 0.5f) "${s.batteryPercent}% ${String.format("%.1f", s.thermals.batteryC)}" else "${s.batteryPercent}"
                val batUnit = if (s.thermals.batteryC > 0.5f) "°C" else "%"
                drawRowVal(canvas, batStr, batUnit, xR, yBat)
            }

            if (showRam) {
                val yRam = stepY(rowH)
                drawTxt(canvas, "RAM", xL, yRam, colRed, rowTextPx, Paint.Align.LEFT)
                if (s.ramUsedMb > 0L) drawRowVal(canvas, "${s.ramUsedMb}", "MB", xR, yRam)
                else drawTxt(canvas, "N/A", xR, yRam, colMuted, rowTextPx, Paint.Align.RIGHT)
            }
        }

        // ---- SECTION 3: API / FPS / 0.1% LOW / FRAMETIME / BAR GRAPH (Bright Green) ----
        if (showFps || sections == 0) {
            if (sections > 0) curY += sectionGap
            val apiUpper = s.graphicsApi.uppercase()
            val isD3d = apiUpper.startsWith("D3D") || apiUpper.startsWith("DIRECTX")
            val isVulkan = apiUpper == "VK" || apiUpper == "VULKAN"
            val isDesktopOpenGl = apiUpper == "OPENGL"
            val isOpenGlEs = apiUpper == "GL" || apiUpper == "GLES" || apiUpper == "OGL" || apiUpper == "OPENGLES" || apiUpper == "OPENGL ES"
            val isAnyOpenGl = isDesktopOpenGl || isOpenGlEs
            val isD3d11 = apiUpper == "D3D11" || apiUpper.contains("11")
            val apiText = when {
                isD3d11 -> "D3D11"
                isD3d -> "D3D9"
                isVulkan -> "Vulkan"
                isDesktopOpenGl -> "OpenGL"
                isOpenGlEs -> "OpenGLES"
                else -> "FPS"
            }
            val apiCol = when {
                isVulkan -> colOrange
                isAnyOpenGl -> colBlue
                else -> colMuted
            }
            val subRight = s.renderResolution
            val ySub = stepY(subH)
            drawTxt(canvas, apiText, xL, ySub, apiCol, subTextPx * 1.05f, Paint.Align.LEFT, useMixedCase = true)
            if (subRight.isNotBlank()) {
                drawTxt(canvas, subRight, xR, ySub, colMuted, subTextPx, Paint.Align.RIGHT)
            }

            val yFps = stepY(hdrH)
            drawTxt(canvas, "FPS", xL, yFps, colGreen, fpsBigPx, Paint.Align.LEFT)
            val fpsValStr = if (s.fps >= 0.1f) String.format("%.1f", s.fps) else "0.0"
            fillPaint.textSize = unitTextPx
            val fpsUnitW = fillPaint.measureText("FPS")
            drawTxt(canvas, "FPS", xR, yFps, colGreen, unitTextPx, Paint.Align.RIGHT)
            drawTxt(canvas, fpsValStr, xR - fpsUnitW - 2.5f * density * uiScale, yFps, colWhite, fpsBigPx, Paint.Align.RIGHT)

            if (showLow01) {
                val yLow = stepY(rowH)
                drawTxt(canvas, "0.1% lows", xL, yLow, colGreen, rowTextPx * 0.95f, Paint.Align.LEFT, useMixedCase = true)
                if (s.fpsPointOneLow >= 0.1f) drawRowVal(canvas, String.format("%.1f", s.fpsPointOneLow), "FPS", xR, yLow, colVal)
                else drawTxt(canvas, "N/A", xR, yLow, colMuted, rowTextPx, Paint.Align.RIGHT)
            }

            val yFt = stepY(rowH)
            drawTxt(canvas, "Frametime", xL, yFt, colGreen, rowTextPx * 0.92f, Paint.Align.LEFT)
            if (s.fps >= 0.1f) {
                val ftMs = if (s.maxFrameTimeMs >= 1f) s.maxFrameTimeMs else (1000f / s.fps)
                val ftStr = if (ftMs >= 100f) "${ftMs.toInt()}" else String.format("%.1f", ftMs)
                drawRowVal(canvas, ftStr, "ms", xR, yFt, colGreen)
            } else {
                drawTxt(canvas, "N/A", xR, yFt, colMuted, rowTextPx, Paint.Align.RIGHT)
            }

            if (showGraph) {
                val gTop = curY + 4f * density * uiScale
                val gBot = gTop + graphH
                canvas.drawLine(xL, gBot, xR, gBot, barBasePaint)
                if (ftHistory.isNotEmpty()) {
                    val gw = (xR - xL).coerceAtLeast(1f)
                    val slots = 38
                    val step = gw / slots
                    val bw = maxOf(1.2f * density * uiScale, step * 0.72f)
                    val startIdx = (slots - ftHistory.size).coerceAtLeast(0)
                    for (i in ftHistory.indices) {
                        val ft = ftHistory[i]
                        if (ft <= 0f) continue
                        val norm = (ft / 50f).coerceIn(0.06f, 1.0f)
                        val bx = xL + (startIdx + i) * step
                        val by = gBot - norm * (graphH - 1.5f * density * uiScale)
                        canvas.drawRect(bx, by, bx + bw, gBot, barPaint)
                    }
                }
            }
        }
    }
}
