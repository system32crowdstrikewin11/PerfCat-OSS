package com.perfcat.app.root

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PanicBootSummary(
    val bootReason: String = "Unknown",
    val lastBootReason: String = "",
    val mtkAedReason: String = "",
    val powerupReason: String = "",
    val looksLikeCrash: Boolean = false
)

data class PanicLogEntry(
    val id: String,
    val title: String,
    val sourceCategory: String, // "pstore" | "last_kmsg" | "dropbox" | "mtk_aee" | "live_dmesg"
    val path: String,
    val sizeBytes: Long,
    val modifiedEpochSec: Long,
    val isGzip: Boolean = false
)

data class ParsedPanicLog(
    val entry: PanicLogEntry,
    val lines: List<String>,
    val panicSignature: String,
    val fatalLineIndices: List<Int>,
    val callTraceIndices: List<Int>,
    val errorLineIndices: List<Int>,
    val truncated: Boolean
)

/**
 * Universal Android Last Kernel Panic & Crash Log Reader (Root):
 * - Reads boot/reset reason (ro.boot.bootreason, sys.boot.reason, /proc/cmdline, MTK /proc/aed/reboot-reason).
 * - Auto-discovers panic logs across:
 *   1. /sys/fs/pstore (dmesg-ramoops, console-ramoops, pmsg-ramoops)
 *   2. /proc/last_kmsg
 *   3. /data/system/dropbox (SYSTEM_LAST_KMSG, kernel_panic, SYSTEM_RESTART, watchdog — auto-gunzips .gz)
 *   4. MediaTek AEE dumps (/data/vendor/aee_exp/db.*, /data/aee_exp/db.*)
 *   5. Current-boot kernel fault scan (dmesg Panic/Oops/BUG/Call trace/Watchdog)
 * - Extracts the exact crash signature & surrounding stack trace for 1-tap copy or .txt export.
 */
object KernelPanicController {
    private const val LIVE_DMESG_VIRTUAL_PATH = "__LIVE_DMESG_FAULTS__"

    private val PANIC_RE = Regex(
        """(?i)(?:kernel panic|internal error:\s*oops|unable to handle kernel|kernel bug at|\bbug:\s|watchdog(?:\s+bark|\s+bite|\s+reset|\s+timeout)?|serror interrupt|hard lockup|soft lockup|hung_task|bad mode in|el1_sync|fatal exception|kasan:|ubsan:|rcu_sched self-detected|oom-killer|out of memory:|thermal shutdown|critical temp)"""
    )
    private val TRACE_RE = Regex(
        """(?i)(?:call trace:|backtrace:|pc is at |lr is at |sp : |x0 : |\[<[0-9a-f]+>\]|^\s*\[?\s*[0-9.]+\]?\s+[a-z0-9_]+\+0x[0-9a-f]+/0x[0-9a-f]+|dump_stack|show_stack|panic\+|die\+)"""
    )
    private val ERROR_RE = Regex(
        """(?i)(?:\berror\b|\bfail(?:ed|ure)?\b|\bfault\b|\bwarn(?:ing)?\b|\btimeout\b|\bcrash|\bcorrupt|\breset\b)"""
    )

    fun readBootSummary(): PanicBootSummary {
        if (!RootShell.hasPrivilegedAccess()) return PanicBootSummary()
        val cmd = """
            printf 'R1='; getprop ro.boot.bootreason 2>/dev/null
            printf '\nR2='; getprop sys.boot.reason 2>/dev/null
            printf '\nR3='; getprop sys.boot.reason.last 2>/dev/null
            printf '\nR4='; getprop persist.sys.boot.reason 2>/dev/null
            printf '\nCMD='; sed -nE 's/.*androidboot\.bootreason=([^ ]+).*/\1/p' /proc/cmdline 2>/dev/null | head -n 1
            printf '\nAED='; head -n 3 /proc/aed/reboot-reason 2>/dev/null | tr '\n' ' '
            printf '\nPWR='; head -n 1 /sys/bootinfo/powerup_reason 2>/dev/null
        """.trimIndent()
        val raw = RootShell.exec(cmd)
        val kv = HashMap<String, String>(8)
        for (line in raw.lines()) {
            val eq = line.indexOf('=')
            if (eq > 0) kv[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        val primary = kv["R1"].orEmpty()
            .ifBlank { kv["CMD"].orEmpty() }
            .ifBlank { kv["R2"].orEmpty() }
            .ifBlank { "Unknown" }
        val lastR = kv["R3"].orEmpty().ifBlank { kv["R4"].orEmpty() }
        val aed = kv["AED"].orEmpty()
        val pwr = kv["PWR"].orEmpty()
        val blob = "$primary $lastR $aed $pwr".lowercase()
        val crashy = listOf(
            "panic", "kernel_panic", "watchdog", "wdt", "rpm_err", "ocp", "thermal",
            "warm", "wdog", "hard_reset", "hw_reset", "tsens", "fatal", "crash", "abnorm"
        ).any { blob.contains(it) } && !blob.contains("reboot,userrequested")

        return PanicBootSummary(
            bootReason = primary,
            lastBootReason = lastR,
            mtkAedReason = aed,
            powerupReason = pwr,
            looksLikeCrash = crashy
        )
    }

    fun discoverPanicLogs(): List<PanicLogEntry> {
        if (!DeviceCaps.canUseRootTuning()) return emptyList()
        val d = '$'
        val cmd = """
            emit_file() {
              F="${d}1"; CAT="${d}2"
              [ -f "${d}F" ] && [ -r "${d}F" ] || return
              SZ=${d}(wc -c < "${d}F" 2>/dev/null || echo 0)
              [ "${d}{SZ:-0}" -gt 0 ] || return
              MT=${d}(stat -c '%Y' "${d}F" 2>/dev/null || echo 0)
              GZ=0
              case "${d}F" in *.gz) GZ=1 ;; esac
              printf '%s|%s|%s|%s|%s\n' "${d}CAT" "${d}F" "${d}SZ" "${d}MT" "${d}GZ"
            }

            if [ -d /sys/fs/pstore ]; then
              for F in /sys/fs/pstore/*; do
                [ -f "${d}F" ] && emit_file "${d}F" "pstore"
              done
            fi

            [ -r /proc/last_kmsg ] && emit_file /proc/last_kmsg "last_kmsg"

            if [ -d /data/system/dropbox ]; then
              ls -1t /data/system/dropbox 2>/dev/null | grep -iE 'LAST_KMSG|KERNEL_PANIC|SYSTEM_RESTART|WATCHDOG|PANIC|CRASH' | head -n 16 | while IFS= read -r NAME; do
                emit_file "/data/system/dropbox/${d}NAME" "dropbox"
              done
            fi

            for BASE in /data/vendor/aee_exp /data/aee_exp; do
              [ -d "${d}BASE" ] || continue
              ls -1dt "${d}BASE"/db.* 2>/dev/null | head -n 6 | while IFS= read -r D; do
                for SUB in SYS_LAST_KMSG SYS_KERNEL_LOG SYS_MINI_RDUMP ZZ_INTERNAL; do
                  [ -f "${d}D/${d}SUB" ] && emit_file "${d}D/${d}SUB" "mtk_aee"
                done
              done
            done
        """.trimIndent()

        val raw = RootShell.exec(cmd)
        val out = ArrayList<PanicLogEntry>(24)
        for (line in raw.lines()) {
            val p = line.trim().split('|')
            if (p.size < 5) continue
            val cat = p[0].trim()
            val path = p[1].trim()
            if (!path.startsWith("/")) continue
            val sz = p[2].trim().toLongOrNull() ?: 0L
            val mt = p[3].trim().toLongOrNull() ?: 0L
            val gz = p[4].trim() == "1"
            val title = when (cat) {
                "mtk_aee" -> {
                    val dir = path.substringBeforeLast('/').substringAfterLast('/')
                    val fn = path.substringAfterLast('/')
                    "$fn ($dir)"
                }
                else -> path.substringAfterLast('/')
            }
            out.add(
                PanicLogEntry(
                    id = path,
                    title = title,
                    sourceCategory = cat,
                    path = path,
                    sizeBytes = sz,
                    modifiedEpochSec = mt,
                    isGzip = gz
                )
            )
        }

        val priority = mapOf("pstore" to 0, "last_kmsg" to 1, "mtk_aee" to 2, "dropbox" to 3)
        out.sortWith(
            compareBy<PanicLogEntry> { priority[it.sourceCategory] ?: 9 }
                .thenByDescending { it.modifiedEpochSec }
        )

        out.add(
            PanicLogEntry(
                id = LIVE_DMESG_VIRTUAL_PATH,
                title = "Current Boot Kernel Faults (dmesg)",
                sourceCategory = "live_dmesg",
                path = LIVE_DMESG_VIRTUAL_PATH,
                sizeBytes = 0L,
                modifiedEpochSec = System.currentTimeMillis() / 1000L,
                isGzip = false
            )
        )
        return out
    }

    fun readAndParseLog(entry: PanicLogEntry, maxTailLines: Int = 1400): ParsedPanicLog {
        val rawText = if (entry.path == LIVE_DMESG_VIRTUAL_PATH) {
            RootShell.exec(
                "dmesg 2>/dev/null | grep -iE 'panic|oops|bug:|unable to handle|call trace|watchdog|serror|hung_task|lockup|oom-killer|fatal|segfault|rcu_sched' | tail -n $maxTailLines"
            )
        } else {
            val esc = entry.path.replace("'", "'\\''")
            if (entry.isGzip) {
                RootShell.exec(
                    "(gzip -dc '$esc' 2>/dev/null || zcat '$esc' 2>/dev/null) | tail -n $maxTailLines"
                )
            } else {
                RootShell.exec("tail -n $maxTailLines '$esc' 2>/dev/null")
            }
        }

        val lines = rawText.lines().filter { it.isNotEmpty() }
        val fatalIdx = ArrayList<Int>(32)
        val traceIdx = ArrayList<Int>(64)
        val errIdx = ArrayList<Int>(128)
        var signature = ""

        lines.forEachIndexed { idx, line ->
            val isFatal = PANIC_RE.containsMatchIn(line)
            val isTrace = TRACE_RE.containsMatchIn(line)
            if (isFatal) {
                fatalIdx.add(idx)
                if (signature.isEmpty()) signature = line.trim()
            }
            if (isTrace) {
                traceIdx.add(idx)
            }
            if (isFatal || ERROR_RE.containsMatchIn(line)) {
                errIdx.add(idx)
            }
        }

        if (signature.isEmpty()) {
            signature = when {
                entry.path == LIVE_DMESG_VIRTUAL_PATH && lines.isEmpty() ->
                    "No kernel panics, Oops, or BUGs detected in current boot dmesg."
                lines.isEmpty() -> "Log file is empty or unreadable."
                else -> "No explicit 'Kernel panic' line found in tail (inspect full log or Errors filter)."
            }
        }

        return ParsedPanicLog(
            entry = entry,
            lines = lines,
            panicSignature = signature,
            fatalLineIndices = fatalIdx,
            callTraceIndices = traceIdx,
            errorLineIndices = errIdx,
            truncated = lines.size >= maxTailLines
        )
    }

    /** Builds a compact crash report snippet (boot reason + signature + surrounding call trace) for clipboard copy. */
    fun buildCrashSnippet(summary: PanicBootSummary, parsed: ParsedPanicLog): String {
        val sb = StringBuilder()
        sb.appendLine("=== PerfCat Kernel Panic Summary ===")
        sb.appendLine("Source: ${parsed.entry.path}")
        sb.appendLine("Boot Reason: ${summary.bootReason}")
        if (summary.lastBootReason.isNotBlank()) sb.appendLine("Last Reason: ${summary.lastBootReason}")
        if (summary.mtkAedReason.isNotBlank()) sb.appendLine("MTK AED: ${summary.mtkAedReason}")
        sb.appendLine("Signature: ${parsed.panicSignature}")
        sb.appendLine("--- Context ---")
        val anchor = parsed.fatalLineIndices.firstOrNull()
        val slice = if (anchor != null) {
            val from = (anchor - 10).coerceAtLeast(0)
            val to = (anchor + 70).coerceAtMost(parsed.lines.size)
            parsed.lines.subList(from, to)
        } else {
            parsed.lines.takeLast(80)
        }
        for (l in slice) sb.appendLine(l)
        return sb.toString()
    }

    /** Exports the full uncompressed panic log to a shareable .txt file. */
    fun exportFullLogToFile(context: Context, entry: PanicLogEntry): File? {
        return try {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safe = entry.title.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
            val out = File(dir, "PerfCat_panic_${safe}_$stamp.txt")
            val content = if (entry.path == LIVE_DMESG_VIRTUAL_PATH) {
                RootShell.exec("dmesg 2>/dev/null")
            } else {
                val esc = entry.path.replace("'", "'\\''")
                if (entry.isGzip) {
                    RootShell.exec("gzip -dc '$esc' 2>/dev/null || zcat '$esc' 2>/dev/null")
                } else {
                    RootShell.exec("cat '$esc' 2>/dev/null")
                }
            }
            out.writeText(content)
            out
        } catch (_: Throwable) {
            null
        }
    }

    /** Removes stale pstore crash files after the user has reviewed/exported them. */
    fun clearPstore(): Pair<Boolean, String> {
        if (!DeviceCaps.canUseRootTuning()) return false to "Root required"
        val (rc, _) = RootShell.execWithExitCode("rm -f /sys/fs/pstore/* 2>/dev/null")
        return (rc == 0) to if (rc == 0) "Cleared /sys/fs/pstore entries" else "Could not clear pstore (or already empty)"
    }
}
