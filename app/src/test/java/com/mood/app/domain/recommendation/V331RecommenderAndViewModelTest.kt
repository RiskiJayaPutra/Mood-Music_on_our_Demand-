package com.mood.app.domain.recommendation

import androidx.lifecycle.SavedStateHandle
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
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.StartTrackRadioUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.library.PlaylistDetailViewModel
import com.mood.app.feature.search.SearchNavigationCoordinator
import com.mood.app.feature.search.SearchViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class V331RecommenderAndViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun track(
        id: String,
        title: String,
        artist: String,
        durationSec: Int = 200,
        streamUrl: String = "https://music.youtube.com/watch?v=$id",
        downloadUrl: String? = streamUrl,
        isDownloadAllowed: Boolean = !id.startsWith("local:"),
    ) = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "",
        albumId = "",
        durationSec = durationSec,
        artworkUrl = "",
        streamUrl = streamUrl,
        downloadUrl = downloadUrl,
        isDownloadAllowed = isDownloadAllowed,
    )

    @Test
    fun `VM-03 non-Latin titles and artists survive MoodMixerEngine and SpotifyStyleTrackRecommender`() {
        val nonLatinTracks = listOf(
            track("jp1", "夜に駆ける", "ヨアソビ"),
            track("kr1", "밤양갱", "비비"),
            track("cn1", "稻香", "周杰伦"),
            track("ar1", "تملي معاك", "عمرو دياب"),
        )

        val mixed = MoodMixerEngine.blendTracks(
            primaryCandidates = nonLatinTracks.take(2),
            secondaryCandidates = nonLatinTracks.drop(2),
            spec = MoodMixSpec(MoodCategory.CHILL, MoodCategory.HAPPY, energyLevel = 0.5f),
            limit = 10,
        )
        assertEquals(4, mixed.size)

        val recommender = SpotifyStyleTrackRecommender()
        val seed = track("seed", "群青", "ヨアソビ")
        // Multilingual user history establishes learned affinity across JP/KR/CN/AR so v4.2's
        // adaptive language gate evaluates non-Latin normalization without cross-language blocking.
        val multilingualHistory = listOf(
            track("h_jp", "アイドル", "ヨアソビ"),
            track("h_kr", "슈퍼 샤이", "뉴진스"),
            track("h_cn", "晴天", "周杰伦"),
            track("h_ar", "نور العين", "عمرو دياب"),
        )
        val recommended = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                historyTracks = multilingualHistory,
                limit = 10,
            ),
            candidates = nonLatinTracks,
        )
        assertEquals(4, recommended.size)
    }

    @Test
    fun `VM-06 Energy slider smoothly re-ranks calm vs high-energy tracks even for same mood`() {
        val calmTrack = track("calm1", "Rainy Acoustic Piano Ballad", "Soft Keys", durationSec = 340)
        val hypeTrack = track("hype1", "Electric Club Remix Beat", "Pulse DJ", durationSec = 175)

        val lowEnergy = MoodMixerEngine.blendTracks(
            primaryCandidates = listOf(hypeTrack, calmTrack),
            secondaryCandidates = emptyList(),
            spec = MoodMixSpec(MoodCategory.FOCUS, MoodCategory.FOCUS, energyLevel = 0.05f),
        )
        val highEnergy = MoodMixerEngine.blendTracks(
            primaryCandidates = listOf(calmTrack, hypeTrack),
            secondaryCandidates = emptyList(),
            spec = MoodMixSpec(MoodCategory.FOCUS, MoodCategory.FOCUS, energyLevel = 0.95f),
        )

        assertEquals(calmTrack.id, lowEnergy.first().id)
        assertEquals(hypeTrack.id, highEnergy.first().id)
    }

    @Test
    fun `VM-07 Insights preserves per-bucket durations, filters skip-only rows, and formats under-1-minute`() {
        val jakarta = ZoneId.of("Asia/Jakarta")
        val lateNightTs = ZonedDateTime.of(2026, 12, 4, 2, 0, 0, 0, jakarta).toInstant().toEpochMilli()
        val morningTrack = track("t1", "Morning Coffee", "Tulus")
        val skippedOnlyTrack = track("t2", "Skipped Song", "Unknown")

        var activeZone = jakarta
        val calculator = ListeningInsightsCalculator(zoneIdProvider = { activeZone })

        val insights = calculator.compute(
            listOf(
                TrackAffinity(
                    track = morningTrack,
                    positivePlayCount = 3,
                    earlySkipCount = 1,
                    totalListenMs = 1_800_000L, // 30 min
                    lastPlayedAt = lateNightTs, // late-night skip timestamp must NOT move morning minutes
                    morningListenMs = 1_800_000L,
                    lateNightListenMs = 0L,
                ),
                TrackAffinity(
                    track = skippedOnlyTrack,
                    positivePlayCount = 0,
                    earlySkipCount = 2,
                    totalListenMs = 15_000L,
                    lastPlayedAt = lateNightTs,
                ),
            ),
        )

        assertEquals(1, insights.totalTracksPlayed)
        assertEquals(TimeOfDayBucket.MORNING, insights.peakBucket)

        val shortInsights = calculator.compute(
            listOf(
                TrackAffinity(
                    track = morningTrack,
                    positivePlayCount = 1,
                    earlySkipCount = 0,
                    totalListenMs = 35_000L,
                    lastPlayedAt = lateNightTs,
                ),
            ),
        )
        assertEquals("< 1", shortInsights.formattedMinutesValue())
        assertEquals("< 1 menit", shortInsights.formattedMinutesText())

        // Dynamic ZoneId change updates fallback bucket without recreating calculator.
        activeZone = ZoneId.of("America/New_York") // 02:00 Jakarta (UTC+7) = 14:00 New York (AFTERNOON)
        val nyInsights = calculator.compute(
            listOf(
                TrackAffinity(
                    track = morningTrack,
                    positivePlayCount = 1,
                    earlySkipCount = 0,
                    totalListenMs = 120_000L,
                    lastPlayedAt = lateNightTs,
                ),
            ),
        )
        assertEquals(TimeOfDayBucket.AFTERNOON, nyInsights.peakBucket)
    }

    @Test
    fun `VM-11 recommendForHomeDiscovery scores across all seeds without penalizing frequentTracks artists`() {
        val recommender = SpotifyStyleTrackRecommender()
        val seed1 = track("s1", "Jazz Night", "Miles", durationSec = 200)
        val seed2 = track("s2", "Synthwave Neon Highway", "Kavinsky", durationSec = 240)
        val frequentTrack = track("f1", "Old Hit", "The Midnight", durationSec = 230)

        val matchesSeed2AndFrequentArtist = track("c1", "Neon Highway Drive", "The Midnight", durationSec = 235)
        val unrelated = track("c2", "Generic Track", "Other Artist", durationSec = 100)

        val ranked = recommender.recommendForHomeDiscovery(
            seeds = listOf(seed1, seed2),
            candidates = listOf(unrelated, matchesSeed2AndFrequentArtist),
            affinities = listOf(
                TrackAffinity(frequentTrack, positivePlayCount = 5, earlySkipCount = 0, totalListenMs = 900_000L, lastPlayedAt = 10_000L),
            ),
            likedTracks = listOf(frequentTrack),
            historyTracks = emptyList(),
            frequentTracks = listOf(frequentTrack),
            limit = 5,
        )

        assertEquals(matchesSeed2AndFrequentArtist.id, ranked.first().id)
    }

    @Test
    fun `VM-12 StartTrackRadioUseCase rethrows CancellationException, uses local fallback, and fails honestly when empty`() = runTest {
        val musicRepo = mockk<MusicRepository>()
        val authRepo = mockk<AuthRepository>()
        val libraryRepo = mockk<LibraryRepository>()
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        every { authRepo.currentUser } returns MutableStateFlow(UserProfile("u1", "a@b.c", "A"))

        val useCase = StartTrackRadioUseCase(musicRepo, authRepo, libraryRepo, playerRepo)

        // 1. Rethrows CancellationException instead of swallowing.
        val localSeed = track("local:1", "Acoustic Demo", "Me", streamUrl = "content://audio/1")
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeHistory("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeAllTrackAffinities("u1") } returns flowOf(emptyList())
        coEvery { musicRepo.searchTracks(any(), any(), any(), any()) } throws CancellationException("cancelled")

        var cancelledThrown = false
        try {
            useCase(localSeed)
        } catch (_: CancellationException) {
            cancelledThrown = true
        }
        assertTrue(cancelledThrown)

        // 2. Local device seed offline falls back to user's library tracks.
        val fallbackTrack = track("yt_fallback", "Rainy Day", "Indie Band")
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(listOf(fallbackTrack))
        coEvery { musicRepo.searchTracks(any(), any(), any(), any()) } returns Result.failure(IOException("offline"))
        val fallbackResult = useCase(localSeed)
        assertTrue(fallbackResult.isSuccess)
        assertEquals(2, fallbackResult.getOrNull())

        // 3. Honest failure when no radio candidates exist beyond seed.
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(emptyList())
        val onlineSeed = track("yt_lonely", "Lonely Seed", "Solo")
        coEvery { musicRepo.getRelatedTracks(onlineSeed, any()) } returns Result.success(emptyList())
        coEvery { musicRepo.searchTracks(any(), any(), any(), any()) } returns Result.success(emptyList())
        val emptyResult = useCase(onlineSeed)
        assertTrue(emptyResult.isFailure)
    }

    @Test
    fun `VM-04 PlaylistDetailViewModel guards double delete and auto-exits on external deletion`() = runTest {
        val userFlow = MutableStateFlow<UserProfile?>(UserProfile("u1", "u@m.app", "User"))
        val playlistFlow = MutableStateFlow<Playlist?>(
            Playlist(
                id = "pl1",
                name = "Roadtrip",
                description = "",
                artworkUrl = null,
                source = PlaylistSource.USER_LIBRARY,
                tracks = listOf(track("t1", "Drive", "Artist")),
                trackCount = 1,
            ),
        )

        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns userFlow
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTrackIds("u1") } returns flowOf(emptySet())
        every { libraryRepo.observePlaylists("u1") } returns flowOf(emptyList())
        every { libraryRepo.observePlaylistDetail("u1", "pl1") } returns playlistFlow
        val downloadRepo = mockk<DownloadRepository>()
        every { downloadRepo.observeDownloadStates("u1") } returns flowOf(emptyMap())

        val deleteGate = CompletableDeferred<Result<Unit>>()
        coEvery { libraryRepo.deletePlaylist("u1", "pl1") } coAnswers { deleteGate.await() }

        val vm = PlaylistDetailViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf("playlistId" to "pl1", "source" to PlaylistSource.USER_LIBRARY.name),
            ),
            musicRepository = mockk(relaxed = true),
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            authRepository = authRepo,
            playerRepository = mockk(relaxed = true),
            toggleLikeTrackUseCase = mockk(relaxed = true),
            downloadTrackUseCase = mockk(relaxed = true),
        )
        advanceUntilIdle()
        assertFalse(vm.uiState.value.playlistDeleted)

        // External deletion (Room emits null after playlist was already loaded) triggers playlistDeleted=true.
        playlistFlow.value = null
        advanceUntilIdle()
        assertTrue(vm.uiState.value.playlistDeleted)

        // Double deletePlaylist() calls only invoke repository once while in-flight.
        vm.deletePlaylist()
        vm.deletePlaylist()
        advanceUntilIdle()
        coVerify(exactly = 1) { libraryRepo.deletePlaylist("u1", "pl1") }
        deleteGate.complete(Result.success(Unit))
        advanceUntilIdle()
    }

    @Test
    fun `VM-05 SearchViewModel preserves LOCAL results when query is cleared and handles atomic requests`() = runTest {
        val localTrack = track("local:9", "Voice Memo", "Phone", streamUrl = "content://audio/9")
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(null)
        val localAudioRepo = mockk<LocalAudioRepository>()
        every { localAudioRepo.hasReadAudioPermission() } returns true
        coEvery { localAudioRepo.searchLocalTracks("") } returns listOf(localTrack)
        coEvery { localAudioRepo.searchLocalTracks("voice") } returns listOf(localTrack)

        val coordinator = SearchNavigationCoordinator()
        val vm = SearchViewModel(
            searchTracksUseCase = SearchTracksUseCase(mockk(relaxed = true)),
            musicRepository = null,
            authRepository = authRepo,
            libraryRepository = mockk(relaxed = true),
            downloadRepository = mockk(relaxed = true),
            playerRepository = mockk(relaxed = true),
            toggleLikeTrackUseCase = mockk(relaxed = true),
            downloadTrackUseCase = mockk(relaxed = true),
            searchNavigationCoordinator = coordinator,
            localAudioRepository = localAudioRepo,
        )

        vm.onFilterSelected(SearchFilterType.LOCAL)
        advanceUntilIdle()
        assertEquals(listOf(localTrack), vm.uiState.value.localResults)

        vm.onQueryChange("voice")
        advanceUntilIdle()
        vm.onQueryChange("")
        advanceUntilIdle()
        assertEquals(listOf(localTrack), vm.uiState.value.localResults)
    }

    @Test
    fun `VM-13 DownloadTrackBatchUseCase separates local skipped tracks and formats partial summary`() = runTest {
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(UserProfile("u1", "u@m.app", "User"))
        val downloadRepo = mockk<DownloadRepository>()
        val cloudTrack = track("yt_1", "Cloud Song", "Artist")
        val localTrack = track("local:5", "Phone Song", "Local", streamUrl = "content://audio/5", downloadUrl = null, isDownloadAllowed = false)
        coEvery { downloadRepo.enqueueDownload("u1", cloudTrack) } returns Result.success(Unit)

        val useCase = DownloadTrackBatchUseCase(
            authRepository = authRepo,
            downloadTrackUseCase = DownloadTrackUseCase(authRepo, downloadRepo),
        )
        val result = useCase(
            tracks = listOf(cloudTrack, localTrack),
            existingDownloadStates = emptyMap(),
        )

        assertEquals(1, result.enqueuedCount)
        assertEquals(1, result.localSkippedCount)
        assertEquals(0, result.ineligibleCount)
        val summary = result.formatSummaryMessage("lagu playlist")
        assertTrue(summary.contains("1 lagu playlist"))
        assertTrue(summary.contains("1 lokal dilewati"))
    }
}
