package com.perfcat.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.core.content.FileProvider
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.KernelPanicController
import com.perfcat.app.root.PanicBootSummary
import com.perfcat.app.root.PanicLogEntry
import com.perfcat.app.root.ParsedPanicLog
import com.perfcat.app.root.PrivilegeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Effortless Last Kernel Panic & Crash Log Viewer:
 * - Shows last boot/reset reason (`ro.boot.bootreason`, MTK AED, powerup_reason) with crash highlight
 * - Auto-discovers `/sys/fs/pstore` (dmesg-ramoops / console-ramoops), `/proc/last_kmsg`,
 *   `/data/system/dropbox` (auto-gunzips `.gz`), MediaTek `aee_exp`, and current-boot dmesg faults
 * - Auto-extracts the fatal Panic/Oops/BUG signature + supports Panic/Trace/Errors filter chips,
 *   live search, 1-tap Copy Crash Snippet, and full `.txt` Share export.
 */
@Composable
fun KernelPanicScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isRoot = privMode == PrivilegeMode.ROOT

    var reloadKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var bootSummary by remember { mutableStateOf(PanicBootSummary()) }
    var entries by remember { mutableStateOf<List<PanicLogEntry>>(emptyList()) }

    var activeParsed by remember { mutableStateOf<ParsedPanicLog?>(null) }
    var openingLog by remember { mutableStateOf(false) }
    var filterMode by remember { mutableIntStateOf(0) } // 0=All, 1=Panic/Oops, 2=Call Trace, 3=Errors
    var searchQuery by remember { mutableStateOf("") }
    var filteredLines by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }

    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }

    LaunchedEffect(reloadKey, isRoot) {
        if (!isRoot) { loading = false; return@LaunchedEffect }
        loading = true
        val (bs, list) = withContext(Dispatchers.IO) {
            KernelPanicController.readBootSummary() to KernelPanicController.discoverPanicLogs()
        }
        bootSummary = bs
        entries = list
        loading = false
    }

    LaunchedEffect(activeParsed, filterMode, searchQuery) {
        val p = activeParsed
        if (p == null) {
            filteredLines = emptyList()
            return@LaunchedEffect
        }
        filteredLines = withContext(Dispatchers.Default) {
            val base: List<Pair<Int, String>> = when (filterMode) {
                1 -> p.fatalLineIndices.map { it to p.lines[it] }
                2 -> (p.fatalLineIndices + p.callTraceIndices).distinct().sorted().map { it to p.lines[it] }
                3 -> p.errorLineIndices.map { it to p.lines[it] }
                else -> p.lines.mapIndexed { idx, line -> idx to line }
            }
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) base else base.filter { it.second.lowercase().contains(q) }
        }
    }

    val curParsed = activeParsed
    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = curParsed?.entry?.title ?: "Last Kernel Panic Logs",
            onBack = {
                if (curParsed != null) {
                    activeParsed = null
                    filterMode = 0
                    searchQuery = ""
                } else {
                    onBack()
                }
            },
            trailing = {
                if (curParsed != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PillButton(text = "Copy") {
                            val snippet = KernelPanicController.buildCrashSnippet(bootSummary, curParsed)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("PerfCat Kernel Panic", snippet))
                            Toast.makeText(context, "Copied crash summary & trace", Toast.LENGTH_SHORT).show()
                        }
                        PillButton(text = "Export", active = true, accentColor = Color(0xFF38BDF8)) {
                            scope.launch(Dispatchers.IO) {
                                val f = KernelPanicController.exportFullLogToFile(context, curParsed.entry)
                                withContext(Dispatchers.Main) {
                                    if (f == null) {
                                        Toast.makeText(context, "Export failed", Toast.LENGTH_SHORT).show()
                                        return@withContext
                                    }
                                    Toast.makeText(context, "Saved: ${f.name}", Toast.LENGTH_SHORT).show()
                                    try {
                                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            putExtra(Intent.EXTRA_SUBJECT, "PerfCat Kernel Panic Log")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(send, "Share Kernel Panic Log"))
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }
                } else if (isRoot) {
                    PillButton(text = "Reload") { reloadKey++ }
                }
            }
        )

        if (!isRoot) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = "Root Required", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEAB308))
                        Text(
                            text = "Reading /sys/fs/pstore (ramoops), /proc/last_kmsg, /data/system/dropbox, and MTK AEE crash dumps requires Root (su) privileges.",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
            }
            return
        }

        if (curParsed != null) {
            // Log Reader View
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                // Detected Crash Signature Card
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = if (curParsed.fatalLineIndices.isNotEmpty()) "Detected Panic / Fatal Line" else "Log Summary",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (curParsed.fatalLineIndices.isNotEmpty()) Color(0xFFEF4444) else Color(0xFF38BDF8),
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${curParsed.lines.size} lines${if (curParsed.truncated) " (tail)" else ""}",
                                fontSize = 10.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        Text(
                            text = curParsed.panicSignature,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Filter chips
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(text = "All", active = filterMode == 0, modifier = Modifier.weight(1f)) { filterMode = 0 }
                    PillButton(
                        text = "Panic (${curParsed.fatalLineIndices.size})",
                        active = filterMode == 1,
                        accentColor = Color(0xFFEF4444),
                        modifier = Modifier.weight(1.1f)
                    ) { filterMode = 1 }
                    PillButton(text = "Trace", active = filterMode == 2, accentColor = Color(0xFFF97316), modifier = Modifier.weight(1f)) { filterMode = 2 }
                    PillButton(text = "Errors", active = filterMode == 3, accentColor = Color(0xFFEAB308), modifier = Modifier.weight(1f)) { filterMode = 3 }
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
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 12.5.sp),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (searchQuery.isEmpty()) {
                                Text("Search inside panic log (e.g. mali, panic, thermal, ksu)...", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                            inner()
                        }
                    )
                    if (searchQuery.isNotEmpty()) {
                        Text(
                            text = "Clear",
                            fontSize = 11.5.sp,
                            color = Color(0xFF38BDF8),
                            modifier = Modifier.clickable { searchQuery = "" }
                        )
                    }
                }

                val fatalSet = remember(curParsed) { curParsed.fatalLineIndices.toHashSet() }
                val traceSet = remember(curParsed) { curParsed.callTraceIndices.toHashSet() }

                Card(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    if (filteredLines.isEmpty()) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(16.dp)) {
                            Text(
                                text = "No matching lines for this filter.",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            itemsIndexed(filteredLines, key = { pos, item -> "${item.first}_$pos" }) { _, (origIdx, line) ->
                                val col = when {
                                    origIdx in fatalSet -> Color(0xFFEF4444)
                                    origIdx in traceSet -> Color(0xFFF59E0B)
                                    else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                                }
                                Text(
                                    text = "${origIdx + 1}: $line",
                                    fontSize = 10.5.sp,
                                    lineHeight = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = col
                                )
                            }
                        }
                    }
                }
            }
            return
        }

        // Overview & Discovered Crash Log List
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "boot_reason_card") {
                SmallTitle(text = "Last Boot / Reset Reason")
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = bootSummary.bootReason,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (bootSummary.looksLikeCrash) Color(0xFFEF4444) else Color(0xFF22C55E),
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = if (bootSummary.looksLikeCrash) "CRASH / RESET" else "NORMAL",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (bootSummary.looksLikeCrash) Color(0xFFEF4444) else Color(0xFF22C55E)
                            )
                        }
                        if (bootSummary.lastBootReason.isNotBlank()) {
                            Text(text = "sys.boot.reason.last: ${bootSummary.lastBootReason}", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        if (bootSummary.mtkAedReason.isNotBlank()) {
                            Text(text = "MTK AED: ${bootSummary.mtkAedReason}", fontSize = 11.5.sp, color = Color(0xFFF59E0B))
                        }
                        if (bootSummary.powerupReason.isNotBlank()) {
                            Text(text = "Powerup: ${bootSummary.powerupReason}", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        val hasPstore = entries.any { it.sourceCategory == "pstore" }
                        if (hasPstore) {
                            Spacer(modifier = Modifier.height(2.dp))
                            PillButton(text = "Clear /sys/fs/pstore", accentColor = Color(0xFFEF4444), modifier = Modifier.fillMaxWidth()) {
                                scope.launch(Dispatchers.IO) {
                                    val (_, msg) = KernelPanicController.clearPstore()
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        reloadKey++
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "panic_list_hdr") {
                val realCount = entries.count { it.sourceCategory != "live_dmesg" }
                SmallTitle(text = "Discovered Crash & Panic Logs ($realCount files)")
            }

            if (loading || openingLog) {
                item(key = "panic_loading") {
                    Text(
                        text = if (openingLog) "Decompressing & analyzing panic log..." else "Scanning pstore, last_kmsg, dropbox & MTK AEE...",
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            } else {
                itemsIndexed(entries, key = { _, e -> e.id }) { _, entry ->
                    val (badgeTxt, badgeCol) = when (entry.sourceCategory) {
                        "pstore" -> "PSTORE" to Color(0xFFEF4444)
                        "last_kmsg" -> "LAST_KMSG" to Color(0xFFF97316)
                        "mtk_aee" -> "MTK AEE" to Color(0xFFA855F7)
                        "dropbox" -> (if (entry.isGzip) "DROPBOX .GZ" else "DROPBOX") to Color(0xFF38BDF8)
                        else -> "LIVE DMESG" to Color(0xFF22C55E)
                    }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    openingLog = true
                                    scope.launch(Dispatchers.IO) {
                                        val parsed = KernelPanicController.readAndParseLog(entry)
                                        withContext(Dispatchers.Main) {
                                            openingLog = false
                                            filterMode = 0
                                            searchQuery = ""
                                            activeParsed = parsed
                                        }
                                    }
                                }
                                .padding(14.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = entry.title,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val metaStr = if (entry.sourceCategory == "live_dmesg") {
                                    "Scan current boot kernel ring buffer for Panic / Oops / BUGs"
                                } else {
                                    val kb = (entry.sizeBytes / 1024L).coerceAtLeast(1L)
                                    val ts = if (entry.modifiedEpochSec > 0L) " · ${dateFmt.format(Date(entry.modifiedEpochSec * 1000L))}" else ""
                                    "${entry.path} · ${kb} KB$ts"
                                }
                                Text(
                                    text = metaStr,
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = badgeTxt, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = badgeCol)
                        }
                    }
                }
            }
        }
    }
}
