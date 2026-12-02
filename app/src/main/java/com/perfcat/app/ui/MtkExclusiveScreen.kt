package com.perfcat.app.ui

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.perfcat.app.PerfCatApp
import com.perfcat.app.root.MtkExclusiveController
import com.perfcat.app.root.MtkExclusiveState
import com.perfcat.app.root.PrivilegeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * MediaTek / Dimensity Exclusive Controls (matching 59969.png & 59971.png):
 * - Outstanding performance (Dimensity 8X00 / 9X00 TTJ + board_sensor_temp thermal override)
 * - FPSGO/FEAS toggles (FPSGO & FBT ceiling)
 */
@Composable
fun MtkExclusiveScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = PerfCatApp.instance.repository
    val scope = rememberCoroutineScope()
    val privMode by remember {
        repo.telemetry.map { it.privilegeMode }.distinctUntilChanged()
    }.collectAsState(initial = repo.telemetry.value.privilegeMode)
    val isRoot = privMode == PrivilegeMode.ROOT

    var reloadKey by remember { mutableIntStateOf(0) }
    var st by remember { mutableStateOf(MtkExclusiveState()) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(reloadKey, isRoot) {
        st = withContext(Dispatchers.IO) { MtkExclusiveController.readState() }
    }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        SubScreenHeader(
            title = "MTK / Dimensity Exclusive",
            onBack = onBack,
            trailing = {
                if (isRoot) PillButton(text = "Refresh") { reloadKey++ }
            }
        )

        if (!isRoot) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = "Root Required", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFEAB308))
                        Text(
                            text = "MediaTek TTJ thermal adjustment, FPSGO, and FBT ceiling sysfs controls require Root (su) access.",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
            }
            return
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Outstanding performance card (matches 59969.png)
            item(key = "mtk_outstanding") {
                SmallTitle(text = "Thermal Ceiling Override")
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(14.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFFF4D57))
                        ) {
                            PerfCatIcon(PcIcon.THERMO, Color.White, size = 22.dp)
                        }
                        Spacer(modifier = Modifier.width(13.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Outstanding performance",
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Temperature control adjustment, applicable to MediaTek 8X00/9X00",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = st.outstandingPerfOn,
                            onCheckedChange = { wantOn ->
                                if (busy) return@Switch
                                busy = true
                                scope.launch(Dispatchers.IO) {
                                    val (_, msg) = MtkExclusiveController.setOutstandingPerformance(wantOn)
                                    val fresh = MtkExclusiveController.readState()
                                    withContext(Dispatchers.Main) {
                                        busy = false
                                        st = fresh
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        )
                    }
                    if (st.maxTtjRaw.isNotBlank() || st.boardTempRaw.isNotBlank()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
                        ) {
                            if (st.maxTtjRaw.isNotBlank()) {
                                Text("max_ttj: ${st.maxTtjRaw}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF38BDF8))
                            }
                            if (st.boardTempRaw.isNotBlank()) {
                                Text("board_sensor_temp: ${st.boardTempRaw}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }
                }
            }

            // 2. FPSGO/FEAS card (matches 59971.png)
            item(key = "mtk_fpsgo") {
                SmallTitle(text = "FPSGO/FEAS")
                Card(modifier = Modifier.fillMaxWidth()) {
                    MiuixSwitchRow(
                        title = "FPSGO",
                        summary = if (st.fpsgoSupported) "/sys/kernel/fpsgo/common/fpsgo_enable" else "Node not exposed on this kernel",
                        checked = st.fpsgoEnabled
                    ) { wantOn ->
                        if (busy) return@MiuixSwitchRow
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = MtkExclusiveController.setFpsgoEnabled(wantOn)
                            val fresh = MtkExclusiveController.readState()
                            withContext(Dispatchers.Main) {
                                busy = false
                                st = fresh
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    MiuixSwitchRow(
                        title = "FBT ceiling",
                        summary = if (st.fbtCeilingSupported) "/sys/kernel/fpsgo/fbt/enable_ceiling" else "Node not exposed on this kernel",
                        checked = st.fbtCeilingEnabled
                    ) { wantOn ->
                        if (busy) return@MiuixSwitchRow
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = MtkExclusiveController.setFbtCeilingEnabled(wantOn)
                            val fresh = MtkExclusiveController.readState()
                            withContext(Dispatchers.Main) {
                                busy = false
                                st = fresh
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
    }
}
