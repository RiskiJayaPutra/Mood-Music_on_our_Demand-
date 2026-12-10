package com.mood.app.feature

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Track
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
import com.mood.app.feature.home.HomeViewModel
import com.mood.app.feature.search.SearchViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Wave2HomeAndSearchUxTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun officialTrack(id: String, title: String, artist: String = "Official Artist"): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 200,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w240-h240",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    )

    @Test
    fun homeViewModel_buildsQuickResumeTracksAndTracksLivePlaybackWithoutMoodMixer() = runTest {
        val activeTrack = officialTrack("active-1", "Takut", "Idgitaf")
        val historyTrack = officialTrack("hist-1", "Sial", "Mahalini")
        val moodTrack = officialTrack("mood-1", "Komang", "Raim Laode")

        val playbackFlow = MutableStateFlow(
            PlaybackState(
                queue = listOf(activeTrack),
                currentIndex = 0,
                currentTrack = activeTrack,
                isPlaying = true,
            ),
        )
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(
            UserProfile(uid = "u1", email = "anang@mood.app", displayName = "Anang Putra"),
        )
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTrackIds("u1") } returns flowOf(emptySet())
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeHistory("u1") } returns flowOf(listOf(historyTrack))
        every { libraryRepo.observeTrackAffinities("u1") } returns flowOf(emptyList())
        every { libraryRepo.observePlaylists("u1") } returns flowOf(emptyList())

        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadStates("u1") } returns flowOf(emptyMap())

        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        every { playerRepo.playbackState } returns playbackFlow

        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getTracksByMood(MoodCategory.CHILL, 0, any()) } returns Result.success(listOf(moodTrack))
        coEvery { musicRepo.getCuratedPlaylists(0, any()) } returns Result.success(emptyList())
        coEvery { musicRepo.getRelatedTracks(any(), any()) } returns Result.success(emptyList())

        val viewModel = HomeViewModel(
            getTracksByMoodUseCase = GetTracksByMoodUseCase(musicRepo),
            musicRepository = musicRepo,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepo, libraryRepo),
            downloadTrackUseCase = DownloadTrackUseCase(authRepo, downloadRepo),
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("Anang", state.userFirstName)
        assertEquals(activeTrack.id, state.activeTrackId)
        assertTrue(state.isPlaying)
        assertEquals(listOf(activeTrack.id, historyTrack.id, moodTrack.id), state.quickResumeTracks.map { it.id })

        viewModel.playQuickResumeTrack(historyTrack)
        advanceUntilIdle()
        coVerify { playerRepo.playQueue(state.quickResumeTracks, 1) }
    }

    @Test
    fun searchViewModel_fillQueryAndClearSearchSession_resetCleanly() = runTest {
        val resultTrack = officialTrack("r1", "All I Ask", "Adele")
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(null)
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.searchTracks("all i ask", null, 0, any()) } returns Result.success(listOf(resultTrack))
        coEvery { musicRepo.getTrendingTracks(0, any()) } returns Result.success(emptyList())

        val viewModel = SearchViewModel(
            searchTracksUseCase = SearchTracksUseCase(musicRepo),
            musicRepository = musicRepo,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepo, libraryRepo),
            downloadTrackUseCase = DownloadTrackUseCase(authRepo, downloadRepo),
            searchNavigationCoordinator = null,
        )
        advanceUntilIdle()

        viewModel.fillQuery("all i ask")
        advanceUntilIdle()
        assertEquals("all i ask", viewModel.uiState.value.query)
        assertEquals(listOf(resultTrack.id), viewModel.uiState.value.results.map { it.id })

        viewModel.clearSearchSession()
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.query)
        assertTrue(viewModel.uiState.value.results.isEmpty())
        assertFalse(viewModel.uiState.value.hasSearched)
    }
}
