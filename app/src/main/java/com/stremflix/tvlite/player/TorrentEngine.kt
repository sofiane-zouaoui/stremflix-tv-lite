package com.stremflix.tvlite.player

import android.content.Context
import android.util.Log
import com.stremflix.tvlite.data.TorrentProfile
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.swig.settings_pack
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Embedded low-RAM P2P torrent streaming engine (libtorrent4j) + local loopback HTTP Range server.
 * Tuned specifically for 4x ARM Cortex-A55 @ 1.4 GHz and 1 GB RAM:
 * - Lazy-started only when a torrent/magnet is played (0 MB overhead for HTTP streams!)
 * - Strict peer cap (default Soft 35) + upload rate cap (50 KB/s) so Wi-Fi ACKs never choke
 * - Only downloads the active video file (other files set to Priority.IGNORE)
 * - Sequential download + urgent deadlines on header, tail (MP4 moov / MKV cues), and sliding window
 * - Streams directly to the built-in Media3 SurfaceView player over 127.0.0.1 HTTP 206 Range
 * - Auto-deletes temp files on exit (configurable) to protect small 8 GB eMMC storage
 */
object TorrentEngine {

    private const val TAG = "TorrentEngine"
    private val VIDEO_EXTS = setOf("mkv", "mp4", "avi", "mov", "webm", "m4v", "ts", "wmv", "mpg", "mpeg")

    data class Stats(
        val state: String,
        val peers: Int,
        val seeds: Int,
        val downloadRateBps: Long,
        val uploadRateBps: Long,
        val progress: Float,
        val fileName: String,
        val fileSize: Long,
        val ready: Boolean,
        val error: String? = null
    )

    data class ReadyStream(
        val localUrl: String,
        val fileName: String,
        val fileSize: Long
    )

    @Volatile
    private var session: SessionManager? = null

    @Volatile
    private var activeHandle: TorrentHandle? = null

    @Volatile
    private var activeFile: File? = null

    @Volatile
    private var activeFileOffset: Long = 0L

    @Volatile
    private var activeFileSize: Long = 0L

    @Volatile
    private var activeFileName: String = ""

    @Volatile
    private var activePieceLength: Int = 0

    @Volatile
    private var activeNumPieces: Int = 0

    @Volatile
    private var activeStartPiece: Int = 0

    @Volatile
    private var activeEndPiece: Int = 0

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var statusText: String = "Idle"

    private val running = AtomicBoolean(false)
    private val proxyExecutor = Executors.newCachedThreadPool()
    private val lock = Any()
    private var torrentSaveDir: File? = null

    fun buildMagnet(infoHash: String, name: String, sources: List<String>): String {
        val cleanHash = infoHash.trim().lowercase()
        val sb = StringBuilder("magnet:?xt=urn:btih:").append(cleanHash)
        if (name.isNotBlank()) {
            sb.append("&dn=").append(URLEncoder.encode(name, "UTF-8"))
        }
        val trackers = linkedSetOf<String>()
        for (src in sources) {
            if (src.startsWith("tracker:", ignoreCase = true)) {
                trackers.add(src.substring("tracker:".length).trim())
            } else if (src.startsWith("udp://", true) || src.startsWith("http://", true) || src.startsWith("https://", true)) {
                trackers.add(src.trim())
            }
        }
        for (tr in trackers) {
            sb.append("&tr=").append(URLEncoder.encode(tr, "UTF-8"))
        }
        return sb.toString()
    }

    /**
     * Starts streaming a magnet link or infoHash inside the built-in player.
     * Blocks on background thread until metadata is fetched and first header pieces arrive,
     * returning the local loopback http://127.0.0.1:<port>/stream URL for Media3 ExoPlayer.
     */
    fun startStream(
        context: Context,
        magnetUri: String,
        preferredFileIdx: Int?,
        profile: TorrentProfile,
        autoDeletePrev: Boolean
    ): ReadyStream {
        stop(autoDelete = autoDeletePrev)

        synchronized(lock) {
            running.set(true)
            lastError = null
            statusText = "Starting P2P engine…"
        }

        val saveDir = File(context.cacheDir, "torrents").apply {
            if (autoDeletePrev) deleteRecursively()
            mkdirs()
        }
        torrentSaveDir = saveDir

        val sm = ensureSession(profile)
        statusText = "Finding peers & metadata…"

        val infoBytes = sm.fetchMagnet(magnetUri, 45, saveDir)
            ?: run {
                val msg = "Timed out fetching torrent metadata (no active peers found)."
                lastError = msg
                statusText = msg
                throw IllegalStateException(msg)
            }

        if (!running.get()) throw IllegalStateException("Cancelled")

        val ti = TorrentInfo.bdecode(infoBytes)
        val files = ti.files()
        val chosenIdx = pickVideoFileIndex(files.numFiles(), preferredFileIdx) { i ->
            files.fileName(i) to files.fileSize(i)
        }

        val priorities = Array(files.numFiles()) { i ->
            if (i == chosenIdx) Priority.TOP_PRIORITY else Priority.IGNORE
        }

        statusText = "Buffering start of video…"
        sm.download(ti, saveDir, null, priorities, null, TorrentFlags.SEQUENTIAL_DOWNLOAD)

        // Wait briefly for TorrentHandle to register
        val hash = ti.infoHash()
        var handle: TorrentHandle? = null
        val waitHandleUntil = System.currentTimeMillis() + 8_000L
        while (running.get() && handle == null && System.currentTimeMillis() < waitHandleUntil) {
            val h = sm.find(hash)
            if (h != null && h.isValid) handle = h else Thread.sleep(150L)
        }
        if (handle == null) {
            throw IllegalStateException("Could not initialize torrent handle")
        }

        val fileOffset = files.fileOffset(chosenIdx)
        val fileSize = files.fileSize(chosenIdx)
        val relPath = files.filePath(chosenIdx)
        val fileName = files.fileName(chosenIdx)
        val pieceLen = ti.pieceLength()
        val numPieces = ti.numPieces()
        val startPiece = (fileOffset / pieceLen).toInt().coerceIn(0, numPieces - 1)
        val endPiece = (((fileOffset + max(0L, fileSize - 1L)) / pieceLen).toInt()).coerceIn(startPiece, numPieces - 1)

        handle.prioritizeFiles(priorities)
        handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)

        synchronized(lock) {
            activeHandle = handle
            activeFile = File(saveDir, relPath)
            activeFileOffset = fileOffset
            activeFileSize = fileSize
            activeFileName = fileName
            activePieceLength = pieceLen
            activeNumPieces = numPieces
            activeStartPiece = startPiece
            activeEndPiece = endPiece
        }

        // Prioritize header pieces (fast playback start) + tail pieces (MP4 moov / MKV cues index)
        prioritizeInitialWindow(handle, startPiece, endPiece)

        // Wait until first 2 pieces (or all if tiny) are downloaded before launching Media3
        val mustHaveEnd = min(endPiece, startPiece + 1)
        val prebufferDeadline = System.currentTimeMillis() + 60_000L
        while (running.get() && System.currentTimeMillis() < prebufferDeadline) {
            val allReady = (startPiece..mustHaveEnd).all { p -> runCatching { handle.havePiece(p) }.getOrDefault(false) }
            if (allReady) break
            val st = runCatching { handle.status() }.getOrNull()
            if (st != null) {
                statusText = "Buffering P2P… ${st.numPeers()} peers • ${formatRate(st.downloadPayloadRate().toLong())}"
            }
            Thread.sleep(250L)
        }

        if (!running.get()) throw IllegalStateException("Cancelled")

        val localPort = startHttpProxy()
        val url = "http://127.0.0.1:$localPort/stream/${URLEncoder.encode(fileName, "UTF-8")}"
        statusText = "Streaming"
        return ReadyStream(url, fileName, fileSize)
    }

    fun getStats(): Stats {
        val h = activeHandle
        if (h == null || !h.isValid) {
            return Stats(
                state = statusText,
                peers = 0,
                seeds = 0,
                downloadRateBps = 0L,
                uploadRateBps = 0L,
                progress = 0f,
                fileName = activeFileName,
                fileSize = activeFileSize,
                ready = false,
                error = lastError
            )
        }
        val st: TorrentStatus? = runCatching { h.status() }.getOrNull()
        return Stats(
            state = st?.state()?.name ?: statusText,
            peers = st?.numPeers() ?: 0,
            seeds = st?.numSeeds() ?: 0,
            downloadRateBps = (st?.downloadPayloadRate() ?: 0).toLong(),
            uploadRateBps = (st?.uploadPayloadRate() ?: 0).toLong(),
            progress = st?.progress() ?: 0f,
            fileName = activeFileName,
            fileSize = activeFileSize,
            ready = activeFile != null && serverSocket != null,
            error = lastError
        )
    }

    fun stop(autoDelete: Boolean = true) {
        running.set(false)
        synchronized(lock) {
            runCatching { serverSocket?.close() }
            serverSocket = null

            val h = activeHandle
            val sm = session
            if (h != null && sm != null) {
                runCatching {
                    if (autoDelete) {
                        sm.remove(h, SessionHandle.DELETE_FILES)
                    } else {
                        h.pause()
                        sm.remove(h)
                    }
                }
            }
            activeHandle = null
            activeFile = null
            activeFileSize = 0L
            activeFileName = ""
            statusText = "Idle"
            lastError = null
        }

        if (autoDelete) {
            runCatching { torrentSaveDir?.deleteRecursively() }
        }
    }

    fun shutdown() {
        stop(autoDelete = true)
        synchronized(lock) {
            runCatching { session?.stop() }
            session = null
        }
    }

    private fun ensureSession(profile: TorrentProfile): SessionManager {
        synchronized(lock) {
            val existing = session
            if (existing != null) {
                val sp = SettingsPack()
                    .connectionsLimit(profile.maxPeers)
                    .uploadRateLimit(profile.uploadLimitBps)
                    .activeDownloads(1)
                    .activeSeeds(0)
                    .activeLimit(2)
                runCatching { existing.applySettings(sp) }
                return existing
            }

            val sp = SettingsPack()
                .connectionsLimit(profile.maxPeers)
                .uploadRateLimit(profile.uploadLimitBps)
                .activeDownloads(1)
                .activeSeeds(0)
                .activeLimit(2)
                .activeDhtLimit(60)
                .activeTrackerLimit(30)
                .seedingOutgoingConnections(false)
                .setBoolean(settings_pack.bool_types.enable_dht.swigValue(), true)
                .setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), true)
                .setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true)
                .setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true)

            val sm = SessionManager()
            sm.start(SessionParams(sp))
            session = sm
            return sm
        }
    }

    private fun pickVideoFileIndex(
        count: Int,
        preferredIdx: Int?,
        infoAt: (Int) -> Pair<String, Long>
    ): Int {
        if (preferredIdx != null && preferredIdx in 0 until count) {
            return preferredIdx
        }
        var bestIdx = 0
        var bestSize = -1L
        var bestVideoIdx = -1
        var bestVideoSize = -1L
        for (i in 0 until count) {
            val (name, size) = infoAt(i)
            val ext = name.substringAfterLast('.', "").lowercase()
            if (size > bestSize) {
                bestSize = size
                bestIdx = i
            }
            if (ext in VIDEO_EXTS && size > bestVideoSize) {
                bestVideoSize = size
                bestVideoIdx = i
            }
        }
        return if (bestVideoIdx >= 0) bestVideoIdx else bestIdx
    }

    private fun prioritizeInitialWindow(handle: TorrentHandle, startPiece: Int, endPiece: Int) {
        val headEnd = min(endPiece, startPiece + 10)
        for (p in startPiece..headEnd) {
            runCatching { handle.setPieceDeadline(p, (p - startPiece) * 200) }
        }
        // Prioritize last 2 pieces so MP4 moov atom / MKV cues index load right away for seeking
        val tailStart = max(headEnd + 1, endPiece - 1)
        for (p in tailStart..endPiece) {
            runCatching { handle.setPieceDeadline(p, 400 + (p - tailStart) * 200) }
        }
    }

    private fun prioritizeRange(byteStart: Long) {
        val handle = activeHandle ?: return
        val pieceLen = activePieceLength
        if (pieceLen <= 0 || !handle.isValid) return
        val absPos = activeFileOffset + byteStart
        val firstPiece = (absPos / pieceLen).toInt().coerceIn(activeStartPiece, activeEndPiece)
        val lastPiece = min(activeEndPiece, firstPiece + 18)
        for (p in firstPiece..lastPiece) {
            runCatching {
                if (!handle.havePiece(p)) {
                    handle.setPieceDeadline(p, (p - firstPiece) * 150)
                }
            }
        }
    }

    private fun startHttpProxy(): Int {
        val srv = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        serverSocket = srv
        val port = srv.localPort
        proxyExecutor.execute {
            while (running.get() && !srv.isClosed) {
                val client = runCatching { srv.accept() }.getOrNull() ?: break
                proxyExecutor.execute { handleHttpClient(client) }
            }
        }
        return port
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 30_000
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val reqLine = reader.readLine() ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()

                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(":").trim()
                    }
                }

                val totalSize = activeFileSize
                val file = activeFile ?: return
                if (totalSize <= 0L) return

                var start = 0L
                var end = totalSize - 1L
                var isPartial = false

                if (rangeHeader != null && rangeHeader.startsWith("bytes=", ignoreCase = true)) {
                    val spec = rangeHeader.substringAfter("=").substringBefore(",").trim()
                    val dashIdx = spec.indexOf('-')
                    if (dashIdx >= 0) {
                        val sStr = spec.substring(0, dashIdx).trim()
                        val eStr = spec.substring(dashIdx + 1).trim()
                        start = sStr.toLongOrNull() ?: 0L
                        end = eStr.toLongOrNull() ?: (totalSize - 1L)
                        if (end >= totalSize) end = totalSize - 1L
                        if (start > end || start < 0L) return
                        isPartial = true
                    }
                }

                val contentLength = (end - start) + 1L
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
                val mime = guessVideoMime(activeFileName)

                val headers = StringBuilder()
                    .append(statusLine).append("\r\n")
                    .append("Content-Type: ").append(mime).append("\r\n")
                    .append("Accept-Ranges: bytes\r\n")
                    .append("Content-Length: ").append(contentLength).append("\r\n")
                    .append("Connection: close\r\n")
                if (isPartial) {
                    headers.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(totalSize).append("\r\n")
                }
                headers.append("\r\n")
                out.write(headers.toString().toByteArray(Charsets.US_ASCII))
                out.flush()

                if (method == "HEAD") return

                prioritizeRange(start)

                // Wait for file to be created on disk by libtorrent
                var waitFile = 0
                while (running.get() && !file.exists() && waitFile < 100) {
                    Thread.sleep(100L)
                    waitFile++
                }
                if (!file.exists()) return

                RandomAccessFile(file, "r").use { raf ->
                    val buf = ByteArray(64 * 1024)
                    var pos = start
                    var lastPrioritizedPiece = -1
                    while (running.get() && pos <= end) {
                        val absPos = activeFileOffset + pos
                        val pieceIdx = (absPos / activePieceLength).toInt().coerceIn(activeStartPiece, activeEndPiece)

                        if (pieceIdx != lastPrioritizedPiece) {
                            prioritizeRange(pos)
                            lastPrioritizedPiece = pieceIdx
                        }

                        // Wait until libtorrent verifies & flushes this piece
                        val handle = activeHandle ?: break
                        while (running.get() && !handle.havePiece(pieceIdx)) {
                            Thread.sleep(80L)
                        }
                        if (!running.get()) break

                        val pieceEndRel = ((pieceIdx + 1L) * activePieceLength.toLong()) - activeFileOffset - 1L
                        val maxChunkEnd = min(end, pieceEndRel)
                        val remainingInPiece = (maxChunkEnd - pos) + 1L
                        val toRead = min(buf.size.toLong(), remainingInPiece).toInt()
                        if (toRead <= 0) break

                        raf.seek(pos)
                        val n = raf.read(buf, 0, toRead)
                        if (n <= 0) {
                            Thread.sleep(50L)
                            continue
                        }
                        out.write(buf, 0, n)
                        pos += n.toLong()
                    }
                    out.flush()
                }
            }.onFailure { err ->
                if (running.get()) {
                    Log.d(TAG, "Proxy client closed: ${err.message}")
                }
            }
        }
    }

    private fun guessVideoMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "ts" -> "video/mp2t"
        else -> "video/x-matroska"
    }

    fun formatRate(bps: Long): String {
        val kb = bps / 1024.0
        return if (kb >= 1024.0) "${"%.1f".format(kb / 1024.0)} MB/s" else "${"%.0f".format(kb)} KB/s"
    }
}
