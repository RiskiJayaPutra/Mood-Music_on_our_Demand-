package com.mood.app.feature.player

import app.cash.turbine.test
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.LyricLine
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackLyrics
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.search.SearchNavigationCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var playerRepository: PlayerRepository
    private lateinit var authRepository: AuthRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var downloadRepository: DownloadRepository
    private lateinit var lyricsRepository: LyricsRepository
    private lateinit var searchNavigationCoordinator: SearchNavigationCoordinator
    private lateinit var toggleLikeTrackUseCase: ToggleLikeTrackUseCase
    private lateinit var downloadTrackUseCase: DownloadTrackUseCase

    private lateinit var playbackStateFlow: MutableStateFlow<PlaybackState>
    private lateinit var currentUserFlow: MutableStateFlow<UserProfile?>
    private lateinit var likedIdsFlow: MutableStateFlow<Set<String>>
    private lateinit var downloadStatesFlow: MutableStateFlow<Map<String, DownloadState>>
    private lateinit var playlistsFlow: MutableStateFlow<List<Playlist>>

    @Before
    fun setUp() {
        playerRepository = mockk(relaxed = true)
        authRepository = mockk(relaxed = true)
        libraryRepository = mockk(relaxed = true)
        downloadRepository = mockk(relaxed = true)
        lyricsRepository = mockk(relaxed = true)
        searchNavigationCoordinator = SearchNavigationCoordinator()

        playbackStateFlow = MutableStateFlow(PlaybackState())
        currentUserFlow = MutableStateFlow(
            UserProfile(uid = "user-1", email = "listener@mood.app", displayName = "Listener"),
        )
        likedIdsFlow = MutableStateFlow(emptySet())
        downloadStatesFlow = MutableStateFlow(emptyMap())
        playlistsFlow = MutableStateFlow(emptyList())

        every { playerRepository.playbackState } returns playbackStateFlow
        every { authRepository.currentUser } returns currentUserFlow
        every { libraryRepository.observeLikedTrackIds("user-1") } returns likedIdsFlow
        every { downloadRepository.observeDownloadStates("user-1") } returns downloadStatesFlow
        every { libraryRepository.observePlaylists("user-1") } returns playlistsFlow
        every { lyricsRepository.observeLyrics(any()) } returns kotlinx.coroutines.flow.flowOf(LyricsState.Unavailable)

        toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository)
        downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository)
    }

    @Test
    fun playerViewModel_combinesPlaybackLikeAndDownloadStateIntoUiState() = runTest {
        val track1 = sampleTrack(id = "track-1", title = "Night Drive", durationSec = 200)
        val track2 = sampleTrack(id = "track-2", title = "Dawn Echo", durationSec = 180)
        val playlist = Playlist(
            id = "pl-1",
            name = "Late Night",
            description = "",
            artworkUrl = "",
            source = PlaylistSource.USER_LIBRARY,
            tracks = listOf(track1),
            trackCount = 1,
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        playbackStateFlow.value = PlaybackState(
            queue = listOf(track1, track2),
            currentIndex = 0,
            currentTrack = track1,
            isPlaying = true,
            positionMs = 45_000L,
            durationMs = 200_000L,
        )
        likedIdsFlow.value = setOf("track-1")
        downloadStatesFlow.value = mapOf("track-1" to DownloadState.Downloading(0.6f))
        playlistsFlow.value = listOf(playlist)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(track1, state.currentTrack)
        assertTrue(state.isPlaying)
        assertTrue(state.isLiked)
        assertEquals(DownloadState.Downloading(0.6f), state.downloadState)
        assertEquals(listOf(playlist), state.userPlaylists)
        assertEquals(45_000L, viewModel.displayPositionMs.value)
        assertEquals(200_000L, state.durationMs)
    }

    @Test
    fun playerViewModel_seekPreviewDoesNotSnapBackWhileDraggingSlider() = runTest {
        val track = sampleTrack(id = "track-1", durationSec = 180)
        playbackStateFlow.value = PlaybackState(
            queue = listOf(track),
            currentIndex = 0,
            currentTrack = track,
            isPlaying = true,
            positionMs = 20_000L,
            durationMs = 180_000L,
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        // Start dragging scrubber to 95s
        viewModel.onScrubChange(95_000L)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isDraggingScrubber)
        assertEquals(95_000L, viewModel.displayPositionMs.value)
        verify(exactly = 0) { playerRepository.seekTo(any()) }

        // Simulate periodic 500ms playback position tick arriving while finger is still down
        playbackStateFlow.value = playbackStateFlow.value.copy(positionMs = 20_500L)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isDraggingScrubber)
        assertEquals(95_000L, viewModel.displayPositionMs.value)

        // Release finger -> commit seekTo(95_000L)
        viewModel.onScrubCommit()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isDraggingScrubber)
        verify(exactly = 1) { playerRepository.seekTo(95_000L) }
    }

    @Test
    fun playerViewModel_postReleaseSeekRetention_holdsCommittedPositionUntilPlayerCatchesUp() = runTest {
        val track = sampleTrack(id = "track-1", durationSec = 180)
        playbackStateFlow.value = PlaybackState(
            queue = listOf(track),
            currentIndex = 0,
            currentTrack = track,
            isPlaying = true,
            positionMs = 20_000L,
            durationMs = 180_000L,
        )

        val viewModel = createViewModel()
        runCurrent()

        viewModel.onScrubChange(95_000L)
        runCurrent()
        assertEquals(95_000L, viewModel.displayPositionMs.value)

        // Release finger before playerRepository asynchronously finishes seekTo
        viewModel.onScrubCommit()
        runCurrent()

        assertFalse(viewModel.uiState.value.isDraggingScrubber)
        assertEquals(95_000L, viewModel.uiState.value.pendingSeekTargetMs)
        assertEquals(95_000L, viewModel.displayPositionMs.value)
        verify(exactly = 1) { playerRepository.seekTo(95_000L) }

        // Stale pre-seek tick arrives 300ms later; displayPositionMs must NOT snap back to 20_500L
        advanceTimeBy(300L)
        playbackStateFlow.value = playbackStateFlow.value.copy(positionMs = 20_500L)
        runCurrent()
        assertEquals(95_000L, viewModel.uiState.value.pendingSeekTargetMs)
        assertEquals(95_000L, viewModel.displayPositionMs.value)

        // Player catches up to seeked position -> pendingSeekTargetMs clears cleanly
        playbackStateFlow.value = playbackStateFlow.value.copy(positionMs = 95_150L)
        runCurrent()
        assertNull(viewModel.uiState.value.pendingSeekTargetMs)
        assertEquals(95_150L, viewModel.displayPositionMs.value)
    }

    @Test
    fun playerViewModel_uiStateDoesNotReEmitOnPositionOnlyTicks() = runTest {
        val track = sampleTrack(id = "track-tick", durationSec = 180)
        playbackStateFlow.value = PlaybackState(
            queue = listOf(track),
            currentIndex = 0,
            currentTrack = track,
            isPlaying = true,
            positionMs = 10_000L,
            durationMs = 180_000L,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()

        var emissionCount = 0
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect { emissionCount++ }
        }
        val baseline = emissionCount

        playbackStateFlow.value = playbackStateFlow.value.copy(positionMs = 10_500L)
        playbackStateFlow.value = playbackStateFlow.value.copy(positionMs = 11_000L)
        playbackStateFlow.value = playbackStateFlow.value.copy(positionMs = 11_500L)
        advanceUntilIdle()

        assertEquals(baseline, emissionCount)
        assertEquals(11_500L, viewModel.displayPositionMs.value)
        job.cancel()
    }

    @Test
    fun playerViewModel_onDownloadClick_whenNotAllowed_emitsSnackbarMessage() = runTest {
        val lockedTrack = sampleTrack(
            id = "locked-1",
            title = "Stream Only Track",
            isDownloadAllowed = false,
            downloadUrl = null,
        )
        playbackStateFlow.value = PlaybackState(
            queue = listOf(lockedTrack),
            currentIndex = 0,
            currentTrack = lockedTrack,
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.events.test {
            viewModel.onDownloadClick()
            advanceUntilIdle()

            val message = awaitItem()
            assertTrue(
                "Expected download-not-allowed message, got: $message",
                message.contains("tidak tersedia untuk diunduh", ignoreCase = true) ||
                    message.contains("cannot be downloaded", ignoreCase = true),
            )
            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 0) { downloadRepository.enqueueDownload(any(), any()) }
    }

    @Test
    fun playerViewModel_onJumpToQueueIndex_playsQueueAtSelectedIndex() = runTest {
        val track1 = sampleTrack(id = "track-1")
        val track2 = sampleTrack(id = "track-2")
        val track3 = sampleTrack(id = "track-3")
        val queue = listOf(track1, track2, track3)

        playbackStateFlow.value = PlaybackState(
            queue = queue,
            currentIndex = 0,
            currentTrack = track1,
            isPlaying = true,
        )
        coEvery { playerRepository.playQueue(queue, 2) } returns Unit

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onJumpToQueueIndex(2)
        advanceUntilIdle()

        coVerify(exactly = 1) { playerRepository.playQueue(queue, 2) }
    }

    @Test
    fun playerViewModel_onMoveAndRemoveQueueItem_delegateToPlayerRepository() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onMoveQueueItem(1, 3)
        viewModel.onRemoveQueueItem(2)

        io.mockk.verify(exactly = 1) { playerRepository.moveQueueItem(1, 3) }
        io.mockk.verify(exactly = 1) { playerRepository.removeQueueItem(2) }
    }

    @Test
    fun playerViewModel_updatesLyricsStateAndActiveLyricIndexWithPlaybackPosition() = runTest {
        val track = sampleTrack("t-lyric")
        val lyrics = TrackLyrics(
            trackId = "t-lyric",
            syncedLines = listOf(
                LyricLine(timestampMs = 5_000L, text = "First line"),
                LyricLine(timestampMs = 15_000L, text = "Second line"),
            ),
            plainLyrics = "First line\nSecond line",
            isInstrumental = false,
        )
        every { lyricsRepository.observeLyrics(track) } returns kotlinx.coroutines.flow.flowOf(
            LyricsState.Available(lyrics),
        )

        val viewModel = createViewModel()
        playbackStateFlow.value = PlaybackState(currentTrack = track, positionMs = 16_000L, durationMs = 180_000L)
        advanceUntilIdle()

        assertEquals(LyricsState.Available(lyrics), viewModel.uiState.value.lyricsState)
        assertEquals(1, viewModel.uiState.value.activeLyricIndex)

        viewModel.retryLyrics()
        advanceUntilIdle()
        io.mockk.verify(atLeast = 2) { lyricsRepository.observeLyrics(track) }
    }

    @Test
    fun playerViewModel_sleepTimerActionsDelegateToPlayerRepository() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.setSleepTimerMinutes(30)
        viewModel.setSleepTimerEndOfTrack()
        viewModel.cancelSleepTimer()

        verify(exactly = 1) { playerRepository.setSleepTimerMinutes(30) }
        verify(exactly = 1) { playerRepository.setSleepTimerEndOfTrack() }
        verify(exactly = 1) { playerRepository.cancelSleepTimer() }
    }

    @Test
    fun playerViewModel_openArtistSearch_stripsYouTubeSuffixAndQueuesSearchRequest() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        val triggered = viewModel.openArtistSearch("Tulus - Topic")
        assertTrue(triggered)
        assertEquals("Tulus", searchNavigationCoordinator.consumePendingQuery())
        assertFalse(viewModel.openArtistSearch("Unknown Artist"))
    }

    private fun TestScope.createViewModel() = PlayerViewModel(
        playerRepository = playerRepository,
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        lyricsRepository = lyricsRepository,
        searchNavigationCoordinator = searchNavigationCoordinator,
    ).also { vm ->
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.displayPositionMs.collect {}
        }
    }

    private fun sampleTrack(
        id: String,
        title: String = "Track $id",
        durationSec: Int = 180,
        isDownloadAllowed: Boolean = true,
        downloadUrl: String? = "https://cdn.jamendo.com/dl/$id.mp3",
    ) = Track(
        id = id,
        title = title,
        artistName = "Artist",
        albumName = "Album",
        albumId = "album-$id",
        durationSec = durationSec,
        artworkUrl = "https://cdn.jamendo.com/art/$id.jpg",
        streamUrl = "https://cdn.jamendo.com/stream/$id.mp3",
        downloadUrl = downloadUrl,
        isDownloadAllowed = isDownloadAllowed,
    )
}
