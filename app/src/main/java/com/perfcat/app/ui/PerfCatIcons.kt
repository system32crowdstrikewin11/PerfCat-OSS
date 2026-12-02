package com.perfcat.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Dynamic Green / Yellow / Red load color mapping:
 *   0..49%  -> Green (#22C55E)
 *  50..79%  -> Yellow/Amber (#EAB308)
 *  80..100% -> Red (#EF4444)
 */
fun loadLevelColor(percent: Int): Color = when {
    percent >= 80 -> Color(0xFFEF4444)
    percent >= 50 -> Color(0xFFEAB308)
    else -> Color(0xFF22C55E)
}

fun tempLevelColor(tempC: Float): Color = when {
    tempC >= 42f -> Color(0xFFEF4444)
    tempC >= 36f -> Color(0xFFEAB308)
    else -> Color(0xFF22C55E)
}

enum class PcIcon {
    MENU, OVERVIEW, TUNER, POWER,
    BROOM, BATTERY, THERMO, CLOCK,
    CHIP, MEMORY, CHART, PROCESS,
    SNOWFLAKE, OVERLAY, SETTINGS, WRENCH,
    THREAD, MINI_BAR, FPS_PILL, SEARCH, ANDROID, POWER_BTN
}

@Composable
fun PerfCatIcon(
    icon: PcIcon,
    tint: Color,
    size: Dp = 18.dp,
    modifier: Modifier = Modifier
) {
    val iconPath = remember { Path() }
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.095f).coerceAtLeast(1.5f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (icon) {
            PcIcon.MENU -> {
                val cell = w * 0.34f
                val gap = w * 0.14f
                val o1 = w * 0.09f
                val o2 = o1 + cell + gap
                val r = CornerRadius(w * 0.08f)
                drawRoundRect(tint, Offset(o1, o1), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(o2, o1), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(o1, o2), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(o2, o2), Size(cell, cell), r, style = stroke)
            }
            PcIcon.OVERVIEW -> {
                val pad = w * 0.12f
                drawArc(
                    color = tint, startAngle = 140f, sweepAngle = 260f, useCenter = false,
                    topLeft = Offset(pad, pad), size = Size(w - pad * 2, h - pad * 2), style = stroke
                )
                drawLine(tint, Offset(w * 0.5f, h * 0.55f), Offset(w * 0.72f, h * 0.32f), sw, StrokeCap.Round)
                drawCircle(tint, w * 0.08f, Offset(w * 0.5f, h * 0.55f))
            }
            PcIcon.TUNER -> {
                val y1 = h * 0.28f; val y2 = h * 0.52f; val y3 = h * 0.76f
                drawLine(tint, Offset(w * 0.14f, y1), Offset(w * 0.86f, y1), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.14f, y2), Offset(w * 0.86f, y2), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.14f, y3), Offset(w * 0.86f, y3), sw, StrokeCap.Round)
                drawCircle(tint, w * 0.09f, Offset(w * 0.34f, y1))
                drawCircle(tint, w * 0.09f, Offset(w * 0.68f, y2))
                drawCircle(tint, w * 0.09f, Offset(w * 0.42f, y3))
            }
            PcIcon.POWER -> {
                iconPath.reset()
                iconPath.moveTo(w * 0.56f, h * 0.08f)
                iconPath.lineTo(w * 0.22f, h * 0.54f)
                iconPath.lineTo(w * 0.48f, h * 0.54f)
                iconPath.lineTo(w * 0.40f, h * 0.92f)
                iconPath.lineTo(w * 0.78f, h * 0.44f)
                iconPath.lineTo(w * 0.52f, h * 0.44f)
                iconPath.close()
                drawPath(iconPath, tint, style = stroke)
            }
            PcIcon.BROOM -> {
                drawLine(tint, Offset(w * 0.78f, h * 0.14f), Offset(w * 0.46f, h * 0.46f), sw, StrokeCap.Round)
                iconPath.reset()
                iconPath.moveTo(w * 0.34f, h * 0.42f)
                iconPath.lineTo(w * 0.58f, h * 0.66f)
                iconPath.lineTo(w * 0.30f, h * 0.88f)
                iconPath.lineTo(w * 0.12f, h * 0.70f)
                iconPath.close()
                drawPath(iconPath, tint, style = stroke)
                drawLine(tint, Offset(w * 0.28f, h * 0.66f), Offset(w * 0.18f, h * 0.76f), sw * 0.8f, StrokeCap.Round)
            }
            PcIcon.BATTERY -> {
                val r = CornerRadius(w * 0.10f)
                drawRoundRect(tint, Offset(w * 0.12f, h * 0.26f), Size(w * 0.68f, h * 0.48f), r, style = stroke)
                drawLine(tint, Offset(w * 0.88f, h * 0.40f), Offset(w * 0.88f, h * 0.60f), sw * 1.2f, StrokeCap.Round)
                drawRoundRect(tint, Offset(w * 0.22f, h * 0.37f), Size(w * 0.36f, h * 0.26f), CornerRadius(w * 0.04f))
            }
            PcIcon.THERMO -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.16f), Offset(w * 0.50f, h * 0.64f), sw * 1.15f, StrokeCap.Round)
                drawCircle(tint, w * 0.17f, Offset(w * 0.50f, h * 0.74f), style = stroke)
                drawCircle(tint, w * 0.08f, Offset(w * 0.50f, h * 0.74f))
                drawLine(tint, Offset(w * 0.64f, h * 0.26f), Offset(w * 0.74f, h * 0.26f), sw * 0.8f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.64f, h * 0.42f), Offset(w * 0.74f, h * 0.42f), sw * 0.8f, StrokeCap.Round)
            }
            PcIcon.CLOCK -> {
                drawCircle(tint, w * 0.38f, Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawLine(tint, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.28f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.68f, h * 0.58f), sw, StrokeCap.Round)
            }
            PcIcon.CHIP -> {
                val p = w * 0.24f
                drawRoundRect(tint, Offset(p, p), Size(w - p * 2, h - p * 2), CornerRadius(w * 0.10f), style = stroke)
                drawRoundRect(tint, Offset(w * 0.38f, h * 0.38f), Size(w * 0.24f, h * 0.24f), CornerRadius(w * 0.04f))
                for (t in listOf(0.36f, 0.64f)) {
                    drawLine(tint, Offset(w * t, h * 0.10f), Offset(w * t, p), sw, StrokeCap.Round)
                    drawLine(tint, Offset(w * t, h - p), Offset(w * t, h * 0.90f), sw, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.10f, h * t), Offset(p, h * t), sw, StrokeCap.Round)
                    drawLine(tint, Offset(w - p, h * t), Offset(w * 0.90f, h * t), sw, StrokeCap.Round)
                }
            }
            PcIcon.MEMORY -> {
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.22f), Size(w * 0.72f, h * 0.56f), CornerRadius(w * 0.10f), style = stroke)
                drawLine(tint, Offset(w * 0.34f, h * 0.36f), Offset(w * 0.34f, h * 0.64f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.36f), Offset(w * 0.50f, h * 0.64f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.36f), Offset(w * 0.66f, h * 0.64f), sw, StrokeCap.Round)
            }
            PcIcon.CHART -> {
                iconPath.reset()
                iconPath.moveTo(w * 0.12f, h * 0.78f)
                iconPath.lineTo(w * 0.34f, h * 0.52f)
                iconPath.lineTo(w * 0.54f, h * 0.64f)
                iconPath.lineTo(w * 0.86f, h * 0.24f)
                drawPath(iconPath, tint, style = stroke)
                drawLine(tint, Offset(w * 0.12f, h * 0.84f), Offset(w * 0.88f, h * 0.84f), sw * 0.85f, StrokeCap.Round)
            }
            PcIcon.PROCESS -> {
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.52f), Size(w * 0.16f, h * 0.34f), CornerRadius(w * 0.04f))
                drawRoundRect(tint, Offset(w * 0.42f, h * 0.20f), Size(w * 0.16f, h * 0.66f), CornerRadius(w * 0.04f))
                drawRoundRect(tint, Offset(w * 0.68f, h * 0.38f), Size(w * 0.16f, h * 0.48f), CornerRadius(w * 0.04f))
            }
            PcIcon.SNOWFLAKE -> {
                val cx = w * 0.5f; val cy = h * 0.5f
                drawLine(tint, Offset(cx, h * 0.12f), Offset(cx, h * 0.88f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.12f, cy), Offset(w * 0.88f, cy), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.23f, h * 0.23f), Offset(w * 0.77f, h * 0.77f), sw * 0.85f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.77f, h * 0.23f), Offset(w * 0.23f, h * 0.77f), sw * 0.85f, StrokeCap.Round)
            }
            PcIcon.OVERLAY -> {
                val r = CornerRadius(w * 0.10f)
                drawRoundRect(tint, Offset(w * 0.12f, h * 0.16f), Size(w * 0.54f, h * 0.44f), r, style = stroke)
                drawRoundRect(tint, Offset(w * 0.34f, h * 0.40f), Size(w * 0.54f, h * 0.44f), r, style = stroke)
            }
            PcIcon.SETTINGS -> {
                drawCircle(tint, w * 0.16f, Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawCircle(tint, w * 0.34f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(w * 0.14f, w * 0.12f))))
            }
            PcIcon.WRENCH -> {
                drawLine(tint, Offset(w * 0.22f, h * 0.78f), Offset(w * 0.62f, h * 0.38f), sw * 1.2f, StrokeCap.Round)
                drawArc(
                    color = tint, startAngle = 140f, sweepAngle = 250f, useCenter = false,
                    topLeft = Offset(w * 0.48f, h * 0.12f), size = Size(w * 0.38f, h * 0.38f), style = stroke
                )
            }
            PcIcon.THREAD -> {
                drawCircle(tint, w * 0.09f, Offset(w * 0.22f, h * 0.50f))
                drawCircle(tint, w * 0.09f, Offset(w * 0.76f, h * 0.24f))
                drawCircle(tint, w * 0.09f, Offset(w * 0.76f, h * 0.76f))
                drawLine(tint, Offset(w * 0.26f, h * 0.46f), Offset(w * 0.72f, h * 0.26f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.26f, h * 0.54f), Offset(w * 0.72f, h * 0.74f), sw, StrokeCap.Round)
            }
            PcIcon.MINI_BAR -> {
                drawRoundRect(tint, Offset(w * 0.10f, h * 0.34f), Size(w * 0.80f, h * 0.32f), CornerRadius(w * 0.16f), style = stroke)
                drawLine(tint, Offset(w * 0.26f, h * 0.50f), Offset(w * 0.74f, h * 0.50f), sw, StrokeCap.Round)
            }
            PcIcon.FPS_PILL -> {
                drawRoundRect(tint, Offset(w * 0.12f, h * 0.26f), Size(w * 0.76f, h * 0.48f), CornerRadius(h * 0.24f), style = stroke)
                drawCircle(tint, w * 0.12f, Offset(w * 0.36f, h * 0.50f))
                drawLine(tint, Offset(w * 0.56f, h * 0.50f), Offset(w * 0.72f, h * 0.50f), sw, StrokeCap.Round)
            }
            PcIcon.SEARCH -> {
                drawCircle(tint, w * 0.28f, Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(tint, Offset(w * 0.65f, h * 0.65f), Offset(w * 0.86f, h * 0.86f), sw * 1.1f, StrokeCap.Round)
            }
            PcIcon.ANDROID -> {
                drawArc(tint, 180f, 180f, false, Offset(w * 0.18f, h * 0.30f), Size(w * 0.64f, h * 0.56f), style = stroke)
                drawLine(tint, Offset(w * 0.18f, h * 0.58f), Offset(w * 0.82f, h * 0.58f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.32f), Offset(w * 0.24f, h * 0.18f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.32f), Offset(w * 0.76f, h * 0.18f), sw, StrokeCap.Round)
                drawCircle(tint, w * 0.05f, Offset(w * 0.38f, h * 0.46f))
                drawCircle(tint, w * 0.05f, Offset(w * 0.62f, h * 0.46f))
            }
            PcIcon.POWER_BTN -> {
                val pad = w * 0.16f
                drawArc(
                    color = tint,
                    startAngle = -54f,
                    sweepAngle = 288f,
                    useCenter = false,
                    topLeft = Offset(pad, pad),
                    size = Size(w - pad * 2f, h - pad * 2f),
                    style = Stroke(width = sw * 1.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.11f),
                    end = Offset(w * 0.50f, h * 0.48f),
                    strokeWidth = sw * 1.15f,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
