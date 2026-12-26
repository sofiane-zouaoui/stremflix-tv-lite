package com.stremflix.tvlite.player

import com.stremflix.tvlite.data.CodecPref
import com.stremflix.tvlite.model.StreamItem

/**
 * Ranks Stremio addon streams specifically for:
 * 4x ARM Cortex-A55 @ 1.4 GHz, 1 GB RAM, 1080p H.264 & H.265.
 */
object StreamScorer {

    private val REGEX_2160 = Regex("\\b(2160p|4k|uhd)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_1080 = Regex("\\b(1080p|fhd)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_720 = Regex("\\b(720p|hd)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_HEVC = Regex("\\b(x265|h\\.?265|hevc)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_H264 = Regex("\\b(x264|h\\.?264|avc)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_AV1 = Regex("\\b(av1)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_VP9 = Regex("\\b(vp9)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_10BIT = Regex("\\b(10[- ]?bit|hi10p|hdr10\\+?|hdr|dv|dolby\\.?vision)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_HI10P = Regex("\\b(hi10p|10bit.*x264|x264.*10bit)\\b", RegexOption.IGNORE_CASE)
    private val REGEX_REMUX = Regex("\\b(remux)\\b", RegexOption.IGNORE_CASE)

    fun scoreAndSort(
        streams: List<StreamItem>,
        pref: CodecPref,
        report: CodecInspector.Report
    ): List<StreamItem> {
        return streams.map { s -> annotate(s, pref, report) }
            .sortedByDescending { it.score }
    }

    private fun annotate(
        stream: StreamItem,
        pref: CodecPref,
        report: CodecInspector.Report
    ): StreamItem {
        val text = "${stream.name} ${stream.title} ${stream.url.orEmpty()}"
        val isTorrent = stream.url.isNullOrBlank() && !stream.infoHash.isNullOrBlank()

        var score = 100
        val tags = mutableListOf<String>()
        var smooth = true

        if (isTorrent) {
            // Direct in-app P2P works cleanly; slightly prefer HTTP when identical quality exists
            score -= 20
            tags.add("P2P")
        } else if (stream.externalUrl != null && stream.url.isNullOrBlank()) {
            score -= 600
            tags.add("EXTERNAL")
            smooth = false
        } else {
            tags.add("HTTP")
        }

        // Resolution ranking — 1080p is the sweet spot for this box
        when {
            REGEX_1080.containsMatchIn(text) -> {
                score += 60
                tags.add("1080p")
            }
            REGEX_720.containsMatchIn(text) -> {
                score += 35
                tags.add("720p")
            }
            REGEX_2160.containsMatchIn(text) -> {
                // 4K streams eat more bandwidth/buffer RAM on 1 GB boxes
                score -= 35
                tags.add("4K HEAVY")
                smooth = false
            }
        }

        // Codec ranking vs real hardware decoder list
        val isHevc = REGEX_HEVC.containsMatchIn(text)
        val isH264 = REGEX_H264.containsMatchIn(text)
        val isAv1 = REGEX_AV1.containsMatchIn(text)
        val isVp9 = REGEX_VP9.containsMatchIn(text)
        val is10Bit = REGEX_10BIT.containsMatchIn(text)
        val isHi10p = REGEX_HI10P.containsMatchIn(text)

        if (isHi10p) {
            score -= 180
            tags.add("Hi10P SW!")
            smooth = false
        } else if (isAv1) {
            if (report.av1.hasHardware) {
                score += 20
                tags.add("HW AV1")
            } else {
                score -= 200
                tags.add("AV1 SW!")
                smooth = false
            }
        } else if (isVp9) {
            if (report.vp9.hasHardware) {
                score += 25
                tags.add("HW VP9")
            } else {
                score -= 120
                tags.add("VP9 SW!")
                smooth = false
            }
        } else if (isHevc) {
            if (report.hevc.hasHardware) {
                val prefBoost = when (pref) {
                    CodecPref.HEVC_FIRST -> 55
                    CodecPref.BALANCED -> 45
                    CodecPref.H264_FIRST -> 30
                }
                score += prefBoost
                if (is10Bit && !report.hevc.supports10Bit) {
                    score -= 90
                    tags.add("HEVC-10 RISK")
                    smooth = false
                } else {
                    tags.add(if (is10Bit) "HW HEVC-10" else "HW HEVC")
                }
            } else {
                score -= 160
                tags.add("HEVC SW!")
                smooth = false
            }
        } else if (isH264) {
            if (report.h264.hasHardware) {
                val prefBoost = when (pref) {
                    CodecPref.H264_FIRST -> 55
                    CodecPref.BALANCED -> 45
                    CodecPref.HEVC_FIRST -> 35
                }
                score += prefBoost
                tags.add("HW H.264")
            } else {
                score -= 100
                tags.add("H.264?")
            }
        }

        // Giant remux bitrates can stress 1 GB RAM buffers & Wi-Fi
        if (REGEX_REMUX.containsMatchIn(text)) {
            score -= 40
            tags.add("REMUX")
        }

        return stream.copy(
            score = score,
            badge = tags.joinToString(" · "),
            isSmoothLikely = smooth,
            isTorrent = isTorrent
        )
    }
}
