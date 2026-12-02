package com.perfcat.app.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.window.Dialog
import com.perfcat.app.root.MtkHardware
import com.perfcat.app.root.SwapControlController
import com.perfcat.app.root.SwapControlSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

/**
 * Enhanced SWAP Control Cards (matching 59976.png, 59977.png, 59978.png):
 * - Swapfile ring card + CREATE / DISABLE dialog
 * - ZRAM ring card + ADJUST dialog (size & compression algorithm)
 * - VM Parameters card (swappiness, extra_free_kbytes, watermark_scale_factor) + ADJUST dialog
 * - Enabled Swap table (/proc/swaps)
 * - ZRAM stats (Algorithm, Original/Compressed/Mem used/Limit, Compression ratio, Writeback)
 * - SWAP IO (Read from SWAP / Written to SWAP in GB)
 * - Full Memory Info (/proc/meminfo)
 */
@Composable
fun SwapControlHeroAndStatsCards(
    swap: SwapControlSnapshot,
    onReload: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSwapfileDialog by remember { mutableStateOf(false) }
    var showZramDialog by remember { mutableStateOf(false) }
    var showVmDialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    val blue = Color(0xFF0A84FF)
    val orange = Color(0xFFFF5722)

    if (showSwapfileDialog) {
        var sizeMb by remember { mutableStateOf(swap.swapfileSizeMb.takeIf { it > 0L }?.toString() ?: "4096") }
        Dialog(onDismissRequest = { if (!busy) showSwapfileDialog = false }) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Swapfile (/data/swapfile)", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf("1024", "2048", "4096", "8192").forEach { sz ->
                            PillButton(text = "${sz.toInt() / 1024}GB", active = sizeMb == sz, modifier = Modifier.weight(1f)) { sizeMb = sz }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (swap.swapfileExists || swap.swapfileActive) {
                            PillButton(text = if (busy) "..." else "Remove", accentColor = Color(0xFFEF4444), enabled = !busy, modifier = Modifier.weight(1f)) {
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    val (_, msg) = SwapControlController.disableAndDeleteSwapfile()
                                    withContext(Dispatchers.Main) {
                                        busy = false; showSwapfileDialog = false; onReload()
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                        PillButton(text = if (busy) "Creating..." else "Create & Start", active = true, accentColor = blue, enabled = !busy, modifier = Modifier.weight(1f)) {
                            val mb = sizeMb.toLongOrNull() ?: 4096L
                            busy = true
                            scope.launch(Dispatchers.IO) {
                                val (_, msg) = SwapControlController.createAndEnableSwapfile(mb)
                                withContext(Dispatchers.Main) {
                                    busy = false; showSwapfileDialog = false; onReload()
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showZramDialog) {
        var pickedSize by remember { mutableStateOf(swap.zram.diskSizeMb.takeIf { it > 0L } ?: 4096L) }
        var pickedAlgo by remember { mutableStateOf(swap.zram.algorithm) }
        Dialog(onDismissRequest = { if (!busy) showZramDialog = false }) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Adjust ZRAM", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                    Text("Disk Size", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(2048L, 4096L, 6144L, 8192L).forEach { sz ->
                            PillButton(text = "${sz / 1024}G", active = pickedSize == sz, modifier = Modifier.weight(1f)) { pickedSize = sz }
                        }
                    }
                    if (swap.zram.availableAlgos.isNotEmpty()) {
                        Text("Compression Algorithm", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        swap.zram.availableAlgos.chunked(3).forEach { rowAlgos ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                rowAlgos.forEach { a ->
                                    PillButton(text = a, active = pickedAlgo == a, modifier = Modifier.weight(1f)) { pickedAlgo = a }
                                }
                                repeat(3 - rowAlgos.size) { Spacer(modifier = Modifier.weight(1f)) }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PillButton("Cancel", enabled = !busy, modifier = Modifier.weight(1f)) { showZramDialog = false }
                        PillButton(if (busy) "Applying..." else "Apply", active = true, accentColor = blue, enabled = !busy, modifier = Modifier.weight(1f)) {
                            busy = true
                            scope.launch(Dispatchers.IO) {
                                val ok = MtkHardware.reconfigureZram(pickedSize, pickedAlgo)
                                withContext(Dispatchers.Main) {
                                    busy = false; showZramDialog = false; onReload()
                                    Toast.makeText(context, if (ok) "ZRAM set to ${pickedSize}MB ($pickedAlgo)" else "ZRAM resize failed", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showVmDialog) {
        var swpStr by remember { mutableStateOf(swap.swappiness.toString()) }
        var efkStr by remember { mutableStateOf(swap.extraFreeKbytes) }
        var wsfStr by remember { mutableStateOf(swap.watermarkScaleFactor.toString()) }
        Dialog(onDismissRequest = { if (!busy) showVmDialog = false }) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Adjust VM Parameters", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                    SwapVmField("vm.swappiness (0..200)", swpStr) { swpStr = it.filter(Char::isDigit) }
                    SwapVmField("vm.extra_free_kbytes", efkStr) { efkStr = it.filter(Char::isDigit) }
                    SwapVmField("vm.watermark_scale_factor (1..1000)", wsfStr) { wsfStr = it.filter(Char::isDigit) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PillButton("Cancel", enabled = !busy, modifier = Modifier.weight(1f)) { showVmDialog = false }
                        PillButton(if (busy) "Saving..." else "Apply", active = true, accentColor = blue, enabled = !busy, modifier = Modifier.weight(1f)) {
                            busy = true
                            scope.launch(Dispatchers.IO) {
                                val (_, msg) = SwapControlController.applyVmParams(
                                    swappiness = swpStr.toIntOrNull() ?: swap.swappiness,
                                    extraFreeKbytes = efkStr.toIntOrNull(),
                                    watermarkScaleFactor = wsfStr.toIntOrNull() ?: swap.watermarkScaleFactor
                                )
                                withContext(Dispatchers.Main) {
                                    busy = false; showVmDialog = false; onReload()
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        // 1. Swapfile Card (matches 59976.png)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Swapfile", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                val sfPct = if (swap.swapfileSizeMb > 0L) ((swap.swapfileUsedMb * 100f) / swap.swapfileSizeMb.toFloat()).coerceIn(0f, 100f) else 0f
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RingGauge(progress = sfPct, ringColor = blue, centerText = "${sfPct.toInt()}%", size = 66.dp, strokeWidth = 7.dp)
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (swap.swapfileActive) "In use" else if (swap.swapfileExists) "Created (Inactive)" else "Has not started",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = blue
                        )
                        Text(
                            text = if (swap.swapfileSizeMb > 0L) "${swap.swapfileSizeMb}MB" else "8192MB max",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    PillButton(text = if (swap.swapfileExists) "ADJUST" else "CREATE", accentColor = blue) { showSwapfileDialog = true }
                }
            }
        }

        // 2. ZRAM Card (matches 59976.png)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("ZRAM", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                val zPct = if (swap.zram.diskSizeMb > 0L) ((swap.zram.origDataMb * 100f) / swap.zram.diskSizeMb.toFloat()).coerceIn(0f, 100f) else 0f
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RingGauge(progress = zPct, ringColor = orange, centerText = "${zPct.toInt()}%", size = 66.dp, strokeWidth = 7.dp)
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (swap.zram.inUse) "In use" else "Inactive",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = blue
                        )
                        Text(
                            text = "${swap.zram.diskSizeMb}MB   ${swap.zram.algorithm}",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    PillButton(text = "ADJUST", accentColor = blue) { showZramDialog = true }
                }
            }
        }

        // 3. VM Parameters Card (matches 59976.png)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("VM Parameters", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("swappiness : ${swap.swappiness}", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("extra_free_kbytes : ${swap.extraFreeKbytes.ifBlank { "—" }}", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("watermark_scale_factor : ${swap.watermarkScaleFactor}", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    PillButton(text = "ADJUST", accentColor = blue) { showVmDialog = true }
                }
                PillButton(text = "Drop Page Caches & Compact RAM", modifier = Modifier.fillMaxWidth()) {
                    scope.launch(Dispatchers.IO) {
                        MtkHardware.dropCachesAndCompact()
                        withContext(Dispatchers.Main) {
                            onReload()
                            Toast.makeText(context, "Caches dropped & memory compacted", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        // 4. Enabled Swap Table (matches 59976.png)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Enabled Swap", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text("Path", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1.9f))
                    Text("Type", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(0.9f))
                    Text("Size", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(0.75f))
                    Text("Used", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(0.75f))
                    Text("Order", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(0.55f))
                }
                if (swap.activeSwaps.isEmpty()) {
                    Text("No active swap devices in /proc/swaps", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                } else {
                    swap.activeSwaps.forEach { sw ->
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(sw.path, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1.9f))
                            Text(sw.type, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(0.9f))
                            Text("${sw.sizeMb}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(0.75f))
                            Text("${sw.usedMb}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(0.75f))
                            Text("${sw.priority}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(0.55f))
                        }
                    }
                }
            }
        }

        // 5. ZRAM stats Card (matches 59977.png)
        Card(modifier = Modifier.fillMaxWidth()) {
            val z = swap.zram
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("ZRAM stats", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                Spacer(modifier = Modifier.height(4.dp))
                Text("Algorithm: ${z.algorithm}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text("Original size: ${z.origDataMb}MB", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text("Compressed size: ${z.comprDataMb}MB", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text("Mem used: ${z.memUsedTotalMb}MB", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text("Mem limit: ${z.memLimitMb}MB", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(modifier = Modifier.height(6.dp))
                Text(String.format(Locale.US, "Compression ratio: %.1f%%", z.compressionRatioPct), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF38BDF8))
                Text("ZRAM Writeback", fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface)
                Text("Writeback dev: ${z.writebackDev}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text("Written back: ${z.bdWrittenBackMb}MB", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text("Total read: ${z.bdTotalReadMb}MB", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text("Total writeback: ${z.bdTotalWritebackMb}MB", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(modifier = Modifier.height(6.dp))
                Text("ZRAM typically achieves compression ratios between 20% and 45%", fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }

        // 6. SWAP IO Card (matches 59977.png / 59978.png)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("SWAP IO", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                Spacer(modifier = Modifier.height(2.dp))
                Text(String.format(Locale.US, "Read from SWAP: %.2fGB", swap.swapReadGb), fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Text(String.format(Locale.US, "Written to SWAP: %.2fGB", swap.swapWrittenGb), fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }

        // 7. Full Memory Info Card (matches 59978.png)
        if (swap.memInfoEntries.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Memory Info", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                    Spacer(modifier = Modifier.height(6.dp))
                    swap.memInfoEntries.forEach { (k, v) ->
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(k, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
                            Text(v, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SwapVmField(label: String, value: String, onValueChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                .padding(horizontal = 10.dp, vertical = 9.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
