package com.perfcat.app.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.SystemClock
import android.view.Display
import com.perfcat.app.root.BypassController
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.FpsTracker
import com.perfcat.app.root.MtkHardware
import com.perfcat.app.root.NativeBridge
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TelemetryRepository(
    private val context: Context,
    private val prefs: PrefsStore,
    private val recorder: SessionRecorder
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private var procJob: Job? = null
    private var fpsJob: Job? = null
    private var activeConsumers = 0

    @Volatile var includeProcesses = true
    @Volatile var includeThreads = false
    @Volatile var includeFps = false

    private val _telemetry = MutableStateFlow(LiveTelemetry())
    val telemetry: StateFlow<LiveTelemetry> = _telemetry.asStateFlow()

    @Volatile private var latestProcs: List<ProcessStat> = emptyList()
    @Volatile private var latestThreads: List<ThreadStat> = emptyList()
    @Volatile private var latestFpsSample = FpsTracker.FpsSample("", 0f, "", "", emptyList(), 0f)

    private val cpuTotalHistoryBuf = ArrayDeque<Int>()
    private val coreHistoriesBuf = Array(12) { ArrayDeque<Int>() }

    private fun readLiveDisplayRefreshRateHz(): Float {
        return try {
            val dm = context.getSystemService(DisplayManager::class.java)
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val hz = display?.mode?.refreshRate ?: display?.refreshRate ?: 120f
            hz.coerceIn(30f, 165f)
        } catch (_: Exception) {
            120f
        }
    }

    private data class AndroidBatFallback(
        val pct: Int,
        val voltV: Float,
        val curMa: Int,
        val tempC: Float,
        val plugged: Boolean,
        val statusText: String
    )

    /** Non-root Android BatteryManager fallback (used in Shizuku mode or when sysfs battery nodes are SELinux-blocked). */
    private fun readAndroidBatteryFallback(): AndroidBatFallback {
        return try {
            val bm = context.getSystemService(BatteryManager::class.java)
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val lvl = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
            val pct = if (lvl >= 0) (lvl * 100) / scale else (bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 0)
            val voltMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
            val voltV = if (voltMv > 1000) voltMv / 1000f else voltMv.toFloat()
            val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            val tempC = tempTenths / 10f
            val rawCur = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
            val curMa = if (kotlin.math.abs(rawCur) > 20_000) rawCur / 1000 else rawCur
            val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            val stCode = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN) ?: BatteryManager.BATTERY_STATUS_UNKNOWN
            val stTxt = when (stCode) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
                BatteryManager.BATTERY_STATUS_FULL -> "Full"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
                else -> "Unknown"
            }
            AndroidBatFallback(pct, voltV, curMa, tempC, plugged, stTxt)
        } catch (_: Exception) {
            AndroidBatFallback(0, 0f, 0, 0f, false, "Unknown")
        }
    }

    @Synchronized
    fun retain() {
        activeConsumers++
        if (pollJob == null || pollJob?.isActive != true) startPolling()
        if (procJob == null || procJob?.isActive != true) startProcPolling()
        if (fpsJob == null || fpsJob?.isActive != true) startFpsPolling()
    }

    @Synchronized
    fun release() {
        activeConsumers = (activeConsumers - 1).coerceAtLeast(0)
        if (activeConsumers == 0 && !recorder.isRecording.value) {
            pollJob?.cancel(); pollJob = null
            procJob?.cancel(); procJob = null
            fpsJob?.cancel(); fpsJob = null
            FpsTracker.stopTracking()
        }
    }

    fun triggerImmediateRefresh() {
        scope.launch { runTelemetryTick() }
    }

    private fun startPolling() {
        pollJob = scope.launch {
            while (isActive) {
                val intervalMs = when {
                    NativeBridge.isUsingNative() && prefs.precisionMonitor -> 250L
                    NativeBridge.isUsingNative() -> 500L
                    prefs.precisionMonitor -> 500L
                    else -> 800L
                }
                val startNs = System.nanoTime()
                runTelemetryTick()
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                delay((intervalMs - elapsedMs).coerceAtLeast(100L))
            }
        }
    }

    private fun startProcPolling() {
        procJob = scope.launch {
            while (isActive) {
                try {
                    if (RootShell.hasPrivilegedAccess()) {
                        if (includeProcesses || prefs.overlayProcess) {
                            latestProcs = MtkHardware.readAllProcesses(limit = 180)
                        }
                        if (includeThreads || prefs.overlayThread) {
                            val pkg = latestFpsSample.foregroundPackage
                            if (pkg.isNotBlank()) {
                                latestThreads = FpsTracker.readForegroundThreads(pkg, 6)
                            }
                        }
                    }
                } catch (_: Exception) {}
                delay(1800L)
            }
        }
    }

    private fun startFpsPolling() {
        fpsJob = scope.launch {
            var wasTracking = false
            while (isActive) {
                val needFps = includeFps || recorder.isRecording.value ||
                    prefs.overlayClassical || prefs.overlayAfterburner || prefs.overlayMini || prefs.overlayFpsPill
                if (needFps && RootShell.hasPrivilegedAccess()) {
                    wasTracking = true
                    try {
                        val maxHz = readLiveDisplayRefreshRateHz()
                        latestFpsSample = FpsTracker.sampleFps(
                            forceTimeStats = prefs.forceFpsTimeStats,
                            maxDisplayHz = maxHz
                        )
                    } catch (_: Exception) {}
                    delay(800L)
                } else {
                    if (wasTracking) {
                        wasTracking = false
                        FpsTracker.stopTracking()
                        latestFpsSample = FpsTracker.FpsSample("", 0f, "", "", emptyList(), 0f)
                    }
                    delay(1000L)
                }
            }
        }
    }

    private fun runTelemetryTick() {
        val startNs = System.nanoTime()
        try {
            val mode = RootShell.activeMode()
            if (mode == PrivilegeMode.NONE) {
                val fb = readAndroidBatteryFallback()
                _telemetry.value = _telemetry.value.copy(
                    rootGranted = false,
                    privilegeMode = PrivilegeMode.NONE,
                    batteryPercent = fb.pct,
                    batteryVoltageV = fb.voltV,
                    batteryCurrentMa = fb.curMa,
                    powerWatts = fb.voltV * (fb.curMa / 1000f),
                    uptimeSeconds = SystemClock.elapsedRealtime() / 1000L,
                    thermals = _telemetry.value.thermals.copy(batteryC = fb.tempC)
                )
                return
            }

            val raw = MtkHardware.readBatchedTelemetry()

            // Fall back to Android BatteryManager if sysfs battery nodes are SELinux-blocked in Shizuku mode
            val needBatFallback = raw.batCap <= 0 || raw.batVoltV <= 0.1f || raw.thermals.batteryC <= 0.1f
            val androidBat = if (needBatFallback || mode == PrivilegeMode.SHIZUKU) readAndroidBatteryFallback() else null

            val batPct = if (raw.batCap > 0) raw.batCap else (androidBat?.pct ?: 0)
            val batVolt = if (raw.batVoltV > 0.1f) raw.batVoltV else (androidBat?.voltV ?: 0f)
            val batCurMa = if (raw.batCurMa != 0) raw.batCurMa else (androidBat?.curMa ?: 0)
            val powerW = if (raw.powerW != 0f) raw.powerW else (batVolt * (batCurMa / 1000f))
            val batTempC = if (raw.thermals.batteryC > 0.1f) raw.thermals.batteryC else (androidBat?.tempC ?: 0f)
            val uptimeSec = if (raw.uptimeSec > 0L) raw.uptimeSec else (SystemClock.elapsedRealtime() / 1000L)

            val thermals = raw.thermals.copy(batteryC = batTempC)

            // Only process Duchamp Bypass Charging controls on duchamp + Root mode!
            val bypass = if (DeviceCaps.canUseDuchampFeatures()) {
                BypassController.processFromBatched(
                    prefs = prefs,
                    batteryCapacityPct = batPct,
                    map = raw.bypassMap,
                    statusSpoof = raw.statusSpoofMounted,
                    curSpoof = raw.currentSpoofMounted
                )
            } else {
                BypassStatus(
                    nodeAvailable = false,
                    bypassActive = false,
                    chargerPlugged = androidBat?.plugged ?: false,
                    reportedStatus = androidBat?.statusText ?: raw.bypassMap["st"].orEmpty().ifBlank { "Unknown" },
                    realCurrentMa = batCurMa
                )
            }

            val memTotalMb = raw.memTotalKb / 1024L
            val memUsedMb = ((raw.memTotalKb - raw.memAvailKb).coerceAtLeast(0L)) / 1024L
            val ramPct = if (memTotalMb > 0) ((memUsedMb * 100L) / memTotalMb).toInt().coerceIn(0, 100) else 0

            val swapTotalMb = raw.swapTotalKb / 1024L
            val swapUsedMb = ((raw.swapTotalKb - raw.swapFreeKb).coerceAtLeast(0L)) / 1024L
            val swapPct = if (swapTotalMb > 0) ((swapUsedMb * 100L) / swapTotalMb).toInt().coerceIn(0, 100) else 0

            val totalHistCopy: List<Int>
            val coreHistCopy: List<List<Int>>
            synchronized(cpuTotalHistoryBuf) {
                cpuTotalHistoryBuf.addLast(raw.cpuTotalPct)
                while (cpuTotalHistoryBuf.size > 12) cpuTotalHistoryBuf.removeFirst()
                for (c in raw.cores) {
                    if (c.id in 0..11) {
                        coreHistoriesBuf[c.id].addLast(c.usagePercent)
                        while (coreHistoriesBuf[c.id].size > 6) coreHistoriesBuf[c.id].removeFirst()
                    }
                }
                totalHistCopy = cpuTotalHistoryBuf.toList()
                coreHistCopy = (0 until raw.cores.size.coerceAtLeast(8)).map { i ->
                    if (i < 12) coreHistoriesBuf[i].toList() else emptyList()
                }
            }

            val fpsSample = latestFpsSample
            val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
            val snap = LiveTelemetry(
                timestampMs = System.currentTimeMillis(),
                rootGranted = true,
                privilegeMode = mode,
                gpuVendor = raw.gpuVendor,
                nativeEngineActive = NativeBridge.isUsingNative(),
                socName = MtkHardware.socModelName,
                pollLatencyMs = latencyMs,
                ramTotalMb = memTotalMb,
                ramUsedMb = memUsedMb,
                ramPercent = ramPct,
                swapTotalMb = swapTotalMb,
                swapUsedMb = swapUsedMb,
                swapPercent = swapPct,
                swapCachedMb = raw.swapCachedKb / 1024L,
                dirtyMb = raw.dirtyKb / 1024L,
                gpuFreqMhz = raw.gpuFreqMhz,
                gpuMinFreqMhz = raw.gpuMinMhz,
                gpuMaxFreqMhz = raw.gpuMaxMhz,
                gpuLoadPercent = raw.gpuLoadPct,
                gpuGovernor = raw.gpuGovernor,
                gpuPowerPolicy = raw.gpuPowerPolicy,
                gpuRenderer = MtkHardware.glRenderer,
                gpuGlVersion = MtkHardware.glVersion,
                gpuDriverInfo = MtkHardware.glDriverDetail,
                cpuTotalPercent = raw.cpuTotalPct,
                cores = raw.cores,
                cpuTotalHistory = totalHistCopy,
                coreHistories = coreHistCopy,
                ddrFreqMhz = raw.ddrMhz,
                ufsFreqMhz = raw.ufsMhz,
                batteryPercent = batPct,
                batteryVoltageV = batVolt,
                batteryCurrentMa = batCurMa,
                powerWatts = powerW,
                batteryCycleCount = raw.cycleCount,
                uptimeSeconds = uptimeSec,
                thermals = thermals,
                foregroundPackage = fpsSample.foregroundPackage,
                fps = fpsSample.fps,
                graphicsApi = fpsSample.graphicsApi,
                renderResolution = fpsSample.renderResolution,
                recentFrameTimesMs = fpsSample.frameTimesMs,
                maxFrameTimeMs = fpsSample.maxFrameTimeMs,
                topProcesses = latestProcs,
                topThreads = latestThreads,
                bypass = bypass
            )
            _telemetry.value = snap
            if (recorder.isRecording.value) recorder.recordSample(snap)
        } catch (_: Exception) {}
    }
}
