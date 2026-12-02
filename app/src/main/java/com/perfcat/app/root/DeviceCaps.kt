package com.perfcat.app.root

import android.os.Build

enum class PrivilegeMode {
    BASIC,
    ADB,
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

    /** True on Xiaomi / Redmi / POCO hardware (including AOSP custom ROMs on Xiaomi devices). */
    val isXiaomi: Boolean by lazy {
        val mfr = Build.MANUFACTURER.lowercase()
        val brand = Build.BRAND.lowercase()
        isDuchamp ||
            mfr.contains("xiaomi") || mfr.contains("redmi") || mfr.contains("poco") ||
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") ||
            java.io.File("/sys/class/thermal/thermal_message/sconfig").exists()
    }

    fun canUseMiThermal(): Boolean = isRootMode() && isXiaomi

    val deviceCodename: String
        get() = Build.DEVICE.ifBlank { Build.MODEL }

    /** API 24-safe SoC model reader (Build.SOC_MODEL requires API 31+). */
    fun safeBuildSocModel(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty().takeUnless { it.equals("unknown", ignoreCase = true) }.orEmpty()
        } else {
            ""
        }
    }

    fun activeMode(): PrivilegeMode = RootShell.activeMode()

    fun isRootMode(): Boolean = activeMode() == PrivilegeMode.ROOT

    fun isShizukuMode(): Boolean = activeMode() == PrivilegeMode.SHIZUKU

    fun isAdbMode(): Boolean = activeMode() == PrivilegeMode.ADB

    fun isBasicMode(): Boolean = activeMode() == PrivilegeMode.BASIC

    fun hasAnyPrivilege(): Boolean = activeMode() != PrivilegeMode.BASIC

    /** Full root tuning (CPU/GPU/ZRAM/UFS/Cpusets/Hotplug). Disabled in Shizuku & Basic modes. */
    fun canUseRootTuning(): Boolean = isRootMode()

    /**
     * Duchamp-specific hardware features (Bypass Charging, tmpfs spoofs, Bypass Guardian Daemon,
     * FCC tiers, Xiaomi thermal sconfig override, MT6897 DDR reference steps).
     * Unlocked ONLY on duchamp + Root mode.
     */
    fun canUseDuchampFeatures(): Boolean = isRootMode() && isDuchamp

    /** Privileged shell tools (SurfaceFlinger FPS, Process Manager, Refresh Rate, App Freezer). */
    fun canUseShellTools(): Boolean = hasAnyPrivilege()
}
