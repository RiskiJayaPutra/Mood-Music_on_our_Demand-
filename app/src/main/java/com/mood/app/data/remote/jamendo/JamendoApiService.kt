package com.mood.app.data.remote.jamendo

import retrofit2.http.GET
import retrofit2.http.Query

/**
 * Retrofit contract for Jamendo API v3.0 discovery and playlist endpoints.
 */
interface JamendoApiService {

    @GET("tracks/")
    suspend fun getTracks(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
        @Query("fuzzytags") fuzzyTags: String? = null,
        @Query("order") order: String? = null,
        @Query("search") search: String? = null,
        @Query("audioformat") audioFormat: String = DEFAULT_AUDIO_FORMAT,
        @Query("include") include: String? = DEFAULT_TRACK_INCLUDE,
    ): JamendoResponse<JamendoTrackDto>

    @GET("playlists/")
    suspend fun getPlaylists(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
        @Query("order") order: String = DEFAULT_PLAYLIST_ORDER,
        @Query("namesearch") nameSearch: String? = null,
    ): JamendoResponse<JamendoPlaylistDto>

    @GET("playlists/tracks/")
    suspend fun getPlaylistTracks(
        @Query("id") id: String,
        @Query("audioformat") audioFormat: String = DEFAULT_AUDIO_FORMAT,
        @Query("limit") limit: Int = DEFAULT_PLAYLIST_TRACKS_LIMIT,
        @Query("offset") offset: Int = 0,
    ): JamendoResponse<JamendoPlaylistTracksDto>

    companion object {
        const val BASE_URL = "https://api.jamendo.com/v3.0/"
        const val DEFAULT_AUDIO_FORMAT = "mp32"
        const val DEFAULT_TRACK_INCLUDE = "musicinfo"
        const val DEFAULT_PLAYLIST_ORDER = "creationdate_desc"
        const val DEFAULT_PLAYLIST_TRACKS_LIMIT = 50
    }
}
