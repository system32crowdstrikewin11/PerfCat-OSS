package com.perfcat.app.adb

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import com.perfcat.app.R
import com.perfcat.app.root.AdbBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.SocketException

/**
 * Shizuku-style on-device Wireless Debugging pairing notification service:
 * - Auto-discovers `_adb-tls-pairing._tcp` port + local host IP via `PerfCatAdbMdns`.
 * - Pops inline RemoteInput "Enter pairing code" notification.
 * - Connects across `127.0.0.1`, resolved Wi-Fi IP, and `::1` so bind-address differences never cause `ECONNREFUSED`.
 * - Keeps mDNS alive until pairing connects so if Android rotates the ephemeral pairing port while pulling down
 *   the notification shade, it automatically retries the latest discovered port.
 */
@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbPairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var adbMdns: PerfCatAdbMdns? = null
    @Volatile private var searching = false
    @Volatile private var currentEndpoint: ResolvedAdbEndpoint? = null
    @Volatile private var lastFailedTarget: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL,
                "Wireless Debugging Pairing",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                setShowBadge(false)
                setAllowBubbles(false)
                description = "Auto-detects local Wireless Debugging pairing port and lets you enter the pairing code"
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val netCheck = PerfCatAdbPorts.checkNetworkSocketAccess(this)
                if (!netCheck.allowed) {
                    postResultNotification(
                        title = "Network Access Blocked",
                        text = "${netCheck.reason} Open PerfCat App Info -> Mobile data & Wi-Fi -> Allow network access.",
                        showStartAction = false,
                        showRetryAction = true
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                val cur = currentEndpoint
                val initNotif = if (cur != null && PerfCatAdbPorts.isUsable(cur.port)) {
                    buildInputNotification(cur)
                } else {
                    buildSearchingNotification()
                }
                enterForeground(initNotif)
                restartSearch()
            }
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(REMOTE_INPUT_KEY)?.toString()?.trim().orEmpty()
                val cur = currentEndpoint
                val port = intent.getIntExtra(EXTRA_PORT, cur?.port ?: -1)
                val host = intent.getStringExtra(EXTRA_HOST) ?: cur?.host ?: "127.0.0.1"
                if (PerfCatAdbPorts.isUsable(port) && code.isNotEmpty()) {
                    enterForeground(buildWorkingNotification("Pairing..."))
                    performPairing(code, host, port)
                } else {
                    enterForeground(buildSearchingNotification())
                    restartSearch()
                }
            }
            ACTION_START_DAEMON -> {
                stopSearch()
                enterForeground(buildWorkingNotification("Starting PerfCat Wireless ADB..."))
                PerfCatWirelessStarter.startWirelessAsync(this) { ok, msg ->
                    mainHandler.post {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        postResultNotification(
                            title = if (ok) "PerfCat Wireless ADB Running" else "Wireless ADB Start Failed",
                            text = msg,
                            showStartAction = !ok,
                            showRetryAction = false
                        )
                        stopSelf()
                    }
                }
            }
            ACTION_STOP -> {
                stopSearch(clearSavedEndpoint = true)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
        return START_REDELIVER_INTENT
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSearch()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun enterForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "startForeground failed", e)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun restartSearch() {
        stopSearch()
        searching = true
        currentEndpoint = null
        _isSearching.value = true
        _discoveredPairingPort.value = -1

        adbMdns = PerfCatAdbMdns(this, PerfCatAdbMdns.TLS_PAIRING, onEndpointChanged = { ep ->
            Log.i(TAG, "Pairing service endpoint update: $ep")
            currentEndpoint = ep
            _discoveredPairingPort.value = ep?.port ?: -1
            mainHandler.post {
                if (!searching) return@post
                val nm = getSystemService(NotificationManager::class.java)
                if (ep != null && PerfCatAdbPorts.isUsable(ep.port)) {
                    nm.notify(NOTIFICATION_ID, buildInputNotification(ep))
                } else {
                    nm.notify(NOTIFICATION_ID, buildSearchingNotification())
                }
            }
        }, onDiag = { d ->
            mainHandler.post {
                if (searching && currentEndpoint == null) {
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, buildSearchingNotification(d))
                }
            }
        }).apply { start() }
    }

    private fun stopSearch(clearSavedEndpoint: Boolean = false) {
        searching = false
        if (clearSavedEndpoint) {
            currentEndpoint = null
            _discoveredPairingPort.value = -1
        }
        _isSearching.value = false
        adbMdns?.stop()
        adbMdns = null
    }

    private fun performPairing(code: String, initialHost: String, initialPort: Int) {
        scope.launch {
            val key = try {
                PerfCatAdbKey(this@PerfCatAdbPairingService, "perfcat")
            } catch (e: Throwable) {
                handlePairResult(false, PerfCatAdbKeyException(e))
                return@launch
            }

            lastFailedTarget = "$initialHost:$initialPort"
            val fallbacks = listOf(initialHost, AdbBridge.getLocalWifiIp(), "127.0.0.1", "::1")
            var attemptRes = runCatching {
                PerfCatAdbPairingClient(initialHost, initialPort, code, key, fallbacks).use { it.start() }
            }

            // If initialPort refused connection, check if mDNS updated to a newer pairing port right as the shade opened
            if (attemptRes.isFailure) {
                val latest = currentEndpoint
                if (latest != null && PerfCatAdbPorts.isUsable(latest.port) && latest.port != initialPort) {
                    attemptRes = runCatching {
                        PerfCatAdbPairingClient(latest.host, latest.port, code, key, listOf(latest.host) + fallbacks).use { it.start() }
                    }
                }
            }

            stopSearch(clearSavedEndpoint = false)
            attemptRes.onSuccess { ok ->
                if (ok) {
                    try { com.perfcat.app.PerfCatApp.instance.prefs.adbPairedOnce = true } catch (_: Throwable) {}
                    mainHandler.post {
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION_ID, buildWorkingNotification("Paired! Starting PerfCat ADB..."))
                    }
                    PerfCatWirelessStarter.startWirelessAsync(this@PerfCatAdbPairingService) { started, msg ->
                        mainHandler.post {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            if (started) {
                                postResultNotification(
                                    title = "Pairing & Wireless ADB Ready!",
                                    text = msg,
                                    showStartAction = false,
                                    showRetryAction = false
                                )
                            } else {
                                postResultNotification(
                                    title = "Pairing successful",
                                    text = "Paired as 'perfcat'. Tap 'Start PerfCat ADB' below or open PerfCat.",
                                    showStartAction = true,
                                    showRetryAction = false
                                )
                            }
                            stopSelf()
                        }
                    }
                } else {
                    handlePairResult(false, null)
                }
            }.onFailure { err ->
                handlePairResult(false, err)
            }
        }
    }

    private fun handlePairResult(success: Boolean, error: Throwable?) {
        mainHandler.post {
            stopSearch(clearSavedEndpoint = false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            val title = if (success) "Pairing successful" else "Pairing failed"
            val text = if (success) {
                "Paired as 'perfcat'. Tap 'Start PerfCat ADB' below."
            } else {
                when (error) {
                    is PerfCatInvalidPairingCodeException -> "Pairing code is wrong. Re-open 'Pair device with pairing code' and try again."
                    is PerfCatPairingStageException -> "${error.message}\n(target $lastFailedTarget — if the connect failed the port closed; keep the 'Pair with code' dialog open)"
                    is SocketException -> "Port $lastFailedTarget: ${error.javaClass.simpleName}: ${error.message}"
                    is PerfCatAdbKeyException -> "KeyStore error: ${error.cause?.message}"
                    else -> error?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "Pairing failed (device rejected pairing)"
                }
            }
            postResultNotification(title, text, showStartAction = success, showRetryAction = !success)
            stopSelf()
        }
    }

    private fun postResultNotification(
        title: String,
        text: String,
        showStartAction: Boolean,
        showRetryAction: Boolean
    ) {
        val builder = Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        if (showStartAction) {
            val startPi = PendingIntent.getForegroundService(
                this,
                REQ_START_DAEMON,
                Intent(this, PerfCatAdbPairingService::class.java).setAction(ACTION_START_DAEMON),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, "Start PerfCat ADB", startPi).build())
        }
        if (showRetryAction) {
            val retryPi = PendingIntent.getForegroundService(
                this,
                REQ_RETRY,
                Intent(this, PerfCatAdbPairingService::class.java).setAction(ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(Notification.Action.Builder(null, "Retry", retryPi).build())
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, builder.build())
    }

    private fun buildSearchingNotification(detail: String? = null): Notification {
        val stopPi = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, PerfCatAdbPairingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentTitle("Searching for pairing service")
            .apply { if (detail != null) setContentText(detail) }
            .addAction(Notification.Action.Builder(null, "Stop searching", stopPi).build())
            .build()
    }

    private fun buildInputNotification(ep: ResolvedAdbEndpoint): Notification {
        val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
            .setLabel("Pairing code")
            .build()
        val replyIntent = Intent(this, PerfCatAdbPairingService::class.java)
            .setAction(ACTION_REPLY)
            .putExtra(EXTRA_PORT, ep.port)
            .putExtra(EXTRA_HOST, ep.host)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPi = PendingIntent.getForegroundService(this, REQ_REPLY, replyIntent, flags)
        val replyAction = Notification.Action.Builder(null, "Enter pairing code", replyPi)
            .addRemoteInput(remoteInput)
            .build()
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentTitle("Pairing service found")
            .addAction(replyAction)
            .build()
    }

    private fun buildWorkingNotification(msg: String): Notification {
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentTitle(msg)
            .build()
    }

    override fun onDestroy() {
        stopSearch()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val NOTIFICATION_CHANNEL = "perfcat_adb_pairing"
        private const val TAG = "PerfCatAdbPairSvc"
        private const val NOTIFICATION_ID = 109
        private const val REQ_REPLY = 1091
        private const val REQ_STOP = 1092
        private const val REQ_START_DAEMON = 1093
        private const val REQ_RETRY = 1094

        private const val ACTION_START = "com.perfcat.app.ADB_PAIR_START"
        private const val ACTION_STOP = "com.perfcat.app.ADB_PAIR_STOP"
        private const val ACTION_REPLY = "com.perfcat.app.ADB_PAIR_REPLY"
        private const val ACTION_START_DAEMON = "com.perfcat.app.ADB_PAIR_START_DAEMON"
        private const val REMOTE_INPUT_KEY = "perfcat_pairing_code"
        private const val EXTRA_PORT = "perfcat_pairing_port"
        private const val EXTRA_HOST = "perfcat_pairing_host"

        private val _isSearching = MutableStateFlow(false)
        val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

        private val _discoveredPairingPort = MutableStateFlow(-1)
        val discoveredPairingPort: StateFlow<Int> = _discoveredPairingPort.asStateFlow()

        fun startSearching(context: Context) {
            val intent = Intent(context, PerfCatAdbPairingService::class.java).setAction(ACTION_START)
            try {
                context.startForegroundService(intent)
            } catch (e: Throwable) {
                Log.e(TAG, "startForegroundService failed", e)
                try { context.startService(intent) } catch (_: Throwable) {}
            }
        }

        fun stopSearching(context: Context) {
            _isSearching.value = false
            try {
                context.startService(Intent(context, PerfCatAdbPairingService::class.java).setAction(ACTION_STOP))
            } catch (_: Throwable) {}
        }
    }
}
