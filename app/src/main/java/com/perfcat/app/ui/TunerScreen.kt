package com.perfcat.app.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.data.ClusterConfig
import com.perfcat.app.data.SubsystemClockInfo
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.MtkHardware
import com.perfcat.app.root.PrivilegeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class TunerState(
    val loaded: Boolean = false,
    val clusters: List<ClusterConfig> = emptyList(),
    val gpu: SubsystemClockInfo = SubsystemClockInfo("GPU (Mali-G615)", "", false, 0, 0, 0, emptyList(), 1_000_000.0),
    val gpuGov: String = "—",
    val gpuGovs: List<String> = emptyList(),
    val ddr: SubsystemClockInfo = SubsystemClockInfo("LPDDR5X DVFS", "", false, 0, 0, 0, emptyList(), 1_000_000.0),
    val ufs: SubsystemClockInfo = SubsystemClockInfo("UFS 4.0 DVFS", "", false, 0, 0, 0, emptyList(), 1_000_000.0),
    val ufsSched: String = "—",
    val ufsScheds: List<String> = emptyList(),
    val cpusets: Map<String, String> = emptyMap(),
    val kgsl: MtkHardware.AdrenoKgslKnobs = MtkHardware.AdrenoKgslKnobs()
)

private data class ChoicePrompt(
    val title: String,
    val options: List<String>,
    val selectedIndex: Int,
    val onPick: (Int) -> Unit
)

@Composable
fun TunerScreen(isVisible: Boolean = true, onOpenMtkExclusive: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val scope = rememberCoroutineScope()
    val repo = PerfCatApp.instance.repository
    var live by remember { mutableStateOf(repo.telemetry.value) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            repo.telemetry.collect { live = it }
        }
    }

    var reloadKey by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf(TunerState()) }
    var bootEnabled by remember { mutableStateOf(prefs.applyOnBoot) }
    var activeProfile by remember { mutableStateOf(prefs.savedGpuProfile) }

    var choicePrompt by remember { mutableStateOf<ChoicePrompt?>(null) }
    var cpusetPrompt by remember { mutableStateOf<Pair<String, String>?>(null) }

    val isRoot = live.privilegeMode == PrivilegeMode.ROOT

    if (!isRoot) {
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = when (live.privilegeMode) { PrivilegeMode.SHIZUKU -> "Disabled in Shizuku Mode"; PrivilegeMode.ADB -> "Disabled in ADB Mode"; PrivilegeMode.BASIC -> "Disabled in Basic Mode"; else -> "Root Access Required" },
                            fontSize = 16.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFEAB308)
                        )
                        Text(
                            text = "CPU/GPU frequency scaling, governors, DDR/UFS clock locks, cpusets, and core hotplug require Root (su) access and are disabled in non-root Shizuku mode.",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        Text(
                            text = if (live.privilegeMode == PrivilegeMode.BASIC) "Available in Basic Mode: Live Overview (RAM, Battery, CPU clocks, GPU info) + Floating Overlays & Choreographer FPS. Connect Shizuku for SurfaceFlinger game FPS & App Tools." else "Available in Shizuku mode: Floating Overlays, FPS Meter & Recording, Live Overview (MTK / Qualcomm / Exynos), Process Manager, Refresh Rate & App Freezer.",
                            fontSize = 12.5.sp,
                            color = Color(0xFF38BDF8)
                        )
                    }
                }
            }
        }
        return
    }

    LaunchedEffect(reloadKey, isVisible) {
        if (!isVisible && state.loaded) return@LaunchedEffect
        state = withContext(Dispatchers.IO) {
            val clusters = MtkHardware.readClusterConfigs()
            val gpu = MtkHardware.readGpuInfo()
            val (gGov, gGovs) = MtkHardware.readGpuGovernors()
            val ddr = MtkHardware.readDdrClockInfo()
            val ufs = MtkHardware.readUfsClockInfo()
            val (uSched, uScheds) = MtkHardware.readUfsScheduler()
            val csets = MtkHardware.readCpusets()
            val kgsl = MtkHardware.readAdrenoKgslKnobs()
            TunerState(true, clusters, gpu, gGov, gGovs, ddr, ufs, uSched, uScheds, csets, kgsl)
        }
    }

    choicePrompt?.let { p ->
        MiuixChoiceDialog(
            title = p.title,
            options = p.options,
            selectedIndex = p.selectedIndex,
            onDismiss = { choicePrompt = null },
            onSelect = p.onPick
        )
    }

    cpusetPrompt?.let { (group, currentVal) ->
        MiuixTextInputDialog(
            title = "Cpuset: $group",
            initialValue = currentVal,
            hint = "e.g. 0-3 or 0-7",
            onDismiss = { cpusetPrompt = null },
            onConfirm = { newVal ->
                if (newVal.isNotEmpty()) {
                    scope.launch(Dispatchers.IO) {
                        val ok = MtkHardware.writeCpuset(group, newVal)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, if (ok) "Updated $group -> $newVal" else "Failed to write $group", Toast.LENGTH_SHORT).show()
                            reloadKey++
                        }
                    }
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        // 1. PERSISTENCE & OEM RESET
        item(key = "header") {
            SmallTitle(text = if (DeviceCaps.isDuchamp) "MT6897 Control & Persistence (Duchamp)" else "${live.socName} Control & Persistence")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                MiuixSwitchRow(
                    title = "Apply Tuner on Boot",
                    summary = "Reapply saved cluster bounds, governors & GPU profile after reboot",
                    checked = bootEnabled
                ) { checked ->
                    bootEnabled = checked
                    prefs.applyOnBoot = checked
                }
                Box(modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 4.dp)) {
                    PillButton(text = "Reset CPU Ranges & Restore OEM Thermal Mode", modifier = Modifier.fillMaxWidth()) {
                        scope.launch(Dispatchers.IO) {
                            MtkHardware.resetCpuToOem(prefs)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, "Restored OEM CPU ranges & thermal mode", Toast.LENGTH_SHORT).show()
                                reloadKey++
                            }
                        }
                    }
                }
            }
        }

        // 2. CPU CLUSTERS (MIN, MAX, EXACT LOCK, & INDEPENDENT CPU GOVERNOR)
        items(state.clusters, key = { it.policyId }) { c ->
            SmallTitle(text = "${c.label} (CPU ${c.coreRange})")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                val liveClusterMhz = live.cores.firstOrNull { it.id == c.policyId }?.curFreqMhz ?: 0
                val curMhz = when {
                    liveClusterMhz > 0 -> "$liveClusterMhz MHz"
                    c.curFreqKhz > 0 -> "${c.curFreqKhz / 1000} MHz"
                    else -> "—"
                }
                MiuixValueRow("Current Clock", curMhz, valueColor = Color(0xFF38BDF8))

                MiuixValueRow("CPU Min Freq", "${c.minFreqKhz / 1000} MHz") {
                    if (c.availableFreqsKhz.isEmpty()) return@MiuixValueRow
                    val labels = c.availableFreqsKhz.map { "${it / 1000} MHz" }
                    choicePrompt = ChoicePrompt("Min Freq · ${c.label}", labels, c.availableFreqsKhz.indexOf(c.minFreqKhz)) { idx ->
                        val f = c.availableFreqsKhz[idx]
                        scope.launch(Dispatchers.IO) {
                            MtkHardware.applyClusterFreq(prefs, c.policyId, f, maxOf(f, c.maxFreqKhz), null)
                            prefs.saveBootCluster(c.policyId, f, maxOf(f, c.maxFreqKhz), c.governor)
                            withContext(Dispatchers.Main) { reloadKey++ }
                        }
                    }
                }

                MiuixValueRow("CPU Max Freq", "${c.maxFreqKhz / 1000} MHz") {
                    if (c.availableFreqsKhz.isEmpty()) return@MiuixValueRow
                    val labels = c.availableFreqsKhz.map { "${it / 1000} MHz" }
                    choicePrompt = ChoicePrompt("Max Freq · ${c.label}", labels, c.availableFreqsKhz.indexOf(c.maxFreqKhz)) { idx ->
                        val f = c.availableFreqsKhz[idx]
                        scope.launch(Dispatchers.IO) {
                            MtkHardware.applyClusterFreq(prefs, c.policyId, minOf(c.minFreqKhz, f), f, null)
                            prefs.saveBootCluster(c.policyId, minOf(c.minFreqKhz, f), f, c.governor)
                            withContext(Dispatchers.Main) { reloadKey++ }
                        }
                    }
                }

                MiuixValueRow(
                    title = "Exact Frequency Lock",
                    value = if (c.minFreqKhz == c.maxFreqKhz) "${c.maxFreqKhz / 1000} MHz" else "Default",
                    valueColor = if (c.minFreqKhz == c.maxFreqKhz) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                ) {
                    if (c.availableFreqsKhz.isEmpty()) return@MiuixValueRow
                    val labels = listOf("Default") + c.availableFreqsKhz.map { "${it / 1000} MHz" }
                    val sel = if (c.minFreqKhz == c.maxFreqKhz) (c.availableFreqsKhz.indexOf(c.maxFreqKhz) + 1) else 0
                    choicePrompt = ChoicePrompt("Lock Speed · ${c.label}", labels, sel) { idx ->
                        scope.launch(Dispatchers.IO) {
                            if (idx == 0) {
                                val lo = c.availableFreqsKhz.first()
                                val hi = c.availableFreqsKhz.last()
                                MtkHardware.applyClusterFreq(prefs, c.policyId, lo, hi, null)
                            } else {
                                val f = c.availableFreqsKhz[idx - 1]
                                MtkHardware.applyClusterFreq(prefs, c.policyId, f, f, null)
                                prefs.saveBootCluster(c.policyId, f, f, c.governor)
                            }
                            withContext(Dispatchers.Main) { reloadKey++ }
                        }
                    }
                }

                MiuixValueRow("CPU Governor", c.governor) {
                    if (c.availableGovernors.isEmpty()) {
                        Toast.makeText(context, "No available governors exposed", Toast.LENGTH_SHORT).show()
                        return@MiuixValueRow
                    }
                    choicePrompt = ChoicePrompt("CPU Governor · ${c.label}", c.availableGovernors, c.availableGovernors.indexOf(c.governor)) { idx ->
                        val gov = c.availableGovernors[idx]
                        scope.launch(Dispatchers.IO) {
                            val ok = MtkHardware.setClusterGovernor(c.policyId, gov)
                            prefs.saveBootCluster(c.policyId, c.minFreqKhz, c.maxFreqKhz, gov)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, if (ok) "${c.label} -> $gov" else "Kernel rejected $gov", Toast.LENGTH_SHORT).show()
                                reloadKey++
                            }
                        }
                    }
                }
            }
        }

        // 3. GPU — MALI-G615 MC6
        item(key = "gpu") {
            SmallTitle(text = "GPU — ${live.gpuRenderer} (${live.gpuFreqMhz} MHz)")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        GpuProfileBtn("Stock Balanced", activeProfile == "stock", Modifier.weight(1f)) {
                            activeProfile = "stock"
                            scope.launch(Dispatchers.IO) { MtkHardware.applyGpuProfile(prefs, "stock"); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                        GpuProfileBtn("Gaming Dynamic", activeProfile == "gaming", Modifier.weight(1f)) {
                            activeProfile = "gaming"
                            scope.launch(Dispatchers.IO) { MtkHardware.applyGpuProfile(prefs, "gaming"); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        GpuProfileBtn("Battery Saver", activeProfile == "battery", Modifier.weight(1f)) {
                            activeProfile = "battery"
                            scope.launch(Dispatchers.IO) { MtkHardware.applyGpuProfile(prefs, "battery"); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                        GpuProfileBtn("Extreme Beast", activeProfile == "extreme", Modifier.weight(1f), Color(0xFFEF4444)) {
                            activeProfile = "extreme"
                            scope.launch(Dispatchers.IO) { MtkHardware.applyGpuProfile(prefs, "extreme"); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                }

                MiuixValueRow("GPU Min Freq", state.gpu.formatMhz(state.gpu.minFreqRaw)) {
                    val freqs = state.gpu.availableFreqsRaw
                    if (freqs.isEmpty()) return@MiuixValueRow
                    choicePrompt = ChoicePrompt("GPU Min Freq", freqs.map { state.gpu.formatMhz(it) }, freqs.indexOf(state.gpu.minFreqRaw)) { idx ->
                        val f = freqs[idx]
                        scope.launch(Dispatchers.IO) { MtkHardware.applyGpuBounds(f, maxOf(f, state.gpu.maxFreqRaw)); withContext(Dispatchers.Main) { reloadKey++ } }
                    }
                }

                MiuixValueRow("GPU Max Freq", state.gpu.formatMhz(state.gpu.maxFreqRaw)) {
                    val freqs = state.gpu.availableFreqsRaw
                    if (freqs.isEmpty()) return@MiuixValueRow
                    choicePrompt = ChoicePrompt("GPU Max Freq", freqs.map { state.gpu.formatMhz(it) }, freqs.indexOf(state.gpu.maxFreqRaw)) { idx ->
                        val f = freqs[idx]
                        scope.launch(Dispatchers.IO) { MtkHardware.applyGpuBounds(minOf(state.gpu.minFreqRaw, f), f); withContext(Dispatchers.Main) { reloadKey++ } }
                    }
                }

                MiuixValueRow(
                    title = "GPU Speed Lock",
                    value = if (state.gpu.available && state.gpu.minFreqRaw == state.gpu.maxFreqRaw && state.gpu.maxFreqRaw > 0L)
                        state.gpu.formatMhz(state.gpu.maxFreqRaw) else "Default",
                    valueColor = if (state.gpu.minFreqRaw == state.gpu.maxFreqRaw && state.gpu.maxFreqRaw > 0L) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                ) {
                    val freqs = state.gpu.availableFreqsRaw
                    if (freqs.isEmpty()) return@MiuixValueRow
                    val labels = listOf("Default") + freqs.map { state.gpu.formatMhz(it) }
                    val sel = if (state.gpu.minFreqRaw == state.gpu.maxFreqRaw) (freqs.indexOf(state.gpu.maxFreqRaw) + 1) else 0
                    choicePrompt = ChoicePrompt("GPU Speed Lock", labels, sel) { idx ->
                        scope.launch(Dispatchers.IO) {
                            if (idx == 0) MtkHardware.applyGpuBounds(freqs.first(), freqs.last())
                            else { val f = freqs[idx - 1]; MtkHardware.applyGpuBounds(f, f) }
                            withContext(Dispatchers.Main) { reloadKey++ }
                        }
                    }
                }

                MiuixValueRow("GPU Governor", state.gpuGov) {
                    if (state.gpuGovs.isEmpty()) return@MiuixValueRow
                    choicePrompt = ChoicePrompt("GPU Governor", state.gpuGovs, state.gpuGovs.indexOf(state.gpuGov)) { idx ->
                        val gov = state.gpuGovs[idx]
                        scope.launch(Dispatchers.IO) {
                            val ok = MtkHardware.setGpuPowerPolicy(gov)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, if (ok) "GPU Governor -> $gov" else "Kernel rejected $gov", Toast.LENGTH_SHORT).show()
                                reloadKey++
                            }
                        }
                    }
                }

                if (state.kgsl.available) {
                    state.kgsl.forceClkOn?.let { cur ->
                        MiuixSwitchRow("Adreno Force Clock On", "KGSL force_clk_on — keeps GPU clock rails awake under load", cur) { v ->
                            scope.launch(Dispatchers.IO) { MtkHardware.setAdrenoKgslKnob("force_clk_on", v); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                    state.kgsl.forceBusOn?.let { cur ->
                        MiuixSwitchRow("Adreno Force Bus On", "KGSL force_bus_on — prevents GPU memory bus down-scaling", cur) { v ->
                            scope.launch(Dispatchers.IO) { MtkHardware.setAdrenoKgslKnob("force_bus_on", v); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                    state.kgsl.busSplit?.let { cur ->
                        MiuixSwitchRow("Adreno Bus Split", "KGSL bus_split — splits memory bus requests for efficiency", cur) { v ->
                            scope.launch(Dispatchers.IO) { MtkHardware.setAdrenoKgslKnob("bus_split", v); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                    state.kgsl.throttling?.let { cur ->
                        MiuixSwitchRow("Adreno Driver Throttling", "KGSL throttling — internal Adreno thermal/power throttling", cur) { v ->
                            scope.launch(Dispatchers.IO) { MtkHardware.setAdrenoKgslKnob("throttling", v); withContext(Dispatchers.Main) { reloadKey++ } }
                        }
                    }
                }
            }
        }

        // 4. LPDDR5X DDR SPEED CONTROLLER (GRANULAR MHZ: DEFAULT, 800..8533 MHz!)
        item(key = "ddr_speed") {
            SmallTitle(text = "${state.ddr.name} (${live.ddrFreqMhz} MHz)")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                if (state.ddr.available) {
                    val freqs = state.ddr.availableFreqsRaw
                    val isLocked = state.ddr.minFreqRaw == state.ddr.maxFreqRaw && state.ddr.maxFreqRaw > 0L
                    MiuixValueRow("Live Hardware DDR", "${live.ddrFreqMhz} MHz", valueColor = Color(0xFF38BDF8))
                    MiuixValueRow(
                        title = "DDR Speed Lock",
                        value = if (isLocked) state.ddr.formatMhz(state.ddr.maxFreqRaw) else "Default",
                        valueColor = if (isLocked) Color(0xFF22C55E) else MiuixTheme.colorScheme.primary
                    ) {
                        if (freqs.isEmpty()) return@MiuixValueRow
                        val labels = listOf("Default") + freqs.map { state.ddr.formatMhz(it) }
                        val sel = if (isLocked) (freqs.indexOf(state.ddr.maxFreqRaw) + 1).coerceAtLeast(0) else 0
                        choicePrompt = ChoicePrompt("DDR Speed (MHz)", labels, sel) { idx ->
                            scope.launch(Dispatchers.IO) {
                                val ok = if (idx == 0) {
                                    MtkHardware.resetDevfreqToDefault(prefs, "ddr", state.ddr).also { PerfCatApp.instance.repository.triggerImmediateRefresh() }
                                } else {
                                    val f = freqs[idx - 1]
                                    MtkHardware.applyDevfreqRange(prefs, "ddr", state.ddr.path, f, f).also { PerfCatApp.instance.repository.triggerImmediateRefresh() }
                                }
                                withContext(Dispatchers.Main) {
                                    val msg = if (idx == 0) "DDR restored to Default" else "DDR locked to ${state.ddr.formatMhz(freqs[idx - 1])}"
                                    Toast.makeText(context, if (ok) msg else "Kernel rejected DDR write", Toast.LENGTH_SHORT).show()
                                    reloadKey++
                                }
                            }
                        }
                    }
                    MiuixValueRow("DDR Min Freq", state.ddr.formatMhz(state.ddr.minFreqRaw)) {
                        if (freqs.isEmpty()) return@MiuixValueRow
                        choicePrompt = ChoicePrompt("DDR Min Freq", freqs.map { state.ddr.formatMhz(it) }, freqs.indexOf(state.ddr.minFreqRaw)) { idx ->
                            val f = freqs[idx]
                            scope.launch(Dispatchers.IO) {
                                MtkHardware.applyDevfreqRange(prefs, "ddr", state.ddr.path, f, maxOf(f, state.ddr.maxFreqRaw))
                                withContext(Dispatchers.Main) { reloadKey++ }
                            }
                        }
                    }
                    MiuixValueRow("DDR Max Freq", state.ddr.formatMhz(state.ddr.maxFreqRaw)) {
                        if (freqs.isEmpty()) return@MiuixValueRow
                        choicePrompt = ChoicePrompt("DDR Max Freq", freqs.map { state.ddr.formatMhz(it) }, freqs.indexOf(state.ddr.maxFreqRaw)) { idx ->
                            val f = freqs[idx]
                            scope.launch(Dispatchers.IO) {
                                MtkHardware.applyDevfreqRange(prefs, "ddr", state.ddr.path, minOf(state.ddr.minFreqRaw, f), f)
                                withContext(Dispatchers.Main) { reloadKey++ }
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.padding(14.dp)) {
                        Text(text = "LPDDR5X DVFSRC node not exposed", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
        }

        // 5. UFS 4.0 SPEED CONTROLLER (GRANULAR MHZ RADIO + MIN/MAX + SCHEDULER)
        item(key = "ufs_speed") {
            SmallTitle(text = "${state.ufs.name} Controller (${live.ufsFreqMhz} MHz)")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                if (state.ufs.available) {
                    val freqs = state.ufs.availableFreqsRaw
                    val isLocked = state.ufs.minFreqRaw == state.ufs.maxFreqRaw && state.ufs.maxFreqRaw > 0L
                    MiuixValueRow("Live UFS Clock", if (live.ufsFreqMhz > 0) "${live.ufsFreqMhz} MHz" else state.ufs.formatMhz(state.ufs.curFreqRaw), valueColor = Color(0xFF38BDF8))
                    MiuixValueRow(
                        title = "UFS Speed Lock",
                        value = if (isLocked) state.ufs.formatMhz(state.ufs.maxFreqRaw) else "Default",
                        valueColor = if (isLocked) Color(0xFF22C55E) else MiuixTheme.colorScheme.primary
                    ) {
                        if (freqs.isEmpty()) return@MiuixValueRow
                        val labels = listOf("Default") + freqs.map { state.ufs.formatMhz(it) }
                        val sel = if (isLocked) (freqs.indexOf(state.ufs.maxFreqRaw) + 1).coerceAtLeast(0) else 0
                        choicePrompt = ChoicePrompt("UFS Speed (MHz)", labels, sel) { idx ->
                            scope.launch(Dispatchers.IO) {
                                val ok = if (idx == 0) {
                                    MtkHardware.resetDevfreqToDefault(prefs, "ufs", state.ufs).also { PerfCatApp.instance.repository.triggerImmediateRefresh() }
                                } else {
                                    val f = freqs[idx - 1]
                                    MtkHardware.applyDevfreqRange(prefs, "ufs", state.ufs.path, f, f).also { PerfCatApp.instance.repository.triggerImmediateRefresh() }
                                }
                                withContext(Dispatchers.Main) {
                                    val msg = if (idx == 0) "UFS restored to Default" else "UFS locked to ${state.ufs.formatMhz(freqs[idx - 1])}"
                                    Toast.makeText(context, if (ok) msg else "Kernel rejected UFS write", Toast.LENGTH_SHORT).show()
                                    reloadKey++
                                }
                            }
                        }
                    }
                    MiuixValueRow("UFS Min Freq", state.ufs.formatMhz(state.ufs.minFreqRaw)) {
                        if (freqs.isEmpty()) return@MiuixValueRow
                        choicePrompt = ChoicePrompt("UFS Min Freq", freqs.map { state.ufs.formatMhz(it) }, freqs.indexOf(state.ufs.minFreqRaw)) { idx ->
                            val f = freqs[idx]
                            scope.launch(Dispatchers.IO) {
                                MtkHardware.applyDevfreqRange(prefs, "ufs", state.ufs.path, f, maxOf(f, state.ufs.maxFreqRaw)); PerfCatApp.instance.repository.triggerImmediateRefresh()
                                withContext(Dispatchers.Main) { reloadKey++ }
                            }
                        }
                    }
                    MiuixValueRow("UFS Max Freq", state.ufs.formatMhz(state.ufs.maxFreqRaw)) {
                        if (freqs.isEmpty()) return@MiuixValueRow
                        choicePrompt = ChoicePrompt("UFS Max Freq", freqs.map { state.ufs.formatMhz(it) }, freqs.indexOf(state.ufs.maxFreqRaw)) { idx ->
                            val f = freqs[idx]
                            scope.launch(Dispatchers.IO) {
                                MtkHardware.applyDevfreqRange(prefs, "ufs", state.ufs.path, minOf(state.ufs.minFreqRaw, f), f); PerfCatApp.instance.repository.triggerImmediateRefresh()
                                withContext(Dispatchers.Main) { reloadKey++ }
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.padding(14.dp)) {
                        Text(text = "UFS devfreq node not exposed", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }

                MiuixValueRow("UFS I/O Scheduler (All LUNs)", state.ufsSched) {
                    if (state.ufsScheds.isEmpty()) return@MiuixValueRow
                    choicePrompt = ChoicePrompt("UFS I/O Scheduler", state.ufsScheds, state.ufsScheds.indexOf(state.ufsSched)) { idx ->
                        val s = state.ufsScheds[idx]
                        scope.launch(Dispatchers.IO) {
                            MtkHardware.setUfsScheduler(s)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, "UFS scheduler -> $s", Toast.LENGTH_SHORT).show()
                                reloadKey++
                            }
                        }
                    }
                }
            }
        }

        // 5b. MTK / DIMENSITY EXCLUSIVE (FPSGO, FBT Ceiling, Outstanding performance)
        if (DeviceCaps.isDuchamp || live.socName.startsWith("MT", ignoreCase = true) || live.gpuVendor.contains("mtk", ignoreCase = true)) {
            item(key = "mtk_exclusive_entry") {
                SmallTitle(text = "MTK / Dimensity Exclusive")
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    MiuixValueRow(
                        title = "MTK Thermal, FPSGO & FBT Ceiling",
                        value = "Open",
                        summary = "Outstanding performance (TTJ), FPSGO & FBT ceiling toggles",
                        valueColor = Color(0xFFFF4D57),
                        onClick = onOpenMtkExclusive
                    )
                }
            }
        }

        // 6. CPUSET GROUPS
        item(key = "cpusets") {
            SmallTitle(text = "Cpuset Groups")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                listOf(
                    "background" to "Background",
                    "system-background" to "System Background",
                    "foreground" to "Foreground",
                    "top-app" to "Top App"
                ).forEach { (key, title) ->
                    val v = state.cpusets[key] ?: "0-7"
                    MiuixValueRow(title, v) { cpusetPrompt = key to v }
                }
            }
        }

        // 7. CORE HOTPLUG
        item(key = "hotplug") {
            SmallTitle(text = "Core Online (Hotplug)")
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (rowIdx in 0..1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            for (colIdx in 0..3) {
                                val id = rowIdx * 4 + colIdx
                                val online = live.cores.getOrNull(id)?.online ?: true
                                PillButton(
                                    text = "CPU$id ${if (online) "ON" else "OFF"}",
                                    active = online && id != 0,
                                    enabled = id != 0,
                                    accentColor = Color(0xFF2563EB),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    scope.launch(Dispatchers.IO) {
                                        val ok = MtkHardware.setCoreOnline(id, !online)
                                        withContext(Dispatchers.Main) {
                                            if (!ok) Toast.makeText(context, "Kernel rejected hotplug for CPU$id", Toast.LENGTH_SHORT).show()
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
}

@Composable
private fun GpuProfileBtn(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    accent: Color = MiuixTheme.colorScheme.primary,
    onClick: () -> Unit
) {
    PillButton(text = label, active = active, accentColor = accent, modifier = modifier, onClick = onClick)
}
