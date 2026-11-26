package com.mood.app.data.remote.firebase

import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * Remote library sync contract for liked tracks and user playlists.
 */
interface LibraryRemoteDataSource {
    fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>>

    fun observePlaylists(userId: String): Flow<List<Playlist>>

    suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long)

    suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long)

    suspend fun deletePlaylist(userId: String, playlistId: String)
}
