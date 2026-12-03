package com.mood.app.domain.repository

import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * Contract for fetching and caching offline-capable lyrics for tracks.
 */
interface LyricsRepository {
    fun observeLyrics(track: Track): Flow<LyricsState>
}

