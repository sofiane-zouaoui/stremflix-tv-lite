package com.stremflix.tvlite

import android.app.Application
import android.content.ComponentCallbacks2
import com.stremflix.tvlite.data.AppDatabase
import com.stremflix.tvlite.data.ImageLoader
import com.stremflix.tvlite.data.Prefs
import com.stremflix.tvlite.data.StremioClient
import com.stremflix.tvlite.data.StremioSync
import com.stremflix.tvlite.player.CodecInspector

class StremflixApp : Application() {

    companion object {
        lateinit var prefs: Prefs
            private set
        lateinit var db: AppDatabase
            private set
        lateinit var client: StremioClient
            private set
        lateinit var sync: StremioSync
            private set
        lateinit var imageLoader: ImageLoader
            private set
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        db = AppDatabase(this)
        client = StremioClient { prefs.userAgent }
        sync = StremioSync({ prefs.userAgent }, client)
        imageLoader = ImageLoader(this)
        // Warm hardware codec cache on a background thread so UI starts instantly
        Thread { CodecInspector.getReport() }.start()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            imageLoader.trimMemory(aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        imageLoader.trimMemory(aggressive = true)
    }
}
