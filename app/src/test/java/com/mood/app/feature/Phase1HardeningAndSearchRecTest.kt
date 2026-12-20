package com.mood.app.feature

import com.mood.app.MoodApplication
import com.mood.app.domain.diagnostics.DiagnosticEntry
import com.mood.app.domain.diagnostics.DiagnosticReportFormatter
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.search.SearchViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Phase1HardeningAndSearchRecTest {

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
        tier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 220,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w226-h226",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        channelTrustTier = tier,
    )

    @Test
    fun searchViewModel_backfillsTrendingAndMoodWhenRawRelatedYieldsOnlyTwoOfficialTracks() = runTest {
        val seed = track("seed-1", "Hati-Hati di Jalan", "Tulus")
        // 16 raw related tracks where 14 are NON_OFFICIAL and only 2 are OFFICIAL_ART_TRACK
        // (exact real-world bug that caused Search recommendations to show only 2 songs!)
        val relatedRaw = buildList {
            add(track("rel-off-1", "Monokrom", "Tulus", ChannelTrustTier.OFFICIAL_ART_TRACK))
            add(track("rel-off-2", "Takut", "Idgitaf", ChannelTrustTier.OFFICIAL_ART_TRACK))
            for (i in 1..14) {
                add(track("rel-fan-$i", "Cover Song $i", "Random Fan Channel $i", ChannelTrustTier.NON_OFFICIAL))
            }
        }
        val trendingOfficial = (1..10).map { i ->
            track("trend-$i", "Popular Song $i", "Official Artist $i", ChannelTrustTier.OFFICIAL_ART_TRACK)
        }

        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(
            UserProfile(uid = "u1", email = "user@mood.app", displayName = "Anang"),
        )
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTrackIds("u1") } returns flowOf(emptySet())
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeHistory("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeTrackAffinities("u1") } returns flowOf(
            listOf(
                TrackAffinity(
                    track = seed,
                    positivePlayCount = 12,
                    earlySkipCount = 0,
                    totalListenMs = 600_000L,
                    lastPlayedAt = 1_000L,
                ),
            ),
        )
        every { libraryRepo.observePlaylists("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeRecentSearches("u1") } returns flowOf(emptyList())

        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadStates("u1") } returns flowOf(emptyMap())
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        every { playerRepo.playbackState } returns MutableStateFlow(PlaybackState())

        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getRelatedTracks(seed, any()) } returns Result.success(relatedRaw)
        coEvery { musicRepo.getTrendingTracks(0, any()) } returns Result.success(trendingOfficial)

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

        val recommended = vm.uiState.value.recommendedTracks
        assertEquals(12, recommended.size)
        assertTrue(recommended.all { it.isOfficialMusic })
        coVerify(exactly = 1) { musicRepo.getTrendingTracks(0, any()) }
    }

    @Test
    fun searchViewModel_backfillsMoodTracksWhenBothRelatedAndTrendingAreSparse() = runTest {
        val seed = track("seed-1", "Takut", "Idgitaf")
        val relatedOfficial = listOf(track("rel-1", "Sial", "Mahalini"))
        val trendingSparse = listOf(track("trend-1", "Komang", "Raim Laode"))
        val moodChillOfficial = (1..8).map { i ->
            track("chill-$i", "Chill Track $i", "Chill Artist $i")
        }

        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(
            UserProfile(uid = "u1", email = "user@mood.app", displayName = "Anang"),
        )
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTrackIds("u1") } returns flowOf(emptySet())
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(listOf(seed))
        every { libraryRepo.observeHistory("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeTrackAffinities("u1") } returns flowOf(emptyList())
        every { libraryRepo.observePlaylists("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeRecentSearches("u1") } returns flowOf(emptyList())

        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadStates("u1") } returns flowOf(emptyMap())
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        every { playerRepo.playbackState } returns MutableStateFlow(PlaybackState())

        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getRelatedTracks(seed, any()) } returns Result.success(relatedOfficial)
        coEvery { musicRepo.getTrendingTracks(0, any()) } returns Result.success(trendingSparse)
        coEvery { musicRepo.getTracksByMood(MoodCategory.CHILL, 0, any()) } returns Result.success(moodChillOfficial)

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

        assertEquals(10, vm.uiState.value.recommendedTracks.size)
        coVerify(exactly = 1) { musicRepo.getTracksByMood(MoodCategory.CHILL, 0, any()) }
    }

    @Test
    fun diagnosticReportFormatter_includesStorageMetricsAndRedactedLastCrashLog() {
        val report = DiagnosticReportFormatter.formatReport(
            appVersionName = "4.2.1",
            appVersionCode = 15,
            buildType = "release",
            deviceSummary = "Xiaomi POCO (Android 15, API 35)",
            settings = UserSettings(streamCacheMaxMb = 1024),
            entries = listOf(
                DiagnosticEntry(
                    timestampMs = 1_700_000_000_000L,
                    severity = DiagnosticSeverity.WARN,
                    tag = "StreamResolver",
                    message = "video=2MyjWg7P00A itag=249 retryable_open_error code=HTTP_403",
                ),
            ),
            streamCacheUsedBytes = 64L * 1024L * 1024L,
            offlineDownloadsUsedBytes = 128L * 1024L * 1024L,
            lastCrashLog = "timestamp=123\nuser=secret@example.com token=abc123\njava.lang.IllegalStateException: Boom",
        )

        assertTrue(report.contains("streamCacheMaxMb=1024"))
        assertTrue(report.contains("Storage: streamCache=64.0MB/1024MB, offline=128.0MB"))
        assertTrue(report.contains("Last Uncaught Crash:"))
        assertTrue(report.contains("IllegalStateException: Boom"))
        assertFalse(report.contains("secret@example.com"))
        assertFalse(report.contains("token=abc123"))
    }

    @Test
    fun moodApplicationCrashLogHelpers_writeReadAndClearRoundTrip() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "mood-crash-test-${System.nanoTime()}")
        try {
            assertNull(MoodApplication.readLastCrashLog(tempDir))
            MoodApplication.writeLastCrashLog(
                filesDir = tempDir,
                threadName = "main",
                throwable = IllegalStateException("Test crash"),
                timestampMs = 999L,
            )
            val read = MoodApplication.readLastCrashLog(tempDir)
            assertNotNull(read)
            assertTrue(read!!.contains("timestamp=999"))
            assertTrue(read.contains("IllegalStateException: Test crash"))

            MoodApplication.clearLastCrashLog(tempDir)
            assertNull(MoodApplication.readLastCrashLog(tempDir))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
