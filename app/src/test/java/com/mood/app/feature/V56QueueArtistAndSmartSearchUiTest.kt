package com.mood.app.feature

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.recommendation.ListeningInsightsCalculator
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.insights.InsightsViewModel
import com.mood.app.feature.player.PlayerViewModel
import com.mood.app.feature.search.SearchNavigationCoordinator
import com.mood.app.feature.search.SearchViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class V56QueueArtistAndSmartSearchUiTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun sampleTrack(
        id: String,
        title: String,
        artist: String,
        channelId: String? = "UC_OFFICIAL_$id",
        tier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        popularityRank: Int = 0,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 210,
        artworkUrl = "https://img.example/$id.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        channelId = channelId,
        channelName = artist,
        channelTrustTier = tier,
        externalPopularityRank = popularityRank,
    )

    @Test
    fun playerViewModel_resolvesArtistAvatarUrl_andExposesQueueZones() = runTest {
        val playerRepository = mockk<PlayerRepository>(relaxed = true)
        val authRepository = mockk<AuthRepository>(relaxed = true)
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val downloadRepository = mockk<DownloadRepository>(relaxed = true)
        val lyricsRepository = mockk<LyricsRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>(relaxed = true)

        val tulusTrack = sampleTrack("t1", "Hati-Hati di Jalan", "Tulus", "UC_TULUS")
        val mahaliniTrack = sampleTrack("t2", "Sial", "Mahalini", "UC_MAHALINI")
        val playbackFlow = MutableStateFlow(
            PlaybackState(
                queue = listOf(tulusTrack, mahaliniTrack),
                currentIndex = 0,
                currentTrack = tulusTrack,
                userQueuedTrackIds = setOf("t2"),
                autoAppendedTrackIds = setOf("t3"),
            ),
        )
        every { playerRepository.playbackState } returns playbackFlow
        every { authRepository.currentUser } returns MutableStateFlow(null)
        every { lyricsRepository.observeLyrics(any()) } returns flowOf(LyricsState.Unavailable)
        coEvery { musicRepository.getArtistAvatarUrl("Tulus", "UC_TULUS") } returns
            Result.success("https://yt3.googleusercontent.com/tulus=w1080-h1080-l90-rj")
        coEvery { musicRepository.getArtistAvatarUrl("Mahalini", "UC_MAHALINI") } returns
            Result.success("https://cdn-images.dzcdn.net/images/artist/mahalini/1000x1000.jpg")

        val vm = PlayerViewModel(
            playerRepository = playerRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository),
            downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository),
            lyricsRepository = lyricsRepository,
            searchNavigationCoordinator = SearchNavigationCoordinator(),
            settingsRepository = null,
            startTrackRadioUseCase = null,
            musicRepository = musicRepository,
        )

        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }
        advanceUntilIdle()

        assertEquals(
            "https://yt3.googleusercontent.com/tulus=w1080-h1080-l90-rj",
            vm.uiState.value.artistAvatarUrl,
        )
        assertEquals(setOf("t2"), vm.uiState.value.userQueuedTrackIds)
        assertEquals(setOf("t3"), vm.uiState.value.autoAppendedTrackIds)

        playbackFlow.value = playbackFlow.value.copy(
            currentIndex = 1,
            currentTrack = mahaliniTrack,
        )
        advanceUntilIdle()

        assertEquals(
            "https://cdn-images.dzcdn.net/images/artist/mahalini/1000x1000.jpg",
            vm.uiState.value.artistAvatarUrl,
        )
        collector.cancel()
    }

    @Test
    fun searchViewModel_surfacesTopArtistCard_triggersTypoDidYouMean_andPersonalizesByAffinity() = runTest {
        val musicRepository = mockk<MusicRepository>(relaxed = true)
        val authRepository = mockk<AuthRepository>(relaxed = true)
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val downloadRepository = mockk<DownloadRepository>(relaxed = true)
        val playerRepository = mockk<PlayerRepository>(relaxed = true)
        val localAudioRepository = mockk<LocalAudioRepository>(relaxed = true)

        val user = UserProfile(uid = "u1", email = "u1@mood.app", displayName = "Anang")
        val laufeyHistoryTrack = sampleTrack("laufey-fav", "From The Start", "Laufey")
        val obscureMagnolia = sampleTrack("mag-1", "Magnolia", "magnolia celebration")
        val laufeyMagnolia = sampleTrack("mag-2", "Magnolia", "Laufey")
        val tulusHit = sampleTrack("tulus-1", "Hati-Hati di Jalan", "Tulus")

        every { authRepository.currentUser } returns MutableStateFlow(user)
        every { libraryRepository.observeLikedTrackIds("u1") } returns MutableStateFlow(emptySet())
        every { downloadRepository.observeDownloadStates("u1") } returns MutableStateFlow(emptyMap())
        every { libraryRepository.observePlaylists("u1") } returns MutableStateFlow(emptyList())
        every { libraryRepository.observeRecentSearches("u1") } returns MutableStateFlow(emptyList())
        every { libraryRepository.observeLikedTracks("u1") } returns MutableStateFlow(emptyList())
        every { libraryRepository.observeHistory("u1") } returns MutableStateFlow(listOf(laufeyHistoryTrack))
        every { libraryRepository.observeTrackAffinities("u1") } returns MutableStateFlow(
            listOf(
                TrackAffinity(
                    track = laufeyHistoryTrack,
                    positivePlayCount = 6,
                    earlySkipCount = 0,
                    totalListenMs = 900_000L,
                    lastPlayedAt = 1_000L,
                ),
            ),
        )
        coEvery { musicRepository.getTrendingTracks(any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepository.getTracksByMood(any(), any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepository.getRelatedTrackBundle(any(), any(), any()) } returns
            Result.success(com.mood.app.domain.repository.RelatedTrackBundle(emptyList()))
        coEvery { musicRepository.getRelatedTracks(any(), any()) } returns Result.success(emptyList())

        // Case 1: Typo query "mognolia" -> Laufey promoted via affinity AND didYouMean = "magnolia"
        coEvery { musicRepository.searchTracks("mognolia", null, 0, 20) } returns Result.success(
            listOf(obscureMagnolia, laufeyMagnolia),
        )
        coEvery { musicRepository.searchArtists("mognolia", 0, 3) } returns Result.success(
            listOf(ArtistSummary(id = "UC_OTHER", name = "Playboi Carti", subtitle = "10M")),
        )
        coEvery { musicRepository.getSearchSuggestions("mognolia") } returns listOf(
            "magnolia",
            "magnolia laufey",
        )

        // Case 2: Artist query "Tulus" -> Top Artist Card shown
        val tulusSummary = ArtistSummary(
            id = "https://www.youtube.com/channel/UC_TULUS",
            name = "Tulus",
            subtitle = "47.0M subscribers",
            artworkUrl = "https://yt3.googleusercontent.com/tulus=w1080-h1080-l90-rj",
        )
        coEvery { musicRepository.searchTracks("Tulus", null, 0, 20) } returns Result.success(
            listOf(tulusHit),
        )
        coEvery { musicRepository.searchArtists("Tulus", 0, 3) } returns Result.success(listOf(tulusSummary))
        coEvery { musicRepository.getSearchSuggestions("Tulus") } returns listOf("tulus")

        val vm = SearchViewModel(
            searchTracksUseCase = SearchTracksUseCase(musicRepository),
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            downloadRepository = downloadRepository,
            playerRepository = playerRepository,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository),
            downloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository),
            searchNavigationCoordinator = SearchNavigationCoordinator(),
            localAudioRepository = localAudioRepository,
            searchTracksByLyricsUseCase = null,
        )

        vm.onQueryChange("mognolia")
        advanceTimeBy(500L)
        advanceUntilIdle()

        assertEquals("mag-2", vm.uiState.value.results.first().id)
        assertEquals("magnolia", vm.uiState.value.didYouMeanSuggestion)
        assertNull(vm.uiState.value.topArtistResult)

        vm.onQueryChange("Tulus")
        advanceTimeBy(500L)
        advanceUntilIdle()

        assertEquals("Tulus", vm.uiState.value.topArtistResult?.name)
        assertNull(vm.uiState.value.didYouMeanSuggestion)
    }

    @Test
    fun insightsViewModel_resolvesTopArtistAvatars() = runTest {
        val authRepository = mockk<AuthRepository>(relaxed = true)
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val playerRepository = mockk<PlayerRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>(relaxed = true)

        val user = UserProfile(uid = "u1", email = "u1@mood.app", displayName = "Anang")
        val tulusTrack = sampleTrack("t1", "Monokrom", "Tulus")
        every { authRepository.currentUser } returns MutableStateFlow(user)
        every { libraryRepository.observeAllTrackAffinities("u1") } returns MutableStateFlow(
            listOf(
                TrackAffinity(
                    track = tulusTrack,
                    positivePlayCount = 4,
                    earlySkipCount = 0,
                    totalListenMs = 600_000L,
                    lastPlayedAt = 2_000L,
                ),
            ),
        )
        coEvery { musicRepository.getArtistAvatarUrl("Tulus", null) } returns
            Result.success("https://cdn-images.dzcdn.net/images/artist/tulus/1000x1000.jpg")

        val vm = InsightsViewModel(
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            playerRepository = playerRepository,
            insightsCalculator = ListeningInsightsCalculator(),
            searchNavigationCoordinator = SearchNavigationCoordinator(),
            computeDispatcher = UnconfinedTestDispatcher(testScheduler),
            musicRepository = musicRepository,
        )
        advanceUntilIdle()

        assertEquals(
            "https://cdn-images.dzcdn.net/images/artist/tulus/1000x1000.jpg",
            vm.uiState.value.artistAvatarUrls["Tulus"],
        )
    }
}
