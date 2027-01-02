package com.mood.app.feature

import android.net.Uri
import com.mood.app.MainSessionViewModel
import com.mood.app.data.remote.cloud.MoodJamClient
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.recommendation.InsightsPeriod
import com.mood.app.domain.recommendation.ListeningInsightsCalculator
import com.mood.app.domain.repository.AppUpdateChecker
import com.mood.app.domain.repository.AppUpdateInstaller
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.extractSharedPlaylistId
import com.mood.app.feature.insights.InsightsViewModel
import com.mood.app.feature.search.SearchNavigationCoordinator
import com.mood.app.feature.widget.MoodWidgetUpdater
import com.mood.app.media.download.DownloadCommandDispatcher
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class V60WrappedAndSkipUpdateTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun listeningInsightsCalculator_filtersByPeriodAndDerivesDominantVibe() {
        val jakarta = ZoneId.of("Asia/Jakarta")
        val nowMs = ZonedDateTime.of(2026, 12, 29, 23, 0, 0, 0, jakarta).toInstant().toEpochMilli()
        val fiveDaysAgoMs = nowMs - 5L * DAY_MS
        val sixtyDaysAgoMs = nowMs - 60L * DAY_MS
        val fourHundredDaysAgoMs = nowMs - 400L * DAY_MS

        val affinities = listOf(
            TrackAffinity(
                track = sampleTrack("recent", artist = "Hindia"),
                positivePlayCount = 4,
                earlySkipCount = 0,
                totalListenMs = 900_000L, // 15 min
                lastPlayedAt = fiveDaysAgoMs,
                lateNightListenMs = 900_000L,
            ),
            TrackAffinity(
                track = sampleTrack("two_months", artist = "Tulus"),
                positivePlayCount = 6,
                earlySkipCount = 0,
                totalListenMs = 1_500_000L, // 25 min
                lastPlayedAt = sixtyDaysAgoMs,
                morningListenMs = 1_500_000L,
            ),
            TrackAffinity(
                track = sampleTrack("last_year", artist = "NIKI"),
                positivePlayCount = 10,
                earlySkipCount = 0,
                totalListenMs = 3_000_000L, // 50 min
                lastPlayedAt = fourHundredDaysAgoMs,
                afternoonListenMs = 3_000_000L,
            ),
        )

        val calculator = ListeningInsightsCalculator(zoneId = jakarta)

        val month = calculator.compute(affinities, InsightsPeriod.THIS_MONTH, nowMs = nowMs)
        assertEquals(InsightsPeriod.THIS_MONTH, month.period)
        assertEquals(1, month.totalTracksPlayed)
        assertEquals(15L, month.totalListeningMinutes)
        assertEquals(listOf("recent"), month.topTracks.map { it.track.id })
        assertTrue(month.dominantVibeLabel.isNotBlank())
        assertEquals("Late Night Vibes", month.dominantVibeLabel)

        val year = calculator.compute(affinities, InsightsPeriod.THIS_YEAR, nowMs = nowMs)
        assertEquals(InsightsPeriod.THIS_YEAR, year.period)
        assertEquals(2, year.totalTracksPlayed)
        assertEquals(40L, year.totalListeningMinutes)
        assertTrue(year.topTracks.any { it.track.id == "two_months" })
        assertTrue(year.topTracks.none { it.track.id == "last_year" })
        assertTrue(year.dominantVibeLabel.isNotBlank())

        val allTime = calculator.compute(affinities, InsightsPeriod.ALL_TIME, nowMs = nowMs)
        assertEquals(InsightsPeriod.ALL_TIME, allTime.period)
        assertEquals(3, allTime.totalTracksPlayed)
        assertEquals(90L, allTime.totalListeningMinutes)
        assertTrue(allTime.dominantVibeLabel.isNotBlank())
    }

    @Test
    fun insightsViewModel_selectPeriodUpdatesStateReactively() = runTest {
        val jakarta = ZoneId.of("Asia/Jakarta")
        val nowMs = ZonedDateTime.of(2026, 12, 29, 20, 0, 0, 0, jakarta).toInstant().toEpochMilli()
        val authRepository = mockk<AuthRepository>()
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val playerRepository = mockk<PlayerRepository>(relaxed = true)

        val user = UserProfile(uid = "uid-wrap", email = "wrap@mood.app", displayName = "Anang")
        every { authRepository.currentUser } returns MutableStateFlow(user)
        every { libraryRepository.observeAllTrackAffinities("uid-wrap") } returns flowOf(
            listOf(
                TrackAffinity(
                    track = sampleTrack("recent", artist = "Sal Priadi"),
                    positivePlayCount = 5,
                    earlySkipCount = 0,
                    totalListenMs = 600_000L,
                    lastPlayedAt = nowMs - 3L * DAY_MS,
                ),
                TrackAffinity(
                    track = sampleTrack("older", artist = "Bernadya"),
                    positivePlayCount = 9,
                    earlySkipCount = 0,
                    totalListenMs = 1_200_000L,
                    lastPlayedAt = nowMs - 70L * DAY_MS,
                ),
            ),
        )

        val viewModel = InsightsViewModel(
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            playerRepository = playerRepository,
            insightsCalculator = ListeningInsightsCalculator(jakarta),
            searchNavigationCoordinator = SearchNavigationCoordinator(),
            computeDispatcher = UnconfinedTestDispatcher(testScheduler),
            nowProvider = { nowMs },
        )
        advanceUntilIdle()

        assertEquals(InsightsPeriod.ALL_TIME, viewModel.uiState.value.selectedPeriod)
        assertEquals(2, viewModel.uiState.value.insights.totalTracksPlayed)

        viewModel.selectPeriod(InsightsPeriod.THIS_MONTH)
        advanceUntilIdle()

        assertEquals(InsightsPeriod.THIS_MONTH, viewModel.uiState.value.selectedPeriod)
        assertEquals(InsightsPeriod.THIS_MONTH, viewModel.uiState.value.insights.period)
        assertEquals(1, viewModel.uiState.value.insights.totalTracksPlayed)
        assertEquals("Sal Priadi", viewModel.uiState.value.insights.topArtists.first().artistName)
        assertTrue(viewModel.uiState.value.insights.dominantVibeLabel.isNotBlank())

        viewModel.selectPeriod(InsightsPeriod.THIS_YEAR)
        advanceUntilIdle()

        assertEquals(InsightsPeriod.THIS_YEAR, viewModel.uiState.value.selectedPeriod)
        assertEquals(2, viewModel.uiState.value.insights.totalTracksPlayed)
    }

    @Test
    fun extractSharedPlaylistId_parsesValidAndRejectsInvalidUris() {
        assertEquals("AbCd123456", extractSharedPlaylistId("mood://playlist/shared/AbCd123456"))
        assertEquals("my_list-99", extractSharedPlaylistId("mood://playlist/shared/my_list-99/"))
        assertEquals("AbCd123456", extractSharedPlaylistId("mood://playlist/shared/AbCd123456?src=copy"))

        val mockedUri = mockk<Uri>()
        every { mockedUri.toString() } returns "mood://playlist/shared/AbCd123456"
        assertEquals("AbCd123456", extractSharedPlaylistId(mockedUri))
        assertNull(extractSharedPlaylistId(null as Uri?))

        assertNull(extractSharedPlaylistId(null as String?))
        assertNull(extractSharedPlaylistId(""))
        assertNull(extractSharedPlaylistId("   "))
        assertNull(extractSharedPlaylistId("mood://playlist/AbCd123456"))
        assertNull(extractSharedPlaylistId("mood://playlist/shared/"))
        assertNull(extractSharedPlaylistId("mood://playlist/shared/abc"))
        assertNull(extractSharedPlaylistId("mood://playlist/shared/bad!id!!"))
        assertNull(extractSharedPlaylistId("mood://playlist/shared/AbCd123456/extra"))
        assertNull(extractSharedPlaylistId("https://mood.app/playlist/shared/AbCd123456"))
        assertNull(extractSharedPlaylistId("mood://track/shared/AbCd123456"))
        assertNull(extractSharedPlaylistId(":::malformed uri:::"))
    }

    @Test
    fun skipOptionalUpdateVersion_persistsForOptionalAndIgnoresMandatory() = runTest {
        val authRepository = mockk<AuthRepository>()
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        val playerRepository = mockk<PlayerRepository>(relaxed = true)
        val musicRepository = mockk<MusicRepository>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val downloadDispatcher = mockk<DownloadCommandDispatcher>(relaxed = true)
        val appUpdateChecker = mockk<AppUpdateChecker>()
        val appUpdateInstaller = mockk<AppUpdateInstaller>(relaxed = true)
        val moodJamClient = mockk<MoodJamClient>(relaxed = true)
        val widgetUpdater = mockk<MoodWidgetUpdater>(relaxed = true)

        every { authRepository.currentUser } returns MutableStateFlow(null)
        every { authRepository.sessionExpiredEvents } returns emptyFlow()
        every { settingsRepository.settings } returns MutableStateFlow(UserSettings())
        every { appUpdateInstaller.downloadState } returns MutableStateFlow(AppUpdateDownloadState.Idle)

        val optionalUpdate = AppUpdateStatus.UpdateAvailable(
            currentVersionCode = 50,
            currentVersionName = "5.0.0",
            latestVersionCode = 60,
            latestVersionName = "6.0.0",
            minRequiredVersionCode = 40,
            isMandatory = false,
            downloadUrl = "https://example.com/mood-6.0.0.apk",
            releaseNotes = "- MOOD Wrapped & peningkatan performa",
        )
        coEvery { appUpdateChecker.checkForUpdate() } returns optionalUpdate

        val vm = MainSessionViewModel(
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            playerRepository = playerRepository,
            musicRepository = musicRepository,
            settingsRepository = settingsRepository,
            downloadCommandDispatcher = downloadDispatcher,
            appUpdateChecker = appUpdateChecker,
            appUpdateInstaller = appUpdateInstaller,
            moodJamClient = moodJamClient,
            moodWidgetUpdater = widgetUpdater,
        )
        advanceUntilIdle()

        vm.skipOptionalUpdateVersion()
        advanceUntilIdle()

        assertTrue(vm.optionalUpdateDismissed.value)
        verify(exactly = 1) { appUpdateInstaller.resetState() }
        coVerify(exactly = 1) { settingsRepository.setSkippedUpdateVersionCode(60) }

        // Mandatory updates must never be skipped
        val mandatoryUpdate = optionalUpdate.copy(latestVersionCode = 61, isMandatory = true)
        coEvery { appUpdateChecker.checkForUpdate() } returns mandatoryUpdate
        vm.recheckAppUpdate(force = true)
        advanceUntilIdle()

        vm.skipOptionalUpdateVersion()
        advanceUntilIdle()

        assertFalse(vm.optionalUpdateDismissed.value)
        coVerify(exactly = 0) { settingsRepository.setSkippedUpdateVersionCode(61) }
    }

    private fun sampleTrack(id: String, artist: String) = Track(
        id = id,
        title = "Track $id",
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 180,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://stream.example.com/$id.mp3",
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
