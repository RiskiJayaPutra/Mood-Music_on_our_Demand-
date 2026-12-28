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

    @Query(
        """
        SELECT * FROM cached_lyrics
        WHERE LOWER(COALESCE(plainLyrics, '')) LIKE '%' || :escapedLowerQuery || '%' ESCAPE '\'
           OR LOWER(COALESCE(syncedLrc, '')) LIKE '%' || :escapedLowerQuery || '%' ESCAPE '\'
        ORDER BY fetchedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun searchByLyricSnippet(
        escapedLowerQuery: String,
        limit: Int = 10,
    ): List<CachedLyricsEntity>

    @Upsert
    suspend fun upsertLyrics(entity: CachedLyricsEntity)

    @Query("DELETE FROM cached_lyrics WHERE fetchedAt < :cutoffMs")
    suspend fun deleteExpiredLyrics(cutoffMs: Long)

    @Query(
        "DELETE FROM cached_lyrics WHERE trackId NOT IN " +
            "(SELECT trackId FROM cached_lyrics ORDER BY fetchedAt DESC LIMIT :maxRows)",
    )
    suspend fun trimLyrics(maxRows: Int = 200)

    @Query(
        "SELECT * FROM cached_lyric_translations " +
            "WHERE trackId = :trackId AND targetLang = :targetLang LIMIT 1",
    )
    suspend fun getTranslation(
        trackId: String,
        targetLang: String,
    ): CachedLyricTranslationEntity?

    @Upsert
    suspend fun upsertTranslation(entity: CachedLyricTranslationEntity)

    // SQLite's implicit rowid is non-null on standard Room tables and trims composite-PK rows accurately.
    @Query(
        "DELETE FROM cached_lyric_translations WHERE rowid NOT IN " +
            "(SELECT rowid FROM cached_lyric_translations ORDER BY fetchedAt DESC LIMIT :maxRows)",
    )
    suspend fun trimTranslations(maxRows: Int = 200)
}

