package com.mood.app.data.local.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * Room DAO for uid-partitioned liked tracks, user playlists, and playback history.
 */
@Dao
interface LibraryDao {

    @Query("SELECT * FROM liked_tracks WHERE userId = :userId ORDER BY likedAt DESC")
    fun observeLikedTracks(userId: String): Flow<List<LikedTrackEntity>>

    @Query("SELECT trackId FROM liked_tracks WHERE userId = :userId ORDER BY likedAt DESC")
    fun observeLikedTrackIds(userId: String): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM liked_tracks WHERE userId = :userId AND trackId = :trackId)")
    suspend fun isTrackLiked(userId: String, trackId: String): Boolean

    @Query("SELECT * FROM liked_tracks WHERE userId = :userId AND trackId = :trackId LIMIT 1")
    suspend fun getLikedTrack(userId: String, trackId: String): LikedTrackEntity?

    @Upsert
    suspend fun upsertLikedTrack(entity: LikedTrackEntity)

    @Upsert
    suspend fun upsertLikedTracks(items: List<LikedTrackEntity>)

    @Query("DELETE FROM liked_tracks WHERE userId = :userId AND trackId = :trackId")
    suspend fun deleteLikedTrack(userId: String, trackId: String)

    @Query("SELECT trackId FROM liked_tracks WHERE userId = :userId")
    suspend fun getLikedTrackIds(userId: String): List<String>

    @Query("DELETE FROM liked_tracks WHERE userId = :userId AND trackId IN (:trackIds)")
    suspend fun deleteLikedTracksByIds(userId: String, trackIds: List<String>)

    @Transaction
    suspend fun replaceLikedTracksForUser(userId: String, items: List<LikedTrackEntity>) {
        val normalized = items.map { item -> if (item.userId == userId) item else item.copy(userId = userId) }
        val incomingIds = normalized.mapTo(HashSet(normalized.size)) { it.trackId }
        val toRemove = getLikedTrackIds(userId).filterNot { id ->
            id in incomingIds || id.startsWith(Track.LOCAL_TRACK_ID_PREFIX)
        }
        if (toRemove.isNotEmpty()) {
            toRemove.chunked(500).forEach { chunk -> deleteLikedTracksByIds(userId, chunk) }
        }
        if (normalized.isNotEmpty()) {
            upsertLikedTracks(normalized)
        }
    }

    @Query("SELECT * FROM user_playlists WHERE userId = :userId ORDER BY updatedAt DESC")
    fun observePlaylists(userId: String): Flow<List<UserPlaylistEntity>>

    @Query("SELECT * FROM user_playlists WHERE userId = :userId AND playlistId = :playlistId LIMIT 1")
    fun observePlaylist(userId: String, playlistId: String): Flow<UserPlaylistEntity?>

    @Upsert
    suspend fun upsertPlaylist(entity: UserPlaylistEntity)

    @Upsert
    suspend fun upsertPlaylists(items: List<UserPlaylistEntity>)

    @Query("DELETE FROM user_playlists WHERE userId = :userId AND playlistId = :playlistId")
    suspend fun deletePlaylist(userId: String, playlistId: String)

    @Query("SELECT playlistId FROM user_playlists WHERE userId = :userId")
    suspend fun getPlaylistIds(userId: String): List<String>

    @Query("SELECT * FROM user_playlists WHERE userId = :userId")
    suspend fun getPlaylistsSnapshot(userId: String): List<UserPlaylistEntity>

    @Query("DELETE FROM user_playlists WHERE userId = :userId AND playlistId IN (:playlistIds)")
    suspend fun deletePlaylistsByIds(userId: String, playlistIds: List<String>)

    @Transaction
    suspend fun replacePlaylistsForUser(userId: String, items: List<UserPlaylistEntity>) {
        val normalized = items.map { item -> if (item.userId == userId) item else item.copy(userId = userId) }
        val incomingIds = normalized.mapTo(HashSet(normalized.size)) { it.playlistId }
        val toRemove = getPlaylistIds(userId).filterNot { it in incomingIds }
        if (toRemove.isNotEmpty()) {
            toRemove.chunked(500).forEach { chunk -> deletePlaylistsByIds(userId, chunk) }
        }
        if (normalized.isNotEmpty()) {
            upsertPlaylists(normalized)
        }
    }

    @Query("SELECT * FROM playback_history WHERE userId = :userId ORDER BY playedAt DESC LIMIT :limit")
    fun observeHistory(userId: String, limit: Int = 50): Flow<List<HistoryEntity>>

    @Upsert
    suspend fun upsertHistory(entity: HistoryEntity)

    @Query(
        "DELETE FROM playback_history WHERE userId = :userId AND trackId NOT IN " +
            "(SELECT trackId FROM playback_history WHERE userId = :userId ORDER BY playedAt DESC LIMIT :maxRows)",
    )
    suspend fun trimHistory(userId: String, maxRows: Int = 500)

    @Transaction
    suspend fun recordHistoryAndTrim(entity: HistoryEntity, maxRows: Int = 500) {
        upsertHistory(entity)
        trimHistory(userId = entity.userId, maxRows = maxRows)
    }

    @Query(
        "SELECT * FROM track_affinities WHERE userId = :userId " +
            "ORDER BY positivePlayCount DESC, lastPlayedAt DESC LIMIT :limit",
    )
    fun observeTrackAffinities(userId: String, limit: Int = 100): Flow<List<TrackAffinityEntity>>

    @Query(
        """
        SELECT * FROM track_affinities
        WHERE userId = :userId
        ORDER BY CASE WHEN earlySkipCount > 0 THEN 0 ELSE 1 END,
                 lastPlayedAt DESC,
                 positivePlayCount DESC
        LIMIT :limit
        """,
    )
    fun observeRecommendationAffinities(userId: String, limit: Int = 500): Flow<List<TrackAffinityEntity>>

    // Unbounded on purpose: Insights share percentages and totals divide by full history, never a capped head.
    @Query(
        "SELECT * FROM track_affinities WHERE userId = :userId " +
            "ORDER BY positivePlayCount DESC, lastPlayedAt DESC",
    )
    fun observeAllTrackAffinities(userId: String): Flow<List<TrackAffinityEntity>>

    @Query("SELECT * FROM track_affinities WHERE userId = :userId AND trackId = :trackId LIMIT 1")
    suspend fun getTrackAffinity(userId: String, trackId: String): TrackAffinityEntity?

    @Upsert
    suspend fun upsertTrackAffinity(entity: TrackAffinityEntity)

    @Transaction
    suspend fun recordAffinitySignal(
        userId: String,
        trackId: String,
        artistKey: String,
        trackSnapshotJson: String,
        isPositivePlay: Boolean,
        isEarlySkip: Boolean,
        playedDurationMs: Long,
        timestampMs: Long,
        morningDeltaMs: Long = 0L,
        afternoonDeltaMs: Long = 0L,
        eveningDeltaMs: Long = 0L,
        lateNightDeltaMs: Long = 0L,
    ) {
        val existing = getTrackAffinity(userId, trackId)
        val nextPositive = (existing?.positivePlayCount ?: 0) + if (isPositivePlay) 1 else 0
        val nextSkip = (existing?.earlySkipCount ?: 0) + if (isEarlySkip) 1 else 0
        val nextListenMs = (existing?.totalListenMs ?: 0L) + playedDurationMs.coerceAtLeast(0L)
        upsertTrackAffinity(
            TrackAffinityEntity(
                userId = userId,
                trackId = trackId,
                artistKey = artistKey,
                trackSnapshotJson = trackSnapshotJson,
                positivePlayCount = nextPositive,
                earlySkipCount = nextSkip,
                totalListenMs = nextListenMs,
                lastPlayedAt = maxOf(existing?.lastPlayedAt ?: 0L, timestampMs),
                morningListenMs = (existing?.morningListenMs ?: 0L) + morningDeltaMs.coerceAtLeast(0L),
                afternoonListenMs = (existing?.afternoonListenMs ?: 0L) + afternoonDeltaMs.coerceAtLeast(0L),
                eveningListenMs = (existing?.eveningListenMs ?: 0L) + eveningDeltaMs.coerceAtLeast(0L),
                lateNightListenMs = (existing?.lateNightListenMs ?: 0L) + lateNightDeltaMs.coerceAtLeast(0L),
            ),
        )
    }

    @Transaction
    suspend fun mergeRemoteAffinities(userId: String, remoteItems: List<TrackAffinityEntity>) {
        remoteItems.forEach { remote ->
            val existing = getTrackAffinity(userId, remote.trackId)
            val merged = if (existing == null) {
                if (remote.userId == userId) remote else remote.copy(userId = userId)
            } else {
                existing.copy(
                    artistKey = existing.artistKey.ifBlank { remote.artistKey },
                    trackSnapshotJson = if (remote.lastPlayedAt >= existing.lastPlayedAt) {
                        remote.trackSnapshotJson
                    } else {
                        existing.trackSnapshotJson
                    },
                    positivePlayCount = maxOf(existing.positivePlayCount, remote.positivePlayCount),
                    earlySkipCount = maxOf(existing.earlySkipCount, remote.earlySkipCount),
                    totalListenMs = maxOf(existing.totalListenMs, remote.totalListenMs),
                    lastPlayedAt = maxOf(existing.lastPlayedAt, remote.lastPlayedAt),
                    morningListenMs = maxOf(existing.morningListenMs, remote.morningListenMs),
                    afternoonListenMs = maxOf(existing.afternoonListenMs, remote.afternoonListenMs),
                    eveningListenMs = maxOf(existing.eveningListenMs, remote.eveningListenMs),
                    lateNightListenMs = maxOf(existing.lateNightListenMs, remote.lateNightListenMs),
                )
            }
            upsertTrackAffinity(merged)
        }
    }

    @Query("SELECT * FROM recent_searches WHERE userId = :userId ORDER BY searchedAt DESC LIMIT :limit")
    fun observeRecentSearches(userId: String, limit: Int = 15): Flow<List<RecentSearchEntity>>

    @Upsert
    suspend fun upsertRecentSearch(entity: RecentSearchEntity)

    @Query(
        "DELETE FROM recent_searches WHERE userId = :userId AND queryKey NOT IN " +
            "(SELECT queryKey FROM recent_searches WHERE userId = :userId ORDER BY searchedAt DESC LIMIT :limit)",
    )
    suspend fun trimRecentSearches(userId: String, limit: Int = 15)

    @Transaction
    suspend fun recordRecentSearchAndTrim(
        userId: String,
        queryKey: String,
        queryText: String,
        searchedAt: Long,
        limit: Int = 15,
    ) {
        upsertRecentSearch(
            RecentSearchEntity(
                userId = userId,
                queryKey = queryKey,
                queryText = queryText,
                searchedAt = searchedAt,
            ),
        )
        trimRecentSearches(userId = userId, limit = limit)
    }

    @Query("DELETE FROM recent_searches WHERE userId = :userId AND queryKey = :queryKey")
    suspend fun deleteRecentSearch(userId: String, queryKey: String)

    @Query("DELETE FROM recent_searches WHERE userId = :userId")
    suspend fun clearRecentSearches(userId: String)

    @Query("SELECT * FROM persisted_queue WHERE userId = :userId ORDER BY position ASC")
    suspend fun getPersistedQueue(userId: String): List<PersistedQueueItemEntity>

    @Upsert
    suspend fun upsertPersistedQueueItems(items: List<PersistedQueueItemEntity>)

    @Query("DELETE FROM persisted_queue WHERE userId = :userId")
    suspend fun clearPersistedQueue(userId: String)

    @Transaction
    suspend fun replacePersistedQueue(userId: String, items: List<PersistedQueueItemEntity>) {
        clearPersistedQueue(userId)
        if (items.isNotEmpty()) {
            val normalized = items.mapIndexed { index, item ->
                item.copy(userId = userId, position = index)
            }
            upsertPersistedQueueItems(normalized)
        }
    }

    @Query("SELECT * FROM followed_artists WHERE userId = :userId ORDER BY followedAt DESC")
    fun observeFollowedArtists(userId: String): Flow<List<FollowedArtistEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM followed_artists WHERE userId = :userId AND artistKey = :artistKey)")
    fun observeIsArtistFollowed(userId: String, artistKey: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM followed_artists WHERE userId = :userId AND artistKey = :artistKey)")
    suspend fun isArtistFollowed(userId: String, artistKey: String): Boolean

    @Upsert
    suspend fun upsertFollowedArtist(entity: FollowedArtistEntity)

    @Query("DELETE FROM followed_artists WHERE userId = :userId AND artistKey = :artistKey")
    suspend fun deleteFollowedArtist(userId: String, artistKey: String)
}
