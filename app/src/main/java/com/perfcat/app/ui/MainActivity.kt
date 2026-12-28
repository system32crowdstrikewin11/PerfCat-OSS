package com.perfcat.app.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.perfcat.app.PerfCatApp
import com.perfcat.app.R
import com.perfcat.app.data.AppUpdateInfo
import com.perfcat.app.data.UpdateChecker
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.adb.PerfCatWirelessStarter
import com.perfcat.app.root.AdbBridge
import com.perfcat.app.root.PcSimulator
import com.perfcat.app.root.ShizukuBridge
import com.perfcat.app.root.UiRendererController
import com.perfcat.app.service.OverlayService
import com.perfcat.app.service.PerfCatDaemonService
import com.perfcat.app.util.BatteryOptHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

sealed class SubScreen {
    data object Monitors : SubScreen()
    data object MemoryStorage : SubScreen()
    data object Sessions : SubScreen()
    data class SessionDetail(val path: String) : SubScreen()
    data class ThreadStats(val path: String) : SubScreen()
    data object ProcessManager : SubScreen()
    data object AppTools : SubScreen()
    data object KernelManager : SubScreen()
    data object KernelInspector : SubScreen()
    data object Terminal : SubScreen()
    data object AdbSetup : SubScreen()
    data object Settings : SubScreen()
    data object ChargingStats : SubScreen()
    data object PowerStats : SubScreen()
    data object ThermalEditor : SubScreen()
    data object KernelPanicLogs : SubScreen()
    data class SystemToolbox(val initial: ToolboxSection = ToolboxSection.HOME) : SubScreen()
    data object MtkExclusive : SubScreen()
    data object ActivityLauncher : SubScreen()
}

class MainActivity : ComponentActivity() {

    private var initialTab by mutableIntStateOf(1)
    private var batteryOptIgnored by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (intent?.action == "android.service.quicksettings.action.QS_TILE_PREFERENCES") {
            initialTab = 3
        }
        ShizukuBridge.init(this)
        CoroutineScope(Dispatchers.IO).launch {
            val ignored = BatteryOptHelper.isIgnoringBatteryOptimizations(this@MainActivity)
            withContext(Dispatchers.Main) { batteryOptIgnored = ignored }
            AdbBridge.prepareStartScript(this@MainActivity)
            AdbBridge.probeNow()
        }

        setContent {
            val isDark = isSystemInDarkTheme()
            val colors = remember(isDark) { if (isDark) darkColorScheme() else lightColorScheme() }
            MiuixTheme(colors = colors) {
                PerfCatRootShell(
                    initialTab = initialTab,
                    batteryOptIgnored = batteryOptIgnored,
                    onRefreshBatteryOpt = { batteryOptIgnored = BatteryOptHelper.isIgnoringBatteryOptimizations(this@MainActivity) }
                )
            }
        }

        CoroutineScope(Dispatchers.IO).launch {
            val mode = RootShell.activeMode()
            if (mode != PrivilegeMode.BASIC) {
                RootShell.grantOverlayPermissions(packageName)
                withContext(Dispatchers.Main) {
                    if (PerfCatApp.instance.prefs.daemonEnabled && DeviceCaps.canUseDuchampFeatures()) {
                        PerfCatDaemonService.sync(this@MainActivity)
                    }
                }
                kotlinx.coroutines.delay(900L)
                UiRendererController.maybeAutoApplyOnColdLaunch(packageName)
            } else {
                ShizukuBridge.refreshState()
                val autoStartingAdb = if (!ShizukuBridge.isBinderAlive()) {
                    PerfCatWirelessStarter.maybeAutoReconnectAsync(
                        context = this@MainActivity,
                        forceCheck = true
                    ) { ok, _ ->
                        if (ok) {
                            RootShell.grantOverlayPermissions(packageName)
                            runOnUiThread {
                                Toast.makeText(
                                    this@MainActivity,
                                    "PerfCat: Wireless ADB auto-connected!",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                } else {
                    false
                }
                withContext(Dispatchers.Main) {
                    if (ShizukuBridge.isBinderAlive() && !ShizukuBridge.isPermissionGranted()) {
                        ShizukuBridge.requestPermission()
                    } else if (!ShizukuBridge.isBinderAlive() && !autoStartingAdb && PerfCatApp.instance.prefs.preferredMode != "basic") {
                        Toast.makeText(
                            this@MainActivity,
                            "PerfCat: Running in Basic Mode (connect Shizuku, Wireless ADB, or Root)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == "android.service.quicksettings.action.QS_TILE_PREFERENCES") initialTab = 3
    }

    override fun onStart() {
        super.onStart()
        PerfCatApp.instance.repository.retain()
    }

    override fun onResume() {
        super.onResume()
        CoroutineScope(Dispatchers.IO).launch {
            val ignored = BatteryOptHelper.isIgnoringBatteryOptimizations(this@MainActivity)
            withContext(Dispatchers.Main) { batteryOptIgnored = ignored }
            if (RootShell.activeMode() == PrivilegeMode.BASIC && !ShizukuBridge.isBinderAlive()) {
                PerfCatWirelessStarter.maybeAutoReconnectAsync(this@MainActivity) { ok, _ ->
                    if (ok) {
                        RootShell.grantOverlayPermissions(packageName)
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "PerfCat: Wireless ADB auto-connected!",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
        ShizukuBridge.refreshState()
        if (ShizukuBridge.isBinderAlive() && ShizukuBridge.isPermissionGranted()) {
            ShizukuBridge.bindIfNeeded()
        }
        if (PerfCatApp.instance.prefs.daemonEnabled && DeviceCaps.canUseDuchampFeatures()) {
            PerfCatDaemonService.sync(this)
        }
        if (PerfCatApp.instance.prefs.anyOverlayEnabled() && Settings.canDrawOverlays(this)) {
            OverlayService.sync(this)
        }
    }

    override fun onStop() {
        super.onStop()
        PerfCatApp.instance.repository.release()
    }
}

private data class RootHeaderState(
    val privilegeMode: PrivilegeMode,
    val boomerModeActive: Boolean,
    val boomerPreset: Int
)

@Composable
private fun PerfCatRootShell(
    initialTab: Int,
    batteryOptIgnored: Boolean,
    onRefreshBatteryOpt: () -> Unit
) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = initialTab, pageCount = { 4 })
    val subStack = remember { mutableStateListOf<SubScreen>() }
    val isRecording by PerfCatApp.instance.recorder.isRecording.collectAsState()
    val daemonRunning by remember {
        PerfCatDaemonService.status.map { it.running }.distinctUntilChanged()
    }.collectAsState(initial = PerfCatDaemonService.status.value.running)
    val initSnap = remember { repo.telemetry.value }
    val liveSnap by remember {
        repo.telemetry.map { RootHeaderState(it.privilegeMode, it.boomerModeActive, it.boomerPreset) }.distinctUntilChanged()
    }.collectAsState(initial = RootHeaderState(initSnap.privilegeMode, initSnap.boomerModeActive, initSnap.boomerPreset))
    val shizukuBound by remember {
        ShizukuBridge.state.map { it.serviceBound }.distinctUntilChanged()
    }.collectAsState(initial = ShizukuBridge.state.value.serviceBound)
    val adbConnected by remember {
        AdbBridge.state.map { it.connected }.distinctUntilChanged()
    }.collectAsState(initial = AdbBridge.state.value.connected)

    var showPowerMenu by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }

    LaunchedEffect(Unit) {
        if (UpdateChecker.shouldAutoCheck(prefs)) {
            val (info, _) = withContext(Dispatchers.IO) {
                UpdateChecker.checkLatest(context, respectSkipped = true)
            }
            if (info != null && info.updateAvailable) {
                availableUpdate = info
            }
        }
    }

    // Trigger immediate telemetry refresh as soon as Shizuku or Wireless ADB connects
    LaunchedEffect(shizukuBound, adbConnected) {
        if (shizukuBound || adbConnected) {
            RootShell.invalidatePrivilegeCache()
            repo.triggerImmediateRefresh()
        }
    }

    var showBatOptDialog by remember(batteryOptIgnored, liveSnap.privilegeMode) {
        mutableStateOf(
            !batteryOptIgnored &&
                !prefs.batteryOptPromptDismissed &&
                liveSnap.privilegeMode != PrivilegeMode.BASIC
        )
    }

    val activeSub = subStack.lastOrNull()
    LaunchedEffect(pagerState.currentPage, activeSub) {
        PerfCatApp.instance.repository.includeProcesses =
            (activeSub == null && pagerState.currentPage == 1) || (activeSub == SubScreen.ProcessManager)
    }

    BackHandler(enabled = subStack.isNotEmpty()) { subStack.removeAt(subStack.lastIndex) }

    if (showPowerMenu) {
        PowerMenuDialog(
            privilegeMode = liveSnap.privilegeMode,
            onDismiss = { showPowerMenu = false }
        )
    }

    availableUpdate?.let { upd ->
        UpdatePromptDialog(
            info = upd,
            onDismiss = { availableUpdate = null },
            onSkipVersion = { prefs.skippedUpdateTag = upd.latestTag }
        )
    }

    if (showBatOptDialog) {
        Dialog(onDismissRequest = {
            prefs.batteryOptPromptDismissed = true
            showBatOptDialog = false
        }) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PerfCatIcon(PcIcon.BATTERY, Color(0xFFEAB308), size = 22.dp)
                        Text(
                            text = "Disable Battery Optimization",
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (DeviceCaps.canUseDuchampFeatures()) {
                            "Allow PerfCat to run unrestricted in the background so the Guardian Daemon stays alive, protects Bypass Charging against accidental resets, and keeps floating monitors running."
                        } else {
                            "Allow PerfCat to run unrestricted in the background so floating FPS monitors and session recordings never get killed by Android Doze."
                        },
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    PillButton(text = "Allow Unrestricted (Android Prompt)", active = true, modifier = Modifier.fillMaxWidth()) {
                        showBatOptDialog = false
                        BatteryOptHelper.requestIgnoreBatteryOptimizations(context)
                    }
                    if (liveSnap.privilegeMode == PrivilegeMode.ROOT) {
                        Spacer(modifier = Modifier.height(8.dp))
                        PillButton(text = "Auto-Whitelist via Root", active = true, accentColor = Color(0xFF22C55E), modifier = Modifier.fillMaxWidth()) {
                            scope.launch(Dispatchers.IO) {
                                val ok = BatteryOptHelper.whitelistViaRoot(context)
                                withContext(Dispatchers.Main) {
                                    onRefreshBatteryOpt()
                                    showBatOptDialog = false
                                    Toast.makeText(
                                        context,
                                        if (ok) "Battery optimization disabled via root" else "Whitelisted — verify in App Info",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    PillButton(text = "Later", modifier = Modifier.fillMaxWidth()) {
                        prefs.batteryOptPromptDismissed = true
                        showBatOptDialog = false
                    }
                }
            }
        }
    }

    val onPopSub = remember(subStack) {
        { if (subStack.isNotEmpty()) subStack.removeAt(subStack.lastIndex); Unit }
    }
    val onSwitchTab = remember(pagerState, scope) {
        { idx: Int -> scope.launch { pagerState.animateScrollToPage(idx) }; Unit }
    }
    val onOpenSub = remember(subStack) {
        { screen: SubScreen -> subStack.add(screen); Unit }
    }
    val activeTelemetryPage by remember(pagerState) {
        derivedStateOf {
            if (subStack.isNotEmpty() || pagerState.isScrollInProgress) -1 else pagerState.settledPage
        }
    }

    Scaffold { _ ->
        // Keep the main 4-tab pager permanently mounted so pushing/popping SubScreens
        // NEVER tears down or cold-recomposes Overview/Menu/Tuner/Power!
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                ) {
                    val compactHeader = maxWidth < 400.dp
                    val iconBtnSize = if (compactHeader) 31.dp else 34.dp
                    val iconGlyphSize = if (compactHeader) 16.dp else 18.dp
                    val itemGap = if (compactHeader) 5.dp else 6.dp
                    val (badgeText, badgeCol) = when {
                        liveSnap.boomerPreset == PcSimulator.PRESET_GTX1050 -> "GTX 1050" to Color(0xFF22E858)
                        liveSnap.boomerModeActive -> "BOOMER PC" to Color(0xFFFF7800)
                        liveSnap.privilegeMode == PrivilegeMode.ROOT -> "ROOT" to Color(0xFF22C55E)
                        liveSnap.privilegeMode == PrivilegeMode.SHIZUKU -> "SHIZUKU" to Color(0xFF38BDF8)
                        liveSnap.privilegeMode == PrivilegeMode.ADB -> "ADB" to Color(0xFF14B8A6)
                        else -> "BASIC" to Color(0xFFEAB308)
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = if (compactHeader) 10.dp else 14.dp,
                                end = if (compactHeader) 10.dp else 12.dp,
                                top = if (compactHeader) 8.dp else 10.dp,
                                bottom = if (compactHeader) 6.dp else 8.dp
                            )
                    ) {
                        var logoTapCount by remember { mutableIntStateOf(0) }
                        var lastLogoTapMs by remember { mutableStateOf(0L) }
                        Image(
                            painter = painterResource(id = R.drawable.ic_perfcat_logo),
                            contentDescription = "PerfCat",
                            modifier = Modifier
                                .size(if (compactHeader) 28.dp else 30.dp)
                                .clip(CircleShape)
                                .clickable {
                                    val now = System.currentTimeMillis()
                                    if (now - lastLogoTapMs > 2500L) logoTapCount = 0
                                    lastLogoTapMs = now
                                    logoTapCount++
                                    if (logoTapCount in 5..6) {
                                        val left = 7 - logoTapCount
                                        Toast.makeText(context, "$left more tap${if (left == 1) "" else "s"} for Boomer PC Mode...", Toast.LENGTH_SHORT).show()
                                    } else if (logoTapCount >= 7) {
                                        logoTapCount = 0
                                        val nextPreset = (prefs.boomerPcPreset + 1) % 3
                                        prefs.boomerPcPreset = nextPreset
                                        PerfCatApp.instance.repository.triggerImmediateRefresh()
                                        if (prefs.anyOverlayEnabled() && Settings.canDrawOverlays(context)) {
                                            OverlayService.sync(context)
                                        }
                                        val msg = when (nextPreset) {
                                            PcSimulator.PRESET_GTX1050 -> "PC Sim ON: GTX 1050 2GB + Core i5-6500 (DX11 1080p)"
                                            PcSimulator.PRESET_8800GT -> "Retro Boomer PC ON: GeForce 8800 GT + Pentium 4 HT (DX9)"
                                            else -> "PC Sim OFF — back to real mobile silicon"
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                }
                        )
                        Spacer(modifier = Modifier.width(if (compactHeader) 7.dp else 8.dp))
                        if (compactHeader) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "PerfCat",
                                    fontSize = 17.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(badgeCol.copy(alpha = 0.16f))
                                            .clickable { subStack.add(SubScreen.Settings) }
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = badgeText,
                                            fontSize = 8.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = badgeCol,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    if (daemonRunning) {
                                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF22C55E)))
                                    }
                                }
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "PerfCat",
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(badgeCol.copy(alpha = 0.16f))
                                        .clickable { subStack.add(SubScreen.Settings) }
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = badgeText,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeCol,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                if (daemonRunning) {
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF22C55E)))
                                }
                            }
                        }
                        if (isRecording) {
                            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFEF4444)))
                            Spacer(modifier = Modifier.width(itemGap))
                        }
                        HeaderActionChip("Monitors", compact = compactHeader) { subStack.add(SubScreen.Monitors) }
                        Spacer(modifier = Modifier.width(itemGap))
                        HeaderActionChip("FPS", compact = compactHeader) { subStack.add(SubScreen.Sessions) }
                        Spacer(modifier = Modifier.width(itemGap))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(iconBtnSize)
                                .clip(CircleShape)
                                .background(Color(0xFF8CCCE0))
                                .clickable { showPowerMenu = true }
                        ) {
                            PerfCatIcon(PcIcon.POWER_BTN, Color(0xFF0A3240), size = iconGlyphSize)
                        }
                        Spacer(modifier = Modifier.width(itemGap))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(iconBtnSize)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                .clickable { subStack.add(SubScreen.Settings) }
                        ) {
                            PerfCatIcon(PcIcon.SETTINGS, MiuixTheme.colorScheme.onSurface, size = iconGlyphSize)
                        }
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 3,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) { page ->
                    val vis = activeTelemetryPage == page
                    when (page) {
                        0 -> MenuScreen(
                            onSwitchTab = onSwitchTab,
                            onOpenSub = onOpenSub
                        )
                        1 -> OverviewScreen(isVisible = vis)
                        2 -> TunerScreen(isVisible = vis, onOpenMtkExclusive = { onOpenSub(SubScreen.MtkExclusive) })
                        else -> PowerScreen(isVisible = vis, onOpenSub = onOpenSub)
                    }
                }

                PerfCatBottomBar(
                    selectedIndex = pagerState.currentPage,
                    onSelect = onSwitchTab
                )
            }

            if (activeSub != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {}
                ) {
                    Scaffold { _ ->
                        when (activeSub) {
                            SubScreen.Monitors -> MonitorsScreen(onBack = onPopSub)
                            SubScreen.MemoryStorage -> MemoryStorageScreen(onBack = onPopSub)
                            SubScreen.Sessions -> SessionsScreen(
                                onBack = onPopSub,
                                onOpenMonitors = { onOpenSub(SubScreen.Monitors) },
                                onOpenDetail = { path -> onOpenSub(SubScreen.SessionDetail(path)) }
                            )
                            is SubScreen.SessionDetail -> SessionDetailScreen(
                                path = activeSub.path,
                                onBack = onPopSub,
                                onOpenThreadStats = { onOpenSub(SubScreen.ThreadStats(activeSub.path)) }
                            )
                            is SubScreen.ThreadStats -> ThreadStatsScreen(path = activeSub.path, onBack = onPopSub)
                            SubScreen.ProcessManager -> ProcessManagerScreen(onBack = onPopSub)
                            SubScreen.AppTools -> AppToolsScreen(
                                onBack = onPopSub,
                                onOpenDpi = { onOpenSub(SubScreen.SystemToolbox(ToolboxSection.DISPLAY)) },
                                onOpenDex2Oat = { onOpenSub(SubScreen.SystemToolbox(ToolboxSection.DEX2OAT)) }
                            )
                            SubScreen.KernelManager -> KernelManagerScreen(
                                onBack = onPopSub,
                                onOpenInspector = { onOpenSub(SubScreen.KernelInspector) }
                            )
                            SubScreen.KernelInspector -> KernelInspectorScreen(onBack = onPopSub, onOpenPanicLogs = { onOpenSub(SubScreen.KernelPanicLogs) })
                            SubScreen.Terminal -> TerminalScreen(onBack = onPopSub, onOpenAdbSetup = { onOpenSub(SubScreen.AdbSetup) })
                            SubScreen.AdbSetup -> AdbSetupScreen(onBack = onPopSub)
                            SubScreen.Settings -> SettingsScreen(onBack = onPopSub, onOpenAdbSetup = { onOpenSub(SubScreen.AdbSetup) })
                            SubScreen.ChargingStats -> ChargingStatsScreen(
                                onBack = onPopSub,
                                onOpenPowerStats = { onOpenSub(SubScreen.PowerStats) },
                                onOpenChargeControl = { subStack.clear(); onSwitchTab(3) }
                            )
                            SubScreen.PowerStats -> PowerStatsScreen(
                                onBack = onPopSub,
                                onOpenChargingStats = { onOpenSub(SubScreen.ChargingStats) },
                                onOpenChargeControl = { subStack.clear(); onSwitchTab(3) }
                            )
                            SubScreen.ThermalEditor -> ThermalEditorScreen(onBack = onPopSub)
                            SubScreen.KernelPanicLogs -> KernelPanicScreen(onBack = onPopSub)
                            is SubScreen.SystemToolbox -> SystemToolboxScreen(initialSection = activeSub.initial, onBack = onPopSub)
                            SubScreen.MtkExclusive -> MtkExclusiveScreen(onBack = onPopSub)
                            SubScreen.ActivityLauncher -> ActivityLauncherScreen(onBack = onPopSub)
                        }
                    }
                }
            }

            // Global bulletproof 30s DPI / Resolution safety confirmation overlay
            DpiSafetyConfirmOverlay()
        }
    }
}

@Composable
private fun HeaderActionChip(label: String, compact: Boolean = false, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 8.dp else 11.dp, vertical = if (compact) 6.dp else 7.dp)
    ) {
        Text(
            text = label,
            fontSize = if (compact) 11.5.sp else 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun PerfCatBottomBar(selectedIndex: Int, onSelect: (Int) -> Unit) {
    val cfg = LocalConfiguration.current
    val isLandscapeShort = cfg.screenHeightDp < 500
    val isNarrow = cfg.screenWidthDp < 360
    val tabs = listOf(
        PcIcon.MENU to "Menu",
        PcIcon.OVERVIEW to "Overview",
        PcIcon.TUNER to "Tuner",
        PcIcon.POWER to "Power"
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(
                horizontal = if (isNarrow) 8.dp else 12.dp,
                vertical = if (isLandscapeShort) 4.dp else 8.dp
            )
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (isNarrow) 4.dp else 6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(if (isLandscapeShort) 16.dp else 20.dp))
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                .padding(if (isLandscapeShort) 4.dp else 5.dp)
        ) {
            tabs.forEachIndexed { idx, (icon, label) ->
                val selected = idx == selectedIndex
                val bg by animateColorAsState(if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent, label = "tabBg")
                val fg by animateColorAsState(if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary, label = "tabFg")
                if (isLandscapeShort) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(bg)
                            .clickable { onSelect(idx) }
                            .padding(vertical = 6.dp, horizontal = 4.dp)
                    ) {
                        PerfCatIcon(icon = icon, tint = fg, size = 16.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = fg,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(15.dp))
                            .background(bg)
                            .clickable { onSelect(idx) }
                            .padding(vertical = 7.dp)
                    ) {
                        PerfCatIcon(icon = icon, tint = fg, size = if (isNarrow) 16.dp else 18.dp)
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = label,
                            fontSize = if (isNarrow) 10.sp else 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = fg,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
