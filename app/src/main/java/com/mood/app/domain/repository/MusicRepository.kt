package com.mood.app.domain.repository

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track

/**
 * Contract for discovering and searching remote music tracks and curated playlists.
 */
interface MusicRepository {
    suspend fun getTracksByMood(
        mood: MoodCategory,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Track>>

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

    suspend fun searchPlaylists(
        query: String,
        mood: MoodCategory? = null,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Playlist>> = Result.success(emptyList())

    suspend fun searchArtists(
        query: String,
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<ArtistSummary>> = Result.success(emptyList())

    suspend fun getCuratedPlaylists(
        page: Int = 0,
        pageSize: Int = 20,
    ): Result<List<Playlist>>

    suspend fun getCuratedPlaylistDetail(playlistId: String): Result<Playlist>

    suspend fun getRelatedTracks(track: Track, limit: Int = 20): Result<List<Track>> =
        Result.success(emptyList())

    suspend fun getTrackById(trackId: String): Result<Track?> = Result.success(null)
}
