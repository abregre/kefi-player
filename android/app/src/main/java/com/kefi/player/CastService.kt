package com.kefi.player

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
import androidx.core.app.NotificationManagerCompat

class CastService : Service() {

    interface ActionListener {
        fun onTogglePlayPause()
        fun onNext()
        fun onPrevious()
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureChannel(this)
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> onActionListener?.onTogglePlayPause()
            ACTION_NEXT -> onActionListener?.onNext()
            ACTION_PREVIOUS -> onActionListener?.onPrevious()
            ACTION_STOP -> {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE -> {
                if (intent.hasExtra(EXTRA_TITLE)) {
                    lastTitle = intent.getStringExtra(EXTRA_TITLE)
                }
                if (intent.hasExtra(EXTRA_IS_PLAYING)) {
                    lastIsPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, lastIsPlaying)
                }
            }
        }

        ensureChannel(this)
        acquireLocks()
        val notification = buildNotification(lastTitle, lastIsPlaying)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        activeInstance = null
        releaseLocks()
        super.onDestroy()
    }

    private fun refreshNotification() {
        ensureChannel(this)
        val notification = buildNotification(lastTitle, lastIsPlaying)
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kefi:cast")?.apply {
                setReferenceCounted(false)
            }
        }
        runCatching {
            val wl = wakeLock
            if (wl != null && !wl.isHeld) wl.acquire()
        }

        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "kefi:cast")?.apply {
                setReferenceCounted(false)
            }
        }
        runCatching {
            val wfl = wifiLock
            if (wfl != null && !wfl.isHeld) wfl.acquire()
        }
    }

    private fun releaseLocks() {
        runCatching {
            val wl = wakeLock
            if (wl != null && wl.isHeld) wl.release()
        }
        wakeLock = null

        runCatching {
            val wfl = wifiLock
            if (wfl != null && wfl.isHeld) wfl.release()
        }
        wifiLock = null
    }

    private fun buildNotification(title: String?, isPlaying: Boolean): Notification {
        val displayTitle = title?.takeIf { it.isNotBlank() }
            ?: getString(R.string.cast_notification_idle)
        val toggleIcon = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        val toggleLabel = getString(if (isPlaying) R.string.widget_pause else R.string.widget_play)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_play)
            .setContentTitle(displayTitle)
            .setContentText(TARGET_LABEL)
            .setContentIntent(PlayerWidget.openApp(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                R.drawable.ic_widget_previous,
                getString(R.string.widget_previous),
                actionPendingIntent(ACTION_PREVIOUS, REQUEST_PREVIOUS),
            )
            .addAction(
                toggleIcon,
                toggleLabel,
                actionPendingIntent(ACTION_TOGGLE, REQUEST_TOGGLE),
            )
            .addAction(
                R.drawable.ic_widget_next,
                getString(R.string.widget_next),
                actionPendingIntent(ACTION_NEXT, REQUEST_NEXT),
            )
            .build()
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, CastService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val CHANNEL_ID = "cast"
        private const val NOTIFICATION_ID = 4001
        private const val TARGET_LABEL = "Home Theater"

        private const val ACTION_UPDATE = "com.kefi.player.cast.UPDATE"
        private const val ACTION_TOGGLE = "com.kefi.player.cast.TOGGLE"
        private const val ACTION_NEXT = "com.kefi.player.cast.NEXT"
        private const val ACTION_PREVIOUS = "com.kefi.player.cast.PREVIOUS"
        private const val ACTION_STOP = "com.kefi.player.cast.STOP"

        private const val EXTRA_TITLE = "title"
        private const val EXTRA_IS_PLAYING = "isPlaying"

        private const val REQUEST_TOGGLE = 41
        private const val REQUEST_NEXT = 42
        private const val REQUEST_PREVIOUS = 43

        @Volatile
        var onActionListener: ActionListener? = null

        @Volatile
        private var activeInstance: CastService? = null

        @Volatile
        private var lastTitle: String? = null

        @Volatile
        private var lastIsPlaying: Boolean = false

        fun start(context: Context, title: String? = null, isPlaying: Boolean = true) {
            lastTitle = title
            lastIsPlaying = isPlaying
            ensureChannel(context)
            val intent = Intent(context, CastService::class.java)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_IS_PLAYING, isPlaying)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun update(context: Context, title: String?, isPlaying: Boolean) {
            lastTitle = title
            lastIsPlaying = isPlaying
            val instance = activeInstance
            if (instance != null) {
                instance.refreshNotification()
            } else {
                start(context, title, isPlaying)
            }
        }

        fun stop(context: Context) {
            lastTitle = null
            lastIsPlaying = false
            runCatching { context.stopService(Intent(context, CastService::class.java)) }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.cast_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
            )
        }
    }
}
