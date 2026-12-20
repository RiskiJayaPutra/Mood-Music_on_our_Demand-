package com.mood.app.domain.recommendation

import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.policy.TrackVisibilityPolicy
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
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlin.random.Random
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Phase2AlgorithmUpgradeTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(
        id: String,
        title: String,
        artist: String,
        viewCount: Long = 0L,
        tier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 230,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w226-h226",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        channelTrustTier = tier,
        viewCount = viewCount,
    )

    @Test
    fun languageCompatibility_upgradesUnknownStrongCoOccurrenceNeighborWithoutBypassingSouthAsianBlock() {
        val indoProfile = UserLanguageProfile(
            languageWeights = mapOf(LanguageCluster.INDONESIAN to 1.0),
            totalSamples = 10,
        )

        val unknownNeighbor = TrackContextExtractor.evaluateLanguageCompatibility(
            seedLanguage = LanguageCluster.INDONESIAN,
            candidateLanguage = LanguageCluster.UNKNOWN,
            userProfile = indoProfile,
            candidateViewCount = 0L,
            sameVibeOrArtist = false,
            isStrongCoOccurrenceNeighbor = true,
        )
        assertEquals(LanguageGateDecision.ALLOW_LEARNED_CROSSOVER, unknownNeighbor)

        val southAsianBlocked = TrackContextExtractor.evaluateLanguageCompatibility(
            seedLanguage = LanguageCluster.INDONESIAN,
            candidateLanguage = LanguageCluster.SOUTH_ASIAN,
            userProfile = indoProfile,
            candidateViewCount = 50_000_000L,
            sameVibeOrArtist = true,
            isStrongCoOccurrenceNeighbor = true,
        )
        assertEquals(LanguageGateDecision.HARD_BLOCK, southAsianBlocked)
    }

    @Test
    fun recommender_prefersZeroViewOfficialRadioMixOverZeroViewCatalogCandidate() {
        val recommender = SpotifyStyleTrackRecommender()
        val seed = track("seed", "Hati-Hati di Jalan", "Tulus", viewCount = 80_000_000L)
        val radioCandidate = track("radio-1", "Evaluasi", "Hindia", viewCount = 0L)
        val catalogCandidate = track("cat-1", "Random Track", "Unknown Artist", viewCount = 0L)

        val ranked = recommender.rankNextTracks(
            context = RecommendationContext(
                seedTrack = seed,
                likedTracks = listOf(seed),
                limit = 2,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(catalogCandidate, radioCandidate),
            candidateProvenance = mapOf(
                radioCandidate.id to CandidateProvenance.RADIO_MIX,
                catalogCandidate.id to CandidateProvenance.CATALOG,
            ),
            candidateSourceRank = mapOf(
                radioCandidate.id to 0,
                catalogCandidate.id to 0,
            ),
        )

        assertEquals(radioCandidate.id, ranked.first().id)
    }

    @Test
    fun smartShuffle_vibeContinuityPrefersMatchingVibeWhenPrioritiesAreClose() {
        val sadAnchor = track("anchor", "Luka Galau Sedih", "Idgitaf")
        val sadNext = track("sad-1", "Rindu Patah Hati", "Mahalini")
        val danceNext = track("dance-1", "Party Club Workout", "DJ Party")

        val fixedRandom = object : Random() {
            override fun nextBits(bitCount: Int): Int = 0
            override fun nextDouble(from: Double, until: Double): Double = 1.0
        }

        val ordered = SmartShuffleEngine.buildBalancedOrder(
            upcoming = listOf(danceNext, sadNext),
            anchorArtist = sadAnchor.artistName,
            random = fixedRandom,
            anchorTrack = sadAnchor,
        )

        assertEquals(sadNext.id, ordered.first().id)
    }

    @Test
    fun explicitSearchRanking_usesPopularityTieBreakerBetweenEqualOfficialMatches() {
        val obscureOfficial = track("obscure", "Monokrom", "Artist Indie", viewCount = 3_000L)
        val popularOfficial = track("popular", "Monokrom", "Tulus", viewCount = 65_000_000L)

        val ranked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "Monokrom",
            tracks = listOf(obscureOfficial, popularOfficial),
        )

        assertEquals(popularOfficial.id, ranked.first().id)
    }

    @Test
    fun lyricSnippetMatcher_expandsIndonesianColloquialContractionsForRemoteRecall() {
        val expanded = LyricSnippetMatcher.expandIndonesianLyricSearchQuery(
            "aku gak tau yg ada dijalan ini dgn kamu",
        )
        assertEquals("aku tidak tau yang ada di jalan ini dengan kamu", expanded)
    }

    @Test
    fun searchViewModel_setsDidYouMeanSuggestionWhenQueryHasZeroFullIntentMatches() = runTest {
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(null)
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        every { playerRepo.playbackState } returns MutableStateFlow(PlaybackState())

        val unrelated = track("u1", "Some Other Song", "Other Artist")
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getTrendingTracks(any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepo.searchTracks("hatti hati dijlaan", null, 0, any()) } returns Result.success(listOf(unrelated))
        coEvery { musicRepo.getSearchSuggestions("hatti hati dijlaan") } returns listOf("hati hati di jalan tulus")

        val vm = SearchViewModel(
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

        vm.onQueryChange("hatti hati dijlaan")
        vm.submitQuery()
        advanceUntilIdle()

        assertEquals("hati hati di jalan tulus", vm.uiState.value.didYouMeanSuggestion)
    }

    @Test
    fun homeViewModel_usesRelatedTrackBundleProvenanceAndBackfillsSparseRecommendations() = runTest {
        val seed = track("seed-1", "Hati-Hati di Jalan", "Tulus", viewCount = 80_000_000L)
        val radioRec = track("radio-1", "Sial", "Mahalini", viewCount = 40_000_000L)
        val trendingTracks = (1..8).map { i ->
            track("trend-$i", "Trending Pop $i", "Official Artist $i", viewCount = 10_000_000L)
        }

        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(
            UserProfile(uid = "u1", email = "user@mood.app", displayName = "Anang"),
        )
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTrackIds("u1") } returns flowOf(emptySet())
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(listOf(seed))
        every { libraryRepo.observeHistory("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeTrackAffinities("u1") } returns flowOf(
            listOf(
                TrackAffinity(
                    track = seed,
                    positivePlayCount = 10,
                    earlySkipCount = 0,
                    totalListenMs = 500_000L,
                    lastPlayedAt = 1_000L,
                ),
            ),
        )
        every { libraryRepo.observePlaylists("u1") } returns flowOf(emptyList())

        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadStates("u1") } returns flowOf(emptyMap())
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        every { playerRepo.playbackState } returns MutableStateFlow(PlaybackState())

        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getTracksByMood(any(), any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepo.getCuratedPlaylists(any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepo.getRelatedTrackBundle(seed, any(), any()) } returns Result.success(
            RelatedTrackBundle(
                tracks = listOf(radioRec),
                provenance = mapOf(radioRec.id to CandidateProvenance.RADIO_MIX),
                sourceRank = mapOf(radioRec.id to 0),
            ),
        )
        coEvery { musicRepo.getTrendingTracks(0, any()) } returns Result.success(trendingTracks)

        val recommender = SpotifyStyleTrackRecommender()
        val vm = HomeViewModel(
            getTracksByMoodUseCase = GetTracksByMoodUseCase(musicRepo),
            musicRepository = musicRepo,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepo, libraryRepo),
            downloadTrackUseCase = DownloadTrackUseCase(authRepo, downloadRepo),
            recommender = recommender,
        )
        advanceUntilIdle()

        val recommended = vm.uiState.value.recommendedTracks
        assertTrue(recommended.size >= 6)
        assertEquals(radioRec.id, recommended.first().id)
        coVerify(atLeast = 1) { musicRepo.getRelatedTrackBundle(seed, any(), any()) }
        coVerify(atLeast = 1) { musicRepo.getTrendingTracks(0, any()) }
    }
}
