package com.perfcat.app.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.perfcat.app.terminal.GlobalBinEntry
import com.perfcat.app.terminal.PerfCatBinManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun GlobalBinsDialog(
    isRoot: Boolean,
    onRunCommand: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var entries by remember { mutableStateOf<List<GlobalBinEntry>>(emptyList()) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var pendingName by remember { mutableStateOf("") }
    var showLinkTermux by remember { mutableStateOf(false) }

    val pickBinaryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pendingUri = uri
            pendingName = PerfCatBinManager.resolveDisplayName(context, uri)
        }
    }

    LaunchedEffect(reloadKey) {
        loading = true
        entries = withContext(Dispatchers.IO) {
            PerfCatBinManager.ensureGlobalBinReady(context)
            PerfCatBinManager.listExecutables(context)
        }
        loading = false
    }

    pendingUri?.let { uri ->
        MiuixTextInputDialog(
            title = "Install Command Name",
            initialValue = pendingName,
            hint = "e.g. fastfetch, btop, myscript",
            onDismiss = { pendingUri = null }
        ) { chosenName ->
            pendingUri = null
            scope.launch(Dispatchers.IO) {
                val (_, msg) = PerfCatBinManager.installFromUri(context, uri, chosenName)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    reloadKey++
                }
            }
        }
    }

    if (showLinkTermux) {
        MiuixTextInputDialog(
            title = "Link Termux Command",
            initialValue = "fastfetch",
            hint = "Command name in Termux usr/bin (e.g. fastfetch, vim)",
            onDismiss = { showLinkTermux = false }
        ) { cmdName ->
            showLinkTermux = false
            scope.launch(Dispatchers.IO) {
                val (_, msg) = PerfCatBinManager.linkTermuxBinary(cmdName)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    reloadKey++
                }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Global Binaries",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (isRoot) "/data/local/bin (auto-added to PATH)" else "Local PerfCat bin (root needed for /data/local/bin)",
                            fontSize = 11.sp,
                            color = Color(0xFF38BDF8)
                        )
                    }
                    PillButton(text = "Fix +x") {
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = PerfCatBinManager.fixPermissions(context)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                reloadKey++
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PillButton(
                        text = "Import Binary",
                        active = true,
                        accentColor = Color(0xFF22C55E),
                        modifier = Modifier.weight(1f)
                    ) {
                        pickBinaryLauncher.launch(arrayOf("*/*"))
                    }
                    if (isRoot) {
                        PillButton(
                            text = "Link Termux",
                            active = true,
                            accentColor = Color(0xFF38BDF8),
                            modifier = Modifier.weight(1f)
                        ) {
                            showLinkTermux = true
                        }
                    }
                }

                if (loading) {
                    Text(
                        text = "Scanning /data/local/bin...",
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                } else if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "No user binaries in /data/local/bin yet.\nTap 'Import Binary', drop any ELF binary/script into /data/local/bin, or use 'pcbin install <file>' in terminal.",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(entries, key = { it.path }) { item ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val kb = (item.sizeBytes / 1024L).coerceAtLeast(1L)
                                    val tag = when {
                                        item.isWrapper -> "TERMUX LINK"
                                        item.isGlobal -> "GLOBAL"
                                        else -> "LOCAL"
                                    }
                                    val permWarn = if (!item.executable) " · NO +x" else ""
                                    Text(
                                        text = "$tag · ${kb} KB$permWarn",
                                        fontSize = 10.5.sp,
                                        color = if (!item.executable) Color(0xFFEAB308) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Run",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF22C55E),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { onRunCommand(item.name) }
                                        .padding(horizontal = 7.dp, vertical = 4.dp)
                                )
                                Text(
                                    text = "Del",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFEF4444),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            scope.launch(Dispatchers.IO) {
                                                val (_, msg) = PerfCatBinManager.removeExecutable(context, item)
                                                withContext(Dispatchers.Main) {
                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                    reloadKey++
                                                }
                                            }
                                        }
                                        .padding(horizontal = 7.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "CLI: pcbin list | install <file> | link-termux <cmd> | remove <name>",
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )

                PillButton(text = "Close", modifier = Modifier.fillMaxWidth()) { onDismiss() }
            }
        }
    }
}
