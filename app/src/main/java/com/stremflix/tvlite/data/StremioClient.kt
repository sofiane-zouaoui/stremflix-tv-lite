package com.stremflix.tvlite.data

import com.stremflix.tvlite.model.AddonManifest
import com.stremflix.tvlite.model.CatalogDef
import com.stremflix.tvlite.model.Episode
import com.stremflix.tvlite.model.MetaItem
import com.stremflix.tvlite.model.StreamItem
import com.stremflix.tvlite.model.SubtitleItem
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Clean, lightweight Stremio Addon Protocol v3 JSON client.
 * Zero heavy serialization frameworks — uses built-in org.json.
 */
class StremioClient(private val userAgentProvider: () -> String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun normalizeManifestUrl(raw: String): String {
        var u = raw.trim()
        if (u.startsWith("stremio://", ignoreCase = true)) {
            val rest = u.substring("stremio://".length)
            u = if (rest.startsWith("127.0.0.1") || rest.startsWith("localhost")) {
                "http://$rest"
            } else {
                "https://$rest"
            }
        }
        if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
            u = "https://$u"
        }
        if (!u.endsWith("manifest.json", ignoreCase = true)) {
            u = u.trimEnd('/') + "/manifest.json"
        }
        return u
    }

    private fun fetchJson(url: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgentProvider())
            .header("Accept", "application/json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} from addon")
            }
            val body = resp.body?.string() ?: throw IllegalStateException("Empty addon response")
            return JSONObject(body)
        }
    }

    fun fetchManifest(rawUrl: String): AddonManifest {
        val manifestUrl = normalizeManifestUrl(rawUrl)
        val o = fetchJson(manifestUrl)
        return parseManifestObject(o, manifestUrl)
    }

    fun parseManifestObject(o: JSONObject, manifestUrl: String, sortOrder: Int = 0): AddonManifest {
        val baseUrl = manifestUrl.substringBeforeLast("/manifest.json").trimEnd('/')

        val types = mutableListOf<String>()
        o.optJSONArray("types")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(types::add)
        }

        val resources = mutableListOf<String>()
        o.optJSONArray("resources")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is String -> resources.add(item)
                    is JSONObject -> item.optString("name").takeIf { it.isNotBlank() }?.let(resources::add)
                }
            }
        }

        val catalogs = mutableListOf<CatalogDef>()
        o.optJSONArray("catalogs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val cType = c.optString("type")
                val cId = c.optString("id")
                val cName = c.optString("name").ifBlank { "$cType - $cId" }
                var supportsSearch = false
                val genres = mutableListOf<String>()
                c.optJSONArray("extra")?.let { extras ->
                    for (j in 0 until extras.length()) {
                        val ex = extras.optJSONObject(j) ?: continue
                        when (ex.optString("name")) {
                            "search" -> supportsSearch = true
                            "genre" -> ex.optJSONArray("options")?.let { opts ->
                                for (k in 0 until opts.length()) {
                                    opts.optString(k).takeIf { it.isNotBlank() }?.let(genres::add)
                                }
                            }
                        }
                    }
                }
                if (genres.isEmpty()) {
                    c.optJSONArray("genres")?.let { gArr ->
                        for (k in 0 until gArr.length()) {
                            gArr.optString(k).takeIf { it.isNotBlank() }?.let(genres::add)
                        }
                    }
                }
                if (cType.isNotBlank() && cId.isNotBlank()) {
                    catalogs.add(CatalogDef(cType, cId, cName, supportsSearch, genres))
                }
            }
        }

        return AddonManifest(
            id = o.optString("id").ifBlank { baseUrl },
            name = o.optString("name").ifBlank { baseUrl },
            version = o.optString("version").ifBlank { "1.0.0" },
            description = o.optString("description"),
            manifestUrl = manifestUrl,
            baseUrl = baseUrl,
            types = types,
            resources = resources,
            catalogs = catalogs,
            sortOrder = sortOrder
        )
    }

    fun pingAddon(addon: AddonManifest): Long {
        val t0 = System.currentTimeMillis()
        fetchJson(addon.manifestUrl)
        return System.currentTimeMillis() - t0
    }

    fun fetchCatalog(
        addon: AddonManifest,
        catalog: CatalogDef,
        searchQuery: String? = null,
        genre: String? = null,
        skip: Int = 0
    ): List<MetaItem> {
        val encodedType = encodePath(catalog.type)
        val encodedId = encodePath(catalog.id)
        val extras = mutableListOf<String>()
        if (!searchQuery.isNullOrBlank()) extras.add("search=${encodePath(searchQuery)}")
        if (!genre.isNullOrBlank() && !genre.equals("All", true)) extras.add("genre=${encodePath(genre)}")
        if (skip > 0) extras.add("skip=$skip")

        val url = if (extras.isNotEmpty()) {
            "${addon.baseUrl}/catalog/$encodedType/$encodedId/${extras.joinToString("&")}.json"
        } else {
            "${addon.baseUrl}/catalog/$encodedType/$encodedId.json"
        }
        val arr = fetchJson(url).optJSONArray("metas") ?: return emptyList()
        val out = mutableListOf<MetaItem>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val id = m.optString("id")
            val name = m.optString("name")
            if (id.isBlank() || name.isBlank()) continue
            out.add(
                MetaItem(
                    id = id,
                    type = m.optString("type").ifBlank { catalog.type },
                    name = name,
                    poster = m.optString("poster").takeIf { it.isNotBlank() },
                    background = m.optString("background").takeIf { it.isNotBlank() },
                    description = m.optString("description").takeIf { it.isNotBlank() },
                    releaseInfo = m.optString("releaseInfo").takeIf { it.isNotBlank() },
                    imdbRating = m.optString("imdbRating").takeIf { it.isNotBlank() },
                    addonBaseUrl = addon.baseUrl
                )
            )
        }
        return out
    }

    fun fetchMeta(addons: List<AddonManifest>, type: String, id: String): MetaItem? {
        val metaAddons = addons.filter {
            it.hasResource("meta") && (it.types.isEmpty() || it.types.any { t -> t.equals(type, true) })
        }
        val encType = encodePath(type)
        val encId = encodePath(id)

        for (addon in metaAddons) {
            val meta = runCatching {
                val o = fetchJson("${addon.baseUrl}/meta/$encType/$encId.json").optJSONObject("meta")
                    ?: return@runCatching null
                parseMeta(o, addon.baseUrl, type)
            }.getOrNull()
            if (meta != null) return meta
        }
        return null
    }

    fun fetchStreams(addons: List<AddonManifest>, type: String, videoId: String): List<StreamItem> {
        val streamAddons = addons.filter {
            it.hasResource("stream") && (it.types.isEmpty() || it.types.any { t -> t.equals(type, true) })
        }
        val encType = encodePath(type)
        val encId = encodePath(videoId)
        val results = mutableListOf<StreamItem>()

        for (addon in streamAddons) {
            val list = runCatching {
                val arr = fetchJson("${addon.baseUrl}/stream/$encType/$encId.json").optJSONArray("streams")
                    ?: return@runCatching emptyList()
                parseStreams(arr, addon.name)
            }.getOrDefault(emptyList())
            results.addAll(list)
        }
        return results
    }

    fun fetchSubtitles(addons: List<AddonManifest>, type: String, videoId: String): List<SubtitleItem> {
        val subAddons = addons.filter { it.hasResource("subtitles") }
        val encType = encodePath(type)
        val encId = encodePath(videoId)
        val out = mutableListOf<SubtitleItem>()
        for (addon in subAddons) {
            val subs = runCatching {
                val arr = fetchJson("${addon.baseUrl}/subtitles/$encType/$encId.json").optJSONArray("subtitles")
                    ?: return@runCatching emptyList()
                parseSubtitles(arr)
            }.getOrDefault(emptyList())
            out.addAll(subs)
        }
        return out
    }

    private fun parseMeta(o: JSONObject, baseUrl: String, fallbackType: String): MetaItem {
        val genres = mutableListOf<String>()
        o.optJSONArray("genres")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(genres::add)
        }
        val episodes = mutableListOf<Episode>()
        o.optJSONArray("videos")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val vid = v.optString("id")
                if (vid.isBlank()) continue
                episodes.add(
                    Episode(
                        id = vid,
                        title = v.optString("title").ifBlank { v.optString("name").ifBlank { "Episode ${v.optInt("episode", i + 1)}" } },
                        season = v.optInt("season", 1),
                        episode = v.optInt("episode", i + 1),
                        released = v.optString("released").takeIf { it.isNotBlank() },
                        overview = v.optString("overview").takeIf { it.isNotBlank() },
                        thumbnail = v.optString("thumbnail").takeIf { it.isNotBlank() }
                    )
                )
            }
        }
        episodes.sortWith(compareBy({ it.season }, { it.episode }))

        return MetaItem(
            id = o.optString("id"),
            type = o.optString("type").ifBlank { fallbackType },
            name = o.optString("name"),
            poster = o.optString("poster").takeIf { it.isNotBlank() },
            background = o.optString("background").takeIf { it.isNotBlank() },
            description = o.optString("description").takeIf { it.isNotBlank() },
            releaseInfo = o.optString("releaseInfo").takeIf { it.isNotBlank() },
            imdbRating = o.optString("imdbRating").takeIf { it.isNotBlank() },
            genres = genres,
            runtime = o.optString("runtime").takeIf { it.isNotBlank() },
            addonBaseUrl = baseUrl,
            episodes = episodes
        )
    }

    private fun parseStreams(arr: JSONArray, addonName: String): List<StreamItem> {
        val out = mutableListOf<StreamItem>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val url = s.optString("url").takeIf { it.isNotBlank() }
            val ext = s.optString("externalUrl").takeIf { it.isNotBlank() }
            val infoHash = s.optString("infoHash").takeIf { it.isNotBlank() }
            if (url == null && ext == null && infoHash == null) continue

            val behavior = s.optJSONObject("behaviorHints")
            val binge = behavior?.optString("bingeGroup")?.takeIf { it.isNotBlank() }
            val headers = mutableMapOf<String, String>()
            behavior?.optJSONObject("proxyHeaders")?.optJSONObject("request")?.let { reqH ->
                val keys = reqH.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    headers[k] = reqH.optString(k)
                }
            }
            val subs = s.optJSONArray("subtitles")?.let { parseSubtitles(it) } ?: emptyList()
            val sources = mutableListOf<String>()
            s.optJSONArray("sources")?.let { srcArr ->
                for (j in 0 until srcArr.length()) {
                    srcArr.optString(j).takeIf { it.isNotBlank() }?.let(sources::add)
                }
            }

            out.add(
                StreamItem(
                    addonName = addonName,
                    name = s.optString("name"),
                    title = s.optString("title").ifBlank { s.optString("description") },
                    url = url,
                    externalUrl = ext,
                    infoHash = infoHash,
                    fileIdx = if (s.has("fileIdx")) s.optInt("fileIdx") else null,
                    sources = sources,
                    bingeGroup = binge,
                    subtitles = subs,
                    headers = headers
                )
            )
        }
        return out
    }

    private fun parseSubtitles(arr: JSONArray): List<SubtitleItem> {
        val out = mutableListOf<SubtitleItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("url")
            if (u.isBlank()) continue
            out.add(
                SubtitleItem(
                    id = o.optString("id").ifBlank { "sub_$i" },
                    url = u,
                    lang = o.optString("lang").ifBlank { "und" }
                )
            )
        }
        return out
    }

    private fun encodePath(v: String): String =
        URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}
