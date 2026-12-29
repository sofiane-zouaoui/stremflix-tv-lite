package com.stremflix.tvlite.player

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.data.CodecPref
import com.stremflix.tvlite.data.DecoderMode
import com.stremflix.tvlite.model.SubtitleItem
import com.stremflix.tvlite.model.WatchProgress
import com.stremflix.tvlite.ui.UiHelpers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Ultra-light zero-copy Android TV player tuned for:
 * - 4x ARM Cortex-A55 @ 1.4 GHz
 * - 1 GB RAM (capped buffers + evicted image cache + zero UI overdraw when hidden)
 * - Silky-smooth 1080p H.264 & H.265 hardware decoding on SurfaceView
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SUBTITLE = "extra_subtitle"
        const val EXTRA_MEDIA_ID = "extra_media_id"
        const val EXTRA_VIDEO_ID = "extra_video_id"
        const val EXTRA_TYPE = "extra_type"
        const val EXTRA_POSTER = "extra_poster"
        const val EXTRA_SEASON = "extra_season"
        const val EXTRA_EPISODE = "extra_episode"
        const val EXTRA_START_MS = "extra_start_ms"
        const val EXTRA_SUBTITLES = "extra_subtitles"
        const val EXTRA_HEADERS = "extra_headers"
        const val EXTRA_BINGE_GROUP = "extra_binge_group"
        const val EXTRA_MAGNET = "extra_magnet"
        const val EXTRA_FILE_IDX = "extra_file_idx"
        const val EXTRA_NEXT_VIDEO_ID = "extra_next_video_id"
        const val EXTRA_NEXT_SEASON = "extra_next_season"
        const val EXTRA_NEXT_EPISODE = "extra_next_episode"
        const val EXTRA_NEXT_TITLE = "extra_next_title"

        private const val OVERLAY_TIMEOUT_MS = 3500L
        private const val PROGRESS_SAVE_INTERVAL_MS = 10_000L

        fun launch(
            context: Context,
            url: String,
            title: String,
            subtitle: String = "",
            mediaId: String = "",
            videoId: String = "",
            type: String = "movie",
            poster: String? = null,
            season: Int = 0,
            episode: Int = 0,
            startMs: Long = 0L,
            subtitles: ArrayList<SubtitleItem> = arrayListOf(),
            headers: HashMap<String, String> = hashMapOf(),
            bingeGroup: String? = null,
            magnetUri: String? = null,
            fileIdx: Int? = null,
            nextVideoId: String? = null,
            nextSeason: Int = 0,
            nextEpisode: Int = 0,
            nextTitle: String? = null
        ) {
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_MEDIA_ID, mediaId)
                putExtra(EXTRA_VIDEO_ID, videoId)
                putExtra(EXTRA_TYPE, type)
                putExtra(EXTRA_POSTER, poster)
                putExtra(EXTRA_SEASON, season)
                putExtra(EXTRA_EPISODE, episode)
                putExtra(EXTRA_START_MS, startMs)
                putExtra(EXTRA_SUBTITLES, subtitles)
                putExtra(EXTRA_HEADERS, headers)
                putExtra(EXTRA_BINGE_GROUP, bingeGroup)
                putExtra(EXTRA_MAGNET, magnetUri)
                if (fileIdx != null) putExtra(EXTRA_FILE_IDX, fileIdx)
                if (!nextVideoId.isNullOrBlank()) {
                    putExtra(EXTRA_NEXT_VIDEO_ID, nextVideoId)
                    putExtra(EXTRA_NEXT_SEASON, nextSeason)
                    putExtra(EXTRA_NEXT_EPISODE, nextEpisode)
                    putExtra(EXTRA_NEXT_TITLE, nextTitle)
                }
            }
            context.startActivity(intent)
        }
    }

    private lateinit var surfaceView: SurfaceView
    private lateinit var loadingBox: View
    private lateinit var loadingSpinner: ProgressBar
    private lateinit var p2pStatusView: TextView
    private lateinit var subtitleText: TextView
    private lateinit var statsHud: TextView
    private lateinit var overlayRoot: View
    private lateinit var tvTitle: TextView
    private lateinit var tvSubtitle: TextView
    private lateinit var tvTimePos: TextView
    private lateinit var tvTimeDur: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var btnPlayPause: TextView
    private lateinit var btnRew: TextView
    private lateinit var btnFwd: TextView
    private lateinit var btnSubs: TextView
    private lateinit var btnAudio: TextView
    private lateinit var btnSpeed: TextView
    private lateinit var btnStats: TextView
    private lateinit var btnScale: TextView

    private var player: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private lateinit var displayModeHelper: DisplayModeHelper
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Intent payload
    private var streamUrl = ""
    private var magnetUri = ""
    private var preferredFileIdx: Int? = null
    private var isTorrentMode = false
    private var savedOriginUrl = ""
    private var titleText = ""
    private var metaSubtitle = ""
    private var mediaId = ""
    private var videoId = ""
    private var mediaType = "movie"
    private var posterUrl: String? = null
    private var seasonNum = 0
    private var episodeNum = 0
    private var startPositionMs = 0L
    private var bingeGroup: String? = null
    private var nextVideoId: String = ""
    private var nextSeason: Int = 0
    private var nextEpisode: Int = 0
    private var nextTitle: String = ""
    private var nextAutoTriggered = false
    private var extraSubtitles: List<SubtitleItem> = emptyList()
    private var extraHeaders: Map<String, String> = emptyMap()

    // Playback state & stats
    private var overlayVisible = false
    private var statsVisible = false
    private var isSeeking = false
    private var fillMode = false // false = FIT, true = FILL/CROP
    private var lastVideoWidth = 0
    private var lastVideoHeight = 0
    private var lastPixelRatio = 1f
    private var lastVideoFps = 0f
    private var activeDecoderName = "initializing…"
    private var isActiveDecoderHw = true
    private var activeMime = ""
    private var droppedFramesTotal = 0
    private var matchedDisplayHz = ""
    private var lastSavedAt = 0L
    private var lastKnownPosMs = 0L
    private var lastKnownDurMs = 0L

    private val hideOverlayRunnable = Runnable { hideOverlay() }
    private val p2pPollRunnable = object : Runnable {
        override fun run() {
            if (!isTorrentMode || player != null) return
            val st = TorrentEngine.getStats()
            p2pStatusView.visibility = View.VISIBLE
            p2pStatusView.text = if (st.peers > 0 || st.downloadRateBps > 0) {
                "P2P ${st.state}  •  ${st.peers} peers (${st.seeds} seeds)  •  ${TorrentEngine.formatRate(st.downloadRateBps)}"
            } else {
                st.state
            }
            mainHandler.postDelayed(this, 600L)
        }
    }
    private val uiTickRunnable = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (overlayVisible) {
                updateProgressUi(p)
            }
            if (statsVisible) {
                updateStatsHud(p)
            }
            val now = System.currentTimeMillis()
            if (p.isPlaying && mediaId.isNotBlank() && now - lastSavedAt > PROGRESS_SAVE_INTERVAL_MS) {
                lastSavedAt = now
                saveProgressAsync(p.currentPosition, p.duration)
            }
            if (overlayVisible || statsVisible || p.isPlaying) {
                mainHandler.postDelayed(this, if (statsVisible || overlayVisible) 1000L else 2500L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Mali-G31 MP1: eliminate full-screen background fill behind SurfaceView overlay
        window.setBackgroundDrawable(null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        enterImmersiveMode()

        // Free all poster bitmap RAM BEFORE allocating hardware video decoder buffers!
        StremflixApp.imageLoader.pauseAndTrim()

        displayModeHelper = DisplayModeHelper(this)
        readIntentExtras()
        bindViews()
        setupControls()

        statsVisible = StremflixApp.prefs.showStatsByDefault
        statsHud.visibility = if (statsVisible) View.VISIBLE else View.GONE
        updateStatsHud(null)
    }

    override fun onStart() {
        super.onStart()
        if (isTorrentMode) {
            startTorrentAndPlay()
        } else {
            initPlayer()
        }
    }

    override fun onStop() {
        super.onStop()
        saveProgressSync()
        releasePlayer()
        if (isTorrentMode) {
            bgScope.launch { TorrentEngine.stop(autoDelete = StremflixApp.prefs.torrentAutoDelete) }
        }
        displayModeHelper.restore()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        bgScope.cancel()
        if (isTorrentMode) {
            Thread { TorrentEngine.stop(autoDelete = StremflixApp.prefs.torrentAutoDelete) }.start()
        }
        StremflixApp.imageLoader.resume()
    }

    @Suppress("UNCHECKED_CAST")
    private fun readIntentExtras() {
        streamUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        magnetUri = intent.getStringExtra(EXTRA_MAGNET).orEmpty()
        if (magnetUri.isBlank() && streamUrl.startsWith("magnet:", ignoreCase = true)) {
            magnetUri = streamUrl
        }
        isTorrentMode = magnetUri.isNotBlank()
        savedOriginUrl = if (isTorrentMode) magnetUri else streamUrl
        preferredFileIdx = if (intent.hasExtra(EXTRA_FILE_IDX)) intent.getIntExtra(EXTRA_FILE_IDX, -1).takeIf { it >= 0 } else null
        titleText = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Video" }
        metaSubtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
        mediaId = intent.getStringExtra(EXTRA_MEDIA_ID).orEmpty()
        videoId = intent.getStringExtra(EXTRA_VIDEO_ID).orEmpty().ifBlank { mediaId }
        mediaType = intent.getStringExtra(EXTRA_TYPE).orEmpty().ifBlank { "movie" }
        posterUrl = intent.getStringExtra(EXTRA_POSTER)
        seasonNum = intent.getIntExtra(EXTRA_SEASON, 0)
        episodeNum = intent.getIntExtra(EXTRA_EPISODE, 0)
        startPositionMs = intent.getLongExtra(EXTRA_START_MS, 0L)
        bingeGroup = intent.getStringExtra(EXTRA_BINGE_GROUP)
        nextVideoId = intent.getStringExtra(EXTRA_NEXT_VIDEO_ID).orEmpty()
        nextSeason = intent.getIntExtra(EXTRA_NEXT_SEASON, 0)
        nextEpisode = intent.getIntExtra(EXTRA_NEXT_EPISODE, 0)
        nextTitle = intent.getStringExtra(EXTRA_NEXT_TITLE).orEmpty()
        extraSubtitles = (intent.getSerializableExtra(EXTRA_SUBTITLES) as? List<SubtitleItem>) ?: emptyList()
        extraHeaders = (intent.getSerializableExtra(EXTRA_HEADERS) as? Map<String, String>) ?: emptyMap()
    }

    private fun bindViews() {
        surfaceView = findViewById(R.id.player_surface)
        loadingBox = findViewById(R.id.player_loading_box)
        loadingSpinner = findViewById(R.id.player_loading)
        p2pStatusView = findViewById(R.id.player_p2p_status)
        subtitleText = findViewById(R.id.player_subtitle_text)
        subtitleText.textSize = StremflixApp.prefs.subtitleSizeSp
        statsHud = findViewById(R.id.player_stats_hud)
        overlayRoot = findViewById(R.id.player_overlay)
        tvTitle = findViewById(R.id.player_title)
        tvSubtitle = findViewById(R.id.player_meta_subtitle)
        tvTimePos = findViewById(R.id.player_time_pos)
        tvTimeDur = findViewById(R.id.player_time_dur)
        seekBar = findViewById(R.id.player_seekbar)
        btnPlayPause = findViewById(R.id.btn_play_pause)
        btnRew = findViewById(R.id.btn_rew)
        btnFwd = findViewById(R.id.btn_fwd)
        btnSubs = findViewById(R.id.btn_subs)
        btnAudio = findViewById(R.id.btn_audio)
        btnSpeed = findViewById(R.id.btn_speed)
        btnStats = findViewById(R.id.btn_stats)
        btnScale = findViewById(R.id.btn_scale)

        tvTitle.text = titleText
        tvSubtitle.text = metaSubtitle
        tvSubtitle.visibility = if (metaSubtitle.isBlank()) View.GONE else View.VISIBLE

        // Mali-G31 MP1: OPAQUE surface lets Hardware Composer bypass GPU alpha blending completely
        surfaceView.setZOrderOnTop(false)
        surfaceView.holder.setFormat(PixelFormat.OPAQUE)

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (lastVideoFps > 1f) {
                    matchedDisplayHz = displayModeHelper.applyFrameRate(
                        holder.surface,
                        lastVideoFps,
                        StremflixApp.prefs.frameRateMode
                    )
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })
    }

    private fun setupControls() {
        val skipMs = StremflixApp.prefs.skipSeconds * 1000L
        btnRew.text = "-${StremflixApp.prefs.skipSeconds}s"
        btnFwd.text = "+${StremflixApp.prefs.skipSeconds}s"

        btnPlayPause.setOnClickListener {
            togglePlayPause()
            bumpOverlayTimer()
        }
        btnRew.setOnClickListener {
            seekBy(-skipMs)
            bumpOverlayTimer()
        }
        btnFwd.setOnClickListener {
            seekBy(skipMs)
            bumpOverlayTimer()
        }
        btnSubs.setOnClickListener {
            showTrackDialog(C.TRACK_TYPE_TEXT, "Subtitles")
            bumpOverlayTimer()
        }
        btnAudio.setOnClickListener {
            showTrackDialog(C.TRACK_TYPE_AUDIO, "Audio Track")
            bumpOverlayTimer()
        }
        btnSpeed.setOnClickListener {
            showSpeedDialog()
            bumpOverlayTimer()
        }
        btnStats.setOnClickListener {
            toggleStatsHud()
            bumpOverlayTimer()
        }
        btnScale.setOnClickListener {
            fillMode = !fillMode
            btnScale.text = if (fillMode) "Zoom" else "Fit"
            applyAspectRatio()
            bumpOverlayTimer()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val p = player ?: return
                    if (p.duration > 0) {
                        tvTimePos.text = UiHelpers.formatDuration((p.duration * progress) / 1000L)
                    }
                    bumpOverlayTimer()
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                isSeeking = false
                val p = player ?: return
                if (p.duration > 0 && bar != null) {
                    p.seekTo((p.duration * bar.progress) / 1000L)
                }
                bumpOverlayTimer()
            }
        })

        // Clicking the video surface toggles overlay (useful for air-mouse / touch)
        findViewById<View>(R.id.player_root).setOnClickListener {
            if (overlayVisible) hideOverlay() else showOverlay(focusPlay = true)
        }
    }

    private fun startTorrentAndPlay() {
        loadingBox.visibility = View.VISIBLE
        p2pStatusView.visibility = View.VISIBLE
        p2pStatusView.text = "Starting embedded P2P engine…"
        mainHandler.removeCallbacks(p2pPollRunnable)
        mainHandler.post(p2pPollRunnable)

        val prefs = StremflixApp.prefs
        bgScope.launch {
            val result = runCatching {
                TorrentEngine.startStream(
                    context = applicationContext,
                    magnetUri = magnetUri,
                    preferredFileIdx = preferredFileIdx,
                    profile = prefs.torrentProfile,
                    autoDeletePrev = prefs.torrentAutoDelete
                )
            }
            mainHandler.post {
                mainHandler.removeCallbacks(p2pPollRunnable)
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { ready ->
                    streamUrl = ready.localUrl
                    p2pStatusView.visibility = View.GONE
                    initPlayer()
                }.onFailure { err ->
                    loadingBox.visibility = View.GONE
                    p2pStatusView.visibility = View.GONE
                    AlertDialog.Builder(this@PlayerActivity)
                        .setTitle("P2P Stream Error")
                        .setMessage(err.message ?: "Could not start torrent stream.")
                        .setPositiveButton("Close") { _, _ -> finish() }
                        .setCancelable(false)
                        .show()
                }
            }
        }
    }

    private fun initPlayer() {
        if (player != null) return
        if (streamUrl.isBlank()) {
            Toast.makeText(this, "Empty stream URL", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val prefs = StremflixApp.prefs
        val buf = prefs.bufferPreset

        // 1. Strict hardware-first MediaCodec selector
        val renderersFactory = DefaultRenderersFactory(this)
            .setMediaCodecSelector(HardwareFirstCodecSelector(prefs.decoderMode))
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(prefs.decoderMode != DecoderMode.HW_STRICT)
            .setAllowedVideoJoiningTimeMs(5_000L)

        // 2. Track selector capped at 1080p for 1 GB RAM smoothness
        val selector = DefaultTrackSelector(this)
        val preferredMimes = when (prefs.codecPref) {
            CodecPref.HEVC_FIRST -> arrayOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264)
            CodecPref.H264_FIRST -> arrayOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265)
            CodecPref.BALANCED -> arrayOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264)
        }
        val paramsBuilder = selector.buildUponParameters()
            .setMaxVideoSize(1920, 1080)
            .setTunnelingEnabled(prefs.tunnelingEnabled)
            .setAllowVideoMixedMimeTypeAdaptiveness(false)
            .setAllowVideoNonSeamlessAdaptiveness(false)
            .setForceHighestSupportedBitrate(false)
            .setPreferredVideoMimeTypes(*preferredMimes)
        if (prefs.preferredLang.isNotBlank()) {
            paramsBuilder.setPreferredAudioLanguage(prefs.preferredLang)
            paramsBuilder.setPreferredTextLanguage(prefs.preferredLang)
        }
        selector.parameters = paramsBuilder.build()
        trackSelector = selector

        // 3. RAM-capped anti-stutter buffer (hard cap 12/24/36 MB — never starves 1 GB OS!)
        val allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        val loadControl = DefaultLoadControl.Builder()
            .setAllocator(allocator)
            .setBufferDurationsMs(
                buf.minMs,
                buf.maxMs,
                1_500, // fast start
                3_000  // prevents micro-rebuffer thrashing
            )
            .setTargetBufferBytes(buf.targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(5_000, false)
            .build()

        // 4. OkHttp HTTP client for reliable streaming + redirects + custom headers
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()

        val httpFactory = OkHttpDataSource.Factory(okHttp)
            .setUserAgent(prefs.userAgent)
        if (extraHeaders.isNotEmpty()) {
            httpFactory.setDefaultRequestProperties(extraHeaders)
        }
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()

        exo.setVideoSurfaceView(surfaceView)
        exo.playWhenReady = true
        droppedFramesTotal = 0

        exo.addListener(playerListener)
        exo.addAnalyticsListener(analyticsListener)

        // Build MediaItem with optional external subtitles
        val uri = if (streamUrl.startsWith("/")) Uri.fromFile(java.io.File(streamUrl)) else Uri.parse(streamUrl)
        val itemBuilder = MediaItem.Builder().setUri(uri)

        if (extraSubtitles.isNotEmpty()) {
            val subConfigs = extraSubtitles.mapNotNull { sub ->
                if (sub.url.isBlank()) null else {
                    val mime = guessSubtitleMime(sub.url)
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                        .setMimeType(mime)
                        .setLanguage(sub.lang)
                        .setLabel(sub.lang.uppercase())
                        .build()
                }
            }
            itemBuilder.setSubtitleConfigurations(subConfigs)
        }

        exo.setMediaItem(itemBuilder.build())
        if (startPositionMs > 2_000L) {
            exo.seekTo(startPositionMs)
        }
        exo.prepare()
        player = exo

        mainHandler.removeCallbacks(uiTickRunnable)
        mainHandler.post(uiTickRunnable)
    }

    private fun releasePlayer() {
        mainHandler.removeCallbacks(uiTickRunnable)
        mainHandler.removeCallbacks(hideOverlayRunnable)
        mainHandler.removeCallbacks(p2pPollRunnable)
        player?.let { p ->
            lastKnownPosMs = p.currentPosition
            lastKnownDurMs = p.duration
            p.removeListener(playerListener)
            p.removeAnalyticsListener(analyticsListener)
            p.clearVideoSurfaceView(surfaceView)
            p.release()
        }
        player = null
        trackSelector = null
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            loadingBox.visibility =
                if (state == Player.STATE_BUFFERING || state == Player.STATE_IDLE) View.VISIBLE else View.GONE
            if (state != Player.STATE_BUFFERING) p2pStatusView.visibility = View.GONE
            updatePlayPauseLabel()
            if (state == Player.STATE_ENDED) {
                saveProgressAsync(lastKnownDurMs, lastKnownDurMs)
                if (StremflixApp.prefs.autoPlayNext && nextVideoId.isNotBlank() && !nextAutoTriggered) {
                    nextAutoTriggered = true
                    tryAutoPlayNextEpisode()
                } else {
                    showOverlay(focusPlay = true)
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayPauseLabel()
            if (!isPlaying) {
                player?.let { saveProgressAsync(it.currentPosition, it.duration) }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                lastVideoWidth = videoSize.width
                lastVideoHeight = videoSize.height
                lastPixelRatio = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
                applyAspectRatio()
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues
                .mapNotNull { it.text?.toString()?.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (text.isEmpty()) {
                subtitleText.visibility = View.GONE
            } else {
                subtitleText.text = text
                subtitleText.visibility = View.VISIBLE
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            loadingBox.visibility = View.GONE
            val msg = buildString {
                append(error.errorCodeName)
                error.cause?.message?.let { append("\n").append(it) }
                if (StremflixApp.prefs.decoderMode == DecoderMode.HW_STRICT) {
                    append("\n\nTip: Switch Decoder Mode to HW Preferred in Settings if this stream uses an unsupported profile.")
                }
            }
            AlertDialog.Builder(this@PlayerActivity)
                .setTitle("Playback Error")
                .setMessage(msg)
                .setPositiveButton("Close") { _, _ -> finish() }
                .setCancelable(false)
                .show()
        }
    }

    private fun tryAutoPlayNextEpisode() {
        loadingBox.visibility = View.VISIBLE
        p2pStatusView.visibility = View.VISIBLE
        p2pStatusView.text = "Loading next episode (S${nextSeason}E${nextEpisode})…"
        bgScope.launch {
            val nextPick = runCatching {
                val addons = StremflixApp.db.getAddons()
                val raw = StremflixApp.client.fetchStreams(addons, mediaType, nextVideoId)
                val subs = StremflixApp.client.fetchSubtitles(addons, mediaType, nextVideoId)
                val scored = StreamScorer.scoreAndSort(raw, StremflixApp.prefs.codecPref, CodecInspector.getReport())
                val sameBinge = if (!bingeGroup.isNullOrBlank()) {
                    scored.firstOrNull { it.bingeGroup == bingeGroup && (!it.url.isNullOrBlank() || !it.infoHash.isNullOrBlank()) }
                } else null
                val chosen = sameBinge ?: scored.firstOrNull { !it.url.isNullOrBlank() || !it.infoHash.isNullOrBlank() }
                chosen?.let { it to subs }
            }.getOrNull()

            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (nextPick == null) {
                    p2pStatusView.visibility = View.GONE
                    loadingBox.visibility = View.GONE
                    Toast.makeText(this@PlayerActivity, "No stream found for next episode", Toast.LENGTH_SHORT).show()
                    showOverlay(focusPlay = true)
                    return@post
                }
                val (stream, addonSubs) = nextPick
                val allSubs = ArrayList<SubtitleItem>().apply {
                    addAll(stream.subtitles)
                    addAll(addonSubs)
                }
                val nextLabel = "S${nextSeason}E${nextEpisode} • $nextTitle"
                val url = stream.url ?: TorrentEngine.buildMagnet(stream.infoHash.orEmpty(), stream.displayTitle, stream.sources)
                val magnet = if (stream.url.isNullOrBlank() && !stream.infoHash.isNullOrBlank()) url else null
                launch(
                    context = this@PlayerActivity,
                    url = url,
                    title = titleText,
                    subtitle = listOf(nextLabel, stream.badge).filter { it.isNotBlank() }.joinToString("  •  "),
                    mediaId = mediaId,
                    videoId = nextVideoId,
                    type = mediaType,
                    poster = posterUrl,
                    season = nextSeason,
                    episode = nextEpisode,
                    startMs = 0L,
                    subtitles = allSubs,
                    headers = HashMap(stream.headers),
                    bingeGroup = stream.bingeGroup,
                    magnetUri = magnet,
                    fileIdx = stream.fileIdx
                )
                finish()
            }
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            activeDecoderName = decoderName
            isActiveDecoderHw = !CodecInspector.isSoftwareDecoderName(decoderName)
            mainHandler.post { if (statsVisible) updateStatsHud(player) }
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            activeMime = format.sampleMimeType.orEmpty()
            if (format.frameRate > 1f) {
                lastVideoFps = format.frameRate
                mainHandler.post {
                    matchedDisplayHz = displayModeHelper.applyFrameRate(
                        surfaceView.holder.surface,
                        lastVideoFps,
                        StremflixApp.prefs.frameRateMode
                    )
                    if (statsVisible) updateStatsHud(player)
                }
            }
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long
        ) {
            droppedFramesTotal += droppedFrames
        }
    }

    private fun applyAspectRatio() {
        val parent = surfaceView.parent as? FrameLayout ?: return
        val pw = parent.width
        val ph = parent.height
        if (pw <= 0 || ph <= 0 || lastVideoWidth <= 0 || lastVideoHeight <= 0) return

        val videoAspect = (lastVideoWidth.toFloat() * lastPixelRatio) / lastVideoHeight.toFloat()
        val viewAspect = pw.toFloat() / ph.toFloat()

        val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
        if (fillMode) {
            if (videoAspect > viewAspect) {
                lp.height = ph
                lp.width = (ph * videoAspect).roundToInt()
            } else {
                lp.width = pw
                lp.height = (pw / videoAspect).roundToInt()
            }
        } else {
            if (videoAspect > viewAspect) {
                lp.width = pw
                lp.height = (pw / videoAspect).roundToInt()
            } else {
                lp.height = ph
                lp.width = (ph * videoAspect).roundToInt()
            }
        }
        lp.gravity = Gravity.CENTER
        surfaceView.layoutParams = lp
    }

    private fun updateProgressUi(p: ExoPlayer) {
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.coerceAtLeast(0L)
        lastKnownPosMs = pos
        lastKnownDurMs = dur
        tvTimePos.text = UiHelpers.formatDuration(pos)
        tvTimeDur.text = if (dur > 0) UiHelpers.formatDuration(dur) else "--:--"
        if (!isSeeking && dur > 0) {
            seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
            seekBar.secondaryProgress = ((p.bufferedPosition * 1000L) / dur).toInt().coerceIn(0, 1000)
        }
    }

    private fun updateStatsHud(p: ExoPlayer?) {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val freeMb = mi.availMem / (1024L * 1024L)
        val rt = Runtime.getRuntime()
        val appMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)

        val bufSec = if (p != null) {
            ((p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)) / 1000.0
        } else 0.0

        val hwTag = if (isActiveDecoderHw) "HW ZERO-COPY" else "SW (MAY STUTTER)"
        val fpsTxt = if (lastVideoFps > 0f) "%.3f fps".format(lastVideoFps) else "--"
        val hzTxt = matchedDisplayHz.ifBlank { "${"%.2f".format(displayModeHelper.getCurrentRefreshRate())} Hz" }
        val codecShort = activeMime.removePrefix("video/").uppercase().ifBlank { "--" }

        statsHud.text = buildString {
            appendLine("$hwTag  •  $codecShort  •  ${lastVideoWidth}x${lastVideoHeight} @ $fpsTxt")
            appendLine("Decoder: $activeDecoderName")
            appendLine("Display: $hzTxt  •  Dropped: $droppedFramesTotal  •  Buf: ${"%.1f".format(bufSec)}s")
            if (isTorrentMode) {
                val ts = TorrentEngine.getStats()
                val pct = "%.1f%%".format(ts.progress * 100f)
                appendLine("P2P: ${ts.peers} peers (${ts.seeds} seeds)  •  DL ${TorrentEngine.formatRate(ts.downloadRateBps)}  •  $pct")
            }
            append("App Heap: ${appMb} MB  •  Free RAM: ${freeMb} MB")
        }
        statsHud.setTextColor(if (isActiveDecoderHw) Color.parseColor("#E6F4EA") else Color.parseColor("#FFAB91"))
    }

    private fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
        updatePlayPauseLabel()
    }

    private fun updatePlayPauseLabel() {
        val playing = player?.isPlaying == true
        btnPlayPause.text = if (playing) "Pause" else "Play"
    }

    private fun seekBy(deltaMs: Long) {
        val p = player ?: return
        val dur = p.duration.coerceAtLeast(0L)
        val target = (p.currentPosition + deltaMs).coerceAtLeast(0L)
        p.seekTo(if (dur > 0) target.coerceAtMost(dur) else target)
        updateProgressUi(p)
    }

    private fun toggleStatsHud() {
        statsVisible = !statsVisible
        statsHud.visibility = if (statsVisible) View.VISIBLE else View.GONE
        if (statsVisible) {
            updateStatsHud(player)
            mainHandler.removeCallbacks(uiTickRunnable)
            mainHandler.post(uiTickRunnable)
        }
    }

    private fun showOverlay(focusPlay: Boolean) {
        overlayVisible = true
        overlayRoot.visibility = View.VISIBLE
        player?.let { updateProgressUi(it) }
        if (focusPlay) btnPlayPause.requestFocus()
        bumpOverlayTimer()
        mainHandler.removeCallbacks(uiTickRunnable)
        mainHandler.post(uiTickRunnable)
    }

    private fun hideOverlay() {
        overlayVisible = false
        // View.GONE eliminates overdraw on weak Mali TV GPUs during playback
        overlayRoot.visibility = View.GONE
        mainHandler.removeCallbacks(hideOverlayRunnable)
    }

    private fun bumpOverlayTimer() {
        mainHandler.removeCallbacks(hideOverlayRunnable)
        mainHandler.postDelayed(hideOverlayRunnable, OVERLAY_TIMEOUT_MS)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val skipMs = StremflixApp.prefs.skipSeconds * 1000L
            when (event.keyCode) {
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_I -> {
                    toggleStatsHud()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                    togglePlayPause()
                    showOverlay(focusPlay = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    player?.play()
                    showOverlay(focusPlay = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    player?.pause()
                    showOverlay(focusPlay = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(skipMs)
                    showOverlay(focusPlay = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-skipMs)
                    showOverlay(focusPlay = false)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!overlayVisible) {
                        seekBy(if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) skipMs else -skipMs)
                        showOverlay(focusPlay = false)
                        return true
                    }
                    bumpOverlayTimer()
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!overlayVisible) {
                        showOverlay(focusPlay = true)
                        return true
                    }
                    bumpOverlayTimer()
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!overlayVisible) {
                        togglePlayPause()
                        showOverlay(focusPlay = true)
                        return true
                    }
                    bumpOverlayTimer()
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (overlayVisible) {
                        hideOverlay()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showSpeedDialog() {
        val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val labels = speeds.map { "${it}x" }.toTypedArray()
        val current = player?.playbackParameters?.speed ?: 1.0f
        val checked = speeds.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }.coerceAtLeast(1)

        AlertDialog.Builder(this)
            .setTitle("Playback Speed")
            .setSingleChoiceItems(labels, checked) { dialog, idx ->
                player?.setPlaybackSpeed(speeds[idx])
                btnSpeed.text = labels[idx]
                dialog.dismiss()
            }
            .show()
    }

    private fun showTrackDialog(trackType: Int, title: String) {
        val p = player ?: return
        val selector = trackSelector ?: return
        val groups = p.currentTracks.groups.filter { it.type == trackType }

        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (trackType == C.TRACK_TYPE_TEXT) {
            labels.add("Off")
            actions.add {
                selector.parameters = selector.buildUponParameters()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            }
        }

        var selectedIdx = if (trackType == C.TRACK_TYPE_TEXT) 0 else -1
        for (g in groups) {
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val desc = buildString {
                    append(f.label ?: f.language ?: "Track ${labels.size}")
                    if (!f.language.isNullOrBlank() && f.label != null) append(" (${f.language})")
                    if (trackType == C.TRACK_TYPE_AUDIO && f.channelCount > 0) append(" • ${f.channelCount}ch")
                    f.sampleMimeType?.let { append(" [${it.substringAfter('/')}]") }
                }
                if (g.isTrackSelected(i)) selectedIdx = labels.size
                labels.add(desc)
                val groupObj = g.mediaTrackGroup
                val trackIndex = i
                actions.add {
                    selector.parameters = selector.buildUponParameters()
                        .setTrackTypeDisabled(trackType, false)
                        .clearOverridesOfType(trackType)
                        .addOverride(TrackSelectionOverride(groupObj, trackIndex))
                        .build()
                }
            }
        }

        if (labels.isEmpty()) {
            Toast.makeText(this, "No $title tracks available", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), selectedIdx) { dialog, idx ->
                actions[idx].invoke()
                dialog.dismiss()
            }
            .show()
    }

    private fun saveProgressAsync(posMs: Long, durMs: Long) {
        if (mediaId.isBlank() || posMs < 3_000L) return
        val wp = WatchProgress(
            mediaId = mediaId,
            type = mediaType,
            title = titleText,
            poster = posterUrl,
            videoId = videoId,
            season = seasonNum,
            episode = episodeNum,
            streamUrl = savedOriginUrl,
            streamTitle = metaSubtitle,
            positionMs = posMs,
            durationMs = durMs.coerceAtLeast(0L),
            updatedAt = System.currentTimeMillis(),
            bingeGroup = bingeGroup
        )
        bgScope.launch {
            runCatching { StremflixApp.db.upsertProgress(wp) }
        }
    }

    private fun saveProgressSync() {
        val pos = player?.currentPosition ?: lastKnownPosMs
        val dur = player?.duration ?: lastKnownDurMs
        if (mediaId.isBlank() || pos < 3_000L) return
        runCatching {
            StremflixApp.db.upsertProgress(
                WatchProgress(
                    mediaId = mediaId,
                    type = mediaType,
                    title = titleText,
                    poster = posterUrl,
                    videoId = videoId,
                    season = seasonNum,
                    episode = episodeNum,
                    streamUrl = savedOriginUrl,
                    streamTitle = metaSubtitle,
                    positionMs = pos,
                    durationMs = dur.coerceAtLeast(0L),
                    updatedAt = System.currentTimeMillis(),
                    bingeGroup = bingeGroup
                )
            )
        }
    }

    private fun guessSubtitleMime(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains(".vtt") -> MimeTypes.TEXT_VTT
            lower.contains(".ass") || lower.contains(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }
}
