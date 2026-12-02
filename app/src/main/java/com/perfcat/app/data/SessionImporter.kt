package com.perfcat.app.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Universal Benchmark Log Importer for PerfCat (`v7.4.2+`):
 * Supports importing:
 *  1. Scene CSV logs (`FPS,JANK,BigJANK,Max FrameTime(ms),CPU(%),CPU0(%)...,CPU0(MHz)...,GPU(KHz),Battery(mA),Battery(volt)`)
 *     - Dynamically groups CPU cores into clusters (e.g. 4+3+1, 4+4, 2+6) directly from per-core MHz patterns
 *     - Auto-normalizes GPU(KHz) vs MHz, computes wattage from |Battery(mA)| * Battery(volt) / 1000
 *     - Extracts app name & timestamp from filename and resolves installed package name for app icons
 *  2. PerfCat Detailed CSV (current & legacy formats, with or without `#` metadata or threads)
 *  3. PerfCat Detailed JSON (`*_detailed.json`) & Raw Session JSON (`sess_*.json`)
 *  4. FPS Meter CSV (`# FPS Meter ...` + `Elapsed_Seconds,FPS,FrameTime_ms,...`)
 */
object SessionImporter {

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val n = c.getString(idx)
                        if (!n.isNullOrBlank()) return n
                    }
                }
            }
        } catch (_: Throwable) {}
        return uri.lastPathSegment?.substringAfterLast('/') ?: "imported_session.csv"
    }

    private fun resolveInstalledPackage(context: Context, appLabel: String, explicitPkg: String = ""): String {
        if (explicitPkg.isNotBlank() && explicitPkg != "unknown.app") return explicitPkg
        val target = appLabel.trim()
        if (target.isBlank()) return "unknown.app"
        return try {
            val pm = context.packageManager
            val installed = pm.getInstalledApplications(0)
            var partialMatch: String? = null
            for (ai in installed) {
                val lbl = pm.getApplicationLabel(ai).toString().trim()
                if (lbl.equals(target, ignoreCase = true)) return ai.packageName
                if (partialMatch == null && (lbl.contains(target, ignoreCase = true) || target.contains(lbl, ignoreCase = true)) && lbl.length >= 4) {
                    partialMatch = ai.packageName
                }
            }
            partialMatch ?: "unknown.app"
        } catch (_: Throwable) {
            "unknown.app"
        }
    }

    private fun parseCsvRow(line: String): List<String> {
        val out = ArrayList<String>(32)
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        cur.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    cur.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    ',' -> {
                        out.add(cur.toString().trim())
                        cur.setLength(0)
                    }
                    else -> cur.append(ch)
                }
            }
            i++
        }
        out.add(cur.toString().trim())
        return out
    }

    private fun toFloatSafe(raw: String?, fallback: Float = 0f): Float {
        if (raw.isNullOrBlank()) return fallback
        val cleaned = raw.trim().replace("%", "").replace("°C", "").replace("C", "").replace("W", "").replace("ms", "").trim()
        return cleaned.toFloatOrNull() ?: fallback
    }

    private fun parseTimestampFromFilename(fileName: String): Pair<String, Long> {
        val base = fileName.substringBeforeLast('.').trim()
        // Pattern 1: Scene style "Genshin Impact 2026-11-28 21-41-08 "
        val sceneRe = Regex("""^(.*?)\s*(\d{4}-\d{2}-\d{2})[\s_](\d{2})[-:](\d{2})[-:](\d{2})\s*$""")
        sceneRe.find(base)?.let { m ->
            val app = m.groupValues[1].trim().ifBlank { base }
            val dtStr = "${m.groupValues[2]} ${m.groupValues[3]}:${m.groupValues[4]}:${m.groupValues[5]}"
            val ms = try {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(dtStr)?.time ?: System.currentTimeMillis()
            } catch (_: Throwable) {
                System.currentTimeMillis()
            }
            return app to ms
        }
        // Pattern 2: PerfCat / FPS Meter style "PerfCat_pkg_20261202_180018_detailed" or "fps_record_PerfCat_20261202_180018"
        val compactRe = Regex("""(\d{8})_(\d{6})""")
        compactRe.find(base)?.let { m ->
            val d = m.groupValues[1]
            val t = m.groupValues[2]
            val dtStr = "${d.substring(0, 4)}-${d.substring(4, 6)}-${d.substring(6, 8)} ${t.substring(0, 2)}:${t.substring(2, 4)}:${t.substring(4, 6)}"
            val ms = try {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(dtStr)?.time ?: System.currentTimeMillis()
            } catch (_: Throwable) {
                System.currentTimeMillis()
            }
            val cleanedName = base
                .removePrefix("PerfCat_")
                .removePrefix("fps_record_")
                .substringBefore("_${d}_${t}")
                .replace('_', ' ')
                .trim()
                .ifBlank { base }
            return cleanedName to ms
        }
        return base.ifBlank { "Imported Session" } to System.currentTimeMillis()
    }

    /** Dynamically groups CPU core indices into up to 3 frequency clusters (e.g. 4+3+1, 4+4, 2+6) from Scene CSV MHz data. */
    private fun inferCoreClusters(coreIndices: List<Int>, mhzCols: Map<Int, Int>, dataRows: List<List<String>>): List<List<Int>> {
        if (coreIndices.isEmpty()) return emptyList()
        if (dataRows.isEmpty() || mhzCols.isEmpty()) {
            return when {
                coreIndices.size >= 8 -> listOf(coreIndices.subList(0, 4), coreIndices.subList(4, 7), coreIndices.subList(7, coreIndices.size))
                coreIndices.size >= 6 -> listOf(coreIndices.subList(0, 4), coreIndices.subList(4, coreIndices.size))
                else -> listOf(coreIndices)
            }
        }
        val clusters = ArrayList<MutableList<Int>>()
        clusters.add(mutableListOf(coreIndices[0]))
        val nRows = dataRows.size
        for (idx in 1 until coreIndices.size) {
            val c = coreIndices[idx]
            val prevC = clusters.last()[0]
            val colC = mhzCols[c]
            val colPrev = mhzCols[prevC]
            var sameCount = 0
            if (colC != null && colPrev != null) {
                for (row in dataRows) {
                    if (colC < row.size && colPrev < row.size && row[colC] == row[colPrev]) {
                        sameCount++
                    }
                }
            }
            if (sameCount >= (nRows * 0.85)) {
                clusters.last().add(c)
            } else {
                clusters.add(mutableListOf(c))
            }
        }
        // If all cores had identical frequency throughout (1 cluster on an 8-core SoC), fall back to 4+3+1
        if (clusters.size == 1 && coreIndices.size == 8) {
            return listOf(coreIndices.subList(0, 4), coreIndices.subList(4, 7), listOf(coreIndices[7]))
        }
        // If >3 clusters (e.g. 1+2+2+3), fold middle clusters into 3 buckets (Little, Big, Prime)
        if (clusters.size > 3) {
            val first = clusters.first()
            val last = clusters.last()
            val mid = clusters.subList(1, clusters.size - 1).flatten()
            return listOf(first, mid, last)
        }
        return clusters
    }

    fun importFromUri(context: Context, uri: Uri, recorder: SessionRecorder): Pair<RecordedSession?, String> {
        val fileName = resolveDisplayName(context, uri)
        val text = try {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
        } catch (e: Throwable) {
            return null to "Failed reading $fileName: ${e.message}"
        }
        if (text.isBlank()) return null to "$fileName is empty"
        val (parsed, msg) = parseText(context, fileName, text)
        if (parsed == null) return null to msg
        val saved = recorder.saveImportedSession(parsed)
        return saved to msg
    }

    fun parseText(context: Context, fileName: String, rawText: String): Pair<RecordedSession?, String> {
        val trimmed = rawText.trimStart('\uFEFF').trim()
        if (trimmed.isEmpty()) return null to "File is empty"
        if (trimmed.startsWith("{")) {
            return parsePerfCatJson(context, fileName, trimmed)
        }

        val lines = trimmed.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.size < 2) return null to "CSV has no data rows"

        val meta = HashMap<String, String>()
        var headerIdx = 0
        while (headerIdx < lines.size && lines[headerIdx].startsWith("#")) {
            val cmt = lines[headerIdx].removePrefix("#").trim()
            if (cmt.contains("=") && cmt.contains(",")) {
                for (pair in cmt.split(",")) {
                    val eq = pair.indexOf('=')
                    if (eq > 0) meta[pair.substring(0, eq).trim().lowercase(Locale.US)] = pair.substring(eq + 1).trim()
                }
            } else if (cmt.contains(":")) {
                val colon = cmt.indexOf(':')
                if (colon > 0) {
                    meta[cmt.substring(0, colon).trim().lowercase(Locale.US)] = cmt.substring(colon + 1).trim()
                }
            }
            headerIdx++
        }
        if (headerIdx >= lines.size - 1) return null to "CSV header/rows missing"

        val headersRaw = parseCsvRow(lines[headerIdx])
        val headersLow = headersRaw.map { it.lowercase(Locale.US).trim() }
        val colIdx = headersLow.withIndex().associate { it.value to it.index }

        // Detect Scene CSV: has "fps" + ("cpu0(mhz)" or "max frametime(ms)" or "battery(ma)" or "jank")
        val isSceneCsv = "fps" in colIdx && (
            headersLow.any { it.startsWith("cpu0(") } ||
                "max frametime(ms)" in colIdx ||
                "battery(ma)" in colIdx ||
                "bigjank" in colIdx
            )
        if (isSceneCsv) {
            return parseSceneCsv(context, fileName, headersLow, colIdx, lines.subList(headerIdx + 1, lines.size))
        }

        // Detect FPS Meter CSV: "elapsed_seconds" + "fps" + "frametime_ms"
        if ("elapsed_seconds" in colIdx && "fps" in colIdx) {
            return parseFpsMeterCsv(context, fileName, meta, colIdx, lines.subList(headerIdx + 1, lines.size))
        }

        // Detect PerfCat Detailed CSV (old or new)
        if ("fps" in colIdx && ("elapsed_ms" in colIdx || "elapsed_sec" in colIdx || "sample_index" in colIdx)) {
            return parsePerfCatDetailedCsv(context, fileName, meta, colIdx, lines.subList(headerIdx + 1, lines.size))
        }

        return null to "Unsupported CSV format in $fileName"
    }

    private fun parseSceneCsv(
        context: Context,
        fileName: String,
        headersLow: List<String>,
        colIdx: Map<String, Int>,
        rowLines: List<String>
    ): Pair<RecordedSession?, String> {
        val dataRows = rowLines.map { parseCsvRow(it) }.filter { it.size >= 4 }
        if (dataRows.isEmpty()) return null to "Scene CSV has 0 valid sample rows"

        val pctCols = HashMap<Int, Int>()
        val mhzCols = HashMap<Int, Int>()
        val pctRe = Regex("""^cpu(\d+)\(%\)$""")
        val mhzRe = Regex("""^cpu(\d+)\(mhz\)$""")
        headersLow.forEachIndexed { i, h ->
            pctRe.find(h)?.groupValues?.get(1)?.toIntOrNull()?.let { pctCols[it] = i }
            mhzRe.find(h)?.groupValues?.get(1)?.toIntOrNull()?.let { mhzCols[it] = i }
        }
        val allCores = (pctCols.keys + mhzCols.keys).distinct().sorted()
        val clusters = inferCoreClusters(allCores, mhzCols, dataRows)
        val c0 = clusters.getOrNull(0).orEmpty()
        val c1 = clusters.getOrNull(1).orEmpty()
        val c2 = clusters.getOrNull(2).orEmpty()

        fun findCol(vararg names: String): Int? = names.firstNotNullOfOrNull { colIdx[it] }
        val iFps = findCol("fps")
        val iJank = findCol("jank")
        val iBigJank = findCol("bigjank")
        val iMaxFt = findCol("max frametime(ms)", "frametime(ms)")
        val iCpuTot = findCol("cpu(%)")
        val iCpuTemp = findCol("cpu(°c)", "cpu(c)")
        val iDdr = findCol("ddr(mhz)")
        val iGpuPct = findCol("gpu(%)")
        val iGpuFreq = findCol("gpu(khz)", "gpu(mhz)")
        val iBatPct = findCol("battery(%)")
        val iBatTemp = findCol("battery(°c)", "battery(c)")
        val iBatMa = findCol("battery(ma)")
        val iBatVolt = findCol("battery(volt)", "battery(v)")

        var totalJank = 0
        var totalBigJank = 0
        val samples = ArrayList<SessionSample>(dataRows.size)

        fun avgCorePct(row: List<String>, coreList: List<Int>): Int {
            if (coreList.isEmpty()) return 0
            var sum = 0f; var cnt = 0
            for (c in coreList) {
                val col = pctCols[c] ?: continue
                if (col < row.size) { sum += toFloatSafe(row[col]); cnt++ }
            }
            return if (cnt > 0) (sum / cnt).roundToInt().coerceIn(0, 100) else 0
        }

        fun maxCoreMhz(row: List<String>, coreList: List<Int>): Int {
            var mx = 0
            for (c in coreList) {
                val col = mhzCols[c] ?: continue
                if (col < row.size) {
                    val v = toFloatSafe(row[col]).roundToInt()
                    val mhz = if (v > 10_000) v / 1000 else v
                    if (mhz > mx) mx = mhz
                }
            }
            return mx
        }

        dataRows.forEachIndexed { idx, row ->
            fun g(c: Int?): Float = if (c != null && c < row.size) toFloatSafe(row[c]) else 0f
            val fps = g(iFps)
            totalJank += g(iJank).roundToInt()
            totalBigJank += g(iBigJank).roundToInt()
            val maxFt = g(iMaxFt)
            val gpuRaw = g(iGpuFreq)
            val gpuMhz = if (gpuRaw > 10_000f) (gpuRaw / 1000f).roundToInt() else gpuRaw.roundToInt()
            val batMa = g(iBatMa)
            val batV = g(iBatVolt)
            val powerW = if (batV > 0.5f && abs(batMa) > 0.1f) {
                (abs(batMa) * batV) / 1000f
            } else 0f

            samples.add(
                SessionSample(
                    elapsedMs = idx * 1000L,
                    fps = fps,
                    maxFrameTimeMs = maxFt,
                    frameTimeSpikes = if (maxFt > 0.5f) listOf(maxFt) else emptyList(),
                    cpuTotalPct = g(iCpuTot).roundToInt().coerceIn(0, 100),
                    cpuC0Pct = avgCorePct(row, c0),
                    cpuC1Pct = avgCorePct(row, c1),
                    cpuC2Pct = avgCorePct(row, c2),
                    cpuC0Mhz = maxCoreMhz(row, c0),
                    cpuC1Mhz = maxCoreMhz(row, c1),
                    cpuC2Mhz = maxCoreMhz(row, c2),
                    cpuTempC = g(iCpuTemp),
                    batTempC = g(iBatTemp),
                    gpuMhz = gpuMhz,
                    gpuPct = g(iGpuPct).roundToInt().coerceIn(0, 100),
                    ddrMhz = g(iDdr).roundToInt(),
                    powerW = powerW,
                    batteryPct = g(iBatPct).roundToInt().coerceIn(0, 100),
                    threads = emptyList()
                )
            )
        }

        val (appLabel, startedAtMs) = parseTimestampFromFilename(fileName)
        val pkg = resolveInstalledPackage(context, appLabel)
        val maxCpu = samples.maxOfOrNull { maxOf(it.cpuC0Mhz, it.cpuC1Mhz, it.cpuC2Mhz) } ?: 0
        val maxGpu = samples.maxOfOrNull { it.gpuMhz } ?: 0
        val maxDdr = samples.maxOfOrNull { it.ddrMhz } ?: 0
        val note = "Imported from Scene CSV · JANK: $totalJank · BigJANK: $totalBigJank"

        val session = RecordedSession(
            id = "imp_scene_${System.currentTimeMillis()}_${(Math.random() * 9999).toInt()}",
            filePath = "",
            packageName = pkg,
            appLabel = appLabel,
            startedAtMs = startedAtMs,
            platform = "Scene CSV",
            model = Build.MODEL,
            sdkInt = Build.VERSION.SDK_INT,
            graphicsApi = "Scene Log",
            renderResolution = "N/A",
            maxCpuMhz = maxCpu,
            maxGpuMhz = maxGpu,
            maxDdrMhz = maxDdr,
            note = note,
            samples = samples
        )
        return session to "Imported Scene CSV: $appLabel (${samples.size} samples)"
    }

    private fun parsePerfCatDetailedCsv(
        context: Context,
        fileName: String,
        meta: Map<String, String>,
        colIdx: Map<String, Int>,
        rowLines: List<String>
    ): Pair<RecordedSession?, String> {
        val samples = ArrayList<SessionSample>(rowLines.size)
        for (line in rowLines) {
            val row = parseCsvRow(line)
            if (row.size < 4) continue
            fun g(key: String): String? = colIdx[key]?.let { if (it < row.size) row[it] else null }
            val elapsedMs = if ("elapsed_ms" in colIdx) {
                toFloatSafe(g("elapsed_ms")).toLong()
            } else if ("elapsed_sec" in colIdx) {
                (toFloatSafe(g("elapsed_sec")) * 1000f).toLong()
            } else {
                samples.size * 1000L
            }
            val ftRaw = g("frametime_samples_ms").orEmpty()
            val spikes = if (ftRaw.isNotBlank()) {
                ftRaw.split(';').mapNotNull { it.trim().toFloatOrNull()?.takeIf { v -> v > 0f } }
            } else {
                val mft = toFloatSafe(g("max_frametime_ms"))
                if (mft > 0f) listOf(mft) else emptyList()
            }
            val thRaw = g("threads").orEmpty()
            val threads = if (thRaw.isNotBlank()) {
                thRaw.split(';').mapNotNull { item ->
                    val parts = item.split(':')
                    if (parts.size < 3) return@mapNotNull null
                    val tid = parts[0].trim().toIntOrNull() ?: return@mapNotNull null
                    val pct = parts.last().trim().toFloatOrNull() ?: 0f
                    val nm = parts.subList(1, parts.size - 1).joinToString(":").trim()
                    if (tid > 0 && nm.isNotBlank()) ThreadStat(tid, nm, pct) else null
                }
            } else emptyList()

            samples.add(
                SessionSample(
                    elapsedMs = elapsedMs,
                    fps = toFloatSafe(g("fps")),
                    maxFrameTimeMs = toFloatSafe(g("max_frametime_ms")),
                    frameTimeSpikes = spikes,
                    cpuTotalPct = toFloatSafe(g("cpu_total_pct")).roundToInt(),
                    cpuC0Pct = toFloatSafe(g("cpu_c0_pct")).roundToInt(),
                    cpuC1Pct = toFloatSafe(g("cpu_c1_pct")).roundToInt(),
                    cpuC2Pct = toFloatSafe(g("cpu_c2_pct")).roundToInt(),
                    cpuC0Mhz = toFloatSafe(g("cpu_c0_mhz")).roundToInt(),
                    cpuC1Mhz = toFloatSafe(g("cpu_c1_mhz")).roundToInt(),
                    cpuC2Mhz = toFloatSafe(g("cpu_c2_mhz")).roundToInt(),
                    cpuTempC = toFloatSafe(g("cpu_temp_c")),
                    batTempC = toFloatSafe(g("bat_temp_c")),
                    gpuMhz = toFloatSafe(g("gpu_mhz")).roundToInt(),
                    gpuPct = toFloatSafe(g("gpu_pct")).roundToInt(),
                    ddrMhz = toFloatSafe(g("ddr_mhz")).roundToInt(),
                    powerW = abs(toFloatSafe(g("power_w"))),
                    batteryPct = toFloatSafe(g("battery_pct")).roundToInt(),
                    threads = threads
                )
            )
        }
        if (samples.isEmpty()) return null to "PerfCat CSV contained 0 valid samples"

        val (fnApp, fnMs) = parseTimestampFromFilename(fileName)
        val appLabel = meta["app"].orEmpty().ifBlank { fnApp }
        val pkg = resolveInstalledPackage(context, appLabel, meta["package"].orEmpty())
        val session = RecordedSession(
            id = "imp_csv_${System.currentTimeMillis()}_${(Math.random() * 9999).toInt()}",
            filePath = "",
            packageName = pkg,
            appLabel = appLabel,
            startedAtMs = fnMs,
            platform = meta["platform"].orEmpty().ifBlank { "PerfCat CSV" },
            model = meta["model"].orEmpty().ifBlank { Build.MODEL },
            sdkInt = meta["sdk"]?.toIntOrNull() ?: Build.VERSION.SDK_INT,
            graphicsApi = meta["api"].orEmpty(),
            renderResolution = meta["render_res"].orEmpty(),
            maxCpuMhz = meta["max_cpu_cap_mhz"]?.toIntOrNull() ?: (samples.maxOfOrNull { maxOf(it.cpuC0Mhz, it.cpuC1Mhz, it.cpuC2Mhz) } ?: 0),
            maxGpuMhz = meta["max_gpu_cap_mhz"]?.toIntOrNull() ?: (samples.maxOfOrNull { it.gpuMhz } ?: 0),
            maxDdrMhz = meta["max_ddr_cap_mhz"]?.toIntOrNull() ?: (samples.maxOfOrNull { it.ddrMhz } ?: 0),
            note = meta["note"].orEmpty().ifBlank { "Imported from PerfCat CSV" },
            samples = samples
        )
        return session to "Imported PerfCat CSV: $appLabel (${samples.size} samples)"
    }

    private fun parseFpsMeterCsv(
        context: Context,
        fileName: String,
        meta: Map<String, String>,
        colIdx: Map<String, Int>,
        rowLines: List<String>
    ): Pair<RecordedSession?, String> {
        val avgPwr = toFloatSafe(meta["avg power"])
        val samples = ArrayList<SessionSample>(rowLines.size)
        for (line in rowLines) {
            val row = parseCsvRow(line)
            if (row.size < 2) continue
            fun g(key: String): Float = colIdx[key]?.let { if (it < row.size) toFloatSafe(row[it]) else 0f } ?: 0f
            val elMs = (g("elapsed_seconds") * 1000f).toLong()
            val fps = g("fps")
            val ft = g("frametime_ms")
            samples.add(
                SessionSample(
                    elapsedMs = elMs,
                    fps = fps,
                    maxFrameTimeMs = ft,
                    frameTimeSpikes = if (ft > 0.5f) listOf(ft) else emptyList(),
                    cpuTotalPct = 0,
                    cpuC0Pct = 0, cpuC1Pct = 0, cpuC2Pct = 0,
                    cpuC0Mhz = 0, cpuC1Mhz = 0, cpuC2Mhz = 0,
                    cpuTempC = g("cpu_temp_c"),
                    batTempC = g("battery_temp_c"),
                    gpuMhz = 0, gpuPct = 0, ddrMhz = 0,
                    powerW = avgPwr,
                    batteryPct = 0,
                    threads = emptyList()
                )
            )
        }
        if (samples.isEmpty()) return null to "FPS Meter CSV contained 0 valid samples"

        val (fnApp, fnMs) = parseTimestampFromFilename(fileName)
        val appMeta = meta["application"].orEmpty()
        val appLabel = appMeta.substringBefore("(").trim().ifBlank { fnApp }
        val explicitPkg = Regex("""\(([^)]+)\)""").find(appMeta)?.groupValues?.get(1).orEmpty()
        val pkg = resolveInstalledPackage(context, appLabel, explicitPkg)

        val session = RecordedSession(
            id = "imp_fm_${System.currentTimeMillis()}_${(Math.random() * 9999).toInt()}",
            filePath = "",
            packageName = pkg,
            appLabel = appLabel,
            startedAtMs = fnMs,
            platform = "FPS Meter CSV",
            model = Build.MODEL,
            sdkInt = Build.VERSION.SDK_INT,
            graphicsApi = "FPS Meter",
            renderResolution = "N/A",
            note = "Imported from FPS Meter CSV",
            samples = samples
        )
        return session to "Imported FPS Meter CSV: $appLabel (${samples.size} samples)"
    }

    private fun parsePerfCatJson(context: Context, fileName: String, text: String): Pair<RecordedSession?, String> {
        return try {
            val o = JSONObject(text)
            val arr = o.optJSONArray("samples") ?: JSONArray()
            val samples = ArrayList<SessionSample>(arr.length())
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                val ftArr = x.optJSONArray("frameTimeSpikesMs") ?: x.optJSONArray("ft") ?: JSONArray()
                val spikes = ArrayList<Float>(ftArr.length())
                for (j in 0 until ftArr.length()) spikes.add(ftArr.optDouble(j, 0.0).toFloat())
                val thArr = x.optJSONArray("threads") ?: x.optJSONArray("th") ?: JSONArray()
                val thList = ArrayList<ThreadStat>(thArr.length())
                for (j in 0 until thArr.length()) {
                    val to = thArr.optJSONObject(j) ?: continue
                    val tid = to.optInt("tid", 0)
                    val nm = to.optString("name", to.optString("n", ""))
                    val pct = to.optDouble("cpuPercent", to.optDouble("p", 0.0)).toFloat()
                    if (tid > 0 && nm.isNotBlank()) thList.add(ThreadStat(tid, nm, pct))
                }
                samples.add(
                    SessionSample(
                        elapsedMs = if (x.has("elapsedMs")) x.optLong("elapsedMs", 0L) else x.optLong("t", 0L),
                        fps = x.optDouble("fps", 0.0).toFloat(),
                        maxFrameTimeMs = x.optDouble("maxFrameTimeMs", x.optDouble("mft", 0.0)).toFloat(),
                        frameTimeSpikes = spikes,
                        cpuTotalPct = x.optInt("cpuTotalPct", x.optInt("ct", 0)),
                        cpuC0Pct = x.optInt("cpuC0Pct", x.optInt("c0p", 0)),
                        cpuC1Pct = x.optInt("cpuC1Pct", x.optInt("c1p", 0)),
                        cpuC2Pct = x.optInt("cpuC2Pct", x.optInt("c2p", 0)),
                        cpuC0Mhz = x.optInt("cpuC0Mhz", x.optInt("c0m", 0)),
                        cpuC1Mhz = x.optInt("cpuC1Mhz", x.optInt("c1m", 0)),
                        cpuC2Mhz = x.optInt("cpuC2Mhz", x.optInt("c2m", 0)),
                        cpuTempC = x.optDouble("cpuTempC", x.optDouble("tc", 0.0)).toFloat(),
                        batTempC = x.optDouble("batTempC", x.optDouble("tb", 0.0)).toFloat(),
                        gpuMhz = x.optInt("gpuMhz", x.optInt("gm", 0)),
                        gpuPct = x.optInt("gpuPct", x.optInt("gp", 0)),
                        ddrMhz = x.optInt("ddrMhz", x.optInt("ddr", 0)),
                        powerW = abs(x.optDouble("powerW", x.optDouble("pw", 0.0)).toFloat()),
                        batteryPct = x.optInt("batteryPct", x.optInt("bp", 0)),
                        threads = thList
                    )
                )
            }
            if (samples.isEmpty()) return null to "JSON file contained 0 samples"
            val appLabel = o.optString("appLabel", fileName.substringBeforeLast('.'))
            val pkg = resolveInstalledPackage(context, appLabel, o.optString("packageName", ""))
            val session = RecordedSession(
                id = "imp_json_${System.currentTimeMillis()}_${(Math.random() * 9999).toInt()}",
                filePath = "",
                packageName = pkg,
                appLabel = appLabel,
                startedAtMs = o.optLong("startedAtMs", System.currentTimeMillis()),
                platform = o.optString("platform", "PerfCat JSON"),
                model = o.optString("model", Build.MODEL),
                sdkInt = o.optInt("sdkInt", Build.VERSION.SDK_INT),
                graphicsApi = o.optString("graphicsApi", ""),
                renderResolution = o.optString("renderResolution", ""),
                maxCpuMhz = o.optInt("maxCpuMhz", 0),
                maxGpuMhz = o.optInt("maxGpuMhz", 0),
                maxDdrMhz = o.optInt("maxDdrMhz", 0),
                note = o.optString("note", "").ifBlank { "Imported from PerfCat JSON" },
                samples = samples
            )
            session to "Imported PerfCat JSON: $appLabel (${samples.size} samples)"
        } catch (e: Throwable) {
            null to "Invalid JSON in $fileName: ${e.message}"
        }
    }
}
