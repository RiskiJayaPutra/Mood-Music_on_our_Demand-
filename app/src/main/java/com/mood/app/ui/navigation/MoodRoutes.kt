package com.mood.app.ui.navigation

import kotlinx.serialization.Serializable

/** Type-safe Navigation Compose destinations for MOOD. */
sealed interface MoodRoute {
    @Serializable
    data object Auth : MoodRoute

    @Serializable
    data object Home : MoodRoute

    @Serializable
    data object Search : MoodRoute

    @Serializable
    data object Library : MoodRoute

    /**
     * @param source String form of [com.mood.app.domain.model.PlaylistSource] (`name`).
     */
    @Serializable
    data class PlaylistDetail(
        val playlistId: String,
        val source: String,
    ) : MoodRoute

    @Serializable
    data object NowPlaying : MoodRoute

    @Serializable
    data object Settings : MoodRoute

    @Serializable
    data object Insights : MoodRoute

    @Serializable
    data class ArtistDetail(
        val artistName: String,
        val channelId: String? = null,
    ) : MoodRoute

    @Serializable
    data class AlbumDetail(
        val albumId: String,
        val albumTitle: String,
        val artistName: String,
    ) : MoodRoute
}
