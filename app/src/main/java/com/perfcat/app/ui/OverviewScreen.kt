package com.perfcat.app.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.perfcat.app.PerfCatApp
import com.perfcat.app.adb.PerfCatAdbPorts
import com.perfcat.app.data.ChipDatabase
import com.perfcat.app.data.ChipProfile
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.MtkHardware
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.root.ShizukuBridge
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
    val prefs = PerfCatApp.instance.prefs
    val s = if (isVisible) PerfCatApp.instance.repository.telemetry.collectAsState().value else PerfCatApp.instance.repository.telemetry.value
    val shizuku by ShizukuBridge.state.collectAsState()
    val chipProfile by ChipDatabase.profile.collectAsState()
    var showChipDialog by remember { mutableStateOf(false) }
    var onlineDbOn by remember { mutableStateOf(prefs.onlineChipDbEnabled) }

    LaunchedEffect(s.socName, onlineDbOn) {
        ChipDatabase.ensureResolved(context, s.socName)
    }

    if (showChipDialog) {
        ChipDetailDialog(
            profile = chipProfile,
            rawSocDisplay = s.socName,
            gpuRenderer = s.gpuRenderer,
            onlineEnabled = onlineDbOn,
            onDismiss = { showChipDialog = false },
            onToggleOnline = { wantOn ->
                if (!wantOn) {
                    prefs.onlineChipDbEnabled = false
                    onlineDbOn = false
                    ChipDatabase.ensureResolved(context, s.socName, forceRefresh = true)
                } else {
                    scope.launch(Dispatchers.IO) {
                        val chk = PerfCatAdbPorts.checkNetworkSocketAccess(context)
                        withContext(Dispatchers.Main) {
                            if (chk.allowed) {
                                prefs.onlineChipDbEnabled = true
                                onlineDbOn = true
                                ChipDatabase.ensureResolved(context, s.socName, forceRefresh = true)
                                Toast.makeText(context, "Online Chip DB enabled — fetching marketing name & chip image...", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Network access blocked — allow network in App Info first", Toast.LENGTH_LONG).show()
                                PerfCatAdbPorts.requestOrOpenNetworkSettings(context, openAppSettings = true)
                            }
                        }
                    }
                }
            },
            onRefresh = {
                ChipDatabase.ensureResolved(context, s.socName, forceRefresh = true)
            }
        )
    }

    val sky = Color(0xFF38BDF8)
    val green = Color(0xFF22C55E)
    val amber = Color(0xFFEAB308)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (s.privilegeMode == PrivilegeMode.BASIC) {
            item(key = "priv_banner") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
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

        item(key = "memory") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                    val ramCol = loadLevelColor(s.ramPercent)
                    val swapCol = loadLevelColor(s.swapPercent)
                    RingGauge(progress = s.ramPercent.toFloat(), ringColor = ramCol, centerText = "Memory")
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        LinearMeterBar(progress = s.ramPercent.toFloat(), color = ramCol, modifier = Modifier.fillMaxWidth())
                        Spacer(modifier = Modifier.height(4.dp))
                        val ramGb = String.format("%.1fGB", s.ramTotalMb / 1024f)
                        Text(text = "RAM    ${s.ramPercent}% ($ramGb)", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearMeterBar(progress = s.swapPercent.toFloat(), color = swapCol, modifier = Modifier.fillMaxWidth())
                        Spacer(modifier = Modifier.height(4.dp))
                        val swapGb = String.format("%.1fGB", s.swapTotalMb / 1024f)
                        Text(text = "Swaps  ${s.swapPercent}% ($swapGb)", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(text = "SwapCached ${s.swapCachedMb}MB   Dirty ${s.dirtyMb}MB", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    if (s.privilegeMode == PrivilegeMode.ROOT) {
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)).clickable {
                                scope.launch(Dispatchers.IO) {
                                    MtkHardware.dropCachesAndCompact()
                                    withContext(Dispatchers.Main) { Toast.makeText(context, "Dropped caches & compacted RAM", Toast.LENGTH_SHORT).show() }
                                }
                            }
                        ) { PerfCatIcon(PcIcon.BROOM, MiuixTheme.colorScheme.onSurface, size = 18.dp) }
                    }
                }
            }
        }

        item(key = "gpu") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                    val gpuCol = loadLevelColor(s.gpuLoadPercent)
                    RingGauge(progress = s.gpuLoadPercent.toFloat(), ringColor = gpuCol, centerText = "GPU")
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "${s.gpuFreqMhz}MHz", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        val gpuMeta = if (s.gpuVendor == "mtk_mali") "${s.gpuGovernor} · ${s.gpuPowerPolicy}" else s.gpuGovernor
                        Text(text = "Load: ${s.gpuLoadPercent}%  ($gpuMeta)", fontSize = 12.5.sp, color = gpuCol)
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(text = "${s.gpuRenderer} · ${s.gpuGlVersion}", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (s.gpuDriverInfo.isNotBlank()) {
                            Text(text = s.gpuDriverInfo, fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        item(key = "cpu") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1.08f)) {
                            if (s.privilegeMode == PrivilegeMode.BASIC) {
                                Text(text = "Basic Mode", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = amber)
                                Text(text = "Live CPU clocks & RAM", fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Text(text = "Choreographer FPS ready", fontSize = 10.5.sp, color = sky)
                                Text(text = "Processes need Shizuku/Root", fontSize = 10.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            } else if (s.topProcesses.isEmpty()) {
                                Text(text = "Sampling processes...", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            } else {
                                s.topProcesses.take(5).forEach { p ->
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Text(text = p.name, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.9f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(text = String.format("%.1f%%", p.cpuPercent), fontSize = 10.5.sp, color = loadLevelColor(p.cpuPercent.toInt().coerceIn(0, 100)))
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(0.92f)) {
                            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                Text(text = String.format("%.1f°C", s.thermals.cpuC), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = if (s.thermals.cpuC >= 80f) Color(0xFFEF4444) else if (s.thermals.cpuC >= 60f) amber else green)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            CoreBarChart(samples = s.cpuTotalHistory, maxBars = 12, modifier = Modifier.fillMaxWidth().height(44.dp))
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                                    .clickable { showChipDialog = true }
                                    .padding(horizontal = 7.dp, vertical = 5.dp)
                            ) {
                                ChipBadgeArtwork(profile = chipProfile, size = 32.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    val displayChip = chipProfile.marketingName.ifBlank { s.socName }
                                    Text(text = displayChip, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val subMeta = buildString {
                                        append(s.socName)
                                        if (chipProfile.processNode.isNotBlank()) append(" · ${chipProfile.processNode}")
                                    }
                                    Text(text = subMeta, fontSize = 9.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(text = "Load: ${s.cpuTotalPercent}%", fontSize = 10.5.sp, color = loadLevelColor(s.cpuTotalPercent))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val coreCount = s.cores.size.coerceAtLeast(8)
                    val rows = (coreCount + 3) / 4
                    for (rowIdx in 0 until rows) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            for (colIdx in 0..3) {
                                val id = rowIdx * 4 + colIdx
                                if (id >= coreCount) {
                                    Spacer(modifier = Modifier.weight(1f))
                                    continue
                                }
                                val core = s.cores.getOrNull(id)
                                val hist = s.coreHistories.getOrNull(id) ?: emptyList()
                                val pct = core?.usagePercent ?: 0
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                    Text(text = if (core == null) "--%" else if (core.online) "${pct}%" else "OFF", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = if (core != null && core.online) loadLevelColor(pct) else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    CoreBarChart(samples = hist, maxBars = 6, modifier = Modifier.fillMaxWidth().height(26.dp))
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(text = if (core == null) "---MHz" else if (core.online) "${core.curFreqMhz}MHz" else "Offline", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1)
                                    Text(text = if (core == null) "---~---" else "${core.minFreqMhz}~${core.maxFreqMhz}", fontSize = 9.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1)
                                }
                            }
                        }
                        if (rowIdx < rows - 1) Spacer(modifier = Modifier.height(10.dp))
                    }
                }
            }
        }

        item(key = "bottom_row") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Card(modifier = Modifier.weight(1f)) {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(14.dp)) {
                        val wStr = if (s.bypass.bypassActive && s.bypass.cableDrawW > 0f) String.format("%.2fW (USB)", s.bypass.cableDrawW) else String.format("%.2fW", abs(s.powerWatts))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            PerfCatIcon(PcIcon.POWER, if (s.bypass.bypassActive) green else amber, size = 15.dp)
                            Text(text = wStr, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = if (s.bypass.bypassActive) green else MiuixTheme.colorScheme.onSurface)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            PerfCatIcon(PcIcon.BATTERY, green, size = 15.dp)
                            Text(text = String.format("%d%% · %.2fV", s.batteryPercent, s.batteryVoltageV), fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            val tCol = tempLevelColor(s.thermals.batteryC)
                            PerfCatIcon(PcIcon.THERMO, tCol, size = 15.dp)
                            Text(text = String.format("%.1f°C (%s)", s.thermals.batteryC, if (s.bypass.bypassActive) "Bypass" else "Bat"), fontSize = 12.5.sp, color = tCol)
                        }
                    }
                }

                Card(modifier = Modifier.weight(1f)) {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                            PerfCatIcon(PcIcon.ANDROID, sky, size = 15.dp)
                            Text(text = "SDK ${Build.VERSION.SDK_INT}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                            val prefix = when { s.privilegeMode == PrivilegeMode.BASIC -> "BSC·"; s.privilegeMode == PrivilegeMode.SHIZUKU -> "SHZ·"; s.privilegeMode == PrivilegeMode.ADB -> "ADB·"; s.nativeEngineActive -> "C·"; else -> "" }
                            Text(text = "$prefix${s.pollLatencyMs}ms", fontSize = 10.sp, color = if (s.pollLatencyMs < 50) green else amber)
                        }
                        val h = s.uptimeSeconds / 3600
                        val m = (s.uptimeSeconds % 3600) / 60
                        val sec = s.uptimeSeconds % 60
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            PerfCatIcon(PcIcon.CLOCK, MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 15.dp)
                            Text(text = String.format("%02d:%02d:%02d", h, m, sec), fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            PerfCatIcon(PcIcon.MEMORY, sky, size = 15.dp)
                            val devTag = chipProfile.deviceMarketingName.takeIf { chipProfile.onlineEnriched && it.isNotBlank() } ?: DeviceCaps.deviceCodename
                            val subLine = if (s.ddrFreqMhz > 0 || s.ufsFreqMhz > 0) "DDR ${s.ddrFreqMhz} · UFS ${s.ufsFreqMhz}" else devTag
                            Text(text = subLine, fontSize = 11.5.sp, color = sky, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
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
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.14f))
    ) {
        if (imgBmp != null) {
            Image(
                bitmap = imgBmp,
                contentDescription = profile.marketingName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Canvas(modifier = Modifier.fillMaxSize().padding(3.dp)) {
                val w = this.size.width
                val h = this.size.height
                val inset = w * 0.16f
                // Pins
                val pinCol = accent.copy(alpha = 0.72f)
                for (i in 0..2) {
                    val p = inset + (w - inset * 2f) * (i + 0.5f) / 3f
                    drawLine(pinCol, Offset(p, 0f), Offset(p, inset * 0.85f), strokeWidth = 2f)
                    drawLine(pinCol, Offset(p, h - inset * 0.85f), Offset(p, h), strokeWidth = 2f)
                    drawLine(pinCol, Offset(0f, p), Offset(inset * 0.85f, p), strokeWidth = 2f)
                    drawLine(pinCol, Offset(w - inset * 0.85f, p), Offset(w, p), strokeWidth = 2f)
                }
                // Silicon package
                drawRoundRect(
                    color = accent.copy(alpha = 0.25f),
                    topLeft = Offset(inset, inset),
                    size = Size(w - inset * 2f, h - inset * 2f),
                    cornerRadius = CornerRadius(4f, 4f)
                )
                // Inner die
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

@Composable
private fun ChipDetailDialog(
    profile: ChipProfile,
    rawSocDisplay: String,
    gpuRenderer: String,
    onlineEnabled: Boolean,
    onDismiss: () -> Unit,
    onToggleOnline: (Boolean) -> Unit,
    onRefresh: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ChipBadgeArtwork(profile = profile, size = 56.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile.marketingName.ifBlank { rawSocDisplay },
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$rawSocDisplay${if (profile.processNode.isNotBlank()) " · ${profile.processNode}" else ""}",
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        if (profile.deviceMarketingName.isNotBlank()) {
                            Text(
                                text = profile.deviceMarketingName,
                                fontSize = 11.5.sp,
                                color = Color(0xFF38BDF8)
                            )
                        }
                    }
                }
                Text(
                    text = "GPU: $gpuRenderer\nStatus: ${profile.statusText}",
                    fontSize = 11.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                MiuixSwitchRow(
                    title = "Online Chip DB & Images (Opt-In)",
                    summary = "Fetches marketing names & chip images (cached locally; zero traffic when OFF)",
                    checked = onlineEnabled,
                    onCheckedChange = onToggleOnline
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (onlineEnabled) {
                        PillButton(text = if (profile.loading) "Syncing..." else "Refresh", active = true, enabled = !profile.loading, modifier = Modifier.weight(1f)) {
                            onRefresh()
                        }
                    }
                    PillButton(text = "Close", modifier = Modifier.weight(1f)) { onDismiss() }
                }
            }
        }
    }
}
