package com.stremflix.tvlite.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.stremflix.tvlite.data.DecoderMode

/**
 * Prioritizes genuine hardware MediaCodec decoders (especially H.264 / H.265)
 * so decoded frames stay zero-copy on the SurfaceView hardware overlay.
 */
@UnstableApi
class HardwareFirstCodecSelector(
    private val mode: DecoderMode
) : MediaCodecSelector {

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean
    ): List<MediaCodecInfo> {
        val defaultInfos = MediaCodecUtil.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder
        )

        // Only filter/reorder video decoders; audio SW decoders are cheap on Cortex-A55.
        if (!mimeType.startsWith("video/")) {
            return defaultInfos
        }

        val hardware = mutableListOf<MediaCodecInfo>()
        val software = mutableListOf<MediaCodecInfo>()

        for (info in defaultInfos) {
            val isSw = info.softwareOnly || CodecInspector.isSoftwareDecoderName(info.name)
            if (!isSw && info.hardwareAccelerated) {
                hardware.add(info)
            } else if (!isSw) {
                hardware.add(info)
            } else {
                software.add(info)
            }
        }

        return when (mode) {
            DecoderMode.HW_STRICT -> hardware
            DecoderMode.HW_PREFERRED -> hardware + software
        }
    }
}
