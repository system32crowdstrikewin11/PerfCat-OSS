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
import kotlin.math.roundToInt

/**
 * Sleek ColorOS Game Booster / HyperBoost style floating telemetry pill:
 * - Fully rounded dark translucent capsule (slightly see-through obsidian black)
 * - Clean modern sans-serif labels (#ECEFF4) paired with signature ColorOS emerald green values (#26D07C)
 * - Tabular numerals + fixed-slot measurements for zero horizontal jitter
 * - Respects live Overlay Size, Text Size, Background Opacity, and per-stat visibility toggles
 * - Tap overlay to cycle 3 styles:
 *     0 = Classic ColorOS (FPS · GPU % · CPU %)
 *     1 = Extended ColorOS (FPS · GPU % · CPU % · Temp °C · Power W)
 *     2 = Compact ColorOS (FPS · Temp °C)
 */
class ColorOsOverlayView(context: Context) : View(context) {

    private data class MetricSlot(
        val label: String,
        val value: String,
        val sampleValue: String
    )

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val labelTypeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val valueTypeface: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(198, 14, 17, 22)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.65f * density
        color = Color.argb(28, 255, 255, 255)
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = labelTypeface
        style = Paint.Style.FILL
        color = Color.parseColor("#ECEFF4")
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = valueTypeface
        style = Paint.Style.FILL
        color = Color.parseColor("#26D07C")
        fontFeatureSettings = "tnum"
    }

    private val pillRect = RectF()
    private var snapshot: LiveTelemetry = LiveTelemetry()

    private var uiScale = 1.0f
    private var textScale = 1.0f
    private var bgAlphaPct = 88
    private var showFps = true
    private var showGpu = true
    private var showCpu = true
    private var showBat = true

    /** 0 = Classic (FPS/GPU/CPU), 1 = Extended (+Temp/W), 2 = Compact (FPS/Temp) */
    var displayStyle: Int = 0
        set(value) {
            field = value.coerceIn(0, 2)
            requestLayout()
            invalidate()
        }

    private val textSizePx get() = 12.6f * scaledDensity * uiScale * textScale
    private val padH get() = 16f * density * uiScale
    private val padV get() = 7.5f * density * uiScale
    private val labelValGap get() = 5.5f * density * uiScale
    private val itemGap get() = 17f * density * uiScale

    fun applyCustomization(prefs: PrefsStore) {
        uiScale = prefs.overlayScale
        textScale = prefs.overlayTextScale
        bgAlphaPct = prefs.overlayBgAlphaPct
        showFps = prefs.ovShowFps
        showGpu = prefs.ovShowGpu
        showCpu = prefs.ovShowCpu
        showBat = prefs.ovShowBat
        displayStyle = prefs.colorOsStyle

        // Slightly see-through obsidian black (~78% opacity at default 88% slider)
        val alpha = if (bgAlphaPct == 0) 0 else ((bgAlphaPct * 225) / 100).coerceIn(20, 240)
        bgPaint.color = Color.argb(alpha, 14, 17, 22)
        borderPaint.color = Color.argb((alpha / 7).coerceIn(0, 34), 255, 255, 255)
        borderPaint.strokeWidth = 0.65f * density * uiScale

        if (alpha < 50) {
            labelPaint.setShadowLayer(2.5f * density, 0f, 1f * density, Color.argb(210, 0, 0, 0))
            valuePaint.setShadowLayer(2.5f * density, 0f, 1f * density, Color.argb(210, 0, 0, 0))
        } else {
            labelPaint.clearShadowLayer()
            valuePaint.clearShadowLayer()
        }

        requestLayout()
        invalidate()
    }

    fun updateTelemetry(s: LiveTelemetry) {
        snapshot = s
        invalidate()
    }

    fun styleLabel(): String = when (displayStyle) {
        1 -> "Extended (FPS · GPU · CPU · Temp · W)"
        2 -> "Compact (FPS · Temp)"
        else -> "Classic (FPS · GPU · CPU)"
    }

    private fun buildSlots(): List<MetricSlot> {
        val s = snapshot
        val fpsText = if (s.fps >= 0.5f) s.fps.roundToInt().toString() else "0"
        val gpuPct = s.gpuLoadPercent.coerceIn(0, 100)
        val cpuPct = s.cpuTotalPercent.coerceIn(0, 100)
        val tempC = when {
            s.thermals.batteryC > 1f -> s.thermals.batteryC
            s.thermals.socC > 1f -> s.thermals.socC
            s.thermals.cpuC > 1f -> s.thermals.cpuC
            else -> 0f
        }
        val tempText = if (tempC > 1f) "${tempC.roundToInt()}°C" else "--°C"
        val rawW = if (s.bypass.bypassActive && s.bypass.cableDrawW > 0.1f) s.bypass.cableDrawW else abs(s.powerWatts)
        val pwrText = String.format(java.util.Locale.US, "%.1fW", rawW)

        return when (displayStyle) {
            1 -> buildList {
                add(MetricSlot("FPS", fpsText, "120"))
                add(MetricSlot("GPU", "${gpuPct}%", "100%"))
                add(MetricSlot("CPU", "${cpuPct}%", "100%"))
                add(MetricSlot("TEMP", tempText, "99°C"))
                if (showBat) add(MetricSlot("PWR", pwrText, "19.9W"))
            }
            2 -> listOf(
                MetricSlot("FPS", fpsText, "120"),
                MetricSlot("TEMP", tempText, "99°C")
            )
            else -> {
                val out = ArrayList<MetricSlot>(3)
                if (showFps) out.add(MetricSlot("FPS", fpsText, "120"))
                if (showGpu) out.add(MetricSlot("GPU", "${gpuPct}%", "100%"))
                if (showCpu) out.add(MetricSlot("CPU", "${cpuPct}%", "100%"))
                if (out.isEmpty()) {
                    out.add(MetricSlot("FPS", fpsText, "120"))
                    out.add(MetricSlot("GPU", "${gpuPct}%", "100%"))
                    out.add(MetricSlot("CPU", "${cpuPct}%", "100%"))
                }
                out
            }
        }
    }

    private fun slotWidth(slot: MetricSlot): Float {
        val lblW = labelPaint.measureText(slot.label)
        val valW = maxOf(valuePaint.measureText(slot.sampleValue), valuePaint.measureText(slot.value))
        return lblW + labelValGap + valW
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val ts = textSizePx
        labelPaint.textSize = ts
        valuePaint.textSize = ts
        val slots = buildSlots()
        var contentW = 0f
        for (i in slots.indices) {
            contentW += slotWidth(slots[i])
            if (i < slots.lastIndex) contentW += itemGap
        }
        val fm = valuePaint.fontMetrics
        val textH = fm.descent - fm.ascent
        val w = (padH * 2f + contentW).roundToInt().coerceAtLeast((64f * density).toInt())
        val h = (padV * 2f + textH).roundToInt().coerceAtLeast((24f * density).toInt())
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val ts = textSizePx
        labelPaint.textSize = ts
        valuePaint.textSize = ts

        val w = width.toFloat()
        val h = height.toFloat()
        val radius = h / 2f

        if (bgAlphaPct > 0) {
            val inset = borderPaint.strokeWidth / 2f
            pillRect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(pillRect, radius, radius, bgPaint)
            if (Color.alpha(borderPaint.color) > 0) {
                canvas.drawRoundRect(pillRect, radius, radius, borderPaint)
            }
        }

        val fm = valuePaint.fontMetrics
        val baselineY = h / 2f - (fm.ascent + fm.descent) / 2f
        val slots = buildSlots()

        var x = padH
        for (i in slots.indices) {
            val slot = slots[i]
            val lblW = labelPaint.measureText(slot.label)
            val valSlotW = maxOf(valuePaint.measureText(slot.sampleValue), valuePaint.measureText(slot.value))

            canvas.drawText(slot.label, x, baselineY, labelPaint)
            canvas.drawText(slot.value, x + lblW + labelValGap, baselineY, valuePaint)

            x += lblW + labelValGap + valSlotW
            if (i < slots.lastIndex) x += itemGap
        }
    }
}
