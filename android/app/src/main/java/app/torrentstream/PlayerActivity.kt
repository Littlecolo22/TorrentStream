package app.torrentstream

import android.net.Uri
import java.io.File
import android.media.MediaCodecList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView

class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private val handler = Handler(Looper.getMainLooper())
    private var nativeStatusLabel: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        playerView = PlayerView(this)
        playerView.useController = true
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        val title = TextView(this).apply {
            text = intent.getStringExtra(EXTRA_TITLE) ?: "Now playing"
            setTextColor(android.graphics.Color.WHITE)
            textSize = 14f
            setPadding(18, 12, 18, 12)
            setBackgroundColor(0x99000000.toInt())
        }
        root.addView(title, FrameLayout.LayoutParams(-1, -2).apply { gravity = android.view.Gravity.TOP })
        setContentView(root)
        val url = intent.getStringExtra(EXTRA_URL)
        val nativeTorrent = intent.getBooleanExtra(EXTRA_NATIVE_TORRENT, false)
        if (url.isNullOrBlank() || !isAllowedPlaybackUrl(url, nativeTorrent)) {
            title.text = "Invalid or unsupported media URL"
            return
        }
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
        if (nativeTorrent) {
            val engine = NativeTorrentEngine.activeInstance
            if (engine == null) { title.text = "Native torrent engine is no longer active"; return }
            mediaSourceFactory.setDataSourceFactory(NativeTorrentDataSource.Factory(engine))
            nativeStatusLabel = title
            startNativeStatusUpdates()
            title.text = "Torrent connected · Buffering verified pieces…"
        }
        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .build().also { exo ->
            playerView.player = exo
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(url)))
            exo.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long
                ) {
                    val hardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                            .firstOrNull { it.name == decoderName }?.isHardwareAccelerated == true
                    } else {
                        !decoderName.contains("google", ignoreCase = true) &&
                            !decoderName.contains("software", ignoreCase = true)
                    }
                    title.text = if (hardware) {
                        "Hardware-accelerated decoding · $decoderName"
                    } else {
                        "Software decoding · $decoderName"
                    }
                }
            })
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    title.text = "Playback error: ${error.errorCodeName}"
                }
            })
            exo.prepare()
            exo.playWhenReady = true
        }
    }

    private fun isAllowedPlaybackUrl(value: String, nativeTorrent: Boolean): Boolean {
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
        if (uri.scheme == "https" && !uri.host.isNullOrBlank()) return true
        if (uri.scheme != "file") return false
        val file = File(uri.path ?: return false).canonicalFile
        if (nativeTorrent) {
            val active = NativeTorrentEngine.activeInstance?.playbackFile()?.canonicalFile ?: return false
            val root = File(cacheDir, "native-torrents").canonicalFile
            return file == active && file.path.startsWith(root.path + File.separator)
        }
        val root = File(filesDir, "downloads").canonicalFile
        return file.isFile && file.parentFile == root
    }

    private val nativeStatusUpdater = object : Runnable {
        override fun run() {
            val label = nativeStatusLabel ?: return
            val engine = NativeTorrentEngine.activeInstance ?: return
            runCatching {
                val status = org.json.JSONObject(engine.statusJson())
                val peers = status.optInt("peers")
                val rate = status.optLong("downloadRate")
                val percent = status.optDouble("progress").toInt().coerceIn(0, 100)
                label.text = if (status.optString("phase") == "complete") {
                    "Torrent complete · 100%"
                } else {
                    "Torrent streaming · " + percent + "% · " + peers + " peers · " + (rate / 1024) + " KB/s"
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun startNativeStatusUpdates() {
        handler.post(nativeStatusUpdater)
    }

    override fun onStop() {
        handler.removeCallbacks(nativeStatusUpdater)
        nativeStatusLabel = null
        super.onStop()
        player?.release()
        player = null
        playerView.player = null
    }

    companion object {
        const val EXTRA_URL = "media_url"
        const val EXTRA_TITLE = "media_title"
        const val EXTRA_NATIVE_TORRENT = "native_torrent"
    }
}
