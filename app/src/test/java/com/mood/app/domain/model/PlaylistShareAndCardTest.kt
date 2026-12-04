package com.mood.app.domain.model

import androidx.lifecycle.SavedStateHandle
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.library.PlaylistDetailViewModel
import com.mood.app.ui.components.ShareCardRenderer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaylistShareAndCardTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun playlistShareHelper_parsesValidLinksAndRejectsUnsafeUris() {
        assertEquals("pl_abc12345", PlaylistShareHelper.parseDeepLinkShareId("mood://playlist/pl_abc12345"))
        assertEquals("pl_abc12345", PlaylistShareHelper.parseDeepLinkShareId("https://mood.app/playlist/pl_abc12345"))
        assertNull(PlaylistShareHelper.parseDeepLinkShareId("mood://track/dQw4w9WgXcQ"))
        assertNull(PlaylistShareHelper.parseDeepLinkShareId("mood://playlist/../../etc"))
        assertNull(PlaylistShareHelper.parseDeepLinkShareId("javascript:alert(1)"))
        assertNull(PlaylistShareHelper.parseDeepLinkShareId("mood://playlist/ab"))

        val streamingTrack = Track("yt123456", "Skyline", "Nova", "LP", "a1", 210, "", "https://music.youtube.com/watch?v=yt123456", null, true)
        val localTrack = Track("local:99", "Local Demo", "Me", "Device", "la1", 180, "", "content://media/external/audio/media/99", null, false)
        val shareable = PlaylistShareHelper.filterShareableTracks(listOf(streamingTrack, localTrack))
        assertEquals(listOf(streamingTrack), shareable)

        val formatted = PlaylistShareHelper.formatShareText("Focus Mix", 1, "pl_abc12345", "Anang")
        assertTrue(formatted.contains("Focus Mix"))
        assertTrue(formatted.contains("mood://playlist/pl_abc12345"))
        assertTrue(formatted.contains("Anang"))
    }

    @Test
    fun playlistDetailViewModel_supportsSharingUserPlaylistAndImportingSharedSnapshot() = runTest {
        val sampleTrack = Track("yt987654", "Night Drive", "Synth", "Neon", "a2", 200, "", "https://music.youtube.com/watch?v=yt987654", null, true)
        val sharedPlaylist = Playlist(
            id = "pl_shared_01",
            name = "Road Trip",
            description = "Dibagikan oleh Budi",
            artworkUrl = null,
            source = PlaylistSource.SHARED_SNAPSHOT,
            tracks = listOf(sampleTrack),
            trackCount = 1,
        )

        val authRepo = mockk<AuthRepository>(relaxed = true)
        every { authRepo.currentUser } returns MutableStateFlow(UserProfile("u1", "a@b.c", "Anang"))
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTrackIds(any()) } returns flowOf(emptySet())
        every { libraryRepo.observePlaylists(any()) } returns flowOf(emptyList())
        coEvery { libraryRepo.fetchSharedPlaylist("pl_shared_01") } returns Result.success(sharedPlaylist)
        coEvery { libraryRepo.importSharedPlaylist("u1", sharedPlaylist) } returns Result.success(
            sharedPlaylist.copy(id = "local_copy_1", source = PlaylistSource.USER_LIBRARY),
        )
        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadStates(any()) } returns flowOf(emptyMap())

        val sharedVm = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "playlistId" to "pl_shared_01",
                    "source" to PlaylistSource.SHARED_SNAPSHOT.name,
                ),
            ),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            authRepository = authRepo,
            playerRepository = mockk<PlayerRepository>(relaxed = true),
            toggleLikeTrackUseCase = mockk<ToggleLikeTrackUseCase>(relaxed = true),
            downloadTrackUseCase = mockk<DownloadTrackUseCase>(relaxed = true),
        )
        advanceUntilIdle()

        assertTrue(sharedVm.uiState.value.isSharedSnapshot)
        assertFalse(sharedVm.uiState.value.isEditable)
        assertEquals("Road Trip", sharedVm.uiState.value.playlist?.name)

        sharedVm.importSharedPlaylist()
        advanceUntilIdle()
        coVerify(exactly = 1) { libraryRepo.importSharedPlaylist("u1", sharedPlaylist) }

        // User playlist share flow
        val ownedPlaylist = sharedPlaylist.copy(id = "user_pl_1", source = PlaylistSource.USER_LIBRARY)
        every { libraryRepo.observePlaylistDetail("u1", "user_pl_1") } returns flowOf(ownedPlaylist)
        coEvery { libraryRepo.publishSharedPlaylist("u1", "Anang", ownedPlaylist) } returns Result.success("pl_published_99")

        val ownedVm = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "playlistId" to "user_pl_1",
                    "source" to PlaylistSource.USER_LIBRARY.name,
                ),
            ),
            musicRepository = mockk<MusicRepository>(relaxed = true),
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            authRepository = authRepo,
            playerRepository = mockk<PlayerRepository>(relaxed = true),
            toggleLikeTrackUseCase = mockk<ToggleLikeTrackUseCase>(relaxed = true),
            downloadTrackUseCase = mockk<DownloadTrackUseCase>(relaxed = true),
        )
        advanceUntilIdle()
        ownedVm.sharePlaylist()
        advanceUntilIdle()

        assertTrue(ownedVm.uiState.value.pendingShareText.orEmpty().contains("mood://playlist/pl_published_99"))
        ownedVm.consumePendingShareText()
        assertNull(ownedVm.uiState.value.pendingShareText)
    }

    @Test
    fun shareCardRenderer_rendersTrackQuoteAndInsightsBitmapsAtExpectedDimensions() {
        val track = Track("yt123456", "Midnight Fox", "MOOD Band", "V3", "a1", 215, "", "https://music.youtube.com/watch?v=yt123456", null, true)
        val trackBitmap = ShareCardRenderer.renderTrackCard(
            track = track,
            lyricQuote = "Under neon skies we chase the rhythm all night long",
        )
        assertEquals(ShareCardRenderer.CARD_WIDTH, trackBitmap.width)
        assertEquals(ShareCardRenderer.CARD_HEIGHT, trackBitmap.height)
        trackBitmap.recycle()

        val insights = ListeningInsights(
            totalListeningMinutes = 142L,
            totalTracksPlayed = 37,
            totalPositivePlays = 37,
            peakBucket = TimeOfDayBucket.MORNING,
            topArtists = listOf(ArtistInsight("MOOD Band", 48L * 60_000L, 12, 0.5f, null)),
            topTracks = listOf(TrackAffinity(track = track, positivePlayCount = 12, earlySkipCount = 0, totalListenMs = 48L * 60_000L, lastPlayedAt = 1_700_000_000_000L)),
            timeDistribution = emptyList(),
        )
        val recapBitmap = ShareCardRenderer.renderInsightsCard(insights = insights)
        assertEquals(ShareCardRenderer.CARD_WIDTH, recapBitmap.width)
        assertEquals(ShareCardRenderer.CARD_HEIGHT, recapBitmap.height)
        recapBitmap.recycle()
    }
}
