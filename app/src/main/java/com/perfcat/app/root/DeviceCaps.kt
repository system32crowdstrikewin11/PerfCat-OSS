package com.perfcat.app.root

import android.os.Build

enum class PrivilegeMode {
    NONE,
    SHIZUKU,
    ROOT
}

object DeviceCaps {
    /**
     * True when running on POCO X6 Pro / Redmi K70E (codename duchamp, model 2311DRK48*).
     * All device-specific MT6897 & Duchamp Bypass Charging features unlock automatically
     * on duchamp when Root mode is active.
     */
    val isDuchamp: Boolean by lazy {
        val dev = Build.DEVICE.lowercase()
        val prod = Build.PRODUCT.lowercase()
        val model = Build.MODEL.uppercase()
        val board = Build.BOARD.lowercase()
        dev == "duchamp" || dev.contains("duchamp") ||
            prod.contains("duchamp") || board == "duchamp" ||
            model.startsWith("2311DRK48")
    }

    val deviceCodename: String
        get() = Build.DEVICE.ifBlank { Build.MODEL }

    fun activeMode(): PrivilegeMode = RootShell.activeMode()

    fun isRootMode(): Boolean = activeMode() == PrivilegeMode.ROOT

    fun isShizukuMode(): Boolean = activeMode() == PrivilegeMode.SHIZUKU

    fun hasAnyPrivilege(): Boolean = activeMode() != PrivilegeMode.NONE

    /** Full root tuning (CPU/GPU/ZRAM/UFS/Cpusets/Hotplug). Disabled in Shizuku mode. */
    fun canUseRootTuning(): Boolean = isRootMode()

    /**
     * Duchamp-specific hardware features (Bypass Charging, tmpfs spoofs, Bypass Guardian Daemon,
     * FCC tiers, Xiaomi thermal sconfig override, MT6897 DDR reference steps).
     * Unlocked ONLY on duchamp + Root mode.
     */
    fun canUseDuchampFeatures(): Boolean = isRootMode() && isDuchamp

    /** Non-root Shizuku & Root tools: FPS meter/recorder, Overlays, Overview, Process Mgr, Refresh Rate, App Freezer. */
    fun canUseShellTools(): Boolean = hasAnyPrivilege()
}
