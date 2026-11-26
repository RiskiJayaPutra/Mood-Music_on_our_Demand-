package com.mood.app.domain.model

/**
 * Queue repeat modes supported by the audio player.
 */
enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

/**
 * Immutable snapshot of the active audio playback session.
 */
data class PlaybackState(
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val currentTrack: Track? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val errorMessage: String? = null,
)
