package com.perfcat.app.root

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import com.perfcat.app.PerfCatApp
import com.perfcat.app.data.PerfCatStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BugCaptureStatus {
    IDLE,
    CAPTURING,
    DONE,
    FAILED
}

data class BugRecordState(
    val capturing: Boolean = false,
    val status: BugCaptureStatus = BugCaptureStatus.IDLE,
    val progressPercent: Int = 0,
    val progressText: String = "",
    val statusDetail: String = "",
    val lastSavedPath: String = "",
    val lastShareFile: File? = null,
    val lastCompletedAtMs: Long = 0L
)

/**
 * Built-in API & FPS Misdetection Bug Recorder (works in Root, Shizuku & ADB modes):
 * - Reports monotonic progress percentage (0%..100%) and explicit completion status
 *   so users never send half/incomplete logs.
 * - Captures exact `FpsTracker` API detection decision traces, `dumpsys gpu`, `dumpsys gfxinfo`,
 *   live `/proc/<pid>/maps` & GPU/sync_file FDs (Root), and launcher logs.
 * - Captures a 5-second multi-tick SurfaceFlinger FPS trace (`--list`, candidate scores,
 *   `--latency` raw timestamps, `--timestats` buckets, `gfxinfo framestats`, and `Output Layer` crops).
 * - Writes atomically into `/sdcard/PerfCat/Logs/` with a verified COMPLETE (100%) footer.
 */
object BugRecorder {
    const val VERIFY_HEADER_MARKER = "Completion Marker : VERIFY_FOOTER_BELOW"
    const val COMPLETE_FOOTER_PREFIX = "PERFCAT BUG REPORT STATUS: COMPLETE (100%"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(BugRecordState())
    val state: StateFlow<BugRecordState> = _state.asStateFlow()

    fun isLogFileComplete(file: File): Boolean {
        return try {
            if (!file.exists() || !file.isFile || file.length() < 64L) return false
            val text = file.readText()
            if (text.contains(COMPLETE_FOOTER_PREFIX)) return true
            if (text.contains(VERIFY_HEADER_MARKER)) return false
            true // Legacy pre-7.5.13 log without completion marker
        } catch (_: Throwable) {
            false
        }
    }

    fun verifyLogBadge(file: File): String {
        return try {
            if (!file.exists() || !file.isFile || file.length() < 64L) return "INCOMPLETE"
            val text = file.readText()
            when {
                text.contains(COMPLETE_FOOTER_PREFIX) -> "COMPLETE (100%)"
                text.contains(VERIFY_HEADER_MARKER) -> "INCOMPLETE / HALF LOG"
                else -> "LEGACY LOG"
            }
        } catch (_: Throwable) {
            "UNREADABLE"
        }
    }

    private fun readDisplayHz(context: Context): Float {
        return try {
            val dm = context.getSystemService(DisplayManager::class.java)
            val d = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            (d?.mode?.refreshRate ?: d?.refreshRate ?: 120f).coerceIn(30f, 165f)
        } catch (_: Throwable) {
            120f
        }
    }

    fun captureAsync(
        context: Context,
        captureApi: Boolean,
        captureFps: Boolean,
        onProgress: ((Int, String) -> Unit)? = null,
        onComplete: ((Boolean, String, File?) -> Unit)? = null
    ) {
        if (_state.value.capturing) return
        val appCtx = context.applicationContext
        val wantApi = captureApi || !captureFps
        val wantFps = captureFps

        if (!RootShell.hasPrivilegedAccess()) {
            val err = "Bug Recorder requires Root, Shizuku, or ADB mode"
            _state.value = _state.value.copy(
                capturing = false,
                status = BugCaptureStatus.FAILED,
                progressPercent = 0,
                progressText = "FAILED",
                statusDetail = err
            )
            onComplete?.invoke(false, err, null)
            return
        }

        val totalSteps = 1 + (if (wantApi) 1 else 0) + (if (wantFps) 8 else 0) + 1
        var completedSteps = 0

        fun emitProgress(pct: Int, label: String, detail: String) {
            val clamped = pct.coerceIn(0, 100)
            _state.value = _state.value.copy(
                capturing = clamped < 100,
                status = if (clamped >= 100) BugCaptureStatus.DONE else BugCaptureStatus.CAPTURING,
                progressPercent = clamped,
                progressText = label,
                statusDetail = detail
            )
            onProgress?.invoke(clamped, label)
        }

        fun stepPct(): Int = ((completedSteps * 95) / totalSteps).coerceIn(5, 95)

        emitProgress(0, "INIT", "Starting bug capture (0%)...")

        scope.launch {
            try {
                emitProgress(5, "ENV", "Collecting device, window & focus info...")
                val prefs = PerfCatApp.instance.prefs
                val repo = PerfCatApp.instance.repository
                val mode = RootShell.activeMode()
                val live = repo.telemetry.value
                val hz = readDisplayHz(appCtx)
                val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val pkg = FpsTracker.resolveForegroundPackageNow()
                    .ifBlank { live.foregroundPackage }
                    .ifBlank { "unknown.app" }
                val escPkg = pkg.replace("'", "'\\''")
                val safePkg = pkg.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val modeTag = when {
                    wantApi && wantFps -> "api_fps"
                    wantApi -> "api"
                    else -> "fps"
                }

                val sb = StringBuilder(16384)
                sb.appendLine("====================================================")
                sb.appendLine(" PERFCAT MISDETECTION BUG REPORT")
                sb.appendLine("====================================================")
                sb.appendLine("Timestamp         : $nowStr")
                sb.appendLine("Capture Scope     : ${modeTag.uppercase(Locale.US)} ($totalSteps stages)")
                sb.appendLine(VERIFY_HEADER_MARKER)
                sb.appendLine("Privilege Mode    : $mode (uid=${RootShell.exec("id -u 2>/dev/null").trim()})")
                sb.appendLine("Android           : ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                sb.appendLine("Device            : ${Build.MODEL} (${DeviceCaps.deviceCodename}) | SoC: ${live.socName}")
                sb.appendLine("Display Hz        : ${String.format(Locale.US, "%.1f", hz)} Hz | ForceTimeStats=${prefs.forceFpsTimeStats} | Precision=${prefs.precisionMonitor}")
                sb.appendLine("Foreground Pkg    : $pkg")
                sb.appendLine("Live Telemetry    : FPS=${String.format(Locale.US, "%.1f", live.fps)} | 0.1%=${String.format(Locale.US, "%.1f", live.fpsPointOneLow)} | API=${live.graphicsApi} | Res=${live.renderResolution} | GPU=${live.gpuFreqMhz}MHz/${live.gpuLoadPercent}%")
                sb.appendLine("FpsTracker        : ${FpsTracker.getDebugStateSummary()}")
                sb.appendLine()
                sb.appendLine("=== WINDOW FOCUS & TOP RESUMED ===")
                sb.appendLine(RootShell.exec("dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4").ifBlank { "(none)" })
                sb.appendLine(RootShell.exec("dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity' | head -n 4").ifBlank { "(none)" })
                completedSteps++

                if (wantApi) {
                    emitProgress(stepPct(), "API", "Probing Graphics API (dumpsys gpu, maps, FDs)...")
                    sb.appendLine()
                    sb.appendLine("====================================================")
                    sb.appendLine(" GRAPHICS API MISDETECTION DIAGNOSTIC")
                    sb.appendLine("====================================================")
                    sb.appendLine(FpsTracker.diagnoseGraphicsApi(pkg))
                    completedSteps++
                }

                if (wantFps) {
                    emitProgress(stepPct(), "LAYERS", "Scanning SurfaceFlinger layers...")
                    sb.appendLine()
                    sb.appendLine("====================================================")
                    sb.appendLine(" FPS / SURFACEFLINGER MISDETECTION DIAGNOSTIC (5 TICKS)")
                    sb.appendLine("====================================================")
                    sb.appendLine(FpsTracker.diagnoseFpsLayers(pkg))
                    val topLayers = FpsTracker.getRankedCandidateLayers(pkg).take(2)
                    completedSteps++

                    for (tick in 1..5) {
                        val pLbl = "FPS $tick/5"
                        emitProgress(stepPct(), pLbl, "Capturing SurfaceFlinger tick $tick of 5...")
                        val tLive = repo.telemetry.value
                        sb.appendLine()
                        sb.appendLine("--- TICK $tick/5 (${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())}) ---")
                        sb.appendLine("Live: FPS=${String.format(Locale.US, "%.2f", tLive.fps)} | MaxFT=${String.format(Locale.US, "%.2f", tLive.maxFrameTimeMs)}ms | API=${tLive.graphicsApi} | Res=${tLive.renderResolution}")
                        sb.appendLine("Tracker: ${FpsTracker.getDebugStateSummary()}")
                        for (layer in topLayers) {
                            val escLayer = layer.replace("'", "'\\''")
                            val latRaw = RootShell.execFps(
                                "dumpsys SurfaceFlinger --latency '$escLayer' 2>/dev/null | awk 'NR==1{print; next} {buf[NR%20]=\$0; cnt=NR} END{s=cnt-19; if(s<2)s=2; for(i=s;i<=cnt;i++) print buf[i%20]}'"
                            )
                            sb.appendLine("[--latency $layer]")
                            sb.appendLine(latRaw.ifBlank { "(empty)" })
                        }
                        val tsRaw = RootShell.execFps(
                            "dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | awk -v p='$escPkg' '/layerName =/{keep=index(\$0,p)>0} keep && /layerName =|totalFrames =|averageFPS =/{print}' | head -n 30"
                        )
                        sb.appendLine("[--timestats filtered]")
                        sb.appendLine(tsRaw.ifBlank { "(no matching timestats entries)" })
                        completedSteps++
                        if (tick < 5) delay(1000L)
                    }

                    emitProgress(stepPct(), "GFX", "Collecting gfxinfo framestats...")
                    sb.appendLine()
                    sb.appendLine("=== DUMPSYS GFXINFO FRAMESTATS (TAIL 15) ===")
                    val gfxFs = RootShell.exec(
                        "dumpsys gfxinfo '$escPkg' framestats 2>/dev/null | awk '/---PROFILEDATA---/{f=!f;next} f' | awk 'NR==1{print; next} {b[NR%15]=\$0; c=NR} END{s=c-14; if(s<2)s=2; for(i=s;i<=c;i++) print b[i%15]}'"
                    )
                    sb.appendLine(gfxFs.ifBlank { "(none)" })
                    completedSteps++

                    emitProgress(stepPct(), "SF OUT", "Collecting SurfaceFlinger output layers...")
                    sb.appendLine()
                    sb.appendLine("=== SURFACEFLINGER OUTPUT LAYERS & BUFFERS ===")
                    val sfOut = RootShell.exec(
                        "dumpsys SurfaceFlinger 2>/dev/null | grep -F -A 8 '$escPkg' | grep -iE 'Output Layer|activeBuffer|sourceCrop|SurfaceView|BLAST' | head -n 48"
                    )
                    sb.appendLine(sfOut.ifBlank { "(none)" })
                    completedSteps++
                }

                emitProgress(98, "SAVING", "Writing & verifying complete log file...")
                completedSteps = totalSteps
                sb.appendLine()
                sb.appendLine("====================================================")
                sb.appendLine(" $COMPLETE_FOOTER_PREFIX | $totalSteps/$totalSteps STEPS)")
                sb.appendLine(" LOG VERIFIED - SAFE TO SEND")
                sb.appendLine("====================================================")

                val fileName = "perfcat_bug_${modeTag}_${safePkg}_${stamp}.txt"
                val outcome = PerfCatStorage.saveText(
                    context = appCtx,
                    subdir = PerfCatStorage.SUB_LOGS,
                    fileName = fileName,
                    content = sb.toString(),
                    mimeType = "text/plain"
                )
                if (!isLogFileComplete(outcome.shareFile)) {
                    throw IllegalStateException("Saved log failed completeness verification")
                }

                _state.value = BugRecordState(
                    capturing = false,
                    status = BugCaptureStatus.DONE,
                    progressPercent = 100,
                    progressText = "DONE",
                    statusDetail = "Logging DONE (100%) — verified complete",
                    lastSavedPath = outcome.publicPath,
                    lastShareFile = outcome.shareFile,
                    lastCompletedAtMs = System.currentTimeMillis()
                )
                onProgress?.invoke(100, "DONE")
                onComplete?.invoke(true, "Logging DONE (100%): ${outcome.publicPath}", outcome.shareFile)
            } catch (e: Throwable) {
                val msg = "Bug capture failed at ${_state.value.progressPercent}%: ${e.message ?: e.javaClass.simpleName}"
                _state.value = _state.value.copy(
                    capturing = false,
                    status = BugCaptureStatus.FAILED,
                    progressText = "FAILED",
                    statusDetail = msg
                )
                onComplete?.invoke(false, msg, null)
            }
        }
    }
}
