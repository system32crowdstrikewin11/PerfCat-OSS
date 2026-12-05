package com.perfcat.app.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.view.View
import com.perfcat.app.data.LiveTelemetry
import com.perfcat.app.data.PrefsStore
import com.perfcat.app.data.ProcessStat
import com.perfcat.app.root.PrivilegeMode
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Floating Process Manager Overlay (styled after PerfCat's ProcessManager card):
 * - Top telemetry bar: live CPU %, GPU % · MHz, and RAM used/total + tappable mode badge.
 * - Process table: App Icon, App Name, package/process name, PID, RES (MB), and color-coded CPU %.
 * - Tap anywhere on the overlay to cycle modes:
 *     0 = APPS · CPU  (top apps by CPU %)
 *     1 = APPS · RAM  (top apps by RES MB)
 *     2 = ALL · CPU   (all processes by CPU %)
 *     3 = ALL · RAM   (all processes by RES MB)
 * - Scales cleanly with Overlay Size, Text Size, and Background Opacity customization.
 */
class ProcessManagerOverlayView(context: Context) : View(context) {

    private val appContext = context.applicationContext
    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(228, 17, 20, 26)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
        color = Color.argb(42, 255, 255, 255)
    }

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.6f * density
        color = Color.argb(26, 255, 255, 255)
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2838BDF8")
    }

    private val iconBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(28, 255, 255, 255)
    }

    private val barIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#94A3B8")
    }

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private val boldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val monoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val bgRect = RectF()
    private val pillRect = RectF()
    private val iconRect = RectF()
    private val srcRect = Rect()

    private var snapshot: LiveTelemetry = LiveTelemetry()
    private var visibleRows: List<ProcessStat> = emptyList()

    // Customization state synced from PrefsStore
    private var uiScale = 1.0f
    private var textScale = 1.0f
    private var bgAlphaPct = 88
    private var showCpu = true
    private var showGpu = true
    private var showRam = true

    /** 0 = Apps CPU, 1 = Apps RAM, 2 = All CPU, 3 = All RAM */
    var displayMode: Int = 0
        set(value) {
            field = value.coerceIn(0, 3)
            recomputeRows()
            requestLayout()
            invalidate()
        }

    private val colWhite = Color.parseColor("#F8FAFC")
    private val colMuted = Color.parseColor("#94A3B8")
    private val colDim = Color.parseColor("#CBD5E1")
    private val colCyan = Color.parseColor("#38BDF8")
    private val colGreen = Color.parseColor("#22C55E")
    private val colAmber = Color.parseColor("#F59E0B")
    private val colRed = Color.parseColor("#EF4444")

    private val maxRows = 5

    private val padH get() = 9.5f * density * uiScale
    private val padV get() = 8.0f * density * uiScale
    private val topStripH get() = 19.0f * density * uiScale * maxOf(1.0f, textScale * 0.94f)
    private val colHeaderH get() = 15.5f * density * uiScale * maxOf(1.0f, textScale * 0.94f)
    private val rowH get() = 34.5f * density * uiScale * maxOf(1.0f, textScale * 0.96f)
    private val iconSizePx get() = 23.0f * density * uiScale

    private val stripTxtPx get() = 8.8f * scaledDensity * uiScale * textScale
    private val colHdrTxtPx get() = 8.3f * scaledDensity * uiScale * textScale
    private val nameTxtPx get() = 10.2f * scaledDensity * uiScale * textScale
    private val pkgTxtPx get() = 8.0f * scaledDensity * uiScale * textScale
    private val metaTxtPx get() = 8.8f * scaledDensity * uiScale * textScale

    private val totalWidthPx get() = (246f * density * uiScale * maxOf(1.0f, textScale * 0.96f)).toInt()

    fun modeLabel(): String = when (displayMode) {
        1 -> "APPS · RAM"
        2 -> "ALL · CPU"
        3 -> "ALL · RAM"
        else -> "APPS · CPU"
    }

    fun applyCustomization(prefs: PrefsStore) {
        uiScale = prefs.overlayScale
        textScale = prefs.overlayTextScale
        bgAlphaPct = prefs.overlayBgAlphaPct
        showCpu = prefs.ovShowCpu
        showGpu = prefs.ovShowGpu
        showRam = prefs.ovShowRam
        displayMode = prefs.procOverlayMode
        val alpha = ((bgAlphaPct * 255) / 100).coerceIn(0, 255)
        bgPaint.color = Color.argb(alpha, 17, 20, 26)
        borderPaint.color = Color.argb((alpha / 5).coerceIn(0, 52), 255, 255, 255)
        dividerPaint.color = Color.argb((alpha / 8).coerceIn(0, 32), 255, 255, 255)
        requestLayout()
        invalidate()
    }

    fun updateTelemetry(s: LiveTelemetry) {
        val prevCount = visibleRows.size
        snapshot = s
        recomputeRows()
        if (visibleRows.size != prevCount) requestLayout()
        invalidate()
    }

    private fun recomputeRows() {
        val procs = snapshot.topProcesses
        if (procs.isEmpty()) {
            visibleRows = emptyList()
            return
        }
        val appsOnly = (displayMode == 0 || displayMode == 1)
        val byRam = (displayMode == 1 || displayMode == 3)

        val base = if (appsOnly) {
            procs.filter { it.isApp }.ifEmpty { procs }
        } else {
            procs
        }

        val sorted = if (byRam) {
            base.sortedWith(compareByDescending<ProcessStat> { it.rssMb }.thenByDescending { it.cpuPercent })
        } else {
            base.sortedWith(compareByDescending<ProcessStat> { it.cpuPercent }.thenByDescending { it.rssMb })
        }
        visibleRows = sorted.take(maxRows)

        for (p in visibleRows) {
            if (p.isApp && p.cmdline.isNotBlank()) {
                ensureAppMetaLoaded(p.cmdline)
            }
        }
    }

    private fun ensureAppMetaLoaded(pkg: String) {
        if (pkg.isBlank() || failedPkgs.contains(pkg)) return
        if (labelCache.containsKey(pkg) && iconCache.get(pkg) != null) return
        if (!inFlight.add(pkg)) return

        metaExecutor.execute {
            try {
                val pm = appContext.packageManager
                val ai = pm.getApplicationInfo(pkg, 0)
                val lbl = pm.getApplicationLabel(ai)?.toString()?.takeIf { it.isNotBlank() }
                if (lbl != null) labelCache[pkg] = lbl
                if (iconCache.get(pkg) == null) {
                    val dr = pm.getApplicationIcon(ai)
                    val px = 56
                    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                    val c = Canvas(bmp)
                    dr.setBounds(0, 0, px, px)
                    dr.draw(c)
                    iconCache.put(pkg, bmp)
                }
                postInvalidate()
            } catch (_: Throwable) {
                failedPkgs.add(pkg)
            } finally {
                inFlight.remove(pkg)
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rowCount = if (visibleRows.isEmpty()) 1 else visibleRows.size
        val bodyH = if (visibleRows.isEmpty()) (28f * density * uiScale) else (rowCount * rowH)
        val totalH = (padV * 2f + topStripH + colHeaderH + bodyH + 4f * density * uiScale).toInt()
        setMeasuredDimension(totalWidthPx, totalH)
    }

    private fun cpuTint(pct: Float): Int = when {
        pct >= 80f -> colRed
        pct >= 50f -> colAmber
        pct >= 0.5f -> colGreen
        else -> colMuted
    }

    private fun ellipsize(paint: TextPaint, text: String, maxWidthPx: Float): String {
        if (maxWidthPx <= 4f) return ""
        return TextUtils.ellipsize(text, paint, maxWidthPx, TextUtils.TruncateAt.END).toString()
    }

    private fun formatRamCompact(mb: Long): String {
        return if (mb >= 1024L) String.format(Locale.US, "%.1fG", mb / 1024f) else "${mb}M"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = snapshot
        val w = width.toFloat()
        val h = height.toFloat()

        if (bgAlphaPct > 0) {
            val rad = 11f * density * uiScale
            bgRect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density)
            canvas.drawRoundRect(bgRect, rad, rad, bgPaint)
            canvas.drawRoundRect(bgRect, rad, rad, borderPaint)
        }

        val xL = padH
        val xR = w - padH
        var y = padV

        // 1. Top System Telemetry Header Strip (CPU / GPU / RAM + Mode Badge)
        val modeTxt = modeLabel()
        monoPaint.textSize = stripTxtPx * 0.90f
        monoPaint.textAlign = Paint.Align.CENTER
        val modeW = monoPaint.measureText(modeTxt) + 10f * density * uiScale
        val pillH = 13.5f * density * uiScale
        val pillTop = y + (topStripH - pillH) * 0.5f - 1f * density * uiScale
        pillRect.set(xR - modeW, pillTop, xR, pillTop + pillH)
        val isRamSort = (displayMode == 1 || displayMode == 3)
        badgeBgPaint.color = if (isRamSort) Color.parseColor("#2A38BDF8") else Color.parseColor("#2A22C55E")
        canvas.drawRoundRect(pillRect, 4.5f * density * uiScale, 4.5f * density * uiScale, badgeBgPaint)
        monoPaint.color = if (isRamSort) colCyan else colGreen
        val pm = monoPaint.fontMetrics
        canvas.drawText(modeTxt, pillRect.centerX(), pillRect.centerY() - (pm.ascent + pm.descent) * 0.5f, monoPaint)

        val parts = ArrayList<String>(3)
        if (showCpu) parts.add("CPU ${s.cpuTotalPercent}%")
        if (showGpu) {
            val gpuSeg = if (s.gpuFreqMhz > 0) "GPU ${s.gpuLoadPercent}%·${s.gpuFreqMhz}M" else "GPU ${s.gpuLoadPercent}%"
            parts.add(gpuSeg)
        }
        if (showRam && s.ramTotalMb > 0L) {
            parts.add("RAM ${formatRamCompact(s.ramUsedMb)}/${formatRamCompact(s.ramTotalMb)}")
        }
        val stripSummary = if (parts.isNotEmpty()) parts.joinToString("  ") else "Process Manager"
        boldPaint.textSize = stripTxtPx
        boldPaint.textAlign = Paint.Align.LEFT
        boldPaint.color = colWhite
        val maxStripW = (pillRect.left - xL - 6f * density * uiScale).coerceAtLeast(20f)
        val sm = boldPaint.fontMetrics
        canvas.drawText(
            ellipsize(boldPaint, stripSummary, maxStripW),
            xL,
            y + topStripH * 0.5f - (sm.ascent + sm.descent) * 0.5f - 1f * density * uiScale,
            boldPaint
        )

        y += topStripH
        canvas.drawLine(xL, y, xR, y, dividerPaint)

        // 2. ProcessManager-style Column Header (bar icon + PID | RES | CPU)
        val textColX = xL + iconSizePx + 7.5f * density * uiScale
        val resColX = xL + (xR - xL) * 0.72f
        val hdrMidY = y + colHeaderH * 0.5f + 0.5f * density * uiScale

        // Draw tiny 3-bar icon matching ProcessManager header
        val barBaseY = hdrMidY + 3.5f * density * uiScale
        val bw = 2.0f * density * uiScale
        val bgap = 1.6f * density * uiScale
        val bx0 = xL + 4f * density * uiScale
        canvas.drawRect(bx0, barBaseY - 4.5f * density * uiScale, bx0 + bw, barBaseY, barIconPaint)
        canvas.drawRect(bx0 + bw + bgap, barBaseY - 7.5f * density * uiScale, bx0 + bw * 2 + bgap, barBaseY, barIconPaint)
        canvas.drawRect(bx0 + (bw + bgap) * 2, barBaseY - 6.0f * density * uiScale, bx0 + bw * 3 + bgap * 2, barBaseY, barIconPaint)

        textPaint.textSize = colHdrTxtPx
        textPaint.color = colMuted
        val hm = textPaint.fontMetrics
        val hdrBaseY = hdrMidY - (hm.ascent + hm.descent) * 0.5f
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("PID", textColX, hdrBaseY, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("RES", resColX, hdrBaseY, textPaint)
        canvas.drawText("CPU", xR, hdrBaseY, textPaint)

        y += colHeaderH

        // 3. Process Rows (or informative placeholder)
        if (visibleRows.isEmpty()) {
            textPaint.textSize = metaTxtPx
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = colMuted
            val msg = if (s.privilegeMode == PrivilegeMode.BASIC) {
                "Requires Root, Shizuku, or ADB for per-app stats"
            } else {
                "Sampling live processes..."
            }
            val em = textPaint.fontMetrics
            canvas.drawText(
                ellipsize(textPaint, msg, xR - xL),
                xL,
                y + 14f * density * uiScale - (em.ascent + em.descent) * 0.5f,
                textPaint
            )
            return
        }

        val nameMaxW = (xR - textColX).coerceAtLeast(30f)
        val pkgMaxW = (xR - textColX).coerceAtLeast(30f)

        for ((idx, p) in visibleRows.withIndex()) {
            if (idx > 0) {
                canvas.drawLine(textColX, y, xR, y, dividerPaint)
            }
            val rowTop = y
            val rowMidY = rowTop + rowH * 0.5f

            // App Icon (or clean fallback badge)
            val icoTop = rowMidY - iconSizePx * 0.5f
            iconRect.set(xL, icoTop, xL + iconSizePx, icoTop + iconSizePx)
            val icoRad = 6f * density * uiScale
            canvas.drawRoundRect(iconRect, icoRad, icoRad, iconBgPaint)
            val bmp = if (p.isApp) iconCache.get(p.cmdline) else null
            if (bmp != null && !bmp.isRecycled) {
                val inset = 1.5f * density * uiScale
                srcRect.set(0, 0, bmp.width, bmp.height)
                val dst = RectF(iconRect.left + inset, iconRect.top + inset, iconRect.right - inset, iconRect.bottom - inset)
                canvas.drawBitmap(bmp, srcRect, dst, bmpPaint)
            } else {
                boldPaint.textSize = metaTxtPx
                boldPaint.textAlign = Paint.Align.CENTER
                boldPaint.color = colCyan
                val glyph = (labelCache[p.cmdline] ?: p.name).firstOrNull()?.uppercaseChar()?.toString() ?: "P"
                val gm = boldPaint.fontMetrics
                canvas.drawText(glyph, iconRect.centerX(), iconRect.centerY() - (gm.ascent + gm.descent) * 0.5f, boldPaint)
            }

            // Line 1: App Label
            val displayLabel = if (p.isApp) (labelCache[p.cmdline] ?: p.name) else p.name
            boldPaint.textSize = nameTxtPx
            boldPaint.textAlign = Paint.Align.LEFT
            boldPaint.color = colWhite
            val yLine1 = rowTop + rowH * 0.31f
            canvas.drawText(ellipsize(boldPaint, displayLabel, nameMaxW), textColX, yLine1, boldPaint)

            // Line 2: Package / cmdline
            val subName = p.cmdline.ifBlank { p.name }
            textPaint.textSize = pkgTxtPx
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = colMuted
            val yLine2 = rowTop + rowH * 0.59f
            canvas.drawText(ellipsize(textPaint, subName, pkgMaxW), textColX, yLine2, textPaint)

            // Line 3: PID | RES (MB) | CPU %
            val yLine3 = rowTop + rowH * 0.88f
            textPaint.textSize = metaTxtPx
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = colDim
            canvas.drawText("${p.pid}", textColX, yLine3, textPaint)

            boldPaint.textSize = metaTxtPx
            boldPaint.textAlign = Paint.Align.RIGHT
            boldPaint.color = if (isRamSort) colCyan else colDim
            canvas.drawText("${p.rssMb}MB", resColX, yLine3, boldPaint)

            boldPaint.color = cpuTint(p.cpuPercent)
            canvas.drawText(String.format(Locale.US, "%.1f%%", p.cpuPercent), xR, yLine3, boldPaint)

            y += rowH
        }
    }

    companion object {
        private val metaExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "perfcat-proc-ov-meta").apply { isDaemon = true }
        }
        private val labelCache = ConcurrentHashMap<String, String>()
        private val failedPkgs = ConcurrentHashMap.newKeySet<String>()
        private val inFlight = ConcurrentHashMap.newKeySet<String>()
        private val iconCache = object : LruCache<String, Bitmap>(48) {}
    }
}
