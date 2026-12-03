package com.mood.app.feature

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.SearchFilterType
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.GetTracksByMoodUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.auth.AuthViewModel
import com.mood.app.feature.home.HomeViewModel
import com.mood.app.feature.library.PlaylistDetailViewModel
import com.mood.app.feature.search.SearchNavigationCoordinator
import com.mood.app.feature.search.SearchViewModel
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.domain.recommendation.TimeOfDayRecommender
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val testDispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(testDispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FeatureViewModelsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var authRepository: AuthRepository
    private lateinit var musicRepository: MusicRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var downloadRepository: DownloadRepository
    private lateinit var playerRepository: PlayerRepository
    private lateinit var currentUserFlow: MutableStateFlow<UserProfile?>

    private lateinit var getTracksByMoodUseCase: GetTracksByMoodUseCase
    private lateinit var searchTracksUseCase: SearchTracksUseCase
    private lateinit var toggleLikeTrackUseCase: ToggleLikeTrackUseCase
    private lateinit var downloadTrackUseCase: DownloadTrackUseCase

    @Before
    fun setUp() {
        authRepository = mockk(relaxed = true)
        musicRepository = mockk(relaxed = true)
        libraryRepository = mockk(relaxed = true)
        downloadRepository = mockk(relaxed = true)
        playerRepository = mockk(relaxed = true)

        currentUserFlow = MutableStateFlow(
            UserProfile(uid = "user-1", email = "listener@mood.app", displayName = "Listener"),
        )
        every { authRepository.currentUser } returns currentUserFlow
        every { libraryRepository.observeLikedTrackIds("user-1") } returns flowOf(emptySet())
        every { libraryRepository.observeLikedTracks("user-1") } returns flowOf(emptyList())
        every { libraryRepository.observeHistory("user-1") } returns flowOf(emptyList())
        every { libraryRepository.observeTrackAffinities("user-1") } returns flowOf(emptyList())
        every { libraryRepository.observePlaylists("user-1") } returns flowOf(emptyList())
        every { downloadRepository.observeDownloadStates("user-1") } returns flowOf(emptyMap())

        getTracksByMoodUseCase = GetTracksByMoodUseCase(musicRepository)
        searchTracksUseCase = SearchTracksUseCase(musicRepository)
        toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository)
        downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository)
    }

    @Test
    fun homeViewModel_selectMood_updatesSelectedMoodAndLoadsMoodTracksAndCuratedPlaylists() = runTest {
        val chillTracks = listOf(sampleTrack(id = "chill-1", title = "Chill Wave"))
        val focusTracks = listOf(sampleTrack(id = "focus-1", title = "Deep Focus"))
        val curated = listOf(samplePlaylist(id = "jam-1", name = "Night Coding", source = PlaylistSource.REMOTE_JAMENDO))

        coEvery { musicRepository.getTracksByMood(MoodCategory.CHILL, 0, any()) } returns Result.success(chillTracks)
        coEvery { musicRepository.getTracksByMood(MoodCategory.FOCUS, 0, any()) } returns Result.success(focusTracks)
        coEvery { musicRepository.getCuratedPlaylists(0, any()) } returns Result.success(curated)

        val viewModel = HomeViewModel(
            getTracksByMoodUseCase = getTracksByMoodUseCase,
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )

        viewModel.uiState.test {
            awaitItem() // initial
            advanceUntilIdle()
            val chillState = expectMostRecentItem()
            assertEquals(MoodCategory.CHILL, chillState.selectedMood)
            assertEquals(chillTracks, chillState.tracks)
            assertEquals(curated, chillState.curatedPlaylists)

            viewModel.selectMood(MoodCategory.FOCUS)
            advanceUntilIdle()
            val focusState = expectMostRecentItem()
            assertEquals(MoodCategory.FOCUS, focusState.selectedMood)
            assertEquals(focusTracks, focusState.tracks)
            assertEquals(curated, focusState.curatedPlaylists)
            cancelAndIgnoreRemainingEvents()
        }

        coVerify(atLeast = 1) { musicRepository.getTracksByMood(MoodCategory.FOCUS, 0, any()) }
        coVerify(atLeast = 1) { musicRepository.getCuratedPlaylists(0, any()) }
    }

    @Test
    fun searchViewModel_rapidTyping_debounces400msAndCancelsPreviousQuery() = runTest {
        val firstGate = CompletableDeferred<Result<List<Track>>>()
        val firstResults = listOf(sampleTrack(id = "stale-1", title = "Old"))
        val secondResults = listOf(sampleTrack(id = "fresh-1", title = "Ambient Sky"))

        coEvery { musicRepository.searchTracks("am", null, 0, any()) } coAnswers {
            firstGate.await()
        }
        coEvery { musicRepository.searchTracks("ambient", null, 0, any()) } returns Result.success(secondResults)

        val viewModel = SearchViewModel(
            searchTracksUseCase = searchTracksUseCase,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        runCurrent()

        viewModel.onQueryChange("a")
        advanceTimeBy(150L)
        viewModel.onQueryChange("am")
        advanceTimeBy(450L)
        runCurrent()

        // First debounced query ("am") is in flight; type new query before it finishes
        viewModel.onQueryChange("ambient")
        advanceTimeBy(450L)
        runCurrent()

        // Even if the stale query completes later, flatMapLatest cancelled it
        firstGate.complete(Result.success(firstResults))
        advanceUntilIdle()

        assertEquals("ambient", viewModel.uiState.value.query)
        assertEquals(secondResults, viewModel.uiState.value.results)
        coVerify(exactly = 0) { musicRepository.searchTracks("a", any(), any(), any()) }
        coVerify(exactly = 1) { musicRepository.searchTracks("ambient", null, 0, any()) }
    }

    @Test
    fun searchViewModel_blankQueryWithoutMood_clearsResultsWithoutCallingSearchUseCase() = runTest {
        val ambientResults = listOf(sampleTrack(id = "amb-1", title = "Ambient Rain"))
        coEvery { musicRepository.searchTracks("ambient", null, 0, any()) } returns Result.success(ambientResults)

        val viewModel = SearchViewModel(
            searchTracksUseCase = searchTracksUseCase,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        runCurrent()

        viewModel.onQueryChange("ambient")
        advanceTimeBy(450L)
        advanceUntilIdle()
        assertEquals(ambientResults, viewModel.uiState.value.results)

        viewModel.onQueryChange("   ")
        advanceTimeBy(450L)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.results.isEmpty())
        coVerify(exactly = 1) { musicRepository.searchTracks(any(), any(), any(), any()) }
    }

    @Test
    fun playlistDetailViewModel_remoteJamendoMode_setsIsEditableFalseAndLoadsCuratedPlaylist() = runTest {
        val curatedPlaylist = samplePlaylist(
            id = "jam-42",
            name = "Curated Lo-Fi",
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = listOf(sampleTrack(id = "t-1"), sampleTrack(id = "t-2")),
        )
        coEvery { musicRepository.getCuratedPlaylistDetail("jam-42") } returns Result.success(curatedPlaylist)

        val viewModel = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "playlistId" to "jam-42",
                    "source" to PlaylistSource.REMOTE_JAMENDO.name,
                ),
            ),
            musicRepository = musicRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            authRepository = authRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        advanceUntilIdle()

        assertFalse(viewModel.isEditable)
        assertFalse(viewModel.uiState.value.isEditable)
        assertEquals(curatedPlaylist, viewModel.uiState.value.playlist)

        // Mutations must be ignored in read-only mode
        viewModel.renamePlaylist("Hacked")
        viewModel.removeTrack("t-1")
        advanceUntilIdle()

        coVerify(exactly = 0) { libraryRepository.renamePlaylist(any(), any(), any()) }
        coVerify(exactly = 0) { libraryRepository.removeTrackFromPlaylist(any(), any(), any()) }
    }

    @Test
    fun playlistDetailViewModel_userLibraryMode_allowsRenameAndRemoveTrack() = runTest {
        val userPlaylist = samplePlaylist(
            id = "user-pl-7",
            name = "Morning Run",
            source = PlaylistSource.USER_LIBRARY,
            tracks = listOf(sampleTrack(id = "t-1"), sampleTrack(id = "t-2")),
        )
        every { libraryRepository.observePlaylistDetail("user-1", "user-pl-7") } returns flowOf(userPlaylist)
        coEvery { libraryRepository.renamePlaylist("user-1", "user-pl-7", "Evening Run") } returns Result.success(Unit)
        coEvery { libraryRepository.removeTrackFromPlaylist("user-1", "user-pl-7", "t-1") } returns Result.success(Unit)

        val viewModel = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "playlistId" to "user-pl-7",
                    "source" to PlaylistSource.USER_LIBRARY.name,
                ),
            ),
            musicRepository = musicRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            authRepository = authRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        advanceUntilIdle()

        assertTrue(viewModel.isEditable)
        assertTrue(viewModel.uiState.value.isEditable)
        assertEquals(userPlaylist, viewModel.uiState.value.playlist)

        viewModel.renamePlaylist("  Evening Run  ")
        viewModel.removeTrack("t-1")
        advanceUntilIdle()

        coVerify(exactly = 1) { libraryRepository.renamePlaylist("user-1", "user-pl-7", "Evening Run") }
        coVerify(exactly = 1) { libraryRepository.removeTrackFromPlaylist("user-1", "user-pl-7", "t-1") }
    }

    @Test
    fun authViewModel_signInWithBlankEmail_showsValidationErrorWithoutCallingRepo() = runTest {
        val viewModel = AuthViewModel(authRepository)

        viewModel.onEmailChange("   ")
        viewModel.onPasswordChange("secret123")
        viewModel.submitEmailAuth()
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.uiState.value.isLoading)
        coVerify(exactly = 0) { authRepository.signInWithEmail(any(), any()) }
        coVerify(exactly = 0) { authRepository.registerWithEmail(any(), any(), any()) }
    }

    @Test
    fun authViewModel_signInSuccess_clearsCredentialsAndLoadingState() = runTest {
        val profile = UserProfile(uid = "user-1", email = "listener@mood.app", displayName = "Listener")
        coEvery { authRepository.signInWithEmail("listener@mood.app", "secret123") } returns Result.success(profile)

        val viewModel = AuthViewModel(authRepository)
        viewModel.onDisplayNameChange("Listener")
        viewModel.onEmailChange("listener@mood.app")
        viewModel.onPasswordChange("secret123")
        viewModel.submitEmailAuth()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("", state.email)
        assertEquals("", state.password)
        assertEquals("", state.displayName)
        assertFalse(state.isLoading)
        assertEquals(null, state.errorMessage)
    }

    @Test
    fun homeViewModel_loadMore_cancelsAndIgnoresStalePageWhenMoodChanges() = runTest {
        val chillPage0 = (1..20).map { sampleTrack(id = "chill-$it") }
        val staleChillPage1 = listOf(sampleTrack(id = "chill-stale-21"))
        val focusPage0 = listOf(sampleTrack(id = "focus-1"))
        val page1Gate = CompletableDeferred<Result<List<Track>>>()

        coEvery { musicRepository.getTracksByMood(MoodCategory.CHILL, 0, any()) } returns Result.success(chillPage0)
        coEvery { musicRepository.getTracksByMood(MoodCategory.CHILL, 1, any()) } coAnswers { page1Gate.await() }
        coEvery { musicRepository.getTracksByMood(MoodCategory.FOCUS, 0, any()) } returns Result.success(focusPage0)
        coEvery { musicRepository.getCuratedPlaylists(0, any()) } returns Result.success(emptyList())

        val viewModel = HomeViewModel(
            getTracksByMoodUseCase = getTracksByMoodUseCase,
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        advanceUntilIdle()
        assertEquals(chillPage0, viewModel.uiState.value.tracks)

        viewModel.loadMore()
        runCurrent()
        assertTrue(viewModel.uiState.value.isLoadingMore)

        viewModel.selectMood(MoodCategory.FOCUS)
        advanceUntilIdle()

        // Complete the stale CHILL page 1 after switching to FOCUS
        page1Gate.complete(Result.success(staleChillPage1))
        advanceUntilIdle()

        assertEquals(MoodCategory.FOCUS, viewModel.uiState.value.selectedMood)
        assertEquals(focusPage0, viewModel.uiState.value.tracks)
        assertFalse(viewModel.uiState.value.isLoadingMore)
    }

    @Test
    fun searchViewModel_loadMore_cancelsAndIgnoresStalePageWhenQueryChanges() = runTest {
        val chillPage0 = (1..20).map { sampleTrack(id = "s-chill-$it") }
        val staleChillPage1 = listOf(sampleTrack(id = "s-chill-stale-21"))
        val focusPage0 = listOf(sampleTrack(id = "s-focus-1"))
        val page1Gate = CompletableDeferred<Result<List<Track>>>()

        coEvery { musicRepository.searchTracks("chill", null, 0, any()) } returns Result.success(chillPage0)
        coEvery { musicRepository.searchTracks("chill", null, 1, any()) } coAnswers { page1Gate.await() }
        coEvery { musicRepository.searchTracks("focus", null, 0, any()) } returns Result.success(focusPage0)

        val viewModel = SearchViewModel(
            searchTracksUseCase = searchTracksUseCase,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        runCurrent()

        viewModel.onQueryChange("chill")
        advanceTimeBy(450L)
        advanceUntilIdle()
        assertEquals(chillPage0, viewModel.uiState.value.results)

        viewModel.loadMore()
        runCurrent()
        assertTrue(viewModel.uiState.value.isLoadingMore)

        viewModel.onQueryChange("focus")
        advanceTimeBy(450L)
        advanceUntilIdle()

        page1Gate.complete(Result.success(staleChillPage1))
        advanceUntilIdle()

        assertEquals("focus", viewModel.uiState.value.query)
        assertEquals(focusPage0, viewModel.uiState.value.results)
        assertFalse(viewModel.uiState.value.isLoadingMore)
    }

    @Test
    fun homeViewModel_buildsFrequentlyPlayedAndRecommendedShelvesFromAffinitiesAndLikes() = runTest {
        val now = System.currentTimeMillis()
        val repeatedTrack = sampleTrack(id = "rep-1", title = "Pump It").copy(artistName = "Black Eyed Peas")
        val skippedOnlyTrack = sampleTrack(id = "skip-only", title = "Skip Me").copy(artistName = "Skip Artist")
        val discoveryTrack = sampleTrack(id = "rec-1", title = "Hey Mama").copy(artistName = "David Guetta")

        every { libraryRepository.observeTrackAffinities("user-1") } returns flowOf(
            listOf(
                TrackAffinity(
                    track = repeatedTrack,
                    positivePlayCount = 4,
                    earlySkipCount = 0,
                    totalListenMs = 600_000L,
                    lastPlayedAt = now - 5_000L,
                ),
                TrackAffinity(
                    track = skippedOnlyTrack,
                    positivePlayCount = 0,
                    earlySkipCount = 2,
                    totalListenMs = 8_000L,
                    lastPlayedAt = now - 1_000L,
                ),
            ),
        )
        coEvery { musicRepository.getTracksByMood(MoodCategory.CHILL, 0, any()) } returns Result.success(emptyList())
        coEvery { musicRepository.getCuratedPlaylists(0, any()) } returns Result.success(emptyList())
        coEvery { musicRepository.getRelatedTracks(repeatedTrack, any()) } returns Result.success(
            listOf(repeatedTrack, discoveryTrack),
        )

        val viewModel = HomeViewModel(
            getTracksByMoodUseCase = getTracksByMoodUseCase,
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf(repeatedTrack.id), state.frequentlyPlayedTracks.map { it.track.id })
        assertEquals(listOf(discoveryTrack.id), state.recommendedTracks.map { it.id })

        viewModel.playRecommendedTrack(discoveryTrack)
        advanceUntilIdle()
        coVerify(exactly = 1) { playerRepository.playQueue(listOf(discoveryTrack), 0) }
    }

    @Test
    fun searchViewModel_filtersPlaylistsArtistsAndExternalArtistQueryWithHistory() = runTest {
        val artistSong = sampleTrack(id = "song-cp-1", title = "Yellow")
        val playlistHit = samplePlaylist(
            id = "pl-cp-1",
            name = "Coldplay Essentials",
            source = PlaylistSource.REMOTE_JAMENDO,
        )
        val artistHit = ArtistSummary(id = "ar-cp", name = "Coldplay", subtitle = "25M subscribers")
        val coordinator = SearchNavigationCoordinator()

        every { libraryRepository.observeRecentSearches("user-1") } returns flowOf(listOf("lofi", "ambient"))
        coEvery { musicRepository.searchTracks("Coldplay", null, 0, any()) } returns Result.success(listOf(artistSong))
        coEvery { musicRepository.searchPlaylists("Coldplay", null, 0, any()) } returns Result.success(listOf(playlistHit))
        coEvery { musicRepository.searchArtists("Coldplay", 0, any()) } returns Result.success(listOf(artistHit))

        val viewModel = SearchViewModel(
            searchTracksUseCase = searchTracksUseCase,
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
            searchNavigationCoordinator = coordinator,
        )
        advanceUntilIdle()
        assertEquals(listOf("lofi", "ambient"), viewModel.uiState.value.recentSearches)

        // External artist tap request triggers SONGS search & saves recent history
        coordinator.requestSearch("Coldplay")
        advanceUntilIdle()
        assertEquals("Coldplay", viewModel.uiState.value.query)
        assertEquals(SearchFilterType.SONGS, viewModel.uiState.value.selectedFilter)
        assertEquals(listOf(artistSong), viewModel.uiState.value.results)
        coVerify(atLeast = 1) { libraryRepository.recordRecentSearch("user-1", "Coldplay") }

        // Switch to Playlists filter
        viewModel.onFilterSelected(SearchFilterType.PLAYLISTS)
        advanceUntilIdle()
        assertEquals(listOf(playlistHit), viewModel.uiState.value.playlistResults)

        // Switch to Artists filter & tap artist -> back to SONGS search
        viewModel.onFilterSelected(SearchFilterType.ARTISTS)
        advanceUntilIdle()
        assertEquals(listOf(artistHit), viewModel.uiState.value.artistResults)

        viewModel.selectArtistResult(artistHit)
        advanceUntilIdle()
        assertEquals(SearchFilterType.SONGS, viewModel.uiState.value.selectedFilter)

        viewModel.deleteRecentSearch("lofi")
        viewModel.clearRecentSearches()
        advanceUntilIdle()
        coVerify(exactly = 1) { libraryRepository.deleteRecentSearch("user-1", "lofi") }
        coVerify(exactly = 1) { libraryRepository.clearRecentSearches("user-1") }
    }

    @Test
    fun playlistDetailViewModel_downloadAll_enqueuesMissingTracksAndReportsSummary() = runTest {
        val tDone = sampleTrack(id = "t-done", title = "Already Done")
        val tMissing = sampleTrack(id = "t-missing", title = "Need Download")
        val playlist = samplePlaylist(
            id = "jam-batch",
            name = "Workout Mix",
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = listOf(tDone, tMissing),
        )
        every { downloadRepository.observeDownloadStates("user-1") } returns flowOf(
            mapOf("t-done" to DownloadState.Completed),
        )
        coEvery { musicRepository.getCuratedPlaylistDetail("jam-batch") } returns Result.success(playlist)
        coEvery { downloadRepository.enqueueDownload("user-1", tMissing) } returns Result.success(Unit)

        val viewModel = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf("playlistId" to "jam-batch", "source" to PlaylistSource.REMOTE_JAMENDO.name),
            ),
            musicRepository = musicRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            authRepository = authRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        advanceUntilIdle()

        viewModel.events.test {
            viewModel.downloadAll()
            advanceUntilIdle()
            val message = awaitItem()
            assertTrue(message.contains("1"))
            cancelAndIgnoreRemainingEvents()
        }
        coVerify(exactly = 0) { downloadRepository.enqueueDownload("user-1", tDone) }
        coVerify(exactly = 1) { downloadRepository.enqueueDownload("user-1", tMissing) }
    }

    @Test
    fun homeViewModel_buildsTimeOfDayMixAndPlaysSelectedTrack() = runTest {
        val moodTrack = sampleTrack(id = "mood-1", title = "Afternoon Focus Beat")
        coEvery { musicRepository.getTracksByMood(MoodCategory.CHILL, 0, any()) } returns
            Result.success(listOf(moodTrack))
        coEvery { musicRepository.getCuratedPlaylists(0, any()) } returns Result.success(emptyList())

        val viewModel = HomeViewModel(
            getTracksByMoodUseCase = getTracksByMoodUseCase,
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
            timeOfDayRecommender = TimeOfDayRecommender(hourProvider = { 14 }),
        )
        advanceUntilIdle()

        assertEquals(TimeOfDayBucket.AFTERNOON.title, viewModel.uiState.value.timeOfDayTitle)
        assertEquals(listOf(moodTrack), viewModel.uiState.value.timeOfDayTracks)

        viewModel.playTimeOfDayTrack(moodTrack)
        advanceUntilIdle()
        coVerify(exactly = 1) { playerRepository.playQueue(listOf(moodTrack), 0) }
    }

    private fun sampleTrack(
        id: String,
        title: String = "Track $id",
    ) = Track(
        id = id,
        title = title,
        artistName = "Artist",
        albumName = "Album",
        albumId = "album-$id",
        durationSec = 180,
        artworkUrl = "https://cdn.jamendo.com/art/$id.jpg",
        streamUrl = "https://cdn.jamendo.com/stream/$id.mp3",
        downloadUrl = "https://cdn.jamendo.com/dl/$id.mp3",
        isDownloadAllowed = true,
    )

    private fun samplePlaylist(
        id: String,
        name: String,
        source: PlaylistSource,
        tracks: List<Track> = emptyList(),
    ) = Playlist(
        id = id,
        name = name,
        description = "Playlist description",
        artworkUrl = "https://cdn.jamendo.com/pl/$id.jpg",
        source = source,
        tracks = tracks,
        trackCount = tracks.size,
    )
}
