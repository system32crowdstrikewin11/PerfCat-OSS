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

data class BugRecordState(
    val capturing: Boolean = false,
    val progressText: String = "",
    val lastSavedPath: String = "",
    val lastShareFile: File? = null
)

/**
 * Built-in API & FPS Misdetection Bug Recorder (works in Root, Shizuku & ADB modes):
 * - Captures exact `FpsTracker` API detection decision traces, `dumpsys gpu`, `dumpsys gfxinfo`,
 *   live `/proc/<pid>/maps` & GPU/sync_file FDs (Root), and launcher logs.
 * - Captures a 5-second multi-tick SurfaceFlinger FPS trace (`--list`, candidate scores,
 *   `--latency` raw timestamps, `--timestats` buckets, `gfxinfo framestats`, and `Output Layer` crops).
 * - Saves directly into `/sdcard/PerfCat/Logs/` for one-tap sharing on GitHub / Discord.
 */
object BugRecorder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(BugRecordState())
    val state: StateFlow<BugRecordState> = _state.asStateFlow()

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
        onProgress: ((String) -> Unit)? = null,
        onComplete: ((Boolean, String, File?) -> Unit)? = null
    ) {
        if (_state.value.capturing) return
        val appCtx = context.applicationContext
        val wantApi = captureApi || !captureFps
        val wantFps = captureFps

        if (!RootShell.hasPrivilegedAccess()) {
            onComplete?.invoke(false, "Bug Recorder requires Root, Shizuku, or ADB mode", null)
            return
        }

        val initTag = when {
            wantApi && wantFps -> "API+FPS"
            wantApi -> "API..."
            else -> "FPS..."
        }
        _state.value = _state.value.copy(capturing = true, progressText = initTag)
        onProgress?.invoke(initTag)

        scope.launch {
            try {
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
                sb.appendLine("Timestamp      : $nowStr")
                sb.appendLine("Capture Scope  : ${modeTag.uppercase(Locale.US)}")
                sb.appendLine("Privilege Mode : $mode (uid=${RootShell.exec("id -u 2>/dev/null").trim()})")
                sb.appendLine("Android        : ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                sb.appendLine("Device         : ${Build.MODEL} (${DeviceCaps.deviceCodename}) | SoC: ${live.socName}")
                sb.appendLine("Display Hz     : ${String.format(Locale.US, "%.1f", hz)} Hz | ForceTimeStats=${prefs.forceFpsTimeStats} | Precision=${prefs.precisionMonitor}")
                sb.appendLine("Foreground Pkg : $pkg")
                sb.appendLine("Live Telemetry : FPS=${String.format(Locale.US, "%.1f", live.fps)} | 0.1%=${String.format(Locale.US, "%.1f", live.fpsPointOneLow)} | API=${live.graphicsApi} | Res=${live.renderResolution} | GPU=${live.gpuFreqMhz}MHz/${live.gpuLoadPercent}%")
                sb.appendLine("FpsTracker     : ${FpsTracker.getDebugStateSummary()}")
                sb.appendLine()
                sb.appendLine("=== WINDOW FOCUS & TOP RESUMED ===")
                sb.appendLine(RootShell.exec("dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4").ifBlank { "(none)" })
                sb.appendLine(RootShell.exec("dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity' | head -n 4").ifBlank { "(none)" })

                if (wantApi) {
                    _state.value = _state.value.copy(progressText = "API...")
                    onProgress?.invoke("API...")
                    sb.appendLine()
                    sb.appendLine("====================================================")
                    sb.appendLine(" GRAPHICS API MISDETECTION DIAGNOSTIC")
                    sb.appendLine("====================================================")
                    sb.appendLine(FpsTracker.diagnoseGraphicsApi(pkg))
                }

                if (wantFps) {
                    sb.appendLine()
                    sb.appendLine("====================================================")
                    sb.appendLine(" FPS / SURFACEFLINGER MISDETECTION DIAGNOSTIC (5 TICKS)")
                    sb.appendLine("====================================================")
                    sb.appendLine(FpsTracker.diagnoseFpsLayers(pkg))

                    val topLayers = FpsTracker.getRankedCandidateLayers(pkg).take(2)
                    for (tick in 1..5) {
                        val pLbl = "FPS $tick/5"
                        _state.value = _state.value.copy(progressText = pLbl)
                        onProgress?.invoke(pLbl)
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
                        if (tick < 5) delay(1000L)
                    }

                    sb.appendLine()
                    sb.appendLine("=== DUMPSYS GFXINFO FRAMESTATS (TAIL 15) ===")
                    val gfxFs = RootShell.exec(
                        "dumpsys gfxinfo '$escPkg' framestats 2>/dev/null | awk '/---PROFILEDATA---/{f=!f;next} f' | awk 'NR==1{print; next} {b[NR%15]=\$0; c=NR} END{s=c-14; if(s<2)s=2; for(i=s;i<=c;i++) print b[i%15]}'"
                    )
                    sb.appendLine(gfxFs.ifBlank { "(none)" })

                    sb.appendLine()
                    sb.appendLine("=== SURFACEFLINGER OUTPUT LAYERS & BUFFERS ===")
                    val sfOut = RootShell.exec(
                        "dumpsys SurfaceFlinger 2>/dev/null | grep -F -A 8 '$escPkg' | grep -iE 'Output Layer|activeBuffer|sourceCrop|SurfaceView|BLAST' | head -n 48"
                    )
                    sb.appendLine(sfOut.ifBlank { "(none)" })
                }

                val fileName = "perfcat_bug_${modeTag}_${safePkg}_${stamp}.txt"
                val outcome = PerfCatStorage.saveText(
                    context = appCtx,
                    subdir = PerfCatStorage.SUB_LOGS,
                    fileName = fileName,
                    content = sb.toString(),
                    mimeType = "text/plain"
                )
                _state.value = BugRecordState(
                    capturing = false,
                    progressText = "",
                    lastSavedPath = outcome.publicPath,
                    lastShareFile = outcome.shareFile
                )
                onComplete?.invoke(true, "Saved bug log: ${outcome.publicPath}", outcome.shareFile)
            } catch (e: Throwable) {
                val msg = "Bug capture failed: ${e.message ?: e.javaClass.simpleName}"
                _state.value = _state.value.copy(capturing = false, progressText = "")
                onComplete?.invoke(false, msg, null)
            }
        }
    }
}
