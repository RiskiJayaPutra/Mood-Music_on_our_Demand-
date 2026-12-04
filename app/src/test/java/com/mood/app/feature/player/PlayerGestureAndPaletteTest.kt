package com.mood.app.feature.player

import androidx.compose.ui.graphics.Color
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerGestureAndPaletteTest {

    private val testDispatcher = StandardTestDispatcher()

    private val sampleTrack1 = Track(
        id = "track-1",
        title = "Midnight City",
        artistName = "M83",
        albumName = "Hurry Up",
        albumId = "alb-1",
        durationSec = 240,
        artworkUrl = "https://img.example.com/1.jpg",
        streamUrl = "https://stream.example.com/1",
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    private val sampleTrack2 = sampleTrack1.copy(
        id = "track-2",
        title = "Starboy",
        artistName = "The Weeknd",
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `evaluateArtworkSwipe resolves NEXT on left drag, PREVIOUS on right drag, and NONE within threshold`() {
        assertEquals(SwipeTrackAction.NEXT, PlayerGesturePolicy.evaluateArtworkSwipe(-120f, 100f))
        assertEquals(SwipeTrackAction.PREVIOUS, PlayerGesturePolicy.evaluateArtworkSwipe(120f, 100f))
        assertEquals(SwipeTrackAction.NONE, PlayerGesturePolicy.evaluateArtworkSwipe(-40f, 100f))
        assertEquals(SwipeTrackAction.NONE, PlayerGesturePolicy.evaluateArtworkSwipe(40f, 100f))
        assertEquals(SwipeTrackAction.NONE, PlayerGesturePolicy.evaluateArtworkSwipe(200f, 0f))
    }

    @Test
    fun `evaluateDoubleTapSeek respects left-right zones, center deadzone, and clamping`() {
        val backward = PlayerGesturePolicy.evaluateDoubleTapSeek(
            tapX = 80f,
            containerWidthPx = 400f,
            currentPositionMs = 4_000L,
            durationMs = 200_000L,
        )
        assertNotNull(backward)
        assertEquals(SeekDirection.BACKWARD, backward!!.direction)
        assertEquals(-10_000L, backward.deltaMs)
        assertEquals(0L, backward.targetPositionMs)

        val forward = PlayerGesturePolicy.evaluateDoubleTapSeek(
            tapX = 320f,
            containerWidthPx = 400f,
            currentPositionMs = 195_000L,
            durationMs = 200_000L,
        )
        assertNotNull(forward)
        assertEquals(SeekDirection.FORWARD, forward!!.direction)
        assertEquals(10_000L, forward.deltaMs)
        assertEquals(200_000L, forward.targetPositionMs)

        // Center 12% deadzone (0.44..0.56) ignores accidental double-taps.
        val center = PlayerGesturePolicy.evaluateDoubleTapSeek(
            tapX = 200f,
            containerWidthPx = 400f,
            currentPositionMs = 50_000L,
            durationMs = 200_000L,
        )
        assertNull(center)
    }

    @Test
    fun `evaluateMiniPlayerDismiss requires crossing 35 percent of container width`() {
        assertFalse(PlayerGesturePolicy.evaluateMiniPlayerDismiss(100f, 400f))
        assertTrue(PlayerGesturePolicy.evaluateMiniPlayerDismiss(145f, 400f))
        assertTrue(PlayerGesturePolicy.evaluateMiniPlayerDismiss(-150f, 400f))
        assertFalse(PlayerGesturePolicy.evaluateMiniPlayerDismiss(200f, 0f))
    }

    @Test
    fun `deterministicTitlePalette is repeatable and luminance-safe for bright and dark inputs`() {
        val p1 = deterministicTitlePalette("Midnight City")
        val p2 = deterministicTitlePalette("midnight city")
        val p3 = deterministicTitlePalette("Acoustic Rain")

        assertEquals(p1.backgroundTint, p2.backgroundTint)
        assertEquals(p1.accent, p2.accent)
        assertNotEquals(p1.backgroundTint, p3.backgroundTint)

        val darkenedWhite = darkenForImmersiveBackground(Color.White)
        assertTrue(
            "White artwork must be darkened for white typography contrast, got lum=${perceivedLuminance(darkenedWhite)}",
            perceivedLuminance(darkenedWhite) < 0.25f,
        )

        val brightenedDark = brightenForDarkForeground(Color(0xFF0A0A10))
        assertTrue(
            "Near-black accent should be lifted for dark-surface contrast",
            perceivedLuminance(brightenedDark) > 0.28f,
        )
    }

    @Test
    fun `PlayerViewModel seekByDelta clamps seek target and dismissMiniPlayer pauses then restores on new track`() =
        runTest(testDispatcher) {
            val fakePlayer = FakeGesturePlayerRepository(
                PlaybackState(
                    queue = listOf(sampleTrack1, sampleTrack2),
                    currentIndex = 0,
                    currentTrack = sampleTrack1,
                    isPlaying = true,
                    positionMs = 30_000L,
                    durationMs = 240_000L,
                ),
            )
            val fakeAuth = FakeGestureAuthRepository()
            val fakeLibrary = FakeGestureLibraryRepository()
            val fakeDownload = FakeGestureDownloadRepository()
            val viewModel = PlayerViewModel(
                playerRepository = fakePlayer,
                authRepository = fakeAuth,
                libraryRepository = fakeLibrary,
                downloadRepository = fakeDownload,
                toggleLikeTrackUseCase = ToggleLikeTrackUseCase(fakeAuth, fakeLibrary),
                downloadTrackUseCase = DownloadTrackUseCase(fakeAuth, fakeDownload),
                lyricsRepository = object : LyricsRepository {
                    override fun observeLyrics(track: Track): Flow<LyricsState> =
                        flowOf(LyricsState.Unavailable)
                },
            )
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.uiState.collect {}
            }
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isMiniPlayerVisible)

            viewModel.seekByDelta(10_000L)
            assertEquals(40_000L, fakePlayer.lastSeekToMs)

            viewModel.dismissMiniPlayer()
            advanceUntilIdle()
            assertFalse(fakePlayer.playbackState.value.isPlaying)
            assertFalse(viewModel.uiState.value.isMiniPlayerVisible)

            // Switching to a new track brings MiniPlayer back automatically.
            fakePlayer.state.value = fakePlayer.state.value.copy(
                currentIndex = 1,
                currentTrack = sampleTrack2,
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isMiniPlayerVisible)
        }

    private class FakeGesturePlayerRepository(initial: PlaybackState) : PlayerRepository {
        val state = MutableStateFlow(initial)
        var lastSeekToMs: Long? = null
        override val playbackState: StateFlow<PlaybackState> = state.asStateFlow()

        override suspend fun playQueue(tracks: List<Track>, startIndex: Int) = Unit
        override fun togglePlayPause() {
            state.value = state.value.copy(isPlaying = !state.value.isPlaying)
        }
        override fun skipNext() = Unit
        override fun skipPrevious() = Unit
        override fun seekTo(positionMs: Long) {
            lastSeekToMs = positionMs
            state.value = state.value.copy(positionMs = positionMs)
        }
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun removeQueueItem(index: Int) = Unit
        override fun setSleepTimerMinutes(minutes: Int) = Unit
        override fun setSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        override suspend fun restoreForUser(userId: String) = Unit
        override suspend fun stopAndClearOnLogout() = Unit
    }

    private class FakeGestureAuthRepository : AuthRepository {
        override val currentUser: StateFlow<UserProfile?> = MutableStateFlow(null)
        override suspend fun signInWithEmail(email: String, password: String): Result<UserProfile> =
            Result.failure(UnsupportedOperationException())
        override suspend fun registerWithEmail(
            email: String,
            password: String,
            displayName: String,
        ): Result<UserProfile> = Result.failure(UnsupportedOperationException())
        override suspend fun signInWithGoogleIdToken(idToken: String): Result<UserProfile> =
            Result.failure(UnsupportedOperationException())
        override suspend fun signOut() = Unit
    }

    private class FakeGestureLibraryRepository : LibraryRepository {
        override fun observeLikedTracks(userId: String): Flow<List<Track>> = flowOf(emptyList())
        override fun observeLikedTrackIds(userId: String): Flow<Set<String>> = flowOf(emptySet())
        override fun observePlaylists(userId: String): Flow<List<Playlist>> = flowOf(emptyList())
        override fun observePlaylistDetail(userId: String, playlistId: String): Flow<Playlist?> = flowOf(null)
        override fun observeHistory(userId: String): Flow<List<Track>> = flowOf(emptyList())
        override suspend fun toggleLike(userId: String, track: Track): Result<Boolean> = Result.success(true)
        override suspend fun createPlaylist(userId: String, name: String, description: String): Result<Playlist> =
            Result.failure(UnsupportedOperationException())
        override suspend fun renamePlaylist(userId: String, playlistId: String, newName: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun deletePlaylist(userId: String, playlistId: String): Result<Unit> = Result.success(Unit)
        override suspend fun addTrackToPlaylist(userId: String, playlistId: String, track: Track): Result<Unit> =
            Result.success(Unit)
        override suspend fun removeTrackFromPlaylist(userId: String, playlistId: String, trackId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun recordHistory(userId: String, track: Track) = Unit
        override suspend fun syncFromRemote(userId: String): Result<Unit> = Result.success(Unit)
    }

    private class FakeGestureDownloadRepository : DownloadRepository {
        override fun observeDownloadStates(userId: String): Flow<Map<String, DownloadState>> = flowOf(emptyMap())
        override fun observeDownloadedTracks(userId: String): Flow<List<Track>> = flowOf(emptyList())
        override suspend fun enqueueDownload(userId: String, track: Track): Result<Unit> = Result.success(Unit)
        override suspend fun removeDownload(userId: String, trackId: String): Result<Unit> = Result.success(Unit)
    }
}
