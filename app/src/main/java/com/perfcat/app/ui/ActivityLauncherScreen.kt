package com.perfcat.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class LauncherAppItem(
    val label: String,
    val packageName: String
)

private data class ComponentEntry(
    val label: String,
    val className: String,
    val packageName: String,
    val exported: Boolean,
    val enabled: Boolean,
    val isService: Boolean
)

/**
 * Activities / Services Launcher (matching 59973.png & 59974.png):
 * - Searchable list of all installed apps with `Activity` / `Services` mode dropdown
 * - Per-app component browser with search and Root/ADB/Shizuku direct launching (`am start` / `am startservice`)
 */
@Composable
fun ActivityLauncherScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val hasPriv = privMode != PrivilegeMode.BASIC

    var mode by remember { mutableIntStateOf(0) } // 0 = Activity, 1 = Services
    var showModeDialog by remember { mutableStateOf(false) }
    var appQuery by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<LauncherAppItem>>(emptyList()) }
    var loadingApps by remember { mutableStateOf(true) }

    var selectedApp by remember { mutableStateOf<LauncherAppItem?>(null) }
    var compQuery by remember { mutableStateOf("") }
    var components by remember { mutableStateOf<List<ComponentEntry>>(emptyList()) }
    var loadingComps by remember { mutableStateOf(false) }
    var actionComp by remember { mutableStateOf<ComponentEntry?>(null) }

    LaunchedEffect(Unit) {
        loadingApps = true
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.getInstalledApplications(0)
                .map { LauncherAppItem(pm.getApplicationLabel(it).toString(), it.packageName) }
                .sortedWith(compareBy<LauncherAppItem> { it.packageName.lowercase() })
        }
        loadingApps = false
    }

    LaunchedEffect(selectedApp, mode) {
        val app = selectedApp ?: return@LaunchedEffect
        loadingComps = true
        components = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            try {
                val baseFlag = if (mode == 0) PackageManager.GET_ACTIVITIES else PackageManager.GET_SERVICES
                val flags = baseFlag or PackageManager.MATCH_DISABLED_COMPONENTS
                val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(app.packageName, flags)
                }
                if (mode == 0) {
                    pi.activities.orEmpty().map { act ->
                        val lbl = try { act.loadLabel(pm).toString().ifBlank { app.label } } catch (_: Throwable) { app.label }
                        ComponentEntry(
                            label = lbl,
                            className = act.name,
                            packageName = app.packageName,
                            exported = act.exported,
                            enabled = act.enabled,
                            isService = false
                        )
                    }.sortedWith(compareByDescending<ComponentEntry> { it.exported && it.enabled }.thenBy { it.className.lowercase() })
                } else {
                    pi.services.orEmpty().map { svc ->
                        val lbl = try { svc.loadLabel(pm).toString().ifBlank { app.label } } catch (_: Throwable) { app.label }
                        ComponentEntry(
                            label = lbl,
                            className = svc.name,
                            packageName = app.packageName,
                            exported = svc.exported,
                            enabled = svc.enabled,
                            isService = true
                        )
                    }.sortedWith(compareByDescending<ComponentEntry> { it.exported && it.enabled }.thenBy { it.className.lowercase() })
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }
        loadingComps = false
    }

    if (showModeDialog) {
        MiuixChoiceDialog(
            title = "Component Type",
            options = listOf("Activity", "Services"),
            selectedIndex = mode,
            onDismiss = { showModeDialog = false }
        ) { mode = it }
    }

    actionComp?.let { comp ->
        val fullComp = "${comp.packageName}/${comp.className}"
        val opts = if (comp.isService) {
            listOf("Start Service (am startservice)", "Stop Service (am stopservice)", "Copy Component Name")
        } else {
            listOf("Launch Activity (Privileged / Root)", "Launch Activity (Standard Intent)", "Copy Component Name")
        }
        MiuixChoiceDialog(
            title = comp.className.substringAfterLast('.'),
            options = opts,
            onDismiss = { actionComp = null }
        ) { idx ->
            when {
                comp.isService && idx == 0 -> {
                    if (!hasPriv) {
                        Toast.makeText(context, "Requires Root, Shizuku, or ADB", Toast.LENGTH_SHORT).show()
                        return@MiuixChoiceDialog
                    }
                    scope.launch(Dispatchers.IO) {
                        val (rc, out) = RootShell.execWithExitCode("am startservice -n '${fullComp.replace("'", "")}'")
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, if (rc == 0) "Started service" else "Failed: ${out.take(80)}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                comp.isService && idx == 1 -> {
                    if (!hasPriv) {
                        Toast.makeText(context, "Requires Root, Shizuku, or ADB", Toast.LENGTH_SHORT).show()
                        return@MiuixChoiceDialog
                    }
                    scope.launch(Dispatchers.IO) {
                        val (rc, out) = RootShell.execWithExitCode("am stopservice -n '${fullComp.replace("'", "")}'")
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, if (rc == 0) "Stopped service" else "Failed: ${out.take(80)}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                !comp.isService && idx == 0 -> {
                    if (!hasPriv) {
                        Toast.makeText(context, "Requires Root, Shizuku, or ADB for hidden activities", Toast.LENGTH_SHORT).show()
                        return@MiuixChoiceDialog
                    }
                    scope.launch(Dispatchers.IO) {
                        val (rc, out) = RootShell.execWithExitCode("am start -n '${fullComp.replace("'", "")}'")
                        withContext(Dispatchers.Main) {
                            if (rc != 0) Toast.makeText(context, "Launch failed: ${out.take(90)}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                !comp.isService && idx == 1 -> {
                    try {
                        val intent = Intent().setClassName(comp.packageName, comp.className)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    } catch (e: Throwable) {
                        Toast.makeText(context, "Not exported — use Privileged / Root launch (${e.javaClass.simpleName})", Toast.LENGTH_LONG).show()
                    }
                }
                else -> {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Component", fullComp))
                    Toast.makeText(context, "Copied: $fullComp", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val curApp = selectedApp
    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = curApp?.label ?: "Activities/Services",
            onBack = {
                if (curApp != null) {
                    selectedApp = null
                    compQuery = ""
                    components = emptyList()
                } else {
                    onBack()
                }
            }
        )

        if (curApp == null) {
            // Top bar: Find contents + Activity/Services dropdown (matching 59973.png)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                BasicTextField(
                    value = appQuery,
                    onValueChange = { appQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (appQuery.isEmpty()) Text("Find contents", fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        inner()
                    }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showModeDialog = true }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = if (mode == 0) "Activity ▾" else "Services ▾",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface
                    )
                }
            }

            val filteredApps = remember(apps, appQuery) {
                val q = appQuery.trim().lowercase()
                if (q.isEmpty()) apps else apps.filter { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
            }

            if (loadingApps) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text("Loading installed apps...", fontSize = 13.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(filteredApps, key = { it.packageName }) { app ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { selectedApp = app; compQuery = "" }
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            SessionAppIcon(packageName = app.packageName, contentDesc = app.label, boxSize = 40.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = app.label, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(text = app.packageName, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        } else {
            // App's Activities / Services List (matching 59974.png)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                BasicTextField(
                    value = compQuery,
                    onValueChange = { compQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (compQuery.isEmpty()) Text("Find contents", fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        inner()
                    }
                )
            }

            val filteredComps = remember(components, compQuery) {
                val q = compQuery.trim().lowercase()
                if (q.isEmpty()) components else components.filter { it.label.lowercase().contains(q) || it.className.lowercase().contains(q) }
            }

            if (loadingComps) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text("Loading components...", fontSize = 13.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            } else if (filteredComps.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "No ${if (mode == 0) "activities" else "services"} declared in ${curApp.packageName}.",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(filteredComps, key = { it.className }) { comp ->
                        val activeBright = comp.exported && comp.enabled
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (activeBright) 1f else 0.45f)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { actionComp = comp }
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            SessionAppIcon(packageName = comp.packageName, contentDesc = comp.label, boxSize = 38.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = comp.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(text = comp.className, fontSize = 11.5.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
