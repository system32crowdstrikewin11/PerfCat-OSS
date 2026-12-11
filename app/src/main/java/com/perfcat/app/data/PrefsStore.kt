package com.perfcat.app.data

import android.content.Context

class PrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("perfcat_prefs_v3", Context.MODE_PRIVATE)

    var overlayClassical: Boolean
        get() = prefs.getBoolean("ov_classical", false)
        set(v) = prefs.edit().putBoolean("ov_classical", v).apply()

    var classicalExpanded: Boolean
        get() = prefs.getBoolean("ov_classical_expanded", false)
        set(v) = prefs.edit().putBoolean("ov_classical_expanded", v).apply()

    var overlayProcess: Boolean
        get() = prefs.getBoolean("ov_process", false)
        set(v) = prefs.edit().putBoolean("ov_process", v).apply()

    var overlayProcessMgr: Boolean
        get() = prefs.getBoolean("ov_process_mgr", false)
        set(v) = prefs.edit().putBoolean("ov_process_mgr", v).apply()

    /** 0 = Apps CPU, 1 = Apps RAM, 2 = All CPU, 3 = All RAM */
    var procOverlayMode: Int
        get() = prefs.getInt("ov_proc_mgr_mode", 0).coerceIn(0, 3)
        set(v) = prefs.edit().putInt("ov_proc_mgr_mode", v.coerceIn(0, 3)).apply()

    var overlayThread: Boolean
        get() = prefs.getBoolean("ov_thread", false)
        set(v) = prefs.edit().putBoolean("ov_thread", v).apply()

    var overlayMini: Boolean
        get() = prefs.getBoolean("ov_mini", false)
        set(v) = prefs.edit().putBoolean("ov_mini", v).apply()

    var overlayFpsPill: Boolean
        get() = prefs.getBoolean("ov_fps_pill", false)
        set(v) = prefs.edit().putBoolean("ov_fps_pill", v).apply()

    var overlayBugPill: Boolean
        get() = prefs.getBoolean("ov_bug_pill", false)
        set(v) = prefs.edit().putBoolean("ov_bug_pill", v).apply()

    var bugRecordApi: Boolean
        get() = prefs.getBoolean("bug_rec_api", true)
        set(v) = prefs.edit().putBoolean("bug_rec_api", v).apply()

    var bugRecordFps: Boolean
        get() = prefs.getBoolean("bug_rec_fps", true)
        set(v) = prefs.edit().putBoolean("bug_rec_fps", v).apply()

    var overlayTemp: Boolean
        get() = prefs.getBoolean("ov_temp", false)
        set(v) = prefs.edit().putBoolean("ov_temp", v).apply()

    var overlayAfterburner: Boolean
        get() = prefs.getBoolean("ov_afterburner", false)
        set(v) = prefs.edit().putBoolean("ov_afterburner", v).apply()

    /** 0 = Opaque Dark RTSS Box (default), 1 = Dark Box + Frametime Graph, 2 = Transparent OSD */
    var afterburnerStyle: Int
        get() = prefs.getInt("ov_afterburner_style_v2", 0)
        set(v) = prefs.edit().putInt("ov_afterburner_style_v2", v).apply()

    var overlayPcHud: Boolean
        get() = prefs.getBoolean("ov_pc_hud", false)
        set(v) = prefs.edit().putBoolean("ov_pc_hud", v).apply()

    var overlayColorOs: Boolean
        get() = prefs.getBoolean("ov_coloros", false)
        set(v) = prefs.edit().putBoolean("ov_coloros", v).apply()

    /** 0 = Classic (FPS/GPU/CPU), 1 = Extended (+Temp/W), 2 = Compact (FPS/Temp) */
    var colorOsStyle: Int
        get() = prefs.getInt("ov_coloros_style", 0).coerceIn(0, 2)
        set(v) = prefs.edit().putInt("ov_coloros_style", v.coerceIn(0, 2)).apply()

    // ---- Overlay Customization (Size, Text Scale, Background Opacity, Per-Stat Toggles) ----
    var overlayScale: Float
        get() = prefs.getFloat("ov_scale", 1.0f).coerceIn(0.70f, 1.60f)
        set(v) = prefs.edit().putFloat("ov_scale", v.coerceIn(0.70f, 1.60f)).apply()

    var overlayTextScale: Float
        get() = prefs.getFloat("ov_text_scale", 1.0f).coerceIn(0.75f, 1.45f)
        set(v) = prefs.edit().putFloat("ov_text_scale", v.coerceIn(0.75f, 1.45f)).apply()

    /** Background opacity percentage: 0 = fully transparent, 100 = solid opaque */
    var overlayBgAlphaPct: Int
        get() = prefs.getInt("ov_bg_alpha_pct", 88).coerceIn(0, 100)
        set(v) = prefs.edit().putInt("ov_bg_alpha_pct", v.coerceIn(0, 100)).apply()

    var ovShowGpu: Boolean
        get() = prefs.getBoolean("ov_show_gpu", true)
        set(v) = prefs.edit().putBoolean("ov_show_gpu", v).apply()

    var ovShowCpu: Boolean
        get() = prefs.getBoolean("ov_show_cpu", true)
        set(v) = prefs.edit().putBoolean("ov_show_cpu", v).apply()

    var ovShowSoc: Boolean
        get() = prefs.getBoolean("ov_show_soc", true)
        set(v) = prefs.edit().putBoolean("ov_show_soc", v).apply()

    var ovShowBat: Boolean
        get() = prefs.getBoolean("ov_show_bat", true)
        set(v) = prefs.edit().putBoolean("ov_show_bat", v).apply()

    var ovShowRam: Boolean
        get() = prefs.getBoolean("ov_show_ram", true)
        set(v) = prefs.edit().putBoolean("ov_show_ram", v).apply()

    var ovShowDdr: Boolean
        get() = prefs.getBoolean("ov_show_ddr", true)
        set(v) = prefs.edit().putBoolean("ov_show_ddr", v).apply()

    var ovShowFps: Boolean
        get() = prefs.getBoolean("ov_show_fps", true)
        set(v) = prefs.edit().putBoolean("ov_show_fps", v).apply()

    var ovShowLow01: Boolean
        get() = prefs.getBoolean("ov_show_low01", true)
        set(v) = prefs.edit().putBoolean("ov_show_low01", v).apply()

    var ovShowGraph: Boolean
        get() = prefs.getBoolean("ov_show_graph", true)
        set(v) = prefs.edit().putBoolean("ov_show_graph", v).apply()

    /** Easter egg preset: 0 = Off, 1 = GTX 1050 2GB + i5-6500 (DX11 1080p), 2 = 8800 GT + P4 (DX9 1024x768) */
    var boomerPcPreset: Int
        get() = prefs.getInt("boomer_pc_preset", if (prefs.getBoolean("boomer_pc_mode", false)) 1 else 0).coerceIn(0, 2)
        set(v) = prefs.edit().putInt("boomer_pc_preset", v.coerceIn(0, 2)).putBoolean("boomer_pc_mode", v != 0).apply()

    var boomerPcMode: Boolean
        get() = boomerPcPreset != 0
        set(v) { boomerPcPreset = if (v) 1 else 0 }

    /** Strictly opt-in (default OFF): fetch chip marketing name, device name & chip image online */
    var onlineChipDbEnabled: Boolean
        get() = prefs.getBoolean("online_chip_db_enabled", false)
        set(v) = prefs.edit().putBoolean("online_chip_db_enabled", v).apply()

    var cachedChipMarketingName: String
        get() = prefs.getString("cached_chip_marketing_name", "") ?: ""
        set(v) = prefs.edit().putString("cached_chip_marketing_name", v).apply()

    var cachedDeviceMarketingName: String
        get() = prefs.getString("cached_device_marketing_name", "") ?: ""
        set(v) = prefs.edit().putString("cached_device_marketing_name", v).apply()

    /** Chipset graphic framing & custom user overrides (all controlled from Settings) */
    var chipAutoCrop: Boolean
        get() = prefs.getBoolean("chip_auto_crop", true)
        set(v) = prefs.edit().putBoolean("chip_auto_crop", v).apply()

    var chipImageZoom: Float
        get() = prefs.getFloat("chip_img_zoom", 1.0f).coerceIn(0.8f, 3.0f)
        set(v) = prefs.edit().putFloat("chip_img_zoom", v.coerceIn(0.8f, 3.0f)).apply()

    /** Horizontal shift in fraction of badge width (-0.50f .. +0.50f) */
    var chipImageOffsetX: Float
        get() = prefs.getFloat("chip_img_off_x", 0f).coerceIn(-0.5f, 0.5f)
        set(v) = prefs.edit().putFloat("chip_img_off_x", v.coerceIn(-0.5f, 0.5f)).apply()

    /** Vertical shift in fraction of badge height (-0.50f .. +0.50f) */
    var chipImageOffsetY: Float
        get() = prefs.getFloat("chip_img_off_y", 0f).coerceIn(-0.5f, 0.5f)
        set(v) = prefs.edit().putFloat("chip_img_off_y", v.coerceIn(-0.5f, 0.5f)).apply()

    var chipCustomName: String
        get() = prefs.getString("chip_custom_name", "") ?: ""
        set(v) = prefs.edit().putString("chip_custom_name", v).apply()

    var chipUsingCustomImage: Boolean
        get() = prefs.getBoolean("chip_using_custom_img", false)
        set(v) = prefs.edit().putBoolean("chip_using_custom_img", v).apply()

    fun resetChipFraming() {
        prefs.edit()
            .putBoolean("chip_auto_crop", true)
            .putFloat("chip_img_zoom", 1.0f)
            .putFloat("chip_img_off_x", 0f)
            .putFloat("chip_img_off_y", 0f)
            .apply()
    }

    /** Set automatically once Wireless Debugging pairing or ADB daemon connection succeeds */
    var adbPairedOnce: Boolean
        get() = prefs.getBoolean("adb_paired_once", false)
        set(v) = prefs.edit().putBoolean("adb_paired_once", v).apply()

    /** Automatically reconnect Wireless ADB on app launch/resume when already paired (Shizuku-style) */
    var adbAutoReconnect: Boolean
        get() = prefs.getBoolean("adb_auto_reconnect", true)
        set(v) = prefs.edit().putBoolean("adb_auto_reconnect", v).apply()

    /** Automatically start Wireless ADB daemon on boot (Android 13+ with WRITE_SECURE_SETTINGS) */
    var adbStartOnBoot: Boolean
        get() = prefs.getBoolean("adb_start_on_boot", true)
        set(v) = prefs.edit().putBoolean("adb_start_on_boot", v).apply()

    /** Per-install random auth token for localhost ADB loopback daemon */
    val adbAuthToken: String
        get() {
            val cur = prefs.getString("adb_auth_token", null)
            if (!cur.isNullOrBlank()) return cur
            val gen = java.util.UUID.randomUUID().toString().replace("-", "").take(24)
            prefs.edit().putString("adb_auth_token", gen).apply()
            return gen
        }

    fun resetOverlayCustomization() {
        prefs.edit()
            .putFloat("ov_scale", 1.0f)
            .putFloat("ov_text_scale", 1.0f)
            .putInt("ov_bg_alpha_pct", 88)
            .putBoolean("ov_show_gpu", true)
            .putBoolean("ov_show_cpu", true)
            .putBoolean("ov_show_soc", true)
            .putBoolean("ov_show_bat", true)
            .putBoolean("ov_show_ram", true)
            .putBoolean("ov_show_ddr", true)
            .putBoolean("ov_show_fps", true)
            .putBoolean("ov_show_low01", true)
            .putBoolean("ov_show_graph", true)
            .apply()
    }

    fun anyOverlayEnabled(): Boolean =
        overlayClassical || overlayAfterburner || overlayPcHud || overlayColorOs || overlayProcess || overlayProcessMgr || overlayThread || overlayMini || overlayFpsPill || overlayBugPill || overlayTemp

    fun disableAllOverlays() {
        prefs.edit()
            .putBoolean("ov_classical", false)
            .putBoolean("ov_afterburner", false)
            .putBoolean("ov_pc_hud", false)
            .putBoolean("ov_coloros", false)
            .putBoolean("ov_process", false)
            .putBoolean("ov_process_mgr", false)
            .putBoolean("ov_thread", false)
            .putBoolean("ov_mini", false)
            .putBoolean("ov_fps_pill", false)
            .putBoolean("ov_bug_pill", false)
            .putBoolean("ov_temp", false)
            .apply()
    }

    var precisionMonitor: Boolean
        get() = prefs.getBoolean("precision_monitor", false)
        set(v) = prefs.edit().putBoolean("precision_monitor", v).apply()

    var keepMonitorOn: Boolean
        get() = prefs.getBoolean("keep_monitor_on", false)
        set(v) = prefs.edit().putBoolean("keep_monitor_on", v).apply()

    var showFrametimeOnRecord: Boolean
        get() = prefs.getBoolean("show_frametime_rec", false)
        set(v) = prefs.edit().putBoolean("show_frametime_rec", v).apply()

    /** true = Force SurfaceFlinger TimeStats directly; false = Layer Latency with automatic TimeStats fallback */
    var forceFpsTimeStats: Boolean
        get() = prefs.getBoolean("fps_force_timestats", false)
        set(v) = prefs.edit().putBoolean("fps_force_timestats", v).apply()

    /** PerfCat UI graphics renderer backend: "gles" (OpenGL ES default) or "vulkan" (SkiaVK) */
    var uiRendererBackend: String
        get() = prefs.getString("ui_renderer_backend", "gles") ?: "gles"
        set(v) = prefs.edit().putString("ui_renderer_backend", if (v == "vulkan") "vulkan" else "gles").apply()

    /** Opt-in: automatically relaunch PerfCat with Vulkan on cold launch if OS booted it in OpenGL ES */
    var uiRendererAutoApply: Boolean
        get() = prefs.getBoolean("ui_renderer_auto_apply", false)
        set(v) = prefs.edit().putBoolean("ui_renderer_auto_apply", v).apply()

    /** Loop-guard timestamp for auto-apply cold launch */
    var uiRendererLastAutoRelaunchMs: Long
        get() = prefs.getLong("ui_renderer_last_auto_relaunch_ms", 0L)
        set(v) = prefs.edit().putLong("ui_renderer_last_auto_relaunch_ms", v).apply()

    /** "auto" (Root -> Shizuku -> Basic), "basic" (No Root/Shizuku), "shizuku" (Non-Root), or "root" */
    var preferredMode: String
        get() = prefs.getString("preferred_priv_mode", "auto") ?: "auto"
        set(v) = prefs.edit().putString("preferred_priv_mode", v).apply()

    var daemonEnabled: Boolean
        get() = prefs.getBoolean("daemon_enabled", true)
        set(v) = prefs.edit().putBoolean("daemon_enabled", v).apply()

    var bypassDesired: Boolean
        get() = prefs.getBoolean("bypass_desired", false)
        set(v) = prefs.edit().putBoolean("bypass_desired", v).apply()

    var batteryOptPromptDismissed: Boolean
        get() = prefs.getBoolean("bat_opt_prompt_dismissed", false)
        set(v) = prefs.edit().putBoolean("bat_opt_prompt_dismissed", v).apply()

    var applyOnBoot: Boolean
        get() = prefs.getBoolean("apply_on_boot", false)
        set(v) = prefs.edit().putBoolean("apply_on_boot", v).apply()

    var bootSafeDelaySec: Int
        get() = prefs.getInt("boot_safe_delay_sec", 25).coerceIn(0, 60)
        set(v) = prefs.edit().putInt("boot_safe_delay_sec", v.coerceIn(0, 60)).apply()

    var savedUclampPreset: String
        get() = prefs.getString("saved_uclamp_preset", "stock") ?: "stock"
        set(v) = prefs.edit().putString("saved_uclamp_preset", v).apply()

    var savedTcpCongestion: String
        get() = prefs.getString("saved_tcp_congestion", "") ?: ""
        set(v) = prefs.edit().putString("saved_tcp_congestion", v).apply()

    var savedReadAheadKb: Int
        get() = prefs.getInt("saved_read_ahead_kb", 0)
        set(v) = prefs.edit().putInt("saved_read_ahead_kb", v).apply()

    var bypassSpoofStatus: Boolean
        get() = prefs.getBoolean("bypass_spoof_status", true)
        set(v) = prefs.edit().putBoolean("bypass_spoof_status", v).apply()

    var bypassSpoofCurrent: Boolean
        get() = prefs.getBoolean("bypass_spoof_current", false)
        set(v) = prefs.edit().putBoolean("bypass_spoof_current", v).apply()

    var bypassCurrentSignNegative: Boolean
        get() = prefs.getBoolean("bypass_cur_sign_neg", true)
        set(v) = prefs.edit().putBoolean("bypass_cur_sign_neg", v).apply()

    var bypassAutoUnplug: Boolean
        get() = prefs.getBoolean("bypass_auto_unplug", true)
        set(v) = prefs.edit().putBoolean("bypass_auto_unplug", v).apply()

    var bypassThresholdEnabled: Boolean
        get() = prefs.getBoolean("bypass_thresh_enabled", false)
        set(v) = prefs.edit().putBoolean("bypass_thresh_enabled", v).apply()

    var bypassThresholdPct: Int
        get() = prefs.getInt("bypass_thresh_pct", 0)
        set(v) = prefs.edit().putInt("bypass_thresh_pct", v).apply()

    var chargeLimitEnabled: Boolean
        get() = prefs.getBoolean("charge_limit_enabled", false)
        set(v) = prefs.edit().putBoolean("charge_limit_enabled", v).apply()

    var chargeLimitPct: Int
        get() = prefs.getInt("charge_limit_pct", 80)
        set(v) = prefs.edit().putInt("charge_limit_pct", v).apply()

    var universalChargeLimitEnabled: Boolean
        get() = prefs.getBoolean("univ_charge_limit_enabled", false)
        set(v) = prefs.edit().putBoolean("univ_charge_limit_enabled", v).apply()

    var universalChargeLimitPct: Int
        get() = prefs.getInt("univ_charge_limit_pct", 80).coerceIn(50, 99)
        set(v) = prefs.edit().putInt("univ_charge_limit_pct", v.coerceIn(50, 99)).apply()

    var universalChargeResumePct: Int
        get() = prefs.getInt("univ_charge_resume_pct", 60).coerceIn(20, 95)
        set(v) = prefs.edit().putInt("univ_charge_resume_pct", v.coerceIn(20, 95)).apply()

    var universalFakeBypassEnabled: Boolean
        get() = prefs.getBoolean("univ_fake_bypass_enabled", false)
        set(v) = prefs.edit().putBoolean("univ_fake_bypass_enabled", v).apply()

    var universalFakeBypassTargetPct: Int
        get() = prefs.getInt("univ_fake_bypass_target_pct", 70).coerceIn(20, 98)
        set(v) = prefs.edit().putInt("univ_fake_bypass_target_pct", v.coerceIn(20, 98)).apply()

    var universalChargeSpeedEnabled: Boolean
        get() = prefs.getBoolean("univ_charge_speed_enabled", false)
        set(v) = prefs.edit().putBoolean("univ_charge_speed_enabled", v).apply()

    var universalChargeSpeedMa: Int
        get() = prefs.getInt("univ_charge_speed_ma", 3000).coerceIn(500, 12000)
        set(v) = prefs.edit().putInt("univ_charge_speed_ma", v.coerceIn(500, 12000)).apply()

    /** Battery current calibration: 0 = Auto, 1 = Force uA (/1000), 2 = Force mA (raw) */
    var batCurrentScaleMode: Int
        get() = prefs.getInt("bat_cur_scale_mode", 0).coerceIn(0, 2)
        set(v) = prefs.edit().putInt("bat_cur_scale_mode", v.coerceIn(0, 2)).apply()

    var batCurrentInvertSign: Boolean
        get() = prefs.getBoolean("bat_cur_invert_sign", false)
        set(v) = prefs.edit().putBoolean("bat_cur_invert_sign", v).apply()

    /** GitHub Update Checker preferences */
    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean("auto_check_updates", true)
        set(v) = prefs.edit().putBoolean("auto_check_updates", v).apply()

    var lastUpdateCheckMs: Long
        get() = prefs.getLong("last_update_check_ms", 0L)
        set(v) = prefs.edit().putLong("last_update_check_ms", v).apply()

    var skippedUpdateTag: String
        get() = prefs.getString("skipped_update_tag", "") ?: ""
        set(v) = prefs.edit().putString("skipped_update_tag", v).apply()

    /** Retain Custom WLAN MAC address across device reboots */
    var customMacAutoApply: Boolean
        get() = prefs.getBoolean("custom_mac_auto_apply", false)
        set(v) = prefs.edit().putBoolean("custom_mac_auto_apply", v).apply()

    var customMacAddress: String
        get() = prefs.getString("custom_mac_address", "") ?: ""
        set(v) = prefs.edit().putString("custom_mac_address", v).apply()

    var customMacSolution: Int
        get() = prefs.getInt("custom_mac_solution", 1).coerceIn(1, 2)
        set(v) = prefs.edit().putInt("custom_mac_solution", v.coerceIn(1, 2)).apply()

    /** Rapid 5-tap unlock in Power tab: show Software Fake Bypass & Universal Charge Controls on Duchamp */
    var duchampShowUniversalCharge: Boolean
        get() = prefs.getBoolean("duchamp_show_universal_charge", false)
        set(v) = prefs.edit().putBoolean("duchamp_show_universal_charge", v).apply()

    var savedGpuProfile: String
        get() = prefs.getString("saved_gpu_profile", "stock") ?: "stock"
        set(v) = prefs.edit().putString("saved_gpu_profile", v).apply()

    var savedThermalOrigSconfig: Int
        get() = prefs.getInt("thermal_orig_sconfig", -999)
        set(v) = prefs.edit().putInt("thermal_orig_sconfig", v).apply()

    fun saveOriginalDevfreqBounds(key: String, minRaw: Long, maxRaw: Long) {
        if (prefs.getLong("orig_${key}_min", -1L) <= 0L && minRaw > 0L && maxRaw > 0L) {
            prefs.edit().putLong("orig_${key}_min", minRaw).putLong("orig_${key}_max", maxRaw).apply()
        }
    }

    fun getOriginalDevfreqBounds(key: String): Pair<Long, Long>? {
        val lo = prefs.getLong("orig_${key}_min", -1L)
        val hi = prefs.getLong("orig_${key}_max", -1L)
        return if (lo > 0L && hi > 0L) lo to hi else null
    }

    fun saveOverlayPos(key: String, x: Int, y: Int) {
        prefs.edit().putInt("pos_${key}_x", x).putInt("pos_${key}_y", y).apply()
    }

    fun getOverlayPos(key: String, defX: Int, defY: Int): Pair<Int, Int> {
        return prefs.getInt("pos_${key}_x", defX) to prefs.getInt("pos_${key}_y", defY)
    }

    fun saveBootCluster(policyId: Int, minKhz: Long, maxKhz: Long, gov: String) {
        prefs.edit()
            .putLong("boot_p${policyId}_min", minKhz)
            .putLong("boot_p${policyId}_max", maxKhz)
            .putString("boot_p${policyId}_gov", gov)
            .apply()
    }

    fun getBootCluster(policyId: Int): Triple<Long, Long, String>? {
        val min = prefs.getLong("boot_p${policyId}_min", -1L)
        val max = prefs.getLong("boot_p${policyId}_max", -1L)
        val gov = prefs.getString("boot_p${policyId}_gov", null)
        if (min <= 0 || max <= 0 || gov.isNullOrEmpty()) return null
        return Triple(min, max, gov)
    }

    fun clearBootClusters() {
        val ed = prefs.edit()
        for (p in listOf(0, 4, 7)) {
            ed.remove("boot_p${p}_min").remove("boot_p${p}_max").remove("boot_p${p}_gov")
        }
        ed.apply()
    }
}
