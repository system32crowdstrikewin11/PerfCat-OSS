package com.perfcat.app.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.data.ChipDatabase
import com.perfcat.app.data.ChipProfile
import com.perfcat.app.data.LiveTelemetry
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.MtkHardware
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.root.ShizukuBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

@Composable
fun OverviewScreen(isVisible: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = PerfCatApp.instance.repository
    var s by remember { mutableStateOf(repo.telemetry.value) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            repo.telemetry.collect { s = it }
        }
    }
    val shizuku by ShizukuBridge.state.collectAsState()
    val chipProfile by ChipDatabase.profile.collectAsState()

    LaunchedEffect(s.socName) {
        ChipDatabase.ensureResolved(context, s.socName)
    }

    val sky = Color(0xFF38BDF8)
    val green = Color(0xFF22C55E)
    val amber = Color(0xFFEAB308)

    BoxWithConstraints(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier.fillMaxSize()
    ) {
        val compact = maxWidth < 380.dp
        val wide = maxWidth >= 640.dp
        val hPad = if (compact) 10.dp else 12.dp
        val cardPad = if (compact) 11.dp else 14.dp
        val ringSize = if (compact) 62.dp else 74.dp

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 880.dp),
            contentPadding = PaddingValues(start = hPad, end = hPad, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp)
        ) {
            if (s.privilegeMode == PrivilegeMode.BASIC) {
                item(key = "priv_banner") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(cardPad)) {
                            Text(text = "Basic Mode (No Root / No Shizuku)", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = amber)
                            Spacer(modifier = Modifier.height(4.dp))
                            val desc = when {
                                shizuku.binderAlive && !shizuku.permissionGranted ->
                                    "Showing live RAM, Battery, CPU clocks & Choreographer FPS. Shizuku is running — tap Authorize to unlock SurfaceFlinger game FPS & App Tools."
                                shizuku.binderAlive && shizuku.permissionGranted ->
                                    "Basic telemetry active · Shizuku authorized, binding service..."
                                else ->
                                    "Live RAM, Battery, CPU clocks & Choreographer FPS overlays work without root or Shizuku. Connect Shizuku or Root anytime for game FPS, processes & tuning."
                            }
                            Text(text = desc, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            if (PerfCatApp.instance.prefs.preferredMode != "basic") {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    PillButton(
                                        text = if (shizuku.binderAlive) "Authorize Shizuku" else "Connect Shizuku",
                                        active = true,
                                        accentColor = sky,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        ShizukuBridge.refreshState()
                                        if (ShizukuBridge.isBinderAlive()) {
                                            ShizukuBridge.requestPermission()
                                            ShizukuBridge.bindIfNeeded()
                                        } else {
                                            Toast.makeText(context, "Start Shizuku app first, then tap again", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                    PillButton(text = "Retry Root", modifier = Modifier.weight(1f)) {
                                        scope.launch(Dispatchers.IO) {
                                            RootShell.invalidatePrivilegeCache()
                                            val m = RootShell.activeMode()
                                            PerfCatApp.instance.repository.triggerImmediateRefresh()
                                            withContext(Dispatchers.Main) {
                                                Toast.makeText(context, "Active mode: $m", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (wide) {
                item(key = "mem_gpu_row") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                    ) {
                        MemoryOverviewCard(
                            s = s,
                            compact = false,
                            cardPad = cardPad,
                            ringSize = ringSize,
                            scope = scope,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        GpuOverviewCard(
                            s = s,
                            compact = false,
                            cardPad = cardPad,
                            ringSize = ringSize,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                }
            } else {
                item(key = "memory") {
                    MemoryOverviewCard(
                        s = s,
                        compact = compact,
                        cardPad = cardPad,
                        ringSize = ringSize,
                        scope = scope,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item(key = "gpu") {
                    GpuOverviewCard(
                        s = s,
                        compact = compact,
                        cardPad = cardPad,
                        ringSize = ringSize,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            item(key = "cpu") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth().padding(cardPad)) {
                        // Full-width Chipset Banner: never truncates marketing name on 360dp screens
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(11.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                                .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 7.dp)
                        ) {
                            ChipBadgeArtwork(profile = chipProfile, size = if (compact) 36.dp else 40.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                val displayChip = chipProfile.compactName.ifBlank { chipProfile.marketingName.ifBlank { s.socName } }
                                Text(
                                    text = displayChip,
                                    fontSize = if (compact) 13.sp else 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val subMeta = buildString {
                                    append(s.socName)
                                    if (chipProfile.processNode.isNotBlank()) append(" · ${chipProfile.processNode}")
                                }
                                Text(
                                    text = subMeta,
                                    fontSize = if (compact) 10.sp else 10.5.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = String.format("%.1f°C", s.thermals.cpuC),
                                    fontSize = if (compact) 12.sp else 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (s.thermals.cpuC >= 80f) Color(0xFFEF4444) else if (s.thermals.cpuC >= 60f) amber else green,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    text = "Load ${s.cpuTotalPercent}%",
                                    fontSize = if (compact) 10.5.sp else 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = loadLevelColor(s.cpuTotalPercent),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1.15f)) {
                                if (s.privilegeMode == PrivilegeMode.BASIC) {
                                    Text(text = "Basic Mode", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = amber, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(text = "Live CPU clocks & RAM", fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(text = "Choreographer FPS ready", fontSize = 10.5.sp, color = sky, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(text = "Processes need Shizuku/Root", fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                } else if (s.topProcesses.isEmpty()) {
                                    Text(text = "Sampling processes...", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1)
                                } else {
                                    s.topProcesses.take(5).forEach { p ->
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                            Text(text = p.name, fontSize = if (compact) 10.5.sp else 11.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.9f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(text = String.format("%.1f%%", p.cpuPercent), fontSize = if (compact) 10.sp else 10.5.sp, color = loadLevelColor(p.cpuPercent.toInt().coerceIn(0, 100)), maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(if (compact) 10.dp else 14.dp))
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(0.85f)
                            ) {
                                CoreBarChart(samples = s.cpuTotalHistory, maxBars = if (wide) 18 else 12, modifier = Modifier.fillMaxWidth().height(64.dp))
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        val coreCount = s.cores.size.coerceAtLeast(8)
                        val colsPerRow = if (wide && coreCount <= 8) coreCount else 4
                        val rows = (coreCount + colsPerRow - 1) / colsPerRow
                        for (rowIdx in 0 until rows) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                for (colIdx in 0 until colsPerRow) {
                                    val id = rowIdx * colsPerRow + colIdx
                                    if (id >= coreCount) {
                                        Spacer(modifier = Modifier.weight(1f))
                                        continue
                                    }
                                    val core = s.cores.getOrNull(id)
                                    val hist = s.coreHistories.getOrNull(id) ?: emptyList()
                                    val pct = core?.usagePercent ?: 0
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (core == null) "--%" else if (core.online) "${pct}%" else "OFF",
                                            fontSize = if (compact) 10.5.sp else 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (core != null && core.online) loadLevelColor(pct) else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        CoreBarChart(samples = hist, maxBars = 6, modifier = Modifier.fillMaxWidth().height(26.dp))
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = if (core == null) "---MHz" else if (core.online) "${core.curFreqMhz}MHz" else "Offline",
                                            fontSize = if (compact) 10.5.sp else 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (core == null) "---~---" else "${core.minFreqMhz}~${core.maxFreqMhz}",
                                            fontSize = if (compact) 8.5.sp else 9.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (rowIdx < rows - 1) Spacer(modifier = Modifier.height(10.dp))
                        }
                    }
                }
            }

            item(key = "bottom_row") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                ) {
                    Card(modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 96.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(cardPad)) {
                            val wStr = if (s.bypass.bypassActive && s.bypass.cableDrawW > 0f) String.format("%.2fW (USB)", s.bypass.cableDrawW) else String.format("%.2fW", abs(s.powerWatts))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PerfCatIcon(PcIcon.POWER, if (s.bypass.bypassActive) green else amber, size = 15.dp)
                                Text(text = wStr, fontSize = if (compact) 12.5.sp else 13.5.sp, fontWeight = FontWeight.SemiBold, color = if (s.bypass.bypassActive) green else MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PerfCatIcon(PcIcon.BATTERY, green, size = 15.dp)
                                Text(text = String.format("%d%% · %.2fV", s.batteryPercent, s.batteryVoltageV), fontSize = if (compact) 11.5.sp else 12.5.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val tCol = tempLevelColor(s.thermals.batteryC)
                                PerfCatIcon(PcIcon.THERMO, tCol, size = 15.dp)
                                Text(text = String.format("%.1f°C (%s)", s.thermals.batteryC, if (s.bypass.bypassActive) "Bypass" else "Bat"), fontSize = if (compact) 11.5.sp else 12.5.sp, color = tCol, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    Card(modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 96.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(cardPad)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                PerfCatIcon(PcIcon.ANDROID, sky, size = 15.dp)
                                Text(text = "SDK ${Build.VERSION.SDK_INT}", fontSize = if (compact) 12.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                val prefix = when { s.privilegeMode == PrivilegeMode.BASIC -> "BSC·"; s.privilegeMode == PrivilegeMode.SHIZUKU -> "SHZ·"; s.privilegeMode == PrivilegeMode.ADB -> "ADB·"; s.nativeEngineActive -> "C·"; else -> "" }
                                Text(text = "$prefix${s.pollLatencyMs}ms", fontSize = if (compact) 9.5.sp else 10.sp, color = if (s.pollLatencyMs < 50) green else amber, maxLines = 1, softWrap = false)
                            }
                            val h = s.uptimeSeconds / 3600
                            val m = (s.uptimeSeconds % 3600) / 60
                            val sec = s.uptimeSeconds % 60
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PerfCatIcon(PcIcon.CLOCK, MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 15.dp)
                                Text(text = String.format("%02d:%02d:%02d", h, m, sec), fontSize = if (compact) 11.5.sp else 12.5.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f), maxLines = 1, softWrap = false)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PerfCatIcon(PcIcon.MEMORY, sky, size = 15.dp)
                                val devTag = chipProfile.deviceMarketingName.takeIf { chipProfile.onlineEnriched && it.isNotBlank() } ?: DeviceCaps.deviceCodename
                                val subLine = if (s.ddrFreqMhz > 0 || s.ufsFreqMhz > 0) "DDR ${s.ddrFreqMhz} · UFS ${s.ufsFreqMhz}" else devTag
                                Text(text = subLine, fontSize = if (compact) 11.sp else 11.5.sp, color = sky, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryOverviewCard(
    s: LiveTelemetry,
    compact: Boolean,
    cardPad: Dp,
    ringSize: Dp,
    scope: CoroutineScope,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Card(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(cardPad)) {
            val ramCol = loadLevelColor(s.ramPercent)
            val swapCol = loadLevelColor(s.swapPercent)
            RingGauge(progress = s.ramPercent.toFloat(), ringColor = ramCol, centerText = "Memory", size = ringSize)
            Spacer(modifier = Modifier.width(if (compact) 10.dp else 14.dp))
            Column(modifier = Modifier.weight(1f)) {
                LinearMeterBar(progress = s.ramPercent.toFloat(), color = ramCol, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(4.dp))
                val ramGb = String.format("%.1fGB", s.ramTotalMb / 1024f)
                Text(
                    text = "RAM  ${s.ramPercent}% ($ramGb)",
                    fontSize = if (compact) 12.sp else 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearMeterBar(progress = s.swapPercent.toFloat(), color = swapCol, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(4.dp))
                val swapGb = String.format("%.1fGB", s.swapTotalMb / 1024f)
                Text(
                    text = "Swaps  ${s.swapPercent}% ($swapGb)",
                    fontSize = if (compact) 12.sp else 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = "SwapCached ${s.swapCachedMb}MB · Dirty ${s.dirtyMb}MB",
                    fontSize = if (compact) 10.sp else 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (s.privilegeMode == PrivilegeMode.ROOT) {
                Spacer(modifier = Modifier.width(if (compact) 8.dp else 10.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(if (compact) 34.dp else 38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        .clickable {
                            scope.launch(Dispatchers.IO) {
                                MtkHardware.dropCachesAndCompact()
                                withContext(Dispatchers.Main) { Toast.makeText(context, "Dropped caches & compacted RAM", Toast.LENGTH_SHORT).show() }
                            }
                        }
                ) { PerfCatIcon(PcIcon.BROOM, MiuixTheme.colorScheme.onSurface, size = if (compact) 16.dp else 18.dp) }
            }
        }
    }
}

@Composable
private fun GpuOverviewCard(
    s: LiveTelemetry,
    compact: Boolean,
    cardPad: Dp,
    ringSize: Dp,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(cardPad)) {
            val gpuCol = loadLevelColor(s.gpuLoadPercent)
            RingGauge(progress = s.gpuLoadPercent.toFloat(), ringColor = gpuCol, centerText = "GPU", size = ringSize)
            Spacer(modifier = Modifier.width(if (compact) 10.dp else 14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${s.gpuFreqMhz}MHz",
                    fontSize = if (compact) 17.5.sp else 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false
                )
                val gpuMeta = if (s.gpuVendor == "mtk_mali") "${s.gpuGovernor} · ${s.gpuPowerPolicy}" else s.gpuGovernor
                Text(
                    text = "Load: ${s.gpuLoadPercent}% ($gpuMeta)",
                    fontSize = if (compact) 11.5.sp else 12.5.sp,
                    color = gpuCol,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "${s.gpuRenderer} · ${s.gpuGlVersion}",
                    fontSize = if (compact) 10.5.sp else 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (s.gpuDriverInfo.isNotBlank()) {
                    Text(
                        text = s.gpuDriverInfo,
                        fontSize = 9.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChipBadgeArtwork(profile: ChipProfile, size: Dp) {
    val accent = when (profile.vendor) {
        "MediaTek" -> Color(0xFFF59E0B)
        "Qualcomm" -> Color(0xFFEF4444)
        "Samsung" -> Color(0xFF3B82F6)
        "Google" -> Color(0xFF22C55E)
        "HiSilicon" -> Color(0xFFEC4899)
        "Intel" -> Color(0xFF38BDF8)
        else -> Color(0xFF8B5CF6)
    }
    val bmp = profile.imageBitmap
    val imgBmp = remember(bmp) { bmp?.asImageBitmap() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(9.dp))
            .background(if (imgBmp != null) Color(0xFF141821) else accent.copy(alpha = 0.14f))
    ) {
        if (imgBmp != null) {
            Image(
                bitmap = imgBmp,
                contentDescription = profile.marketingName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val z = profile.zoom.coerceIn(0.8f, 3.0f)
                        scaleX = z
                        scaleY = z
                        translationX = profile.offsetX * this.size.width
                        translationY = profile.offsetY * this.size.height
                    }
            )
        } else {
            Canvas(modifier = Modifier.fillMaxSize().padding(3.dp)) {
                val w = this.size.width
                val h = this.size.height
                val inset = w * 0.16f
                val pinCol = accent.copy(alpha = 0.72f)
                for (i in 0..2) {
                    val p = inset + (w - inset * 2f) * (i + 0.5f) / 3f
                    drawLine(pinCol, Offset(p, 0f), Offset(p, inset * 0.85f), strokeWidth = 2f)
                    drawLine(pinCol, Offset(p, h - inset * 0.85f), Offset(p, h), strokeWidth = 2f)
                    drawLine(pinCol, Offset(0f, p), Offset(inset * 0.85f, p), strokeWidth = 2f)
                    drawLine(pinCol, Offset(w - inset * 0.85f, p), Offset(w, p), strokeWidth = 2f)
                }
                drawRoundRect(
                    color = accent.copy(alpha = 0.25f),
                    topLeft = Offset(inset, inset),
                    size = Size(w - inset * 2f, h - inset * 2f),
                    cornerRadius = CornerRadius(4f, 4f)
                )
                val dieInset = w * 0.31f
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(dieInset, dieInset),
                    size = Size(w - dieInset * 2f, h - dieInset * 2f),
                    cornerRadius = CornerRadius(2.5f, 2.5f)
                )
            }
        }
    }
}
