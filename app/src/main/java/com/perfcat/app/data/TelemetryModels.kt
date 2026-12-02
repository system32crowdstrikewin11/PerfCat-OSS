package com.perfcat.app.data

import com.perfcat.app.root.PrivilegeMode

data class CoreSnapshot(
    val id: Int,
    val online: Boolean,
    val curFreqMhz: Int,
    val minFreqMhz: Int,
    val maxFreqMhz: Int,
    val usagePercent: Int
)

data class ProcessStat(
    val pid: Int,
    val name: String,
    val cmdline: String,
    val cpuPercent: Float,
    val rssMb: Int,
    val isApp: Boolean
)

data class ThreadStat(
    val tid: Int,
    val name: String,
    val cpuPercent: Float
)

data class ThermalSnapshot(
    val batteryC: Float = 0f,
    val cpuC: Float = 0f,
    val gpuC: Float = 0f,
    val ddrC: Float = 0f,
    val socC: Float = 0f
)

data class BypassStatus(
    val nodeAvailable: Boolean = false,
    val bypassActive: Boolean = false,
    val chargerPlugged: Boolean = false,
    val statusSpoofMounted: Boolean = false,
    val currentSpoofMounted: Boolean = false,
    val reportedStatus: String = "Unknown",
    val realCurrentMa: Int = 0,
    val spoofedCurrentMa: Int? = null,
    val currentNodeUa: Long = 0L,
    val savedNormalUa: Long = 12000000L,
    val cableCurrentMa: Int = 0,
    val cableVoltageV: Float = 0f,
    val cableDrawW: Float = 0f,
    val cablePeakW: Float = 0f,
    val chargeCounterUah: Long = 0L,
    val chargeLimitSupported: Boolean = false,
    val chargeLimitSuspended: Boolean = false,
    val message: String = ""
)

data class LiveTelemetry(
    val timestampMs: Long = System.currentTimeMillis(),
    val rootGranted: Boolean = false,
    val privilegeMode: PrivilegeMode = PrivilegeMode.BASIC,
    val gpuVendor: String = "unknown",
    val nativeEngineActive: Boolean = false,
    val socName: String = "Detecting...",
    val pollLatencyMs: Long = 0L,
    val ramTotalMb: Long = 0L,
    val ramUsedMb: Long = 0L,
    val ramPercent: Int = 0,
    val swapTotalMb: Long = 0L,
    val swapUsedMb: Long = 0L,
    val swapPercent: Int = 0,
    val swapCachedMb: Long = 0L,
    val dirtyMb: Long = 0L,
    val gpuFreqMhz: Int = 0,
    val gpuMinFreqMhz: Int = 0,
    val gpuMaxFreqMhz: Int = 0,
    val gpuLoadPercent: Int = 0,
    val gpuGovernor: String = "—",
    val gpuPowerPolicy: String = "—",
    val gpuRenderer: String = "GPU",
    val gpuGlVersion: String = "OpenGL ES 3.2",
    val gpuDriverInfo: String = "",
    val cpuTotalPercent: Int = 0,
    val cores: List<CoreSnapshot> = emptyList(),
    val cpuTotalHistory: List<Int> = emptyList(),
    val coreHistories: List<List<Int>> = List(8) { emptyList() },
    val ddrFreqMhz: Int = 0,
    val ufsFreqMhz: Int = 0,
    val batteryPercent: Int = 0,
    val batteryTruePercent: Float = 0f,
    val batteryFullMah: Int = 0,
    val batteryDesignMah: Int = 0,
    val batteryChargeCounterMah: Int = 0,
    val batteryVoltageV: Float = 0f,
    val batteryCurrentMa: Int = 0,
    val powerWatts: Float = 0f,
    val batteryCycleCount: Int = -1,
    val uptimeSeconds: Long = 0L,
    val thermals: ThermalSnapshot = ThermalSnapshot(),
    val foregroundPackage: String = "",
    val fps: Float = 0f,
    val fpsPointOneLow: Float = 0f,
    val graphicsApi: String = "", // "VK", "GL", "D3D9", or ""
    val renderResolution: String = "", // Real SurfaceFlinger buffer/viewport WxH
    val recentFrameTimesMs: List<Float> = emptyList(),
    val maxFrameTimeMs: Float = 0f,
    val boomerModeActive: Boolean = false,
    val boomerPreset: Int = 0,
    val simVramUsedMb: Int = 0,
    val simVramTotalMb: Int = 0,
    val simGpuPowerW: Float = 0f,
    val simCpuPowerW: Float = 0f,
    val topProcesses: List<ProcessStat> = emptyList(),
    val topThreads: List<ThreadStat> = emptyList(),
    val bypass: BypassStatus = BypassStatus()
)

data class ClusterConfig(
    val policyId: Int,
    val label: String,
    val coreRange: String,
    val minFreqKhz: Long,
    val maxFreqKhz: Long,
    val curFreqKhz: Long,
    val governor: String,
    val availableFreqsKhz: List<Long>,
    val availableGovernors: List<String>
)

data class SubsystemClockInfo(
    val name: String,
    val path: String,
    val available: Boolean,
    val curFreqRaw: Long,
    val minFreqRaw: Long,
    val maxFreqRaw: Long,
    val availableFreqsRaw: List<Long>,
    val divisorToMhz: Double
) {
    fun toMhz(raw: Long): Int = if (raw <= 0) 0 else (raw / divisorToMhz).toInt()
    fun formatMhz(raw: Long): String {
        if (raw <= 0) return "0 MHz"
        val v = raw / divisorToMhz
        return if (kotlin.math.abs(v - v.toInt()) >= 0.05) String.format("%.1f MHz", v) else "${v.toInt()} MHz"
    }
}

data class SessionSample(
    val elapsedMs: Long,
    val fps: Float,
    val maxFrameTimeMs: Float,
    val frameTimeSpikes: List<Float>,
    val cpuTotalPct: Int,
    val cpuC0Pct: Int,
    val cpuC1Pct: Int,
    val cpuC2Pct: Int,
    val cpuC0Mhz: Int,
    val cpuC1Mhz: Int,
    val cpuC2Mhz: Int,
    val cpuTempC: Float,
    val batTempC: Float,
    val gpuMhz: Int,
    val gpuPct: Int,
    val ddrMhz: Int,
    val powerW: Float,
    val batteryPct: Int,
    val threads: List<ThreadStat> = emptyList()
)

data class RecordedSession(
    val id: String,
    val filePath: String,
    val packageName: String,
    val appLabel: String,
    val startedAtMs: Long,
    val platform: String,
    val model: String,
    val sdkInt: Int,
    val graphicsApi: String = "",
    val renderResolution: String = "",
    val maxCpuMhz: Int = 0,
    val maxGpuMhz: Int = 0,
    val maxDdrMhz: Int = 0,
    val note: String,
    val samples: List<SessionSample>
) {
    val durationMs: Long get() = samples.lastOrNull()?.elapsedMs ?: 0L
    val validFps: List<Float> get() = samples.map { it.fps }.filter { it > 0.5f }
    val avgFps: Float get() = if (validFps.isEmpty()) 0f else validFps.average().toFloat()
    val maxFps: Float get() = validFps.maxOrNull() ?: 0f
    val minFps: Float get() = validFps.minOrNull() ?: 0f
    val varianceFps: Float get() {
        val list = validFps
        if (list.size < 2) return 0f
        val mean = list.average()
        val sq = list.map { (it - mean) * (it - mean) }.average()
        return kotlin.math.sqrt(sq).toFloat()
    }
    val fivePercentLowFps: Float get() {
        val sorted = validFps.sorted()
        if (sorted.isEmpty()) return 0f
        val count = maxOf(1, (sorted.size * 0.05).toInt())
        return sorted.take(count).average().toFloat()
    }
    /** 0.1% Low FPS calculated from worst 0.1% per-frame times (falling back to worst 0.1% FPS samples). */
    val pointOnePercentLowFps: Float get() {
        val allFt = samples.flatMap { it.frameTimeSpikes }.filter { it in 2f..2500f }
        if (allFt.size >= 20) {
            val worst = allFt.sortedDescending()
            val cnt = maxOf(1, kotlin.math.ceil(worst.size * 0.001).toInt())
            val avgWorstMs = worst.take(cnt).average().toFloat()
            if (avgWorstMs > 0.5f) {
                val ftFps = 1000f / avgWorstMs
                val cap = if (avgFps > 0.5f) avgFps else ftFps
                return ftFps.coerceIn(0.1f, cap)
            }
        }
        val sorted = validFps.sorted()
        if (sorted.isEmpty()) return 0f
        val count = maxOf(1, kotlin.math.ceil(sorted.size * 0.001).toInt())
        return sorted.take(count).average().toFloat()
    }
    val smoothnessGe45Pct: Float get() {
        val list = validFps
        if (list.isEmpty()) return 0f
        return (list.count { it >= 45f } * 100f) / list.size
    }
    val maxTempC: Float get() = samples.maxOfOrNull { it.batTempC } ?: 0f
    val avgPowerW: Float get() = if (samples.isEmpty()) 0f else samples.map { it.powerW }.average().toFloat()
    val maxC0Mhz: Int get() = samples.maxOfOrNull { it.cpuC0Mhz } ?: 0
    val maxC1Mhz: Int get() = samples.maxOfOrNull { it.cpuC1Mhz } ?: 0
    val maxC2Mhz: Int get() = samples.maxOfOrNull { it.cpuC2Mhz } ?: 0
    val hasCluster2: Boolean get() = samples.any { it.cpuC2Mhz > 0 || it.cpuC2Pct > 0 }
}
