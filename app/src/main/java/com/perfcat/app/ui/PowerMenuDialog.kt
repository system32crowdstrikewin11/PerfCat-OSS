package com.perfcat.app.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class PowerActionSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: PcIcon,
    val badgeColor: Color,
    val command: String,
    val rootOnly: Boolean = false
)

/**
 * Advanced Power Options Menu Dialog (triggered by the top-bar Power Symbol button):
 * - Shutdown, Reboot, Hot Reboot (zygote restart), Recovery, Fastboot, and 9008 (EDL).
 * - Includes an inline confirmation step to prevent accidental restarts.
 */
@Composable
fun PowerMenuDialog(
    privilegeMode: PrivilegeMode,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingAction by remember { mutableStateOf<PowerActionSpec?>(null) }
    var executing by remember { mutableStateOf(false) }

    val actions = remember {
        listOf(
            PowerActionSpec("shutdown", "Shutdown", "General shutdown", PcIcon.POWER_BTN, Color(0xFF1D74F5), "svc power shutdown || reboot -p", rootOnly = true),
            PowerActionSpec("reboot", "Reboot", "General restart", PcIcon.CLOCK, Color(0xFF6BBF3B), "svc power reboot || reboot"),
            PowerActionSpec("hot_reboot", "Hot Reboot", "Restart Android UI/framework without full reboot (may cause bugs)", PcIcon.POWER, Color(0xFF14B8A6), "setprop ctl.restart zygote || killall system_server", rootOnly = true),
            PowerActionSpec("recovery", "Recovery", "Restart to Recovery mode", PcIcon.WRENCH, Color(0xFF6B7280), "reboot recovery"),
            PowerActionSpec("fastboot", "Fastboot", "Restart to Fastboot / Bootloader mode", PcIcon.ANDROID, Color(0xFF6B7280), "reboot bootloader"),
            PowerActionSpec("edl", "9008 (EDL)", "Restart to 9008 EDL mode (Qualcomm models)", PcIcon.CHIP, Color(0xFF6B7280), "reboot edl", rootOnly = true)
        )
    }

    fun triggerAction(act: PowerActionSpec) {
        if (privilegeMode == PrivilegeMode.BASIC) {
            Toast.makeText(context, "Power menu requires Root (or ADB/Shizuku for standard reboot)", Toast.LENGTH_LONG).show()
            return
        }
        if (act.rootOnly && privilegeMode != PrivilegeMode.ROOT) {
            Toast.makeText(context, "${act.title} requires Root (su) access", Toast.LENGTH_LONG).show()
            return
        }
        pendingAction = act
    }

    Dialog(onDismissRequest = { if (!executing) onDismiss() }) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(16.dp)
            ) {
                val confirm = pendingAction
                if (confirm != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(confirm.badgeColor)
                        ) {
                            PerfCatIcon(confirm.icon, Color.White, size = 20.dp)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Confirm ${confirm.title}?", fontSize = 16.5.sp, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                            Text(text = confirm.subtitle, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PillButton(text = "Cancel", enabled = !executing, modifier = Modifier.weight(1f)) {
                            pendingAction = null
                        }
                        PillButton(
                            text = if (executing) "Running..." else confirm.title,
                            active = true,
                            accentColor = Color(0xFFEF4444),
                            enabled = !executing,
                            modifier = Modifier.weight(1f)
                        ) {
                            executing = true
                            scope.launch(Dispatchers.IO) {
                                val (rc, out) = RootShell.execWithExitCode(confirm.command)
                                withContext(Dispatchers.Main) {
                                    executing = false
                                    if (rc != 0) {
                                        Toast.makeText(context, "Failed (rc=$rc): ${out.take(80).ifBlank { "permission denied" }}", Toast.LENGTH_LONG).show()
                                        pendingAction = null
                                    } else {
                                        onDismiss()
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Power Options",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        val modeLbl = when (privilegeMode) {
                            PrivilegeMode.ROOT -> "ROOT"
                            PrivilegeMode.SHIZUKU -> "SHIZUKU"
                            PrivilegeMode.ADB -> "ADB"
                            PrivilegeMode.BASIC -> "LOCKED"
                        }
                        Text(
                            text = modeLbl,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (privilegeMode == PrivilegeMode.ROOT) Color(0xFF22C55E) else Color(0xFFEAB308)
                        )
                    }

                    // Top 2-column grid: Shutdown & Reboot
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PowerActionTile(actions[0], compact = true, modifier = Modifier.weight(1f)) { triggerAction(actions[0]) }
                        PowerActionTile(actions[1], compact = true, modifier = Modifier.weight(1f)) { triggerAction(actions[1]) }
                    }

                    // Full-width options: Hot Reboot, Recovery, Fastboot, 9008 (EDL)
                    for (idx in 2 until actions.size) {
                        PowerActionTile(actions[idx], compact = false, modifier = Modifier.fillMaxWidth()) {
                            triggerAction(actions[idx])
                        }
                    }

                    PillButton(text = "Cancel", modifier = Modifier.fillMaxWidth()) { onDismiss() }
                }
            }
        }
    }
}

@Composable
private fun PowerActionTile(
    spec: PowerActionSpec,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 11.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(spec.badgeColor)
        ) {
            PerfCatIcon(spec.icon, Color.White, size = 19.dp)
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = spec.title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1
            )
            Text(
                text = spec.subtitle,
                fontSize = 10.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2
            )
        }
    }
}
