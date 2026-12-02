package com.perfcat.app.root

data class MtkExclusiveState(
    val isMediaTek: Boolean = false,
    val thermalDisguiseSupported: Boolean = false,
    val outstandingPerfOn: Boolean = false,
    val maxTtjRaw: String = "",
    val boardTempRaw: String = "",
    val fpsgoSupported: Boolean = false,
    val fpsgoEnabled: Boolean = false,
    val fbtCeilingSupported: Boolean = false,
    val fbtCeilingEnabled: Boolean = false
)

/**
 * MediaTek / Dimensity Exclusive Tuning Controller (Root):
 * - Outstanding performance (MTK 8X00 / 9X00 thermal TTJ + board_sensor_temp disguise)
 * - FPSGO enable/disable (`/sys/kernel/fpsgo/common/fpsgo_enable`)
 * - FBT ceiling enable/disable (`/sys/kernel/fpsgo/fbt/enable_ceiling`)
 */
object MtkExclusiveController {
    private const val BOARD_TEMP = "/sys/class/thermal/thermal_message/board_sensor_temp"
    private const val MAX_TTJ = "/sys/kernel/thermal/max_ttj"
    private const val TTJ = "/sys/kernel/thermal/ttj"
    private const val FPSGO_EN = "/sys/kernel/fpsgo/common/fpsgo_enable"
    private const val FBT_CEIL = "/sys/kernel/fpsgo/fbt/enable_ceiling"

    fun readState(): MtkExclusiveState {
        val isMtk = DeviceCaps.isDuchamp ||
            MtkHardware.socModelName.startsWith("MT", ignoreCase = true) ||
            MtkHardware.gpuVendor.contains("mtk", ignoreCase = true) ||
            android.os.Build.HARDWARE.contains("mt", ignoreCase = true)

        if (!DeviceCaps.canUseRootTuning()) {
            return MtkExclusiveState(isMediaTek = isMtk)
        }

        val raw = RootShell.exec(
            """
            printf 'TD='; getprop vtools.thermal.disguise 2>/dev/null
            printf '\nTW='; ([ -w '$MAX_TTJ' ] || [ -w '$TTJ' ] || [ -w '$BOARD_TEMP' ]) && echo 1 || echo 0
            printf '\nMTTJ='; head -n 1 '$MAX_TTJ' 2>/dev/null
            printf '\nBT='; head -n 1 '$BOARD_TEMP' 2>/dev/null
            printf '\nFS='; [ -e '$FPSGO_EN' ] && echo 1 || echo 0
            printf '\nFV='; head -n 1 '$FPSGO_EN' 2>/dev/null
            printf '\nCS='; [ -e '$FBT_CEIL' ] && echo 1 || echo 0
            printf '\nCV='; head -n 1 '$FBT_CEIL' 2>/dev/null
            """.trimIndent()
        )
        val kv = HashMap<String, String>(10)
        for (line in raw.lines()) {
            val eq = line.indexOf('=')
            if (eq > 0) kv[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        val mttj = kv["MTTJ"].orEmpty()
        val td = kv["TD"].orEmpty()
        val outPerf = td == "1" || mttj.contains("105000")
        val fs = kv["FS"] == "1"
        val cs = kv["CS"] == "1"
        return MtkExclusiveState(
            isMediaTek = isMtk || fs || cs || kv["TW"] == "1",
            thermalDisguiseSupported = kv["TW"] == "1",
            outstandingPerfOn = outPerf,
            maxTtjRaw = mttj,
            boardTempRaw = kv["BT"].orEmpty(),
            fpsgoSupported = fs,
            fpsgoEnabled = kv["FV"] == "1",
            fbtCeilingSupported = cs,
            fbtCeilingEnabled = kv["CV"] == "1"
        )
    }

    fun setOutstandingPerformance(enable: Boolean): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val cmd = if (enable) {
            """
            echo 34900 > '$BOARD_TEMP' 2>/dev/null
            echo "MAX_TTJ 105000 100000 97000" > '$MAX_TTJ' 2>/dev/null
            echo "TTJ 105000 100000 97000" > '$TTJ' 2>/dev/null
            setprop vtools.thermal.disguise 1
            echo OK
            """.trimIndent()
        } else {
            """
            echo 36500 > '$BOARD_TEMP' 2>/dev/null
            echo "MAX_TTJ 90000 90000 90000" > '$MAX_TTJ' 2>/dev/null
            echo "TTJ 90000 90000 90000" > '$TTJ' 2>/dev/null
            setprop vtools.thermal.disguise 0
            echo OK
            """.trimIndent()
        }
        val out = RootShell.exec(cmd)
        val ok = out.contains("OK")
        return ok to if (enable) {
            "Outstanding performance ON (TTJ 105/100/97°C · board 34.9°C)"
        } else {
            "Outstanding performance OFF (restored TTJ 90°C · board 36.5°C)"
        }
    }

    fun setFpsgoEnabled(enable: Boolean): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val v = if (enable) "1" else "0"
        val ok = RootShell.writeFile(FPSGO_EN, v)
        return ok to if (ok) "FPSGO ${if (enable) "enabled" else "disabled"}" else "Kernel rejected write to fpsgo_enable"
    }

    fun setFbtCeilingEnabled(enable: Boolean): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val v = if (enable) "1" else "0"
        val ok = RootShell.writeFile(FBT_CEIL, v)
        return ok to if (ok) "FBT ceiling ${if (enable) "enabled" else "disabled"}" else "Kernel rejected write to enable_ceiling"
    }
}
