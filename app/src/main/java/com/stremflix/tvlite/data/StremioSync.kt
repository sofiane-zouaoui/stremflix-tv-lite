package com.stremflix.tvlite.data

import com.stremflix.tvlite.model.AddonManifest
import com.stremflix.tvlite.model.MetaItem
import com.stremflix.tvlite.model.SyncResult
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * One-way (read-only) Stremio Account Sync client using official api.strem.io & link.strem.io.
 * - Never modifies or deletes anything on your Stremio account.
 * - Supports Email/Password login, TV-friendly Link Code login, and direct Auth Key.
 * - Imports ALL installed plugins/addons (keeping exact transportUrl & order) and library items.
 */
class StremioSync(
    private val userAgentProvider: () -> String,
    private val stremioClient: StremioClient
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    data class AuthSession(val authKey: String, val email: String)
    data class LinkChallenge(val code: String, val linkUrl: String)

    private fun postApi(endpoint: String, payload: JSONObject): JSONObject {
        val req = Request.Builder()
            .url("https://api.strem.io/api/$endpoint")
            .header("User-Agent", userAgentProvider())
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && body.isBlank()) {
                throw IllegalStateException("HTTP ${resp.code} from api.strem.io/$endpoint")
            }
            val json = JSONObject(body.ifBlank { "{}" })
            json.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { "Stremio API error (${err.optInt("code")})" }
                throw IllegalStateException(msg)
            }
            return json
        }
    }

    fun loginWithPassword(email: String, password: String): AuthSession {
        val payload = JSONObject()
            .put("type", "Login")
            .put("email", email.trim())
            .put("password", password)
            .put("facebook", false)
        val res = postApi("login", payload).optJSONObject("result")
            ?: throw IllegalStateException("Invalid login response")
        val authKey = res.optString("authKey")
        if (authKey.isBlank()) throw IllegalStateException("Missing authKey in login response")
        val userEmail = res.optJSONObject("user")?.optString("email").orEmpty().ifBlank { email.trim() }
        return AuthSession(authKey, userEmail)
    }

    fun verifyAuthKey(rawKey: String): AuthSession {
        val key = rawKey.trim().trim('"')
        if (key.isBlank()) throw IllegalStateException("Auth key is empty")
        val res = postApi("getUser", JSONObject().put("authKey", key).put("type", "GetUser"))
            .optJSONObject("result")
        val email = res?.optString("email").orEmpty().ifBlank { "Auth Key Session" }
        return AuthSession(key, email)
    }

    fun createLinkChallenge(): LinkChallenge {
        val req = Request.Builder()
            .url("https://link.stremio.com/api/v2/create?type=Create")
            .header("User-Agent", userAgentProvider())
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} from link.stremio.com")
            val json = JSONObject(resp.body?.string().orEmpty())
            val res = json.optJSONObject("result") ?: throw IllegalStateException("Invalid link response")
            val code = res.optString("code")
            val link = res.optString("link").ifBlank { "https://link.stremio.com/#/?code=$code" }
            if (code.isBlank()) throw IllegalStateException("Missing link code")
            return LinkChallenge(code, link)
        }
    }

    fun pollLinkChallenge(code: String): AuthSession? {
        val req = Request.Builder()
            .url("https://link.stremio.com/api/v2/read?type=Read&code=$code")
            .header("User-Agent", userAgentProvider())
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string().orEmpty())
            val res = json.optJSONObject("result") ?: return null
            val authKey = res.optString("authKey")
            if (authKey.isBlank()) return null
            val verified = runCatching { verifyAuthKey(authKey) }.getOrNull()
            return verified ?: AuthSession(authKey, "Linked Stremio Account")
        }
    }

    fun logoutBestEffort(authKey: String) {
        if (authKey.isBlank()) return
        runCatching {
            postApi("logout", JSONObject().put("authKey", authKey).put("type", "Logout"))
        }
    }

    /**
     * Fetches ALL installed plugins/addons from the Stremio account, preserving exact order
     * and configured transportUrls (which contain user addon configuration/tokens).
     */
    fun fetchAccountAddons(authKey: String): List<AddonManifest> {
        val payload = JSONObject()
            .put("type", "AddonCollectionGet")
            .put("authKey", authKey)
            .put("update", true)
        val arr = postApi("addonCollectionGet", payload)
            .optJSONObject("result")
            ?.optJSONArray("addons") ?: return emptyList()

        val out = mutableListOf<AddonManifest>()
        for (i in 0 until arr.length()) {
            val descriptor = arr.optJSONObject(i) ?: continue
            val transportUrl = descriptor.optString("transportUrl").trim()
            if (transportUrl.isBlank()) continue
            val normalizedUrl = stremioClient.normalizeManifestUrl(transportUrl)
            val manifestObj = descriptor.optJSONObject("manifest")
            val parsed = if (manifestObj != null) {
                stremioClient.parseManifestObject(manifestObj, normalizedUrl, sortOrder = i)
            } else {
                runCatching { stremioClient.fetchManifest(normalizedUrl).copy(sortOrder = i) }.getOrNull()
            }
            if (parsed != null) out.add(parsed)
        }
        return out
    }

    /**
     * Fetches visible library items (!removed && !temp) and watched movie flags.
     */
    fun fetchAccountLibrary(authKey: String): Pair<List<MetaItem>, Int> {
        val payload = JSONObject()
            .put("authKey", authKey)
            .put("collection", "libraryItem")
            .put("ids", JSONArray())
            .put("all", true)
        val resArr = postApi("datastoreGet", payload).optJSONArray("result")
            ?: return emptyList<MetaItem>() to 0

        val items = mutableListOf<MetaItem>()
        var watchedCount = 0
        for (i in 0 until resArr.length()) {
            val o = resArr.optJSONObject(i) ?: continue
            if (o.optBoolean("removed", false) || o.optBoolean("temp", false)) continue
            val id = o.optString("_id").trim()
            val name = o.optString("name").trim()
            val type = o.optString("type").trim().ifBlank { "movie" }
            if (id.isBlank() || name.isBlank()) continue
            val state = o.optJSONObject("state")
            val timesWatched = state?.optInt("timesWatched", 0) ?: 0
            val flaggedWatched = state?.optInt("flaggedWatched", 0) ?: 0
            if (timesWatched > 0 || flaggedWatched > 0) watchedCount++

            val year = o.opt("year")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            items.add(
                MetaItem(
                    id = id,
                    type = type,
                    name = name,
                    poster = o.optString("poster").takeIf { it.isNotBlank() && it != "null" },
                    background = o.optString("background").takeIf { it.isNotBlank() && it != "null" },
                    releaseInfo = year
                )
            )
        }
        return items to watchedCount
    }

    /**
     * Full one-way sync into local SQLite database. Never deletes existing local addons or library items.
     */
    fun syncAllIntoDb(authKey: String, db: AppDatabase): SyncResult {
        val existingAddonUrls = db.getAddons().map { it.manifestUrl }.toSet()
        val remoteAddons = fetchAccountAddons(authKey)
        var addonsAdded = 0
        for (addon in remoteAddons) {
            if (!existingAddonUrls.contains(addon.manifestUrl)) addonsAdded++
            db.upsertAddon(addon, preserveOrder = existingAddonUrls.contains(addon.manifestUrl))
        }

        val (remoteLibrary, watchedCount) = fetchAccountLibrary(authKey)
        var libraryAdded = 0
        for (item in remoteLibrary) {
            if (!db.isInLibrary(item.id)) {
                db.upsertLibraryItem(item)
                libraryAdded++
            }
        }

        return SyncResult(
            addonsTotal = remoteAddons.size,
            addonsAdded = addonsAdded,
            libraryTotal = remoteLibrary.size,
            libraryAdded = libraryAdded,
            watchedCount = watchedCount
        )
    }
}
