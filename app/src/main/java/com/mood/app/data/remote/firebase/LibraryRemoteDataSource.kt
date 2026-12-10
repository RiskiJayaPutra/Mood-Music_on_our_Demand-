package com.mood.app.data.remote.firebase

import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Remote Firestore representation of a track listening affinity record for cross-device taste sync.
 */
data class RemoteTrackAffinity(
    val track: Track,
    val positivePlayCount: Int,
    val earlySkipCount: Int,
    val totalListenMs: Long,
    val lastPlayedAt: Long,
    val morningListenMs: Long = 0L,
    val afternoonListenMs: Long = 0L,
    val eveningListenMs: Long = 0L,
    val lateNightListenMs: Long = 0L,
)

/**
 * Remote library sync contract for liked tracks, user playlists, and listening affinities.
 */
interface LibraryRemoteDataSource {
    fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>>

    fun observePlaylists(userId: String): Flow<List<Playlist>>

    fun observePlaylistsWithTimestamps(userId: String): Flow<List<Pair<Playlist, Long>>> =
        observePlaylists(userId).map { playlists ->
            val baseTime = System.currentTimeMillis()
            playlists.mapIndexed { index, playlist -> playlist to (baseTime - index) }
        }

    suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long)

    suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long)

    suspend fun deletePlaylist(userId: String, playlistId: String)

    fun observeAffinities(userId: String): Flow<List<RemoteTrackAffinity>> = flowOf(emptyList())

    suspend fun upsertAffinity(userId: String, affinity: RemoteTrackAffinity) = Unit

    suspend fun upsertAffinitiesBatch(
        userId: String,
        affinities: List<RemoteTrackAffinity>,
    ) {
        affinities.forEach { upsertAffinity(userId, it) }
    }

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
