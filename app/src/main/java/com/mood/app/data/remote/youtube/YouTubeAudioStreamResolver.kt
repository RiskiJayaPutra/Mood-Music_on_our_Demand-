package com.mood.app.data.remote.youtube

import android.content.Context
import android.net.ConnectivityManager
import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.data.remote.cloud.MoodCloudApiClient
import com.mood.app.data.remote.cloud.StreamFallbackQuality
import com.mood.app.data.remote.runNonCancellingCatching
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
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
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Resolved progressive audio stream URL together with extracted loudness and codec metadata.
 */
data class ResolvedAudioStream(
    val url: String,
    val loudnessDb: Float? = null,
    val formatLabel: String? = null,
    val itag: Int? = null,
    val fallbackUrls: List<String> = emptyList(),
)

/**
 * Resolves fresh playable/downloadable direct audio stream URLs for YouTube watch URLs.
 */
interface YouTubeAudioStreamResolver {
    suspend fun resolveAudioUrl(watchUrl: String): String
    fun resolveAudioUrlBlocking(watchUrl: String): String
    fun resolveAudioCandidateUrlsBlocking(watchUrl: String): List<String> =
        listOf(resolveAudioUrlBlocking(watchUrl))
    fun invalidate(watchUrl: String) = Unit
    fun markStreamUrlFailed(watchUrl: String, failedUrl: String) = Unit
    fun currentEffectiveQuality(): AudioQualityPreference = AudioQualityPreference.HIGH
    fun getCachedRelatedTracks(watchUrlOrId: String): List<Track>? = null
    fun cachedLoudnessDb(watchUrlOrId: String): Float? = null
    fun getCachedStreamMetadata(watchUrlOrId: String): ResolvedAudioStream? = null

    suspend fun resolveAudioStream(watchUrl: String): ResolvedAudioStream {
        val url = resolveAudioUrl(watchUrl)
        return getCachedStreamMetadata(watchUrl)
            ?: ResolvedAudioStream(
                url = url,
                loudnessDb = cachedLoudnessDb(watchUrl),
            )
    }
}

/**
 * [YouTubeAudioStreamResolver] backed by NewPipeExtractor [StreamInfo] with a bounded LRU TTL cache,
 * Opus/WebM (`itag 251`) + M4A adaptive quality selection (`AUTO`/`HIGH`/`DATA_SAVER`),
 * per-track YouTube loudness extraction, and per-key single-flight deduplication.
 */
@Singleton
class NewPipeYouTubeAudioStreamResolver internal constructor(
    private val initializer: NewPipeInitializer,
    private val fetcher: (String) -> String,
    private val nowMs: () -> Long,
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val isNetworkMetered: () -> Boolean = { false },
) : YouTubeAudioStreamResolver {

    @Volatile
    private var audioQualityPreference: AudioQualityPreference = AudioQualityPreference.HIGH
    private var settingsDataSource: UserSettingsDataSource? = null
    private val settingsHydrated = AtomicBoolean(true)

    @Inject
    constructor(
        @ApplicationContext context: Context,
        initializer: NewPipeInitializer,
        userSettingsDataSource: UserSettingsDataSource,
        cloudApiClient: MoodCloudApiClient,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        initializer = initializer,
        fetcher = { _ -> error("Replaced in init") },
        nowMs = System::currentTimeMillis,
        isNetworkMetered = { isActiveNetworkMeteredSafely(context) },
    ) {
        this.settingsDataSource = userSettingsDataSource
        this.settingsHydrated.set(false)

        userSettingsDataSource.settings
            .map { it.audioQuality }
            .distinctUntilChanged()
            .onEach { preference ->
                val wasHydrated = settingsHydrated.getAndSet(true)
                if (audioQualityPreference != preference) {
                    audioQualityPreference = preference
                    if (wasHydrated) {
                        clearStreamCache()
                    }
                }
            }
            .launchIn(scope)

        this.streamInfoFetcher = { url, effectiveQuality ->
            try {
                initializer.ensureInitialized()
                val extractor = ServiceList.YouTube.getStreamExtractor(url)
                val info = StreamInfo.getInfo(extractor)
                val ranked = rankAudioStreams(
                    audioStreams = info.audioStreams,
                    quality = effectiveQuality,
                )
                val best = ranked.firstOrNull()
                    ?: throw IOException("No progressive audio stream found for $url")
                val fallbackUrls = ranked.drop(1)
                    .map { it.content }
                    .distinct()
                    .filter { it != best.content }
                val loudnessDb = extractLoudnessDb(info = info, extractor = extractor)
                val related = info.relatedItems
                    .filterIsInstance<StreamInfoItem>()
                    .mapNotNull { YouTubeMapper.toTrack(it, catalogSource = TrackCatalogSource.YOUTUBE_RELATED) }
                    .distinctBy { it.id }
                cacheRelatedTracks(url, related)
                ResolvedAudioStream(
                    url = best.content,
                    loudnessDb = loudnessDb,
                    formatLabel = buildFormatLabel(best),
                    itag = runCatching { best.itag }.getOrNull()?.takeIf { it > 0 },
                    fallbackUrls = fallbackUrls,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (primaryError: Throwable) {
                val videoId = YouTubeMapper.extractYouTubeVideoId(url)
                val cloudFallback = if (!videoId.isNullOrBlank() && cloudApiClient.isEnabled) {
                    val qualityParam = when (effectiveQuality) {
                        AudioQualityPreference.DATA_SAVER -> StreamFallbackQuality.DATA_SAVER
                        AudioQualityPreference.HIGH -> StreamFallbackQuality.HIGH
                        AudioQualityPreference.AUTO -> StreamFallbackQuality.AUTO
                    }
                    runNonCancellingCatching {
                        runBlocking {
                            withTimeoutOrNull(4_500L) {
                                cloudApiClient.fetchStreamFallback(videoId = videoId, quality = qualityParam)
                            }
                        }
                    }.getOrNull()
                } else {
                    null
                }
                if (cloudFallback != null && cloudFallback.streamUrl.isNotBlank()) {
                    ResolvedAudioStream(
                        url = cloudFallback.streamUrl,
                        loudnessDb = cloudFallback.loudnessDb?.toFloat(),
                        formatLabel = "Cloud ${cloudFallback.bitrateKbps} kbps",
                    )
                } else {
                    throw primaryError
                }
            }
        }
    }

    private data class CachedEntry(
        val stream: ResolvedAudioStream,
        val expiresAtMs: Long,
    )

    private data class CachedRelated(val tracks: List<Track>, val expiresAtMs: Long)

    private data class CachedLoudness(val loudnessDb: Float, val expiresAtMs: Long)

    private var streamInfoFetcher: ((String, AudioQualityPreference) -> ResolvedAudioStream)? = null
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, CachedEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean =
            size > maxCacheEntries
    }
    private val loudnessCacheLock = Any()
    private val loudnessCache = object : LinkedHashMap<String, CachedLoudness>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLoudness>?): Boolean =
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

    override suspend fun resolveAudioStream(watchUrl: String): ResolvedAudioStream =
        withContext(Dispatchers.IO) {
            resolveAudioStreamBlocking(watchUrl)
        }

    override fun resolveAudioUrlBlocking(watchUrl: String): String =
        resolveAudioStreamBlocking(watchUrl).url

    override fun resolveAudioCandidateUrlsBlocking(watchUrl: String): List<String> {
        val resolved = resolveAudioStreamBlocking(watchUrl)
        return buildList(1 + resolved.fallbackUrls.size) {
            if (resolved.url.isNotBlank()) add(resolved.url)
            resolved.fallbackUrls.forEach { fallback ->
                if (fallback.isNotBlank() && fallback != resolved.url) add(fallback)
            }
        }.distinct()
    }

    override fun currentEffectiveQuality(): AudioQualityPreference {
        ensureInitialQualityPreferenceHydrated()
        return resolveEffectiveQuality(
            preference = audioQualityPreference,
            isNetworkMetered = isNetworkMetered(),
        )
    }

    override fun markStreamUrlFailed(watchUrl: String, failedUrl: String) {
        if (failedUrl.isBlank()) return
        val normalized = normalizeUrlKey(watchUrl)
        synchronized(cacheLock) {
            AudioQualityPreference.entries.forEach { tier ->
                val key = buildStreamCacheKey(normalized, tier)
                val entry = cache[key] ?: return@forEach
                val stream = entry.stream
                if (stream.url == failedUrl) {
                    val remaining = stream.fallbackUrls.filter { it != failedUrl && it.isNotBlank() }
                    if (remaining.isNotEmpty()) {
                        cache[key] = entry.copy(
                            stream = stream.copy(
                                url = remaining.first(),
                                fallbackUrls = remaining.drop(1),
                                formatLabel = null,
                                itag = null,
                            ),
                        )
                    } else {
                        cache.remove(key)
                    }
                } else if (failedUrl in stream.fallbackUrls) {
                    cache[key] = entry.copy(
                        stream = stream.copy(
                            fallbackUrls = stream.fallbackUrls.filter { it != failedUrl },
                        ),
                    )
                }
            }
        }
    }

    internal fun resolveAudioStreamBlocking(watchUrl: String): ResolvedAudioStream {
        ensureInitialQualityPreferenceHydrated()
        val normalized = normalizeUrlKey(watchUrl)
        val effectiveQuality = resolveEffectiveQuality(
            preference = audioQualityPreference,
            isNetworkMetered = isNetworkMetered(),
        )
        val cacheKey = buildStreamCacheKey(normalized, effectiveQuality)
        getValidCachedEntry(cacheKey, nowMs())?.let { return it }

        val keyLock = inFlightLocks.computeIfAbsent(cacheKey) { Any() }
        return try {
            synchronized(keyLock) {
                val now = nowMs()
                getValidCachedEntry(cacheKey, now)?.let { return@synchronized it }
                val resolved = streamInfoFetcher?.invoke(normalized, effectiveQuality)
                    ?: ResolvedAudioStream(url = fetcher(normalized))
                synchronized(cacheLock) {
                    cache[cacheKey] = CachedEntry(
                        stream = resolved,
                        expiresAtMs = now + STREAM_TTL_MILLIS,
                    )
                }
                resolved.loudnessDb?.takeIf { it.isFinite() }?.let { db ->
                    cacheLoudnessDb(normalized, db, now)
                }
                resolved
            }
        } finally {
            inFlightLocks.remove(cacheKey, keyLock)
        }
    }

    override fun invalidate(watchUrl: String) {
        val normalized = normalizeUrlKey(watchUrl)
        synchronized(cacheLock) {
            AudioQualityPreference.entries.forEach { tier ->
                cache.remove(buildStreamCacheKey(normalized, tier))
            }
        }
    }

    override fun getCachedRelatedTracks(watchUrlOrId: String): List<Track>? {
        val normalized = normalizeCacheKey(watchUrlOrId)
        val now = nowMs()
        val cached = synchronized(relatedCacheLock) { relatedCache[normalized] } ?: return null
        return if (now < cached.expiresAtMs) cached.tracks else null
    }

    override fun cachedLoudnessDb(watchUrlOrId: String): Float? {
        if (watchUrlOrId.isBlank()) return null
        val normalized = normalizeCacheKey(watchUrlOrId)
        val now = nowMs()
        return synchronized(loudnessCacheLock) {
            val entry = loudnessCache[normalized] ?: return@synchronized null
            if (now < entry.expiresAtMs) {
                entry.loudnessDb
            } else {
                loudnessCache.remove(normalized)
                null
            }
        }
    }

    override fun getCachedStreamMetadata(watchUrlOrId: String): ResolvedAudioStream? {
        if (watchUrlOrId.isBlank()) return null
        val normalized = normalizeCacheKey(watchUrlOrId)
        val effectiveQuality = resolveEffectiveQuality(
            preference = audioQualityPreference,
            isNetworkMetered = isNetworkMetered(),
        )
        val now = nowMs()
        return getValidCachedEntry(buildStreamCacheKey(normalized, effectiveQuality), now)
            ?: AudioQualityPreference.entries.firstNotNullOfOrNull { tier ->
                getValidCachedEntry(buildStreamCacheKey(normalized, tier), now)
            }
    }

    internal fun cachedStreamCount(): Int = synchronized(cacheLock) { cache.size }

    internal fun setAudioQualityPreferenceForTest(preference: AudioQualityPreference) {
        audioQualityPreference = preference
        settingsHydrated.set(true)
    }

    internal fun cacheLoudnessForTest(watchUrlOrId: String, loudnessDb: Float) {
        cacheLoudnessDb(normalizeCacheKey(watchUrlOrId), loudnessDb, nowMs())
    }

    private fun getValidCachedEntry(cacheKey: String, now: Long): ResolvedAudioStream? =
        synchronized(cacheLock) {
            val entry = cache[cacheKey] ?: return@synchronized null
            if (now < entry.expiresAtMs) {
                entry.stream
            } else {
                cache.remove(cacheKey)
                null
            }
        }

    private fun clearStreamCache() {
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    private fun cacheLoudnessDb(normalizedKey: String, loudnessDb: Float, now: Long) {
        synchronized(loudnessCacheLock) {
            loudnessCache[normalizedKey] = CachedLoudness(
                loudnessDb = loudnessDb,
                expiresAtMs = now + STREAM_TTL_MILLIS,
            )
        }
    }

    private fun ensureInitialQualityPreferenceHydrated() {
        if (settingsHydrated.get()) return
        val source = settingsDataSource ?: return
        val settings = runNonCancellingCatching {
            runBlocking {
                withTimeoutOrNull(SETTINGS_HYDRATION_TIMEOUT_MS) {
                    source.settings.first()
                }
            }
        }.getOrNull()
        if (settings != null) {
            audioQualityPreference = settings.audioQuality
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

    private fun normalizeUrlKey(watchUrl: String): String =
        YouTubeMapper.extractYouTubeVideoId(watchUrl)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: watchUrl

    private fun normalizeCacheKey(watchUrlOrId: String): String =
        YouTubeMapper.extractYouTubeVideoId(watchUrlOrId)
            ?.let(YouTubeMapper::canonicalWatchUrl)
            ?: YouTubeMapper.canonicalWatchUrl(watchUrlOrId)

    private fun buildStreamCacheKey(normalizedUrl: String, effectiveQuality: AudioQualityPreference): String =
        "$normalizedUrl|${effectiveQuality.name}"

    companion object {
        private const val STREAM_TTL_MILLIS = 90L * 60L * 1000L
        private const val DEFAULT_MAX_CACHE_ENTRIES = 128
        private const val SETTINGS_HYDRATION_TIMEOUT_MS = 500L

        private const val ITAG_M4A_LOW = 139
        private const val ITAG_M4A_MEDIUM = 140
        private const val ITAG_M4A_HIGH = 141
        private const val ITAG_OPUS_LOW = 249
        private const val ITAG_OPUS_MEDIUM = 250
        private const val ITAG_OPUS_HIGH = 251
        private const val DATA_SAVER_RELIABLE_MIN_KBPS = 60
        private const val DATA_SAVER_MAX_KBPS = 96
        private const val OPUS_PERCEPTUAL_WEIGHT = 1.25

        private fun isActiveNetworkMeteredSafely(context: Context): Boolean =
            runCatching {
                val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                manager?.isActiveNetworkMetered ?: false
            }.getOrDefault(false)

        /**
         * Resolves [AudioQualityPreference.AUTO] into concrete [AudioQualityPreference.HIGH] on
         * unmetered Wi-Fi or [AudioQualityPreference.DATA_SAVER] on metered cellular connections.
         */
        fun resolveEffectiveQuality(
            preference: AudioQualityPreference,
            isNetworkMetered: Boolean,
        ): AudioQualityPreference = when (preference) {
            AudioQualityPreference.AUTO -> if (isNetworkMetered) {
                AudioQualityPreference.DATA_SAVER
            } else {
                AudioQualityPreference.HIGH
            }
            AudioQualityPreference.HIGH -> AudioQualityPreference.HIGH
            AudioQualityPreference.DATA_SAVER -> AudioQualityPreference.DATA_SAVER
        }

        /**
         * Returns all progressive HTTP audio streams ranked by quality and CDN reliability.
         *
         * - [AudioQualityPreference.HIGH]: favors high-bitrate Opus/WebM (`itag 251`, ~160 kbps)
         *   and ultra-high M4A/AAC (`itag 141`, ~256 kbps) over standard 128 kbps M4A (`itag 140`),
         *   while keeping lower bitrates as ordered fallbacks.
         * - [AudioQualityPreference.DATA_SAVER]: prioritizes reliable ~70 kbps Opus (`itag 250`)
         *   first (saving ~60% data vs `itag 251` while avoiding YouTube's frequent HTTP 403 on
         *   ultra-low 48-50 kbps `itag 249`/`139` streams), falling back through `itag 140` (M4A
         *   128 kbps), `itag 251` (Opus 160 kbps), and only then `itag 249`/`139`.
         */
        fun rankAudioStreams(
            audioStreams: List<AudioStream>,
            quality: AudioQualityPreference,
            isNetworkMetered: Boolean = false,
        ): List<AudioStream> {
            val candidates = audioStreams.filter { stream ->
                stream.isUrl &&
                    stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                    stream.content.isNotBlank()
            }
            if (candidates.isEmpty()) return emptyList()

            val effectiveQuality = resolveEffectiveQuality(quality, isNetworkMetered)
            val preferredFormats = candidates.filter { isOpusStream(it) || isM4aStream(it) }
            val otherFormats = candidates.filterNot { isOpusStream(it) || isM4aStream(it) }

            val rankedPreferred = when (effectiveQuality) {
                AudioQualityPreference.DATA_SAVER -> rankDataSaverStreams(preferredFormats)
                AudioQualityPreference.HIGH,
                AudioQualityPreference.AUTO,
                -> rankHighQualityStreams(preferredFormats)
            }
            return rankedPreferred + rankHighQualityStreams(otherFormats)
        }

        /**
         * Selects the top-ranked progressive HTTP audio stream for [quality].
         */
        fun selectBestAudioStream(
            audioStreams: List<AudioStream>,
            quality: AudioQualityPreference,
            isNetworkMetered: Boolean = false,
        ): AudioStream? = rankAudioStreams(audioStreams, quality, isNetworkMetered).firstOrNull()

        private fun rankHighQualityStreams(pool: List<AudioStream>): List<AudioStream> {
            val remotePriority = StreamItagConfigRegistry.highQualityItagPriority()
            return pool.sortedWith(
                compareBy<AudioStream> { stream ->
                    if (remotePriority.isEmpty()) {
                        0
                    } else {
                        val itag = runCatching { stream.itag }.getOrDefault(-1)
                        val idx = remotePriority.indexOf(itag)
                        if (idx >= 0) idx else remotePriority.size
                    }
                }
                    .thenByDescending { perceptualScoreKbps(it) }
                    .thenByDescending { if (isOpusStream(it)) 1 else 0 }
                    .thenByDescending { effectiveKbps(it) },
            )
        }

        private fun rankDataSaverStreams(pool: List<AudioStream>): List<AudioStream> {
            val remotePriority = StreamItagConfigRegistry.dataSaverItagPriority()
            return pool.sortedWith(
                compareBy<AudioStream> { stream ->
                    if (remotePriority.isEmpty()) {
                        dataSaverPriorityBucket(stream)
                    } else {
                        val itag = runCatching { stream.itag }.getOrDefault(-1)
                        val idx = remotePriority.indexOf(itag)
                        if (idx >= 0) idx else remotePriority.size + dataSaverPriorityBucket(stream)
                    }
                }
                    .thenBy { effectiveKbps(it).takeIf { kbps -> kbps > 0 } ?: Int.MAX_VALUE }
                    .thenBy { if (isOpusStream(it)) 0 else 1 },
            )
        }

        private fun dataSaverPriorityBucket(stream: AudioStream): Int {
            val itag = runCatching { stream.itag }.getOrDefault(-1)
            val kbps = effectiveKbps(stream)
            return when {
                // Sweet spot: ~70 kbps Opus (itag 250) — reliable 206 on VISIONOS & ~60% smaller than 251
                itag == ITAG_OPUS_MEDIUM ||
                    (isOpusStream(stream) && kbps in DATA_SAVER_RELIABLE_MIN_KBPS..DATA_SAVER_MAX_KBPS) -> 0
                // Bulletproof M4A 128 kbps fallback (itag 140)
                itag == ITAG_M4A_MEDIUM ||
                    (isM4aStream(stream) && kbps in DATA_SAVER_RELIABLE_MIN_KBPS..144) -> 1
                // Bulletproof high Opus fallback (itag 251)
                itag == ITAG_OPUS_HIGH || (isOpusStream(stream) && kbps > DATA_SAVER_MAX_KBPS) -> 2
                // High M4A fallback (itag 141)
                isM4aStream(stream) && kbps > 144 -> 3
                // Ultra-low Opus (itag 249, ~50 kbps) — kept as fallback due to frequent YouTube HTTP 403
                itag == ITAG_OPUS_LOW || isOpusStream(stream) -> 4
                // Ultra-low M4A (itag 139, ~48 kbps) — same 403 risk
                else -> 5
            }
        }

        internal fun isOpusStream(stream: AudioStream): Boolean {
            val itag = runCatching { stream.itag }.getOrDefault(-1)
            if (itag == ITAG_OPUS_HIGH || itag == ITAG_OPUS_MEDIUM || itag == ITAG_OPUS_LOW) {
                return true
            }
            val format = runCatching { stream.format }.getOrNull()
            if (format == MediaFormat.WEBMA_OPUS || format == MediaFormat.OPUS) {
                return true
            }
            val codec = runCatching { stream.codec }.getOrNull().orEmpty()
            return codec.contains("opus", ignoreCase = true)
        }

        internal fun isM4aStream(stream: AudioStream): Boolean {
            val itag = runCatching { stream.itag }.getOrDefault(-1)
            if (itag == ITAG_M4A_HIGH || itag == ITAG_M4A_MEDIUM || itag == ITAG_M4A_LOW) {
                return true
            }
            return runCatching { stream.format }.getOrNull() == MediaFormat.M4A
        }

        internal fun effectiveKbps(stream: AudioStream): Int {
            val avg = runCatching { stream.averageBitrate }.getOrDefault(0)
            if (avg > 0) return avg
            val raw = runCatching { stream.bitrate }.getOrDefault(0)
            if (raw > 0) return if (raw > 1_000) raw / 1_000 else raw
            return when (runCatching { stream.itag }.getOrDefault(-1)) {
                ITAG_M4A_HIGH -> 256
                ITAG_OPUS_HIGH -> 160
                ITAG_M4A_MEDIUM -> 128
                ITAG_OPUS_MEDIUM -> 70
                ITAG_OPUS_LOW -> 50
                ITAG_M4A_LOW -> 48
                else -> 0
            }
        }

        private fun perceptualScoreKbps(stream: AudioStream): Double {
            val kbps = effectiveKbps(stream).toDouble()
            return if (isOpusStream(stream)) kbps * OPUS_PERCEPTUAL_WEIGHT else kbps
        }

        private fun buildFormatLabel(stream: AudioStream): String {
            val codecLabel = when {
                isOpusStream(stream) -> "Opus"
                isM4aStream(stream) -> "M4A"
                else -> runCatching { stream.format?.name }.getOrNull().orEmpty().ifBlank { "Audio" }
            }
            val kbps = effectiveKbps(stream)
            return if (kbps > 0) "$codecLabel $kbps kbps" else codecLabel
        }

        /**
         * Extracts YouTube track loudness in dB safely from [StreamInfo] or the underlying
         * `YoutubeStreamExtractor.playerResponse` JSON without crashing under obfuscation or
         * future extractor schema changes.
         */
        internal fun extractLoudnessDb(
            info: StreamInfo? = null,
            extractor: Any? = null,
        ): Float? {
            if (info != null) {
                val fromInfo = runCatching {
                    val getter = info.javaClass.methods.firstOrNull { method ->
                        method.parameterCount == 0 &&
                            (method.name == "getLoudnessDb" || method.name == "getPerceptualLoudnessDb")
                    }
                    (getter?.invoke(info) as? Number)?.toFloat()?.takeIf { it.isFinite() }
                }.getOrNull()
                if (fromInfo != null) return fromInfo
            }

            if (extractor != null) {
                val playerResponse = runCatching {
                    findDeclaredField(extractor.javaClass, "playerResponse")?.let { field ->
                        field.isAccessible = true
                        field.get(extractor)
                    }
                }.getOrNull()
                extractLoudnessDbFromPlayerResponse(playerResponse)?.let { return it }
            }
            return null
        }

        internal fun extractLoudnessDbFromPlayerResponse(playerResponse: Any?): Float? {
            // Note: NewPipeExtractor's com.grack.nanojson.JsonObject extends LinkedHashMap<String, Any>,
            // so matching Map<*, *> works at runtime without a compile-time dependency on nanojson.
            val root = playerResponse as? Map<*, *> ?: return null
            val playerConfig = root["playerConfig"] as? Map<*, *> ?: return null
            val audioConfig = playerConfig["audioConfig"] as? Map<*, *> ?: return null
            val raw = (audioConfig["loudnessDb"] ?: audioConfig["perceptualLoudnessDb"]) as? Number
            return raw?.toFloat()?.takeIf { it.isFinite() }
        }

        private fun findDeclaredField(clazz: Class<*>, fieldName: String): java.lang.reflect.Field? {
            var current: Class<*>? = clazz
            while (current != null && current != Any::class.java) {
                runCatching { current.getDeclaredField(fieldName) }.getOrNull()?.let { return it }
                current = current.superclass
            }
            return null
        }
    }
}
