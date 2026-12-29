package com.stremflix.tvlite.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.stremflix.tvlite.model.AddonManifest
import com.stremflix.tvlite.model.CatalogDef
import com.stremflix.tvlite.model.MetaItem
import com.stremflix.tvlite.model.WatchProgress
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tiny zero-dependency SQLiteOpenHelper (no Room overhead) storing:
 * - installed Stremio addons & order
 * - watch progress / Continue Watching
 * - saved library items
 */
class AppDatabase(context: Context) :
    SQLiteOpenHelper(context, "stremflix_tv_lite.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE addons (
                manifest_url TEXT PRIMARY KEY,
                id TEXT NOT NULL,
                name TEXT NOT NULL,
                version TEXT NOT NULL,
                description TEXT NOT NULL,
                base_url TEXT NOT NULL,
                types_json TEXT NOT NULL,
                resources_json TEXT NOT NULL,
                catalogs_json TEXT NOT NULL,
                sort_order INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE watch_progress (
                media_id TEXT PRIMARY KEY,
                type TEXT NOT NULL,
                title TEXT NOT NULL,
                poster TEXT,
                video_id TEXT NOT NULL,
                season INTEGER NOT NULL DEFAULT 0,
                episode INTEGER NOT NULL DEFAULT 0,
                stream_url TEXT NOT NULL,
                stream_title TEXT NOT NULL,
                position_ms INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                binge_group TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE library (
                media_id TEXT PRIMARY KEY,
                type TEXT NOT NULL,
                name TEXT NOT NULL,
                poster TEXT,
                release_info TEXT,
                imdb_rating TEXT,
                addon_base_url TEXT,
                saved_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Fresh schema v1
    }

    // --- Addons ---

    fun getAddons(): List<AddonManifest> {
        val out = mutableListOf<AddonManifest>()
        readableDatabase.rawQuery(
            "SELECT * FROM addons ORDER BY sort_order ASC, name ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val types = jsonToStringList(c.getString(c.getColumnIndexOrThrow("types_json")))
                val resources = jsonToStringList(c.getString(c.getColumnIndexOrThrow("resources_json")))
                val catalogs = jsonToCatalogs(c.getString(c.getColumnIndexOrThrow("catalogs_json")))
                out.add(
                    AddonManifest(
                        id = c.getString(c.getColumnIndexOrThrow("id")),
                        name = c.getString(c.getColumnIndexOrThrow("name")),
                        version = c.getString(c.getColumnIndexOrThrow("version")),
                        description = c.getString(c.getColumnIndexOrThrow("description")),
                        manifestUrl = c.getString(c.getColumnIndexOrThrow("manifest_url")),
                        baseUrl = c.getString(c.getColumnIndexOrThrow("base_url")),
                        types = types,
                        resources = resources,
                        catalogs = catalogs,
                        sortOrder = c.getInt(c.getColumnIndexOrThrow("sort_order"))
                    )
                )
            }
        }
        return out
    }

    fun upsertAddon(manifest: AddonManifest, preserveOrder: Boolean = true) {
        val db = writableDatabase
        val existingOrder = if (preserveOrder) {
            db.rawQuery(
                "SELECT sort_order FROM addons WHERE manifest_url = ?",
                arrayOf(manifest.manifestUrl)
            ).use { if (it.moveToFirst()) it.getInt(0) else null }
        } else null

        val order = existingOrder ?: if (!preserveOrder && manifest.sortOrder >= 0) {
            manifest.sortOrder
        } else {
            db.rawQuery(
                "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM addons",
                null
            ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }

        val cv = ContentValues().apply {
            put("manifest_url", manifest.manifestUrl)
            put("id", manifest.id)
            put("name", manifest.name)
            put("version", manifest.version)
            put("description", manifest.description)
            put("base_url", manifest.baseUrl)
            put("types_json", JSONArray(manifest.types).toString())
            put("resources_json", JSONArray(manifest.resources).toString())
            put("catalogs_json", catalogsToJson(manifest.catalogs))
            put("sort_order", order)
        }
        db.insertWithOnConflict("addons", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteAddon(manifestUrl: String) {
        writableDatabase.delete("addons", "manifest_url = ?", arrayOf(manifestUrl))
    }

    fun reorderAddons(orderedUrls: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            orderedUrls.forEachIndexed { idx, url ->
                val cv = ContentValues().apply { put("sort_order", idx) }
                db.update("addons", cv, "manifest_url = ?", arrayOf(url))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // --- Watch Progress ---

    fun upsertProgress(wp: WatchProgress) {
        val cv = ContentValues().apply {
            put("media_id", wp.mediaId)
            put("type", wp.type)
            put("title", wp.title)
            put("poster", wp.poster)
            put("video_id", wp.videoId)
            put("season", wp.season)
            put("episode", wp.episode)
            put("stream_url", wp.streamUrl)
            put("stream_title", wp.streamTitle)
            put("position_ms", wp.positionMs)
            put("duration_ms", wp.durationMs)
            put("updated_at", wp.updatedAt)
            put("binge_group", wp.bingeGroup)
        }
        writableDatabase.insertWithOnConflict("watch_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getContinueWatching(limit: Int = 20): List<WatchProgress> {
        val out = mutableListOf<WatchProgress>()
        readableDatabase.rawQuery(
            "SELECT * FROM watch_progress WHERE type != 'local' ORDER BY updated_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readProgress(c))
            }
        }
        return out
    }

    fun getProgress(mediaId: String): WatchProgress? {
        return readableDatabase.rawQuery(
            "SELECT * FROM watch_progress WHERE media_id = ?",
            arrayOf(mediaId)
        ).use { c -> if (c.moveToFirst()) readProgress(c) else null }
    }

    fun deleteProgress(mediaId: String) {
        writableDatabase.delete("watch_progress", "media_id = ?", arrayOf(mediaId))
    }

    private fun readProgress(c: android.database.Cursor) = WatchProgress(
        mediaId = c.getString(c.getColumnIndexOrThrow("media_id")),
        type = c.getString(c.getColumnIndexOrThrow("type")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        poster = c.getString(c.getColumnIndexOrThrow("poster")),
        videoId = c.getString(c.getColumnIndexOrThrow("video_id")),
        season = c.getInt(c.getColumnIndexOrThrow("season")),
        episode = c.getInt(c.getColumnIndexOrThrow("episode")),
        streamUrl = c.getString(c.getColumnIndexOrThrow("stream_url")),
        streamTitle = c.getString(c.getColumnIndexOrThrow("stream_title")),
        positionMs = c.getLong(c.getColumnIndexOrThrow("position_ms")),
        durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms")),
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
        bingeGroup = c.getString(c.getColumnIndexOrThrow("binge_group"))
    )

    // --- Library ---

    fun isInLibrary(mediaId: String): Boolean {
        return readableDatabase.rawQuery(
            "SELECT 1 FROM library WHERE media_id = ?",
            arrayOf(mediaId)
        ).use { it.moveToFirst() }
    }

    fun toggleLibrary(item: MetaItem): Boolean {
        return if (isInLibrary(item.id)) {
            writableDatabase.delete("library", "media_id = ?", arrayOf(item.id))
            false
        } else {
            val cv = ContentValues().apply {
                put("media_id", item.id)
                put("type", item.type)
                put("name", item.name)
                put("poster", item.poster)
                put("release_info", item.releaseInfo)
                put("imdb_rating", item.imdbRating)
                put("addon_base_url", item.addonBaseUrl)
                put("saved_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("library", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
    }

    fun upsertLibraryItem(item: MetaItem) {
        val cv = ContentValues().apply {
            put("media_id", item.id)
            put("type", item.type)
            put("name", item.name)
            put("poster", item.poster)
            put("release_info", item.releaseInfo)
            put("imdb_rating", item.imdbRating)
            put("addon_base_url", item.addonBaseUrl)
            put("saved_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("library", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getLibrary(): List<MetaItem> {
        val out = mutableListOf<MetaItem>()
        readableDatabase.rawQuery("SELECT * FROM library ORDER BY saved_at DESC", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MetaItem(
                        id = c.getString(c.getColumnIndexOrThrow("media_id")),
                        type = c.getString(c.getColumnIndexOrThrow("type")),
                        name = c.getString(c.getColumnIndexOrThrow("name")),
                        poster = c.getString(c.getColumnIndexOrThrow("poster")),
                        releaseInfo = c.getString(c.getColumnIndexOrThrow("release_info")),
                        imdbRating = c.getString(c.getColumnIndexOrThrow("imdb_rating")),
                        addonBaseUrl = c.getString(c.getColumnIndexOrThrow("addon_base_url"))
                    )
                )
            }
        }
        return out
    }

    // --- JSON helpers ---

    private fun jsonToStringList(json: String): List<String> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
    }

    private fun catalogsToJson(list: List<CatalogDef>): String {
        val arr = JSONArray()
        for (cat in list) {
            arr.put(
                JSONObject()
                    .put("type", cat.type)
                    .put("id", cat.id)
                    .put("name", cat.name)
                    .put("search", cat.supportsSearch)
                    .put("genres", JSONArray(cat.genres))
            )
        }
        return arr.toString()
    }

    private fun jsonToCatalogs(json: String): List<CatalogDef> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<CatalogDef>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val genresArr = o.optJSONArray("genres")
            val genres = if (genresArr != null) {
                (0 until genresArr.length()).mapNotNull { g ->
                    genresArr.optString(g).takeIf { it.isNotBlank() }
                }
            } else emptyList()
            out.add(
                CatalogDef(
                    type = o.optString("type"),
                    id = o.optString("id"),
                    name = o.optString("name"),
                    supportsSearch = o.optBoolean("search", false),
                    genres = genres
                )
            )
        }
        return out
    }
}
