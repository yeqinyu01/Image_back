package com.example.image_back.data.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import com.example.image_back.domain.ApiProfile
import com.example.image_back.util.sha256Hex
import java.io.File
import java.util.concurrent.TimeUnit
import okio.Path.Companion.toOkioPath
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Authenticated media loaders for exactly one saved server profile.
 *
 * Tokens are only held in memory by the interceptor closure. Thumbnail bytes
 * may use a bounded, per-server disk cache; the original-image loader has its
 * disk cache disabled globally, and the ExoPlayer client has no HTTP cache.
 * Nothing in this class writes to MediaStore or a local album.
 */
class OnlineMediaSession internal constructor(
    context: Context,
    val profile: ApiProfile,
    private val thumbnailDiskCache: DiskCache?,
) {
    private val callFactory: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        // A redirect to another origin must never receive the bearer token.
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val original = chain.request()
            val builder = original.newBuilder()
            if (original.header("Authorization") == null) {
                builder.header("Authorization", "Bearer ${profile.token}")
            }
            // Byte ranges over a transparently compressed response are unsafe.
            if (original.header("Accept-Encoding") == null) builder.header("Accept-Encoding", "identity")
            chain.proceed(builder.build())
        }
        .build()

    private fun fetcherFactory() = OkHttpNetworkFetcherFactory(callFactory = { callFactory })

    val thumbnails: ImageLoader = ImageLoader.Builder(context.applicationContext)
        .components { add(fetcherFactory()) }
        .diskCache(thumbnailDiskCache!!)
        .diskCachePolicy(CachePolicy.ENABLED)
        .crossfade(true)
        .build()

    val originals: ImageLoader = ImageLoader.Builder(context.applicationContext)
        .components { add(fetcherFactory()) }
        // There is deliberately no original-image disk cache. Coil may still
        // keep a bounded decoded bitmap in memory for the current screen.
        .diskCachePolicy(CachePolicy.DISABLED)
        .build()

    /**
     * The player uses the same authenticated, redirect-refusing OkHttp client.
     * Media3 asks it for byte ranges as playback progresses; there is no
     * download-on-open or persistent media cache.
     */
    @OptIn(UnstableApi::class)
    fun newPlayer(context: Context): ExoPlayer {
        val dataSource = OkHttpDataSource.Factory(callFactory)
            .setUserAgent("ImageBack/1.2 (Android)")
        return ExoPlayer.Builder(context.applicationContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(dataSource))
            .build()
    }

    fun release() {
        thumbnails.shutdown()
        originals.shutdown()
        callFactory.dispatcher.executorService.shutdown()
        callFactory.connectionPool.evictAll()
    }
}

/**
 * Owns at most one live media session per configured server. [forProfile]
 * rebuilds the loaders when the token changes and [clear] is called when the
 * user clears the server. Cache directories are keyed by base URL, never by
 * token.
 */
class OnlineMediaSessions(
    context: Context,
    private val cacheRoot: File = File(context.cacheDir, "online_thumbnails"),
) {
    private val appContext = context.applicationContext
    private var current: OnlineMediaSession? = null
    private var currentNamespace: String? = null
    private var currentDiskCache: DiskCache? = null

    @Synchronized
    fun forProfile(profile: ApiProfile): OnlineMediaSession {
        val namespace = sha256Hex(profile.baseUrl.toByteArray(Charsets.UTF_8)).take(20)
        val existing = current
        if (existing?.profile == profile && currentNamespace == namespace) return existing
        val previousNamespace = currentNamespace
        existing?.release()
        if (previousNamespace != namespace) {
            currentDiskCache?.clear()
            currentDiskCache = null
            if (previousNamespace != null) {
                // Never carry one server's thumbnails into another server's view.
                File(cacheRoot, previousNamespace).deleteRecursively()
            }
        }
        val directory = File(cacheRoot, namespace).apply { mkdirs() }
        val disk = currentDiskCache ?: DiskCache.Builder()
            .directory(directory.toOkioPath())
            .maxSizeBytes(64L * 1024L * 1024L)
            .build()
            .also { currentDiskCache = it }
        return OnlineMediaSession(appContext, profile, disk).also {
            current = it
            currentNamespace = namespace
        }
    }

    @Synchronized
    fun clear() {
        current?.release()
        current = null
        currentNamespace = null
        currentDiskCache?.clear()
        currentDiskCache = null
        cacheRoot.deleteRecursively()
    }
}
