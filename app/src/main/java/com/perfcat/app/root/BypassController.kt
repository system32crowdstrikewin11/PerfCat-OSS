package com.perfcat.app.root

import com.perfcat.app.data.BypassStatus
import com.perfcat.app.data.PrefsStore

object BypassController {
    private const val B = "/sys/class/power_supply/battery"
    private const val N = "$B/constant_charge_current"
    private const val ST = "$B/status"
    private const val SAVE = "/data/local/tmp/bypass_normal"
    private const val FAKE = "/dev/fakebat"
    private const val CF = "$FAKE/current_now"
    private const val SIGNF = "$FAKE/sign"
    private const val INPUT_SUSPEND = "$B/input_suspend"
    private const val DEFAULT_NORMAL = 12000000L

    private val cableHist = ArrayDeque<Long>()
    private var peakMw = 0L

    @Volatile
    var lastMessage: String = ""
        private set

    fun readSavedNormal(): Long {
        val cur = RootShell.readFile(N).toLongOrNull()
        if (cur != null && cur > 0L) {
            RootShell.writeFile(SAVE, cur.toString())
            return cur
        }
        val saved = RootShell.readFile(SAVE).toLongOrNull()
        return if (saved != null && saved > 0L) saved else DEFAULT_NORMAL
    }

    fun isBypassActive(): Boolean = RootShell.readFile(N) == "0"

    fun isStatusSpoofMountedFast(): Boolean {
        return RootShell.exec("grep -q '/battery/status .* - tmpfs ' /proc/1/mountinfo 2>/dev/null && echo 1 || echo 0").trim() == "1"
    }

    /** Charger-connected check used by the PerfCat bypass engine (called only on explicit Enable tap, never inside telemetry loop!). */
    fun isChargerPlugged(): Boolean {
        val out = RootShell.exec("dumpsys battery 2>/dev/null | grep -E '(AC|USB|Wireless|Dock) powered: true' | head -n 1")
        return out.isNotBlank()
    }

    @Synchronized
    fun enableBypass(prefs: PrefsStore, skipPlugCheck: Boolean = false): Boolean {
        if (!skipPlugCheck && !isChargerPlugged()) {
            lastMessage = "Plug in the charger first"
            return false
        }
        val normal = readSavedNormal()
        cableHist.clear()
        peakMw = 0L

        val wantStatusSpoof = if (prefs.bypassSpoofStatus) 1 else 0
        val wantCurSpoof = if (prefs.bypassSpoofCurrent) 1 else 0
        val sign = if (prefs.bypassCurrentSignNegative) "-" else ""

        val script = """
            B="$B"; N="$N"; ST="$ST"; FAKE="$FAKE"; CF="$CF"; SIGNF="$SIGNF"
            echo "$normal" > "$SAVE" 2>/dev/null
            chmod 0644 "$N" 2>/dev/null
            echo 0 > "$N" || { echo "ERR_WRITE"; exit 1; }
            if [ "${'$'}(cat "$N" 2>/dev/null)" != "0" ]; then
              echo "ERR_VERIFY:${'$'}(cat "$N" 2>/dev/null)"
              exit 1
            fi
            SPOOF_ERR=""
            if [ "$wantStatusSpoof" = "1" ]; then
              if ! grep -q " $FAKE " /proc/self/mountinfo; then
                mkdir -p "$FAKE"
                mount -t tmpfs -o context=u:object_r:sysfs_power_supply:s0,size=64k tmpfs "$FAKE" 2>/dev/null || SPOOF_ERR="status"
              fi
              if [ -z "${'$'}SPOOF_ERR" ]; then
                echo "Not charging" > "$FAKE/status"
                if ! grep -q '/battery/status .* - tmpfs ' /proc/self/mountinfo; then
                  mount --bind "$FAKE/status" "$ST" 2>/dev/null || SPOOF_ERR="status"
                fi
                echo change > "$B/uevent" 2>/dev/null
              fi
            fi
            if [ "$wantCurSpoof" = "1" ]; then
              if ! grep -q " $FAKE " /proc/self/mountinfo; then
                mkdir -p "$FAKE"
                mount -t tmpfs -o context=u:object_r:sysfs_power_supply:s0,size=64k tmpfs "$FAKE" 2>/dev/null || SPOOF_ERR="current"
              fi
              if [ -z "${'$'}SPOOF_ERR" ]; then
                [ -f "$CF" ] || echo 0 > "$CF"
                printf '%s' '$sign' > "$SIGNF"
                if ! grep -q '/battery/current_now .* - tmpfs ' /proc/self/mountinfo; then
                  mount --bind "$CF" "$B/current_now" 2>/dev/null || SPOOF_ERR="current"
                fi
              fi
            fi
            echo "OK:${'$'}SPOOF_ERR"
            exit 0
        """.trimIndent()

        val (rc, out) = RootShell.execMasterMount(script)
        return if (rc == 0 && out.contains("OK:")) {
            val err = out.substringAfter("OK:").trim()
            lastMessage = when (err) {
                "status" -> "Bypass ON, status spoof failed (needs su -mm)"
                "current" -> "Bypass ON, current spoof failed (needs su -mm)"
                else -> "Bypass ON (current settles in ~10s)"
            }
            true
        } else {
            lastMessage = "Bypass write failed: ${out.ifBlank { "rc=$rc" }}"
            false
        }
    }

    @Synchronized
    fun disableBypass(): Boolean {
        val normal = readSavedNormal()
        val script = """
            B="$B"; N="$N"; ST="$ST"; FAKE="$FAKE"
            chmod 0644 "$N" 2>/dev/null
            echo "$normal" > "$N" 2>/dev/null
            n=0
            while grep -q '/battery/current_now .* - tmpfs ' /proc/self/mountinfo && [ ${'$'}n -lt 5 ]; do
              umount "$B/current_now" 2>/dev/null || break
              n=${'$'}((n + 1))
            done
            n=0
            while grep -q '/battery/status .* - tmpfs ' /proc/self/mountinfo && [ ${'$'}n -lt 5 ]; do
              umount "$ST" 2>/dev/null || break
              n=${'$'}((n + 1))
            done
            grep -q " $FAKE " /proc/self/mountinfo && umount "$FAKE" 2>/dev/null
            echo change > "$B/uevent" 2>/dev/null
            echo "OK"
            exit 0
        """.trimIndent()

        val (rc, _) = RootShell.execMasterMount(script)
        cableHist.clear()
        peakMw = 0L
        lastMessage = if (rc == 0) "Bypass OFF (restored $normal)" else "Failed to restore normal charging"
        return rc == 0
    }

    fun setStatusSpoof(enable: Boolean): Boolean {
        return if (enable) {
            val cmd = """
                if ! grep -q " $FAKE " /proc/self/mountinfo; then
                  mkdir -p "$FAKE"
                  mount -t tmpfs -o context=u:object_r:sysfs_power_supply:s0,size=64k tmpfs "$FAKE" || exit 1
                fi
                echo "Not charging" > "$FAKE/status"
                if ! grep -q '/battery/status .* - tmpfs ' /proc/self/mountinfo; then
                  mount --bind "$FAKE/status" "$ST" || exit 1
                fi
                echo change > "$B/uevent" 2>/dev/null
                exit 0
            """.trimIndent()
            RootShell.execMasterMount(cmd).first == 0
        } else {
            val cmd = """
                n=0
                while grep -q '/battery/status .* - tmpfs ' /proc/self/mountinfo && [ ${'$'}n -lt 5 ]; do
                  umount "$ST" 2>/dev/null || break
                  n=${'$'}((n + 1))
                done
                if ! grep -q '/battery/current_now .* - tmpfs ' /proc/self/mountinfo; then
                  grep -q " $FAKE " /proc/self/mountinfo && umount "$FAKE" 2>/dev/null
                fi
                echo change > "$B/uevent" 2>/dev/null
                exit 0
            """.trimIndent()
            RootShell.execMasterMount(cmd)
            true
        }
    }

    fun setCurrentSpoof(enable: Boolean, negativeSign: Boolean): Boolean {
        return if (enable) {
            val sign = if (negativeSign) "-" else ""
            val cmd = """
                if ! grep -q " $FAKE " /proc/self/mountinfo; then
                  mkdir -p "$FAKE"
                  mount -t tmpfs -o context=u:object_r:sysfs_power_supply:s0,size=64k tmpfs "$FAKE" || exit 1
                fi
                [ -f "$CF" ] || echo 0 > "$CF"
                printf '%s' '$sign' > "$SIGNF"
                if ! grep -q '/battery/current_now .* - tmpfs ' /proc/self/mountinfo; then
                  mount --bind "$CF" "$B/current_now" || exit 1
                fi
                exit 0
            """.trimIndent()
            RootShell.execMasterMount(cmd).first == 0
        } else {
            val cmd = """
                n=0
                while grep -q '/battery/current_now .* - tmpfs ' /proc/self/mountinfo && [ ${'$'}n -lt 5 ]; do
                  umount "$B/current_now" 2>/dev/null || break
                  n=${'$'}((n + 1))
                done
                if ! grep -q '/battery/status .* - tmpfs ' /proc/self/mountinfo; then
                  grep -q " $FAKE " /proc/self/mountinfo && umount "$FAKE" 2>/dev/null
                fi
                exit 0
            """.trimIndent()
            RootShell.execMasterMount(cmd)
            true
        }
    }

    /**
     * Zero-shell-call hot telemetry processing (~0.1ms in pure Kotlin + C sysfs map).
     * Never invokes dumpsys battery here so telemetry updates stay instant!
     */
    fun processFromBatched(
        prefs: PrefsStore,
        batteryCapacityPct: Int,
        map: Map<String, String>,
        statusSpoof: Boolean,
        curSpoof: Boolean
    ): BypassStatus {
        val nodeWritable = map["w"] == "1"
        var curNode = map["n"]?.toLongOrNull() ?: -1L
        var bypassOn = curNode == 0L
        var statusSpoofNow = statusSpoof
        var curSpoofNow = curSpoof
        var stStr = map["st"].orEmpty().ifBlank { "Unknown" }

        val usbOnline = map["usb_on"] == "1"
        val acOnline = map["ac_on"] == "1"
        val usbPresent = map["up_usb"] == "1"
        val usbV = map["uv"]?.toLongOrNull() ?: 0L
        val usbVMv = if (usbV > 100_000L) usbV / 1000L else usbV
        // Reliable VBUS/online check: NEVER compare raw uV against 3000 and NEVER rely on spoofed "Not charging" status!
        val plugged = usbOnline || acOnline || (usbPresent && usbVMv >= 3800L)

        val usbI = map["ui"]?.toLongOrNull() ?: 0L
        val batCur = map["bc"]?.toLongOrNull() ?: 0L
        val bmsCur = map["bm"]?.toLongOrNull()
        val cc = map["cc"]?.toLongOrNull() ?: 0L
        val isSupported = map["isw"] == "1"
        val isVal = map["isv"] == "1"
        val savedNormal = map["save"]?.toLongOrNull() ?: if (curNode > 0L) curNode else DEFAULT_NORMAL

        if (!plugged && prefs.bypassAutoUnplug && (bypassOn || statusSpoofNow || curSpoofNow)) {
            disableBypass()
            if (!prefs.bypassThresholdEnabled) {
                prefs.bypassDesired = false
            }
            bypassOn = false
            statusSpoofNow = false
            curSpoofNow = false
            curNode = savedNormal
            stStr = "Discharging"
            lastMessage = "Charger unplugged: Bypass turned OFF"
        }

        if (prefs.bypassThresholdEnabled && plugged && nodeWritable) {
            val thresh = prefs.bypassThresholdPct
            if (thresh == 0) {
                if (!bypassOn) enableBypass(prefs)
            } else {
                if (!bypassOn && batteryCapacityPct >= thresh) {
                    enableBypass(prefs)
                    lastMessage = "Threshold ${thresh}% reached: Bypass ON"
                } else if (bypassOn && batteryCapacityPct <= (thresh - 2)) {
                    disableBypass()
                    lastMessage = "Dropped below ${thresh - 2}%: resuming charge"
                }
            }
        }

        if (curSpoofNow) {
            if (bypassOn && plugged) {
                val sign = if (prefs.bypassCurrentSignNegative) "-" else ""
                val ua = usbI * 1000L
                val outVal = if (ua > 0L) "$sign$ua" else "0"
                RootShell.writeFile(CF, outVal)
            } else {
                setCurrentSpoof(false, prefs.bypassCurrentSignNegative)
            }
        }

        if (isSupported && prefs.chargeLimitEnabled) {
            val wantSuspend = batteryCapacityPct >= prefs.chargeLimitPct
            if (wantSuspend != isVal) RootShell.writeFile(INPUT_SUSPEND, if (wantSuspend) "1" else "0")
        }

        var avgCableMa = 0
        var cableW = 0f
        val vMv = if (usbV > 100_000L) usbV / 1000L else usbV
        val usbVolts = vMv / 1000f
        if (plugged && usbI > 0L && vMv > 0L) {
            cableHist.addLast(usbI)
            while (cableHist.size > 5) cableHist.removeFirst()
            avgCableMa = cableHist.average().toInt()
            val mw = (avgCableMa * vMv) / 1000L
            if (mw > peakMw) peakMw = mw
            cableW = mw / 1000f
        } else {
            cableHist.clear()
        }

        val realUa = if (curSpoofNow && bmsCur != null) bmsCur else batCur
        val realMa = if (kotlin.math.abs(realUa) > 20_000L) (realUa / 1000L).toInt() else realUa.toInt()
        val spoofMa = if (curSpoofNow) (batCur / 1000L).toInt() else null

        return BypassStatus(
            nodeAvailable = nodeWritable,
            bypassActive = bypassOn,
            chargerPlugged = plugged,
            statusSpoofMounted = statusSpoofNow,
            currentSpoofMounted = curSpoofNow,
            reportedStatus = stStr,
            realCurrentMa = realMa,
            spoofedCurrentMa = spoofMa,
            currentNodeUa = curNode,
            savedNormalUa = savedNormal,
            cableCurrentMa = avgCableMa,
            cableVoltageV = usbVolts,
            cableDrawW = cableW,
            cablePeakW = peakMw / 1000f,
            chargeCounterUah = cc,
            chargeLimitSupported = isSupported,
            chargeLimitSuspended = isVal,
            message = lastMessage
        )
    }

    fun setChargeLimitEnabled(prefs: PrefsStore, enabled: Boolean) {
        prefs.chargeLimitEnabled = enabled
        if (!enabled) RootShell.writeFile(INPUT_SUSPEND, "0")
    }

    fun applyChargeWattTier(watts: Int): Boolean {
        if (isBypassActive()) return false
        val ua = when (watts) {
            25 -> 4500000L
            33 -> 6000000L
            45 -> 8000000L
            55 -> 10000000L
            else -> 12200000L
        }
        RootShell.writeFile(SAVE, ua.toString())
        return RootShell.writeFile(N, ua.toString())
    }
}
