package com.mood.app.media.cache

import android.content.Context
import android.os.Environment
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import com.mood.app.data.remote.youtube.OkHttpDownloaderImpl
import com.mood.app.di.MediaOkHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient

/**
 * Provides Media3 [SimpleCache] instances and layered [CacheDataSource.Factory] pipelines:
 * 1) Persistent offline [downloadCache] (read-only during playback via null write sink)
 * 2) LRU [streamCache] for streamed audio segments
 * 3) [YouTubeStreamResolvingDataSourceFactory] + [YouTubeChunkedRangeDataSource] + [OkHttpDataSource.Factory] backed by `@MediaOkHttpClient`
 */
@OptIn(UnstableApi::class)
@Singleton
class MediaCacheProvider @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:MediaOkHttpClient private val mediaOkHttpClient: OkHttpClient,
    private val streamResolvingFactory: YouTubeStreamResolvingDataSourceFactory,
) {

    val databaseProvider: DatabaseProvider by lazy {
        StandaloneDatabaseProvider(context)
    }

    val downloadsDir: File by lazy {
        val externalMusic = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        val dir = if (externalMusic != null) {
            File(externalMusic, DOWNLOADS_DIR_NAME)
        } else {
            File(File(context.filesDir, FALLBACK_MUSIC_DIR_NAME), DOWNLOADS_DIR_NAME)
        }
        if (!dir.exists()) {
            dir.mkdirs()
        }
        dir
    }

    val streamCacheDir: File by lazy {
        val dir = File(context.cacheDir, STREAM_CACHE_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        dir
    }

    val downloadCache: SimpleCache by lazy {
        SimpleCache(downloadsDir, NoOpCacheEvictor(), databaseProvider)
    }

    val streamCache: SimpleCache by lazy {
        SimpleCache(streamCacheDir, LeastRecentlyUsedCacheEvictor(STREAM_CACHE_MAX_BYTES), databaseProvider)
    }

    val upstreamHttpDataSourceFactory: OkHttpDataSource.Factory by lazy {
        OkHttpDataSource.Factory(mediaOkHttpClient)
            .setUserAgent(OkHttpDownloaderImpl.USER_AGENT)
    }

    val resolvingUpstreamDataSourceFactory: DataSource.Factory by lazy {
        streamResolvingFactory.wrap(upstreamHttpDataSourceFactory)
    }

    val upstreamDataSourceFactory: DataSource.Factory by lazy {
        DefaultDataSource.Factory(context, resolvingUpstreamDataSourceFactory)
    }

    val streamCacheDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(streamCache)
            .setUpstreamDataSourceFactory(upstreamDataSourceFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private val localDirectDataSourceFactory: DataSource.Factory by lazy {
        DefaultDataSource.Factory(context)
    }

    private val cachedNetworkPlaybackFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(streamCacheDataSourceFactory)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * Playback data source routing `content://` / `file://` local device audio directly through
     * [DefaultDataSource] while network tracks prioritize [downloadCache] -> [streamCache] -> HTTP.
     */
    val playbackDataSourceFactory: DataSource.Factory by lazy {
        LocalBypassDataSourceFactory(
            localFactory = localDirectDataSourceFactory,
            remoteCacheFactory = cachedNetworkPlaybackFactory,
        )
    }

    private val downloadIndex: DefaultDownloadIndex by lazy {
        DefaultDownloadIndex(databaseProvider)
    }

    /**
     * Verifies via Media3's [DefaultDownloadIndex] that [cacheKey] has genuinely reached
     * [Download.STATE_COMPLETED], avoiding false positives from 1-byte partial stream caches.
     */
    fun isTrackDownloaded(cacheKey: String): Boolean {
        if (cacheKey.isBlank()) return false
        return runCatching {
            downloadIndex.getDownload(cacheKey)?.state == Download.STATE_COMPLETED
        }.getOrDefault(false)
    }

    fun streamCacheSizeBytes(): Long = runCatching { streamCache.cacheSpace }.getOrDefault(0L)

    fun offlineDownloadsSizeBytes(): Long = runCatching { downloadCache.cacheSpace }.getOrDefault(0L)

    fun clearStreamCache(excludeTrackId: String? = null) {
        runCatching {
            streamCache.keys.toList().forEach { key ->
                if (excludeTrackId != null && key == excludeTrackId) return@forEach
                runCatching { streamCache.removeResource(key) }
            }
        }
    }

    fun release() {
        runCatching { streamCache.release() }
        runCatching { downloadCache.release() }
    }

    companion object {
        private const val DOWNLOADS_DIR_NAME = "downloads"
        private const val FALLBACK_MUSIC_DIR_NAME = "Music"
        private const val STREAM_CACHE_DIR_NAME = "media_stream_cache"
        private const val STREAM_CACHE_MAX_BYTES = 150L * 1024L * 1024L
    }
}
