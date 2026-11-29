package app.torrentstream

import android.content.Context
import org.json.JSONObject
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.TorrentFinishedAlert
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native BitTorrent engine for Android. Unlike browser WebTorrent, libtorrent
 * can use ordinary TCP/UDP peers, DHT, PEX and UDP trackers.
 *
 * This first native path downloads the selected video file to app-private
 * storage. Playback is offered after the file has completed and been verified.
 */
class NativeTorrentEngine(context: Context) {
    companion object { @Volatile var activeInstance: NativeTorrentEngine? = null }
    private val appContext = context.applicationContext
    private val manager = SessionManager()
    private val executor = Executors.newSingleThreadExecutor()
    private val workingDir = File(appContext.cacheDir, "native-torrents").apply { mkdirs() }
    private val downloadsDir = File(appContext.filesDir, "downloads").apply { mkdirs() }
    private val started = AtomicBoolean(false)

    @Volatile private var handle: TorrentHandle? = null
    @Volatile private var activeMagnet = ""
    @Volatile private var fileIndex = -1
    @Volatile private var fileName = ""
    @Volatile private var totalBytes = 0L
    @Volatile private var downloadedBytes = 0L
    @Volatile private var phase = "idle"
    @Volatile private var error = ""
    @Volatile private var storedName = ""
    @Volatile private var closing = false

    private val listener = object : AlertListener {
        override fun types(): IntArray? = null

        override fun alert(alert: Alert<*>) {
            when (alert.type()) {
                AlertType.ADD_TORRENT -> {
                    val torrent = (alert as AddTorrentAlert).handle()
                    handle = torrent
                    phase = "metadata"
                    runCatching { torrent.resume() }
                    selectVideoFile(torrent)
                }
                AlertType.METADATA_RECEIVED -> {
                    selectVideoFile((alert as MetadataReceivedAlert).handle())
                }
                AlertType.TORRENT_FINISHED -> {
                    val torrent = (alert as TorrentFinishedAlert).handle()
                    executor.execute { finishDownload(torrent) }
                }
                else -> Unit
            }
        }
    }

    init {
        activeInstance = this
        manager.addListener(listener)
    }

    fun startDownload(magnet: String, title: String?): Boolean {
        if (!magnet.startsWith("magnet:?xt=urn:btih:", ignoreCase = true)) {
            setError("A valid BitTorrent magnet link is required.")
            return false
        }
        val magnetKey = magnet.substringAfter("btih:", "").substringBefore('&').lowercase()
        if (activeMagnet == magnetKey && phase != "idle" && phase != "error") return true
        if (phase == "starting" || phase == "connecting" || phase == "metadata" || phase == "downloading") {
            error = "A different native torrent download is already active."
            return false
        }
        val retryingFailedTorrent = phase == "error"
        synchronized(this) {
            activeMagnet = magnetKey
            phase = "starting"
            error = ""
            storedName = ""
            fileName = title.orEmpty()
            fileIndex = -1
            totalBytes = 0L
            downloadedBytes = 0L
        }
        executor.execute {
            try {
                if (closing) return@execute
                if (retryingFailedTorrent) {
                    handle?.let { runCatching { manager.remove(it) } }
                    handle = null
                }
                if (started.compareAndSet(false, true)) manager.start()
                phase = "connecting"
                val safeHash = magnet.substringAfter("btih:", "").substringBefore('&').take(80)
                    .replace(Regex("[^A-Za-z0-9]"), "")
                val saveDir = File(workingDir, safeHash.ifBlank { "active" }).apply { mkdirs() }
                manager.download(magnet, saveDir, TorrentFlags.SEQUENTIAL_DOWNLOAD)
            } catch (t: Throwable) {
                setError(t.message ?: "Native torrent engine could not start.")
            }
        }
        return true
    }

    private fun selectVideoFile(torrent: TorrentHandle) {
        runCatching {
            val info = torrent.torrentFile() ?: return
            val files = info.files()
            val videoExtensions = setOf("mp4", "m4v", "webm", "ogv", "mov", "mkv")
            val selected = (0 until files.numFiles())
                .filter { !files.padFileAt(it) && files.fileName(it).substringAfterLast('.', "").lowercase() in videoExtensions }
                .maxByOrNull { files.fileSize(it) }
                ?: throw IllegalStateException("The torrent metadata contains no supported video file.")

            val priorities = Priority.array(Priority.IGNORE, files.numFiles())
            priorities[selected] = Priority.TOP_PRIORITY
            torrent.prioritizeFiles(priorities)
            torrent.resume()

            handle = torrent
            fileIndex = selected
            fileName = files.fileName(selected)
            totalBytes = files.fileSize(selected)
            phase = "downloading"
            error = ""
        }.onFailure { setError(it.message ?: "Could not select the video file from torrent metadata.") }
    }

    @Synchronized
    fun pauseDownload(): Boolean {
        val current = handle ?: return false
        if (!current.isValid() || phase !in setOf("downloading", "metadata", "connecting")) return false
        return runCatching { current.pause(); phase = "paused"; true }.getOrDefault(false)
    }

    @Synchronized
    fun resumeDownload(): Boolean {
        val current = handle ?: return false
        if (!current.isValid() || phase != "paused") return false
        return runCatching { current.resume(); phase = "downloading"; true }.getOrDefault(false)
    }

    fun playbackFile(): File? {
        val current = handle ?: return null
        if (!current.isValid() || fileIndex < 0) return null
        return runCatching {
            val info = current.torrentFile() ?: return null
            val file = File(info.files().filePath(fileIndex, current.savePath())).canonicalFile
            val root = workingDir.canonicalFile
            if (file.path.startsWith(root.path + File.separator)) file else null
        }.getOrNull()
    }

    fun awaitPieceAt(filePosition: Long, shouldStop: () -> Boolean): Boolean {
        val current = handle ?: return false
        val info = current.torrentFile() ?: return false
        val files = info.files()
        if (fileIndex < 0 || filePosition < 0 || filePosition >= totalBytes) return false
        val pieceLength = info.pieceLength().toLong()
        if (pieceLength <= 0L) return false
        val absolutePosition = files.fileOffset(fileIndex) + filePosition
        val pieceIndex = (absolutePosition / pieceLength).toInt()
        runCatching { current.setPieceDeadline(pieceIndex, 1000) }
        while (!shouldStop()) {
            if (!current.isValid()) return false
            if (current.havePiece(pieceIndex)) return true
            if (phase == "error" || closing) return false
            try { Thread.sleep(200) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return false }
        }
        return false
    }

    fun statusFileLength(): Long = totalBytes

    fun pieceBoundaryBytes(filePosition: Long): Long {
        val current = handle ?: return 1L
        val info = current.torrentFile() ?: return 1L
        val offset = info.files().fileOffset(fileIndex) + filePosition
        val remainder = info.pieceLength().toLong() - (offset % info.pieceLength().toLong())
        return remainder.coerceAtLeast(1L)
    }

    fun statusJson(): String {
        val current = handle
        if (current != null && current.isValid()) {
            runCatching {
                if (fileIndex >= 0) {
                    val progress = current.fileProgress()
                    if (fileIndex < progress.size) downloadedBytes = progress[fileIndex].coerceAtLeast(0L)
                    if (phase == "downloading" && totalBytes > 0 && downloadedBytes >= totalBytes) {
                        executor.execute { finishDownload(current) }
                    }
                }
                val status = current.status()
                return JSONObject()
                    .put("phase", phase)
                    .put("progress", if (totalBytes > 0) (downloadedBytes * 100.0 / totalBytes).coerceIn(0.0, 100.0) else 0)
                    .put("peers", status.numPeers())
                    .put("downloadRate", status.downloadRate())
                    .put("downloaded", downloadedBytes)
                    .put("total", totalBytes)
                    .put("fileName", fileName)
                    .put("storedName", storedName)
                    .put("error", error)
                    .toString()
            }
        }
        return JSONObject()
            .put("phase", phase)
            .put("progress", 0)
            .put("peers", 0)
            .put("downloadRate", 0)
            .put("downloaded", downloadedBytes)
            .put("total", totalBytes)
            .put("fileName", fileName)
            .put("storedName", storedName)
            .put("error", error)
            .toString()
    }

    @Synchronized
    private fun finishDownload(torrent: TorrentHandle) {
        if (phase == "complete" || fileIndex < 0) return
        try {
            val info = torrent.torrentFile() ?: throw IllegalStateException("Torrent metadata is unavailable.")
            val source = File(info.files().filePath(fileIndex, torrent.savePath())).canonicalFile
            val allowedRoot = workingDir.canonicalFile
            if (!source.path.startsWith(allowedRoot.path + File.separator)) {
                throw SecurityException("Torrent file path is outside app storage.")
            }
            if (!source.isFile || (totalBytes > 0 && source.length() < totalBytes)) {
                phase = "downloading"
                return
            }
            val safeName = File(fileName).name
                .replace(Regex("[^A-Za-z0-9._ -]"), "_")
                .take(150)
                .ifBlank { "video.bin" }
            val destination = File(downloadsDir, safeName)
            val uniqueDestination = if (destination.exists()) {
                File(downloadsDir, "${System.currentTimeMillis()}_${safeName}")
            } else destination
            source.copyTo(uniqueDestination, overwrite = false)
            storedName = uniqueDestination.name
            downloadedBytes = totalBytes
            phase = "complete"
            error = ""
        } catch (t: Throwable) {
            setError(t.message ?: "Could not save the completed torrent file.")
        }
    }

    private fun setError(message: String) {
        error = message
        phase = "error"
    }

    fun close() {
        closing = true
        if (activeInstance === this) activeInstance = null
        executor.execute {
            runCatching { if (started.get()) manager.stop() }
            started.set(false)
        }
        executor.shutdown()
    }
}
