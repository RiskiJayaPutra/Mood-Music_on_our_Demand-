package com.mood.app.data.local.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Room DAO tracking uid-partitioned download ownership for multi-account ref-counting.
 */
@Dao
interface DownloadOwnershipDao {

    @Query("SELECT * FROM user_downloads WHERE userId = :userId ORDER BY createdAt DESC")
    fun observeUserDownloads(userId: String): Flow<List<UserDownloadEntity>>

    @Query("SELECT * FROM user_downloads WHERE userId = :userId AND trackId = :trackId LIMIT 1")
    suspend fun getUserDownload(userId: String, trackId: String): UserDownloadEntity?

    @Upsert
    suspend fun upsertUserDownload(entity: UserDownloadEntity)

    @Query("DELETE FROM user_downloads WHERE userId = :userId AND trackId = :trackId")
    suspend fun deleteUserDownload(userId: String, trackId: String)

    @Query("SELECT COUNT(*) FROM user_downloads WHERE trackId = :trackId")
    suspend fun countOwnersForTrack(trackId: String): Int
}
