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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun MonitorsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val scope = rememberCoroutineScope()
    val isRecording by PerfCatApp.instance.recorder.isRecording.collectAsState()
    val live by PerfCatApp.instance.repository.telemetry.collectAsState()
    val isBasic = live.privilegeMode == PrivilegeMode.BASIC

    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var classical by remember { mutableStateOf(prefs.overlayClassical) }
    var afterburner by remember { mutableStateOf(prefs.overlayAfterburner) }
    var proc by remember { mutableStateOf(prefs.overlayProcess) }
    var thread by remember { mutableStateOf(prefs.overlayThread) }
    var mini by remember { mutableStateOf(prefs.overlayMini) }
    var fpsPill by remember { mutableStateOf(prefs.overlayFpsPill) }
    var temp by remember { mutableStateOf(prefs.overlayTemp) }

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
            title = "Choose Monitor",
            onBack = onBack,
            trailing = {
                PillButton(text = "Hide All") {
                    prefs.disableAllOverlays()
                    classical = false; afterburner = false; proc = false; thread = false; mini = false; fpsPill = false; temp = false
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
                                text = "MSI Afterburner OSD, Classical, Mini, Temperature & FPS Recorder Pill all work without root or Shizuku using Android Choreographer + Battery/RAM/CPU sensors. Process & Thread monitors require Shizuku or Root.",
                                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            }
            item(key = "monitors_list") {
                SmallTitle(text = "Floating Hover Windows (Drag anywhere · Tap Classical to expand)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MonitorRow(PcIcon.OVERVIEW, Color(0xFFF59E0B), "Classical Monitor", "Compact 3-ring pill by default · tap overlay to expand full stats", classical) { v ->
                        classical = v; prefs.overlayClassical = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.CHART, Color(0xFFFF7800), "MSI Afterburner OSD", "RTSS style: GPU, CPU, SOC, BAT, RAM, DDR & OGL/VK FPS · tap to cycle graph", afterburner) { v ->
                        afterburner = v; prefs.overlayAfterburner = v; ensureOverlayAndSync(v)
                    }
                    MonitorRow(PcIcon.PROCESS, Color(0xFF22C55E), "Process Monitor", "Top running processes sorted by live CPU usage", proc) { v ->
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
                    MonitorRow(PcIcon.THERMO, Color(0xFFEF4444), "Temperature Monitor", "Compact sensor box: BAT, CPU, GPU, DDR & SOC °C", temp) { v ->
                        temp = v; prefs.overlayTemp = v; ensureOverlayAndSync(v)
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
