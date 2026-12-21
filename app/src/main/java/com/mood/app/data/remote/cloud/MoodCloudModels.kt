package com.mood.app.data.remote.cloud

import com.mood.app.BuildConfig
import kotlinx.serialization.Serializable

/**
 * Runtime configuration for the optional MOOD Hybrid Cloud API client.
 *
 * Production URLs MUST use `https://`. Cleartext `http://` is strictly restricted to
 * local loopback hosts (`127.0.0.1`, `localhost`, `[::1]`) for automated integration tests.
 * When blank or invalid, [isEnabled] is `false` and the client performs zero network I/O.
 */
data class MoodCloudConfig(
    val baseUrl: String = BuildConfig.MOOD_CLOUD_API_URL,
) {
    val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/')

    val isEnabled: Boolean
        get() = isAllowedCloudBaseUrl(normalizedBaseUrl)

    companion object {
        internal fun isAllowedCloudBaseUrl(url: String): Boolean {
            if (url.isBlank()) return false
            if (url.startsWith("https://", ignoreCase = true)) {
                return url.length > "https://".length
            }
            return isLocalLoopbackHttpUrl(url)
        }

        internal fun isLocalLoopbackHttpUrl(url: String): Boolean {
            if (!url.startsWith("http://", ignoreCase = true)) return false
            val remainder = url.substring("http://".length)
            return hasLoopbackAuthority(remainder, "127.0.0.1") ||
                hasLoopbackAuthority(remainder, "localhost") ||
                hasLoopbackAuthority(remainder, "[::1]")
        }

        private fun hasLoopbackAuthority(remainder: String, host: String): Boolean {
            if (!remainder.startsWith(host, ignoreCase = true)) return false
            if (remainder.length == host.length) return true
            val delimiter = remainder[host.length]
            return delimiter == ':' || delimiter == '/'
        }
    }
}

/**
 * Supplies an optional Firebase Auth ID token for authenticated `/v1/...` requests.
 */
fun interface AuthTokenProvider {
    suspend fun getIdToken(): String?
}

/**
 * Supplies an optional Firebase App Check attestation token for `/v1/...` requests.
 */
fun interface AppCheckTokenProvider {
    suspend fun getAppCheckToken(): String?
}

/**
 * `GET /v1/config/client`
 */
@Serializable
data class ClientRemoteConfigDto(
    val minClientVersionCode: Int = 1,
    val streamFallbackEnabled: Boolean = true,
    val hybridRecommenderTimeoutMs: Long = 1_200L,
    val telemetryBatchMaxSize: Int = 100,
    val recommenderWeights: Map<String, Double> = emptyMap(),
)

/**
 * Single channel trust registry entry from `GET /v1/catalog/registry/delta`.
 */
@Serializable
data class ChannelTrustEntryDto(
    val channelId: String,
    val channelName: String = "",
    val trustTier: String,
    val isVerified: Boolean = false,
    val deleted: Boolean = false,
    val updatedAtMs: Long = 0L,
)

/**
 * `GET /v1/catalog/registry/delta?since=<epochMs>&limit=<int>` (200 OK payload).
 */
@Serializable
data class TrustRegistryDeltaResponse(
    val etag: String = "",
    val serverTimeMs: Long = 0L,
    val entries: List<ChannelTrustEntryDto> = emptyList(),
)

/**
 * Outcome of an ETag-aware trust registry delta fetch.
 */
sealed interface TrustDeltaResult {
    data class Updated(
        val etag: String,
        val serverTimeMs: Long,
        val entries: List<ChannelTrustEntryDto>,
    ) : TrustDeltaResult

    data class NotModified(
        val etag: String?,
    ) : TrustDeltaResult

    data class Unavailable(
        val reason: String,
    ) : TrustDeltaResult
}

typealias DeltaSyncResult = TrustDeltaResult

/**
 * `POST /v1/recommendations/next` request body.
 */
@Serializable
data class HybridRecommendRequest(
    val seedVideoId: String,
    val seedTitle: String,
    val seedArtist: String,
    val recentVideoIds: List<String> = emptyList(),
    val likedVideoIds: List<String> = emptyList(),
    val skippedVideoIds: List<String> = emptyList(),
    val localHour: Int,
    val limit: Int = 20,
)

/**
 * Single ranked recommendation candidate returned by `POST /v1/recommendations/next`.
 */
@Serializable
data class RecommendedTrackDto(
    val videoId: String,
    val title: String,
    val artistName: String,
    val albumName: String = "",
    val durationSec: Int = 0,
    val artworkUrl: String = "",
    val channelId: String? = null,
    val channelName: String = "",
    val trustTier: String = "OFFICIAL_ART_TRACK",
    val releaseYear: Int? = null,
    val score: Double = 0.0,
    val reason: String = "",
)

/**
 * `POST /v1/recommendations/next` response body.
 */
@Serializable
data class HybridRecommendResponse(
    val strategy: String = "hybrid",
    val candidates: List<RecommendedTrackDto> = emptyList(),
)

/**
 * Quality query enum for `GET /v1/streams/fallback/{videoId}?quality=AUTO|HIGH|DATA_SAVER`.
 */
enum class StreamFallbackQuality {
    AUTO,
    HIGH,
    DATA_SAVER,
}

/**
 * `GET /v1/streams/fallback/{videoId}` response body.
 */
@Serializable
data class StreamFallbackResponse(
    val videoId: String,
    val streamUrl: String,
    val mimeType: String = "audio/mp4",
    val bitrateKbps: Int = 128,
    val loudnessDb: Double? = null,
    val expiresAtMs: Long = 0L,
)

/**
 * `GET /v1/lyrics/{trackId}` response body.
 */
@Serializable
data class CloudLyricsResponse(
    val trackId: String,
    val syncedLrc: String? = null,
    val plainLyrics: String? = null,
    val isInstrumental: Boolean = false,
    val communityOffsetMs: Int = 0,
    val offsetVoteCount: Int = 0,
)

/**
 * `PUT /v1/lyrics/{trackId}/offset` request body.
 */
@Serializable
data class CloudLyricsOffsetRequest(
    val offsetMs: Int,
)

/**
 * `PUT /v1/lyrics/{trackId}/offset` response body.
 */
@Serializable
data class CloudLyricsOffsetResponse(
    val trackId: String,
    val communityOffsetMs: Int = 0,
    val offsetVoteCount: Int = 0,
)

/**
 * `GET /v1/lyrics/{trackId}/translation?lang=id` response body.
 */
@Serializable
data class CloudSharedLyricTranslationDto(
    val trackId: String = "",
    val targetLang: String = "id",
    val sourceLang: String = "auto",
    val translatedLines: List<String> = emptyList(),
    val romanizedLines: List<String> = emptyList(),
)

/**
 * `PUT /v1/lyrics/{trackId}/translation` request body.
 */
@Serializable
data class CloudSharedLyricTranslationRequest(
    val targetLang: String = "id",
    val sourceLang: String = "auto",
    val translatedLines: List<String>,
    val romanizedLines: List<String> = emptyList(),
)

/**
 * Single telemetry event uploaded in `POST /v1/events/playback/batch`.
 */
@Serializable
data class PlaybackEventDto(
    val eventId: String,
    val videoId: String,
    val title: String = "",
    val artistName: String = "",
    val channelId: String = "",
    val playedMs: Long = 0L,
    val durationMs: Long = 0L,
    val localHour: Int = 0,
    val outcome: String = "COMPLETED",
    val playedAtMs: Long = 0L,
)

/**
 * `POST /v1/events/playback/batch` request body.
 */
@Serializable
data class PlaybackEventBatchRequest(
    val events: List<PlaybackEventDto>,
)

/**
 * `POST /v1/events/playback/batch` response body.
 */
@Serializable
data class PlaybackEventBatchResponse(
    val acceptedCount: Int = 0,
    val duplicateSkippedCount: Int = 0,
    val replayed: Boolean = false,
)

/**
 * Supported summary windows for `GET /v1/insights/summary?window=30d|365d|all`.
 */
enum class CloudInsightsWindow(val queryValue: String) {
    DAYS_30("30d"),
    DAYS_365("365d"),
    ALL("all"),
}

@Serializable
data class CloudArtistStatDto(
    val artistName: String,
    val playCount: Int = 0,
    val listeningMinutes: Long = 0L,
)

@Serializable
data class CloudTrackStatDto(
    val videoId: String,
    val title: String,
    val artistName: String = "",
    val playCount: Int = 0,
    val listeningMinutes: Long = 0L,
)

/**
 * `GET /v1/insights/summary?window=30d|365d|all` response body.
 */
@Serializable
data class CloudInsightsSummaryResponse(
    val window: String = "30d",
    val totalListeningMinutes: Long = 0L,
    val totalPlays: Int = 0,
    val peakTimeBucket: String = "",
    val topArtists: List<CloudArtistStatDto> = emptyList(),
    val topTracks: List<CloudTrackStatDto> = emptyList(),
    val timeDistribution: Map<String, Long> = emptyMap(),
)
