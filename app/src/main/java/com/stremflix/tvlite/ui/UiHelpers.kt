package com.stremflix.tvlite.ui

import android.app.ActivityManager
import android.content.Context
import android.view.LayoutInflater
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import com.stremflix.tvlite.R
import com.stremflix.tvlite.player.PlayerActivity
import java.util.Locale

object UiHelpers {

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    fun ramSummary(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return ""
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val freeMb = mi.availMem / (1024L * 1024L)
        val totalMb = mi.totalMem / (1024L * 1024L)
        return "RAM ${freeMb}/${totalMb} MB free"
    }

    fun showPlayUrlDialog(context: Context) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_play_url, null)
        val etUrl = view.findViewById<EditText>(R.id.et_stream_url)
        val etTitle = view.findViewById<EditText>(R.id.et_stream_title)

        AlertDialog.Builder(context)
            .setTitle("Play Stream URL / Local File")
            .setView(view)
            .setPositiveButton("Play") { _, _ ->
                val url = etUrl.text.toString().trim()
                if (url.isNotBlank()) {
                    val title = etTitle.text.toString().trim().ifBlank { url.substringAfterLast('/').ifBlank { "Stream" } }
                    PlayerActivity.launch(
                        context = context,
                        url = url,
                        title = title,
                        subtitle = "Direct URL"
                    )
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
