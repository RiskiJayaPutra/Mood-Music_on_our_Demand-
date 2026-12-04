package com.mood.app.domain.model

/**
 * Origin of a playlist.
 */
enum class PlaylistSource {
    REMOTE_JAMENDO,
    USER_LIBRARY,
    SHARED_SNAPSHOT,
}

/**
 * Domain model representing either a curated remote playlist or a user-owned playlist.
 */
data class Playlist(
    val id: String,
    val name: String,
    val description: String,
    val artworkUrl: String?,
    val source: PlaylistSource,
    val tracks: List<Track>,
    val trackCount: Int,
)
