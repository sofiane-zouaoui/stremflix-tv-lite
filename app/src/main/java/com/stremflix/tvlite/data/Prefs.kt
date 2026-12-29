package com.stremflix.tvlite.data

import android.content.Context
import android.content.SharedPreferences

enum class FrameRateMode(val label: String) {
    SEAMLESS("Seamless (No Black Flash)"),
    ALWAYS("Always (Exact 24/50/60Hz Switch)"),
    OFF("Off (Keep TV Refresh Rate)")
}

enum class CodecPref(val label: String) {
    BALANCED("Balanced (1080p HW Best)"),
    HEVC_FIRST("H.265 / HEVC First"),
    H264_FIRST("H.264 First (Maximum Compat)")
}

enum class DecoderMode(val label: String) {
    HW_PREFERRED("HW Preferred (SW Fallback)"),
    HW_STRICT("HW Strict (Block Slow SW)")
}

enum class BufferPreset(val label: String, val targetBytes: Int, val minMs: Int, val maxMs: Int) {
    ULTRA_LOW("Ultra-Low 12 MB (Tightest RAM)", 12 * 1024 * 1024, 10_000, 22_000),
    BALANCED("Balanced 24 MB (Recommended)", 24 * 1024 * 1024, 15_000, 35_000),
    WIFI_SAFE("Wi-Fi Safe 36 MB", 36 * 1024 * 1024, 20_000, 45_000)
}

/**
 * Lightweight tuning preferences tuned by default for:
 * 4x ARM Cortex-A55 @ 1.4 GHz, 1 GB RAM, 1080p H.264 & H.265.
 */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("stremflix_tv_lite_prefs", Context.MODE_PRIVATE)

    var frameRateMode: FrameRateMode
        get() = runCatching {
            FrameRateMode.valueOf(sp.getString("frame_rate_mode", FrameRateMode.SEAMLESS.name)!!)
        }.getOrDefault(FrameRateMode.SEAMLESS)
        set(value) = sp.edit().putString("frame_rate_mode", value.name).apply()

    var codecPref: CodecPref
        get() = runCatching {
            CodecPref.valueOf(sp.getString("codec_pref", CodecPref.HEVC_FIRST.name)!!)
        }.getOrDefault(CodecPref.HEVC_FIRST)
        set(value) = sp.edit().putString("codec_pref", value.name).apply()

    var decoderMode: DecoderMode
        get() = runCatching {
            DecoderMode.valueOf(sp.getString("decoder_mode", DecoderMode.HW_PREFERRED.name)!!)
        }.getOrDefault(DecoderMode.HW_PREFERRED)
        set(value) = sp.edit().putString("decoder_mode", value.name).apply()

    var bufferPreset: BufferPreset
        get() = runCatching {
            BufferPreset.valueOf(sp.getString("buffer_preset", BufferPreset.BALANCED.name)!!)
        }.getOrDefault(BufferPreset.BALANCED)
        set(value) = sp.edit().putString("buffer_preset", value.name).apply()

    var tunnelingEnabled: Boolean
        get() = sp.getBoolean("tunneling_enabled", false)
        set(value) = sp.edit().putBoolean("tunneling_enabled", value).apply()

    var skipSeconds: Int
        get() = sp.getInt("skip_seconds", 10)
        set(value) = sp.edit().putInt("skip_seconds", value).apply()

    var showStatsByDefault: Boolean
        get() = sp.getBoolean("show_stats", false)
        set(value) = sp.edit().putBoolean("show_stats", value).apply()

    var userAgent: String
        get() = sp.getString("user_agent", "StremflixTVLite/1.0 (AndroidTV)") ?: "StremflixTVLite/1.0"
        set(value) = sp.edit().putString("user_agent", value.trim().ifBlank { "StremflixTVLite/1.0" }).apply()

    var stremioAuthKey: String
        get() = sp.getString("stremio_auth_key", "") ?: ""
        set(value) = sp.edit().putString("stremio_auth_key", value.trim()).apply()

    var stremioEmail: String
        get() = sp.getString("stremio_email", "") ?: ""
        set(value) = sp.edit().putString("stremio_email", value.trim()).apply()

    var syncOnStartup: Boolean
        get() = sp.getBoolean("sync_on_startup", true)
        set(value) = sp.edit().putBoolean("sync_on_startup", value).apply()

    var lastSyncAt: Long
        get() = sp.getLong("last_sync_at", 0L)
        set(value) = sp.edit().putLong("last_sync_at", value).apply()

    var torrentProfile: TorrentProfile
        get() = runCatching {
            TorrentProfile.valueOf(sp.getString("torrent_profile", TorrentProfile.SOFT.name)!!)
        }.getOrDefault(TorrentProfile.SOFT)
        set(value) = sp.edit().putString("torrent_profile", value.name).apply()

    var torrentAutoDelete: Boolean
        get() = sp.getBoolean("torrent_auto_delete", true)
        set(value) = sp.edit().putBoolean("torrent_auto_delete", value).apply()

    var autoPlayNext: Boolean
        get() = sp.getBoolean("auto_play_next", true)
        set(value) = sp.edit().putBoolean("auto_play_next", value).apply()

    var subtitleSizeSp: Float
        get() = sp.getFloat("subtitle_size_sp", 22f)
        set(value) = sp.edit().putFloat("subtitle_size_sp", value.coerceIn(14f, 36f)).apply()

    var preferredLang: String
        get() = sp.getString("preferred_lang", "") ?: ""
        set(value) = sp.edit().putString("preferred_lang", value.trim().lowercase()).apply()

    fun clearStremioSession() {
        sp.edit()
            .remove("stremio_auth_key")
            .remove("stremio_email")
            .remove("last_sync_at")
            .apply()
    }
}

enum class TorrentProfile(val label: String, val maxPeers: Int, val uploadLimitBps: Int) {
    SOFT("Soft 35 peers (1 GB RAM Recommended)", 35, 50 * 1024),
    BALANCED("Balanced 60 peers", 60, 128 * 1024),
    FAST("Fast 100 peers (Higher RAM/CPU)", 100, 256 * 1024)
}
