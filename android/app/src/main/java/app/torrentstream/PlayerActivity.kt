package app.torrentstream

import android.net.Uri
import java.io.File
import android.media.MediaCodecList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView

class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView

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
        if (url.isNullOrBlank() || !isAllowedPlaybackUrl(url)) {
            title.text = "Invalid or unsupported media URL"
            return
        }
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderersFactory).build().also { exo ->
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

    private fun isAllowedPlaybackUrl(value: String): Boolean {
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
        if (uri.scheme == "https" && !uri.host.isNullOrBlank()) return true
        if (uri.scheme != "file") return false
        val root = File(filesDir, "downloads").canonicalFile
        val file = File(uri.path ?: return false).canonicalFile
        return file.isFile && file.parentFile == root
    }

    override fun onStop() {
        super.onStop()
        player?.release()
        player = null
        playerView.player = null
    }

    companion object {
        const val EXTRA_URL = "media_url"
        const val EXTRA_TITLE = "media_title"
    }
}
