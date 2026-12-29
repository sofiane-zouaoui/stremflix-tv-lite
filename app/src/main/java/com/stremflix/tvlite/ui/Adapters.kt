package com.stremflix.tvlite.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.stremflix.tvlite.R
import com.stremflix.tvlite.StremflixApp
import com.stremflix.tvlite.model.AddonManifest
import com.stremflix.tvlite.model.Episode
import com.stremflix.tvlite.model.MetaItem
import com.stremflix.tvlite.model.StreamItem
import com.stremflix.tvlite.model.WatchProgress

data class HomeRow(
    val title: String,
    val items: List<MetaItem> = emptyList(),
    val progressItems: List<WatchProgress> = emptyList()
) {
    val isContinueWatching: Boolean get() = progressItems.isNotEmpty()
}

class HomeRowAdapter(
    private val onMetaClick: (MetaItem) -> Unit,
    private val onProgressClick: (WatchProgress) -> Unit,
    private val onProgressLongClick: (WatchProgress) -> Unit,
    private val onMetaFocus: ((MetaItem) -> Unit)? = null,
    private val onProgressFocus: ((WatchProgress) -> Unit)? = null
) : RecyclerView.Adapter<HomeRowAdapter.VH>() {

    private val rows = mutableListOf<HomeRow>()
    private val sharedPool = RecyclerView.RecycledViewPool()

    fun setRows(newRows: List<HomeRow>) {
        rows.clear()
        rows.addAll(newRows)
        notifyDataSetChanged()
    }

    fun addOrReplaceRow(row: HomeRow) {
        val idx = rows.indexOfFirst { it.title == row.title }
        if (idx >= 0) {
            rows[idx] = row
            notifyItemChanged(idx)
        } else {
            rows.add(row)
            notifyItemInserted(rows.size - 1)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_home_row, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = rows[position]
        holder.title.text = row.title
        holder.recycler.setRecycledViewPool(sharedPool)
        if (holder.recycler.layoutManager == null) {
            holder.recycler.layoutManager = LinearLayoutManager(holder.itemView.context, RecyclerView.HORIZONTAL, false)
            holder.recycler.itemAnimator = null // Zero wasted animation overhead on 1 GB RAM
            holder.recycler.setItemViewCacheSize(4) // Fewer GPU textures on Mali-G31 MP1
        }
        if (row.isContinueWatching) {
            holder.recycler.adapter = ProgressCardAdapter(row.progressItems, onProgressClick, onProgressLongClick, onProgressFocus)
        } else {
            holder.recycler.adapter = PosterCardAdapter(row.items, onMetaClick, onMetaFocus)
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.row_title)
        val recycler: RecyclerView = v.findViewById(R.id.row_recycler)
    }
}

class PosterCardAdapter(
    private val items: List<MetaItem>,
    private val onClick: (MetaItem) -> Unit,
    private val onFocus: ((MetaItem) -> Unit)? = null
) : RecyclerView.Adapter<PosterCardAdapter.VH>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_poster_card, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.title.text = item.name
        holder.meta.text = listOfNotNull(item.releaseInfo, item.imdbRating?.let { "★ $it" }).joinToString(" • ")
        holder.progress.visibility = View.GONE
        StremflixApp.imageLoader.load(item.poster, holder.poster, 180, 270)
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) onFocus?.invoke(item)
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val poster: ImageView = v.findViewById(R.id.card_poster)
        val title: TextView = v.findViewById(R.id.card_title)
        val meta: TextView = v.findViewById(R.id.card_meta)
        val progress: ProgressBar = v.findViewById(R.id.card_progress)
    }
}

class ProgressCardAdapter(
    private val items: List<WatchProgress>,
    private val onClick: (WatchProgress) -> Unit,
    private val onLongClick: (WatchProgress) -> Unit,
    private val onFocus: ((WatchProgress) -> Unit)? = null
) : RecyclerView.Adapter<PosterCardAdapter.VH>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PosterCardAdapter.VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_poster_card, parent, false)
        return PosterCardAdapter.VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: PosterCardAdapter.VH, position: Int) {
        val wp = items[position]
        holder.title.text = wp.title
        val epLabel = if (wp.season > 0 && wp.episode > 0) "S${wp.season}E${wp.episode} • " else ""
        holder.meta.text = "${epLabel}${wp.progressPercent}%"
        holder.progress.visibility = View.VISIBLE
        holder.progress.progress = wp.progressPercent
        StremflixApp.imageLoader.load(wp.poster, holder.poster, 180, 270)
        holder.itemView.setOnClickListener { onClick(wp) }
        holder.itemView.setOnLongClickListener {
            onLongClick(wp)
            true
        }
        holder.itemView.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) onFocus?.invoke(wp)
        }
    }
}

data class SeasonOption(
    val seasonNumber: Int,
    val label: String,
    val count: Int
)

class SeasonAdapter(
    private val items: List<SeasonOption>,
    private val onClick: (SeasonOption) -> Unit
) : RecyclerView.Adapter<SeasonAdapter.VH>() {

    private var selectedSeason: Int = items.firstOrNull()?.seasonNumber ?: 1

    fun setSelected(seasonNumber: Int) {
        selectedSeason = seasonNumber
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_season, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val s = items[position]
        holder.chip.text = "${s.label} (${s.count})"
        holder.chip.isSelected = s.seasonNumber == selectedSeason
        holder.chip.setOnClickListener { onClick(s) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val chip: TextView = v.findViewById(R.id.season_chip_text)
    }
}

class EpisodeAdapter(
    private val items: List<Episode>,
    private val onClick: (Episode) -> Unit
) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

    private var selectedId: String? = null

    fun setSelected(id: String?) {
        selectedId = id
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ep = items[position]
        holder.code.text = "E${ep.episode}"
        holder.title.text = ep.title
        holder.itemView.isSelected = ep.id == selectedId
        holder.itemView.setOnClickListener { onClick(ep) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val code: TextView = v.findViewById(R.id.ep_code)
        val title: TextView = v.findViewById(R.id.ep_title)
    }
}

class StreamAdapter(
    private val items: List<StreamItem>,
    private val onClick: (StreamItem) -> Unit
) : RecyclerView.Adapter<StreamAdapter.VH>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_stream, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val s = items[position]
        holder.badge.text = s.badge
        holder.badge.setTextColor(
            if (s.isSmoothLikely) Color.parseColor("#6EE7B7") else Color.parseColor("#FCA5A5")
        )
        holder.addon.text = s.addonName
        holder.title.text = s.displayTitle
        holder.itemView.setOnClickListener { onClick(s) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val badge: TextView = v.findViewById(R.id.stream_badge)
        val addon: TextView = v.findViewById(R.id.stream_addon)
        val title: TextView = v.findViewById(R.id.stream_title)
    }
}

class AddonAdapter(
    private val items: MutableList<AddonManifest>,
    private val statuses: Map<String, String>,
    private val onMoveUp: (Int) -> Unit,
    private val onMoveDown: (Int) -> Unit,
    private val onDelete: (AddonManifest) -> Unit
) : RecyclerView.Adapter<AddonAdapter.VH>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_addon, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val a = items[position]
        holder.name.text = "${a.name}  v${a.version}"
        holder.desc.text = a.description.ifBlank { a.manifestUrl }
        val status = statuses[a.manifestUrl] ?: "Installed"
        holder.meta.text = "[$status]  •  Resources: ${a.resources.joinToString(", ")}  •  Catalogs: ${a.catalogs.size}"
        holder.btnUp.isEnabled = position > 0
        holder.btnDown.isEnabled = position < items.size - 1
        holder.btnUp.setOnClickListener { onMoveUp(position) }
        holder.btnDown.setOnClickListener { onMoveDown(position) }
        holder.btnDelete.setOnClickListener { onDelete(a) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.addon_name)
        val desc: TextView = v.findViewById(R.id.addon_desc)
        val meta: TextView = v.findViewById(R.id.addon_meta)
        val btnUp: TextView = v.findViewById(R.id.btn_addon_up)
        val btnDown: TextView = v.findViewById(R.id.btn_addon_down)
        val btnDelete: TextView = v.findViewById(R.id.btn_addon_delete)
    }
}
