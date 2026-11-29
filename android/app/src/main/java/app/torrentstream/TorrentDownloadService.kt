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
                engine?.pauseDownload(intent?.getStringExtra(EXTRA_HASH).orEmpty().ifBlank { JSONObject(engine?.statusJson() ?: "{}").optString("hash") })
                persistActiveQueue()
                updateNotification()
                return START_STICKY
            }
            ACTION_RESUME -> {
                engine?.resumeDownload(intent?.getStringExtra(EXTRA_HASH).orEmpty().ifBlank { JSONObject(engine?.statusJson() ?: "{}").optString("hash") })
                persistActiveQueue()
                updateNotification()
                handler.removeCallbacks(updater)
                handler.post(updater)
                return START_STICKY
            }
            ACTION_STOP -> {
                val hash = intent?.getStringExtra(EXTRA_HASH).orEmpty().ifBlank { JSONObject(engine?.statusJson() ?: "{}").optString("hash") }
                engine?.stopDownload(hash)
                persistActiveQueue()
                updateNotification()
                val remaining = runCatching {
                    val list = org.json.JSONArray(engine?.statusListJson() ?: "[]")
                    (0 until list.length()).count { index ->
                        val phase = list.optJSONObject(index)?.optString("phase") ?: "idle"
                        phase !in setOf("complete", "error", "stopped", "idle")
                    }
                }.getOrDefault(0)
                if (remaining == 0) {
                    getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                        .remove(KEY_MAGNET).remove(KEY_TITLE).apply()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
            ACTION_START, null -> {
                startForeground(NOTIFICATION_ID, buildNotification("Connecting to torrent…", 0, false, true))
                val requestedMagnet = intent?.getStringExtra(EXTRA_MAGNET)
                if (requestedMagnet.isNullOrBlank()) {
                    restoreActiveQueue()
                } else {
                    val magnet = requestedMagnet
                    val title = intent?.getStringExtra(EXTRA_TITLE)
                    val accepted = engine?.startDownload(magnet, title) == true
                    if (accepted) persistActiveQueue() else updateNotification()
                }
                handler.removeCallbacks(updater)
                handler.post(updater)
            }
        }
        return START_STICKY
    }


    /** Persist every in-flight magnet so Android service restarts can recover the queue. */
    private fun persistActiveQueue() {
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val all = runCatching { org.json.JSONArray(engine?.statusListJson() ?: "[]") }.getOrNull()
            ?: org.json.JSONArray()
        val saved = org.json.JSONArray()
        for (index in 0 until all.length()) {
            val item = all.optJSONObject(index) ?: continue
            val phase = item.optString("phase")
            if (phase in setOf("complete", "error", "stopped", "idle")) continue
            val magnet = item.optString("magnet")
            if (magnet.isBlank()) continue
            saved.put(JSONObject().put("magnet", magnet).put("title", item.optString("title")))
        }
        preferences.edit().putString(KEY_QUEUE, saved.toString()).apply()
        if (saved.length() == 0) preferences.edit().remove(KEY_MAGNET).remove(KEY_TITLE).apply()
    }

    private fun restoreActiveQueue() {
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val raw = preferences.getString(KEY_QUEUE, null)
        val queue = runCatching { org.json.JSONArray(raw ?: "[]") }.getOrNull()
        var restored = 0
        if (queue != null) {
            for (index in 0 until queue.length()) {
                val item = queue.optJSONObject(index) ?: continue
                val magnet = item.optString("magnet")
                if (magnet.isBlank()) continue
                if (engine?.startDownload(magnet, item.optString("title")) == true) restored++
            }
        }
        if (restored == 0 && (queue == null || queue.length() == 0)) {
            val legacy = preferences.getString(KEY_MAGNET, null)
            if (!legacy.isNullOrBlank()) engine?.startDownload(legacy, preferences.getString(KEY_TITLE, null))
        }
        handler.removeCallbacks(updater)
        handler.post(updater)
    }

    private val updater = object : Runnable {
        override fun run() {
            persistActiveQueue()
            updateNotification()
            val active = runCatching { org.json.JSONArray(engine?.statusListJson() ?: "[]") }.getOrNull()
            val stillRunning = active?.let { array ->
                (0 until array.length()).any { index ->
                    val phase = array.optJSONObject(index)?.optString("phase") ?: "idle"
                    phase !in setOf("complete", "error", "stopped", "idle")
                }
            } ?: false
            if (stillRunning) handler.postDelayed(this, 1500)
        }
    }

    private fun updateNotification() {
        val all = runCatching { org.json.JSONArray(engine?.statusListJson() ?: "[]") }.getOrNull() ?: org.json.JSONArray()
        val status = runCatching { JSONObject(engine?.statusJson() ?: "{}") }.getOrNull() ?: JSONObject()
        val activeCount = (0 until all.length()).count { index ->
            val value = all.optJSONObject(index)?.optString("phase") ?: "idle"
            value !in setOf("complete", "error", "stopped", "idle")
        }
        val phase = status.optString("phase", "connecting")
        val name = status.optString("fileName").ifBlank { "Torrent download" }
        val percent = status.optDouble("progress", 0.0).toInt().coerceIn(0, 100)
        val peers = status.optInt("peers")
        val rate = (status.optLong("downloadRate") / 1024).coerceAtLeast(0)
        val message = if (activeCount > 1) "$activeCount active torrent downloads" else when (phase) {
            "complete" -> "$name · Download complete"
            "error" -> status.optString("error").ifBlank { "Torrent download failed" }
            "metadata" -> "$name · Finding video file"
            "downloading" -> "$percent% · $peers peers · ${rate} KB/s"
            "paused" -> "$percent% · Paused"
            else -> "Connecting · $peers peers"
        }
        val determinate = phase == "downloading" || phase == "complete"
        val ongoing = activeCount > 0 || (phase != "complete" && phase != "error" && phase != "idle")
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
        const val EXTRA_HASH = "torrent_hash"
        private const val PREFERENCES = "active_torrent"
        private const val KEY_MAGNET = "magnet"
        private const val KEY_TITLE = "title"
        private const val KEY_QUEUE = "active_queue_json"
        private const val CHANNEL_ID = "torrent_downloads"
        private const val NOTIFICATION_ID = 4107
    }
}
