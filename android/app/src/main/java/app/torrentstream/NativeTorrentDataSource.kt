package app.torrentstream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Media3 source that waits for libtorrent to verify each requested piece
 * before exposing bytes to ExoPlayer. Reads are constrained to one piece at
 * a time so missing pieces cause buffering rather than corrupt output.
 */
class NativeTorrentDataSource(
    private val engine: NativeTorrentEngine
) : DataSource {
    class Factory(private val engine: NativeTorrentEngine) : DataSource.Factory {
        override fun createDataSource(): DataSource = NativeTorrentDataSource(engine)
    }

    private var file: RandomAccessFile? = null
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    @Volatile private var closed = false

    override fun addTransferListener(transferListener: TransferListener) = Unit

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        closed = false
        val path = dataSpec.uri.path ?: throw IOException("Missing torrent video path.")
        val expected = engine.playbackFile()?.canonicalFile
            ?: throw IOException("The torrent video is not ready yet.")
        val requested = java.io.File(path).canonicalFile
        if (requested != expected) throw IOException("Requested file is not the active torrent video.")
        val createDeadline = System.currentTimeMillis() + 60000L
        while (!requested.exists() && !closed && System.currentTimeMillis() < createDeadline) {
            try { Thread.sleep(150) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Torrent playback was interrupted while opening.")
            }
        }
        if (closed) throw IOException("Torrent playback was cancelled.")
        if (!requested.exists()) throw IOException("Torrent storage file was not created in time.")
        file = RandomAccessFile(requested, "r")
        uri = dataSpec.uri
        position = dataSpec.position
        val availableLength = (engine.statusFileLength() - position).coerceAtLeast(0L)
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) availableLength else minOf(dataSpec.length, availableLength)
        if (position > engine.statusFileLength()) throw IOException("Invalid torrent video seek position.")
        return remaining
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (closed) throw IOException("Torrent playback was closed.")
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        while (!closed && !engine.awaitPieceAt(position) { closed || Thread.currentThread().isInterrupted }) {
            if (closed || Thread.currentThread().isInterrupted) throw IOException("Torrent playback was cancelled.")
            throw IOException("Torrent piece is no longer available.")
        }
        if (closed) throw IOException("Torrent playback was closed.")
        val chunk = minOf(length.toLong(), remaining, engine.pieceBoundaryBytes(position)).toInt()
        val input = file ?: throw IOException("Torrent file is closed.")
        input.seek(position)
        var count = input.read(buffer, offset, chunk)
        var retries = 0
        while (count < 0 && retries++ < 10 && !closed) {
            try { Thread.sleep(100) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Torrent playback was interrupted.")
            }
            input.seek(position)
            count = input.read(buffer, offset, chunk)
        }
        if (count <= 0) throw IOException("Verified torrent piece could not be read from storage.")
        position += count
        remaining -= count
        return count
    }

    override fun getUri(): Uri? = uri

    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

    override fun close() {
        closed = true
        runCatching { file?.close() }
        file = null
        uri = null
    }
}
