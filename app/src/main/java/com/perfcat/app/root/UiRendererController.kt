package com.perfcat.app.root

import com.perfcat.app.PerfCatApp

data class UiRendererStatus(
    val activePipeline: String = "OpenGL ES",
    val isVulkanActive: Boolean = false,
    val verifiedLive: Boolean = false,
    val systemProp: String = ""
)

/**
 * PerfCat UI Graphics Renderer Switcher (OpenGL ES default <-> Vulkan):
 * - Reads live HWUI pipeline for `com.perfcat.app` from `dumpsys gfxinfo` (`Pipeline=Skia (OpenGL)` vs `Pipeline=Skia (Vulkan)`).
 * - Switches PerfCat's UI renderer via scoped `debug.hwui.renderer` (`skiagl` / `skiavk`) + clean detached
 *   restart of `com.perfcat.app`, then restores the system's previous `debug.hwui.renderer` property after
 *   RenderThread initialization so no other app on the device is affected.
 * - Works in Root, Shizuku, and USB/Wireless ADB modes.
 */
object UiRendererController {
    const val BACKEND_GLES = "gles"
    const val BACKEND_VULKAN = "vulkan"

    @Volatile
    var cachedStatus: UiRendererStatus? = null
        private set

    fun detectActivePipeline(pkg: String = "com.perfcat.app"): UiRendererStatus {
        val mode = RootShell.activeMode()
        if (mode == PrivilegeMode.BASIC) {
            val st = UiRendererStatus(
                activePipeline = "OpenGL ES (Default)",
                isVulkanActive = false,
                verifiedLive = false,
                systemProp = ""
            )
            cachedStatus = st
            return st
        }
        val escPkg = pkg.replace("'", "'\\''")
        val raw = RootShell.exec(
            "printf 'PIPE='; dumpsys gfxinfo '$escPkg' 2>/dev/null | grep -m 1 -i 'Pipeline='; " +
                "printf '\nPROP='; getprop debug.hwui.renderer 2>/dev/null; " +
                "printf '\nROVK='; getprop ro.hwui.use_vulkan 2>/dev/null"
        )
        var pipeLine = ""
        var sysProp = ""
        var roVk = ""
        for (line in raw.lines()) {
            val t = line.trim()
            when {
                t.startsWith("PIPE=") -> pipeLine = t.removePrefix("PIPE=").trim()
                t.startsWith("PROP=") -> sysProp = t.removePrefix("PROP=").trim()
                t.startsWith("ROVK=") -> roVk = t.removePrefix("ROVK=").trim()
            }
        }
        val status = when {
            pipeLine.contains("Vulkan", ignoreCase = true) -> UiRendererStatus(
                activePipeline = "Skia (Vulkan)",
                isVulkanActive = true,
                verifiedLive = true,
                systemProp = sysProp
            )
            pipeLine.contains("OpenGL", ignoreCase = true) -> UiRendererStatus(
                activePipeline = "Skia (OpenGL ES)",
                isVulkanActive = false,
                verifiedLive = true,
                systemProp = sysProp
            )
            sysProp.equals("skiavk", ignoreCase = true) || roVk.equals("true", ignoreCase = true) -> UiRendererStatus(
                activePipeline = "Vulkan (System)",
                isVulkanActive = true,
                verifiedLive = false,
                systemProp = sysProp
            )
            else -> UiRendererStatus(
                activePipeline = "OpenGL ES (Default)",
                isVulkanActive = false,
                verifiedLive = false,
                systemProp = sysProp
            )
        }
        cachedStatus = status
        return status
    }

    /**
     * Scoped per-app HWUI switch:
     * 1. Saves current `debug.hwui.renderer` property value.
     * 2. Sets `debug.hwui.renderer` to `skiavk` (Vulkan) or `skiagl` (OpenGL ES).
     * 3. Force-stops & relaunches `com.perfcat.app` from a detached shell so RenderThread initializes
     *    under the chosen backend (overlays & daemon auto-restore in MainActivity.onResume()).
     * 4. Waits 3 seconds, then restores the original `debug.hwui.renderer` property so other apps stay untouched.
     */
    fun applyForPerfCatAndRestart(
        targetBackend: String,
        pkg: String = "com.perfcat.app"
    ): Pair<Boolean, String> {
        if (!RootShell.hasPrivilegedAccess()) {
            return false to "Requires Shizuku, Wireless/USB ADB, or Root to switch PerfCat's HWUI renderer."
        }
        val hwuiVal = if (targetBackend == BACKEND_VULKAN) "skiavk" else "skiagl"
        val escPkg = pkg.replace("'", "'\\''")
        val inner = buildString {
            append("OLD=\$(getprop debug.hwui.renderer 2>/dev/null); ")
            append("setprop debug.hwui.renderer ").append(hwuiVal).append("; ")
            append("sleep 0.25; ")
            append("am force-stop ").append(escPkg).append("; ")
            append("sleep 0.35; ")
            append("am start -n ").append(escPkg).append("/.ui.MainActivity >/dev/null 2>&1; ")
            append("sleep 3; ")
            append("setprop debug.hwui.renderer \"\$OLD\"")
        }
        val launchCmd = "if command -v setsid >/dev/null 2>&1; then " +
            "setsid sh -c '$inner' </dev/null >/dev/null 2>&1 & " +
            "else nohup sh -c '$inner' </dev/null >/dev/null 2>&1 & fi; echo LAUNCHED"
        val out = RootShell.exec(launchCmd)
        val ok = out.contains("LAUNCHED")
        return if (ok) {
            true to "Restarting PerfCat with ${if (targetBackend == BACKEND_VULKAN) "Vulkan (SkiaVK)" else "OpenGL ES (SkiaGL)"}..."
        } else {
            false to "Failed to schedule renderer restart (check Root/Shizuku/ADB permission)."
        }
    }

    /** Optional cold-launch check: if user opted into Vulkan auto-apply and app booted on GLES, relaunch once (60s loop guard). */
    fun maybeAutoApplyOnColdLaunch(pkg: String = "com.perfcat.app") {
        val prefs = PerfCatApp.instance.prefs
        if (!prefs.uiRendererAutoApply) return
        if (prefs.uiRendererBackend != BACKEND_VULKAN) return
        if (!RootShell.hasPrivilegedAccess()) return
        val now = System.currentTimeMillis()
        if (now - prefs.uiRendererLastAutoRelaunchMs < 60_000L) return

        val st = detectActivePipeline(pkg)
        if (!st.isVulkanActive) {
            prefs.uiRendererLastAutoRelaunchMs = now
            applyForPerfCatAndRestart(BACKEND_VULKAN, pkg)
        }
    }
}
