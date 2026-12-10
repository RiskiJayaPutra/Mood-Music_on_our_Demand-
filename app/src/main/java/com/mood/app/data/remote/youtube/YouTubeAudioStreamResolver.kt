package com.mood.app.data.remote.youtube

import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import java.io.IOException
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Resolves fresh playable/downloadable direct audio stream URLs for YouTube watch URLs.
 */
interface YouTubeAudioStreamResolver {
    suspend fun resolveAudioUrl(watchUrl: String): String
    fun resolveAudioUrlBlocking(watchUrl: String): String
    fun invalidate(watchUrl: String) = Unit
    fun getCachedRelatedTracks(watchUrlOrId: String): List<Track>? = null
}

/**
 * [YouTubeAudioStreamResolver] backed by NewPipeExtractor [StreamInfo] with a bounded LRU TTL cache
 * and per-key single-flight deduplication so concurrent seeks/retries never trigger redundant
 * NewPipe/Rhino extractions and long listening sessions stay bounded in memory.
 */
@Singleton
class NewPipeYouTubeAudioStreamResolver internal constructor(
    private val initializer: NewPipeInitializer,
    private val fetcher: (String) -> String,
    private val nowMs: () -> Long,
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
) : YouTubeAudioStreamResolver {

    @Volatile
    private var preferLowBitrate: Boolean = false
    private var settingsDataSource: UserSettingsDataSource? = null
    private val settingsHydrated = AtomicBoolean(true)

    @Inject
    constructor(
        initializer: NewPipeInitializer,
        userSettingsDataSource: UserSettingsDataSource,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        initializer = initializer,
        fetcher = { url -> error("Replaced in init") },
        nowMs = System::currentTimeMillis,
    ) {
        this.settingsDataSource = userSettingsDataSource
        this.settingsHydrated.set(false)

        userSettingsDataSource.settings
            .map { it.audioQuality == AudioQualityPreference.DATA_SAVER }
            .distinctUntilChanged()
            .onEach { lowBitrate ->
                val wasHydrated = settingsHydrated.getAndSet(true)
                if (preferLowBitrate != lowBitrate) {
                    preferLowBitrate = lowBitrate
                    if (wasHydrated) {
                        clearStreamCache()
                    }
                }
            }
            .launchIn(scope)

        this.streamInfoFetcher = { url ->
            initializer.ensureInitialized()
            val info = StreamInfo.getInfo(ServiceList.YouTube, url)
            val best = YouTubeMapper.selectBestAudioStream(
                audioStreams = info.audioStreams,
                preferLowBitrate = preferLowBitrate,
            ) ?: throw IOException("No progressive audio stream found for $url")
            val related = info.relatedItems
                .filterIsInstance<StreamInfoItem>()
                .mapNotNull { YouTubeMapper.toTrack(it, catalogSource = TrackCatalogSource.YOUTUBE_RELATED) }
                .distinctBy { it.id }
            cacheRelatedTracks(url, related)
            best.content
        }
    }

    private data class CachedEntry(val audioUrl: String, val expiresAtMs: Long)
    private data class CachedRelated(val tracks: List<Track>, val expiresAtMs: Long)

    private var streamInfoFetcher: ((String) -> String)? = null
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CachedEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean =
            size > maxCacheEntries
    }
    private val relatedCacheLock = Any()
    private val relatedCache = object : LinkedHashMap<String, CachedRelated>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedRelated>?): Boolean =
            size > maxCacheEntries
    }
    private val inFlightLocks = ConcurrentHashMap<String, Any>()

    override suspend fun resolveAudioUrl(watchUrl: String): String = withContext(Dispatchers.IO) {
        resolveAudioUrlBlocking(watchUrl)
    }

    override fun resolveAudioUrlBlocking(watchUrl: String): String {
        ensureInitialQualityPreferenceHydrated()
        val normalized = YouTubeMapper.extractYouTubeVideoId(watchUrl)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: watchUrl
        getValidCachedUrl(normalized, nowMs())?.let { return it }

        val keyLock = inFlightLocks.computeIfAbsent(normalized) { Any() }
        return try {
            synchronized(keyLock) {
                val now = nowMs()
                getValidCachedUrl(normalized, now)?.let { return@synchronized it }
                val activeFetcher = streamInfoFetcher ?: fetcher
                val resolved = activeFetcher(normalized)
                synchronized(cacheLock) {
                    cache[normalized] = CachedEntry(
                        audioUrl = resolved,
                        expiresAtMs = now + STREAM_TTL_MILLIS,
                    )
                }
                resolved
            }
        } finally {
            inFlightLocks.remove(normalized, keyLock)
        }
    }

    override fun invalidate(watchUrl: String) {
        val normalized = YouTubeMapper.extractYouTubeVideoId(watchUrl)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: watchUrl
        synchronized(cacheLock) {
            cache.remove(normalized)
        }
    }

    override fun getCachedRelatedTracks(watchUrlOrId: String): List<Track>? {
        val normalized = normalizeCacheKey(watchUrlOrId)
        val now = nowMs()
        val cached = synchronized(relatedCacheLock) { relatedCache[normalized] } ?: return null
        return if (now < cached.expiresAtMs) cached.tracks else null
    }

    internal fun cachedStreamCount(): Int = synchronized(cacheLock) { cache.size }

    private fun getValidCachedUrl(normalizedKey: String, now: Long): String? =
        synchronized(cacheLock) {
            val entry = cache[normalizedKey] ?: return@synchronized null
            if (now < entry.expiresAtMs) {
                entry.audioUrl
            } else {
                cache.remove(normalizedKey)
                null
            }
        }

    private fun clearStreamCache() {
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    private fun ensureInitialQualityPreferenceHydrated() {
        if (settingsHydrated.get()) return
        val source = settingsDataSource ?: return
        val settings = runCatching {
            runBlocking {
                withTimeoutOrNull(SETTINGS_HYDRATION_TIMEOUT_MS) {
                    source.settings.first()
                }
            }
        }.getOrNull()
        if (settings != null) {
            preferLowBitrate = settings.audioQuality == AudioQualityPreference.DATA_SAVER
            settingsHydrated.set(true)
        }
    }

    private fun cacheRelatedTracks(watchUrlOrId: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        synchronized(relatedCacheLock) {
            relatedCache[normalizeCacheKey(watchUrlOrId)] = CachedRelated(
                tracks = tracks,
                expiresAtMs = nowMs() + STREAM_TTL_MILLIS,
            )
        }
    }

    private fun normalizeCacheKey(watchUrlOrId: String): String =
        YouTubeMapper.extractYouTubeVideoId(watchUrlOrId)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: YouTubeMapper.canonicalWatchUrl(watchUrlOrId)

    companion object {
        private const val STREAM_TTL_MILLIS = 90L * 60L * 1000L
        private const val DEFAULT_MAX_CACHE_ENTRIES = 128
        private const val SETTINGS_HYDRATION_TIMEOUT_MS = 500L
    }
}
