package com.mood.app.data.remote.metadata

import com.mood.app.data.remote.youtube.YouTubeRadioService
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.recommendation.EnrichedTrackMetadata
import com.mood.app.domain.recommendation.MusicGraphEnricher
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Zero-API-key, bounded-latency music graph enricher combining:
 * 1. iTunes Search API (`primaryGenreName` + exact `releaseYear`), and
 * 2. Deezer Public Artist Graph (`/search/artist` + `/artist/{id}/related`) for real
 *    collaborative-filtering related artists (e.g. One Direction -> 5SOS, Zayn, Harry Styles,
 *    Shawn Mendes, Little Mix; Tulus -> Yura Yunita, Raisa, Afgan, Maliq & D'Essentials).
 *
 * Both sources run in parallel with strict timeouts and bounded LRU caches so Next playback
 * never blocks or fails when an upstream API is slow or unreachable.
 */
@Singleton
class HybridMusicGraphEnricher internal constructor(
    okHttpClient: OkHttpClient,
    private val json: Json,
    private val itunesBaseUrl: String,
    private val deezerBaseUrl: String,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : MusicGraphEnricher {

    @Inject
    constructor(
        okHttpClient: OkHttpClient,
        json: Json,
    ) : this(
        okHttpClient = okHttpClient,
        json = json,
        itunesBaseUrl = DEFAULT_ITUNES_BASE_URL,
        deezerBaseUrl = DEFAULT_DEEZER_BASE_URL,
    )

    private val fastClient: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private data class CachedEntry<T>(
        val value: T,
        val expiresAtMs: Long,
    )

    private val cacheLock = Any()
    private val trackMetadataCache = object : LinkedHashMap<String, CachedEntry<TrackInfoMatch>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedEntry<TrackInfoMatch>>?,
        ): Boolean = size > MAX_TRACK_CACHE_ENTRIES
    }
    private val relatedArtistsCache = object : LinkedHashMap<String, CachedEntry<List<String>>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedEntry<List<String>>>?,
        ): Boolean = size > MAX_ARTIST_CACHE_ENTRIES
    }

    override suspend fun enrichTrack(track: Track): EnrichedTrackMetadata = withContext(Dispatchers.IO) {
        val cleanArtist = YouTubeRadioService.extractCandidateArtistForQuery(track).trim()
        val cleanTitle = CoreSongTitleDeduplicator.extractCoreSongTitle(track).ifBlank { track.title }.trim()
        if (cleanArtist.isBlank() && cleanTitle.isBlank()) {
            return@withContext EnrichedTrackMetadata()
        }

        val trackCacheKey = "${cleanTitle.lowercase(Locale.ROOT)}|${cleanArtist.lowercase(Locale.ROOT)}"
        val artistCacheKey = normalizeForMatch(cleanArtist)

        val cachedTrackInfo = getCachedTrackInfo(trackCacheKey)
        val cachedRelated = if (artistCacheKey.isNotBlank()) getCachedRelatedArtists(artistCacheKey) else emptyList()

        if (cachedTrackInfo != null && cachedRelated != null) {
            return@withContext EnrichedTrackMetadata(
                primaryGenre = cachedTrackInfo.primaryGenre ?: track.primaryGenre,
                releaseYear = cachedTrackInfo.releaseYear ?: track.releaseYear,
                relatedArtists = cachedRelated,
            )
        }

        val (trackInfo, relatedArtists) = coroutineScope {
            val itunesDeferred = async {
                if (cachedTrackInfo != null) {
                    cachedTrackInfo
                } else {
                    withTimeoutOrNull(OVERALL_ENRICH_TIMEOUT_MS) {
                        fetchItunesTrackInfo(cleanTitle = cleanTitle, cleanArtist = cleanArtist)
                    }?.also { fetched ->
                        putCachedTrackInfo(trackCacheKey, fetched)
                    } ?: TrackInfoMatch()
                }
            }
            val deezerDeferred = async {
                if (cachedRelated != null) {
                    cachedRelated
                } else if (artistCacheKey.isBlank()) {
                    emptyList()
                } else {
                    withTimeoutOrNull(OVERALL_ENRICH_TIMEOUT_MS) {
                        fetchDeezerRelatedArtists(cleanArtist = cleanArtist)
                    }?.also { fetched ->
                        if (fetched.isNotEmpty()) {
                            putCachedRelatedArtists(artistCacheKey, fetched)
                        }
                    }.orEmpty()
                }
            }
            itunesDeferred.await() to deezerDeferred.await()
        }

        EnrichedTrackMetadata(
            primaryGenre = trackInfo.primaryGenre ?: track.primaryGenre,
            releaseYear = trackInfo.releaseYear ?: track.releaseYear,
            relatedArtists = relatedArtists,
        )
    }

    private fun fetchItunesTrackInfo(cleanTitle: String, cleanArtist: String): TrackInfoMatch? {
        val term = listOf(cleanTitle, cleanArtist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()
        if (term.isBlank()) return null

        val encodedTerm = encodeQuery(term)
        val url = "${itunesBaseUrl.trimEnd('/')}/search?term=$encodedTerm&media=music&entity=song&limit=5"
        val body = executeGet(url) ?: return null
        val parsed = runCatching { json.decodeFromString<ItunesSearchResponse>(body) }.getOrNull()
            ?: return null
        if (parsed.results.isEmpty()) return TrackInfoMatch()

        val normTitle = normalizeForMatch(cleanTitle)
        val normArtist = normalizeForMatch(cleanArtist)
        val best = parsed.results.maxByOrNull { item ->
            var score = 0
            val itemTitle = normalizeForMatch(item.trackName.orEmpty())
            val itemArtist = normalizeForMatch(item.artistName.orEmpty())
            if (normTitle.isNotBlank() && itemTitle.isNotBlank()) {
                when {
                    itemTitle == normTitle -> score += 6
                    itemTitle.contains(normTitle) || normTitle.contains(itemTitle) -> score += 4
                }
            }
            if (normArtist.isNotBlank() && itemArtist.isNotBlank()) {
                when {
                    itemArtist == normArtist -> score += 6
                    itemArtist.contains(normArtist) || normArtist.contains(itemArtist) -> score += 4
                }
            }
            if (!item.primaryGenreName.isNullOrBlank()) score += 1
            if (parseReleaseYear(item.releaseDate) != null) score += 1
            score
        } ?: return TrackInfoMatch()

        // Guard against completely unrelated fallback hits when iTunes doesn't know the song
        val bestTitle = normalizeForMatch(best.trackName.orEmpty())
        val bestArtist = normalizeForMatch(best.artistName.orEmpty())
        val artistMatches = normArtist.isBlank() ||
            bestArtist.contains(normArtist) ||
            normArtist.contains(bestArtist)
        val titleMatches = normTitle.isBlank() ||
            bestTitle.contains(normTitle) ||
            normTitle.contains(bestTitle)
        if (!artistMatches && !titleMatches) {
            return TrackInfoMatch()
        }

        return TrackInfoMatch(
            primaryGenre = best.primaryGenreName?.trim()?.takeIf { it.isNotEmpty() },
            releaseYear = parseReleaseYear(best.releaseDate),
        )
    }

    private fun fetchDeezerRelatedArtists(cleanArtist: String): List<String> {
        val normSeedArtist = normalizeForMatch(cleanArtist)
        if (normSeedArtist.isBlank()) return emptyList()

        val encodedArtist = encodeQuery(cleanArtist)
        val searchUrl = "${deezerBaseUrl.trimEnd('/')}/search/artist?q=$encodedArtist&limit=5"
        val searchBody = executeGet(searchUrl) ?: return emptyList()
        val searchParsed = runCatching { json.decodeFromString<DeezerArtistSearchResponse>(searchBody) }
            .getOrNull()
            ?: return emptyList()

        val matchedArtist = searchParsed.data
            .filter { it.id > 0L && !it.name.isNullOrBlank() }
            .maxByOrNull { artist ->
                val normCand = normalizeForMatch(artist.name.orEmpty())
                when {
                    normCand == normSeedArtist -> 100
                    normCand.startsWith(normSeedArtist) || normSeedArtist.startsWith(normCand) -> 60
                    normCand.contains(normSeedArtist) || normSeedArtist.contains(normCand) -> 40
                    else -> 0
                } + if ((artist.nbFan ?: 0L) >= 10_000L) 5 else 0
            } ?: return emptyList()

        val matchedNorm = normalizeForMatch(matchedArtist.name.orEmpty())
        if (matchedNorm != normSeedArtist &&
            !matchedNorm.contains(normSeedArtist) &&
            !normSeedArtist.contains(matchedNorm)
        ) {
            return emptyList()
        }

        val relatedUrl = "${deezerBaseUrl.trimEnd('/')}/artist/${matchedArtist.id}/related?limit=$MAX_RELATED_ARTISTS"
        val relatedBody = executeGet(relatedUrl) ?: return emptyList()
        val relatedParsed = runCatching { json.decodeFromString<DeezerArtistSearchResponse>(relatedBody) }
            .getOrNull()
            ?: return emptyList()

        val seen = HashSet<String>().apply { add(normSeedArtist) }
        return relatedParsed.data
            .mapNotNull { it.name?.trim()?.takeIf { name -> name.length >= 2 } }
            .filter { name ->
                val key = normalizeForMatch(name)
                key.isNotBlank() && seen.add(key)
            }
            .take(MAX_RELATED_ARTISTS)
    }

    private fun executeGet(url: String): String? = try {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        fastClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()?.takeIf { it.isNotBlank() }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    }

    private fun getCachedTrackInfo(key: String): TrackInfoMatch? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = trackMetadataCache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            trackMetadataCache.remove(key)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedTrackInfo(key: String, value: TrackInfoMatch) {
        synchronized(cacheLock) {
            trackMetadataCache[key] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + TRACK_CACHE_TTL_MS,
            )
        }
    }

    private fun getCachedRelatedArtists(key: String): List<String>? = synchronized(cacheLock) {
        val now = clockMs()
        val entry = relatedArtistsCache[key] ?: return@synchronized null
        if (entry.expiresAtMs <= now) {
            relatedArtistsCache.remove(key)
            null
        } else {
            entry.value
        }
    }

    private fun putCachedRelatedArtists(key: String, value: List<String>) {
        synchronized(cacheLock) {
            relatedArtistsCache[key] = CachedEntry(
                value = value,
                expiresAtMs = clockMs() + ARTIST_CACHE_TTL_MS,
            )
        }
    }

    private fun parseReleaseYear(releaseDate: String?): Int? {
        if (releaseDate.isNullOrBlank()) return null
        val match = YEAR_PREFIX_REGEX.find(releaseDate.trim()) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 1950..2030 }
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun normalizeForMatch(value: String): String =
        value.lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    private data class TrackInfoMatch(
        val primaryGenre: String? = null,
        val releaseYear: Int? = null,
    )

    @Serializable
    private data class ItunesSearchResponse(
        val results: List<ItunesTrackItem> = emptyList(),
    )

    @Serializable
    private data class ItunesTrackItem(
        val trackName: String? = null,
        val artistName: String? = null,
        val primaryGenreName: String? = null,
        val releaseDate: String? = null,
    )

    @Serializable
    private data class DeezerArtistSearchResponse(
        val data: List<DeezerArtistItem> = emptyList(),
    )

    @Serializable
    private data class DeezerArtistItem(
        val id: Long = 0L,
        val name: String? = null,
        @SerialName("nb_fan")
        val nbFan: Long? = null,
    )

    private companion object {
        const val DEFAULT_ITUNES_BASE_URL = "https://itunes.apple.com"
        const val DEFAULT_DEEZER_BASE_URL = "https://api.deezer.com"
        const val USER_AGENT = "MOOD-Android/5.3.0"
        const val HTTP_TIMEOUT_MS = 2_000L
        const val CALL_TIMEOUT_MS = 2_300L
        const val OVERALL_ENRICH_TIMEOUT_MS = 2_500L
        const val MAX_RELATED_ARTISTS = 12
        const val MAX_TRACK_CACHE_ENTRIES = 300
        const val MAX_ARTIST_CACHE_ENTRIES = 200
        const val TRACK_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
        const val ARTIST_CACHE_TTL_MS = 12L * 60L * 60L * 1000L

        val YEAR_PREFIX_REGEX = Regex("^(\\d{4})\\b")
        val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
        val WHITESPACE_REGEX = Regex("\\s+")
    }
}
