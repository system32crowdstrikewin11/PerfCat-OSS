package com.perfcat.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.app.NotificationManager
import android.os.Build
import android.provider.Settings
import com.perfcat.app.adb.PerfCatAdbKey
import com.perfcat.app.adb.PerfCatAdbPairingClient
import androidx.compose.ui.window.Dialog
import com.perfcat.app.adb.NetworkAccessCheck
import com.perfcat.app.adb.PerfCatAdbPorts
import com.perfcat.app.adb.PerfCatAdbPairingService
import com.perfcat.app.adb.PerfCatInvalidPairingCodeException
import com.perfcat.app.adb.PerfCatWirelessStarter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.AdbBridge
import com.perfcat.app.root.BusyBoxInfo
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.root.ShellTerminalEngine
import com.perfcat.app.root.TerminalBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class TerminalEntry(
    val id: Long,
    val prompt: String,
    val command: String,
    val output: String,
    val exitCode: Int
)

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Copied: $label", Toast.LENGTH_SHORT).show()
}

@Composable
fun TerminalScreen(
    onBack: () -> Unit,
    onOpenAdbSetup: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val live by PerfCatApp.instance.repository.telemetry.collectAsState()

    val defaultBackend = remember(live.privilegeMode) {
        when (live.privilegeMode) {
            PrivilegeMode.ROOT -> TerminalBackend.BUSYBOX_ROOT
            PrivilegeMode.SHIZUKU -> TerminalBackend.SHIZUKU
            PrivilegeMode.ADB -> TerminalBackend.ADB
            PrivilegeMode.BASIC -> TerminalBackend.BASIC
        }
    }
    var backend by remember { mutableStateOf(defaultBackend) }
    var bbInfo by remember { mutableStateOf(BusyBoxInfo()) }
    var inputCmd by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val entries = remember { mutableStateListOf<TerminalEntry>() }
    val listState = rememberLazyListState()

    LaunchedEffect(backend) {
        bbInfo = withContext(Dispatchers.IO) { ShellTerminalEngine.detectBusyBox() }
    }

    fun runCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty() || running) return
        if (cmd == "clear") {
            entries.clear()
            inputCmd = ""
            return
        }
        inputCmd = ""
        running = true
        val chosen = backend
        scope.launch(Dispatchers.IO) {
            val (rc, out) = ShellTerminalEngine.execute(chosen, cmd)
            withContext(Dispatchers.Main) {
                entries.add(
                    TerminalEntry(
                        id = System.nanoTime(),
                        prompt = chosen.prompt,
                        command = cmd,
                        output = out.ifBlank { "(no output)" },
                        exitCode = rc
                    )
                )
                if (entries.size > 80) entries.removeAt(0)
                running = false
                if (entries.isNotEmpty()) {
                    listState.animateScrollToItem(entries.lastIndex)
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding()
    ) {
        SubScreenHeader(
            title = "Shell Terminal",
            onBack = onBack,
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PillButton(text = "Copy") {
                        val all = entries.joinToString("\n\n") { "${it.prompt} ${it.command}\n${it.output}" }
                        if (all.isNotBlank()) copyToClipboard(context, "Terminal Output", all)
                    }
                    PillButton(text = "Clear") { entries.clear() }
                }
            }
        )

        // Shell Backend Switcher (BusyBox/Root, Shizuku, ADB, Basic)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            TerminalBackend.values().forEach { b ->
                val shortLbl = when (b) {
                    TerminalBackend.BUSYBOX_ROOT -> "BusyBox"
                    TerminalBackend.SHIZUKU -> "Shizuku"
                    TerminalBackend.ADB -> "ADB"
                    TerminalBackend.BASIC -> "Basic"
                }
                PillButton(
                    text = shortLbl,
                    active = backend == b,
                    modifier = Modifier.weight(1f)
                ) { backend = b }
            }
        }

        // Status banner for selected backend
        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val statusTitle = when (backend) {
                        TerminalBackend.BUSYBOX_ROOT -> if (bbInfo.available) "BusyBox Active · ${bbInfo.path}" else "Root Shell (BusyBox not found)"
                        TerminalBackend.SHIZUKU -> "Shizuku UserService Shell (UID 2000)"
                        TerminalBackend.ADB -> "Local ADB Loopback Shell (UID 2000)"
                        TerminalBackend.BASIC -> "Unprivileged Basic Shell (/system/bin/sh)"
                    }
                    val statusSub = when (backend) {
                        TerminalBackend.BUSYBOX_ROOT -> bbInfo.versionLine.ifBlank { "Runs via su; use `bb` or standard applets" }
                        TerminalBackend.SHIZUKU -> "Uses Shizuku Binder IPC — no root required"
                        TerminalBackend.ADB -> "Started via USB or Wireless ADB — tap Setup if offline"
                        TerminalBackend.BASIC -> "Runs inside app sandbox with zero elevated permissions"
                    }
                    Text(text = statusTitle, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF38BDF8))
                    Text(text = statusSub, fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                if (backend == TerminalBackend.ADB) {
                    Spacer(modifier = Modifier.width(8.dp))
                    PillButton(text = "ADB Setup", active = true) { onOpenAdbSetup() }
                }
            }
        }

        // Quick command chips
        val quickCmds = when (backend) {
            TerminalBackend.BUSYBOX_ROOT -> listOf("id", "bb --list | head -n 5", "uname -a", "free -m", "df -h", "getprop ro.soc.model")
            TerminalBackend.SHIZUKU, TerminalBackend.ADB -> listOf("id", "dumpsys battery", "uname -a", "getprop ro.soc.model", "pm list packages -3 | head -n 15")
            TerminalBackend.BASIC -> listOf("id", "uname -a", "getprop ro.product.model", "cat /proc/version", "df -h", "ls /sdcard")
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            quickCmds.forEach { q ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        .clickable { runCommand(q) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(text = q, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurface)
                }
            }
        }

        // Scrollable Terminal Output
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            if (entries.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize().padding(18.dp)
                ) {
                    Text(
                        text = "Ready (${backend.label}).\nTap a quick command above or type any shell command below.",
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(entries, key = { it.id }) { e ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "${e.prompt} ${e.command}",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFF22C55E),
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "rc=${e.exitCode}",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (e.exitCode == 0) Color(0xFF38BDF8) else Color(0xFFEF4444)
                                )
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = e.output,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.92f)
                            )
                        }
                    }
                }
            }
        }

        // Command Input Bar
        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (backend == TerminalBackend.BUSYBOX_ROOT) "#" else "\$",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = Color(0xFF22C55E)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (inputCmd.isEmpty()) {
                        Text(
                            text = "Enter shell command...",
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    BasicTextField(
                        value = inputCmd,
                        onValueChange = { inputCmd = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = MiuixTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace
                        ),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { runCommand(inputCmd) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                PillButton(
                    text = if (running) "..." else "Run",
                    active = true,
                    enabled = !running
                ) { runCommand(inputCmd) }
            }
        }
    }
}

@Composable
fun AdbSetupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val adbState by AdbBridge.state.collectAsState()
    val wirelessState by PerfCatWirelessStarter.state.collectAsState()
    val isSearchingPair by if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        PerfCatAdbPairingService.isSearching.collectAsState()
    } else {
        remember { mutableStateOf(false) }
    }
    val foundPairPort by if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        PerfCatAdbPairingService.discoveredPairingPort.collectAsState()
    } else {
        remember { mutableStateOf(-1) }
    }
    val live by PerfCatApp.instance.repository.telemetry.collectAsState()
    val isRoot = live.privilegeMode == PrivilegeMode.ROOT

    var scriptPath by remember { mutableStateOf("") }
    var wirelessTcpOn by remember { mutableStateOf(false) }
    var manualPort by remember { mutableStateOf("") }
    var manualCode by remember { mutableStateOf("") }
    var manualPairing by remember { mutableStateOf(false) }
    var netAccess by remember { mutableStateOf(NetworkAccessCheck(allowed = true)) }
    var showNetAccessDialog by remember { mutableStateOf(false) }

    fun verifyNetworkAllowedOrPrompt(onAllowed: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            val chk = PerfCatAdbPorts.checkNetworkSocketAccess(context)
            withContext(Dispatchers.Main) {
                netAccess = chk
                if (chk.allowed) {
                    onAllowed()
                } else {
                    showNetAccessDialog = true
                }
            }
        }
    }

    LaunchedEffect(foundPairPort) {
        if (PerfCatAdbPorts.isUsable(foundPairPort) && manualPort.isBlank()) {
            manualPort = foundPairPort.toString()
        }
    }

    LaunchedEffect(Unit) {
        val chk = withContext(Dispatchers.IO) {
            scriptPath = AdbBridge.prepareStartScript(context)
            val c = PerfCatAdbPorts.checkNetworkSocketAccess(context)
            if (c.allowed) AdbBridge.probeNow()
            wirelessTcpOn = AdbBridge.isWirelessAdbTcpActive()
            c
        }
        netAccess = chk
    }

    if (showNetAccessDialog) {
        Dialog(onDismissRequest = { showNetAccessDialog = false }) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Network Access Required",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFEF4444)
                    )
                    Text(
                        text = "${netAccess.reason}\n\nWireless Debugging communicates with your phone's local adbd over 127.0.0.1. Enable 'Allow network access' (Mobile data & Wi-Fi) in PerfCat's App Info, or uninstall & reinstall cleanly if upgrading from an older build.",
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    PillButton(text = "Allow Network Access (App Settings)", active = true, modifier = Modifier.fillMaxWidth()) {
                        showNetAccessDialog = false
                        PerfCatAdbPorts.requestOrOpenNetworkSettings(context, openAppSettings = true)
                    }
                    PillButton(text = "Re-check Network Access", modifier = Modifier.fillMaxWidth()) {
                        scope.launch(Dispatchers.IO) {
                            val chk = PerfCatAdbPorts.checkNetworkSocketAccess(context)
                            withContext(Dispatchers.Main) {
                                netAccess = chk
                                if (chk.allowed) {
                                    showNetAccessDialog = false
                                    Toast.makeText(context, "Network access OK!", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Still blocked — toggle Allow network access in App Info", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val usbStartCmd = if (scriptPath.isNotBlank()) "adb shell sh $scriptPath" else AdbBridge.getUsbAdbCommand()
    val ipDisplay = adbState.localIp.ifBlank { "<phone-wifi-ip>" }
    val launchOnlyCmd = AdbBridge.getLaunchOnlyCommand()

    fun openWirelessDevOptions() {
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(context, "Enable Developer Options in Android Settings first", Toast.LENGTH_LONG).show()
        }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "Start with ADB & Wireless ADB",
            onBack = onBack,
            trailing = {
                PillButton(text = "Check") {
                    scope.launch(Dispatchers.IO) {
                        val ok = AdbBridge.probeNow()
                        if (ok) {
                            RootShell.invalidatePrivilegeCache()
                            PerfCatApp.instance.repository.triggerImmediateRefresh()
                        }
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                context,
                                if (ok) "ADB Daemon Connected (UID ${AdbBridge.state.value.uid} · :${AdbBridge.state.value.port})" else "ADB Daemon not running yet",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        )

        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            if (!netAccess.allowed) {
                item(key = "net_blocked_banner") {
                    SmallTitle(text = "Network / Firewall Access Required")
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Local Network Sockets Blocked by ROM Firewall",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFEF4444)
                            )
                            Text(
                                text = "${netAccess.reason} Tap below to open App Info -> Mobile data & Wi-Fi and enable Allow network access (needed for Wireless ADB & optional Online Chip DB).",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                PillButton(text = "Grant Network Access", active = true, accentColor = Color(0xFFEF4444), modifier = Modifier.weight(1f)) {
                                    PerfCatAdbPorts.requestOrOpenNetworkSettings(context, openAppSettings = true)
                                }
                                PillButton(text = "Re-check", modifier = Modifier.weight(0.6f)) {
                                    scope.launch(Dispatchers.IO) {
                                        val chk = PerfCatAdbPorts.checkNetworkSocketAccess(context)
                                        withContext(Dispatchers.Main) {
                                            netAccess = chk
                                            Toast.makeText(context, if (chk.allowed) "Network access granted!" else "Still blocked by firewall", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "adb_status") {
                SmallTitle(text = "Local ADB Shell Engine (Port 47891+ · No Conflict with Shizuku)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val connected = adbState.connected
                        Text(
                            text = if (connected) "ADB Daemon Active (UID ${adbState.uid} · 127.0.0.1:${adbState.port})" else "ADB Daemon Not Running",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (connected) Color(0xFF22C55E) else Color(0xFFEAB308)
                        )
                        Text(
                            text = "PerfCat uses its own 'perfcat' RSA key and dedicated loopback port range (47891–47899), so it runs alongside Shizuku with zero conflicts.",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            PillButton(text = "Reconnect / Probe", active = true, modifier = Modifier.weight(1f)) {
                                scope.launch(Dispatchers.IO) {
                                    AdbBridge.prepareStartScript(context)
                                    val ok = AdbBridge.probeNow()
                                    if (ok) {
                                        RootShell.invalidatePrivilegeCache()
                                        PerfCatApp.instance.repository.triggerImmediateRefresh()
                                    }
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, if (ok) "Connected to ADB daemon!" else "Not detected on 127.0.0.1:47891-47899", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                            if (connected) {
                                PillButton(text = "Stop Daemon", active = true, accentColor = Color(0xFFEF4444), modifier = Modifier.weight(1f)) {
                                    scope.launch(Dispatchers.IO) {
                                        AdbBridge.stopDaemon()
                                        RootShell.invalidatePrivilegeCache()
                                        PerfCatApp.instance.repository.triggerImmediateRefresh()
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(context, "Stopped ADB daemon", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                item(key = "on_device_wireless_adb") {
                    SmallTitle(text = "On-Device Wireless Debugging (Android 11+ · Shizuku Style)")
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Pair & start PerfCat 100% on-device with no PC or Shizuku:\n1. Tap 'Pair via Notification' -> open Developer Options -> Wireless Debugging -> 'Pair device with pairing code'.\n2. Pull down the notification shade and enter the 6-digit code in PerfCat's notification.\n3. Tap 'Start via Wireless Debugging' below (or directly in the notification).",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                PillButton(
                                    text = if (isSearchingPair) "Stop Pairing" else "1. Pair via Notification",
                                    active = true,
                                    accentColor = if (isSearchingPair) Color(0xFFEF4444) else Color(0xFF38BDF8),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (isSearchingPair) {
                                        PerfCatAdbPairingService.stopSearching(context)
                                    } else {
                                        val nm = context.getSystemService(NotificationManager::class.java)
                                        if (nm != null && !nm.areNotificationsEnabled()) {
                                            Toast.makeText(context, "Enable notifications for PerfCat first so the pairing input box can appear", Toast.LENGTH_LONG).show()
                                            try {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                                )
                                            } catch (_: Throwable) {}
                                        } else {
                                            verifyNetworkAllowedOrPrompt {
                                                PerfCatAdbPairingService.startSearching(context)
                                                Toast.makeText(context, "Pairing service listening! Opening Developer Options...", Toast.LENGTH_SHORT).show()
                                                openWirelessDevOptions()
                                            }
                                        }
                                    }
                                }
                                PillButton(
                                    text = "Dev Options",
                                    modifier = Modifier.weight(0.62f)
                                ) { openWirelessDevOptions() }
                            }

                            PillButton(
                                text = if (wirelessState.running) "Connecting via Wireless ADB..." else "2. Start via Wireless Debugging",
                                active = true,
                                accentColor = Color(0xFF22C55E),
                                enabled = !wirelessState.running,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                verifyNetworkAllowedOrPrompt {
                                    PerfCatWirelessStarter.startWirelessAsync(context) { ok, msg ->
                                        scope.launch(Dispatchers.Main) {
                                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }

                            if (wirelessState.log.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                        .padding(10.dp)
                                ) {
                                    Text(
                                        text = wirelessState.log.trimEnd(),
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (wirelessState.succeeded) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.9f)
                                    )
                                }
                            }

                            // Split-screen / freeform manual pairing fallback
                            Text(
                                text = if (PerfCatAdbPorts.isUsable(foundPairPort)) "Manual Pair (auto-detected port $foundPairPort):" else "Manual Pair (for Split-Screen / Freeform mode):",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                                        .padding(horizontal = 9.dp, vertical = 8.dp)
                                ) {
                                    if (manualPort.isEmpty()) Text("Port", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    BasicTextField(
                                        value = manualPort,
                                        onValueChange = { manualPort = it.filter { ch -> ch.isDigit() }.take(5) },
                                        singleLine = true,
                                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1.2f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                                        .padding(horizontal = 9.dp, vertical = 8.dp)
                                ) {
                                    if (manualCode.isEmpty()) Text("6-digit code", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    BasicTextField(
                                        value = manualCode,
                                        onValueChange = { manualCode = it.filter { ch -> ch.isDigit() }.take(6) },
                                        singleLine = true,
                                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                PillButton(
                                    text = if (manualPairing) "..." else "Pair",
                                    active = true,
                                    enabled = !manualPairing
                                ) {
                                    val p = manualPort.toIntOrNull() ?: -1
                                    val c = manualCode.trim()
                                    if (PerfCatAdbPorts.isBlocked(p)) {
                                        Toast.makeText(context, "Port $p is reserved for Shizuku and can't be used", Toast.LENGTH_LONG).show()
                                        return@PillButton
                                    }
                                    if (p !in 1..65535 || c.length < 6) {
                                        Toast.makeText(context, "Enter valid port and 6-digit pairing code", Toast.LENGTH_SHORT).show()
                                        return@PillButton
                                    }
                                    verifyNetworkAllowedOrPrompt {
                                        manualPairing = true
                                        scope.launch(Dispatchers.IO) {
                                            val res = runCatching {
                                                val k = PerfCatAdbKey(context, "perfcat")
                                                PerfCatAdbPairingClient("127.0.0.1", p, c, k).use { it.start() }
                                            }
                                            withContext(Dispatchers.Main) {
                                                manualPairing = false
                                                val ok = res.getOrDefault(false)
                                                val msg = if (ok) {
                                                    manualCode = ""
                                                    "Paired as 'perfcat'! Now tap '2. Start via Wireless Debugging'."
                                                } else {
                                                    when (val err = res.exceptionOrNull()) {
                                                        is PerfCatInvalidPairingCodeException -> "Wrong 6-digit pairing code"
                                                        else -> "Pair failed: ${err?.message ?: "unknown error"}"
                                                    }
                                                }
                                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "usb_adb") {
                SmallTitle(text = "Start with USB ADB (PC or OTG)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Connect via USB cable (or second phone via OTG) and run this single command:",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        AdbCommandBox(usbStartCmd) { copyToClipboard(context, "USB ADB Start Command", usbStartCmd) }
                        Text(text = "Or launch PerfCat UI only via ADB:", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        AdbCommandBox(launchOnlyCmd) { copyToClipboard(context, "ADB Launch Command", launchOnlyCmd) }
                    }
                }
            }

            if (isRoot) {
                item(key = "root_wireless_toggle") {
                    SmallTitle(text = "Root Quick Toggle · Legacy ADB TCP/IP (Port 5555)")
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (wirelessTcpOn) "adbd is listening on $ipDisplay:5555" else "Enable adbd TCP/IP on port 5555 directly without a USB cable.",
                                fontSize = 12.sp,
                                color = if (wirelessTcpOn) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            PillButton(
                                text = if (wirelessTcpOn) "Disable Wireless ADB (Port 5555)" else "Enable Wireless ADB (Port 5555)",
                                active = true,
                                accentColor = if (wirelessTcpOn) Color(0xFFEF4444) else Color(0xFF22C55E),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val next = !wirelessTcpOn
                                scope.launch(Dispatchers.IO) {
                                    val (ok, msg) = AdbBridge.toggleWirelessAdbViaRoot(next)
                                    val nowOn = AdbBridge.isWirelessAdbTcpActive()
                                    withContext(Dispatchers.Main) {
                                        if (ok) wirelessTcpOn = nowOn
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            if (wirelessTcpOn) {
                                val tcpCmd = "adb connect $ipDisplay:5555 && $usbStartCmd"
                                AdbCommandBox(tcpCmd) { copyToClipboard(context, "TCP/IP ADB Command", tcpCmd) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdbCommandBox(command: String, onCopy: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .clickable(onClick = onCopy)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(
            text = command,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = Color(0xFF38BDF8),
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "COPY",
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.primary
        )
    }
}
