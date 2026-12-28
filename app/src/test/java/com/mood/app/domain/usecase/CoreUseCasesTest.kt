package com.mood.app.domain.usecase

import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CoreUseCasesTest {

    private lateinit var musicRepository: MusicRepository
    private lateinit var authRepository: AuthRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var downloadRepository: DownloadRepository
    private lateinit var currentUserFlow: MutableStateFlow<UserProfile?>

    private lateinit var getTracksByMoodUseCase: GetTracksByMoodUseCase
    private lateinit var searchTracksUseCase: SearchTracksUseCase
    private lateinit var toggleLikeTrackUseCase: ToggleLikeTrackUseCase
    private lateinit var downloadTrackUseCase: DownloadTrackUseCase

    @Before
    fun setUp() {
        musicRepository = mockk()
        authRepository = mockk()
        libraryRepository = mockk()
        downloadRepository = mockk()
        currentUserFlow = MutableStateFlow(null)

        every { authRepository.currentUser } returns currentUserFlow

        getTracksByMoodUseCase = GetTracksByMoodUseCase(musicRepository)
        searchTracksUseCase = SearchTracksUseCase(musicRepository)
        toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository)
        downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository)
    }

    @Test
    fun getTracksByMood_delegatesToMusicRepository() = runTest {
        val expected = listOf(sampleTrack(id = "1"))
        coEvery { musicRepository.getTracksByMood(MoodCategory.CHILL, 1, 15) } returns Result.success(expected)

        val result = getTracksByMoodUseCase(MoodCategory.CHILL, page = 1, pageSize = 15)

        assertEquals(Result.success(expected), result)
        coVerify(exactly = 1) { musicRepository.getTracksByMood(MoodCategory.CHILL, 1, 15) }
    }

    @Test
    fun searchTracks_blankQueryWithoutMood_returnsEmptyWithoutCallingRepo() = runTest {
        val result = searchTracksUseCase(query = "   ", mood = null)

        assertEquals(Result.success(emptyList<Track>()), result)
        coVerify(exactly = 0) { musicRepository.searchTracks(any(), any(), any(), any()) }
    }

    @Test
    fun searchTracks_blankQueryWithMood_delegatesToRepo() = runTest {
        val expected = listOf(sampleTrack(id = "2"))
        coEvery { musicRepository.searchTracks("", MoodCategory.FOCUS, 0, 20) } returns Result.success(expected)

        val result = searchTracksUseCase(query = "   ", mood = MoodCategory.FOCUS)

        assertEquals(Result.success(expected), result)
        coVerify(exactly = 1) { musicRepository.searchTracks("", MoodCategory.FOCUS, 0, 20) }
    }

    @Test
    fun searchTracks_trimsQueryBeforeCallingRepo() = runTest {
        val expected = listOf(sampleTrack(id = "3"))
        coEvery { musicRepository.searchTracks("ambient", MoodCategory.CHILL, 0, 20) } returns Result.success(expected)

        val result = searchTracksUseCase(query = "  ambient  ", mood = MoodCategory.CHILL)

        assertEquals(Result.success(expected), result)
        coVerify(exactly = 1) { musicRepository.searchTracks("ambient", MoodCategory.CHILL, 0, 20) }
    }

    @Test
    fun downloadTrack_whenNotAuthenticated_returnsNotAuthenticated() = runTest {
        currentUserFlow.value = null
        val track = sampleTrack(downloadUrl = "https://cdn.jamendo.com/track.mp3", isDownloadAllowed = true)

        val result = downloadTrackUseCase(track)

        assertTrue(result.isFailure)
        assertEquals(AppError.NotAuthenticated, result.exceptionOrNull())
        coVerify(exactly = 0) { downloadRepository.enqueueDownload(any(), any()) }
    }

    @Test
    fun downloadTrack_whenDownloadNotAllowedOrUrlNull_returnsDownloadNotAllowedAndNeverCallsRepo() = runTest {
        currentUserFlow.value = UserProfile(uid = "user-1", email = "a@b.com", displayName = "A")

        val disallowedTrack = sampleTrack(downloadUrl = "https://cdn.jamendo.com/track.mp3", isDownloadAllowed = false)
        val nullUrlTrack = sampleTrack(downloadUrl = null, isDownloadAllowed = true)
        val blankUrlTrack = sampleTrack(downloadUrl = "   ", isDownloadAllowed = true)

        val disallowedResult = downloadTrackUseCase(disallowedTrack)
        val nullUrlResult = downloadTrackUseCase(nullUrlTrack)
        val blankUrlResult = downloadTrackUseCase(blankUrlTrack)

        assertEquals(AppError.DownloadNotAllowed, disallowedResult.exceptionOrNull())
        assertEquals(AppError.DownloadNotAllowed, nullUrlResult.exceptionOrNull())
        assertEquals(AppError.DownloadNotAllowed, blankUrlResult.exceptionOrNull())
        coVerify(exactly = 0) { downloadRepository.enqueueDownload(any(), any()) }
    }

    @Test
    fun downloadTrack_whenAllowedAndValidUrl_enqueuesViaDownloadRepository() = runTest {
        currentUserFlow.value = UserProfile(uid = "user-1", email = "a@b.com", displayName = "A")
        val track = sampleTrack(downloadUrl = "https://cdn.jamendo.com/track.mp3", isDownloadAllowed = true)
        coEvery { downloadRepository.enqueueDownload("user-1", track) } returns Result.success(Unit)

        val result = downloadTrackUseCase(track)

        assertEquals(Result.success(Unit), result)
        coVerify(exactly = 1) { downloadRepository.enqueueDownload("user-1", track) }
    }

    @Test
    fun toggleLikeTrack_whenNotAuthenticated_returnsNotAuthenticated() = runTest {
        currentUserFlow.value = null
        val track = sampleTrack()

        val result = toggleLikeTrackUseCase(track)

        assertTrue(result.isFailure)
        assertEquals(AppError.NotAuthenticated, result.exceptionOrNull())
        coVerify(exactly = 0) { libraryRepository.toggleLike(any(), any()) }
    }

    @Test
    fun toggleLikeTrack_delegatesWithActiveUserId() = runTest {
        currentUserFlow.value = UserProfile(uid = "user-42", email = "u@mood.app", displayName = "User")
        val track = sampleTrack(id = "track-99")
        coEvery { libraryRepository.toggleLike("user-42", track) } returns Result.success(true)

        val result = toggleLikeTrackUseCase(track)

        assertEquals(Result.success(true), result)
        coVerify(exactly = 1) { libraryRepository.toggleLike("user-42", track) }
    }

    @Test
    fun downloadTrackBatchUseCase_skipsActiveCompletedAndIneligibleAndEnqueuesPending() = runTest {
        val batchUseCase = DownloadTrackBatchUseCase(authRepository, downloadTrackUseCase)
        val completed = sampleTrack(id = "t-done")
        val queued = sampleTrack(id = "t-queued")
        val pendingA = sampleTrack(id = "t-pending-a")
        val pendingB = sampleTrack(id = "t-pending-b")
        val ineligible = sampleTrack(id = "t-locked", downloadUrl = null, isDownloadAllowed = false)

        // Unauthenticated guard
        currentUserFlow.value = null
        val unauthResult = batchUseCase(
            tracks = listOf(pendingA),
            existingDownloadStates = emptyMap(),
        )
        assertTrue(unauthResult.requiresSignIn)
        assertEquals(0, unauthResult.enqueuedCount)

        currentUserFlow.value = UserProfile(uid = "user-42", email = "u@mood.app", displayName = "User")
        coEvery { downloadRepository.enqueueDownload("user-42", any()) } returns Result.success(Unit)

        val result = batchUseCase(
            tracks = listOf(completed, queued, pendingA, pendingA, pendingB, ineligible),
            existingDownloadStates = mapOf(
                "t-done" to DownloadState.Completed,
                "t-queued" to DownloadState.Queued(),
                "t-pending-b" to DownloadState.Failed("retry"),
            ),
        )

        assertEquals(2, result.enqueuedCount)
        assertEquals(2, result.alreadyDownloadedOrActiveCount)
        assertEquals(1, result.ineligibleCount)
        assertEquals(0, result.failedCount)
        coVerify(exactly = 1) { downloadRepository.enqueueDownload("user-42", pendingA) }
        coVerify(exactly = 1) { downloadRepository.enqueueDownload("user-42", pendingB) }
    }

    @Test
    fun signOutUseCase_rethrowsCancellationExceptionAndContinuesOnNonCancellationErrors() = runTest {
        val playerRepository = mockk<PlayerRepository>(relaxed = true)
        coEvery { authRepository.signOut() } returns Unit

        // Cancellation from pauseDownloads must propagate without signing out
        val cancelOnPause = SignOutUseCase(
            playerRepository = playerRepository,
            authRepository = authRepository,
            pauseDownloads = { throw CancellationException("cancelled") },
        )
        var cancelledFromPause = false
        try {
            cancelOnPause()
        } catch (_: CancellationException) {
            cancelledFromPause = true
        }
        assertTrue(cancelledFromPause)
        coVerify(exactly = 0) { authRepository.signOut() }

        // Cancellation from player teardown must propagate without signing out
        coEvery { playerRepository.stopAndClearOnLogout() } throws CancellationException("teardown cancelled")
        val cancelOnStop = SignOutUseCase(
            playerRepository = playerRepository,
            authRepository = authRepository,
        )
        var cancelledFromStop = false
        try {
            cancelOnStop()
        } catch (_: CancellationException) {
            cancelledFromStop = true
        }
        assertTrue(cancelledFromStop)
        coVerify(exactly = 0) { authRepository.signOut() }

        // Non-cancellation error in pauseDownloads still completes player stop + auth sign-out
        coEvery { playerRepository.stopAndClearOnLogout() } returns Unit
        val resilientSignOut = SignOutUseCase(
            playerRepository = playerRepository,
            authRepository = authRepository,
            pauseDownloads = { throw IllegalStateException("pause failed") },
        )
        resilientSignOut()
        coVerify(exactly = 1) { authRepository.signOut() }
    }

    private fun sampleTrack(
        id: String = "track-1",
        downloadUrl: String? = "https://cdn.jamendo.com/dl/1.mp3",
        isDownloadAllowed: Boolean = true,
    ) = Track(
        id = id,
        title = "Midnight Drift",
        artistName = "Echoes",
        albumName = "Night Waves",
        albumId = "album-1",
        durationSec = 210,
        artworkUrl = "https://cdn.jamendo.com/art/1.jpg",
        streamUrl = "https://cdn.jamendo.com/stream/1.mp3",
        downloadUrl = downloadUrl,
        isDownloadAllowed = isDownloadAllowed,
    )
}
