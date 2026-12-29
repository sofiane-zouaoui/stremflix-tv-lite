package com.stremflix.tvlite.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.model.WatchProgress
import com.stremflix.tvlite.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class LocalVideo(val path: String, val name: String, val size: Long) {
    // Name + size stays the same when a USB drive is re-mounted under another path
    val mediaId: String get() = "local:$name:$size"
}

/** Lists every video on internal storage, SD cards and USB drives, with resume. */
class LocalVideosActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var scanJob: Job? = null
    private var askedAllFiles = false
    private var awaitingAllFiles = false

    private lateinit var status: TextView
    private val adapter = VideoAdapter { play(it) }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scan()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_local_videos)
        status = findViewById(R.id.local_status)
        val list = findViewById<RecyclerView>(R.id.local_recycler)
        list.layoutManager = LinearLayoutManager(this)
        list.itemAnimator = null
        list.adapter = adapter

        val btnScan = findViewById<TextView>(R.id.btn_scan)
        btnScan.setOnClickListener {
            askedAllFiles = false
            if (requestAccess()) scan()
        }
        btnScan.requestFocus()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        if (requestAccess()) scan()
    }

    override fun onResume() {
        super.onResume()
        // The player saves its position just after this screen resumes
        scope.launch {
            delay(800)
            adapter.refresh()
        }
    }

    override fun onRestart() {
        super.onRestart()
        // Returning from the "All files access" screen (not from the player)
        if (awaitingAllFiles) {
            awaitingAllFiles = false
            if (requestAccess()) scan()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(usbReceiver)
        scope.cancel()
    }

    /** Returns true when scanning can start now. */
    private fun requestAccess(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) return true
            if (!askedAllFiles) {
                askedAllFiles = true
                val opened = runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }.isSuccess
                if (opened) {
                    awaitingAllFiles = true
                    return false
                }
            }
        }
        // Fallback for older Android and TV boxes without the "All files access" screen
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) return true
        ActivityCompat.requestPermissions(this, arrayOf(permission), 1)
        return false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            scan()
        } else {
            status.text = "Storage permission denied. Allow it, then press Scan."
        }
    }

    private fun scan() {
        scanJob?.cancel()
        status.text = "Scanning…"
        scanJob = scope.launch {
            val videos = withContext(Dispatchers.IO) { findVideos() }
            adapter.submit(videos)
            status.text = if (videos.isEmpty()) "No videos found. Plug in a USB drive or press Scan." else "${videos.size} videos"
        }
    }

    private fun findVideos(): List<LocalVideo> {
        val found = LinkedHashMap<String, LocalVideo>()

        fun add(file: File) {
            val video = LocalVideo(file.absolutePath, file.name, file.length())
            if (video.size > MIN_SIZE) found.getOrPut(video.mediaId) { video }
        }

        // 1. Android media index
        runCatching {
            @Suppress("DEPRECATION")
            val column = MediaStore.Video.Media.DATA
            contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(column), null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val file = File(c.getString(0) ?: continue)
                    if (file.canRead()) add(file)
                }
            }
        }

        // 2. Walk every storage root, since many TV boxes do not index USB drives
        val roots = mutableSetOf<File>()
        @Suppress("DEPRECATION")
        roots.add(Environment.getExternalStorageDirectory())
        getExternalFilesDirs(null).filterNotNull().forEach {
            roots.add(File(it.absolutePath.substringBefore("/Android/")))
        }
        File("/storage").listFiles()
            ?.filter { it.name != "emulated" && it.name != "self" }
            ?.let { roots.addAll(it) }

        for (root in roots) {
            root.walkTopDown()
                .maxDepth(12)
                .onEnter { !it.name.startsWith(".") && !(it.name == "Android" && it.parentFile == root) }
                .filter { it.extension.lowercase() in EXTENSIONS && it.isFile }
                .forEach { add(it) }
        }
        return found.values.sortedBy { it.name.lowercase() }
    }

    private fun play(video: LocalVideo) {
        val saved = StremflixApp.db.getProgress(video.mediaId)
        // A finished video starts again from the beginning
        val startMs = saved?.takeIf { it.progressPercent < 95 }?.positionMs ?: 0L
        PlayerActivity.launch(
            context = this,
            url = video.path,
            title = video.name,
            subtitle = "Local file",
            mediaId = video.mediaId,
            type = "local",
            startMs = startMs
        )
    }

    private class VideoAdapter(private val onClick: (LocalVideo) -> Unit) :
        RecyclerView.Adapter<VideoAdapter.VH>() {

        private var items: List<LocalVideo> = emptyList()

        fun submit(videos: List<LocalVideo>) {
            items = videos
            notifyDataSetChanged()
        }

        fun refresh() {
            // Payload update keeps the remote's focus on the current row
            notifyItemRangeChanged(0, items.size, Unit)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(
            LayoutInflater.from(parent.context).inflate(R.layout.item_local_video, parent, false)
        )

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val video = items[position]
            val saved: WatchProgress? = StremflixApp.db.getProgress(video.mediaId)
            holder.name.text = video.name
            val resume = when {
                saved == null -> ""
                saved.progressPercent >= 95 -> "  •  Watched"
                else -> "  •  Resume at ${UiHelpers.formatDuration(saved.positionMs)}"
            }
            holder.info.text = "${video.size / (1024 * 1024)} MB$resume\n${video.path}"
            holder.itemView.setOnClickListener { onClick(video) }
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val name: TextView = v.findViewById(R.id.local_name)
            val info: TextView = v.findViewById(R.id.local_info)
        }
    }

    private companion object {
        const val MIN_SIZE = 1024L * 1024L
        val EXTENSIONS = setOf("mp4", "mkv", "avi", "mov", "m4v", "webm", "ts", "m2ts", "mpg", "mpeg", "flv", "3gp")
    }
}
