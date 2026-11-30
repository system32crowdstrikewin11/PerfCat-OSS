package com.perfcat.app.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.SystemClock
import android.view.Display
import com.perfcat.app.root.BypassController
import com.perfcat.app.root.ChoreographerFpsMonitor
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
import kotlin.math.abs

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
    private val liveFrameTimesBuf = ArrayDeque<Float>(1024)
    private val liveFpsBuf = ArrayDeque<Float>(128)
    private var liveLowPkg: String = ""
    private var liveZeroStreak: Int = 0
    @Volatile private var livePointOneLowFps: Float = 0f

    private fun updateLivePointOneLow(sample: FpsTracker.FpsSample): Float {
        if (sample.foregroundPackage.isNotBlank() && sample.foregroundPackage != liveLowPkg) {
            liveLowPkg = sample.foregroundPackage
            liveFrameTimesBuf.clear()
            liveFpsBuf.clear()
            livePointOneLowFps = 0f
            liveZeroStreak = 0
        }
        if (sample.fps < 0.1f) {
            liveZeroStreak++
            if (liveZeroStreak >= 5) {
                liveFrameTimesBuf.clear()
                liveFpsBuf.clear()
                livePointOneLowFps = 0f
            }
            return livePointOneLowFps
        }
        liveZeroStreak = 0
        liveFpsBuf.addLast(sample.fps)
        while (liveFpsBuf.size > 120) liveFpsBuf.removeFirst()

        if (sample.frameTimesMs.isNotEmpty()) {
            for (ft in sample.frameTimesMs) {
                if (ft in 2f..2500f) {
                    liveFrameTimesBuf.addLast(ft)
                    while (liveFrameTimesBuf.size > 1000) liveFrameTimesBuf.removeFirst()
                }
            }
        } else if (sample.maxFrameTimeMs in 2f..2500f) {
            liveFrameTimesBuf.addLast(sample.maxFrameTimeMs)
            while (liveFrameTimesBuf.size > 1000) liveFrameTimesBuf.removeFirst()
        }

        val low = if (liveFrameTimesBuf.size >= 16) {
            val worst = liveFrameTimesBuf.sortedDescending()
            val cnt = maxOf(1, kotlin.math.ceil(worst.size * 0.001).toInt())
            val avgWorstMs = worst.take(cnt).average().toFloat()
            val cap = maxOf(sample.fps, liveFpsBuf.average().toFloat())
            if (avgWorstMs > 0.5f) (1000f / avgWorstMs).coerceIn(0.1f, cap) else 0f
        } else if (liveFpsBuf.isNotEmpty()) {
            val sorted = liveFpsBuf.sorted()
            val cnt = maxOf(1, kotlin.math.ceil(sorted.size * 0.001).toInt())
            sorted.take(cnt).average().toFloat()
        } else 0f

        livePointOneLowFps = low
        return low
    }

    /**
     * Boomer PC Mode Easter Egg (toggled by tapping the PerfCat logo 7 times):
     * Transforms displayed telemetry into a nostalgic Pentium 4 Prescott + GeForce 8800 GT rig
     * while reacting dynamically to your phone's real CPU/GPU load and frame rate!
     */
    private fun applyBoomerPcOverlay(s: LiveTelemetry): LiveTelemetry {
        if (!prefs.boomerPcMode) return s
        val tick = (System.currentTimeMillis() / 1000L).toInt()
        val jitter = ((tick * 37) % 11) - 5 // -5..+5 deterministic wobble
        val loadBase = s.cpuTotalPercent.coerceIn(8, 99)
        val gpuLoadBase = if (s.gpuLoadPercent > 0) s.gpuLoadPercent else (loadBase * 7 / 10).coerceIn(12, 98)

        val boomerCores = listOf(
            CoreSnapshot(0, true, (3066 + loadBase * 3 + jitter * 4).coerceIn(2800, 3400), 2800, 3400, loadBase),
            CoreSnapshot(1, true, (3066 + loadBase * 3 - jitter * 3).coerceIn(2800, 3400), 2800, 3400, (loadBase + jitter * 2).coerceIn(4, 100))
        )
        val boomerGpuMhz = (550 + gpuLoadBase * 2 + jitter).coerceIn(500, 740)
        val boomerCpuTemp = (64.0f + loadBase * 0.24f + jitter * 0.2f).coerceIn(58f, 94f)
        val boomerGpuTemp = (70.0f + gpuLoadBase * 0.22f + jitter * 0.2f).coerceIn(65f, 96f)
        val boomerPowerW = (118.0f + (loadBase * 0.65f) + (gpuLoadBase * 0.95f) + jitter * 0.4f).coerceIn(95f, 295f)
        val boomerRamUsed = (1840L + (loadBase * 18L) + (jitter * 12L)).coerceIn(1400L, 3890L)
        val boomerRamTotal = 4096L
        val boomerRamPct = ((boomerRamUsed * 100L) / boomerRamTotal).toInt().coerceIn(20, 96)

        return s.copy(
            socName = "Intel Pentium 4 HT (Prescott)",
            gpuVendor = "nvidia_nv50",
            gpuRenderer = "NVIDIA GeForce 8800 GT 512MB",
            gpuGlVersion = "DirectX 9.0c (SM 3.0)",
            gpuDriverInfo = "ForceWare 169.21 WHQL",
            gpuFreqMhz = boomerGpuMhz,
            gpuMinFreqMhz = 500,
            gpuMaxFreqMhz = 740,
            gpuLoadPercent = gpuLoadBase,
            gpuGovernor = "3D Performance",
            cpuTotalPercent = loadBase,
            cores = boomerCores,
            ramTotalMb = boomerRamTotal,
            ramUsedMb = boomerRamUsed,
            ramPercent = boomerRamPct,
            ddrFreqMhz = 800,
            ufsFreqMhz = 133,
            powerWatts = boomerPowerW,
            thermals = ThermalSnapshot(
                batteryC = (42.0f + loadBase * 0.08f).coerceIn(38f, 54f),
                cpuC = boomerCpuTemp,
                gpuC = boomerGpuTemp,
                ddrC = (49.0f + gpuLoadBase * 0.07f).coerceIn(45f, 62f),
                socC = (boomerCpuTemp - 4.5f).coerceIn(52f, 88f)
            ),
            graphicsApi = "D3D9",
            renderResolution = "1024×768",
            boomerModeActive = true
        )
    }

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

    /** Standard non-root Android BatteryManager telemetry (works in Basic Mode & as Shizuku fallback). */
    private fun readAndroidBatteryFallback(): AndroidBatFallback {
        return try {
            val bm = context.getSystemService(BatteryManager::class.java)
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val lvl = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
            val pct = if (lvl >= 0) (lvl * 100) / scale else (bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 0)
            val voltMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
            val voltV = when {
                voltMv > 20_000 -> voltMv / 1_000_000f
                voltMv > 100 -> voltMv / 1000f
                else -> voltMv.toFloat()
            }
            val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            val tempC = tempTenths / 10f
            var rawCur = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE
            if (rawCur == Int.MIN_VALUE || rawCur == 0) {
                rawCur = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE) ?: 0
            }
            val curMa = if (rawCur == Int.MIN_VALUE) 0
            else if (abs(rawCur) >= 10_000) rawCur / 1000
            else rawCur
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
            ChoreographerFpsMonitor.stop()
            FpsTracker.stopTracking()
        }
    }

    fun triggerImmediateRefresh() {
        scope.launch { runTelemetryTick() }
    }

    private fun publishFpsImmediately(sample: FpsTracker.FpsSample) {
        latestFpsSample = sample
        val low01 = updateLivePointOneLow(sample)
        val cur = _telemetry.value
        val next = cur.copy(
            timestampMs = System.currentTimeMillis(),
            foregroundPackage = sample.foregroundPackage,
            fps = sample.fps,
            fpsPointOneLow = low01,
            graphicsApi = if (prefs.boomerPcMode) "D3D9" else sample.graphicsApi,
            renderResolution = if (prefs.boomerPcMode) "1024×768" else sample.renderResolution,
            recentFrameTimesMs = sample.frameTimesMs,
            maxFrameTimeMs = sample.maxFrameTimeMs,
            boomerModeActive = prefs.boomerPcMode
        )
        _telemetry.value = next
    }

    private fun startPolling() {
        pollJob = scope.launch {
            while (isActive) {
                // Clean synchronized 1.0s (1 Hz) telemetry cadence matching reference FPS stability
                // (or 500ms / 2 Hz when Precision Monitor is toggled on).
                val intervalMs = if (prefs.precisionMonitor) 500L else 1000L
                val startNs = System.nanoTime()
                runTelemetryTick()
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                delay((intervalMs - elapsedMs).coerceAtLeast(80L))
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
                    } else if (latestProcs.isNotEmpty() || latestThreads.isNotEmpty()) {
                        latestProcs = emptyList()
                        latestThreads = emptyList()
                    }
                } catch (_: Exception) {}
                delay(1800L)
            }
        }
    }

    private fun startFpsPolling() {
        fpsJob = scope.launch {
            var wasSfTracking = false
            var wasChoreoTracking = false
            while (isActive) {
                val needFps = includeFps || recorder.isRecording.value ||
                    prefs.overlayClassical || prefs.overlayAfterburner || prefs.overlayPcHud || prefs.overlayMini || prefs.overlayFpsPill
                val mode = RootShell.activeMode()

                if (needFps && mode != PrivilegeMode.BASIC) {
                    // Privileged real-time SurfaceFlinger FPS (Root or Shizuku)
                    if (wasChoreoTracking) {
                        wasChoreoTracking = false
                        ChoreographerFpsMonitor.stop()
                    }
                    wasSfTracking = true
                    val t0 = System.nanoTime()
                    try {
                        val maxHz = readLiveDisplayRefreshRateHz()
                        val sample = FpsTracker.sampleFps(
                            forceTimeStats = prefs.forceFpsTimeStats,
                            maxDisplayHz = maxHz
                        )
                        publishFpsImmediately(sample)
                        FpsTracker.refreshMetadataAfterSample()
                    } catch (_: Exception) {}
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                    // Synchronized 1.0s (1 Hz) accurate cadence (or 500ms in Precision Mode)
                    val targetMs = if (prefs.precisionMonitor) 500L else 1000L
                    delay((targetMs - elapsedMs).coerceAtLeast(100L))
                } else if (needFps && mode == PrivilegeMode.BASIC) {
                    // Zero-root / zero-Shizuku real-time Choreographer FPS (Basic Mode!)
                    if (wasSfTracking) {
                        wasSfTracking = false
                        FpsTracker.stopTracking()
                    }
                    val maxHz = readLiveDisplayRefreshRateHz()
                    if (!wasChoreoTracking) {
                        wasChoreoTracking = true
                        ChoreographerFpsMonitor.start(maxHz) { fps, ftMs ->
                            publishFpsImmediately(
                                FpsTracker.FpsSample(
                                    foregroundPackage = "display.vsync",
                                    fps = fps,
                                    graphicsApi = "",
                                    renderResolution = "",
                                    frameTimesMs = if (ftMs > 0f) listOf(ftMs) else emptyList(),
                                    maxFrameTimeMs = ftMs
                                )
                            )
                        }
                    } else {
                        ChoreographerFpsMonitor.updateMaxHz(maxHz)
                    }
                    delay(1000L)
                } else {
                    if (wasSfTracking) {
                        wasSfTracking = false
                        FpsTracker.stopTracking()
                        latestFpsSample = FpsTracker.FpsSample("", 0f, "", "", emptyList(), 0f)
                    }
                    if (wasChoreoTracking) {
                        wasChoreoTracking = false
                        ChoreographerFpsMonitor.stop()
                        latestFpsSample = FpsTracker.FpsSample("", 0f, "", "", emptyList(), 0f)
                    }
                    delay(800L)
                }
            }
        }
    }

    private fun runTelemetryTick() {
        val startNs = System.nanoTime()
        try {
            val mode = RootShell.activeMode()
            val raw = if (mode == PrivilegeMode.BASIC) {
                MtkHardware.readBasicTelemetry(context)
            } else {
                MtkHardware.readBatchedTelemetry()
            }

            // Use Android BatteryManager in Basic Mode, Shizuku Mode, or whenever sysfs battery nodes are missing
            val needBatFallback = mode != PrivilegeMode.ROOT ||
                raw.batCap <= 0 || raw.batVoltV <= 0.1f || raw.thermals.batteryC <= 0.1f
            val androidBat = if (needBatFallback) readAndroidBatteryFallback() else null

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
                val pluggedNow = androidBat?.plugged ?: false
                if (mode == PrivilegeMode.ROOT && !DeviceCaps.isDuchamp && prefs.universalChargeLimitEnabled) {
                    com.perfcat.app.root.UniversalChargeController.enforceLimitTick(prefs, batPct, pluggedNow)
                }
                BypassStatus(
                    nodeAvailable = false,
                    bypassActive = false,
                    chargerPlugged = pluggedNow,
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
                rootGranted = mode != PrivilegeMode.BASIC,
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
                fpsPointOneLow = livePointOneLowFps,
                graphicsApi = fpsSample.graphicsApi,
                renderResolution = fpsSample.renderResolution,
                recentFrameTimesMs = fpsSample.frameTimesMs,
                maxFrameTimeMs = fpsSample.maxFrameTimeMs,
                topProcesses = latestProcs,
                topThreads = latestThreads,
                bypass = bypass
            )
            val displaySnap = applyBoomerPcOverlay(snap)
            _telemetry.value = displaySnap
            if (recorder.isRecording.value) recorder.recordSample(snap)
        } catch (_: Exception) {}
    }
}
