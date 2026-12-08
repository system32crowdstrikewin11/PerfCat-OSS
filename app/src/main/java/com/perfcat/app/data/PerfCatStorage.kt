package com.perfcat.app.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.perfcat.app.root.RootShell
import java.io.File

data class ExportOutcome(
    val shareFile: File,
    val publicPath: String,
    val savedToPublic: Boolean
)

/**
 * Unified PerfCat Public Export Storage (`/sdcard/PerfCat/`):
 *  - `/sdcard/PerfCat/Photos/` : PNG benchmark reports & quick summaries (indexed by MediaScanner)
 *  - `/sdcard/PerfCat/CSV/`    : Summary & Detailed CSV exports
 *  - `/sdcard/PerfCat/JSON/`   : Detailed JSON exports
 *  - `/sdcard/PerfCat/Logs/`   : API & FPS Misdetection Bug Recorder logs
 *
 * Always writes a FileProvider-safe copy in `getExternalFilesDir("PerfCat/<subdir>")` first so
 * Android share sheets never fail, then publishes into `/sdcard/PerfCat/<subdir>/` directly
 * (or via `RootShell` in Root / Shizuku / ADB mode), falling back to MediaStore in non-privileged
 * Basic mode on Android 10+.
 */
object PerfCatStorage {
    const val ROOT_DIR_NAME = "PerfCat"
    const val SUB_PHOTOS = "Photos"
    const val SUB_CSV = "CSV"
    const val SUB_JSON = "JSON"
    const val SUB_LOGS = "Logs"

    fun publicSubdir(subdir: String): File =
        File(File(Environment.getExternalStorageDirectory(), ROOT_DIR_NAME), subdir)

    fun publicDisplayPath(subdir: String, fileName: String): String =
        "/sdcard/$ROOT_DIR_NAME/$subdir/$fileName"

    fun stagedSubdir(context: Context, subdir: String): File {
        val base = context.getExternalFilesDir(ROOT_DIR_NAME) ?: File(context.filesDir, ROOT_DIR_NAME)
        return File(base, subdir).apply { mkdirs() }
    }

    fun prepareStagedFile(context: Context, subdir: String, fileName: String): File =
        File(stagedSubdir(context, subdir), fileName)

    fun saveText(
        context: Context,
        subdir: String,
        fileName: String,
        content: String,
        mimeType: String = "text/plain"
    ): ExportOutcome {
        val staged = prepareStagedFile(context, subdir, fileName)
        val tmpStaged = File(staged.parentFile, "$fileName.tmp")
        tmpStaged.writeText(content)
        if (staged.exists()) staged.delete()
        if (!tmpStaged.renameTo(staged)) {
            staged.writeText(content)
            tmpStaged.delete()
        }
        return publishStagedFile(context, subdir, fileName, staged, mimeType)
    }

    fun publishStagedFile(
        context: Context,
        subdir: String,
        fileName: String,
        stagedFile: File,
        mimeType: String
    ): ExportOutcome {
        val targetDir = publicSubdir(subdir)
        val targetFile = File(targetDir, fileName)
        val targetDisplay = publicDisplayPath(subdir, fileName)

        // 1. Direct atomic Java write (works on API <= 29 or when MANAGE_EXTERNAL_STORAGE is granted)
        try {
            if (!targetDir.exists()) targetDir.mkdirs()
            if (targetDir.isDirectory && targetDir.canWrite()) {
                val tmpTarget = File(targetDir, "$fileName.tmp")
                stagedFile.inputStream().use { inp ->
                    tmpTarget.outputStream().use { out -> inp.copyTo(out) }
                }
                if (tmpTarget.exists() && tmpTarget.length() > 0L) {
                    if (targetFile.exists()) targetFile.delete()
                    if (!tmpTarget.renameTo(targetFile)) {
                        tmpTarget.copyTo(targetFile, overwrite = true)
                        tmpTarget.delete()
                    }
                    if (targetFile.exists() && targetFile.length() > 0L) {
                        if (subdir == SUB_PHOTOS) indexMediaFile(context, targetFile, mimeType)
                        return ExportOutcome(stagedFile, targetDisplay, true)
                    }
                } else {
                    tmpTarget.delete()
                }
            }
        } catch (_: Throwable) {}

        // 2. Privileged atomic copy via Root / Shizuku / ADB shell straight into /sdcard/PerfCat/<subdir>/
        if (RootShell.hasPrivilegedAccess()) {
            try {
                val escSrc = stagedFile.absolutePath.replace("'", "'\\''")
                val escDir = "/sdcard/$ROOT_DIR_NAME/$subdir".replace("'", "'\\''")
                val escDst = targetDisplay.replace("'", "'\\''")
                val escTmp = "$targetDisplay.tmp".replace("'", "'\\''")
                val (rc, _) = RootShell.execWithExitCode(
                    "mkdir -p '$escDir' && cp -f '$escSrc' '$escTmp' && chmod 0664 '$escTmp' 2>/dev/null && mv -f '$escTmp' '$escDst' && [ -s '$escDst' ]"
                )
                if (rc == 0) {
                    if (subdir == SUB_PHOTOS) indexMediaFile(context, targetFile, mimeType)
                    return ExportOutcome(stagedFile, targetDisplay, true)
                }
            } catch (_: Throwable) {}
        }

        // 3. Non-privileged Android 10+ MediaStore fallback (Basic mode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                if (subdir == SUB_PHOTOS) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$ROOT_DIR_NAME")
                    }
                    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            stagedFile.inputStream().use { it.copyTo(out) }
                        }
                        return ExportOutcome(stagedFile, "Pictures/$ROOT_DIR_NAME/$fileName", true)
                    }
                } else {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, "Download/$ROOT_DIR_NAME/$subdir")
                    }
                    val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            stagedFile.inputStream().use { it.copyTo(out) }
                        }
                        return ExportOutcome(stagedFile, "Download/$ROOT_DIR_NAME/$subdir/$fileName", true)
                    }
                }
            } catch (_: Throwable) {}
        }

        return ExportOutcome(stagedFile, stagedFile.absolutePath, false)
    }

    private fun indexMediaFile(context: Context, file: File, mimeType: String) {
        try {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(file.absolutePath),
                arrayOf(mimeType),
                null
            )
        } catch (_: Throwable) {}
    }

    fun listBugLogs(context: Context): List<File> {
        val dir = stagedSubdir(context, SUB_LOGS)
        return dir.listFiles { f -> f.isFile && (f.extension.equals("txt", true) || f.extension.equals("log", true)) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    fun clearBugLogs(context: Context): Int {
        var count = 0
        stagedSubdir(context, SUB_LOGS).listFiles().orEmpty().forEach { f ->
            if (f.isFile && f.delete()) count++
        }
        try {
            publicSubdir(SUB_LOGS).listFiles().orEmpty().forEach { f ->
                if (f.isFile) f.delete()
            }
        } catch (_: Throwable) {}
        if (RootShell.hasPrivilegedAccess()) {
            RootShell.exec("rm -f '/sdcard/$ROOT_DIR_NAME/$SUB_LOGS'/*.txt '/sdcard/$ROOT_DIR_NAME/$SUB_LOGS'/*.log 2>/dev/null")
        }
        return count
    }
}
