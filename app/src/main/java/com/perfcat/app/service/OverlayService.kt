package com.perfcat.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.perfcat.app.PerfCatApp
import com.perfcat.app.R
import com.perfcat.app.data.LiveTelemetry
import com.perfcat.app.root.FpsTracker
import kotlinx.coroutines.withContext
import com.perfcat.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager
    private val app get() = PerfCatApp.instance
    private var collectorJob: Job? = null
    private var screenOff = false
    private var receiverRegistered = false

    private var miniView: View? = null
    private var miniText: TextView? = null

    private var classicalView: LinearLayout? = null
    private var clsRingsHolder: LinearLayout? = null
    private var clsCpuRing: OverlayRingView? = null
    private var clsCpuFreq: TextView? = null
    private var clsGpuRing: OverlayRingView? = null
    private var clsGpuFreq: TextView? = null
    private var clsBatRing: OverlayRingView? = null
    private var clsBatTemp: TextView? = null
    private var clsDetails: TextView? = null

    private var tempView: View? = null
    private var tempText: TextView? = null

    private var fpsPillView: View? = null
    private var fpsPillText: TextView? = null

    private var bugPillView: View? = null
    private var bugPillText: TextView? = null
    private var bugPillResetJob: Job? = null

    private var procView: View? = null
    private var procText: TextView? = null

    private var threadView: View? = null
    private var threadText: TextView? = null

    private var afterburnerView: AfterburnerOverlayView? = null
    private var pcHudView: PcHudOverlayView? = null
    private var colorOsView: ColorOsOverlayView? = null
    private var procMgrView: ProcessManagerOverlayView? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOff = true
                    if (!app.prefs.keepMonitorOn) setAllVisibility(View.GONE)
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOff = false
                    setAllVisibility(View.VISIBLE)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        startForegroundNotif()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true

        app.repository.retain()
        collectorJob = scope.launch {
            app.repository.telemetry.collectLatest { snap ->
                if (!screenOff || app.prefs.keepMonitorOn) renderTelemetry(snap)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "PerfCat: Overlay permission missing", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }
        syncOverlays()
        renderTelemetry(app.repository.telemetry.value)
        if (!app.prefs.anyOverlayEnabled() && !app.recorder.isRecording.value) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        collectorJob?.cancel()
        scope.cancel()
        if (receiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        removeAllOverlays()
        app.repository.includeFps = false
        app.repository.includeThreads = false
        app.repository.release()
        super.onDestroy()
    }

    private fun startForegroundNotif() {
        val chId = "perfcat_overlay"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(chId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(chId, "PerfCat Floating Monitors", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, chId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("PerfCat Monitors Active")
            .setContentText("Floating overlays and FPS telemetry running")
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notif)
        }
    }

    private fun dp(v: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    ).toInt()

    private fun loadColorInt(pct: Int): Int = when {
        pct >= 80 -> Color.parseColor("#FF3B30")
        pct >= 50 -> Color.parseColor("#F59E0B")
        else -> Color.parseColor("#84CC16")
    }

    private fun batteryColorInt(pct: Int, tempC: Float): Int = when {
        tempC >= 42f || pct <= 20 -> Color.parseColor("#FF3B30")
        tempC >= 37f || pct <= 35 -> Color.parseColor("#F59E0B")
        else -> Color.parseColor("#84CC16")
    }

    private fun overlayParams(key: String, defX: Int, defY: Int): WindowManager.LayoutParams {
        val dm = resources.displayMetrics
        val (rawX, rawY) = app.prefs.getOverlayPos(key, defX, defY)
        val safeX = rawX.coerceIn(0, (dm.widthPixels - dp(48f)).coerceAtLeast(0))
        val safeY = rawY.coerceIn(0, (dm.heightPixels - dp(48f)).coerceAtLeast(0))
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = safeX
            y = safeY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
    }

    private fun safeAddView(view: View, lp: WindowManager.LayoutParams): Boolean {
        return try {
            wm.addView(view, lp)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to add overlay view", e)
            Toast.makeText(this, "Overlay error: ${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun attachDraggable(view: View, params: WindowManager.LayoutParams, key: String, onClick: (() -> Unit)? = null) {
        var initX = 0; var initY = 0; var touchX = 0f; var touchY = 0f; var moved = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    touchX = event.rawX; touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) app.prefs.saveOverlayPos(key, params.x, params.y) else onClick?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    private fun makeRingUnit(ring: OverlayRingView, label: TextView, ringSizePx: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(1.5f), dp(1f), dp(1.5f), dp(1f))
            addView(ring, LinearLayout.LayoutParams(ringSizePx, ringSizePx))
            addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1f)
            })
        }
    }

    /** Matches Scene's compact footprint in both Compact (3 horizontal rings) and Expanded modes! */
    private fun applyClassicalLayoutMode(expanded: Boolean) {
        val holder = clsRingsHolder ?: return
        val details = clsDetails ?: return
        holder.orientation = if (expanded) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        details.visibility = if (expanded) View.VISIBLE else View.GONE
        val ringPx = if (expanded) dp(26f) else dp(30f)
        val stroke = if (expanded) 2.8f else 3.4f
        val sp = if (expanded) 6.5f else 7.2f
        listOfNotNull(clsCpuRing, clsGpuRing, clsBatRing).forEach { r ->
            r.strokeDp = stroke
            r.textSp = sp
            r.layoutParams = LinearLayout.LayoutParams(ringPx, ringPx)
        }
        val lblSp = if (expanded) 6.0f else 6.4f
        listOfNotNull(clsCpuFreq, clsGpuFreq, clsBatTemp).forEach { tv -> tv.textSize = lblSp }
        classicalView?.setPadding(dp(3.5f), dp(3f), dp(3.5f), dp(3f))
        classicalView?.requestLayout()
    }

    private fun syncOverlays() {
        val p = app.prefs
        app.repository.includeFps = p.overlayMini || p.overlayClassical || p.overlayAfterburner || p.overlayPcHud || p.overlayColorOs || p.overlayFpsPill || p.overlayBugPill
        app.repository.includeThreads = p.overlayThread

        if (p.overlayMini && miniView == null) {
            val tv = TextView(this).apply {
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 8.5f
                typeface = Typeface.MONOSPACE
                setShadowLayer(2f, 0f, 1f, Color.parseColor("#CC000000"))
                setBackgroundResource(R.drawable.bg_overlay_box)
                setPadding(dp(6f), dp(2.5f), dp(6f), dp(2.5f))
                text = "CPU: --%  GPU: --%  FPS: 0.0  0.00W"
            }
            val lp = overlayParams("mini", dp(48f), dp(36f))
            attachDraggable(tv, lp, "mini")
            if (safeAddView(tv, lp)) { miniView = tv; miniText = tv }
        } else if (!p.overlayMini && miniView != null) {
            safeRemove(miniView); miniView = null; miniText = null
        }

        if (p.overlayClassical && classicalView == null) {
            val expanded = p.classicalExpanded
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_overlay_box)
                setPadding(dp(3.5f), dp(3f), dp(3.5f), dp(3f))
            }
            val ringsHolder = LinearLayout(this).apply {
                orientation = if (expanded) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            val ringSize = if (expanded) dp(26f) else dp(30f)
            val cpuRing = OverlayRingView(this).apply { centerText = "CPU" }
            val cpuFreq = makeTinyLabel("0MHz", 8.0f)
            val gpuRing = OverlayRingView(this).apply { centerText = "GPU" }
            val gpuFreq = makeTinyLabel("0MHz", 8.0f)
            val batRing = OverlayRingView(this).apply { centerText = "--%" }
            val batTemp = makeTinyLabel("0.0°C", 8.0f)

            ringsHolder.addView(makeRingUnit(cpuRing, cpuFreq, ringSize))
            ringsHolder.addView(makeRingUnit(gpuRing, gpuFreq, ringSize))
            ringsHolder.addView(makeRingUnit(batRing, batTemp, ringSize))

            val details = TextView(this).apply {
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 6.8f
                setShadowLayer(2f, 0f, 1f, Color.parseColor("#CC000000"))
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setLineSpacing(0f, 0.96f)
                setPadding(dp(4f), 0, dp(1.5f), 0)
                visibility = if (expanded) View.VISIBLE else View.GONE
                text = "#RAM --%\nDDR  ----\n#CPU --.-°C\n#0-3 ----MHz\n#4-6 ----MHz\n#7-7 ----MHz\n#FPS 0.0\n#PWR 0.00W"
            }

            root.addView(ringsHolder)
            root.addView(details)

            val lp = overlayParams("classical", dp(90f), dp(70f))
            attachDraggable(root, lp, "classical") {
                val next = !app.prefs.classicalExpanded
                app.prefs.classicalExpanded = next
                applyClassicalLayoutMode(next)
            }
            if (safeAddView(root, lp)) {
                classicalView = root
                clsRingsHolder = ringsHolder
                clsCpuRing = cpuRing; clsCpuFreq = cpuFreq
                clsGpuRing = gpuRing; clsGpuFreq = gpuFreq
                clsBatRing = batRing; clsBatTemp = batTemp
                clsDetails = details
                applyClassicalLayoutMode(expanded)
            }
        } else if (!p.overlayClassical && classicalView != null) {
            safeRemove(classicalView); classicalView = null; clsRingsHolder = null
        }

        if (p.overlayTemp && tempView == null) {
            val tv = TextView(this).apply {
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 8.0f
                typeface = Typeface.MONOSPACE
                setShadowLayer(2f, 0f, 1f, Color.parseColor("#CC000000"))
                setBackgroundResource(R.drawable.bg_overlay_box)
                setPadding(dp(6f), dp(4f), dp(7f), dp(4f))
                text = "# BAT --.-°C\n# CPU --.-°C\n# GPU --.-°C\n# DDR --.-°C\n# SOC --.-°C"
            }
            val lp = overlayParams("temp", dp(16f), dp(150f))
            attachDraggable(tv, lp, "temp")
            if (safeAddView(tv, lp)) { tempView = tv; tempText = tv }
        } else if (!p.overlayTemp && tempView != null) {
            safeRemove(tempView); tempView = null; tempText = null
        }

        if (p.overlayFpsPill && fpsPillView == null) {
            val tv = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 10.5f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setBackgroundResource(if (app.recorder.isRecording.value) R.drawable.bg_fps_pill_rec else R.drawable.bg_fps_pill_idle)
                setPadding(dp(9f), dp(3.5f), dp(9f), dp(3.5f))
                text = "0.0"
            }
            val lp = overlayParams("fps_pill", dp(20f), dp(240f))
            attachDraggable(tv, lp, "fps_pill") { toggleRecordingFromPill() }
            if (safeAddView(tv, lp)) { fpsPillView = tv; fpsPillText = tv }
        } else if (!p.overlayFpsPill && fpsPillView != null) {
            safeRemove(fpsPillView); fpsPillView = null; fpsPillText = null
        }

        if (p.overlayBugPill && bugPillView == null) {
            val brState = com.perfcat.app.root.BugRecorder.state.value
            val tv = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 9.5f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setBackgroundResource(
                    if (brState.capturing) R.drawable.bg_fps_pill_rec else R.drawable.bg_fps_pill_idle
                )
                setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
                text = if (brState.capturing) {
                    "● ${brState.progressPercent}% ${brState.progressText}"
                } else {
                    bugPillIdleLabel()
                }
            }
            val lp = overlayParams("bug_pill", dp(20f), dp(286f))
            attachDraggable(tv, lp, "bug_pill") { triggerBugCaptureFromPill() }
            if (safeAddView(tv, lp)) { bugPillView = tv; bugPillText = tv }
        } else if (!p.overlayBugPill && bugPillView != null) {
            bugPillResetJob?.cancel(); bugPillResetJob = null
            safeRemove(bugPillView); bugPillView = null; bugPillText = null
        } else if (bugPillText != null && !com.perfcat.app.root.BugRecorder.state.value.capturing && bugPillResetJob?.isActive != true) {
            bugPillText?.setBackgroundResource(R.drawable.bg_fps_pill_idle)
            bugPillText?.text = bugPillIdleLabel()
        }

        if (p.overlayProcess && procView == null) {
            val tv = TextView(this).apply {
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 8.5f
                typeface = Typeface.MONOSPACE
                setBackgroundResource(R.drawable.bg_overlay_box)
                setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                text = "Processes\nSampling..."
            }
            val lp = overlayParams("proc", dp(16f), dp(76f))
            attachDraggable(tv, lp, "proc")
            if (safeAddView(tv, lp)) { procView = tv; procText = tv }
        } else if (!p.overlayProcess && procView != null) {
            safeRemove(procView); procView = null; procText = null
        }

        if (p.overlayThread && threadView == null) {
            val tv = TextView(this).apply {
                setTextColor(Color.parseColor("#A5F3FC"))
                textSize = 8.5f
                typeface = Typeface.MONOSPACE
                setBackgroundResource(R.drawable.bg_overlay_box)
                setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                text = "FG Threads\nWaiting..."
            }
            val lp = overlayParams("thread", dp(16f), dp(310f))
            attachDraggable(tv, lp, "thread")
            if (safeAddView(tv, lp)) { threadView = tv; threadText = tv }
        } else if (!p.overlayThread && threadView != null) {
            safeRemove(threadView); threadView = null; threadText = null
        }

        if (p.overlayAfterburner && afterburnerView == null) {
            val ab = AfterburnerOverlayView(this).apply {
                displayStyle = p.afterburnerStyle
                applyCustomization(p)
            }
            val lp = overlayParams("afterburner", dp(12f), dp(42f))
            attachDraggable(ab, lp, "afterburner") {
                val next = (app.prefs.afterburnerStyle + 1) % 3
                app.prefs.afterburnerStyle = next
                ab.displayStyle = next
                val modeName = when (next) {
                    1 -> "Dark RTSS + Frametime Graph"
                    2 -> "Transparent RTSS OSD"
                    else -> "Classic Dark RTSS Box"
                }
                Toast.makeText(this, "Afterburner OSD: $modeName", Toast.LENGTH_SHORT).show()
            }
            if (safeAddView(ab, lp)) {
                afterburnerView = ab
            }
        } else if (!p.overlayAfterburner && afterburnerView != null) {
            safeRemove(afterburnerView); afterburnerView = null
        }

        if (p.overlayPcHud && pcHudView == null) {
            val pc = PcHudOverlayView(this).apply {
                applyCustomization(p)
            }
            val lp = overlayParams("pc_hud", dp(12f), dp(64f))
            attachDraggable(pc, lp, "pc_hud") {
                val nextGraph = !app.prefs.ovShowGraph
                app.prefs.ovShowGraph = nextGraph
                pc.applyCustomization(app.prefs)
                Toast.makeText(this, if (nextGraph) "PC Stack HUD: Graph ON" else "PC Stack HUD: Graph OFF", Toast.LENGTH_SHORT).show()
            }
            if (safeAddView(pc, lp)) {
                pcHudView = pc
            }
        } else if (!p.overlayPcHud && pcHudView != null) {
            safeRemove(pcHudView); pcHudView = null
        }

        if (p.overlayColorOs && colorOsView == null) {
            val cos = ColorOsOverlayView(this).apply {
                displayStyle = p.colorOsStyle
                applyCustomization(p)
            }
            val lp = overlayParams("coloros", dp(20f), dp(46f))
            attachDraggable(cos, lp, "coloros") {
                val next = (app.prefs.colorOsStyle + 1) % 3
                app.prefs.colorOsStyle = next
                cos.displayStyle = next
                Toast.makeText(this, "ColorOS HUD: ${cos.styleLabel()}", Toast.LENGTH_SHORT).show()
            }
            if (safeAddView(cos, lp)) {
                colorOsView = cos
            }
        } else if (!p.overlayColorOs && colorOsView != null) {
            safeRemove(colorOsView); colorOsView = null
        }

        if (p.overlayProcessMgr && procMgrView == null) {
            val pmv = ProcessManagerOverlayView(this).apply {
                applyCustomization(p)
            }
            val lp = overlayParams("proc_mgr", dp(12f), dp(96f))
            attachDraggable(pmv, lp, "proc_mgr") {
                val nextMode = (app.prefs.procOverlayMode + 1) % 4
                app.prefs.procOverlayMode = nextMode
                pmv.displayMode = nextMode
                Toast.makeText(this, "Process Manager HUD: ${pmv.modeLabel()}", Toast.LENGTH_SHORT).show()
            }
            if (safeAddView(pmv, lp)) {
                procMgrView = pmv
                app.repository.triggerProcessRefreshNow()
            }
        } else if (!p.overlayProcessMgr && procMgrView != null) {
            safeRemove(procMgrView); procMgrView = null
        }

        // Apply live overlay customization (size, text scale, backdrop opacity, stat toggles) to active overlays!
        val tScale = p.overlayTextScale * p.overlayScale
        val bgAlpha = ((p.overlayBgAlphaPct * 255) / 100).coerceIn(0, 255)
        afterburnerView?.applyCustomization(p)
        pcHudView?.applyCustomization(p)
        colorOsView?.applyCustomization(p)
        procMgrView?.applyCustomization(p)
        miniText?.let { it.textSize = (8.5f * tScale).coerceIn(6.5f, 16f); it.background?.alpha = bgAlpha }
        tempText?.let { it.textSize = (8.0f * tScale).coerceIn(6.5f, 15f); it.background?.alpha = bgAlpha }
        fpsPillText?.let { it.textSize = (10.5f * tScale).coerceIn(7.5f, 18f); it.background?.alpha = bgAlpha.coerceAtLeast(100) }
        bugPillText?.let { it.textSize = (9.5f * tScale).coerceIn(7.0f, 16f); it.background?.alpha = bgAlpha.coerceAtLeast(120) }
        procText?.let { it.textSize = (8.5f * tScale).coerceIn(6.5f, 15f); it.background?.alpha = bgAlpha }
        threadText?.let { it.textSize = (8.5f * tScale).coerceIn(6.5f, 15f); it.background?.alpha = bgAlpha }
        classicalView?.background?.alpha = bgAlpha
    }

    private fun bugPillIdleLabel(): String {
        val p = app.prefs
        return when {
            p.bugRecordApi && p.bugRecordFps -> "BUG [API+FPS]"
            p.bugRecordApi -> "BUG [API]"
            p.bugRecordFps -> "BUG [FPS]"
            else -> "BUG [API+FPS]"
        }
    }

    private fun triggerBugCaptureFromPill() {
        val br = com.perfcat.app.root.BugRecorder
        val cur = br.state.value
        if (cur.capturing) {
            Toast.makeText(
                this,
                "Logging in progress (${cur.progressPercent}% · ${cur.progressText}) — wait for 100% DONE",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        bugPillResetJob?.cancel()
        bugPillResetJob = null
        val p = app.prefs
        val wantApi = p.bugRecordApi || !p.bugRecordFps
        val wantFps = p.bugRecordFps
        bugPillText?.setBackgroundResource(R.drawable.bg_fps_pill_rec)
        bugPillText?.text = "● 0% INIT"
        br.captureAsync(
            context = this,
            captureApi = wantApi,
            captureFps = wantFps,
            onProgress = { pct, status ->
                scope.launch {
                    if (pct >= 100) {
                        bugPillText?.setBackgroundResource(R.drawable.bg_fps_pill_done)
                        bugPillText?.text = "✓ DONE 100%"
                    } else {
                        bugPillText?.setBackgroundResource(R.drawable.bg_fps_pill_rec)
                        bugPillText?.text = "● ${pct}% $status"
                    }
                }
            },
            onComplete = { ok, msg, _ ->
                scope.launch {
                    bugPillResetJob?.cancel()
                    if (ok) {
                        bugPillText?.setBackgroundResource(R.drawable.bg_fps_pill_done)
                        bugPillText?.text = "✓ DONE 100%"
                    } else {
                        bugPillText?.setBackgroundResource(R.drawable.bg_fps_pill_rec)
                        bugPillText?.text = "✗ FAILED"
                    }
                    Toast.makeText(this@OverlayService, msg, Toast.LENGTH_LONG).show()
                    bugPillResetJob = scope.launch {
                        delay(if (ok) 4500L else 3500L)
                        if (!br.state.value.capturing) {
                            bugPillText?.setBackgroundResource(R.drawable.bg_fps_pill_idle)
                            bugPillText?.text = bugPillIdleLabel()
                        }
                    }
                }
            }
        )
    }

    private fun toggleRecordingFromPill() {
        val snap = app.repository.telemetry.value
        if (app.recorder.isRecording.value) {
            val saved = app.recorder.stopRecording()
            fpsPillText?.setBackgroundResource(R.drawable.bg_fps_pill_idle)
            val label = saved?.appLabel ?: "FPS session"
            Toast.makeText(this, "PerfCat saved: $label", Toast.LENGTH_SHORT).show()
        } else {
            scope.launch {
                val resolvedPkg = snap.foregroundPackage.ifBlank {
                    withContext(Dispatchers.IO) { FpsTracker.resolveForegroundPackageNow() }
                }.ifBlank { "unknown.app" }
                val (metaApi, metaRes) = if (snap.graphicsApi.isBlank() || snap.renderResolution.isBlank()) {
                    withContext(Dispatchers.IO) { FpsTracker.resolveRenderMetaNow(resolvedPkg) }
                } else {
                    snap.graphicsApi to snap.renderResolution
                }
                val finalApi = snap.graphicsApi.ifBlank { metaApi }
                val finalRes = snap.renderResolution.ifBlank { metaRes }
                app.recorder.startRecording(resolvedPkg, snap.socName, finalApi, finalRes)
                fpsPillText?.setBackgroundResource(R.drawable.bg_fps_pill_rec)
                Toast.makeText(this@OverlayService, "PerfCat Recording: $resolvedPkg", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun makeTinyLabel(initial: String, sp: Float): TextView = TextView(this).apply {
        text = initial
        setTextColor(Color.WHITE)
        textSize = sp
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        gravity = Gravity.CENTER
        setShadowLayer(2f, 0f, 1f, Color.parseColor("#CC000000"))
    }

    private fun renderTelemetry(s: LiveTelemetry) {
        val wattsAbs = if (s.bypass.bypassActive && s.bypass.cableDrawW > 0f) s.bypass.cableDrawW else abs(s.powerWatts)
        val apiTag = when (s.graphicsApi.uppercase()) { "OPENGL" -> " [OpenGL]"; "" -> ""; else -> " [${s.graphicsApi}]" }

        miniText?.text = String.format("CPU: %d%%  GPU: %d%%  FPS: %.1f%s  %.2fW", s.cpuTotalPercent, s.gpuLoadPercent, s.fps, apiTag, wattsAbs)

        if (classicalView != null) {
            val topCpuMhz = s.cores.maxOfOrNull { it.curFreqMhz } ?: 0

            clsCpuRing?.ringColor = loadColorInt(s.cpuTotalPercent)
            clsCpuRing?.progress = s.cpuTotalPercent.toFloat()
            clsCpuFreq?.text = "${topCpuMhz}MHz"

            clsGpuRing?.ringColor = loadColorInt(s.gpuLoadPercent)
            clsGpuRing?.progress = s.gpuLoadPercent.toFloat()
            clsGpuFreq?.text = "${s.gpuFreqMhz}MHz"

            clsBatRing?.ringColor = batteryColorInt(s.batteryPercent, s.thermals.batteryC)
            clsBatRing?.progress = s.batteryPercent.toFloat()
            clsBatRing?.centerText = "${s.batteryPercent}%"
            clsBatTemp?.text = String.format("%.1f°C", s.thermals.batteryC)

            if (clsDetails?.visibility == View.VISIBLE) {
                val sb = StringBuilder()
                sb.appendLine("#RAM ${s.ramPercent}%")
                sb.appendLine("DDR  ${s.ddrFreqMhz}")
                sb.appendLine(String.format("#CPU %.1f°C", s.thermals.cpuC))
                val clusters = com.perfcat.app.root.MtkHardware.clusterRanges
                var emittedAny = false
                for (rng in clusters) {
                    val grp = s.cores.filter { it.id in rng }
                    if (grp.isEmpty()) continue
                    emittedAny = true
                    val lbl = if (rng.first == rng.last) "#${rng.first}" else "#${rng.first}-${rng.last}"
                    sb.appendLine("$lbl ${grp.maxOfOrNull { it.curFreqMhz } ?: 0}MHz")
                    for (c in grp) sb.appendLine(String.format(" %2d%% %4dM", c.usagePercent, c.curFreqMhz))
                }
                if (!emittedAny && s.cores.isNotEmpty()) {
                    for (c in s.cores) sb.appendLine(String.format("c%d %2d%% %4dM", c.id, c.usagePercent, c.curFreqMhz))
                }
                sb.appendLine(String.format("#FPS %.1f%s", s.fps, apiTag))
                sb.append(String.format("#PWR %.2fW", wattsAbs))
                clsDetails?.text = sb.toString()
            }
        }

        tempText?.text = String.format(
            "# BAT %.1f°C\n# CPU %.1f°C\n# GPU %.1f°C\n# DDR %.1f°C\n# SOC %.1f°C",
            s.thermals.batteryC, s.thermals.cpuC, s.thermals.gpuC, s.thermals.ddrC, s.thermals.socC
        )

        fpsPillText?.let { tv ->
            val rec = app.recorder.isRecording.value
            tv.setBackgroundResource(if (rec) R.drawable.bg_fps_pill_rec else R.drawable.bg_fps_pill_idle)
            tv.text = if (rec && app.prefs.showFrametimeOnRecord) {
                String.format("● %.1f%s | %.1fms", s.fps, apiTag, s.maxFrameTimeMs)
            } else if (rec) {
                String.format("● %.1f%s", s.fps, apiTag)
            } else {
                String.format("%.1f%s", s.fps, apiTag)
            }
        }

        procText?.let { tv ->
            val lines = s.topProcesses.take(6).joinToString("\n") { p ->
                val short = if (p.name.length > 15) p.name.take(14) + "…" else p.name
                String.format("%-15s %5.1f%%", short, p.cpuPercent)
            }
            tv.text = "Processes\n" + lines.ifBlank { "Sampling..." }
        }

        threadText?.let { tv ->
            val header = s.foregroundPackage.substringAfterLast('.').ifBlank { "FG App" }
            val lines = s.topThreads.take(6).joinToString("\n") { t ->
                val short = if (t.name.length > 14) t.name.take(13) + "…" else t.name
                String.format("%-14s %5.1f%%", short, t.cpuPercent)
            }
            tv.text = "Threads ($header)\n" + lines.ifBlank { "No active threads" }
        }

        afterburnerView?.updateTelemetry(s)
        pcHudView?.updateTelemetry(s)
        colorOsView?.updateTelemetry(s)
        procMgrView?.updateTelemetry(s)
    }

    private fun setAllVisibility(vis: Int) {
        listOfNotNull(miniView, classicalView, afterburnerView, pcHudView, colorOsView, procMgrView, tempView, fpsPillView, bugPillView, procView, threadView).forEach { it.visibility = vis }
    }

    private fun removeAllOverlays() {
        safeRemove(miniView); miniView = null
        safeRemove(classicalView); classicalView = null; clsRingsHolder = null
        safeRemove(tempView); tempView = null
        safeRemove(fpsPillView); fpsPillView = null
        bugPillResetJob?.cancel(); bugPillResetJob = null
        safeRemove(bugPillView); bugPillView = null; bugPillText = null
        safeRemove(procView); procView = null
        safeRemove(threadView); threadView = null
        safeRemove(afterburnerView); afterburnerView = null
        safeRemove(pcHudView); pcHudView = null
        safeRemove(colorOsView); colorOsView = null
        safeRemove(procMgrView); procMgrView = null
    }

    private fun safeRemove(v: View?) {
        if (v != null) try { wm.removeView(v) } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "PerfCatOverlay"

        fun sync(context: Context) {
            val prefs = PerfCatApp.instance.prefs
            val intent = Intent(context, OverlayService::class.java)
            if (prefs.anyOverlayEnabled() || PerfCatApp.instance.recorder.isRecording.value) {
                if (Settings.canDrawOverlays(context)) {
                    try {
                        ContextCompat.startForegroundService(context, intent)
                    } catch (e: Throwable) {
                        Log.e(TAG, "Failed to start OverlayService", e)
                        Toast.makeText(context, "Could not start overlay: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } else {
                context.stopService(intent)
            }
        }
    }
}
