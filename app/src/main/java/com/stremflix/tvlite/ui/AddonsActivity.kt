package com.stremflix.tvlite.ui

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.model.AddonManifest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AddonsActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var etUrl: EditText
    private lateinit var btnInstall: TextView
    private lateinit var btnBack: TextView
    private lateinit var btnSync: TextView
    private lateinit var progress: ProgressBar
    private lateinit var tvEmpty: TextView
    private lateinit var recycler: RecyclerView

    private val addons = mutableListOf<AddonManifest>()
    private val statuses = mutableMapOf<String, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_addons)

        etUrl = findViewById(R.id.et_addon_url)
        btnInstall = findViewById(R.id.btn_addon_install)
        btnBack = findViewById(R.id.btn_addons_back)
        btnSync = findViewById(R.id.btn_addons_sync)
        progress = findViewById(R.id.addons_progress)
        tvEmpty = findViewById(R.id.addons_empty)
        recycler = findViewById(R.id.addons_recycler)

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.itemAnimator = null
        recycler.setHasFixedSize(true)

        btnBack.setOnClickListener { finish() }
        btnInstall.setOnClickListener { installFromInput() }
        btnSync.setOnClickListener {
            StremioAccountDialogs.showAccountMenu(this, scope) {
                updateSyncButtonLabel()
                loadAddons()
            }
        }
        updateSyncButtonLabel()

        intent.getStringExtra("prefill_url")?.let { etUrl.setText(it) }
        loadAddons()
    }

    private fun updateSyncButtonLabel() {
        btnSync.text = if (StremflixApp.prefs.stremioAuthKey.isBlank()) {
            "Sync Stremio Account"
        } else {
            "Sync Plugins Now"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun loadAddons() {
        scope.launch {
            val list = withContext(Dispatchers.IO) { StremflixApp.db.getAddons() }
            addons.clear()
            addons.addAll(list)
            renderList()

            // Non-blocking reachability & latency check
            for (addon in list) {
                val label = withContext(Dispatchers.IO) {
                    runCatching { "${StremflixApp.client.pingAddon(addon)} ms" }
                        .getOrElse { "Unreachable" }
                }
                statuses[addon.manifestUrl] = label
                renderList()
            }
        }
    }

    private fun renderList() {
        tvEmpty.visibility = if (addons.isEmpty()) View.VISIBLE else View.GONE
        recycler.visibility = if (addons.isEmpty()) View.GONE else View.VISIBLE
        recycler.adapter = AddonAdapter(
            items = addons,
            statuses = statuses,
            onMoveUp = { idx ->
                if (idx > 0) {
                    val tmp = addons[idx - 1]
                    addons[idx - 1] = addons[idx]
                    addons[idx] = tmp
                    StremflixApp.db.reorderAddons(addons.map { it.manifestUrl })
                    renderList()
                }
            },
            onMoveDown = { idx ->
                if (idx < addons.size - 1) {
                    val tmp = addons[idx + 1]
                    addons[idx + 1] = addons[idx]
                    addons[idx] = tmp
                    StremflixApp.db.reorderAddons(addons.map { it.manifestUrl })
                    renderList()
                }
            },
            onDelete = { addon ->
                AlertDialog.Builder(this)
                    .setTitle("Remove Addon?")
                    .setMessage(addon.name)
                    .setPositiveButton("Remove") { _, _ ->
                        StremflixApp.db.deleteAddon(addon.manifestUrl)
                        loadAddons()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )
    }

    private fun installFromInput() {
        val raw = etUrl.text.toString().trim()
        if (raw.isBlank()) {
            Toast.makeText(this, "Enter an addon manifest.json or stremio:// URL", Toast.LENGTH_SHORT).show()
            return
        }
        progress.visibility = View.VISIBLE
        btnInstall.isEnabled = false
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val manifest = StremflixApp.client.fetchManifest(raw)
                    StremflixApp.db.upsertAddon(manifest)
                    manifest
                }
            }
            progress.visibility = View.GONE
            btnInstall.isEnabled = true
            result.onSuccess { m ->
                etUrl.setText("")
                Toast.makeText(this@AddonsActivity, "Installed ${m.name}", Toast.LENGTH_SHORT).show()
                loadAddons()
            }.onFailure { err ->
                Toast.makeText(this@AddonsActivity, "Install failed: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
