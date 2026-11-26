package com.mood.app.domain.usecase

import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.MusicRepository

/**
 * Searches tracks by trimmed query and optional [MoodCategory], avoiding empty network calls
 * when neither a query nor a mood filter is supplied.
 */
class SearchTracksUseCase(
    private val musicRepository: MusicRepository,
) {
    suspend operator fun invoke(
        query: String,
        mood: MoodCategory? = null,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Track>> {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() && mood == null) {
            return Result.success(emptyList())
        }
        return musicRepository.searchTracks(
            query = trimmedQuery,
            mood = mood,
            page = page,
            pageSize = pageSize,
        )
    }
}
