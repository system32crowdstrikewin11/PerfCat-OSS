package com.perfcat.app.root

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import java.io.File
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import com.perfcat.app.data.ClusterConfig
import com.perfcat.app.data.CoreSnapshot
import com.perfcat.app.data.PrefsStore
import com.perfcat.app.data.ProcessStat
import com.perfcat.app.data.SubsystemClockInfo
import com.perfcat.app.data.ThermalSnapshot
import java.util.concurrent.Executors

object MtkHardware {

    // Exact MT6897 LPDDR5X DVFSRC frequency reference steps (in Hz) — used on duchamp/MT6897
    val MT6897_DDR_REF_HZ = listOf(
        800_000_000L,
        1_600_000_000L,
        1_866_000_000L,
        2_133_000_000L,
        3_094_000_000L,
        4_100_000_000L,
        5_500_000_000L,
        6_400_000_000L,
        8_533_000_000L
    )

    private val MALI_DEVFREQ_CANDIDATES = listOf(
        "/sys/class/kgsl/kgsl-3d0/devfreq",
        "/sys/devices/platform/soc/13000000.mali/devfreq/13000000.mali",
        "/sys/devices/platform/13000000.mali/devfreq/13000000.mali",
        "/sys/class/devfreq/13000000.mali"
    )
    private val DDR_DEVFREQ_CANDIDATES = listOf(
        "/sys/devices/platform/soc/1c00f000.dvfsrc/mtk-dvfsrc-devfreq/devfreq/mtk-dvfsrc-devfreq",
        "/sys/class/devfreq/mtk-dvfsrc-devfreq",
        "/sys/devices/system/cpu/bus_dcvs/DDR"
    )
    private val UFS_DEVFREQ_CANDIDATES = listOf(
        "/sys/devices/platform/soc/112b0000.ufshci/devfreq/112b0000.ufshci",
        "/sys/devices/platform/112b0000.ufshci/devfreq/112b0000.ufshci",
        "/sys/devices/platform/soc/11270000.ufshci/devfreq/11270000.ufshci",
        "/sys/class/devfreq/112b0000.ufshci"
    )

    const val KGSL_DIR = "/sys/class/kgsl/kgsl-3d0"
    const val EXYNOS_GPU_DIR = "/sys/kernel/gpu"
    const val MALI_POWER_POLICY = "/sys/class/misc/mali0/device/power_policy"
    const val GED_UTILIZATION = "/sys/kernel/ged/hal/gpu_utilization"
    const val GED_BOOST_LEVEL = "/sys/kernel/ged/hal/gpu_boost_level"
    const val GED_BOOST_ENABLE = "/sys/module/ged/parameters/ged_boost_enable"
    const val GED_GPU_LOADING = "/sys/module/ged/parameters/gpu_loading"
    const val GED_DVFS_ENABLE = "/sys/module/ged/parameters/gpu_dvfs_enable"
    const val GED_HAL_UPBOUND = "/sys/kernel/ged/hal/custom_upbound_gpu_freq"
    const val GED_HAL_BOOST = "/sys/kernel/ged/hal/custom_boost_gpu_freq"
    const val GED_PARAM_UPBOUND = "/sys/module/ged/parameters/gpu_cust_upbound_freq"
    const val GED_PARAM_BOTTOM = "/sys/module/ged/parameters/gpu_bottom_freq"
    const val GPUFREQV2_STATUS = "/proc/gpufreqv2/gpufreq_status"
    const val GPUFREQV2_OPP_TABLE = "/proc/gpufreqv2/gpu_working_opp_table"
    const val GPUFREQV2_STACK_OPP_TABLE = "/proc/gpufreqv2/stack_working_opp_table"
    const val GPUFREQV2_FIX_OPP = "/proc/gpufreqv2/fix_target_opp_index"
    const val GPUFREQ_V1_VAR = "/proc/gpufreq/gpufreq_var_dump"
    const val GPUFREQ_V1_OPP = "/proc/gpufreq/gpufreq_opp_dump"
    const val GPUFREQ_V1_SET = "/proc/gpufreq/gpufreq_opp_freq"

    const val THERMAL_SCONFIG = "/sys/class/thermal/thermal_message/sconfig"
    const val THERMAL_CPU_LIMITS = "/sys/class/thermal/thermal_message/cpu_limits"
    const val MTK_PERFSERV_FREQ = "/proc/powerhal_cpu_ctrl/perfserv_freq"

    @Volatile var cpuCoreCount: Int = 8
        private set
    @Volatile var clusterRanges: List<IntRange> = listOf(0..3, 4..6, 7..7)
        private set
    @Volatile var gpuVendor: String = "unknown" // mtk_mali | qcom_kgsl | exynos | powervr | devfreq
        private set
    @Volatile var maliDevfreqDir: String? = null
        private set
    @Volatile var gpuCurPath: String? = null
        private set
    @Volatile var ddrDevfreqDir: String? = null
        private set
    @Volatile var dvfsrcDumpPath: String? = null
        private set
    @Volatile var ufsDevfreqDir: String? = null
        private set
    @Volatile var ufsClkPath: String? = null
        private set
    @Volatile var gpuLoadPath: String? = null
    @Volatile var gpuInfoModel: String = ""
        private set
    @Volatile var gpufreqStatusPath: String? = null
        private set
    @Volatile var gpufreqV1VarPath: String? = null
        private set
    @Volatile var gpufreqV1OppPath: String? = null
        private set
    @Volatile var pvrStatusPath: String? = null
        private set
    @Volatile var socModelName: String = DeviceCaps.safeBuildSocModel().ifBlank { Build.HARDWARE.uppercase() }
        private set

    @Volatile var tzCpuPath: String? = null
        private set
    @Volatile var tzGpuPath: String? = null
        private set
    @Volatile var tzDdrPath: String? = null
        private set
    @Volatile var tzSocPath: String? = null
        private set

    @Volatile var glRenderer: String = "Mobile GPU"
        private set
    @Volatile var glVersion: String = "OpenGL ES 3.2"
        private set
    @Volatile var glDriverDetail: String = ""
        private set

    private val prevTotal = LongArray(13)
    private val prevIdle = LongArray(13)
    private var prevProcCpuTotal = 0L
    private val prevProcTicks = HashMap<Int, Long>()

    @Volatile private var initialized = false
    private val glExecutor = Executors.newSingleThreadExecutor()

    private val WHITESPACE = Regex("\\s+")
    private val FIRST_INT = Regex("\\d+")
    private val BRACKETED = Regex("\\[([^\\]]+)\\]")
    private val CPUINFO_TOTAL_RE = Regex("([0-9.]+)%\\s+TOTAL:")
    private val THERM_SVC_RE = Regex("Temperature\\{mValue=([0-9.-]+),\\s*mType=(\\d+),\\s*mName=([^,\\}]+)")

    private const val SH_READ_FN =
        "_r() { _v=\"\"; read -r _v < \"\$1\" 2>/dev/null; [ -n \"\$_v\" ] && printf '%s=%s\\n' \"\$2\" \"\$_v\"; }"

    fun resetProbe() {
        initialized = false
        basicProbed = false
        lastCpuInfoMs = 0L
        lastThermSvcMs = 0L
        cachedAdvMaxCpuMhz = 0
        cachedAdvMaxGpuMhz = 0
        cachedAdvMaxDdrMhz = 0
        cachedMtkGpuOppTable = null
        cachedHasMtkGedNodes = null
        UniversalChargeController.resetProbe()
    }

    private fun parseClusterSpec(spec: String?) {
        if (spec.isNullOrBlank()) return
        val parsed = spec.split(",").mapNotNull { seg ->
            val t = seg.trim()
            if (t.isEmpty()) return@mapNotNull null
            if (t.contains('-')) {
                val a = t.substringBefore('-').toIntOrNull()
                val b = t.substringAfter('-').toIntOrNull()
                if (a != null && b != null && a <= b) a..b else null
            } else {
                t.toIntOrNull()?.let { it..it }
            }
        }
        if (parsed.isNotEmpty()) clusterRanges = parsed
    }

    private fun topologyBadge(): String {
        val sizes = clusterRanges.map { (it.last - it.first + 1).coerceAtLeast(1) }
        return if (sizes.size >= 2) sizes.joinToString("+") else "${cpuCoreCount}C"
    }

    fun initIfNeeded() {
        if (initialized) return
        initialized = true
        probePaths()
        glExecutor.execute { probeGlInfo() }
    }

    private fun readPropUnprivileged(prop: String): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("getprop", prop))
            val line = p.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
            p.waitFor()
            line
        } catch (_: Exception) {
            ""
        }
    }

    private fun readPropAny(prop: String): String =
        if (RootShell.hasPrivilegedAccess()) RootShell.exec("getprop $prop 2>/dev/null").trim()
        else readPropUnprivileged(prop)

    private fun detectSocDisplayName() {
        val cands = listOf(
            DeviceCaps.safeBuildSocModel(),
            readPropAny("ro.soc.model"),
            readPropAny("ro.vendor.soc.model.external_name"),
            readPropAny("ro.vendor.mediatek.platform"),
            readPropAny("ro.mediatek.platform"),
            readPropAny("ro.hardware.chipname"),
            readPropAny("ro.board.platform"),
            Build.HARDWARE
        ).map { it.trim() }.filter { it.isNotBlank() && !it.equals("unknown", true) }

        var rawSoc = cands.firstOrNull().orEmpty()
        if (rawSoc.matches(Regex("(?i)^MT\\d{4}$"))) {
            val detailed = cands.firstOrNull { c ->
                c.startsWith(rawSoc, ignoreCase = true) && c.length > rawSoc.length
            }
            if (!detailed.isNullOrBlank()) rawSoc = detailed
        }

        val up = rawSoc.uppercase()
        val topo = topologyBadge()
        socModelName = if (up.isNotBlank()) "$up ($topo)" else "SoC ($topo)"
    }

    fun probePaths() {
        val nativeInit = NativeBridge.request("INIT")
        if (nativeInit != null) {
            for (line in nativeInit.lines()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val k = line.substring(0, eq)
                val v = line.substring(eq + 1).trim().takeIf { it.isNotEmpty() }
                when (k) {
                    "cpus" -> cpuCoreCount = v?.toIntOrNull()?.coerceIn(1, 12) ?: 8
                    "clusters" -> parseClusterSpec(v)
                    "gpu_vendor" -> gpuVendor = v ?: "unknown"
                    "mali" -> maliDevfreqDir = v
                    "gpu_cur" -> gpuCurPath = v
                    "gpuinfo" -> if (!v.isNullOrBlank()) { gpuInfoModel = v; if (glRenderer == "Mobile GPU") glRenderer = v.substringBefore(" cores").trim() }
                    "ddr" -> ddrDevfreqDir = v
                    "dvfsrc_dump" -> dvfsrcDumpPath = v
                    "ufs" -> ufsDevfreqDir = v
                    "ufs_clk" -> ufsClkPath = v
                    "gpuload" -> gpuLoadPath = v
                    "gpufreq_st" -> gpufreqStatusPath = v
                    "gpufreq_v1" -> gpufreqV1VarPath = v
                    "gpufreq_opp" -> gpufreqV1OppPath = v
                    "pvr_st" -> pvrStatusPath = v
                    "tz_cpu" -> tzCpuPath = v
                    "tz_gpu" -> tzGpuPath = v
                    "tz_ddr" -> tzDdrPath = v
                    "tz_soc" -> tzSocPath = v
                }
            }
            detectSocDisplayName()
            return
        }

        val script = buildString {
            appendLine("echo '---CPUS---'")
            appendLine("ls -d /sys/devices/system/cpu/cpu[0-9]* 2>/dev/null | grep -E 'cpu[0-9]+$' | wc -l")
            appendLine("echo '---GPUVENDOR---'")
            appendLine("[ -d '$KGSL_DIR' ] && echo 'qcom_kgsl'")
            appendLine("([ -d /sys/module/pvrsrvkm ] || [ -d /sys/class/pvr ] || [ -r /sys/kernel/debug/pvr/status ]) && echo 'powervr'")
            appendLine("([ -r '$GPUFREQV2_STATUS' ] || [ -r '$GPUFREQ_V1_VAR' ] || [ -r '$GPUFREQ_V1_OPP' ]) && echo 'mtk_mali'")
            appendLine("[ -d '$EXYNOS_GPU_DIR' ] && echo 'exynos'")
            appendLine("echo '---MALI---'")
            for (p in MALI_DEVFREQ_CANDIDATES) appendLine("[ -d '$p' ] && echo '$p'")
            appendLine("ls -d /sys/class/devfreq/*mali* /sys/class/misc/mali0/device/devfreq/* /sys/class/devfreq/*sgpu* /sys/class/devfreq/*kgsl* /sys/class/devfreq/*powervr* /sys/class/devfreq/*pvr* /sys/class/devfreq/*rgx* /sys/class/devfreq/*gpu* 2>/dev/null")
            appendLine("echo '---GPUCUR---'")
            for (p in listOf(
                "$KGSL_DIR/gpuclk",
                "$KGSL_DIR/clock_mhz",
                "$KGSL_DIR/devfreq/cur_freq",
                "$EXYNOS_GPU_DIR/gpu_clock",
                "/sys/kernel/ged/hal/current_freqency",
                "/sys/kernel/ged/hal/current_frequency",
                "/sys/kernel/debug/ged/hal/current_freqency",
                "/d/ged/hal/current_freqency",
                "/sys/class/misc/mali0/device/cur_freq",
                "/sys/class/misc/mali0/device/clock",
                "/sys/kernel/debug/pvr/gpu_freq"
            )) appendLine("[ -r '$p' ] && echo '$p'")
            appendLine("ls /sys/class/misc/mali0/device/devfreq/*/cur_freq /sys/class/devfreq/*.mali/cur_freq /sys/class/devfreq/*.gpu/cur_freq /sys/devices/platform/*.mali/cur_freq /sys/devices/platform/*.mali/clock /sys/devices/platform/soc/*.mali/cur_freq /sys/devices/platform/soc/*.mali/clock 2>/dev/null")
            appendLine("echo '---DDR---'")
            for (p in DDR_DEVFREQ_CANDIDATES) appendLine("[ -d '$p' ] && echo '$p'")
            appendLine("ls -d /sys/class/devfreq/*dvfsrc* /sys/class/devfreq/*ddr* /sys/class/devfreq/*llcc* /sys/class/devfreq/*mif* 2>/dev/null")
            appendLine("echo '---UFS---'")
            for (p in UFS_DEVFREQ_CANDIDATES) appendLine("[ -d '$p' ] && echo '$p'")
            appendLine("ls -d /sys/class/devfreq/*ufshci* /sys/class/devfreq/*ufshc* /sys/class/devfreq/*ufs* 2>/dev/null")
            appendLine("echo '---GPULOAD---'")
            for (p in listOf(
                "$KGSL_DIR/gpu_busy_percentage",
                "$KGSL_DIR/gpubusy",
                GED_UTILIZATION,
                "/sys/kernel/debug/ged/hal/gpu_utilization",
                "/d/ged/hal/gpu_utilization",
                "$EXYNOS_GPU_DIR/gpu_busy",
                "/sys/class/drm/card0/device/gpu_busy_percent",
                "/sys/class/drm/card1/device/gpu_busy_percent",
                "/sys/class/drm/renderD128/device/gpu_busy_percent",
                "/sys/kernel/debug/pvr/gpu_utilization",
                "/sys/module/pvrsrvkm/parameters/gpu_utilization",
                "/sys/class/misc/mali0/device/utilization",
                "/proc/mali/utilization",
                GED_GPU_LOADING
            )) appendLine("[ -r '$p' ] && echo '$p'")
            appendLine("ls /sys/devices/platform/*.mali/utilization /sys/devices/platform/soc/*.mali/utilization /sys/devices/platform/*.sgpu/utilization /sys/devices/platform/*.sgpu/gpu_busy /sys/devices/platform/*.pvr/utilization /sys/devices/platform/*.rgx/utilization /sys/devices/platform/*.pvr/gpu_busy /sys/devices/platform/*.rgx/gpu_busy 2>/dev/null")
            appendLine("echo '---TZ---'")
            appendLine("for z in /sys/class/thermal/thermal_zone* /sys/devices/virtual/thermal/thermal_zone*; do")
            appendLine("  [ -r \"\$z/temp\" ] || continue")
            appendLine("  _t=\"\"; read -r _t < \"\$z/type\" 2>/dev/null")
            appendLine("  _v=\"\"; read -r _v < \"\$z/temp\" 2>/dev/null")
            appendLine("  [ -n \"\$_t\" ] && [ -n \"\$_v\" ] && [ \"\$_v\" != \"-127000\" ] && [ \"\$_v\" != \"-274000\" ] && [ \"\$_v\" != \"0\" ] && printf '%s=%s\\n' \"\$z/temp\" \"\$_t\"")
            appendLine("done")
            appendLine("[ -r /proc/mtktz/mtktsgpu ] && echo '/proc/mtktz/mtktsgpu=mtktsgpu'")
            appendLine("[ -r /proc/mtktz/mtktscpu ] && echo '/proc/mtktz/mtktscpu=mtktscpu'")
            appendLine("for h in /sys/class/hwmon/hwmon*; do")
            appendLine("  _hn=\"\"; read -r _hn < \"\$h/name\" 2>/dev/null")
            appendLine("  for f in \"\$h\"/temp*_input; do")
            appendLine("    [ -r \"\$f\" ] || continue")
            appendLine("    _lf=\"\${f%_input}_label\"; _hl=\"\"; [ -r \"\$_lf\" ] && read -r _hl < \"\$_lf\" 2>/dev/null")
            appendLine("    printf '%s=%s_%s\\n' \"\$f\" \"\${_hn:-hwmon}\" \"\${_hl:-temp}\"")
            appendLine("  done")
            appendLine("done")
            appendLine("for f in /sys/devices/platform/*.tmu/*temp* /sys/devices/platform/soc/*.tmu/*temp*; do")
            appendLine("  [ -r \"\$f\" ] && printf '%s=%s\\n' \"\$f\" \"\$f\"")
            appendLine("done")
        }
        val out = RootShell.exec(script)
        var section = ""
        val tzMap = mutableListOf<Pair<String, String>>()
        for (raw in out.lines()) {
            val line = raw.trim()
            when (line) {
                "---CPUS---", "---GPUVENDOR---", "---MALI---", "---GPUCUR---", "---DDR---", "---UFS---", "---GPULOAD---", "---TZ---" -> {
                    section = line; continue
                }
            }
            if (line.isEmpty()) continue
            when (section) {
                "---CPUS---" -> cpuCoreCount = line.toIntOrNull()?.coerceIn(1, 12) ?: 8
                "---GPUVENDOR---" -> if (gpuVendor == "unknown") gpuVendor = line
                "---MALI---" -> if (maliDevfreqDir == null) maliDevfreqDir = line
                "---GPUCUR---" -> if (gpuCurPath == null) gpuCurPath = line
                "---DDR---" -> if (ddrDevfreqDir == null) ddrDevfreqDir = line
                "---UFS---" -> if (ufsDevfreqDir == null) ufsDevfreqDir = line
                "---GPULOAD---" -> if (gpuLoadPath == null) gpuLoadPath = line
                "---TZ---" -> {
                    val eq = line.indexOf('=')
                    if (eq > 0) tzMap.add(line.substring(0, eq) to line.substring(eq + 1).lowercase())
                }
            }
        }
        if (gpuCurPath == null && maliDevfreqDir != null) gpuCurPath = "$maliDevfreqDir/cur_freq"
        if (gpuVendor == "unknown" && maliDevfreqDir != null) gpuVendor = "devfreq"

        detectSocDisplayName()

        tzCpuPath = tzMap.firstOrNull { (_, t) ->
            t.contains("cpu_big") || t.contains("prime") || t == "cpu-0" || t == "big" ||
                t.contains("cpuss-0") || t.contains("cpu-0-0") || t.contains("mtktscpu")
        }?.first ?: tzMap.firstOrNull { (_, t) ->
            (t.contains("cpu") || t == "mid" || t == "little") && !t.contains("step")
        }?.first
        tzGpuPath = tzMap.firstOrNull { (_, t) ->
            (t.contains("mtktsgpu") || t.contains("gpu-thermal") || t.contains("gpu_thermal") ||
                t.contains("gpu") || t.contains("g3d") || t.contains("mali") || t.contains("mfg") ||
                t.contains("pvr") || t.contains("rgx")) && !t.contains("step")
        }?.first
        tzDdrPath = tzMap.firstOrNull { (_, t) -> t.contains("ddr") || t.contains("dram") }?.first
        tzSocPath = tzMap.firstOrNull { (_, t) ->
            t.contains("soc_max") || t.contains("soc_thermal") || t.contains("ap_ntc") || t.contains("mtktsap") || t.contains("mtktsabb") ||
                t.contains("tsallts") || t.contains("xo-therm") || t.contains("skin")
        }?.first ?: tzCpuPath
    }

    private fun probeGlInfo() {
        try {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return
            val attribList = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0)
            val cfg = configs[0] ?: return
            val pbuffer = EGL14.eglCreatePbufferSurface(
                display, cfg,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            val ctx = EGL14.eglCreateContext(
                display, cfg, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, ctx)
            val r = GLES20.glGetString(GLES20.GL_RENDERER) ?: ""
            val v = GLES20.glGetString(GLES20.GL_VERSION) ?: ""
            if (r.isNotBlank()) {
                glRenderer = if (r.contains("Mali", true) && !r.startsWith("ARM")) "ARM $r" else r
            }
            if (v.isNotBlank()) {
                val parts = v.split(" ")
                glVersion = parts.take(3).joinToString(" ")
                glDriverDetail = parts.drop(3).joinToString(" ")
            }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, ctx)
            EGL14.eglTerminate(display)
        } catch (_: Exception) {}
    }

    fun normalizeFreqToMhz(raw: Long): Int {
        if (raw <= 0L) return 0
        return when {
            raw >= 10_000_000L -> (raw / 1_000_000L).toInt()
            raw >= 10_000L -> (raw / 1_000L).toInt()
            else -> raw.toInt()
        }
    }

    /** Parses pure integers, space-separated GED clocks ("850000 0"), or labeled strings ("sclk = 450Mhz"). */
    fun parseFreqToMhz(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val body = raw.substringAfter('=', raw).substringAfter(':', raw).trim()
        body.toLongOrNull()?.let { return normalizeFreqToMhz(it) }
        for (m in FIRST_INT.findAll(body)) {
            val v = m.value.toLongOrNull() ?: continue
            if (v >= 50L) return normalizeFreqToMhz(v)
        }
        return 0
    }

    private fun parseTempC(raw: String?): Float {
        if (raw.isNullOrBlank()) return 0f
        fun normalize(v: Float): Float {
            val c = when {
                kotlin.math.abs(v) > 1000f -> v / 1000f
                kotlin.math.abs(v) > 150f -> v / 10f
                else -> v
            }
            return if (c in 1f..135f) c else 0f
        }
        raw.trim().toFloatOrNull()?.let { return normalize(it) }
        val body = raw.substringAfter('=', raw).substringAfter(':', raw)
        for (m in Regex("-?\\d+(?:\\.\\d+)?").findAll(body)) {
            val v = m.value.toFloatOrNull() ?: continue
            val c = normalize(v)
            if (c > 0f) return c
        }
        return 0f
    }

    @Volatile private var lastThermSvcMs = 0L
    @Volatile private var cachedThermSvc = Triple(0f, 0f, 0f)

    /** Cached (every 3s) Android thermalservice fallback for non-root Shizuku devices (mType 0=CPU, 1=GPU, 3=SKIN). */
    private fun readThermalServiceFallback(): Triple<Float, Float, Float> {
        val now = System.currentTimeMillis()
        if (now - lastThermSvcMs < 3000L) return cachedThermSvc
        lastThermSvcMs = now
        val out = RootShell.exec("dumpsys thermalservice 2>/dev/null | grep -E 'Temperature\\{' | head -n 24")
        var cpu = 0f; var gpu = 0f; var skin = 0f
        for (m in THERM_SVC_RE.findAll(out)) {
            val v = m.groupValues[1].toFloatOrNull() ?: continue
            if (v !in 1f..135f) continue
            val t = m.groupValues[2].toIntOrNull() ?: -1
            val name = m.groupValues[3].lowercase()
            when {
                t == 0 || (cpu <= 0f && name.contains("cpu")) -> if (v > cpu) cpu = v
                t == 1 || (gpu <= 0f && (name.contains("gpu") || name.contains("gpuss"))) -> if (v > gpu) gpu = v
                t == 3 || name.contains("skin") || name.contains("soc") -> if (v > skin) skin = v
            }
        }
        cachedThermSvc = Triple(cpu, gpu, skin)
        return cachedThermSvc
    }

    @Volatile private var lastCpuInfoMs = 0L
    @Volatile private var cachedCpuInfoPct = 0

    /** Rate-limited (every 2.5s) fallback for Shizuku / SELinux-hardened builds where /proc/stat is blocked. */
    private fun readCpuLoadFallbackViaDumpsys(): Int {
        val now = System.currentTimeMillis()
        if (now - lastCpuInfoMs < 2500L) return cachedCpuInfoPct
        lastCpuInfoMs = now
        val out = RootShell.exec("dumpsys cpuinfo 2>/dev/null | grep -E 'TOTAL:' | tail -n 1")
        val m = CPUINFO_TOTAL_RE.find(out)
        val totalPct = m?.groupValues?.getOrNull(1)?.toFloatOrNull()
        if (totalPct != null) {
            cachedCpuInfoPct = (totalPct / cpuCoreCount.coerceAtLeast(1)).toInt().coerceIn(0, 100)
        }
        return cachedCpuInfoPct
    }

    @Volatile private var basicProbed = false
    private val basicPrevTot = LongArray(13)
    private val basicPrevIdle = LongArray(13)

    private fun readFileDirect(path: String?): String {
        if (path.isNullOrBlank()) return ""
        return try {
            val f = File(path)
            if (f.exists() && f.canRead()) f.readText().trim() else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun probeBasicPathsIfNeeded() {
        if (basicProbed) return
        basicProbed = true
        var cnt = 0
        for (i in 0 until 12) {
            if (File("/sys/devices/system/cpu/cpu$i").isDirectory) cnt = i + 1
        }
        cpuCoreCount = if (cnt in 1..12) cnt else Runtime.getRuntime().availableProcessors().coerceIn(1, 12)
        val basicClusters = mutableListOf<IntRange>()
        var seenMask = 0
        for (i in 0 until cpuCoreCount) {
            if ((seenMask and (1 shl i)) != 0) continue
            val rel = readFileDirect("/sys/devices/system/cpu/cpufreq/policy$i/related_cpus")
            if (rel.isNotEmpty()) {
                val ids = rel.split(WHITESPACE).mapNotNull { it.toIntOrNull() }.sorted()
                if (ids.isNotEmpty()) {
                    ids.forEach { seenMask = seenMask or (1 shl it) }
                    basicClusters.add(ids.first()..ids.last())
                }
            }
        }
        if (basicClusters.isNotEmpty()) clusterRanges = basicClusters
        detectSocDisplayName()
        glExecutor.execute { probeGlInfo() }

        // Probe directly readable GPU clock & load nodes (zero root / zero Shizuku)
        val dynMaliCur = buildList {
            try {
                File("/sys/class/misc/mali0/device/devfreq").listFiles()?.forEach { add("${it.absolutePath}/cur_freq") }
            } catch (_: Throwable) {}
            try {
                File("/sys/class/devfreq").listFiles()?.forEach { f ->
                    val n = f.name.lowercase()
                    if (n.contains("mali") || n.contains("gpu")) add("${f.absolutePath}/cur_freq")
                }
            } catch (_: Throwable) {}
        }
        gpuCurPath = (listOf(
            "$KGSL_DIR/gpuclk",
            "$KGSL_DIR/clock_mhz",
            "$KGSL_DIR/devfreq/cur_freq",
            "$EXYNOS_GPU_DIR/gpu_clock",
            "/sys/devices/platform/soc/13000000.mali/devfreq/13000000.mali/cur_freq",
            "/sys/class/devfreq/13000000.mali/cur_freq",
            "/sys/kernel/ged/hal/current_freqency",
            "/sys/kernel/ged/hal/current_frequency",
            "/sys/class/misc/mali0/device/cur_freq",
            "/sys/class/misc/mali0/device/clock"
        ) + dynMaliCur).firstOrNull { parseFreqToMhz(readFileDirect(it)) > 0 }

        val basicGpuInfo = readFileDirect("/sys/class/misc/mali0/device/gpuinfo")
        if (basicGpuInfo.isNotBlank()) {
            gpuInfoModel = basicGpuInfo
            if (glRenderer == "Mobile GPU") glRenderer = basicGpuInfo.substringBefore(" cores").trim()
        }

        gpuLoadPath = listOf(
            GED_UTILIZATION,
            GED_GPU_LOADING,
            "$KGSL_DIR/gpu_busy_percentage",
            "$KGSL_DIR/devfreq/gpu_load",
            "$KGSL_DIR/gpubusy",
            "$EXYNOS_GPU_DIR/gpu_busy",
            "/sys/class/drm/card0/device/gpu_busy_percent",
            "/sys/class/drm/card1/device/gpu_busy_percent",
            "/sys/class/drm/renderD128/device/gpu_busy_percent",
            "/sys/module/pvrsrvkm/parameters/gpu_utilization",
            "/sys/class/misc/mali0/device/utilization",
            "/proc/mali/utilization"
        ).firstOrNull {
            val s = readFileDirect(it)
            s.isNotEmpty() && !s.startsWith("-")
        }

        // Probe directly readable thermal zones, hwmon, Exynos TMU & legacy MTK /proc/mtktz without root
        try {
            val tzMap = mutableListOf<Pair<String, String>>()
            for (dirPath in listOf("/sys/class/thermal", "/sys/devices/virtual/thermal")) {
                val zones = File(dirPath).listFiles { f -> f.name.startsWith("thermal_zone") } ?: continue
                for (z in zones) {
                    val t = readFileDirect(File(z, "type").absolutePath).lowercase()
                    val tp = File(z, "temp").absolutePath
                    if (t.isNotEmpty() && parseTempC(readFileDirect(tp)) > 0f) {
                        tzMap.add(tp to t)
                    }
                }
            }
            if (parseTempC(readFileDirect("/proc/mtktz/mtktsgpu")) > 0f) {
                tzMap.add("/proc/mtktz/mtktsgpu" to "mtktsgpu")
            }
            if (parseTempC(readFileDirect("/proc/mtktz/mtktscpu")) > 0f) {
                tzMap.add("/proc/mtktz/mtktscpu" to "mtktscpu")
            }
            File("/sys/class/hwmon").listFiles { f -> f.name.startsWith("hwmon") }?.forEach { h ->
                val hName = readFileDirect(File(h, "name").absolutePath).lowercase()
                h.listFiles { f -> f.name.startsWith("temp") && f.name.endsWith("_input") }?.forEach { inp ->
                    if (parseTempC(readFileDirect(inp.absolutePath)) > 0f) {
                        val lbl = readFileDirect(File(h, inp.name.removeSuffix("_input") + "_label").absolutePath).lowercase()
                        tzMap.add(inp.absolutePath to "${hName}_${lbl}")
                    }
                }
            }
            for (plat in listOf("/sys/devices/platform", "/sys/devices/platform/soc")) {
                File(plat).listFiles { f -> f.name.contains("tmu", ignoreCase = true) }?.forEach { tmu ->
                    tmu.listFiles { f -> f.name.contains("temp", ignoreCase = true) }?.forEach { tf ->
                        if (parseTempC(readFileDirect(tf.absolutePath)) > 0f) {
                            tzMap.add(tf.absolutePath to "${tmu.name.lowercase()}_${tf.name.lowercase()}")
                        }
                    }
                }
            }
            tzCpuPath = tzMap.firstOrNull { (_, t) ->
                t.contains("cpu_big") || t.contains("prime") || t == "cpu-0" || t == "big" ||
                    t.contains("cpuss-0") || t.contains("cpu-0-0") || t.contains("mtktscpu")
            }?.first ?: tzMap.firstOrNull { (_, t) ->
                (t.contains("cpu") || t == "mid" || t == "little") && !t.contains("step")
            }?.first
            tzGpuPath = tzMap.firstOrNull { (_, t) ->
                (t.contains("mtktsgpu") || t.contains("gpu-thermal") || t.contains("gpu_thermal") ||
                    t.contains("gpu") || t.contains("g3d") || t.contains("mali") || t.contains("mfg") ||
                    t.contains("pvr") || t.contains("rgx")) && !t.contains("step")
            }?.first
            tzDdrPath = tzMap.firstOrNull { (_, t) -> t.contains("ddr") || t.contains("dram") }?.first
            tzSocPath = tzMap.firstOrNull { (_, t) ->
                t.contains("soc_max") || t.contains("soc_thermal") || t.contains("ap_ntc") || t.contains("mtktsap") || t.contains("mtktsabb") ||
                    t.contains("tsallts") || t.contains("xo-therm") || t.contains("skin")
            }?.first ?: tzCpuPath
        } catch (_: Exception) {}
    }

    /**
     * Pure zero-root, zero-Shizuku real-time Basic Mode telemetry reader (~1–4 ms, zero shell forks).
     */
    fun readBasicTelemetry(context: Context): RawTelemetryBlock {
        probeBasicPathsIfNeeded()

        // 1. RAM & Swap: prefer direct /proc/meminfo, fall back to ActivityManager.MemoryInfo
        var memTotal = 0L; var memAvail = 0L; var memFree = 0L; var buffers = 0L; var cached = 0L
        var swapTotal = 0L; var swapFree = 0L; var swapCached = 0L; var dirty = 0L
        try {
            val mf = File("/proc/meminfo")
            if (mf.exists() && mf.canRead()) {
                mf.useLines { lines ->
                    for (line in lines) {
                        val parts = line.trim().split(WHITESPACE)
                        if (parts.size < 2) continue
                        val v = parts[1].toLongOrNull() ?: 0L
                        when {
                            parts[0].startsWith("MemTotal") -> memTotal = v
                            parts[0].startsWith("MemAvailable") -> memAvail = v
                            parts[0].startsWith("MemFree") -> memFree = v
                            parts[0].startsWith("Buffers") -> buffers = v
                            parts[0].startsWith("Cached") -> cached = v
                            parts[0].startsWith("SwapTotal") -> swapTotal = v
                            parts[0].startsWith("SwapFree") -> swapFree = v
                            parts[0].startsWith("SwapCached") -> swapCached = v
                            parts[0].startsWith("Dirty") -> dirty = v
                        }
                    }
                }
                if (memTotal > 0L && memAvail <= 0L) memAvail = (memFree + buffers + cached).coerceAtMost(memTotal)
            }
        } catch (_: Exception) {}

        if (memTotal <= 0L) {
            try {
                val am = context.getSystemService(ActivityManager::class.java)
                val mi = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(mi)
                memTotal = mi.totalMem / 1024L
                memAvail = mi.availMem.coerceIn(0L, mi.totalMem) / 1024L
            } catch (_: Exception) {}
        }

        // 2. CPU utilization (direct /proc/stat if readable on Android 7 / permissive ROMs)
        var statOk = false
        var cpuTotalPct = 0
        val coreUsage = IntArray(12)
        try {
            val sf = File("/proc/stat")
            if (sf.exists() && sf.canRead()) {
                sf.useLines { lines ->
                    for (line in lines) {
                        if (!line.startsWith("cpu")) break
                        val parts = line.trim().split(WHITESPACE)
                        if (parts.size < 5) continue
                        val idx = if (parts[0] == "cpu") 0 else (parts[0].removePrefix("cpu").toIntOrNull()?.plus(1) ?: -1)
                        if (idx !in 0..12) continue
                        statOk = true
                        var total = 0L
                        for (k in 1 until minOf(parts.size, 9)) total += parts[k].toLongOrNull() ?: 0L
                        val idle = (parts.getOrNull(4)?.toLongOrNull() ?: 0L) + (parts.getOrNull(5)?.toLongOrNull() ?: 0L)
                        val dt = total - basicPrevTot[idx]
                        val di = idle - basicPrevIdle[idx]
                        val pct = if (basicPrevTot[idx] > 0L && dt > 0L) {
                            (((dt - di).coerceAtLeast(0L) * 100L) / dt).toInt().coerceIn(0, 100)
                        } else 0
                        basicPrevTot[idx] = total
                        basicPrevIdle[idx] = idle
                        if (idx == 0) cpuTotalPct = pct else if (idx - 1 < 12) coreUsage[idx - 1] = pct
                    }
                }
            }
        } catch (_: Exception) {}

        // 3. Per-core clocks directly from /sys/devices/system/cpu/cpu*/cpufreq/*
        val cores = (0 until cpuCoreCount).map { i ->
            val on = readFileDirect("/sys/devices/system/cpu/cpu$i/online") != "0"
            val curKhz = readFileDirect("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq").toLongOrNull()
                ?: readFileDirect("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_cur_freq").toLongOrNull() ?: 0L
            val minKhz = readFileDirect("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_min_freq").toLongOrNull()
                ?: readFileDirect("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_min_freq").toLongOrNull() ?: 0L
            val maxKhz = readFileDirect("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_max_freq").toLongOrNull()
                ?: readFileDirect("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").toLongOrNull() ?: 0L
            val curMhz = (curKhz / 1000L).toInt()
            val minMhz = (minKhz / 1000L).toInt()
            val maxMhz = (maxKhz / 1000L).toInt()
            val pct = when {
                !on -> 0
                statOk -> coreUsage[i]
                maxMhz > minMhz && curMhz > 0 -> (((curMhz - minMhz) * 100) / (maxMhz - minMhz)).coerceIn(2, 100)
                else -> 0
            }
            CoreSnapshot(i, on, curMhz, minMhz, maxMhz, pct)
        }
        if (!statOk) {
            val onlineCores = cores.filter { it.online && it.maxFreqMhz > 0 }
            cpuTotalPct = if (onlineCores.isNotEmpty()) onlineCores.map { it.usagePercent }.average().toInt().coerceIn(0, 100) else 0
        }

        // 4. Optional world-readable GPU clock/load + unprivileged /dev/mali0 CSF fallback
        var gpuMhz = parseFreqToMhz(readFileDirect(gpuCurPath))
        var gpuMaxMhz = 0
        var gpuLoad = readFileDirect(gpuLoadPath).takeIf { it.isNotEmpty() }?.let { parseGpuLoadValue(it) } ?: 0
        var basicGpuVendor = "basic"
        if (gpuMhz <= 0 || gpuLoad <= 0) {
            MaliCsfCounters.sample()?.let { m ->
                if (gpuMhz <= 0 && m.curMhz > 0) gpuMhz = m.curMhz
                if (gpuMaxMhz <= 0 && m.maxMhz > 0) gpuMaxMhz = m.maxMhz
                if (gpuLoad <= 0 && m.loadPct >= 0) gpuLoad = m.loadPct
                basicGpuVendor = "mtk_mali"
            }
        }

        val cpuC = parseTempC(readFileDirect(tzCpuPath))
        val gpuC = parseTempC(readFileDirect(tzGpuPath))
        val ddrC = parseTempC(readFileDirect(tzDdrPath))
        val socC = parseTempC(readFileDirect(tzSocPath)).takeIf { it > 0f } ?: cpuC

        return RawTelemetryBlock(
            memTotalKb = memTotal,
            memAvailKb = memAvail,
            swapTotalKb = swapTotal,
            swapFreeKb = swapFree,
            swapCachedKb = swapCached,
            dirtyKb = dirty,
            cpuTotalPct = cpuTotalPct,
            cores = cores,
            gpuVendor = basicGpuVendor,
            gpuFreqMhz = gpuMhz,
            gpuMinMhz = 0,
            gpuMaxMhz = gpuMaxMhz,
            gpuLoadPct = gpuLoad,
            gpuGovernor = "basic",
            gpuPowerPolicy = "—",
            ddrMhz = 0,
            ufsMhz = 0,
            batCap = 0,
            batVoltV = 0f,
            batCurMa = 0,
            powerW = 0f,
            cycleCount = -1,
            uptimeSec = 0L,
            thermals = ThermalSnapshot(0f, cpuC, gpuC, ddrC, socC),
            bypassMap = emptyMap(),
            statusSpoofMounted = false,
            currentSpoofMounted = false
        )
    }

    data class RawTelemetryBlock(
        val memTotalKb: Long,
        val memAvailKb: Long,
        val swapTotalKb: Long,
        val swapFreeKb: Long,
        val swapCachedKb: Long,
        val dirtyKb: Long,
        val cpuTotalPct: Int,
        val cores: List<CoreSnapshot>,
        val gpuVendor: String,
        val gpuFreqMhz: Int,
        val gpuMinMhz: Int,
        val gpuMaxMhz: Int,
        val gpuLoadPct: Int,
        val gpuGovernor: String,
        val gpuPowerPolicy: String,
        val ddrMhz: Int,
        val ufsMhz: Int,
        val batCap: Int,
        val batVoltV: Float,
        val batCurMa: Int,
        val powerW: Float,
        val cycleCount: Int,
        val uptimeSec: Long,
        val thermals: ThermalSnapshot,
        val bypassMap: Map<String, String>,
        val statusSpoofMounted: Boolean,
        val currentSpoofMounted: Boolean
    )

    fun readBatchedTelemetry(): RawTelemetryBlock {
        initIfNeeded()
        val nativeOut = NativeBridge.request("TELEM")
        if (nativeOut != null) {
            return parseTelemetryOutput(nativeOut, precomputedCpu = true)
        }
        val mali = maliDevfreqDir
        val gCur = gpuCurPath
        val ddr = ddrDevfreqDir
        val ufs = ufsDevfreqDir
        val gpuLoad = gpuLoadPath
        val coreMax = (cpuCoreCount - 1).coerceIn(0, 11)

        val cmd = buildString {
            appendLine(SH_READ_FN)
            appendLine("echo '@@MEM@@'")
            appendLine("grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree|SwapCached|Dirty):' /proc/meminfo 2>/dev/null")
            appendLine("echo '@@STAT@@'")
            appendLine("grep -E '^cpu([0-9]+)? ' /proc/stat 2>/dev/null")
            appendLine("echo '@@CPUF@@'")
            appendLine("for i in \$(seq 0 $coreMax); do")
            appendLine("  _on=''; read -r _on < /sys/devices/system/cpu/cpu\$i/online 2>/dev/null")
            appendLine("  _cf=''; read -r _cf < /sys/devices/system/cpu/cpu\$i/cpufreq/scaling_cur_freq 2>/dev/null || read -r _cf < /sys/devices/system/cpu/cpu\$i/cpufreq/cpuinfo_cur_freq 2>/dev/null")
            appendLine("  _mn=''; read -r _mn < /sys/devices/system/cpu/cpu\$i/cpufreq/scaling_min_freq 2>/dev/null || read -r _mn < /sys/devices/system/cpu/cpu\$i/cpufreq/cpuinfo_min_freq 2>/dev/null")
            appendLine("  _mx=''; read -r _mx < /sys/devices/system/cpu/cpu\$i/cpufreq/scaling_max_freq 2>/dev/null || read -r _mx < /sys/devices/system/cpu/cpu\$i/cpufreq/cpuinfo_max_freq 2>/dev/null")
            appendLine("  printf '%s %s %s %s %s\\n' \"\$i\" \"\${_on:-1}\" \"\${_cf:-0}\" \"\${_mn:-0}\" \"\${_mx:-0}\"")
            appendLine("done")
            appendLine("echo '@@GPU@@'")
            appendLine("echo 'vendor=$gpuVendor'")
            if (gCur != null) appendLine("_r '$gCur' cur")
            if (mali != null) {
                if (gCur == null) appendLine("_r '$mali/cur_freq' cur")
                appendLine("_r '$mali/min_freq' min")
                appendLine("_r '$mali/max_freq' max")
                appendLine("_r '$mali/governor' gov")
            }
            if (gCur == null && mali == null) {
                appendLine("[ -r '$GPUFREQ_V1_VAR' ] && grep -E 'g_cur_opp_freq|g_cur_gpu_freq' '$GPUFREQ_V1_VAR' 2>/dev/null | head -n 1 | sed -E 's/.*=[[:space:]]*([0-9]+).*/gpufreqv1=\\1/'")
            }
            if (gpuLoad != null) appendLine("_r '$gpuLoad' load")
            appendLine("_r '$MALI_POWER_POLICY' pp")
            appendLine("echo '@@SUBSYS@@'")
            if (ddr != null) appendLine("_r '$ddr/cur_freq' ddr")
            ufsClkPath?.let { appendLine("_r '$it' ufs_live") }
            if (ufs != null) {
                appendLine("_r '$ufs/cur_freq' ufs")
                appendLine("_r '$ufs/target_freq' ufs_target")
            }
            appendLine("echo '@@BAT@@'")
            appendLine("_r /sys/class/power_supply/battery/capacity cap")
            appendLine("_r /sys/class/power_supply/battery/voltage_now volt")
            appendLine("_r /sys/class/power_supply/battery/current_now bc")
            appendLine("_r /sys/class/power_supply/bms/current_now bm")
            appendLine("_r /sys/class/power_supply/battery/temp temp")
            appendLine("_r /sys/class/power_supply/battery/cycle_count cyc")
            appendLine("_r /sys/class/power_supply/bms/cycle_count cyc2")
            appendLine("_r /sys/class/power_supply/battery/charge_counter cc")
            appendLine("_r /sys/class/power_supply/bms/charge_full cf")
            appendLine("_r /sys/class/power_supply/battery/charge_full cf")
            appendLine("_r /sys/class/power_supply/bms/charge_full_design cfd")
            appendLine("_r /sys/class/power_supply/battery/charge_full_design cfd")
            appendLine("_r /sys/class/power_supply/bms/capacity_raw cap_raw")
            appendLine("_r /sys/class/power_supply/bms/soc_decimal soc_dec")
            appendLine("_r /proc/uptime up")
            if (DeviceCaps.canUseDuchampFeatures()) {
                appendLine("[ -w /sys/class/power_supply/battery/constant_charge_current ] && echo 'w=1' || echo 'w=0'")
                appendLine("_r /sys/class/power_supply/battery/constant_charge_current n")
                appendLine("_r /sys/class/power_supply/battery/status st")
                appendLine("_r /sys/class/power_supply/usb/online usb_on")
                appendLine("_r /sys/class/power_supply/usb/present up_usb")
                appendLine("_r /sys/class/power_supply/ac/online ac_on")
                appendLine("_r /sys/class/power_supply/usb/input_current_now ui")
                appendLine("_r /sys/class/power_supply/usb/voltage_now uv")
                appendLine("_r /sys/class/power_supply/battery/charge_counter cc")
                appendLine("[ -w /sys/class/power_supply/battery/input_suspend ] && echo 'isw=1' || echo 'isw=0'")
                appendLine("_r /sys/class/power_supply/battery/input_suspend isv")
                appendLine("_r /data/local/tmp/bypass_normal save")
                appendLine("echo '@@MNT@@'")
                appendLine("grep -q '/battery/status .* - tmpfs ' /proc/1/mountinfo 2>/dev/null && echo 'st_mnt=1' || echo 'st_mnt=0'")
                appendLine("grep -q '/battery/current_now .* - tmpfs ' /proc/1/mountinfo 2>/dev/null && echo 'cur_mnt=1' || echo 'cur_mnt=0'")
            }
            appendLine("echo '@@THERM@@'")
            tzCpuPath?.let { appendLine("_r '$it' cpu") }
            tzGpuPath?.let { appendLine("_r '$it' gpu") }
            tzDdrPath?.let { appendLine("_r '$it' ddr") }
            tzSocPath?.let { appendLine("_r '$it' soc") }
        }
        return parseTelemetryOutput(RootShell.exec(cmd), precomputedCpu = false)
    }

    private fun parseGpuLoadValue(v: String): Int {
        // Supports: "42 %", "42", "42 100 0" (GED), and Qualcomm gpubusy "busy total" (e.g. "42000 100000")
        val nums = FIRST_INT.findAll(v).mapNotNull { it.value.toLongOrNull() }.toList()
        if (nums.isEmpty()) return 0
        if (nums.size == 2 && nums[1] > 100L && nums[1] >= nums[0]) {
            return ((nums[0] * 100L) / nums[1]).toInt().coerceIn(0, 100)
        }
        return nums[0].toInt().coerceIn(0, 100)
    }

    private fun parseTelemetryOutput(out: String, precomputedCpu: Boolean): RawTelemetryBlock {
        var sec = ""
        var memTotal = 0L; var memAvail = 0L; var swapTotal = 0L; var swapFree = 0L; var swapCached = 0L; var dirty = 0L
        val coreUsage = IntArray(12)
        var cpuTotalPct = 0
        var statOk = false
        var detectedCount = cpuCoreCount
        val coreMap = HashMap<Int, CoreSnapshot>(12)

        var parsedVendor = gpuVendor
        var gpuCur = 0; var gpuFreqV2 = 0; var gpuFreqV1 = 0; var gpuPwr = -1
        var gpuMin = 0; var gpuMax = 0; var gpuLoadPct = 0; var gpuGov = "—"; var gpuPp = "—"
        var ddrLiveMhz = 0; var ddrDevfreqMhz = 0; var ufsLiveMhz = 0; var ufsCurMhz = 0; var ufsTargetMhz = 0
        val batMap = HashMap<String, String>(24)
        val thermMap = HashMap<String, String>(6)
        var statusSpoofMounted = false
        var currentSpoofMounted = false

        for (raw in out.lines()) {
            val line = raw.trim()
            if (line.startsWith("@@") && line.endsWith("@@")) { sec = line; continue }
            if (line.isEmpty()) continue
            when (sec) {
                "@@MEM@@" -> {
                    val parts = line.split(WHITESPACE)
                    if (parts.size >= 2) {
                        val v = parts[1].toLongOrNull() ?: 0L
                        when {
                            parts[0].startsWith("MemTotal") -> memTotal = v
                            parts[0].startsWith("MemAvailable") -> memAvail = v
                            parts[0].startsWith("SwapTotal") -> swapTotal = v
                            parts[0].startsWith("SwapFree") -> swapFree = v
                            parts[0].startsWith("SwapCached") -> swapCached = v
                            parts[0].startsWith("Dirty") -> dirty = v
                        }
                    }
                }
                "@@CPU@@" -> {
                    if (precomputedCpu) {
                        val eq = line.indexOf('=')
                        if (eq > 0) {
                            val k = line.substring(0, eq)
                            val v = line.substring(eq + 1).trim()
                            when {
                                k == "stat_ok" -> statOk = v == "1"
                                k == "count" -> detectedCount = v.toIntOrNull()?.coerceIn(1, 12) ?: detectedCount
                                k == "total" -> cpuTotalPct = v.toIntOrNull()?.coerceIn(0, 100) ?: 0
                                k.startsWith("c") -> {
                                    val id = k.removePrefix("c").toIntOrNull() ?: -1
                                    if (id in 0..11) {
                                        val p = v.split(WHITESPACE)
                                        if (p.size >= 5) {
                                            coreMap[id] = CoreSnapshot(
                                                id = id,
                                                online = p[0] != "0",
                                                curFreqMhz = ((p[1].toLongOrNull() ?: 0L) / 1000L).toInt(),
                                                minFreqMhz = ((p[2].toLongOrNull() ?: 0L) / 1000L).toInt(),
                                                maxFreqMhz = ((p[3].toLongOrNull() ?: 0L) / 1000L).toInt(),
                                                usagePercent = p[4].toIntOrNull()?.coerceIn(0, 100) ?: 0
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                "@@STAT@@" -> {
                    val parts = line.split(WHITESPACE)
                    if (parts.size >= 5) {
                        val idx = if (parts[0] == "cpu") 0 else (parts[0].removePrefix("cpu").toIntOrNull()?.plus(1) ?: -1)
                        if (idx in 0..12) {
                            statOk = true
                            var total = 0L
                            for (k in 1 until minOf(parts.size, 9)) total += parts[k].toLongOrNull() ?: 0L
                            val idle = (parts.getOrNull(4)?.toLongOrNull() ?: 0L) + (parts.getOrNull(5)?.toLongOrNull() ?: 0L)
                            val dt = total - prevTotal[idx]
                            val di = idle - prevIdle[idx]
                            val pct = if (prevTotal[idx] > 0 && dt > 0) {
                                (((dt - di).coerceAtLeast(0L) * 100L) / dt).toInt().coerceIn(0, 100)
                            } else 0
                            prevTotal[idx] = total
                            prevIdle[idx] = idle
                            if (idx == 0) cpuTotalPct = pct else if (idx - 1 < 12) coreUsage[idx - 1] = pct
                        }
                    }
                }
                "@@CPUF@@" -> {
                    val parts = line.split(WHITESPACE)
                    if (parts.size >= 5) {
                        val id = parts[0].toIntOrNull() ?: continue
                        if (id in 0..11) {
                            coreMap[id] = CoreSnapshot(
                                id = id,
                                online = parts[1] != "0",
                                curFreqMhz = ((parts[2].toLongOrNull() ?: 0L) / 1000L).toInt(),
                                minFreqMhz = ((parts[3].toLongOrNull() ?: 0L) / 1000L).toInt(),
                                maxFreqMhz = ((parts[4].toLongOrNull() ?: 0L) / 1000L).toInt(),
                                usagePercent = coreUsage[id]
                            )
                        }
                    }
                }
                "@@GPU@@" -> {
                    val eq = line.indexOf('=')
                    if (eq > 0) {
                        val k = line.substring(0, eq)
                        val v = line.substring(eq + 1).trim()
                        when (k) {
                            "vendor" -> if (v.isNotEmpty()) parsedVendor = v
                            "cur" -> gpuCur = parseFreqToMhz(v)
                            "gpufreqv2" -> gpuFreqV2 = parseFreqToMhz(v)
                            "gpufreqv1" -> gpuFreqV1 = parseFreqToMhz(v)
                            "gpupwr" -> gpuPwr = v.toIntOrNull() ?: -1
                            "min" -> { val m = parseFreqToMhz(v); if (m > 0) gpuMin = m }
                            "max" -> { val m = parseFreqToMhz(v); if (m > 0) gpuMax = m }
                            "gov" -> if (v.isNotEmpty()) gpuGov = v
                            "load" -> gpuLoadPct = parseGpuLoadValue(v)
                            "pp" -> {
                                val bracket = BRACKETED.find(v)?.groupValues?.getOrNull(1)
                                gpuPp = bracket ?: v.ifEmpty { "—" }
                            }
                        }
                    }
                }
                "@@SUBSYS@@" -> {
                    val eq = line.indexOf('=')
                    if (eq > 0) {
                        val k = line.substring(0, eq)
                        val v = line.substring(eq + 1).trim().toLongOrNull() ?: 0L
                        when (k) {
                            "ddr_live" -> ddrLiveMhz = normalizeFreqToMhz(v)
                            "ddr" -> ddrDevfreqMhz = normalizeFreqToMhz(v)
                            "ufs_live" -> ufsLiveMhz = normalizeFreqToMhz(v)
                            "ufs" -> ufsCurMhz = normalizeFreqToMhz(v)
                            "ufs_target" -> ufsTargetMhz = normalizeFreqToMhz(v)
                        }
                    }
                }
                "@@BAT@@" -> {
                    val eq = line.indexOf('=')
                    if (eq > 0) batMap[line.substring(0, eq)] = line.substring(eq + 1).trim()
                }
                "@@MNT@@" -> {
                    if (line == "st_mnt=1") statusSpoofMounted = true
                    if (line == "cur_mnt=1") currentSpoofMounted = true
                }
                "@@THERM@@" -> {
                    val eq = line.indexOf('=')
                    if (eq > 0) thermMap[line.substring(0, eq)] = line.substring(eq + 1).trim()
                }
            }
        }

        // Build ordered core list; if /proc/stat was blocked (Shizuku on hardened Qualcomm/Exynos),
        // fall back to dumpsys cpuinfo + frequency-activity scaling so CPU load stays alive!
        var coresList = (0 until detectedCount).map { id ->
            coreMap[id] ?: CoreSnapshot(id, true, 0, 0, 0, 0)
        }
        if (!statOk) {
            val fbTotal = readCpuLoadFallbackViaDumpsys()
            val freqBased = coresList.map { c ->
                if (!c.online) c.copy(usagePercent = 0)
                else if (c.maxFreqMhz > c.minFreqMhz && c.curFreqMhz > 0) {
                    val ratio = ((c.curFreqMhz - c.minFreqMhz) * 100) / (c.maxFreqMhz - c.minFreqMhz)
                    c.copy(usagePercent = ratio.coerceIn(if (fbTotal > 0) 5 else 0, 100))
                } else {
                    c.copy(usagePercent = fbTotal)
                }
            }
            coresList = freqBased
            cpuTotalPct = if (fbTotal > 0) fbTotal else (coresList.map { it.usagePercent }.average().toInt().coerceIn(0, 100))
        }

        var effectiveGpuMhz: Int
        var effectiveGpuLoad: Int
        var effectiveGpuMax = gpuMax
        val liveBestGpuMhz = when {
            gpuFreqV2 > 0 -> gpuFreqV2
            gpuCur > 0 -> gpuCur
            else -> gpuFreqV1
        }
        if (gpuPwr == 0) {
            effectiveGpuLoad = 0
            effectiveGpuMhz = if (gpuMin > 0) gpuMin else liveBestGpuMhz
        } else {
            effectiveGpuLoad = gpuLoadPct
            effectiveGpuMhz = liveBestGpuMhz
        }
        if (effectiveGpuMhz <= 0 && effectiveGpuLoad <= 0 && (DeviceCaps.isShizukuMode() || DeviceCaps.isAdbMode())) {
            MaliCsfCounters.sample()?.let { m ->
                if (effectiveGpuMhz <= 0 && m.curMhz > 0) effectiveGpuMhz = m.curMhz
                if (effectiveGpuMax <= 0 && m.maxMhz > 0) effectiveGpuMax = m.maxMhz
                if (effectiveGpuLoad <= 0 && m.loadPct >= 0) effectiveGpuLoad = m.loadPct
            }
        }

        val effectiveDdrMhz = if (ddrLiveMhz > 0) ddrLiveMhz else ddrDevfreqMhz
        val effectiveUfsMhz = when {
            ufsLiveMhz > 0 -> ufsLiveMhz
            ufsCurMhz > 0 -> ufsCurMhz
            else -> ufsTargetMhz
        }

        val batCap = batMap["cap"]?.toIntOrNull() ?: 0
        val batVoltUv = batMap["volt"]?.toLongOrNull() ?: 0L
        val batCurUa = (if (currentSpoofMounted) batMap["bm"] else batMap["bc"])?.toLongOrNull()
            ?: batMap["bc"]?.toLongOrNull() ?: 0L
        val batTempRaw = batMap["temp"]?.toIntOrNull() ?: 0
        val cyc = batMap["cyc"]?.toIntOrNull() ?: batMap["cyc2"]?.toIntOrNull() ?: -1
        val upSec = batMap["up"]?.substringBefore(' ')?.substringBefore('.')?.toLongOrNull() ?: 0L

        val voltV = when {
            batVoltUv > 100_000L -> batVoltUv / 1_000_000f
            batVoltUv > 1_000L -> batVoltUv / 1_000f
            else -> batVoltUv.toFloat()
        }
        val calPrefs = try { com.perfcat.app.PerfCatApp.instance.prefs } catch (_: Throwable) { null }
        val scaleMode = calPrefs?.batCurrentScaleMode ?: 0
        var curMa = when (scaleMode) {
            1 -> (batCurUa / 1000L).toInt()
            2 -> batCurUa.toInt()
            else -> if (kotlin.math.abs(batCurUa) > 20_000L) (batCurUa / 1000L).toInt() else batCurUa.toInt()
        }
        if (calPrefs?.batCurrentInvertSign == true) curMa = -curMa
        val powerW = voltV * (curMa / 1000f)

        val batC = if (batTempRaw != 0) batTempRaw / 10f else 0f
        var cpuC = parseTempC(thermMap["cpu"])
        var gpuC = parseTempC(thermMap["gpu"])
        val ddrC = parseTempC(thermMap["ddr"])
        var socC = parseTempC(thermMap["soc"]).takeIf { it > 0f } ?: cpuC

        // Non-root Shizuku fallback: read missing GPU/CPU/SoC temps from Android IThermalService
        if ((cpuC <= 0.5f || gpuC <= 0.5f) && (DeviceCaps.isShizukuMode() || DeviceCaps.isAdbMode())) {
            val (tsCpu, tsGpu, tsSkin) = readThermalServiceFallback()
            if (cpuC <= 0.5f && tsCpu > 0.5f) cpuC = tsCpu
            if (gpuC <= 0.5f && tsGpu > 0.5f) gpuC = tsGpu
            if (socC <= 0.5f && tsSkin > 0.5f) socC = tsSkin
            if (socC <= 0.5f && cpuC > 0.5f) socC = cpuC
        }

        return RawTelemetryBlock(
            memTotalKb = memTotal,
            memAvailKb = memAvail,
            swapTotalKb = swapTotal,
            swapFreeKb = swapFree,
            swapCachedKb = swapCached,
            dirtyKb = dirty,
            cpuTotalPct = cpuTotalPct,
            cores = coresList,
            gpuVendor = parsedVendor,
            gpuFreqMhz = effectiveGpuMhz,
            gpuMinMhz = gpuMin,
            gpuMaxMhz = effectiveGpuMax,
            gpuLoadPct = effectiveGpuLoad,
            gpuGovernor = gpuGov,
            gpuPowerPolicy = gpuPp,
            ddrMhz = effectiveDdrMhz,
            ufsMhz = effectiveUfsMhz,
            batCap = batCap,
            batVoltV = voltV,
            batCurMa = curMa,
            powerW = powerW,
            cycleCount = cyc,
            uptimeSec = upSec,
            thermals = ThermalSnapshot(batC, cpuC, gpuC, ddrC, socC),
            bypassMap = batMap,
            statusSpoofMounted = statusSpoofMounted,
            currentSpoofMounted = currentSpoofMounted
        )
    }

    fun readAllProcesses(limit: Int = 180): List<ProcessStat> {
        val nativeOut = NativeBridge.request("PROCS $limit")
        if (nativeOut != null && nativeOut.isNotBlank()) {
            val list = ArrayList<ProcessStat>(limit)
            for (line in nativeOut.lines()) {
                val p1 = line.indexOf('|'); if (p1 < 0) continue
                val p2 = line.indexOf('|', p1 + 1); if (p2 < 0) continue
                val p3 = line.indexOf('|', p2 + 1); if (p3 < 0) continue
                val pid = line.substring(0, p1).toIntOrNull() ?: continue
                val rssMb = line.substring(p1 + 1, p2).toIntOrNull() ?: 0
                val cpuPct = line.substring(p2 + 1, p3).toFloatOrNull() ?: 0f
                val fullName = line.substring(p3 + 1).trim()
                val cleanCmd = fullName.substringBefore(' ').trim()
                val pkgCandidate = cleanCmd.substringBefore(':')
                val isApp = pkgCandidate.contains('.') &&
                    !pkgCandidate.startsWith("/") &&
                    !pkgCandidate.startsWith("[") &&
                    !pkgCandidate.startsWith("kworker") &&
                    rssMb > 0
                val display = cleanCmd.substringAfterLast('/').ifBlank { "pid:$pid" }
                list.add(ProcessStat(pid, display, pkgCandidate, cpuPct, rssMb, isApp))
            }
            if (list.isNotEmpty()) return list
        }

        val cmd = """
            ps -A -o PID,RSS,NAME 2>/dev/null | awk '
              BEGIN { if ((getline c < "/proc/stat") > 0) { print "TOTAL " c; close("/proc/stat") } }
              NR > 1 {
                pid = ${'$'}1; rss = ${'$'}2; name = ${'$'}3
                f = "/proc/" pid "/stat"
                if ((getline s < f) > 0) { close(f); printf "P %s|%s|%s|%s\n", pid, rss, name, s }
                else { printf "Q %s|%s|%s\n", pid, rss, name }
              }
            '
        """.trimIndent()
        val out = RootShell.exec(cmd)
        var curTotal = 0L
        val entries = ArrayList<Pair<ProcessStat, Long>>(256)
        val nextTicks = HashMap<Int, Long>(512)
        val scalePct = (cpuCoreCount.coerceAtLeast(1) * 100f)

        for (line in out.lines()) {
            if (line.startsWith("TOTAL ")) {
                val cols = line.removePrefix("TOTAL ").trim().split(WHITESPACE)
                var sum = 0L
                for (i in 1 until minOf(cols.size, 9)) sum += cols[i].toLongOrNull() ?: 0L
                curTotal = sum
            } else if (line.startsWith("P ")) {
                val body = line.substring(2)
                val p1 = body.indexOf('|'); if (p1 < 0) continue
                val p2 = body.indexOf('|', p1 + 1); if (p2 < 0) continue
                val p3 = body.indexOf('|', p2 + 1); if (p3 < 0) continue
                val pid = body.substring(0, p1).toIntOrNull() ?: continue
                val rssMb = ((body.substring(p1 + 1, p2).toLongOrNull() ?: 0L) / 1024L).toInt()
                val fullName = body.substring(p2 + 1, p3).trim()
                val stat = body.substring(p3 + 1)
                val lp = stat.indexOf('('); val rp = stat.lastIndexOf(')')
                if (lp < 0 || rp <= lp) continue
                val comm = stat.substring(lp + 1, rp)
                val rest = stat.substring(rp + 2).trim().split(WHITESPACE)
                if (rest.size < 13) continue
                val ticks = (rest[11].toLongOrNull() ?: 0L) + (rest[12].toLongOrNull() ?: 0L)
                nextTicks[pid] = ticks
                val cleanCmd = fullName.substringBefore(' ').trim()
                val pkgCandidate = cleanCmd.substringBefore(':')
                val isApp = pkgCandidate.contains('.') && !pkgCandidate.startsWith("/") && !pkgCandidate.startsWith("[") && rssMb > 0
                val display = cleanCmd.substringAfterLast('/').ifBlank { comm }
                entries.add(ProcessStat(pid, display, pkgCandidate, 0f, rssMb, isApp) to ticks)
            } else if (line.startsWith("Q ")) {
                val body = line.substring(2)
                val p1 = body.indexOf('|'); if (p1 < 0) continue
                val p2 = body.indexOf('|', p1 + 1); if (p2 < 0) continue
                val pid = body.substring(0, p1).toIntOrNull() ?: continue
                val rssMb = ((body.substring(p1 + 1, p2).toLongOrNull() ?: 0L) / 1024L).toInt()
                val fullName = body.substring(p2 + 1).trim()
                val cleanCmd = fullName.substringBefore(' ').trim()
                val pkgCandidate = cleanCmd.substringBefore(':')
                val isApp = pkgCandidate.contains('.') && !pkgCandidate.startsWith("/") && !pkgCandidate.startsWith("[") && rssMb > 0
                val display = cleanCmd.substringAfterLast('/').ifBlank { "pid:$pid" }
                entries.add(ProcessStat(pid, display, pkgCandidate, 0f, rssMb, isApp) to -1L)
            }
        }
        val dt = (curTotal - prevProcCpuTotal).coerceAtLeast(1L)
        val result = entries.map { (ps, ticks) ->
            val cpuPct = if (ticks >= 0L && prevProcCpuTotal > 0L) {
                val prev = prevProcTicks[ps.pid]
                if (prev != null) (((ticks - prev).coerceAtLeast(0L).toFloat() * scalePct) / dt.toFloat()).coerceIn(0f, scalePct) else 0f
            } else 0f
            ps.copy(cpuPercent = cpuPct)
        }
        if (curTotal > 0L) {
            prevProcCpuTotal = curTotal
            prevProcTicks.clear()
            prevProcTicks.putAll(nextTicks)
        }
        return result.sortedWith(compareByDescending<ProcessStat> { it.cpuPercent }.thenByDescending { it.rssMb }).take(limit)
    }

    // ==================== DYNAMIC CPU CLUSTERS (MTK + QUALCOMM + EXYNOS) ====================

    fun readClusterConfigs(): List<ClusterConfig> {
        val policyIds = RootShell.exec("ls -d /sys/devices/system/cpu/cpufreq/policy* 2>/dev/null")
            .lines()
            .mapNotNull { it.trim().substringAfterLast("policy").toIntOrNull() }
            .distinct()
            .sorted()
            .ifEmpty { listOf(0, 4, 7) }

        val built = policyIds.mapIndexed { idx, policy ->
            val base = "/sys/devices/system/cpu/cpufreq/policy$policy"
            val relCpus = RootShell.readFile("$base/related_cpus").ifBlank { "$policy" }
                .split(WHITESPACE).filter { it.isNotBlank() }
            val range = if (relCpus.size > 1) "${relCpus.first()}-${relCpus.last()}" else relCpus.firstOrNull() ?: "$policy"

            val label = when {
                DeviceCaps.isDuchamp && policy == 0 -> "Cluster 0 · A510"
                DeviceCaps.isDuchamp && policy == 4 -> "Cluster 1 · A715"
                DeviceCaps.isDuchamp && policy == 7 -> "Cluster 2 · Prime"
                idx == policyIds.lastIndex && policyIds.size >= 3 -> "Cluster $idx · Prime"
                idx == 0 -> "Cluster 0 · Efficiency"
                else -> "Cluster $idx · Performance"
            }

            val minStr = RootShell.readFile("$base/scaling_min_freq")
            val maxStr = RootShell.readFile("$base/scaling_max_freq")
            val curStr = RootShell.readFile("$base/scaling_cur_freq").ifBlank { RootShell.readFile("$base/cpuinfo_cur_freq") }
            val govStr = RootShell.readFile("$base/scaling_governor")
            val afStr = RootShell.readFile("$base/scaling_available_frequencies")
            val agStr = RootShell.readFile("$base/scaling_available_governors")

            var freqs = afStr.split(WHITESPACE).mapNotNull { it.toLongOrNull() }.distinct().sorted()
            if (freqs.isEmpty()) {
                val tis = RootShell.readFile("$base/stats/time_in_state")
                freqs = tis.lines().mapNotNull { it.trim().split(WHITESPACE).firstOrNull()?.toLongOrNull() }.distinct().sorted()
            }
            val govs = agStr.split(WHITESPACE).filter { it.isNotBlank() }
            ClusterConfig(
                policyId = policy,
                label = label,
                coreRange = range,
                minFreqKhz = minStr.toLongOrNull() ?: freqs.firstOrNull() ?: 400000L,
                maxFreqKhz = maxStr.toLongOrNull() ?: freqs.lastOrNull() ?: 2400000L,
                curFreqKhz = curStr.toLongOrNull() ?: 0L,
                governor = govStr.ifBlank { "schedutil" },
                availableFreqsKhz = freqs,
                availableGovernors = govs
            )
        }
        val ranges = built.mapNotNull { cfg ->
            if (cfg.coreRange.contains('-')) {
                val a = cfg.coreRange.substringBefore('-').toIntOrNull()
                val b = cfg.coreRange.substringAfter('-').toIntOrNull()
                if (a != null && b != null && a <= b) a..b else null
            } else cfg.coreRange.toIntOrNull()?.let { it..it }
        }
        if (ranges.isNotEmpty()) clusterRanges = ranges
        return built
    }

    data class AdrenoKgslKnobs(
        val available: Boolean = false,
        val forceClkOn: Boolean? = null,
        val forceBusOn: Boolean? = null,
        val busSplit: Boolean? = null,
        val throttling: Boolean? = null
    )

    fun readAdrenoKgslKnobs(): AdrenoKgslKnobs {
        if (gpuVendor != "qcom_kgsl") return AdrenoKgslKnobs(available = false)
        fun readBool(leaf: String): Boolean? {
            val v = RootShell.readFile("$KGSL_DIR/$leaf").trim()
            return when (v) { "1" -> true; "0" -> false; else -> null }
        }
        val fClk = readBool("force_clk_on")
        val fBus = readBool("force_bus_on")
        val bSplit = readBool("bus_split")
        val throt = readBool("throttling")
        return AdrenoKgslKnobs(
            available = (fClk != null || fBus != null || bSplit != null || throt != null),
            forceClkOn = fClk,
            forceBusOn = fBus,
            busSplit = bSplit,
            throttling = throt
        )
    }

    fun setAdrenoKgslKnob(leaf: String, enabled: Boolean): Boolean {
        if (!DeviceCaps.canUseRootTuning() || gpuVendor != "qcom_kgsl") return false
        return RootShell.writeFile("$KGSL_DIR/$leaf", if (enabled) "1" else "0")
    }

    fun setClusterGovernor(policyId: Int, governor: String): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val path = "/sys/devices/system/cpu/cpufreq/policy$policyId/scaling_governor"
        val ok = RootShell.writeFile(path, governor)
        val check = RootShell.readFile(path)
        return ok && check == governor
    }

    fun applyClusterFreq(prefs: PrefsStore, policyId: Int, minKhz: Long, maxKhz: Long, governor: String?): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val lo = minOf(minKhz, maxKhz)
        val hi = maxOf(minKhz, maxKhz)

        // Xiaomi / Duchamp thermal_message unlock only on duchamp
        if (DeviceCaps.canUseDuchampFeatures()) {
            if (prefs.savedThermalOrigSconfig == -999) {
                val orig = RootShell.readFile(THERMAL_SCONFIG).toIntOrNull()
                if (orig != null) prefs.savedThermalOrigSconfig = if (orig == -1) 0 else orig
            }
            RootShell.writeFile(THERMAL_SCONFIG, "6")
            RootShell.writeFile(THERMAL_CPU_LIMITS, "cpu$policyId $hi")
        }

        val base = "/sys/devices/system/cpu/cpufreq/policy$policyId"
        val curMax = RootShell.readFile("$base/scaling_max_freq").toLongOrNull() ?: Long.MAX_VALUE
        if (lo > curMax) {
            RootShell.writeFile("$base/scaling_max_freq", hi.toString())
            RootShell.writeFile("$base/scaling_min_freq", lo.toString())
        } else {
            RootShell.writeFile("$base/scaling_min_freq", lo.toString())
            RootShell.writeFile("$base/scaling_max_freq", hi.toString())
        }
        if (!governor.isNullOrBlank()) {
            RootShell.writeFile("$base/scaling_governor", governor)
        }
        val verifyMax = RootShell.readFile("$base/scaling_max_freq").toLongOrNull() ?: -1L
        return verifyMax > 0L
    }

    fun resetCpuToOem(prefs: PrefsStore) {
        if (!DeviceCaps.canUseRootTuning()) return
        val origSconfig = prefs.savedThermalOrigSconfig
        val policies = readClusterConfigs().map { it.policyId }
        for (p in policies) {
            val base = "/sys/devices/system/cpu/cpufreq/policy$p"
            val mn = RootShell.readFile("$base/cpuinfo_min_freq")
            val mx = RootShell.readFile("$base/cpuinfo_max_freq")
            if (mx.isNotBlank()) RootShell.writeFile("$base/scaling_max_freq", mx)
            if (mn.isNotBlank()) RootShell.writeFile("$base/scaling_min_freq", mn)
            if (DeviceCaps.canUseDuchampFeatures() && mx.isNotBlank()) {
                RootShell.writeFile(THERMAL_CPU_LIMITS, "cpu$p $mx")
            }
        }
        if (DeviceCaps.canUseDuchampFeatures()) {
            if (origSconfig != -999) {
                RootShell.writeFile(THERMAL_SCONFIG, origSconfig.toString())
                prefs.savedThermalOrigSconfig = -999
            }
            RootShell.writeFile(MTK_PERFSERV_FREQ, "-1 -1 -1")
        }
        prefs.clearBootClusters()
    }

    fun setCoreOnline(coreId: Int, online: Boolean): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        if (coreId == 0) return true
        val v = if (online) "1" else "0"
        val path = "/sys/devices/system/cpu/cpu$coreId/online"
        repeat(3) {
            if (RootShell.writeFile(path, v) && RootShell.readFile(path) == v) return true
            Thread.sleep(25)
        }
        return false
    }

    fun readCpusets(): Map<String, String> {
        val groups = listOf("background", "system-background", "foreground", "top-app")
        return groups.associateWith { g -> RootShell.readFile("/dev/cpuset/$g/cpus").ifBlank { "0-${cpuCoreCount - 1}" } }
    }

    fun writeCpuset(group: String, cpus: String): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        return RootShell.writeFile("/dev/cpuset/$group/cpus", cpus)
    }

    // ==================== GPU, LPDDR5X & UFS GRANULAR DEVFREQ ====================

    private fun readDevfreqInfo(name: String, dir: String, refFreqs: List<Long> = emptyList()): SubsystemClockInfo {
        val cur = RootShell.readFile("$dir/cur_freq").toLongOrNull() ?: 0L
        val min = RootShell.readFile("$dir/min_freq").toLongOrNull() ?: 0L
        val max = RootShell.readFile("$dir/max_freq").toLongOrNull() ?: 0L
        val afStr = RootShell.readFile("$dir/available_frequencies")
        var freqs = afStr.split(WHITESPACE).mapNotNull { it.toLongOrNull() }.filter { it > 0L }.distinct().sorted()
        if (freqs.isEmpty() && refFreqs.isNotEmpty() && (cur > 0L || min > 0L || max > 0L)) {
            freqs = refFreqs
        }
        val sample = freqs.lastOrNull() ?: maxOf(max, cur)
        val div = when {
            sample >= 10_000_000L -> 1_000_000.0
            sample >= 10_000L -> 1_000.0
            else -> 1.0
        }
        return SubsystemClockInfo(
            name = name,
            path = dir,
            available = freqs.isNotEmpty() || cur > 0L,
            curFreqRaw = cur,
            minFreqRaw = if (min > 0L) min else (freqs.firstOrNull() ?: 0L),
            maxFreqRaw = if (max > 0L) max else (freqs.lastOrNull() ?: 0L),
            availableFreqsRaw = freqs,
            divisorToMhz = div
        )
    }

    @Volatile private var cachedMtkGpuOppTable: List<Pair<Int, Long>>? = null
    @Volatile private var cachedHasMtkGedNodes: Boolean? = null

    private fun rawToKhz(raw: Long): Long {
        if (raw <= 0L) return 0L
        return when {
            raw >= 10_000_000L -> raw / 1_000L
            raw >= 10_000L -> raw
            else -> raw * 1_000L
        }
    }

    private fun hasMtkGedNodes(): Boolean {
        cachedHasMtkGedNodes?.let { return it }
        if (gpuVendor != "mtk_mali" && !DeviceCaps.isDuchamp) {
            cachedHasMtkGedNodes = false
            return false
        }
        val probe = RootShell.exec(
            "([ -e '$GED_HAL_UPBOUND' ] || [ -e '$GED_PARAM_UPBOUND' ] || [ -e '$GED_HAL_BOOST' ] || [ -e '$GED_PARAM_BOTTOM' ]) && echo 1 || echo 0"
        ).trim()
        val ok = probe == "1"
        cachedHasMtkGedNodes = ok
        return ok
    }

    /** Parses `/proc/gpufreqv2/gpu_working_opp_table` (0 = max freq .. N = min freq) with descending devfreq fallback. */
    private fun readMtkGpuOppTable(info: SubsystemClockInfo): List<Pair<Int, Long>> {
        cachedMtkGpuOppTable?.takeIf { it.isNotEmpty() }?.let { return it }
        val tableRaw = RootShell.readFile(GPUFREQV2_OPP_TABLE)
            .ifBlank { RootShell.readFile(GPUFREQV2_STACK_OPP_TABLE) }
        val parsed = ArrayList<Pair<Int, Long>>(68)
        if (tableRaw.isNotBlank()) {
            val bracketOppRe = Regex("""\[\s*(\d+)\*?\s*\].*?freq\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
            val altOppRe = Regex("""opp\s*[:=]\s*(\d+).*?freq\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
            for (line in tableRaw.lines()) {
                val m = bracketOppRe.find(line) ?: altOppRe.find(line) ?: continue
                val idx = m.groupValues[1].toIntOrNull() ?: continue
                val freqKhz = rawToKhz(m.groupValues[2].toLongOrNull() ?: 0L)
                if (freqKhz > 0L) parsed.add(idx to freqKhz)
            }
        }
        if (parsed.isNotEmpty()) {
            val sorted = parsed.distinctBy { it.first }.sortedBy { it.first }
            cachedMtkGpuOppTable = sorted
            return sorted
        }
        val desc = info.availableFreqsRaw
            .map { rawToKhz(it) }
            .filter { it > 0L }
            .distinct()
            .sortedDescending()
            .mapIndexed { idx, khz -> idx to khz }
        if (desc.isNotEmpty()) cachedMtkGpuOppTable = desc
        return desc
    }

    private fun resolveMtkGpuOppIndex(targetKhz: Long, info: SubsystemClockInfo): Int {
        val table = readMtkGpuOppTable(info)
        if (table.isEmpty()) return 0
        return table.minByOrNull { kotlin.math.abs(it.second - targetKhz) }?.first ?: 0
    }

    private fun snapKhzToAvailableRaw(targetKhz: Long, freqs: List<Long>): Long? {
        if (targetKhz <= 0L || freqs.isEmpty()) return null
        return freqs.minByOrNull { kotlin.math.abs(rawToKhz(it) - targetKhz) }
    }

    fun readGpuInfo(): SubsystemClockInfo {
        initIfNeeded()
        val label = if (glRenderer.isNotBlank()) "GPU ($glRenderer)" else "GPU"
        val dir = maliDevfreqDir
        if (dir != null) {
            val base = readDevfreqInfo(label, dir)
            if (base.availableFreqsRaw.isNotEmpty() && hasMtkGedNodes()) {
                val freqs = base.availableFreqsRaw
                val minAvailKhz = rawToKhz(freqs.first())
                val maxAvailKhz = rawToKhz(freqs.last())
                val oppTable = readMtkGpuOppTable(base)

                val gedBottomKhz = rawToKhz(RootShell.readFile(GED_PARAM_BOTTOM).toLongOrNull() ?: 0L)
                    .takeIf { it in minAvailKhz..maxAvailKhz }
                    ?: RootShell.readFile(GED_HAL_BOOST).toIntOrNull()?.let { idx ->
                        oppTable.firstOrNull { it.first == idx }?.second
                    }
                val gedUpboundKhz = rawToKhz(RootShell.readFile(GED_PARAM_UPBOUND).toLongOrNull() ?: 0L)
                    .takeIf { it in minAvailKhz..maxAvailKhz }
                    ?: RootShell.readFile(GED_HAL_UPBOUND).toIntOrNull()?.let { idx ->
                        oppTable.firstOrNull { it.first == idx }?.second
                    }

                val effMin = gedBottomKhz?.let { snapKhzToAvailableRaw(it, freqs) } ?: base.minFreqRaw
                val effMax = gedUpboundKhz?.let { snapKhzToAvailableRaw(it, freqs) } ?: base.maxFreqRaw
                return base.copy(
                    minFreqRaw = minOf(effMin, effMax),
                    maxFreqRaw = maxOf(effMin, effMax)
                )
            }
            return base
        }

        // Legacy MediaTek Helio (/proc/gpufreq/gpufreq_opp_dump & gpufreq_var_dump)
        val oppPath = gpufreqV1OppPath ?: GPUFREQ_V1_OPP
        val oppRaw = RootShell.readFile(oppPath)
        if (oppRaw.isNotBlank()) {
            val freqRe = Regex("freq\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)
            val freqs = freqRe.findAll(oppRaw)
                .mapNotNull { it.groupValues[1].toLongOrNull() }
                .filter { it in 50_000L..5_000_000L }
                .distinct()
                .sorted()
                .toList()
            if (freqs.isNotEmpty()) {
                val varRaw = RootShell.readFile(gpufreqV1VarPath ?: GPUFREQ_V1_VAR)
                val curMatch = Regex("(?:g_cur_opp_freq|g_cur_gpu_freq)\\s*=\\s*(\\d+)").find(varRaw)
                val curKhz = curMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: freqs.first()
                return SubsystemClockInfo(
                    name = label,
                    path = GPUFREQ_V1_SET,
                    available = true,
                    curFreqRaw = curKhz,
                    minFreqRaw = freqs.first(),
                    maxFreqRaw = freqs.last(),
                    availableFreqsRaw = freqs,
                    divisorToMhz = 1_000.0
                )
            }
        }
        return SubsystemClockInfo(label, "", false, 0, 0, 0, emptyList(), 1_000_000.0)
    }

    fun readGpuGovernors(): Pair<String, List<String>> {
        initIfNeeded()
        if (gpuVendor == "mtk_mali" || DeviceCaps.isDuchamp) {
            val raw = RootShell.readFile(MALI_POWER_POLICY)
            if (raw.isNotBlank()) {
                val cur = BRACKETED.find(raw)?.groupValues?.getOrNull(1) ?: "coarse_demand"
                val parsed = raw.replace("[", "").replace("]", "")
                    .split(WHITESPACE)
                    .filter { it == "coarse_demand" || it == "always_on" }
                    .distinct()
                val avail = if (parsed.isNotEmpty()) parsed else listOf("coarse_demand", "always_on")
                return cur to avail
            }
        }
        val dir = maliDevfreqDir ?: return "—" to emptyList()
        val cur = RootShell.readFile("$dir/governor").ifBlank { "—" }
        val avail = RootShell.readFile("$dir/available_governors").split(WHITESPACE).filter { it.isNotBlank() }
        return cur to avail
    }

    fun setGpuPowerPolicy(policy: String): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        if (gpuVendor == "mtk_mali" || DeviceCaps.isDuchamp) {
            val ok = RootShell.writeFile(MALI_POWER_POLICY, policy)
            val raw = RootShell.readFile(MALI_POWER_POLICY)
            val active = BRACKETED.find(raw)?.groupValues?.getOrNull(1)
            return ok && (active == null || active == policy)
        }
        val dir = maliDevfreqDir ?: return false
        return RootShell.writeFile("$dir/governor", policy)
    }

    /**
     * Safe GPU min/max/lock controller:
     * - On MediaTek GED (`mtk_mali` / Dimensity), unlocks any read-only (`0444`) GED & devfreq nodes
     *   with `chmod 0644`, writes BOTH the kHz nodes (`gpu_cust_upbound_freq`, `gpu_bottom_freq`) and
     *   OPP index nodes (`custom_upbound_gpu_freq`, `custom_boost_gpu_freq`) while keeping `min <= max`,
     *   and applies `chmod 0444` when locking — never touching `fix_target_opp_index` for locks so
     *   `THERMAL_AP` safety limits stay intact.
     * - On non-MTK GPUs (Adreno KGSL / Exynos / generic devfreq), writes devfreq min/max in safe order.
     */
    fun applyGpuBounds(
        minRaw: Long,
        maxRaw: Long,
        governor: String? = null,
        resetToStock: Boolean = false
    ): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        initIfNeeded()
        val dir = maliDevfreqDir
        if (dir != null) {
            val info = readGpuInfo()
            val freqs = info.availableFreqsRaw
            val minAvail = freqs.firstOrNull() ?: minOf(minRaw, maxRaw)
            val maxAvail = freqs.lastOrNull() ?: maxOf(minRaw, maxRaw)
            val lo = minOf(minRaw, maxRaw)
            val hi = maxOf(minRaw, maxRaw)
            val isStockRange = resetToStock || (freqs.isNotEmpty() && lo <= minAvail && hi >= maxAvail)
            val isPinLock = !isStockRange && lo == hi && lo > 0L

            if (hasMtkGedNodes()) {
                val oppTable = readMtkGpuOppTable(info)
                val lowestOppIdx = oppTable.lastOrNull()?.first ?: freqs.lastIndex.coerceAtLeast(0)
                val maxAvailKhz = rawToKhz(maxAvail)
                val loKhz = rawToKhz(lo)
                val hiKhz = rawToKhz(hi)

                val script = if (isStockRange) {
                    """
                    chmod 0644 '$GED_PARAM_UPBOUND' '$GED_PARAM_BOTTOM' '$GED_HAL_UPBOUND' '$GED_HAL_BOOST' '$dir/min_freq' '$dir/max_freq' 2>/dev/null
                    [ -e '$GED_DVFS_ENABLE' ] && echo 1 > '$GED_DVFS_ENABLE' 2>/dev/null
                    [ -e '$GPUFREQV2_FIX_OPP' ] && echo -1 > '$GPUFREQV2_FIX_OPP' 2>/dev/null
                    [ -e '$GED_PARAM_UPBOUND' ] && echo '$maxAvailKhz' > '$GED_PARAM_UPBOUND' 2>/dev/null
                    [ -e '$GED_PARAM_BOTTOM' ] && echo 0 > '$GED_PARAM_BOTTOM' 2>/dev/null
                    [ -e '$GED_HAL_UPBOUND' ] && echo 0 > '$GED_HAL_UPBOUND' 2>/dev/null
                    [ -e '$GED_HAL_BOOST' ] && echo '$lowestOppIdx' > '$GED_HAL_BOOST' 2>/dev/null
                    true
                    """.trimIndent()
                } else {
                    val maxOppIdx = resolveMtkGpuOppIndex(hiKhz, info)
                    val minOppIdx = if (lo <= minAvail) lowestOppIdx else resolveMtkGpuOppIndex(loKhz, info).coerceAtLeast(maxOppIdx)
                    val bottomKhzWrite = if (lo <= minAvail) 0L else loKhz
                    buildString {
                        appendLine("chmod 0644 '$GED_PARAM_UPBOUND' '$GED_PARAM_BOTTOM' '$GED_HAL_UPBOUND' '$GED_HAL_BOOST' '$dir/min_freq' '$dir/max_freq' 2>/dev/null")
                        appendLine("[ -e '$GED_DVFS_ENABLE' ] && echo 1 > '$GED_DVFS_ENABLE' 2>/dev/null")
                        appendLine("[ -e '$GPUFREQV2_FIX_OPP' ] && echo -1 > '$GPUFREQV2_FIX_OPP' 2>/dev/null")
                        appendLine("[ -e '$GED_PARAM_UPBOUND' ] && echo '$hiKhz' > '$GED_PARAM_UPBOUND' 2>/dev/null")
                        appendLine("[ -e '$GED_HAL_UPBOUND' ] && echo '$maxOppIdx' > '$GED_HAL_UPBOUND' 2>/dev/null")
                        appendLine("[ -e '$GED_PARAM_BOTTOM' ] && echo '$bottomKhzWrite' > '$GED_PARAM_BOTTOM' 2>/dev/null")
                        appendLine("[ -e '$GED_HAL_BOOST' ] && echo '$minOppIdx' > '$GED_HAL_BOOST' 2>/dev/null")
                        if (isPinLock) {
                            appendLine("chmod 0444 '$GED_PARAM_UPBOUND' '$GED_PARAM_BOTTOM' '$GED_HAL_UPBOUND' '$GED_HAL_BOOST' 2>/dev/null")
                        }
                        append("true")
                    }
                }
                val (rc, _) = RootShell.execWithExitCode(script)
                applyDevfreqOrdered(dir, if (isStockRange) minAvail else lo, if (isStockRange) maxAvail else hi, lockReadOnly = isPinLock)
                if (!governor.isNullOrBlank()) RootShell.writeFile("$dir/governor", governor)
                return rc == 0
            }

            val ok = applyDevfreqOrdered(dir, lo, hi, lockReadOnly = isPinLock)
            if (!governor.isNullOrBlank()) RootShell.writeFile("$dir/governor", governor)
            return ok
        }
        // Legacy MediaTek Helio frequency lock via /proc/gpufreq/gpufreq_opp_freq (0 = dynamic DVFS)
        val info = readGpuInfo()
        if (info.available && info.path == GPUFREQ_V1_SET) {
            val isFullRange = resetToStock || (minRaw <= (info.availableFreqsRaw.firstOrNull() ?: 0L) &&
                maxRaw >= (info.availableFreqsRaw.lastOrNull() ?: Long.MAX_VALUE))
            return RootShell.writeFile(GPUFREQ_V1_SET, if (isFullRange) "0" else maxRaw.toString())
        }
        return false
    }

    @Volatile private var cachedAdvMaxCpuMhz = 0
    @Volatile private var cachedAdvMaxGpuMhz = 0
    @Volatile private var cachedAdvMaxDdrMhz = 0

    /** Advertised hardware maximum CPU frequency (MHz) across all discovered CPU cores/policies. */
    fun readAdvertisedMaxCpuMhz(): Int {
        if (cachedAdvMaxCpuMhz > 0) return cachedAdvMaxCpuMhz
        var maxKhz = 0L
        val count = cpuCoreCount.coerceIn(4, 16)
        for (i in 0 until count) {
            val paths = listOf(
                "/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq",
                "/sys/devices/system/cpu/cpu$i/cpufreq/scaling_max_freq"
            )
            for (p in paths) {
                val raw = try {
                    val f = File(p)
                    if (f.exists() && f.canRead()) f.readText().trim() else ""
                } catch (_: Throwable) { "" }.ifBlank {
                    if (RootShell.hasPrivilegedAccess()) RootShell.readFile(p) else ""
                }
                val v = raw.toLongOrNull() ?: 0L
                if (v > maxKhz) maxKhz = v
            }
        }
        val mhz = normalizeFreqToMhz(maxKhz)
        if (mhz > 0) cachedAdvMaxCpuMhz = mhz
        return mhz
    }

    /** Advertised hardware maximum GPU frequency (MHz) from devfreq, KGSL, Exynos, PowerVR, or MTK gpufreq. */
    fun readAdvertisedMaxGpuMhz(): Int {
        if (cachedAdvMaxGpuMhz > 0) return cachedAdvMaxGpuMhz
        var bestMhz = 0
        if (RootShell.hasPrivilegedAccess()) {
            val info = readGpuInfo()
            val topRaw = info.availableFreqsRaw.maxOrNull() ?: info.maxFreqRaw
            bestMhz = maxOf(bestMhz, info.toMhz(topRaw))
        }
        if (bestMhz <= 0) {
            val directNodes = listOf(
                "/sys/class/kgsl/kgsl-3d0/max_gpuclk",
                "/sys/class/kgsl/kgsl-3d0/max_clock_mhz",
                "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",
                "/sys/kernel/gpu/gpu_max_clock"
            )
            for (p in directNodes) {
                val raw = try {
                    val f = File(p)
                    if (f.exists() && f.canRead()) f.readText().trim() else ""
                } catch (_: Throwable) { "" }.ifBlank {
                    if (RootShell.hasPrivilegedAccess()) RootShell.readFile(p) else ""
                }
                val v = raw.toLongOrNull() ?: 0L
                val m = normalizeFreqToMhz(v)
                if (m > bestMhz) bestMhz = m
            }
        }
        if (bestMhz > 0) cachedAdvMaxGpuMhz = bestMhz
        return bestMhz
    }

    /** Advertised hardware maximum DDR frequency (MHz) from devfreq / DVFSRC when exposed. */
    fun readAdvertisedMaxDdrMhz(): Int {
        if (cachedAdvMaxDdrMhz > 0) return cachedAdvMaxDdrMhz
        if (RootShell.hasPrivilegedAccess()) {
            val info = readDdrClockInfo()
            val topRaw = info.availableFreqsRaw.maxOrNull() ?: info.maxFreqRaw
            val m = info.toMhz(topRaw)
            if (m > 0) cachedAdvMaxDdrMhz = m
        }
        return cachedAdvMaxDdrMhz
    }

    fun readDdrClockInfo(): SubsystemClockInfo {
        initIfNeeded()
        val dir = ddrDevfreqDir ?: return SubsystemClockInfo("DDR DVFS", "", false, 0, 0, 0, emptyList(), 1_000_000.0)
        val ref = if (DeviceCaps.isDuchamp) MT6897_DDR_REF_HZ else emptyList()
        return readDevfreqInfo(if (DeviceCaps.isDuchamp) "LPDDR5X DVFS" else "DDR DVFS", dir, ref)
    }

    fun readUfsClockInfo(): SubsystemClockInfo {
        initIfNeeded()
        val dir = ufsDevfreqDir ?: return SubsystemClockInfo("UFS DVFS", "", false, 0, 0, 0, emptyList(), 1_000_000.0)
        return readDevfreqInfo("UFS DVFS", dir)
    }

    fun applyDevfreqRange(
        prefs: PrefsStore,
        origKey: String,
        dir: String,
        minRaw: Long,
        maxRaw: Long,
        lockReadOnly: Boolean = (minRaw == maxRaw && minRaw > 0L)
    ): Boolean {
        if (!DeviceCaps.canUseRootTuning() || dir.isBlank()) return false
        val curMin = RootShell.readFile("$dir/min_freq").toLongOrNull() ?: 0L
        val curMax = RootShell.readFile("$dir/max_freq").toLongOrNull() ?: 0L
        if (curMax > curMin && curMax > 0L) {
            prefs.saveOriginalDevfreqBounds(origKey, curMin, curMax)
        }
        return applyDevfreqOrdered(dir, minRaw, maxRaw, lockReadOnly = lockReadOnly)
    }

    fun resetDevfreqToDefault(prefs: PrefsStore, origKey: String, info: SubsystemClockInfo): Boolean {
        if (!DeviceCaps.canUseRootTuning() || info.path.isBlank()) return false
        val orig = prefs.getOriginalDevfreqBounds(origKey)
        if (origKey == "ddr") {
            val stockMax = maxOf(
                orig?.second ?: 0L,
                info.availableFreqsRaw.lastOrNull() ?: 0L,
                if (DeviceCaps.isDuchamp) 8_533_000_000L else 0L
            )
            if (stockMax <= 0L) return false
            val d = info.path.replace("'", "'\''")
            val (rc, _) = RootShell.execWithExitCode(
                "chmod 0664 '$d/min_freq' '$d/max_freq' 2>/dev/null; echo '$stockMax' > '$d/max_freq' && echo 0 > '$d/min_freq'"
            )
            return rc == 0
        }
        val lo = orig?.first ?: info.availableFreqsRaw.firstOrNull() ?: return false
        val hi = orig?.second ?: info.availableFreqsRaw.lastOrNull() ?: return false
        return applyDevfreqOrdered(info.path, lo, hi, lockReadOnly = false)
    }

    private fun applyDevfreqOrdered(
        dir: String,
        minRaw: Long,
        maxRaw: Long,
        lockReadOnly: Boolean = false
    ): Boolean {
        val lo = minOf(minRaw, maxRaw)
        val hi = maxOf(minRaw, maxRaw)
        val d = dir.replace("'", "'\''")
        val curMin = RootShell.readFile("$dir/min_freq").toLongOrNull() ?: 0L
        val curMax = RootShell.readFile("$dir/max_freq").toLongOrNull() ?: Long.MAX_VALUE
        val writeSeq = when {
            lo > curMax -> "echo '$hi' > '$d/max_freq' && echo '$lo' > '$d/min_freq'"
            hi < curMin -> "echo '$lo' > '$d/min_freq' && echo '$hi' > '$d/max_freq'"
            else -> "echo '$hi' > '$d/max_freq' && echo '$lo' > '$d/min_freq'"
        }
        val lockCmd = if (lockReadOnly && lo == hi && lo > 0L) {
            "; chmod 0444 '$d/min_freq' '$d/max_freq' 2>/dev/null"
        } else {
            ""
        }
        val (rc, _) = RootShell.execWithExitCode(
            "chmod 0664 '$d/min_freq' '$d/max_freq' 2>/dev/null; ($writeSeq)$lockCmd"
        )
        return rc == 0
    }

    fun readUfsScheduler(): Pair<String, List<String>> {
        val raw = RootShell.exec("for d in /sys/block/sd*/queue/scheduler /sys/block/mmcblk0/queue/scheduler /sys/block/nvme0n1/queue/scheduler; do [ -r \"\$d\" ] && cat \"\$d\" && break; done").trim()
        if (raw.isBlank()) return "—" to emptyList()
        val current = BRACKETED.find(raw)?.groupValues?.getOrNull(1) ?: "—"
        val all = raw.replace("[", "").replace("]", "").split(WHITESPACE).filter { it.isNotBlank() }
        return current to all
    }

    fun setUfsScheduler(scheduler: String): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val (rc, _) = RootShell.execWithExitCode(
            "for d in /sys/block/sd*/queue/scheduler /sys/block/mmcblk0/queue/scheduler /sys/block/nvme0n1/queue/scheduler; do [ -w \"\$d\" ] && echo '$scheduler' > \"\$d\" 2>/dev/null; done; true"
        )
        return rc == 0
    }

    data class ZramInfo(val diskSizeMb: Long, val swappiness: Int, val activeAlgo: String, val availableAlgos: List<String>)

    fun readZramInfo(): ZramInfo {
        val bytes = RootShell.readFile("/sys/block/zram0/disksize").toLongOrNull() ?: 0L
        val swap = RootShell.readFile("/proc/sys/vm/swappiness").toIntOrNull() ?: 60
        val algoRaw = RootShell.readFile("/sys/block/zram0/comp_algorithm")
        val active = BRACKETED.find(algoRaw)?.groupValues?.getOrNull(1) ?: "lz4"
        val avail = algoRaw.replace("[", "").replace("]", "").split(WHITESPACE).filter { it.isNotBlank() }
        return ZramInfo(bytes / (1024L * 1024L), swap, active, avail)
    }

    fun setSwappiness(value: Int): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        return RootShell.writeFile("/proc/sys/vm/swappiness", value.coerceIn(0, 200).toString())
    }

    fun reconfigureZram(sizeMb: Long, algo: String): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val bytes = sizeMb.coerceIn(512L, 16384L) * 1024L * 1024L
        val (rc, _) = RootShell.execWithExitCode("""
            swapoff /dev/block/zram0 2>/dev/null
            echo 1 > /sys/block/zram0/reset
            echo '$algo' > /sys/block/zram0/comp_algorithm 2>/dev/null
            echo '$bytes' > /sys/block/zram0/disksize
            mkswap /dev/block/zram0 >/dev/null 2>&1
            swapon /dev/block/zram0
        """.trimIndent())
        return rc == 0
    }

    fun dropCachesAndCompact() {
        if (!DeviceCaps.canUseRootTuning()) return
        RootShell.exec("sync; echo 3 > /proc/sys/vm/drop_caches 2>/dev/null; echo 1 > /proc/sys/vm/compact_memory 2>/dev/null")
    }

    /** Works on BOTH Root and Shizuku (UID 2000 ADB shell)! */
    fun setRefreshRate(hz: Int) {
        if (!DeviceCaps.canUseShellTools()) return
        if (hz <= 0) {
            RootShell.exec("""
                settings delete system peak_refresh_rate 2>/dev/null
                settings delete system min_refresh_rate 2>/dev/null
                settings put system user_refresh_rate 120 2>/dev/null
                settings put secure miui_refresh_rate 120 2>/dev/null
            """.trimIndent())
        } else {
            val f = "${hz}.0"
            RootShell.exec("""
                settings put system peak_refresh_rate $f 2>/dev/null
                settings put system min_refresh_rate $f 2>/dev/null
                settings put system user_refresh_rate $hz 2>/dev/null
                settings put secure miui_refresh_rate $hz 2>/dev/null
            """.trimIndent())
        }
    }

    fun runDiagnosticProbe(): String {
        val mode = DeviceCaps.activeMode()
        if (mode == PrivilegeMode.BASIC) {
            probeBasicPathsIfNeeded()
            return buildString {
                appendLine("=== BASIC MODE (NO ROOT / NO SHIZUKU) ===")
                appendLine("Mode           : BASIC (Standard Android APIs + Choreographer FPS)")
                appendLine("Device / Model : ${Build.MODEL} (${DeviceCaps.deviceCodename})")
                appendLine("SoC            : $socModelName")
                appendLine("Android SDK    : ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("CPU Cores      : $cpuCoreCount")
                appendLine("GL Renderer    : $glRenderer ($glVersion)")
                appendLine("Direct GPU Cur : ${gpuCurPath ?: "Blocked by SELinux (needs Shizuku/Root)"}")
                appendLine("Direct GPU Load: ${gpuLoadPath ?: "Blocked by SELinux (needs Shizuku/Root)"}")
                appendLine("Mali CSF Note  : /dev/mali0 hardware counters give accurate GPU load %; live MHz is cycle-estimated (best under sustained 3D load; Root reads exact sysfs).")
                appendLine("Direct TZ CPU  : ${tzCpuPath ?: "Blocked by SELinux (needs Shizuku/Root)"}")
                appendLine("Direct TZ GPU  : ${tzGpuPath ?: "Blocked by SELinux (needs Shizuku/Root)"}")
                append("Tip            : Start Shizuku or grant Root for SurfaceFlinger game FPS, VK/OGL & full sysfs.")
            }
        }
        initIfNeeded()
        val duchampUnlock = if (DeviceCaps.canUseDuchampFeatures()) "UNLOCKED (duchamp + Root)" else if (DeviceCaps.isDuchamp) "LOCKED (needs Root mode)" else "LOCKED (non-duchamp device)"
        return RootShell.exec("""
            echo "=== PRIVILEGE & DEVICE ==="
            echo "Mode           : $mode (uid=${'$'}(id -u 2>/dev/null))"
            echo "Duchamp Unlock : $duchampUnlock"
            echo "Native C Engine: ${if (NativeBridge.isUsingNative()) "ACTIVE (libperfcat_native.so)" else "SHELL FALLBACK"}"
            echo "Model / Device : ${'$'}(getprop ro.product.model) (${'$'}(getprop ro.product.device))"
            echo "SoC / Platform : ${'$'}(getprop ro.soc.model) / ${'$'}(getprop ro.board.platform) / ${'$'}(getprop ro.hardware.chipname)"
            echo "CPU Cores      : $cpuCoreCount (clusters=${clusterRanges.joinToString(",") { if (it.first == it.last) "${it.first}" else "${it.first}-${it.last}" }})"
            echo "Charge Control : ${if (DeviceCaps.canUseDuchampFeatures()) "Duchamp Full Bypass Suite" else (UniversalChargeController.probeNode()?.let { "${it.label} (${it.path})" } ?: "NONE")}"
            echo "Kernel         : ${'$'}(uname -r)"
            echo "=== GPU / DDR / UFS ==="
            echo "GPU Vendor : $gpuVendor"
            echo "GPU Dir    : ${maliDevfreqDir ?: "NONE"}"
            echo "GPU Cur    : ${gpuCurPath ?: "NONE"}"
            [ -n "$gpuInfoModel" ] && echo "GPU Info   : $gpuInfoModel"
            echo "GPU Status : ${gpufreqStatusPath ?: "NONE"}"
            echo "GPU v1 Var : ${gpufreqV1VarPath ?: "NONE"}"
            echo "GPU v1 OPP : ${gpufreqV1OppPath ?: "NONE"}"
            echo "PVR Status : ${pvrStatusPath ?: "NONE"}"
            echo "GPU Load   : ${gpuLoadPath ?: "NONE"} = ${'$'}(cat ${gpuLoadPath ?: "/dev/null"} 2>/dev/null)"
            ${if (mode != PrivilegeMode.ROOT) "echo 'Mali CSF   : Non-root GPU MHz is cycle-estimated via /dev/mali0 (accurate under sustained load; light/idle may fluctuate; Root reads exact sysfs).'" else ""}
            [ -r /sys/class/drm/card0/device/gpu_busy_percent ] && echo "DRM Busy   : ${'$'}(cat /sys/class/drm/card0/device/gpu_busy_percent 2>/dev/null)%"
            [ -d /sys/class/kgsl/kgsl-3d0 ] && echo "KGSL Test  : clk=${'$'}(cat /sys/class/kgsl/kgsl-3d0/gpuclk 2>&1 | head -n 1) | busy=${'$'}(cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>&1 | head -n 1)"
            echo "DDR Devfreq: ${ddrDevfreqDir ?: "NONE"}"
            echo "DDR Live   : ${dvfsrcDumpPath ?: "NONE"}"
            [ -n "${dvfsrcDumpPath ?: ""}" ] && grep -i 'ddr' "${dvfsrcDumpPath}" 2>/dev/null | head -n 3
            echo "UFS Devfreq: ${ufsDevfreqDir ?: "NONE"}"
            echo "UFS LiveClk: ${ufsClkPath ?: "NONE"}"
            [ -n "${ufsDevfreqDir ?: ""}" ] && echo "UFS cur/tgt: ${'$'}(cat ${ufsDevfreqDir}/cur_freq 2>/dev/null) / ${'$'}(cat ${ufsDevfreqDir}/target_freq 2>/dev/null)"
            echo "All devfreq: ${'$'}(echo /sys/class/devfreq/* 2>/dev/null)"
            echo "=== CACHED THERMAL ZONES ==="
            echo "CPU: ${tzCpuPath ?: "NONE"}"
            echo "GPU: ${tzGpuPath ?: "NONE"}"
            echo "DDR: ${tzDdrPath ?: "NONE"}"
            echo "SOC: ${tzSocPath ?: "NONE"}"
        """.trimIndent())
    }
}
