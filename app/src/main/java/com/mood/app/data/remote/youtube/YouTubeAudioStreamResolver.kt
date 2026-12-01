package com.mood.app.data.remote.youtube

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo

/**
 * Resolves fresh playable/downloadable direct audio stream URLs for YouTube watch URLs.
 */
interface YouTubeAudioStreamResolver {
    suspend fun resolveAudioUrl(watchUrl: String): String
    fun resolveAudioUrlBlocking(watchUrl: String): String
}

/**
 * [YouTubeAudioStreamResolver] backed by NewPipeExtractor [StreamInfo] with an in-memory TTL cache
 * so repeated seeks/retries reuse the extracted stream URL while expired URLs refresh cleanly.
 */
@Singleton
class NewPipeYouTubeAudioStreamResolver internal constructor(
    private val initializer: NewPipeInitializer,
    private val fetcher: (String) -> String,
    private val nowMs: () -> Long,
) : YouTubeAudioStreamResolver {

    @Inject
    constructor(initializer: NewPipeInitializer) : this(
        initializer = initializer,
        fetcher = { url ->
            initializer.ensureInitialized()
            val info = StreamInfo.getInfo(ServiceList.YouTube, url)
            val best = YouTubeMapper.selectBestAudioStream(info.audioStreams)
                ?: throw IOException("No progressive audio stream found for $url")
            best.content
        },
        nowMs = System::currentTimeMillis,
    )

    private data class CachedEntry(val audioUrl: String, val expiresAtMs: Long)

    private val cache = ConcurrentHashMap<String, CachedEntry>()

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
        val resolved = fetcher(normalized)
        cache[normalized] = CachedEntry(
            audioUrl = resolved,
            expiresAtMs = now + STREAM_TTL_MILLIS,
        )
        return resolved
    }

    companion object {
        private const val STREAM_TTL_MILLIS = 90L * 60L * 1000L
    }
}
