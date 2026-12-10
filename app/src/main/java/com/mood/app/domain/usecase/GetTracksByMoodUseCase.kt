package com.mood.app.domain.usecase

import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PaginationTokenProvider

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

    suspend fun paged(
        mood: MoodCategory,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<PagedResult<Track>> {
        return invoke(
            mood = mood,
            page = page,
            pageSize = pageSize,
        ).map { items ->
            val tokenHasMore = (musicRepository as? PaginationTokenProvider)
                ?.hasMoreTracksForMood(mood, page)
            PagedResult(
                items = items,
                hasNextPage = tokenHasMore ?: (items.size >= pageSize),
            )
        }
    }
}
