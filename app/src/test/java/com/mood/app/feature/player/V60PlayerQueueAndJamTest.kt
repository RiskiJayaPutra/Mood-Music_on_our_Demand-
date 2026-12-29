package com.mood.app.feature.player

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.remote.cloud.MoodJamClient
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.JamParticipant
import com.mood.app.domain.model.JamRoomState
import com.mood.app.domain.model.JamTrack
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UpNextTuning
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.search.SearchNavigationCoordinator
import com.mood.app.media.audio.BluetoothAudioDeviceObserver
import com.mood.app.media.audio.BluetoothAutoEqCoordinator
import com.mood.app.media.audio.ConnectedAudioOutput
import com.mood.app.media.controller.PlayerControllerManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V60PlayerQueueAndJamTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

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
            produceFile = { File(tempFolder.root, "v60_player_${System.nanoTime()}.preferences_pb") },
        )
        playbackPreferences = PlaybackPreferencesDataSource(dataStore)
    }

    @After
    fun tearDown() {
        database.close()
        dataStoreScope.cancel()
    }

    @Test
    fun playerControllerManager_persistsAndRestoresUserQueuedTrackIdsAcrossColdRestart() = runTest {
        val uid = "user-v60"
        val authRepo = mockk<AuthRepository>(relaxed = true)
        every { authRepo.currentUser } returns MutableStateFlow(UserProfile(uid, "v60@mood.app", "V60 User"))
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepo.fetchRemotePlaybackSession(any()) } returns null

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.currentPosition } returns 25_000L
        every { fakePlayer.duration } returns 180_000L
        every { fakePlayer.mediaItemCount } returns 0
        every { fakePlayer.currentMediaItemIndex } returns 0

        val scope1 = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        val manager1 = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            json = json,
            scope = scope1,
            mainDispatcher = Dispatchers.Unconfined,
            playerConnector = { fakePlayer },
        )

        val t0 = sampleTrack("t0", "Current Song")
        val t1 = sampleTrack("t1", "Playlist Next")
        val t2 = sampleTrack("t2", "Playlist Later")
        val tQueuedNext = sampleTrack("t-next", "User Play Next")
        val tQueuedEnd = sampleTrack("t-queue", "User Swiped To Queue")

        try {
            manager1.playQueue(listOf(t0, t1, t2), startIndex = 0)
            every { fakePlayer.mediaItemCount } returns 3
            every { fakePlayer.currentMediaItemIndex } returns 0

            manager1.playNext(tQueuedNext)
            every { fakePlayer.mediaItemCount } returns 4
            manager1.addToQueue(tQueuedEnd)
            every { fakePlayer.mediaItemCount } returns 5

            // Wait for async DataStore + Room snapshot persistence coroutine to commit
            val persisted = withContext(Dispatchers.Default) {
                withTimeout(5_000L) {
                    var rows = libraryDao.getPersistedQueue(uid)
                    while (rows.size < 5) {
                        delay(20L)
                        rows = libraryDao.getPersistedQueue(uid)
                    }
                    rows
                }
            }
            assertEquals(listOf("t0", "t-next", "t-queue", "t1", "t2"), persisted.map { it.trackId })
            assertEquals(
                listOf(false, true, true, false, false),
                persisted.map { it.isUserQueued },
            )
        } finally {
            scope1.cancel()
        }

        // Simulate cold restart with brand-new PlayerControllerManager instance
        val scope2 = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        val fakePlayer2 = mockk<Player>(relaxed = true)
        every { fakePlayer2.playbackState } returns Player.STATE_READY
        every { fakePlayer2.mediaItemCount } returns 0

        val manager2 = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            json = json,
            scope = scope2,
            mainDispatcher = Dispatchers.Unconfined,
            playerConnector = { fakePlayer2 },
        )

        try {
            manager2.restoreForUser(uid)
            val restored = manager2.playbackState.value
            assertEquals(listOf("t0", "t-next", "t-queue", "t1", "t2"), restored.queue.map { it.id })
            assertEquals("t0", restored.currentTrack?.id)
            assertEquals(setOf("t-next", "t-queue"), restored.userQueuedTrackIds)
        } finally {
            scope2.cancel()
        }
    }

    @Test
    fun playerControllerManager_bluetoothAutoEqSwitchesOnConnectAndRestoresOnDisconnect() = runTest {
        val btOutputFlow = MutableStateFlow<ConnectedAudioOutput?>(null)
        val btObserver = mockk<BluetoothAudioDeviceObserver>(relaxed = true)
        every { btObserver.activeBluetoothOutput } returns btOutputFlow

        val settingsFlow = MutableStateFlow(
            UserSettings(
                equalizer = EqualizerSettings.fromPreset(EqualizerPreset.FLAT, enabled = false),
                bluetoothEqAutoSwitchEnabled = true,
                bluetoothEqPresets = mapOf("bt:airpods_pro" to EqualizerPreset.BASS_BOOST),
            ),
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepo.settings } returns settingsFlow
        coEvery { settingsRepo.selectEqualizerPreset(any()) } answers {
            val preset = firstArg<EqualizerPreset>()
            settingsFlow.value = settingsFlow.value.copy(
                equalizer = EqualizerSettings.fromPreset(preset, enabled = true),
            )
        }
        coEvery { settingsRepo.resetEqualizer() } answers {
            settingsFlow.value = settingsFlow.value.copy(
                equalizer = EqualizerSettings.fromPreset(EqualizerPreset.FLAT, enabled = false),
            )
        }

        val authRepo = mockk<AuthRepository>(relaxed = true)
        every { authRepo.currentUser } returns MutableStateFlow(null)
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        val coordinator = BluetoothAutoEqCoordinator()
        try {
            PlayerControllerManager(
                preferencesDataSource = playbackPreferences,
                libraryDao = libraryDao,
                downloadOwnershipDao = downloadOwnershipDao,
                authRepository = authRepo,
                libraryRepository = libraryRepo,
                json = json,
                scope = scope,
                mainDispatcher = Dispatchers.Unconfined,
                settingsRepository = settingsRepo,
                bluetoothAudioDeviceObserver = btObserver,
                bluetoothAutoEqCoordinator = coordinator,
                playerConnector = { mockk(relaxed = true) },
            )

            // Connect AirPods Pro -> auto-switches to BASS_BOOST
            btOutputFlow.value = ConnectedAudioOutput(
                deviceKey = "bt:airpods_pro",
                displayName = "AirPods Pro",
                isBluetooth = true,
            )
            coVerify(exactly = 1) { settingsRepo.selectEqualizerPreset(EqualizerPreset.BASS_BOOST) }
            assertEquals(EqualizerPreset.BASS_BOOST, settingsFlow.value.equalizer.preset)
            assertTrue(settingsFlow.value.equalizer.enabled)

            // Disconnect AirPods Pro -> restores flat/disabled baseline
            btOutputFlow.value = null
            coVerify(exactly = 1) { settingsRepo.resetEqualizer() }
            assertEquals(EqualizerPreset.FLAT, settingsFlow.value.equalizer.preset)
            assertFalse(settingsFlow.value.equalizer.enabled)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun playerViewModel_upNextTuningAndBluetoothAutoEqSettingsDelegateProperly() = runTest {
        val env = createViewModelEnv(jamEnabled = false)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            env.viewModel.uiState.collect {}
        }

        val btDevice = ConnectedAudioOutput("bt:sony_xm5", "WH-1000XM5", isBluetooth = true)
        env.btOutputFlow.value = btDevice
        env.playbackFlow.value = PlaybackState(upNextTuning = UpNextTuning.UPBEAT)
        advanceUntilIdle()

        assertEquals(UpNextTuning.UPBEAT, env.viewModel.uiState.value.upNextTuning)
        assertEquals(btDevice, env.viewModel.uiState.value.activeBluetoothDevice)

        env.viewModel.onSelectUpNextTuning(UpNextTuning.CHILLER)
        verify(exactly = 1) { env.playerRepo.setUpNextTuning(UpNextTuning.CHILLER) }

        env.viewModel.onToggleBluetoothAutoSwitch(false)
        env.viewModel.onSelectBluetoothDevicePreset("bt:sony_xm5", EqualizerPreset.VOCAL)
        env.viewModel.onSelectBluetoothDevicePreset("bt:sony_xm5", null)
        advanceUntilIdle()

        coVerify(exactly = 1) { env.settingsRepo.setBluetoothEqAutoSwitchEnabled(false) }
        coVerify(exactly = 1) { env.settingsRepo.setBluetoothDeviceEqPreset("bt:sony_xm5", EqualizerPreset.VOCAL) }
        coVerify(exactly = 1) { env.settingsRepo.setBluetoothDeviceEqPreset("bt:sony_xm5", null) }
        collector.cancel()
    }

    @Test
    fun playerViewModel_jamUnconfiguredEmitsClearSnackbarMessage() = runTest {
        val env = createViewModelEnv(jamEnabled = false)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            env.viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertFalse(env.viewModel.uiState.value.isJamCloudAvailable)

        env.viewModel.events.test {
            env.viewModel.createJamRoom()
            assertEquals(PlayerViewModel.JAM_CLOUD_UNCONFIGURED_MESSAGE, awaitItem())

            env.viewModel.joinJamRoom("A7K9M2")
            assertEquals(PlayerViewModel.JAM_CLOUD_UNCONFIGURED_MESSAGE, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertNull(env.viewModel.uiState.value.jamRoomState)
        collector.cancel()
    }

    @Test
    fun playerViewModel_jamCreateObserveAndLeaveUpdatesRoomState() = runTest {
        val env = createViewModelEnv(jamEnabled = true)
        val liveSnapshots = MutableSharedFlow<JamRoomState>(extraBufferCapacity = 4)
        val initialRoom = JamRoomState(
            roomCode = "J7K9M2",
            hostUserId = "user-1",
            hostDisplayName = "Listener",
            currentTrack = JamTrack("t1", "Midnight City", "M83"),
            queue = emptyList(),
            isPlaying = true,
            positionMs = 10_000L,
            updatedAtMs = 1_000L,
            revision = 1L,
            participants = listOf(
                JamParticipant("user-1", "Listener", isHost = true, joinedAtMs = 1_000L),
            ),
        )
        val updatedRoom = initialRoom.copy(
            revision = 2L,
            participants = initialRoom.participants + JamParticipant(
                userId = "user-2",
                displayName = "Budi",
                isHost = false,
                joinedAtMs = 2_000L,
            ),
        )

        coEvery {
            env.jamClient.createRoom(any(), any(), any())
        } returns Result.success(initialRoom)
        every {
            env.jamClient.observeRoom("J7K9M2", any(), any())
        } returns liveSnapshots

        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            env.viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertTrue(env.viewModel.uiState.value.isJamCloudAvailable)

        env.viewModel.createJamRoom()
        advanceUntilIdle()

        assertNotNull(env.viewModel.uiState.value.jamRoomState)
        assertEquals("J7K9M2", env.viewModel.uiState.value.jamRoomState?.roomCode)
        assertEquals(1, env.viewModel.uiState.value.jamRoomState?.participants?.size)

        // Live WebSocket room snapshot updates participant list
        liveSnapshots.tryEmit(updatedRoom)
        advanceUntilIdle()
        assertEquals(2, env.viewModel.uiState.value.jamRoomState?.participants?.size)

        // Leave room resets state cleanly
        env.viewModel.leaveJamRoom()
        advanceUntilIdle()
        assertNull(env.viewModel.uiState.value.jamRoomState)
        collector.cancel()
    }

    private data class ViewModelTestEnv(
        val viewModel: PlayerViewModel,
        val playerRepo: PlayerRepository,
        val settingsRepo: SettingsRepository,
        val jamClient: MoodJamClient,
        val playbackFlow: MutableStateFlow<PlaybackState>,
        val btOutputFlow: MutableStateFlow<ConnectedAudioOutput?>,
    )

    private fun createViewModelEnv(jamEnabled: Boolean): ViewModelTestEnv {
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        val authRepo = mockk<AuthRepository>(relaxed = true)
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        val lyricsRepo = mockk<LyricsRepository>(relaxed = true)
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        val btObserver = mockk<BluetoothAudioDeviceObserver>(relaxed = true)
        val jamClient = mockk<MoodJamClient>(relaxed = true)

        val playbackFlow = MutableStateFlow(PlaybackState())
        val userFlow = MutableStateFlow<UserProfile?>(
            UserProfile(uid = "user-1", email = "listener@mood.app", displayName = "Listener"),
        )
        val btOutputFlow = MutableStateFlow<ConnectedAudioOutput?>(null)
        val settingsFlow = MutableStateFlow(UserSettings())

        every { playerRepo.playbackState } returns playbackFlow
        every { authRepo.currentUser } returns userFlow
        every { libraryRepo.observeLikedTrackIds(any()) } returns MutableStateFlow(emptySet())
        every { downloadRepo.observeDownloadStates(any()) } returns MutableStateFlow(emptyMap<String, DownloadState>())
        every { libraryRepo.observePlaylists(any()) } returns MutableStateFlow(emptyList<Playlist>())
        every { lyricsRepo.observeLyrics(any()) } returns flowOf(LyricsState.Unavailable)
        every { settingsRepo.settings } returns settingsFlow
        every { btObserver.activeBluetoothOutput } returns btOutputFlow
        every { jamClient.isEnabled } returns jamEnabled

        val viewModel = PlayerViewModel(
            playerRepository = playerRepo,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepo, libraryRepo),
            downloadTrackUseCase = DownloadTrackUseCase(authRepo, downloadRepo),
            lyricsRepository = lyricsRepo,
            searchNavigationCoordinator = SearchNavigationCoordinator(),
            settingsRepository = settingsRepo,
            startTrackRadioUseCase = null,
            musicRepository = null,
            bluetoothAudioDeviceObserver = btObserver,
            moodJamClient = jamClient,
        )
        return ViewModelTestEnv(
            viewModel = viewModel,
            playerRepo = playerRepo,
            settingsRepo = settingsRepo,
            jamClient = jamClient,
            playbackFlow = playbackFlow,
            btOutputFlow = btOutputFlow,
        )
    }

    private fun sampleTrack(id: String, title: String): Track = Track(
        id = id,
        title = title,
        artistName = "MOOD Artist",
        albumName = "MOOD Album",
        albumId = "alb-1",
        durationSec = 180,
        artworkUrl = "https://example.com/$id.jpg",
        streamUrl = "https://example.com/$id.m4a",
        downloadUrl = null,
        isDownloadAllowed = false,
    )
}
