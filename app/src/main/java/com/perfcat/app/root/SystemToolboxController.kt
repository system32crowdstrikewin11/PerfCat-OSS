package com.perfcat.app.root

import android.os.Build
import com.perfcat.app.data.PrefsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.random.Random

data class SavedWifiNetwork(
    val ssid: String,
    val password: String,
    val security: String,
    val hidden: Boolean = false
)

data class DisplayWmInfo(
    val physicalWidth: Int = 0,
    val physicalHeight: Int = 0,
    val overrideWidth: Int = 0,
    val overrideHeight: Int = 0,
    val physicalDensity: Int = 0,
    val overrideDensity: Int = 0
) {
    val activeWidth: Int get() = if (overrideWidth > 0) overrideWidth else physicalWidth
    val activeHeight: Int get() = if (overrideHeight > 0) overrideHeight else physicalHeight
    val activeDensity: Int get() = if (overrideDensity > 0) overrideDensity else physicalDensity
    val hasOverride: Boolean get() = overrideWidth > 0 || overrideDensity > 0
}

data class DeviceModelInfo(
    val model: String = Build.MODEL,
    val brand: String = Build.BRAND,
    val productName: String = Build.PRODUCT,
    val device: String = Build.DEVICE,
    val manufacturer: String = Build.MANUFACTURER,
    val hasSpoofModule: Boolean = false,
    val hasResetprop: Boolean = false
)

data class WifiMacInfo(
    val iface: String = "wlan0",
    val currentMac: String = "",
    val originalMac: String = ""
)

/**
 * System Toolbox Backend (Android 10-16):
 * 1. Saved Wi-Fi Password Viewer (WifiConfigStore.xml apexdata/legacy + wpa_supplicant.conf)
 * 2. Display DPI & Resolution Controller (wm size / wm density — Root, Shizuku & ADB)
 * 3. Device Model Modifier (5 ro.product.* fields: safe live resetprop + removable Magisk/KernelSU module)
 * 4. Wi-Fi MAC Address Changer (Solution 1 netlink, Solution 2 Android 10+ Wi-Fi cycle + boot retain)
 * 5. Force DEX2OAT Compiler (speed-profile, speed, everything, reset, compact — Root, Shizuku & ADB)
 */
object SystemToolboxController {
    private const val ORIG_MAC_FILE = "/data/local/tmp/perfcat_orig_mac"
    private const val SPOOF_MOD_DIR = "/data/adb/modules/perfcat_device_spoof"
    private const val DPI_PENDING_FLAG = "/data/local/tmp/perfcat_dpi_pending"
    private const val DPI_OLD_PL_FILE = "/data/local/tmp/perfcat_dpi_old_pl"

    private val _pendingDpiDeadlineMs = MutableStateFlow(0L)
    val pendingDpiDeadlineMs: StateFlow<Long> = _pendingDpiDeadlineMs.asStateFlow()

    // ---------------------------------------------------------------------
    // 1. Saved Wi-Fi Passwords
    // ---------------------------------------------------------------------
    private fun unescapeXml(s: String): String = s
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

    private fun stripQuotes(s: String): String {
        val t = s.trim()
        return if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t.substring(1, t.length - 1)
        } else t
    }

    fun readSavedWifiNetworks(): Pair<List<SavedWifiNetwork>, String> {
        if (!DeviceCaps.canUseRootTuning()) {
            return emptyList<SavedWifiNetwork>() to "Root (su) required to read /data/misc/wifi configs."
        }
        val paths = listOf(
            "/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml",
            "/data/misc/wifi/WifiConfigStore.xml",
            "/data/misc/wifi/wpa_supplicant.conf"
        )
        var usedSource = ""
        var content = ""
        for (p in paths) {
            val txt = RootShell.readFile(p)
            if (txt.isNotBlank()) {
                usedSource = p
                content = txt
                break
            }
        }
        if (content.isBlank()) {
            return emptyList<SavedWifiNetwork>() to "No saved Wi-Fi store found in /data/misc/apexdata/com.android.wifi or /data/misc/wifi."
        }

        val map = LinkedHashMap<String, SavedWifiNetwork>()

        if (usedSource.endsWith(".xml")) {
            val netBlockRe = Regex("<Network>([\\s\\S]*?)</Network>")
            val strTagRe = Regex("""<string\s+name="([^"]+)">([\s\S]*?)</string>""")
            val boolTagRe = Regex("""<boolean\s+name="([^"]+)"\s+value="(true|false)"\s*/>""")

            for (m in netBlockRe.findAll(content)) {
                val block = m.groupValues[1]
                var ssid = ""
                var psk = ""
                var configKey = ""
                var hidden = false

                for (sm in strTagRe.findAll(block)) {
                    val k = sm.groupValues[1]
                    val v = unescapeXml(sm.groupValues[2])
                    when (k) {
                        "SSID" -> ssid = stripQuotes(v)
                        "PreSharedKey" -> psk = stripQuotes(v)
                        "ConfigKey" -> configKey = v
                    }
                }
                for (bm in boolTagRe.findAll(block)) {
                    if (bm.groupValues[1] == "HiddenSSID") {
                        hidden = bm.groupValues[2].equals("true", ignoreCase = true)
                    }
                }
                if (ssid.isBlank()) continue
                val sec = when {
                    configKey.contains("SAE", ignoreCase = true) -> "WPA3-SAE"
                    configKey.contains("WPA_PSK", ignoreCase = true) -> "WPA/WPA2-PSK"
                    configKey.contains("EAP", ignoreCase = true) -> "WPA-EAP"
                    configKey.contains("OWE", ignoreCase = true) -> "OWE"
                    configKey.contains("NONE", ignoreCase = true) || psk.isBlank() -> "Open"
                    else -> "WPA-PSK"
                }
                map[ssid] = SavedWifiNetwork(ssid = ssid, password = psk, security = sec, hidden = hidden)
            }
        } else {
            val blockRe = Regex("""network=\s*\{([\s\S]*?)\}""")
            for (m in blockRe.findAll(content)) {
                val block = m.groupValues[1]
                var ssid = ""
                var psk = ""
                var keyMgmt = "WPA-PSK"
                for (line in block.lines()) {
                    val t = line.trim()
                    when {
                        t.startsWith("ssid=") -> ssid = stripQuotes(t.removePrefix("ssid="))
                        t.startsWith("psk=") -> psk = stripQuotes(t.removePrefix("psk="))
                        t.startsWith("key_mgmt=") -> keyMgmt = t.removePrefix("key_mgmt=").trim()
                    }
                }
                if (ssid.isNotBlank()) {
                    map[ssid] = SavedWifiNetwork(ssid = ssid, password = psk, security = keyMgmt)
                }
            }
        }

        val list = map.values.toList()
        return list to "Parsed ${list.size} records from $usedSource"
    }

    // ---------------------------------------------------------------------
    // 2. Display DPI & Resolution Adjustment (Root, Shizuku, ADB)
    // ---------------------------------------------------------------------
    fun readDisplayMetrics(): DisplayWmInfo {
        if (!RootShell.hasPrivilegedAccess()) return DisplayWmInfo()
        val raw = RootShell.exec("wm size 2>/dev/null; wm density 2>/dev/null")
        var physW = 0; var physH = 0; var ovW = 0; var ovH = 0
        var physD = 0; var ovD = 0
        val sizeRe = Regex("""(\d+)x(\d+)""")
        val numRe = Regex("""(\d+)""")
        for (line in raw.lines()) {
            val low = line.lowercase(Locale.US)
            when {
                low.contains("physical size") -> sizeRe.find(line)?.let {
                    physW = it.groupValues[1].toIntOrNull() ?: 0
                    physH = it.groupValues[2].toIntOrNull() ?: 0
                }
                low.contains("override size") -> sizeRe.find(line)?.let {
                    ovW = it.groupValues[1].toIntOrNull() ?: 0
                    ovH = it.groupValues[2].toIntOrNull() ?: 0
                }
                low.contains("physical density") -> numRe.find(line)?.let {
                    physD = it.groupValues[1].toIntOrNull() ?: 0
                }
                low.contains("override density") -> numRe.find(line)?.let {
                    ovD = it.groupValues[1].toIntOrNull() ?: 0
                }
            }
        }
        return DisplayWmInfo(physW, physH, ovW, ovH, physD, ovD)
    }

    /**
     * Applies resolution & DPI cleanly. Automatically normalizes dimA/dimB so portrait physical
     * screens (physicalWidth < physicalHeight) receive `wm size shortSide x longSide`.
     */
    fun applyDisplayOverride(
        dimA: Int?,
        dimB: Int?,
        density: Int?,
        physW: Int = 1080,
        physH: Int = 2400
    ): Pair<Boolean, String> {
        if (!RootShell.hasPrivilegedAccess()) return false to "Requires Shizuku, ADB, or Root"
        val cmds = ArrayList<String>(2)
        if (dimA != null && dimB != null) {
            val shortSide = minOf(dimA, dimB)
            val longSide = maxOf(dimA, dimB)
            if (shortSide !in 480..2560 || longSide !in 800..4800) {
                return false to "Unsafe resolution bounds (480..2560 x 800..4800)"
            }
            val (w, h) = if (physW > physH && physH > 0) longSide to shortSide else shortSide to longSide
            cmds.add("wm size ${w}x${h}")
        }
        if (density != null) {
            if (density !in 160..800) {
                return false to "Unsafe DPI bounds (160..800)"
            }
            cmds.add("wm density $density")
        }
        if (cmds.isEmpty()) return false to "Nothing to apply"
        val (rc, out) = RootShell.execWithExitCode(cmds.joinToString(" && "))
        return (rc == 0) to if (rc == 0) "Applied display override" else "Failed: ${out.take(80)}"
    }

    /**
     * Bulletproof DPI/Resolution override:
     * 1. Saves previous `pointer_location` and enables the live touch-alignment overlay (like Scene).
     * 2. Arms `pendingDpiDeadlineMs` BEFORE changing wm size/density so the 30s safety overlay
     *    cannot be lost even if Android recreates the Activity.
     * 3. Spawns a detached OS-level shell watchdog that automatically runs `wm size reset; wm density reset`
     *    after 31s if the user doesn't tap SAVE — even if the app crashes or touch stops working!
     */
    fun applyDisplayOverrideWithSafety(
        dimA: Int?,
        dimB: Int?,
        density: Int?,
        physW: Int = 1080,
        physH: Int = 2400,
        timeoutSec: Int = 30
    ): Pair<Boolean, String> {
        if (!RootShell.hasPrivilegedAccess()) return false to "Requires Shizuku, ADB, or Root"
        val cmds = ArrayList<String>(2)
        if (dimA != null && dimB != null) {
            val shortSide = minOf(dimA, dimB)
            val longSide = maxOf(dimA, dimB)
            if (shortSide !in 480..2560 || longSide !in 800..4800) {
                return false to "Unsafe resolution bounds (480..2560 x 800..4800)"
            }
            val (w, h) = if (physW > physH && physH > 0) longSide to shortSide else shortSide to longSide
            cmds.add("wm size ${w}x${h}")
        }
        if (density != null) {
            if (density !in 160..800) {
                return false to "Unsafe DPI bounds (160..800)"
            }
            cmds.add("wm density $density")
        }
        if (cmds.isEmpty()) return false to "Nothing to apply"

        val deadline = System.currentTimeMillis() + (timeoutSec * 1000L)
        _pendingDpiDeadlineMs.value = deadline

        val applyCmd = cmds.joinToString(" && ")
        val watchdogWait = timeoutSec + 1
        val script = """
            OLD_PL=$(settings get system pointer_location 2>/dev/null | tr -dc '0-9')
            printf '%s
' "${'$'}{OLD_PL:-0}" > '$DPI_OLD_PL_FILE' 2>/dev/null
            printf '%s
' "$deadline" > '$DPI_PENDING_FLAG' 2>/dev/null
            settings put system pointer_location 1 2>/dev/null
            $applyCmd
            RC=${'$'}?
            if [ "${'$'}RC" -eq 0 ]; then
              (sleep $watchdogWait; if [ -f '$DPI_PENDING_FLAG' ]; then rm -f '$DPI_PENDING_FLAG'; wm size reset 2>/dev/null; wm density reset 2>/dev/null; O=$(cat '$DPI_OLD_PL_FILE' 2>/dev/null); [ "${'$'}O" = "1" ] || settings put system pointer_location 0 2>/dev/null; fi) </dev/null >/dev/null 2>&1 &
              echo APPLY_OK
            else
              rm -f '$DPI_PENDING_FLAG' 2>/dev/null
              [ "${'$'}{OLD_PL:-0}" = "1" ] || settings put system pointer_location 0 2>/dev/null
              echo APPLY_FAIL
            fi
        """.trimIndent()
        val out = RootShell.exec(script)
        return if (out.contains("APPLY_OK")) {
            true to "Verify display & touch within ${timeoutSec}s"
        } else {
            _pendingDpiDeadlineMs.value = 0L
            false to "Failed applying override: ${out.take(80)}"
        }
    }

    fun confirmDpiOverride(): Pair<Boolean, String> {
        _pendingDpiDeadlineMs.value = 0L
        RootShell.exec(
            """
            rm -f '$DPI_PENDING_FLAG' 2>/dev/null
            O=$(cat '$DPI_OLD_PL_FILE' 2>/dev/null)
            [ "${'$'}O" = "1" ] || settings put system pointer_location 0 2>/dev/null
            """.trimIndent()
        )
        return true to "Saved display override"
    }

    fun revertDpiOverride(): Pair<Boolean, String> {
        _pendingDpiDeadlineMs.value = 0L
        if (!RootShell.hasPrivilegedAccess()) return false to "Requires Shizuku, ADB, or Root"
        val (rc, _) = RootShell.execWithExitCode(
            """
            rm -f '$DPI_PENDING_FLAG' 2>/dev/null
            wm size reset 2>/dev/null
            wm density reset 2>/dev/null
            O=$(cat '$DPI_OLD_PL_FILE' 2>/dev/null)
            [ "${'$'}O" = "1" ] || settings put system pointer_location 0 2>/dev/null
            """.trimIndent()
        )
        return (rc == 0) to if (rc == 0) "Restored native resolution & DPI" else "Reset command failed"
    }

    fun resetDisplayOverride(): Pair<Boolean, String> = revertDpiOverride()

    // ---------------------------------------------------------------------
    // 3. Device Model Modifier (5 ro.product.* props: resetprop + Magisk/KSU Module)
    // ---------------------------------------------------------------------
    fun readDeviceProps(): DeviceModelInfo {
        if (!DeviceCaps.canUseRootTuning()) return DeviceModelInfo()
        val raw = RootShell.exec(
            """
            printf 'MODEL='; getprop ro.product.model 2>/dev/null
            printf '\nBRAND='; getprop ro.product.brand 2>/dev/null
            printf '\nNAME='; getprop ro.product.name 2>/dev/null
            printf '\nDEV='; getprop ro.product.device 2>/dev/null
            printf '\nMFR='; getprop ro.product.manufacturer 2>/dev/null
            printf '\nMOD='; [ -f '$SPOOF_MOD_DIR/system.prop' ] && echo 1 || echo 0
            printf '\nRP='; (command -v resetprop >/dev/null 2>&1 || [ -x /data/adb/ksu/bin/resetprop ] || [ -x /data/adb/magisk/resetprop ]) && echo 1 || echo 0
            """.trimIndent()
        )
        val kv = HashMap<String, String>(8)
        for (line in raw.lines()) {
            val eq = line.indexOf('=')
            if (eq > 0) kv[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return DeviceModelInfo(
            model = kv["MODEL"].orEmpty().ifBlank { Build.MODEL },
            brand = kv["BRAND"].orEmpty().ifBlank { Build.BRAND },
            productName = kv["NAME"].orEmpty().ifBlank { Build.PRODUCT },
            device = kv["DEV"].orEmpty().ifBlank { Build.DEVICE },
            manufacturer = kv["MFR"].orEmpty().ifBlank { Build.MANUFACTURER },
            hasSpoofModule = kv["MOD"] == "1",
            hasResetprop = kv["RP"] == "1"
        )
    }

    private fun cleanPropVal(v: String): String =
        v.trim().replace("'", "").replace("\"", "").replace("\n", "").replace("\r", "")

    fun applyDeviceModelLive(
        model: String,
        brand: String,
        productName: String,
        device: String,
        manufacturer: String
    ): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val m = cleanPropVal(model); val b = cleanPropVal(brand)
        val n = cleanPropVal(productName); val d = cleanPropVal(device)
        val mfr = cleanPropVal(manufacturer).ifBlank { b }
        if (m.isBlank() || b.isBlank()) return false to "ro.product.model and ro.product.brand cannot be empty"
        val script = buildString {
            appendLine("RP=$(command -v resetprop 2>/dev/null || ([ -x /data/adb/ksu/bin/resetprop ] && echo /data/adb/ksu/bin/resetprop) || ([ -x /data/adb/magisk/resetprop ] && echo /data/adb/magisk/resetprop))")
            appendLine("[ -n \"\$RP\" ] || { echo NO_RESETPROP; exit 1; }")
            for (p in listOf("ro.product.model", "ro.product.system.model", "ro.product.vendor.model", "ro.product.odm.model")) {
                appendLine("\"\$RP\" '$p' '$m'")
            }
            for (p in listOf("ro.product.brand", "ro.product.system.brand", "ro.product.vendor.brand")) {
                appendLine("\"\$RP\" '$p' '$b'")
            }
            if (n.isNotBlank()) {
                for (p in listOf("ro.product.name", "ro.product.system.name", "ro.product.vendor.name")) {
                    appendLine("\"\$RP\" '$p' '$n'")
                }
            }
            if (d.isNotBlank()) {
                for (p in listOf("ro.product.device", "ro.product.system.device", "ro.product.vendor.device")) {
                    appendLine("\"\$RP\" '$p' '$d'")
                }
            }
            if (mfr.isNotBlank()) {
                for (p in listOf("ro.product.manufacturer", "ro.product.system.manufacturer", "ro.product.vendor.manufacturer")) {
                    appendLine("\"\$RP\" '$p' '$mfr'")
                }
            }
            appendLine("echo LIVE_OK")
        }
        val (rc, out) = RootShell.execWithExitCode(script)
        return if (rc == 0 && out.contains("LIVE_OK")) {
            true to "Live resetprop applied: $b $m"
        } else if (out.contains("NO_RESETPROP")) {
            false to "resetprop binary not found (use Save & Reboot to export Magisk/KSU module)"
        } else {
            false to "resetprop failed: ${out.take(80)}"
        }
    }

    fun exportDeviceSpoofModule(
        model: String,
        brand: String,
        productName: String,
        device: String,
        manufacturer: String
    ): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val m = cleanPropVal(model); val b = cleanPropVal(brand)
        val n = cleanPropVal(productName); val d = cleanPropVal(device)
        val mfr = cleanPropVal(manufacturer).ifBlank { b }
        if (m.isBlank() || b.isBlank()) return false to "ro.product.model and ro.product.brand cannot be empty"

        val propFile = buildString {
            appendLine("ro.product.model=$m")
            appendLine("ro.product.system.model=$m")
            appendLine("ro.product.vendor.model=$m")
            appendLine("ro.product.odm.model=$m")
            appendLine("ro.product.brand=$b")
            appendLine("ro.product.system.brand=$b")
            appendLine("ro.product.vendor.brand=$b")
            if (n.isNotBlank()) {
                appendLine("ro.product.name=$n")
                appendLine("ro.product.system.name=$n")
                appendLine("ro.product.vendor.name=$n")
            }
            if (d.isNotBlank()) {
                appendLine("ro.product.device=$d")
                appendLine("ro.product.system.device=$d")
                appendLine("ro.product.vendor.device=$d")
            }
            appendLine("ro.product.manufacturer=$mfr")
            appendLine("ro.product.system.manufacturer=$mfr")
            appendLine("ro.product.vendor.manufacturer=$mfr")
        }
        val modProp = """
            id=perfcat_device_spoof
            name=PerfCat Device Model Spoofer
            version=v1.0
            versionCode=1
            author=PerfCat
            description=Safe systemless device model props ($b $m) exported by PerfCat.
        """.trimIndent() + "\n"

        val b64Mod = android.util.Base64.encodeToString(modProp.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val b64Sys = android.util.Base64.encodeToString(propFile.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val (rc, _) = RootShell.execWithExitCode(
            "mkdir -p '$SPOOF_MOD_DIR' && " +
                "printf '%s' '$b64Mod' | base64 -d > '$SPOOF_MOD_DIR/module.prop' && " +
                "printf '%s' '$b64Sys' | base64 -d > '$SPOOF_MOD_DIR/system.prop' && " +
                "chmod 0644 '$SPOOF_MOD_DIR/module.prop' '$SPOOF_MOD_DIR/system.prop'"
        )
        return (rc == 0) to if (rc == 0) {
            "Saved systemless module ($SPOOF_MOD_DIR)."
        } else {
            "Failed creating Magisk/KernelSU module at $SPOOF_MOD_DIR"
        }
    }

    fun removeDeviceSpoofModule(): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        RootShell.exec("rm -rf '$SPOOF_MOD_DIR' 2>/dev/null")
        return true to "Removed spoof module (reboot to restore stock props)"
    }

    fun rebootDevice(): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val (rc, out) = RootShell.execWithExitCode("svc power reboot || reboot")
        return (rc == 0) to out
    }

    // ---------------------------------------------------------------------
    // 4. Wi-Fi MAC Address Changer (Solution 1 & Solution 2 + Boot Retain)
    // ---------------------------------------------------------------------
    private val MAC_RE = Regex("^[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}$")

    fun isValidMac(mac: String): Boolean = MAC_RE.matches(mac.trim())

    fun generateRandomMac(): String {
        val bytes = ByteArray(6) { Random.nextInt(0, 256).toByte() }
        bytes[0] = ((bytes[0].toInt() and 0xFE) or 0x02).toByte()
        return bytes.joinToString(":") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    }

    fun readWifiMac(): WifiMacInfo {
        if (!DeviceCaps.canUseRootTuning()) return WifiMacInfo()
        val raw = RootShell.exec(
            """
            IFACE="wlan0"
            for I in wlan0 wlan1 swlan0; do
              if [ -r "/sys/class/net/${'$'}I/address" ]; then IFACE="${'$'}I"; break; fi
            done
            CUR=$(cat "/sys/class/net/${'$'}IFACE/address" 2>/dev/null | head -n 1)
            if [ -n "${'$'}CUR" ] && [ ! -f '$ORIG_MAC_FILE' ]; then
              printf '%s\n' "${'$'}CUR" > '$ORIG_MAC_FILE' 2>/dev/null
            fi
            ORIG=$(cat '$ORIG_MAC_FILE' 2>/dev/null | head -n 1)
            printf 'IFACE=%s\nCUR=%s\nORIG=%s\n' "${'$'}IFACE" "${'$'}CUR" "${'$'}ORIG"
            """.trimIndent()
        )
        var iface = "wlan0"; var cur = ""; var orig = ""
        for (line in raw.lines()) {
            when {
                line.startsWith("IFACE=") -> iface = line.removePrefix("IFACE=").trim().ifBlank { "wlan0" }
                line.startsWith("CUR=") -> cur = line.removePrefix("CUR=").trim()
                line.startsWith("ORIG=") -> orig = line.removePrefix("ORIG=").trim()
            }
        }
        return WifiMacInfo(iface, cur, orig)
    }

    /** Solution 1: Direct netlink interface down -> set address -> up. */
    fun applyMacSolution1(newMac: String): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val mac = newMac.trim().lowercase(Locale.US)
        if (!isValidMac(mac)) return false to "Invalid MAC format (expected xx:xx:xx:xx:xx:xx)"
        val info = readWifiMac()
        val iface = info.iface
        RootShell.exec(
            "ip link set '$iface' down 2>/dev/null; " +
                "(ip link set '$iface' address '$mac' 2>/dev/null || ifconfig '$iface' hw ether '$mac' 2>/dev/null); " +
                "ip link set '$iface' up 2>/dev/null"
        )
        val after = readWifiMac().currentMac.lowercase(Locale.US)
        return if (after == mac) {
            true to "Solution 1 applied: $iface -> $after"
        } else {
            false to "Kernel kept '$after' (try Solution 2 for Android 10+ Wi-Fi drivers)"
        }
    }

    /** Solution 2 (Android 10+ / Q+): Disable connected MAC randomization + cycle Wi-Fi + hw ether / ip link. */
    fun applyMacSolution2(newMac: String): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val mac = newMac.trim().lowercase(Locale.US)
        if (!isValidMac(mac)) return false to "Invalid MAC format (expected xx:xx:xx:xx:xx:xx)"
        val info = readWifiMac()
        val iface = info.iface
        RootShell.exec(
            """
            cmd wifi set-connected-mac-randomization-enabled false 2>/dev/null
            svc wifi disable 2>/dev/null
            sleep 0.6
            ip link set '$iface' down 2>/dev/null
            ip link set '$iface' address '$mac' 2>/dev/null || ifconfig '$iface' hw ether '$mac' 2>/dev/null
            ip link set '$iface' up 2>/dev/null
            sleep 0.3
            svc wifi enable 2>/dev/null
            sleep 1.0
            ip link set '$iface' address '$mac' 2>/dev/null || true
            """.trimIndent()
        )
        val after = readWifiMac().currentMac.lowercase(Locale.US)
        return if (after == mac) {
            true to "Solution 2 applied: $iface -> $after"
        } else {
            false to "Driver reset MAC to '$after' (firmware locks hardware MAC on this chip)"
        }
    }

    fun applyRetainedMacOnBoot(prefs: PrefsStore) {
        if (!prefs.customMacAutoApply || !DeviceCaps.canUseRootTuning()) return
        val mac = prefs.customMacAddress
        if (!isValidMac(mac)) return
        if (prefs.customMacSolution == 2) applyMacSolution2(mac) else applyMacSolution1(mac)
    }

    fun restoreOriginalMac(prefs: PrefsStore): Pair<Boolean, String> {
        prefs.customMacAutoApply = false
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val info = readWifiMac()
        if (info.originalMac.isBlank() || !isValidMac(info.originalMac)) {
            RootShell.exec("cmd wifi set-connected-mac-randomization-enabled true 2>/dev/null; svc wifi disable; sleep 0.5; svc wifi enable")
            return true to "Restored default Wi-Fi MAC"
        }
        RootShell.exec("cmd wifi set-connected-mac-randomization-enabled true 2>/dev/null")
        return applyMacSolution1(info.originalMac)
    }

    // ---------------------------------------------------------------------
    // 5. Force DEX2OAT Compile (speed-profile, speed, everything, reset, compact)
    // ---------------------------------------------------------------------
    fun runDex2Oat(mode: String, targetPackage: String? = null): Pair<Boolean, String> {
        if (!RootShell.hasPrivilegedAccess()) return false to "Requires Shizuku, ADB, or Root"
        val escPkg = targetPackage?.replace("'", "")
        val artFilter = when (mode) {
            "compact" -> "space-profile"
            else -> mode
        }
        val cmd = when {
            mode == "reset" && !escPkg.isNullOrBlank() -> "cmd package compile --reset '$escPkg'"
            mode == "reset" -> "cmd package compile --reset -a"
            !escPkg.isNullOrBlank() -> "cmd package compile -m $artFilter -f '$escPkg'"
            else -> "cmd package compile -m $artFilter -f -a"
        }
        val (rc, out) = RootShell.execWithExitCode(cmd)
        val cleanOut = out.trim().ifBlank { if (rc == 0) "Success" else "Exit code $rc" }
        return (rc == 0) to cleanOut
    }
}
