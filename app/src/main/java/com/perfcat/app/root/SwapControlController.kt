package com.perfcat.app.root

data class ActiveSwapRow(
    val path: String,
    val type: String,
    val sizeMb: Long,
    val usedMb: Long,
    val priority: Int
)

data class ZramDetailedStats(
    val algorithm: String = "lz4",
    val availableAlgos: List<String> = emptyList(),
    val diskSizeMb: Long = 0L,
    val origDataMb: Long = 0L,
    val comprDataMb: Long = 0L,
    val memUsedTotalMb: Long = 0L,
    val memLimitMb: Long = 0L,
    val compressionRatioPct: Float = 0f,
    val writebackDev: String = "none",
    val bdWrittenBackMb: Long = 0L,
    val bdTotalReadMb: Long = 0L,
    val bdTotalWritebackMb: Long = 0L,
    val inUse: Boolean = false
)

data class SwapControlSnapshot(
    val zram: ZramDetailedStats = ZramDetailedStats(),
    val swapfileExists: Boolean = false,
    val swapfileActive: Boolean = false,
    val swapfileSizeMb: Long = 0L,
    val swapfileUsedMb: Long = 0L,
    val swappiness: Int = 60,
    val extraFreeKbytes: String = "",
    val watermarkScaleFactor: Int = 10,
    val activeSwaps: List<ActiveSwapRow> = emptyList(),
    val swapReadGb: Float = 0f,
    val swapWrittenGb: Float = 0f,
    val memInfoEntries: List<Pair<String, String>> = emptyList()
)

/**
 * Complete SWAP / ZRAM / VM / Memory Info Backend (matches 59976.png, 59977.png, 59978.png):
 * - Parses `/proc/swaps`, `/sys/block/zram0/mm_stat`, `bd_stat`, `backing_dev`, `comp_algorithm`, `disksize`
 * - Parses `/proc/vmstat` (`pswpin`, `pswpout`) for lifetime SWAP IO in GB
 * - Manages `/data/swapfile` creation/activation/removal and VM parameters (`swappiness`, `extra_free_kbytes`, `watermark_scale_factor`)
 * - Parses full `/proc/meminfo` key-value table
 */
object SwapControlController {
    private const val SWAPFILE_PATH = "/data/swapfile"

    fun readSnapshot(): SwapControlSnapshot {
        if (!DeviceCaps.canUseRootTuning()) return SwapControlSnapshot()
        val raw = RootShell.exec(
            """
            printf '@@SWAPS@@\n'; cat /proc/swaps 2>/dev/null
            printf '\n@@ZRAM@@\n'
            printf 'DISK='; cat /sys/block/zram0/disksize 2>/dev/null
            printf '\nALGO='; cat /sys/block/zram0/comp_algorithm 2>/dev/null
            printf '\nMM='; cat /sys/block/zram0/mm_stat 2>/dev/null
            printf '\nBD='; cat /sys/block/zram0/bd_stat 2>/dev/null
            printf '\nBDEV='; cat /sys/block/zram0/backing_dev 2>/dev/null
            printf '\n@@VM@@\n'
            printf 'SWP='; cat /proc/sys/vm/swappiness 2>/dev/null
            printf '\nEFK='; cat /proc/sys/vm/extra_free_kbytes 2>/dev/null
            printf '\nWSF='; cat /proc/sys/vm/watermark_scale_factor 2>/dev/null
            printf '\nSF_SZ='; [ -f '$SWAPFILE_PATH' ] && wc -c < '$SWAPFILE_PATH' 2>/dev/null || echo 0
            printf '\n@@VMSTAT@@\n'; grep -E '^(pswpin|pswpout) ' /proc/vmstat 2>/dev/null
            printf '\n@@MEMINFO@@\n'; cat /proc/meminfo 2>/dev/null
            """.trimIndent()
        )
        if (raw.isBlank()) return SwapControlSnapshot()

        var sec = ""
        val activeSwaps = ArrayList<ActiveSwapRow>(4)
        var zDiskBytes = 0L
        var zAlgoRaw = ""
        var zMmRaw = ""
        var zBdRaw = ""
        var zBdev = "none"
        var swappiness = 60
        var extraFree = ""
        var watermark = 10
        var swapfileBytes = 0L
        var pswpin = 0L
        var pswpout = 0L
        val memInfo = ArrayList<Pair<String, String>>(48)
        val ws = Regex("\\s+")
        val bracketRe = Regex("\\[([^\\]]+)\\]")

        for (line in raw.lines()) {
            val t = line.trim()
            if (t.startsWith("@@") && t.endsWith("@@")) {
                sec = t
                continue
            }
            if (t.isEmpty()) continue
            when (sec) {
                "@@SWAPS@@" -> {
                    if (t.startsWith("Filename")) continue
                    val p = t.split(ws)
                    if (p.size >= 5) {
                        val szKb = p[2].toLongOrNull() ?: 0L
                        val usedKb = p[3].toLongOrNull() ?: 0L
                        val prio = p[4].toIntOrNull() ?: -1
                        activeSwaps.add(ActiveSwapRow(p[0], p[1], szKb / 1024L, usedKb / 1024L, prio))
                    }
                }
                "@@ZRAM@@" -> when {
                    t.startsWith("DISK=") -> zDiskBytes = t.removePrefix("DISK=").trim().toLongOrNull() ?: 0L
                    t.startsWith("ALGO=") -> zAlgoRaw = t.removePrefix("ALGO=").trim()
                    t.startsWith("MM=") -> zMmRaw = t.removePrefix("MM=").trim()
                    t.startsWith("BD=") -> zBdRaw = t.removePrefix("BD=").trim()
                    t.startsWith("BDEV=") -> zBdev = t.removePrefix("BDEV=").trim().ifBlank { "none" }
                }
                "@@VM@@" -> when {
                    t.startsWith("SWP=") -> swappiness = t.removePrefix("SWP=").trim().toIntOrNull() ?: 60
                    t.startsWith("EFK=") -> extraFree = t.removePrefix("EFK=").trim()
                    t.startsWith("WSF=") -> watermark = t.removePrefix("WSF=").trim().toIntOrNull() ?: 10
                    t.startsWith("SF_SZ=") -> swapfileBytes = t.removePrefix("SF_SZ=").trim().toLongOrNull() ?: 0L
                }
                "@@VMSTAT@@" -> {
                    val p = t.split(ws)
                    if (p.size >= 2) {
                        if (p[0] == "pswpin") pswpin = p[1].toLongOrNull() ?: 0L
                        else if (p[0] == "pswpout") pswpout = p[1].toLongOrNull() ?: 0L
                    }
                }
                "@@MEMINFO@@" -> {
                    val colon = t.indexOf(':')
                    if (colon > 0) {
                        val k = t.substring(0, colon + 1)
                        val v = t.substring(colon + 1).trim()
                        memInfo.add(k to v)
                    }
                }
            }
        }

        val activeAlgo = bracketRe.find(zAlgoRaw)?.groupValues?.getOrNull(1) ?: "lz4"
        val availAlgos = zAlgoRaw.replace("[", "").replace("]", "").split(ws).filter { it.isNotBlank() }

        // mm_stat fields: orig_data_size compr_data_size mem_used_total mem_limit mem_used_max same_pages pages_compacted
        val mm = zMmRaw.split(ws).mapNotNull { it.toLongOrNull() }
        val origBytes = mm.getOrNull(0) ?: 0L
        val comprBytes = mm.getOrNull(1) ?: 0L
        val memUsedBytes = mm.getOrNull(2) ?: 0L
        val memLimitBytes = mm.getOrNull(3) ?: 0L
        val ratio = if (origBytes > 0L) ((comprBytes.toDouble() / origBytes.toDouble()) * 100.0).toFloat() else 0f

        // bd_stat fields (4KB pages): bd_count bd_reads bd_writes
        val bd = zBdRaw.split(ws).mapNotNull { it.toLongOrNull() }
        val bdCountMb = ((bd.getOrNull(0) ?: 0L) * 4L) / 1024L
        val bdReadsMb = ((bd.getOrNull(1) ?: 0L) * 4L) / 1024L
        val bdWritesMb = ((bd.getOrNull(2) ?: 0L) * 4L) / 1024L

        val zramSwap = activeSwaps.firstOrNull { it.path.contains("zram") }
        val fileSwap = activeSwaps.firstOrNull { it.path == SWAPFILE_PATH || it.type == "file" }

        // Page size on Android ARM64 is 4KB (or 16KB on 16KB kernels; Os.sysconf handles both)
        val pageSizeBytes = try {
            android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE).coerceAtLeast(4096L)
        } catch (_: Throwable) {
            4096L
        }
        val gbDiv = 1024.0 * 1024.0 * 1024.0
        val readGb = ((pswpin.toDouble() * pageSizeBytes) / gbDiv).toFloat()
        val writeGb = ((pswpout.toDouble() * pageSizeBytes) / gbDiv).toFloat()

        return SwapControlSnapshot(
            zram = ZramDetailedStats(
                algorithm = activeAlgo,
                availableAlgos = availAlgos,
                diskSizeMb = zDiskBytes / (1024L * 1024L),
                origDataMb = origBytes / (1024L * 1024L),
                comprDataMb = comprBytes / (1024L * 1024L),
                memUsedTotalMb = memUsedBytes / (1024L * 1024L),
                memLimitMb = memLimitBytes / (1024L * 1024L),
                compressionRatioPct = ratio,
                writebackDev = zBdev,
                bdWrittenBackMb = bdCountMb,
                bdTotalReadMb = bdReadsMb,
                bdTotalWritebackMb = bdWritesMb,
                inUse = zramSwap != null
            ),
            swapfileExists = swapfileBytes > 0L,
            swapfileActive = fileSwap != null,
            swapfileSizeMb = if (fileSwap != null) fileSwap.sizeMb else swapfileBytes / (1024L * 1024L),
            swapfileUsedMb = fileSwap?.usedMb ?: 0L,
            swappiness = swappiness,
            extraFreeKbytes = extraFree,
            watermarkScaleFactor = watermark,
            activeSwaps = activeSwaps,
            swapReadGb = readGb,
            swapWrittenGb = writeGb,
            memInfoEntries = memInfo
        )
    }

    fun applyVmParams(swappiness: Int, extraFreeKbytes: Int?, watermarkScaleFactor: Int): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val ok1 = RootShell.writeFile("/proc/sys/vm/swappiness", swappiness.coerceIn(0, 200).toString())
        if (extraFreeKbytes != null && extraFreeKbytes >= 0) {
            RootShell.writeFile("/proc/sys/vm/extra_free_kbytes", extraFreeKbytes.toString())
        }
        RootShell.writeFile("/proc/sys/vm/watermark_scale_factor", watermarkScaleFactor.coerceIn(1, 1000).toString())
        return ok1 to if (ok1) "Applied VM parameters" else "Failed writing VM sysctls"
    }

    fun createAndEnableSwapfile(sizeMb: Long): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val clamped = sizeMb.coerceIn(256L, 8192L)
        val (rc, out) = RootShell.execWithExitCode(
            """
            swapoff '$SWAPFILE_PATH' 2>/dev/null
            rm -f '$SWAPFILE_PATH' 2>/dev/null
            (fallocate -l ${clamped}M '$SWAPFILE_PATH' 2>/dev/null || dd if=/dev/zero of='$SWAPFILE_PATH' bs=1048576 count=$clamped 2>/dev/null) &&
            chmod 0600 '$SWAPFILE_PATH' &&
            mkswap '$SWAPFILE_PATH' >/dev/null 2>&1 &&
            swapon -p 10 '$SWAPFILE_PATH'
            """.trimIndent()
        )
        return (rc == 0) to if (rc == 0) "Swapfile (${clamped}MB) created & active" else "Swapfile failed: ${out.take(80)}"
    }

    fun disableAndDeleteSwapfile(): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        RootShell.exec("swapoff '$SWAPFILE_PATH' 2>/dev/null; rm -f '$SWAPFILE_PATH' 2>/dev/null")
        return true to "Swapfile disabled & removed"
    }
}
