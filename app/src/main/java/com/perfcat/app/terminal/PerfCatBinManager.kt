package com.perfcat.app.terminal

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.perfcat.app.root.RootShell
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

data class GlobalBinEntry(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val executable: Boolean,
    val isWrapper: Boolean,
    val isGlobal: Boolean
)

/**
 * Lightweight Global Executable Manager for PerfCat Terminal (No Bootstrap):
 * - Automatically creates `/data/local/bin` (`0755`) in Root mode and installs `pcbin`.
 * - Uses master mount namespace (`su -mm`) + `/data_mirror` fallback for Termux linking so
 *   Android 11-16 App Data Isolation never hides `/data/data/com.termux/files/usr/bin`.
 * - Unsets `LD_LIBRARY_PATH` & `LD_PRELOAD` when launching Termux binaries because modern
 *   Termux (`apt-android-7`) binaries embed `DT_RUNPATH=/data/data/com.termux/files/usr/lib`
 *   and exporting `LD_LIBRARY_PATH` breaks Android system libraries like `libandroid_runtime.so`.
 */
object PerfCatBinManager {
    const val GLOBAL_BIN_DIR = "/data/local/bin"
    private const val PCBIN_MARKER = "# pcbin v3"

    private val PCBIN_SCRIPT: String = """
        #!/system/bin/sh
        # pcbin v3 - PerfCat Global Executable Manager (/data/local/bin)
        DIR="/data/local/bin"
        if [ ! -w "§DIR" ] && [ -n "§PERFCAT_LOCAL_BIN" ]; then
          DIR="§PERFCAT_LOCAL_BIN"
        fi
        CMD="§1"
        shift 2>/dev/null || true

        case "§CMD" in
          list|ls|"")
            echo "PerfCat Global Bin Directory: §DIR"
            if [ ! -d "§DIR" ]; then
              echo "  (directory not created yet)"
              exit 0
            fi
            ls -la "§DIR"
            ;;
          install|add)
            SRC="§1"
            NAME="§2"
            if [ -z "§SRC" ] || [ ! -f "§SRC" ]; then
              echo "Usage: pcbin install <file_path> [command_name]"
              exit 1
            fi
            [ -z "§NAME" ] && NAME=§(basename "§SRC")
            mkdir -p "§DIR" 2>/dev/null
            chmod 0755 "§DIR" 2>/dev/null
            cp -f "§SRC" "§DIR/§NAME" || { echo "Failed to copy to §DIR/§NAME (root needed for /data/local/bin)"; exit 1; }
            chmod 0755 "§DIR/§NAME"
            echo "Installed global command: §NAME -> §DIR/§NAME"
            ;;
          link-termux|link)
            TCMD="§1"
            ALIAS="§2"
            [ -z "§ALIAS" ] && ALIAS="§TCMD"
            if [ -z "§TCMD" ]; then
              echo "Usage: pcbin link-termux <termux_cmd> [alias]"
              exit 1
            fi
            TUSR="/data/data/com.termux/files/usr"
            if [ ! -e "§TUSR/bin/§TCMD" ] && [ -e "/data_mirror/data_ce/null/0/com.termux/files/usr/bin/§TCMD" ]; then
              TUSR="/data_mirror/data_ce/null/0/com.termux/files/usr"
            fi
            if [ ! -e "§TUSR/bin/§TCMD" ]; then
              echo "Not found in Termux: §TUSR/bin/§TCMD (open a fresh +Root tab with su -mm)"
              exit 1
            fi
            mkdir -p "§DIR" 2>/dev/null
            chmod 0755 "§DIR" 2>/dev/null
            cat > "§DIR/§ALIAS" <<EOF
        #!/system/bin/sh
        # perfcat-termux-wrapper v2
        unset LD_LIBRARY_PATH LD_PRELOAD
        TUSR="/data/data/com.termux/files/usr"
        if [ ! -e "\§TUSR/bin/§TCMD" ] && [ -e "/data_mirror/data_ce/null/0/com.termux/files/usr/bin/§TCMD" ]; then
          TUSR="/data_mirror/data_ce/null/0/com.termux/files/usr"
          export LD_LIBRARY_PATH="\§TUSR/lib"
        fi
        export PREFIX="\§TUSR"
        exec "\§TUSR/bin/§TCMD" "\§@"
        EOF
            chmod 0755 "§DIR/§ALIAS"
            echo "Linked Termux command: §ALIAS -> §TUSR/bin/§TCMD"
            ;;
          remove|rm|uninstall)
            NAME="§1"
            if [ -z "§NAME" ] || [ "§NAME" = "pcbin" ]; then
              echo "Usage: pcbin remove <command_name>"
              exit 1
            fi
            case "§NAME" in */*) echo "Invalid command name"; exit 1 ;; esac
            rm -f "§DIR/§NAME" && echo "Removed §DIR/§NAME"
            ;;
          fix-perms|chmod)
            chmod 0755 "§DIR" 2>/dev/null
            chmod 0755 "§DIR"/* 2>/dev/null
            echo "Set 0755 permissions on §DIR/*"
            ;;
          help|-h|--help)
            echo "pcbin - PerfCat Global Executable Manager (/data/local/bin)"
            echo "  pcbin list                       List installed global commands"
            echo "  pcbin install <path> [name]      Install binary/script to §DIR"
            echo "  pcbin link-termux <cmd> [alias]  Wrap a Termux binary (no collision)"
            echo "  pcbin remove <name>              Remove a global command"
            echo "  pcbin fix-perms                  chmod 0755 all files in §DIR"
            ;;
          *)
            echo "Unknown command: §CMD (run 'pcbin help')"
            exit 1
            ;;
        esac
    """.trimIndent().replace("§", "$") + "\n"

    private fun sanitizeName(raw: String): String =
        raw.trim().substringAfterLast('/').replace(Regex("[^A-Za-z0-9._+-]"), "_").take(64)

    fun resolveDisplayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val n = c.getString(idx)
                        if (!n.isNullOrBlank()) return sanitizeName(n)
                    }
                }
            }
        } catch (_: Throwable) {}
        return sanitizeName(uri.lastPathSegment?.substringAfterLast('/') ?: "tool")
    }

    fun ensureGlobalBinReadyAsync(context: Context) {
        val appCtx = context.applicationContext
        thread(name = "perfcat-bin-init", isDaemon = true) {
            ensureGlobalBinReady(appCtx)
        }
    }

    fun ensureGlobalBinReady(context: Context) {
        try {
            val localBin = File(context.filesDir, "bin").apply { mkdirs() }
            val localPcbin = File(localBin, "pcbin")
            val curLocal = if (localPcbin.isFile) localPcbin.readText() else ""
            if (!curLocal.contains(PCBIN_MARKER)) {
                localPcbin.writeText(PCBIN_SCRIPT)
                localPcbin.setExecutable(true, false)
            }
        } catch (_: Throwable) {}

        if (!RootShell.isRootMode()) return
        val b64 = Base64.encodeToString(PCBIN_SCRIPT.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        RootShell.exec(
            """
            mkdir -p '$GLOBAL_BIN_DIR' 2>/dev/null
            chmod 0755 '$GLOBAL_BIN_DIR' 2>/dev/null
            if ! grep -qF '$PCBIN_MARKER' '$GLOBAL_BIN_DIR/pcbin' 2>/dev/null; then
              printf '%s' '$b64' | base64 -d > '$GLOBAL_BIN_DIR/pcbin' 2>/dev/null
              chmod 0755 '$GLOBAL_BIN_DIR/pcbin' 2>/dev/null
              for W in '$GLOBAL_BIN_DIR'/*; do
                [ -f "§W" ] || continue
                if head -n 3 "§W" 2>/dev/null | grep -qF '# perfcat-termux-wrapper' && ! head -n 3 "§W" 2>/dev/null | grep -qF 'wrapper v2'; then
                  TMPW="§W.tmp"
                  {
                    printf '#!/system/bin/sh\n# perfcat-termux-wrapper v2\nunset LD_LIBRARY_PATH LD_PRELOAD\n'
                    grep -vE '^(#!/|# perfcat-termux-wrapper|export LD_LIBRARY_PATH=)' "§W"
                  } > "§TMPW" 2>/dev/null && mv -f "§TMPW" "§W" && chmod 0755 "§W" 2>/dev/null
                fi
              done
            fi
            """.trimIndent().replace("§", "$")
        )
    }

    fun listExecutables(context: Context): List<GlobalBinEntry> {
        val out = LinkedHashMap<String, GlobalBinEntry>()

        if (RootShell.hasPrivilegedAccess()) {
            val cmd = """
                if [ -d '$GLOBAL_BIN_DIR' ]; then
                  for F in '$GLOBAL_BIN_DIR'/*; do
                    [ -f "§F" ] || continue
                    NM=§(basename "§F")
                    [ "§NM" = "pcbin" ] && continue
                    SZ=§(wc -c < "§F" 2>/dev/null || echo 0)
                    EX=0; [ -x "§F" ] && EX=1
                    WR=0; head -n 3 "§F" 2>/dev/null | grep -q 'perfcat-termux-wrapper' && WR=1
                    printf '%s|%s|%s|%s|%s\n' "§NM" "§F" "§SZ" "§EX" "§WR"
                  done
                fi
            """.trimIndent().replace("§", "$")
            val raw = RootShell.exec(cmd)
            for (line in raw.lines()) {
                val p = line.trim().split('|')
                if (p.size < 5) continue
                val nm = p[0].trim()
                if (nm.isBlank()) continue
                out[nm] = GlobalBinEntry(
                    name = nm,
                    path = p[1].trim(),
                    sizeBytes = p[2].trim().toLongOrNull() ?: 0L,
                    executable = p[3].trim() == "1",
                    isWrapper = p[4].trim() == "1",
                    isGlobal = true
                )
            }
        } else {
            val dir = File(GLOBAL_BIN_DIR)
            if (dir.isDirectory) {
                dir.listFiles().orEmpty().forEach { f ->
                    if (f.isFile && f.name != "pcbin") {
                        out[f.name] = GlobalBinEntry(
                            name = f.name,
                            path = f.absolutePath,
                            sizeBytes = f.length(),
                            executable = f.canExecute(),
                            isWrapper = false,
                            isGlobal = true
                        )
                    }
                }
            }
        }

        val localBin = File(context.filesDir, "bin")
        if (localBin.isDirectory) {
            localBin.listFiles().orEmpty().forEach { f ->
                if (f.isFile && f.name != "pcbin" && f.name !in out) {
                    out[f.name] = GlobalBinEntry(
                        name = f.name,
                        path = f.absolutePath,
                        sizeBytes = f.length(),
                        executable = f.canExecute(),
                        isWrapper = false,
                        isGlobal = false
                    )
                }
            }
        }

        return out.values.sortedBy { it.name.lowercase(Locale.US) }
    }

    fun installFromUri(context: Context, uri: Uri, rawName: String): Pair<Boolean, String> {
        val name = sanitizeName(rawName)
        if (name.isBlank() || name == "pcbin" || name == "." || name == "..") {
            return false to "Invalid command name"
        }
        val stage = File(context.cacheDir, "pcbin_stage_${System.currentTimeMillis()}")
        try {
            val ins = context.contentResolver.openInputStream(uri) ?: return false to "Could not open selected file"
            ins.use { input ->
                stage.outputStream().use { output -> input.copyTo(output) }
            }
            if (stage.length() <= 0L) {
                stage.delete()
                return false to "Selected file is empty"
            }
            return if (RootShell.isRootMode()) {
                val escStage = stage.absolutePath.replace("'", "'\\''")
                val dest = "$GLOBAL_BIN_DIR/$name"
                val escDest = dest.replace("'", "'\\''")
                val (rc, out) = RootShell.execWithExitCode(
                    "mkdir -p '$GLOBAL_BIN_DIR' && chmod 0755 '$GLOBAL_BIN_DIR' && cp -f '$escStage' '$escDest' && chmod 0755 '$escDest'"
                )
                stage.delete()
                if (rc == 0) true to "Installed '$name' globally in $GLOBAL_BIN_DIR"
                else false to "Install failed: ${out.take(80)}"
            } else {
                val localBin = File(context.filesDir, "bin").apply { mkdirs() }
                val dest = File(localBin, name)
                stage.copyTo(dest, overwrite = true)
                dest.setExecutable(true, false)
                stage.delete()
                true to "Installed '$name' in PerfCat local bin (root required for /data/local/bin)"
            }
        } catch (e: Throwable) {
            stage.delete()
            return false to "Import failed: ${e.message}"
        }
    }

    /**
     * Checks Termux's `usr/bin` inside the global master mount namespace (`su -mm`) and creates
     * a clean wrapper that unsets `LD_LIBRARY_PATH` / `LD_PRELOAD` (relying on Termux's native
     * `DT_RUNPATH` so Android system libs like `libandroid_runtime.so` never collide).
     */
    fun linkTermuxBinary(termuxCmd: String, aliasName: String = ""): Pair<Boolean, String> {
        if (!RootShell.isRootMode()) return false to "Root required to link Termux binaries into /data/local/bin"
        val cmd = sanitizeName(termuxCmd)
        val alias = sanitizeName(aliasName.ifBlank { cmd })
        if (cmd.isBlank() || alias.isBlank() || alias == "pcbin") {
            return false to "Enter a valid Termux command name (e.g. fastfetch)"
        }
        val primaryPath = "/data/data/com.termux/files/usr/bin/$cmd"
        val mirrorPath = "/data_mirror/data_ce/null/0/com.termux/files/usr/bin/$cmd"
        val (chkRc, _) = RootShell.execMasterMount("[ -e '$primaryPath' ] || [ -e '$mirrorPath' ]")
        if (chkRc != 0) {
            return false to "Not found in Termux: $primaryPath"
        }
        val wrapper = """
            #!/system/bin/sh
            # perfcat-termux-wrapper v2
            unset LD_LIBRARY_PATH LD_PRELOAD
            TUSR="/data/data/com.termux/files/usr"
            if [ ! -e "§TUSR/bin/$cmd" ] && [ -e "/data_mirror/data_ce/null/0/com.termux/files/usr/bin/$cmd" ]; then
              TUSR="/data_mirror/data_ce/null/0/com.termux/files/usr"
              export LD_LIBRARY_PATH="§TUSR/lib"
            fi
            export PREFIX="§TUSR"
            exec "§TUSR/bin/$cmd" "§@"
        """.trimIndent().replace("§", "$") + "\n"
        val b64 = Base64.encodeToString(wrapper.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val dest = "$GLOBAL_BIN_DIR/$alias"
        val (rc, out) = RootShell.execMasterMount(
            "mkdir -p '$GLOBAL_BIN_DIR' && chmod 0755 '$GLOBAL_BIN_DIR' && printf '%s' '$b64' | base64 -d > '$dest' && chmod 0755 '$dest'"
        )
        return if (rc == 0) true to "Linked '$alias' -> Termux $cmd in $GLOBAL_BIN_DIR"
        else false to "Link failed: ${out.take(80)}"
    }

    fun removeExecutable(context: Context, entry: GlobalBinEntry): Pair<Boolean, String> {
        if (entry.name == "pcbin") return false to "Built-in pcbin helper cannot be removed"
        if (entry.isGlobal) {
            if (!RootShell.isRootMode()) return false to "Root required to remove from $GLOBAL_BIN_DIR"
            if (!entry.path.startsWith("$GLOBAL_BIN_DIR/")) return false to "Refused invalid path"
            val esc = entry.path.replace("'", "'\\''")
            val (rc, _) = RootShell.execWithExitCode("rm -f '$esc'")
            return (rc == 0) to if (rc == 0) "Removed ${entry.name}" else "Failed removing ${entry.name}"
        } else {
            val localDir = File(context.filesDir, "bin").absolutePath
            if (!entry.path.startsWith("$localDir/")) return false to "Refused invalid path"
            val ok = File(entry.path).delete()
            return ok to if (ok) "Removed ${entry.name}" else "Failed removing ${entry.name}"
        }
    }

    fun fixPermissions(context: Context): Pair<Boolean, String> {
        if (RootShell.isRootMode()) {
            RootShell.exec("mkdir -p '$GLOBAL_BIN_DIR' && chmod 0755 '$GLOBAL_BIN_DIR' && chmod 0755 '$GLOBAL_BIN_DIR'/* 2>/dev/null")
        }
        val localBin = File(context.filesDir, "bin")
        localBin.listFiles().orEmpty().forEach { if (it.isFile) it.setExecutable(true, false) }
        return true to "Set executable permissions (0755) on global binaries"
    }
}
