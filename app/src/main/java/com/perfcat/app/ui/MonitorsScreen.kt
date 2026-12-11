package com.perfcat.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.FpsTracker
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.service.OverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

@Composable
fun MonitorsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val scope = rememberCoroutineScope()
    val isRecording by PerfCatApp.instance.recorder.isRecording.collectAsState()
    val repo = PerfCatApp.instance.repository
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isBasic = privMode == PrivilegeMode.BASIC

    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var classical by remember { mutableStateOf(prefs.overlayClassical) }
    var afterburner by remember { mutableStateOf(prefs.overlayAfterburner) }
    var pcHud by remember { mutableStateOf(prefs.overlayPcHud) }
    var colorOs by remember { mutableStateOf(prefs.overlayColorOs) }
    var proc by remember { mutableStateOf(prefs.overlayProcess) }
    var procMgr by remember { mutableStateOf(prefs.overlayProcessMgr) }
    var thread by remember { mutableStateOf(prefs.overlayThread) }
    var mini by remember { mutableStateOf(prefs.overlayMini) }
    var fpsPill by remember { mutableStateOf(prefs.overlayFpsPill) }
    var bugPill by remember { mutableStateOf(prefs.overlayBugPill) }
    var temp by remember { mutableStateOf(prefs.overlayTemp) }

    // Overlay customization states
    var ovScale by remember { mutableFloatStateOf(prefs.overlayScale) }
    var ovTextScale by remember { mutableFloatStateOf(prefs.overlayTextScale) }
    var ovBgAlpha by remember { mutableIntStateOf(prefs.overlayBgAlphaPct) }
    var showGpu by remember { mutableStateOf(prefs.ovShowGpu) }
    var showCpu by remember { mutableStateOf(prefs.ovShowCpu) }
    var showSoc by remember { mutableStateOf(prefs.ovShowSoc) }
    var showBat by remember { mutableStateOf(prefs.ovShowBat) }
    var showRam by remember { mutableStateOf(prefs.ovShowRam) }
    var showDdr by remember { mutableStateOf(prefs.ovShowDdr) }
    var showFps by remember { mutableStateOf(prefs.ovShowFps) }
    var showLow01 by remember { mutableStateOf(prefs.ovShowLow01) }
    var showGraph by remember { mutableStateOf(prefs.ovShowGraph) }

    fun syncLiveCustom() {
        if (prefs.anyOverlayEnabled() && Settings.canDrawOverlays(context)) {
            OverlayService.sync(context)
        }
    }

    fun ensureOverlayAndSync(turningOn: Boolean) {
        if (!turningOn) { OverlayService.sync(context); return }
        if (Settings.canDrawOverlays(context)) {
            canOverlay = true
            OverlayService.sync(context)
            return
        }
        scope.launch(Dispatchers.IO) {
            RootShell.grantOverlayPermissions(context.packageName)
            val grantedNow = Settings.canDrawOverlays(context)
            withContext(Dispatchers.Main) {
                canOverlay = grantedNow
                if (grantedNow) {
                    OverlayService.sync(context)
                } else {
                    Toast.makeText(context, "Grant 'Display over other apps' for PerfCat", Toast.LENGTH_LONG).show()
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "Overlays & Customization",
            onBack = onBack,
            trailing = {
                PillButton(text = "Hide All") {
                    prefs.disableAllOverlays()
                    classical = false; afterburner = false; pcHud = false; colorOs = false; proc = false; procMgr = false; thread = false; mini = false; fpsPill = false; bugPill = false; temp = false
                    OverlayService.sync(context)
                }
            }
        )

        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            if (!canOverlay) {
                item(key = "perm_warn") {
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(text = "Overlay Permission Required", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEAB308))
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(text = "Grant Display Over Other Apps (or tap Auto-Grant via Root/Shizuku) so PerfCat can draw floating monitors.", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!isBasic) {
                                    PillButton(text = "Auto-Grant (Root/Shizuku)", active = true, modifier = Modifier.weight(1f)) { ensureOverlayAndSync(true) }
                                }
                                PillButton(text = "Open Overlay Settings", active = isBasic, modifier = Modifier.weight(1f)) {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                                }
                            }
                        }
                    }
                }
            }

            if (isBasic) {
                item(key = "basic_mon_note") {
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(text = "Basic Mode Active (Choreographer FPS)", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF38BDF8))
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "MSI Afterburner OSD, ColorOS Game Pill, PC Stack HUD, Classical, Mini, Temperature & FPS Recorder Pill all work without root or Shizuku. Process & Thread monitors require Shizuku or Root.",
                                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            }

            item(key = "monitors_list") {
                SmallTitle(text = "Floating Hover Windows (Drag anywhere)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MonitorRow(PcIcon.CHART, Color(0xFFFF7800), "MSI Afterburner OSD", "RTSS style with 0.1% Low, OpenGLES/Vulkan & graph · tap to cycle style", afterburner) { v ->
                        afterburner = v; prefs.overlayAfterburner = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.FPS_PILL, Color(0xFF26D07C), "ColorOS Game Pill", "Sleek translucent dark capsule: FPS, GPU % & CPU % · tap to cycle style", colorOs) { v ->
                        colorOs = v; prefs.overlayColorOs = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.CHIP, Color(0xFF10B981), "PC Stack HUD (Mobile)", "Vertical desktop-style panel: GPU, SoC/CPU, Power, 0.1% Low & bar graph", pcHud) { v ->
                        pcHud = v; prefs.overlayPcHud = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.OVERVIEW, Color(0xFFF59E0B), "Classical Monitor", "Compact 3-ring pill by default · tap overlay to expand full stats", classical) { v ->
                        classical = v; prefs.overlayClassical = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.PROCESS, Color(0xFF38BDF8), "Process Manager HUD", "Floating top apps card: icons, PID, RAM (MB), CPU & GPU · tap to switch sort", procMgr) { v ->
                        procMgr = v; prefs.overlayProcessMgr = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.PROCESS, Color(0xFF22C55E), "Process Monitor (Compact)", "Compact 6-line text list sorted by live CPU usage", proc) { v ->
                        proc = v; prefs.overlayProcess = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.THREAD, Color(0xFF06B6D4), "Thread Monitor", "Heaviest CPU threads for the foreground app", thread) { v ->
                        thread = v; prefs.overlayThread = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.MINI_BAR, Color(0xFF64748B), "Mini Monitor", "Slim floating top bar: CPU %, GPU %, FPS & W", mini) { v ->
                        mini = v; prefs.overlayMini = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.FPS_PILL, Color(0xFFEAB308), "FPS Recorder Pill", "Live SurfaceFlinger FPS — tap in-game to start/stop recording", fpsPill) { v ->
                        fpsPill = v; prefs.overlayFpsPill = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.FPS_PILL, Color(0xFFA855F7), "Bug Recorder Pill (API & FPS)", "Tap in-game to save misdetection logs to /sdcard/PerfCat/Logs/ (configure in Settings)", bugPill) { v ->
                        bugPill = v; prefs.overlayBugPill = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.THERMO, Color(0xFFEF4444), "Temperature Monitor", "Compact sensor box: BAT, CPU, GPU, DDR & SOC °C", temp) { v ->
                        temp = v; prefs.overlayTemp = v; ensureOverlayAndSync(v)
                    }
                }
            }

            item(key = "custom_appearance") {
                SmallTitle(text = "Overlay Size, Text & Transparency")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Overlay overall size
                        Column {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(text = "Overlay Size", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
                                Text(text = "${(ovScale * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary)
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                                listOf(0.75f to "XS", 0.88f to "S", 1.0f to "M", 1.15f to "L", 1.35f to "XL").forEach { (v, lbl) ->
                                    PillButton(text = lbl, active = abs(ovScale - v) < 0.04f, modifier = Modifier.weight(1f)) {
                                        ovScale = v; prefs.overlayScale = v; syncLiveCustom()
                                    }
                                }
                            }
                        }

                        // Text size
                        Column {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(text = "Text Size", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
                                Text(text = "${(ovTextScale * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary)
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                                listOf(0.80f to "80%", 0.90f to "90%", 1.0f to "100%", 1.15f to "115%", 1.30f to "130%").forEach { (v, lbl) ->
                                    PillButton(text = lbl, active = abs(ovTextScale - v) < 0.04f, modifier = Modifier.weight(1f)) {
                                        ovTextScale = v; prefs.overlayTextScale = v; syncLiveCustom()
                                    }
                                }
                            }
                        }

                        // Background Opacity / Transparency
                        Column {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(text = "Background Opacity", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
                                Text(
                                    text = if (ovBgAlpha == 0) "Transparent (0%)" else "$ovBgAlpha%",
                                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                                listOf(0 to "0%", 30 to "30%", 60 to "60%", 88 to "88%", 100 to "100%").forEach { (v, lbl) ->
                                    PillButton(text = lbl, active = abs(ovBgAlpha - v) <= 5, modifier = Modifier.weight(1f)) {
                                        ovBgAlpha = v; prefs.overlayBgAlphaPct = v; syncLiveCustom()
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "custom_stats") {
                SmallTitle(text = "Displayed Overlay Stats (Afterburner & PC Stack HUD)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixSwitchRow("GPU Stats", "GPU temperature, utilization % and frequency MHz", showGpu) { v ->
                        showGpu = v; prefs.ovShowGpu = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("CPU Stats", "CPU temperature, utilization % and top cluster clock", showCpu) { v ->
                        showCpu = v; prefs.ovShowCpu = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("SoC Temperature", "System-on-chip / thermal zone temperature row", showSoc) { v ->
                        showSoc = v; prefs.ovShowSoc = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("Battery & Power (W)", "Battery temp, percentage and live wattage draw", showBat) { v ->
                        showBat = v; prefs.ovShowBat = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("RAM Usage", "Used memory (MB) and RAM percentage", showRam) { v ->
                        showRam = v; prefs.ovShowRam = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("DDR Clock", "Live LPDDR speed MHz and DDR temperature", showDdr) { v ->
                        showDdr = v; prefs.ovShowDdr = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("FPS, API & Frametime", "Live FPS, OpenGLES/Vulkan badge, resolution & ms", showFps) { v ->
                        showFps = v; prefs.ovShowFps = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("0.1% Low FPS", "Show live 0.1% low frame rate in Afterburner & PC HUD", showLow01) { v ->
                        showLow01 = v; prefs.ovShowLow01 = v; syncLiveCustom()
                    }
                    MiuixSwitchRow("Frametime Graph", "Enable live frametime line/bar graph at bottom of HUD", showGraph) { v ->
                        showGraph = v; prefs.ovShowGraph = v; syncLiveCustom()
                    }
                    Box(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp)) {
                        PillButton(text = "Reset Overlay Defaults", modifier = Modifier.fillMaxWidth()) {
                            prefs.resetOverlayCustomization()
                            ovScale = 1.0f; ovTextScale = 1.0f; ovBgAlpha = 88
                            showGpu = true; showCpu = true; showSoc = true; showBat = true
                            showRam = true; showDdr = true; showFps = true; showLow01 = true; showGraph = true
                            syncLiveCustom()
                            Toast.makeText(context, "Overlay customization reset", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }

            item(key = "rec_quick") {
                SmallTitle(text = "FPS Session Recorder")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = if (isRecording) "Recording active in background" else "Tap the floating FPS Recorder pill in any game, or toggle manually below.",
                            fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        PillButton(
                            text = if (isRecording) "Stop FPS Recording" else "Start Recording Now",
                            active = true,
                            accentColor = if (isRecording) Color(0xFFEF4444) else MiuixTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val snap = PerfCatApp.instance.repository.telemetry.value
                            if (isRecording) {
                                PerfCatApp.instance.recorder.stopRecording()
                                Toast.makeText(context, "Session saved to FrameRate Stats", Toast.LENGTH_SHORT).show()
                            } else {
                                scope.launch {
                                    val pkg = snap.foregroundPackage.ifBlank {
                                        withContext(Dispatchers.IO) { FpsTracker.resolveForegroundPackageNow() }
                                    }.ifBlank { "unknown.app" }
                                    val (api, res) = withContext(Dispatchers.IO) { FpsTracker.resolveRenderMetaNow(pkg) }
                                    PerfCatApp.instance.recorder.startRecording(
                                        pkg, snap.socName,
                                        snap.graphicsApi.ifBlank { api },
                                        snap.renderResolution.ifBlank { res }
                                    )
                                    Toast.makeText(context, "Recording started ($pkg)", Toast.LENGTH_SHORT).show()
                                    OverlayService.sync(context)
                                }
                                return@PillButton
                            }
                            OverlayService.sync(context)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MonitorRow(icon: PcIcon, badgeColor: Color, title: String, desc: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onToggle(!checked) }.padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(badgeColor)) {
            PerfCatIcon(icon, Color.White, size = 19.dp)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
            Text(text = desc, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onToggle)
    }
}
