package com.mood.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Local Room database storing uid-partitioned library, history, and download ownership records.
 */
@Database(
    entities = [
        LikedTrackEntity::class,
        UserPlaylistEntity::class,
        HistoryEntity::class,
        UserDownloadEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class MoodDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun downloadOwnershipDao(): DownloadOwnershipDao

    companion object {
        const val DATABASE_NAME = "mood_app.db"
    }
}
