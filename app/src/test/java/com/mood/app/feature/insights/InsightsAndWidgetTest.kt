package com.mood.app.feature.insights

import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.recommendation.ListeningInsightsCalculator
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.search.SearchNavigationCoordinator
import com.mood.app.feature.widget.MoodWidgetUpdater
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InsightsAndWidgetTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun listeningInsightsCalculator_computesTotalsSharesAndLocalTimeDistribution() {
        val jakarta = ZoneId.of("Asia/Jakarta")
        val eveningMs = ZonedDateTime.of(2026, 12, 3, 20, 0, 0, 0, jakarta).toInstant().toEpochMilli()
        val morningMs = ZonedDateTime.of(2026, 12, 3, 9, 0, 0, 0, jakarta).toInstant().toEpochMilli()

        val calculator = ListeningInsightsCalculator(zoneId = jakarta)
        val affinities = listOf(
            TrackAffinity(
                track = sampleTrack("t1", artist = "Tulus - Topic"),
                positivePlayCount = 6,
                earlySkipCount = 0,
                totalListenMs = 1_200_000L, // 20 min
                lastPlayedAt = eveningMs,
            ),
            TrackAffinity(
                track = sampleTrack("t2", artist = "Tulus"),
                positivePlayCount = 4,
                earlySkipCount = 0,
                totalListenMs = 600_000L, // 10 min
                lastPlayedAt = eveningMs,
            ),
            TrackAffinity(
                track = sampleTrack("t3", artist = "Hindia"),
                positivePlayCount = 2,
                earlySkipCount = 0,
                totalListenMs = 600_000L, // 10 min
                lastPlayedAt = morningMs,
            ),
        )

        val result = calculator.compute(affinities)

        assertEquals(40L, result.totalListeningMinutes)
        assertEquals(3, result.totalTracksPlayed)
        assertEquals(12, result.totalPositivePlays)
        assertEquals(TimeOfDayBucket.EVENING, result.peakBucket)

        // Merged "- Topic" and base artist name cleanly; Tulus holds 30m / 40m = 75%
        assertEquals(2, result.topArtists.size)
        assertEquals("Tulus", result.topArtists[0].artistName)
        assertEquals(0.75f, result.topArtists[0].shareFraction, 1e-3f)
        assertEquals("Hindia", result.topArtists[1].artistName)
        assertEquals(0.25f, result.topArtists[1].shareFraction, 1e-3f)

        val eveningShare = result.timeDistribution.first { it.bucket == TimeOfDayBucket.EVENING }
        assertEquals(0.75f, eveningShare.shareFraction, 1e-3f)
    }

    @Test
    fun insightsViewModel_usesUnboundedAffinitiesAndPlaysTopTrackQueue() = runTest {
        val authRepository = mockk<AuthRepository>()
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val playerRepository = mockk<PlayerRepository>(relaxed = true)
        val searchCoordinator = SearchNavigationCoordinator()

        val user = UserProfile(uid = "uid-1", email = "u@mood.app", displayName = "Riski")
        val top1 = sampleTrack("t1", artist = "NIKI")
        val top2 = sampleTrack("t2", artist = "Rich Brian")
        every { authRepository.currentUser } returns MutableStateFlow(user)
        every { libraryRepository.observeAllTrackAffinities("uid-1") } returns flowOf(
            listOf(
                TrackAffinity(top1, positivePlayCount = 8, earlySkipCount = 0, totalListenMs = 900_000L, lastPlayedAt = 5_000L),
                TrackAffinity(top2, positivePlayCount = 3, earlySkipCount = 0, totalListenMs = 300_000L, lastPlayedAt = 4_000L),
            ),
        )

        val viewModel = InsightsViewModel(
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            playerRepository = playerRepository,
            insightsCalculator = ListeningInsightsCalculator(ZoneId.of("UTC")),
            searchNavigationCoordinator = searchCoordinator,
            computeDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        advanceUntilIdle()

        assertEquals("Riski", viewModel.uiState.value.userDisplayName)
        assertEquals(20L, viewModel.uiState.value.insights.totalListeningMinutes)
        assertEquals(listOf(top1, top2), viewModel.uiState.value.insights.topTracks.map { it.track })

        viewModel.playTopTrack(top2)
        advanceUntilIdle()
        coVerify(exactly = 1) { playerRepository.playQueue(listOf(top1, top2), 1) }

        viewModel.openArtistSearch("NIKI")
        assertEquals("NIKI", searchCoordinator.consumePendingQuery())
    }

    @Test
    fun moodWidgetUpdater_deduplicatesCollectorsAndConflatesPositionTicks() = runTest {
        val playbackFlow = MutableStateFlow(PlaybackState())
        val playerRepository = mockk<PlayerRepository>()
        every { playerRepository.playbackState } returns playbackFlow

        val updateCount = AtomicInteger(0)
        val widgetScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        val updater = MoodWidgetUpdater(
            playerRepository = playerRepository,
            applicationScope = widgetScope,
            updateWidgets = { updateCount.incrementAndGet() },
        )

        try {
            // Multiple ensureObserving calls do not register duplicate collectors
            updater.ensureObserving()
            updater.ensureObserving()
            assertEquals(1, updateCount.get())

            // Pure position progress changes must not force widget RemoteViews updates
            val track = sampleTrack("t-w1", artist = "Artist")
            playbackFlow.value = PlaybackState(currentTrack = track, isPlaying = true, positionMs = 0L)
            assertEquals(2, updateCount.get())

            playbackFlow.value = PlaybackState(currentTrack = track, isPlaying = true, positionMs = 15_000L)
            playbackFlow.value = PlaybackState(currentTrack = track, isPlaying = true, positionMs = 30_000L)
            assertEquals(2, updateCount.get())

            // Pause triggers widget redraw cleanly
            playbackFlow.value = PlaybackState(currentTrack = track, isPlaying = false, positionMs = 30_000L)
            assertEquals(3, updateCount.get())
        } finally {
            widgetScope.cancel()
        }
    }

    private fun sampleTrack(id: String, artist: String) = Track(
        id = id,
        title = "Song $id",
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 180,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://stream.example.com/$id.mp3",
        downloadUrl = null,
        isDownloadAllowed = true,
    )
}
