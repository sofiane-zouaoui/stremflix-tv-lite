package com.stremflix.tvlite.player

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import com.stremflix.tvlite.data.FrameRateMode
import kotlin.math.abs

/**
 * Matches the TV output refresh rate to the video's frame rate (23.976 / 24 / 25 / 30 / 50 / 60 fps)
 * to eliminate 3:2 pulldown judder on movies and sports.
 */
class DisplayModeHelper(private val activity: Activity) {

    private var originalModeId: Int = 0
    private var lastAppliedFps: Float = 0f

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            originalModeId = currentDisplay()?.mode?.modeId ?: 0
        }
    }

    fun getCurrentRefreshRate(): Float {
        return currentDisplay()?.refreshRate ?: 0f
    }

    fun applyFrameRate(surface: Surface?, videoFps: Float, mode: FrameRateMode): String {
        if (mode == FrameRateMode.OFF || videoFps <= 1f || videoFps > 120f) {
            return "${"%.2f".format(getCurrentRefreshRate())} Hz (fixed)"
        }
        if (abs(videoFps - lastAppliedFps) < 0.05f) {
            return "${"%.2f".format(getCurrentRefreshRate())} Hz"
        }
        lastAppliedFps = videoFps

        // API 30+: Hint Surface directly (cleanest, avoids unnecessary HDMI resync on seamless TVs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface != null && surface.isValid) {
            val strategy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (mode == FrameRateMode.ALWAYS) Surface.CHANGE_FRAME_RATE_ALWAYS
                else Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
            } else {
                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    surface.setFrameRate(videoFps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, strategy)
                } else {
                    surface.setFrameRate(videoFps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                }
            }
        }

        // For ALWAYS mode (or pre-API 30 boxes), pick the best exact-multiple Display.Mode at same resolution
        if (mode == FrameRateMode.ALWAYS || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val display = currentDisplay()
            if (display != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = display.mode
                val best = findBestMode(display.supportedModes, active.physicalWidth, active.physicalHeight, videoFps)
                if (best != null && best.modeId != active.modeId) {
                    val attrs = activity.window.attributes
                    attrs.preferredDisplayModeId = best.modeId
                    activity.window.attributes = attrs
                    return "${"%.2f".format(best.refreshRate)} Hz (matched)"
                }
            }
        }

        return "${"%.2f".format(getCurrentRefreshRate())} Hz"
    }

    fun restore() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && originalModeId != 0) {
            runCatching {
                val attrs = activity.window.attributes
                if (attrs.preferredDisplayModeId != 0) {
                    attrs.preferredDisplayModeId = originalModeId
                    activity.window.attributes = attrs
                }
            }
        }
    }

    private fun currentDisplay(): Display? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            val dm = activity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)
        }
    }

    private fun findBestMode(
        modes: Array<Display.Mode>,
        width: Int,
        height: Int,
        fps: Float
    ): Display.Mode? {
        val sameRes = modes.filter { it.physicalWidth == width && it.physicalHeight == height }
        if (sameRes.isEmpty()) return null

        var best: Display.Mode? = null
        var bestError = Float.MAX_VALUE
        var bestMultiplier = Int.MAX_VALUE

        for (m in sameRes) {
            val hz = m.refreshRate
            if (hz < fps - 0.5f) continue
            // Check exact integer multiples: 1x (23.976->23.976), 2x (24->48, 25->50, 30->60)
            for (mult in 1..4) {
                val err = abs(hz - fps * mult)
                if (err < 0.25f) {
                    if (err < bestError - 0.02f || (abs(err - bestError) <= 0.02f && mult < bestMultiplier)) {
                        best = m
                        bestError = err
                        bestMultiplier = mult
                    }
                }
            }
        }
        return best
    }
}
