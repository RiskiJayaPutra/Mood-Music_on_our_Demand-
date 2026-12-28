package com.mood.backend.model

import kotlinx.serialization.Serializable

/**
 * Shared v1 API contracts for MOOD Cloud Backend v4.0.
 * Field names match Android MoodCloudModels.kt 1:1 (camelCase).
 */

@Serializable
data class APIError(
    val error: ErrorDetail
)

@Serializable
data class ErrorDetail(
    val code: String,
    val message: String,
    val details: Map<String, String>? = null
)

class ApiException(
    val statusCode: Int,
    val code: String,
    override val message: String,
    val details: Map<String, String>? = null
) : RuntimeException(message)

// 1. Health
@Serializable
data class HealthResponse(
    val status: String,
    val version: String,
    val timestamp: String
)

// 2. Client Config
@Serializable
data class RecommenderWeightsDto(
    val acoustic: Double,
    val coListening: Double,
    val era: Double,
    val diversity: Double
)

@Serializable
data class ClientConfigResponse(
    val minClientVersionCode: Int,
    val streamFallbackEnabled: Boolean,
    val hybridRecommenderTimeoutMs: Long,
    val telemetryBatchMaxSize: Int,
    val recommenderWeights: RecommenderWeightsDto
)

// 3. Trust Registry Delta
@Serializable
data class ChannelTrustEntryDto(
    val channelId: String,
    val channelName: String,
    val trustTier: String,
    val isVerified: Boolean,
    val deleted: Boolean,
    val updatedAtMs: Long
)

@Serializable
data class TrustRegistryDeltaResponse(
    val etag: String,
    val serverTimeMs: Long,
    val entries: List<ChannelTrustEntryDto>
)

// 4. Canonical Track Resolution
@Serializable
data class CanonicalTrackDto(
    val canonicalId: String,
    val primaryVideoId: String,
    val isrc: String? = null,
    val title: String,
    val artistName: String,
    val channelId: String,
    val trustTier: String,
    val releaseYear: Int? = null,
    val durationSec: Int,
    val loudnessLufs: Double? = null,
    val bpm: Double? = null,
    val energy: Double? = null,
    val valence: Double? = null
)

// 5. Hybrid Recommendations
@Serializable
data class HybridRecommendRequest(
    val seedVideoId: String,
    val seedTitle: String,
    val seedArtist: String,
    val recentVideoIds: List<String> = emptyList(),
    val likedVideoIds: List<String> = emptyList(),
    val skippedVideoIds: List<String> = emptyList(),
    val localHour: Int = 12,
    val limit: Int = 20
)

@Serializable
data class RecommendedTrackDto(
    val videoId: String,
    val title: String,
    val artistName: String,
    val channelId: String,
    val channelName: String,
    val trustTier: String,
    val releaseYear: Int? = null,
    val score: Double,
    val reason: String
)

@Serializable
data class HybridRecommendResponse(
    val strategy: String,
    val candidates: List<RecommendedTrackDto>
)

// 6. Stream Fallback
@Serializable
data class StreamFallbackResponse(
    val videoId: String,
    val streamUrl: String,
    val mimeType: String,
    val bitrateKbps: Int,
    val loudnessDb: Double? = null,
    val expiresAtMs: Long
)

// 7. Cloud Lyrics & Community Offset
@Serializable
data class CloudLyricsResponse(
    val trackId: String,
    val syncedLrc: String? = null,
    val plainLyrics: String? = null,
    val isInstrumental: Boolean = false,
    val communityOffsetMs: Int = 0,
    val offsetVoteCount: Int = 0
)

@Serializable
data class LyricsOffsetVoteRequest(
    val offsetMs: Int
)

// 7b. Shared Lyric Translation & Romanization Cache (v5.2)
@Serializable
data class SharedLyricTranslationDto(
    val trackId: String,
    val targetLang: String = "id",
    val sourceLang: String = "auto",
    val translatedLines: List<String>,
    val romanizedLines: List<String> = emptyList(),
)

@Serializable
data class SharedLyricTranslationUpsertRequest(
    val targetLang: String = "id",
    val sourceLang: String = "auto",
    val translatedLines: List<String>,
    val romanizedLines: List<String> = emptyList(),
)

// 10. Dynamic App Release & Remote Stream Itag Config (v5.2)
@Serializable
data class RemoteStreamConfigDto(
    val dataSaverItags: List<Int> = listOf(250, 140, 251, 141),
    val highQualityItags: List<Int> = listOf(251, 141, 140, 250),
)

@Serializable
data class AppReleaseResponse(
    val versionCode: Int,
    val versionName: String,
    val minRequiredVersionCode: Int = 1,
    val mandatory: Boolean = false,
    val title: String,
    val message: String,
    val releaseNotes: String = "",
    val downloadUrl: String,
    val apkUrl: String = "",
    val sha256: String = "",
    val streamConfig: RemoteStreamConfigDto = RemoteStreamConfigDto(),
)

// 8. Playback Telemetry Batch (Idempotent)
@Serializable
data class PlaybackEventDto(
    val eventId: String,
    val videoId: String,
    val title: String,
    val artistName: String,
    val channelId: String = "",
    val playedMs: Long,
    val durationMs: Long = 0L,
    val localHour: Int,
    val outcome: String,
    val playedAtMs: Long
)

@Serializable
data class PlaybackEventBatchRequest(
    val events: List<PlaybackEventDto>
)

@Serializable
data class PlaybackEventBatchResponse(
    val acceptedCount: Int,
    val duplicateSkippedCount: Int,
    val replayed: Boolean
)

// 9. Cloud Insights Summary
@Serializable
data class CloudArtistStatDto(
    val artistName: String,
    val playCount: Int,
    val listeningMinutes: Long
)

@Serializable
data class CloudTrackStatDto(
    val videoId: String,
    val title: String,
    val artistName: String,
    val playCount: Int,
    val listeningMinutes: Long
)

@Serializable
data class CloudInsightsSummaryResponse(
    val window: String,
    val totalListeningMinutes: Long,
    val totalPlays: Int,
    val peakTimeBucket: String,
    val topArtists: List<CloudArtistStatDto>,
    val topTracks: List<CloudTrackStatDto>,
    val timeDistribution: Map<String, Long>
)

object ApiValidation {
    val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,16}$")
    val TRACK_ID_REGEX = Regex("^[A-Za-z0-9_:-]{4,64}$")
    val IDEMPOTENCY_KEY_REGEX = Regex("^[A-Za-z0-9_.:-]{8,128}$")
    val TARGET_LANGUAGE_REGEX = Regex("^[a-z]{2,3}(-[a-z0-9]{2,4})?$")
    val SOURCE_LANGUAGE_REGEX = Regex("^[a-z]{2,3}(-[a-z0-9]{2,4})?$|^auto$")

    const val MAX_LYRIC_TRANSLATION_LINE_CHARS = 500
    const val MAX_LYRIC_TRANSLATION_TOTAL_CHARS = 64_000

    val OFFICIAL_TRUST_TIERS = setOf("OFFICIAL_ART_TRACK", "OFFICIAL_CHANNEL")
    val ALLOWED_QUALITIES = setOf("AUTO", "HIGH", "DATA_SAVER")
    val ALLOWED_OUTCOMES = setOf("COMPLETED", "POSITIVE", "EARLY_SKIP", "PARTIAL")
    val ALLOWED_INSIGHT_WINDOWS = setOf("30d", "365d", "all")

    fun requireValidVideoId(videoId: String?, fieldName: String = "videoId"): String {
        if (videoId == null || !VIDEO_ID_REGEX.matches(videoId)) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Invalid $fieldName format",
                details = mapOf(fieldName to "Must match ^[A-Za-z0-9_-]{6,16}$")
            )
        }
        return videoId
    }

    fun requireValidTrackId(trackId: String?): String {
        if (trackId == null || !TRACK_ID_REGEX.matches(trackId)) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Invalid trackId format",
                details = mapOf("trackId" to "Must match ^[A-Za-z0-9_:-]{4,64}$")
            )
        }
        return trackId
    }
}
