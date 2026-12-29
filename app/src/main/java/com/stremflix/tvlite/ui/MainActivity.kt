package com.stremflix.tvlite.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.model.MetaItem
import com.stremflix.tvlite.model.WatchProgress
import com.stremflix.tvlite.player.CodecInspector
import com.stremflix.tvlite.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var tabHome: TextView
    private lateinit var tabSearch: TextView
    private lateinit var tabLibrary: TextView
    private lateinit var tabPlayUrl: TextView
    private lateinit var tabAddons: TextView
    private lateinit var tabSettings: TextView
    private lateinit var tvStatusPill: TextView

    private lateinit var homeContainer: View
    private lateinit var homeRecycler: RecyclerView
    private lateinit var emptyState: View
    private lateinit var homeLoading: ProgressBar

    private lateinit var searchContainer: View
    private lateinit var etSearch: EditText
    private lateinit var btnSearchGo: TextView
    private lateinit var searchRecycler: RecyclerView
    private lateinit var searchStatus: TextView

    private lateinit var libraryContainer: View
    private lateinit var libraryRecycler: RecyclerView
    private lateinit var libraryEmpty: TextView

    private lateinit var homeAdapter: HomeRowAdapter
    private lateinit var searchAdapter: HomeRowAdapter

    private enum class Tab { HOME, SEARCH, LIBRARY }
    private var activeTab = Tab.HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        setupAdapters()
        setupTabs()
        handleDeepLink(intent)
        maybeSyncOnStartup()
    }

    private fun maybeSyncOnStartup() {
        val prefs = StremflixApp.prefs
        if (prefs.stremioAuthKey.isNotBlank() && prefs.syncOnStartup) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { StremflixApp.sync.syncAllIntoDb(prefs.stremioAuthKey, StremflixApp.db) }
                }
                res.onSuccess { r ->
                    prefs.lastSyncAt = System.currentTimeMillis()
                    if (r.addonsAdded > 0 || r.libraryAdded > 0) {
                        Toast.makeText(
                            this@MainActivity,
                            "Synced +${r.addonsAdded} plugins, +${r.libraryAdded} library items",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (activeTab == Tab.HOME) loadHome()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        StremflixApp.imageLoader.resume()
        tvStatusPill.text = "${CodecInspector.getReport().shortBadge()}  •  ${UiHelpers.ramSummary(this)}"
        when (activeTab) {
            Tab.HOME -> loadHome()
            Tab.LIBRARY -> loadLibrary()
            Tab.SEARCH -> Unit
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun bindViews() {
        tabHome = findViewById(R.id.tab_home)
        tabSearch = findViewById(R.id.tab_search)
        tabLibrary = findViewById(R.id.tab_library)
        tabPlayUrl = findViewById(R.id.tab_play_url)
        tabAddons = findViewById(R.id.tab_addons)
        tabSettings = findViewById(R.id.tab_settings)
        tvStatusPill = findViewById(R.id.tv_status_pill)

        homeContainer = findViewById(R.id.home_container)
        homeRecycler = findViewById(R.id.home_recycler)
        emptyState = findViewById(R.id.empty_state)
        homeLoading = findViewById(R.id.home_loading)

        searchContainer = findViewById(R.id.search_container)
        etSearch = findViewById(R.id.et_search)
        btnSearchGo = findViewById(R.id.btn_search_go)
        searchRecycler = findViewById(R.id.search_recycler)
        searchStatus = findViewById(R.id.search_status)

        libraryContainer = findViewById(R.id.library_container)
        libraryRecycler = findViewById(R.id.library_recycler)
        libraryEmpty = findViewById(R.id.library_empty)

        findViewById<TextView>(R.id.btn_empty_addons).setOnClickListener {
            startActivity(Intent(this, AddonsActivity::class.java))
        }
        findViewById<TextView>(R.id.btn_empty_url).setOnClickListener {
            UiHelpers.showPlayUrlDialog(this)
        }
        findViewById<TextView>(R.id.btn_empty_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun setupAdapters() {
        val onMetaClick: (MetaItem) -> Unit = { item ->
            DetailActivity.launch(this, item)
        }
        val onProgressClick: (WatchProgress) -> Unit = { wp ->
            PlayerActivity.launch(
                context = this,
                url = wp.streamUrl,
                title = wp.title,
                subtitle = wp.streamTitle,
                mediaId = wp.mediaId,
                videoId = wp.videoId,
                type = wp.type,
                poster = wp.poster,
                season = wp.season,
                episode = wp.episode,
                startMs = wp.positionMs,
                bingeGroup = wp.bingeGroup
            )
        }
        val onProgressLongClick: (WatchProgress) -> Unit = { wp ->
            AlertDialog.Builder(this)
                .setTitle(wp.title)
                .setItems(arrayOf("Resume Playback", "Open Details", "Remove from Continue Watching")) { _, which ->
                    when (which) {
                        0 -> onProgressClick(wp)
                        1 -> DetailActivity.launch(
                            this,
                            MetaItem(id = wp.mediaId, type = wp.type, name = wp.title, poster = wp.poster)
                        )
                        2 -> {
                            StremflixApp.db.deleteProgress(wp.mediaId)
                            loadHome()
                        }
                    }
                }
                .show()
        }

        homeAdapter = HomeRowAdapter(onMetaClick, onProgressClick, onProgressLongClick)
        homeRecycler.layoutManager = LinearLayoutManager(this)
        homeRecycler.itemAnimator = null
        homeRecycler.adapter = homeAdapter

        searchAdapter = HomeRowAdapter(onMetaClick, onProgressClick, onProgressLongClick)
        searchRecycler.layoutManager = LinearLayoutManager(this)
        searchRecycler.itemAnimator = null
        searchRecycler.adapter = searchAdapter

        libraryRecycler.layoutManager = GridLayoutManager(this, 6)
        libraryRecycler.itemAnimator = null
    }

    private fun setupTabs() {
        tabHome.setOnClickListener { switchTab(Tab.HOME) }
        tabSearch.setOnClickListener { switchTab(Tab.SEARCH) }
        tabLibrary.setOnClickListener { switchTab(Tab.LIBRARY) }
        tabPlayUrl.setOnClickListener { UiHelpers.showPlayUrlDialog(this) }
        tabAddons.setOnClickListener { startActivity(Intent(this, AddonsActivity::class.java)) }
        tabSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<TextView>(R.id.tab_local).setOnClickListener {
            startActivity(Intent(this, LocalVideosActivity::class.java))
        }

        btnSearchGo.setOnClickListener { runSearch() }
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch()
                true
            } else false
        }
        switchTab(Tab.HOME)
    }

    private fun switchTab(tab: Tab) {
        activeTab = tab
        homeContainer.visibility = if (tab == Tab.HOME) View.VISIBLE else View.GONE
        searchContainer.visibility = if (tab == Tab.SEARCH) View.VISIBLE else View.GONE
        libraryContainer.visibility = if (tab == Tab.LIBRARY) View.VISIBLE else View.GONE

        tabHome.isSelected = tab == Tab.HOME
        tabSearch.isSelected = tab == Tab.SEARCH
        tabLibrary.isSelected = tab == Tab.LIBRARY

        when (tab) {
            Tab.HOME -> loadHome()
            Tab.LIBRARY -> loadLibrary()
            Tab.SEARCH -> etSearch.requestFocus()
        }
    }

    private fun loadHome() {
        scope.launch {
            val (continueList, addons) = withContext(Dispatchers.IO) {
                StremflixApp.db.getContinueWatching(16) to StremflixApp.db.getAddons()
            }

            val initialRows = mutableListOf<HomeRow>()
            if (continueList.isNotEmpty()) {
                initialRows.add(HomeRow(title = "Continue Watching", progressItems = continueList))
            }
            homeAdapter.setRows(initialRows)

            if (addons.isEmpty() && continueList.isEmpty()) {
                emptyState.visibility = View.VISIBLE
                homeRecycler.visibility = View.GONE
                homeLoading.visibility = View.GONE
                return@launch
            }

            emptyState.visibility = View.GONE
            homeRecycler.visibility = View.VISIBLE

            val catalogTasks = addons.flatMap { addon ->
                addon.catalogs.take(3).map { cat -> addon to cat }
            }
            if (catalogTasks.isEmpty()) {
                homeLoading.visibility = View.GONE
                return@launch
            }

            homeLoading.visibility = View.VISIBLE
            for ((addon, cat) in catalogTasks) {
                val metas = withContext(Dispatchers.IO) {
                    runCatching { StremflixApp.client.fetchCatalog(addon, cat) }.getOrDefault(emptyList())
                }
                if (metas.isNotEmpty()) {
                    homeAdapter.addOrReplaceRow(HomeRow(title = "${addon.name} • ${cat.name}", items = metas))
                }
            }
            homeLoading.visibility = View.GONE
        }
    }

    private fun loadLibrary() {
        scope.launch {
            val items = withContext(Dispatchers.IO) { StremflixApp.db.getLibrary() }
            libraryEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            libraryRecycler.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            libraryRecycler.adapter = PosterCardAdapter(items) { DetailActivity.launch(this@MainActivity, it) }
        }
    }

    private fun runSearch() {
        val query = etSearch.text.toString().trim()
        if (query.isBlank()) return
        searchAdapter.setRows(emptyList())
        searchStatus.text = "Searching \"$query\"…"
        scope.launch {
            val addons = withContext(Dispatchers.IO) { StremflixApp.db.getAddons() }
            val searchable = addons.flatMap { a -> a.catalogs.filter { it.supportsSearch }.map { a to it } }
            if (searchable.isEmpty()) {
                searchStatus.text = "No installed addon catalogs support search."
                return@launch
            }
            var foundRows = 0
            for ((addon, cat) in searchable) {
                val metas = withContext(Dispatchers.IO) {
                    runCatching { StremflixApp.client.fetchCatalog(addon, cat, query) }.getOrDefault(emptyList())
                }
                if (metas.isNotEmpty()) {
                    foundRows++
                    searchAdapter.addOrReplaceRow(HomeRow("${addon.name} • ${cat.name}", items = metas))
                }
            }
            searchStatus.text = if (foundRows > 0) "Results for \"$query\"" else "No results found."
        }
    }

    private fun handleDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (!uri.scheme.equals("stremio", ignoreCase = true)) return
        val raw = uri.toString()
        if (raw.contains("manifest.json", ignoreCase = true)) {
            val i = Intent(this, AddonsActivity::class.java).putExtra("prefill_url", raw)
            startActivity(i)
        } else if (raw.contains("/detail/", ignoreCase = true)) {
            val parts = uri.pathSegments
            val idx = parts.indexOf("detail")
            if (idx >= 0 && parts.size > idx + 2) {
                val type = parts[idx + 1]
                val id = parts[idx + 2]
                DetailActivity.launch(this, MetaItem(id = id, type = type, name = id))
            } else {
                Toast.makeText(this, "Unsupported stremio:// link", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
