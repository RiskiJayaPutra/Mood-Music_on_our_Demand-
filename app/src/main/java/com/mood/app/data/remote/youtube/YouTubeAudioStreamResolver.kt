package com.mood.app.data.remote.youtube

import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.Track
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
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
 * [YouTubeAudioStreamResolver] backed by NewPipeExtractor [StreamInfo] with an in-memory TTL cache
 * so repeated seeks/retries reuse the extracted stream URL while expired URLs refresh cleanly.
 * Also caches crowdsourced `relatedItems` from [StreamInfo] for zero-roundtrip Next/Autoplay seeding.
 */
@Singleton
class NewPipeYouTubeAudioStreamResolver internal constructor(
    private val initializer: NewPipeInitializer,
    private val fetcher: (String) -> String,
    private val nowMs: () -> Long,
) : YouTubeAudioStreamResolver {

    @Volatile
    private var preferLowBitrate: Boolean = false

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
        userSettingsDataSource.settings
            .map { it.audioQuality == AudioQualityPreference.DATA_SAVER }
            .distinctUntilChanged()
            .onEach { lowBitrate ->
                if (preferLowBitrate != lowBitrate) {
                    preferLowBitrate = lowBitrate
                    cache.clear()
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
                .mapNotNull { YouTubeMapper.toTrack(it) }
                .distinctBy { it.id }
            cacheRelatedTracks(url, related)
            best.content
        }
    }

    private data class CachedEntry(val audioUrl: String, val expiresAtMs: Long)
    private data class CachedRelated(val tracks: List<Track>, val expiresAtMs: Long)

    private var streamInfoFetcher: ((String) -> String)? = null
    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private val relatedCache = ConcurrentHashMap<String, CachedRelated>()

    override suspend fun resolveAudioUrl(watchUrl: String): String = withContext(Dispatchers.IO) {
        resolveAudioUrlBlocking(watchUrl)
    }

    override fun resolveAudioUrlBlocking(watchUrl: String): String {
        val normalized = YouTubeMapper.extractYouTubeVideoId(watchUrl)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: watchUrl
        val now = nowMs()
        cache[normalized]?.let { cached ->
            if (now < cached.expiresAtMs) return cached.audioUrl
        }
        val activeFetcher = streamInfoFetcher ?: fetcher
        val resolved = activeFetcher(normalized)
        cache[normalized] = CachedEntry(
            audioUrl = resolved,
            expiresAtMs = now + STREAM_TTL_MILLIS,
        )
        return resolved
    }

    override fun invalidate(watchUrl: String) {
        val normalized = YouTubeMapper.extractYouTubeVideoId(watchUrl)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: watchUrl
        cache.remove(normalized)
    }

    override fun getCachedRelatedTracks(watchUrlOrId: String): List<Track>? {
        val normalized = normalizeCacheKey(watchUrlOrId)
        val now = nowMs()
        val cached = relatedCache[normalized] ?: return null
        return if (now < cached.expiresAtMs) cached.tracks else null
    }

    private fun cacheRelatedTracks(watchUrlOrId: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        relatedCache[normalizeCacheKey(watchUrlOrId)] = CachedRelated(
            tracks = tracks,
            expiresAtMs = nowMs() + STREAM_TTL_MILLIS,
        )
    }

    private fun normalizeCacheKey(watchUrlOrId: String): String =
        YouTubeMapper.extractYouTubeVideoId(watchUrlOrId)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: YouTubeMapper.canonicalWatchUrl(watchUrlOrId)

    companion object {
        private const val STREAM_TTL_MILLIS = 90L * 60L * 1000L
    }
}
