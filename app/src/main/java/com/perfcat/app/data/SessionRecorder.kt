package com.perfcat.app.data

import android.content.Context
import android.os.Build
import com.perfcat.app.root.DeviceCaps
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SessionRecorder(private val context: Context) {

    private val sessionsDir = File(context.filesDir, "sessions").apply { mkdirs() }
    private val _isRecording = MutableStateFlow(false)
    @Volatile var lastExportPublicPath: String = ""
        private set
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private var activeId: String = ""
    private var activePkg: String = ""
    private var activeLabel: String = ""
    private var activePlatform: String = ""
    private var activeGraphicsApi: String = ""
    private var activeRenderRes: String = ""
    private var activeMaxCpuMhz: Int = 0
    private var activeMaxGpuMhz: Int = 0
    private var activeMaxDdrMhz: Int = 0
    private var startedAtMs: Long = 0L
    private val buffer = mutableListOf<SessionSample>()

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank() || pkg == "unknown.app" || pkg == "manual.session") return pkg.ifBlank { "unknown.app" }
        return try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg.substringAfterLast('.').ifBlank { pkg }
        }
    }

    private fun formatApiName(raw: String): String = when (raw.uppercase()) {
        "VK", "VULKAN" -> "Vulkan"
        "OPENGL" -> "OpenGL"
        "GL", "GLES", "OGL", "OPENGLES", "OPENGL ES" -> "OpenGL ES"
        else -> ""
    }

    @Synchronized
    fun startRecording(
        packageName: String,
        platform: String,
        graphicsApi: String = "",
        renderResolution: String = ""
    ) {
        buffer.clear()
        startedAtMs = System.currentTimeMillis()
        activeId = "sess_$startedAtMs"
        activePkg = packageName.ifBlank { "unknown.app" }
        activeLabel = resolveAppLabel(activePkg)
        activePlatform = platform.ifBlank { DeviceCaps.safeBuildSocModel().ifBlank { Build.HARDWARE.uppercase() } }
        activeGraphicsApi = formatApiName(graphicsApi)
        activeRenderRes = renderResolution
        activeMaxCpuMhz = com.perfcat.app.root.MtkHardware.readAdvertisedMaxCpuMhz()
        activeMaxGpuMhz = com.perfcat.app.root.MtkHardware.readAdvertisedMaxGpuMhz()
        activeMaxDdrMhz = com.perfcat.app.root.MtkHardware.readAdvertisedMaxDdrMhz()
        _isRecording.value = true
    }

    @Synchronized
    fun recordSample(s: LiveTelemetry) {
        if (!_isRecording.value) return

        // Auto-heal package name if recording started on home screen / before foreground settled
        val fgLow = s.foregroundPackage.lowercase()
        val isLauncherPkg = fgLow.contains("launcher") || fgLow.contains("quickstep") || fgLow == "com.miui.home"
        if ((activePkg == "unknown.app" || activePkg == "manual.session" || activePkg.isBlank()) &&
            s.foregroundPackage.isNotBlank() &&
            s.foregroundPackage != "com.perfcat.app" &&
            !isLauncherPkg
        ) {
            activePkg = s.foregroundPackage
            activeLabel = resolveAppLabel(activePkg)
        }

        // Track live detected Graphics API cleanly (updates if launcher menu transitions to active game renderer)
        val formattedApi = formatApiName(s.graphicsApi)
        if (formattedApi.isNotBlank()) {
            activeGraphicsApi = formattedApi
        }

        // Capture real active layer viewport / render resolution
        if (s.renderResolution.isNotBlank()) {
            activeRenderRes = s.renderResolution
        }

        // Track dynamic advertised chip maximum frequencies from live telemetry
        val liveCoreMax = s.cores.maxOfOrNull { maxOf(it.maxFreqMhz, it.curFreqMhz) } ?: 0
        if (liveCoreMax > activeMaxCpuMhz) activeMaxCpuMhz = liveCoreMax
        val liveGpuMax = maxOf(s.gpuMaxFreqMhz, s.gpuFreqMhz)
        if (liveGpuMax > activeMaxGpuMhz) activeMaxGpuMhz = liveGpuMax
        if (s.ddrFreqMhz > activeMaxDdrMhz) activeMaxDdrMhz = s.ddrFreqMhz

        val ranges = com.perfcat.app.root.MtkHardware.clusterRanges
        val r0 = ranges.getOrNull(0) ?: (0..3)
        val r1 = ranges.getOrNull(1)
        val r2 = ranges.getOrNull(2)
        val c0 = s.cores.filter { it.id in r0 }
        val c1 = if (r1 != null) s.cores.filter { it.id in r1 } else emptyList()
        val c2 = if (r2 != null) s.cores.filter { it.id in r2 } else emptyList()

        val sample = SessionSample(
            elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
            fps = s.fps,
            maxFrameTimeMs = s.maxFrameTimeMs,
            frameTimeSpikes = s.recentFrameTimesMs.takeLast(12),
            cpuTotalPct = s.cpuTotalPercent,
            cpuC0Pct = if (c0.isEmpty()) 0 else c0.map { it.usagePercent }.average().toInt(),
            cpuC1Pct = if (c1.isEmpty()) 0 else c1.map { it.usagePercent }.average().toInt(),
            cpuC2Pct = c2.firstOrNull()?.usagePercent ?: 0,
            cpuC0Mhz = c0.maxOfOrNull { it.curFreqMhz } ?: 0,
            cpuC1Mhz = c1.maxOfOrNull { it.curFreqMhz } ?: 0,
            cpuC2Mhz = c2.firstOrNull()?.curFreqMhz ?: 0,
            cpuTempC = s.thermals.cpuC,
            batTempC = s.thermals.batteryC,
            gpuMhz = s.gpuFreqMhz,
            gpuPct = s.gpuLoadPercent,
            ddrMhz = s.ddrFreqMhz,
            powerW = if (s.bypass.bypassActive && s.bypass.cableDrawW > 0f) s.bypass.cableDrawW else s.powerWatts,
            batteryPct = s.batteryPercent,
            threads = s.topThreads.take(16)
        )
        buffer.add(sample)
    }

    @Synchronized
    fun stopRecording(): RecordedSession? {
        if (!_isRecording.value) return null
        _isRecording.value = false
        if (buffer.isEmpty()) return null

        val outFile = File(sessionsDir, "$activeId.json")
        val session = RecordedSession(
            id = activeId,
            filePath = outFile.absolutePath,
            packageName = activePkg,
            appLabel = activeLabel,
            startedAtMs = startedAtMs,
            platform = activePlatform,
            model = Build.MODEL,
            sdkInt = Build.VERSION.SDK_INT,
            graphicsApi = activeGraphicsApi,
            renderResolution = activeRenderRes,
            maxCpuMhz = activeMaxCpuMhz,
            maxGpuMhz = activeMaxGpuMhz,
            maxDdrMhz = activeMaxDdrMhz,
            note = "",
            samples = buffer.toList()
        )
        saveSessionJson(session, outFile)
        buffer.clear()
        return session
    }

    private fun saveSessionJson(s: RecordedSession, file: File) {
        val root = JSONObject().apply {
            put("id", s.id)
            put("packageName", s.packageName)
            put("appLabel", s.appLabel)
            put("startedAtMs", s.startedAtMs)
            put("platform", s.platform)
            put("model", s.model)
            put("sdkInt", s.sdkInt)
            put("graphicsApi", s.graphicsApi)
            put("renderResolution", s.renderResolution)
            put("maxCpuMhz", s.maxCpuMhz)
            put("maxGpuMhz", s.maxGpuMhz)
            put("maxDdrMhz", s.maxDdrMhz)
            put("note", s.note)
            val arr = JSONArray()
            for (x in s.samples) {
                arr.put(JSONObject().apply {
                    put("t", x.elapsedMs)
                    put("fps", x.fps.toDouble())
                    put("mft", x.maxFrameTimeMs.toDouble())
                    put("ft", JSONArray(x.frameTimeSpikes.map { it.toDouble() }))
                    put("ct", x.cpuTotalPct)
                    put("c0p", x.cpuC0Pct); put("c1p", x.cpuC1Pct); put("c2p", x.cpuC2Pct)
                    put("c0m", x.cpuC0Mhz); put("c1m", x.cpuC1Mhz); put("c2m", x.cpuC2Mhz)
                    put("tc", x.cpuTempC.toDouble()); put("tb", x.batTempC.toDouble())
                    put("gm", x.gpuMhz); put("gp", x.gpuPct)
                    put("ddr", x.ddrMhz)
                    put("pw", x.powerW.toDouble())
                    put("bp", x.batteryPct)
                    if (x.threads.isNotEmpty()) {
                        val thArr = JSONArray()
                        for (th in x.threads) {
                            thArr.put(JSONObject().apply {
                                put("tid", th.tid)
                                put("n", th.name)
                                put("p", th.cpuPercent.toDouble())
                            })
                        }
                        put("th", thArr)
                    }
                })
            }
            put("samples", arr)
        }
        file.writeText(root.toString())
    }

    fun listSessions(): List<RecordedSession> {
        val files = sessionsDir.listFiles { f -> f.extension == "json" } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.mapNotNull { loadSession(it.absolutePath) }
    }

    fun loadSession(path: String): RecordedSession? {
        return try {
            val f = File(path)
            if (!f.exists()) return null
            val o = JSONObject(f.readText())
            val arr = o.optJSONArray("samples") ?: JSONArray()
            val samples = ArrayList<SessionSample>(arr.length())
            for (i in 0 until arr.length()) {
                val x = arr.getJSONObject(i)
                val ftArr = x.optJSONArray("ft") ?: JSONArray()
                val spikes = ArrayList<Float>(ftArr.length())
                for (j in 0 until ftArr.length()) spikes.add(ftArr.optDouble(j, 0.0).toFloat())
                val thArr = x.optJSONArray("th") ?: JSONArray()
                val thList = ArrayList<ThreadStat>(thArr.length())
                for (j in 0 until thArr.length()) {
                    val to = thArr.optJSONObject(j) ?: continue
                    val tid = to.optInt("tid", 0)
                    val nm = to.optString("n", "")
                    val pct = to.optDouble("p", 0.0).toFloat()
                    if (tid > 0 && nm.isNotBlank()) thList.add(ThreadStat(tid, nm, pct))
                }
                samples.add(
                    SessionSample(
                        elapsedMs = x.optLong("t", 0L),
                        fps = x.optDouble("fps", 0.0).toFloat(),
                        maxFrameTimeMs = x.optDouble("mft", 0.0).toFloat(),
                        frameTimeSpikes = spikes,
                        cpuTotalPct = x.optInt("ct", 0),
                        cpuC0Pct = x.optInt("c0p", 0),
                        cpuC1Pct = x.optInt("c1p", 0),
                        cpuC2Pct = x.optInt("c2p", 0),
                        cpuC0Mhz = x.optInt("c0m", 0),
                        cpuC1Mhz = x.optInt("c1m", 0),
                        cpuC2Mhz = x.optInt("c2m", 0),
                        cpuTempC = x.optDouble("tc", 0.0).toFloat(),
                        batTempC = x.optDouble("tb", 0.0).toFloat(),
                        gpuMhz = x.optInt("gm", 0),
                        gpuPct = x.optInt("gp", 0),
                        ddrMhz = x.optInt("ddr", 0),
                        powerW = x.optDouble("pw", 0.0).toFloat(),
                        batteryPct = x.optInt("bp", 0),
                        threads = thList
                    )
                )
            }
            RecordedSession(
                id = o.optString("id", f.nameWithoutExtension),
                filePath = f.absolutePath,
                packageName = o.optString("packageName", "unknown.app"),
                appLabel = o.optString("appLabel", "Unknown"),
                startedAtMs = o.optLong("startedAtMs", f.lastModified()),
                platform = o.optString("platform", DeviceCaps.safeBuildSocModel().ifBlank { Build.HARDWARE.uppercase() }),
                model = o.optString("model", Build.MODEL),
                sdkInt = o.optInt("sdkInt", Build.VERSION.SDK_INT),
                graphicsApi = o.optString("graphicsApi", ""),
                renderResolution = o.optString("renderResolution", ""),
                maxCpuMhz = o.optInt("maxCpuMhz", 0),
                maxGpuMhz = o.optInt("maxGpuMhz", 0),
                maxDdrMhz = o.optInt("maxDdrMhz", 0),
                note = o.optString("note", ""),
                samples = samples
            )
        } catch (_: Exception) {
            null
        }
    }

    fun updateNote(path: String, note: String) {
        val s = loadSession(path) ?: return
        saveSessionJson(s.copy(note = note), File(path))
    }

    fun deleteSession(path: String) {
        File(path).delete()
    }

    /** Persists an imported Scene / PerfCat CSV or JSON session directly into PerfCat's sessions folder. */
    @Synchronized
    fun saveImportedSession(session: RecordedSession): RecordedSession {
        val safeId = session.id.ifBlank { "imp_${System.currentTimeMillis()}" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outFile = File(sessionsDir, "$safeId.json")
        val finalSession = session.copy(id = safeId, filePath = outFile.absolutePath)
        saveSessionJson(finalSession, outFile)
        return finalSession
    }

    private fun csvEscape(raw: String): String {
        val q = '"'.toString()
        val clean = raw.replace("\r", " ").replace("\n", " ")
        return if (clean.contains(',') || clean.contains('"')) q + clean.replace(q, q + q) + q else clean
    }

    fun exportSummaryCsv(s: RecordedSession): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(s.startedAtMs))
        val dateIso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(s.startedAtMs))
        val safePkg = s.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val fileName = "PerfCat_${safePkg}_${stamp}_summary.csv"

        val avgCpuPct = if (s.samples.isEmpty()) 0f else s.samples.map { it.cpuTotalPct }.average().toFloat()
        val maxCpuTemp = s.samples.maxOfOrNull { it.cpuTempC } ?: 0f
        val avgCpuTemp = if (s.samples.isEmpty()) 0f else s.samples.map { it.cpuTempC }.average().toFloat()
        val avgBatTemp = if (s.samples.isEmpty()) 0f else s.samples.map { it.batTempC }.average().toFloat()
        val avgGpuMhz = if (s.samples.isEmpty()) 0 else s.samples.map { it.gpuMhz }.average().toInt()
        val maxGpuMhz = s.samples.maxOfOrNull { it.gpuMhz } ?: 0
        val avgGpuPct = if (s.samples.isEmpty()) 0f else s.samples.map { it.gpuPct }.average().toFloat()
        val avgDdrMhz = if (s.samples.isEmpty()) 0 else s.samples.map { it.ddrMhz }.average().toInt()
        val maxDdrMhz = s.samples.maxOfOrNull { it.ddrMhz } ?: 0
        val maxPowerW = s.samples.maxOfOrNull { kotlin.math.abs(it.powerW) } ?: 0f
        val maxFtMs = s.samples.maxOfOrNull { it.maxFrameTimeMs } ?: 0f
        val startBat = s.samples.firstOrNull()?.batteryPct ?: 0
        val endBat = s.samples.lastOrNull()?.batteryPct ?: 0

        val sb = StringBuilder()
        sb.appendLine("app_name,package_name,started_at,duration_sec,sample_count,platform,model,sdk_int,graphics_api,render_resolution,avg_fps,max_fps,min_fps,fps_variance,smoothness_ge45_pct,low_5pct_fps,low_0_1pct_fps,max_frametime_ms,avg_cpu_pct,max_cpu_c0_mhz,max_cpu_c1_mhz,max_cpu_c2_mhz,avg_cpu_temp_c,max_cpu_temp_c,avg_bat_temp_c,max_bat_temp_c,avg_gpu_mhz,max_gpu_mhz,avg_gpu_pct,avg_ddr_mhz,max_ddr_mhz,avg_power_w,max_power_w,battery_start_pct,battery_end_pct,note")
        sb.appendLine(
            listOf(
                csvEscape(s.appLabel), csvEscape(s.packageName), csvEscape(dateIso),
                (s.durationMs / 1000L).toString(), s.samples.size.toString(),
                csvEscape(s.platform), csvEscape(s.model), s.sdkInt.toString(),
                csvEscape(s.graphicsApi.ifBlank { "Unknown" }), csvEscape(s.renderResolution.ifBlank { "Unknown" }),
                String.format(Locale.US, "%.2f", s.avgFps), String.format(Locale.US, "%.2f", s.maxFps),
                String.format(Locale.US, "%.2f", s.minFps), String.format(Locale.US, "%.2f", s.varianceFps),
                String.format(Locale.US, "%.1f", s.smoothnessGe45Pct), String.format(Locale.US, "%.2f", s.fivePercentLowFps), String.format(Locale.US, "%.2f", s.pointOnePercentLowFps),
                String.format(Locale.US, "%.2f", maxFtMs), String.format(Locale.US, "%.1f", avgCpuPct),
                s.maxC0Mhz.toString(), s.maxC1Mhz.toString(), s.maxC2Mhz.toString(),
                String.format(Locale.US, "%.1f", avgCpuTemp), String.format(Locale.US, "%.1f", maxCpuTemp),
                String.format(Locale.US, "%.1f", avgBatTemp), String.format(Locale.US, "%.1f", s.maxTempC),
                avgGpuMhz.toString(), maxGpuMhz.toString(), String.format(Locale.US, "%.1f", avgGpuPct),
                avgDdrMhz.toString(), maxDdrMhz.toString(), String.format(Locale.US, "%.2f", s.avgPowerW),
                String.format(Locale.US, "%.2f", maxPowerW), startBat.toString(), endBat.toString(), csvEscape(s.note)
            ).joinToString(",")
        )
        val res = PerfCatStorage.saveText(context, PerfCatStorage.SUB_CSV, fileName, sb.toString(), "text/csv")
        lastExportPublicPath = res.publicPath
        return res.shareFile
    }

    fun exportDetailedCsv(s: RecordedSession): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(s.startedAtMs))
        val safePkg = s.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val fileName = "PerfCat_${safePkg}_${stamp}_detailed.csv"
        val sb = StringBuilder()
        sb.appendLine("# app=${s.appLabel}, package=${s.packageName}, platform=${s.platform}, model=${s.model}, api=${s.graphicsApi.ifBlank { "Unknown" }}, render_res=${s.renderResolution.ifBlank { "Unknown" }}, max_cpu_cap_mhz=${s.maxCpuMhz}, max_c0_mhz=${s.maxC0Mhz}, max_c1_mhz=${s.maxC1Mhz}, max_c2_mhz=${s.maxC2Mhz}, max_gpu_cap_mhz=${s.maxGpuMhz}, max_ddr_cap_mhz=${s.maxDdrMhz}, avg_fps=${String.format(Locale.US, "%.2f", s.avgFps)}, low_5pct=${String.format(Locale.US, "%.2f", s.fivePercentLowFps)}, low_0_1pct=${String.format(Locale.US, "%.2f", s.pointOnePercentLowFps)}, max_temp_c=${String.format(Locale.US, "%.1f", s.maxTempC)}, avg_power_w=${String.format(Locale.US, "%.2f", s.avgPowerW)}")
        sb.appendLine("sample_index,elapsed_ms,elapsed_sec,fps,avg_frametime_ms,max_frametime_ms,frametime_samples_ms,cpu_total_pct,cpu_c0_pct,cpu_c1_pct,cpu_c2_pct,cpu_c0_mhz,cpu_c1_mhz,cpu_c2_mhz,cpu_temp_c,bat_temp_c,gpu_mhz,gpu_pct,ddr_mhz,power_w,battery_pct,threads")
        s.samples.forEachIndexed { idx, x ->
            val avgFt = if (x.fps > 0.1f) 1000f / x.fps else 0f
            val ftSeries = x.frameTimeSpikes.joinToString(";") { String.format(Locale.US, "%.2f", it) }
            val thSeries = x.threads.joinToString(";") { th ->
                val cleanName = th.name.replace(';', '_').replace(':', '_').replace(',', '_')
                "${th.tid}:$cleanName:${String.format(Locale.US, "%.1f", th.cpuPercent)}"
            }
            sb.appendLine(
                "${idx + 1},${x.elapsedMs},${String.format(Locale.US, "%.2f", x.elapsedMs / 1000.0)},${String.format(Locale.US, "%.2f", x.fps)},${String.format(Locale.US, "%.2f", avgFt)},${String.format(Locale.US, "%.2f", x.maxFrameTimeMs)},${csvEscape(ftSeries)},${x.cpuTotalPct},${x.cpuC0Pct},${x.cpuC1Pct},${x.cpuC2Pct}," +
                    "${x.cpuC0Mhz},${x.cpuC1Mhz},${x.cpuC2Mhz},${String.format(Locale.US, "%.1f", x.cpuTempC)},${String.format(Locale.US, "%.1f", x.batTempC)},${x.gpuMhz},${x.gpuPct},${x.ddrMhz},${String.format(Locale.US, "%.2f", x.powerW)},${x.batteryPct},${csvEscape(thSeries)}"
            )
        }
        val res = PerfCatStorage.saveText(context, PerfCatStorage.SUB_CSV, fileName, sb.toString(), "text/csv")
        lastExportPublicPath = res.publicPath
        return res.shareFile
    }

    fun exportDetailedJson(s: RecordedSession): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(s.startedAtMs))
        val safePkg = s.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val fileName = "PerfCat_${safePkg}_${stamp}_detailed.json"
        val root = JSONObject().apply {
            put("id", s.id); put("appLabel", s.appLabel); put("packageName", s.packageName)
            put("startedAtMs", s.startedAtMs); put("durationMs", s.durationMs)
            put("platform", s.platform); put("model", s.model); put("sdkInt", s.sdkInt)
            put("graphicsApi", s.graphicsApi); put("renderResolution", s.renderResolution); put("maxCpuMhz", s.maxCpuMhz); put("maxGpuMhz", s.maxGpuMhz); put("maxDdrMhz", s.maxDdrMhz); put("note", s.note)
            put("summary", JSONObject().apply {
                put("sampleCount", s.samples.size); put("avgFps", s.avgFps.toDouble())
                put("maxFps", s.maxFps.toDouble()); put("minFps", s.minFps.toDouble())
                put("varianceFps", s.varianceFps.toDouble()); put("smoothnessGe45Pct", s.smoothnessGe45Pct.toDouble())
                put("fivePercentLowFps", s.fivePercentLowFps.toDouble()); put("pointOnePercentLowFps", s.pointOnePercentLowFps.toDouble()); put("maxTempC", s.maxTempC.toDouble())
                put("avgPowerW", s.avgPowerW.toDouble())
                put("maxC0Mhz", s.maxC0Mhz); put("maxC1Mhz", s.maxC1Mhz); put("maxC2Mhz", s.maxC2Mhz)
            })
            val arr = JSONArray()
            for (x in s.samples) {
                arr.put(JSONObject().apply {
                    put("elapsedMs", x.elapsedMs); put("fps", x.fps.toDouble())
                    put("maxFrameTimeMs", x.maxFrameTimeMs.toDouble())
                    put("frameTimeSpikesMs", JSONArray(x.frameTimeSpikes.map { it.toDouble() }))
                    put("cpuTotalPct", x.cpuTotalPct)
                    put("cpuC0Pct", x.cpuC0Pct); put("cpuC1Pct", x.cpuC1Pct); put("cpuC2Pct", x.cpuC2Pct)
                    put("cpuC0Mhz", x.cpuC0Mhz); put("cpuC1Mhz", x.cpuC1Mhz); put("cpuC2Mhz", x.cpuC2Mhz)
                    put("cpuTempC", x.cpuTempC.toDouble()); put("batTempC", x.batTempC.toDouble())
                    put("gpuMhz", x.gpuMhz); put("gpuPct", x.gpuPct); put("ddrMhz", x.ddrMhz)
                    put("powerW", x.powerW.toDouble()); put("batteryPct", x.batteryPct)
                    if (x.threads.isNotEmpty()) {
                        val thArr = JSONArray()
                        for (th in x.threads) {
                            thArr.put(JSONObject().apply {
                                put("tid", th.tid)
                                put("name", th.name)
                                put("cpuPercent", th.cpuPercent.toDouble())
                            })
                        }
                        put("threads", thArr)
                    }
                })
            }
            put("samples", arr)
        }
        val res = PerfCatStorage.saveText(context, PerfCatStorage.SUB_JSON, fileName, root.toString(2), "application/json")
        lastExportPublicPath = res.publicPath
        return res.shareFile
    }

    fun exportCsv(s: RecordedSession): File = exportDetailedCsv(s)
}
