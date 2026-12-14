package com.nascomic.app

import android.app.Application
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class NasComicApp : Application(), ImageLoaderFactory {
    val appState: ComicAppState by lazy { ComicAppState(applicationContext) }

    override fun newImageLoader(): ImageLoader {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val token = appState.authTokenFor(req.url.toString())
                if (!token.isNullOrBlank() && req.header("Authorization") == null) {
                    chain.proceed(
                        req.newBuilder()
                            .header("Authorization", "Bearer $token")
                            .header("X-Media-Token", token)
                            .build()
                    )
                } else {
                    chain.proceed(req)
                }
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(okHttp)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "coil_comic_cache"))
                    .maxSizeBytes(400L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .crossfade(120)
            .build()
    }
}
