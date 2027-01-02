package com.mood.app.feature

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.mood.app.data.remote.cloud.MoodJamClient
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.FollowedArtist
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistImportProgress
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.SharedPlaylistLink
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ImportExternalPlaylistUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.artist.ArtistDetailViewModel
import com.mood.app.feature.library.LibraryTab
import com.mood.app.feature.library.LibraryViewModel
import com.mood.app.feature.library.PlaylistDetailViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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
class V60ArtistFollowAndLibraryImportTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var authRepository: AuthRepository
    private lateinit var musicRepository: MusicRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var downloadRepository: DownloadRepository
    private lateinit var playerRepository: PlayerRepository
    private lateinit var currentUserFlow: MutableStateFlow<UserProfile?>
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
            UserProfile(uid = "user-1", email = "anang@mood.app", displayName = "Anang"),
        )
        every { authRepository.currentUser } returns currentUserFlow
        every { playerRepository.playbackState } returns MutableStateFlow(PlaybackState())
        every { libraryRepository.observeLikedTracks("user-1") } returns flowOf(emptyList())
        every { libraryRepository.observeLikedTrackIds("user-1") } returns flowOf(emptySet())
        every { libraryRepository.observePlaylists("user-1") } returns flowOf(emptyList())
        every { libraryRepository.observeAllTrackAffinities("user-1") } returns flowOf(emptyList())
        every { libraryRepository.observeFollowedArtists("user-1") } returns flowOf(emptyList())
        every { libraryRepository.observeIsArtistFollowed("user-1", any()) } returns flowOf(false)
        every { downloadRepository.observeDownloadedTracks("user-1") } returns flowOf(emptyList())
        every { downloadRepository.observeDownloadStates("user-1") } returns flowOf(emptyMap())
        every { downloadRepository.observeActiveDownloads("user-1") } returns flowOf(emptyList())
        every { downloadRepository.observeDownloadedSizes("user-1") } returns flowOf(emptyMap())

        toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository)
        downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository)
    }

    @Test
    fun artistDetailViewModel_observesFollowStateAndToggleFollowEmitsSnackbar() = runTest {
        val isFollowedFlow = MutableStateFlow(false)
        every { libraryRepository.observeIsArtistFollowed("user-1", "Tulus") } returns isFollowedFlow
        coEvery {
            musicRepository.getArtistDetail(artistName = "Tulus", channelId = "UC_tulus")
        } returns Result.success(
            ArtistDetail(
                artistName = "Tulus",
                channelId = "UC_tulus",
                avatarUrl = "https://img.example/tulus.jpg",
                relatedArtists = listOf(
                    ArtistSummary(id = "UC_hindia", name = "Hindia", subtitle = "2,1 jt penggemar"),
                ),
            ),
        )
        coEvery {
            libraryRepository.toggleFollowArtist(
                userId = "user-1",
                artistName = "Tulus",
                channelId = "UC_tulus",
                avatarUrl = "https://img.example/tulus.jpg",
            )
        } coAnswers {
            val next = !isFollowedFlow.value
            isFollowedFlow.value = next
            Result.success(next)
        }

        val viewModel = ArtistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf("artistName" to "Tulus", "channelId" to "UC_tulus"),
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

        assertFalse(viewModel.uiState.value.isFollowed)
        assertEquals(1, viewModel.uiState.value.detail?.relatedArtists?.size)

        viewModel.events.test {
            viewModel.toggleFollow()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isFollowed)
            assertEquals("Mengikuti Tulus", awaitItem())

            viewModel.toggleFollow()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isFollowed)
            assertEquals("Berhenti mengikuti Tulus", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 2) {
            libraryRepository.toggleFollowArtist(
                userId = "user-1",
                artistName = "Tulus",
                channelId = "UC_tulus",
                avatarUrl = "https://img.example/tulus.jpg",
            )
        }
    }

    @Test
    fun libraryViewModel_observesFollowedArtistsAndUnfollowsCleanly() = runTest {
        val tulus = FollowedArtist(
            artistKey = "tulus",
            artistName = "Tulus",
            channelId = "UC_tulus",
            avatarUrl = "https://img.example/tulus.jpg",
            followedAt = 1_700_000_000_000L,
        )
        val followedFlow = MutableStateFlow(listOf(tulus))
        every { libraryRepository.observeFollowedArtists("user-1") } returns followedFlow
        coEvery { libraryRepository.unfollowArtist("user-1", "tulus") } coAnswers {
            followedFlow.value = emptyList()
            Result.success(Unit)
        }

        val viewModel = LibraryViewModel(
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
        )
        advanceUntilIdle()

        viewModel.selectTab(LibraryTab.ARTISTS)
        assertEquals(LibraryTab.ARTISTS, viewModel.uiState.value.selectedTab)
        assertEquals(listOf(tulus), viewModel.uiState.value.followedArtists)

        viewModel.events.test {
            viewModel.unfollowArtist(tulus)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.followedArtists.isEmpty())
            assertEquals("Berhenti mengikuti Tulus", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 1) { libraryRepository.unfollowArtist("user-1", "tulus") }
    }

    @Test
    fun libraryViewModel_startPlaylistImport_collectsProgressAndDismissClearsState() = runTest {
        val importUseCase = mockk<ImportExternalPlaylistUseCase>()
        val rawUrl = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"
        every {
            importUseCase.import(
                userId = "user-1",
                rawUrl = rawUrl,
                customPlaylistName = "Roadtrip Indo",
            )
        } returns flowOf(
            PlaylistImportProgress.FetchingMetadata,
            PlaylistImportProgress.MatchingTracks("Roadtrip Indo", matchedCount = 2, processedCount = 3, totalCount = 3),
            PlaylistImportProgress.SavingPlaylist("Roadtrip Indo", matchedCount = 2),
            PlaylistImportProgress.Completed(
                playlistId = "pl-new",
                playlistTitle = "Roadtrip Indo",
                matchedCount = 2,
                totalCount = 3,
                skippedCount = 1,
            ),
        )

        val viewModel = LibraryViewModel(
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
            importExternalPlaylistUseCase = importUseCase,
        )
        advanceUntilIdle()

        viewModel.events.test {
            viewModel.startPlaylistImport(rawUrl = rawUrl, customName = "Roadtrip Indo")
            advanceUntilIdle()

            val progress = viewModel.uiState.value.importProgress
            assertTrue(progress is PlaylistImportProgress.Completed)
            assertEquals(2, (progress as PlaylistImportProgress.Completed).matchedCount)
            assertEquals("Playlist \"Roadtrip Indo\" diimpor (2 lagu)", awaitItem())

            viewModel.dismissImportProgress()
            assertNull(viewModel.uiState.value.importProgress)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun libraryViewModel_dismissImportProgress_cancelsActiveImportJob() = runTest {
        val importUseCase = mockk<ImportExternalPlaylistUseCase>()
        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        every {
            importUseCase.import(userId = "user-1", rawUrl = "https://open.spotify.com/playlist/abc", customPlaylistName = null)
        } returns flow {
            emit(PlaylistImportProgress.FetchingMetadata)
            try {
                gate.await()
            } finally {
                cancelled = true
            }
        }

        val viewModel = LibraryViewModel(
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
            importExternalPlaylistUseCase = importUseCase,
        )
        runCurrent()

        viewModel.startPlaylistImport("https://open.spotify.com/playlist/abc")
        runCurrent()
        assertEquals(PlaylistImportProgress.FetchingMetadata, viewModel.uiState.value.importProgress)

        viewModel.dismissImportProgress()
        runCurrent()
        assertNull(viewModel.uiState.value.importProgress)
        assertTrue(cancelled)
    }

    @Test
    fun playlistDetailViewModel_sharePlaylistLink_usesCloudUrlWhenMoodJamClientEnabled() = runTest {
        val playlist = samplePlaylist()
        every { libraryRepository.observePlaylistDetail("user-1", "pl-1") } returns flowOf(playlist)

        val moodJamClient = mockk<MoodJamClient>()
        every { moodJamClient.isEnabled } returns true
        coEvery {
            moodJamClient.publishSharedPlaylist(
                playlistName = "Roadtrip",
                creatorName = "Anang",
                tracks = playlist.tracks,
                authToken = any(),
                description = "Malam santai",
            )
        } returns Result.success(
            SharedPlaylistLink(
                shareId = "share-xyz",
                title = "Roadtrip",
                creatorName = "Anang",
                trackCount = 2,
                shareUrl = "https://mood.cloud/s/share-xyz",
                deepLink = "mood://playlist/share-xyz",
                createdAtMs = 1_700_000_000_000L,
            ),
        )

        val viewModel = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf("playlistId" to "pl-1", "source" to PlaylistSource.USER_LIBRARY.name),
            ),
            musicRepository = musicRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            authRepository = authRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
            downloadTrackBatchUseCase = DownloadTrackBatchUseCase(authRepository, downloadTrackUseCase),
            moodJamClient = moodJamClient,
        )
        advanceUntilIdle()

        var sharedTitle: String? = null
        var sharedText: String? = null
        viewModel.sharePlaylistLink { title, text ->
            sharedTitle = title
            sharedText = text
        }
        advanceUntilIdle()

        assertEquals("Roadtrip", sharedTitle)
        assertEquals(
            "Dengarkan playlist \"Roadtrip\" di MOOD:\nhttps://mood.cloud/s/share-xyz",
            sharedText,
        )
        assertFalse(viewModel.uiState.value.isSharingPlaylist)
    }

    @Test
    fun playlistDetailViewModel_sharePlaylistLink_fallsBackToLocalSummaryOnCloudErrorAndStandalone() = runTest {
        val playlist = samplePlaylist()
        every { libraryRepository.observePlaylistDetail("user-1", "pl-1") } returns flowOf(playlist)

        // Case 1: Cloud enabled but network call fails -> falls back to local summary
        val failingClient = mockk<MoodJamClient>()
        every { failingClient.isEnabled } returns true
        coEvery {
            failingClient.publishSharedPlaylist(any(), any(), any(), any(), any())
        } returns Result.failure(IllegalStateException("offline"))

        val cloudVm = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf("playlistId" to "pl-1", "source" to PlaylistSource.USER_LIBRARY.name),
            ),
            musicRepository = musicRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            authRepository = authRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = toggleLikeTrackUseCase,
            downloadTrackUseCase = downloadTrackUseCase,
            downloadTrackBatchUseCase = DownloadTrackBatchUseCase(authRepository, downloadTrackUseCase),
            moodJamClient = failingClient,
        )
        advanceUntilIdle()

        var fallbackText: String? = null
        cloudVm.sharePlaylistLink { _, text -> fallbackText = text }
        advanceUntilIdle()

        assertEquals(
            "Playlist MOOD: Roadtrip (2 lagu)\n1. Monokrom - Tulus\n2. Evaluasi - Hindia",
            fallbackText,
        )

        // Case 2: Standalone mode (no MoodJamClient) -> returns local summary immediately
        val standaloneVm = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf("playlistId" to "pl-1", "source" to PlaylistSource.USER_LIBRARY.name),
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

        var standaloneTitle: String? = null
        var standaloneText: String? = null
        standaloneVm.sharePlaylistLink { title, text ->
            standaloneTitle = title
            standaloneText = text
        }

        assertEquals("Roadtrip", standaloneTitle)
        assertEquals(
            "Playlist MOOD: Roadtrip (2 lagu)\n1. Monokrom - Tulus\n2. Evaluasi - Hindia",
            standaloneText,
        )
    }

    private fun samplePlaylist(): Playlist = Playlist(
        id = "pl-1",
        name = "Roadtrip",
        description = "Malam santai",
        artworkUrl = "https://img.example/1.jpg",
        tracks = listOf(
            Track(
                id = "t1",
                title = "Monokrom",
                artistName = "Tulus",
                albumName = "Monokrom",
                albumId = "alb-1",
                durationSec = 214,
                artworkUrl = "https://img.example/1.jpg",
                streamUrl = "https://youtube.com/watch?v=t1",
                downloadUrl = null,
                isDownloadAllowed = true,
            ),
            Track(
                id = "t2",
                title = "Evaluasi",
                artistName = "Hindia",
                albumName = "Menari Dengan Bayangan",
                albumId = "alb-2",
                durationSec = 195,
                artworkUrl = "https://img.example/2.jpg",
                streamUrl = "https://youtube.com/watch?v=t2",
                downloadUrl = null,
                isDownloadAllowed = true,
            ),
        ),
        trackCount = 2,
        source = PlaylistSource.USER_LIBRARY,
    )
}
