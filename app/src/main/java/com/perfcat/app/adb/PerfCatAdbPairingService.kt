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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.ConnectException

/**
 * Shizuku-style on-device Wireless Debugging pairing notification service:
 * - Posts foreground notification FIRST, then starts mDNS discovery (eliminating any race overwrite).
 * - Immediately updates notification to "Pairing service found" with inline RemoteInput "Enter pairing code"
 *   the moment Android's "Pair device with pairing code" dialog opens.
 * - After pairing succeeds as `perfcat`, automatically connects to `_adb-tls-connect._tcp` and starts
 *   PerfCat's non-conflicting local ADB daemon (port 47891..47899).
 */
@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbPairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var adbMdns: PerfCatAdbMdns? = null
    @Volatile private var searching = false
    @Volatile private var currentPort = -1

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
                val initNotif = if (searching && currentPort in 1..65535) {
                    buildInputNotification(currentPort)
                } else {
                    buildSearchingNotification()
                }
                enterForeground(initNotif)
                restartSearch()
            }
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(REMOTE_INPUT_KEY)?.toString()?.trim().orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, currentPort)
                if (port in 1..65535 && code.isNotEmpty()) {
                    enterForeground(buildWorkingNotification("Pairing..."))
                    performPairing(code, port)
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
                            showStartAction = !ok
                        )
                        stopSelf()
                    }
                }
            }
            ACTION_STOP -> {
                stopSearch()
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
        currentPort = -1
        _isSearching.value = true
        _discoveredPairingPort.value = -1

        adbMdns = PerfCatAdbMdns(this, PerfCatAdbMdns.TLS_PAIRING) { port ->
            Log.i(TAG, "Pairing service port update: $port")
            currentPort = port
            _discoveredPairingPort.value = port
            mainHandler.post {
                if (!searching) return@post
                val nm = getSystemService(NotificationManager::class.java)
                if (port in 1..65535) {
                    nm.notify(NOTIFICATION_ID, buildInputNotification(port))
                } else {
                    nm.notify(NOTIFICATION_ID, buildSearchingNotification())
                }
            }
        }.apply { start() }
    }

    private fun stopSearch() {
        searching = false
        currentPort = -1
        _isSearching.value = false
        _discoveredPairingPort.value = -1
        adbMdns?.stop()
        adbMdns = null
    }

    private fun performPairing(code: String, port: Int) {
        stopSearch()
        scope.launch {
            val key = try {
                PerfCatAdbKey(this@PerfCatAdbPairingService, "perfcat")
            } catch (e: Throwable) {
                handlePairResult(false, PerfCatAdbKeyException(e))
                return@launch
            }
            runCatching {
                PerfCatAdbPairingClient("127.0.0.1", port, code, key).use { it.start() }
            }.onSuccess { ok ->
                if (ok) {
                    // Auto-start PerfCat ADB right away so user doesn't even have to switch back!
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
                                    showStartAction = false
                                )
                            } else {
                                postResultNotification(
                                    title = "Pairing successful",
                                    text = "Paired as 'perfcat'. Tap 'Start PerfCat ADB' below or open PerfCat.",
                                    showStartAction = true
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
            stopSearch()
            stopForeground(STOP_FOREGROUND_REMOVE)
            val title = if (success) "Pairing successful" else "Pairing failed"
            val text = if (success) {
                "Paired as 'perfcat'. Tap 'Start PerfCat ADB' below."
            } else {
                when (error) {
                    is PerfCatInvalidPairingCodeException -> "Pairing code is wrong. Re-open 'Pair device with pairing code' and try again."
                    is ConnectException -> "Cannot connect to pairing port. Keep the code dialog open while submitting."
                    is PerfCatAdbKeyException -> "KeyStore error: ${error.cause?.message}"
                    else -> error?.message ?: "Pairing failed"
                }
            }
            postResultNotification(title, text, showStartAction = success)
            stopSelf()
        }
    }

    private fun postResultNotification(title: String, text: String, showStartAction: Boolean) {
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
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, builder.build())
    }

    private fun buildSearchingNotification(): Notification {
        val stopPi = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, PerfCatAdbPairingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentTitle("Searching for pairing service")
            .addAction(Notification.Action.Builder(null, "Stop searching", stopPi).build())
            .build()
    }

    private fun buildInputNotification(port: Int): Notification {
        val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
            .setLabel("Pairing code")
            .build()
        val replyIntent = Intent(this, PerfCatAdbPairingService::class.java)
            .setAction(ACTION_REPLY)
            .putExtra(EXTRA_PORT, port)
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

        private const val ACTION_START = "com.perfcat.app.ADB_PAIR_START"
        private const val ACTION_STOP = "com.perfcat.app.ADB_PAIR_STOP"
        private const val ACTION_REPLY = "com.perfcat.app.ADB_PAIR_REPLY"
        private const val ACTION_START_DAEMON = "com.perfcat.app.ADB_PAIR_START_DAEMON"
        private const val REMOTE_INPUT_KEY = "perfcat_pairing_code"
        private const val EXTRA_PORT = "perfcat_pairing_port"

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
