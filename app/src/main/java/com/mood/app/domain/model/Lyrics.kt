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
 * Raw cached or fetched lyric text bundle used for snippet search and confirmation across the
 * domain/data boundary without leaking Room entities into domain use cases.
 */
data class CachedLyricText(
    val trackId: String,
    val plainLyrics: String?,
    val syncedLrc: String?,
    val isInstrumental: Boolean = false,
)

/**
 * Cached or freshly fetched romanization + Indonesian translation aligned 1:1 with lyric lines.
 */
data class LyricTranslationResult(
    val trackId: String,
    val sourceLang: String,
    val targetLang: String = DEFAULT_TARGET_LANG,
    val translatedLines: List<String>,
    val romanizedLines: List<String>,
) {
    companion object {
        const val DEFAULT_TARGET_LANG = "id"
    }
}

/**
 * Display mode selector for the lyrics viewer in NowPlaying.
 */
enum class LyricDisplayMode(val label: String) {
    ORIGINAL("Asli"),
    ROMANIZED("Romaji"),
    TRANSLATED_ID("Terjemahan ID"),
    BOTH("Romaji + ID"),
}

/**
 * UI/repository state for loading and displaying a track's lyrics.
 */
sealed interface LyricsState {
    data object Loading : LyricsState
    data class Available(val lyrics: TrackLyrics) : LyricsState
    data object Unavailable : LyricsState
    data class Error(val message: String) : LyricsState
}
