package com.perfcat.app.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SubScreenHeader(
    title: String,
    onBack: () -> Unit,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                .clickable(onClick = onBack)
        ) {
            Text(text = "‹", fontSize = 24.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
        }
        Spacer(modifier = Modifier.width(12.dp))
        val compactHdr = LocalConfiguration.current.screenWidthDp < 370
        Text(
            text = title,
            fontSize = if (compactHdr) 17.sp else 19.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
fun PillButton(
    text: String,
    active: Boolean = false,
    accentColor: Color = MiuixTheme.colorScheme.primary,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val compact = LocalConfiguration.current.screenWidthDp < 380
    val bg = when {
        !enabled -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f)
        active -> accentColor
        else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.09f)
    }
    val fg = when {
        !enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        active -> Color.White
        else -> MiuixTheme.colorScheme.onSurface
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 7.dp else 12.dp, vertical = if (compact) 8.dp else 9.dp)
    ) {
        Text(
            text = text,
            fontSize = if (compact) 11.5.sp else 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun MiuixSwitchRow(
    title: String,
    summary: String = "",
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Box(modifier = Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) }) {
        BasicComponent(
            title = title,
            summary = summary.ifBlank { null },
            rightActions = { Switch(checked = checked, onCheckedChange = onCheckedChange) }
        )
    }
}

@Composable
fun MiuixValueRow(
    title: String,
    value: String,
    summary: String? = null,
    valueColor: Color = MiuixTheme.colorScheme.primary,
    onClick: (() -> Unit)? = null
) {
    val mod = if (onClick != null) Modifier.fillMaxWidth().clickable(onClick = onClick) else Modifier.fillMaxWidth()
    Box(modifier = mod) {
        BasicComponent(
            title = title,
            summary = summary,
            rightActions = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val maxValW = (LocalConfiguration.current.screenWidthDp * 0.40f).coerceIn(110f, 220f).dp
                    Text(
                        text = value,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = valueColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = maxValW)
                    )
                    if (onClick != null) Text(text = "›", fontSize = 19.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        )
    }
}

@Composable
fun RingGauge(
    progress: Float,
    ringColor: Color,
    centerText: String,
    size: Dp = 74.dp,
    strokeWidth: Dp = 7.5.dp
) {
    val trackColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val textColor = MiuixTheme.colorScheme.onSurface
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) {
        Canvas(modifier = Modifier.size(size)) {
            val sw = strokeWidth.toPx()
            val inset = sw * 0.6f
            val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
            val topLeft = Offset(inset, inset)
            drawArc(trackColor, 0f, 360f, false, topLeft, arcSize, style = Stroke(width = sw, cap = StrokeCap.Round))
            val sweep = (progress.coerceIn(0f, 100f) / 100f) * 360f
            if (sweep > 0.5f) {
                drawArc(ringColor, -90f, sweep, false, topLeft, arcSize, style = Stroke(width = sw, cap = StrokeCap.Round))
            }
        }
        Text(text = centerText, fontSize = (size.value * 0.155f).coerceIn(9.5f, 12.5f).sp, fontWeight = FontWeight.SemiBold, color = textColor, maxLines = 1, softWrap = false)
    }
}

@Composable
fun LinearMeterBar(progress: Float, color: Color, modifier: Modifier = Modifier) {
    val track = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    Canvas(modifier = modifier.height(6.dp)) {
        val r = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = track, size = size, cornerRadius = r)
        val frac = (progress / 100f).coerceIn(0f, 1f)
        if (frac > 0.01f) drawRoundRect(color = color, size = Size(size.width * frac, size.height), cornerRadius = r)
    }
}

@Composable
fun CoreBarChart(
    samples: List<Int>,
    maxBars: Int,
    modifier: Modifier = Modifier
) {
    val emptyColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.09f)
    Canvas(modifier = modifier) {
        val count = maxBars.coerceAtLeast(1)
        val gap = 2.dp.toPx()
        val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val startIdx = (count - samples.size).coerceAtLeast(0)
        val minH = 2.dp.toPx()
        for (i in 0 until count) {
            val v = if (i >= startIdx) samples[i - startIdx].coerceIn(0, 100) else 0
            val barH = maxOf(minH, (v / 100f) * size.height)
            val x = i * (barW + gap)
            val c = if (v == 0) emptyColor else loadLevelColor(v)
            drawRoundRect(
                color = c,
                topLeft = Offset(x, size.height - barH),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            )
        }
    }
}

data class ChartSeries(
    val name: String,
    val values: List<Float>,
    val color: Color,
    val useRightAxis: Boolean = false,
    val asBars: Boolean = false
)

@Composable
fun TelemetryChart(
    series: List<ChartSeries>,
    leftRange: Pair<Float, Float>,
    rightRange: Pair<Float, Float>? = null,
    totalDurationMs: Long = 0L,
    highlightedIndex: Int? = null,
    interactive: Boolean = false,
    scrubFraction: Float? = null,
    onScrubFraction: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val gridColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val baseLabelColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val labelColorInt = baseLabelColor.toArgb()
    val dimLabelColorInt = baseLabelColor.copy(alpha = 0.28f).toArgb()
    val activeIdx = highlightedIndex?.takeIf { it in series.indices }
    val activeSeries = activeIdx?.let { series[it] }
    val textPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val reusablePath = remember { Path() }
    val latestOnScrub by rememberUpdatedState(onScrubFraction)
    val hasRightAxis = rightRange != null

    val gestureMod = if (interactive && onScrubFraction != null) {
        modifier
            .pointerInput(hasRightAxis) {
                detectTapGestures { offset ->
                    val padL = 34f * density
                    val padR = if (hasRightAxis) 34f * density else 10f * density
                    val chartW = (size.width - padL - padR).coerceAtLeast(10f)
                    val f = ((offset.x - padL) / chartW).coerceIn(0f, 1f)
                    latestOnScrub?.invoke(f)
                }
            }
            .pointerInput(hasRightAxis) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val padL = 34f * density
                        val padR = if (hasRightAxis) 34f * density else 10f * density
                        val chartW = (size.width - padL - padR).coerceAtLeast(10f)
                        val f = ((offset.x - padL) / chartW).coerceIn(0f, 1f)
                        latestOnScrub?.invoke(f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val padL = 34f * density
                        val padR = if (hasRightAxis) 34f * density else 10f * density
                        val chartW = (size.width - padL - padR).coerceAtLeast(10f)
                        val f = ((change.position.x - padL) / chartW).coerceIn(0f, 1f)
                        latestOnScrub?.invoke(f)
                    }
                )
            }
    } else {
        modifier
    }

    Canvas(modifier = gestureMod) {
        val density = this.density
        val padL = 34f * density
        val padR = if (rightRange != null) 34f * density else 10f * density
        val padT = 10f * density
        val padB = 20f * density
        val chartW = (size.width - padL - padR).coerceAtLeast(10f)
        val chartH = (size.height - padT - padB).coerceAtLeast(10f)

        val lMin = leftRange.first
        val lMax = leftRange.second.coerceAtLeast(lMin + 1f)
        val rMin = rightRange?.first ?: 0f
        val rMax = rightRange?.second?.coerceAtLeast(rMin + 1f) ?: 100f

        val dash = PathEffect.dashPathEffect(floatArrayOf(4f * density, 4f * density))
        textPaint.color = labelColorInt
        textPaint.textSize = 9.5f * density

        val leftAxisColor = when {
            activeSeries == null -> labelColorInt
            !activeSeries.useRightAxis || rightRange == null -> activeSeries.color.toArgb()
            else -> dimLabelColorInt
        }
        val rightAxisColor = when {
            activeSeries == null -> labelColorInt
            activeSeries.useRightAxis -> activeSeries.color.toArgb()
            else -> dimLabelColorInt
        }

        for (i in 0..4) {
            val frac = i / 4f
            val y = padT + chartH * (1f - frac)
            drawLine(gridColor, Offset(padL, y), Offset(padL + chartW, y), 1f * density, pathEffect = dash)
            drawIntoCanvas { canvas ->
                val lVal = lMin + (lMax - lMin) * frac
                textPaint.color = leftAxisColor
                textPaint.textAlign = Paint.Align.RIGHT
                canvas.nativeCanvas.drawText(formatTick(lVal), padL - 4f * density, y + 3f * density, textPaint)
                if (rightRange != null) {
                    val rVal = rMin + (rMax - rMin) * frac
                    textPaint.color = rightAxisColor
                    textPaint.textAlign = Paint.Align.LEFT
                    canvas.nativeCanvas.drawText(formatTick(rVal), padL + chartW + 4f * density, y + 3f * density, textPaint)
                }
            }
        }

        drawIntoCanvas { canvas ->
            textPaint.color = labelColorInt
            textPaint.textAlign = Paint.Align.CENTER
            for (i in 0..4) {
                val frac = i / 4f
                val x = padL + chartW * frac
                val sec = ((totalDurationMs / 1000f) * frac).toInt()
                val lbl = if (sec >= 60) "${sec / 60}m${sec % 60}s" else "${sec}s"
                canvas.nativeCanvas.drawText(lbl, x, size.height - 4f * density, textPaint)
            }
        }

        // Draw unhighlighted series first, then highlighted series on top for crisp visual focus
        val drawOrder = if (activeIdx != null) {
            series.indices.filter { it != activeIdx } + listOf(activeIdx)
        } else {
            series.indices.toList()
        }

        for (idx in drawOrder) {
            val s = series[idx]
            val vals = s.values
            if (vals.isEmpty()) continue
            val isHighlighted = activeIdx == idx
            val isDimmed = activeIdx != null && activeIdx != idx
            val drawColor = if (isDimmed) s.color.copy(alpha = 0.14f) else s.color
            val strokeW = when {
                isHighlighted -> 2.5f * density
                isDimmed -> 1.15f * density
                else -> 1.8f * density
            }

            val minV = if (s.useRightAxis && rightRange != null) rMin else lMin
            val maxV = if (s.useRightAxis && rightRange != null) rMax else lMax
            val span = (maxV - minV).coerceAtLeast(0.001f)

            if (s.asBars) {
                val step = chartW / vals.size.coerceAtLeast(1)
                val barW = maxOf(1.5f * density, step * 0.65f)
                for (i in vals.indices) {
                    val norm = ((vals[i] - minV) / span).coerceIn(0f, 1f)
                    val x = padL + i * step
                    val top = padT + chartH * (1f - norm)
                    drawRect(drawColor, Offset(x, top), Size(barW, padT + chartH - top))
                }
            } else {
                reusablePath.reset()
                val denom = (vals.size - 1).coerceAtLeast(1)
                for (i in vals.indices) {
                    val norm = ((vals[i] - minV) / span).coerceIn(0f, 1f)
                    val x = padL + (i / denom.toFloat()) * chartW
                    val y = padT + chartH * (1f - norm)
                    if (i == 0) reusablePath.moveTo(x, y) else reusablePath.lineTo(x, y)
                }
                drawPath(reusablePath, drawColor, style = Stroke(strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }

            // When a series is explicitly highlighted, show a subtle dashed average guide line
            if (isHighlighted) {
                val avgV = vals.average().toFloat()
                val avgNorm = ((avgV - minV) / span).coerceIn(0f, 1f)
                val avgY = padT + chartH * (1f - avgNorm)
                drawLine(
                    color = s.color.copy(alpha = 0.55f),
                    start = Offset(padL, avgY),
                    end = Offset(padL + chartW, avgY),
                    strokeWidth = 1.1f * density,
                    pathEffect = dash
                )
            }
        }

        // Synchronized interactive crosshair + glowing data points (matches PerfCat Web Analyzer)
        val sf = scrubFraction?.coerceIn(0f, 1f)
        if (sf != null) {
            val cx = padL + chartW * sf
            drawLine(
                color = Color(0xFF38BDF8).copy(alpha = 0.85f),
                start = Offset(cx, padT),
                end = Offset(cx, padT + chartH),
                strokeWidth = 1.3f * density
            )
            for (idx in drawOrder) {
                if (activeIdx != null && idx != activeIdx) continue
                val s = series[idx]
                val vals = s.values
                if (vals.isEmpty()) continue
                val dotAlpha = 1f
                val minV = if (s.useRightAxis && rightRange != null) rMin else lMin
                val maxV = if (s.useRightAxis && rightRange != null) rMax else lMax
                val span = (maxV - minV).coerceAtLeast(0.001f)
                val sampleIdx = if (s.asBars) {
                    (sf * vals.size).toInt().coerceIn(0, vals.lastIndex)
                } else {
                    (sf * (vals.size - 1)).roundToInt().coerceIn(0, vals.lastIndex)
                }
                val v = vals[sampleIdx]
                val norm = ((v - minV) / span).coerceIn(0f, 1f)
                val dotX = if (s.asBars) {
                    val step = chartW / vals.size.coerceAtLeast(1)
                    padL + sampleIdx * step + maxOf(1.5f * density, step * 0.65f) / 2f
                } else {
                    val denom = (vals.size - 1).coerceAtLeast(1)
                    padL + (sampleIdx / denom.toFloat()) * chartW
                }
                val dotY = padT + chartH * (1f - norm)
                drawCircle(color = s.color.copy(alpha = 0.28f * dotAlpha), radius = 6.5f * density, center = Offset(dotX, dotY))
                drawCircle(color = s.color.copy(alpha = dotAlpha), radius = 3.6f * density, center = Offset(dotX, dotY))
                drawCircle(color = Color.White.copy(alpha = 0.92f * dotAlpha), radius = 1.6f * density, center = Offset(dotX, dotY))
            }
            if (totalDurationMs > 0L) {
                val sec = ((totalDurationMs / 1000f) * sf).roundToInt()
                val tLbl = if (sec >= 60) "${sec / 60}m${sec % 60}s" else "${sec}s"
                val tagW = 36f * density
                val tagH = 14f * density
                val tagX = (cx - tagW / 2f).coerceIn(padL, padL + chartW - tagW)
                drawRoundRect(
                    color = Color(0xFF0A84FF).copy(alpha = 0.92f),
                    topLeft = Offset(tagX, padT),
                    size = Size(tagW, tagH),
                    cornerRadius = CornerRadius(4f * density, 4f * density)
                )
                drawIntoCanvas { canvas ->
                    textPaint.color = android.graphics.Color.WHITE
                    textPaint.textSize = 8.5f * density
                    textPaint.textAlign = Paint.Align.CENTER
                    canvas.nativeCanvas.drawText(tLbl, tagX + tagW / 2f, padT + tagH - 3.5f * density, textPaint)
                }
            }
        }
    }
}

private fun formatTick(v: Float): String = if (abs(v) >= 100f || v % 1f == 0f) v.toInt().toString() else String.format("%.1f", v)

@Composable
fun ThreadSparklineChart(
    values: List<Float>,
    lineColor: Color,
    yMax: Float = 100f,
    totalDurationMs: Long = 0L,
    modifier: Modifier = Modifier
) {
    val gridColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val labelColorInt = MiuixTheme.colorScheme.onSurfaceVariantSummary.toArgb()
    val axisPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val sparkPath = remember { Path() }
    Canvas(modifier = modifier) {
        val density = this.density
        val padL = 4f * density
        val padR = 4f * density
        val padT = 4f * density
        val padB = 14f * density
        val chartW = (size.width - padL - padR).coerceAtLeast(10f)
        val chartH = (size.height - padT - padB).coerceAtLeast(8f)
        val topMax = yMax.coerceAtLeast(5f)
        val dash = PathEffect.dashPathEffect(floatArrayOf(3f * density, 3f * density))

        for (i in 0..3) {
            val y = padT + chartH * (1f - i / 3f)
            drawLine(gridColor, Offset(padL, y), Offset(padL + chartW, y), 0.9f * density, pathEffect = dash)
        }

        drawIntoCanvas { canvas ->
            axisPaint.color = labelColorInt
            axisPaint.textSize = 8.5f * density
            val durSec = (totalDurationMs / 1000f).coerceAtLeast(1f)
            for (i in 0..5) {
                val frac = i / 5f
                val x = padL + chartW * frac
                axisPaint.textAlign = when (i) {
                    0 -> Paint.Align.LEFT
                    5 -> Paint.Align.RIGHT
                    else -> Paint.Align.CENTER
                }
                val sec = (durSec * frac).toInt()
                val lbl = when {
                    sec == 0 -> "0"
                    sec >= 60 -> "${sec / 60}m${sec % 60}s"
                    else -> "${sec}s"
                }
                canvas.nativeCanvas.drawText(lbl, x, size.height - 2f * density, axisPaint)
            }
        }

        if (values.isNotEmpty()) {
            sparkPath.reset()
            val denom = (values.size - 1).coerceAtLeast(1)
            for (i in values.indices) {
                val norm = (values[i] / topMax).coerceIn(0f, 1f)
                val x = padL + (i / denom.toFloat()) * chartW
                val y = padT + chartH * (1f - norm)
                if (i == 0) sparkPath.moveTo(x, y) else sparkPath.lineTo(x, y)
            }
            drawPath(sparkPath, lineColor, style = Stroke(width = 1.65f * density, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Clean radio-button list dialog (matches 58333.png style with crisp vector radio rings). */
@Composable
fun MiuixChoiceDialog(
    title: String,
    options: List<String>,
    selectedIndex: Int = -1,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit
) {
    val primary = MiuixTheme.colorScheme.primary
    val unselectedRing = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                Spacer(modifier = Modifier.height(10.dp))
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    itemsIndexed(options) { idx, label ->
                        val isSel = idx == selectedIndex
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) primary.copy(alpha = 0.14f) else Color.Transparent)
                                .clickable { onSelect(idx); onDismiss() }
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = label,
                                fontSize = 15.sp,
                                fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSel) primary else MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Canvas(modifier = Modifier.size(20.dp)) {
                                val r = size.minDimension / 2f - 2.dp.toPx()
                                val sw = 2.dp.toPx()
                                drawCircle(
                                    color = if (isSel) primary else unselectedRing,
                                    radius = r,
                                    style = Stroke(width = sw)
                                )
                                if (isSel) {
                                    drawCircle(color = primary, radius = r * 0.52f)
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                PillButton(text = "Cancel", modifier = Modifier.fillMaxWidth(), onClick = onDismiss)
            }
        }
    }
}

@Composable
fun MiuixTextInputDialog(
    title: String,
    initialValue: String,
    hint: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember(initialValue) { mutableStateOf(initialValue) }
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        .padding(horizontal = 12.dp, vertical = 11.dp)
                ) {
                    if (text.isEmpty() && hint.isNotEmpty()) {
                        Text(text = hint, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(text = "Cancel", modifier = Modifier.weight(1f), onClick = onDismiss)
                    PillButton(text = "Apply", active = true, modifier = Modifier.weight(1f)) {
                        onConfirm(text.trim())
                        onDismiss()
                    }
                }
            }
        }
    }
}
