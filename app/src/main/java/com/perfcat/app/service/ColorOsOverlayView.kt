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
 * Native ColorOS Game Booster / HyperBoost style floating telemetry pill:
 * - Plush, borderless smoky dark-charcoal capsule (W/H ~6.1, ~68% default opacity)
 * - Medium-weight geometric off-white labels (#DCE2EC) + regular-weight wide calm emerald digits (#38BD74)
 * - Balanced compact spacing with zero dead trailing gap on 2-digit values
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
        val minSample: String
    )

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val labelTypeface: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val valueTypeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    private val outerFeatherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(30, 18, 22, 29)
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(174, 22, 26, 33)
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = labelTypeface
        style = Paint.Style.FILL
        color = Color.parseColor("#DCE2EC")
        textScaleX = 1.04f
        letterSpacing = 0.02f
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = valueTypeface
        style = Paint.Style.FILL
        color = Color.parseColor("#38BD74")
        textScaleX = 1.06f
        letterSpacing = 0.01f
        fontFeatureSettings = "tnum"
    }

    private val featherRect = RectF()
    private val pillRect = RectF()
    private var snapshot: LiveTelemetry = LiveTelemetry()
    private var lastDesiredW: Int = 0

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
            lastDesiredW = 0
            requestLayout()
            invalidate()
        }

    private val textSizePx get() = 13.0f * scaledDensity * uiScale * textScale
    private val featherPx get() = 1.0f * density * uiScale
    private val padH get() = 21.5f * density * uiScale
    private val padV get() = 11.2f * density * uiScale
    private val labelValGap get() = 5.0f * density * uiScale
    private val itemGap get() = 15.5f * density * uiScale

    fun applyCustomization(prefs: PrefsStore) {
        uiScale = prefs.overlayScale
        textScale = prefs.overlayTextScale
        bgAlphaPct = prefs.overlayBgAlphaPct
        showFps = prefs.ovShowFps
        showGpu = prefs.ovShowGpu
        showCpu = prefs.ovShowCpu
        showBat = prefs.ovShowBat
        displayStyle = prefs.colorOsStyle

        // Native ColorOS smoky translucent charcoal (~68% opacity at default 88% slider, borderless)
        val alpha = when {
            bgAlphaPct == 0 -> 0
            bgAlphaPct <= 88 -> ((bgAlphaPct * 198) / 100).coerceIn(20, 176)
            else -> (176 + ((bgAlphaPct - 88) * 60) / 12).coerceIn(176, 236)
        }
        bgPaint.color = Color.argb(alpha, 22, 26, 33)
        outerFeatherPaint.color = Color.argb((alpha * 0.18f).roundToInt().coerceIn(0, 40), 14, 18, 24)

        if (alpha < 45) {
            labelPaint.setShadowLayer(2.4f * density, 0f, 1f * density, Color.argb(200, 0, 0, 0))
            valuePaint.setShadowLayer(2.4f * density, 0f, 1f * density, Color.argb(200, 0, 0, 0))
        } else {
            labelPaint.clearShadowLayer()
            valuePaint.clearShadowLayer()
        }

        lastDesiredW = 0
        requestLayout()
        invalidate()
    }

    fun updateTelemetry(s: LiveTelemetry) {
        snapshot = s
        val neededW = computeDesiredWidth(buildSlots())
        if (lastDesiredW != 0 && abs(neededW - lastDesiredW) > (2f * density)) {
            requestLayout()
        }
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
                add(MetricSlot("FPS", fpsText, "88"))
                add(MetricSlot("GPU", "${gpuPct}%", "88%"))
                add(MetricSlot("CPU", "${cpuPct}%", "88%"))
                add(MetricSlot("TEMP", tempText, "88°C"))
                if (showBat) add(MetricSlot("PWR", pwrText, "9.9W"))
            }
            2 -> listOf(
                MetricSlot("FPS", fpsText, "88"),
                MetricSlot("TEMP", tempText, "88°C")
            )
            else -> {
                val out = ArrayList<MetricSlot>(3)
                if (showFps) out.add(MetricSlot("FPS", fpsText, "88"))
                if (showGpu) out.add(MetricSlot("GPU", "${gpuPct}%", "88%"))
                if (showCpu) out.add(MetricSlot("CPU", "${cpuPct}%", "88%"))
                if (out.isEmpty()) {
                    out.add(MetricSlot("FPS", fpsText, "88"))
                    out.add(MetricSlot("GPU", "${gpuPct}%", "88%"))
                    out.add(MetricSlot("CPU", "${cpuPct}%", "88%"))
                }
                out
            }
        }
    }

    private fun slotWidth(slot: MetricSlot): Float {
        val lblW = labelPaint.measureText(slot.label)
        val valW = maxOf(valuePaint.measureText(slot.minSample), valuePaint.measureText(slot.value))
        return lblW + labelValGap + valW
    }

    private fun computeDesiredWidth(slots: List<MetricSlot>): Int {
        val ts = textSizePx
        labelPaint.textSize = ts
        valuePaint.textSize = ts
        var contentW = 0f
        for (i in slots.indices) {
            contentW += slotWidth(slots[i])
            if (i < slots.lastIndex) contentW += itemGap
        }
        return (padH * 2f + contentW + featherPx * 2f).roundToInt().coerceAtLeast((72f * density).toInt())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val slots = buildSlots()
        val w = computeDesiredWidth(slots)
        lastDesiredW = w
        val fm = labelPaint.fontMetrics
        val textH = fm.descent - fm.ascent
        val h = (padV * 2f + textH + featherPx * 2f).roundToInt().coerceAtLeast((30f * density).toInt())
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val ts = textSizePx
        labelPaint.textSize = ts
        valuePaint.textSize = ts

        val w = width.toFloat()
        val h = height.toFloat()
        val f = featherPx

        if (bgAlphaPct > 0) {
            if (Color.alpha(outerFeatherPaint.color) > 0) {
                featherRect.set(0f, 0f, w, h)
                canvas.drawRoundRect(featherRect, h / 2f, h / 2f, outerFeatherPaint)
            }
            pillRect.set(f, f, w - f, h - f)
            val innerRad = (h - 2f * f) / 2f
            canvas.drawRoundRect(pillRect, innerRad, innerRad, bgPaint)
        }

        val fm = labelPaint.fontMetrics
        val baselineY = h / 2f - (fm.ascent + fm.descent) / 2f
        val slots = buildSlots()

        var totalContentW = 0f
        for (i in slots.indices) {
            totalContentW += slotWidth(slots[i])
            if (i < slots.lastIndex) totalContentW += itemGap
        }
        var x = ((w - totalContentW) / 2f).coerceAtLeast(padH + f)
        for (i in slots.indices) {
            val slot = slots[i]
            val lblW = labelPaint.measureText(slot.label)
            val valSlotW = maxOf(valuePaint.measureText(slot.minSample), valuePaint.measureText(slot.value))

            canvas.drawText(slot.label, x, baselineY, labelPaint)
            canvas.drawText(slot.value, x + lblW + labelValGap, baselineY, valuePaint)

            x += lblW + labelValGap + valSlotW
            if (i < slots.lastIndex) x += itemGap
        }
    }
}
