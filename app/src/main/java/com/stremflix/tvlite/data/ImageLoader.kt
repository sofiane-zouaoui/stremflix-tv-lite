package com.stremflix.tvlite.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Ultra-low-RAM poster loader built specifically for 1 GB RAM Android TV boxes:
 * - Decodes posters in RGB_565 (half the memory of ARGB_8888!)
 * - Downsamples via inSampleSize to exact card dimensions
 * - Caps in-memory LRU cache at 12 MB
 * - Evicts RAM cache & pauses background fetches while PlayerActivity is playing video!
 */
class ImageLoader(context: Context) {

    // Strict 8 MB cap so Mali-G31 MP1 shared VRAM + 1 GB system RAM stay healthy
    private val maxMemBytes = 8 * 1024 * 1024
    private val diskDir = File(context.cacheDir, "posters").apply { mkdirs() }
    private val executor = Executors.newFixedThreadPool(2)

    @Volatile
    private var paused = false

    private val memCache = object : LruCache<String, Bitmap>(maxMemBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun load(url: String?, target: ImageView, reqWidth: Int = 180, reqHeight: Int = 270) {
        target.setTag(url)
        if (url.isNullOrBlank()) {
            target.setImageBitmap(null)
            return
        }

        val key = "$url|${reqWidth}x${reqHeight}"
        memCache.get(key)?.let { bmp ->
            if (!bmp.isRecycled) {
                target.setImageBitmap(bmp)
                return
            }
        }

        target.setImageBitmap(null)
        if (paused) return

        executor.execute {
            if (paused || target.tag != url) return@execute
            val bmp = fetchOrDisk(url, reqWidth, reqHeight) ?: return@execute
            if (!paused) {
                memCache.put(key, bmp)
                target.post {
                    if (target.tag == url) {
                        target.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    fun pauseAndTrim() {
        paused = true
        memCache.evictAll()
    }

    fun resume() {
        paused = false
    }

    fun trimMemory(aggressive: Boolean) {
        if (aggressive) memCache.evictAll() else memCache.trimToSize(maxMemBytes / 2)
    }

    fun clearAll() {
        memCache.evictAll()
        diskDir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    fun cacheSizeKb(): Long {
        val diskBytes = diskDir.listFiles()?.sumOf { it.length() } ?: 0L
        return (diskBytes + memCache.size()) / 1024L
    }

    private fun fetchOrDisk(url: String, reqW: Int, reqH: Int): Bitmap? {
        val file = File(diskDir, md5(url))
        if (!file.exists() || file.length() == 0L) {
            runCatching {
                val req = Request.Builder().url(url).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    val bytes = resp.body?.bytes() ?: return null
                    // Guard against absurdly huge files on 1 GB boxes
                    if (bytes.size > 4 * 1024 * 1024) return null
                    file.writeBytes(bytes)
                }
            }.onFailure { return null }
        }
        return decodeSampled(file, reqW, reqH)
    }

    private fun decodeSampled(file: File, reqW: Int, reqH: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    private fun calculateInSampleSize(w: Int, h: Int, reqW: Int, reqH: Int): Int {
        var sample = 1
        if (h > reqH || w > reqW) {
            val halfH = h / 2
            val halfW = w / 2
            while ((halfH / sample) >= reqH && (halfW / sample) >= reqW) {
                sample *= 2
            }
        }
        return sample
    }

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
