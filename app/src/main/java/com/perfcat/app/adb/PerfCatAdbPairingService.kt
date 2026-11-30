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
import android.os.IBinder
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
 * - Discovers `_adb-tls-pairing._tcp` on this device via NsdManager while the user opens
 *   Developer Options -> Wireless Debugging -> "Pair device with pairing code".
 * - Updates the notification with a RemoteInput box so the user enters the 6-digit code
 *   without dismissing Android's pairing dialog.
 * - Uses PerfCat's own RSA identity (`perfcat`) and dedicated notification ID `109`
 *   so it never conflicts with Shizuku.
 */
@RequiresApi(Build.VERSION_CODES.R)
class PerfCatAdbPairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var adbMdns: PerfCatAdbMdns? = null
    @Volatile private var searching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL,
                "PerfCat Wireless ADB Pairing",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                setShowBadge(false)
                setAllowBubbles(false)
                description = "Discovers local Wireless Debugging pairing service and accepts 6-digit pairing code"
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = when (intent?.action) {
            ACTION_START -> {
                startSearch()
                buildSearchingNotification()
            }
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(REMOTE_INPUT_KEY)?.toString()?.trim().orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, -1)
                if (port in 1..65535 && code.isNotEmpty()) {
                    performPairing(code, port)
                    buildWorkingNotification("Pairing with 127.0.0.1:$port...")
                } else {
                    startSearch()
                    buildSearchingNotification()
                }
            }
            ACTION_START_DAEMON -> {
                stopSearch()
                PerfCatWirelessStarter.startWirelessAsync(this) { ok, msg ->
                    postResultNotification(
                        title = if (ok) "PerfCat Wireless ADB Active" else "Wireless ADB Start Failed",
                        text = msg,
                        showStartAction = !ok
                    )
                    stopForeground(STOP_FOREGROUND_DETACH)
                    stopSelf()
                }
                buildWorkingNotification("Connecting to Wireless Debugging & starting PerfCat daemon...")
            }
            ACTION_STOP -> {
                stopSearch()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }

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
        return START_REDELIVER_INTENT
    }

    private fun startSearch() {
        if (searching) return
        searching = true
        _isSearching.value = true
        _discoveredPairingPort.value = -1
        adbMdns = PerfCatAdbMdns(this, PerfCatAdbMdns.TLS_PAIRING) { port ->
            Log.i(TAG, "Discovered pairing service on port $port")
            _discoveredPairingPort.value = port
            if (port in 1..65535) {
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildInputNotification(port))
            }
        }.apply { start() }
    }

    private fun stopSearch() {
        if (!searching) return
        searching = false
        _isSearching.value = false
        adbMdns?.stop()
        adbMdns = null
    }

    private fun performPairing(code: String, port: Int) {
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
                handlePairResult(ok, null)
            }.onFailure { err ->
                handlePairResult(false, err)
            }
        }
    }

    private fun handlePairResult(success: Boolean, error: Throwable?) {
        stopSearch()
        stopForeground(STOP_FOREGROUND_REMOVE)
        val title = if (success) "PerfCat Pairing Succeeded!" else "PerfCat Pairing Failed"
        val text = if (success) {
            "Paired as 'perfcat'. Tap 'Start PerfCat ADB' below or return to PerfCat."
        } else {
            when (error) {
                is PerfCatInvalidPairingCodeException -> "Wrong 6-digit pairing code. Re-open 'Pair device with pairing code' and try again."
                is ConnectException -> "Pairing port closed. Keep the pairing code dialog open while submitting."
                is PerfCatAdbKeyException -> "Android KeyStore error: ${error.cause?.message}"
                else -> error?.message ?: "Pairing handshake failed"
            }
        }
        postResultNotification(title, text, showStartAction = success)
        stopSelf()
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
            .setContentTitle("Searching for Wireless Debugging pairing...")
            .setContentText("Open Developer Options -> Wireless Debugging -> Pair device with pairing code")
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
    }

    private fun buildInputNotification(port: Int): Notification {
        val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
            .setLabel("6-digit pairing code")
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
        val stopPi = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, PerfCatAdbPairingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentTitle("Pairing service found (port $port)")
            .setContentText("Tap 'Enter pairing code' below and submit the 6-digit code shown on screen")
            .addAction(replyAction)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
    }

    private fun buildWorkingNotification(msg: String): Notification {
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_bypass_tile)
            .setContentTitle("PerfCat Wireless ADB")
            .setContentText(msg)
            .setOngoing(true)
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
