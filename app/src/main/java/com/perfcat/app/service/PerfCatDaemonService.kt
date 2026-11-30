package com.perfcat.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.perfcat.app.PerfCatApp
import com.perfcat.app.R
import com.perfcat.app.root.BypassController
import com.perfcat.app.root.DeviceCaps
import com.perfcat.app.root.NativeBridge
import com.perfcat.app.root.RootShell
import com.perfcat.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class DaemonStatus(
    val running: Boolean = false,
    val startedAtMs: Long = 0L,
    val lastCheckMs: Long = 0L,
    val checkCount: Long = 0L,
    val driftFixes: Int = 0,
    val rootOk: Boolean = false,
    val nativeEngineOk: Boolean = false,
    val chargerPlugged: Boolean = false,
    val bypassActive: Boolean = false,
    val bypassArmed: Boolean = false,
    val chargeLimitSuspended: Boolean = false,
    val lastEvent: String = "Stopped"
)

/**
 * Persistent background foreground daemon for PerfCat:
 * - Kept alive via an ongoing low-priority notification so Android does not kill it.
 * - Continuously verifies service health (root + Native C engine heartbeat).
 * - Guards Bypass Charging in the background: if `constant_charge_current` or spoofs get
 *   changed/reverted accidentally (or by vendor thermal/charger HAL), automatically brings
 *   them back ONLY when charging is available.
 * - Restores normal charging when unplugged and arms bypass until charger reconnects.
 * - Enforces Charging Limit (`input_suspend`) even when the PerfCat UI is closed.
 */
class PerfCatDaemonService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app get() = PerfCatApp.instance
    private var watchdogJob: Job? = null
    private var receiverRegistered = false

    @Volatile private var androidPlugged: Boolean = false
    @Volatile private var androidBatPct: Int = -1
    @Volatile private var wasPluggedLastTick: Boolean = false
    @Volatile private var lastNotifSummary: String = ""

    private var startedAtMs: Long = 0L
    private var checkCount: Long = 0L
    private var driftFixes: Int = 0
    private var lastEvent: String = "Daemon starting..."

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    val lvl = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    androidPlugged = plugged
                    if (lvl >= 0) androidBatPct = (lvl * 100) / scale
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    androidPlugged = true
                    scope.launch { runGuardTick(reason = "power_connected") }
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    androidPlugged = false
                    scope.launch {
                        runGuardTick(reason = "power_disconnected")
                        app.repository.triggerImmediateRefresh()
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startedAtMs = System.currentTimeMillis()
        startForegroundNotif("Initializing daemon & health checks...", bypassActiveOrArmed = false)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        val sticky = ContextCompat.registerReceiver(this, powerReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        sticky?.let {
            androidPlugged = it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val lvl = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (lvl >= 0) androidBatPct = (lvl * 100) / scale
        }

        startWatchdog()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_DAEMON -> {
                app.prefs.daemonEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DISABLE_BYPASS -> {
                app.prefs.bypassDesired = false
                app.prefs.bypassThresholdEnabled = false
                scope.launch {
                    BypassController.disableBypass()
                    lastEvent = "Bypass disabled from notification"
                    runGuardTick(reason = "notif_disable")
                    app.repository.triggerImmediateRefresh()
                }
                return START_STICKY
            }
            ACTION_CHECK_NOW -> {
                scope.launch {
                    runGuardTick(reason = "manual_check")
                    app.repository.triggerImmediateRefresh()
                }
                return START_STICKY
            }
        }

        if (!app.prefs.daemonEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch { runGuardTick(reason = "sync") }
        return START_STICKY
    }

    override fun onDestroy() {
        watchdogJob?.cancel()
        scope.cancel()
        if (receiverRegistered) {
            try { unregisterReceiver(powerReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        _status.value = _status.value.copy(running = false, lastEvent = "Daemon stopped")
        super.onDestroy()
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive) {
                runGuardTick(reason = "poll")
                delay(2500L)
            }
        }
    }

    @Synchronized
    private fun runGuardTick(reason: String) {
        val prefs = app.prefs
        val now = System.currentTimeMillis()
        checkCount++

        val duchampRootOk = DeviceCaps.canUseDuchampFeatures()
        val nativeOk = NativeBridge.isUsingNative()
        if (!duchampRootOk) {
            lastEvent = "Disabled (requires Root + duchamp)"
            publishStatus(now, false, false, androidPlugged, false, false, false)
            stopSelf()
            return
        }

        // Fast pure-C sysfs reads (<0.8ms total, zero shell forks!)
        val curNode = RootShell.readFile("/sys/class/power_supply/battery/constant_charge_current").toLongOrNull() ?: -1L
        val batCap = RootShell.readFile("/sys/class/power_supply/battery/capacity").toIntOrNull()
            ?: androidBatPct.takeIf { it >= 0 } ?: 0
        val usbOnRaw = RootShell.readFile("/sys/class/power_supply/usb/online").trim()
        val acOnRaw = RootShell.readFile("/sys/class/power_supply/ac/online").trim()
        val usbOn = usbOnRaw == "1"
        val acOn = acOnRaw == "1"
        val usbPresent = RootShell.readFile("/sys/class/power_supply/usb/present").trim() == "1"
        val usbVoltRaw = RootShell.readFile("/sys/class/power_supply/usb/voltage_now").toLongOrNull() ?: 0L
        val usbVoltMv = if (usbVoltRaw > 100_000L) usbVoltRaw / 1000L else usbVoltRaw
        val hasSysfsPlug = usbOnRaw.isNotEmpty() || acOnRaw.isNotEmpty()

        // Hardware sysfs is ground truth when readable (never fooled by stale Android sticky broadcast or spoofed "Not charging" status!)
        val plugged = if (reason == "power_disconnected" && !usbOn && !acOn && usbVoltMv < 3800L) {
            false
        } else if (hasSysfsPlug) {
            usbOn || acOn || (usbPresent && usbVoltMv >= 3800L)
        } else {
            androidPlugged
        }

        var bypassActive = curNode == 0L
        var bypassPolicyArmed = prefs.bypassDesired || prefs.bypassThresholdEnabled

        // === 1. BYPASS CHARGING DRIFT GUARD (ONLY WHEN CHARGING IS AVAILABLE!) ===
        if (bypassPolicyArmed) {
            if (plugged) {
                val shouldEngage = when {
                    prefs.bypassDesired -> true
                    prefs.bypassThresholdEnabled -> {
                        val thresh = prefs.bypassThresholdPct
                        when {
                            thresh == 0 -> true
                            batCap >= thresh -> true
                            batCap <= (thresh - 2) -> false
                            else -> bypassActive
                        }
                    }
                    else -> false
                }

                if (shouldEngage) {
                    if (curNode != 0L) {
                        val wasAlreadyPlugged = wasPluggedLastTick && reason == "poll"
                        val ok = BypassController.enableBypass(prefs, skipPlugCheck = true)
                        if (ok) {
                            bypassActive = true
                            if (wasAlreadyPlugged) {
                                driftFixes++
                                lastEvent = "Drift fixed: restored bypass (node reverted to $curNode)"
                            } else {
                                lastEvent = "Charger connected: Bypass enabled"
                            }
                        } else {
                            lastEvent = BypassController.lastMessage
                        }
                    } else {
                        // Node is 0 — verify spoofs & keep current spoof live in background!
                        val mountInfo = RootShell.readFile("/proc/1/mountinfo")
                        val statusMounted = mountInfo.contains("/battery/status ") && mountInfo.contains(" - tmpfs ")
                        val curMounted = mountInfo.contains("/battery/current_now ") && mountInfo.contains(" - tmpfs ")

                        if (prefs.bypassSpoofStatus && !statusMounted) {
                            if (BypassController.setStatusSpoof(true)) {
                                driftFixes++
                                lastEvent = "Restored 'Not charging' status spoof"
                            }
                        }
                        if (prefs.bypassSpoofCurrent) {
                            if (!curMounted) {
                                BypassController.setCurrentSpoof(true, prefs.bypassCurrentSignNegative)
                            }
                            val usbI = RootShell.readFile("/sys/class/power_supply/usb/input_current_now").toLongOrNull() ?: 0L
                            val sign = if (prefs.bypassCurrentSignNegative) "-" else ""
                            val ua = usbI * 1000L
                            RootShell.writeFile("/dev/fakebat/current_now", if (ua > 0L) "$sign$ua" else "0")
                        }
                        if (reason == "manual_check") lastEvent = "Health OK · Bypass verified (node=0)"
                    }
                } else if (bypassActive) {
                    BypassController.disableBypass()
                    bypassActive = false
                    lastEvent = "Below threshold band ($batCap%): resumed normal charge"
                }
            } else {
                // Charger is UNPLUGGED -> turn off bypass immediately & unmount all spoofs!
                val mnt = RootShell.readFile("/proc/1/mountinfo")
                val anySpoof = mnt.contains(" - tmpfs ") && (mnt.contains("/battery/status ") || mnt.contains("/battery/current_now "))
                if ((bypassActive || anySpoof) && prefs.bypassAutoUnplug) {
                    BypassController.disableBypass()
                    if (!prefs.bypassThresholdEnabled) {
                        prefs.bypassDesired = false
                        bypassPolicyArmed = false
                    }
                    bypassActive = false
                    lastEvent = if (prefs.bypassThresholdEnabled) "Unplugged: Bypass OFF (threshold armed)" else "Unplugged: Bypass turned OFF"
                } else if (reason == "manual_check" || reason == "power_disconnected") {
                    lastEvent = "Unplugged · Waiting for charger"
                }
            }
        } else {
            // Even if policy was already cleared, ensure no leftover node=0 or tmpfs spoof remains while unplugged
            if (!plugged && prefs.bypassAutoUnplug && bypassActive) {
                BypassController.disableBypass()
                bypassActive = false
                lastEvent = "Unplugged: restored normal charging"
            } else if (reason == "manual_check") {
                lastEvent = "Health OK · Daemon active (${if (nativeOk) "Native C" else "Shell"})"
            }
        }

        // === 2. CHARGING LIMIT GUARD (input_suspend) ===
        var limitSuspended = false
        if (prefs.chargeLimitEnabled) {
            val isVal = RootShell.readFile("/sys/class/power_supply/battery/input_suspend")
            if (isVal == "0" || isVal == "1") {
                val wantSuspend = plugged && batCap >= prefs.chargeLimitPct
                val currentlySuspended = isVal == "1"
                if (wantSuspend != currentlySuspended) {
                    RootShell.writeFile("/sys/class/power_supply/battery/input_suspend", if (wantSuspend) "1" else "0")
                    if (wantSuspend) lastEvent = "Charge limit ${prefs.chargeLimitPct}% reached: input suspended"
                }
                limitSuspended = wantSuspend
            }
        }

        wasPluggedLastTick = plugged
        publishStatus(now, true, nativeOk, plugged, bypassActive, bypassPolicyArmed, limitSuspended)
    }

    private fun publishStatus(
        nowMs: Long,
        rootOk: Boolean,
        nativeOk: Boolean,
        plugged: Boolean,
        bypassActive: Boolean,
        bypassArmed: Boolean,
        limitSuspended: Boolean
    ) {
        _status.value = DaemonStatus(
            running = true,
            startedAtMs = startedAtMs,
            lastCheckMs = nowMs,
            checkCount = checkCount,
            driftFixes = driftFixes,
            rootOk = rootOk,
            nativeEngineOk = nativeOk,
            chargerPlugged = plugged,
            bypassActive = bypassActive,
            bypassArmed = bypassArmed,
            chargeLimitSuspended = limitSuspended,
            lastEvent = lastEvent
        )

        val summary = when {
            !rootOk -> "Root required · Grant su to enable guard"
            bypassActive && driftFixes > 0 -> "Bypass Active · Guarded ($driftFixes drift fixes)"
            bypassActive -> "Bypass Active · Guarding charging node"
            bypassArmed && !plugged -> "Bypass Armed · Waiting for charger"
            bypassArmed && plugged -> "Charging to threshold · Guard active"
            limitSuspended -> "Charge Limit active · Input suspended"
            else -> "Service Healthy · ${if (nativeOk) "Native C Engine" else "Shell Mode"}"
        }
        val showDisableAction = bypassActive || bypassArmed
        val key = "$summary|$showDisableAction"
        if (key != lastNotifSummary) {
            lastNotifSummary = key
            updateNotification(summary, showDisableAction)
        }
    }

    private fun buildNotification(summary: String, bypassActiveOrArmed: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "PerfCat Background Daemon", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    description = "Keeps PerfCat's background health & bypass charging guard alive"
                }
            )
        }

        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val checkPi = PendingIntent.getService(
            this, 1, Intent(this, PerfCatDaemonService::class.java).apply { action = ACTION_CHECK_NOW },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder
            .setContentTitle("PerfCat Daemon")
            .setContentText(summary)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Check Now", checkPi).build())

        if (bypassActiveOrArmed) {
            val disPi = PendingIntent.getService(
                this, 2, Intent(this, PerfCatDaemonService::class.java).apply { action = ACTION_DISABLE_BYPASS },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, "Disable Bypass", disPi).build())
        } else {
            val stopPi = PendingIntent.getService(
                this, 3, Intent(this, PerfCatDaemonService::class.java).apply { action = ACTION_STOP_DAEMON },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
        }

        return builder.build()
    }

    private fun startForegroundNotif(summary: String, bypassActiveOrArmed: Boolean) {
        val notif = buildNotification(summary, bypassActiveOrArmed)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(summary: String, bypassActiveOrArmed: Boolean) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification(summary, bypassActiveOrArmed))
        } catch (e: Throwable) {
            Log.w(TAG, "Notification update failed", e)
        }
    }

    companion object {
        private const val TAG = "PerfCatDaemon"
        private const val CHANNEL_ID = "perfcat_daemon"
        private const val NOTIF_ID = 102

        const val ACTION_CHECK_NOW = "com.perfcat.app.DAEMON_CHECK_NOW"
        const val ACTION_DISABLE_BYPASS = "com.perfcat.app.DAEMON_DISABLE_BYPASS"
        const val ACTION_STOP_DAEMON = "com.perfcat.app.DAEMON_STOP"

        private val _status = MutableStateFlow(DaemonStatus())
        val status: StateFlow<DaemonStatus> = _status.asStateFlow()

        fun sync(context: Context) {
            val prefs = PerfCatApp.instance.prefs
            val intent = Intent(context, PerfCatDaemonService::class.java)
            if (prefs.daemonEnabled && DeviceCaps.canUseDuchampFeatures()) {
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (e: Throwable) {
                    Log.e(TAG, "Failed to start PerfCatDaemonService", e)
                }
            } else {
                context.stopService(intent)
            }
        }

        fun triggerCheck(context: Context) {
            if (!PerfCatApp.instance.prefs.daemonEnabled) return
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, PerfCatDaemonService::class.java).apply {
                        action = ACTION_CHECK_NOW
                    }
                )
            } catch (_: Throwable) {}
        }
    }
}
