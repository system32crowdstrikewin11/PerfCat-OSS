package com.perfcat.app.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import com.perfcat.app.root.RootShell

object BatteryOptHelper {

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizations(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            } catch (_: Exception) {}
        }
    }

    /**
     * Whitelists PerfCat from Doze/App Standby & background restrictions directly via root.
     */
    fun whitelistViaRoot(context: Context): Boolean {
        val pkg = context.packageName
        RootShell.exec("""
            dumpsys deviceidle whitelist +$pkg 2>/dev/null
            cmd appops set $pkg RUN_IN_BACKGROUND allow 2>/dev/null
            cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null
            pm grant $pkg android.permission.POST_NOTIFICATIONS 2>/dev/null
        """.trimIndent())
        return isIgnoringBatteryOptimizations(context)
    }
}
