package com.mood.app.domain.model

/**
 * Pure domain representation of an album detail page and its ordered tracklist.
 */
data class AlbumDetail(
    val albumId: String,
    val title: String,
    val artistName: String,
    val artworkUrl: String?,
    val releaseYear: Int? = null,
    val tracks: List<Track> = emptyList(),
)

/**
 * Pure domain representation of a dedicated Artist Profile page with top tracks and albums.
 */
data class ArtistDetail(
    val artistName: String,
    val channelId: String? = null,
    val avatarUrl: String? = null,
    val subscriberCountText: String? = null,
    val topTracks: List<Track> = emptyList(),
    val albums: List<AlbumDetail> = emptyList(),
    val relatedArtists: List<ArtistSummary> = emptyList(),
)
