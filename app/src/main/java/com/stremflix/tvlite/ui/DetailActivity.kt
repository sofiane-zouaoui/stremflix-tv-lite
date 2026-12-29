package com.stremflix.tvlite.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.model.Episode
import com.stremflix.tvlite.model.MetaItem
import com.stremflix.tvlite.model.StreamItem
import com.stremflix.tvlite.model.SubtitleItem
import com.stremflix.tvlite.player.CodecInspector
import com.stremflix.tvlite.player.PlayerActivity
import com.stremflix.tvlite.player.StreamScorer
import com.stremflix.tvlite.player.TorrentEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_META = "extra_meta"

        fun launch(context: Context, item: MetaItem) {
            val intent = Intent(context, DetailActivity::class.java).putExtra(EXTRA_META, item)
            context.startActivity(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var meta: MetaItem

    private lateinit var ivPoster: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvSub: TextView
    private lateinit var tvDesc: TextView
    private lateinit var btnResume: TextView
    private lateinit var btnLibrary: TextView
    private lateinit var tvSeasonsHeader: TextView
    private lateinit var rvSeasons: RecyclerView
    private lateinit var tvEpisodesHeader: TextView
    private lateinit var rvEpisodes: RecyclerView
    private lateinit var tvStreamsHeader: TextView
    private lateinit var rvStreams: RecyclerView
    private lateinit var progress: ProgressBar

    private var episodesBySeason: Map<Int, List<Episode>> = emptyMap()
    private var selectedVideoId: String = ""
    private var selectedSeason: Int = 0
    private var selectedEpisode: Int = 0
    private var selectedLabel: String = ""
    private var addonSubs: List<SubtitleItem> = emptyList()

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)

        val passed = intent.getSerializableExtra(EXTRA_META) as? MetaItem
        if (passed == null) {
            finish()
            return
        }
        meta = passed
        selectedVideoId = meta.id

        bindViews()
        renderMeta(meta)
        loadFullMetaAndStreams()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun bindViews() {
        ivPoster = findViewById(R.id.detail_poster)
        tvTitle = findViewById(R.id.detail_title)
        tvSub = findViewById(R.id.detail_meta)
        tvDesc = findViewById(R.id.detail_desc)
        btnResume = findViewById(R.id.btn_detail_resume)
        btnLibrary = findViewById(R.id.btn_detail_library)
        tvSeasonsHeader = findViewById(R.id.detail_seasons_header)
        rvSeasons = findViewById(R.id.detail_seasons_recycler)
        tvEpisodesHeader = findViewById(R.id.detail_episodes_header)
        rvEpisodes = findViewById(R.id.detail_episodes_recycler)
        tvStreamsHeader = findViewById(R.id.detail_streams_header)
        rvStreams = findViewById(R.id.detail_streams_recycler)
        progress = findViewById(R.id.detail_progress)

        rvSeasons.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        rvSeasons.itemAnimator = null
        rvSeasons.setItemViewCacheSize(6)
        rvEpisodes.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        rvEpisodes.itemAnimator = null
        rvEpisodes.setItemViewCacheSize(6)
        rvStreams.layoutManager = LinearLayoutManager(this)
        rvStreams.itemAnimator = null

        updateLibraryButton()
        btnLibrary.setOnClickListener {
            val saved = StremflixApp.db.toggleLibrary(meta)
            Toast.makeText(this, if (saved) "Added to Library" else "Removed from Library", Toast.LENGTH_SHORT).show()
            updateLibraryButton()
        }
    }

    private fun updateLibraryButton() {
        val inLib = StremflixApp.db.isInLibrary(meta.id)
        btnLibrary.text = if (inLib) "✓ In Library" else "+ Save to Library"
    }

    private fun renderMeta(m: MetaItem) {
        tvTitle.text = m.name
        tvSub.text = listOfNotNull(
            m.type.uppercase(),
            m.releaseInfo,
            m.runtime,
            m.imdbRating?.let { "★ $it" },
            m.genres.take(3).joinToString(", ").takeIf { it.isNotBlank() }
        ).joinToString("  •  ")
        tvDesc.text = m.description ?: "No description available."
        StremflixApp.imageLoader.load(m.poster, ivPoster, 240, 360)

        val saved = StremflixApp.db.getProgress(m.id)
        if (saved != null && saved.streamUrl.isNotBlank()) {
            btnResume.visibility = View.VISIBLE
            val epTxt = if (saved.season > 0) "S${saved.season}E${saved.episode} " else ""
            btnResume.text = "Resume ${epTxt}(${UiHelpers.formatDuration(saved.positionMs)})"
            btnResume.setOnClickListener {
                PlayerActivity.launch(
                    context = this,
                    url = saved.streamUrl,
                    title = m.name,
                    subtitle = saved.streamTitle,
                    mediaId = m.id,
                    videoId = saved.videoId,
                    type = m.type,
                    poster = m.poster,
                    season = saved.season,
                    episode = saved.episode,
                    startMs = saved.positionMs,
                    bingeGroup = saved.bingeGroup
                )
            }
        } else {
            btnResume.visibility = View.GONE
        }

        if (m.episodes.isNotEmpty()) {
            // Group into Season 1, Season 2, ... (put Specials / Season 0 last)
            val sortedSeasons = m.episodes
                .groupBy { it.season }
                .entries
                .sortedWith(compareBy({ if (it.key == 0) Int.MAX_VALUE else it.key }))
            episodesBySeason = linkedMapOf<Int, List<Episode>>().apply {
                for (entry in sortedSeasons) put(entry.key, entry.value.sortedBy { it.episode })
            }

            val options = episodesBySeason.map { (num, eps) ->
                val label = if (num == 0) "Specials" else "Season $num"
                SeasonOption(seasonNumber = num, label = label, count = eps.size)
            }

            tvSeasonsHeader.visibility = View.VISIBLE
            rvSeasons.visibility = View.VISIBLE
            tvEpisodesHeader.visibility = View.VISIBLE
            rvEpisodes.visibility = View.VISIBLE

            val savedEp = saved?.let { wp -> m.episodes.firstOrNull { it.id == wp.videoId } }
            val defaultSeason = savedEp?.season ?: options.first().seasonNumber
            val defaultEp = savedEp ?: episodesBySeason[defaultSeason]?.firstOrNull()

            val seasonAdapter = SeasonAdapter(options) { opt ->
                selectSeason(opt.seasonNumber, preferredEpisode = null)
            }
            rvSeasons.adapter = seasonAdapter
            selectSeason(defaultSeason, preferredEpisode = defaultEp)
        } else {
            tvSeasonsHeader.visibility = View.GONE
            rvSeasons.visibility = View.GONE
            tvEpisodesHeader.visibility = View.GONE
            rvEpisodes.visibility = View.GONE
        }
    }

    private fun selectSeason(seasonNum: Int, preferredEpisode: Episode?) {
        val seasonEps = episodesBySeason[seasonNum].orEmpty()
        if (seasonEps.isEmpty()) return
        selectedSeason = seasonNum
        (rvSeasons.adapter as? SeasonAdapter)?.setSelected(seasonNum)

        val seasonLabel = if (seasonNum == 0) "Specials" else "Season $seasonNum"
        tvEpisodesHeader.text = "$seasonLabel — ${seasonEps.size} episodes"

        val epAdapter = EpisodeAdapter(seasonEps) { ep ->
            selectEpisode(ep)
        }
        rvEpisodes.adapter = epAdapter
        val target = preferredEpisode?.takeIf { p -> seasonEps.any { it.id == p.id } } ?: seasonEps.first()
        selectEpisode(target)
    }

    private fun selectEpisode(ep: Episode) {
        selectedVideoId = ep.id
        selectedSeason = ep.season
        selectedEpisode = ep.episode
        selectedLabel = if (ep.season == 0) "Special E${ep.episode} • ${ep.title}" else "S${ep.season}E${ep.episode} • ${ep.title}"
        (rvEpisodes.adapter as? EpisodeAdapter)?.setSelected(ep.id)
        loadStreamsForSelected()
    }

    private fun loadFullMetaAndStreams() {
        progress.visibility = View.VISIBLE
        scope.launch {
            val addons = withContext(Dispatchers.IO) { StremflixApp.db.getAddons() }
            val full = withContext(Dispatchers.IO) {
                StremflixApp.client.fetchMeta(addons, meta.type, meta.id)
            }
            if (full != null) {
                meta = full
                renderMeta(meta)
            }
            if (meta.episodes.isEmpty()) {
                loadStreamsForSelected()
            } else {
                progress.visibility = View.GONE
            }
        }
    }

    private fun loadStreamsForSelected() {
        progress.visibility = View.VISIBLE
        tvStreamsHeader.text = if (selectedLabel.isNotBlank()) {
            "Streams for $selectedLabel (HTTP + in-app P2P, sorted for 1080p HW)"
        } else {
            "Streams (HTTP + in-app P2P, sorted for 1080p HW)"
        }

        scope.launch {
            val addons = withContext(Dispatchers.IO) { StremflixApp.db.getAddons() }
            val rawStreams = withContext(Dispatchers.IO) {
                StremflixApp.client.fetchStreams(addons, meta.type, selectedVideoId)
            }
            addonSubs = withContext(Dispatchers.IO) {
                StremflixApp.client.fetchSubtitles(addons, meta.type, selectedVideoId)
            }
            val sorted = StreamScorer.scoreAndSort(
                streams = rawStreams,
                pref = StremflixApp.prefs.codecPref,
                report = CodecInspector.getReport()
            )
            progress.visibility = View.GONE

            if (sorted.isEmpty()) {
                tvStreamsHeader.text = "No streams returned by installed addons."
            }
            rvStreams.adapter = StreamAdapter(sorted) { stream -> onStreamClicked(stream) }
        }
    }

    private fun onStreamClicked(stream: StreamItem) {
        val allSubs = ArrayList<SubtitleItem>().apply {
            addAll(stream.subtitles)
            addAll(addonSubs)
        }
        val startMs = StremflixApp.db.getProgress(meta.id)
            ?.takeIf { it.videoId == selectedVideoId }
            ?.positionMs ?: 0L
        val orderedEps = episodesBySeason.values.flatten()
        val curIdx = orderedEps.indexOfFirst { it.id == selectedVideoId }
        val nextEp = if (curIdx >= 0 && curIdx + 1 < orderedEps.size) orderedEps[curIdx + 1] else null

        when {
            !stream.url.isNullOrBlank() -> {
                PlayerActivity.launch(
                    context = this,
                    url = stream.url,
                    title = meta.name,
                    subtitle = listOf(selectedLabel, stream.badge).filter { it.isNotBlank() }.joinToString("  •  "),
                    mediaId = meta.id,
                    videoId = selectedVideoId,
                    type = meta.type,
                    poster = meta.poster,
                    season = selectedSeason,
                    episode = selectedEpisode,
                    startMs = startMs,
                    subtitles = allSubs,
                    headers = HashMap(stream.headers),
                    bingeGroup = stream.bingeGroup,
                    nextVideoId = nextEp?.id,
                    nextSeason = nextEp?.season ?: 0,
                    nextEpisode = nextEp?.episode ?: 0,
                    nextTitle = nextEp?.title
                )
            }
            !stream.infoHash.isNullOrBlank() -> {
                val magnet = TorrentEngine.buildMagnet(
                    infoHash = stream.infoHash,
                    name = stream.displayTitle,
                    sources = stream.sources
                )
                PlayerActivity.launch(
                    context = this,
                    url = magnet,
                    title = meta.name,
                    subtitle = listOf(selectedLabel, stream.badge).filter { it.isNotBlank() }.joinToString("  •  "),
                    mediaId = meta.id,
                    videoId = selectedVideoId,
                    type = meta.type,
                    poster = meta.poster,
                    season = selectedSeason,
                    episode = selectedEpisode,
                    startMs = startMs,
                    subtitles = allSubs,
                    bingeGroup = stream.bingeGroup,
                    magnetUri = magnet,
                    fileIdx = stream.fileIdx,
                    nextVideoId = nextEp?.id,
                    nextSeason = nextEp?.season ?: 0,
                    nextEpisode = nextEp?.episode ?: 0,
                    nextTitle = nextEp?.title
                )
            }
            !stream.externalUrl.isNullOrBlank() -> {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(stream.externalUrl)))
                }.onFailure {
                    Toast.makeText(this, "No app can open this external URL", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
