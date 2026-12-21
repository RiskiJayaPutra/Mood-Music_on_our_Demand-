package com.mood.app.domain.repository

import com.mood.app.domain.model.LyricTranslationResult
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * Contract for fetching and caching offline-capable lyrics and their translations/romanizations.
 */
interface LyricsRepository {
    fun observeLyrics(track: Track): Flow<LyricsState>

    suspend fun getOrFetchTranslation(
        trackId: String,
        lines: List<String>,
        targetLang: String = LyricTranslationResult.DEFAULT_TARGET_LANG,
    ): Result<LyricTranslationResult> =
        Result.failure(UnsupportedOperationException("Lyric translation unavailable"))
}
