package com.muz.omnikit.tools.network

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.muz.omnikit.MainActivity
import com.muz.omnikit.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class WifiDropService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: WifiDropServer? = null
    private var idleWatchJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServerAndSelf(statusNote = null)
                return START_NOT_STICKY
            }

            ACTION_REGENERATE_PIN -> {
                WifiDropStateHolder.regeneratePin()
                server?.revokeAllSessions()
                refreshForegroundNotification()
                return START_NOT_STICKY
            }

            ACTION_UPDATE_NOTIFICATION -> {
                refreshForegroundNotification()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val preferredIp = intent.getStringExtra(EXTRA_PREFERRED_IP)
                startInForeground(buildNotification())
                acquireLocks()
                startServerInternal(preferredIp)
            }
        }
        return START_NOT_STICKY
    }

    private fun startServerInternal(preferredIp: String?) {
        server?.stop()
        val instance = WifiDropServer(
            context = applicationContext,
            onNotificationDirty = { refreshForegroundNotification() }
        )
        server = instance

        // Generate a fresh 4-digit PIN whenever a new hosting session starts
        val freshPin = WifiDropNetworkUtils.generatePin()
        WifiDropStateHolder.update {
            it.copy(
                pinCode = freshPin,
                lastError = null,
                lastStatusNote = null
            )
        }

        val result = instance.start(preferredIp)
        result.onSuccess { (endpoint, port) ->
            WifiDropStateHolder.update { cur ->
                cur.copy(
                    isRunning = true,
                    boundIp = endpoint.ipAddress,
                    boundInterface = endpoint.interfaceName,
                    isHotspotInterface = endpoint.isHotspot,
                    boundPort = port,
                    connectedSessionsCount = 0,
                    activeTransfer = null,
                    lastError = null,
                    lastStatusNote = null
                )
            }
            refreshForegroundNotification()
            startIdleWatchdog()
        }.onFailure { err ->
            val errKey = if (err.message == "NO_192_LAN_IP") {
                "NO_192_LAN_IP"
            } else {
                err.localizedMessage ?: "Gagal memulakan pelayan"
            }
            WifiDropStateHolder.update {
                it.copy(
                    isRunning = false,
                    boundIp = null,
                    boundInterface = null,
                    boundPort = 0,
                    lastError = errKey
                )
            }
            stopServerAndSelf(statusNote = null)
        }
    }

    private fun startIdleWatchdog() {
        idleWatchJob?.cancel()
        idleWatchJob = serviceScope.launch {
            while (isActive) {
                delay(30_000L)
                val st = WifiDropStateHolder.state.value
                val srv = server ?: break
                if (!st.isRunning) break
                if (st.autoStopEnabled && !srv.hasActiveTransfers()) {
                    val limitMs = st.autoStopMinutes * 60_000L
                    if (srv.idleMillis() >= limitMs) {
                        stopServerAndSelf(statusNote = "AUTO_STOPPED")
                        break
                    }
                }
            }
        }
    }

    private fun stopServerAndSelf(statusNote: String?) {
        idleWatchJob?.cancel()
        idleWatchJob = null
        server?.shutdown()
        server = null
        releaseLocks()

        WifiDropStateHolder.update { cur ->
            cur.copy(
                isRunning = false,
                boundIp = null,
                boundInterface = null,
                isHotspotInterface = false,
                boundPort = 0,
                activeTransfer = null,
                connectedSessionsCount = 0,
                lastStatusNote = statusNote ?: cur.lastStatusNote
            )
        }

        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun refreshForegroundNotification() {
        if (!WifiDropStateHolder.state.value.isRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val state = WifiDropStateHolder.state.value

        val stopIntent = Intent(this, WifiDropService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            201,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            202,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = state.serverUrl?.let { "Wi-Fi Drop Aktif • $it" } ?: "Memulakan Wi-Fi Drop..."
        val transfer = state.activeTransfer
        val body = if (transfer != null) {
            val dir = if (transfer.direction == TransferDirection.UPLOAD_TO_PHONE) "Terima" else "Hantar"
            "$dir: ${transfer.fileName} (${transfer.percent}%)"
        } else {
            val pinPart = if (state.pinEnabled) "PIN: ${state.pinCode}" else "Tanpa PIN"
            "$pinPart • Terima: ${state.receivedFiles.size} | Kongsi: ${state.sharedFiles.size}"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(0, "Henti & Tutup Port", stopPending)

        if (transfer != null) {
            builder.setProgress(100, transfer.percent, transfer.totalBytes <= 0L)
        }

        return builder.build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Wi-Fi Drop Pelayan Tempatan / Local Server",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Status pelayan pindahan fail Wi-Fi/Hotspot luar talian OmniKitMY"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OmniKitMY::WifiDropWakeLock")
                ?.apply { acquire(60 * 60 * 1000L) }

            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val wifiMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(wifiMode, "OmniKitMY::WifiDropWifiLock")?.apply { acquire() }
        } catch (_: Exception) {
            // Continue gracefully if device restricts locks
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
    }

    override fun onDestroy() {
        idleWatchJob?.cancel()
        server?.shutdown()
        server = null
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "omnikit_wifidrop_channel"
        private const val NOTIFICATION_ID = 9051

        const val ACTION_START = "com.muz.omnikit.action.WIFIDROP_START"
        const val ACTION_STOP = "com.muz.omnikit.action.WIFIDROP_STOP"
        const val ACTION_REGENERATE_PIN = "com.muz.omnikit.action.WIFIDROP_REGEN_PIN"
        const val ACTION_UPDATE_NOTIFICATION = "com.muz.omnikit.action.WIFIDROP_UPDATE_NOTIF"
        const val EXTRA_PREFERRED_IP = "extra_preferred_ip"

        fun startServer(context: Context, preferredIp: String? = null) {
            val intent = Intent(context, WifiDropService::class.java).apply {
                action = ACTION_START
                if (!preferredIp.isNullOrBlank()) {
                    putExtra(EXTRA_PREFERRED_IP, preferredIp)
                }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopServer(context: Context) {
            val intent = Intent(context, WifiDropService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun regeneratePin(context: Context) {
            if (!WifiDropStateHolder.state.value.isRunning) {
                WifiDropStateHolder.regeneratePin()
                return
            }
            val intent = Intent(context, WifiDropService::class.java).apply {
                action = ACTION_REGENERATE_PIN
            }
            runCatching { context.startService(intent) }
        }

        fun refreshNotification(context: Context) {
            if (!WifiDropStateHolder.state.value.isRunning) return
            val intent = Intent(context, WifiDropService::class.java).apply {
                action = ACTION_UPDATE_NOTIFICATION
            }
            runCatching { context.startService(intent) }
        }
    }
}
