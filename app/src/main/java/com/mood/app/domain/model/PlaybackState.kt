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
 * 3-state shuffle mode:
 * - [OFF]: linear queue order
 * - [BALANCED]: artist-spaced, recency-weighted shuffle of the active queue
 * - [SMART]: balanced shuffle with context-matched fresh recommendations woven in
 */
enum class ShuffleMode {
    OFF,
    BALANCED,
    SMART,
}

/**
 * Sleep timer state controlling scheduled playback fade-out and pause.
 */
sealed interface SleepTimerState {
    data object Off : SleepTimerState

    data class Countdown(
        val remainingMs: Long,
        val totalDurationMs: Long,
    ) : SleepTimerState

    data class EndOfTrack(
        val trackId: String,
        val trackTitle: String,
    ) : SleepTimerState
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
    val shuffleMode: ShuffleMode = if (shuffleEnabled) ShuffleMode.BALANCED else ShuffleMode.OFF,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sleepTimer: SleepTimerState = SleepTimerState.Off,
    val recommendationSummary: String? = null,
    val smartInjectedTrackIds: Set<String> = emptySet(),
    val userQueuedTrackIds: Set<String> = emptySet(),
    val autoAppendedTrackIds: Set<String> = emptySet(),
    val upNextTuning: UpNextTuning = UpNextTuning.BALANCED,
    val isPreparingNextTrack: Boolean = false,
    val errorMessage: String? = null,
)
