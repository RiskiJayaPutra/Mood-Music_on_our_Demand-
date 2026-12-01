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
        val offset = page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)
        val primary = apiService.getTracks(
            limit = pageSize,
            offset = offset,
            fuzzyTags = mood.jamendoTag,
            order = ORDER_POPULARITY_TOTAL,
        ).requireSuccessResults().map(mapper::toTrack)

        if (primary.isNotEmpty()) {
            primary
        } else {
            val playlistTracks = fetchTracksFromMatchingPlaylists(
                nameSearch = mood.jamendoTag,
                page = page,
                pageSize = pageSize,
            )
            playlistTracks.ifEmpty {
                apiService.getTracks(
                    limit = pageSize,
                    offset = offset,
                    order = ORDER_ID_DESC,
                ).requireSuccessResults().map(mapper::toTrack)
            }
        }
    }

    override suspend fun getTrendingTracks(
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeApiCall {
        val offset = page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)
        val primary = apiService.getTracks(
            limit = pageSize,
            offset = offset,
            order = ORDER_POPULARITY_WEEK,
        ).requireSuccessResults().map(mapper::toTrack)

        primary.ifEmpty {
            apiService.getTracks(
                limit = pageSize,
                offset = offset,
                order = ORDER_ID_DESC,
            ).requireSuccessResults().map(mapper::toTrack)
        }
    }

    override suspend fun searchTracks(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeApiCall {
        val trimmedQuery = query.trim().takeIf { it.isNotBlank() }
        val offset = page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)
        val primary = apiService.getTracks(
            limit = pageSize,
            offset = offset,
            fuzzyTags = mood?.jamendoTag,
            order = if (trimmedQuery != null) ORDER_RELEVANCE else ORDER_POPULARITY_TOTAL,
            search = trimmedQuery,
        ).requireSuccessResults().map(mapper::toTrack)

        if (primary.isNotEmpty()) {
            primary
        } else {
            val searchTerm = trimmedQuery ?: mood?.jamendoTag
            val playlistTracks = if (searchTerm != null) {
                fetchTracksFromMatchingPlaylists(
                    nameSearch = searchTerm,
                    page = page,
                    pageSize = pageSize,
                    queryFilter = trimmedQuery,
                )
            } else {
                emptyList()
            }
            if (playlistTracks.isNotEmpty() || trimmedQuery != null || mood == null) {
                playlistTracks
            } else {
                apiService.getTracks(
                    limit = pageSize,
                    offset = offset,
                    order = ORDER_ID_DESC,
                ).requireSuccessResults().map(mapper::toTrack)
            }
        }
    }

    override suspend fun getCuratedPlaylists(
        page: Int,
        pageSize: Int,
    ): Result<List<Playlist>> = safeApiCall {
        val response = apiService.getPlaylists(
            limit = pageSize,
            offset = page.coerceAtLeast(0) * pageSize.coerceAtLeast(1),
            order = ORDER_CREATION_DATE_DESC,
        )
        response.requireSuccessResults().map(mapper::toPlaylist)
    }

    private suspend fun fetchTracksFromMatchingPlaylists(
        nameSearch: String,
        page: Int,
        pageSize: Int,
        queryFilter: String? = null,
    ): List<Track> {
        val playlists = apiService.getPlaylists(
            limit = FALLBACK_PLAYLIST_FETCH_LIMIT,
            offset = page.coerceAtLeast(0) * FALLBACK_PLAYLIST_FETCH_LIMIT,
            order = ORDER_CREATION_DATE_DESC,
            nameSearch = nameSearch,
        ).requireSuccessResults()

        val collected = LinkedHashMap<String, Track>()
        for (playlist in playlists) {
            if (collected.size >= pageSize) break
            val detail = try {
                apiService.getPlaylistTracks(id = playlist.id)
                    .requireSuccessResults()
                    .firstOrNull()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            } ?: continue

            val playlistMatchesQuery = queryFilter == null ||
                playlist.name.contains(queryFilter, ignoreCase = true) ||
                detail.name.contains(queryFilter, ignoreCase = true)

            for (trackDto in detail.tracks) {
                val track = mapper.toTrack(trackDto)
                val matches = playlistMatchesQuery ||
                    track.title.contains(queryFilter.orEmpty(), ignoreCase = true) ||
                    track.artistName.contains(queryFilter.orEmpty(), ignoreCase = true) ||
                    track.albumName.contains(queryFilter.orEmpty(), ignoreCase = true)
                if (matches && track.streamUrl.isNotBlank()) {
                    collected.putIfAbsent(track.id, track)
                    if (collected.size >= pageSize) break
                }
            }
        }
        return collected.values.toList()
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
        const val ORDER_CREATION_DATE_DESC = "creationdate_desc"
        const val ORDER_ID_DESC = "id_desc"
        const val ORDER_RELEVANCE = "relevance"
        const val FALLBACK_PLAYLIST_FETCH_LIMIT = 4
    }
}
