package com.mood.app.domain.repository

import com.mood.app.domain.model.FollowedArtist
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Contract for user-scoped library data: liked tracks, custom playlists, and playback history.
 */
interface LibraryRepository {
    fun observeLikedTracks(userId: String): Flow<List<Track>>

    fun observeLikedTrackIds(userId: String): Flow<Set<String>>

    fun observePlaylists(userId: String): Flow<List<Playlist>>

    fun observePlaylistDetail(userId: String, playlistId: String): Flow<Playlist?>

    fun observeHistory(userId: String): Flow<List<Track>>

    suspend fun toggleLike(userId: String, track: Track): Result<Boolean>

    /**
     * Idempotently marks [track] as liked without ever unliking an already-liked track.
     * Returns `true` if newly added, `false` if already present.
     */
    suspend fun ensureTrackLiked(userId: String, track: Track): Result<Boolean> =
        toggleLike(userId, track)

    suspend fun createPlaylist(
        userId: String,
        name: String,
        description: String = "",
    ): Result<Playlist>

    suspend fun renamePlaylist(
        userId: String,
        playlistId: String,
        newName: String,
    ): Result<Unit>

    suspend fun deletePlaylist(userId: String, playlistId: String): Result<Unit>

    suspend fun addTrackToPlaylist(
        userId: String,
        playlistId: String,
        track: Track,
    ): Result<Unit>

    suspend fun removeTrackFromPlaylist(
        userId: String,
        playlistId: String,
        trackId: String,
    ): Result<Unit>

    suspend fun reorderPlaylistTracks(
        userId: String,
        playlistId: String,
        fromIndex: Int,
        toIndex: Int,
    ): Result<Unit> = Result.success(Unit)

    suspend fun recordHistory(userId: String, track: Track)

    fun observeTrackAffinities(userId: String): Flow<List<TrackAffinity>> = flowOf(emptyList())

    fun observeAllTrackAffinities(userId: String): Flow<List<TrackAffinity>> =
        observeTrackAffinities(userId)

    suspend fun recordTrackOutcome(
        userId: String,
        track: Track,
        playedDurationMs: Long,
        isPositivePlay: Boolean,
        isEarlySkip: Boolean,
    ) = Unit

    fun observeRecentSearches(userId: String): Flow<List<String>> = flowOf(emptyList())

    suspend fun recordRecentSearch(userId: String, query: String) = Unit

    suspend fun deleteRecentSearch(userId: String, query: String) = Unit

    suspend fun clearRecentSearches(userId: String) = Unit

    suspend fun publishSharedPlaylist(
        ownerUid: String,
        ownerName: String?,
        playlist: Playlist,
    ): Result<String> = Result.failure(UnsupportedOperationException("Playlist sharing unavailable"))

    suspend fun fetchSharedPlaylist(shareId: String): Result<Playlist?> = Result.success(null)

    suspend fun importSharedPlaylist(
        userId: String,
        sharedPlaylist: Playlist,
    ): Result<Playlist> = Result.failure(UnsupportedOperationException("Playlist import unavailable"))

    suspend fun saveRemotePlaybackSession(userId: String, session: RemotePlaybackSession) = Unit

    suspend fun fetchRemotePlaybackSession(userId: String): RemotePlaybackSession? = null

    suspend fun getPersistedQueue(userId: String): List<Track> = emptyList()

    suspend fun replacePersistedQueue(userId: String, items: List<Track>) = Unit

    suspend fun savePersistedQueue(userId: String, items: List<Track>) =
        replacePersistedQueue(userId, items)

    suspend fun clearPersistedQueue(userId: String) = Unit

    fun observeFollowedArtists(userId: String): Flow<List<FollowedArtist>> = flowOf(emptyList())

    fun observeIsArtistFollowed(userId: String, artistName: String): Flow<Boolean> = flowOf(false)

    suspend fun toggleFollowArtist(
        userId: String,
        artistName: String,
        channelId: String? = null,
        avatarUrl: String? = null,
    ): Result<Boolean> = Result.success(false)

    suspend fun unfollowArtist(userId: String, artistKey: String): Result<Unit> = Result.success(Unit)

    suspend fun syncFromRemote(userId: String): Result<Unit>
}
