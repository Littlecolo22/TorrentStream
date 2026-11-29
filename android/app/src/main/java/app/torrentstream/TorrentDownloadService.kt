package app.torrentstream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import org.json.JSONObject

class TorrentDownloadService : Service() {
    private var engine: NativeTorrentEngine? = null
    private val handler = Handler(Looper.getMainLooper())
    private val notificationManager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        engine = NativeTorrentEngine(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                engine?.pauseDownload()
                updateNotification()
                return START_STICKY
            }
            ACTION_RESUME -> {
                engine?.resumeDownload()
                updateNotification()
                handler.removeCallbacks(updater)
                handler.post(updater)
                return START_STICKY
            }
            ACTION_STOP -> {
                getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                    .remove(KEY_MAGNET).remove(KEY_TITLE).apply()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startForeground(NOTIFICATION_ID, buildNotification("Connecting to torrent…", 0, false, true))
                val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
                val magnet = intent?.getStringExtra(EXTRA_MAGNET) ?: preferences.getString(KEY_MAGNET, null)
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: preferences.getString(KEY_TITLE, null)
                if (!magnet.isNullOrBlank()) {
                    preferences.edit().putString(KEY_MAGNET, magnet).putString(KEY_TITLE, title).apply()
                    val accepted = engine?.startDownload(magnet, title) == true
                    if (!accepted) updateNotification()
                }
                handler.removeCallbacks(updater)
                handler.post(updater)
            }
        }
        return START_STICKY
    }

    private val updater = object : Runnable {
        override fun run() {
            updateNotification()
            val status = runCatching { JSONObject(engine?.statusJson() ?: "{}") }.getOrNull()
            val phase = status?.optString("phase") ?: "idle"
            if (phase != "complete" && phase != "error" && phase != "idle") {
                handler.postDelayed(this, 1500)
            }
        }
    }

    private fun updateNotification() {
        val status = runCatching { JSONObject(engine?.statusJson() ?: "{}") }.getOrNull() ?: JSONObject()
        val phase = status.optString("phase", "connecting")
        val name = status.optString("fileName").ifBlank { "Torrent download" }
        val percent = status.optDouble("progress", 0.0).toInt().coerceIn(0, 100)
        val peers = status.optInt("peers")
        val rate = (status.optLong("downloadRate") / 1024).coerceAtLeast(0)
        val message = when (phase) {
            "complete" -> "$name · Download complete"
            "error" -> status.optString("error").ifBlank { "Torrent download failed" }
            "metadata" -> "$name · Finding video file"
            "downloading" -> "$percent% · $peers peers · ${rate} KB/s"
            "paused" -> "$percent% · Paused"
            else -> "Connecting · $peers peers"
        }
        val determinate = phase == "downloading" || phase == "complete"
        val ongoing = phase != "complete" && phase != "error" && phase != "idle"
        notificationManager.notify(NOTIFICATION_ID, buildNotification(message, percent, determinate, ongoing))
    }

    private fun buildNotification(message: String, progress: Int, determinate: Boolean, ongoing: Boolean): Notification {
        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this, 0, openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("TorrentStream")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(pending)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (phaseAllowsStopAction(message)) {
            val stopIntent = Intent(this, TorrentDownloadService::class.java).apply { action = ACTION_STOP }
            val stopPending = PendingIntent.getService(
                this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop download", stopPending)
        }
        if (determinate) builder.setProgress(100, progress, false)
        else if (ongoing) builder.setProgress(0, 0, true)
        return builder.build()
    }

    private fun phaseAllowsStopAction(message: String): Boolean {
        return !message.contains("Download complete", ignoreCase = true) &&
            !message.contains("failed", ignoreCase = true)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Torrent downloads", NotificationManager.IMPORTANCE_LOW)
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        engine?.close()
        engine = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "app.torrentstream.action.START_TORRENT"
        const val ACTION_STOP = "app.torrentstream.action.STOP_TORRENT"
        const val ACTION_PAUSE = "app.torrentstream.action.PAUSE_TORRENT"
        const val ACTION_RESUME = "app.torrentstream.action.RESUME_TORRENT"
        const val EXTRA_MAGNET = "torrent_magnet"
        const val EXTRA_TITLE = "torrent_title"
        private const val PREFERENCES = "active_torrent"
        private const val KEY_MAGNET = "magnet"
        private const val KEY_TITLE = "title"
        private const val CHANNEL_ID = "torrent_downloads"
        private const val NOTIFICATION_ID = 4107
    }
}
