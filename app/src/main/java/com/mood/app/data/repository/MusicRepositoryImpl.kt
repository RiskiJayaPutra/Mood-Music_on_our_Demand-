package com.mood.app.data.repository

import com.mood.app.data.remote.youtube.YouTubeMusicClient
import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PaginationTokenProvider
import com.mood.app.domain.repository.RelatedTrackBundle
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * [MusicRepository] backed by YouTube / YouTube Music extraction via [YouTubeMusicClient].
 */
@Singleton
class MusicRepositoryImpl @Inject constructor(
    private val youTubeMusicClient: YouTubeMusicClient,
) : MusicRepository, PaginationTokenProvider {

    override suspend fun getTracksByMood(
        mood: MoodCategory,
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeCall {
        youTubeMusicClient.getTracksByMood(
            mood = mood,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun getTracksByMoodPaged(
        mood: MoodCategory,
        page: Int,
        pageSize: Int,
    ): Result<PagedResult<Track>> = safeCall {
        youTubeMusicClient.getTracksByMoodPaged(
            mood = mood,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override fun hasMoreTracksForMood(mood: MoodCategory, page: Int): Boolean? =
        youTubeMusicClient.hasMoreTracksForMood(mood, page.coerceAtLeast(0))

    override suspend fun getTrendingTracks(
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeCall {
        youTubeMusicClient.getTrendingTracks(
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun searchTracks(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): Result<List<Track>> = safeCall {
        youTubeMusicClient.searchTracks(
            query = query,
            mood = mood,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun searchTracksPaged(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): Result<PagedResult<Track>> = safeCall {
        youTubeMusicClient.searchTracksPaged(
            query = query,
            mood = mood,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun searchTracksByLyrics(
        lyricSnippet: String,
        limit: Int,
    ): Result<List<Track>> = safeCall {
        youTubeMusicClient.searchTracksByLyrics(
            lyricSnippet = lyricSnippet,
            limit = limit.coerceAtLeast(1),
        )
    }

    override fun hasMoreSearchTracks(query: String, mood: MoodCategory?, page: Int): Boolean? =
        youTubeMusicClient.hasMoreSearchTracks(query, mood, page.coerceAtLeast(0))

    override fun hasMoreSearchPlaylists(query: String, mood: MoodCategory?, page: Int): Boolean? =
        youTubeMusicClient.hasMoreSearchPlaylists(query, mood, page.coerceAtLeast(0))

    override fun hasMoreSearchArtists(query: String, page: Int): Boolean? =
        youTubeMusicClient.hasMoreSearchArtists(query, page.coerceAtLeast(0))

    override suspend fun searchPlaylists(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): Result<List<Playlist>> = safeCall {
        youTubeMusicClient.searchPlaylists(
            query = query,
            mood = mood,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun searchPlaylistsPaged(
        query: String,
        mood: MoodCategory?,
        page: Int,
        pageSize: Int,
    ): Result<PagedResult<Playlist>> = safeCall {
        youTubeMusicClient.searchPlaylistsPaged(
            query = query,
            mood = mood,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun searchArtists(
        query: String,
        page: Int,
        pageSize: Int,
    ): Result<List<ArtistSummary>> = safeCall {
        youTubeMusicClient.searchArtists(
            query = query,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun searchArtistsPaged(
        query: String,
        page: Int,
        pageSize: Int,
    ): Result<PagedResult<ArtistSummary>> = safeCall {
        youTubeMusicClient.searchArtistsPaged(
            query = query,
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun getSearchSuggestions(query: String): List<String> {
        val cleaned = query.trim()
        if (cleaned.length < 2) return emptyList()
        return try {
            youTubeMusicClient.getSearchSuggestions(cleaned)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override suspend fun getCuratedPlaylists(
        page: Int,
        pageSize: Int,
    ): Result<List<Playlist>> = safeCall {
        youTubeMusicClient.getCuratedPlaylists(
            page = page.coerceAtLeast(0),
            pageSize = pageSize.coerceAtLeast(1),
        )
    }

    override suspend fun getCuratedPlaylistDetail(playlistId: String): Result<Playlist> = safeCall {
        youTubeMusicClient.getCuratedPlaylistDetail(playlistId = playlistId)
    }

    override suspend fun getRelatedTracks(track: Track, limit: Int): Result<List<Track>> = safeCall {
        youTubeMusicClient.getRelatedTracks(
            track = track,
            limit = limit.coerceAtLeast(1),
        )
    }

    override suspend fun getRelatedTrackBundle(
        track: Track,
        tasteSeedTracks: List<Track>,
        limit: Int,
    ): Result<RelatedTrackBundle> = safeCall {
        youTubeMusicClient.getRelatedTrackBundle(
            track = track,
            tasteSeedTracks = tasteSeedTracks,
            limit = limit.coerceAtLeast(1),
        )
    }

    override suspend fun getTrackById(trackId: String): Result<Track?> = safeCall {
        youTubeMusicClient.getTrackById(trackId = trackId)
    }

    override suspend fun getArtistDetail(
        artistName: String,
        channelId: String?,
    ): Result<ArtistDetail?> = safeCall {
        youTubeMusicClient.getArtistDetail(artistName = artistName, channelId = channelId)
    }

    override suspend fun getArtistAvatarUrl(
        artistName: String,
        channelId: String?,
    ): Result<String?> = safeCall {
        youTubeMusicClient.getArtistAvatarUrl(artistName = artistName, channelId = channelId)
    }

    override suspend fun getAlbumDetail(
        albumId: String,
        albumTitle: String,
        artistName: String,
    ): Result<AlbumDetail?> = safeCall {
        youTubeMusicClient.getAlbumDetail(
            albumId = albumId,
            albumTitle = albumTitle,
            artistName = artistName,
        )
    }

    private inline fun <T> safeCall(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    private fun mapError(throwable: Throwable): AppError = when (throwable) {
        is AppError -> throwable
        is ReCaptchaException, is IOException -> AppError.NetworkError(throwable)
        is ExtractionException -> AppError.UnknownError(throwable)
        else -> AppError.UnknownError(throwable)
    }
}
