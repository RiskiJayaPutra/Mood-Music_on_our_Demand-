package com.mood.app.data.repository

import com.mood.app.data.remote.jamendo.JamendoApiService
import com.mood.app.data.remote.jamendo.JamendoMapper
import com.mood.app.data.remote.jamendo.JamendoResponse
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.MusicRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * [MusicRepository] backed by Jamendo API v3.0.
 */
@Singleton
class MusicRepositoryImpl @Inject constructor(
    private val apiService: JamendoApiService,
    private val mapper: JamendoMapper,
) : MusicRepository {

    override suspend fun getTracksByMood(
        mood: MoodCategory,
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeApiCall {
        val response = apiService.getTracks(
            limit = pageSize,
            offset = page * pageSize,
            fuzzyTags = mood.jamendoTag,
            order = ORDER_POPULARITY_TOTAL,
        )
        response.requireSuccessResults().map(mapper::toTrack)
    }

    override suspend fun getTrendingTracks(
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeApiCall {
        val response = apiService.getTracks(
            limit = pageSize,
            offset = page * pageSize,
            order = ORDER_POPULARITY_WEEK,
        )
        response.requireSuccessResults().map(mapper::toTrack)
    }

    override suspend fun searchTracks(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeApiCall {
        val response = apiService.getTracks(
            limit = pageSize,
            offset = page * pageSize,
            fuzzyTags = mood?.jamendoTag,
            order = ORDER_POPULARITY_TOTAL,
            search = query.trim().takeIf { it.isNotBlank() },
        )
        response.requireSuccessResults().map(mapper::toTrack)
    }

    override suspend fun getCuratedPlaylists(
        page: Int,
        pageSize: Int,
    ): Result<List<Playlist>> = safeApiCall {
        val response = apiService.getPlaylists(
            limit = pageSize,
            offset = page * pageSize,
            order = ORDER_POPULARITY_TOTAL,
        )
        response.requireSuccessResults().map(mapper::toPlaylist)
    }

    override suspend fun getCuratedPlaylistDetail(playlistId: String): Result<Playlist> = safeApiCall {
        val response = apiService.getPlaylistTracks(id = playlistId)
        val playlistDto = response.requireSuccessResults().firstOrNull()
            ?: throw AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found"))
        mapper.toPlaylistDetail(playlistDto)
    }

    private inline fun <T> safeApiCall(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapper.mapError(t))
        }
    }

    private fun <T> JamendoResponse<T>.requireSuccessResults(): List<T> {
        if (headers.status.equals("failed", ignoreCase = true) || headers.code != 0) {
            throw IllegalStateException(
                headers.errorMessage.ifBlank { "Jamendo API error code ${headers.code}" },
            )
        }
        return results
    }

    private companion object {
        const val ORDER_POPULARITY_TOTAL = "popularity_total"
        const val ORDER_POPULARITY_WEEK = "popularity_week"
    }
}
