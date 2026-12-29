package com.stremflix.tvlite.ui

import android.os.Build
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.data.BufferPreset
import com.stremflix.tvlite.data.CodecPref
import com.stremflix.tvlite.data.DecoderMode
import com.stremflix.tvlite.data.FrameRateMode
import com.stremflix.tvlite.data.TorrentProfile
import com.stremflix.tvlite.player.CodecInspector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.text.DateFormat
import java.util.Date

class SettingsActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var tvHardwareReport: TextView
    private lateinit var rowAccount: TextView
    private lateinit var rowSyncStartup: TextView
    private lateinit var rowFrameRate: TextView
    private lateinit var rowBuffer: TextView
    private lateinit var rowCodecPref: TextView
    private lateinit var rowDecoderMode: TextView
    private lateinit var rowTunneling: TextView
    private lateinit var rowTorrentProfile: TextView
    private lateinit var rowTorrentAutoDelete: TextView
    private lateinit var rowAutoPlayNext: TextView
    private lateinit var rowSubtitleSize: TextView
    private lateinit var rowPreferredLang: TextView
    private lateinit var rowSkip: TextView
    private lateinit var rowStats: TextView
    private lateinit var rowCache: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        findViewById<TextView>(R.id.btn_settings_back).setOnClickListener { finish() }
        tvHardwareReport = findViewById(R.id.tv_hw_report)
        rowAccount = findViewById(R.id.setting_stremio_account)
        rowSyncStartup = findViewById(R.id.setting_sync_startup)
        rowFrameRate = findViewById(R.id.setting_frame_rate)
        rowBuffer = findViewById(R.id.setting_buffer)
        rowCodecPref = findViewById(R.id.setting_codec_pref)
        rowDecoderMode = findViewById(R.id.setting_decoder_mode)
        rowTunneling = findViewById(R.id.setting_tunneling)
        rowTorrentProfile = findViewById(R.id.setting_torrent_profile)
        rowTorrentAutoDelete = findViewById(R.id.setting_torrent_autodelete)
        rowAutoPlayNext = findViewById(R.id.setting_autoplay_next)
        rowSubtitleSize = findViewById(R.id.setting_subtitle_size)
        rowPreferredLang = findViewById(R.id.setting_preferred_lang)
        rowSkip = findViewById(R.id.setting_skip)
        rowStats = findViewById(R.id.setting_stats_default)
        rowCache = findViewById(R.id.setting_clear_cache)

        setupClicks()
        refresh()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun setupClicks() {
        val prefs = StremflixApp.prefs

        rowAccount.setOnClickListener {
            StremioAccountDialogs.showAccountMenu(this, scope) { refresh() }
        }

        rowSyncStartup.setOnClickListener {
            prefs.syncOnStartup = !prefs.syncOnStartup
            refresh()
        }

        rowFrameRate.setOnClickListener {
            val values = FrameRateMode.values()
            AlertDialog.Builder(this)
                .setTitle("Auto Frame-Rate Matching")
                .setSingleChoiceItems(
                    values.map { it.label }.toTypedArray(),
                    values.indexOf(prefs.frameRateMode)
                ) { d, idx ->
                    prefs.frameRateMode = values[idx]
                    refresh()
                    d.dismiss()
                }
                .show()
        }

        rowBuffer.setOnClickListener {
            val values = BufferPreset.values()
            AlertDialog.Builder(this)
                .setTitle("RAM Buffer Cap (1 GB RAM Safety)")
                .setSingleChoiceItems(
                    values.map { it.label }.toTypedArray(),
                    values.indexOf(prefs.bufferPreset)
                ) { d, idx ->
                    prefs.bufferPreset = values[idx]
                    refresh()
                    d.dismiss()
                }
                .show()
        }

        rowCodecPref.setOnClickListener {
            val values = CodecPref.values()
            AlertDialog.Builder(this)
                .setTitle("Preferred Stream Codec")
                .setSingleChoiceItems(
                    values.map { it.label }.toTypedArray(),
                    values.indexOf(prefs.codecPref)
                ) { d, idx ->
                    prefs.codecPref = values[idx]
                    refresh()
                    d.dismiss()
                }
                .show()
        }

        rowDecoderMode.setOnClickListener {
            val values = DecoderMode.values()
            AlertDialog.Builder(this)
                .setTitle("Video Decoder Mode")
                .setSingleChoiceItems(
                    values.map { it.label }.toTypedArray(),
                    values.indexOf(prefs.decoderMode)
                ) { d, idx ->
                    prefs.decoderMode = values[idx]
                    refresh()
                    d.dismiss()
                }
                .show()
        }

        rowTunneling.setOnClickListener {
            prefs.tunnelingEnabled = !prefs.tunnelingEnabled
            refresh()
        }

        rowTorrentProfile.setOnClickListener {
            val values = TorrentProfile.values()
            AlertDialog.Builder(this)
                .setTitle("Built-In P2P Peer Limit")
                .setSingleChoiceItems(
                    values.map { it.label }.toTypedArray(),
                    values.indexOf(prefs.torrentProfile)
                ) { d, idx ->
                    prefs.torrentProfile = values[idx]
                    refresh()
                    d.dismiss()
                }
                .show()
        }

        rowTorrentAutoDelete.setOnClickListener {
            prefs.torrentAutoDelete = !prefs.torrentAutoDelete
            refresh()
        }

        rowAutoPlayNext.setOnClickListener {
            prefs.autoPlayNext = !prefs.autoPlayNext
            refresh()
        }

        rowSubtitleSize.setOnClickListener {
            val sizes = floatArrayOf(18f, 22f, 26f, 30f)
            val labels = arrayOf("Small (18sp)", "Medium (22sp)", "Large (26sp)", "XL (30sp)")
            val cur = sizes.indexOfFirst { kotlin.math.abs(it - prefs.subtitleSizeSp) < 1f }.coerceAtLeast(1)
            AlertDialog.Builder(this)
                .setTitle("Subtitle Text Size")
                .setSingleChoiceItems(labels, cur) { d, idx ->
                    prefs.subtitleSizeSp = sizes[idx]
                    refresh()
                    d.dismiss()
                }
                .show()
        }

        rowPreferredLang.setOnClickListener {
            val codes = arrayOf("", "en", "fr", "ar", "es")
            val labels = arrayOf("Auto (Stream Default)", "English (en)", "French (fr)", "Arabic (ar)", "Spanish (es)")
            val cur = codes.indexOf(prefs.preferredLang).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("Preferred Audio / Subtitle Language")
                .setSingleChoiceItems(labels, cur) { d, idx ->
                    prefs.preferredLang = codes[idx]
                    refresh()
                    d.dismiss()
                }
                .show()
        }

        rowSkip.setOnClickListener {
            val steps = intArrayOf(10, 15, 30)
            val idx = steps.indexOf(prefs.skipSeconds).coerceAtLeast(0)
            prefs.skipSeconds = steps[(idx + 1) % steps.size]
            refresh()
        }

        rowStats.setOnClickListener {
            prefs.showStatsByDefault = !prefs.showStatsByDefault
            refresh()
        }

        rowCache.setOnClickListener {
            StremflixApp.imageLoader.clearAll()
            Toast.makeText(this, "Poster cache cleared", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    private fun refresh() {
        val prefs = StremflixApp.prefs
        val report = CodecInspector.getReport()
        val info = buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}  •  Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Player: AndroidX Media3 ExoPlayer 1.5.1 (proven smooth on A55)")
            appendLine("GPU Profile: Mali-G31 MP1 Tuned (Opaque Overlay • 0 Overdraw • No Shadows • 8 MB RGB_565)")
            appendLine("P2P Engine: Built-in libtorrent4j (${prefs.torrentProfile.maxPeers} peers max • Upload cap ${prefs.torrentProfile.uploadLimitBps / 1024} KB/s)")
            appendLine("Memory: ${UiHelpers.ramSummary(this@SettingsActivity)}")
            report.summaryLines().forEach { appendLine(it) }
        }
        tvHardwareReport.text = info.trim()

        rowAccount.text = if (prefs.stremioAuthKey.isBlank()) {
            "Stremio Account:  Not signed in  (Click to sign in & import all plugins)"
        } else {
            val last = if (prefs.lastSyncAt > 0L) {
                " • Last: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(prefs.lastSyncAt))}"
            } else ""
            "Stremio Account:  ${prefs.stremioEmail.ifBlank { "Connected" }}$last  (Click to sync / sign out)"
        }
        rowSyncStartup.text = "Auto-Sync Plugins on Startup:  ${if (prefs.syncOnStartup) "ON" else "OFF"}"
        rowFrameRate.text = "Frame-Rate Matching:  ${prefs.frameRateMode.label}"
        rowBuffer.text = "Buffer RAM Cap:  ${prefs.bufferPreset.label}"
        rowCodecPref.text = "Preferred Codec Sorting:  ${prefs.codecPref.label}"
        rowDecoderMode.text = "Decoder Mode:  ${prefs.decoderMode.label}"
        rowTunneling.text = "Hardware Tunneling (Experimental):  ${if (prefs.tunnelingEnabled) "ON" else "OFF"}"
        rowTorrentProfile.text = "P2P Torrent Profile:  ${prefs.torrentProfile.label}"
        rowTorrentAutoDelete.text = "Auto-Delete Torrent Cache on Exit:  ${if (prefs.torrentAutoDelete) "ON (Protects eMMC)" else "OFF"}"
        rowAutoPlayNext.text = "Auto-Play Next Episode (bingeGroup):  ${if (prefs.autoPlayNext) "ON" else "OFF"}"
        rowSubtitleSize.text = "Subtitle Text Size:  ${prefs.subtitleSizeSp.toInt()}sp"
        rowPreferredLang.text = "Preferred Audio / Subtitle Language:  ${prefs.preferredLang.ifBlank { "Auto" }}"
        rowSkip.text = "D-Pad Seek Step:  ${prefs.skipSeconds} seconds"
        rowStats.text = "Show Live Codec/RAM HUD by Default:  ${if (prefs.showStatsByDefault) "ON" else "OFF"}"
        rowCache.text = "Clear Poster Cache  (${StremflixApp.imageLoader.cacheSizeKb()} KB used)"
    }
}
