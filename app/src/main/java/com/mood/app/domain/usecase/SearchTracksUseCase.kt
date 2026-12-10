package com.mood.app.domain.usecase

import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PaginationTokenProvider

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

    suspend fun paged(
        query: String,
        mood: MoodCategory? = null,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<PagedResult<Track>> {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() && mood == null) {
            return Result.success(PagedResult(emptyList(), hasNextPage = false))
        }
        return invoke(
            query = trimmedQuery,
            mood = mood,
            page = page,
            pageSize = pageSize,
        ).map { items ->
            val tokenHasMore = (musicRepository as? PaginationTokenProvider)
                ?.hasMoreSearchTracks(trimmedQuery, mood, page)
            PagedResult(
                items = items,
                hasNextPage = tokenHasMore ?: (items.size >= pageSize),
            )
        }
    }
}
