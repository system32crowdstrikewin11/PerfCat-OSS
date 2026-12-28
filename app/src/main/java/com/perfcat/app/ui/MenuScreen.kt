package com.perfcat.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.PrivilegeMode
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun MenuScreen(
    onSwitchTab: (Int) -> Unit,
    onOpenSub: (SubScreen) -> Unit
) {
    val repo = PerfCatApp.instance.repository
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isRoot = privMode == PrivilegeMode.ROOT
    val isBasic = privMode == PrivilegeMode.BASIC
    val hasPriv = !isBasic
    val duchampUnlocked = isRoot && DeviceCaps.isDuchamp
    val miThermalUnlocked = isRoot && DeviceCaps.isXiaomi

    BoxWithConstraints(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier.fillMaxSize()
    ) {
        val compact = maxWidth < 380.dp
        LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 880.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
        item(key = "menu_overlays") {
            SmallTitle(text = if (isBasic) "Overlays & FPS (Basic Mode Active)" else "Overlays & FPS Tools (Root & Shizuku)")
            MenuTileRow(
                left = MenuTile(
                    PcIcon.OVERLAY, Color(0xFFEA580C), "Monitors",
                    if (isBasic) "RTSS, ColorOS, Classical & FPS" else "10 live floating overlays",
                    enabled = true
                ) { onOpenSub(SubScreen.Monitors) },
                right = MenuTile(
                    PcIcon.CHART, Color(0xFFF59E0B), "FPS Stats",
                    if (isBasic) "Choreographer logs & CSV" else "Recorded charts & CSV",
                    enabled = true
                ) { onOpenSub(SubScreen.Sessions) }
            )
        }
        item {
            SmallTitle(text = if (hasPriv) "System & App Tools (Root & Shizuku)" else "System & App Tools (Needs Shizuku / Root)")
            MenuTileRow(
                left = MenuTile(
                    PcIcon.PROCESS, Color(0xFFA855F7), "Process Mgr",
                    when {
                        isRoot -> "Search, sort & kill"
                        hasPriv -> "Search & force-stop"
                        else -> "Needs Shizuku or Root"
                    },
                    enabled = hasPriv
                ) { onOpenSub(SubScreen.ProcessManager) },
                right = MenuTile(
                    PcIcon.SNOWFLAKE, Color(0xFF38BDF8), "Refresh & Apps",
                    if (hasPriv) "60/90/120Hz & freezer" else "Needs Shizuku or Root",
                    enabled = hasPriv
                ) { onOpenSub(SubScreen.AppTools) }
            )
            MenuTileRow(
                left = MenuTile(
                    PcIcon.WRENCH, Color(0xFF10B981), "Shell Terminal",
                    "Interactive PTY, Shizuku & ADB",
                    enabled = true
                ) { onOpenSub(SubScreen.Terminal) },
                right = MenuTile(
                    PcIcon.ANDROID, Color(0xFF14B8A6), "ADB / Wireless",
                    if (privMode == PrivilegeMode.ADB) "ADB Daemon Connected" else "Start via USB / Wi-Fi ADB",
                    enabled = true
                ) { onOpenSub(SubScreen.AdbSetup) }
            )
            MenuTileRow(
                left = MenuTile(
                    PcIcon.SETTINGS, Color(0xFF6366F1), "System Toolbox",
                    if (isRoot) "Wi-Fi, MAC, Model & DEX2OAT" else if (hasPriv) "DPI & DEX2OAT (Root for Wi-Fi)" else "Needs Shizuku or Root",
                    enabled = hasPriv
                ) { onOpenSub(SubScreen.SystemToolbox(ToolboxSection.HOME)) },
                right = MenuTile(
                    PcIcon.MENU, Color(0xFF0EA5E9), "Activities",
                    "Activities & Services launcher",
                    enabled = true
                ) { onOpenSub(SubScreen.ActivityLauncher) }
            )
        }
        item {
            SmallTitle(text = if (isRoot) "Hardware Tuning (Root Unlocked)" else "Hardware Tuning (Root Only)")
            MenuTileRow(
                left = MenuTile(
                    PcIcon.CHIP,
                    Color(0xFF3B82F6),
                    "CPU & GPU",
                    when {
                        isRoot -> "Clocks, governors & cores"
                        isBasic -> "Disabled in Basic Mode"
                        else -> "Disabled in Shizuku"
                    },
                    enabled = isRoot
                ) { onSwitchTab(2) },
                right = MenuTile(
                    PcIcon.MEMORY,
                    Color(0xFF06B6D4),
                    "SWAP / DDR",
                    when {
                        isRoot -> "ZRAM & subsystem DVFS"
                        isBasic -> "Disabled in Basic Mode"
                        else -> "Disabled in Shizuku"
                    },
                    enabled = isRoot
                ) { onOpenSub(SubScreen.MemoryStorage) }
            )
            MenuTileRow(
                left = MenuTile(
                    PcIcon.TUNER,
                    Color(0xFF8B5CF6),
                    "Kernel Mgr",
                    when {
                        isRoot -> "uclamp, MGLRU, TCP & I/O"
                        isBasic -> "Disabled in Basic Mode"
                        else -> "Disabled in Shizuku"
                    },
                    enabled = isRoot
                ) { onOpenSub(SubScreen.KernelManager) },
                right = MenuTile(
                    PcIcon.THERMO,
                    Color(0xFFEF4444),
                    "MI Thermal",
                    when {
                        miThermalUnlocked -> "AES decode, bind & KSU mod"
                        !DeviceCaps.isXiaomi -> "Xiaomi / HyperOS exclusive"
                        else -> "Requires Root (su)"
                    },
                    enabled = miThermalUnlocked
                ) { onOpenSub(SubScreen.ThermalEditor) }
            )
            MenuTileRow(
                left = MenuTile(
                    PcIcon.POWER,
                    Color(0xFFFF4D57),
                    "MTK Exclusive",
                    if (isRoot) "FPSGO, FBT & Outstanding Perf" else "Requires Root (su)",
                    enabled = isRoot
                ) { onOpenSub(SubScreen.MtkExclusive) },
                right = MenuTile(
                    PcIcon.OVERLAY,
                    Color(0xFF38BDF8),
                    "Display & DPI",
                    if (hasPriv) "HD / FHD / 2K / 4K & 30s guard" else "Needs Shizuku or Root",
                    enabled = hasPriv
                ) { onOpenSub(SubScreen.SystemToolbox(ToolboxSection.DISPLAY)) }
            )
        }
        item {
            SmallTitle(text = if (duchampUnlocked) "Battery, Power & Diagnostics" else "Battery, Power & Diagnostics")
            MenuTileRow(
                left = MenuTile(
                    PcIcon.BATTERY,
                    Color(0xFF0A84FF),
                    "Charging Stats",
                    "Kernel %, Wh, Power & Temp",
                    enabled = true
                ) { onOpenSub(SubScreen.ChargingStats) },
                right = MenuTile(
                    PcIcon.CHART,
                    Color(0xFF38BDF8),
                    "Power Monitor",
                    "Discharge curve & App scenes",
                    enabled = true
                ) { onOpenSub(SubScreen.PowerStats) }
            )
            MenuTileRow(
                left = MenuTile(
                    PcIcon.POWER,
                    Color(0xFF22C55E),
                    if (duchampUnlocked) "Bypass Power" else "Charge Control",
                    when {
                        duchampUnlocked -> "Duchamp bypass & daemon"
                        isRoot -> "Fake bypass, speed & limits"
                        isBasic -> "Live battery (Basic)"
                        else -> "Live battery (Root for ctrl)"
                    },
                    enabled = true
                ) { onSwitchTab(3) },
                right = MenuTile(
                    PcIcon.THERMO,
                    Color(0xFFF97316),
                    "Sensors & Log",
                    if (isRoot) "All zones, sleep & dmesg" else "Sensors & deep sleep",
                    enabled = true
                ) { onOpenSub(SubScreen.KernelInspector) }
            )
            MenuTileRow(
                left = MenuTile(PcIcon.WRENCH, Color(0xFF64748B), "Settings", "Updates, renderer & probe", enabled = true) { onOpenSub(SubScreen.Settings) },
                right = MenuTile(
                    PcIcon.SEARCH,
                    Color(0xFFEF4444),
                    "Panic Logs",
                    if (isRoot) "pstore, ramoops & last_kmsg" else "Requires Root (su)",
                    enabled = isRoot
                ) { onOpenSub(SubScreen.KernelPanicLogs) }
            )
        }
        }
    }
}

private data class MenuTile(
    val icon: PcIcon,
    val accent: Color,
    val title: String,
    val subtitle: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

@Composable
private fun MenuTileRow(left: MenuTile, right: MenuTile) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val compact = maxWidth < 380.dp
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 4.dp)
        ) {
            MenuTileCard(tile = left, compact = compact, modifier = Modifier.weight(1f).fillMaxHeight())
            MenuTileCard(tile = right, compact = compact, modifier = Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun MenuTileCard(tile: MenuTile, compact: Boolean = false, modifier: Modifier) {
    Card(
        modifier = modifier
            .heightIn(min = if (compact) 70.dp else 78.dp)
            .alpha(if (tile.enabled) 1f else 0.55f)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = tile.onClick)
                .padding(
                    horizontal = if (compact) 9.dp else 12.dp,
                    vertical = if (compact) 10.dp else 12.dp
                )
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(if (compact) 30.dp else 34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tile.accent.copy(alpha = 0.16f))
            ) {
                PerfCatIcon(tile.icon, tile.accent, size = if (compact) 16.dp else 18.dp)
            }
            Spacer(modifier = Modifier.width(if (compact) 8.dp else 10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tile.title,
                    fontSize = if (compact) 12.5.sp else 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = tile.subtitle,
                    fontSize = if (compact) 10.sp else 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
