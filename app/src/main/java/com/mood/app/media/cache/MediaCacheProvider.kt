package com.mood.app.media.cache

import android.content.Context
import android.os.Environment
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.data.remote.youtube.OkHttpDownloaderImpl
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.UserSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.TreeSet
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
    private val streamResolver: YouTubeAudioStreamResolver,
    private val userSettingsDataSource: UserSettingsDataSource,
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

    private val streamCacheEvictor: DynamicLruCacheEvictor by lazy {
        val initialMaxMb = runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(INITIAL_SETTINGS_READ_TIMEOUT_MS) {
                    userSettingsDataSource.settings.first().streamCacheMaxMb
                }
            }
        }.getOrNull() ?: UserSettings.DEFAULT_STREAM_CACHE_MAX_MB
        val initialMaxBytes = UserSettings.sanitizeStreamCacheMaxMb(initialMaxMb) * BYTES_PER_MB
        DynamicLruCacheEvictor(initialMaxBytes = initialMaxBytes)
    }

    private val streamCacheLazy = lazy {
        SimpleCache(streamCacheDir, streamCacheEvictor, databaseProvider)
    }

    val streamCache: SimpleCache
        get() = streamCacheLazy.value

    val upstreamHttpDataSourceFactory: OkHttpDataSource.Factory by lazy {
        OkHttpDataSource.Factory(mediaOkHttpClient)
            .setUserAgent(OkHttpDownloaderImpl.USER_AGENT)
    }

    val resolvingUpstreamDataSourceFactory: DataSource.Factory by lazy {
        streamResolvingFactory.wrap(
            delegate = upstreamHttpDataSourceFactory,
            onStreamCacheEvict = { cacheKey -> evictStreamCacheForTrack(cacheKey) },
        )
    }

    val upstreamDataSourceFactory: DataSource.Factory by lazy {
        DefaultDataSource.Factory(context, resolvingUpstreamDataSourceFactory)
    }

    private val streamCacheKeyFactory: CacheKeyFactory by lazy {
        QualityScopedStreamCacheKeyFactory(
            effectiveQualityProvider = { streamResolver.currentEffectiveQuality() },
        )
    }

    val streamCacheDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(streamCache)
            .setCacheKeyFactory(streamCacheKeyFactory)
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

    fun evictStreamCacheForTrack(trackIdOrKey: String) {
        if (trackIdOrKey.isBlank()) return
        val baseId = trackIdOrKey.substringBefore('|')
        runCatching {
            val cache = streamCache
            cache.removeResource(trackIdOrKey)
            if (baseId != trackIdOrKey) {
                cache.removeResource(baseId)
            }
            AudioQualityPreference.entries.forEach { tier ->
                cache.removeResource("$baseId|${tier.name}")
            }
        }
    }

    fun clearStreamCache(excludeTrackId: String? = null) {
        runCatching {
            val excludedBase = excludeTrackId?.substringBefore('|')
            streamCache.keys.toList().forEach { key ->
                if (excludedBase != null && (key == excludedBase || key.startsWith("$excludedBase|"))) {
                    return@forEach
                }
                runCatching { streamCache.removeResource(key) }
            }
        }
    }

    fun updateStreamCacheMaxBytes(maxBytes: Long) {
        val safeMaxBytes = maxBytes.coerceAtLeast(0L)
        val activeCache = runCatching { streamCache }.getOrNull()
        streamCacheEvictor.updateMaxBytes(cache = activeCache, newMaxBytes = safeMaxBytes)
    }

    fun release() {
        if (streamCacheLazy.isInitialized()) {
            runCatching { streamCacheLazy.value.release() }
        }
        runCatching { downloadCache.release() }
    }

    companion object {
        private const val DOWNLOADS_DIR_NAME = "downloads"
        private const val FALLBACK_MUSIC_DIR_NAME = "Music"
        private const val STREAM_CACHE_DIR_NAME = "media_stream_cache"
        private const val INITIAL_SETTINGS_READ_TIMEOUT_MS = 300L
        private const val BYTES_PER_MB = 1024L * 1024L
        internal const val DEFAULT_STREAM_CACHE_MAX_BYTES = 1L * 1024L * 1024L * 1024L
    }
}

/**
 * Scopes [MediaCacheProvider.streamCache] keys by active [AudioQualityPreference] for YouTube
 * streams so Wi-Fi (`HIGH`, ~160 kbps) and cellular (`DATA_SAVER`, ~70 kbps) byte spans never
 * collide and corrupt container headers or trigger HTTP 416.
 */
@OptIn(UnstableApi::class)
internal class QualityScopedStreamCacheKeyFactory(
    private val effectiveQualityProvider: () -> AudioQualityPreference,
) : CacheKeyFactory {
    override fun buildCacheKey(dataSpec: androidx.media3.datasource.DataSpec): String {
        val baseKey = CacheKeyFactory.DEFAULT.buildCacheKey(dataSpec)
        val rawUri = dataSpec.uri.toString()
        if (!YouTubeMapper.isYouTubeWatchUrl(rawUri)) {
            return baseKey
        }
        val quality = effectiveQualityProvider()
        return if (baseKey.endsWith("|${quality.name}")) {
            baseKey
        } else {
            "$baseKey|${quality.name}"
        }
    }
}

/**
 * Thread-safe LRU [CacheEvictor] whose capacity limit can be adjusted live at runtime.
 *
 * Releases its internal lock before invoking [Cache.removeSpan] to preserve lock-ordering
 * compatibility with Media3's [SimpleCache] monitor and avoid deadlocks.
 */
@OptIn(UnstableApi::class)
internal class DynamicLruCacheEvictor(
    initialMaxBytes: Long,
) : CacheEvictor {

    private val lock = Any()

    @Volatile
    private var maxBytes: Long = initialMaxBytes.coerceAtLeast(0L)

    private val leastRecentlyUsed = TreeSet<CacheSpan> { lhs, rhs ->
        val delta = lhs.lastTouchTimestamp - rhs.lastTouchTimestamp
        when {
            delta == 0L -> lhs.compareTo(rhs)
            lhs.lastTouchTimestamp < rhs.lastTouchTimestamp -> -1
            else -> 1
        }
    }

    private var currentSize: Long = 0L

    internal val currentSizeBytes: Long
        get() = synchronized(lock) { currentSize }

    internal val currentMaxBytes: Long
        get() = maxBytes

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong() && length > 0L) {
            evictCache(cache = cache, requiredSpace = length)
        }
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            if (leastRecentlyUsed.add(span)) {
                currentSize += span.length.coerceAtLeast(0L)
            }
        }
        evictCache(cache = cache, requiredSpace = 0L)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            if (leastRecentlyUsed.remove(span)) {
                currentSize = (currentSize - span.length.coerceAtLeast(0L)).coerceAtLeast(0L)
            }
        }
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        synchronized(lock) {
            if (leastRecentlyUsed.remove(oldSpan)) {
                currentSize = (currentSize - oldSpan.length.coerceAtLeast(0L)).coerceAtLeast(0L)
            }
            if (leastRecentlyUsed.add(newSpan)) {
                currentSize += newSpan.length.coerceAtLeast(0L)
            }
        }
        evictCache(cache = cache, requiredSpace = 0L)
    }

    fun updateMaxBytes(cache: Cache?, newMaxBytes: Long) {
        maxBytes = newMaxBytes.coerceAtLeast(0L)
        if (cache != null) {
            evictCache(cache = cache, requiredSpace = 0L)
        }
    }

    private fun evictCache(cache: Cache, requiredSpace: Long) {
        val safeRequired = requiredSpace.coerceAtLeast(0L)
        while (true) {
            val oldest = synchronized(lock) {
                if (currentSize + safeRequired <= maxBytes || leastRecentlyUsed.isEmpty()) {
                    null
                } else {
                    leastRecentlyUsed.first()
                }
            } ?: break

            runCatching { cache.removeSpan(oldest) }

            val stillFirst = synchronized(lock) {
                leastRecentlyUsed.isNotEmpty() && leastRecentlyUsed.first() === oldest
            }
            if (stillFirst) {
                break
            }
        }
    }
}
