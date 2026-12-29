package com.mood.app.domain.model

enum class ExternalPlaylistSource {
    SPOTIFY,
    YOUTUBE,
}

data class ExternalTrackSeed(
    val title: String,
    val artistName: String,
    val durationSec: Int = 0,
)

data class ExternalPlaylistSeed(
    val source: ExternalPlaylistSource,
    val title: String,
    val tracks: List<ExternalTrackSeed>,
    val resolvedTracks: List<Track> = emptyList(),
)

sealed interface PlaylistImportProgress {
    data object FetchingMetadata : PlaylistImportProgress

    data class MatchingTracks(
        val playlistTitle: String,
        val matchedCount: Int,
        val processedCount: Int,
        val totalCount: Int,
    ) : PlaylistImportProgress

    data class SavingPlaylist(
        val playlistTitle: String,
        val matchedCount: Int,
    ) : PlaylistImportProgress

    data class Completed(
        val playlistId: String,
        val playlistTitle: String,
        val matchedCount: Int,
        val totalCount: Int,
        val skippedCount: Int,
    ) : PlaylistImportProgress

    data class Failed(
        val message: String,
    ) : PlaylistImportProgress
}
