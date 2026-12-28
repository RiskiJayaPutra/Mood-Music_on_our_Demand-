package com.mood.app.data.remote.lyrics

import com.mood.app.data.remote.awaitCancellableResponse
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackLyrics
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class LrcLibTrackDto(
    val id: Long = 0L,
    val trackName: String = "",
    val artistName: String = "",
    val duration: Double = 0.0,
    val instrumental: Boolean = false,
    @SerialName("plainLyrics")
    val plainLyrics: String? = null,
    @SerialName("syncedLyrics")
    val syncedLyrics: String? = null,
)

/**
 * Abstraction for fetching synchronized or plain lyrics for a track from LRCLIB.
 */
interface LrcLibClient {
    suspend fun fetchLyrics(track: Track): LrcLibResponse?
}

data class LrcLibResponse(
    val syncedLrc: String?,
    val plainLyrics: String?,
    val isInstrumental: Boolean,
) {
    fun toDomain(trackId: String): TrackLyrics = TrackLyrics(
        trackId = trackId,
        syncedLines = LrcParser.parseSyncedLyrics(syncedLrc),
        plainLyrics = plainLyrics?.takeIf { it.isNotBlank() },
        isInstrumental = isInstrumental,
    )
}

/**
 * HTTP client for the public LRCLIB lyrics API (`https://lrclib.net`), cleaning YouTube Music
 * metadata noise and falling back cleanly from exact `/api/get` to fuzzy `/api/search`.
 */
@Singleton
class OkHttpLrcLibClient @Inject constructor(
    @param:MediaOkHttpClient private val okHttpClient: OkHttpClient,
    private val json: Json,
) : LrcLibClient {

    private val lrcHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .callTimeout(LRCLIB_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }

    override suspend fun fetchLyrics(track: Track): LrcLibResponse? = withContext(Dispatchers.IO) {
        val (cleanTitle, cleanArtist) = LrcParser.cleanTrackQuery(track.title, track.artistName)
        if (cleanTitle.isBlank()) return@withContext null

        val exact = requestExact(cleanTitle, cleanArtist, track.durationSec)
        if (exact != null && exact.hasUsableContent()) {
            return@withContext exact.downgradeSyncedIfDurationDrifted(track.durationSec).toResponse()
        }

        val candidates = requestSearch(cleanTitle, cleanArtist)
        val best = selectBestSearchMatch(
            results = candidates,
            cleanTitle = cleanTitle,
            cleanArtist = cleanArtist,
            targetDurationSec = track.durationSec,
        )
        if (best != null && best.hasUsableContent()) {
            return@withContext best.toResponse()
        }

        // Multi-step fallback: when (cleanTitle, cleanArtist) returns no valid match, retry with
        // title-only search strictly filtered through selectBestSearchMatch.
        if (cleanArtist.isNotBlank()) {
            val titleOnlyCandidates = requestSearch(cleanTitle, "")
            val fallbackBest = selectBestSearchMatch(
                results = titleOnlyCandidates,
                cleanTitle = cleanTitle,
                cleanArtist = cleanArtist,
                targetDurationSec = track.durationSec,
            )
            if (fallbackBest != null && fallbackBest.hasUsableContent()) {
                return@withContext fallbackBest.toResponse()
            }
        }

        null
    }

    private suspend fun requestExact(
        title: String,
        artist: String,
        durationSec: Int,
    ): LrcLibTrackDto? {
        val urlBuilder = "${BASE_URL}get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
        if (durationSec > 0) {
            urlBuilder.addQueryParameter("duration", durationSec.toString())
        }
        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        lrcHttpClient.newCall(request).awaitCancellableResponse().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) {
                throw IOException("LRCLIB exact lookup failed with HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            return json.decodeFromString(LrcLibTrackDto.serializer(), body)
        }
    }

    private suspend fun requestSearch(title: String, artist: String): List<LrcLibTrackDto> {
        val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        val url = "${BASE_URL}search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        lrcHttpClient.newCall(request).awaitCancellableResponse().use { response ->
            if (!response.isSuccessful) {
                throw IOException("LRCLIB search failed with HTTP ${response.code}")
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return json.decodeFromString<List<LrcLibTrackDto>>(body)
        }
    }

    internal fun selectBestSearchMatch(
        candidates: List<LrcLibTrackDto>,
        targetDurationSec: Int,
    ): LrcLibTrackDto? = selectBestSearchMatch(
        results = candidates,
        cleanTitle = "",
        cleanArtist = "",
        targetDurationSec = targetDurationSec,
    )

    /**
     * Selects the best LRCLIB search candidate using normalized token-overlap similarity for title
     * (`0.0..1.0`) and artist (`0.0..1.0`) plus duration closeness (`0.0..1.0`).
     *
     * - Rejects candidates with title similarity `< 0.50` when [cleanTitle] is provided.
     * - Only retains/prefers `syncedLyrics` when `targetDurationSec <= 0` or
     *   `abs(candidate.duration - targetDurationSec) <= 8` seconds; otherwise downgrades synced
     *   lyrics to plain lyrics so out-of-sync timestamps never drift wildly in the UI.
     */
    fun selectBestSearchMatch(
        results: List<LrcLibTrackDto>,
        cleanTitle: String,
        cleanArtist: String,
        targetDurationSec: Int,
    ): LrcLibTrackDto? {
        val hasTitleQuery = cleanTitle.isNotBlank()
        val hasArtistQuery = cleanArtist.isNotBlank()

        val scored = results.asSequence()
            .filter { it.hasUsableContent() }
            .mapNotNull { candidate ->
                val titleSim = if (hasTitleQuery) {
                    tokenOverlapSimilarity(cleanTitle, candidate.trackName)
                } else {
                    1.0
                }
                if (hasTitleQuery && titleSim < MIN_TITLE_SIMILARITY) {
                    return@mapNotNull null
                }

                val artistSim = if (hasArtistQuery) {
                    tokenOverlapSimilarity(cleanArtist, candidate.artistName)
                } else {
                    0.5
                }

                val hasDurationComparison = targetDurationSec > 0 && candidate.duration > 0.0
                val durationDiff = if (hasDurationComparison) {
                    abs(candidate.duration - targetDurationSec.toDouble())
                } else {
                    0.0
                }
                val durationScore = if (hasDurationComparison) {
                    (1.0 - (durationDiff / DURATION_SCORE_WINDOW_SEC).coerceAtMost(1.0)).coerceIn(0.0, 1.0)
                } else {
                    0.5
                }

                val syncWithinTolerance = !candidate.syncedLyrics.isNullOrBlank() &&
                    (!hasDurationComparison || durationDiff <= MAX_SYNC_DURATION_DRIFT_SEC)
                val syncBonus = if (syncWithinTolerance) SYNC_TOLERANCE_BONUS else 0.0

                val totalScore = (titleSim * 0.50) +
                    (artistSim * 0.25) +
                    (durationScore * 0.25) +
                    syncBonus

                candidate to totalScore
            }
            .maxByOrNull { (_, score) -> score }
            ?.first
            ?: return null

        return scored.downgradeSyncedIfDurationDrifted(targetDurationSec)
    }

    private fun LrcLibTrackDto.downgradeSyncedIfDurationDrifted(targetDurationSec: Int): LrcLibTrackDto {
        if (targetDurationSec <= 0 || duration <= 0.0 || syncedLyrics.isNullOrBlank()) {
            return this
        }
        if (abs(duration - targetDurationSec.toDouble()) <= MAX_SYNC_DURATION_DRIFT_SEC) {
            return this
        }
        val fallbackPlain = plainLyrics?.takeIf { it.isNotBlank() }
            ?: LrcParser.stripLrcTimestamps(syncedLyrics).takeIf { it.isNotBlank() }
        return copy(
            syncedLyrics = null,
            plainLyrics = fallbackPlain,
        )
    }

    private fun tokenOverlapSimilarity(expected: String, candidate: String): Double {
        val expectedTokens = normalizeSimilarityTokens(expected)
        val candidateTokens = normalizeSimilarityTokens(candidate)
        if (expectedTokens.isEmpty() || candidateTokens.isEmpty()) return 0.0
        val intersection = expectedTokens.count { it in candidateTokens }
        val union = (expectedTokens + candidateTokens).size
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    private fun normalizeSimilarityTokens(raw: String): Set<String> = raw
        .replace(BRACKETED_TAG_REGEX, " ")
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM_REGEX, " ")
        .split(" ")
        .filter { it.isNotBlank() }
        .toSet()

    private fun LrcLibTrackDto.hasUsableContent(): Boolean =
        instrumental || !syncedLyrics.isNullOrBlank() || !plainLyrics.isNullOrBlank()

    private fun LrcLibTrackDto.toResponse(): LrcLibResponse = LrcLibResponse(
        syncedLrc = syncedLyrics,
        plainLyrics = plainLyrics,
        isInstrumental = instrumental,
    )

    companion object {
        private const val BASE_URL = "https://lrclib.net/api/"
        private const val LRCLIB_CALL_TIMEOUT_SEC = 10L
        private const val USER_AGENT =
            "MOOD-Android/1.0 (https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-)"
        private const val MIN_TITLE_SIMILARITY = 0.50
        private const val MAX_SYNC_DURATION_DRIFT_SEC = 8.0
        private const val DURATION_SCORE_WINDOW_SEC = 30.0
        private const val SYNC_TOLERANCE_BONUS = 0.25
        private val BRACKETED_TAG_REGEX = Regex("\\s*[\\(\\[\\{][^\\)\\]\\}]*[\\)\\]\\}]")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    }
}

