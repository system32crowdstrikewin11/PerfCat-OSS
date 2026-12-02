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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.LoadedThermalConfig
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.ThermalConfigEntry
import com.perfcat.app.root.ThermalCrypto
import com.perfcat.app.root.ThermalEditorController
import com.perfcat.app.root.ThermalTripPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * MI Thermal Editor (Xiaomi / Redmi / POCO Exclusive):
 * - Auto-decrypts AES-128-CBC PKCS#7 `/odm/etc/thermal-*.conf` blobs (`thermalopenssl.h`)
 * - Structured [SECTION] editor preserving unknown lines & whitespace + full Raw Decrypted Text mode
 * - Real-time SS-* parallel trig/clr/target validation before re-encrypting & bind-mounting
 * - Protects unsupported binary configs (like `chg-only`) from accidental overwrite
 */
@Composable
fun ThermalEditorScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isRoot = privMode == PrivilegeMode.ROOT
    val miAllowed = isRoot && DeviceCaps.isXiaomi

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Config Files, 1 = Kernel Trips
    var reloadKey by remember { mutableIntStateOf(0) }
    var configs by remember { mutableStateOf<List<ThermalConfigEntry>>(emptyList()) }
    var trips by remember { mutableStateOf<List<ThermalTripPoint>>(emptyList()) }
    var sconfigVal by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(true) }

    var loadedCfg by remember { mutableStateOf<LoadedThermalConfig?>(null) }
    var editorText by remember { mutableStateOf("") }
    var editorMode by remember { mutableIntStateOf(0) } // 0 = Sections, 1 = Raw Text
    var editorSearch by remember { mutableStateOf("") }
    var expandedSection by remember { mutableStateOf<String?>(null) }
    val pendingLineEdits = remember { mutableStateMapOf<Int, String>() }
    var busy by remember { mutableStateOf(false) }
    var showCustomPathDialog by remember { mutableStateOf(false) }
    var editingTrip by remember { mutableStateOf<ThermalTripPoint?>(null) }

    fun effectiveText(): String =
        if (pendingLineEdits.isEmpty()) editorText else ThermalCrypto.applyLineEdits(editorText, pendingLineEdits)

    fun flushSectionEditsToRaw() {
        if (pendingLineEdits.isNotEmpty()) {
            editorText = ThermalCrypto.applyLineEdits(editorText, pendingLineEdits)
            pendingLineEdits.clear()
        }
    }

    LaunchedEffect(reloadKey, miAllowed) {
        if (!miAllowed) { loading = false; return@LaunchedEffect }
        loading = true
        val (cfgs, tps, sc) = withContext(Dispatchers.IO) {
            Triple(
                ThermalEditorController.discoverThermalConfigs(),
                ThermalEditorController.readKernelTripPoints(),
                ThermalEditorController.readXiaomiSconfig()
            )
        }
        configs = cfgs
        trips = tps
        sconfigVal = sc
        loading = false
    }

    if (showCustomPathDialog) {
        MiuixTextInputDialog(
            title = "Open Custom MI Thermal Config",
            initialValue = "/odm/etc/thermal-tgame.conf",
            hint = "/odm/etc/thermal-*.conf",
            onDismiss = { showCustomPathDialog = false }
        ) { p ->
            val clean = p.trim()
            if (clean.startsWith("/")) {
                scope.launch(Dispatchers.IO) {
                    val entry = ThermalConfigEntry(clean, clean.substringAfterLast('/'), 0L)
                    val loaded = ThermalEditorController.readConfigDecoded(entry)
                    withContext(Dispatchers.Main) {
                        loadedCfg = loaded
                        editorText = loaded.decodedText
                        pendingLineEdits.clear()
                        editorSearch = ""
                        expandedSection = null
                        editorMode = 0
                    }
                }
            }
        }
    }

    editingTrip?.let { tp ->
        MiuixTextInputDialog(
            title = "Edit Trip Point (${tp.zoneType})",
            initialValue = tp.tempC.toInt().toString(),
            hint = "Temperature in °C (35..115)",
            onDismiss = { editingTrip = null }
        ) { str ->
            val deg = str.trim().toIntOrNull()
            if (deg != null) {
                scope.launch(Dispatchers.IO) {
                    val (_, msg) = ThermalEditorController.writeTripPointTempC(tp, deg)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        reloadKey++
                    }
                }
            }
        }
    }

    val curLoaded = loadedCfg
    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = curLoaded?.entry?.name ?: "MI Thermal Editor",
            onBack = {
                if (curLoaded != null) {
                    loadedCfg = null
                    pendingLineEdits.clear()
                } else {
                    onBack()
                }
            },
            trailing = {
                if (curLoaded == null && miAllowed) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PillButton(text = "Path") { showCustomPathDialog = true }
                        PillButton(text = "Reload") { reloadKey++ }
                    }
                } else if (curLoaded != null) {
                    PillButton(text = "Restore", accentColor = Color(0xFFEF4444), enabled = !busy) {
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = ThermalEditorController.restoreBackup(curLoaded.entry.path)
                            val fresh = ThermalEditorController.readConfigDecoded(curLoaded.entry)
                            withContext(Dispatchers.Main) {
                                busy = false
                                loadedCfg = fresh
                                editorText = fresh.decodedText
                                pendingLineEdits.clear()
                                reloadKey++
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        )

        if (!miAllowed) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (!DeviceCaps.isXiaomi) "MI Thermal Editor — Xiaomi Exclusive" else "Root Required (MI Thermal Editor)",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFEAB308)
                        )
                        Text(
                            text = if (!DeviceCaps.isXiaomi) {
                                "MI Thermal Editor is designed exclusively for Xiaomi, Redmi, and POCO devices (mi_thermald / thermal-*.conf / sconfig). Your device (${DeviceCaps.deviceCodename}) is not a Xiaomi model."
                            } else {
                                "Reading, decrypting, live bind-mounting, and exporting Magisk/KernelSU MI Thermal overrides requires Root (su) access."
                            },
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
            }
            return
        }

        if (curLoaded != null) {
            if (!curLoaded.isSupported) {
                Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = "Unsupported / Protected Config", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFFEF4444))
                            Text(text = curLoaded.entry.path, fontSize = 11.5.sp, color = Color(0xFF38BDF8))
                            Text(
                                text = curLoaded.unsupportedReason ?: "This file cannot be decrypted with standard Xiaomi AES-128-CBC thermal key and will not be overwritten.",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
                return
            }

            val mergedText = effectiveText()
            val validationError = remember(mergedText) { ThermalCrypto.validateConfig(mergedText) }
            val sections = remember(editorText) { ThermalCrypto.parseSections(editorText) }

            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = curLoaded.entry.path,
                        fontSize = 11.sp,
                        color = Color(0xFF38BDF8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (curLoaded.isEncrypted) "AES-128-CBC DECODED" else "PLAIN TEXT",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (curLoaded.isEncrypted) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }

                // Mode Switch: Sections (lossless structured editor) | Raw Decrypted Text
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(text = "Sections (${sections.size})", active = editorMode == 0, modifier = Modifier.weight(1f)) {
                        if (editorMode != 0) editorMode = 0
                    }
                    PillButton(text = "Raw Text", active = editorMode == 1, modifier = Modifier.weight(1f)) {
                        if (editorMode != 1) {
                            flushSectionEditsToRaw()
                            editorMode = 1
                        }
                    }
                }

                if (validationError != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFFEF4444).copy(alpha = 0.16f))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(text = validationError, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = Color(0xFFEF4444))
                    }
                }

                // Search bar
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    PerfCatIcon(PcIcon.SEARCH, MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 15.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    BasicTextField(
                        value = editorSearch,
                        onValueChange = { editorSearch = it },
                        singleLine = true,
                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 12.5.sp),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (editorSearch.isEmpty()) {
                                Text("Filter sections or lines (e.g. CPU0, GPU, BAT, trig)...", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                            inner()
                        }
                    )
                    if (editorSearch.isNotEmpty()) {
                        Text(text = "Clear", fontSize = 11.5.sp, color = Color(0xFF38BDF8), modifier = Modifier.clickable { editorSearch = "" })
                    }
                }

                // Action Bar: Apply Live (Bind) | Magisk/KSU Mod | Restart
                val canSave = !busy && validationError == null
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(
                        text = if (busy) "..." else "Apply Live (Bind)",
                        active = true,
                        accentColor = Color(0xFF22C55E),
                        enabled = canSave,
                        modifier = Modifier.weight(1f)
                    ) {
                        flushSectionEditsToRaw()
                        val toSave = editorText
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = ThermalEditorController.applyLiveBindMount(curLoaded.entry.path, toSave, curLoaded.isEncrypted)
                            withContext(Dispatchers.Main) {
                                busy = false
                                reloadKey++
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    PillButton(
                        text = if (busy) "..." else "Magisk/KSU Mod",
                        active = true,
                        accentColor = Color(0xFF38BDF8),
                        enabled = canSave,
                        modifier = Modifier.weight(1f)
                    ) {
                        flushSectionEditsToRaw()
                        val toSave = editorText
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = ThermalEditorController.exportToRootModule(curLoaded.entry.path, toSave, curLoaded.isEncrypted)
                            withContext(Dispatchers.Main) {
                                busy = false
                                reloadKey++
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    PillButton(text = "Restart", enabled = !busy, modifier = Modifier.weight(0.62f)) {
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = ThermalEditorController.restartThermalDaemons()
                            withContext(Dispatchers.Main) { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
                        }
                    }
                }

                if (editorMode == 0 && sections.isNotEmpty()) {
                    val q = editorSearch.trim().lowercase()
                    val filteredSecs = remember(sections, q) {
                        if (q.isEmpty()) sections else sections.filter { s ->
                            s.name.lowercase().contains(q) || s.entries.any { it.key.lowercase().contains(q) || it.value.lowercase().contains(q) }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        items(filteredSecs, key = { "${it.name}_${it.headerLineIndex}" }) { sec ->
                            val isOpen = expandedSection == sec.name || q.isNotEmpty()
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            expandedSection = if (expandedSection == sec.name) null else sec.name
                                        }
                                    ) {
                                        Text(
                                            text = "[${sec.name}]",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (sec.isSsSection) Color(0xFF38BDF8) else Color(0xFF22C55E),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "${sec.entries.size} keys ${if (isOpen) "▾" else "›"}",
                                            fontSize = 11.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                    }
                                    if (isOpen) {
                                        sec.entries.forEach { kv ->
                                            val curVal = pendingLineEdits[kv.lineIndex] ?: kv.value
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.055f))
                                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(text = kv.key, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                                BasicTextField(
                                                    value = curVal,
                                                    onValueChange = { nv ->
                                                        if (nv == kv.value) pendingLineEdits.remove(kv.lineIndex)
                                                        else pendingLineEdits[kv.lineIndex] = nv
                                                    },
                                                    textStyle = TextStyle(
                                                        color = MiuixTheme.colorScheme.onSurface,
                                                        fontSize = 12.sp,
                                                        fontFamily = FontFamily.Monospace
                                                    ),
                                                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Card(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        if (editorSearch.isNotBlank()) {
                            val q = editorSearch.trim().lowercase()
                            val matched = remember(editorText, q) {
                                editorText.lines().mapIndexedNotNull { idx, l ->
                                    if (l.lowercase().contains(q)) "${idx + 1}: $l" else null
                                }.take(300)
                            }
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                item {
                                    Text("${matched.size} matching lines (clear filter to edit full text)", fontSize = 11.sp, color = Color(0xFF38BDF8))
                                }
                                items(matched) { mLine ->
                                    Text(text = mLine, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurface)
                                }
                            }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                                item {
                                    BasicTextField(
                                        value = editorText,
                                        onValueChange = { editorText = it },
                                        textStyle = TextStyle(
                                            color = MiuixTheme.colorScheme.onSurface,
                                            fontSize = 11.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            lineHeight = 16.sp
                                        ),
                                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
            return
        }

        // Top segmented tabs: Config Files | Kernel Trip Points
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            PillButton(text = "Thermal Configs (${configs.size})", active = activeTab == 0, modifier = Modifier.weight(1f)) { activeTab = 0 }
            PillButton(text = "Kernel Trips (${trips.size})", active = activeTab == 1, modifier = Modifier.weight(1f)) { activeTab = 1 }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (activeTab == 0) {
                item(key = "th_info") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(text = "MI Thermal Editor (AES-128-CBC Auto-Decode)", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                            Text(
                                text = "Automatically decrypts Xiaomi /odm/etc/thermal-*.conf files for structured section & raw text editing, validates SS-* trig/clr/target rules, and re-encrypts before live bind-mount or Magisk/KSU export.",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PillButton(text = "Restart mi_thermald", modifier = Modifier.weight(1f)) {
                                    scope.launch(Dispatchers.IO) {
                                        val (_, msg) = ThermalEditorController.restartThermalDaemons()
                                        withContext(Dispatchers.Main) { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
                                    }
                                }
                                PillButton(text = "Remove Module", accentColor = Color(0xFFEF4444), modifier = Modifier.weight(0.7f)) {
                                    scope.launch(Dispatchers.IO) {
                                        val (_, msg) = ThermalEditorController.removeRootModule()
                                        withContext(Dispatchers.Main) {
                                            reloadKey++
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (loading) {
                    item(key = "th_loading") {
                        Text(text = "Scanning /odm/etc, /vendor/etc, /system/etc...", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(8.dp))
                    }
                } else if (configs.isEmpty()) {
                    item(key = "th_none") {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(text = "No standard thermal*.conf files found", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEAB308))
                                Text(text = "Tap 'Kernel Trips' above or tap 'Path' to open a custom path.", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }
                } else {
                    items(configs, key = { it.path }) { cfg ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch(Dispatchers.IO) {
                                            val loaded = ThermalEditorController.readConfigDecoded(cfg)
                                            withContext(Dispatchers.Main) {
                                                loadedCfg = loaded
                                                editorText = loaded.decodedText
                                                pendingLineEdits.clear()
                                                editorSearch = ""
                                                expandedSection = null
                                                editorMode = 0
                                            }
                                        }
                                    }
                                    .padding(14.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = cfg.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(text = "${cfg.path} · ${(cfg.sizeBytes / 1024L).coerceAtLeast(1L)} KB", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                val (badgeTxt, badgeCol) = when {
                                    cfg.hasLiveBindMount -> "LIVE" to Color(0xFF22C55E)
                                    cfg.hasModuleOverride -> "MOD" to Color(0xFF38BDF8)
                                    cfg.hasBackup -> "BAK" to Color(0xFFEAB308)
                                    else -> "Edit ›" to MiuixTheme.colorScheme.onSurfaceVariantSummary
                                }
                                Text(text = badgeTxt, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = badgeCol)
                            }
                        }
                    }
                }
            } else {
                if (sconfigVal != null) {
                    item(key = "xiaomi_sconfig") {
                        SmallTitle(text = "Xiaomi / MIUI Thermal Profile (sconfig = $sconfigVal)")
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                                listOf(0 to "Default", 10 to "Extreme", 13 to "Game", 20 to "Perf").forEach { (id, lbl) ->
                                    PillButton(text = lbl, active = sconfigVal == id, modifier = Modifier.weight(1f)) {
                                        scope.launch(Dispatchers.IO) {
                                            val ok = ThermalEditorController.writeXiaomiSconfig(id)
                                            withContext(Dispatchers.Main) {
                                                if (ok) sconfigVal = id
                                                Toast.makeText(context, if (ok) "Applied sconfig=$id ($lbl)" else "Failed setting sconfig", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                items(trips, key = { "${it.zoneName}_${it.tripIndex}" }) { tp ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = tp.writable) { editingTrip = tp }
                                .padding(horizontal = 14.dp, vertical = 11.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "${tp.zoneType} · Trip #${tp.tripIndex} (${tp.tripType})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(text = "${tp.zoneName} · ${if (tp.writable) "Writable (tap to edit)" else "Read-only"}", fontSize = 11.sp, color = if (tp.writable) Color(0xFF22C55E) else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                            Text(text = "${tp.tempC.toInt()}°C", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = if (tp.tempC >= 80f) Color(0xFFEF4444) else Color(0xFF38BDF8))
                        }
                    }
                }
            }
        }
    }
}
