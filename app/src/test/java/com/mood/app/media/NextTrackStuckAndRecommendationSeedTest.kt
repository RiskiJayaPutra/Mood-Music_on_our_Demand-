package com.mood.app.media

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.remote.youtube.YouTubeRadioService
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.RelatedTrackBundle
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.GetTracksByMoodUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.home.HomeViewModel
import com.mood.app.feature.search.SearchViewModel
import com.mood.app.media.controller.PlayerControllerManager
import com.mood.app.media.controller.toMediaItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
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
class NextTrackStuckAndRecommendationSeedTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sampleTrack(
        id: String,
        title: String,
        artistName: String = "The Weeknd",
        trustTier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        catalogSource: TrackCatalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
    ) = Track(
        id = id,
        title = title,
        artistName = artistName,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 210,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        channelTrustTier = trustTier,
        catalogSource = catalogSource,
        viewCount = 5_000_000L,
    )

    private fun createControllerHarness(
        musicRepository: MusicRepository,
        fakePlayer: Player,
    ): Pair<PlayerControllerManager, CoroutineScope> {
        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = managerScope,
            produceFile = { File(tempFolder.root, "prefs_${System.nanoTime()}.preferences_pb") },
        )
        val playbackPreferences = PlaybackPreferencesDataSource(dataStore)
        val libraryDao = mockk<LibraryDao>(relaxed = true)
        every { libraryDao.observeLikedTracks(any()) } returns flowOf(emptyList())
        every { libraryDao.observeHistory(any(), any()) } returns flowOf(emptyList())
        every { libraryDao.observeRecommendationAffinities(any(), any()) } returns flowOf(emptyList())
        val downloadOwnershipDao = mockk<DownloadOwnershipDao>(relaxed = true)
        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-next-test", email = "test@mood.app", displayName = "Tester"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val manager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            recommender = SpotifyStyleTrackRecommender(),
            playerConnector = { fakePlayer },
        )
        return manager to managerScope
    }

    @Test
    fun skipNext_recoversAfterEmptyInitialPrefetch_insteadOfStickingOnZombieDeferred() = runTest {
        val seed = sampleTrack(
            id = "hk-weeknd-1",
            title = "Hongkong - The Weeknd",
            artistName = "Fan Upload Channel",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
        )
        val nextOfficial = sampleTrack(
            id = "blinding-lights",
            title = "Blinding Lights",
            artistName = "The Weeknd",
        )
        val callCount = AtomicInteger(0)

        val musicRepository = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepository.getRelatedTrackBundle(any(), any(), any()) } answers {
            // Call 1 (initial prefetch): simulates transient empty/timeout result
            if (callCount.incrementAndGet() == 1) {
                Result.success(RelatedTrackBundle(emptyList()))
            } else {
                Result.success(RelatedTrackBundle(listOf(nextOfficial)))
            }
        }
        coEvery { musicRepository.searchTracks(any(), any(), any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepository.getTrendingTracks(any(), any()) } returns Result.success(emptyList())

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns true
        every { fakePlayer.hasNextMediaItem() } returns false
        every { fakePlayer.currentMediaItem } returns seed.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.duration } returns 210_000L

        val (manager, managerScope) = createControllerHarness(musicRepository, fakePlayer)
        try {
            manager.playQueue(listOf(seed), startIndex = 0)
            // Wait for the first empty prefetch to complete
            withContext(Dispatchers.IO) {
                withTimeout(3_000L) {
                    while (callCount.get() < 1) delay(15L)
                }
                delay(150L)
            }
            assertEquals(seed.id, manager.playbackState.value.currentTrack?.id)

            // User taps Next manually -> must retry instead of returning stale empty Deferred!
            manager.skipNext()

            withContext(Dispatchers.IO) {
                withTimeout(4_000L) {
                    while (manager.playbackState.value.currentTrack?.id != nextOfficial.id) {
                        delay(20L)
                    }
                }
            }
            assertEquals(nextOfficial.id, manager.playbackState.value.currentTrack?.id)
        } finally {
            manager.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun skipNext_fallsBackToTrendingOfficial_whenRelatedAndSearchReturnOnlyNonOfficialOrEmpty() = runTest {
        val seed = sampleTrack(
            id = "rare-fan-1",
            title = "Hongkong - The Weeknd",
            artistName = "Unknown Fan Uploader",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
        )
        val nonOfficialRelated = sampleTrack(
            id = "unoff-rel-1",
            title = "Random Cover Song",
            artistName = "Random Cover Channel",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_RELATED,
        )
        val trendingOfficial = sampleTrack(
            id = "trending-official-1",
            title = "Die For You",
            artistName = "The Weeknd",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )

        val musicRepository = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepository.getRelatedTrackBundle(any(), any(), any()) } returns
            Result.success(RelatedTrackBundle(listOf(nonOfficialRelated)))
        coEvery { musicRepository.searchTracks(any(), any(), any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepository.getTrendingTracks(any(), any()) } returns Result.success(listOf(trendingOfficial))

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns true
        every { fakePlayer.hasNextMediaItem() } returns false
        every { fakePlayer.currentMediaItem } returns seed.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.duration } returns 210_000L

        val (manager, managerScope) = createControllerHarness(musicRepository, fakePlayer)
        try {
            manager.playQueue(listOf(seed), startIndex = 0)
            manager.skipNext()

            withContext(Dispatchers.IO) {
                withTimeout(4_000L) {
                    while (manager.playbackState.value.currentTrack?.id != trendingOfficial.id) {
                        delay(20L)
                    }
                }
            }
            assertEquals(trendingOfficial.id, manager.playbackState.value.currentTrack?.id)
        } finally {
            manager.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun skipNext_advancesPastRepeatOne_onSingleTrackQueue() = runTest {
        val seed = sampleTrack(id = "seed-rep1", title = "Starboy", artistName = "The Weeknd")
        val nextOfficial = sampleTrack(id = "next-rep1", title = "Save Your Tears", artistName = "The Weeknd")

        val musicRepository = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepository.getRelatedTrackBundle(any(), any(), any()) } returns
            Result.success(RelatedTrackBundle(listOf(nextOfficial)))

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns true
        every { fakePlayer.hasNextMediaItem() } returns false
        every { fakePlayer.currentMediaItem } returns seed.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.duration } returns 210_000L

        val (manager, managerScope) = createControllerHarness(musicRepository, fakePlayer)
        try {
            // Enable RepeatMode.ONE (cycle OFF -> ALL -> ONE)
            manager.cycleRepeatMode()
            manager.cycleRepeatMode()
            withContext(Dispatchers.IO) {
                withTimeout(2_000L) {
                    while (manager.playbackState.value.repeatMode != RepeatMode.ONE) delay(10L)
                }
            }

            manager.playQueue(listOf(seed), startIndex = 0)
            assertEquals(RepeatMode.ONE, manager.playbackState.value.repeatMode)
            assertEquals(1, manager.playbackState.value.queue.size)

            // Manual skipNext must STILL advance to next track despite RepeatMode.ONE!
            manager.skipNext()

            withContext(Dispatchers.IO) {
                withTimeout(4_000L) {
                    while (manager.playbackState.value.currentTrack?.id != nextOfficial.id) {
                        delay(20L)
                    }
                }
            }
            assertEquals(nextOfficial.id, manager.playbackState.value.currentTrack?.id)
        } finally {
            manager.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun searchAndHomeRecommendedTrackClick_seedsSingleTrack_whileQuickResumeKeepsSequentialList() = runTest {
        val trackA = sampleTrack(id = "rec-a", title = "Song A", artistName = "Artist A")
        val trackB = sampleTrack(id = "rec-b", title = "Song B", artistName = "Artist B")
        val trackC = sampleTrack(id = "rec-c", title = "Song C", artistName = "Artist C")

        val musicRepository = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepository.getTrendingTracks(any(), any()) } returns Result.success(listOf(trackA, trackB, trackC))
        coEvery { musicRepository.getTracksByMood(any(), any(), any()) } returns Result.success(listOf(trackA, trackB, trackC))
        coEvery { musicRepository.getCuratedPlaylists(any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepository.getRelatedTrackBundle(any(), any(), any()) } returns
            Result.success(RelatedTrackBundle(listOf(trackA, trackB, trackC)))

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "u-seed", email = "u@mood.app", displayName = "User"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepository.observeLikedTrackIds(any()) } returns flowOf(emptySet())
        every { libraryRepository.observeLikedTracks(any()) } returns flowOf(emptyList())
        every { libraryRepository.observePlaylists(any()) } returns flowOf(emptyList())
        every { libraryRepository.observeHistory(any()) } returns flowOf(listOf(trackA, trackB, trackC))
        every { libraryRepository.observeTrackAffinities(any()) } returns flowOf(emptyList())
        every { libraryRepository.observeAllTrackAffinities(any()) } returns flowOf(emptyList())
        every { libraryRepository.observeRecentSearches(any()) } returns flowOf(emptyList())

        val downloadRepository = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepository.observeDownloadStates(any()) } returns flowOf(emptyMap())
        val playerRepository = mockk<PlayerRepository>(relaxed = true)

        val searchVm = SearchViewModel(
            searchTracksUseCase = SearchTracksUseCase(musicRepository),
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository),
            downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository),
            searchNavigationCoordinator = null,
        )
        advanceUntilIdle()
        assertTrue(searchVm.uiState.value.recommendedTracks.size >= 2)

        // Clicking trackB in Search "Rekomendasi Cepat" must seed a 1-track queue [trackB]
        searchVm.playRecommendedTrack(trackB)
        advanceUntilIdle()
        coVerify(exactly = 1) { playerRepository.playQueue(listOf(trackB), 0) }

        val homeVm = HomeViewModel(
            getTracksByMoodUseCase = GetTracksByMoodUseCase(musicRepository),
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository),
            downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository),
        )
        advanceUntilIdle()

        // Clicking trackC in Home "Mungkin Kamu Suka" must seed a 1-track queue [trackC]
        homeVm.playRecommendedTrack(trackC)
        advanceUntilIdle()
        coVerify(exactly = 1) { playerRepository.playQueue(listOf(trackC), 0) }

        // Option B: Clicking trackB in Home "Lanjutkan Mendengarkan" (Quick Resume) keeps sequential list
        homeVm.playQuickResumeTrack(trackB)
        advanceUntilIdle()
        coVerify(exactly = 1) { playerRepository.playQueue(listOf(trackA, trackB, trackC), 1) }
    }

    @Test
    fun skipNext_setsPreparingNextFlag_whenNetworkTakesOverOneSecond() = runTest {
        val seed = sampleTrack(id = "slow-seed", title = "Hongkong - The Weeknd", artistName = "Fan Channel")
        val nextOfficial = sampleTrack(id = "slow-next", title = "After Hours", artistName = "The Weeknd")

        val musicRepository = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepository.getRelatedTrackBundle(any(), any(), any()) } coAnswers {
            delay(1_350L)
            Result.success(RelatedTrackBundle(listOf(nextOfficial)))
        }

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns true
        every { fakePlayer.hasNextMediaItem() } returns false
        every { fakePlayer.currentMediaItem } returns seed.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.duration } returns 210_000L

        val (manager, managerScope) = createControllerHarness(musicRepository, fakePlayer)
        try {
            manager.playQueue(listOf(seed), startIndex = 0)
            manager.skipNext()

            var sawPreparingTrue = false
            withContext(Dispatchers.IO) {
                withTimeout(4_000L) {
                    while (manager.playbackState.value.currentTrack?.id != nextOfficial.id) {
                        if (manager.playbackState.value.isPreparingNextTrack) {
                            sawPreparingTrue = true
                        }
                        delay(25L)
                    }
                }
            }
            assertTrue("Expected isPreparingNextTrack to turn true when Next takes > 1s", sawPreparingTrue)
            assertEquals(false, manager.playbackState.value.isPreparingNextTrack)
            assertEquals(nextOfficial.id, manager.playbackState.value.currentTrack?.id)
        } finally {
            manager.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun extractCandidateArtistForQuery_extractsTheWeekndFromFanUploadTitle() {
        val fanUpload = sampleTrack(
            id = "fan-hk",
            title = "Hongkong - The Weeknd (Unreleased Audio)",
            artistName = "Chill Vibes Archive",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
        )
        assertEquals("The Weeknd", YouTubeRadioService.extractCandidateArtistForQuery(fanUpload))
    }
}
