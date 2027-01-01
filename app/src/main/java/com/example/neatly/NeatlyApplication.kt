package com.example.neatly

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.example.neatly.data.EncryptedImageFetcher
import com.example.neatly.data.EncryptedImageKeyer
import com.example.neatly.data.LinkFetcher
import okhttp3.OkHttpClient

class NeatlyApplication : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        com.example.neatly.data.NeatlyDatabase.warmUp(this)
        com.example.neatly.ui.components.ImageRatios.load(this)
        com.example.neatly.data.AutoBackup.load(this)
        com.example.neatly.data.FolderSync.load(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(EncryptedImageFetcher.Factory(this@NeatlyApplication))
                add(EncryptedImageKeyer)
                // Pictures from pages that notes link to.
                add(OkHttpNetworkFetcherFactory(callFactory = {
                    OkHttpClient.Builder().addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", LinkFetcher.USER_AGENT).build()) }.build()
                }))
            }
            .build()
}
