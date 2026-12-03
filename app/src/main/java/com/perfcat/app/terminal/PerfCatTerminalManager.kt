package com.perfcat.app.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import com.perfcat.app.root.AdbBridge
import com.perfcat.app.root.PrivilegeMode
import com.perfcat.app.root.RootShell
import com.perfcat.app.root.ShellTerminalEngine
import com.perfcat.app.root.ShizukuBridge
import com.perfcat.app.root.TerminalBackend
import com.perfcat.term.emulator.TerminalSession
import com.perfcat.term.emulator.TerminalSessionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class PerfCatTermTab(
    val id: Int,
    val title: String,
    val backend: TerminalBackend,
    val session: TerminalSession
)

/**
 * Persistent multi-tab interactive PTY & VT100 Terminal Manager for PerfCat v6.7.8.
 *
 * Strictly isolated from Termux (`com.termux`):
 * - Uses PerfCat's own relocated `com.perfcat.term.*` + `libperfcat_pty.so`
 * - Uses PerfCat's private sandbox (`files/home`, `files/bin`, `cache/tmp`)
 * - Never reads, writes, or executes binaries under `/data/data/com.termux`
 */
object PerfCatTerminalManager {
    private val nextId = AtomicInteger(1)
    private val _tabs = MutableStateFlow<List<PerfCatTermTab>>(emptyList())
    val tabs: StateFlow<List<PerfCatTermTab>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow(-1)
    val activeTabId: StateFlow<Int> = _activeTabId.asStateFlow()

    @Volatile private var onScreenChangedCallback: ((TerminalSession) -> Unit)? = null
    @Volatile private var appContext: Context? = null

    fun setScreenChangedListener(listener: ((TerminalSession) -> Unit)?) {
        onScreenChangedCallback = listener
    }

    fun getActiveTab(): PerfCatTermTab? {
        val id = _activeTabId.value
        val list = _tabs.value
        return list.firstOrNull { it.id == id } ?: list.lastOrNull()
    }

    fun selectTab(id: Int) {
        if (_tabs.value.any { it.id == id }) {
            _activeTabId.value = id
        }
    }

    private val tabLock = Any()
    @Volatile private var lastCreateMs = 0L

    fun ensureDefaultTab(context: Context, mode: PrivilegeMode): PerfCatTermTab? {
        appContext = context.applicationContext
        synchronized(tabLock) {
            val existing = getActiveTab()
            if (existing != null) return existing
            val defaultBackend = when (mode) {
                PrivilegeMode.ROOT -> TerminalBackend.BUSYBOX_ROOT
                PrivilegeMode.SHIZUKU -> TerminalBackend.SHIZUKU
                PrivilegeMode.ADB -> TerminalBackend.ADB
                PrivilegeMode.BASIC -> TerminalBackend.BASIC
            }
            return createTabLocked(context, defaultBackend)
        }
    }

    fun createTab(context: Context, backend: TerminalBackend): PerfCatTermTab? {
        synchronized(tabLock) {
            val now = System.currentTimeMillis()
            if (now - lastCreateMs < 350L && _tabs.value.isNotEmpty()) {
                return getActiveTab()
            }
            lastCreateMs = now
            return createTabLocked(context, backend)
        }
    }

    private fun createTabLocked(context: Context, backend: TerminalBackend): PerfCatTermTab {
        appContext = context.applicationContext
        val id = nextId.getAndIncrement()
        val homeDir = File(context.filesDir, "home").apply { mkdirs() }
        val binDir = File(context.filesDir, "bin").apply { mkdirs() }
        val tmpDir = File(context.cacheDir, "tmp").apply { mkdirs() }
        PerfCatBinManager.ensureGlobalBinReadyAsync(context.applicationContext)

        val client = createSessionClient(context.applicationContext)
        val session = when (backend) {
            TerminalBackend.BUSYBOX_ROOT -> createRootPtySession(homeDir, binDir, tmpDir, client)
            TerminalBackend.BASIC -> createBasicPtySession(homeDir, binDir, tmpDir, client)
            TerminalBackend.SHIZUKU -> TerminalSession(
                PerfCatVirtualShellBridge(TerminalBackend.SHIZUKU),
                2000,
                client
            )
            TerminalBackend.ADB -> TerminalSession(
                PerfCatVirtualShellBridge(TerminalBackend.ADB),
                2000,
                client
            )
        }

        val shortName = when (backend) {
            TerminalBackend.BUSYBOX_ROOT -> "root#$id"
            TerminalBackend.SHIZUKU -> "shz#$id"
            TerminalBackend.ADB -> "adb#$id"
            TerminalBackend.BASIC -> "sh#$id"
        }
        session.mSessionName = shortName
        val tab = PerfCatTermTab(id = id, title = shortName, backend = backend, session = session)
        _tabs.value = _tabs.value + tab
        _activeTabId.value = id
        return tab
    }

    fun closeTab(id: Int) {
        val list = _tabs.value
        val target = list.firstOrNull { it.id == id } ?: return
        try { target.session.finishIfRunning() } catch (_: Throwable) {}
        val nextList = list.filterNot { it.id == id }
        _tabs.value = nextList
        if (_activeTabId.value == id) {
            _activeTabId.value = nextList.lastOrNull()?.id ?: -1
        }
    }

    @Volatile private var cachedMountMasterFlag: String? = null

    private fun findSuBinary(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/magisk/su",
            "/data/adb/ap/bin/su"
        )
        return candidates.firstOrNull { p ->
            try { File(p).exists() } catch (_: Throwable) { false }
        } ?: "su"
    }

    private fun resolveMountMasterFlag(suBin: String): String {
        cachedMountMasterFlag?.let { return it }
        for (flag in listOf("-mm", "--mount-master")) {
            val ok = try {
                val p = ProcessBuilder(suBin, flag, "-c", "true").start()
                p.waitFor() == 0
            } catch (_: Throwable) {
                false
            }
            if (ok) {
                cachedMountMasterFlag = flag
                return flag
            }
        }
        cachedMountMasterFlag = ""
        return ""
    }

    private fun buildIsolatedEnv(homeDir: File, binDir: File, tmpDir: File, extraPath: String = ""): Array<String> {
        val basePath = buildString {
            append("/data/local/bin:")
            append(binDir.absolutePath)
            if (extraPath.isNotBlank()) {
                append(':').append(extraPath)
            }
            append(":/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin")
        }
        return arrayOf(
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "HOME=${homeDir.absolutePath}",
            "TMPDIR=${tmpDir.absolutePath}",
            "LANG=en_US.UTF-8",
            "HOSTNAME=perfcat",
            "PS1=root@perfcat: ",
            "PATH=$basePath",
            "PERFCAT_GLOBAL_BIN=/data/local/bin",
            "PERFCAT_LOCAL_BIN=${binDir.absolutePath}",
            "PERFCAT_TERMINAL=1"
        )
    }

    private fun createRootPtySession(
        homeDir: File,
        binDir: File,
        tmpDir: File,
        client: TerminalSessionClient
    ): TerminalSession {
        val suBin = findSuBinary()
        val bb = ShellTerminalEngine.detectBusyBox()
        val bbDir = if (bb.available) bb.path.substringBeforeLast('/') else ""
        val env = buildIsolatedEnv(homeDir, binDir, tmpDir, bbDir)

        // Interactive root PTY launcher: auto-creates /data/local/bin, prefers bash -> /system/bin/sh -i
        val bootstrap = buildString {
            append("mkdir -p /data/local/bin 2>/dev/null; chmod 0755 /data/local/bin 2>/dev/null; ")
            append("export TERM=xterm-256color COLORTERM=truecolor HOSTNAME=perfcat ")
            append("HOME='${homeDir.absolutePath}' TMPDIR='${tmpDir.absolutePath}' ")
            append("PERFCAT_GLOBAL_BIN=/data/local/bin PERFCAT_LOCAL_BIN='${binDir.absolutePath}' PERFCAT_TERMINAL=1 ")
            append("PS1='root@perfcat: '; ")
            if (bbDir.isNotBlank()) {
                append("export PATH='/data/local/bin:${binDir.absolutePath}:$bbDir:/data/adb/ksu/bin:/data/adb/magisk:/data/adb/ap/bin:'\"\$PATH\"; ")
            } else {
                append("export PATH='/data/local/bin:${binDir.absolutePath}:/data/adb/ksu/bin:/data/adb/magisk:/data/adb/ap/bin:'\"\$PATH\"; ")
            }
            append("cd '${homeDir.absolutePath}' 2>/dev/null || cd /; ")
            append("for B in '${binDir.absolutePath}/bash' /data/adb/ksu/bin/bash /data/adb/magisk/bash /data/adb/ap/bin/bash /system/bin/bash /system/xbin/bash /vendor/bin/bash; do ")
            append("[ -x \"\$B\" ] && export SHELL=\"\$B\" && exec \"\$B\" -i; ")
            append("done; ")
            val rootRc = File(homeDir, ".perfcat_rootrc")
            rootRc.writeText("[ -r /system/etc/mkshrc ] && . /system/etc/mkshrc\nPS1='\u0001\r\u0001\u001B[1;32m\u0001root@perfcat\u0001\u001B[0m\u0001: '\n")
            append("export SHELL=/system/bin/sh ENV='${rootRc.absolutePath}'; exec /system/bin/sh -i")
        }

        val mmFlag = resolveMountMasterFlag(suBin)
        val suArgv = if (mmFlag.isNotEmpty()) {
            arrayOf(suBin, mmFlag, "-c", bootstrap)
        } else {
            arrayOf(suBin, "-c", bootstrap)
        }
        return TerminalSession(
            suBin,
            homeDir.absolutePath,
            suArgv,
            env,
            2000,
            client
        )
    }

    private fun createBasicPtySession(
        homeDir: File,
        binDir: File,
        tmpDir: File,
        client: TerminalSessionClient
    ): TerminalSession {
        val rc = File(homeDir, ".perfcatrc").apply {
            writeText("[ -r /system/etc/mkshrc ] && . /system/etc/mkshrc\nPS1='\$ '\n")
        }
        val env = buildIsolatedEnv(homeDir, binDir, tmpDir)
            .filterNot { it.startsWith("PS1=") }
            .plus(listOf("PS1=\$ ", "ENV=${rc.absolutePath}"))
            .toTypedArray()
        val bashCandidates = listOf(
            File(binDir, "bash").absolutePath,
            "/system/bin/bash",
            "/system/xbin/bash",
            "/vendor/bin/bash"
        )
        val chosen = bashCandidates.firstOrNull { p ->
            try { File(p).canExecute() } catch (_: Throwable) { false }
        } ?: "/system/bin/sh"

        return TerminalSession(
            chosen,
            homeDir.absolutePath,
            arrayOf(chosen, "-i"),
            env,
            2000,
            client
        )
    }

    private fun createSessionClient(context: Context): TerminalSessionClient {
        return object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                onScreenChangedCallback?.invoke(changedSession)
            }

            override fun onTitleChanged(changedSession: TerminalSession) {
                onScreenChangedCallback?.invoke(changedSession)
            }

            override fun onSessionFinished(finishedSession: TerminalSession) {
                onScreenChangedCallback?.invoke(finishedSession)
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
                if (text.isNullOrEmpty()) return
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("PerfCat Terminal", text))
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }

            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                val cm = context.getSystemService(ClipboardManager::class.java)
                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                if (!clip.isNullOrEmpty() && session != null && session.isRunning) {
                    session.emulator?.paste(clip)
                }
            }

            override fun onBell(session: TerminalSession) {}
            override fun onColorsChanged(session: TerminalSession) {
                onScreenChangedCallback?.invoke(session)
            }
            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun setTerminalShellPid(session: TerminalSession, pid: Int) {}
            override fun getTerminalCursorStyle(): Int = 0
            override fun logError(tag: String?, message: String?) {}
            override fun logWarn(tag: String?, message: String?) {}
            override fun logInfo(tag: String?, message: String?) {}
            override fun logDebug(tag: String?, message: String?) {}
            override fun logVerbose(tag: String?, message: String?) {}
            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
            override fun logStackTrace(tag: String?, e: Exception?) {}
        }
    }
}

/**
 * Interactive VT100 line-editing shell bridge for Shizuku and ADB (UID 2000) sessions,
 * rendering full ANSI colors inside `TerminalView` with persistent `cd`, command history (`↑`/`↓`),
 * `Ctrl+L` clear, and `Ctrl+C` cancel.
 */
private class PerfCatVirtualShellBridge(
    private val backend: TerminalBackend
) : TerminalSession.VirtualBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val alive = AtomicBoolean(true)
    private val runningCmd = AtomicBoolean(false)
    private var sessionRef: TerminalSession? = null
    private var cwd = "/sdcard"
    private val lineBuf = StringBuilder()
    private val history = ArrayList<String>(64)
    private var histIdx = -1
    private var escState = 0 // 0=normal, 1=ESC, 2=ESC[

    private fun writeAnsi(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        sessionRef?.feedVirtualOutput(bytes, 0, bytes.size)
    }

    private fun writePrompt() {
        val tag = if (backend == TerminalBackend.SHIZUKU) "shell@shizuku" else "shell@adb"
        writeAnsi("\u001B[1;32m$tag\u001B[0m# ")
    }

    override fun start(columns: Int, rows: Int, session: TerminalSession) {
        sessionRef = session
        val connected = when (backend) {
            TerminalBackend.SHIZUKU -> ShizukuBridge.isConnected()
            TerminalBackend.ADB -> AdbBridge.isConnected()
            else -> true
        }
        val hdr = if (backend == TerminalBackend.SHIZUKU) "Shizuku UID 2000" else "PerfCat Local ADB UID 2000"
        writeAnsi("\u001B[1;32m[PerfCat Interactive Shell · $hdr]\u001B[0m\r\n")
        if (!connected) {
            writeAnsi("\u001B[1;33mNot connected yet. Connect ${backend.label} first.\u001B[0m\r\n")
        }
        writePrompt()
    }

    override fun write(data: ByteArray, offset: Int, count: Int) {
        if (!alive.get()) return
        for (i in offset until (offset + count)) {
            val b = data[i].toInt() and 0xFF
            if (escState == 1) {
                escState = if (b == '['.code) 2 else 0
                continue
            }
            if (escState == 2) {
                escState = 0
                when (b) {
                    'A'.code -> navigateHistory(-1)
                    'B'.code -> navigateHistory(1)
                }
                continue
            }
            when (b) {
                0x1B -> escState = 1
                0x03 -> { // Ctrl+C
                    lineBuf.clear()
                    writeAnsi("^C\r\n")
                    writePrompt()
                }
                0x04 -> { // Ctrl+D
                    if (lineBuf.isEmpty()) {
                        alive.set(false)
                        sessionRef?.notifyVirtualExited(0)
                        return
                    }
                }
                0x0C -> { // Ctrl+L
                    writeAnsi("\u001B[2J\u001B[H")
                    writePrompt()
                    writeAnsi(lineBuf.toString())
                }
                0x0D, 0x0A -> { // Enter
                    val cmd = lineBuf.toString().trim()
                    lineBuf.clear()
                    writeAnsi("\r\n")
                    if (cmd.isEmpty()) {
                        writePrompt()
                    } else if (cmd == "exit") {
                        alive.set(false)
                        sessionRef?.notifyVirtualExited(0)
                        return
                    } else if (cmd == "clear") {
                        writeAnsi("\u001B[2J\u001B[H")
                        writePrompt()
                    } else {
                        if (history.lastOrNull() != cmd) history.add(cmd)
                        histIdx = history.size
                        runRemoteCommand(cmd)
                    }
                }
                0x7F, 0x08 -> { // Backspace
                    if (lineBuf.isNotEmpty()) {
                        lineBuf.deleteCharAt(lineBuf.length - 1)
                        writeAnsi("\b \b")
                    }
                }
                else -> {
                    if (b >= 0x20 && !runningCmd.get()) {
                        val ch = b.toChar()
                        lineBuf.append(ch)
                        writeAnsi(ch.toString())
                    }
                }
            }
        }
    }

    private fun navigateHistory(delta: Int) {
        if (history.isEmpty() || runningCmd.get()) return
        val next = (histIdx + delta).coerceIn(0, history.size)
        histIdx = next
        // Clear current line visually
        repeat(lineBuf.length) { writeAnsi("\b \b") }
        lineBuf.clear()
        if (next < history.size) {
            val h = history[next]
            lineBuf.append(h)
            writeAnsi(h)
        }
    }

    private fun runRemoteCommand(cmd: String) {
        if (!runningCmd.compareAndSet(false, true)) return
        scope.launch {
            val marker = "__PCCWD__:"
            val wrapped = "cd '$cwd' 2>/dev/null; $cmd; __rc=\$?; printf '\\n%s%s\\n' '$marker' \"\$(pwd)\"; (exit \$__rc)"
            val (rc, out) = ShellTerminalEngine.execute(backend, wrapped)
            val lines = out.lines()
            val cwdLine = lines.lastOrNull { it.startsWith(marker) }
            val body = if (cwdLine != null) {
                cwd = cwdLine.removePrefix(marker).trim().ifBlank { cwd }
                lines.dropLast(1).dropLastWhile { it.isBlank() }.joinToString("\r\n")
            } else {
                out.replace("\n", "\r\n")
            }
            if (body.isNotEmpty()) writeAnsi("$body\r\n")
            if (rc > 0) writeAnsi("\u001B[31m[exit $rc]\u001B[0m\r\n")
            runningCmd.set(false)
            if (alive.get()) writePrompt()
        }
    }

    override fun resize(columns: Int, rows: Int) {}
    override fun close() { alive.set(false) }
    override fun isAlive(): Boolean = alive.get()
}
