package com.perfcat.app.root

import android.os.SystemClock
import com.perfcat.app.data.PrefsStore
import java.io.File

data class UclampGroup(
    val name: String,
    val label: String,
    val path: String,
    val minPct: String,
    val maxPct: String,
    val latencySensitive: Boolean?
)

data class StorageBlockInfo(
    val deviceType: String, // "UFS", "eMMC", or "Block"
    val devices: List<String>,
    val activeScheduler: String,
    val availableSchedulers: List<String>,
    val readAheadKb: Int,
    val iostatsEnabled: Boolean?
)

data class KernelSnapshot(
    val uclampSupported: Boolean = false,
    val uclampGroups: List<UclampGroup> = emptyList(),
    val mglruSupported: Boolean = false,
    val mglruEnabledRaw: String = "",
    val mglruEnabled: Boolean = false,
    val mglruMinTtlMs: Int = 0,
    val dirtyRatio: Int = 20,
    val dirtyBgRatio: Int = 5,
    val vfsCachePressure: Int = 100,
    val statInterval: Int = 1,
    val tcpActive: String = "—",
    val tcpAvailable: List<String> = emptyList(),
    val storage: StorageBlockInfo = StorageBlockInfo("Storage", emptyList(), "—", emptyList(), 128, null)
)

data class ThermalZoneEntry(
    val zoneName: String,
    val type: String,
    val tempC: Float
)

data class KernelSystemInfo(
    val kernelRelease: String,
    val kernelVersionFull: String,
    val selinuxMode: String,
    val totalUptimeMs: Long,
    val awakeMs: Long,
    val deepSleepMs: Long,
    val deepSleepPct: Float,
    val thermalZones: List<ThermalZoneEntry>
)

object KernelManager {
    private val WHITESPACE = Regex("\\s+")
    private val BRACKETED = Regex("\\[([^\\]]+)\\]")

    private val UCLAMP_GROUPS = listOf(
        "top-app" to "Top App (Games / Active UI)",
        "foreground" to "Foreground Services & Apps",
        "background" to "Background Tasks",
        "system-background" to "System Background"
    )

    private fun readUclampBaseDir(): String? {
        for (cand in listOf("/dev/cpuctl", "/sys/fs/cgroup")) {
            val check = RootShell.exec("[ -r '$cand/top-app/cpu.uclamp.min' ] && echo 1 || echo 0").trim()
            if (check == "1") return cand
        }
        return null
    }

    fun readSnapshot(): KernelSnapshot {
        val baseDir = readUclampBaseDir()
        val cmd = buildString {
            appendLine("echo '@@UCLAMP@@'")
            if (baseDir != null) {
                appendLine("echo 'BASE=$baseDir'")
                for ((g, _) in UCLAMP_GROUPS) {
                    appendLine("if [ -r '$baseDir/$g/cpu.uclamp.min' ]; then")
                    appendLine("  _mn=\$(cat '$baseDir/$g/cpu.uclamp.min' 2>/dev/null)")
                    appendLine("  _mx=\$(cat '$baseDir/$g/cpu.uclamp.max' 2>/dev/null)")
                    appendLine("  _ls=\$(cat '$baseDir/$g/cpu.uclamp.latency_sensitive' 2>/dev/null)")
                    appendLine("  printf '%s|%s|%s|%s\\n' '$g' \"\$_mn\" \"\$_mx\" \"\$_ls\"")
                    appendLine("fi")
                }
            }
            appendLine("echo '@@MGLRU@@'")
            appendLine("[ -r /sys/kernel/mm/lru_gen/enabled ] && printf 'en=%s\\n' \"\$(cat /sys/kernel/mm/lru_gen/enabled 2>/dev/null)\"")
            appendLine("[ -r /sys/kernel/mm/lru_gen/min_ttl_ms ] && printf 'ttl=%s\\n' \"\$(cat /sys/kernel/mm/lru_gen/min_ttl_ms 2>/dev/null)\"")
            appendLine("echo '@@VM@@'")
            appendLine("printf 'dirty_ratio=%s\\n' \"\$(cat /proc/sys/vm/dirty_ratio 2>/dev/null)\"")
            appendLine("printf 'dirty_bg=%s\\n' \"\$(cat /proc/sys/vm/dirty_background_ratio 2>/dev/null)\"")
            appendLine("printf 'vfs_cache=%s\\n' \"\$(cat /proc/sys/vm/vfs_cache_pressure 2>/dev/null)\"")
            appendLine("printf 'stat_int=%s\\n' \"\$(cat /proc/sys/vm/stat_interval 2>/dev/null)\"")
            appendLine("echo '@@TCP@@'")
            appendLine("printf 'cur=%s\\n' \"\$(cat /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null)\"")
            appendLine("printf 'avail=%s\\n' \"\$(cat /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null)\"")
            appendLine("echo '@@STORAGE@@'")
            appendLine("for b in /sys/block/sd* /sys/block/mmcblk0 /sys/block/nvme0n1; do")
            appendLine("  [ -d \"\$b/queue\" ] || continue")
            appendLine("  _sz=\$(cat \"\$b/size\" 2>/dev/null)")
            appendLine("  [ \"\${_sz:-0}\" -gt 2048 ] 2>/dev/null || continue")
            appendLine("  printf 'dev=%s\\n' \"\$(basename \"\$b\")\"")
            appendLine("  [ -r \"\$b/queue/scheduler\" ] && printf 'sched=%s\\n' \"\$(cat \"\$b/queue/scheduler\" 2>/dev/null)\"")
            appendLine("  [ -r \"\$b/queue/read_ahead_kb\" ] && printf 'ra=%s\\n' \"\$(cat \"\$b/queue/read_ahead_kb\" 2>/dev/null)\"")
            appendLine("  [ -r \"\$b/queue/iostats\" ] && printf 'iostat=%s\\n' \"\$(cat \"\$b/queue/iostats\" 2>/dev/null)\"")
            appendLine("done")
        }

        val out = RootShell.exec(cmd)
        var sec = ""
        var uclampBase = baseDir.orEmpty()
        val uGroups = mutableListOf<UclampGroup>()
        var mglruRaw = ""
        var mglruTtl = 0
        var dirtyRatio = 20
        var dirtyBg = 5
        var vfsCache = 100
        var statInt = 1
        var tcpCur = "—"
        var tcpAvail = emptyList<String>()
        val devs = mutableListOf<String>()
        var schedRaw = ""
        var raKb = 128
        var iostat: Boolean? = null

        val labelMap = UCLAMP_GROUPS.toMap()
        for (raw in out.lines()) {
            val line = raw.trim()
            if (line.startsWith("@@") && line.endsWith("@@")) { sec = line; continue }
            if (line.isEmpty()) continue
            when (sec) {
                "@@UCLAMP@@" -> {
                    if (line.startsWith("BASE=")) {
                        uclampBase = line.removePrefix("BASE=")
                    } else {
                        val p = line.split("|")
                        if (p.size >= 3) {
                            val gName = p[0]
                            val lsRaw = p.getOrNull(3)?.trim().orEmpty()
                            val ls = when (lsRaw) {
                                "1" -> true
                                "0" -> false
                                else -> null
                            }
                            uGroups.add(
                                UclampGroup(
                                    name = gName,
                                    label = labelMap[gName] ?: gName,
                                    path = "$uclampBase/$gName",
                                    minPct = p[1].trim().ifBlank { "0" },
                                    maxPct = p[2].trim().ifBlank { "max" },
                                    latencySensitive = ls
                                )
                            )
                        }
                    }
                }
                "@@MGLRU@@" -> {
                    when {
                        line.startsWith("en=") -> mglruRaw = line.removePrefix("en=").trim()
                        line.startsWith("ttl=") -> mglruTtl = line.removePrefix("ttl=").trim().toIntOrNull() ?: 0
                    }
                }
                "@@VM@@" -> {
                    val v = line.substringAfter("=", "").trim().toIntOrNull() ?: continue
                    when {
                        line.startsWith("dirty_ratio=") -> dirtyRatio = v
                        line.startsWith("dirty_bg=") -> dirtyBg = v
                        line.startsWith("vfs_cache=") -> vfsCache = v
                        line.startsWith("stat_int=") -> statInt = v
                    }
                }
                "@@TCP@@" -> {
                    when {
                        line.startsWith("cur=") -> tcpCur = line.removePrefix("cur=").trim().ifBlank { "—" }
                        line.startsWith("avail=") -> tcpAvail = line.removePrefix("avail=").trim().split(WHITESPACE).filter { it.isNotBlank() }
                    }
                }
                "@@STORAGE@@" -> {
                    when {
                        line.startsWith("dev=") -> devs.add(line.removePrefix("dev=").trim())
                        line.startsWith("sched=") && schedRaw.isBlank() -> schedRaw = line.removePrefix("sched=").trim()
                        line.startsWith("ra=") -> line.removePrefix("ra=").trim().toIntOrNull()?.let { if (devs.size <= 1) raKb = it }
                        line.startsWith("iostat=") && iostat == null -> {
                            val iv = line.removePrefix("iostat=").trim()
                            if (iv == "0" || iv == "1") iostat = (iv == "1")
                        }
                    }
                }
            }
        }

        val mglruEnabled = mglruRaw.isNotEmpty() && mglruRaw != "0" && mglruRaw != "0x0000" && !mglruRaw.equals("n", true)
        val activeSched = BRACKETED.find(schedRaw)?.groupValues?.getOrNull(1) ?: "—"
        val availScheds = schedRaw.replace("[", "").replace("]", "").split(WHITESPACE).filter { it.isNotBlank() }
        val devType = when {
            devs.any { it.startsWith("sd") } -> "UFS"
            devs.any { it.startsWith("mmcblk") } -> "eMMC"
            devs.any { it.startsWith("nvme") } -> "NVMe"
            else -> "Storage"
        }

        return KernelSnapshot(
            uclampSupported = uGroups.isNotEmpty(),
            uclampGroups = uGroups,
            mglruSupported = mglruRaw.isNotEmpty(),
            mglruEnabledRaw = mglruRaw,
            mglruEnabled = mglruEnabled,
            mglruMinTtlMs = mglruTtl,
            dirtyRatio = dirtyRatio,
            dirtyBgRatio = dirtyBg,
            vfsCachePressure = vfsCache,
            statInterval = statInt,
            tcpActive = tcpCur,
            tcpAvailable = tcpAvail,
            storage = StorageBlockInfo(devType, devs, activeSched, availScheds, raKb, iostat)
        )
    }

    fun writeUclamp(groupPath: String, minVal: String? = null, maxVal: String? = null, latencySensitive: Boolean? = null): Boolean {
        if (!DeviceCaps.canUseRootTuning() || groupPath.isBlank()) return false
        var ok = true
        if (minVal != null) ok = RootShell.writeFile("$groupPath/cpu.uclamp.min", minVal) && ok
        if (maxVal != null) ok = RootShell.writeFile("$groupPath/cpu.uclamp.max", maxVal) && ok
        if (latencySensitive != null) {
            RootShell.writeFile("$groupPath/cpu.uclamp.latency_sensitive", if (latencySensitive) "1" else "0")
        }
        return ok
    }

    fun applyUclampPreset(prefs: PrefsStore, presetId: String): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val baseDir = readUclampBaseDir() ?: return false
        val rules: List<Array<String>> = when (presetId) {
            "gaming" -> listOf(
                arrayOf("top-app", "25", "max", "1"),
                arrayOf("foreground", "10", "85", "0"),
                arrayOf("background", "0", "40", "0"),
                arrayOf("system-background", "0", "50", "0")
            )
            "responsive" -> listOf(
                arrayOf("top-app", "40", "max", "1"),
                arrayOf("foreground", "20", "max", "1"),
                arrayOf("background", "0", "40", "0"),
                arrayOf("system-background", "0", "50", "0")
            )
            "battery" -> listOf(
                arrayOf("top-app", "0", "75", "0"),
                arrayOf("foreground", "0", "60", "0"),
                arrayOf("background", "0", "30", "0"),
                arrayOf("system-background", "0", "35", "0")
            )
            else -> listOf(
                arrayOf("top-app", "0", "max", "1"),
                arrayOf("foreground", "0", "max", "0"),
                arrayOf("background", "0", "50", "0"),
                arrayOf("system-background", "0", "50", "0")
            )
        }
        for (r in rules) {
            val gDir = "$baseDir/${r[0]}"
            RootShell.writeFile("$gDir/cpu.uclamp.max", r[2])
            RootShell.writeFile("$gDir/cpu.uclamp.min", r[1])
            RootShell.writeFile("$gDir/cpu.uclamp.latency_sensitive", r[3])
        }
        prefs.savedUclampPreset = presetId
        return true
    }

    fun setMglruEnabled(enable: Boolean): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val ok = RootShell.writeFile("/sys/kernel/mm/lru_gen/enabled", if (enable) "y" else "n")
        return ok || RootShell.writeFile("/sys/kernel/mm/lru_gen/enabled", if (enable) "7" else "0")
    }

    fun setMglruMinTtlMs(ms: Int): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        return RootShell.writeFile("/sys/kernel/mm/lru_gen/min_ttl_ms", ms.coerceIn(0, 10000).toString())
    }

    fun setVmSysctl(name: String, value: Int): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        return RootShell.writeFile("/proc/sys/vm/$name", value.toString())
    }

    fun setTcpCongestion(prefs: PrefsStore, algo: String): Boolean {
        if (!DeviceCaps.canUseRootTuning() || algo.isBlank()) return false
        val ok = RootShell.writeFile("/proc/sys/net/ipv4/tcp_congestion_control", algo)
        if (ok) prefs.savedTcpCongestion = algo
        return ok
    }

    fun setStorageScheduler(scheduler: String): Boolean {
        if (!DeviceCaps.canUseRootTuning() || scheduler.isBlank()) return false
        val (rc, _) = RootShell.execWithExitCode(
            "for d in /sys/block/sd*/queue/scheduler /sys/block/mmcblk0/queue/scheduler /sys/block/nvme0n1/queue/scheduler; do [ -w \"\$d\" ] && echo '$scheduler' > \"\$d\" 2>/dev/null; done; true"
        )
        return rc == 0
    }

    fun setStorageReadAheadKb(prefs: PrefsStore, kb: Int): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val v = kb.coerceIn(16, 4096)
        val (rc, _) = RootShell.execWithExitCode(
            "for d in /sys/block/sd*/queue/read_ahead_kb /sys/block/mmcblk0/queue/read_ahead_kb /sys/block/nvme0n1/queue/read_ahead_kb; do [ -w \"\$d\" ] && echo '$v' > \"\$d\" 2>/dev/null; done; true"
        )
        if (rc == 0) prefs.savedReadAheadKb = v
        return rc == 0
    }

    fun setStorageIostats(enabled: Boolean): Boolean {
        if (!DeviceCaps.canUseRootTuning()) return false
        val v = if (enabled) "1" else "0"
        val (rc, _) = RootShell.execWithExitCode(
            "for d in /sys/block/sd*/queue/iostats /sys/block/mmcblk0/queue/iostats /sys/block/nvme0n1/queue/iostats; do [ -w \"\$d\" ] && echo '$v' > \"\$d\" 2>/dev/null; done; true"
        )
        return rc == 0
    }

    fun runFsTrim(): String {
        if (!DeviceCaps.canUseRootTuning()) return "Root required"
        val out = RootShell.exec("sm fstrim 2>&1 || fstrim -v /data 2>&1").trim()
        return out.ifBlank { "TRIM completed on storage" }
    }

    private fun parseTempC(raw: String): Float {
        val v = raw.trim().toFloatOrNull() ?: return 0f
        val c = when {
            kotlin.math.abs(v) > 1000f -> v / 1000f
            kotlin.math.abs(v) > 150f -> v / 10f
            else -> v
        }
        return if (c in -20f..145f) c else 0f
    }

    /** Works in ALL modes (Root, Shizuku, and Basic fallback for world-readable thermal zones). */
    fun readSystemAndThermals(): KernelSystemInfo {
        val totalMs = SystemClock.elapsedRealtime().coerceAtLeast(1L)
        val awakeMs = SystemClock.uptimeMillis().coerceIn(0L, totalMs)
        val sleepMs = (totalMs - awakeMs).coerceAtLeast(0L)
        val sleepPct = (sleepMs * 100f) / totalMs.toFloat()

        if (!RootShell.hasPrivilegedAccess()) {
            val verFull = try { File("/proc/version").readText().trim() } catch (_: Exception) { System.getProperty("os.version") ?: "Unknown" }
            val rel = verFull.substringAfter("Linux version ", verFull).substringBefore(" ")
            val zones = mutableListOf<ThermalZoneEntry>()
            try {
                val list = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: emptyArray()
                for (z in list.sortedBy { it.name.removePrefix("thermal_zone").toIntOrNull() ?: 999 }) {
                    val t = try { File(z, "type").readText().trim() } catch (_: Exception) { "" }
                    val raw = try { File(z, "temp").readText().trim() } catch (_: Exception) { "" }
                    if (t.isNotEmpty() && raw.isNotEmpty()) {
                        zones.add(ThermalZoneEntry(z.name, t, parseTempC(raw)))
                    }
                }
            } catch (_: Exception) {}
            return KernelSystemInfo(rel, verFull, "Unknown (Basic)", totalMs, awakeMs, sleepMs, sleepPct, zones)
        }

        val out = RootShell.exec("""
            echo '@@VER@@'
            uname -r 2>/dev/null
            cat /proc/version 2>/dev/null
            echo '@@SELINUX@@'
            getenforce 2>/dev/null || echo 'Unknown'
            echo '@@ZONES@@'
            for z in /sys/class/thermal/thermal_zone*; do
              [ -d "${'$'}z" ] || continue
              _t=""; _v=""
              read -r _t < "${'$'}z/type" 2>/dev/null
              read -r _v < "${'$'}z/temp" 2>/dev/null
              [ -n "${'$'}_t" ] && printf '%s|%s|%s\n' "${'$'}(basename "${'$'}z")" "${'$'}_t" "${'$'}_v"
            done
        """.trimIndent())

        var sec = ""
        var rel = ""
        var verFull = ""
        var selinux = "Unknown"
        val zones = mutableListOf<ThermalZoneEntry>()

        for (raw in out.lines()) {
            val line = raw.trim()
            if (line.startsWith("@@") && line.endsWith("@@")) { sec = line; continue }
            if (line.isEmpty()) continue
            when (sec) {
                "@@VER@@" -> if (rel.isEmpty()) rel = line else if (verFull.isEmpty()) verFull = line
                "@@SELINUX@@" -> selinux = line
                "@@ZONES@@" -> {
                    val p = line.split("|")
                    if (p.size >= 3) {
                        zones.add(ThermalZoneEntry(p[0], p[1], parseTempC(p[2])))
                    }
                }
            }
        }
        val sortedZones = zones.sortedBy { it.zoneName.removePrefix("thermal_zone").toIntOrNull() ?: 999 }
        return KernelSystemInfo(
            kernelRelease = rel.ifBlank { System.getProperty("os.version") ?: "Unknown" },
            kernelVersionFull = verFull.ifBlank { rel },
            selinuxMode = selinux,
            totalUptimeMs = totalMs,
            awakeMs = awakeMs,
            deepSleepMs = sleepMs,
            deepSleepPct = sleepPct,
            thermalZones = sortedZones
        )
    }

    fun readDmesgTail(filterMode: Int = 0): List<String> {
        if (!DeviceCaps.canUseRootTuning()) return listOf("Kernel ring buffer (dmesg) requires Root access.")
        val grepCmd = when (filterMode) {
            1 -> "dmesg 2>/dev/null | grep -iE 'err|fail|panic|warn|bug|oom' | tail -n 120"
            2 -> "dmesg 2>/dev/null | grep -iE 'therm|temp|throttl|tz|battery|chg' | tail -n 120"
            3 -> "dmesg 2>/dev/null | grep -iE 'gpu|mali|kgsl|ged|drm|pvr|sgpu' | tail -n 120"
            else -> "dmesg 2>/dev/null | tail -n 120"
        }
        val out = RootShell.exec(grepCmd).trim()
        return if (out.isBlank()) listOf("No matching kernel log lines found.") else out.lines()
    }
}
