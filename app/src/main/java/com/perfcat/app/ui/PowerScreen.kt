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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.runtime.LaunchedEffect
import com.perfcat.app.root.BypassController
import com.perfcat.app.root.UniversalChargeController
import com.perfcat.app.root.UniversalChargeState
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.service.PerfCatDaemonService
import com.perfcat.app.util.BatteryOptHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun PowerScreen(isVisible: Boolean = true) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    var s by remember { mutableStateOf(repo.telemetry.value) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            repo.telemetry.collect { s = it }
        }
    }
    val daemon by PerfCatDaemonService.status.collectAsState()
    val b = s.bypass

    var busy by remember { mutableStateOf(false) }
    var bypassDesired by remember(b.bypassActive, daemon.bypassArmed) { mutableStateOf(prefs.bypassDesired) }
    var daemonEnabled by remember(daemon.running) { mutableStateOf(prefs.daemonEnabled) }
    var batOptIgnored by remember { mutableStateOf(true) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            batOptIgnored = withContext(Dispatchers.IO) {
                BatteryOptHelper.isIgnoringBatteryOptimizations(context)
            }
        }
    }

    var spoofStatus by remember { mutableStateOf(prefs.bypassSpoofStatus) }
    var spoofCurrent by remember { mutableStateOf(prefs.bypassSpoofCurrent) }
    var curSignNeg by remember { mutableStateOf(prefs.bypassCurrentSignNegative) }
    var autoUnplug by remember { mutableStateOf(prefs.bypassAutoUnplug) }
    var threshEnabled by remember { mutableStateOf(prefs.bypassThresholdEnabled) }
    var threshPct by remember { mutableIntStateOf(prefs.bypassThresholdPct) }

    var limitEnabled by remember { mutableStateOf(prefs.chargeLimitEnabled) }
    var limitPct by remember { mutableIntStateOf(prefs.chargeLimitPct) }

    val green = Color(0xFF22C55E)
    val amber = Color(0xFFEAB308)
    val danger = Color(0xFFEF4444)

    val duchampUnlocked = s.privilegeMode == PrivilegeMode.ROOT && DeviceCaps.isDuchamp

    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
        if (!duchampUnlocked) {
            val isGenericRoot = s.privilegeMode == PrivilegeMode.ROOT && !DeviceCaps.isDuchamp
            if (isGenericRoot) {
                item(key = "univ_charge_ctrl") {
                    var uReload by remember { mutableIntStateOf(0) }
                    var uState by remember { mutableStateOf(UniversalChargeState()) }
                    var uBusy by remember { mutableStateOf(false) }
                    var uLimitOn by remember { mutableStateOf(prefs.universalChargeLimitEnabled) }
                    var uLimitPct by remember { mutableIntStateOf(prefs.universalChargeLimitPct) }

                    LaunchedEffect(uReload, isVisible, s.batteryPercent, b.chargerPlugged) {
                        uState = withContext(Dispatchers.IO) { UniversalChargeController.readState(prefs) }
                    }

                    SmallTitle(text = "Universal Charge Control (${DeviceCaps.deviceCodename})")
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!uState.supported) {
                                Text(text = "No Writable Charge Pause Node Detected", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = amber)
                                Text(
                                    text = "Probed standard Qualcomm, MediaTek, Samsung, OnePlus/OPPO & Pixel sysfs charge switches. Your kernel does not expose a writable pause node.",
                                    fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier.size(10.dp).clip(CircleShape)
                                            .background(if (uState.chargingPaused) green else if (b.chargerPlugged) amber else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (uState.chargingPaused) "CHARGING PAUSED (BYPASS)" else "NORMAL CHARGING",
                                            fontSize = 15.5.sp, fontWeight = FontWeight.Bold,
                                            color = if (uState.chargingPaused) green else MiuixTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "${uState.nodeLabel} · ${uState.nodePath}",
                                            fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                    }
                                }
                                PillButton(
                                    text = if (uBusy) "Applying..." else if (uState.chargingPaused) "Resume Normal Charging" else "Pause Charging (Universal Bypass)",
                                    active = true,
                                    accentColor = if (uState.chargingPaused) danger else green,
                                    enabled = !uBusy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    uBusy = true
                                    val wantPause = !uState.chargingPaused
                                    scope.launch(Dispatchers.IO) {
                                        val (_, msg) = UniversalChargeController.setChargingPaused(wantPause)
                                        withContext(Dispatchers.Main) {
                                            uBusy = false
                                            uReload++
                                            repo.triggerImmediateRefresh()
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        }
                        if (uState.supported) {
                            MiuixSwitchRow(
                                title = "Auto Charge Limit ($uLimitPct%)",
                                summary = "Automatically pauses charging at $uLimitPct% and resumes below ${uLimitPct - 3}%",
                                checked = uLimitOn
                            ) { v ->
                                uLimitOn = v
                                prefs.universalChargeLimitEnabled = v
                                if (!v) {
                                    scope.launch(Dispatchers.IO) {
                                        UniversalChargeController.setChargingPaused(false)
                                        withContext(Dispatchers.Main) { uReload++ }
                                    }
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                            ) {
                                listOf(75, 80, 85, 90, 95).forEach { pct ->
                                    PillButton(text = "$pct%", active = uLimitPct == pct, modifier = Modifier.weight(1f)) {
                                        uLimitPct = pct
                                        prefs.universalChargeLimitPct = pct
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item(key = "power_locked") {
                    SmallTitle(text = "Power & Charge Controls")
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val title = when {
                                s.privilegeMode == PrivilegeMode.BASIC -> "Basic Mode · Live Battery Monitor"
                                s.privilegeMode == PrivilegeMode.SHIZUKU -> "Charge Controls Disabled in Shizuku Mode"
                                s.privilegeMode == PrivilegeMode.ADB -> "Charge Controls Disabled in ADB Mode"
                                else -> "Root Access Required"
                            }
                            val body = when {
                                s.privilegeMode == PrivilegeMode.BASIC ->
                                    "Running without root or Shizuku. Live battery level, voltage, temperature, current & wattage are shown below. Grant Root to unlock Universal Charge Control (or full Bypass Suite on duchamp)."
                                else ->
                                    "Sysfs charge pause / Bypass Charging requires Root (su) and is disabled in Shizuku mode."
                            }
                            Text(text = title, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = amber)
                            Text(text = body, fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }
            }
            item(key = "bat_health_ro") {
                SmallTitle(text = "Live Battery Telemetry")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow("Status", b.reportedStatus)
                    MiuixValueRow("Level", "${s.batteryPercent}%")
                    MiuixValueRow("Voltage", String.format("%.3f V", s.batteryVoltageV))
                    MiuixValueRow("Temperature", String.format("%.1f °C", s.thermals.batteryC))
                    MiuixValueRow("Current", "${s.batteryCurrentMa} mA")
                    MiuixValueRow("Power Flow", String.format("%.2f W", s.powerWatts))
                }
            }
            return@LazyColumn
        }

        // 1. BYPASS CHARGING TOOLBOX
        item(key = "bypass_hero") {
            SmallTitle(text = "Bypass Charging Toolbox (Duchamp)")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier.size(10.dp).clip(CircleShape)
                                .background(
                                    when {
                                        b.bypassActive -> green
                                        bypassDesired || b.chargerPlugged -> amber
                                        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            val titleStr = when {
                                b.bypassActive -> "Bypass Active (Guarded)"
                                bypassDesired && !b.chargerPlugged -> "Bypass Armed · Waiting for Charger"
                                else -> "Normal Charging"
                            }
                            Text(text = titleStr, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                            Text(text = "${if (b.chargerPlugged) "Charger plugged" else "Unplugged"} · Reported: ${b.reportedStatus} (${if (b.statusSpoofMounted) "spoofed" else "real"})", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    val batState = when {
                        b.realCurrentMa < -50 -> "charging"
                        b.realCurrentMa > 50 -> "discharging"
                        else -> "idle"
                    }
                    val cableLine = if (b.chargerPlugged && b.cableCurrentMa > 0) {
                        String.format("%d mA @ %.2fV = %.2fW (peak %.2fW)", b.cableCurrentMa, b.cableVoltageV, b.cableDrawW, b.cablePeakW)
                    } else "n/a (readable in bypass)"
                    val telemetryText = buildString {
                        appendLine(String.format("Battery    : %d%%   %.2fV   %.1f°C", s.batteryPercent, s.batteryVoltageV, s.thermals.batteryC))
                        appendLine("Current    : ${b.realCurrentMa} mA ($batState)${if (b.currentSpoofMounted) " [bms]" else ""}")
                        if (b.spoofedCurrentMa != null) appendLine("Apps see   : ${b.spoofedCurrentMa} mA (spoofed cable draw)")
                        appendLine("Cable draw : $cableLine")
                        appendLine("Counter    : ${b.chargeCounterUah} uAh")
                        append("Node       : ${b.currentNodeUa} (normal = ${b.savedNormalUa})")
                    }

                    Box(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)).padding(12.dp)
                    ) { Text(text = telemetryText, fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.9f)) }

                    Spacer(modifier = Modifier.height(12.dp))

                    val isOnOrArmed = b.bypassActive || bypassDesired
                    val btnColor = when {
                        busy -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.25f)
                        isOnOrArmed -> danger
                        else -> MiuixTheme.colorScheme.primary
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(btnColor)
                            .clickable(enabled = !busy) {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    if (BypassController.isBypassActive() || prefs.bypassDesired) {
                                        prefs.bypassDesired = false
                                        BypassController.disableBypass()
                                    } else {
                                        val ok = BypassController.enableBypass(prefs)
                                        if (ok) {
                                            prefs.bypassDesired = true
                                            prefs.daemonEnabled = true
                                        }
                                    }
                                    val msg = BypassController.lastMessage
                                    repo.triggerImmediateRefresh()
                                    withContext(Dispatchers.Main) {
                                        bypassDesired = prefs.bypassDesired
                                        daemonEnabled = prefs.daemonEnabled
                                        PerfCatDaemonService.sync(context)
                                        PerfCatDaemonService.triggerCheck(context)
                                        busy = false
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }.padding(vertical = 13.dp)
                    ) {
                        Text(
                            text = when {
                                busy -> "Applying..."
                                b.bypassActive -> "Disable Bypass (Restore ${b.savedNormalUa})"
                                bypassDesired -> "Disarm Bypass Charging"
                                else -> "Enable Bypass Charging"
                            },
                            fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White
                        )
                    }

                    if (b.message.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(text = b.message, fontSize = 11.5.sp, color = amber)
                    }
                }
            }
        }

        // 2. BACKGROUND GUARDIAN DAEMON & BATTERY OPTIMIZATION
        item(key = "daemon_guard") {
            SmallTitle(text = "Background Daemon & Drift Guard")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(modifier = Modifier.padding(top = 14.dp, start = 14.dp, end = 14.dp, bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier.size(9.dp).clip(CircleShape)
                                .background(if (daemon.running && daemon.rootOk) green else if (daemon.running) amber else danger)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (daemon.running) "Daemon Running · ${daemon.checkCount} checks · ${daemon.driftFixes} fixes" else "Daemon Stopped",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = daemon.lastEvent,
                        fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }

                MiuixSwitchRow(
                    title = "Background Guardian Daemon",
                    summary = "Keeps notification alive & re-enforces bypass if reverted while plugged in",
                    checked = daemonEnabled
                ) { checked ->
                    daemonEnabled = checked
                    prefs.daemonEnabled = checked
                    PerfCatDaemonService.sync(context)
                }

                MiuixValueRow(
                    title = "Battery Optimization",
                    value = if (batOptIgnored) "Unrestricted" else "Optimized",
                    summary = if (batOptIgnored) "Allowed to run freely in background" else "Tap to disable so Android doesn't kill the daemon",
                    valueColor = if (batOptIgnored) green else amber
                ) {
                    if (batOptIgnored) {
                        Toast.makeText(context, "PerfCat is already Unrestricted", Toast.LENGTH_SHORT).show()
                    } else {
                        BatteryOptHelper.requestIgnoreBatteryOptimizations(context)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 4.dp)) {
                    PillButton(text = "Check Daemon Now", active = daemon.running, modifier = Modifier.weight(1f)) {
                        if (!prefs.daemonEnabled) {
                            prefs.daemonEnabled = true
                            daemonEnabled = true
                            PerfCatDaemonService.sync(context)
                        }
                        PerfCatDaemonService.triggerCheck(context)
                        Toast.makeText(context, "Health & bypass guard check triggered", Toast.LENGTH_SHORT).show()
                    }
                    if (!batOptIgnored) {
                        PillButton(text = "Root Whitelist", active = true, accentColor = green, modifier = Modifier.weight(1f)) {
                            scope.launch(Dispatchers.IO) {
                                val ok = BatteryOptHelper.whitelistViaRoot(context)
                                withContext(Dispatchers.Main) {
                                    batOptIgnored = ok
                                    Toast.makeText(context, if (ok) "Whitelisted from Doze" else "Applied via root", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. BYPASS SPOOFING & AUTOMATION
        item(key = "bypass_opts") {
            SmallTitle(text = "Bypass Spoofing & Automation")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                MiuixSwitchRow("Spoof \"Not charging\" status", "tmpfs bind-mount onto battery/status via su -mm", spoofStatus) { checked ->
                    spoofStatus = checked; prefs.bypassSpoofStatus = checked
                    scope.launch(Dispatchers.IO) {
                        if (BypassController.isBypassActive()) {
                            BypassController.setStatusSpoof(checked)
                            repo.triggerImmediateRefresh()
                        }
                    }
                }
                MiuixSwitchRow("Spoof current (cable draw)", "Feeds usb/input_current_now to apps; reads real from bms", spoofCurrent) { checked ->
                    spoofCurrent = checked; prefs.bypassSpoofCurrent = checked
                    scope.launch(Dispatchers.IO) {
                        if (BypassController.isBypassActive()) {
                            BypassController.setCurrentSpoof(checked, curSignNeg)
                            repo.triggerImmediateRefresh()
                        }
                    }
                }
                MiuixSwitchRow("Spoofed current negative sign (-)", "ON = negative (incoming convention), OFF = positive", curSignNeg) { checked ->
                    curSignNeg = checked; prefs.bypassCurrentSignNegative = checked
                }
                MiuixSwitchRow("Auto-restore on unplug", "Restore normal constant_charge_current on unplug", autoUnplug) { checked ->
                    autoUnplug = checked; prefs.bypassAutoUnplug = checked
                }
                MiuixSwitchRow("Bypass Threshold Automation", "Auto-enable at ${if (threshPct == 0) "Immediately" else "$threshPct%"} (2% band)", threshEnabled) { checked ->
                    threshEnabled = checked; prefs.bypassThresholdEnabled = checked
                    if (checked && !prefs.daemonEnabled) {
                        prefs.daemonEnabled = true
                        daemonEnabled = true
                        PerfCatDaemonService.sync(context)
                    }
                    PerfCatDaemonService.triggerCheck(context)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 4.dp)) {
                    listOf(0, 20, 40, 80, 90).forEach { pct ->
                        PillButton(text = if (pct == 0) "Now" else "$pct%", active = threshPct == pct, modifier = Modifier.weight(1f)) {
                            threshPct = pct; prefs.bypassThresholdPct = pct
                            PerfCatDaemonService.triggerCheck(context)
                        }
                    }
                }
            }
        }

        // 4. CHARGING LIMIT CONTROL
        item(key = "charge_limit") {
            SmallTitle(text = "Charging Limit Control (input_suspend)")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                val statusDesc = when {
                    !b.chargeLimitSupported -> "input_suspend not exposed on this kernel"
                    b.chargeLimitSuspended -> "SUSPENDED at $limitPct% (input_suspend=1)"
                    else -> "Charging allowed up to $limitPct% (input_suspend=0)"
                }
                MiuixSwitchRow("Suspend charger input at limit", statusDesc, limitEnabled) { checked ->
                    limitEnabled = checked
                    scope.launch(Dispatchers.IO) {
                        BypassController.setChargeLimitEnabled(prefs, checked)
                        repo.triggerImmediateRefresh()
                        withContext(Dispatchers.Main) { PerfCatDaemonService.triggerCheck(context) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 4.dp)) {
                    listOf(80, 85, 90, 95).forEach { pct ->
                        PillButton(text = "$pct%", active = limitPct == pct, accentColor = green, modifier = Modifier.weight(1f)) {
                            limitPct = pct; prefs.chargeLimitPct = pct
                            PerfCatDaemonService.triggerCheck(context)
                        }
                    }
                }
            }
        }

        // 5. FCC TIERS
        item(key = "fcc_tiers") {
            SmallTitle(text = "Charging Speed Ceiling (FCC Tiers)")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(text = "Applies constant_charge_current ceiling (disable Bypass first)", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(25, 33, 45, 55, 67).forEach { w ->
                            PillButton(text = "${w}W", modifier = Modifier.weight(1f)) {
                                scope.launch(Dispatchers.IO) {
                                    val ok = BypassController.applyChargeWattTier(w)
                                    repo.triggerImmediateRefresh()
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, if (ok) "Applied ${w}W FCC ceiling" else "Disable Bypass first", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 6. BATTERY HEALTH
        item(key = "bat_health") {
            SmallTitle(text = "Battery Health")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                MiuixValueRow("Cycle Count", if (s.batteryCycleCount >= 0) "${s.batteryCycleCount}" else "N/A")
                MiuixValueRow("Voltage", String.format("%.3f V", s.batteryVoltageV))
                MiuixValueRow("Temperature", String.format("%.1f °C", s.thermals.batteryC))
                MiuixValueRow("Charge Counter", "${b.chargeCounterUah / 1000L} mAh")
                MiuixValueRow("Power Flow", String.format("%.2f W", s.powerWatts))
            }
        }
    }
}
