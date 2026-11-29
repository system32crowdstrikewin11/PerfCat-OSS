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
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private var activeId: String = ""
    private var activePkg: String = ""
    private var activeLabel: String = ""
    private var activePlatform: String = ""
    private var activeGraphicsApi: String = ""
    private var activeRenderRes: String = ""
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
        "GL", "GLES", "OPENGL", "OPENGL ES" -> "OpenGL ES"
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

        // Capture/upgrade Graphics API (Vulkan takes precedence if game transitions from GL menu -> VK 3D scene)
        val formattedApi = formatApiName(s.graphicsApi)
        if (formattedApi == "Vulkan" || (activeGraphicsApi.isBlank() && formattedApi.isNotBlank())) {
            activeGraphicsApi = formattedApi
        }

        // Capture real active layer viewport / render resolution
        if (s.renderResolution.isNotBlank()) {
            activeRenderRes = s.renderResolution
        }

        val c0 = s.cores.filter { it.id in 0..3 }
        val c1 = s.cores.filter { it.id in 4..6 }
        val c2 = s.cores.filter { it.id == 7 }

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
            batteryPct = s.batteryPercent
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
                        batteryPct = x.optInt("bp", 0)
                    )
                )
            }
            RecordedSession(
                id = o.optString("id", f.nameWithoutExtension),
                filePath = f.absolutePath,
                packageName = o.optString("packageName", "unknown.app"),
                appLabel = o.optString("appLabel", "Unknown"),
                startedAtMs = o.optLong("startedAtMs", f.lastModified()),
                platform = o.optString("platform", "MT6897"),
                model = o.optString("model", Build.MODEL),
                sdkInt = o.optInt("sdkInt", Build.VERSION.SDK_INT),
                graphicsApi = o.optString("graphicsApi", ""),
                renderResolution = o.optString("renderResolution", ""),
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

    fun exportCsv(s: RecordedSession): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(s.startedAtMs))
        val safePkg = s.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val out = File(dir, "PerfCat_${safePkg}_$stamp.csv")
        val sb = StringBuilder()
        sb.appendLine("# app=${s.appLabel}, package=${s.packageName}, api=${s.graphicsApi.ifBlank { "Unknown" }}, viewport_res=${s.renderResolution.ifBlank { "Unknown" }}")
        sb.appendLine("elapsed_ms,fps,max_frametime_ms,cpu_total_pct,cpu_c0_pct,cpu_c1_pct,cpu_c2_pct,cpu_c0_mhz,cpu_c1_mhz,cpu_c2_mhz,cpu_temp_c,bat_temp_c,gpu_mhz,gpu_pct,ddr_mhz,power_w,battery_pct")
        for (x in s.samples) {
            sb.appendLine(
                "${x.elapsedMs},${x.fps},${x.maxFrameTimeMs},${x.cpuTotalPct},${x.cpuC0Pct},${x.cpuC1Pct},${x.cpuC2Pct}," +
                    "${x.cpuC0Mhz},${x.cpuC1Mhz},${x.cpuC2Mhz},${x.cpuTempC},${x.batTempC},${x.gpuMhz},${x.gpuPct},${x.ddrMhz},${x.powerW},${x.batteryPct}"
            )
        }
        out.writeText(sb.toString())
        return out
    }
}
