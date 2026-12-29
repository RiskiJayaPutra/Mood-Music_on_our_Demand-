package com.mood.app.feature.player

import androidx.lifecycle.SavedStateHandle
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.SearchFilterType
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.library.LibraryTab
import com.mood.app.feature.library.PlaylistDetailViewModel
import com.mood.app.ui.components.toReadableMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
class V34UiAndGestureTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun computePagerSeekAction_mapsDeltasWithoutFeedbackLoops() {
        assertEquals(PagerSeekAction.NO_OP, PlayerGesturePolicy.computePagerSeekAction(2, 2))
        assertEquals(PagerSeekAction.NO_OP, PlayerGesturePolicy.computePagerSeekAction(-1, 0))
        assertEquals(PagerSeekAction.NEXT, PlayerGesturePolicy.computePagerSeekAction(3, 2))
        assertEquals(PagerSeekAction.PREVIOUS, PlayerGesturePolicy.computePagerSeekAction(1, 2))
        assertEquals(PagerSeekAction.JUMP, PlayerGesturePolicy.computePagerSeekAction(5, 2))
        assertEquals(PagerSeekAction.JUMP, PlayerGesturePolicy.computePagerSeekAction(0, 3))
    }

    @Test
    fun evaluateMiniPlayerSwipe_mapsLeftToNextAndRightToPrevious() {
        assertEquals(
            SwipeTrackAction.NEXT,
            PlayerGesturePolicy.evaluateMiniPlayerSwipe(offsetX = -100f, containerWidthPx = 400f),
        )
        assertEquals(
            SwipeTrackAction.PREVIOUS,
            PlayerGesturePolicy.evaluateMiniPlayerSwipe(offsetX = 100f, containerWidthPx = 400f),
        )
        assertEquals(
            SwipeTrackAction.NONE,
            PlayerGesturePolicy.evaluateMiniPlayerSwipe(offsetX = 40f, containerWidthPx = 400f),
        )
        assertEquals(
            SwipeTrackAction.NONE,
            PlayerGesturePolicy.evaluateMiniPlayerSwipe(offsetX = -150f, containerWidthPx = 0f),
        )
    }

    @Test
    fun evaluatePullDownCollapse_checksPositiveThreshold() {
        assertTrue(PlayerGesturePolicy.evaluatePullDownCollapse(offsetY = 160f, thresholdPx = 160f))
        assertTrue(PlayerGesturePolicy.evaluatePullDownCollapse(offsetY = 220f, thresholdPx = 160f))
        assertFalse(PlayerGesturePolicy.evaluatePullDownCollapse(offsetY = 120f, thresholdPx = 160f))
        assertFalse(PlayerGesturePolicy.evaluatePullDownCollapse(offsetY = -40f, thresholdPx = 160f))
        assertFalse(PlayerGesturePolicy.evaluatePullDownCollapse(offsetY = 200f, thresholdPx = 0f))
    }

    @Test
    fun readableErrorMessages_areIndonesianAndHideLegacyProviderNames() {
        val messages = listOf(
            AppError.MissingApiKey.toReadableMessage(),
            AppError.DownloadNotAllowed.toReadableMessage(),
            AppError.NotAuthenticated.toReadableMessage(),
            AppError.NetworkError().toReadableMessage(),
        )
        messages.forEach { msg ->
            assertFalse("Message must not leak Jamendo: $msg", msg.contains("Jamendo", ignoreCase = true))
            assertFalse(
                "Message must not leak local.properties: $msg",
                msg.contains("local.properties", ignoreCase = true),
            )
            assertTrue("Message must not be blank", msg.isNotBlank())
        }
    }

    @Test
    fun filterAndLibraryTabLabels_areConsistentIndonesian() {
        assertEquals(listOf("Lagu", "Lirik", "Playlist", "Artis", "Perangkat"), SearchFilterType.entries.map { it.label })
        assertEquals(listOf("Disukai", "Playlist", "Artis", "Offline", "Perangkat"), LibraryTab.entries.map { it.label })
    }

    @Test
    fun qualityMusicTrackFilter_rejectsMultiHourLofiRainAndAmbientJunk() {
        val realSong = sampleTrack("real").copy(title = "Berharap Kau Kembali", durationSec = 248)
        val lofiRain3Hours = sampleTrack("junk1").copy(title = "Lofi Rain 3 Hours Study Beats", durationSec = 10_800)
        val longMix = sampleTrack("junk2").copy(title = "Chill Acoustic Playlist", durationSec = 3_600)
        val whiteNoise = sampleTrack("junk3").copy(title = "Rain Sounds for Deep Sleep", durationSec = 300)
        val tinyClip = sampleTrack("junk4").copy(title = "Intro Jingle", durationSec = 18)

        assertTrue(YouTubeMapper.isQualityMusicTrack(realSong))
        assertFalse(YouTubeMapper.isQualityMusicTrack(lofiRain3Hours))
        assertFalse(YouTubeMapper.isQualityMusicTrack(longMix))
        assertFalse(YouTubeMapper.isQualityMusicTrack(whiteNoise))
        assertFalse(YouTubeMapper.isQualityMusicTrack(tinyClip))
    }

    @Test
    fun playlistDetailViewModel_reorderTrackAndShufflePlay_delegateProperly() = runTest {
        val tracks = listOf(
            sampleTrack("t1"),
            sampleTrack("t2"),
            sampleTrack("t3"),
        )
        val libraryRepo = ReorderRecordingLibraryRepository(
            Playlist(
                id = "pl-1",
                name = "Fokus Malam",
                description = "",
                artworkUrl = null,
                source = PlaylistSource.USER_LIBRARY,
                tracks = tracks,
                trackCount = tracks.size,
            ),
        )
        val playerRepo = CapturingPlayerRepository()
        val authRepo = StaticAuthRepository(UserProfile(uid = "u1", email = "a@b.com", displayName = "Anang"))
        val downloadRepo = NoOpDownloadRepository()

        val viewModel = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "playlistId" to "pl-1",
                    "source" to PlaylistSource.USER_LIBRARY.name,
                ),
            ),
            musicRepository = NoOpMusicRepository(),
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            authRepository = authRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepo, libraryRepo),
            downloadTrackUseCase = DownloadTrackUseCase(authRepo, downloadRepo),
        )
        advanceUntilIdle()

        viewModel.reorderTrack(fromIndex = 0, toIndex = 2)
        viewModel.reorderTrack(fromIndex = 1, toIndex = 1) // no-op
        viewModel.reorderTrack(fromIndex = -1, toIndex = 2) // out-of-bounds no-op
        advanceUntilIdle()

        assertEquals(listOf(0 to 2), libraryRepo.recordedMoves)

        viewModel.shufflePlay()
        advanceUntilIdle()
        assertEquals(3, playerRepo.lastPlayedQueue.size)
        assertEquals(tracks.map { it.id }.toSet(), playerRepo.lastPlayedQueue.map { it.id }.toSet())
    }

    private fun sampleTrack(id: String): Track = Track(
        id = id,
        title = "Track $id",
        artistName = "Artist $id",
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 200,
        artworkUrl = "",
        streamUrl = "https://example.com/$id.mp3",
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    private class StaticAuthRepository(user: UserProfile?) : AuthRepository {
        override val currentUser: StateFlow<UserProfile?> = MutableStateFlow(user)
        override suspend fun signInWithEmail(email: String, password: String): Result<UserProfile> =
            Result.failure(UnsupportedOperationException())
        override suspend fun registerWithEmail(email: String, password: String, displayName: String): Result<UserProfile> =
            Result.failure(UnsupportedOperationException())
        override suspend fun signInWithGoogleIdToken(idToken: String): Result<UserProfile> =
            Result.failure(UnsupportedOperationException())
        override suspend fun signOut() = Unit
    }

    private class ReorderRecordingLibraryRepository(playlist: Playlist) : LibraryRepository {
        private val playlistFlow = MutableStateFlow<Playlist?>(playlist)
        val recordedMoves = mutableListOf<Pair<Int, Int>>()

        override fun observeLikedTracks(userId: String): Flow<List<Track>> = flowOf(emptyList())
        override fun observeLikedTrackIds(userId: String): Flow<Set<String>> = flowOf(emptySet())
        override fun observePlaylists(userId: String): Flow<List<Playlist>> = flowOf(listOfNotNull(playlistFlow.value))
        override fun observePlaylistDetail(userId: String, playlistId: String): Flow<Playlist?> = playlistFlow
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
        override suspend fun reorderPlaylistTracks(
            userId: String,
            playlistId: String,
            fromIndex: Int,
            toIndex: Int,
        ): Result<Unit> {
            recordedMoves.add(fromIndex to toIndex)
            return Result.success(Unit)
        }
        override suspend fun recordHistory(userId: String, track: Track) = Unit
        override suspend fun syncFromRemote(userId: String): Result<Unit> = Result.success(Unit)
    }

    private class CapturingPlayerRepository : PlayerRepository {
        override val playbackState: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState())
        var lastPlayedQueue: List<Track> = emptyList()

        override suspend fun playQueue(tracks: List<Track>, startIndex: Int) {
            lastPlayedQueue = tracks
        }
        override fun togglePlayPause() = Unit
        override fun skipNext() = Unit
        override fun skipPrevious() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override suspend fun restoreForUser(userId: String) = Unit
        override suspend fun stopAndClearOnLogout() = Unit
    }

    private class NoOpMusicRepository : MusicRepository {
        override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int): Result<List<Track>> =
            Result.success(emptyList())
        override suspend fun getTrendingTracks(page: Int, pageSize: Int): Result<List<Track>> =
            Result.success(emptyList())
        override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int): Result<List<Track>> =
            Result.success(emptyList())
        override suspend fun getCuratedPlaylists(page: Int, pageSize: Int): Result<List<Playlist>> =
            Result.success(emptyList())
        override suspend fun getCuratedPlaylistDetail(playlistId: String): Result<Playlist> =
            Result.failure(UnsupportedOperationException())
    }

    private class NoOpDownloadRepository : DownloadRepository {
        override fun observeDownloadedTracks(userId: String): Flow<List<Track>> = flowOf(emptyList())
        override fun observeDownloadStates(userId: String): Flow<Map<String, DownloadState>> = flowOf(emptyMap())
        override suspend fun enqueueDownload(userId: String, track: Track): Result<Unit> = Result.success(Unit)
        override suspend fun removeDownload(userId: String, trackId: String): Result<Unit> = Result.success(Unit)
    }
}
