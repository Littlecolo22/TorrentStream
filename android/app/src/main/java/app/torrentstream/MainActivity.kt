package app.torrentstream

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private val appUrl = "https://torrentstream-92n.pages.dev"
    private val activeDownloads = ConcurrentHashMap<String, FileOutputStream>()
    private val downloadFilesDir by lazy { File(filesDir, "downloads").apply { mkdirs() } }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                val uri = Uri.parse(url)
                if (uri.scheme == "https" && uri.host == Uri.parse(appUrl).host) return false
                if (uri.scheme == "https" || uri.scheme == "mailto" || uri.scheme == "tel") {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    return true
                }
                return true
            }
        }
        webView.addJavascriptInterface(PlayerBridge(), "TorrentStreamAndroid")
        setContentView(webView)
        if (savedInstanceState == null) webView.loadUrl(appUrl) else webView.restoreState(savedInstanceState)
    }

    inner class PlayerBridge {
        @JavascriptInterface
        fun beginDownload(downloadId: String, fileName: String): Boolean {
            return runCatching {
                val safeId = downloadId.replace(Regex("[^A-Za-z0-9_-]"), "")
                val safeName = File(fileName).name.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(180).ifBlank { "video.bin" }
                val target = File(downloadFilesDir, "${safeId}__$safeName")
                activeDownloads.remove(downloadId)?.close()
                activeDownloads[downloadId] = FileOutputStream(target, false)
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface
        fun appendDownloadChunk(downloadId: String, base64Chunk: String): Boolean {
            return runCatching {
                val output = activeDownloads[downloadId] ?: return false
                output.write(Base64.decode(base64Chunk, Base64.DEFAULT))
                output.flush()
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface
        fun finishDownload(downloadId: String): Boolean {
            val output = activeDownloads.remove(downloadId) ?: return false
            return runCatching { output.flush(); output.close(); true }.getOrDefault(false)
        }

        @JavascriptInterface
        fun cancelDownload(downloadId: String) {
            runCatching { activeDownloads.remove(downloadId)?.close() }
            val safeId = downloadId.replace(Regex("[^A-Za-z0-9_-]"), "")
            downloadFilesDir.listFiles()?.filter { it.name.startsWith(safeId + "__") }?.forEach { it.delete() }
        }

        @JavascriptInterface
        fun listDownloads(): String {
            val array = JSONArray()
            downloadFilesDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }?.forEach { file ->
                array.put(JSONObject().put("name", file.name.substringAfter("__")).put("storedName", file.name).put("size", file.length()).put("modified", file.lastModified()))
            }
            return array.toString()
        }

        @JavascriptInterface
        fun deleteDownload(storedName: String): Boolean {
            val file = File(downloadFilesDir, File(storedName).name)
            return file.parentFile == downloadFilesDir && file.isFile && file.delete()
        }

        @JavascriptInterface
        fun startNativeTorrentDownload(magnet: String, title: String?): Boolean {
            return runCatching {
                val intent = Intent(this@MainActivity, TorrentDownloadService::class.java).apply {
                    action = TorrentDownloadService.ACTION_START
                    putExtra(TorrentDownloadService.EXTRA_MAGNET, magnet)
                    putExtra(TorrentDownloadService.EXTRA_TITLE, title)
                }
                androidx.core.content.ContextCompat.startForegroundService(this@MainActivity, intent)
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread {
                        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4108)
                    }
                }
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface
        fun controlNativeTorrent(action: String, hash: String?): Boolean {
            val serviceAction = when (action.lowercase()) {
                "pause" -> TorrentDownloadService.ACTION_PAUSE
                "resume" -> TorrentDownloadService.ACTION_RESUME
                "stop" -> TorrentDownloadService.ACTION_STOP
                else -> return false
            }
            return runCatching {
                val intent = Intent(this@MainActivity, TorrentDownloadService::class.java).setAction(serviceAction).putExtra(TorrentDownloadService.EXTRA_HASH, hash)
                if (serviceAction == TorrentDownloadService.ACTION_STOP) startService(intent)
                else androidx.core.content.ContextCompat.startForegroundService(this@MainActivity, intent)
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface
        fun nativeTorrentList(): String {
            return NativeTorrentEngine.activeInstance?.statusListJson() ?: "[]"
        }

        @JavascriptInterface
        fun nativeTorrentStatus(): String {
            return NativeTorrentEngine.activeInstance?.statusJson()
                ?: """{"phase":"idle","progress":0,"peers":0,"downloadRate":0,"downloaded":0,"total":0,"fileName":"","storedName":"","error":""}"""
        }

        @JavascriptInterface
        fun playNativeTorrent(title: String?): Boolean {
            val engine = NativeTorrentEngine.activeInstance ?: return false
            val file = engine.playbackFile() ?: return false
            runOnUiThread {
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, Uri.fromFile(file).toString())
                    putExtra(PlayerActivity.EXTRA_TITLE, title ?: file.name)
                    putExtra(PlayerActivity.EXTRA_NATIVE_TORRENT, true)
                })
            }
            return true
        }

        @JavascriptInterface
        fun playSavedDownload(storedName: String, title: String?) {
            runOnUiThread {
                val root = downloadFilesDir.canonicalFile
                val file = File(downloadFilesDir, File(storedName).name).canonicalFile
                if (file.parentFile != root || !file.isFile) return@runOnUiThread
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, Uri.fromFile(file).toString())
                    putExtra(PlayerActivity.EXTRA_TITLE, title ?: file.name)
                })
            }
        }

        @JavascriptInterface
        fun playWithExoPlayer(url: String, title: String?) {
            runOnUiThread {
                if (!isAllowedMediaUrl(url)) return@runOnUiThread
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, url)
                    putExtra(PlayerActivity.EXTRA_TITLE, title ?: "Now playing")
                })
            }
        }

        @JavascriptInterface
        fun openExternalPlayer(url: String) {
            runOnUiThread {
                if (!isAllowedMediaUrl(url)) return@runOnUiThread
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(url), "video/*")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { startActivity(Intent.createChooser(intent, "Play with")) }
            }
        }
    }

    private fun isAllowedMediaUrl(value: String): Boolean {
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
        return uri.scheme == "https" && !uri.host.isNullOrBlank()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        activeDownloads.values.forEach { runCatching { it.close() } }; activeDownloads.clear()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
