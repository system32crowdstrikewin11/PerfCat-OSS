package com.perfcat.app.root

import com.perfcat.app.data.CoreSnapshot
import com.perfcat.app.data.LiveTelemetry
import com.perfcat.app.data.ThermalSnapshot
import kotlin.math.roundToInt

/**
 * Stateful PC Hardware Telemetry Simulator for PerfCat's secret 7-tap logo easter egg:
 *   Preset 1 (Default): NVIDIA GeForce GTX 1050 2GB (GP107 Pascal, 75W PCIe) + Intel Core i5-6500 (4C/4T Skylake)
 *                       + 8GB DDR4-2133 + DirectX 11 (1920×1080) with real GPU Boost 3.0 12.5 MHz clock bins,
 *                       smooth thermal inertia, and dynamic VRAM streaming driven by your phone's real load & FPS.
 *   Preset 2 (Retro)  : NVIDIA GeForce 8800 GT 512MB + Intel Pentium 4 HT (Prescott) + 4GB DDR2-800 + DirectX 9 (1024×768).
 */
object PcSimulator {
    const val PRESET_OFF = 0
    const val PRESET_GTX1050 = 1
    const val PRESET_8800GT = 2

    // Authentic NVIDIA GP107 (GTX 1050 2GB) GPU Boost 3.0 clock table (12.5 MHz steps)
    private val GTX1050_BOOST_BINS = intArrayOf(
        1354, 1366, 1379, 1392, 1404, 1417, 1430, 1442, 1455, 1468,
        1480, 1493, 1506, 1518, 1531, 1544, 1556, 1569, 1582, 1594,
        1607, 1620, 1632, 1645, 1658, 1670, 1683, 1696, 1708, 1721,
        1734, 1746, 1759
    )

    // Authentic Intel Core i5-6500 (Skylake) SpeedStep multipliers (100 MHz BCLK)
    private val I5_6500_BINS = intArrayOf(800, 1200, 1800, 2400, 2700, 3000, 3200, 3300, 3400, 3500, 3600)

    private var simGpuTempC = 36.5f
    private var simCpuTempC = 38.0f
    private var simCaseTempC = 31.0f
    private var simVramMb = 360f
    private var simRamMb = 3520f
    private var simGpuPowerW = 7.4f
    private var simCpuPowerW = 10.5f
    private var lastPreset = PRESET_OFF

    private fun lerp(cur: Float, target: Float, alpha: Float): Float = cur + (target - cur) * alpha

    @Synchronized
    fun apply(s: LiveTelemetry, preset: Int): LiveTelemetry {
        if (preset == PRESET_OFF) {
            lastPreset = PRESET_OFF
            return s
        }
        if (preset != lastPreset) {
            lastPreset = preset
            simGpuTempC = if (preset == PRESET_GTX1050) 37.0f else 62.0f
            simCpuTempC = if (preset == PRESET_GTX1050) 38.5f else 59.0f
            simVramMb = if (preset == PRESET_GTX1050) 380f else 220f
            simRamMb = if (preset == PRESET_GTX1050) 3640f else 1920f
        }
        return if (preset == PRESET_8800GT) simulateRetro8800Gt(s) else simulateGtx1050(s)
    }

    private fun simulateGtx1050(s: LiveTelemetry): LiveTelemetry {
        val tick = (System.currentTimeMillis() / 1000L).toInt()
        val microJitter = ((tick * 31 + 7) % 9) - 4 // -4..+4 subtle realistic sensor ripple

        val realCpu = s.cpuTotalPercent.coerceIn(2, 99)
        val realGpu = s.gpuLoadPercent.coerceIn(0, 100)
        val activeGaming = s.fps >= 18f || realGpu >= 22

        // Map real phone GPU/FPS activity to believable GTX 1050 1080p DX11 load
        val simGpuLoad = when {
            activeGaming -> {
                val base = if (realGpu > 15) (realGpu * 1.12f).toInt() else (58 + realCpu / 3)
                (base + microJitter).coerceIn(34, 99)
            }
            realGpu >= 6 -> (realGpu + 4 + microJitter / 2).coerceIn(4, 28)
            else -> (2 + (tick % 4)).coerceIn(1, 6)
        }

        val simCpuLoad = when {
            activeGaming -> ((realCpu * 0.92f).toInt() + 14 + microJitter).coerceIn(24, 96)
            else -> (realCpu / 2 + 4 + microJitter / 2).coerceIn(4, 38)
        }

        // Smooth thermal inertia (warms over ~18s, cools gradually)
        val targetGpuTemp = if (simGpuLoad < 12) 35.5f + simGpuLoad * 0.25f else 48.0f + simGpuLoad * 0.21f
        val targetCpuTemp = if (simCpuLoad < 15) 36.5f + simCpuLoad * 0.25f else 45.0f + simCpuLoad * 0.24f
        val targetCaseTemp = 29.0f + (simGpuTempC - 35f).coerceAtLeast(0f) * 0.22f
        simGpuTempC = lerp(simGpuTempC, targetGpuTemp, 0.14f).coerceIn(32f, 73f)
        simCpuTempC = lerp(simCpuTempC, targetCpuTemp, 0.16f).coerceIn(33f, 74f)
        simCaseTempC = lerp(simCaseTempC, targetCaseTemp, 0.08f).coerceIn(28f, 44f)

        // Authentic Pascal P-states + GPU Boost 3.0 12.5 MHz stepping with thermal bin drop
        val simGpuMhz = when {
            simGpuLoad < 10 && !activeGaming -> 139 // P8 idle clock
            simGpuLoad < 24 && !activeGaming -> 607 // P5 light 2D/video clock
            else -> {
                val loadFrac = ((simGpuLoad - 20) / 80f).coerceIn(0f, 1f)
                val targetBin = (loadFrac * (GTX1050_BOOST_BINS.lastIndex)).roundToInt()
                val thermalDropBins = ((simGpuTempC - 58f).coerceAtLeast(0f) / 4.2f).toInt()
                val wobbleBin = if ((tick % 5) == 0) -1 else 0
                val idx = (targetBin - thermalDropBins + wobbleBin).coerceIn(0, GTX1050_BOOST_BINS.lastIndex)
                GTX1050_BOOST_BINS[idx]
            }
        }

        // Authentic i5-6500 (4C/4T) per-core SpeedStep scaling (3.6 GHz 1-2C turbo, 3.3-3.4 GHz all-core)
        val cores = (0 until 4).map { cid ->
            val coreBias = when (cid) {
                0 -> 9  // DX11 render thread runs slightly hotter
                1 -> 3
                2 -> -3
                else -> -6
            }
            val cLoad = (simCpuLoad + coreBias + ((tick * (cid + 3)) % 7) - 3).coerceIn(2, 99)
            val cMhz = when {
                cLoad < 10 && !activeGaming -> 800
                cLoad < 20 && !activeGaming -> I5_6500_BINS[1 + (cid % 2)] // 1200-1800
                else -> {
                    val allCoreCap = if (simCpuLoad >= 65) 3300 else if (simCpuLoad >= 40) 3400 else 3600
                    val binIdx = ((cLoad / 100f) * I5_6500_BINS.lastIndex).roundToInt().coerceIn(3, I5_6500_BINS.lastIndex)
                    I5_6500_BINS[binIdx].coerceAtMost(allCoreCap)
                }
            }
            CoreSnapshot(cid, true, cMhz, 800, 3600, cLoad)
        }

        // Smooth VRAM streaming (2048 MB GDDR5) & System RAM (8192 MB DDR4-2133)
        val targetVram = if (activeGaming) (1320f + simGpuLoad * 6.1f) else (340f + simGpuLoad * 8f)
        val targetRam = if (activeGaming) (5150f + simCpuLoad * 18.5f) else (3380f + simCpuLoad * 24f)
        simVramMb = lerp(simVramMb, targetVram, 0.12f).coerceIn(290f, 1984f)
        simRamMb = lerp(simRamMb, targetRam, 0.10f).coerceIn(2900f, 7420f)

        // Realistic 75W PCIe GTX 1050 power + 65W TDP i5-6500 power
        val targetGpuW = if (simGpuLoad < 10 && !activeGaming) 7.2f else (19.5f + simGpuLoad * 0.55f)
        val targetCpuW = if (simCpuLoad < 12 && !activeGaming) 10.4f else (16.0f + simCpuLoad * 0.39f)
        simGpuPowerW = lerp(simGpuPowerW, targetGpuW, 0.25f).coerceIn(6.4f, 74.6f)
        simCpuPowerW = lerp(simCpuPowerW, targetCpuW, 0.25f).coerceIn(8.8f, 61.5f)

        val ramUsedLong = simRamMb.toLong()
        val ramPct = ((ramUsedLong * 100L) / 8192L).toInt().coerceIn(25, 96)

        return s.copy(
            socName = "Intel Core i5-6500 (4C/4T)",
            gpuVendor = "nvidia_pascal",
            gpuRenderer = "NVIDIA GeForce GTX 1050 2GB",
            gpuGlVersion = "DirectX 11 (FL 12_1)",
            gpuDriverInfo = "GeForce 536.23 WHQL",
            gpuFreqMhz = simGpuMhz,
            gpuMinFreqMhz = 139,
            gpuMaxFreqMhz = 1759,
            gpuLoadPercent = simGpuLoad,
            gpuGovernor = if (activeGaming) "P0 · Boost 3.0" else "P8 · Adaptive",
            cpuTotalPercent = simCpuLoad,
            cores = cores,
            ramTotalMb = 8192L,
            ramUsedMb = ramUsedLong,
            ramPercent = ramPct,
            ddrFreqMhz = 2133,
            ufsFreqMhz = 600,
            powerWatts = simGpuPowerW + simCpuPowerW,
            thermals = ThermalSnapshot(
                batteryC = simCaseTempC,
                cpuC = simCpuTempC,
                gpuC = simGpuTempC,
                ddrC = (simCaseTempC + 6.5f).coerceIn(34f, 52f),
                socC = (simCpuTempC - 3.2f).coerceIn(32f, 70f)
            ),
            graphicsApi = "D3D11",
            renderResolution = "1920×1080",
            boomerModeActive = true,
            boomerPreset = PRESET_GTX1050,
            simVramUsedMb = simVramMb.toInt(),
            simVramTotalMb = 2048,
            simGpuPowerW = simGpuPowerW,
            simCpuPowerW = simCpuPowerW
        )
    }

    private fun simulateRetro8800Gt(s: LiveTelemetry): LiveTelemetry {
        val tick = (System.currentTimeMillis() / 1000L).toInt()
        val jitter = ((tick * 37) % 11) - 5
        val loadBase = s.cpuTotalPercent.coerceIn(10, 99)
        val gpuLoadBase = if (s.gpuLoadPercent > 0) s.gpuLoadPercent else (loadBase * 7 / 10).coerceIn(14, 98)

        simGpuTempC = lerp(simGpuTempC, 66.0f + gpuLoadBase * 0.26f, 0.14f).coerceIn(58f, 94f)
        simCpuTempC = lerp(simCpuTempC, 61.0f + loadBase * 0.25f, 0.14f).coerceIn(55f, 91f)
        simVramMb = lerp(simVramMb, 240f + gpuLoadBase * 2.4f, 0.12f).coerceIn(180f, 498f)
        simRamMb = lerp(simRamMb, 1840f + loadBase * 18f, 0.12f).coerceIn(1400f, 3890f)
        simGpuPowerW = lerp(simGpuPowerW, 42f + gpuLoadBase * 0.68f, 0.25f).coerceIn(38f, 112f)
        simCpuPowerW = lerp(simCpuPowerW, 55f + loadBase * 0.58f, 0.25f).coerceIn(48f, 115f)

        val boomerCores = listOf(
            CoreSnapshot(0, true, (3066 + loadBase * 3 + jitter * 4).coerceIn(2800, 3400), 2800, 3400, loadBase),
            CoreSnapshot(1, true, (3066 + loadBase * 3 - jitter * 3).coerceIn(2800, 3400), 2800, 3400, (loadBase + jitter * 2).coerceIn(4, 100))
        )
        val ramUsedLong = simRamMb.toLong()
        return s.copy(
            socName = "Intel Pentium 4 HT (Prescott)",
            gpuVendor = "nvidia_nv50",
            gpuRenderer = "NVIDIA GeForce 8800 GT 512MB",
            gpuGlVersion = "DirectX 9.0c (SM 3.0)",
            gpuDriverInfo = "ForceWare 169.21 WHQL",
            gpuFreqMhz = (550 + gpuLoadBase * 2 + jitter).coerceIn(500, 740),
            gpuMinFreqMhz = 500,
            gpuMaxFreqMhz = 740,
            gpuLoadPercent = gpuLoadBase,
            gpuGovernor = "3D Performance",
            cpuTotalPercent = loadBase,
            cores = boomerCores,
            ramTotalMb = 4096L,
            ramUsedMb = ramUsedLong,
            ramPercent = ((ramUsedLong * 100L) / 4096L).toInt().coerceIn(20, 96),
            ddrFreqMhz = 800,
            ufsFreqMhz = 133,
            powerWatts = simGpuPowerW + simCpuPowerW,
            thermals = ThermalSnapshot(
                batteryC = (41.0f + loadBase * 0.08f).coerceIn(38f, 54f),
                cpuC = simCpuTempC,
                gpuC = simGpuTempC,
                ddrC = (49.0f + gpuLoadBase * 0.07f).coerceIn(45f, 62f),
                socC = (simCpuTempC - 4.5f).coerceIn(52f, 88f)
            ),
            graphicsApi = "D3D9",
            renderResolution = "1024×768",
            boomerModeActive = true,
            boomerPreset = PRESET_8800GT,
            simVramUsedMb = simVramMb.toInt(),
            simVramTotalMb = 512,
            simGpuPowerW = simGpuPowerW,
            simCpuPowerW = simCpuPowerW
        )
    }
}
