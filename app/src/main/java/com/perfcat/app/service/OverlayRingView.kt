package com.perfcat.app.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

class OverlayRingView(context: Context) : View(context) {
    var progress: Float = 0f
        set(value) { field = value.coerceIn(0f, 100f); invalidate() }

    var ringColor: Int = Color.parseColor("#84CC16")
        set(value) { field = value; arcPaint.color = value; invalidate() }

    var centerText: String = ""
        set(value) { field = value; invalidate() }

    var strokeDp: Float = 5.5f
        set(value) {
            field = value
            val px = value * density
            trackPaint.strokeWidth = px
            arcPaint.strokeWidth = px
            invalidate()
        }

    var textSp: Float = 10f
        set(value) {
            field = value
            textPaint.textSize = value * scaledDensity
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#662A2C32")
        strokeWidth = 5.5f * density
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = ringColor
        strokeWidth = 5.5f * density
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = 10f * scaledDensity
        setShadowLayer(1.5f * density, 0f, 0.5f * density, Color.parseColor("#CC000000"))
    }

    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = arcPaint.strokeWidth * 0.65f
        val size = minOf(width, height).toFloat()
        val left = (width - size) / 2f + pad
        val top = (height - size) / 2f + pad
        rect.set(left, top, left + size - pad * 2f, top + size - pad * 2f)

        canvas.drawOval(rect, trackPaint)
        val sweep = (progress / 100f) * 360f
        if (sweep > 0.5f) canvas.drawArc(rect, -90f, sweep, false, arcPaint)
        if (centerText.isNotEmpty()) {
            val fm = textPaint.fontMetrics
            canvas.drawText(centerText, width / 2f, height / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
        }
    }
}
