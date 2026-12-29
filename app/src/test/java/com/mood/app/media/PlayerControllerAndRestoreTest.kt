package com.mood.app.media

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.HistoryEntity
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.local.prefs.PlaybackSnapshot
import com.mood.app.data.repository.PlayerRepositoryImpl
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UpNextTuning
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.media.audio.PlaybackAudioCoordinator
import com.mood.app.media.controller.PlaybackStateMapper
import com.mood.app.media.controller.PlayerControllerManager
import com.mood.app.media.controller.toMediaItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerControllerAndRestoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: MoodDatabase
    private lateinit var libraryDao: LibraryDao
    private lateinit var downloadOwnershipDao: DownloadOwnershipDao
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var playbackPreferences: PlaybackPreferencesDataSource

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        libraryDao = database.libraryDao()
        downloadOwnershipDao = database.downloadOwnershipDao()

        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempFolder.root, "player_restore_test_${System.nanoTime()}.preferences_pb") },
        )
        playbackPreferences = PlaybackPreferencesDataSource(dataStore)
    }

    @After
    fun tearDown() {
        database.close()
        dataStoreScope.cancel()
    }

    @Test
    fun toMediaItem_setsStableMediaIdCustomCacheKeyUriAndMetadata() {
        val track = sampleTrack(
            id = "track-42",
            title = "Neon Skyline",
            artistName = "Synth Echo",
            albumName = "Midnight Drive",
            durationSec = 215,
            artworkUrl = "https://cdn.jamendo.com/art/42.jpg",
            streamUrl = "https://cdn.jamendo.com/stream/42.mp3",
        )

        val mediaItem = track.toMediaItem()

        assertEquals("track-42", mediaItem.mediaId)
        assertEquals("https://cdn.jamendo.com/stream/42.mp3", mediaItem.localConfiguration?.uri?.toString())
        assertEquals("track-42", mediaItem.localConfiguration?.customCacheKey)
        assertEquals("https://cdn.jamendo.com/stream/42.mp3", mediaItem.requestMetadata.mediaUri?.toString())
        assertEquals("Neon Skyline", mediaItem.mediaMetadata.title?.toString())
        assertEquals("Synth Echo", mediaItem.mediaMetadata.artist?.toString())
        assertEquals("Midnight Drive", mediaItem.mediaMetadata.albumTitle?.toString())
        assertEquals("https://cdn.jamendo.com/art/42.jpg", mediaItem.mediaMetadata.artworkUri?.toString())
    }

    @Test
    fun resolveRestoredIndexAndPosition_whenSavedTrackMissingOrNegativePosition_returnsSafeDefaults() {
        val queue = listOf(
            sampleTrack(id = "track-1", durationSec = 180),
            sampleTrack(id = "track-2", durationSec = 200),
        )

        val missingResult = PlaybackStateMapper.resolveRestoredIndexAndPosition(
            queue = queue,
            savedTrackId = "track-unknown",
            savedPositionMs = 45_000L,
            savedTrackDurationMs = 180_000L,
        )
        assertEquals(-1 to 0L, missingResult)

        val emptyQueueResult = PlaybackStateMapper.resolveRestoredIndexAndPosition(
            queue = emptyList(),
            savedTrackId = "track-1",
            savedPositionMs = 15_000L,
            savedTrackDurationMs = 180_000L,
        )
        assertEquals(-1 to 0L, emptyQueueResult)

        val nullTrackResult = PlaybackStateMapper.resolveRestoredIndexAndPosition(
            queue = queue,
            savedTrackId = null,
            savedPositionMs = 15_000L,
        )
        assertEquals(-1 to 0L, nullTrackResult)

        val negativePositionResult = PlaybackStateMapper.resolveRestoredIndexAndPosition(
            queue = queue,
            savedTrackId = "track-2",
            savedPositionMs = -5_000L,
            savedTrackDurationMs = 200_000L,
        )
        assertEquals(1 to 0L, negativePositionResult)
    }

    @Test
    fun resolveRestoredIndexAndPosition_whenValidTrackAndOversizedPosition_clampsToDuration() {
        val queue = listOf(
            sampleTrack(id = "track-1", durationSec = 120),
            sampleTrack(id = "track-2", durationSec = 180),
        )

        val clampedWithExplicitDuration = PlaybackStateMapper.resolveRestoredIndexAndPosition(
            queue = queue,
            savedTrackId = "track-2",
            savedPositionMs = 999_000L,
            savedTrackDurationMs = 180_000L,
        )
        assertEquals(1 to 180_000L, clampedWithExplicitDuration)

        val clampedWithTrackDurationFallback = PlaybackStateMapper.resolveRestoredIndexAndPosition(
            queue = queue,
            savedTrackId = "track-1",
            savedPositionMs = 250_000L,
        )
        assertEquals(0 to 120_000L, clampedWithTrackDurationFallback)
    }

    @Test
    fun repeatModeMapping_roundTripsBetweenDomainAndMedia3Constants() {
        RepeatMode.entries.forEach { mode ->
            val media3Mode = PlaybackStateMapper.toMedia3RepeatMode(mode)
            val roundTripped = PlaybackStateMapper.toDomainRepeatMode(media3Mode)
            assertEquals(mode, roundTripped)
        }

        assertEquals(Player.REPEAT_MODE_OFF, PlaybackStateMapper.toMedia3RepeatMode(RepeatMode.OFF))
        assertEquals(Player.REPEAT_MODE_ALL, PlaybackStateMapper.toMedia3RepeatMode(RepeatMode.ALL))
        assertEquals(Player.REPEAT_MODE_ONE, PlaybackStateMapper.toMedia3RepeatMode(RepeatMode.ONE))
        assertEquals(RepeatMode.OFF, PlaybackStateMapper.toDomainRepeatMode(-99))
    }

    @Test
    fun playbackStateMapper_mapsPlayingBufferingAndCurrentTrackAccurately() {
        val track1 = sampleTrack(id = "track-1", title = "First", durationSec = 150)
        val track2 = sampleTrack(id = "track-2", title = "Second", durationSec = 240)
        val queue = listOf(track1, track2)

        val bufferingState = PlaybackStateMapper.mapToPlaybackState(
            queue = queue,
            currentMediaId = "track-2",
            currentMediaItemIndex = 1,
            isPlaying = false,
            playbackState = Player.STATE_BUFFERING,
            currentPositionMs = 12_500L,
            durationMs = C.TIME_UNSET,
            shuffleEnabled = true,
            repeatMode = Player.REPEAT_MODE_ALL,
            previousDurationMs = 0L,
        )

        assertEquals(1, bufferingState.currentIndex)
        assertEquals(track2, bufferingState.currentTrack)
        assertFalse(bufferingState.isPlaying)
        assertTrue(bufferingState.isBuffering)
        assertEquals(12_500L, bufferingState.positionMs)
        assertEquals(240_000L, bufferingState.durationMs)
        assertTrue(bufferingState.shuffleEnabled)
        assertEquals(RepeatMode.ALL, bufferingState.repeatMode)

        val playingState = PlaybackStateMapper.mapToPlaybackState(
            queue = queue,
            currentMediaId = "track-1",
            currentMediaItemIndex = 0,
            isPlaying = true,
            playbackState = Player.STATE_READY,
            currentPositionMs = 42_000L,
            durationMs = 150_500L,
            shuffleEnabled = false,
            repeatMode = Player.REPEAT_MODE_ONE,
            previousDurationMs = 150_000L,
        )

        assertEquals(0, playingState.currentIndex)
        assertEquals(track1, playingState.currentTrack)
        assertTrue(playingState.isPlaying)
        assertFalse(playingState.isBuffering)
        assertEquals(42_000L, playingState.positionMs)
        assertEquals(150_500L, playingState.durationMs)
        assertFalse(playingState.shuffleEnabled)
        assertEquals(RepeatMode.ONE, playingState.repeatMode)
    }

    @Test
    fun restoreForUser_loadsSavedTrackAndClampedPositionWithoutAutoPlay_andLogoutClearsSession() = runTest {
        val track1 = sampleTrack(id = "track-1", durationSec = 100)
        val track2 = sampleTrack(id = "track-2", durationSec = 200)
        libraryDao.upsertHistory(
            HistoryEntity(
                userId = "user-a",
                trackId = track1.id,
                trackSnapshotJson = track1.toSnapshotJson(json),
                playedAt = 1_000L,
            ),
        )
        libraryDao.upsertHistory(
            HistoryEntity(
                userId = "user-a",
                trackId = track2.id,
                trackSnapshotJson = track2.toSnapshotJson(json),
                playedAt = 2_000L,
            ),
        )
        playbackPreferences.savePlaybackSnapshot(
            userId = "user-a",
            trackId = "track-1",
            positionMs = 150_000L, // > 100_000ms duration, should clamp to 100_000ms
            shuffleEnabled = true,
            repeatMode = RepeatMode.ALL,
        )

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.currentPosition } returns 100_000L
        every { fakePlayer.duration } returns 100_000L

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-a", email = "a@mood.test", displayName = "A"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.restoreForUser("user-a")

            val restored = repository.playbackState.value
            assertEquals("track-1", restored.currentTrack?.id)
            assertEquals(100_000L, restored.positionMs)
            assertFalse(restored.isPlaying)
            assertTrue(restored.shuffleEnabled)
            assertEquals(RepeatMode.ALL, restored.repeatMode)
            verify { fakePlayer.playWhenReady = false }
            verify { fakePlayer.setMediaItems(any(), 1, 100_000L) }
            verify { fakePlayer.prepare() }

            repository.stopAndClearOnLogout()
            val cleared = repository.playbackState.value
            assertEquals(PlaybackState(), cleared)
            assertNull(cleared.currentTrack)
            verify { fakePlayer.stop() }
            verify { fakePlayer.clearMediaItems() }
        } finally {
            managerScope.cancel()
        }
    }

    @Test
    fun playQueue_andTransportControls_updateStateAndClampSeek() = runTest {
        val tracks = listOf(
            sampleTrack(id = "track-1", durationSec = 120),
            sampleTrack(id = "track-2", durationSec = 240),
        )
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns true
        every { fakePlayer.currentPosition } returns 0L
        every { fakePlayer.duration } returns 240_000L

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-b", email = "b@mood.test", displayName = "B"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(tracks, startIndex = 99) // out-of-bounds index coerces to lastIndex (1)

            val state = repository.playbackState.value
            assertEquals(1, state.currentIndex)
            assertEquals("track-2", state.currentTrack?.id)
            assertEquals(240_000L, state.durationMs)
            verify { fakePlayer.setMediaItems(any(), 1, 0L) }
            verify { fakePlayer.play() }

            repository.seekTo(-500L)
            verify { fakePlayer.seekTo(0L) }
            assertEquals(0L, repository.playbackState.value.positionMs)

            repository.toggleShuffle()
            assertTrue(repository.playbackState.value.shuffleEnabled)
            assertEquals(ShuffleMode.BALANCED, repository.playbackState.value.shuffleMode)
            // MOOD owns shuffle ordering in activeQueue + timeline so pager/queue share one index space.
            verify { fakePlayer.shuffleModeEnabled = false }

            repository.cycleRepeatMode()
            assertEquals(RepeatMode.ALL, repository.playbackState.value.repeatMode)
            verify { fakePlayer.repeatMode = Player.REPEAT_MODE_ALL }

            coVerify(timeout = 2_000L) { libraryRepository.recordHistory("user-b", tracks[1]) }
            val saved = awaitPlaybackSnapshot("user-b") {
                it.trackId == "track-2" && it.shuffleEnabled && it.repeatMode == RepeatMode.ALL
            }
            assertEquals("track-2", saved.trackId)
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun disconnectedMediaController_isClearedAndReconnectedOnNextPlaybackCommand() = runTest {
        val tracks = listOf(
            sampleTrack(id = "track-1", durationSec = 120),
            sampleTrack(id = "track-2", durationSec = 180),
        )
        var staleConnected = true
        val staleController = mockk<MediaController>(relaxed = true)
        every { staleController.isConnected } answers { staleConnected }
        every { staleController.playbackState } returns Player.STATE_READY
        every { staleController.isPlaying } returns false
        every { staleController.currentPosition } returns 12_000L

        val freshController = mockk<MediaController>(relaxed = true)
        every { freshController.isConnected } returns true
        every { freshController.playbackState } returns Player.STATE_READY
        every { freshController.isPlaying } returns true
        every { freshController.currentPosition } returns 12_000L
        every { freshController.duration } returns 120_000L

        var connectCalls = 0
        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-c", email = "c@mood.test", displayName = "C"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Main.immediate,
            playerConnector = {
                connectCalls += 1
                if (connectCalls == 1) staleController else freshController
            },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(tracks, startIndex = 0)
            assertEquals(1, connectCalls)

            // Simulate OS stopping MoodPlaybackService while paused (controller becomes disconnected).
            staleConnected = false
            // seekTo while disconnected should detach staleController, reconnect freshController, and seek.
            repository.seekTo(12_000L)

            assertEquals(2, connectCalls)
            verify { staleController.release() }
            verify { freshController.playWhenReady = false }
            verify { freshController.setMediaItems(any(), 0, any()) }
            verify { freshController.prepare() }
            verify { freshController.seekTo(12_000L) }

            // Also verify onControllerDisconnected clears activePlayer, releases controller, and stops playing state.
            controllerManager.onControllerDisconnected(freshController)
            verify { freshController.release() }
            assertFalse(repository.playbackState.value.isPlaying)
            assertFalse(repository.playbackState.value.isBuffering)

            // togglePlayPause while disconnected reconnects and starts playback.
            repository.togglePlayPause()
            assertEquals(3, connectCalls)
            verify(exactly = 1) { freshController.play() }
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun restoreForUser_playlistChangedTransitionDoesNotOverwritePositionOrRecordHistory() = runTest {
        val track1 = sampleTrack(id = "track-1", durationSec = 180)
        val track2 = sampleTrack(id = "track-2", durationSec = 200)
        libraryDao.upsertHistory(
            HistoryEntity(
                userId = "user-restore",
                trackId = track1.id,
                trackSnapshotJson = track1.toSnapshotJson(json),
                playedAt = 1_000L,
            ),
        )
        libraryDao.upsertHistory(
            HistoryEntity(
                userId = "user-restore",
                trackId = track2.id,
                trackSnapshotJson = track2.toSnapshotJson(json),
                playedAt = 2_000L,
            ),
        )
        playbackPreferences.savePlaybackSnapshot(
            userId = "user-restore",
            trackId = track2.id,
            positionMs = 65_000L,
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF,
        )

        val listenerSlot = slot<Player.Listener>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.addListener(capture(listenerSlot)) } returns Unit
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.currentMediaItem } returns track2.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.currentPosition } returns 65_000L
        every { fakePlayer.duration } returns 200_000L

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-restore", email = "r@mood.test", displayName = "R"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.restoreForUser("user-restore")
            assertTrue(listenerSlot.isCaptured)

            // Simulate asynchronous Binder IPC callback arriving after isRestoring = false.
            listenerSlot.captured.onMediaItemTransition(
                track2.toMediaItem(),
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            )

            // Yield briefly on real dispatcher to ensure no async history/snapshot overwrite was queued.
            withContext(Dispatchers.IO) { delay(50L) }
            coVerify(exactly = 0) { libraryRepository.recordHistory(any(), any()) }
            val snapshot = playbackPreferences.readPlaybackSnapshot("user-restore").first()
            assertEquals(65_000L, snapshot.positionMs)

            // Real track transition (AUTO) should still record history and reset snapshot position to 0L.
            every { fakePlayer.currentMediaItem } returns track1.toMediaItem()
            every { fakePlayer.currentMediaItemIndex } returns 1
            every { fakePlayer.currentPosition } returns 0L
            listenerSlot.captured.onMediaItemTransition(
                track1.toMediaItem(),
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            )
            coVerify(timeout = 2_000L, exactly = 1) { libraryRepository.recordHistory("user-restore", track1) }
            val updatedSnapshot = awaitPlaybackSnapshot("user-restore") {
                it.trackId == track1.id
            }
            assertEquals(0L, updatedSnapshot.positionMs)
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun skipNextAndSkipPrevious_reconnectWhenDisconnectedAndUseSeekToNextForShuffleRepeatAll() = runTest {
        val tracks = listOf(
            sampleTrack(id = "track-1", durationSec = 120),
            sampleTrack(id = "track-2", durationSec = 180),
        )
        var staleConnected = true
        val staleController = mockk<MediaController>(relaxed = true)
        every { staleController.isConnected } answers { staleConnected }
        every { staleController.playbackState } returns Player.STATE_READY
        every { staleController.isPlaying } returns false

        val freshController = mockk<MediaController>(relaxed = true)
        every { freshController.isConnected } returns true
        every { freshController.playbackState } returns Player.STATE_READY
        every { freshController.isPlaying } returns false
        every { freshController.shuffleModeEnabled } returns true
        every { freshController.repeatMode } returns Player.REPEAT_MODE_ALL
        every { freshController.hasNextMediaItem() } returns false

        var connectCalls = 0
        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-skip", email = "s@mood.test", displayName = "S"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Main.immediate,
            playerConnector = {
                connectCalls += 1
                if (connectCalls == 1) staleController else freshController
            },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(tracks, startIndex = 0)
            repository.toggleShuffle()
            repository.cycleRepeatMode() // OFF -> ALL

            // Disconnect while paused and issue skipNext -> must reconnect and invoke seekToNext()
            staleConnected = false
            repository.skipNext()

            assertEquals(2, connectCalls)
            verify { freshController.prepare() }
            verify { freshController.seekToNext() }
            verify(exactly = 0) { freshController.seekTo(0, 0L) }

            // Disconnect again and issue skipPrevious -> must reconnect and invoke seekToPrevious()
            controllerManager.onControllerDisconnected(freshController)
            repository.skipPrevious()
            assertEquals(3, connectCalls)
            verify { freshController.seekToPrevious() }
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun transportModeCommands_serializeWithRestoreForUserViaCommandMutex() = runTest {
        val track = sampleTrack(id = "track-1", durationSec = 180)
        libraryDao.upsertHistory(
            HistoryEntity(
                userId = "user-d",
                trackId = track.id,
                trackSnapshotJson = track.toSnapshotJson(json),
                playedAt = 1_000L,
            ),
        )
        playbackPreferences.savePlaybackSnapshot(
            userId = "user-d",
            trackId = track.id,
            positionMs = 30_000L,
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF,
        )

        val connectorEntered = CompletableDeferred<Unit>()
        val connectorGate = CompletableDeferred<Player>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-d", email = "d@mood.test", displayName = "D"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Default,
            playerConnector = {
                connectorEntered.complete(Unit)
                connectorGate.await()
            },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            val restoreJob = async(Dispatchers.IO) {
                repository.restoreForUser("user-d")
            }
            connectorEntered.await()

            // Issue mode toggles while restoreForUser is mid-flight holding commandMutex.
            repository.toggleShuffle()
            repository.cycleRepeatMode()

            // Unblock restoreForUser; mode toggles must run AFTER restore completes, not be overwritten.
            connectorGate.complete(fakePlayer)
            restoreJob.await()

            // Allow queued mainDispatcher coroutines to finish and persist snapshot.
            val saved = awaitPlaybackSnapshot("user-d") {
                it.shuffleEnabled && it.repeatMode == RepeatMode.ALL
            }
            assertTrue(repository.playbackState.value.shuffleEnabled)
            assertEquals(ShuffleMode.BALANCED, repository.playbackState.value.shuffleMode)
            assertEquals(RepeatMode.ALL, repository.playbackState.value.repeatMode)
            assertTrue(saved.shuffleEnabled)
            assertEquals(RepeatMode.ALL, saved.repeatMode)
            verify { fakePlayer.shuffleModeEnabled = false }
            verify { fakePlayer.repeatMode = Player.REPEAT_MODE_ALL }
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun skipNextAtLastTrack_fetchesRecommendationsAppendsToQueueAndAdvances() = runTest {
        val seed = sampleTrack(id = "seed-1", title = "Pump It", artistName = "Black Eyed Peas", durationSec = 210)
        val likedArtistTrack = sampleTrack(id = "liked-old", title = "Old Fav", artistName = "Daft Punk", durationSec = 200)
        val genericRec = sampleTrack(id = "rec-generic", title = "Random Song", artistName = "Unknown", durationSec = 200)
        val likedArtistRec = sampleTrack(id = "rec-daft", title = "Get Lucky", artistName = "Daft Punk", durationSec = 210)

        libraryDao.upsertLikedTrack(
            com.mood.app.data.local.db.LikedTrackEntity(
                userId = "user-rec",
                trackId = likedArtistTrack.id,
                trackSnapshotJson = likedArtistTrack.toSnapshotJson(json),
                likedAt = 1_000L,
            ),
        )

        val fetchEntered = CompletableDeferred<Unit>()
        val fetchGate = CompletableDeferred<Result<List<Track>>>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.hasNextMediaItem() } returns false
        every { fakePlayer.currentPosition } returns 40_000L
        every { fakePlayer.duration } returns 210_000L

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-rec", email = "rec@mood.test", displayName = "Rec"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val recommender = SpotifyStyleTrackRecommender()
        val musicRepository = mockk<MusicRepository>()
        coEvery { musicRepository.getRelatedTracks(seed, any()) } coAnswers {
            fetchEntered.complete(Unit)
            fetchGate.await()
        }

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            recommender = recommender,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(listOf(seed), startIndex = 0)
            fetchEntered.await()
            repository.skipNext()
            fetchGate.complete(Result.success(listOf(genericRec, likedArtistRec)))

            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (repository.playbackState.value.currentTrack?.id != likedArtistRec.id) {
                        delay(15L)
                    }
                }
            }

            val updatedState = repository.playbackState.value
            assertEquals(likedArtistRec.id, updatedState.currentTrack?.id)
            assertEquals(1, updatedState.currentIndex)
            assertEquals(listOf(seed.id, likedArtistRec.id, genericRec.id), updatedState.queue.map { it.id })
            verify { fakePlayer.addMediaItems(any<List<androidx.media3.common.MediaItem>>()) }
            verify { fakePlayer.seekTo(1, 0L) }
            coVerify(timeout = 2_000L) { libraryRepository.recordHistory("user-rec", likedArtistRec) }
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun earlySkipAtLastTrack_penalizesSkippedArtistOnNextRecommendation() = runTest {
        val trackByDislikedArtist = sampleTrack(
            id = "track-0",
            title = "Track A",
            artistName = "Bad Artist",
            durationSec = 200,
        )
        val neutralTrack = sampleTrack(
            id = "track-1",
            title = "Neutral Track",
            artistName = "Seed Artist",
            durationSec = 200,
        )
        val badFollowUp = sampleTrack(
            id = "bad-followup",
            title = "Track B",
            artistName = "Bad Artist",
            durationSec = 200,
        )
        val freshFollowUp = sampleTrack(
            id = "good-followup",
            title = "Fresh Vibe",
            artistName = "Fresh Artist",
            durationSec = 200,
        )

        val listenerSlot = slot<Player.Listener>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.addListener(capture(listenerSlot)) } returns Unit
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.currentPosition } returns 5_000L
        every { fakePlayer.duration } returns 200_000L
        every { fakePlayer.currentMediaItem } returns neutralTrack.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 1
        every { fakePlayer.hasNextMediaItem() } answers {
            fakePlayer.currentMediaItemIndex == 0
        }

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-skip-penalty", email = "sp@mood.test", displayName = "SP"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val recommender = SpotifyStyleTrackRecommender()
        val musicRepository = mockk<MusicRepository>()
        coEvery { musicRepository.getRelatedTracks(neutralTrack, any()) } returns Result.success(
            listOf(badFollowUp, freshFollowUp),
        )

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            recommender = recommender,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            // Queue has [trackByDislikedArtist, neutralTrack]. Since remaining == 1 from start,
            // wait first or test moving from index 0 -> 1 via early skip at 5s.
            every { fakePlayer.currentMediaItem } returns trackByDislikedArtist.toMediaItem()
            every { fakePlayer.currentMediaItemIndex } returns 0
            repository.playQueue(listOf(trackByDislikedArtist, neutralTrack), startIndex = 0)

            // Early skip track 0 ("Bad Artist") after 5s (< 30s) -> transitions to track 1 ("Seed Artist")
            // which immediately prefetches recommendations for neutralTrack with Bad Artist penalized!
            every { fakePlayer.currentMediaItem } returns neutralTrack.toMediaItem()
            every { fakePlayer.currentMediaItemIndex } returns 1
            repository.skipNext()
            listenerSlot.captured.onMediaItemTransition(
                neutralTrack.toMediaItem(),
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            )

            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (repository.playbackState.value.queue.size < 4) {
                        delay(15L)
                    }
                }
            }

            // Even though badFollowUp was ranked #0 by YouTube related order, Fresh Artist must outrank Bad Artist.
            val appended = repository.playbackState.value.queue.drop(2).map { it.id }
            assertEquals(listOf(freshFollowUp.id, badFollowUp.id), appended)
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun skipNextAtLastTrack_whenAutoplayDisabled_doesNotFetchRecommendations() = runTest {
        val seed = sampleTrack(id = "seed-no-autoplay", title = "Solo Track", durationSec = 180)
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.hasNextMediaItem() } returns false

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-no-autoplay", email = "na@mood.test", displayName = "NA"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>()
        every { settingsRepository.settings } returns MutableStateFlow(UserSettings(autoplayEnabled = false))

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            settingsRepository = settingsRepository,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(listOf(seed), startIndex = 0)
            repository.skipNext()
            withContext(Dispatchers.IO) { delay(50L) }

            coVerify(exactly = 0) { musicRepository.getRelatedTracks(any(), any()) }
            assertEquals(listOf(seed.id), repository.playbackState.value.queue.map { it.id })
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun playNext_andAddToQueue_insertAfterCurrentOrAppendAndStartWhenEmpty() = runTest {
        val t1 = sampleTrack(id = "t1")
        val t2 = sampleTrack(id = "t2")
        val nextTrack = sampleTrack(id = "next")
        val tailTrack = sampleTrack(id = "tail")

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-q", email = "q@mood.test", displayName = "Q"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            // Queue is empty -> playNext starts playback immediately.
            repository.playNext(t1)
            assertEquals(listOf("t1"), repository.playbackState.value.queue.map { it.id })

            // Play [t1, t2] at index 0 -> playNext(nextTrack) inserts at index 1;
            // addToQueue(tailTrack) inserts FIFO at index 2 (after Zone 1 nextTrack, before Zone 2 t2).
            repository.playQueue(listOf(t1, t2), startIndex = 0)
            repository.playNext(nextTrack)
            repository.addToQueue(tailTrack)

            assertEquals(
                listOf("t1", "next", "tail", "t2"),
                repository.playbackState.value.queue.map { it.id },
            )
            assertEquals(setOf("next", "tail"), repository.playbackState.value.userQueuedTrackIds)
            verify { fakePlayer.addMediaItem(1, any()) }
            verify { fakePlayer.addMediaItem(2, any()) }
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun addToQueue_withAutoplayTail_placesManualQueueBeforeAutoplayPromotesDuplicatesAndPrunesOnAdvance() = runTest {
        val song1 = sampleTrack(id = "1", title = "Song 1", artistName = "Artist 1")
        val song2 = sampleTrack(id = "2", title = "Song 2", artistName = "Artist 2")
        val song3 = sampleTrack(id = "3", title = "Song 3", artistName = "Artist 3")
        val autoTracks = listOf("4", "5", "6", "7", "8").map {
            sampleTrack(id = it, title = "Auto $it", artistName = "Auto Artist $it")
        }

        val listenerSlot = slot<Player.Listener>()
        var currentIndex = 0
        val timeline = mutableListOf<androidx.media3.common.MediaItem>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.addListener(capture(listenerSlot)) } returns Unit
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.currentMediaItemIndex } answers { currentIndex }
        every { fakePlayer.currentMediaItem } answers { timeline.getOrNull(currentIndex) }
        every { fakePlayer.mediaItemCount } answers { timeline.size }
        every { fakePlayer.getMediaItemAt(any()) } answers { timeline[firstArg()] }
        every { fakePlayer.setMediaItems(any(), any(), any()) } answers {
            timeline.clear()
            timeline.addAll(firstArg<List<androidx.media3.common.MediaItem>>())
            currentIndex = secondArg()
        }
        every { fakePlayer.addMediaItems(any<List<androidx.media3.common.MediaItem>>()) } answers {
            timeline.addAll(firstArg())
        }
        every { fakePlayer.addMediaItem(any<Int>(), any<androidx.media3.common.MediaItem>()) } answers {
            timeline.add(firstArg(), secondArg())
        }
        every { fakePlayer.removeMediaItem(any<Int>()) } answers {
            timeline.removeAt(firstArg())
            Unit
        }

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-3zone", email = "z@mood.test", displayName = "Z"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>()
        coEvery { musicRepository.getRelatedTracks(song1, any()) } returns Result.success(autoTracks)

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(listOf(song1), startIndex = 0)
            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (repository.playbackState.value.queue.size < 6) {
                        delay(15L)
                    }
                }
            }
            val initialAutoOrder = repository.playbackState.value.queue.drop(1).map { it.id }
            assertEquals(setOf("4", "5", "6", "7", "8"), repository.playbackState.value.autoAppendedTrackIds)
            assertTrue(repository.playbackState.value.userQueuedTrackIds.isEmpty())

            // Complaint #1: addToQueue(2) then addToQueue(3) -> FIFO right after currentIndex, before autoplay tail.
            repository.addToQueue(song2)
            assertEquals(
                listOf("1", "2") + initialAutoOrder,
                repository.playbackState.value.queue.map { it.id },
            )
            assertEquals(setOf("2"), repository.playbackState.value.userQueuedTrackIds)

            repository.addToQueue(song3)
            assertEquals(
                listOf("1", "2", "3") + initialAutoOrder,
                repository.playbackState.value.queue.map { it.id },
            )
            assertEquals(setOf("2", "3"), repository.playbackState.value.userQueuedTrackIds)

            // Promote autoplay track "5" to manual queue -> no duplicate "5" remains in autoplay tail.
            val song5 = autoTracks.first { it.id == "5" }
            repository.addToQueue(song5)
            val expectedAfterPromote = listOf("1", "2", "3", "5") + initialAutoOrder.filterNot { it == "5" }
            assertEquals(expectedAfterPromote, repository.playbackState.value.queue.map { it.id })
            assertEquals(expectedAfterPromote, timeline.map { it.mediaId })
            assertEquals(setOf("2", "3", "5"), repository.playbackState.value.userQueuedTrackIds)
            assertEquals(setOf("4", "6", "7", "8"), repository.playbackState.value.autoAppendedTrackIds)

            // Advancing playback from Song 1 -> Song 2 prunes "2" from userQueuedTrackIds.
            currentIndex = 1
            listenerSlot.captured.onMediaItemTransition(
                song2.toMediaItem(),
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            )
            assertEquals(1, repository.playbackState.value.currentIndex)
            assertEquals(setOf("3", "5"), repository.playbackState.value.userQueuedTrackIds)

            // Removing "3" (index 2) prunes "3" from userQueuedTrackIds.
            repository.removeQueueItem(2)
            assertEquals(setOf("5"), repository.playbackState.value.userQueuedTrackIds)

            // clearQueue clears both user and auto sets.
            repository.clearQueue()
            assertTrue(repository.playbackState.value.userQueuedTrackIds.isEmpty())
            assertTrue(repository.playbackState.value.autoAppendedTrackIds.isEmpty())
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun shuffleModes_protectPinnedUserQueueZone1AcrossBalancedSmartAndOff() = runTest {
        val playlist = listOf("1", "P2", "P3", "P4", "P5", "P6").map {
            sampleTrack(id = it, title = "Playlist $it", artistName = "Playlist Artist $it")
        }
        val u1 = sampleTrack(id = "U1", title = "User One", artistName = "User Artist 1")
        val u2 = sampleTrack(id = "U2", title = "User Two", artistName = "User Artist 2")
        val u3 = sampleTrack(id = "U3", title = "User Three", artistName = "User Artist 3")
        val smartRecs = listOf("S1", "S2", "S3").map {
            sampleTrack(id = it, title = "Smart $it", artistName = "Smart Artist $it")
        }

        val timeline = mutableListOf<androidx.media3.common.MediaItem>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.mediaItemCount } answers { timeline.size }
        every { fakePlayer.getMediaItemAt(any()) } answers { timeline[firstArg()] }
        every { fakePlayer.setMediaItems(any(), any(), any()) } answers {
            timeline.clear()
            timeline.addAll(firstArg<List<androidx.media3.common.MediaItem>>())
        }
        every { fakePlayer.addMediaItem(any<Int>(), any<androidx.media3.common.MediaItem>()) } answers {
            timeline.add(firstArg(), secondArg())
        }
        every { fakePlayer.replaceMediaItems(any(), any(), any()) } answers {
            val from = firstArg<Int>()
            val to = secondArg<Int>().coerceAtMost(timeline.size)
            val replacement = thirdArg<List<androidx.media3.common.MediaItem>>()
            if (from in 0..to) {
                timeline.subList(from, to).clear()
                timeline.addAll(from, replacement)
            }
        }

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-shuffle-z1", email = "sz@mood.test", displayName = "SZ"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>()
        coEvery { musicRepository.getRelatedTracks(any(), any()) } returns Result.success(smartRecs)

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(playlist, startIndex = 0)
            repository.addToQueue(u1)
            repository.addToQueue(u2)
            assertEquals(
                listOf("1", "U1", "U2", "P2", "P3", "P4", "P5", "P6"),
                repository.playbackState.value.queue.map { it.id },
            )

            // OFF -> BALANCED: Zone 1 [U1, U2] must remain pinned in exact FIFO order right after "1".
            repository.toggleShuffle()
            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (repository.playbackState.value.shuffleMode != ShuffleMode.BALANCED) {
                        delay(10L)
                    }
                }
            }
            assertEquals(ShuffleMode.BALANCED, repository.playbackState.value.shuffleMode)
            val balancedIds = repository.playbackState.value.queue.map { it.id }
            assertEquals(listOf("1", "U1", "U2"), balancedIds.take(3))
            assertEquals(setOf("P2", "P3", "P4", "P5", "P6"), balancedIds.drop(3).toSet())
            assertEquals(balancedIds, timeline.map { it.mediaId })

            // BALANCED -> SMART: smart recs weave ONLY into playlist tail, NEVER inside [U1, U2].
            repository.toggleShuffle()
            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (repository.playbackState.value.shuffleMode != ShuffleMode.SMART ||
                        repository.playbackState.value.smartInjectedTrackIds.isEmpty()
                    ) {
                        delay(15L)
                    }
                }
            }
            assertEquals(ShuffleMode.SMART, repository.playbackState.value.shuffleMode)
            val smartIds = repository.playbackState.value.queue.map { it.id }
            assertEquals(listOf("1", "U1", "U2"), smartIds.take(3))
            assertTrue(repository.playbackState.value.smartInjectedTrackIds.none { it in setOf("U1", "U2") })

            // Adding U3 during SMART inserts right after U2 (index 3), before woven playlist tail.
            repository.addToQueue(u3)
            assertEquals(listOf("1", "U1", "U2", "U3"), repository.playbackState.value.queue.take(4).map { it.id })

            // SMART -> OFF: [U1, U2, U3] remain ahead of restored unshuffled [P2..P6], smart injections stripped.
            repository.toggleShuffle()
            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (repository.playbackState.value.shuffleMode != ShuffleMode.OFF) {
                        delay(10L)
                    }
                }
            }
            assertEquals(ShuffleMode.OFF, repository.playbackState.value.shuffleMode)
            assertEquals(
                listOf("1", "U1", "U2", "U3", "P2", "P3", "P4", "P5", "P6"),
                repository.playbackState.value.queue.map { it.id },
            )
            assertEquals(setOf("U1", "U2", "U3"), repository.playbackState.value.userQueuedTrackIds)
            assertTrue(repository.playbackState.value.smartInjectedTrackIds.isEmpty())
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun moveQueueItem_andRemoveQueueItem_syncEngineAndTrackCurrentIndexAcrossShifts() = runTest {
        val t1 = sampleTrack(id = "t1")
        val t2 = sampleTrack(id = "t2")
        val t3 = sampleTrack(id = "t3")

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-qr", email = "qr@mood.test", displayName = "QR"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(listOf(t1, t2, t3), startIndex = 1) // current = t2 (index 1)

            // Move t3 (index 2) before current t2 (to index 0) -> current shifts to index 2!
            repository.moveQueueItem(fromIndex = 2, toIndex = 0)
            assertEquals(listOf("t3", "t1", "t2"), repository.playbackState.value.queue.map { it.id })
            assertEquals(2, repository.playbackState.value.currentIndex)
            assertEquals("t2", repository.playbackState.value.currentTrack?.id)
            verify { fakePlayer.moveMediaItem(2, 0) }

            // Remove t3 (index 0, before current) -> current shifts back to index 1!
            repository.removeQueueItem(index = 0)
            assertEquals(listOf("t1", "t2"), repository.playbackState.value.queue.map { it.id })
            assertEquals(1, repository.playbackState.value.currentIndex)
            assertEquals("t2", repository.playbackState.value.currentTrack?.id)
            verify { fakePlayer.removeMediaItem(0) }
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun sleepTimer_countdownAndEndOfTrack_updateStateSuppressCrossfadeAndRestoreFadeGain() = runTest {
        val t1 = sampleTrack(id = "t1", title = "Song One")
        val t2 = sampleTrack(id = "t2", title = "Song Two")
        val t3 = sampleTrack(id = "t3", title = "Song Three")
        val listenerSlot = slot<Player.Listener>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.addListener(capture(listenerSlot)) } returns Unit
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns true
        every { fakePlayer.hasNextMediaItem() } returns false

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-s", email = "s@mood.test", displayName = "Sleep"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>(relaxed = true)
        val audioCoordinator = PlaybackAudioCoordinator(
            loudnessNormalizationEnabled = MutableStateFlow(true),
            crossfadeDurationSec = MutableStateFlow(5),
        )

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            audioCoordinator = audioCoordinator,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(listOf(t1, t2, t3), startIndex = 0)

            // 1. Minutes timer activates countdown state and cancels cleanly back to gain 1f
            repository.setSleepTimerMinutes(15)
            val countdown = repository.playbackState.value.sleepTimer as? SleepTimerState.Countdown
            assertTrue(countdown != null && countdown.remainingMs > 0L)
            assertFalse(audioCoordinator.suppressCrossfadeForSleepTimer)

            audioCoordinator.setSleepFadeGain(0.3f)
            repository.cancelSleepTimer()
            assertEquals(SleepTimerState.Off, repository.playbackState.value.sleepTimer)
            assertEquals(1f, audioCoordinator.sleepFadeGain, 1e-5f)

            // 2. EndOfTrack timer sets trackId, suppresses crossfade, and blocks Autoplay on STATE_ENDED
            repository.setSleepTimerEndOfTrack()
            val eot = repository.playbackState.value.sleepTimer as? SleepTimerState.EndOfTrack
            assertEquals("t1", eot?.trackId)
            assertTrue(audioCoordinator.suppressCrossfadeForSleepTimer)

            listenerSlot.captured.onPlaybackStateChanged(Player.STATE_ENDED)
            assertEquals(SleepTimerState.Off, repository.playbackState.value.sleepTimer)
            assertFalse(audioCoordinator.suppressCrossfadeForSleepTimer)
            coVerify(exactly = 0) { musicRepository.getRelatedTracks(any(), any()) }
            coVerify(exactly = 0) { musicRepository.searchTracks(any(), any(), any(), any()) }
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun setUpNextTuning_preservesUserQueueAndExplicitTracks_replacesAutoTail_andResetsOnPlayOrClear() = runTest {
        val current = sampleTrack(id = "seed", title = "City Horizon", artistName = "Coldplay")
        val explicitNext = sampleTrack(id = "explicit-1", title = "Playlist Track", artistName = "Muse")
        val userQueued = sampleTrack(id = "manual-1", title = "Manual Pick", artistName = "Keane")

        val initialWave = listOf(
            sampleTrack(id = "auto-old-1", title = "Club Party Anthem", artistName = "Calvin Harris"),
            sampleTrack(id = "auto-old-2", title = "Workout Power Bass", artistName = "David Guetta"),
        )
        val tunedWave = listOf(
            sampleTrack(id = "auto-en", title = "Dance Party Energy", artistName = "Tiesto"),
            sampleTrack(id = "auto-ch", title = "Midnight Coffee Acoustic", artistName = "John Mayer"),
            sampleTrack(id = "auto-sd", title = "Heartbreak Tears", artistName = "Adele"),
        )

        val listenerSlot = slot<Player.Listener>()
        var currentIndex = 0
        val timeline = mutableListOf<androidx.media3.common.MediaItem>()
        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.addListener(capture(listenerSlot)) } returns Unit
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.currentMediaItemIndex } answers { currentIndex }
        every { fakePlayer.currentMediaItem } answers { timeline.getOrNull(currentIndex) }
        every { fakePlayer.mediaItemCount } answers { timeline.size }
        every { fakePlayer.getMediaItemAt(any()) } answers { timeline[firstArg()] }
        every { fakePlayer.setMediaItems(any(), any(), any()) } answers {
            timeline.clear()
            timeline.addAll(firstArg<List<androidx.media3.common.MediaItem>>())
            currentIndex = secondArg()
        }
        every { fakePlayer.addMediaItems(any<List<androidx.media3.common.MediaItem>>()) } answers {
            timeline.addAll(firstArg())
        }
        every { fakePlayer.addMediaItem(any<Int>(), any<androidx.media3.common.MediaItem>()) } answers {
            timeline.add(firstArg(), secondArg())
        }
        every { fakePlayer.removeMediaItem(any<Int>()) } answers {
            timeline.removeAt(firstArg())
            Unit
        }
        every { fakePlayer.removeMediaItems(any(), any()) } answers {
            val from = firstArg<Int>()
            val to = secondArg<Int>()
            if (from in 0..to && to <= timeline.size) {
                timeline.subList(from, to).clear()
            }
        }

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-tuning", email = "t@mood.test", displayName = "T"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>()
        var fetchCount = 0
        coEvery { musicRepository.getRelatedTracks(current, any()) } answers {
            fetchCount += 1
            if (fetchCount == 1) Result.success(initialWave) else Result.success(tunedWave)
        }

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            playerConnector = { fakePlayer },
        )
        val repository = PlayerRepositoryImpl(controllerManager)

        try {
            repository.playQueue(listOf(current, explicitNext), startIndex = 0)
            assertEquals(UpNextTuning.BALANCED, repository.playbackState.value.upNextTuning)

            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (repository.playbackState.value.autoAppendedTrackIds.isEmpty()) {
                        delay(15L)
                    }
                }
            }
            repository.addToQueue(userQueued)
            assertTrue(userQueued.id in repository.playbackState.value.userQueuedTrackIds)

            repository.setUpNextTuning(UpNextTuning.CHILLER)
            assertEquals(UpNextTuning.CHILLER, repository.playbackState.value.upNextTuning)

            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while ("auto-ch" !in repository.playbackState.value.autoAppendedTrackIds) {
                        delay(15L)
                    }
                }
            }

            val tunedState = repository.playbackState.value
            val tunedIds = tunedState.queue.map { it.id }
            assertEquals(UpNextTuning.CHILLER, tunedState.upNextTuning)
            // Current, Zone 1 userQueued, and explicit playlist track must remain untouched and in order
            assertEquals(listOf("seed", "manual-1", "explicit-1"), tunedIds.take(3))
            assertEquals(setOf("manual-1"), tunedState.userQueuedTrackIds)
            // Stale auto-appended tracks were stripped and replaced by CHILLER wave
            assertFalse("auto-old-1" in tunedIds)
            assertFalse("auto-old-2" in tunedIds)
            val newAutoTail = tunedIds.drop(3)
            assertTrue(
                "Expected chill/sad tracks to lead CHILLER wave ahead of energetic track, got $newAutoTail",
                newAutoTail.first() in setOf("auto-ch", "auto-sd") &&
                    newAutoTail.last() == "auto-en",
            )

            // playQueue resets tuning back to BALANCED
            repository.playQueue(listOf(current, explicitNext), startIndex = 0)
            assertEquals(UpNextTuning.BALANCED, repository.playbackState.value.upNextTuning)

            // clearQueue also resets tuning back to BALANCED
            repository.setUpNextTuning(UpNextTuning.UPBEAT)
            assertEquals(UpNextTuning.UPBEAT, repository.playbackState.value.upNextTuning)
            repository.clearQueue()
            assertEquals(UpNextTuning.BALANCED, repository.playbackState.value.upNextTuning)
        } finally {
            repository.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    private suspend fun awaitPlaybackSnapshot(
        userId: String,
        timeoutMs: Long = 5_000L,
        predicate: (PlaybackSnapshot) -> Boolean,
    ): PlaybackSnapshot = withContext(Dispatchers.IO) {
        withTimeout(timeoutMs) {
            while (true) {
                val snapshot = playbackPreferences.readPlaybackSnapshot(userId).first()
                if (predicate(snapshot)) {
                    return@withTimeout snapshot
                }
                delay(15L)
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }
    }

    private fun sampleTrack(
        id: String,
        title: String = "Track $id",
        artistName: String = "Artist",
        albumName: String = "Album",
        durationSec: Int = 180,
        artworkUrl: String = "https://cdn.jamendo.com/art/$id.jpg",
        streamUrl: String = "https://cdn.jamendo.com/stream/$id.mp3",
    ): Track = Track(
        id = id,
        title = title,
        artistName = artistName,
        albumName = albumName,
        albumId = "album-$id",
        durationSec = durationSec,
        artworkUrl = artworkUrl,
        streamUrl = streamUrl,
        downloadUrl = null,
        isDownloadAllowed = false,
    )
}
