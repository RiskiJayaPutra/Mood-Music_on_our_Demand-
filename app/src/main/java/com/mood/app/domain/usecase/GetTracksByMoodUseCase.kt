package com.mood.app.domain.usecase

import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.MusicRepository

/**
 * Fetches paginated tracks matching a [MoodCategory].
 */
class GetTracksByMoodUseCase(
    private val musicRepository: MusicRepository,
) {
    suspend operator fun invoke(
        mood: MoodCategory,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Track>> {
        return musicRepository.getTracksByMood(
            mood = mood,
            page = page,
            pageSize = pageSize,
        )
    }
}
