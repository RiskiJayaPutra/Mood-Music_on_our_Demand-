package com.mood.app.domain.model

/**
 * Playback & queue actions supported in a MOOD Jam real-time listening party.
 */
enum class JamActionType {
    PLAY,
    PAUSE,
    SEEK,
    SET_TRACK,
    ADD_QUEUE,
    NEXT,
}

/**
 * Lightweight track descriptor synchronized across Jam participants.
 */
data class JamTrack(
    val videoId: String,
    val title: String,
    val artistName: String,
    val artworkUrl: String = "",
    val durationSec: Int = 0,
)

/**
 * Participant currently connected to a MOOD Jam room.
 */
data class JamParticipant(
    val userId: String,
    val displayName: String,
    val isHost: Boolean,
    val joinedAtMs: Long,
)

/**
 * Authoritative room state snapshot emitted by the MOOD Jam backend.
 */
data class JamRoomState(
    val roomCode: String,
    val hostUserId: String,
    val hostDisplayName: String,
    val currentTrack: JamTrack?,
    val queue: List<JamTrack>,
    val isPlaying: Boolean,
    val positionMs: Long,
    val updatedAtMs: Long,
    val revision: Long,
    val participants: List<JamParticipant>,
)

/**
 * Shareable link metadata returned when publishing a playlist snapshot.
 */
data class SharedPlaylistLink(
    val shareId: String,
    val title: String,
    val creatorName: String,
    val trackCount: Int,
    val shareUrl: String,
    val deepLink: String,
    val createdAtMs: Long,
)

/**
 * Full shared playlist payload fetched for deep-link import into MOOD.
 */
data class SharedPlaylistSnapshot(
    val shareId: String,
    val title: String,
    val creatorName: String,
    val description: String,
    val tracks: List<Track>,
    val createdAtMs: Long,
    val shareUrl: String,
    val deepLink: String,
)
