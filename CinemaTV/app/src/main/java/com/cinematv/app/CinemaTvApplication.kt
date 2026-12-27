package com.cinematv.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.cinematv.app.data.local.UserPreferencesStore
import com.cinematv.app.data.remote.CinemaApiService
import com.cinematv.app.data.repository.CinemaRepository
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class CinemaTvApplication : Application(), ImageLoaderFactory {
    lateinit var repository: CinemaRepository
        private set

    override fun onCreate() {
        super.onCreate()
        val api = CinemaApiService.create()
        val prefs = UserPreferencesStore(this)
        repository = CinemaRepository(api, prefs)
    }

    override fun newImageLoader(): ImageLoader {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        return ImageLoader.Builder(this)
            .okHttpClient(okHttp)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_posters"))
                    .maxSizeBytes(48L * 1024L * 1024L)
                    .build()
            }
            .crossfade(150)
            .build()
    }
}
