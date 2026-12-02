package com.perfcat.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.perfcat.app.data.ProcessStat
import com.perfcat.app.data.ThreadStat
import com.perfcat.app.root.NativeBridge
import com.perfcat.app.root.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

data class ProcessDeepDetails(
    val uid: String = "—",
    val resMb: Int = 0,
    val shrMb: Int = 0,
    val swapMb: Int = 0,
    val exePath: String = "—",
    val runningState: String = "—",
    val cpuset: String = "—",
    val cgroup: String = "—",
    val cpusAllowed: String = "—",
    val oomAdj: String = "—",
    val oomScoreAdj: String = "—"
)

private fun readProcessDeepDetails(pid: Int, fallbackResMb: Int): ProcessDeepDetails {
    val cmd = """
        P="/proc/$pid"
        [ -d "${'$'}P" ] || exit 1
        printf '@@STATUS@@\n'; cat "${'$'}P/status" 2>/dev/null
        printf '@@STATM@@\n'; cat "${'$'}P/statm" 2>/dev/null
        printf '@@EXE@@\n'; readlink "${'$'}P/exe" 2>/dev/null
        printf '\n@@CPUSET@@\n'; cat "${'$'}P/cpuset" 2>/dev/null
        printf '\n@@CGROUP@@\n'; cat "${'$'}P/cgroup" 2>/dev/null
        printf '\n@@OOM@@\n'; cat "${'$'}P/oom_adj" 2>/dev/null
        printf '\n@@OOMSCORE@@\n'; cat "${'$'}P/oom_score_adj" 2>/dev/null
    """.trimIndent()
    val raw = RootShell.exec(cmd)
    if (raw.isBlank()) return ProcessDeepDetails(resMb = fallbackResMb)

    var sec = ""
    var uid = "—"
    var resKb = fallbackResMb * 1024L
    var shrKb = 0L
    var swapKb = 0L
    var state = "—"
    var cpusAllowed = "—"
    var exe = ""
    var cpuset = ""
    val cgroupLines = ArrayList<String>(8)
    var oomAdj = "—"
    var oomScore = "—"

    for (line in raw.lines()) {
        val t = line.trim()
        if (t.startsWith("@@") && t.endsWith("@@")) {
            sec = t
            continue
        }
        when (sec) {
            "@@STATUS@@" -> {
                when {
                    t.startsWith("Uid:") -> uid = t.removePrefix("Uid:").trim().split(Regex("\\s+")).firstOrNull().orEmpty().ifBlank { "—" }
                    t.startsWith("State:") -> state = t.removePrefix("State:").trim()
                    t.startsWith("VmRSS:") -> resKb = t.removePrefix("VmRSS:").trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: resKb
                    t.startsWith("RssFile:") -> shrKb += t.removePrefix("RssFile:").trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: 0L
                    t.startsWith("RssShmem:") -> shrKb += t.removePrefix("RssShmem:").trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: 0L
                    t.startsWith("VmSwap:") -> swapKb = t.removePrefix("VmSwap:").trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: 0L
                    t.startsWith("Cpus_allowed_list:") -> cpusAllowed = t.removePrefix("Cpus_allowed_list:").trim()
                }
            }
            "@@STATM@@" -> {
                if (shrKb == 0L && t.isNotBlank()) {
                    val parts = t.split(Regex("\\s+"))
                    val sharedPages = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                    if (sharedPages > 0L) shrKb = sharedPages * 4L
                }
            }
            "@@EXE@@" -> if (t.isNotBlank() && exe.isEmpty()) exe = t
            "@@CPUSET@@" -> if (t.isNotBlank() && cpuset.isEmpty()) cpuset = t
            "@@CGROUP@@" -> if (t.isNotBlank()) cgroupLines.add(t)
            "@@OOM@@" -> if (t.isNotBlank()) oomAdj = t
            "@@OOMSCORE@@" -> if (t.isNotBlank()) oomScore = t
        }
    }

    return ProcessDeepDetails(
        uid = uid,
        resMb = (resKb / 1024L).toInt(),
        shrMb = (shrKb / 1024L).toInt(),
        swapMb = (swapKb / 1024L).toInt(),
        exePath = exe.ifBlank { "—" },
        runningState = state,
        cpuset = cpuset.ifBlank { "—" },
        cgroup = cgroupLines.joinToString("\n").ifBlank { "—" },
        cpusAllowed = cpusAllowed,
        oomAdj = oomAdj,
        oomScoreAdj = oomScore
    )
}

private fun readPidThreads(pid: Int): List<ThreadStat> {
    val nativeOut = NativeBridge.request("THREADS $pid 24")
    if (!nativeOut.isNullOrBlank()) {
        val list = nativeOut.lines().mapNotNull { line ->
            val p = line.trim().split('|')
            if (p.size < 3) return@mapNotNull null
            val tid = p[0].toIntOrNull() ?: return@mapNotNull null
            val pct = p[1].toFloatOrNull() ?: 0f
            ThreadStat(tid, p[2], pct)
        }
        if (list.isNotEmpty()) return list
    }
    val raw = RootShell.exec("for T in /proc/$pid/task/*/comm; do [ -r \"\$T\" ] || continue; ID=\$(basename \$(dirname \"\$T\")); NM=\$(head -n 1 \"\$T\" 2>/dev/null); printf '%s|0|%s\\n' \"\$ID\" \"\$NM\"; done | head -n 30")
    return raw.lines().mapNotNull { line ->
        val p = line.trim().split('|')
        if (p.size < 3) return@mapNotNull null
        val tid = p[0].toIntOrNull() ?: return@mapNotNull null
        ThreadStat(tid, p[2], p[1].toFloatOrNull() ?: 0f)
    }
}

/**
 * Enhanced Process Inspector Modal Dialog (matching Screenshot_20261203-011702_Scene.png):
 * Displays PID, User, CPU(AVG), Show Threads..., RES/SHR/SWAP, AppName, CMD, CMDLine,
 * Running state, cpuset, cgroup, cpus, oom_adj, oom_score_adj, and MANAGE / STOP(ANDROID) / KILL.
 */
@Composable
fun ProcessInspectorDialog(
    proc: ProcessStat,
    appLabel: String,
    isRoot: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var details by remember(proc.pid) { mutableStateOf(ProcessDeepDetails(resMb = proc.rssMb)) }
    var showThreads by remember(proc.pid) { mutableStateOf(false) }
    var threads by remember(proc.pid) { mutableStateOf<List<ThreadStat>>(emptyList()) }
    var loadingThreads by remember(proc.pid) { mutableStateOf(false) }

    val pkgName = proc.cmdline.substringBefore(':').trim()
    val blue = Color(0xFF0A84FF)

    LaunchedEffect(proc.pid) {
        details = withContext(Dispatchers.IO) { readProcessDeepDetails(proc.pid, proc.rssMb) }
    }

    LaunchedEffect(showThreads, proc.pid) {
        if (showThreads) {
            loadingThreads = true
            threads = withContext(Dispatchers.IO) { readPidThreads(proc.pid) }
            loadingThreads = false
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .heightIn(max = 580.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header: App icon + full process name
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    SessionAppIcon(packageName = pkgName, contentDesc = appLabel, boxSize = 40.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = proc.cmdline.ifBlank { proc.name },
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Row 1: PID | User
                Row(modifier = Modifier.fillMaxWidth()) {
                    InspectorInlineKV("PID", "${proc.pid}", Modifier.weight(1f))
                    InspectorInlineKV("User", details.uid, Modifier.weight(1f))
                }

                // Row 2: CPU(AVG) | Show Threads...
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    InspectorInlineKV("CPU(AVG)", String.format(Locale.US, "%.1f%%", proc.cpuPercent), Modifier.weight(1f))
                    Box(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (showThreads) "Hide Threads" else "Show Threads...",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = blue,
                            modifier = Modifier.clickable { showThreads = !showThreads }.padding(vertical = 2.dp)
                        )
                    }
                }

                if (showThreads) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            .padding(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (loadingThreads) {
                                Text("Reading /proc/${proc.pid}/task...", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            } else if (threads.isEmpty()) {
                                Text("No threads readable for PID ${proc.pid}", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            } else {
                                threads.take(20).forEach { th ->
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        Text("${th.tid}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.width(56.dp))
                                        Text(th.name, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        Text(String.format(Locale.US, "%.1f%%", th.cpuPercent), fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = blue)
                                    }
                                }
                            }
                        }
                    }
                }

                // Row 3: RES | SHR | SWAP
                Row(modifier = Modifier.fillMaxWidth()) {
                    InspectorInlineKV("RES", "${details.resMb}MB", Modifier.weight(1f))
                    InspectorInlineKV("SHR", "${details.shrMb}MB", Modifier.weight(1f))
                    InspectorInlineKV("SWAP", "${details.swapMb}MB", Modifier.weight(1f))
                }

                Spacer(modifier = Modifier.height(2.dp))

                // Detailed rows matching Scene inspector
                InspectorRow("AppName", appLabel)
                InspectorRow("CMD", details.exePath)
                InspectorRow("CMDLine", proc.cmdline.ifBlank { proc.name })
                InspectorRow("Running state", details.runningState)
                InspectorRow("cpuset", details.cpuset)
                InspectorRow("cgroup", details.cgroup, mono = true)
                InspectorRow("cpus", details.cpusAllowed)

                Row(modifier = Modifier.fillMaxWidth()) {
                    InspectorInlineKV("oom_adj", details.oomAdj, Modifier.weight(1f))
                    InspectorInlineKV("oom_score_adj", details.oomScoreAdj, Modifier.weight(1.2f))
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Action footer: MANAGE | STOP(ANDROID) | KILL
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (proc.isApp) {
                        InspectorActionPill("MANAGE", blue, Modifier.weight(0.95f)) {
                            try {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkgName")))
                            } catch (_: Throwable) {}
                        }
                        InspectorActionPill("STOP(ANDROID)", blue, Modifier.weight(1.25f)) {
                            scope.launch(Dispatchers.IO) {
                                RootShell.exec("am force-stop '${pkgName.replace("'", "")}' 2>/dev/null")
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Force stopped $pkgName", Toast.LENGTH_SHORT).show()
                                    onDismiss()
                                }
                            }
                        }
                    }
                    if (isRoot) {
                        InspectorActionPill("KILL", Color(0xFFEF4444), Modifier.weight(0.75f)) {
                            scope.launch(Dispatchers.IO) {
                                RootShell.exec("kill -9 ${proc.pid} 2>/dev/null")
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Killed PID ${proc.pid}", Toast.LENGTH_SHORT).show()
                                    onDismiss()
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
private fun InspectorInlineKV(label: String, value: String, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Text(text = label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = value, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InspectorRow(label: String, value: String, mono: Boolean = false) {
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
        Text(text = label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.width(86.dp))
        Text(
            text = value,
            fontSize = if (mono) 11.sp else 12.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun InspectorActionPill(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp)
    ) {
        Text(text = text, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
    }
}
