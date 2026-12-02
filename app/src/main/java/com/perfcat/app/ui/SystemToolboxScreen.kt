package com.perfcat.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.window.Dialog
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.DeviceModelInfo
import com.perfcat.app.root.DisplayWmInfo
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.SavedWifiNetwork
import com.perfcat.app.root.SystemToolboxController
import com.perfcat.app.root.WifiMacInfo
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

enum class ToolboxSection {
    HOME, WIFI, DISPLAY, MODEL, MAC1, MAC2, DEX2OAT
}

private data class SpoofTemplate(
    val label: String,
    val model: String,
    val brand: String,
    val name: String,
    val device: String,
    val manufacturer: String
)

private data class DexModeSpec(
    val id: String,
    val title: String,
    val desc: String,
    val icon: PcIcon,
    val badgeColor: Color
)

private data class DexAppOption(val label: String, val pkg: String)

private val DIALOG_BLUE = Color(0xFF0A84FF)
private val DIALOG_RED = Color(0xFFE53935)

/**
 * System Toolbox Screen (matching 59892.png & 59896.png - 59901.png):
 * Tapping any tool opens its dedicated modal dialog right on top of the screen.
 */
@Composable
fun SystemToolboxScreen(
    initialSection: ToolboxSection = ToolboxSection.HOME,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isRoot = privMode == PrivilegeMode.ROOT
    val hasPriv = privMode != PrivilegeMode.BASIC

    var activeDialog by remember(initialSection) {
        mutableStateOf(if (initialSection == ToolboxSection.HOME) null else initialSection)
    }

    fun openTool(sec: ToolboxSection, needsRoot: Boolean) {
        if (needsRoot && !isRoot) {
            Toast.makeText(context, "Requires Root (su) access", Toast.LENGTH_SHORT).show()
            return
        }
        if (!needsRoot && !hasPriv) {
            Toast.makeText(context, "Requires Shizuku, ADB, or Root access", Toast.LENGTH_SHORT).show()
            return
        }
        activeDialog = sec
    }

    // Render active tool modal dialog
    when (activeDialog) {
        ToolboxSection.WIFI -> SavedWifiDialog(onDismiss = { activeDialog = null })
        ToolboxSection.DISPLAY -> DpiResolutionDialog(onDismiss = { activeDialog = null })
        ToolboxSection.MODEL -> DeviceModelDialog(onDismiss = { activeDialog = null })
        ToolboxSection.MAC1 -> CustomMacDialog(solution = 1, onDismiss = { activeDialog = null })
        ToolboxSection.MAC2 -> CustomMacDialog(solution = 2, onDismiss = { activeDialog = null })
        ToolboxSection.DEX2OAT -> Dex2OatModeDialog(onDismiss = { activeDialog = null })
        else -> {}
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(title = "System Toolbox", onBack = onBack)

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "tb_list_card") {
                SmallTitle(text = "Additional Tools")
                Card(modifier = Modifier.fillMaxWidth()) {
                    ToolboxItemRow(
                        title = "View the saved WIFI",
                        summary = "Parse wpa_supplicant.conf or WifiConfigStore.xml in the /data/misc/wifi directory",
                        badge = if (isRoot) null else "ROOT"
                    ) { openTool(ToolboxSection.WIFI, needsRoot = true) }

                    ToolboxItemRow(
                        title = "DPI\\Resolution adjustment",
                        summary = "Custom phone DPI or resolution may cause device startup failure or UI error",
                        badge = if (hasPriv) null else "PRIV"
                    ) { openTool(ToolboxSection.DISPLAY, needsRoot = false) }

                    ToolboxItemRow(
                        title = "Device model modifier",
                        summary = "By changing the build.prop masquerade model, some phones may fail to boot or have bugs",
                        badge = if (isRoot) null else "ROOT"
                    ) { openTool(ToolboxSection.MODEL, needsRoot = true) }

                    ToolboxItemRow(
                        title = "Changing the MAC Address (Solution 1)",
                        summary = "You can customize the MAC address of the WIFI network card of a mobile phone, which is applicable only to some devices",
                        badge = if (isRoot) null else "ROOT"
                    ) { openTool(ToolboxSection.MAC1, needsRoot = true) }

                    ToolboxItemRow(
                        title = "Changing the MAC Address (Solution 2)",
                        summary = "You can customize the MAC address of the WIFI network card of your mobile phone. It supports only some devices and is suitable for Android Q+",
                        badge = if (isRoot) null else "ROOT"
                    ) { openTool(ToolboxSection.MAC2, needsRoot = true) }

                    ToolboxItemRow(
                        title = "Force DEX2OAT compile",
                        summary = "Dex2oat compilation of applications reduces runtime CPU and RAM usage.",
                        badge = if (hasPriv) null else "PRIV"
                    ) { openTool(ToolboxSection.DEX2OAT, needsRoot = false) }
                }
            }
        }
    }
}

@Composable
private fun ToolboxItemRow(
    title: String,
    summary: String,
    badge: String?,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onSurface
            )
            Text(
                text = summary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
        if (badge != null) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = badge, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFEAB308))
        }
    }
}

// =========================================================================
// DIALOG 1: Saved WIFI records (matches 59897.png)
// =========================================================================
@Composable
private fun SavedWifiDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var networks by remember { mutableStateOf<List<SavedWifiNetwork>>(emptyList()) }
    var note by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val (list, msg) = withContext(Dispatchers.IO) { SystemToolboxController.readSavedWifiNetworks() }
        networks = list
        note = msg
        loading = false
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Saved WIFI records",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface
                    )

                    if (loading) {
                        Text(
                            text = "Reading /data/misc/wifi...",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    } else if (networks.isEmpty()) {
                        Text(
                            text = note.ifBlank { "No saved Wi-Fi records found." },
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(networks, key = { it.ssid }) { net ->
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            val clipVal = net.password.ifBlank { net.ssid }
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText(net.ssid, clipVal))
                                            Toast.makeText(
                                                context,
                                                if (net.password.isNotBlank()) "Copied password for ${net.ssid}" else "Copied SSID ${net.ssid}",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        .padding(vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "SSID:\"${net.ssid}\"",
                                        fontSize = 13.5.sp,
                                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                    )
                                    if (net.password.isNotBlank()) {
                                        Text(
                                            text = "Password:\"${net.password}\"",
                                            fontSize = 13.5.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = "Tap any network to copy its password.",
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
            }

            DialogPillButton(
                text = "I KNOW",
                primary = false,
                modifier = Modifier.fillMaxWidth(),
                onClick = onDismiss
            )
        }
    }
}

// =========================================================================
// DIALOG 2: DPI & Resolution (matches 59896.png)
// =========================================================================
@Composable
private fun DpiResolutionDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf(DisplayWmInfo()) }
    var dpiStr by remember { mutableStateOf("") }
    var resLongStr by remember { mutableStateOf("") }
    var resShortStr by remember { mutableStateOf("") }
    var quickly by remember { mutableStateOf(true) }
    var applying by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val m = withContext(Dispatchers.IO) { SystemToolboxController.readDisplayMetrics() }
        info = m
        if (m.activeDensity > 0) dpiStr = m.activeDensity.toString()
        if (m.activeWidth > 0 && m.activeHeight > 0) {
            resLongStr = maxOf(m.activeWidth, m.activeHeight).toString()
            resShortStr = minOf(m.activeWidth, m.activeHeight).toString()
        }
    }

    fun fillTemplate(targetShort: Int) {
        val pw = minOf(info.physicalWidth, info.physicalHeight).coerceAtLeast(1080)
        val ph = maxOf(info.physicalWidth, info.physicalHeight).coerceAtLeast(1920)
        val pd = info.physicalDensity.coerceAtLeast(400)
        val scaledLong = ((ph.toDouble() / pw.toDouble()) * targetShort).toInt().let { it - (it % 2) }
        val scaledDpi = ((pd.toDouble() * targetShort) / pw.toDouble()).toInt().coerceIn(180, 720)
        resLongStr = scaledLong.toString()
        resShortStr = targetShort.toString()
        dpiStr = scaledDpi.toString()
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        text = "DPI & Resolution",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface
                    )

                    // Red warning banner matching 59896.png
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = "Warning: Modifying resolution or DPI may cause touch malfunction or UI misalignment!",
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = DIALOG_RED
                        )
                    }

                    // DPI underlined row
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(text = "DPI", fontSize = 14.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.width(86.dp))
                        UnderlinedInput(
                            value = dpiStr,
                            onValueChange = { dpiStr = it.filter(Char::isDigit) },
                            modifier = Modifier.width(140.dp)
                        )
                    }

                    // Resolution underlined row (Long x Short like 2712 x 1220)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(text = "Resolution", fontSize = 14.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.width(86.dp))
                        UnderlinedInput(
                            value = resLongStr,
                            onValueChange = { resLongStr = it.filter(Char::isDigit) },
                            modifier = Modifier.weight(1f)
                        )
                        Text(text = " × ", fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 4.dp))
                        UnderlinedInput(
                            value = resShortStr,
                            onValueChange = { resShortStr = it.filter(Char::isDigit) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Quickly (Android 7.0+) checkbox
                    SceneCheckboxRow(
                        label = "Quickly (Android 7.0+)",
                        checked = quickly,
                        onToggle = { quickly = !quickly }
                    )

                    // Default template pills: HD | FHD | 2K | 4K | RESTORE
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = "Default template", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            TemplateChip("HD") { fillTemplate(720) }
                            TemplateChip("FHD") { fillTemplate(1080) }
                            TemplateChip("2K") { fillTemplate(1440) }
                            TemplateChip("4K") { fillTemplate(2160) }
                            TemplateChip("RESTORE") {
                                scope.launch(Dispatchers.IO) {
                                    val (_, msg) = SystemToolboxController.resetDisplayOverride()
                                    val fresh = SystemToolboxController.readDisplayMetrics()
                                    withContext(Dispatchers.Main) {
                                        info = fresh
                                        if (fresh.physicalDensity > 0) dpiStr = fresh.physicalDensity.toString()
                                        if (fresh.physicalWidth > 0 && fresh.physicalHeight > 0) {
                                            resLongStr = maxOf(fresh.physicalWidth, fresh.physicalHeight).toString()
                                            resShortStr = minOf(fresh.physicalWidth, fresh.physicalHeight).toString()
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPillButton("CANCEL", primary = false, enabled = !applying, modifier = Modifier.weight(1f), onClick = onDismiss)
                DialogPillButton(if (applying) "APPLYING..." else "OK", primary = true, enabled = !applying, modifier = Modifier.weight(1f)) {
                    applying = true
                    scope.launch(Dispatchers.IO) {
                        val (ok, msg) = SystemToolboxController.applyDisplayOverrideWithSafety(
                            dimA = resLongStr.toIntOrNull(),
                            dimB = resShortStr.toIntOrNull(),
                            density = dpiStr.toIntOrNull(),
                            physW = info.physicalWidth,
                            physH = info.physicalHeight,
                            timeoutSec = 30
                        )
                        withContext(Dispatchers.Main) {
                            applying = false
                            if (ok) {
                                onDismiss()
                            } else {
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// DIALOG 3: Device Model Modifier (matches 59898.png)
// =========================================================================
@Composable
private fun DeviceModelDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var model by remember { mutableStateOf("") }
    var brand by remember { mutableStateOf("") }
    var prodName by remember { mutableStateOf("") }
    var device by remember { mutableStateOf("") }
    var manufacturer by remember { mutableStateOf("") }
    var showTemplates by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var showRebootConfirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    val templates = remember {
        listOf(
            SpoofTemplate("ASUS ROG Phone 8 Pro", "ASUS_AI2401", "asus", "WW_AI2401", "AI2401", "asus"),
            SpoofTemplate("RedMagic 9 Pro", "NX769J", "nubia", "NX769J", "NX769J", "nubia"),
            SpoofTemplate("Xiaomi 14 Ultra", "24030PN60G", "Xiaomi", "aurora_global", "aurora", "Xiaomi"),
            SpoofTemplate("OnePlus 12", "CPH2581", "OnePlus", "CPH2581", "OP5929L1", "OnePlus"),
            SpoofTemplate("Galaxy S24 Ultra", "SM-S928B", "samsung", "e3qxxx", "e3q", "samsung"),
            SpoofTemplate("iQOO 12 Pro", "V2329A", "vivo", "PD2329", "PD2329", "vivo")
        )
    }

    LaunchedEffect(Unit) {
        val d = withContext(Dispatchers.IO) { SystemToolboxController.readDeviceProps() }
        model = d.model
        brand = d.brand
        prodName = d.productName
        device = d.device
        manufacturer = d.manufacturer
    }

    if (showTemplates) {
        MiuixChoiceDialog(
            title = "Select Device Template",
            options = templates.map { "${it.label} (${it.model})" },
            onDismiss = { showTemplates = false }
        ) { idx ->
            val t = templates[idx]
            model = t.model; brand = t.brand; prodName = t.name; device = t.device; manufacturer = t.manufacturer
        }
    }

    if (showHelp) {
        Dialog(onDismissRequest = { showHelp = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Device Model Spoofing Help", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        Text(
                            text = "• 'SAVE & REBOOT' exports a safe systemless Magisk/KernelSU module (/data/adb/modules/perfcat_device_spoof/system.prop) without modifying read-only /system/build.prop.\n• 'Apply Live (No Reboot)' uses resetprop immediately for the current session.\n• Tap 'RESTORE' anytime to remove the module and return to stock.",
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DialogPillButton("APPLY LIVE", primary = true, modifier = Modifier.weight(1f)) {
                        showHelp = false
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = SystemToolboxController.applyDeviceModelLive(model, brand, prodName, device, manufacturer)
                            withContext(Dispatchers.Main) { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
                        }
                    }
                    DialogPillButton("CLOSE", primary = false, modifier = Modifier.weight(1f)) { showHelp = false }
                }
            }
        }
    }

    if (showRebootConfirm) {
        Dialog(onDismissRequest = { showRebootConfirm = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Saved Systemless Module", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFF22C55E))
                        Text(
                            text = "Module exported to /data/adb/modules/perfcat_device_spoof. Reboot now to activate $brand $model?",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DialogPillButton("LATER", primary = false, modifier = Modifier.weight(1f)) { showRebootConfirm = false; onDismiss() }
                    DialogPillButton("REBOOT NOW", primary = true, modifier = Modifier.weight(1f)) {
                        showRebootConfirm = false
                        scope.launch(Dispatchers.IO) { SystemToolboxController.rebootDevice() }
                    }
                }
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Model: Please do not enter symbols!\nSafe systemless resetprop / Magisk-KSU module override.",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = DIALOG_BLUE
                    )

                    PropInputBox("ro.product.model=", model) { model = it }
                    PropInputBox("ro.product.brand=", brand) { brand = it }
                    PropInputBox("ro.product.name=", prodName) { prodName = it }
                    PropInputBox("ro.product.device=", device) { device = it }
                    PropInputBox("ro.product.manufacturer=", manufacturer) { manufacturer = it }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        TemplateChip("SELECT A TEMPLATE") { showTemplates = true }
                        TemplateChip("RESTORE") {
                            scope.launch(Dispatchers.IO) {
                                val (_, msg) = SystemToolboxController.removeDeviceSpoofModule()
                                val fresh = SystemToolboxController.readDeviceProps()
                                withContext(Dispatchers.Main) {
                                    model = fresh.model; brand = fresh.brand; prodName = fresh.productName
                                    device = fresh.device; manufacturer = fresh.manufacturer
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }

                    Text(
                        text = "Warning: Modifying the model may cause you to fail to boot, or some features cannot be used!",
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        color = DIALOG_RED,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPillButton("HELP", primary = false, modifier = Modifier.weight(1f)) { showHelp = true }
                DialogPillButton(if (busy) "SAVING..." else "SAVE & REBOOT", primary = true, enabled = !busy, modifier = Modifier.weight(1f)) {
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        SystemToolboxController.applyDeviceModelLive(model, brand, prodName, device, manufacturer)
                        val (ok, msg) = SystemToolboxController.exportDeviceSpoofModule(model, brand, prodName, device, manufacturer)
                        withContext(Dispatchers.Main) {
                            busy = false
                            if (ok) {
                                showRebootConfirm = true
                            } else {
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// DIALOG 4 & 5: Custom WLAN'MAC — Solution 1 & Solution 2 (matches 59899.png / 59900.png)
// =========================================================================
@Composable
private fun CustomMacDialog(solution: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = PerfCatApp.instance.prefs
    val scope = rememberCoroutineScope()
    var macInput by remember { mutableStateOf("") }
    var retainOnBoot by remember { mutableStateOf(prefs.customMacAutoApply && prefs.customMacSolution == solution) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val m = withContext(Dispatchers.IO) { SystemToolboxController.readWifiMac() }
        macInput = m.currentMac.ifBlank { prefs.customMacAddress.ifBlank { SystemToolboxController.generateRandomMac() } }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Custom WLAN'MAC",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "Solution $solution",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DIALOG_BLUE
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(text = "MAC", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
                        Text(
                            text = "Random",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DIALOG_BLUE,
                            modifier = Modifier.clickable { macInput = SystemToolboxController.generateRandomMac() }.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                        Text(
                            text = "Restore",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DIALOG_RED,
                            modifier = Modifier.clickable {
                                if (busy) return@clickable
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    val (_, msg) = SystemToolboxController.restoreOriginalMac(prefs)
                                    val fresh = SystemToolboxController.readWifiMac()
                                    withContext(Dispatchers.Main) {
                                        busy = false
                                        retainOnBoot = false
                                        if (fresh.currentMac.isNotBlank()) macInput = fresh.currentMac
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

                    UnderlinedInput(
                        value = macInput,
                        onValueChange = { macInput = it },
                        fontSizeSp = 17f,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(text = "Auto apply", fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)

                    SceneCheckboxRow(
                        label = "Retain settings after restart the phone",
                        checked = retainOnBoot,
                        onToggle = { retainOnBoot = !retainOnBoot }
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPillButton("CANCEL", primary = false, enabled = !busy, modifier = Modifier.weight(1f), onClick = onDismiss)
                DialogPillButton(if (busy) "APPLYING..." else "OK", primary = true, enabled = !busy, modifier = Modifier.weight(1f)) {
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        val (ok, msg) = if (solution == 2) {
                            SystemToolboxController.applyMacSolution2(macInput)
                        } else {
                            SystemToolboxController.applyMacSolution1(macInput)
                        }
                        if (retainOnBoot && SystemToolboxController.isValidMac(macInput)) {
                            prefs.customMacAutoApply = true
                            prefs.customMacAddress = macInput.trim().lowercase()
                            prefs.customMacSolution = solution
                        } else if (!retainOnBoot) {
                            prefs.customMacAutoApply = false
                        }
                        withContext(Dispatchers.Main) {
                            busy = false
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (ok) onDismiss()
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// DIALOG 6: Select dex2oat compilation mode (matches 59901.png)
// =========================================================================
@Composable
private fun Dex2OatModeDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showPrinciple by remember { mutableStateOf(false) }
    var pickedMode by remember { mutableStateOf<DexModeSpec?>(null) }
    var showSingleAppPicker by remember { mutableStateOf(false) }
    var runningText by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<DexAppOption>>(emptyList()) }
    var appSearch by remember { mutableStateOf("") }

    val modes = remember {
        listOf(
            DexModeSpec("speed-profile", "speed-profile", "AOT compilation of the (hot) functions listed in the configuration file", PcIcon.THREAD, Color(0xFF009688)),
            DexModeSpec("speed", "speed", "AOT compilation of all functions", PcIcon.THERMO, Color(0xFF4CAF50)),
            DexModeSpec("everything", "everything", "Compile everything that can be compiled", PcIcon.POWER, Color(0xFFEA580C)),
            DexModeSpec("reset", "reset", "Perform dex2oat reset, like reinstalling the application", PcIcon.CLOCK, Color(0xFF0A84FF)),
            DexModeSpec("compact", "compact", "Compressing apps reduces space consumption, but performance degrades", PcIcon.BROOM, Color(0xFFD32F2F))
        )
    }

    LaunchedEffect(showSingleAppPicker) {
        if (showSingleAppPicker && apps.isEmpty()) {
            apps = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.getInstalledApplications(0)
                    .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                    .map { DexAppOption(pm.getApplicationLabel(it).toString(), it.packageName) }
                    .sortedBy { it.label.lowercase() }
            }
        }
    }

    fun executeCompile(modeId: String, pkg: String?, label: String) {
        runningText = "Running dex2oat ($modeId) on $label...\nPlease keep PerfCat open."
        scope.launch(Dispatchers.IO) {
            val (ok, out) = SystemToolboxController.runDex2Oat(modeId, pkg)
            withContext(Dispatchers.Main) {
                runningText = ""
                pickedMode = null
                showSingleAppPicker = false
                Toast.makeText(context, if (ok) "DEX2OAT ($modeId) done: $label" else "Failed: ${out.take(80)}", Toast.LENGTH_LONG).show()
            }
        }
    }

    if (runningText.isNotBlank()) {
        Dialog(onDismissRequest = {}) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("DEX2OAT Compiling...", fontSize = 16.5.sp, fontWeight = FontWeight.Bold, color = DIALOG_BLUE)
                    Text(runningText, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        }
        return
    }

    if (showPrinciple) {
        Dialog(onDismissRequest = { showPrinciple = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("DEX2OAT Compilation Principle", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        Text(
                            text = "Android ART executes DEX bytecode using a mix of JIT (just-in-time) and AOT (ahead-of-time) native code via dex2oat.\n\n• speed-profile: Best balance — compiles hot paths recorded in app profiles.\n• speed: Compiles all methods for faster launches and lower runtime CPU.\n• everything: Maximum AOT compilation (largest storage footprint).\n• reset: Clears compiled oat/vdex caches cleanly.\n• compact: Space-optimized profile to save storage.",
                            fontSize = 12.5.sp,
                            lineHeight = 17.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
                DialogPillButton("I KNOW", primary = false, modifier = Modifier.fillMaxWidth()) { showPrinciple = false }
            }
        }
        return
    }

    val selMode = pickedMode
    if (selMode != null && showSingleAppPicker) {
        val filtered = remember(apps, appSearch) {
            val q = appSearch.trim().lowercase()
            if (q.isEmpty()) apps else apps.filter { it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q) }
        }
        Dialog(onDismissRequest = { showSingleAppPicker = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Compile Single App (${selMode.title})", fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        UnderlinedInput(value = appSearch, onValueChange = { appSearch = it }, hint = "Search app...", modifier = Modifier.fillMaxWidth())
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(filtered, key = { it.pkg }) { app ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                                        .clickable { executeCompile(selMode.id, app.pkg, app.label) }
                                        .padding(10.dp)
                                ) {
                                    SessionAppIcon(packageName = app.pkg, contentDesc = app.label, boxSize = 30.dp)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(app.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(app.pkg, fontSize = 10.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                DialogPillButton("BACK", primary = false, modifier = Modifier.fillMaxWidth()) { showSingleAppPicker = false }
            }
        }
        return
    }

    if (selMode != null) {
        Dialog(onDismissRequest = { pickedMode = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Run ${selMode.title}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        Text(selMode.desc, fontSize = 12.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DialogPillButton("SINGLE APP", primary = false, modifier = Modifier.weight(1f)) { showSingleAppPicker = true }
                    DialogPillButton("ALL APPS", primary = true, modifier = Modifier.weight(1f)) { executeCompile(selMode.id, null, "All Apps") }
                }
            }
        }
        return
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Select dex2oat compilation mode",
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onSurface
                )

                modes.forEach { m ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.055f))
                            .clickable { pickedMode = m }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(m.badgeColor)
                        ) {
                            PerfCatIcon(m.icon, Color.White, size = 20.dp)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = m.title,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            Text(
                                text = m.desc,
                                fontSize = 11.5.sp,
                                lineHeight = 15.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                ) {
                    TemplateChip("PRINCIPLE >") { showPrinciple = true }
                    TemplateChip("CLOSE") { onDismiss() }
                }
            }
        }
    }
}

// =========================================================================
// Shared Modal UI Primitives matching 59896.png - 59901.png
// =========================================================================
@Composable
private fun UnderlinedInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    fontSizeSp: Float = 16f
) {
    Column(modifier = modifier) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(
                color = MiuixTheme.colorScheme.onSurface,
                fontSize = fontSizeSp.sp,
                fontFamily = FontFamily.Monospace
            ),
            cursorBrush = SolidColor(DIALOG_BLUE),
            modifier = Modifier.fillMaxWidth().padding(bottom = 5.dp),
            decorationBox = { inner ->
                if (value.isEmpty() && hint.isNotEmpty()) {
                    Text(text = hint, fontSize = (fontSizeSp - 2f).sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                inner()
            }
        )
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.35f)))
    }
}

@Composable
private fun PropInputBox(label: String, value: String, onValueChange: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(text = label, fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(
                color = MiuixTheme.colorScheme.onSurface,
                fontSize = 13.5.sp,
                fontFamily = FontFamily.Monospace
            ),
            cursorBrush = SolidColor(DIALOG_BLUE),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SceneCheckboxRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 2.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (checked) DIALOG_BLUE else Color.Transparent)
                .border(
                    width = 1.5.dp,
                    color = if (checked) DIALOG_BLUE else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    shape = RoundedCornerShape(4.dp)
                )
        ) {
            if (checked) {
                Text(text = "✓", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.Black)
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(text = label, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurface)
    }
}

@Composable
private fun TemplateChip(text: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(text = text, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DIALOG_BLUE)
    }
}

/**
 * Global top-level 30s DPI / Resolution safety confirmation overlay (matching 60002.png).
 * Mounted directly inside `MainActivity` root shell and backed by `SystemToolboxController.pendingDpiDeadlineMs`
 * plus a detached OS-level shell watchdog, so it ALWAYS shows after `wm size`/`wm density` changes
 * and reverts automatically on timeout or CANCEL.
 */
@Composable
fun DpiSafetyConfirmOverlay() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deadlineMs by SystemToolboxController.pendingDpiDeadlineMs.collectAsState()
    if (deadlineMs <= 0L) return

    var remainingSec by remember(deadlineMs) {
        mutableIntStateOf(((deadlineMs - System.currentTimeMillis() + 999L) / 1000L).toInt().coerceIn(0, 30))
    }
    var actionBusy by remember(deadlineMs) { mutableStateOf(false) }

    LaunchedEffect(deadlineMs) {
        while (true) {
            val left = ((deadlineMs - System.currentTimeMillis() + 999L) / 1000L).toInt()
            if (left <= 0) {
                remainingSec = 0
                withContext(Dispatchers.IO) { SystemToolboxController.revertDpiOverride() }
                Toast.makeText(context, "Countdown expired — restored native resolution & DPI", Toast.LENGTH_LONG).show()
                break
            }
            remainingSec = left
            delay(250L)
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.88f))
            .clickable(enabled = true, onClick = {})
            .padding(horizontal = 20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Please check the functionality of your device",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Now, please check [Display contents] and [touch screen] and [screen fingerprint unlock] and [Passcode unlock] Whether everything is working properly",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Text(
                        text = "If you don't click [SAVE] before the countdown ends, PerfCat will automatically restore the resolution and DPI!",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text(
                            text = "$remainingSec",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = DIALOG_BLUE
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPillButton("CANCEL", primary = false, enabled = !actionBusy, modifier = Modifier.weight(1f)) {
                    actionBusy = true
                    scope.launch(Dispatchers.IO) {
                        val (_, msg) = SystemToolboxController.revertDpiOverride()
                        withContext(Dispatchers.Main) {
                            actionBusy = false
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                DialogPillButton("SAVE", primary = true, enabled = !actionBusy, modifier = Modifier.weight(1f)) {
                    actionBusy = true
                    scope.launch(Dispatchers.IO) {
                        val (_, msg) = SystemToolboxController.confirmDpiOverride()
                        withContext(Dispatchers.Main) {
                            actionBusy = false
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogPillButton(
    text: String,
    primary: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = when {
        !enabled -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        primary -> DIALOG_BLUE
        else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    }
    val fg = when {
        !enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        primary -> Color.White
        else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Text(text = text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = fg)
    }
}
