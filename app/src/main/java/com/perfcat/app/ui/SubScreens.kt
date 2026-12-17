package com.perfcat.app.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.core.content.FileProvider
import com.perfcat.app.data.ReportImageExporter
import android.provider.Settings
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.perfcat.app.PerfCatApp
import com.perfcat.app.data.ProcessStat
import com.perfcat.app.data.RecordedSession
import com.perfcat.app.data.SessionImporter
import com.perfcat.app.data.SubsystemClockInfo
import com.perfcat.app.adb.PerfCatAdbPorts
import com.perfcat.app.data.AppUpdateInfo
import com.perfcat.app.data.ChipDatabase
import com.perfcat.app.data.UpdateChecker
import com.perfcat.app.root.MtkHardware
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.root.ShizukuBridge
import com.perfcat.app.root.SwapControlController
import com.perfcat.app.root.SwapControlSnapshot
import com.perfcat.app.root.UiRendererController
import com.perfcat.app.root.UiRendererStatus
import com.perfcat.app.service.PerfCatDaemonService
import com.perfcat.app.util.BatteryOptHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private const val PERFCAT_WEB_ANALYZER_URL = "https://system32crowdstrikewin11.github.io/PerfCat-OSS/"

private data class MemStorageSnapshot(
    val swap: SwapControlSnapshot = SwapControlSnapshot(),
    val ddr: SubsystemClockInfo = SubsystemClockInfo("LPDDR5X DVFS", "", false, 0, 0, 0, emptyList(), 1_000_000.0),
    val ufs: SubsystemClockInfo = SubsystemClockInfo("UFS 4.0 DVFS", "", false, 0, 0, 0, emptyList(), 1_000_000.0),
    val ufsSched: String = "—",
    val availScheds: List<String> = emptyList()
)

private data class SubChoice(val title: String, val options: List<String>, val selected: Int, val onPick: (Int) -> Unit)

private data class MemLiveSlice(val privilegeMode: PrivilegeMode, val ddrFreqMhz: Int, val ufsFreqMhz: Int)

@Composable
fun MemoryStorageScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = PerfCatApp.instance.repository
    val initT = remember { repo.telemetry.value }
    val live by remember {
        repo.telemetry.map { MemLiveSlice(it.privilegeMode, it.ddrFreqMhz, it.ufsFreqMhz) }.distinctUntilChanged()
    }.collectAsState(initial = MemLiveSlice(initT.privilegeMode, initT.ddrFreqMhz, initT.ufsFreqMhz))
    var reloadKey by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf(MemStorageSnapshot()) }
    var prompt by remember { mutableStateOf<SubChoice?>(null) }

    LaunchedEffect(reloadKey) {
        state = withContext(Dispatchers.IO) {
            val sw = SwapControlController.readSnapshot()
            val d = MtkHardware.readDdrClockInfo()
            val u = MtkHardware.readUfsClockInfo()
            val (s, a) = MtkHardware.readUfsScheduler()
            MemStorageSnapshot(sw, d, u, s, a)
        }
    }

    prompt?.let { p ->
        MiuixChoiceDialog(title = p.title, options = p.options, selectedIndex = p.selected, onDismiss = { prompt = null }, onSelect = p.onPick)
    }

    val isRoot = live.privilegeMode == PrivilegeMode.ROOT
    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "SWAP Control & DVFS",
            onBack = onBack,
            trailing = { if (isRoot) PillButton(text = "Refresh") { reloadKey++ } }
        )
        if (!isRoot) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = if (live.privilegeMode == PrivilegeMode.BASIC) "Disabled in Basic Mode" else "Disabled in Shizuku Mode", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEAB308))
                        Text(text = "ZRAM resizing, swappiness, page cache dropping, and DDR/UFS devfreq locks require Root (su) access.", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            return@Column
        }
        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            item(key = "zram_swap_full") {
                Spacer(modifier = Modifier.height(6.dp))
                SwapControlHeroAndStatsCards(swap = state.swap, onReload = { reloadKey++ })
            }
            item(key = "ddr") { DevfreqSection("ddr", state.ddr, live.ddrFreqMhz, { prompt = it }, { reloadKey++ }) }
            item(key = "ufs") { DevfreqSection("ufs", state.ufs, live.ufsFreqMhz, { prompt = it }, { reloadKey++ }) }
            item(key = "ufs_io") {
                SmallTitle(text = "Storage Block I/O Scheduler (UFS / eMMC)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow("Active Scheduler", state.ufsSched) {
                        if (state.availScheds.isEmpty()) return@MiuixValueRow
                        prompt = SubChoice("UFS Scheduler", state.availScheds, state.availScheds.indexOf(state.ufsSched)) { i ->
                            scope.launch(Dispatchers.IO) {
                                MtkHardware.setUfsScheduler(state.availScheds[i])
                                withContext(Dispatchers.Main) { Toast.makeText(context, "Applied ${state.availScheds[i]}", Toast.LENGTH_SHORT).show(); reloadKey++ }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DevfreqSection(
    origKey: String,
    info: SubsystemClockInfo,
    liveMhz: Int,
    onPickPrompt: (SubChoice) -> Unit,
    onReload: () -> Unit
) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val scope = rememberCoroutineScope()
    SmallTitle(text = info.name)
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        if (!info.available) {
            Box(modifier = Modifier.padding(14.dp)) {
                Text(text = "Devfreq node not exposed on current kernel", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        } else {
            val freqs = info.availableFreqsRaw
            val isLocked = info.minFreqRaw == info.maxFreqRaw && info.maxFreqRaw > 0L
            val curLabel = if (liveMhz > 0) "$liveMhz MHz" else info.formatMhz(info.curFreqRaw)
            MiuixValueRow("Live Hardware Clock", curLabel, summary = info.path, valueColor = Color(0xFF38BDF8))
            MiuixValueRow(
                title = "Speed Lock",
                value = if (isLocked) info.formatMhz(info.maxFreqRaw) else "Default",
                valueColor = if (isLocked) Color(0xFF22C55E) else MiuixTheme.colorScheme.primary
            ) {
                val labels = listOf("Default") + freqs.map { info.formatMhz(it) }
                val sel = if (isLocked) (freqs.indexOf(info.maxFreqRaw) + 1).coerceAtLeast(0) else 0
                onPickPrompt(SubChoice("${info.name} Speed (MHz)", labels, sel) { i ->
                    scope.launch(Dispatchers.IO) {
                        val ok = if (i == 0) {
                            MtkHardware.resetDevfreqToDefault(prefs, origKey, info)
                        } else {
                            val v = freqs[i - 1]
                            MtkHardware.applyDevfreqRange(prefs, origKey, info.path, v, v)
                        }
                        withContext(Dispatchers.Main) {
                            val msg = if (i == 0) "${info.name} restored to Default" else "Locked ${info.name} to ${info.formatMhz(freqs[i - 1])}"
                            Toast.makeText(context, if (ok) msg else "Write rejected", Toast.LENGTH_SHORT).show()
                            PerfCatApp.instance.repository.triggerImmediateRefresh()
                            onReload()
                        }
                    }
                })
            }
            MiuixValueRow("Min Freq Request", info.formatMhz(info.minFreqRaw)) {
                val labels = freqs.map { info.formatMhz(it) }
                onPickPrompt(SubChoice("Min ${info.name}", labels, freqs.indexOf(info.minFreqRaw)) { i ->
                    val v = freqs[i]
                    scope.launch(Dispatchers.IO) {
                        MtkHardware.applyDevfreqRange(prefs, origKey, info.path, v, maxOf(v, info.maxFreqRaw))
                        withContext(Dispatchers.Main) { onReload() }
                    }
                })
            }
            MiuixValueRow("Max Freq Request", info.formatMhz(info.maxFreqRaw)) {
                val labels = freqs.map { info.formatMhz(it) }
                onPickPrompt(SubChoice("Max ${info.name}", labels, freqs.indexOf(info.maxFreqRaw)) { i ->
                    val v = freqs[i]
                    scope.launch(Dispatchers.IO) {
                        MtkHardware.applyDevfreqRange(prefs, origKey, info.path, minOf(info.minFreqRaw, v), v)
                        withContext(Dispatchers.Main) { onReload() }
                    }
                })
            }
        }
    }
}

@Composable
fun SessionsScreen(onBack: () -> Unit, onOpenMonitors: () -> Unit, onOpenDetail: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = PerfCatApp.instance.recorder
    val isRecording by recorder.isRecording.collectAsState()
    var reloadKey by remember { mutableIntStateOf(0) }
    var importing by remember { mutableStateOf(false) }
    var sessions by remember { mutableStateOf<List<RecordedSession>>(emptyList()) }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        importing = true
        scope.launch(Dispatchers.IO) {
            var okCount = 0
            var lastMsg = ""
            for (u in uris) {
                val (saved, msg) = SessionImporter.importFromUri(context, u, recorder)
                if (saved != null) okCount++
                lastMsg = msg
            }
            withContext(Dispatchers.Main) {
                importing = false
                reloadKey++
                val toastTxt = when {
                    uris.size == 1 -> lastMsg
                    okCount > 0 -> "Imported $okCount / ${uris.size} logs cleanly"
                    else -> "Import failed: $lastMsg"
                }
                Toast.makeText(context, toastTxt, Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(reloadKey, isRecording) {
        sessions = withContext(Dispatchers.IO) { recorder.listSessions() }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "FrameRate Stats",
            onBack = onBack,
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PillButton(
                        text = if (importing) "..." else "Import",
                        active = true,
                        accentColor = Color(0xFF22C55E),
                        enabled = !importing
                    ) {
                        importLauncher.launch(arrayOf("*/*"))
                    }
                    PillButton(text = "Web") {
                        openExternalUrl(context, PERFCAT_WEB_ANALYZER_URL)
                    }
                    PillButton(text = if (isRecording) "Stop Rec" else "Overlays", active = isRecording, accentColor = Color(0xFFEF4444)) {
                        if (isRecording) { recorder.stopRecording(); reloadKey++ } else onOpenMonitors()
                    }
                }
            }
        )
        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (sessions.isEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = "No FPS recordings yet", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                            Text(text = "Enable the 'FPS Recorder Pill' in Floating Monitors, or tap Import to load Scene CSV, PerfCat CSV/JSON, or FPS Meter CSV logs directly into PerfCat.", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            PillButton(
                                text = if (importing) "Importing..." else "Import Scene / PerfCat CSV or JSON",
                                active = true,
                                accentColor = Color(0xFF22C55E),
                                enabled = !importing,
                                modifier = Modifier.fillMaxWidth()
                            ) { importLauncher.launch(arrayOf("*/*")) }
                        }
                    }
                }
            } else {
                items(sessions, key = { it.id }) { s ->
                    SessionListCard(s = s, dateFmt = dateFmt, onClick = { onOpenDetail(s.filePath) })
                }
            }
        }
    }
}

@Composable
internal fun SessionAppIcon(packageName: String, contentDesc: String, boxSize: Dp = 38.dp) {
    val context = LocalContext.current
    val bmp by produceState<ImageBitmap?>(initialValue = AppIconLru.icons.get(packageName), key1 = packageName) {
        if (packageName.isBlank() || packageName == "unknown.app" || packageName == "manual.session") return@produceState
        val cached = AppIconLru.icons.get(packageName)
        if (cached != null) { value = cached; return@produceState }
        value = withContext(Dispatchers.IO) {
            try {
                val pm = context.packageManager
                val ai = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationIcon(ai).toBitmap(64, 64).asImageBitmap().also { AppIconLru.icons.put(packageName, it) }
            } catch (_: Exception) { null }
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(boxSize).clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    ) {
        if (bmp != null) {
            Image(bitmap = bmp!!, contentDescription = contentDesc, modifier = Modifier.size(boxSize - 4.dp))
        } else {
            PerfCatIcon(PcIcon.CHART, Color(0xFF38BDF8), size = boxSize * 0.52f)
        }
    }
}

@Composable
private fun SessionListCard(s: RecordedSession, dateFmt: SimpleDateFormat, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(14.dp)
        ) {
            SessionAppIcon(packageName = s.packageName, contentDesc = s.appLabel, boxSize = 40.dp)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(text = s.appLabel, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (s.graphicsApi.isNotBlank()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        val apiCol = if (s.graphicsApi.equals("Vulkan", true)) Color(0xFFF97316) else Color(0xFF38BDF8)
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(apiCol.copy(alpha = 0.16f)).padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            val apiBadge = when {
                                s.graphicsApi.equals("Vulkan", true) -> "Vulkan"
                                s.graphicsApi.equals("OpenGL", true) -> "OpenGL"
                                else -> "OpenGL ES"
                            }
                            Text(text = apiBadge, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = apiCol)
                        }
                    }
                    if (s.renderResolution.isNotBlank()) {
                        Spacer(modifier = Modifier.width(5.dp))
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)).padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(text = s.renderResolution, fontSize = 10.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f))
                        }
                    }
                }
                val durSec = s.durationMs / 1000L
                val durStr = if (durSec >= 60) "${durSec / 60}m ${durSec % 60}s" else "${durSec}s"
                Text(text = "${dateFmt.format(Date(s.startedAtMs))}  •  $durStr  •  ${s.samples.size} samples", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(modifier = Modifier.height(5.dp))
                Text(text = String.format("AVG %.1f  ·  5%% %.1f  ·  0.1%% %.1f  ·  %.1f°C  ·  %.1fW", s.avgFps, s.fivePercentLowFps, s.pointOnePercentLowFps, s.maxTempC, s.avgPowerW), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private data class SessionChartModel(
    val key: String,
    val title: String,
    val subtitle: String,
    val series: List<ChartSeries>,
    val leftRange: Pair<Float, Float>,
    val rightRange: Pair<Float, Float>?,
    val heightDp: Int = 185
)

private data class SessionDetailPrepared(
    val session: RecordedSession,
    val kpis: List<Triple<String, String, String>>,
    val charts: List<SessionChartModel>,
    val hasThreads: Boolean
)

private fun prepareSessionDetailData(s: RecordedSession): SessionDetailPrepared {
    val kpis = listOf(
        Triple("MAX", String.format("%.1f", s.maxFps), "FPS"),
        Triple("MIN", String.format("%.1f", s.minFps), "FPS"),
        Triple("AVG", String.format("%.1f", s.avgFps), "FPS"),
        Triple("5% Low", String.format("%.1f", s.fivePercentLowFps), "FPS"),
        Triple("0.1% Lows", String.format("%.1f", s.pointOnePercentLowFps), "FPS"),
        Triple("≥45FPS", String.format("%.1f%%", s.smoothnessGe45Pct), "Smoothness"),
        Triple("VARIANCE", String.format("%.1f", s.varianceFps), "FPS"),
        Triple("MAX", String.format("%.1f", s.maxTempC), "Temp °C"),
        Triple("AVG", String.format("%.2f", s.avgPowerW), "Power(W)")
    )
    val samples = s.samples
    if (samples.isEmpty()) {
        return SessionDetailPrepared(s, kpis, emptyList(), false)
    }

    val charts = ArrayList<SessionChartModel>(8)

    val peakFps = samples.maxOf { it.fps }
    val fpsCap = maxOf(60f, kotlin.math.ceil(peakFps / 10f) * 10f)
    val validBatTemps = samples.map { it.batTempC }.filter { it > 0.5f }
    val avgBatTemp = if (validBatTemps.isEmpty()) 0f else validBatTemps.average().toFloat()
    val tempMax = maxOf(50f, kotlin.math.ceil((samples.maxOf { it.batTempC } + 2f) / 5f) * 5f)
    charts.add(
        SessionChartModel(
            key = "chart_fps",
            title = "FPS & Temperature (°C)",
            subtitle = String.format(
                Locale.US,
                "FPS AVG %.1f / MAX %.1f · Temp AVG %.1f°C / MAX %.1f°C",
                s.avgFps, s.maxFps, avgBatTemp, s.maxTempC
            ),
            series = listOf(
                ChartSeries("FPS", samples.map { it.fps }, Color(0xFFE5E7EB)),
                ChartSeries("Temp °C", samples.map { it.batTempC }, Color(0xFFEA580C), useRightAxis = true)
            ),
            leftRange = 0f to fpsCap,
            rightRange = 20f to tempMax
        )
    )

    val spikes = samples.flatMap { it.frameTimeSpikes.ifEmpty { listOf(it.maxFrameTimeMs) } }
    val validSpikes = spikes.filter { it > 0.1f }
    val maxFt = validSpikes.maxOrNull() ?: 0f
    val avgFt = if (validSpikes.isEmpty()) 0f else validSpikes.average().toFloat()
    charts.add(
        SessionChartModel(
            key = "chart_ft",
            title = "Frame Time (ms)",
            subtitle = String.format(Locale.US, "AVG %.2f ms · MAX %.2f ms", avgFt, maxFt),
            series = listOf(ChartSeries("Frame Time", spikes.takeLast(180), Color(0xFF60A5FA), asBars = true)),
            leftRange = 0f to maxOf(50f, maxFt.coerceAtMost(160f)),
            rightRange = null,
            heightDp = 160
        )
    )

    val hasC2 = s.hasCluster2 || s.maxC2Mhz > 0
    val peakC0Pct = samples.maxOf { it.cpuC0Pct }
    val peakC1Pct = samples.maxOf { it.cpuC1Pct }
    val peakC2Pct = samples.maxOf { it.cpuC2Pct }
    val peakTotPct = samples.maxOf { it.cpuTotalPct }
    val avgC0Pct = samples.map { it.cpuC0Pct }.average().toInt()
    val avgC1Pct = samples.map { it.cpuC1Pct }.average().toInt()
    val avgC2Pct = samples.map { it.cpuC2Pct }.average().toInt()
    val avgTotPct = samples.map { it.cpuTotalPct }.average().toInt()
    val cpuPctSummary = if (hasC2) {
        "PEAK C0 $peakC0Pct% · C1 $peakC1Pct% · C2 $peakC2Pct% (Total $peakTotPct%)\n" +
            "AVG  C0 $avgC0Pct% · C1 $avgC1Pct% · C2 $avgC2Pct% (Total $avgTotPct%)"
    } else {
        "PEAK C0 $peakC0Pct% · C1 $peakC1Pct% (Total $peakTotPct%)\n" +
            "AVG  C0 $avgC0Pct% · C1 $avgC1Pct% (Total $avgTotPct%)"
    }
    val cpuPctSeries = buildList {
        add(ChartSeries("C0 (${peakC0Pct}%)", samples.map { it.cpuC0Pct.toFloat() }, Color(0xFFA855F7)))
        add(ChartSeries("C1 (${peakC1Pct}%)", samples.map { it.cpuC1Pct.toFloat() }, Color(0xFF22D3EE)))
        if (hasC2) {
            add(ChartSeries("C2 (${peakC2Pct}%)", samples.map { it.cpuC2Pct.toFloat() }, Color(0xFFF97316)))
        }
    }
    charts.add(
        SessionChartModel(
            key = "chart_cpu_pct",
            title = "CPU Usage (%)",
            subtitle = cpuPctSummary,
            series = cpuPctSeries,
            leftRange = 0f to 100f,
            rightRange = null
        )
    )

    val peakC0 = s.maxC0Mhz
    val peakC1 = s.maxC1Mhz
    val peakC2 = s.maxC2Mhz
    val avgC0Mhz = samples.map { it.cpuC0Mhz }.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
    val avgC1Mhz = samples.map { it.cpuC1Mhz }.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
    val avgC2Mhz = samples.map { it.cpuC2Mhz }.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
    val peakCpu = maxOf(peakC0, peakC1, peakC2)
    val cpuCap = if (s.maxCpuMhz > 0) {
        maxOf(s.maxCpuMhz, peakCpu).toFloat()
    } else {
        maxOf(1000f, kotlin.math.ceil(peakCpu / 200f) * 200f)
    }
    val cpuCapTag = if (s.maxCpuMhz > 0) " · CAP ${s.maxCpuMhz} MHz" else ""
    val peaksSummary = if (hasC2) {
        "PEAK C0 $peakC0 · C1 $peakC1 · C2 $peakC2 MHz$cpuCapTag\n" +
            "AVG  C0 $avgC0Mhz · C1 $avgC1Mhz · C2 $avgC2Mhz MHz"
    } else {
        "PEAK C0 $peakC0 · C1 $peakC1 MHz$cpuCapTag\n" +
            "AVG  C0 $avgC0Mhz · C1 $avgC1Mhz MHz"
    }
    val mhzSeries = buildList {
        add(ChartSeries("C0 (${peakC0}MHz)", samples.map { it.cpuC0Mhz.toFloat() }, Color(0xFFA855F7)))
        add(ChartSeries("C1 (${peakC1}MHz)", samples.map { it.cpuC1Mhz.toFloat() }, Color(0xFF22D3EE)))
        if (hasC2) {
            add(ChartSeries("C2 (${peakC2}MHz)", samples.map { it.cpuC2Mhz.toFloat() }, Color(0xFFF97316)))
        }
    }
    charts.add(
        SessionChartModel(
            key = "chart_cpu_mhz",
            title = "CPU Frequency (MHz)",
            subtitle = peaksSummary,
            series = mhzSeries,
            leftRange = 0f to cpuCap,
            rightRange = null
        )
    )

    val gFreqs = samples.map { it.gpuMhz }
    val gPcts = samples.map { it.gpuPct }
    val peakGpu = gFreqs.maxOrNull() ?: 0
    val avgGpu = gFreqs.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
    val peakLoad = gPcts.maxOrNull() ?: 0
    val avgLoad = if (gPcts.isEmpty()) 0 else gPcts.average().toInt()
    val gpuCap = if (s.maxGpuMhz > 0) {
        maxOf(s.maxGpuMhz, peakGpu).toFloat()
    } else {
        maxOf(500f, kotlin.math.ceil(peakGpu / 100f) * 100f)
    }
    val gpuCapTag = if (s.maxGpuMhz > 0) " (CAP ${s.maxGpuMhz})" else ""
    charts.add(
        SessionChartModel(
            key = "chart_gpu",
            title = "GPU Frequency (MHz) & Usage (%)",
            subtitle = "Freq MAX $peakGpu / AVG $avgGpu MHz$gpuCapTag\nLoad PEAK $peakLoad% / AVG $avgLoad%",
            series = listOf(
                ChartSeries("GPU Freq", gFreqs.map { it.toFloat() }, Color(0xFF93C5FD)),
                ChartSeries("GPU Load", gPcts.map { it.toFloat() }, Color(0xFF2563EB), useRightAxis = true)
            ),
            leftRange = 0f to gpuCap,
            rightRange = 0f to 100f
        )
    )

    val dFreqs = samples.map { it.ddrMhz }
    val peakDdr = dFreqs.maxOrNull() ?: 0
    val avgDdr = dFreqs.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
    val ddrCap = if (s.maxDdrMhz > 0) {
        maxOf(s.maxDdrMhz, peakDdr).toFloat()
    } else {
        maxOf(1600f, kotlin.math.ceil(peakDdr / 400f) * 400f)
    }
    charts.add(
        SessionChartModel(
            key = "chart_ddr",
            title = "DDR (MHz)",
            subtitle = "MAX $peakDdr MHz · AVG $avgDdr MHz",
            series = listOf(ChartSeries("DDR Freq", dFreqs.map { it.toFloat() }, Color(0xFF7DD3FC))),
            leftRange = 0f to ddrCap,
            rightRange = null,
            heightDp = 150
        )
    )

    val absP = samples.map { abs(it.powerW) }
    val maxP = absP.maxOrNull() ?: 0f
    val minP = absP.minOrNull() ?: 0f
    val avgP = if (absP.isEmpty()) 0f else absP.average().toFloat()
    val startBat = samples.first().batteryPct
    val endBat = samples.last().batteryPct
    val avgBat = samples.map { it.batteryPct }.average().toInt()
    charts.add(
        SessionChartModel(
            key = "chart_pwr",
            title = "Power (W) & Capacity (%)",
            subtitle = String.format(Locale.US, "Power MAX %.2fW · MIN %.2fW · AVG %.2fW\nBattery %d%% → %d%% (AVG %d%%)", maxP, minP, avgP, startBat, endBat, avgBat),
            series = listOf(
                ChartSeries("Power (W)", absP, Color(0xFF93C5FD)),
                ChartSeries("Battery %", samples.map { it.batteryPct.toFloat() }, Color(0xFF2563EB), useRightAxis = true)
            ),
            leftRange = 0f to maxOf(10f, maxP + 2f),
            rightRange = 0f to 100f
        )
    )

    val ct = samples.map { it.cpuTempC }
    val maxCt = ct.maxOrNull() ?: 0f
    val minCt = ct.minOrNull() ?: 0f
    val avgCt = if (ct.isEmpty()) 0f else ct.average().toFloat()
    charts.add(
        SessionChartModel(
            key = "chart_ctemp",
            title = "CPU Temperature (°C)",
            subtitle = String.format(Locale.US, "MAX %.1f°C · MIN %.1f°C · AVG %.1f°C", maxCt, minCt, avgCt),
            series = listOf(ChartSeries("CPU Temp", ct, Color(0xFF7DD3FC))),
            leftRange = 0f to maxOf(100f, maxCt + 10f),
            rightRange = null,
            heightDp = 155
        )
    )

    return SessionDetailPrepared(
        session = s,
        kpis = kpis,
        charts = charts,
        hasThreads = samples.any { it.threads.isNotEmpty() }
    )
}

@Composable
fun SessionDetailScreen(path: String, onBack: () -> Unit, onOpenThreadStats: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = PerfCatApp.instance.recorder
    var reloadKey by remember { mutableIntStateOf(0) }
    var prepared by remember { mutableStateOf<SessionDetailPrepared?>(null) }
    var showNoteDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var interactiveScrub by remember { mutableStateOf(false) }
    var activeScrubChartKey by remember { mutableStateOf<String?>(null) }
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }

    LaunchedEffect(path, reloadKey) {
        val loaded = withContext(Dispatchers.IO) { recorder.loadSession(path) }
        prepared = if (loaded != null) {
            withContext(Dispatchers.Default) { prepareSessionDetailData(loaded) }
        } else null
    }

    val prep = prepared
    val s = prep?.session
    if (showNoteDialog && s != null) {
        MiuixTextInputDialog(title = "Session Note", initialValue = s.note, hint = "Add game graphics / cooler notes...", onDismiss = { showNoteDialog = false }) { nv ->
            scope.launch(Dispatchers.IO) {
                recorder.updateNote(s.filePath, nv)
                withContext(Dispatchers.Main) { reloadKey++ }
            }
        }
    }

    if (showExportDialog && s != null) {
        val exportOptions = listOf(
            "Full Benchmark Log (Image)",
            "Quick FPS Summary (Image)",
            "Summary Data (CSV)",
            "Full Detailed Data (CSV)",
            "Full Detailed Data (JSON)",
            "Open Web CSV Analyzer"
        )
        MiuixChoiceDialog(
            title = "Export Performance Data",
            options = exportOptions,
            onDismiss = { showExportDialog = false }
        ) { idx ->
            showExportDialog = false
            if (idx == 5) {
                openExternalUrl(context, PERFCAT_WEB_ANALYZER_URL)
                return@MiuixChoiceDialog
            }
            scope.launch(Dispatchers.IO) {
                val result = runCatching {
                    val images = ReportImageExporter(context)
                    when (idx) {
                        0 -> images.exportFullReport(s).let { Triple(it, "image/png", images.lastExportPublicPath) }
                        1 -> images.exportQuickSummary(s).let { Triple(it, "image/png", images.lastExportPublicPath) }
                        2 -> recorder.exportSummaryCsv(s).let { Triple(it, "text/csv", recorder.lastExportPublicPath) }
                        3 -> recorder.exportDetailedCsv(s).let { Triple(it, "text/csv", recorder.lastExportPublicPath) }
                        else -> recorder.exportDetailedJson(s).let { Triple(it, "application/json", recorder.lastExportPublicPath) }
                    }
                }
                withContext(Dispatchers.Main) {
                    val (file, mime, savedWhere) = result.getOrNull() ?: run {
                        Toast.makeText(context, "Export failed: ${result.exceptionOrNull()?.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
                        return@withContext
                    }
                    val where = savedWhere.ifBlank { file.absolutePath }
                    Toast.makeText(context, "Exported: $where", Toast.LENGTH_LONG).show()
                    try {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "PerfCat ${s.appLabel} Report")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Share Performance Data"))
                    } catch (_: Throwable) {
                        // Sharing is optional; the file is already saved
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = s?.appLabel ?: "Session Report",
            onBack = onBack,
            trailing = {
                if (s != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PillButton(
                            text = if (interactiveScrub) "Scrub ON" else "Scrub",
                            active = interactiveScrub,
                            accentColor = Color(0xFF0A84FF)
                        ) {
                            val next = !interactiveScrub
                            interactiveScrub = next
                            if (!next) {
                                activeScrubChartKey = null
                                scrubFraction = null
                            }
                        }
                        PillButton(text = "Export") { showExportDialog = true }
                        PillButton(text = "Del", accentColor = Color(0xFFEF4444)) {
                            scope.launch(Dispatchers.IO) {
                                recorder.deleteSession(s.filePath)
                                withContext(Dispatchers.Main) { onBack() }
                            }
                        }
                    }
                }
            }
        )

        if (s == null || prep == null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text("Loading session...", fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            return
        }

        val dur = s.durationMs

        // Pinned Single-Chart Scrub Inspector Bar (focuses ONLY the touched chart at a time)
        if (interactiveScrub && s.samples.isNotEmpty()) {
            val focusedChart = prep.charts.firstOrNull { it.key == activeScrubChartKey }
            val activeFrac = scrubFraction?.coerceIn(0f, 1f)
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                if (focusedChart == null || activeFrac == null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = "Scrub Mode ON · Tap or drag horizontally on any single chart to inspect",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF38BDF8)
                        )
                    }
                } else {
                    val maxIdx = s.samples.lastIndex
                    val curIdx = ((activeFrac * maxIdx) + 0.5f).toInt().coerceIn(0, maxIdx)
                    val pt = s.samples[curIdx]
                    val tSec = ((dur / 1000f) * activeFrac + 0.5f).toInt()
                    val tStr = if (tSec >= 60) "${tSec / 60}m${tSec % 60}s" else "${tSec}s"
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "${focusedChart.title.substringBefore(" (")} @ $tStr (#${curIdx + 1}/${s.samples.size})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF38BDF8),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                                        .clickable {
                                            val prev = (curIdx - 1).coerceAtLeast(0)
                                            scrubFraction = if (maxIdx > 0) prev.toFloat() / maxIdx.toFloat() else 0f
                                        }
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                ) { Text("‹", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface) }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                                        .clickable {
                                            val next = (curIdx + 1).coerceAtMost(maxIdx)
                                            scrubFraction = if (maxIdx > 0) next.toFloat() / maxIdx.toFloat() else 0f
                                        }
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                ) { Text("›", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface) }
                            }
                        }
                        val cpuClocks = if (s.hasCluster2 || s.maxC2Mhz > 0) {
                            "C0 ${pt.cpuC0Pct}%/${pt.cpuC0Mhz} · C1 ${pt.cpuC1Pct}%/${pt.cpuC1Mhz} · C2 ${pt.cpuC2Pct}%/${pt.cpuC2Mhz}"
                        } else {
                            "C0 ${pt.cpuC0Pct}%/${pt.cpuC0Mhz} · C1 ${pt.cpuC1Pct}%/${pt.cpuC1Mhz}"
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "FPS %.1f · FT %.1fms · GPU %dMHz/%d%% · DDR %d",
                                pt.fps, pt.maxFrameTimeMs, pt.gpuMhz, pt.gpuPct, pt.ddrMhz
                            ),
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.2fW · Bat %.1f°C · CPU %.1f°C · %s",
                                abs(pt.powerW), pt.batTempC, pt.cpuTempC, cpuClocks
                            ),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "meta") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                            SessionAppIcon(packageName = s.packageName, contentDesc = s.appLabel, boxSize = 36.dp)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = s.appLabel, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(text = s.packageName, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            listOf("Platform" to s.platform, "Model" to s.model, "OS" to "SDK(${s.sdkInt})", "Samples" to "${s.samples.size}").forEach { (k, v) ->
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                    Text(text = k, fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(text = v, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        val durSec = s.durationMs / 1000L
                        val durLabel = if (durSec >= 60) "${durSec / 60}m ${durSec % 60}s" else "${durSec}s"
                        val apiDisplay = s.graphicsApi.ifBlank { "Unknown" }
                        val apiColor = when {
                            apiDisplay.equals("Vulkan", true) -> Color(0xFFF97316)
                            apiDisplay.equals("OpenGL", true) || apiDisplay.equals("OpenGL ES", true) -> Color(0xFF38BDF8)
                            else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        }
                        val vpDisplay = s.renderResolution.ifBlank { "N/A" }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                                .padding(vertical = 8.dp, horizontal = 6.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                Text(text = "Graphics API", fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(text = apiDisplay, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = apiColor, maxLines = 1)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1.25f)) {
                                Text(text = "Render Viewport", fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = vpDisplay,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (s.renderResolution.isNotBlank()) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(0.85f)) {
                                Text(text = "Duration", fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(text = durLabel, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1)
                            }
                        }
                    }
                }
            }

            item(key = "note") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.fillMaxWidth().clickable { showNoteDialog = true }.padding(14.dp)) {
                        Text(text = s.note.ifBlank { "Note not set, tap here to enter" }, fontSize = 13.sp, color = if (s.note.isBlank()) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface)
                    }
                }
            }

            item(key = "kpis") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(text = dateFmt.format(Date(s.startedAtMs)), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Spacer(modifier = Modifier.height(10.dp))
                        val kpis = prep.kpis
                        for (r in 0..2) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                for (k in 0..2) {
                                    val (top, big, bot) = kpis[r * 3 + k]
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
                                        Text(text = top, fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                        Text(text = big, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                                        Text(text = bot, fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (prep.charts.isNotEmpty()) {
                items(prep.charts, key = { it.key }) { ch ->
                    val isFocusedChart = interactiveScrub && activeScrubChartKey == ch.key
                    ChartCard(
                        title = ch.title,
                        legend = ch.subtitle,
                        series = ch.series,
                        leftRange = ch.leftRange,
                        rightRange = ch.rightRange,
                        durationMs = dur,
                        height = ch.heightDp.dp,
                        interactive = interactiveScrub,
                        scrubFraction = if (isFocusedChart) scrubFraction else null,
                        onScrubFraction = if (interactiveScrub) { f ->
                            activeScrubChartKey = ch.key
                            scrubFraction = f
                        } else null
                    )
                }
                item(key = "thread_stats_entry") {
                    val hasThreads = prep.hasThreads
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenThreadStats() }
                                .padding(horizontal = 14.dp, vertical = 13.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(Color(0xFF56C2FF))
                            ) {
                                PerfCatIcon(PcIcon.THREAD, Color.White, size = 21.dp)
                            }
                            Spacer(modifier = Modifier.width(13.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Thread statistics",
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (hasThreads) "View thread load statistics" else "View thread load statistics (none captured)",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                            Text(
                                text = "›",
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class ThreadSeriesAggregate(
    val tid: Int,
    val name: String,
    val avgPct: Float,
    val maxPct: Float,
    val timeline: List<Float>
)

@Composable
fun ThreadStatsScreen(path: String, onBack: () -> Unit) {
    val recorder = PerfCatApp.instance.recorder
    var session by remember { mutableStateOf<RecordedSession?>(null) }
    var threadAggregates by remember { mutableStateOf<List<ThreadSeriesAggregate>>(emptyList()) }

    LaunchedEffect(path) {
        val loaded = withContext(Dispatchers.IO) { recorder.loadSession(path) }
        val aggs = if (loaded != null && loaded.samples.isNotEmpty()) {
            withContext(Dispatchers.Default) {
                val samples = loaded.samples
                val n = samples.size
                val map = LinkedHashMap<Int, Pair<String, FloatArray>>(32)
                samples.forEachIndexed { idx, sample ->
                    for (th in sample.threads) {
                        val existing = map[th.tid]
                        if (existing == null) {
                            val arr = FloatArray(n)
                            arr[idx] = th.cpuPercent.coerceIn(0f, 100f)
                            map[th.tid] = th.name to arr
                        } else {
                            val label = if (th.name.isNotBlank()) th.name else existing.first
                            existing.second[idx] = th.cpuPercent.coerceIn(0f, 100f)
                            if (label != existing.first) map[th.tid] = label to existing.second
                        }
                    }
                }
                map.entries.map { (tid, pair) ->
                    val (name, arr) = pair
                    var sum = 0f
                    var mx = 0f
                    for (v in arr) {
                        sum += v
                        if (v > mx) mx = v
                    }
                    val avg = if (n > 0) sum / n else 0f
                    ThreadSeriesAggregate(tid, name, avg, mx, arr.toList())
                }.sortedWith(compareByDescending<ThreadSeriesAggregate> { it.avgPct }.thenByDescending { it.maxPct })
            }
        } else {
            emptyList()
        }
        threadAggregates = aggs
        session = loaded
    }

    val s = session

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(title = s?.appLabel ?: "Thread Statistics", onBack = onBack)
        if (s == null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text("Loading thread statistics...", fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            return
        }
        if (threadAggregates.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(text = "No thread statistics in this session", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                        Text(text = "Sessions recorded with PerfCat v7.2.0+ in Root, Shizuku, or ADB mode automatically capture per-thread CPU loads.", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            return
        }

        val dur = s.durationMs
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(threadAggregates, key = { it.tid }) { th ->
                val lineColor = when {
                    th.avgPct >= 50f || th.maxPct >= 75f -> Color(0xFFFF5722)
                    th.avgPct >= 15f || th.maxPct >= 30f -> Color(0xFF22C55E)
                    else -> Color(0xFF22D3EE)
                }
                val yTop = when {
                    th.maxPct > 55f -> 100f
                    th.maxPct > 25f -> 60f
                    th.maxPct > 10f -> 30f
                    else -> 15f
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = th.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${th.tid}",
                                fontSize = 12.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = String.format(Locale.US, "AVG:%.1f%%  MAX:%.1f%%", th.avgPct, th.maxPct),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        ThreadSparklineChart(
                            values = th.timeline,
                            lineColor = lineColor,
                            yMax = yTop,
                            totalDurationMs = dur,
                            modifier = Modifier.fillMaxWidth().height(64.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChartCard(
    title: String,
    legend: String,
    series: List<ChartSeries>,
    leftRange: Pair<Float, Float>,
    rightRange: Pair<Float, Float>? = null,
    durationMs: Long,
    height: Dp = 170.dp,
    interactive: Boolean = false,
    scrubFraction: Float? = null,
    onScrubFraction: ((Float) -> Unit)? = null
) {
    var highlightedIdx by remember(title, series.size) { mutableStateOf<Int?>(null) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = title,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (highlightedIdx != null) {
                    Text(
                        text = "Reset",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { highlightedIdx = null }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            if (scrubFraction != null) {
                val sf = scrubFraction.coerceIn(0f, 1f)
                val sec = ((durationMs / 1000f) * sf + 0.5f).toInt()
                val tStr = if (sec >= 60) "${sec / 60}m${sec % 60}s" else "${sec}s"
                val valsText = series.mapIndexedNotNull { sIdx, sr ->
                    if (highlightedIdx != null && sIdx != highlightedIdx) return@mapIndexedNotNull null
                    if (sr.values.isEmpty()) return@mapIndexedNotNull null
                    val idx = if (sr.asBars) {
                        (sf * sr.values.size).toInt().coerceIn(0, sr.values.lastIndex)
                    } else {
                        ((sf * (sr.values.size - 1)) + 0.5f).toInt().coerceIn(0, sr.values.lastIndex)
                    }
                    val v = sr.values[idx]
                    val shortName = sr.name.substringBefore(" (")
                    val fmtV = if (abs(v) >= 100f || v % 1f == 0f) v.toInt().toString() else String.format(Locale.US, "%.1f", v)
                    "$shortName: $fmtV"
                }.joinToString(" · ")
                if (valsText.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "@ $tStr · $valsText",
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF38BDF8),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            TelemetryChart(
                series = series,
                leftRange = leftRange,
                rightRange = rightRange,
                totalDurationMs = durationMs,
                highlightedIndex = highlightedIdx,
                interactive = interactive,
                scrubFraction = scrubFraction,
                onScrubFraction = onScrubFraction,
                modifier = Modifier.fillMaxWidth().height(height)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            ) {
                series.forEachIndexed { idx, s ->
                    val isSel = highlightedIdx == idx
                    val isDim = highlightedIdx != null && !isSel
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .alpha(if (isDim) 0.36f else 1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isSel) s.color.copy(alpha = 0.22f)
                                else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                            )
                            .border(
                                width = if (isSel) 1.dp else 0.5.dp,
                                color = if (isSel) s.color.copy(alpha = 0.85f)
                                else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { highlightedIdx = if (isSel) null else idx }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(s.color)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = s.name,
                            fontSize = 11.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSel) MiuixTheme.colorScheme.onSurface
                            else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                        )
                    }
                }
            }
            if (legend.isNotBlank()) {
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = legend,
                    fontSize = 10.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

private object AppIconLru {
    val labels = HashMap<String, String>(128)
    val icons = LruCache<String, ImageBitmap>(36)
    fun clear() { icons.evictAll() }
}

private data class ProcLiveSlice(val privilegeMode: PrivilegeMode, val topProcesses: List<ProcessStat>)

@Composable
fun ProcessManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    val initT = remember { repo.telemetry.value }
    val snap by remember {
        repo.telemetry.map { ProcLiveSlice(it.privilegeMode, it.topProcesses) }.distinctUntilChanged()
    }.collectAsState(initial = ProcLiveSlice(initT.privilegeMode, initT.topProcesses))

    DisposableEffect(Unit) {
        val prev = repo.includeProcesses
        repo.includeProcesses = true
        onDispose {
            repo.includeProcesses = prev
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableIntStateOf(0) }
    var filterMode by remember { mutableIntStateOf(0) }
    var showSortDialog by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var selectedProc by remember { mutableStateOf<ProcessStat?>(null) }

    val sortLabels = listOf("By CPU", "By RES", "By PID", "No Sort")
    val filterLabels = listOf("Apps", "Others", "All")

    if (showSortDialog) MiuixChoiceDialog("Sort Processes", sortLabels, sortMode, { showSortDialog = false }) { sortMode = it }
    if (showFilterDialog) MiuixChoiceDialog("Filter Processes", filterLabels, filterMode, { showFilterDialog = false }) { filterMode = it }

    val isRootForProc = snap.privilegeMode == PrivilegeMode.ROOT
    selectedProc?.let { p ->
        val label = AppIconLru.labels[p.cmdline] ?: p.name
        ProcessInspectorDialog(
            proc = p,
            appLabel = label,
            isRoot = isRootForProc,
            onDismiss = { selectedProc = null }
        )
    }

    val rawProcs = snap.topProcesses
    var displayed by remember { mutableStateOf<List<ProcessStat>>(emptyList()) }
    LaunchedEffect(rawProcs, searchQuery, sortMode, filterMode) {
        displayed = withContext(Dispatchers.Default) {
            val q = searchQuery.trim().lowercase()
            val filtered = rawProcs.filter { p ->
                val catOk = when (filterMode) { 0 -> p.isApp; 1 -> !p.isApp; else -> true }
                if (!catOk) return@filter false
                if (q.isEmpty()) return@filter true
                val lbl = AppIconLru.labels[p.cmdline].orEmpty().lowercase()
                lbl.contains(q) || p.name.lowercase().contains(q) || p.cmdline.lowercase().contains(q) || p.pid.toString().contains(q)
            }
            when (sortMode) {
                0 -> filtered.sortedWith(compareByDescending<ProcessStat> { it.cpuPercent }.thenByDescending { it.rssMb })
                1 -> filtered.sortedByDescending { it.rssMb }
                2 -> filtered.sortedBy { it.pid }
                else -> filtered
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(title = "ProcessManager", onBack = onBack)
        if (snap.privilegeMode == PrivilegeMode.BASIC) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = "Requires Shizuku or Root", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEAB308))
                        Text(text = "Android blocks reading other apps' /proc/<pid> process statistics without Shizuku (ADB shell) or Root access.", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            return@Column
        }

        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
                PerfCatIcon(PcIcon.SEARCH, MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 15.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) Text(text = "Search process name", fontSize = 13.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Box(modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)).clickable { showSortDialog = true }.padding(horizontal = 9.dp, vertical = 6.dp)) {
                    Text(text = "${sortLabels[sortMode]} ▾", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurface)
                }
                Spacer(modifier = Modifier.width(6.dp))
                Box(modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)).clickable { showFilterDialog = true }.padding(horizontal = 9.dp, vertical = 6.dp)) {
                    Text(text = "${filterLabels[filterMode]} ▾", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurface)
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Card(modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp, vertical = 4.dp)) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Box(modifier = Modifier.width(44.dp)) { PerfCatIcon(PcIcon.PROCESS, MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 14.dp) }
                    Text(text = "PID", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1.2f))
                    Text(text = "RES", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
                    Text(text = "CPU", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }

                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(displayed, key = { it.pid }) { p ->
                        ProcessRowItem(p = p, onClick = { selectedProc = p })
                    }
                }
            }
        }
    }
}

@Composable
private fun ProcessRowItem(p: ProcessStat, onClick: () -> Unit) {
    val context = LocalContext.current
    val meta by produceState<Pair<String, ImageBitmap?>>(
        initialValue = (AppIconLru.labels[p.cmdline] ?: p.name) to AppIconLru.icons.get(p.cmdline),
        key1 = p.cmdline
    ) {
        if (!p.isApp || p.cmdline.isBlank()) return@produceState
        val cachedIcon = AppIconLru.icons.get(p.cmdline)
        val cachedLabel = AppIconLru.labels[p.cmdline]
        if (cachedIcon != null && cachedLabel != null) {
            value = cachedLabel to cachedIcon
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            try {
                val pm = context.packageManager
                val ai = pm.getApplicationInfo(p.cmdline, 0)
                val lbl = cachedLabel ?: pm.getApplicationLabel(ai).toString().also { AppIconLru.labels[p.cmdline] = it }
                val bmp = cachedIcon ?: pm.getApplicationIcon(ai).toBitmap(48, 48).asImageBitmap().also { AppIconLru.icons.put(p.cmdline, it) }
                lbl to bmp
            } catch (_: Exception) {
                p.name to null
            }
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
        ) {
            if (meta.second != null) {
                Image(bitmap = meta.second!!, contentDescription = meta.first, modifier = Modifier.size(32.dp))
            } else {
                PerfCatIcon(if (p.isApp) PcIcon.ANDROID else PcIcon.CHIP, Color(0xFF38BDF8), size = 18.dp)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = meta.first, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text = p.cmdline.ifBlank { p.name }, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(text = "${p.pid}", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f), modifier = Modifier.weight(1.2f))
                Text(text = "${p.rssMb}MB", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f), modifier = Modifier.weight(1f))
                Text(
                    text = String.format("%.1f%%", p.cpuPercent),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (p.cpuPercent >= 1f) loadLevelColor(p.cpuPercent.toInt().coerceIn(0, 100)) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

private data class UserAppRow(val label: String, val pkg: String, val enabled: Boolean)

@Composable
fun AppToolsScreen(
    onBack: () -> Unit,
    onOpenDpi: () -> Unit = {},
    onOpenDex2Oat: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = PerfCatApp.instance.repository
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    var reloadKey by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<UserAppRow>>(emptyList()) }

    LaunchedEffect(reloadKey) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.getInstalledApplications(0)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && it.packageName != context.packageName }
                .map { UserAppRow(pm.getApplicationLabel(it).toString(), it.packageName, it.enabled) }
                .sortedBy { it.label.lowercase() }
        }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(title = "Refresh & App Freezer", onBack = onBack)
        if (privMode == PrivilegeMode.BASIC) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = "Requires Shizuku or Root", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEAB308))
                        Text(text = "Global refresh rate overrides (settings put) and freezing apps (pm disable-user) require Shizuku or Root privileges.", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            return@Column
        }
        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            item(key = "refresh") {
                SmallTitle(text = "Global Refresh Rate")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(text = "Updates peak/min/user_refresh_rate and miui_refresh_rate", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(0 to "Auto", 60 to "60 Hz", 90 to "90 Hz", 120 to "120 Hz").forEach { (hz, lbl) ->
                                PillButton(text = lbl, modifier = Modifier.weight(1f)) {
                                    scope.launch(Dispatchers.IO) {
                                        MtkHardware.setRefreshRate(hz)
                                        withContext(Dispatchers.Main) { Toast.makeText(context, "Refresh rate: $lbl", Toast.LENGTH_SHORT).show() }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item(key = "app_tools_extra") {
                SmallTitle(text = "Display Scale & AOT Optimization")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow(
                        title = "DPI & Resolution Adjustment",
                        value = "Open",
                        summary = "HD / FHD / 2K / 4K templates, custom DPI & 15s auto-revert",
                        onClick = onOpenDpi
                    )
                    MiuixValueRow(
                        title = "Force DEX2OAT Compile",
                        value = "Open",
                        summary = "speed-profile / speed / everything / reset / compact",
                        valueColor = Color(0xFF22C55E),
                        onClick = onOpenDex2Oat
                    )
                }
            }
            item(key = "freezer_hdr") { SmallTitle(text = "User Apps (Tap to Freeze / Unfreeze)") }
            items(apps, key = { it.pkg }) { appRow ->
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable {
                            scope.launch(Dispatchers.IO) {
                                val cmd = if (appRow.enabled) "pm disable-user --user 0 '${appRow.pkg}'" else "pm enable '${appRow.pkg}'"
                                RootShell.exec(cmd)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, if (appRow.enabled) "Froze ${appRow.label}" else "Unfroze ${appRow.label}", Toast.LENGTH_SHORT).show()
                                    reloadKey++
                                }
                            }
                        }.padding(horizontal = 14.dp, vertical = 11.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = appRow.label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
                            Text(text = appRow.pkg, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        Text(text = if (appRow.enabled) "Active" else "FROZEN", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (appRow.enabled) Color(0xFF22C55E) else Color(0xFF60A5FA))
                    }
                }
            }
        }
    }
}

private object SettingsProbeCache {
    @Volatile var lastText: String? = null
    @Volatile var lastMode: String = ""
}

private data class SettingsLiveSlice(val privilegeMode: PrivilegeMode, val socName: String)

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenAdbSetup: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    val daemon by PerfCatDaemonService.status.collectAsState()
    val initT = remember { repo.telemetry.value }
    val live by remember {
        repo.telemetry.map { SettingsLiveSlice(it.privilegeMode, it.socName) }.distinctUntilChanged()
    }.collectAsState(initial = SettingsLiveSlice(initT.privilegeMode, initT.socName))
    val shizuku by ShizukuBridge.state.collectAsState()
    val chipProfile by ChipDatabase.profile.collectAsState()
    var onlineChipDb by remember { mutableStateOf(prefs.onlineChipDbEnabled) }
    var showChipEditor by remember { mutableStateOf(false) }

    val pickChipImgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            ChipDatabase.saveCustomChipImage(context, uri) { _, msg ->
                scope.launch(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    var prefMode by remember { mutableStateOf(prefs.preferredMode) }
    var showModeDialog by remember { mutableStateOf(false) }
    var daemonOn by remember(daemon.running) { mutableStateOf(prefs.daemonEnabled) }
    var batOptIgnored by remember { mutableStateOf(true) }
    var precision by remember { mutableStateOf(prefs.precisionMonitor) }
    var keepOn by remember { mutableStateOf(prefs.keepMonitorOn) }
    var frametimePill by remember { mutableStateOf(prefs.showFrametimeOnRecord) }
    var forceTimeStats by remember { mutableStateOf(prefs.forceFpsTimeStats) }
    var bootApply by remember { mutableStateOf(prefs.applyOnBoot) }
    var bugPillOn by remember { mutableStateOf(prefs.overlayBugPill) }
    var bugApiOn by remember { mutableStateOf(prefs.bugRecordApi) }
    var bugFpsOn by remember { mutableStateOf(prefs.bugRecordFps) }
    var bugLogsCount by remember { mutableIntStateOf(0) }
    var latestBugLogBadge by remember { mutableStateOf("") }
    val bugRecState by com.perfcat.app.root.BugRecorder.state.collectAsState()
    var uiRendererPref by remember { mutableStateOf(prefs.uiRendererBackend) }
    var uiRendererAuto by remember { mutableStateOf(prefs.uiRendererAutoApply) }
    var uiRendererStatus by remember { mutableStateOf(UiRendererController.cachedStatus ?: UiRendererStatus()) }
    var uiRendererBusy by remember { mutableStateOf(false) }
    var autoUpdateOn by remember { mutableStateOf(prefs.autoCheckUpdates) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var manualUpdateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var probeText by remember { mutableStateOf(SettingsProbeCache.lastText ?: "Running live hardware probe...") }

    LaunchedEffect(bugRecState.lastSavedPath, bugRecState.lastCompletedAtMs) {
        val (cnt, badge) = withContext(Dispatchers.IO) {
            val logs = com.perfcat.app.data.PerfCatStorage.listBugLogs(context)
            val topBadge = logs.firstOrNull()?.let { com.perfcat.app.root.BugRecorder.verifyLogBadge(it) }.orEmpty()
            logs.size to topBadge
        }
        bugLogsCount = cnt
        latestBugLogBadge = badge
    }

    LaunchedEffect(prefMode, shizuku.serviceBound) {
        batOptIgnored = withContext(Dispatchers.IO) {
            BatteryOptHelper.isIgnoringBatteryOptimizations(context)
        }
        bugLogsCount = withContext(Dispatchers.IO) {
            com.perfcat.app.data.PerfCatStorage.listBugLogs(context).size
        }
        uiRendererStatus = withContext(Dispatchers.IO) {
            UiRendererController.detectActivePipeline(context.packageName)
        }
        val cacheKey = "$prefMode:${shizuku.serviceBound}:${live.privilegeMode}"
        if (SettingsProbeCache.lastText == null || SettingsProbeCache.lastMode != cacheKey) {
            val res = withContext(Dispatchers.IO) {
                MtkHardware.runDiagnosticProbe().ifBlank { "No Root or Shizuku connection active." }
            }
            SettingsProbeCache.lastText = res
            SettingsProbeCache.lastMode = cacheKey
            probeText = res
        }
    }

    manualUpdateInfo?.let { upd ->
        UpdatePromptDialog(
            info = upd,
            onDismiss = { manualUpdateInfo = null }
        )
    }

    if (showModeDialog) {
        val modeKeys = listOf("auto", "basic", "adb", "shizuku", "root")
        val modeLabels = listOf(
            "Auto (Root → Shizuku → ADB → Basic)",
            "Basic Mode (No Root / No Shizuku)",
            "ADB / Wireless ADB Mode (Non-Root · No Shizuku)",
            "Shizuku Mode (Non-Root · Full FPS & Tools)",
            "Root Mode (Full Hardware Control)"
        )
        MiuixChoiceDialog(
            title = "Privilege Mode",
            options = modeLabels,
            selectedIndex = modeKeys.indexOf(prefMode).coerceAtLeast(0),
            onDismiss = { showModeDialog = false }
        ) { idx ->
            val next = modeKeys[idx]
            prefMode = next
            prefs.preferredMode = next
            scope.launch(Dispatchers.IO) {
                if (next == "shizuku") {
                    ShizukuBridge.refreshState()
                    if (ShizukuBridge.isBinderAlive() && !ShizukuBridge.isPermissionGranted()) {
                        withContext(Dispatchers.Main) { ShizukuBridge.requestPermission() }
                    } else {
                        ShizukuBridge.bindIfNeeded()
                    }
                }
                RootShell.invalidatePrivilegeCache()
                val active = RootShell.activeMode()
                PerfCatApp.instance.repository.triggerImmediateRefresh()
                withContext(Dispatchers.Main) {
                    PerfCatDaemonService.sync(context)
                    Toast.makeText(context, "Switched mode -> $active", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    if (showChipEditor) {
        ChipGraphicEditorDialog(
            profile = chipProfile,
            rawSocName = live.socName,
            onDismiss = { showChipEditor = false },
            onPickGallery = { pickChipImgLauncher.launch("image/*") },
            onRestoreAutoGraphic = {
                ChipDatabase.clearCustomChipImage(context)
                if (prefs.onlineChipDbEnabled) ChipDatabase.ensureResolved(context, live.socName, forceRefresh = true)
                Toast.makeText(context, "Restored auto chipset graphic", Toast.LENGTH_SHORT).show()
            },
            onUpdateFraming = { autoCrop, zoom, offX, offY, customName ->
                prefs.chipAutoCrop = autoCrop
                prefs.chipImageZoom = zoom
                prefs.chipImageOffsetX = offX
                prefs.chipImageOffsetY = offY
                prefs.chipCustomName = customName
                ChipDatabase.reloadFramingAndCustom(context)
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(title = "Settings & Probe", onBack = onBack)
        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            item(key = "privilege_mode_card") {
                SmallTitle(text = "Access Mode & Shizuku (Non-Root)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    val modeDisplay = when (prefMode) {
                        "basic" -> "Basic"
                        "adb" -> "ADB"
                        "shizuku" -> "Shizuku"
                        "root" -> "Root"
                        else -> "Auto (${live.privilegeMode})"
                    }
                    MiuixValueRow(
                        title = "Privilege Mode",
                        value = modeDisplay,
                        summary = when {
                            live.privilegeMode == PrivilegeMode.BASIC -> "Basic Mode: No root/Shizuku needed · Live RAM, Battery, CPU clocks & Choreographer FPS"
                            live.privilegeMode == PrivilegeMode.SHIZUKU -> "Shizuku active: Real-time SurfaceFlinger FPS, Overlays & App Tools; Root/Bypass disabled"
                            live.privilegeMode == PrivilegeMode.ADB -> "ADB Daemon active (UID 2000): Real-time SurfaceFlinger FPS, Overlays, Terminal & App Tools"
                            DeviceCaps.canUseDuchampFeatures() -> "Root + duchamp: All hardware & Bypass features unlocked"
                            else -> "Root active (${DeviceCaps.deviceCodename}): Generic tuning & tools unlocked"
                        }
                    ) { showModeDialog = true }

                    val shzLabel = when {
                        shizuku.serviceBound -> "Connected (uid ${shizuku.uid})"
                        shizuku.binderAlive && shizuku.permissionGranted -> "Authorized · Tap to bind"
                        shizuku.binderAlive -> "Tap to Grant"
                        else -> "Not Running"
                    }
                    MiuixValueRow(
                        title = "Shizuku Service",
                        value = shzLabel,
                        summary = "Non-root ADB Shell backend for FPS, Overlays, Process Mgr & Freezer",
                        valueColor = if (shizuku.serviceBound) Color(0xFF22C55E) else Color(0xFF38BDF8)
                    ) {
                        ShizukuBridge.refreshState()
                        if (!ShizukuBridge.isBinderAlive()) {
                            Toast.makeText(context, "Open Shizuku app and start service first", Toast.LENGTH_LONG).show()
                        } else if (!ShizukuBridge.isPermissionGranted()) {
                            ShizukuBridge.requestPermission()
                        } else {
                            ShizukuBridge.bindIfNeeded()
                            Toast.makeText(context, "Binding PerfCat Shizuku UserService...", Toast.LENGTH_SHORT).show()
                        }
                    }

                    MiuixValueRow(
                        title = "Start with USB / Wireless ADB",
                        value = if (live.privilegeMode == PrivilegeMode.ADB) "Active" else "Setup",
                        summary = "Launch & elevate PerfCat via USB ADB or Wireless Debugging without Shizuku",
                        valueColor = if (live.privilegeMode == PrivilegeMode.ADB) Color(0xFF22C55E) else Color(0xFF14B8A6),
                        onClick = onOpenAdbSetup
                    )

                    MiuixValueRow(
                        title = "Device Features",
                        value = if (DeviceCaps.canUseDuchampFeatures()) "Duchamp Unlocked" else DeviceCaps.deviceCodename,
                        summary = if (DeviceCaps.isDuchamp) "POCO X6 Pro (duchamp) detected — full suite unlocks in Root mode"
                        else "Universal multi-SoC mode (Qualcomm / Exynos / MediaTek fallbacks)",
                        valueColor = if (DeviceCaps.canUseDuchampFeatures()) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            }
            item(key = "daemon_settings_card") {
                SmallTitle(text = "Background Daemon & Battery Optimization")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixSwitchRow(
                        title = "Background Guardian Daemon",
                        summary = if (daemon.running) "Healthy · ${daemon.checkCount} checks · ${daemon.driftFixes} bypass fixes" else "Stopped · Enable to guard bypass in background",
                        checked = daemonOn
                    ) { v ->
                        daemonOn = v
                        prefs.daemonEnabled = v
                        PerfCatDaemonService.sync(context)
                    }
                    MiuixValueRow(
                        title = "Daemon Status",
                        value = if (daemon.running) "Running" else "Stopped",
                        summary = daemon.lastEvent,
                        valueColor = if (daemon.running && daemon.rootOk) Color(0xFF22C55E) else Color(0xFFEAB308)
                    ) {
                        if (prefs.daemonEnabled) {
                            PerfCatDaemonService.triggerCheck(context)
                            Toast.makeText(context, "Running daemon health check...", Toast.LENGTH_SHORT).show()
                        }
                    }
                    MiuixValueRow(
                        title = "Battery Optimization",
                        value = if (batOptIgnored) "Unrestricted" else "Disable Now",
                        summary = if (batOptIgnored) "Whitelisted from Doze & background kill" else "Required so Android keeps the daemon alive",
                        valueColor = if (batOptIgnored) Color(0xFF22C55E) else Color(0xFFEAB308)
                    ) {
                        BatteryOptHelper.requestIgnoreBatteryOptimizations(context)
                    }
                }
            }
            item(key = "chip_db_card") {
                SmallTitle(text = "Chip & Device Database (Opt-In)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp)
                    ) {
                        ChipBadgeArtwork(profile = chipProfile, size = 54.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = chipProfile.marketingName.ifBlank { live.socName },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${live.socName}${if (chipProfile.processNode.isNotBlank()) " · ${chipProfile.processNode}" else ""}",
                                fontSize = 11.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = chipProfile.deviceMarketingName.ifBlank { DeviceCaps.deviceCodename },
                                fontSize = 11.5.sp,
                                color = Color(0xFF38BDF8),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = chipProfile.statusText,
                                fontSize = 10.5.sp,
                                color = if (chipProfile.imageCached) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    MiuixSwitchRow(
                        title = "Online Chip DB & Images (Opt-In)",
                        summary = "Fetches marketing names & chip images (cached locally; zero traffic when OFF)",
                        checked = onlineChipDb
                    ) { wantOn ->
                        if (!wantOn) {
                            onlineChipDb = false
                            prefs.onlineChipDbEnabled = false
                            ChipDatabase.ensureResolved(context, live.socName, forceRefresh = true)
                        } else {
                            scope.launch(Dispatchers.IO) {
                                val chk = PerfCatAdbPorts.checkNetworkSocketAccess(context)
                                withContext(Dispatchers.Main) {
                                    if (chk.allowed) {
                                        onlineChipDb = true
                                        prefs.onlineChipDbEnabled = true
                                        ChipDatabase.ensureResolved(context, live.socName, forceRefresh = true)
                                        Toast.makeText(context, "Online Chip DB enabled — fetching chip image...", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "Network access blocked by ROM firewall — allow it in App Info", Toast.LENGTH_LONG).show()
                                        PerfCatAdbPorts.requestOrOpenNetworkSettings(context, openAppSettings = true)
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp, top = 2.dp)
                    ) {
                        PillButton(
                            text = "Crop & Customize Graphic",
                            active = true,
                            accentColor = Color(0xFF38BDF8),
                            modifier = Modifier.weight(1f)
                        ) { showChipEditor = true }
                        if (onlineChipDb) {
                            PillButton(
                                text = if (chipProfile.loading) "..." else "Refresh",
                                enabled = !chipProfile.loading,
                                modifier = Modifier.weight(0.65f)
                            ) {
                                ChipDatabase.ensureResolved(context, live.socName, forceRefresh = true)
                                Toast.makeText(context, "Fetching marketing name & chip graphic...", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    if (chipProfile.imageCached || chipProfile.onlineEnriched || chipProfile.usingCustomImage) {
                        Box(modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                            PillButton(text = "Clear Cached Chip Data & Reset", modifier = Modifier.fillMaxWidth()) {
                                ChipDatabase.clearCache(context)
                                Toast.makeText(context, "Cleared cached chip data & reset framing", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            item(key = "ui_renderer_card") {
                SmallTitle(text = "App UI Graphics Renderer")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    val hasPriv = live.privilegeMode != PrivilegeMode.BASIC
                    val pipeColor = if (uiRendererStatus.isVulkanActive) Color(0xFFFF6D40) else Color(0xFF38BDF8)
                    MiuixValueRow(
                        title = "Active Pipeline",
                        value = uiRendererStatus.activePipeline,
                        summary = if (hasPriv) {
                            "Scoped to PerfCat only (restores system debug.hwui.renderer after restart)"
                        } else {
                            "Default OpenGL ES — connect Shizuku, Wireless/USB ADB, or Root to switch to Vulkan"
                        },
                        valueColor = pipeColor
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        PillButton(
                            text = if (uiRendererBusy && uiRendererPref == UiRendererController.BACKEND_GLES) "Switching..." else "OpenGL ES (Default)",
                            active = uiRendererPref != UiRendererController.BACKEND_VULKAN,
                            accentColor = Color(0xFF38BDF8),
                            enabled = !uiRendererBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            uiRendererPref = UiRendererController.BACKEND_GLES
                            prefs.uiRendererBackend = UiRendererController.BACKEND_GLES
                            if (!hasPriv) {
                                Toast.makeText(context, "Saved default OpenGL ES (no privileged restart needed)", Toast.LENGTH_SHORT).show()
                            } else {
                                uiRendererBusy = true
                                scope.launch(Dispatchers.IO) {
                                    val (_, msg) = UiRendererController.applyForPerfCatAndRestart(
                                        UiRendererController.BACKEND_GLES,
                                        context.packageName
                                    )
                                    withContext(Dispatchers.Main) {
                                        uiRendererBusy = false
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                        PillButton(
                            text = if (uiRendererBusy && uiRendererPref == UiRendererController.BACKEND_VULKAN) "Switching..." else "Vulkan (SkiaVK)",
                            active = uiRendererPref == UiRendererController.BACKEND_VULKAN,
                            accentColor = Color(0xFFFF6D40),
                            enabled = !uiRendererBusy && hasPriv,
                            modifier = Modifier.weight(1f)
                        ) {
                            uiRendererPref = UiRendererController.BACKEND_VULKAN
                            prefs.uiRendererBackend = UiRendererController.BACKEND_VULKAN
                            uiRendererBusy = true
                            scope.launch(Dispatchers.IO) {
                                val (_, msg) = UiRendererController.applyForPerfCatAndRestart(
                                    UiRendererController.BACKEND_VULKAN,
                                    context.packageName
                                )
                                withContext(Dispatchers.Main) {
                                    uiRendererBusy = false
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    MiuixSwitchRow(
                        title = "Auto-apply Vulkan on cold launch",
                        summary = "If Vulkan is selected and Android starts PerfCat in OpenGL ES, relaunch once into SkiaVK",
                        checked = uiRendererAuto && hasPriv
                    ) { on ->
                        if (!hasPriv && on) {
                            Toast.makeText(context, "Connect Shizuku, ADB, or Root first", Toast.LENGTH_SHORT).show()
                        } else {
                            uiRendererAuto = on
                            prefs.uiRendererAutoApply = on
                        }
                    }
                }
            }
            item(key = "settings_card") {
                SmallTitle(text = "Monitor & FPS Engine")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixSwitchRow("Force SurfaceFlinger TimeStats", "Use compositor TimeStats directly instead of Layer Latency (with auto-fallback)", forceTimeStats) { forceTimeStats = it; prefs.forceFpsTimeStats = it }
                    MiuixSwitchRow("Precision monitor (500ms / 2Hz)", "Doubles synchronized telemetry & FPS refresh from 1.0s to 500ms", precision) { precision = it; prefs.precisionMonitor = it }
                    MiuixSwitchRow("Keep monitor on", "Keep floating overlays active across standby", keepOn) { keepOn = it; prefs.keepMonitorOn = it }
                    MiuixSwitchRow("Frametime on FPS pill", "Show live peak frametime (ms) alongside FPS while recording", frametimePill) { frametimePill = it; prefs.showFrametimeOnRecord = it }
                    MiuixSwitchRow("Apply Tuner on Boot", "Restore clocks, GPU, uclamp & TCP after a safe 25s boot delay", bootApply) { bootApply = it; prefs.applyOnBoot = it }
                }
            }
            item(key = "bug_recorder_card") {
                SmallTitle(text = "Bug Recorder (API & FPS Misdetection Logs)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    val hasPriv = live.privilegeMode != PrivilegeMode.BASIC
                    MiuixSwitchRow(
                        title = "Floating Bug Recorder Pill",
                        summary = if (hasPriv) "Drag anywhere & tap in-game to save logs to /sdcard/PerfCat/Logs/" else "Requires Root, Shizuku, or ADB mode",
                        checked = bugPillOn
                    ) { on ->
                        if (on && !hasPriv) {
                            Toast.makeText(context, "Connect Root, Shizuku, or ADB mode first", Toast.LENGTH_LONG).show()
                            return@MiuixSwitchRow
                        }
                        if (on && !bugApiOn && !bugFpsOn) {
                            bugApiOn = true
                            prefs.bugRecordApi = true
                        }
                        bugPillOn = on
                        prefs.overlayBugPill = on
                        if (!on) {
                            com.perfcat.app.service.OverlayService.sync(context)
                        } else if (Settings.canDrawOverlays(context)) {
                            com.perfcat.app.service.OverlayService.sync(context)
                        } else {
                            scope.launch(Dispatchers.IO) {
                                RootShell.grantOverlayPermissions(context.packageName)
                                val grantedNow = Settings.canDrawOverlays(context)
                                withContext(Dispatchers.Main) {
                                    if (grantedNow) {
                                        com.perfcat.app.service.OverlayService.sync(context)
                                    } else {
                                        Toast.makeText(context, "Grant 'Display over other apps' for PerfCat", Toast.LENGTH_LONG).show()
                                        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                                    }
                                }
                            }
                        }
                    }
                    MiuixSwitchRow(
                        title = "API Misdetection Logger",
                        summary = "Logs dumpsys gpu, gfxinfo, HWUI props, /proc/<pid>/maps, FDs & API decision trace",
                        checked = bugApiOn
                    ) { on ->
                        if (!on && !bugFpsOn) {
                            Toast.makeText(context, "Keep at least one logger (API or FPS) enabled", Toast.LENGTH_SHORT).show()
                            return@MiuixSwitchRow
                        }
                        bugApiOn = on
                        prefs.bugRecordApi = on
                        if (bugPillOn && Settings.canDrawOverlays(context)) com.perfcat.app.service.OverlayService.sync(context)
                    }
                    MiuixSwitchRow(
                        title = "FPS Misdetection Logger",
                        summary = "Records 5s SurfaceFlinger layers, --latency timestamps, --timestats & framestats",
                        checked = bugFpsOn
                    ) { on ->
                        if (!on && !bugApiOn) {
                            Toast.makeText(context, "Keep at least one logger (API or FPS) enabled", Toast.LENGTH_SHORT).show()
                            return@MiuixSwitchRow
                        }
                        bugFpsOn = on
                        prefs.bugRecordFps = on
                        if (bugPillOn && Settings.canDrawOverlays(context)) com.perfcat.app.service.OverlayService.sync(context)
                    }
                    val stColor = when (bugRecState.status) {
                        com.perfcat.app.root.BugCaptureStatus.CAPTURING -> Color(0xFFF59E0B)
                        com.perfcat.app.root.BugCaptureStatus.DONE -> Color(0xFF22C55E)
                        com.perfcat.app.root.BugCaptureStatus.FAILED -> Color(0xFFEF4444)
                        com.perfcat.app.root.BugCaptureStatus.IDLE -> {
                            if (latestBugLogBadge.startsWith("COMPLETE")) Color(0xFF22C55E)
                            else if (latestBugLogBadge.startsWith("INCOMPLETE")) Color(0xFFEF4444)
                            else MiuixTheme.colorScheme.onSurfaceVariantSummary
                        }
                    }
                    val stBadge = when (bugRecState.status) {
                        com.perfcat.app.root.BugCaptureStatus.CAPTURING -> "${bugRecState.progressPercent}% (${bugRecState.progressText})"
                        com.perfcat.app.root.BugCaptureStatus.DONE -> "DONE 100%"
                        com.perfcat.app.root.BugCaptureStatus.FAILED -> "FAILED (${bugRecState.progressPercent}%)"
                        com.perfcat.app.root.BugCaptureStatus.IDLE -> latestBugLogBadge.ifBlank { "IDLE" }
                    }
                    val stSummary = when (bugRecState.status) {
                        com.perfcat.app.root.BugCaptureStatus.CAPTURING ->
                            "${bugRecState.statusDetail.ifBlank { "Capturing diagnostic log..." }} · Wait for 100% DONE before sharing"
                        com.perfcat.app.root.BugCaptureStatus.DONE ->
                            "Logging complete (100%) — verified full log ready to share"
                        com.perfcat.app.root.BugCaptureStatus.FAILED ->
                            bugRecState.statusDetail.ifBlank { "Capture failed — partial log was not published" }
                        com.perfcat.app.root.BugCaptureStatus.IDLE ->
                            if (bugLogsCount > 0) "Latest log verified: ${latestBugLogBadge.ifBlank { "Ready" }}"
                            else "Tap the floating Bug Pill in-game to record a complete 100% log"
                    }
                    val barFrac = when (bugRecState.status) {
                        com.perfcat.app.root.BugCaptureStatus.CAPTURING -> (bugRecState.progressPercent / 100f).coerceIn(0.03f, 1f)
                        com.perfcat.app.root.BugCaptureStatus.DONE -> 1f
                        com.perfcat.app.root.BugCaptureStatus.FAILED -> (bugRecState.progressPercent / 100f).coerceIn(0.05f, 1f)
                        com.perfcat.app.root.BugCaptureStatus.IDLE -> if (latestBugLogBadge.startsWith("COMPLETE")) 1f else 0f
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Logging Status",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stBadge,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = stColor
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                        ) {
                            if (barFrac > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(barFrac)
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(stColor)
                                )
                            }
                        }
                        Text(
                            text = stSummary,
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    MiuixValueRow(
                        title = "Export Folders",
                        value = "$bugLogsCount log${if (bugLogsCount == 1) "" else "s"}",
                        summary = "/sdcard/PerfCat/{Photos, CSV, JSON, Logs}",
                        valueColor = if (bugLogsCount > 0) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 4.dp)
                    ) {
                        PillButton(
                            text = if (bugRecState.capturing) "Logging ${bugRecState.progressPercent}%..." else "Share Latest Bug Log",
                            active = bugLogsCount > 0 && !bugRecState.capturing,
                            accentColor = Color(0xFFA855F7),
                            enabled = bugLogsCount > 0 && !bugRecState.capturing,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (com.perfcat.app.root.BugRecorder.state.value.capturing) {
                                Toast.makeText(context, "Wait for logging to reach 100% DONE before sharing", Toast.LENGTH_SHORT).show()
                                return@PillButton
                            }
                            scope.launch(Dispatchers.IO) {
                                val latest = com.perfcat.app.data.PerfCatStorage.listBugLogs(context).firstOrNull()
                                val complete = latest != null && com.perfcat.app.root.BugRecorder.isLogFileComplete(latest)
                                withContext(Dispatchers.Main) {
                                    if (latest == null) {
                                        Toast.makeText(context, "No bug logs recorded yet", Toast.LENGTH_SHORT).show()
                                    } else if (!complete) {
                                        Toast.makeText(context, "Latest log is incomplete/truncated — record a full 100% log first", Toast.LENGTH_LONG).show()
                                    } else {
                                        try {
                                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", latest)
                                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                putExtra(Intent.EXTRA_SUBJECT, "PerfCat Bug Report (${latest.name})")
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(Intent.createChooser(sendIntent, "Share PerfCat Bug Log"))
                                        } catch (e: Throwable) {
                                            Toast.makeText(context, "Share failed: ${e.message}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                        }
                        PillButton(
                            text = "Clear",
                            enabled = bugLogsCount > 0 && !bugRecState.capturing,
                            modifier = Modifier.weight(0.45f)
                        ) {
                            scope.launch(Dispatchers.IO) {
                                val removed = com.perfcat.app.data.PerfCatStorage.clearBugLogs(context)
                                withContext(Dispatchers.Main) {
                                    bugLogsCount = 0
                                    latestBugLogBadge = ""
                                    Toast.makeText(context, "Cleared $removed bug log(s)", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }
            item(key = "probe_card") {
                SmallTitle(text = "Hardware & Sysfs Node Probe")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        PillButton(text = "Re-run Hardware Probe", active = true, modifier = Modifier.fillMaxWidth()) {
                            scope.launch(Dispatchers.IO) {
                                val res = MtkHardware.runDiagnosticProbe().ifBlank { "Root access unavailable." }
                                SettingsProbeCache.lastText = res
                                withContext(Dispatchers.Main) { probeText = res }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Box(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)).padding(12.dp)) {
                            Text(text = probeText, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.9f))
                        }
                        if (live.privilegeMode != PrivilegeMode.ROOT) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Note (Non-Root Mali CSF): GPU load % is read continuously from /dev/mali0 hardware counters, while live GPU MHz is estimated from cycle counters (accurate under sustained 3D load; light/idle clocks may fluctuate). Root mode reads exact kernel sysfs clocks.",
                                fontSize = 11.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            }
            item(key = "about_perfcat") {
                SmallTitle(text = "About")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow("PerfCat", "v7.5.19", summary = "Performance monitor & hardware tuner")
                    MiuixValueRow(
                        title = "Check for Updates",
                        value = if (checkingUpdate) "Checking..." else "GitHub",
                        summary = "Directly download & install latest ${UpdateChecker.devicePrimaryAbi()} release APK",
                        valueColor = Color(0xFF22C55E),
                        onClick = {
                            if (checkingUpdate) return@MiuixValueRow
                            checkingUpdate = true
                            scope.launch(Dispatchers.IO) {
                                val (info, err) = UpdateChecker.checkLatest(context, respectSkipped = false)
                                withContext(Dispatchers.Main) {
                                    checkingUpdate = false
                                    if (info != null) {
                                        manualUpdateInfo = info
                                    } else {
                                        Toast.makeText(context, err ?: "Could not reach GitHub Releases", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                    )
                    MiuixSwitchRow(
                        title = "Auto-check updates on launch",
                        summary = "Prompts when a newer GitHub release is published",
                        checked = autoUpdateOn
                    ) {
                        autoUpdateOn = it
                        prefs.autoCheckUpdates = it
                    }
                    MiuixValueRow(
                        title = "Web CSV Analyzer",
                        value = "Open",
                        summary = "Analyze & compare CSV/JSON charts in browser",
                        onClick = { openExternalUrl(context, PERFCAT_WEB_ANALYZER_URL) }
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                SmallTitle(text = "Credits")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow(
                        title = "FPS monitoring backend",
                        value = "GitHub",
                        summary = "rdevz-ph/FPS-Meter-Android · SurfaceFlinger latency FPS capture",
                        onClick = { openExternalUrl(context, "https://github.com/rdevz-ph/FPS-Meter-Android") }
                    )
                    MiuixValueRow(
                        title = "MTK / Duchamp tooling",
                        value = "GitHub",
                        summary = "Chandan977808/Duchamp-Essential · GPU profiles, GED & thermal unlock",
                        onClick = { openExternalUrl(context, "https://github.com/Chandan977808/Duchamp-Essential") }
                    )
                    MiuixValueRow(
                        title = "Interactive PTY terminal",
                        value = "Apache 2.0",
                        summary = "Termux terminal-emulator & terminal-view (relocated & isolated)",
                        onClick = { openExternalUrl(context, "https://github.com/termux/termux-app") }
                    )
                    MiuixValueRow(
                        title = "Bypass charging",
                        value = "PerfCat original",
                        summary = "Implemented by the PerfCat authors",
                        valueColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            }
        }
    }
}

internal fun openExternalUrl(context: android.content.Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: Throwable) {
        Toast.makeText(context, "No browser available for $url", Toast.LENGTH_SHORT).show()
    }
}


@Composable
private fun ChipGraphicEditorDialog(
    profile: com.perfcat.app.data.ChipProfile,
    rawSocName: String,
    onDismiss: () -> Unit,
    onPickGallery: () -> Unit,
    onRestoreAutoGraphic: () -> Unit,
    onUpdateFraming: (autoCrop: Boolean, zoom: Float, offX: Float, offY: Float, customName: String) -> Unit
) {
    val prefs = PerfCatApp.instance.prefs
    var autoCrop by remember { mutableStateOf(prefs.chipAutoCrop) }
    var zoom by remember { mutableStateOf(prefs.chipImageZoom) }
    var offX by remember { mutableStateOf(prefs.chipImageOffsetX) }
    var offY by remember { mutableStateOf(prefs.chipImageOffsetY) }
    var customName by remember { mutableStateOf(prefs.chipCustomName) }

    fun pushUpdate() {
        onUpdateFraming(autoCrop, zoom, offX, offY, customName)
    }

    val previewProfile = profile.copy(
        autoCropEnabled = autoCrop,
        zoom = zoom,
        offsetX = offX,
        offsetY = offY
    )

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Chipset Graphic & Crop",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onSurface
                )

                // Live Preview: Large + Overview Badge size side-by-side
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ChipBadgeArtwork(profile = previewProfile, size = 86.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        Text(text = "Overview Preview:", fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                .padding(horizontal = 7.dp, vertical = 5.dp)
                        ) {
                            ChipBadgeArtwork(profile = previewProfile, size = 38.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = customName.trim().ifBlank { profile.compactName.ifBlank { rawSocName } },
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = rawSocName,
                                    fontSize = 9.5.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Auto-Crop Toggle
                MiuixSwitchRow(
                    title = "Smart Auto-Crop Borders",
                    summary = "Automatically trims outer padding & bottom reflections to fit the chip die",
                    checked = autoCrop
                ) {
                    autoCrop = it
                    pushUpdate()
                }

                // Zoom Controls
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = String.format(Locale.US, "Zoom %.2fx", zoom),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.width(82.dp)
                    )
                    PillButton(text = "−", modifier = Modifier.weight(1f)) {
                        zoom = (zoom - 0.10f).coerceIn(0.8f, 3.0f)
                        pushUpdate()
                    }
                    PillButton(text = "1x", active = abs(zoom - 1.0f) < 0.02f, modifier = Modifier.weight(1f)) {
                        zoom = 1.0f
                        pushUpdate()
                    }
                    PillButton(text = "1.5x", active = abs(zoom - 1.5f) < 0.02f, modifier = Modifier.weight(1f)) {
                        zoom = 1.5f
                        pushUpdate()
                    }
                    PillButton(text = "+", modifier = Modifier.weight(1f)) {
                        zoom = (zoom + 0.10f).coerceIn(0.8f, 3.0f)
                        pushUpdate()
                    }
                }

                // Horizontal & Vertical Pan Steppers
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "X ${(offX * 100).toInt()}%  Y ${(offY * 100).toInt()}%",
                        fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.width(82.dp)
                    )
                    PillButton(text = "◀", modifier = Modifier.weight(1f)) {
                        offX = (offX - 0.05f).coerceIn(-0.5f, 0.5f); pushUpdate()
                    }
                    PillButton(text = "▶", modifier = Modifier.weight(1f)) {
                        offX = (offX + 0.05f).coerceIn(-0.5f, 0.5f); pushUpdate()
                    }
                    PillButton(text = "▲", modifier = Modifier.weight(1f)) {
                        offY = (offY - 0.05f).coerceIn(-0.5f, 0.5f); pushUpdate()
                    }
                    PillButton(text = "▼", modifier = Modifier.weight(1f)) {
                        offY = (offY + 0.05f).coerceIn(-0.5f, 0.5f); pushUpdate()
                    }
                }

                // Optional Custom Chip Label Input
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                        .padding(horizontal = 10.dp, vertical = 9.dp)
                ) {
                    if (customName.isEmpty()) {
                        Text(
                            text = "Custom chip label (optional, blank = auto)",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    BasicTextField(
                        value = customName,
                        onValueChange = {
                            customName = it.take(40)
                            pushUpdate()
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 12.5.sp),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Gallery Picker & Restore Controls
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(text = "Pick Custom Image", active = true, modifier = Modifier.weight(1f)) {
                        onPickGallery()
                    }
                    if (profile.usingCustomImage) {
                        PillButton(text = "Auto Graphic", modifier = Modifier.weight(0.85f)) {
                            onRestoreAutoGraphic()
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(text = "Reset Framing", modifier = Modifier.weight(1f)) {
                        autoCrop = true; zoom = 1.0f; offX = 0f; offY = 0f; customName = ""
                        pushUpdate()
                    }
                    PillButton(text = "Done", active = true, modifier = Modifier.weight(1f)) { onDismiss() }
                }
            }
        }
    }
}
