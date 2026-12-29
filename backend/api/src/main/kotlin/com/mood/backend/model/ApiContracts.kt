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

// 11. MOOD Jam (Real-Time Listening Party - v6.0)
@Serializable
data class JamTrackDto(
    val videoId: String,
    val title: String,
    val artistName: String,
    val artworkUrl: String = "",
    val durationSec: Int = 0
)

@Serializable
data class JamParticipantDto(
    val userId: String,
    val displayName: String,
    val isHost: Boolean,
    val joinedAtMs: Long
)

@Serializable
data class JamRoomSnapshot(
    val roomCode: String,
    val hostUserId: String,
    val hostDisplayName: String,
    val currentTrack: JamTrackDto? = null,
    val queue: List<JamTrackDto> = emptyList(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val updatedAtMs: Long,
    val revision: Long,
    val participants: List<JamParticipantDto>
)

@Serializable
data class CreateJamRoomRequest(
    val displayName: String = "MOOD Listener",
    val initialTrack: JamTrackDto? = null
)

@Serializable
data class JoinJamRoomRequest(
    val displayName: String = "MOOD Listener"
)

@Serializable
data class JamActionRequest(
    val action: String,
    val positionMs: Long? = null,
    val track: JamTrackDto? = null
)

// 12. Universal Shared Playlist Link (v6.0)
@Serializable
data class SharedPlaylistTrackDto(
    val videoId: String,
    val title: String,
    val artistName: String,
    val albumName: String = "",
    val durationSec: Int = 0,
    val artworkUrl: String = ""
)

@Serializable
data class CreateSharedPlaylistRequest(
    val title: String,
    val creatorName: String = "MOOD Listener",
    val description: String = "",
    val tracks: List<SharedPlaylistTrackDto>
)

@Serializable
data class SharedPlaylistResponse(
    val shareId: String,
    val title: String,
    val creatorName: String,
    val description: String = "",
    val trackCount: Int,
    val tracks: List<SharedPlaylistTrackDto>,
    val createdAtMs: Long,
    val shareUrl: String,
    val deepLink: String
)

object ApiValidation {
    val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,16}$")
    val TRACK_ID_REGEX = Regex("^[A-Za-z0-9_:-]{4,64}$")
    val IDEMPOTENCY_KEY_REGEX = Regex("^[A-Za-z0-9_.:-]{8,128}$")
    val TARGET_LANGUAGE_REGEX = Regex("^[a-z]{2,3}(-[a-z0-9]{2,4})?$")
    val SOURCE_LANGUAGE_REGEX = Regex("^[a-z]{2,3}(-[a-z0-9]{2,4})?$|^auto$")
    val JAM_ROOM_CODE_REGEX = Regex("^[A-Z0-9]{6}$")
    val SHARE_ID_REGEX = Regex("^[A-Za-z0-9_-]{8,16}$")

    const val MAX_LYRIC_TRANSLATION_LINE_CHARS = 500
    const val MAX_LYRIC_TRANSLATION_TOTAL_CHARS = 64_000
    const val MAX_SHARED_PLAYLIST_TRACKS = 100

    val OFFICIAL_TRUST_TIERS = setOf("OFFICIAL_ART_TRACK", "OFFICIAL_CHANNEL")
    val ALLOWED_QUALITIES = setOf("AUTO", "HIGH", "DATA_SAVER")
    val ALLOWED_OUTCOMES = setOf("COMPLETED", "POSITIVE", "EARLY_SKIP", "PARTIAL")
    val ALLOWED_INSIGHT_WINDOWS = setOf("30d", "365d", "all")
    val ALLOWED_JAM_ACTIONS = setOf("PLAY", "PAUSE", "SEEK", "SET_TRACK", "ADD_QUEUE", "NEXT")
    val HOST_ONLY_JAM_ACTIONS = setOf("PLAY", "PAUSE", "SEEK", "SET_TRACK", "NEXT")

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

    fun requireValidJamRoomCode(rawCode: String?): String {
        val normalized = rawCode?.trim()?.uppercase()
        if (normalized == null || !JAM_ROOM_CODE_REGEX.matches(normalized)) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Invalid Jam room code format",
                details = mapOf("code" to "Must be 6 uppercase alphanumeric characters")
            )
        }
        return normalized
    }

    fun requireValidShareId(rawShareId: String?): String {
        val trimmed = rawShareId?.trim()
        if (trimmed == null || !SHARE_ID_REGEX.matches(trimmed)) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Invalid shareId format",
                details = mapOf("shareId" to "Must match ^[A-Za-z0-9_-]{8,16}$")
            )
        }
        return trimmed
    }
}
