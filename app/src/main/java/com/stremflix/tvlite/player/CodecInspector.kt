package com.stremflix.tvlite.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

/**
 * Inspects the TV box's actual MediaCodec hardware decoders once at startup.
 * Lets the app prefer 1080p H.264 / H.265 hardware paths and warn about software-only codecs.
 */
object CodecInspector {

    data class CodecSupport(
        val mime: String,
        val displayName: String,
        val hasHardware: Boolean,
        val decoderName: String?,
        val maxWidth: Int,
        val maxHeight: Int,
        val supports10Bit: Boolean
    )

    data class Report(
        val h264: CodecSupport,
        val hevc: CodecSupport,
        val vp9: CodecSupport,
        val av1: CodecSupport
    ) {
        fun shortBadge(): String {
            val parts = mutableListOf<String>()
            if (h264.hasHardware) parts.add("H264")
            if (hevc.hasHardware) parts.add(if (hevc.supports10Bit) "HEVC-10" else "HEVC")
            if (vp9.hasHardware) parts.add("VP9")
            if (av1.hasHardware) parts.add("AV1")
            return if (parts.isEmpty()) "HW: Check" else "HW: ${parts.joinToString("/")}"
        }

        fun summaryLines(): List<String> = listOf(h264, hevc, vp9, av1).map { c ->
            val state = if (c.hasHardware) {
                val res = if (c.maxWidth > 0 && c.maxHeight > 0) "${c.maxWidth}x${c.maxHeight}" else "HW"
                val bit = if (c.supports10Bit) " (10-bit OK)" else " (8-bit)"
                "HW $res$bit — ${c.decoderName ?: "unknown"}"
            } else {
                "NO HW decoder (SW only — may stutter)"
            }
            "${c.displayName}: $state"
        }
    }

    @Volatile
    private var cached: Report? = null

    fun getReport(): Report {
        cached?.let { return it }
        val r = inspect()
        cached = r
        return r
    }

    fun isSoftwareDecoderName(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") ||
            n.startsWith("c2.android.") ||
            n.contains(".sw.") ||
            n.contains("ffmpeg") ||
            n.contains("software")
    }

    fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !isSoftwareDecoderName(info.name)
        } else {
            !isSoftwareDecoderName(info.name)
        }
    }

    private fun inspect(): Report {
        val infos = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        }.getOrDefault(emptyArray())

        return Report(
            h264 = findSupport(infos, "video/avc", "H.264 / AVC"),
            hevc = findSupport(infos, "video/hevc", "H.265 / HEVC"),
            vp9 = findSupport(infos, "video/x-vnd.on2.vp9", "VP9"),
            av1 = findSupport(infos, "video/av01", "AV1")
        )
    }

    private fun findSupport(
        infos: Array<MediaCodecInfo>,
        mime: String,
        displayName: String
    ): CodecSupport {
        var bestName: String? = null
        var bestW = 0
        var bestH = 0
        var supports10Bit = false

        for (info in infos) {
            if (info.isEncoder) continue
            if (!isHardwareDecoder(info)) continue
            val matchedType = info.supportedTypes.firstOrNull { it.equals(mime, ignoreCase = true) }
                ?: continue
            val caps = runCatching { info.getCapabilitiesForType(matchedType) }.getOrNull() ?: continue
            val vc = caps.videoCapabilities
            val w = vc?.supportedWidths?.upper ?: 0
            val h = vc?.supportedHeights?.upper ?: 0

            val has10 = caps.profileLevels.any { pl ->
                when (mime) {
                    "video/hevc" ->
                        pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                            pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus)
                    "video/x-vnd.on2.vp9" ->
                        pl.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2 ||
                            pl.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR
                    "video/av01" ->
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            (pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 ||
                                pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10)
                    else -> false
                }
            }

            if (bestName == null || (w * h > bestW * bestH)) {
                bestName = info.name
                bestW = w
                bestH = h
            }
            if (has10) supports10Bit = true
        }

        return CodecSupport(
            mime = mime,
            displayName = displayName,
            hasHardware = bestName != null,
            decoderName = bestName,
            maxWidth = bestW,
            maxHeight = bestH,
            supports10Bit = supports10Bit
        )
    }
}
