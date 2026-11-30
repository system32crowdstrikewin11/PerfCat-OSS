package com.perfcat.app.root

import com.perfcat.app.data.PrefsStore

data class ChargeNodeSpec(
    val path: String,
    val label: String,
    val pauseValue: String,
    val resumeValue: String,
    val isCurrentUaNode: Boolean = false
)

data class UniversalChargeState(
    val supported: Boolean = false,
    val nodePath: String = "",
    val nodeLabel: String = "",
    val chargingPaused: Boolean = false,
    val rawValue: String = "",
    val limitEnabled: Boolean = false,
    val limitPct: Int = 80
)

/**
 * Universal Root Charge Control / Bypass Charging fallback for non-Duchamp devices
 * (Qualcomm, MediaTek Helio/Dimensity, Samsung Exynos, Google Pixel, OnePlus/OPPO/Realme, Motorola).
 * Duchamp devices continue to use the dedicated Duchamp BypassController with tmpfs spoofs & Guardian Daemon.
 */
object UniversalChargeController {
    private const val SAVE_UA = "/data/local/tmp/perfcat_univ_normal_ua"

    private val CANDIDATES = listOf(
        ChargeNodeSpec("/sys/class/power_supply/battery/input_suspend", "Input Suspend (Generic/QCOM/MTK)", "1", "0"),
        ChargeNodeSpec("/sys/class/qcom-battery/charging_suspend", "QCOM Charging Suspend", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/charging_enabled", "Charging Enabled (Generic)", "0", "1"),
        ChargeNodeSpec("/sys/class/power_supply/battery/battery_charging_enabled", "Battery Charging Enabled", "0", "1"),
        ChargeNodeSpec("/sys/class/power_supply/battery/batt_slate_mode", "Samsung Slate Mode (Bypass)", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/store_mode", "Samsung Store Mode", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/mmi_charging_enable", "Motorola/Oplus Charge Enable", "0", "1"),
        ChargeNodeSpec("/sys/class/power_supply/battery/op_disable_charge", "OnePlus/OPPO Disable Charge", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/charge_disable", "Charge Disable", "1", "0"),
        ChargeNodeSpec("/sys/class/power_supply/battery/constant_charge_current", "Constant Charge Current (0 uA)", "0", "6000000", isCurrentUaNode = true)
    )

    @Volatile private var cachedSpec: ChargeNodeSpec? = null
    @Volatile private var probed = false

    fun resetProbe() {
        probed = false
        cachedSpec = null
    }

    fun probeNode(): ChargeNodeSpec? {
        if (!DeviceCaps.canUseRootTuning()) return null
        if (probed) return cachedSpec
        probed = true

        val script = buildString {
            for ((idx, c) in CANDIDATES.withIndex()) {
                appendLine("[ -w '${c.path}' ] && echo '$idx'")
            }
        }
        val firstIdx = RootShell.exec(script).lines()
            .mapNotNull { it.trim().toIntOrNull() }
            .firstOrNull { it in CANDIDATES.indices }
        cachedSpec = firstIdx?.let { CANDIDATES[it] }
        return cachedSpec
    }

    fun readState(prefs: PrefsStore): UniversalChargeState {
        if (!DeviceCaps.canUseRootTuning()) return UniversalChargeState()
        val spec = probeNode() ?: return UniversalChargeState(supported = false)
        val raw = RootShell.readFile(spec.path).trim()
        val paused = if (spec.isCurrentUaNode) {
            raw == "0"
        } else {
            raw == spec.pauseValue
        }
        return UniversalChargeState(
            supported = true,
            nodePath = spec.path,
            nodeLabel = spec.label,
            chargingPaused = paused,
            rawValue = raw,
            limitEnabled = prefs.universalChargeLimitEnabled,
            limitPct = prefs.universalChargeLimitPct
        )
    }

    fun setChargingPaused(pause: Boolean): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val spec = probeNode() ?: return false to "No writable charge control node found on this kernel"

        if (spec.isCurrentUaNode) {
            return if (pause) {
                val cur = RootShell.readFile(spec.path).toLongOrNull()
                if (cur != null && cur > 0L) RootShell.writeFile(SAVE_UA, cur.toString())
                val ok = RootShell.writeFile(spec.path, "0")
                ok to if (ok) "Charging paused (0 uA)" else "Kernel rejected write to ${spec.path}"
            } else {
                val saved = RootShell.readFile(SAVE_UA).toLongOrNull()?.takeIf { it > 0L } ?: 6000000L
                val ok = RootShell.writeFile(spec.path, saved.toString())
                ok to if (ok) "Charging resumed ($saved uA)" else "Failed to restore charging current"
            }
        }

        val target = if (pause) spec.pauseValue else spec.resumeValue
        val ok = RootShell.writeFile(spec.path, target)
        val verify = RootShell.readFile(spec.path).trim()
        val matched = ok && (verify == target || verify.isEmpty())
        val msg = if (matched) {
            if (pause) "Charging paused via ${spec.label}" else "Normal charging resumed"
        } else {
            "Write failed (got '$verify', expected '$target')"
        }
        return matched to msg
    }

    /** Called periodically on non-Duchamp rooted phones to enforce Universal Charge Limit cleanly. */
    fun enforceLimitTick(prefs: PrefsStore, batteryPct: Int, chargerPlugged: Boolean) {
        if (!DeviceCaps.canUseRootTuning() || DeviceCaps.isDuchamp) return
        if (!prefs.universalChargeLimitEnabled) return
        val spec = probeNode() ?: return
        val st = readState(prefs)
        if (!chargerPlugged) {
            if (st.chargingPaused) setChargingPaused(false)
            return
        }
        val lim = prefs.universalChargeLimitPct
        if (batteryPct >= lim && !st.chargingPaused) {
            setChargingPaused(true)
        } else if (batteryPct <= (lim - 3) && st.chargingPaused) {
            setChargingPaused(false)
        }
    }
}
