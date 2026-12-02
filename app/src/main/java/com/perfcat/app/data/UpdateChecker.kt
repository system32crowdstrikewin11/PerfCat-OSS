package com.perfcat.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.perfcat.app.PerfCatApp
import com.perfcat.app.adb.PerfCatAdbPorts
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val currentVersion: String,
    val latestTag: String,
    val latestVersion: String,
    val releaseName: String,
    val releaseNotes: String,
    val releasePageUrl: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val matchedAbi: String,
    val updateAvailable: Boolean
)

/**
 * In-App GitHub Release Update Checker & Self-Installer:
 * - Queries `system32crowdstrikewin11/PerfCat-releases` latest release via GitHub REST API.
 * - Matches the device's primary ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`) to download ONLY the
 *   compact per-ABI release APK directly to cache with live progress reporting.
 * - Hands off to Android's native Package Installer via `FileProvider`.
 */
object UpdateChecker {
    private const val LATEST_API_URL = "https://api.github.com/repos/system32crowdstrikewin11/PerfCat-releases/releases/latest"
    private const val RELEASES_PAGE_URL = "https://github.com/system32crowdstrikewin11/PerfCat-releases/releases/latest"
    private const val UA = "PerfCat-Android-Updater"
    private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

    fun currentVersionName(context: Context): String {
        return try {
            val pm = context.packageManager
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            pi.versionName?.trim().orEmpty().ifBlank { "7.4.0" }
        } catch (_: Throwable) {
            "7.4.0"
        }
    }

    fun devicePrimaryAbi(): String {
        val abis = Build.SUPPORTED_ABIS.map { it.lowercase() }
        return when {
            abis.any { it.contains("arm64") } -> "arm64-v8a"
            abis.any { it.contains("armeabi-v7a") } -> "armeabi-v7a"
            abis.any { it.contains("x86_64") } -> "x86_64"
            else -> abis.firstOrNull() ?: "arm64-v8a"
        }
    }

    fun compareSemver(a: String, b: String): Int {
        fun parts(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V")
                .substringBefore("-").substringBefore("+")
                .split('.')
                .map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun shouldAutoCheck(prefs: PrefsStore): Boolean {
        if (!prefs.autoCheckUpdates) return false
        val now = System.currentTimeMillis()
        return (now - prefs.lastUpdateCheckMs) >= AUTO_CHECK_INTERVAL_MS
    }

    /** Returns Pair(AppUpdateInfo?, errorMessage?). Safe to run on Dispatchers.IO. */
    fun checkLatest(context: Context, respectSkipped: Boolean = false): Pair<AppUpdateInfo?, String?> {
        val appCtx = context.applicationContext
        val prefs = PerfCatApp.instance.prefs
        val netCheck = PerfCatAdbPorts.checkNetworkSocketAccess(appCtx)
        if (!netCheck.allowed) {
            return null to netCheck.reason
        }

        val curVer = currentVersionName(appCtx)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(LATEST_API_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return null to "GitHub API returned HTTP $code"
            }
            val bodyStr = conn.inputStream.bufferedReader().use { it.readText() }
            val obj = JSONObject(bodyStr)
            val tag = obj.optString("tag_name", "").trim()
            val latestVer = tag.removePrefix("v").removePrefix("V").trim()
            if (latestVer.isBlank()) return null to "Release tag missing"

            prefs.lastUpdateCheckMs = System.currentTimeMillis()
            val isNewer = compareSemver(latestVer, curVer) > 0
            if (respectSkipped && (!isNewer || prefs.skippedUpdateTag == tag)) {
                return null to null
            }

            val abi = devicePrimaryAbi()
            val assets = obj.optJSONArray("assets")
            var bestName = ""
            var bestUrl = ""
            var bestSize = 0L
            var bestScore = -1

            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    val url = a.optString("browser_download_url", "")
                    val sz = a.optLong("size", 0L)
                    if (!name.endsWith(".apk", ignoreCase = true) || url.isBlank()) continue
                    val low = name.lowercase()
                    var score = 1
                    if (low.contains(abi)) score += 100
                    if (low.contains("release") && !low.contains("unsigned")) score += 30
                    else if (low.contains("release")) score += 20
                    else if (low.contains("debug")) score += 5
                    if (score > bestScore) {
                        bestScore = score
                        bestName = name
                        bestUrl = url
                        bestSize = sz
                    }
                }
            }

            val info = AppUpdateInfo(
                currentVersion = curVer,
                latestTag = tag,
                latestVersion = latestVer,
                releaseName = obj.optString("name", tag).ifBlank { tag },
                releaseNotes = obj.optString("body", "").trim(),
                releasePageUrl = obj.optString("html_url", RELEASES_PAGE_URL).ifBlank { RELEASES_PAGE_URL },
                apkName = bestName,
                apkDownloadUrl = bestUrl,
                apkSizeBytes = bestSize,
                matchedAbi = abi,
                updateAvailable = isNewer
            )
            info to null
        } catch (e: Throwable) {
            null to (e.message ?: "Network error while checking updates")
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    /** Downloads the release APK into cache with live progress callback. Run on Dispatchers.IO. */
    fun downloadApk(
        context: Context,
        info: AppUpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Pair<File?, String?> {
        if (info.apkDownloadUrl.isBlank()) {
            return null to "No matching APK asset found for ${info.matchedAbi}"
        }
        val appCtx = context.applicationContext
        val dir = File(appCtx.externalCacheDir ?: appCtx.cacheDir, "updates").apply { mkdirs() }
        // Clean older cached APKs
        try { dir.listFiles()?.forEach { if (it.extension == "apk") it.delete() } } catch (_: Throwable) {}

        val safeName = info.apkName.ifBlank { "PerfCat-${info.latestVersion}-${info.matchedAbi}.apk" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outFile = File(dir, safeName)

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(info.apkDownloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/octet-stream,*/*")
            }
            if (conn.responseCode !in 200..299) {
                return null to "Download failed (HTTP ${conn.responseCode})"
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: info.apkSizeBytes
            var downloaded = 0L
            var lastEmitMs = 0L
            conn.inputStream.use { inp ->
                FileOutputStream(outFile).use { out ->
                    val buf = ByteArray(16_384)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 120L || downloaded == total) {
                            lastEmitMs = now
                            onProgress(downloaded, total)
                        }
                    }
                    out.flush()
                }
            }
            onProgress(downloaded, if (total > 0L) total else downloaded)
            if (!outFile.exists() || outFile.length() < 64_000L) {
                return null to "Downloaded APK appears incomplete"
            }
            outFile to null
        } catch (e: Throwable) {
            try { outFile.delete() } catch (_: Throwable) {}
            null to (e.message ?: "APK download failed")
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    /** Launches Android's system package installer for the downloaded APK. */
    fun launchApkInstaller(context: Context, apkFile: File): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            try {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(permIntent)
            } catch (_: Throwable) {}
            return false to "Allow 'Install unknown apps' for PerfCat, then tap Install APK again."
        }
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true to "Opening Android installer..."
        } catch (e: Throwable) {
            false to "Could not launch installer: ${e.message ?: "unknown error"}"
        }
    }
}
