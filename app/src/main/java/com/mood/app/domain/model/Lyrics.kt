package com.mood.app.domain.model

/**
 * A single time-stamped line in a synchronized LRC lyric sheet.
 */
data class LyricLine(
    val timestampMs: Long,
    val text: String,
)

/**
 * Domain lyrics bundle for a track supporting time-synced LRC lines, plain text fallback,
 * and explicit instrumental tracks.
 */
data class TrackLyrics(
    val trackId: String,
    val syncedLines: List<LyricLine>,
    val plainLyrics: String? = null,
    val isInstrumental: Boolean = false,
)

/**
 * UI/repository state for loading and displaying a track's lyrics.
 */
sealed interface LyricsState {
    data object Loading : LyricsState
    data class Available(val lyrics: TrackLyrics) : LyricsState
    data object Unavailable : LyricsState
    data class Error(val message: String) : LyricsState
}

