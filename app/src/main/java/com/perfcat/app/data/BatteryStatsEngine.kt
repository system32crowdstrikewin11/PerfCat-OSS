package com.perfcat.app.data

import android.content.Context
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

data class BatteryGraphPoint(
    val elapsedSec: Long,
    val powerW: Float,
    val truePercent: Float,
    val tempC: Float
)

data class AppPowerScene(
    val packageName: String,
    val sampleCount: Int,
    val totalPowerW: Double,
    val totalTempC: Double,
    val maxTempC: Float,
    val durationSec: Long
) {
    val avgPowerW: Float get() = if (sampleCount > 0) (totalPowerW / sampleCount).toFloat() else 0f
    val avgTempC: Float get() = if (sampleCount > 0) (totalTempC / sampleCount).toFloat() else 0f
}

data class FuelGaugeUevent(
    val sourcePath: String = "",
    val modelName: String = "",
    val technology: String = "",
    val currentMa: Int = 0,
    val voltageV: Float = 0f,
    val capacityPct: Int = 0,
    val tempC: Float = 0f,
    val chargeFullMah: Int = 0,
    val chargeFullDesignMah: Int = 0,
    val chargeCounterMah: Int = 0,
    val cycleCount: Int = -1,
    val rawLines: List<String> = emptyList()
) {
    val healthPct: Float
        get() = if (chargeFullMah > 500 && chargeFullDesignMah > 500) {
            ((chargeFullMah.toFloat() / chargeFullDesignMah.toFloat()) * 100f).coerceIn(1f, 120f)
        } else 0f
}

data class BatteryStatsSnapshot(
    val chargingPoints: List<BatteryGraphPoint> = emptyList(),
    val chargingEnergyWh: Float = 0f,
    val chargingDurationSec: Long = 0L,
    val dischargePoints: List<BatteryGraphPoint> = emptyList(),
    val dischargeDurationSec: Long = 0L,
    val dischargeAvgPowerW: Float = 0f,
    val dischargeEnergyWh: Float = 0f,
    val appScenes: List<AppPowerScene> = emptyList()
)

/**
 * Kernel-level Battery & Power Statistics Engine:
 * - Computes exact decimal true battery % (`charge_counter / charge_full * 100`, `capacity_raw`, `soc_decimal`)
 *   matching kernel fuel-gauge telemetry (e.g. `68.4%` when Android status bar rounds to `70%`).
 * - Tracks live Charging curves (Power/Time, Capacity/Time, Temp/Time + cumulative Wh) and
 *   Discharge / Power Monitor curves + per-app power consumption scenes with zero extra shell calls.
 * - Parses raw `$ bms/uevent` & `battery/uevent` for hardware fuel-gauge diagnostics.
 */
object BatteryStatsEngine {
    private const val MAX_POINTS = 900
    private val _stats = MutableStateFlow(BatteryStatsSnapshot())
    val stats: StateFlow<BatteryStatsSnapshot> = _stats.asStateFlow()

    private val lock = Any()
    private val chgBuf = ArrayDeque<BatteryGraphPoint>(MAX_POINTS)
    private val disBuf = ArrayDeque<BatteryGraphPoint>(MAX_POINTS)
    private val appMap = LinkedHashMap<String, AppPowerScene>(24)

    private var lastTickMs: Long = 0L
    private var wasCharging: Boolean? = null
    private var chgStartMs: Long = 0L
    private var chgEnergyWh: Double = 0.0
    private var disStartMs: Long = 0L
    private var disEnergyWh: Double = 0.0
    private var disPowerSum: Double = 0.0
    private var disSamples: Long = 0L
    private var lastSaveMs: Long = 0L
    private var loadedFromDisk = false

    fun computeTrueKernelPercent(
        androidPct: Int,
        batMap: Map<String, String>,
        androidChargeCounterUah: Long = 0L
    ): QuadrupleBatMetrics {
        val ccRaw = batMap["cc"]?.toLongOrNull()
            ?: batMap["cc_bms"]?.toLongOrNull()
            ?: androidChargeCounterUah
        val cfRaw = batMap["cf"]?.toLongOrNull() ?: 0L
        val cfdRaw = batMap["cfd"]?.toLongOrNull() ?: 0L

        fun toMah(raw: Long): Int = when {
            raw <= 0L -> 0
            raw > 50_000L -> (raw / 1000L).toInt()
            else -> raw.toInt()
        }

        val ccMah = toMah(ccRaw)
        val cfMah = toMah(cfRaw)
        val cfdMah = toMah(cfdRaw)

        // Priority 1: Direct kernel coulomb-counter ratio (`charge_counter / charge_full`)
        val refFull = when {
            cfMah in 1000..15000 -> cfMah
            cfdMah in 1000..15000 -> cfdMah
            else -> 0
        }
        var truePct = -1f
        if (ccMah > 0 && refFull > 0) {
            val ratio = (ccMah.toFloat() / refFull.toFloat()) * 100f
            if (ratio in 0.1f..105f && abs(ratio - androidPct.toFloat()) <= 15f) {
                truePct = ratio.coerceIn(0f, 100f)
            }
        }

        // Priority 2: Kernel `capacity_raw` (e.g. 6840 -> 68.40% or 684 -> 68.4%)
        if (truePct < 0f) {
            val capRaw = batMap["cap_raw"]?.toFloatOrNull()
            if (capRaw != null && capRaw > 0f) {
                val cand = when {
                    capRaw > 1000f -> capRaw / 100f
                    capRaw > 100f -> capRaw / 10f
                    else -> capRaw
                }
                if (cand in 0.1f..100f) truePct = cand
            }
        }

        // Priority 3: Xiaomi / MTK `soc_decimal` (0..99 hundredths added to integer capacity)
        if (truePct < 0f) {
            val dec = batMap["soc_dec"]?.toIntOrNull()
            if (dec != null && dec in 0..99 && androidPct in 0..100) {
                truePct = (androidPct + dec / 100f).coerceIn(0f, 100f)
            }
        }

        if (truePct < 0f) {
            truePct = androidPct.coerceIn(0, 100).toFloat()
        }

        return QuadrupleBatMetrics(
            truePercent = truePct,
            fullMah = cfMah,
            designMah = cfdMah,
            chargeCounterMah = ccMah
        )
    }

    data class QuadrupleBatMetrics(
        val truePercent: Float,
        val fullMah: Int,
        val designMah: Int,
        val chargeCounterMah: Int
    )

    private fun storeFile(context: Context): File = File(context.filesDir, "battery_stats_v1.json")

    fun ensureLoaded(context: Context) {
        synchronized(lock) {
            if (loadedFromDisk) return
            loadedFromDisk = true
            try {
                val f = storeFile(context)
                if (!f.exists() || f.length() < 10L) return
                val root = JSONObject(f.readText())
                chgEnergyWh = root.optDouble("chgEnergyWh", 0.0)
                disEnergyWh = root.optDouble("disEnergyWh", 0.0)
                disPowerSum = root.optDouble("disPowerSum", 0.0)
                disSamples = root.optLong("disSamples", 0L)
                root.optJSONArray("chg")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        chgBuf.addLast(
                            BatteryGraphPoint(
                                o.optLong("t", 0L),
                                o.optDouble("w", 0.0).toFloat(),
                                o.optDouble("p", 0.0).toFloat(),
                                o.optDouble("c", 0.0).toFloat()
                            )
                        )
                    }
                }
                root.optJSONArray("dis")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        disBuf.addLast(
                            BatteryGraphPoint(
                                o.optLong("t", 0L),
                                o.optDouble("w", 0.0).toFloat(),
                                o.optDouble("p", 0.0).toFloat(),
                                o.optDouble("c", 0.0).toFloat()
                            )
                        )
                    }
                }
                root.optJSONArray("apps")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val pkg = o.optString("pkg", "")
                        if (pkg.isBlank()) continue
                        appMap[pkg] = AppPowerScene(
                            packageName = pkg,
                            sampleCount = o.optInt("n", 1).coerceAtLeast(1),
                            totalPowerW = o.optDouble("pw", 0.0),
                            totalTempC = o.optDouble("tc", 0.0),
                            maxTempC = o.optDouble("mx", 0.0).toFloat(),
                            durationSec = o.optLong("d", 0L)
                        )
                    }
                }
                publishLocked()
            } catch (_: Throwable) {}
        }
    }

    fun recordTick(context: Context, s: LiveTelemetry) {
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val dtSec = if (lastTickMs > 0L) ((now - lastTickMs) / 1000.0).coerceIn(0.2, 5.0) else 1.0
            lastTickMs = now

            val statusLow = s.bypass.reportedStatus.lowercase()
            val isCharging = (s.bypass.chargerPlugged || statusLow.contains("charging")) &&
                !statusLow.contains("discharging") && !s.bypass.bypassActive
            val truePct = if (s.batteryTruePercent > 0.1f) s.batteryTruePercent else s.batteryPercent.toFloat()
            val tempC = s.thermals.batteryC
            val powerAbs = if (isCharging && s.bypass.cableDrawW > 0.5f) {
                s.bypass.cableDrawW
            } else {
                abs(s.powerWatts)
            }

            if (isCharging) {
                if (wasCharging != true) {
                    // Fresh charging session started
                    chgBuf.clear()
                    chgStartMs = now
                    chgEnergyWh = 0.0
                }
                val elSec = if (chgStartMs > 0L) (now - chgStartMs) / 1000L else (chgBuf.lastOrNull()?.elapsedSec ?: 0L) + dtSec.toLong()
                chgEnergyWh += (powerAbs.toDouble() * dtSec) / 3600.0
                if (chgBuf.isEmpty() || elSec - chgBuf.last().elapsedSec >= 2L) {
                    chgBuf.addLast(BatteryGraphPoint(elSec, powerAbs, truePct, tempC))
                    while (chgBuf.size > MAX_POINTS) chgBuf.removeFirst()
                }
            } else {
                if (disStartMs == 0L) {
                    disStartMs = now - ((disBuf.lastOrNull()?.elapsedSec ?: 0L) * 1000L)
                }
                val elSec = ((now - disStartMs) / 1000L).coerceAtLeast(0L)
                if (powerAbs in 0.05f..45f) {
                    disEnergyWh += (powerAbs.toDouble() * dtSec) / 3600.0
                    disPowerSum += powerAbs.toDouble()
                    disSamples++
                }
                if (disBuf.isEmpty() || elSec - disBuf.last().elapsedSec >= 3L) {
                    disBuf.addLast(BatteryGraphPoint(elSec, powerAbs, truePct, tempC))
                    while (disBuf.size > MAX_POINTS) disBuf.removeFirst()
                }

                // Track per-app foreground power consumption
                val pkg = s.foregroundPackage.ifBlank { "android" }
                if (pkg != "display.vsync" && pkg != "unknown.app") {
                    val prev = appMap[pkg]
                    if (prev == null) {
                        appMap[pkg] = AppPowerScene(
                            packageName = pkg,
                            sampleCount = 1,
                            totalPowerW = powerAbs.toDouble(),
                            totalTempC = tempC.toDouble(),
                            maxTempC = tempC,
                            durationSec = dtSec.toLong().coerceAtLeast(1L)
                        )
                    } else {
                        appMap[pkg] = prev.copy(
                            sampleCount = prev.sampleCount + 1,
                            totalPowerW = prev.totalPowerW + powerAbs.toDouble(),
                            totalTempC = prev.totalTempC + tempC.toDouble(),
                            maxTempC = maxOf(prev.maxTempC, tempC),
                            durationSec = prev.durationSec + dtSec.toLong().coerceAtLeast(1L)
                        )
                    }
                }
            }

            wasCharging = isCharging
            publishLocked()

            if (now - lastSaveMs >= 30_000L) {
                lastSaveMs = now
                persistLocked(context)
            }
        }
    }

    fun clearChargingStats(context: Context) {
        synchronized(lock) {
            chgBuf.clear()
            chgStartMs = System.currentTimeMillis()
            chgEnergyWh = 0.0
            publishLocked()
            persistLocked(context)
        }
    }

    fun clearPowerStats(context: Context) {
        synchronized(lock) {
            disBuf.clear()
            appMap.clear()
            disStartMs = System.currentTimeMillis()
            disEnergyWh = 0.0
            disPowerSum = 0.0
            disSamples = 0L
            publishLocked()
            persistLocked(context)
        }
    }

    private fun publishLocked() {
        val avgDisW = if (disSamples > 0L) (disPowerSum / disSamples).toFloat() else 0f
        _stats.value = BatteryStatsSnapshot(
            chargingPoints = chgBuf.toList(),
            chargingEnergyWh = chgEnergyWh.toFloat(),
            chargingDurationSec = chgBuf.lastOrNull()?.elapsedSec ?: 0L,
            dischargePoints = disBuf.toList(),
            dischargeDurationSec = disBuf.lastOrNull()?.elapsedSec ?: 0L,
            dischargeAvgPowerW = avgDisW,
            dischargeEnergyWh = disEnergyWh.toFloat(),
            appScenes = appMap.values.sortedByDescending { it.durationSec }.take(24)
        )
    }

    private fun persistLocked(context: Context) {
        try {
            val root = JSONObject().apply {
                put("chgEnergyWh", chgEnergyWh)
                put("disEnergyWh", disEnergyWh)
                put("disPowerSum", disPowerSum)
                put("disSamples", disSamples)
                put("chg", JSONArray().apply {
                    for (p in chgBuf.takeLast(300)) {
                        put(JSONObject().put("t", p.elapsedSec).put("w", p.powerW.toDouble()).put("p", p.truePercent.toDouble()).put("c", p.tempC.toDouble()))
                    }
                })
                put("dis", JSONArray().apply {
                    for (p in disBuf.takeLast(300)) {
                        put(JSONObject().put("t", p.elapsedSec).put("w", p.powerW.toDouble()).put("p", p.truePercent.toDouble()).put("c", p.tempC.toDouble()))
                    }
                })
                put("apps", JSONArray().apply {
                    for (a in appMap.values.sortedByDescending { it.durationSec }.take(20)) {
                        put(JSONObject().put("pkg", a.packageName).put("n", a.sampleCount).put("pw", a.totalPowerW).put("tc", a.totalTempC).put("mx", a.maxTempC.toDouble()).put("d", a.durationSec))
                    }
                })
            }
            storeFile(context).writeText(root.toString())
        } catch (_: Throwable) {}
    }

    /** Reads raw `$ bms/uevent` (or `battery/uevent`) fuel-gauge fields directly from kernel sysfs. */
    fun readFuelGaugeUevent(): FuelGaugeUevent {
        val candidates = listOf(
            "/sys/class/power_supply/bms/uevent",
            "/sys/class/power_supply/battery/uevent",
            "/sys/class/power_supply/google_battery/uevent",
            "/sys/class/power_supply/max1720x_battery/uevent"
        )
        val hasPriv = RootShell.activeMode() != PrivilegeMode.BASIC
        var bestPath = ""
        var rawText = ""
        for (p in candidates) {
            val txt = if (hasPriv) {
                RootShell.readFile(p)
            } else {
                try { File(p).takeIf { it.canRead() }?.readText().orEmpty() } catch (_: Throwable) { "" }
            }
            if (txt.contains("POWER_SUPPLY_")) {
                bestPath = p
                rawText = txt
                // Prefer bms if it has full/design capacity, otherwise also merge battery/uevent below
                if (p.contains("/bms/") && txt.contains("CHARGE_FULL")) break
                if (p.contains("/battery/")) break
            }
        }
        // Merge battery/uevent if we read bms/uevent and some keys (like TECHNOLOGY/MODEL_NAME) live in battery/uevent
        val extraText = if (bestPath.contains("/bms/") && hasPriv) {
            RootShell.readFile("/sys/class/power_supply/battery/uevent")
        } else ""

        val kv = LinkedHashMap<String, String>()
        for (blob in listOf(extraText, rawText)) {
            for (line in blob.lines()) {
                val eq = line.indexOf('=')
                if (eq > 0) {
                    kv[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
                }
            }
        }
        if (kv.isEmpty()) return FuelGaugeUevent()

        fun toMah(raw: Long): Int = when {
            raw <= 0L -> 0
            raw > 50_000L -> (raw / 1000L).toInt()
            else -> raw.toInt()
        }
        val curRaw = kv["POWER_SUPPLY_CURRENT_NOW"]?.toLongOrNull() ?: 0L
        val curMa = if (abs(curRaw) > 20_000L) (curRaw / 1000L).toInt() else curRaw.toInt()
        val vRaw = kv["POWER_SUPPLY_VOLTAGE_NOW"]?.toLongOrNull() ?: 0L
        val voltV = when {
            vRaw > 100_000L -> vRaw / 1_000_000f
            vRaw > 1_000L -> vRaw / 1_000f
            else -> vRaw.toFloat()
        }
        val cap = kv["POWER_SUPPLY_CAPACITY"]?.toIntOrNull() ?: 0
        val tempRaw = kv["POWER_SUPPLY_TEMP"]?.toIntOrNull() ?: 0
        val cfMah = toMah(kv["POWER_SUPPLY_CHARGE_FULL"]?.toLongOrNull() ?: 0L)
        val cfdMah = toMah(kv["POWER_SUPPLY_CHARGE_FULL_DESIGN"]?.toLongOrNull() ?: 0L)
        val ccMah = toMah(kv["POWER_SUPPLY_CHARGE_COUNTER"]?.toLongOrNull() ?: kv["POWER_SUPPLY_CHARGE_NOW"]?.toLongOrNull() ?: 0L)
        val cyc = kv["POWER_SUPPLY_CYCLE_COUNT"]?.toIntOrNull() ?: -1
        val model = kv["POWER_SUPPLY_MODEL_NAME"] ?: kv["POWER_SUPPLY_NAME"] ?: ""
        val tech = kv["POWER_SUPPLY_TECHNOLOGY"] ?: "Li-poly"

        val prettyLines = kv.entries.take(24).map { "${it.key.removePrefix("POWER_SUPPLY_")} = ${it.value}" }
        return FuelGaugeUevent(
            sourcePath = bestPath.removePrefix("/sys/class/power_supply/"),
            modelName = model,
            technology = tech,
            currentMa = curMa,
            voltageV = voltV,
            capacityPct = cap,
            tempC = if (tempRaw != 0) tempRaw / 10f else 0f,
            chargeFullMah = cfMah,
            chargeFullDesignMah = cfdMah,
            chargeCounterMah = ccMah,
            cycleCount = cyc,
            rawLines = prettyLines
        )
    }
}
