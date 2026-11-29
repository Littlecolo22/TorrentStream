package app.torrentstream

import android.content.Context
import org.json.JSONArray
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Multi-torrent native engine. A single libtorrent session manages independent
 * torrent handles, storage directories, progress, and pause/stop state.
 */
class NativeTorrentEngine(context: Context) {
    companion object { @Volatile var activeInstance: NativeTorrentEngine? = null; private const val MAX_ACTIVE_TORRENTS = 5 }

    private data class TorrentTask(
        val hash: String,
        val magnet: String,
        val requestedTitle: String,
        val saveDir: File,
        @Volatile var handle: TorrentHandle? = null,
        @Volatile var fileIndex: Int = -1,
        @Volatile var fileName: String = requestedTitle,
        @Volatile var totalBytes: Long = 0L,
        @Volatile var downloadedBytes: Long = 0L,
        @Volatile var phase: String = "starting",
        @Volatile var error: String = "",
        @Volatile var storedName: String = ""
    )

    private val appContext = context.applicationContext
    private val manager = SessionManager()
    private val executor = Executors.newSingleThreadExecutor()
    private val workingDir = File(appContext.cacheDir, "native-torrents").apply { mkdirs() }
    private val downloadsDir = File(appContext.filesDir, "downloads").apply { mkdirs() }
    private val started = AtomicBoolean(false)
    private val tasks = ConcurrentHashMap<String, TorrentTask>()
    @Volatile private var selectedHash = ""
    @Volatile private var closing = false

    private val listener = object : AlertListener {
        override fun types(): IntArray? = null
        override fun alert(alert: Alert<*>) {
            when (alert.type()) {
                AlertType.ADD_TORRENT -> {
                    val torrent = (alert as AddTorrentAlert).handle()
                    val task = tasks[torrent.infoHash().toHex()] ?: return
                    task.handle = torrent
                    task.phase = "metadata"
                    runCatching { torrent.resume() }
                    selectVideoFile(task, torrent)
                }
                AlertType.METADATA_RECEIVED -> {
                    val torrent = (alert as MetadataReceivedAlert).handle()
                    tasks[torrent.infoHash().toHex()]?.let { selectVideoFile(it, torrent) }
                }
                AlertType.TORRENT_FINISHED -> {
                    val torrent = (alert as TorrentFinishedAlert).handle()
                    tasks[torrent.infoHash().toHex()]?.let { task -> executor.execute { finishDownload(task, torrent) } }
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
        if (!magnet.startsWith("magnet:?xt=urn:btih:", ignoreCase = true)) return false
        val hash = magnet.substringAfter("btih:", "").substringBefore('&').lowercase()
        if (hash.isBlank()) return false
        val existing = tasks[hash]
        if (existing != null) {
            selectedHash = hash
            if (existing.phase == "paused") resumeDownload(hash)
            return true
        }
        if (tasks.values.count { it.phase !in setOf("complete", "error", "stopped") } >= MAX_ACTIVE_TORRENTS) return false
        val safeHash = hash.replace(Regex("[^A-Za-z0-9]"), "").take(80)
        val task = TorrentTask(
            hash = hash,
            magnet = magnet,
            requestedTitle = title.orEmpty(),
            saveDir = File(workingDir, safeHash).apply { mkdirs() }
        )
        tasks[hash] = task
        selectedHash = hash
        executor.execute {
            try {
                if (closing) return@execute
                if (started.compareAndSet(false, true)) manager.start()
                manager.download(magnet, task.saveDir, TorrentFlags.SEQUENTIAL_DOWNLOAD)
                task.phase = "connecting"
            } catch (t: Throwable) {
                task.error = t.message ?: "Native torrent engine could not start."
                task.phase = "error"
            }
        }
        return true
    }

    private fun selectVideoFile(task: TorrentTask, torrent: TorrentHandle) {
        runCatching {
            val info = torrent.torrentFile() ?: return
            val files = info.files()
            val extensions = setOf("mp4", "m4v", "webm", "ogv", "mov", "mkv")
            val selected = (0 until files.numFiles())
                .filter { !files.padFileAt(it) && files.fileName(it).substringAfterLast('.', "").lowercase() in extensions }
                .maxByOrNull { files.fileSize(it) }
                ?: throw IllegalStateException("The torrent metadata contains no supported video file.")
            val priorities = Priority.array(Priority.IGNORE, files.numFiles())
            priorities[selected] = Priority.TOP_PRIORITY
            torrent.prioritizeFiles(priorities)
            torrent.resume()
            task.handle = torrent
            task.fileIndex = selected
            task.fileName = files.fileName(selected)
            task.totalBytes = files.fileSize(selected)
            if (task.phase != "paused") task.phase = "downloading"
            task.error = ""
        }.onFailure {
            task.error = it.message ?: "Could not select the video file."
            task.phase = "error"
        }
    }

    @Synchronized fun pauseDownload(hash: String = selectedHash): Boolean {
        val task = tasks[hash] ?: return false
        val current = task.handle ?: return false
        if (!current.isValid() || task.phase !in setOf("downloading", "metadata", "connecting")) return false
        return runCatching { current.pause(); task.phase = "paused"; true }.getOrDefault(false)
    }

    @Synchronized fun resumeDownload(hash: String = selectedHash): Boolean {
        val task = tasks[hash] ?: return false
        val current = task.handle ?: return false
        if (!current.isValid() || task.phase != "paused") return false
        return runCatching { current.resume(); task.phase = if (task.fileIndex >= 0) "downloading" else "metadata"; true }.getOrDefault(false)
    }

    @Synchronized fun stopDownload(hash: String = selectedHash): Boolean {
        val task = tasks.remove(hash) ?: return false
        runCatching { task.handle?.let { if (it.isValid()) manager.remove(it) } }
        task.phase = "stopped"
        if (selectedHash == hash) selectedHash = tasks.values.firstOrNull { it.phase !in setOf("complete", "error") }?.hash.orEmpty()
        return true
    }

    fun playbackFile(): File? {
        val task = tasks[selectedHash] ?: return null
        val current = task.handle ?: return null
        if (!current.isValid() || task.fileIndex < 0) return null
        return runCatching {
            val info = current.torrentFile() ?: return null
            val file = File(info.files().filePath(task.fileIndex, current.savePath())).canonicalFile
            val root = task.saveDir.canonicalFile
            if (file.path.startsWith(root.path + File.separator)) file else null
        }.getOrNull()
    }

    fun awaitPieceAt(filePosition: Long, shouldStop: () -> Boolean): Boolean {
        val task = tasks[selectedHash] ?: return false
        val current = task.handle ?: return false
        val info = current.torrentFile() ?: return false
        val files = info.files()
        if (task.fileIndex < 0 || filePosition < 0 || filePosition >= task.totalBytes) return false
        val pieceLength = info.pieceLength().toLong()
        if (pieceLength <= 0L) return false
        val absolutePosition = files.fileOffset(task.fileIndex) + filePosition
        val pieceIndex = (absolutePosition / pieceLength).toInt()
        runCatching { current.setPieceDeadline(pieceIndex, 1000) }
        while (!shouldStop()) {
            if (!current.isValid()) return false
            if (current.havePiece(pieceIndex)) return true
            if (task.phase == "error" || task.phase == "stopped" || closing) return false
            try { Thread.sleep(200) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return false }
        }
        return false
    }

    fun statusFileLength(): Long = tasks[selectedHash]?.totalBytes ?: 0L

    fun pieceBoundaryBytes(filePosition: Long): Long {
        val task = tasks[selectedHash] ?: return 1L
        val current = task.handle ?: return 1L
        val info = current.torrentFile() ?: return 1L
        val offset = info.files().fileOffset(task.fileIndex) + filePosition
        val pieceLength = info.pieceLength().toLong()
        if (pieceLength <= 0L) return 1L
        return (pieceLength - (offset % pieceLength)).coerceAtLeast(1L)
    }

    private fun updateProgress(task: TorrentTask): org.libtorrent4j.TorrentStatus? {
        val current = task.handle ?: return null
        if (!current.isValid()) return null
        runCatching {
            if (task.fileIndex >= 0) {
                val progress = current.fileProgress()
                if (task.fileIndex < progress.size) task.downloadedBytes = progress[task.fileIndex].coerceAtLeast(0L)
                if (task.phase == "downloading" && task.totalBytes > 0 && task.downloadedBytes >= task.totalBytes) {
                    executor.execute { finishDownload(task, current) }
                }
            }
        }
        return runCatching { current.status() }.getOrNull()
    }

    private fun taskJson(task: TorrentTask): JSONObject {
        val status = updateProgress(task)
        val pct = if (task.totalBytes > 0) task.downloadedBytes * 100.0 / task.totalBytes else 0.0
        return JSONObject()
            .put("hash", task.hash)
            .put("magnet", task.magnet)
            .put("title", task.requestedTitle)
            .put("phase", task.phase)
            .put("progress", pct.coerceIn(0.0, 100.0))
            .put("peers", status?.numPeers() ?: 0)
            .put("downloadRate", status?.downloadRate() ?: 0)
            .put("downloaded", task.downloadedBytes)
            .put("total", task.totalBytes)
            .put("fileName", task.fileName)
            .put("storedName", task.storedName)
            .put("error", task.error)
    }

    fun statusJson(): String {
        val task = tasks[selectedHash] ?: tasks.values.firstOrNull()
            ?: return """{"phase":"idle","progress":0,"peers":0,"downloadRate":0,"downloaded":0,"total":0,"fileName":"","storedName":"","error":""}"""
        return taskJson(task).toString()
    }

    fun statusListJson(): String {
        val result = JSONArray()
        tasks.values.sortedBy { it.fileName.lowercase() }.forEach { result.put(taskJson(it)) }
        return result.toString()
    }

    @Synchronized private fun finishDownload(task: TorrentTask, torrent: TorrentHandle) {
        if (task.phase == "complete" || task.fileIndex < 0) return
        try {
            val info = torrent.torrentFile() ?: throw IllegalStateException("Torrent metadata is unavailable.")
            val source = File(info.files().filePath(task.fileIndex, torrent.savePath())).canonicalFile
            val allowedRoot = task.saveDir.canonicalFile
            if (!source.path.startsWith(allowedRoot.path + File.separator)) throw SecurityException("Torrent file path is outside app storage.")
            if (!source.isFile || (task.totalBytes > 0 && source.length() < task.totalBytes)) {
                task.phase = "downloading"
                return
            }
            val safeName = File(task.fileName).name.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(150).ifBlank { "video.bin" }
            val destination = File(downloadsDir, safeName)
            val unique = if (destination.exists()) File(downloadsDir, "${System.currentTimeMillis()}_${safeName}") else destination
            source.copyTo(unique, overwrite = false)
            task.storedName = unique.name
            task.downloadedBytes = task.totalBytes
            task.phase = "complete"
            task.error = ""
        } catch (t: Throwable) {
            task.error = t.message ?: "Could not save the completed torrent file."
            task.phase = "error"
        }
    }

    fun close() {
        closing = true
        if (activeInstance === this) activeInstance = null
        tasks.values.forEach { runCatching { it.handle?.pause() } }
        executor.execute { runCatching { if (started.get()) manager.stop() }; started.set(false) }
        executor.shutdown()
    }

}
