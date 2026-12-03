package com.perfcat.app.ui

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.perfcat.app.PerfCatApp
import com.perfcat.app.data.AppUpdateInfo
import com.perfcat.app.data.BatteryStatsEngine
import com.perfcat.app.data.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

private fun fmtCompactDur(sec: Long): String {
    val s = sec.coerceAtLeast(0L)
    val h = s / 3600L
    val m = (s % 3600L) / 60L
    val rem = s % 60L
    return when {
        h > 0L -> "${h}h ${m}m"
        m > 0L -> "${m}m ${rem}s"
        else -> "${rem}s"
    }
}

/**
 * Kernel-Level Charging Statistics Screen (matching Scene Charging Stats):
 * - True kernel decimal battery % ring (`68.4%`), cycle count, mAh / Wh capacity
 * - Status, Temp, Voltage, Cumulative Energy (+Wh), Live & USB Power
 * - 3 live charts: Power / Time, Capacity / Time, Temperature / Time
 */
@Composable
fun ChargingStatsScreen(
    onBack: () -> Unit,
    onOpenPowerStats: () -> Unit,
    onOpenChargeControl: () -> Unit
) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val live by repo.telemetry.collectAsState()
    val stats by BatteryStatsEngine.stats.collectAsState()
    var showCalibDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { BatteryStatsEngine.ensureLoaded(context) }
    }

    if (showCalibDialog) {
        CurrentCalibrationDialog(onDismiss = { showCalibDialog = false })
    }

    val sky = Color(0xFF38BDF8)
    val blue = Color(0xFF0A84FF)
    val truePct = if (live.batteryTruePercent > 0.1f) live.batteryTruePercent else live.batteryPercent.toFloat()
    val nomMah = when {
        live.batteryDesignMah > 500 -> live.batteryDesignMah
        live.batteryFullMah > 500 -> live.batteryFullMah
        else -> 5000
    }
    val nomWh = nomMah * 3.86f / 1000f

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "Charging Stats",
            onBack = onBack,
            trailing = {
                PillButton(text = "Reset") {
                    BatteryStatsEngine.clearChargingStats(context)
                    Toast.makeText(context, "Charging curve cleared", Toast.LENGTH_SHORT).show()
                }
            }
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "chg_hero") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Card(modifier = Modifier.weight(1f)) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth().padding(14.dp)
                        ) {
                            RingGauge(
                                progress = truePct,
                                ringColor = blue,
                                centerText = String.format(Locale.US, "%.1f%%", truePct),
                                size = 96.dp,
                                strokeWidth = 10.dp
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            val cycTxt = if (live.batteryCycleCount >= 0) "${live.batteryCycleCount} cyc · " else ""
                            Text(
                                text = "${cycTxt}${nomMah}mAh (≈${String.format(Locale.US, "%.1f", nomWh)}Wh)",
                                fontSize = 11.sp,
                                color = sky,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = live.bypass.reportedStatus.ifBlank { if (live.bypass.chargerPlugged) "Charging" else "Discharging" },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(text = String.format(Locale.US, "%.1f°C", live.thermals.batteryC), fontSize = 12.sp, color = tempLevelColor(live.thermals.batteryC))
                                    Text(text = String.format(Locale.US, "%.3fV", live.batteryVoltageV), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                }
                            }
                        }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = String.format(Locale.US, "Sum +%.2fWh", stats.chargingEnergyWh),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                            }
                        }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%.2fW", live.powerWatts),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (live.powerWatts > 0f) Color(0xFF22C55E) else sky
                                )
                                val usbStr = if (live.bypass.cableDrawW > 0.1f) String.format(Locale.US, "USB %.1fW", live.bypass.cableDrawW) else "USB —"
                                Text(text = usbStr, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }
                }
            }

            val pts = stats.chargingPoints
            val durMs = (stats.chargingDurationSec * 1000L).coerceAtLeast(1000L)

            if (pts.isEmpty()) {
                item(key = "chg_empty") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(text = "Waiting for charging session data", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                            Text(
                                text = "Plug in your charger while PerfCat (or Guardian Daemon / Floating Monitor) is running to populate Power/Time, Capacity/Time, and Temperature/Time curves.",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            } else {
                item(key = "chg_power") {
                    val pwVals = pts.map { it.powerW }
                    val maxW = maxOf(10f, ceil(((pwVals.maxOrNull() ?: 10f) + 5f) / 10f) * 10f)
                    ChartCard(
                        title = "Power / Time",
                        legend = String.format(Locale.US, "PEAK %.1fW · AVG %.1fW · %s", pwVals.maxOrNull() ?: 0f, pwVals.average().toFloat(), fmtCompactDur(stats.chargingDurationSec)),
                        series = listOf(ChartSeries("Power (W)", pwVals, blue)),
                        leftRange = 0f to maxW,
                        rightRange = null,
                        durationMs = durMs
                    )
                }
                item(key = "chg_cap") {
                    val capVals = pts.map { it.truePercent }
                    ChartCard(
                        title = "Capacity / Time",
                        legend = String.format(Locale.US, "START %.1f%% → NOW %.1f%% (Kernel Fuel Gauge)", capVals.first(), capVals.last()),
                        series = listOf(ChartSeries("Capacity (%)", capVals, blue)),
                        leftRange = 0f to 100f,
                        rightRange = null,
                        durationMs = durMs
                    )
                }
                item(key = "chg_temp") {
                    val tVals = pts.map { it.tempC }
                    val maxT = maxOf(50f, ceil(((tVals.maxOrNull() ?: 40f) + 4f) / 5f) * 5f)
                    ChartCard(
                        title = "Temperature / Time",
                        legend = String.format(Locale.US, "MIN %.1f°C · MAX %.1f°C · AVG %.1f°C", tVals.minOrNull() ?: 0f, tVals.maxOrNull() ?: 0f, tVals.average().toFloat()),
                        series = listOf(ChartSeries("Bat °C", tVals, blue)),
                        leftRange = 20f to maxT,
                        rightRange = null,
                        durationMs = durMs,
                        height = 155.dp
                    )
                }
            }

            item(key = "chg_links") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(text = "Quick Tools", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            PillButton(text = "Unit Calibration", modifier = Modifier.weight(1f)) { showCalibDialog = true }
                            PillButton(text = "Power Stats", modifier = Modifier.weight(1f)) { onOpenPowerStats() }
                            PillButton(text = "Charge Ctrl", active = true, accentColor = blue, modifier = Modifier.weight(1f)) { onOpenChargeControl() }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Battery & Power Consumption Monitor Screen (matching Scene Power Stats):
 * - Discharge Capacity/Time curve + exact 2-decimal kernel % (`68.25%`)
 * - 3-column summary: Avg Power (W), Elapsed Time, Theoretical Remaining Time
 * - Per-app foreground power consumption scenes (avg W, avg/max temp, active time)
 */
@Composable
fun PowerStatsScreen(
    onBack: () -> Unit,
    onOpenChargingStats: () -> Unit,
    onOpenChargeControl: () -> Unit
) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val live by repo.telemetry.collectAsState()
    val stats by BatteryStatsEngine.stats.collectAsState()
    var showCalibDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { BatteryStatsEngine.ensureLoaded(context) }
    }

    if (showCalibDialog) {
        CurrentCalibrationDialog(onDismiss = { showCalibDialog = false })
    }

    val blue = Color(0xFF0A84FF)
    val sky = Color(0xFF38BDF8)
    val truePct = if (live.batteryTruePercent > 0.1f) live.batteryTruePercent else live.batteryPercent.toFloat()
    val fullMah = when {
        live.batteryFullMah > 500 -> live.batteryFullMah
        live.batteryDesignMah > 500 -> live.batteryDesignMah
        else -> 5000
    }
    val remWh = (fullMah * (truePct / 100f)) * 3.86f / 1000f
    val avgW = stats.dischargeAvgPowerW
    val estRemSec = if (avgW > 0.25f) ((remWh / avgW) * 3600f).toLong().coerceIn(60L, 99L * 3600L) else 0L

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "Power Monitor",
            onBack = onBack,
            trailing = {
                PillButton(text = "Clear") {
                    BatteryStatsEngine.clearPowerStats(context)
                    Toast.makeText(context, "Cleared power monitor history", Toast.LENGTH_SHORT).show()
                }
            }
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "pwr_chart_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Statistics",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = String.format(Locale.US, "%.2f%%", truePct),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = sky
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        val disPts = stats.dischargePoints
                        if (disPts.size >= 2) {
                            TelemetryChart(
                                series = listOf(ChartSeries("Capacity %", disPts.map { it.truePercent }, blue)),
                                leftRange = 0f to 100f,
                                rightRange = null,
                                totalDurationMs = (stats.dischargeDurationSec * 1000L).coerceAtLeast(1000L),
                                modifier = Modifier.fillMaxWidth().height(160.dp)
                            )
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxWidth().height(110.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                            ) {
                                Text(
                                    text = "Collecting live discharge curve...",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text(text = String.format(Locale.US, "%.1fWh", remWh), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            Text(text = String.format(Locale.US, "%.1f°C", live.thermals.batteryC), fontSize = 12.sp, color = tempLevelColor(live.thermals.batteryC))
                            Text(text = String.format(Locale.US, "%.3fV", live.batteryVoltageV), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            Text(text = live.bypass.reportedStatus.ifBlank { "Discharging" }, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }
            }

            item(key = "pwr_kpis") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 8.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                            Text(text = String.format(Locale.US, "%.2fW", avgW), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = blue)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(text = "Avg Power", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                            Text(text = fmtCompactDur(stats.dischargeDurationSec), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = blue)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(text = "Tracked Time", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (estRemSec > 0L) fmtCompactDur(estRemSec) else "—",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = blue
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(text = "Est. Battery", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }
            }

            item(key = "app_scenes_hdr") {
                SmallTitle(text = "App Power Scenes (${stats.appScenes.size})")
            }

            if (stats.appScenes.isEmpty()) {
                item(key = "app_scenes_empty") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Switch between apps while floating monitors or Guardian Daemon are active to track per-app average wattage and peak battery temperature.",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                items(stats.appScenes, key = { it.packageName }) { scene ->
                    val appLabel = remember(scene.packageName) {
                        if (scene.packageName == "android") "Android System"
                        else try {
                            val pm = context.packageManager
                            pm.getApplicationLabel(pm.getApplicationInfo(scene.packageName, 0)).toString()
                        } catch (_: Throwable) {
                            scene.packageName.substringAfterLast('.')
                        }
                    }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(12.dp)
                        ) {
                            SessionAppIcon(packageName = scene.packageName, contentDesc = appLabel, boxSize = 38.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = appLabel,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = String.format(Locale.US, "AVG: %.2fW, %.0f°C  ·  MAX: %.0f°C", scene.avgPowerW, scene.avgTempC, scene.maxTempC),
                                    fontSize = 11.5.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                            Text(
                                text = fmtCompactDur(scene.durationSec),
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            }

            item(key = "pwr_links") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(text = "Quick Tools", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            PillButton(text = "Unit Calibration", modifier = Modifier.weight(1f)) { showCalibDialog = true }
                            PillButton(text = "Charging Stats", modifier = Modifier.weight(1f)) { onOpenChargingStats() }
                            PillButton(text = "Charge Ctrl", active = true, accentColor = blue, modifier = Modifier.weight(1f)) { onOpenChargeControl() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CurrentCalibrationDialog(onDismiss: () -> Unit) {
    val prefs = PerfCatApp.instance.prefs
    val repo = PerfCatApp.instance.repository
    var scaleMode by remember { mutableIntStateOf(prefs.batCurrentScaleMode) }
    var invertSign by remember { mutableStateOf(prefs.batCurrentInvertSign) }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text = "Current Unit Calibration", fontSize = 16.5.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                Text(
                    text = "If wattage looks 1000x too small/large or shows the wrong +/- sign on your kernel, calibrate the fuel-gauge current unit here.",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(0 to "Auto", 1 to "Force µA", 2 to "Force mA").forEach { (mode, lbl) ->
                        PillButton(text = lbl, active = scaleMode == mode, modifier = Modifier.weight(1f)) {
                            scaleMode = mode
                            prefs.batCurrentScaleMode = mode
                            repo.triggerImmediateRefresh()
                        }
                    }
                }
                MiuixSwitchRow(
                    title = "Invert Current Sign (+/-)",
                    summary = "Flips positive/negative mA and W reporting for reversed kernels",
                    checked = invertSign
                ) {
                    invertSign = it
                    prefs.batCurrentInvertSign = it
                    repo.triggerImmediateRefresh()
                }
                PillButton(text = "Done", active = true, modifier = Modifier.fillMaxWidth()) { onDismiss() }
            }
        }
    }
}

/** Reusable Miuix GitHub Update Prompt + Direct APK Download & Package Installer Dialog. */
@Composable
fun UpdatePromptDialog(
    info: AppUpdateInfo,
    onDismiss: () -> Unit,
    onSkipVersion: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(info.apkSizeBytes) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var statusMsg by remember { mutableStateOf("") }

    val pct = if (totalBytes > 0L) ((downloadedBytes * 100f) / totalBytes.toFloat()).coerceIn(0f, 100f) else 0f

    Dialog(onDismissRequest = { if (!downloading) onDismiss() }) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (info.updateAvailable) "PerfCat ${info.latestTag} Available" else "PerfCat is Up to Date",
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Installed v${info.currentVersion} → Latest ${info.latestTag} · ABI: ${info.matchedAbi}",
                            fontSize = 11.5.sp,
                            color = Color(0xFF38BDF8)
                        )
                    }
                }

                if (info.releaseNotes.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = info.releaseNotes.take(420),
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (downloading) {
                    LinearMeterBar(progress = pct, color = Color(0xFF38BDF8), modifier = Modifier.fillMaxWidth())
                    val dlMb = downloadedBytes / (1024f * 1024f)
                    val totMb = if (totalBytes > 0L) totalBytes / (1024f * 1024f) else 0f
                    Text(
                        text = if (totMb > 0f) String.format(Locale.US, "Downloading %s (%.1f / %.1f MB · %.0f%%)", info.apkName, dlMb, totMb, pct)
                        else String.format(Locale.US, "Downloading %s (%.1f MB)...", info.apkName, dlMb),
                        fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }

                if (statusMsg.isNotBlank()) {
                    Text(text = statusMsg, fontSize = 11.5.sp, color = Color(0xFFEAB308))
                }

                if (info.apkDownloadUrl.isNotBlank()) {
                    val readyFile = downloadedApk
                    PillButton(
                        text = when {
                            downloading -> "Downloading APK..."
                            readyFile != null -> "Install ${info.latestTag} APK"
                            else -> "Download & Install (${info.matchedAbi})"
                        },
                        active = true,
                        accentColor = Color(0xFF22C55E),
                        enabled = !downloading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (readyFile != null && readyFile.exists()) {
                            val (_, msg) = UpdateChecker.launchApkInstaller(context, readyFile)
                            statusMsg = msg
                        } else {
                            downloading = true
                            statusMsg = ""
                            scope.launch(Dispatchers.IO) {
                                val (file, err) = UpdateChecker.downloadApk(context, info) { dl, tot ->
                                    downloadedBytes = dl
                                    totalBytes = tot
                                }
                                withContext(Dispatchers.Main) {
                                    downloading = false
                                    if (file != null) {
                                        downloadedApk = file
                                        val (_, msg) = UpdateChecker.launchApkInstaller(context, file)
                                        statusMsg = msg
                                    } else {
                                        statusMsg = err ?: "Download failed"
                                    }
                                }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(text = "GitHub Page", enabled = !downloading, modifier = Modifier.weight(1f)) {
                        openExternalUrl(context, info.releasePageUrl)
                    }
                    if (onSkipVersion != null && info.updateAvailable) {
                        PillButton(text = "Skip", enabled = !downloading, modifier = Modifier.weight(0.75f)) {
                            onSkipVersion()
                            onDismiss()
                        }
                    }
                    PillButton(text = "Later", enabled = !downloading, modifier = Modifier.weight(0.75f)) {
                        onDismiss()
                    }
                }
            }
        }
    }
}
