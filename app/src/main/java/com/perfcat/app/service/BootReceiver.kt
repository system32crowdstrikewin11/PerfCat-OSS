package com.perfcat.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.KernelManager
import com.perfcat.app.root.MtkHardware
import com.perfcat.app.root.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = PerfCatApp.instance.prefs
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (RootShell.isRootMode()) {
                    if (prefs.daemonEnabled && DeviceCaps.canUseDuchampFeatures()) {
                        PerfCatDaemonService.sync(context)
                    }
                    if (prefs.customMacAutoApply) {
                        com.perfcat.app.root.SystemToolboxController.applyRetainedMacOnBoot(prefs)
                    }
                    if (prefs.applyOnBoot) {
                        // Safe anti-bootloop delay before applying clock/kernel overrides
                        val waitSec = prefs.bootSafeDelaySec
                        if (waitSec > 0) delay(waitSec * 1000L)

                        MtkHardware.initIfNeeded()
                        MtkHardware.applyGpuProfile(prefs, prefs.savedGpuProfile)
                        val policies = MtkHardware.readClusterConfigs().map { it.policyId }
                        for (p in policies) {
                            val saved = prefs.getBootCluster(p)
                            if (saved != null) MtkHardware.applyClusterFreq(prefs, p, saved.first, saved.second, saved.third)
                        }
                        if (prefs.savedUclampPreset != "stock") {
                            KernelManager.applyUclampPreset(prefs, prefs.savedUclampPreset)
                        }
                        if (prefs.savedTcpCongestion.isNotBlank()) {
                            KernelManager.setTcpCongestion(prefs, prefs.savedTcpCongestion)
                        }
                        if (prefs.savedReadAheadKb > 0) {
                            KernelManager.setStorageReadAheadKb(prefs, prefs.savedReadAheadKb)
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
