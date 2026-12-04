package com.mood.app.data.local.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

/**
 * Room DAO caching fetched track lyrics for instant offline playback display.
 */
@Dao
interface LyricsDao {

    @Query("SELECT * FROM cached_lyrics WHERE trackId = :trackId LIMIT 1")
    suspend fun getLyrics(trackId: String): CachedLyricsEntity?

    @Upsert
    suspend fun upsertLyrics(entity: CachedLyricsEntity)

    @Query("DELETE FROM cached_lyrics WHERE fetchedAt < :cutoffMs")
    suspend fun deleteExpiredLyrics(cutoffMs: Long)

    @Query(
        "DELETE FROM cached_lyrics WHERE trackId NOT IN " +
            "(SELECT trackId FROM cached_lyrics ORDER BY fetchedAt DESC LIMIT :maxRows)",
    )
    suspend fun trimLyrics(maxRows: Int = 200)
}

