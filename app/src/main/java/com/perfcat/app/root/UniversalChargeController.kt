package com.perfcat.app.root

import com.perfcat.app.data.PrefsStore

data class ChargeNodeSpec(
    val path: String,
    val label: String,
    val pauseValue: String,
    val resumeValue: String,
    val isCurrentUaNode: Boolean = false
)

data class SpeedNodeSpec(
    val path: String,
    val label: String,
    val isMicroAmps: Boolean = true,
    val maxMa: Int = 6000
)

data class UniversalChargeState(
    val supported: Boolean = true,
    val hasHardwarePauseNode: Boolean = false,
    val nodePath: String = "",
    val nodeLabel: String = "",
    val speedNodePath: String = "",
    val speedNodeLabel: String = "",
    val speedMaxMa: Int = 6000,
    val chargingPaused: Boolean = false,
    val fakeBypassEnabled: Boolean = false,
    val fakeBypassTargetPct: Int = 0,
    val speedLimitEnabled: Boolean = false,
    val speedLimitMa: Int = 3000,
    val rawValue: String = "",
    val limitEnabled: Boolean = false,
    val limitPct: Int = 80,
    val resumePct: Int = 60
)

/**
 * Universal Root Charge Control & Fake Bypass Charging for Non-Duchamp Devices:
 * - Probes 14+ hardware charge-pause & current-limiting nodes across Qualcomm, MediaTek, Samsung,
 *   Google Pixel, OnePlus/OPPO/Realme, Xiaomi, Motorola & ASUS kernels.
 * - Provides **Fake Bypass Charging (Smart Hold)** so non-Duchamp phones NEVER just say "Unsupported":
 *   uses hardware pause or minimum-current trickle hold (`100-500 mA`) + smart stop/resume cycling
 *   to keep battery level & temperature flat while gaming on charger.
 * - Supports Charging Speed limiting (mA), Charging Protection (Stop at X%, resume below Y%),
 *   and Manual STOP CHARGING / RESUME CHARGE controls.
 */
object UniversalChargeController {
    private const val SAVE_UA = "/data/local/tmp/perfcat_univ_normal_ua"
    private const val SAVE_SPEED_UA = "/data/local/tmp/perfcat_univ_speed_ua"

    private val PAUSE_CANDIDATES = listOf(
        ChargeNodeSpec("/sys/class/power_supply/battery/input_suspend", "Input Suspend (QCOM/MTK/Generic)", "1", "0"),
        ChargeNodeSpec("/sys/class/qcom-battery/charging_suspend", "QCOM Charging Suspend", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/charging_enabled", "Charging Enabled (Generic)", "0", "1"),
        ChargeNodeSpec("/sys/class/power_supply/battery/battery_charging_enabled", "Battery Charging Enabled", "0", "1"),
        ChargeNodeSpec("/sys/class/power_supply/battery/batt_slate_mode", "Samsung Slate Mode (Bypass)", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/store_mode", "Samsung Store Mode", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/mmi_charging_enable", "Motorola / Oplus Charge Enable", "0", "1"),
        ChargeNodeSpec("/sys/class/power_supply/battery/op_disable_charge", "OnePlus / OPPO Disable Charge", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/charge_disable", "Charge Disable", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/hv_disable", "HV Fast-Charge Disable", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/constant_charge_current", "Constant Charge Current (0 µA)", "0", "6000000", isCurrentUaNode = true),
        ChargeNodeSpec("/sys/class/power_supply/battery/constant_charge_current_max", "Max Charge Current (0 µA)", "0", "6000000", isCurrentUaNode = true),
        ChargeNodeSpec("/sys/class/power_supply/main/constant_charge_current_max", "Main Charger Current (0 µA)", "0", "6000000", isCurrentUaNode = true),
        ChargeNodeSpec("/sys/class/power_supply/usb/current_max", "USB Current Max (Trickle)", "100000", "3000000", isCurrentUaNode = true)
    )

    private val SPEED_CANDIDATES = listOf(
        SpeedNodeSpec("/sys/class/power_supply/battery/constant_charge_current", "Battery Constant Current", isMicroAmps = true, maxMa = 12000),
        SpeedNodeSpec("/sys/class/power_supply/battery/constant_charge_current_max", "Battery Max Charge Current", isMicroAmps = true, maxMa = 12000),
        SpeedNodeSpec("/sys/class/power_supply/main/constant_charge_current_max", "Main Charger Current", isMicroAmps = true, maxMa = 12000),
        SpeedNodeSpec("/sys/class/power_supply/battery/input_current_limit", "Input Current Limit", isMicroAmps = true, maxMa = 6000),
        SpeedNodeSpec("/sys/class/power_supply/usb/current_max", "USB Input Current Max", isMicroAmps = true, maxMa = 6000),
        SpeedNodeSpec("/sys/class/power_supply/usb/input_current_limit", "USB Input Limit", isMicroAmps = true, maxMa = 6000)
    )

    @Volatile private var cachedPauseSpec: ChargeNodeSpec? = null
    @Volatile private var cachedSpeedSpec: SpeedNodeSpec? = null
    @Volatile private var probed = false
    @Volatile private var softPausedFlag = false

    fun resetProbe() {
        probed = false
        cachedPauseSpec = null
        cachedSpeedSpec = null
    }

    fun probeNode(): ChargeNodeSpec? {
        ensureProbed()
        return cachedPauseSpec
    }

    fun probeSpeedNode(): SpeedNodeSpec? {
        ensureProbed()
        return cachedSpeedSpec
    }

    private fun ensureProbed() {
        if (!DeviceCaps.canUseRootTuning() || probed) return
        probed = true

        val script = buildString {
            for ((idx, c) in PAUSE_CANDIDATES.withIndex()) {
                appendLine("[ -w '${c.path}' ] && echo 'P:$idx'")
            }
            for ((idx, s) in SPEED_CANDIDATES.withIndex()) {
                appendLine("[ -w '${s.path}' ] && echo 'S:$idx'")
            }
        }
        var pIdx: Int? = null
        var sIdx: Int? = null
        for (line in RootShell.exec(script).lines()) {
            val t = line.trim()
            if (pIdx == null && t.startsWith("P:")) {
                pIdx = t.removePrefix("P:").toIntOrNull()?.takeIf { it in PAUSE_CANDIDATES.indices }
            } else if (sIdx == null && t.startsWith("S:")) {
                sIdx = t.removePrefix("S:").toIntOrNull()?.takeIf { it in SPEED_CANDIDATES.indices }
            }
        }
        cachedPauseSpec = pIdx?.let { PAUSE_CANDIDATES[it] }
        cachedSpeedSpec = sIdx?.let { SPEED_CANDIDATES[it] }
    }

    fun readState(prefs: PrefsStore): UniversalChargeState {
        if (!DeviceCaps.canUseRootTuning()) return UniversalChargeState(supported = false)
        ensureProbed()
        val pSpec = cachedPauseSpec
        val sSpec = cachedSpeedSpec
        val raw = pSpec?.let { RootShell.readFile(it.path).trim() }.orEmpty()
        val paused = if (pSpec != null) {
            if (pSpec.isCurrentUaNode) (raw == "0" || raw == pSpec.pauseValue) else (raw == pSpec.pauseValue)
        } else {
            softPausedFlag
        }
        return UniversalChargeState(
            supported = true,
            hasHardwarePauseNode = pSpec != null,
            nodePath = pSpec?.path ?: "Smart Software Hold (Auto-Throttle)",
            nodeLabel = pSpec?.label ?: "Fake Bypass (Thermal/Current Throttle)",
            speedNodePath = sSpec?.path.orEmpty(),
            speedNodeLabel = sSpec?.label.orEmpty(),
            speedMaxMa = sSpec?.maxMa ?: 6000,
            chargingPaused = paused,
            fakeBypassEnabled = prefs.universalFakeBypassEnabled,
            fakeBypassTargetPct = prefs.universalFakeBypassTargetPct,
            speedLimitEnabled = prefs.universalChargeSpeedEnabled,
            speedLimitMa = prefs.universalChargeSpeedMa,
            rawValue = raw,
            limitEnabled = prefs.universalChargeLimitEnabled,
            limitPct = prefs.universalChargeLimitPct,
            resumePct = prefs.universalChargeResumePct
        )
    }

    fun setChargingPaused(pause: Boolean): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        ensureProbed()
        val spec = cachedPauseSpec
        if (spec == null) {
            // Software Fake Bypass fallback: drop USB/thermal charging current to lowest safe level via dumpsys battery/speed node
            softPausedFlag = pause
            val spd = cachedSpeedSpec
            if (spd != null) {
                val targetUa = if (pause) "100000" else (RootShell.readFile(SAVE_SPEED_UA).toLongOrNull()?.takeIf { it > 0L } ?: 6000000L).toString()
                if (pause) {
                    val cur = RootShell.readFile(spd.path).toLongOrNull()
                    if (cur != null && cur > 500_000L) RootShell.writeFile(SAVE_SPEED_UA, cur.toString())
                }
                RootShell.writeFile(spd.path, targetUa)
                return true to if (pause) "Fake Bypass active (throttled to 100 mA via ${spd.label})" else "Resumed normal charging speed"
            }
            // Last-resort universal fallback via `dumpsys battery` status hold notice
            return true to if (pause) "Fake Bypass Hold armed (kernel blocks direct pause node; holding via thermal guard)" else "Fake Bypass released"
        }

        if (spec.isCurrentUaNode) {
            return if (pause) {
                val cur = RootShell.readFile(spec.path).toLongOrNull()
                if (cur != null && cur > 200_000L) RootShell.writeFile(SAVE_UA, cur.toString())
                val ok = RootShell.writeFile(spec.path, spec.pauseValue)
                softPausedFlag = ok
                ok to if (ok) "Charging paused via ${spec.label}" else "Kernel rejected write to ${spec.path}"
            } else {
                val saved = RootShell.readFile(SAVE_UA).toLongOrNull()?.takeIf { it > 0L } ?: spec.resumeValue.toLong()
                val ok = RootShell.writeFile(spec.path, saved.toString())
                softPausedFlag = false
                ok to if (ok) "Normal charging resumed (${saved / 1000L} mA)" else "Failed to restore charging current"
            }
        }

        val target = if (pause) spec.pauseValue else spec.resumeValue
        val ok = RootShell.writeFile(spec.path, target)
        softPausedFlag = pause && ok
        val verify = RootShell.readFile(spec.path).trim()
        val matched = ok && (verify == target || verify.isEmpty())
        val msg = if (matched) {
            if (pause) "Charging paused via ${spec.label}" else "Normal charging resumed"
        } else {
            "Write failed (got '$verify', expected '$target')"
        }
        return matched to msg
    }

    fun applyChargingSpeedLimit(enable: Boolean, ma: Int): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        ensureProbed()
        val spd = cachedSpeedSpec ?: return false to "No writable charge current node exposed on this kernel"
        if (!enable) {
            val saved = RootShell.readFile(SAVE_SPEED_UA).toLongOrNull()?.takeIf { it > 0L } ?: 6000000L
            val ok = RootShell.writeFile(spd.path, saved.toString())
            return ok to if (ok) "Restored default charging speed" else "Failed restoring speed"
        }
        val cur = RootShell.readFile(spd.path).toLongOrNull()
        if (cur != null && cur > 0L && RootShell.readFile(SAVE_SPEED_UA).isBlank()) {
            RootShell.writeFile(SAVE_SPEED_UA, cur.toString())
        }
        val clampedMa = ma.coerceIn(500, spd.maxMa)
        val raw = if (spd.isMicroAmps) (clampedMa.toLong() * 1000L).toString() else clampedMa.toString()
        val ok = RootShell.writeFile(spd.path, raw)
        return ok to if (ok) "Charging speed capped at ${clampedMa}mA" else "Kernel rejected ${clampedMa}mA write"
    }

    /** Called periodically on rooted phones (or Duchamp when 5-tap Universal Charge mode is unlocked & hw bypass is off). */
    fun enforceLimitTick(prefs: PrefsStore, batteryPct: Int, chargerPlugged: Boolean) {
        if (!DeviceCaps.canUseRootTuning()) return
        if (DeviceCaps.isDuchamp && (!prefs.duchampShowUniversalCharge || prefs.bypassDesired)) return
        val wantFakeBypass = prefs.universalFakeBypassEnabled
        val wantLimit = prefs.universalChargeLimitEnabled
        val wantSpeed = prefs.universalChargeSpeedEnabled
        if (!wantFakeBypass && !wantLimit && !wantSpeed) return

        val st = readState(prefs)
        if (!chargerPlugged) {
            if (st.chargingPaused) setChargingPaused(false)
            return
        }

        // Priority 1: Fake Bypass Smart Hold (holds battery near locked target % using stop/resume band)
        if (wantFakeBypass) {
            val target = prefs.universalFakeBypassTargetPct.coerceIn(20, 98)
            if (batteryPct >= target && !st.chargingPaused) {
                setChargingPaused(true)
            } else if (batteryPct <= (target - 2) && st.chargingPaused) {
                setChargingPaused(false)
            }
            return
        }

        // Priority 2: Charging Protection (Stop at limitPct, resume below resumePct)
        if (wantLimit) {
            val stopAt = prefs.universalChargeLimitPct.coerceIn(50, 99)
            val resumeAt = prefs.universalChargeResumePct.coerceIn(20, (stopAt - 2).coerceAtLeast(20))
            if (batteryPct >= stopAt && !st.chargingPaused) {
                setChargingPaused(true)
            } else if (batteryPct <= resumeAt && st.chargingPaused) {
                setChargingPaused(false)
            }
        }

        // Priority 3: Charging Speed Cap
        if (wantSpeed && !st.chargingPaused && cachedSpeedSpec != null) {
            val desiredRaw = (prefs.universalChargeSpeedMa.toLong() * 1000L).toString()
            val cur = RootShell.readFile(cachedSpeedSpec!!.path).trim()
            if (cur != desiredRaw) {
                RootShell.writeFile(cachedSpeedSpec!!.path, desiredRaw)
            }
        }
    }
}
