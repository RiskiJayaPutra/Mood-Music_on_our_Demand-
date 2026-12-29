package com.mood.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local Room database storing uid-partitioned library, history, affinity, and download ownership records.
 */
@Database(
    entities = [
        LikedTrackEntity::class,
        UserPlaylistEntity::class,
        HistoryEntity::class,
        UserDownloadEntity::class,
        TrackAffinityEntity::class,
        CachedLyricsEntity::class,
        CachedLyricTranslationEntity::class,
        RecentSearchEntity::class,
        PersistedQueueItemEntity::class,
        FollowedArtistEntity::class,
    ],
    version = 10,
    exportSchema = true,
)
abstract class MoodDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun downloadOwnershipDao(): DownloadOwnershipDao
    abstract fun lyricsDao(): LyricsDao

    companion object {
        const val DATABASE_NAME = "mood_app.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `track_affinities` (
                        `userId` TEXT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `artistKey` TEXT NOT NULL,
                        `trackSnapshotJson` TEXT NOT NULL,
                        `positivePlayCount` INTEGER NOT NULL,
                        `earlySkipCount` INTEGER NOT NULL,
                        `totalListenMs` INTEGER NOT NULL,
                        `lastPlayedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`userId`, `trackId`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_lyrics` (
                        `trackId` TEXT NOT NULL,
                        `syncedLrc` TEXT,
                        `plainLyrics` TEXT,
                        `isInstrumental` INTEGER NOT NULL,
                        `fetchedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recent_searches` (
                        `userId` TEXT NOT NULL,
                        `queryKey` TEXT NOT NULL,
                        `queryText` TEXT NOT NULL,
                        `searchedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`userId`, `queryKey`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_user_downloads_trackId` ON `user_downloads` (`trackId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_playback_history_userId_playedAt` ON `playback_history` (`userId`, `playedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_liked_tracks_userId_likedAt` ON `liked_tracks` (`userId`, `likedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_user_playlists_userId_updatedAt` ON `user_playlists` (`userId`, `updatedAt`)",
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `track_affinities` ADD COLUMN `morningListenMs` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `track_affinities` ADD COLUMN `afternoonListenMs` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `track_affinities` ADD COLUMN `eveningListenMs` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `track_affinities` ADD COLUMN `lateNightListenMs` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `persisted_queue` (
                        `userId` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `trackSnapshotJson` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`userId`, `position`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_persisted_queue_userId` ON `persisted_queue` (`userId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_track_affinities_userId_lastPlayedAt` ON `track_affinities` (`userId`, `lastPlayedAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recent_searches_userId_searchedAt` ON `recent_searches` (`userId`, `searchedAt`)",
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_lyric_translations` (
                        `trackId` TEXT NOT NULL,
                        `targetLang` TEXT NOT NULL,
                        `sourceLang` TEXT NOT NULL,
                        `translatedLinesJson` TEXT NOT NULL,
                        `romanizedLinesJson` TEXT NOT NULL,
                        `fetchedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`, `targetLang`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `user_downloads` ADD COLUMN `downloadOrigin` TEXT NOT NULL DEFAULT 'MANUAL'",
                )
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `persisted_queue` ADD COLUMN `isUserQueued` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `followed_artists` (
                        `userId` TEXT NOT NULL,
                        `artistKey` TEXT NOT NULL,
                        `artistName` TEXT NOT NULL,
                        `channelId` TEXT,
                        `avatarUrl` TEXT,
                        `followedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`userId`, `artistKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_followed_artists_userId_followedAt` ON `followed_artists` (`userId`, `followedAt`)",
                )
            }
        }
    }
}
