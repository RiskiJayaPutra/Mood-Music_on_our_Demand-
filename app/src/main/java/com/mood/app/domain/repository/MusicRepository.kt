package com.mood.app.domain.repository

import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.CandidateProvenance
import com.mood.app.domain.recommendation.EnrichedTrackMetadata

/**
 * Related candidate tracks together with their retrieval provenance, 0-based source ranks,
 * and optional external music-graph metadata for the seed track.
 */
data class RelatedTrackBundle(
    val tracks: List<Track>,
    val provenance: Map<String, CandidateProvenance> = emptyMap(),
    val sourceRank: Map<String, Int> = emptyMap(),
    val seedMetadata: EnrichedTrackMetadata? = null,
)

/**
 * Optional capability implemented by real cursor/token-backed repositories to expose whether
 * the underlying remote source has a valid next-page continuation token after filtering.
 */
interface PaginationTokenProvider {
    fun hasMoreTracksForMood(mood: MoodCategory, page: Int): Boolean?
    fun hasMoreSearchTracks(query: String, mood: MoodCategory? = null, page: Int = 0): Boolean?
    fun hasMoreSearchPlaylists(query: String, mood: MoodCategory? = null, page: Int = 0): Boolean? = null
    fun hasMoreSearchArtists(query: String, page: Int = 0): Boolean? = null
}

/**
 * Contract for discovering and searching remote music tracks and curated playlists.
 */
interface MusicRepository {
    suspend fun getTracksByMood(
        mood: MoodCategory,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Track>>

    suspend fun getTracksByMoodPaged(
        mood: MoodCategory,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<PagedResult<Track>> = getTracksByMood(mood, page, pageSize).map { items ->
        PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }

    suspend fun getTrendingTracks(
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Track>>

    suspend fun searchTracks(
        query: String,
        mood: MoodCategory? = null,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Track>>

    suspend fun searchTracksPaged(
        query: String,
        mood: MoodCategory? = null,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<PagedResult<Track>> = searchTracks(query, mood, page, pageSize).map { items ->
        PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }

    suspend fun searchTracksByLyrics(
        lyricSnippet: String,
        limit: Int = 20,
    ): Result<List<Track>> = Result.success(emptyList())

    suspend fun searchPlaylists(
        query: String,
        mood: MoodCategory? = null,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Playlist>> = Result.success(emptyList())

    suspend fun searchPlaylistsPaged(
        query: String,
        mood: MoodCategory? = null,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<PagedResult<Playlist>> = searchPlaylists(query, mood, page, pageSize).map { items ->
        PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }

    suspend fun searchArtists(
        query: String,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<ArtistSummary>> = Result.success(emptyList())

    suspend fun searchArtistsPaged(
        query: String,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<PagedResult<ArtistSummary>> = searchArtists(query, page, pageSize).map { items ->
        PagedResult(items = items, hasNextPage = items.size >= pageSize)
    }

    suspend fun getSearchSuggestions(query: String): List<String> = emptyList()

    suspend fun getCuratedPlaylists(
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Playlist>>

    suspend fun getCuratedPlaylistDetail(playlistId: String): Result<Playlist>

    suspend fun getRelatedTracks(track: Track, limit: Int = 20): Result<List<Track>> =
        Result.success(emptyList())

    suspend fun getRelatedTrackBundle(
        track: Track,
        tasteSeedTracks: List<Track> = emptyList(),
        limit: Int = 24,
    ): Result<RelatedTrackBundle> = getRelatedTracks(track, limit).map { list ->
        RelatedTrackBundle(tracks = list)
    }

    suspend fun getTrackById(trackId: String): Result<Track?> = Result.success(null)

    suspend fun getArtistDetail(
        artistName: String,
        channelId: String? = null,
    ): Result<ArtistDetail?> = Result.success(null)

    suspend fun getArtistAvatarUrl(
        artistName: String,
        channelId: String? = null,
    ): Result<String?> = Result.success(null)

    suspend fun getAlbumDetail(
        albumId: String,
        albumTitle: String,
        artistName: String,
    ): Result<AlbumDetail?> = Result.success(null)
}
