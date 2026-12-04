package com.mood.app.data.remote.firebase

import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Remote Firestore representation of a track listening affinity record for cross-device taste sync.
 */
data class RemoteTrackAffinity(
    val track: Track,
    val positivePlayCount: Int,
    val earlySkipCount: Int,
    val totalListenMs: Long,
    val lastPlayedAt: Long,
)

/**
 * Remote library sync contract for liked tracks, user playlists, and listening affinities.
 */
interface LibraryRemoteDataSource {
    fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>>

    fun observePlaylists(userId: String): Flow<List<Playlist>>

    suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long)

    suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long)

    suspend fun deletePlaylist(userId: String, playlistId: String)

    fun observeAffinities(userId: String): Flow<List<RemoteTrackAffinity>> = flowOf(emptyList())

    suspend fun upsertAffinity(userId: String, affinity: RemoteTrackAffinity) = Unit

    suspend fun publishSharedPlaylist(
        ownerUid: String,
        ownerName: String?,
        playlist: Playlist,
        shareId: String,
        sharedAt: Long,
    ) = Unit

    suspend fun fetchSharedPlaylist(shareId: String): Playlist? = null

    suspend fun saveRemotePlaybackSession(userId: String, session: RemotePlaybackSession) = Unit

    suspend fun fetchRemotePlaybackSession(userId: String): RemotePlaybackSession? = null
}
