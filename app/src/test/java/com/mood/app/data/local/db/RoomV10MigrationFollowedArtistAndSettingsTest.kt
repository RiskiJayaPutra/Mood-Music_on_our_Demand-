package com.mood.app.data.local.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.annotation.OptIn
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.data.repository.LibraryRepositoryImpl
import com.mood.app.data.repository.SettingsRepositoryImpl
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.media.cache.MediaCacheProvider
import com.mood.app.media.download.DownloadCommandDispatcher
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomV10MigrationFollowedArtistAndSettingsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun migration9To10_addsIsUserQueuedDefaultFalseAndCreatesFollowedArtistsTableAndIndex() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(tempFolder.root, "mood_v9_to_v10_test.db")
        val legacyTrack = sampleTrack(id = "q-legacy", title = "Existing Queue Item")
        val legacyJson = legacyTrack.toSnapshotJson(json)

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            createV9Schema(db)
            db.execSQL(
                "INSERT INTO `persisted_queue` (`userId`, `position`, `trackId`, `trackSnapshotJson`, `updatedAt`) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any>("user-1", 0, legacyTrack.id, legacyJson, 10_000L),
            )
            db.version = 9
        }

        val migratedDb = Room.databaseBuilder(context, MoodDatabase::class.java, dbFile.absolutePath)
            .addMigrations(MoodDatabase.MIGRATION_9_10)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = migratedDb.libraryDao()

            // Existing persisted_queue row survives with default isUserQueued = false (0).
            val legacyQueue = dao.getPersistedQueue("user-1")
            assertEquals(1, legacyQueue.size)
            assertEquals("q-legacy", legacyQueue.single().trackId)
            assertFalse(legacyQueue.single().isUserQueued)

            // New persisted_queue rows preserve explicit isUserQueued = true and false.
            val userQueuedTrack = sampleTrack(id = "q-user", title = "Play Next Track")
            dao.replacePersistedQueue(
                userId = "user-1",
                items = listOf(
                    PersistedQueueItemEntity(
                        userId = "user-1",
                        position = 0,
                        trackId = legacyTrack.id,
                        trackSnapshotJson = legacyJson,
                        updatedAt = 20_000L,
                        isUserQueued = false,
                    ),
                    PersistedQueueItemEntity(
                        userId = "user-1",
                        position = 1,
                        trackId = userQueuedTrack.id,
                        trackSnapshotJson = userQueuedTrack.toSnapshotJson(json),
                        updatedAt = 20_000L,
                        isUserQueued = true,
                    ),
                ),
            )
            val updatedQueue = dao.getPersistedQueue("user-1")
            assertEquals(listOf(false, true), updatedQueue.map { it.isUserQueued })

            // Verify followed_artists table and index exist in sqlite_master.
            val indices = mutableSetOf<String>()
            migratedDb.openHelper.readableDatabase
                .query("SELECT name FROM sqlite_master WHERE type = 'index'")
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        indices += cursor.getString(0)
                    }
                }
            assertTrue("index_followed_artists_userId_followedAt" in indices)

            // Verify followed_artists CRUD & user isolation at DAO level.
            dao.upsertFollowedArtist(
                FollowedArtistEntity(
                    userId = "user-1",
                    artistKey = "tulus",
                    artistName = "Tulus",
                    channelId = "UC_TULUS",
                    avatarUrl = "https://cdn.example.com/tulus.jpg",
                    followedAt = 100L,
                ),
            )
            dao.upsertFollowedArtist(
                FollowedArtistEntity(
                    userId = "user-2",
                    artistKey = "hindia",
                    artistName = "Hindia",
                    channelId = null,
                    avatarUrl = null,
                    followedAt = 200L,
                ),
            )
            assertTrue(dao.observeIsArtistFollowed("user-1", "tulus").first())
            assertFalse(dao.observeIsArtistFollowed("user-1", "hindia").first())
            assertEquals(listOf("tulus"), dao.observeFollowedArtists("user-1").first().map { it.artistKey })
            assertEquals(listOf("hindia"), dao.observeFollowedArtists("user-2").first().map { it.artistKey })
        } finally {
            migratedDb.close()
        }
    }

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun libraryRepository_followedArtistsNormalizesKeysIsolatesUsersAndTogglesCleanly() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        try {
            val noopRemote = object : LibraryRemoteDataSource {
                override fun observeLikedTracks(userId: String) = flowOf(emptyList<Pair<Track, Long>>())
                override fun observePlaylists(userId: String) = flowOf(emptyList<Playlist>())
                override suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long) = Unit
                override suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long) = Unit
                override suspend fun deletePlaylist(userId: String, playlistId: String) = Unit
            }
            val repo = LibraryRepositoryImpl(db.libraryDao(), noopRemote, json, scope)

            // Toggle on with "- Topic" suffix normalizes via DomainTextNormalizer.normalizeArtist.
            val firstFollow = repo.toggleFollowArtist(
                userId = "user-a",
                artistName = "Tulus - Topic",
                channelId = "UC_TULUS",
                avatarUrl = "https://cdn.example.com/tulus.jpg",
            )
            assertTrue(firstFollow.isSuccess)
            assertEquals(true, firstFollow.getOrNull())

            // Case-insensitive and suffix-normalized checks resolve to the same artistKey.
            assertTrue(repo.observeIsArtistFollowed("user-a", "Tulus").first())
            assertTrue(repo.observeIsArtistFollowed("user-a", "TULUS - Topic").first())
            assertFalse(repo.observeIsArtistFollowed("user-b", "Tulus").first())

            // Follow a second artist for user-a and verify ordering & metadata.
            db.libraryDao().upsertFollowedArtist(
                FollowedArtistEntity(
                    userId = "user-a",
                    artistKey = "tulus",
                    artistName = "Tulus - Topic",
                    channelId = "UC_TULUS",
                    avatarUrl = "https://cdn.example.com/tulus.jpg",
                    followedAt = 1_000L,
                ),
            )
            val secondFollow = repo.toggleFollowArtist(
                userId = "user-a",
                artistName = "Nadin Amizah",
                channelId = "UC_NADIN",
                avatarUrl = null,
            )
            assertEquals(true, secondFollow.getOrNull())

            val userAFollowed = repo.observeFollowedArtists("user-a").first()
            assertEquals(listOf("nadin amizah", "tulus"), userAFollowed.map { it.artistKey })
            assertEquals("UC_NADIN", userAFollowed[0].channelId)
            assertEquals("https://cdn.example.com/tulus.jpg", userAFollowed[1].avatarUrl)

            // Toggle off using differently cased / suffixed name unfollows cleanly.
            val toggleOff = repo.toggleFollowArtist("user-a", "TULUS")
            assertEquals(Result.success(false), toggleOff)
            assertFalse(repo.observeIsArtistFollowed("user-a", "Tulus").first())

            // Unfollow by key removes remaining entry.
            assertTrue(repo.unfollowArtist("user-a", "nadin amizah").isSuccess)
            assertTrue(repo.observeFollowedArtists("user-a").first().isEmpty())

            // Blank inputs are rejected / ignored safely.
            assertTrue(repo.toggleFollowArtist("", "Tulus").isFailure)
            assertTrue(repo.toggleFollowArtist("user-a", "   ").isFailure)
            assertTrue(repo.observeFollowedArtists("").first().isEmpty())
            assertFalse(repo.observeIsArtistFollowed("user-a", "   ").first())
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun userSettingsAndRepository_persistsSkippedUpdateAndBluetoothEqPresetsDefensively() = runTest {
        ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempFolder.root, "bt_settings_${System.nanoTime()}.preferences_pb") },
        )
        val dataSource = UserSettingsDataSource(dataStore)
        val cacheProvider = mockk<MediaCacheProvider>(relaxed = true)
        val downloadDispatcher = mockk<DownloadCommandDispatcher>(relaxed = true)
        val repoScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        val repository = SettingsRepositoryImpl(
            settingsDataSource = dataSource,
            mediaCacheProvider = cacheProvider,
            downloadCommandDispatcher = downloadDispatcher,
            applicationScope = repoScope,
        )
        try {
            // Defaults are backwards-compatible.
            val initial = repository.settings.first()
            assertEquals(0, initial.skippedUpdateVersionCode)
            assertTrue(initial.bluetoothEqAutoSwitchEnabled)
            assertTrue(initial.bluetoothEqPresets.isEmpty())

            // Persist skipped update version code (negative values clamp to 0).
            repository.setSkippedUpdateVersionCode(420)
            assertEquals(420, repository.settings.first().skippedUpdateVersionCode)
            repository.setSkippedUpdateVersionCode(-7)
            assertEquals(0, repository.settings.first().skippedUpdateVersionCode)

            // Persist Bluetooth EQ auto-switch toggle.
            repository.setBluetoothEqAutoSwitchEnabled(false)
            assertFalse(repository.settings.first().bluetoothEqAutoSwitchEnabled)
            repository.setBluetoothEqAutoSwitchEnabled(true)
            assertTrue(repository.settings.first().bluetoothEqAutoSwitchEnabled)

            // Persist per-device Bluetooth EQ presets and remove single override via null.
            repository.setBluetoothDeviceEqPreset("sony_wh1000xm5", EqualizerPreset.BASS_BOOST)
            repository.setBluetoothDeviceEqPreset("airpods_pro", EqualizerPreset.VOCAL)
            repository.setBluetoothDeviceEqPreset("   ", EqualizerPreset.ROCK)

            val savedPresets = repository.settings.first().bluetoothEqPresets
            assertEquals(
                mapOf(
                    "sony_wh1000xm5" to EqualizerPreset.BASS_BOOST,
                    "airpods_pro" to EqualizerPreset.VOCAL,
                ),
                savedPresets,
            )

            // Update existing device preset and delete the other via null.
            repository.setBluetoothDeviceEqPreset("sony_wh1000xm5", EqualizerPreset.NIGHT_CHILL)
            repository.setBluetoothDeviceEqPreset("airpods_pro", null)
            assertEquals(
                mapOf("sony_wh1000xm5" to EqualizerPreset.NIGHT_CHILL),
                repository.settings.first().bluetoothEqPresets,
            )

            // Removing the last override yields an empty map cleanly.
            repository.setBluetoothDeviceEqPreset("sony_wh1000xm5", null)
            assertTrue(repository.settings.first().bluetoothEqPresets.isEmpty())

            // Defensive decoding: unknown preset values are skipped, valid ones survive.
            val presetsKey = stringPreferencesKey("bluetooth_eq_presets_json")
            dataStore.edit { prefs ->
                prefs[presetsKey] = """{"dev_valid":"ROCK","dev_unknown":"FUTURE_PRESET","":"VOCAL"}"""
            }
            assertEquals(
                mapOf("dev_valid" to EqualizerPreset.ROCK),
                repository.settings.first().bluetoothEqPresets,
            )

            // Defensive decoding: completely malformed JSON degrades to emptyMap without throwing.
            dataStore.edit { prefs ->
                prefs[presetsKey] = "{not valid json"
            }
            assertTrue(repository.settings.first().bluetoothEqPresets.isEmpty())
        } finally {
            withContext(NonCancellable) {
                repoScope.coroutineContext[Job]?.cancelAndJoin()
                scope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    private fun createV9Schema(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `liked_tracks` (`userId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `trackSnapshotJson` TEXT NOT NULL, `likedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `trackId`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_liked_tracks_userId_likedAt` ON `liked_tracks` (`userId`, `likedAt`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `user_playlists` (`playlistId` TEXT NOT NULL, `userId` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `tracksJson` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `playlistId`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_user_playlists_userId_updatedAt` ON `user_playlists` (`userId`, `updatedAt`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playback_history` (`userId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `trackSnapshotJson` TEXT NOT NULL, `playedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `trackId`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_playback_history_userId_playedAt` ON `playback_history` (`userId`, `playedAt`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `user_downloads` (`userId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `trackSnapshotJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `downloadOrigin` TEXT NOT NULL DEFAULT 'MANUAL', PRIMARY KEY(`userId`, `trackId`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_user_downloads_trackId` ON `user_downloads` (`trackId`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_affinities` (`userId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `artistKey` TEXT NOT NULL, `trackSnapshotJson` TEXT NOT NULL, `positivePlayCount` INTEGER NOT NULL, `earlySkipCount` INTEGER NOT NULL, `totalListenMs` INTEGER NOT NULL, `lastPlayedAt` INTEGER NOT NULL, `morningListenMs` INTEGER NOT NULL DEFAULT 0, `afternoonListenMs` INTEGER NOT NULL DEFAULT 0, `eveningListenMs` INTEGER NOT NULL DEFAULT 0, `lateNightListenMs` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`userId`, `trackId`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_track_affinities_userId_lastPlayedAt` ON `track_affinities` (`userId`, `lastPlayedAt`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `cached_lyrics` (`trackId` TEXT NOT NULL, `syncedLrc` TEXT, `plainLyrics` TEXT, `isInstrumental` INTEGER NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`trackId`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `cached_lyric_translations` (`trackId` TEXT NOT NULL, `targetLang` TEXT NOT NULL, `sourceLang` TEXT NOT NULL, `translatedLinesJson` TEXT NOT NULL, `romanizedLinesJson` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`trackId`, `targetLang`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `recent_searches` (`userId` TEXT NOT NULL, `queryKey` TEXT NOT NULL, `queryText` TEXT NOT NULL, `searchedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `queryKey`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_recent_searches_userId_searchedAt` ON `recent_searches` (`userId`, `searchedAt`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `persisted_queue` (`userId` TEXT NOT NULL, `position` INTEGER NOT NULL, `trackId` TEXT NOT NULL, `trackSnapshotJson` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `position`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_persisted_queue_userId` ON `persisted_queue` (`userId`)",
        )
    }

    private fun sampleTrack(id: String, title: String): Track = Track(
        id = id,
        title = title,
        artistName = "Artist $id",
        albumName = "Album $id",
        albumId = "album-$id",
        durationSec = 180,
        artworkUrl = "https://cdn.example.com/art/$id.jpg",
        streamUrl = "https://cdn.example.com/stream/$id.mp3",
        downloadUrl = "https://cdn.example.com/dl/$id.mp3",
        isDownloadAllowed = true,
    )
}
