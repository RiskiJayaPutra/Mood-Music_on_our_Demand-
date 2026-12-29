package com.mood.app.data.local.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.annotation.OptIn
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil3.toUri
import com.mood.app.MoodApplication
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.data.remote.firebase.RemoteTrackAffinity
import com.mood.app.data.repository.LibraryRepositoryImpl
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.media.audio.PlaybackAudioCoordinator
import com.mood.app.media.controller.PlayerControllerManager
import com.mood.app.media.controller.SleepTimerController
import com.mood.app.media.download.DownloadTracker
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
class Wave4RoomMigrationAndOfflineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun migration6To7_upgradesRealV6DatabaseWithoutDataLossAndCreatesIndicesAndPersistedQueue() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(tempFolder.root, "mood_v6_to_v7_test.db")
        val seedTrack = sampleTrack(
            id = "track-v6",
            title = "Legacy Track",
            loudnessDb = -8.5f,
            audioFormatLabel = "Opus 160 kbps",
            localFolderName = "Favorites",
        )
        val seedJson = seedTrack.toSnapshotJson(json)

        // 1. Create a real SQLite v6 database matching exported schema 6.json.
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            createV6Schema(db)
            db.execSQL(
                "INSERT INTO `liked_tracks` (`userId`, `trackId`, `trackSnapshotJson`, `likedAt`) VALUES (?, ?, ?, ?)",
                arrayOf<Any>("user-1", seedTrack.id, seedJson, 10_000L),
            )
            db.execSQL(
                """
                INSERT INTO `track_affinities` (
                    `userId`, `trackId`, `artistKey`, `trackSnapshotJson`,
                    `positivePlayCount`, `earlySkipCount`, `totalListenMs`, `lastPlayedAt`,
                    `morningListenMs`, `afternoonListenMs`, `eveningListenMs`, `lateNightListenMs`
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any>(
                    "user-1", seedTrack.id, "artist track-v6", seedJson,
                    4, 1, 180_000L, 20_000L, 45_000L, 35_000L, 60_000L, 40_000L,
                ),
            )
            db.execSQL(
                "INSERT INTO `recent_searches` (`userId`, `queryKey`, `queryText`, `searchedAt`) VALUES (?, ?, ?, ?)",
                arrayOf<Any>("user-1", "synthwave", "Synthwave", 30_000L),
            )
            db.version = 6
        }

        // 2. Open with Room v10 + chained MIGRATION_6_7 -> MIGRATION_7_8 -> MIGRATION_8_9 -> MIGRATION_9_10.
        val migratedDb = Room.databaseBuilder(context, MoodDatabase::class.java, dbFile.absolutePath)
            .addMigrations(
                MoodDatabase.MIGRATION_6_7,
                MoodDatabase.MIGRATION_7_8,
                MoodDatabase.MIGRATION_8_9,
                MoodDatabase.MIGRATION_9_10,
            )
            .allowMainThreadQueries()
            .build()
        try {
            val dao = migratedDb.libraryDao()

            // Existing v6 rows survived intact.
            val liked = dao.observeLikedTracks("user-1").first()
            assertEquals(1, liked.size)
            val decoded = liked.single().trackSnapshotJson.toTrack(json)
            assertEquals(seedTrack.id, decoded.id)
            assertEquals(-8.5f, decoded.loudnessDb)
            assertEquals("Opus 160 kbps", decoded.audioFormatLabel)
            assertEquals("Favorites", decoded.localFolderName)

            val affinity = dao.getTrackAffinity("user-1", seedTrack.id)!!
            assertEquals(4, affinity.positivePlayCount)
            assertEquals(45_000L, affinity.morningListenMs)
            assertEquals(35_000L, affinity.afternoonListenMs)
            assertEquals(60_000L, affinity.eveningListenMs)
            assertEquals(40_000L, affinity.lateNightListenMs)

            val recent = dao.observeRecentSearches("user-1").first()
            assertEquals(listOf("Synthwave"), recent.map { it.queryText })

            // Verify all three new v7 indices exist in sqlite_master.
            val indices = mutableSetOf<String>()
            migratedDb.openHelper.readableDatabase
                .query("SELECT name FROM sqlite_master WHERE type = 'index'")
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        indices += cursor.getString(0)
                    }
                }
            assertTrue("index_persisted_queue_userId" in indices)
            assertTrue("index_track_affinities_userId_lastPlayedAt" in indices)
            assertTrue("index_recent_searches_userId_searchedAt" in indices)
            assertTrue("index_followed_artists_userId_followedAt" in indices)

            // Verify persisted_queue round-trip & user isolation.
            val q1 = sampleTrack(id = "q-1", title = "First")
            val q2 = sampleTrack(id = "q-2", title = "Play Next")
            val q3 = sampleTrack(id = "q-3", title = "Third")
            dao.replacePersistedQueue(
                userId = "user-1",
                items = listOf(q1, q2, q3).mapIndexed { idx, track ->
                    PersistedQueueItemEntity(
                        userId = "user-1",
                        position = idx,
                        trackId = track.id,
                        trackSnapshotJson = track.toSnapshotJson(json),
                        updatedAt = 50_000L,
                    )
                },
            )
            dao.replacePersistedQueue(
                userId = "user-2",
                items = listOf(
                    PersistedQueueItemEntity(
                        userId = "user-2",
                        position = 0,
                        trackId = "other-u2",
                        trackSnapshotJson = sampleTrack(id = "other-u2").toSnapshotJson(json),
                        updatedAt = 50_000L,
                    ),
                ),
            )

            assertEquals(
                listOf("q-1", "q-2", "q-3"),
                dao.getPersistedQueue("user-1").map { it.trackId },
            )
            assertEquals(
                listOf("other-u2"),
                dao.getPersistedQueue("user-2").map { it.trackId },
            )

            dao.clearPersistedQueue("user-1")
            assertTrue(dao.getPersistedQueue("user-1").isEmpty())
            assertEquals(1, dao.getPersistedQueue("user-2").size)

            // Verify v8 cached_lyric_translations table round-trip.
            val lyricsDao = migratedDb.lyricsDao()
            lyricsDao.upsertTranslation(
                CachedLyricTranslationEntity(
                    trackId = "hakujitsu",
                    targetLang = "id",
                    sourceLang = "ja",
                    translatedLinesJson = """["Tersenyum seperti biasa"]""",
                    romanizedLinesJson = """["Itsumo no you ni warattetanda"]""",
                    fetchedAt = 60_000L,
                ),
            )
            val savedTranslation = lyricsDao.getTranslation("hakujitsu", "id")
            assertEquals("ja", savedTranslation?.sourceLang)
            assertEquals("""["Tersenyum seperti biasa"]""", savedTranslation?.translatedLinesJson)

            // Verify v9 user_downloads.downloadOrigin default & AUTO_WIFI round-trip.
            val dlDao = migratedDb.downloadOwnershipDao()
            dlDao.upsertUserDownload(
                UserDownloadEntity(
                    userId = "user-1",
                    trackId = "auto-t1",
                    trackSnapshotJson = seedJson,
                    createdAt = 70_000L,
                    downloadOrigin = com.mood.app.domain.model.DownloadOrigin.AUTO_WIFI.name,
                ),
            )
            assertEquals(
                com.mood.app.domain.model.DownloadOrigin.AUTO_WIFI.name,
                dlDao.getUserDownload("user-1", "auto-t1")?.downloadOrigin,
            )
        } finally {
            migratedDb.close()
        }
    }

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sleepTimerController_handlesCountdownFadeAndEndOfTrackCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val audioCoordinator = PlaybackAudioCoordinator(
            loudnessNormalizationEnabled = MutableStateFlow(true),
            crossfadeDurationSec = MutableStateFlow(0),
        )
        var snapshot = SleepTimerController.PlaybackTimingSnapshot(
            currentTrack = sampleTrack(id = "t-sleep", title = "Lullaby"),
            isPlaying = true,
            positionMs = 0L,
            durationMs = 180_000L,
            playbackSpeed = 1f,
        )
        var pauseCount = 0
        val observedStates = mutableListOf<SleepTimerState>()

        val controller = SleepTimerController(
            scope = this,
            mainDispatcher = dispatcher,
            audioCoordinator = audioCoordinator,
            snapshotProvider = { snapshot },
            onPauseRequested = {
                pauseCount += 1
                true
            },
            onStateChanged = { observedStates += it },
            fadeWindowMs = 1_000L,
            countdownTickMs = 500L,
            endOfTrackPollMs = 200L,
        )

        // 1. Countdown ticks down, fades out, pauses playback, and resets to Off.
        controller.setSleepTimerDurationMs(2_000L)
        assertTrue(controller.state.value is SleepTimerState.Countdown)
        assertFalse(audioCoordinator.suppressCrossfadeForSleepTimer)

        advanceTimeBy(1_000L)
        runCurrent()
        val midCountdown = controller.state.value as? SleepTimerState.Countdown
        assertTrue(midCountdown != null && midCountdown.remainingMs <= 1_000L)

        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(1, pauseCount)
        assertEquals(SleepTimerState.Off, controller.state.value)
        controller.onPlayWhenReadyChanged(playWhenReady = false)
        assertEquals(1f, audioCoordinator.sleepFadeGain, 1e-5f)

        // 2. End-of-track sets suppressCrossfade and triggers fade+pause near end of track.
        snapshot = snapshot.copy(positionMs = 179_400L, durationMs = 180_000L, isPlaying = true)
        controller.setSleepTimerEndOfTrack()
        val eot = controller.state.value as? SleepTimerState.EndOfTrack
        assertEquals("t-sleep", eot?.trackId)
        assertTrue(audioCoordinator.suppressCrossfadeForSleepTimer)

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(2, pauseCount)
        assertEquals(SleepTimerState.Off, controller.state.value)
        assertFalse(audioCoordinator.suppressCrossfadeForSleepTimer)

        // 3. Cancellation immediately restores gain and turns timer Off.
        snapshot = snapshot.copy(positionMs = 10_000L, durationMs = 180_000L, isPlaying = true)
        controller.setSleepTimerEndOfTrack()
        audioCoordinator.setSleepFadeGain(0.25f)
        controller.cancelSleepTimer()
        assertEquals(SleepTimerState.Off, controller.state.value)
        assertEquals(1f, audioCoordinator.sleepFadeGain, 1e-5f)
        assertTrue(observedStates.isNotEmpty())
    }

    @Test
    fun downloadTracker_isTrackDownloadedRequiresStateCompletedAndRejectsPartialOrQueued() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val mockIndex = mockk<DownloadIndex>()
            every { mockIndex.getDownload("completed-1") } returns media3Download("completed-1", Download.STATE_COMPLETED, 100f)
            every { mockIndex.getDownload("queued-1") } returns media3Download("queued-1", Download.STATE_QUEUED, 0f)
            every { mockIndex.getDownload("downloading-1") } returns media3Download("downloading-1", Download.STATE_DOWNLOADING, 50f)
            every { mockIndex.getDownload("failed-1") } returns media3Download("failed-1", Download.STATE_FAILED, 10f)
            every { mockIndex.getDownload("missing-1") } returns null

            val mockManager = mockk<DownloadManager>(relaxed = true)
            every { mockManager.isInitialized } returns false
            every { mockManager.downloadIndex } returns mockIndex

            val tracker = DownloadTracker(
                downloadOwnershipDao = db.downloadOwnershipDao(),
                json = json,
                statesFlow = MutableStateFlow(emptyMap()),
                downloadManager = mockManager,
            )

            assertTrue(tracker.isTrackDownloaded("completed-1"))
            assertFalse(tracker.isTrackDownloaded("queued-1"))
            assertFalse(tracker.isTrackDownloaded("downloading-1"))
            assertFalse(tracker.isTrackDownloaded("failed-1"))
            assertFalse(tracker.isTrackDownloaded("missing-1"))
            assertFalse(tracker.isTrackDownloaded(""))

            // Once removed via listener callback, tombstone prevents stale index read from returning true.
            tracker.downloadManagerListener.onDownloadRemoved(
                mockManager,
                media3Download("completed-1", Download.STATE_COMPLETED, 100f),
            )
            assertFalse(tracker.isTrackDownloaded("completed-1"))
        } finally {
            db.close()
        }
    }

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun libraryRepository_syncs4BucketAffinitiesViaBatchAndPreservesNewerOfflinePlaylistEdits() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val appScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        try {
            val remoteAffinitiesFlow = MutableStateFlow<List<RemoteTrackAffinity>>(emptyList())
            val remotePlaylistsFlow = MutableStateFlow<List<Pair<Playlist, Long>>>(emptyList())
            val batchedBackfills = mutableListOf<List<RemoteTrackAffinity>>()
            val pushedPlaylists = mutableListOf<Pair<Playlist, Long>>()

            val fakeRemote = object : LibraryRemoteDataSource {
                override fun observeLikedTracks(userId: String) = flowOf(emptyList<Pair<Track, Long>>())
                override fun observePlaylists(userId: String) = flowOf(emptyList<Playlist>())
                override fun observePlaylistsWithTimestamps(userId: String) = remotePlaylistsFlow
                override suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long) = Unit
                override suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long) {
                    pushedPlaylists += playlist to updatedAt
                }
                override suspend fun deletePlaylist(userId: String, playlistId: String) = Unit
                override fun observeAffinities(userId: String) = remoteAffinitiesFlow
                override suspend fun upsertAffinitiesBatch(
                    userId: String,
                    affinities: List<RemoteTrackAffinity>,
                ) {
                    batchedBackfills += affinities
                }
            }

            val repo = LibraryRepositoryImpl(db.libraryDao(), fakeRemote, json, appScope)

            // Seed local affinity with 4-bucket counts ahead of remote.
            val localTrack = sampleTrack(id = "aff-local")
            val remoteTrack = sampleTrack(id = "aff-remote")
            db.libraryDao().upsertTrackAffinity(
                TrackAffinityEntity(
                    userId = "u1",
                    trackId = localTrack.id,
                    artistKey = "artist aff-local",
                    trackSnapshotJson = localTrack.toSnapshotJson(json),
                    positivePlayCount = 3,
                    earlySkipCount = 0,
                    totalListenMs = 120_000L,
                    lastPlayedAt = 5_000L,
                    morningListenMs = 70_000L,
                    afternoonListenMs = 50_000L,
                    eveningListenMs = 0L,
                    lateNightListenMs = 0L,
                ),
            )
            remoteAffinitiesFlow.value = listOf(
                RemoteTrackAffinity(
                    track = remoteTrack,
                    positivePlayCount = 2,
                    earlySkipCount = 0,
                    totalListenMs = 90_000L,
                    lastPlayedAt = 6_000L,
                    morningListenMs = 0L,
                    afternoonListenMs = 0L,
                    eveningListenMs = 60_000L,
                    lateNightListenMs = 30_000L,
                ),
            )

            // Seed a newer local offline playlist edit vs an older remote snapshot.
            val track1 = sampleTrack(id = "pl-t1")
            val track2 = sampleTrack(id = "pl-t2")
            db.libraryDao().upsertPlaylist(
                UserPlaylistEntity(
                    playlistId = "pl-1",
                    userId = "u1",
                    name = "Newer Offline Edit",
                    description = "Edited offline",
                    tracksJson = listOf(track1, track2).toSnapshotJson(json),
                    updatedAt = 9_000L,
                ),
            )
            remotePlaylistsFlow.value = listOf(
                Playlist(
                    id = "pl-1",
                    name = "Stale Remote Name",
                    description = "Old desc",
                    artworkUrl = null,
                    source = PlaylistSource.USER_LIBRARY,
                    tracks = listOf(track1),
                    trackCount = 1,
                ) to 2_000L,
            )

            assertTrue(repo.syncFromRemote("u1").isSuccess)

            // Verify 4-bucket remote affinity landed in Room and local affinity was backfilled via batch.
            val mergedRemote = db.libraryDao().getTrackAffinity("u1", remoteTrack.id)!!
            assertEquals(60_000L, mergedRemote.eveningListenMs)
            assertEquals(30_000L, mergedRemote.lateNightListenMs)

            assertEquals(1, batchedBackfills.size)
            val backfilled = batchedBackfills.single().single()
            assertEquals(localTrack.id, backfilled.track.id)
            assertEquals(70_000L, backfilled.morningListenMs)
            assertEquals(50_000L, backfilled.afternoonListenMs)

            // Verify newer offline playlist edit was preserved and pushed back up.
            val survivingPlaylist = repo.observePlaylistDetail("u1", "pl-1").first()!!
            assertEquals("Newer Offline Edit", survivingPlaylist.name)
            assertEquals(listOf("pl-t1", "pl-t2"), survivingPlaylist.tracks.map { it.id })
            assertTrue(pushedPlaylists.any { it.first.id == "pl-1" && it.second == 9_000L })

            repo.detachRemoteListeners()
        } finally {
            appScope.cancel()
            db.close()
        }
    }

    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playerControllerManager_restoresPersistedQueueOrderAndRespectsOfflineMode() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempFolder.root, "wave4_player_${System.nanoTime()}.preferences_pb") },
        )
        val playbackPrefs = PlaybackPreferencesDataSource(dataStore)
        try {
            val noopRemote = object : LibraryRemoteDataSource {
                override fun observeLikedTracks(userId: String) = flowOf(emptyList<Pair<Track, Long>>())
                override fun observePlaylists(userId: String) = flowOf(emptyList<Playlist>())
                override suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long) = Unit
                override suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long) = Unit
                override suspend fun deletePlaylist(userId: String, playlistId: String) = Unit
            }
            val libraryRepo = LibraryRepositoryImpl(db.libraryDao(), noopRemote, json, scope)
            val authRepo = mockk<AuthRepository>(relaxed = true)
            every { authRepo.currentUser } returns MutableStateFlow(UserProfile("user-q", "q@mood.app", "Q"))

            val settingsFlow = MutableStateFlow(UserSettings(autoplayEnabled = true, offlineModeEnabled = false))
            val settingsRepo = mockk<SettingsRepository>(relaxed = true)
            every { settingsRepo.settings } returns settingsFlow

            val musicRepo = mockk<MusicRepository>(relaxed = true)
            val fakePlayer = mockk<Player>(relaxed = true)
            every { fakePlayer.playbackState } returns Player.STATE_READY
            every { fakePlayer.isPlaying } returns false
            every { fakePlayer.currentPosition } returns 12_000L
            every { fakePlayer.duration } returns 180_000L
            every { fakePlayer.hasNextMediaItem() } returns false
            every { fakePlayer.mediaItemCount } returns 0

            val t1 = sampleTrack(id = "t1", title = "One")
            val t2 = sampleTrack(id = "t2", title = "PlayNextTwo")
            val t3 = sampleTrack(id = "t3", title = "Three")
            libraryRepo.savePersistedQueue("user-q", listOf(t1, t2, t3))
            playbackPrefs.savePlaybackSnapshot(
                userId = "user-q",
                trackId = "t2",
                positionMs = 15_000L,
                shuffleEnabled = false,
                repeatMode = com.mood.app.domain.model.RepeatMode.OFF,
            )

            val downloadStates = MutableStateFlow<Map<String, DownloadState>>(
                mapOf("t1" to DownloadState.Completed),
            )
            val downloadTracker = DownloadTracker(
                downloadOwnershipDao = db.downloadOwnershipDao(),
                json = json,
                statesFlow = downloadStates,
                downloadManager = null,
            )

            val manager = PlayerControllerManager(
                preferencesDataSource = playbackPrefs,
                libraryDao = db.libraryDao(),
                downloadOwnershipDao = db.downloadOwnershipDao(),
                authRepository = authRepo,
                libraryRepository = libraryRepo,
                json = json,
                scope = scope,
                mainDispatcher = Dispatchers.Unconfined,
                musicRepository = musicRepo,
                settingsRepository = settingsRepo,
                downloadTracker = downloadTracker,
                playerConnector = { fakePlayer },
            )

            // Cold-start restore prefers persisted_queue ordering over playback history.
            manager.restoreForUser("user-q")
            assertEquals(listOf("t1", "t2", "t3"), manager.playbackState.value.queue.map { it.id })
            assertEquals("t2", manager.playbackState.value.currentTrack?.id)
            assertEquals(15_000L, manager.playbackState.value.positionMs)

            // Enable Offline Mode: remote un-downloaded tracks are filtered out & online autoplay is skipped.
            settingsFlow.value = UserSettings(autoplayEnabled = true, offlineModeEnabled = true)
            val localTrack = sampleTrack(
                id = "${Track.LOCAL_TRACK_ID_PREFIX}42",
                title = "Local Audio",
                streamUrl = "content://media/external/audio/media/42",
            )
            val unDownloadedRemote = sampleTrack(id = "remote-only", title = "Cloud Only")
            manager.playQueue(listOf(unDownloadedRemote, t1, localTrack), startIndex = 0)
            assertEquals(listOf("t1", localTrack.id), manager.playbackState.value.queue.map { it.id })

            manager.refreshUpNext()
            coVerify(exactly = 0) { musicRepo.getRelatedTracks(any(), any()) }
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun moodApplication_crashLoggerBoundsOutputTo16KbAndMatchesAudioContentUris() {
        val crashDir = tempFolder.newFolder("crash_logs")
        val giantMessage = "X".repeat(32_000)
        MoodApplication.writeLastCrashLog(
            filesDir = crashDir,
            threadName = "main",
            throwable = IllegalStateException(giantMessage),
            timestampMs = 123_456L,
        )
        val crashFile = File(crashDir, MoodApplication.LAST_CRASH_LOG_FILE)
        assertTrue(crashFile.exists())
        assertTrue(crashFile.length() <= MoodApplication.MAX_CRASH_LOG_BYTES)
        val content = crashFile.readText()
        assertTrue(content.contains("timestamp=123456"))
        assertTrue(content.contains("thread=main"))

        assertTrue(
            MoodApplication.LocalAudioArtworkFetcher.isLocalAudioContentUri(
                "content://media/external/audio/media/42".toUri(),
            ),
        )
        assertTrue(
            MoodApplication.LocalAudioArtworkFetcher.isLocalAudioContentUri(
                "content://media/external/audio/albumart/9".toUri(),
            ),
        )
        assertFalse(
            MoodApplication.LocalAudioArtworkFetcher.isLocalAudioContentUri(
                "https://i.ytimg.com/vi/abc/hqdefault.jpg".toUri(),
            ),
        )
    }

    private fun createV6Schema(db: SQLiteDatabase) {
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
            "CREATE TABLE IF NOT EXISTS `user_downloads` (`userId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `trackSnapshotJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `trackId`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_user_downloads_trackId` ON `user_downloads` (`trackId`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `track_affinities` (`userId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `artistKey` TEXT NOT NULL, `trackSnapshotJson` TEXT NOT NULL, `positivePlayCount` INTEGER NOT NULL, `earlySkipCount` INTEGER NOT NULL, `totalListenMs` INTEGER NOT NULL, `lastPlayedAt` INTEGER NOT NULL, `morningListenMs` INTEGER NOT NULL DEFAULT 0, `afternoonListenMs` INTEGER NOT NULL DEFAULT 0, `eveningListenMs` INTEGER NOT NULL DEFAULT 0, `lateNightListenMs` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`userId`, `trackId`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `cached_lyrics` (`trackId` TEXT NOT NULL, `syncedLrc` TEXT, `plainLyrics` TEXT, `isInstrumental` INTEGER NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`trackId`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `recent_searches` (`userId` TEXT NOT NULL, `queryKey` TEXT NOT NULL, `queryText` TEXT NOT NULL, `searchedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `queryKey`))",
        )
    }

    private fun media3Download(id: String, state: Int, percent: Float): Download {
        val request = DownloadRequest.Builder(id, Uri.parse("https://cdn.example.com/$id.mp3"))
            .setCustomCacheKey(id)
            .build()
        val progress = DownloadProgress().apply {
            bytesDownloaded = 1_024L
            percentDownloaded = percent
        }
        val stopReason = if (state == Download.STATE_STOPPED) 1 else Download.STOP_REASON_NONE
        val failureReason = if (state == Download.STATE_FAILED) {
            Download.FAILURE_REASON_UNKNOWN
        } else {
            Download.FAILURE_REASON_NONE
        }
        return Download(
            request,
            state,
            1_000L,
            2_000L,
            2_048L,
            stopReason,
            failureReason,
            progress,
        )
    }

    private fun sampleTrack(
        id: String,
        title: String = "Track $id",
        streamUrl: String = "https://cdn.example.com/stream/$id.mp3",
        loudnessDb: Float? = null,
        audioFormatLabel: String? = null,
        localFolderName: String? = null,
    ): Track = Track(
        id = id,
        title = title,
        artistName = "Artist $id",
        albumName = "Album $id",
        albumId = "album-$id",
        durationSec = 180,
        artworkUrl = "https://cdn.example.com/art/$id.jpg",
        streamUrl = streamUrl,
        downloadUrl = "https://cdn.example.com/dl/$id.mp3",
        isDownloadAllowed = true,
        loudnessDb = loudnessDb,
        audioFormatLabel = audioFormatLabel,
        localFolderName = localFolderName,
    )
}
