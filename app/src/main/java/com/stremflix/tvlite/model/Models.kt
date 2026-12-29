package com.stremflix.tvlite.model

import java.io.Serializable

data class CatalogDef(
    val type: String,
    val id: String,
    val name: String,
    val supportsSearch: Boolean = false,
    val genres: List<String> = emptyList()
) : Serializable

data class AddonManifest(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val manifestUrl: String,
    val baseUrl: String,
    val types: List<String>,
    val resources: List<String>,
    val catalogs: List<CatalogDef>,
    val sortOrder: Int = 0
) : Serializable {
    fun hasResource(name: String): Boolean = resources.any { it.equals(name, ignoreCase = true) }
}

data class MetaItem(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: String? = null,
    val genres: List<String> = emptyList(),
    val runtime: String? = null,
    val addonBaseUrl: String? = null,
    val episodes: List<Episode> = emptyList()
) : Serializable

data class Episode(
    val id: String,
    val title: String,
    val season: Int,
    val episode: Int,
    val released: String? = null,
    val overview: String? = null,
    val thumbnail: String? = null
) : Serializable

data class SubtitleItem(
    val id: String,
    val url: String,
    val lang: String
) : Serializable

data class StreamItem(
    val addonName: String,
    val name: String,
    val title: String,
    val url: String? = null,
    val externalUrl: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String> = emptyList(),
    val bingeGroup: String? = null,
    val subtitles: List<SubtitleItem> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val score: Int = 0,
    val badge: String = "",
    val isSmoothLikely: Boolean = true,
    val isTorrent: Boolean = false
) : Serializable {
    val displayTitle: String
        get() = listOf(name, title).filter { it.isNotBlank() }.joinToString(" — ").ifBlank { url ?: "Stream" }
}

data class WatchProgress(
    val mediaId: String,
    val type: String,
    val title: String,
    val poster: String?,
    val videoId: String,
    val season: Int,
    val episode: Int,
    val streamUrl: String,
    val streamTitle: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val bingeGroup: String? = null
) : Serializable {
    val progressPercent: Int
        get() = if (durationMs > 0) ((positionMs * 100L) / durationMs).toInt().coerceIn(0, 100) else 0
}

data class SyncResult(
    val addonsTotal: Int,
    val addonsAdded: Int,
    val libraryTotal: Int,
    val libraryAdded: Int,
    val watchedCount: Int
)

