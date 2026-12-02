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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.KernelManager
import com.perfcat.app.root.KernelSnapshot
import com.perfcat.app.root.KernelSystemInfo
import com.perfcat.app.root.PrivilegeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class KernelChoice(
    val title: String,
    val options: List<String>,
    val selected: Int,
    val onPick: (Int) -> Unit
)

@Composable
fun KernelManagerScreen(
    onBack: () -> Unit,
    onOpenInspector: () -> Unit
) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val scope = rememberCoroutineScope()
    val repo = PerfCatApp.instance.repository
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isRoot = privMode == PrivilegeMode.ROOT

    var reloadKey by remember { mutableIntStateOf(0) }
    var snap by remember { mutableStateOf(KernelSnapshot()) }
    var activePreset by remember { mutableStateOf(prefs.savedUclampPreset) }
    var choice by remember { mutableStateOf<KernelChoice?>(null) }

    LaunchedEffect(reloadKey, isRoot) {
        if (isRoot) {
            snap = withContext(Dispatchers.IO) { KernelManager.readSnapshot() }
        }
    }

    choice?.let { c ->
        MiuixChoiceDialog(
            title = c.title,
            options = c.options,
            selectedIndex = c.selected,
            onDismiss = { choice = null },
            onSelect = c.onPick
        )
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "Kernel Manager",
            onBack = onBack,
            trailing = {
                PillButton(text = "Inspector") { onOpenInspector() }
            }
        )

        if (!isRoot) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = when (privMode) { PrivilegeMode.BASIC -> "Root Required (Basic Mode)"; PrivilegeMode.ADB -> "Root Required (ADB Mode)"; else -> "Root Required (Shizuku Mode)" },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFEAB308)
                        )
                        Text(
                            text = "EAS uclamp, MGLRU, Linux VM sysctls, TCP congestion control, and block storage tuning write directly to /dev/cpuctl, /proc/sys, and /sys/block and require Root (su).",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        PillButton(text = "Open Thermal & Kernel Inspector", active = true, modifier = Modifier.fillMaxWidth()) {
                            onOpenInspector()
                        }
                    }
                }
            }
            return@Column
        }

        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            // 1. Android EAS uclamp Scheduler
            item(key = "uclamp_card") {
                SmallTitle(text = "Android EAS Scheduler (uclamp)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    if (!snap.uclampSupported) {
                        Box(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "uclamp cgroup nodes (/dev/cpuctl/*/cpu.uclamp.min) not exposed on this kernel.",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    } else {
                        Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp)) {
                            Text(
                                text = "Quick Presets (reduces frame-time stutters without locking CPU clocks)",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                listOf("stock" to "Stock", "gaming" to "Gaming", "responsive" to "Snappy", "battery" to "Battery").forEach { (id, lbl) ->
                                    PillButton(text = lbl, active = activePreset == id, modifier = Modifier.weight(1f)) {
                                        activePreset = id
                                        scope.launch(Dispatchers.IO) {
                                            val ok = KernelManager.applyUclampPreset(prefs, id)
                                            withContext(Dispatchers.Main) {
                                                Toast.makeText(context, if (ok) "Applied uclamp: $lbl" else "Write failed", Toast.LENGTH_SHORT).show()
                                                reloadKey++
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        snap.uclampGroups.forEach { g ->
                            val latTag = when (g.latencySensitive) {
                                true -> " · lat_sens=1"
                                false -> " · lat_sens=0"
                                null -> ""
                            }
                            MiuixValueRow(
                                title = g.label,
                                value = "${g.minPct}% ~ ${g.maxPct}",
                                summary = "${g.name}$latTag",
                                valueColor = if (g.name == "top-app") Color(0xFF38BDF8) else MiuixTheme.colorScheme.primary
                            ) {
                                val opts = listOf(
                                    "Min 0% / Max max (Default)",
                                    "Min 10% / Max max",
                                    "Min 20% / Max max (Smooth)",
                                    "Min 30% / Max max (Gaming)",
                                    "Min 45% / Max max (Boost)",
                                    "Min 0% / Max 50% (Cap BG)",
                                    "Min 0% / Max 35% (Strict Cap)",
                                    "Toggle latency_sensitive (${if (g.latencySensitive == true) "OFF" else "ON"})"
                                )
                                choice = KernelChoice("uclamp · ${g.name}", opts, -1) { idx ->
                                    scope.launch(Dispatchers.IO) {
                                        val ok = when (idx) {
                                            0 -> KernelManager.writeUclamp(g.path, "0", "max")
                                            1 -> KernelManager.writeUclamp(g.path, "10", "max")
                                            2 -> KernelManager.writeUclamp(g.path, "20", "max")
                                            3 -> KernelManager.writeUclamp(g.path, "30", "max")
                                            4 -> KernelManager.writeUclamp(g.path, "45", "max")
                                            5 -> KernelManager.writeUclamp(g.path, "0", "50")
                                            6 -> KernelManager.writeUclamp(g.path, "0", "35")
                                            else -> KernelManager.writeUclamp(g.path, latencySensitive = !(g.latencySensitive ?: false))
                                        }
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(context, if (ok) "Updated ${g.name}" else "Write rejected", Toast.LENGTH_SHORT).show()
                                            reloadKey++
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. MGLRU & Linux VM Tunables
            item(key = "vm_mglru") {
                SmallTitle(text = "Memory Reclaim (MGLRU) & VM Sysctl")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    if (snap.mglruSupported) {
                        MiuixSwitchRow(
                            title = "Multi-Gen LRU (MGLRU)",
                            summary = "Modern Linux page reclaim (node=${snap.mglruEnabledRaw}) — lower kswapd CPU & faster app launches",
                            checked = snap.mglruEnabled
                        ) { v ->
                            scope.launch(Dispatchers.IO) {
                                KernelManager.setMglruEnabled(v)
                                withContext(Dispatchers.Main) { reloadKey++ }
                            }
                        }
                        MiuixValueRow("MGLRU Thrashing Guard (min_ttl_ms)", "${snap.mglruMinTtlMs} ms") {
                            val opts = listOf(0, 500, 1000, 1500, 2000, 3000)
                            choice = KernelChoice("MGLRU min_ttl_ms", opts.map { if (it == 0) "0 ms (Disabled)" else "$it ms" }, opts.indexOf(snap.mglruMinTtlMs)) { i ->
                                scope.launch(Dispatchers.IO) {
                                    KernelManager.setMglruMinTtlMs(opts[i])
                                    withContext(Dispatchers.Main) { reloadKey++ }
                                }
                            }
                        }
                    } else {
                        MiuixValueRow("Multi-Gen LRU (MGLRU)", "Unsupported", summary = "Requires Linux 5.15+ GKI with CONFIG_LRU_GEN") {}
                    }

                    MiuixValueRow("vm.vfs_cache_pressure", "${snap.vfsCachePressure}", summary = "Lower keeps file/inode cache longer in RAM") {
                        val opts = listOf(40, 60, 80, 100, 130, 160)
                        choice = KernelChoice("vm.vfs_cache_pressure", opts.map { "$it" }, opts.indexOf(snap.vfsCachePressure)) { i ->
                            scope.launch(Dispatchers.IO) { KernelManager.setVmSysctl("vfs_cache_pressure", opts[i]); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                    MiuixValueRow("vm.dirty_ratio", "${snap.dirtyRatio}%", summary = "Max dirty page % before synchronous disk flush") {
                        val opts = listOf(10, 15, 20, 30, 40)
                        choice = KernelChoice("vm.dirty_ratio", opts.map { "$it%" }, opts.indexOf(snap.dirtyRatio)) { i ->
                            scope.launch(Dispatchers.IO) { KernelManager.setVmSysctl("dirty_ratio", opts[i]); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                    MiuixValueRow("vm.dirty_background_ratio", "${snap.dirtyBgRatio}%", summary = "Background writeback start threshold") {
                        val opts = listOf(3, 5, 10, 15, 20)
                        choice = KernelChoice("vm.dirty_background_ratio", opts.map { "$it%" }, opts.indexOf(snap.dirtyBgRatio)) { i ->
                            scope.launch(Dispatchers.IO) { KernelManager.setVmSysctl("dirty_background_ratio", opts[i]); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                    MiuixValueRow("vm.stat_interval", "${snap.statInterval} s", summary = "Kernel VM stats update period (higher reduces wakeups)") {
                        val opts = listOf(1, 5, 10, 15, 30)
                        choice = KernelChoice("vm.stat_interval", opts.map { "$it s" }, opts.indexOf(snap.statInterval)) { i ->
                            scope.launch(Dispatchers.IO) { KernelManager.setVmSysctl("stat_interval", opts[i]); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                }
            }

            // 3. Network TCP Congestion Control
            item(key = "tcp_net") {
                SmallTitle(text = "Network Stack")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow(
                        title = "TCP Congestion Control",
                        value = snap.tcpActive,
                        summary = if (snap.tcpAvailable.isNotEmpty()) "Available: ${snap.tcpAvailable.joinToString(", ")}" else "Kernel TCP algorithm",
                        valueColor = Color(0xFF22C55E)
                    ) {
                        if (snap.tcpAvailable.isEmpty()) return@MiuixValueRow
                        choice = KernelChoice("TCP Congestion Algorithm", snap.tcpAvailable, snap.tcpAvailable.indexOf(snap.tcpActive)) { i ->
                            val picked = snap.tcpAvailable[i]
                            scope.launch(Dispatchers.IO) {
                                val ok = KernelManager.setTcpCongestion(prefs, picked)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, if (ok) "TCP congestion -> $picked" else "Failed to switch", Toast.LENGTH_SHORT).show()
                                    reloadKey++
                                }
                            }
                        }
                    }
                }
            }

            // 4. Universal Storage Block Tuning (UFS + eMMC + NVMe)
            item(key = "storage_block") {
                val st = snap.storage
                SmallTitle(text = "Universal Block Storage (${st.deviceType})")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow(
                        title = "I/O Scheduler",
                        value = st.activeScheduler,
                        summary = if (st.devices.isNotEmpty()) "Blocks: ${st.devices.take(5).joinToString(", ")}" else "No writable block queues found"
                    ) {
                        if (st.availableSchedulers.isEmpty()) return@MiuixValueRow
                        choice = KernelChoice("${st.deviceType} I/O Scheduler", st.availableSchedulers, st.availableSchedulers.indexOf(st.activeScheduler)) { i ->
                            val picked = st.availableSchedulers[i]
                            scope.launch(Dispatchers.IO) {
                                KernelManager.setStorageScheduler(picked)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Applied scheduler: $picked", Toast.LENGTH_SHORT).show()
                                    reloadKey++
                                }
                            }
                        }
                    }
                    MiuixValueRow("Read-Ahead Buffer", "${st.readAheadKb} KB", summary = "128–256 KB for low-latency random I/O; 512–1024 KB for large sequential loads") {
                        val opts = listOf(128, 256, 512, 1024, 2048)
                        choice = KernelChoice("Block read_ahead_kb", opts.map { "$it KB" }, opts.indexOf(st.readAheadKb)) { i ->
                            scope.launch(Dispatchers.IO) {
                                KernelManager.setStorageReadAheadKb(prefs, opts[i])
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Read-ahead -> ${opts[i]} KB", Toast.LENGTH_SHORT).show()
                                    reloadKey++
                                }
                            }
                        }
                    }
                    if (st.iostatsEnabled != null) {
                        MiuixSwitchRow(
                            title = "Block I/O Stats Accounting",
                            summary = "Disabling iostats slightly lowers block queue CPU overhead during heavy writes",
                            checked = st.iostatsEnabled
                        ) { v ->
                            scope.launch(Dispatchers.IO) {
                                KernelManager.setStorageIostats(v)
                                withContext(Dispatchers.Main) { reloadKey++ }
                            }
                        }
                    }
                    Box(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp)) {
                        PillButton(text = "Run Storage TRIM (fstrim)", active = true, modifier = Modifier.fillMaxWidth()) {
                            scope.launch(Dispatchers.IO) {
                                val msg = KernelManager.runFsTrim()
                                withContext(Dispatchers.Main) { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDurationCompact(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) "${h}h ${m}m" else "${m}m ${s}s"
}

@Composable
fun KernelInspectorScreen(onBack: () -> Unit, onOpenPanicLogs: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val repo = PerfCatApp.instance.repository
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isRoot = privMode == PrivilegeMode.ROOT

    var info by remember { mutableStateOf<KernelSystemInfo?>(null) }
    var zoneQuery by remember { mutableStateOf("") }
    var hideZeroZones by remember { mutableStateOf(true) }
    var dmesgFilter by remember { mutableIntStateOf(0) }
    var dmesgLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var reloadKey by remember { mutableIntStateOf(0) }

    // Live 2s auto-refresh for thermal zones & deep sleep metrics
    LaunchedEffect(reloadKey) {
        while (true) {
            info = withContext(Dispatchers.IO) { KernelManager.readSystemAndThermals() }
            delay(2000L)
        }
    }

    LaunchedEffect(dmesgFilter, reloadKey, isRoot) {
        dmesgLines = withContext(Dispatchers.IO) { KernelManager.readDmesgTail(dmesgFilter) }
    }

    val curInfo = info
    val filteredZones = remember(curInfo, zoneQuery, hideZeroZones) {
        val q = zoneQuery.trim().lowercase()
        (curInfo?.thermalZones ?: emptyList()).filter { z ->
            val okTemp = !hideZeroZones || z.tempC > 0.5f
            val okQ = q.isEmpty() || z.type.lowercase().contains(q) || z.zoneName.lowercase().contains(q)
            okTemp && okQ
        }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "Thermal & Kernel Inspector",
            onBack = onBack,
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isRoot) {
                        PillButton(text = "Panic Logs", active = true, accentColor = Color(0xFFEF4444)) { onOpenPanicLogs() }
                    }
                    PillButton(text = "Refresh") { reloadKey++ }
                }
            }
        )

        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            item(key = "sys_info") {
                SmallTitle(text = "Kernel & Deep Sleep Telemetry")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = curInfo?.kernelRelease ?: "Loading kernel...",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF38BDF8)
                        )
                        Text(
                            text = curInfo?.kernelVersionFull.orEmpty(),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text(text = "SELinux", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                val se = curInfo?.selinuxMode ?: "—"
                                Text(
                                    text = se,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (se.equals("Enforcing", true)) Color(0xFF22C55E) else Color(0xFFEAB308)
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(text = "Awake", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Text(
                                    text = formatDurationCompact(curInfo?.awakeMs ?: 0L),
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(text = "Deep Sleep", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                val dsStr = curInfo?.let { "${formatDurationCompact(it.deepSleepMs)} (${String.format("%.0f%%", it.deepSleepPct)})" } ?: "—"
                                Text(
                                    text = dsStr,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF22C55E)
                                )
                            }
                        }
                    }
                }
            }

            item(key = "tz_header") {
                SmallTitle(text = "All Thermal Zones (${filteredZones.size} live)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
                        PerfCatIcon(PcIcon.SEARCH, MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 15.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (zoneQuery.isEmpty()) Text(text = "Filter sensor (gpu, cpu, mfg, skin...)", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            BasicTextField(
                                value = zoneQuery,
                                onValueChange = { zoneQuery = it },
                                singleLine = true,
                                textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 13.sp),
                                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                .clickable { hideZeroZones = !hideZeroZones }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text(text = if (hideZeroZones) "Active" else "All", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurface)
                        }
                    }
                }
            }

            if (filteredZones.isEmpty()) {
                item(key = "tz_empty") {
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Box(modifier = Modifier.padding(14.dp)) {
                            Text(text = "No readable thermal zones match your filter.", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }
            } else {
                item(key = "tz_list_card") {
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            filteredZones.forEach { z ->
                                val tCol = when {
                                    z.tempC >= 70f -> Color(0xFFEF4444)
                                    z.tempC >= 48f -> Color(0xFFF59E0B)
                                    else -> Color(0xFF22C55E)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = z.type, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(text = z.zoneName, fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    }
                                    Text(
                                        text = String.format("%.1f°C", z.tempC),
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        color = tCol
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "dmesg_card") {
                SmallTitle(text = "Kernel Log (dmesg tail)")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(0 to "All", 1 to "Errors", 2 to "Thermal", 3 to "GPU").forEach { (id, lbl) ->
                                PillButton(text = lbl, active = dmesgFilter == id, modifier = Modifier.weight(1f)) {
                                    dmesgFilter = id
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                .padding(10.dp)
                        ) {
                            Text(
                                text = dmesgLines.joinToString("\n"),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                            )
                        }
                    }
                }
            }
        }
    }
}
