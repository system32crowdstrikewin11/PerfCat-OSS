package com.perfcat.app.ui

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.perfcat.app.PerfCatApp
import com.perfcat.app.adb.NetworkAccessCheck
import com.perfcat.app.adb.PerfCatAdbKey
import com.perfcat.app.adb.PerfCatAdbPairingClient
import com.perfcat.app.adb.PerfCatAdbPairingService
import com.perfcat.app.adb.PerfCatAdbPorts
import com.perfcat.app.adb.PerfCatInvalidPairingCodeException
import com.perfcat.app.adb.PerfCatWirelessStarter
import com.perfcat.app.root.AdbBridge
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.root.TerminalBackend
import com.perfcat.app.terminal.PerfCatTerminalManager
import com.perfcat.term.emulator.TerminalSession
import com.perfcat.term.view.TerminalView
import com.perfcat.term.view.TerminalViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
    val live by PerfCatApp.instance.repository.telemetry.collectAsState()
    val tabs by PerfCatTerminalManager.tabs.collectAsState()
    val activeTabId by PerfCatTerminalManager.activeTabId.collectAsState()

    var ctrlSticky by remember { mutableStateOf(false) }
    var altSticky by remember { mutableStateOf(false) }
    var fontSizePx by remember { mutableIntStateOf(34) }
    var termViewRef by remember { mutableStateOf<TerminalView?>(null) }
    var showBinsDialog by remember { mutableStateOf(false) }

    var initializedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!initializedOnce) {
            initializedOnce = true
            PerfCatTerminalManager.ensureDefaultTab(context, live.privilegeMode)
        }
    }

    val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.lastOrNull()

    val refreshRunner = remember {
        object : Runnable {
            override fun run() {
                val tv = termViewRef
                if (tv != null) tv.onScreenUpdated()
            }
        }
    }
    DisposableEffect(termViewRef) {
        PerfCatTerminalManager.setScreenChangedListener { changed ->
            val tv = termViewRef
            if (tv != null && tv.currentSession == changed) {
                tv.removeCallbacks(refreshRunner)
                tv.postDelayed(refreshRunner, 35L)
            }
        }
        onDispose {
            termViewRef?.removeCallbacks(refreshRunner)
            PerfCatTerminalManager.setScreenChangedListener(null)
        }
    }

    fun sendRawToActive(bytes: String) {
        val s = activeTab?.session ?: return
        if (!s.isRunning) {
            Toast.makeText(context, "Session exited — tap + to open a new tab", Toast.LENGTH_SHORT).show()
            return
        }
        s.write(bytes)
    }

    if (showBinsDialog) {
        GlobalBinsDialog(
            isRoot = live.privilegeMode == PrivilegeMode.ROOT,
            onRunCommand = { cmdStr ->
                showBinsDialog = false
                sendRawToActive("$cmdStr\r")
            },
            onDismiss = { showBinsDialog = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0C10))
            .navigationBarsPadding()
            .imePadding()
    ) {
        SubScreenHeader(
            title = "Interactive Terminal",
            onBack = onBack,
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    PillButton(text = "Bins", active = true, accentColor = Color(0xFF22C55E)) {
                        showBinsDialog = true
                    }
                    PillButton(text = "Paste") {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        val txt = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!txt.isNullOrEmpty()) activeTab?.session?.emulator?.paste(txt)
                    }
                    PillButton(text = "Reset") {
                        activeTab?.session?.reset()
                        termViewRef?.onScreenUpdated()
                    }
                }
            }
        )

        // Multi-Tab Strip + New Session Backend Launcher
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 3.dp)
        ) {
            tabs.forEach { tab ->
                val isSel = tab.id == activeTab?.id
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSel) Color(0xFF2563EB) else Color(0xFF1A1F2B))
                        .clickable { PerfCatTerminalManager.selectTab(tab.id) }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = tab.title,
                        fontSize = 11.5.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        color = Color.White
                    )
                    if (tabs.size > 1) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "×",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier.clickable { PerfCatTerminalManager.closeTab(tab.id) }
                        )
                    }
                }
            }

            // Quick "+ Root", "+ Basic", "+ Shizuku", "+ ADB" tab creators
            listOf(
                "+Root" to TerminalBackend.BUSYBOX_ROOT,
                "+Basic" to TerminalBackend.BASIC,
                "+Shz" to TerminalBackend.SHIZUKU,
                "+ADB" to TerminalBackend.ADB
            ).forEach { (lbl, bk) ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF141821))
                        .clickable { PerfCatTerminalManager.createTab(context, bk) }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(text = lbl, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF38BDF8))
                }
            }

            if (activeTab?.backend == TerminalBackend.ADB) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0F766E))
                        .clickable { onOpenAdbSetup() }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(text = "ADB Setup", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                }
            }
        }

        // Full Interactive Termux-Grade VT100/xterm-256color TerminalView
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF000000))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            AndroidView(
                factory = { ctx ->
                    TerminalView(ctx, null).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        setTextSize(fontSizePx)
                        setTypeface(Typeface.MONOSPACE)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalViewClient(object : TerminalViewClient {
                            override fun onScale(scale: Float): Float {
                                if (scale < 0.9f || scale > 1.1f) {
                                    fontSizePx = (fontSizePx + if (scale > 1f) 2 else -2).coerceIn(18, 64)
                                    setTextSize(fontSizePx)
                                    return 1.0f
                                }
                                return scale
                            }

                            override fun onSingleTapUp(e: MotionEvent) {
                                requestFocus()
                                val imm = ctx.getSystemService(InputMethodManager::class.java)
                                imm?.showSoftInput(this@apply, InputMethodManager.SHOW_IMPLICIT)
                            }

                            override fun shouldBackButtonBeMappedToEscape(): Boolean = false
                            override fun shouldEnforceCharBasedInput(): Boolean = false
                            override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
                            override fun isTerminalViewSelected(): Boolean = true
                            override fun copyModeChanged(copyMode: Boolean) {}

                            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
                                if (keyCode == KeyEvent.KEYCODE_ENTER && !session.isRunning) {
                                    activeTab?.let { PerfCatTerminalManager.createTab(ctx, it.backend) }
                                    return true
                                }
                                return false
                            }

                            override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false
                            override fun onLongPress(event: MotionEvent): Boolean = false

                            override fun readControlKey(): Boolean {
                                val v = ctrlSticky
                                if (v) ctrlSticky = false
                                return v
                            }

                            override fun readAltKey(): Boolean {
                                val v = altSticky
                                if (v) altSticky = false
                                return v
                            }

                            override fun readShiftKey(): Boolean = false
                            override fun readFnKey(): Boolean = false
                            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean = false
                            override fun onEmulatorSet() {}
                            override fun logError(tag: String?, message: String?) {}
                            override fun logWarn(tag: String?, message: String?) {}
                            override fun logInfo(tag: String?, message: String?) {}
                            override fun logDebug(tag: String?, message: String?) {}
                            override fun logVerbose(tag: String?, message: String?) {}
                            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
                            override fun logStackTrace(tag: String?, e: Exception?) {}
                        })
                        activeTab?.session?.let { attachSession(it) }
                        termViewRef = this
                        post {
                            requestFocus()
                            val imm = ctx.getSystemService(InputMethodManager::class.java)
                            imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                },
                update = { tv ->
                    tv.setTextSize(fontSizePx)
                    val target = activeTab?.session
                    if (target != null && tv.currentSession != target) {
                        tv.attachSession(target)
                        tv.onScreenUpdated()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // 2-Row Termux-Style Extra Keys Bar
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF11151E))
                .padding(horizontal = 6.dp, vertical = 5.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                ExtraKeyBtn("ESC", modifier = Modifier.weight(1f)) { sendRawToActive("\u001B") }
                ExtraKeyBtn("TAB", modifier = Modifier.weight(1f)) { sendRawToActive("\t") }
                ExtraKeyBtn("CTRL", active = ctrlSticky, modifier = Modifier.weight(1f)) { ctrlSticky = !ctrlSticky }
                ExtraKeyBtn("ALT", active = altSticky, modifier = Modifier.weight(1f)) { altSticky = !altSticky }
                ExtraKeyBtn("-", modifier = Modifier.weight(0.8f)) { sendRawToActive("-") }
                ExtraKeyBtn("/", modifier = Modifier.weight(0.8f)) { sendRawToActive("/") }
                ExtraKeyBtn("|", modifier = Modifier.weight(0.8f)) { sendRawToActive("|") }
                ExtraKeyBtn("~", modifier = Modifier.weight(0.8f)) { sendRawToActive("~") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                ExtraKeyBtn("HOME", modifier = Modifier.weight(1f)) { sendRawToActive("\u001B[H") }
                ExtraKeyBtn("END", modifier = Modifier.weight(1f)) { sendRawToActive("\u001B[F") }
                ExtraKeyBtn("PGUP", modifier = Modifier.weight(1f)) { sendRawToActive("\u001B[5~") }
                ExtraKeyBtn("PGDN", modifier = Modifier.weight(1f)) { sendRawToActive("\u001B[6~") }
                ExtraKeyBtn("◀", modifier = Modifier.weight(0.8f)) { sendRawToActive("\u001B[D") }
                ExtraKeyBtn("▲", modifier = Modifier.weight(0.8f)) { sendRawToActive("\u001B[A") }
                ExtraKeyBtn("▼", modifier = Modifier.weight(0.8f)) { sendRawToActive("\u001B[B") }
                ExtraKeyBtn("▶", modifier = Modifier.weight(0.8f)) { sendRawToActive("\u001B[C") }
            }
        }
    }
}

@Composable
private fun ExtraKeyBtn(
    label: String,
    active: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) Color(0xFF2563EB) else Color(0xFF1E2433))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = if (active) Color.White else Color(0xFFE2E8F0)
        )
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
    val prefs = PerfCatApp.instance.prefs
    var netAccess by remember { mutableStateOf(NetworkAccessCheck(allowed = true)) }
    var showNetAccessDialog by remember { mutableStateOf(false) }
    var showStarterDialog by remember { mutableStateOf(false) }
    var autoReconnect by remember { mutableStateOf(prefs.adbAutoReconnect) }
    var startOnBoot by remember { mutableStateOf(prefs.adbStartOnBoot) }
    var hasSecurePerm by remember { mutableStateOf(false) }
    var wadbEnabled by remember { mutableStateOf(false) }
    var hasPairedKey by remember { mutableStateOf(false) }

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
            val alive = if (c.allowed) AdbBridge.probeNow() else false
            wirelessTcpOn = AdbBridge.isWirelessAdbTcpActive()
            hasSecurePerm = PerfCatWirelessStarter.hasWriteSecureSettings(context)
            wadbEnabled = PerfCatWirelessStarter.isWirelessDebuggingEnabled(context)
            hasPairedKey = prefs.adbPairedOnce || PerfCatAdbKey.hasStoredKey(context)
            if (c.allowed && !alive && !isRoot) {
                PerfCatWirelessStarter.maybeAutoReconnectAsync(context, forceCheck = true)
            }
            c
        }
        netAccess = chk
    }

    LaunchedEffect(adbState.connected, wirelessState.succeeded) {
        hasSecurePerm = PerfCatWirelessStarter.hasWriteSecureSettings(context)
        wadbEnabled = PerfCatWirelessStarter.isWirelessDebuggingEnabled(context)
        hasPairedKey = prefs.adbPairedOnce || PerfCatAdbKey.hasStoredKey(context)
    }

    LaunchedEffect(showStarterDialog, wirelessState.running, wirelessState.succeeded) {
        if (showStarterDialog && !wirelessState.running && wirelessState.succeeded) {
            delay(2000L)
            showStarterDialog = false
        }
    }

    if (showStarterDialog) {
        Dialog(onDismissRequest = { if (!wirelessState.running) showStarterDialog = false }) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "PerfCat Wireless Starter",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = when {
                                wirelessState.running -> "CONNECTING"
                                wirelessState.succeeded -> "READY"
                                else -> "FAILED"
                            },
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = when {
                                wirelessState.running -> Color(0xFF38BDF8)
                                wirelessState.succeeded -> Color(0xFF22C55E)
                                else -> Color(0xFFEF4444)
                            }
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF0A0C10))
                            .padding(12.dp)
                    ) {
                        val logOut = wirelessState.log.trimEnd().ifBlank { "Starting Wireless ADB..." } +
                            if (!wirelessState.running && wirelessState.succeeded) "\n\nService started, closing automatically in 2s..." else ""
                        Text(
                            text = logOut,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (wirelessState.succeeded) Color(0xFF86EFAC) else Color(0xFFE2E8F0)
                        )
                    }
                    if (!wirelessState.running) {
                        PillButton(text = "Close", modifier = Modifier.fillMaxWidth()) { showStarterDialog = false }
                    }
                }
            }
        }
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

                            // Shizuku-style Auto-Reconnect & Self-Start status + toggles
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.055f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Key: ${if (hasPairedKey) "Paired (perfcat)" else "Not paired yet"} · WADB: ${if (wadbEnabled) "ON" else "OFF"}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (hasPairedKey) Color(0xFF22C55E) else Color(0xFFEAB308)
                                    )
                                    Text(
                                        text = "WRITE_SECURE_SETTINGS: ${if (hasSecurePerm) "Granted (can auto-enable WADB & self-start)" else "Auto-granted on first ADB start"}",
                                        fontSize = 10.5.sp,
                                        color = if (hasSecurePerm) Color(0xFF38BDF8) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                            }

                            MiuixSwitchRow(
                                title = "Instant Auto-Reconnect",
                                summary = "Auto-starts ADB mode on launch/resume whenever Wireless Debugging is ON (or auto-enables it when permitted)",
                                checked = autoReconnect
                            ) { on ->
                                autoReconnect = on
                                prefs.adbAutoReconnect = on
                            }

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                MiuixSwitchRow(
                                    title = "Start Wireless ADB on Boot",
                                    summary = "Auto-enables Wireless Debugging & restarts PerfCat ADB after reboot (Android 13+)",
                                    checked = startOnBoot
                                ) { on ->
                                    startOnBoot = on
                                    prefs.adbStartOnBoot = on
                                }
                            }

                            PillButton(
                                text = if (wirelessState.running) "Connecting via Wireless ADB..." else if (hasPairedKey) "Start / Reconnect Wireless ADB" else "2. Start via Wireless Debugging",
                                active = true,
                                accentColor = Color(0xFF22C55E),
                                enabled = !wirelessState.running,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                verifyNetworkAllowedOrPrompt {
                                    showStarterDialog = true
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
                                                if (ok) {
                                                    manualCode = ""
                                                    prefs.adbPairedOnce = true
                                                    hasPairedKey = true
                                                    showStarterDialog = true
                                                    Toast.makeText(context, "Paired! Auto-starting Wireless ADB...", Toast.LENGTH_SHORT).show()
                                                    PerfCatWirelessStarter.startWirelessAsync(context) { started, startMsg ->
                                                        scope.launch(Dispatchers.Main) {
                                                            Toast.makeText(context, startMsg, Toast.LENGTH_LONG).show()
                                                        }
                                                    }
                                                } else {
                                                    val msg = when (val err = res.exceptionOrNull()) {
                                                        is PerfCatInvalidPairingCodeException -> "Wrong 6-digit pairing code"
                                                        else -> "Pair failed: ${err?.message ?: "unknown error"}"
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
