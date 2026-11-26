package com.mood.app.data.remote.jamendo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Envelope returned by all Jamendo API v3.0 endpoints.
 */
@Serializable
data class JamendoResponse<T>(
    val headers: JamendoHeadersDto = JamendoHeadersDto(),
    val results: List<T> = emptyList(),
)

/**
 * Metadata header included in every Jamendo API v3.0 response.
 */
@Serializable
data class JamendoHeadersDto(
    val status: String = "",
    val code: Int = 0,
    @SerialName("error_message")
    val errorMessage: String = "",
    @SerialName("results_count")
    val resultsCount: Int = 0,
)

/**
 * Track payload returned by Jamendo `/tracks/` and `/playlists/tracks/`.
 */
@Serializable
data class JamendoTrackDto(
    val id: String = "",
    val name: String = "",
    val duration: Int = 0,
    @SerialName("artist_name")
    val artistName: String = "",
    @SerialName("album_name")
    val albumName: String = "",
    @SerialName("album_id")
    val albumId: String = "",
    @SerialName("album_image")
    val albumImage: String = "",
    val image: String = "",
    val audio: String = "",
    val audiodownload: String? = null,
    @SerialName("audiodownload_allowed")
    val audiodownloadAllowed: Boolean = false,
)

/**
 * Playlist summary payload returned by Jamendo `/playlists/`.
 */
@Serializable
data class JamendoPlaylistDto(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val image: String? = null,
    @SerialName("tracks_count")
    val tracksCount: Int = 0,
)

/**
 * Playlist detail payload with embedded tracks returned by Jamendo `/playlists/tracks/`.
 */
@Serializable
data class JamendoPlaylistTracksDto(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val image: String? = null,
    val tracks: List<JamendoTrackDto> = emptyList(),
)
