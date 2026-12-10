package com.mood.app.feature

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.UserDownloadEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.domain.model.ActiveDownloadItem
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.formatDownloadBytes
import com.mood.app.domain.model.formatDownloadSpeed
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.library.LibraryViewModel
import com.mood.app.media.download.DownloadTracker
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@ExperimentalCoroutinesApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineQueueAndSearchFixTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun downloadTracker_mapsBytesContentLengthAndWaitingForWifi() {
        val downloading = DownloadTracker.mapToDownloadState(
            media3Download(
                id = "t-dl",
                state = Download.STATE_DOWNLOADING,
                percent = 45f,
                bytesDownloaded = 2_097_152L,
                contentLength = 4_613_734L,
            ),
        ) as DownloadState.Downloading
        assertEquals(0.45f, downloading.progress, 0.001f)
        assertEquals(2_097_152L, downloading.bytesDownloaded)
        assertEquals(4_613_734L, downloading.contentLength)

        val unknownLength = DownloadTracker.mapToDownloadState(
            media3Download(
                id = "t-unknown",
                state = Download.STATE_DOWNLOADING,
                percent = C.PERCENTAGE_UNSET.toFloat(),
                bytesDownloaded = 512_000L,
                contentLength = C.LENGTH_UNSET.toLong(),
            ),
        ) as DownloadState.Downloading
        assertEquals(0f, unknownLength.progress, 0.001f)
        assertEquals(512_000L, unknownLength.bytesDownloaded)
        assertEquals(-1L, unknownLength.contentLength)

        val queued = DownloadTracker.mapToDownloadState(
            media3Download(
                id = "t-queued",
                state = Download.STATE_QUEUED,
                percent = 0f,
                bytesDownloaded = 0L,
                contentLength = 4_000_000L,
            ),
        ) as DownloadState.Queued
        assertFalse(queued.waitingForWifi)
        assertEquals(4_000_000L, queued.contentLength)

        val waitingWifi = DownloadTracker.mapToDownloadState(
            media3Download(
                id = "t-wifi",
                state = Download.STATE_STOPPED,
                percent = 12f,
                bytesDownloaded = 524_288L,
                contentLength = 4_194_304L,
            ),
        ) as DownloadState.Queued
        assertTrue(waitingWifi.waitingForWifi)
        assertEquals(0.12f, waitingWifi.progress, 0.001f)
        assertEquals(524_288L, waitingWifi.bytesDownloaded)
        assertEquals(4_194_304L, waitingWifi.contentLength)
    }

    @Test
    fun downloadTracker_emitsOrderedActiveQueueAndCompletedSizesBeforeCompletion() = runTest {
        val trackFailed = sampleTrack(id = "t-failed", title = "Failed Song")
        val trackQueued = sampleTrack(id = "t-queued", title = "Queued Song")
        val trackDownloading = sampleTrack(id = "t-downloading", title = "Active Song")
        val trackCompleted = sampleTrack(id = "t-done", title = "Done Song")

        val entities = listOf(trackFailed, trackQueued, trackDownloading, trackCompleted).mapIndexed { idx, track ->
            UserDownloadEntity(
                userId = "user-1",
                trackId = track.id,
                trackSnapshotJson = track.toSnapshotJson(json),
                createdAt = 1000L + idx,
            )
        }
        val ownedFlow = MutableStateFlow(entities)
        val dao = mockk<DownloadOwnershipDao>(relaxed = true)
        every { dao.observeUserDownloads("user-1") } returns ownedFlow

        val mockManager = mockk<DownloadManager>(relaxed = true)
        every { mockManager.isInitialized } returns false
        every { mockManager.currentDownloads } returns emptyList()

        val testDispatcher = StandardTestDispatcher(testScheduler)
        val tracker = DownloadTracker(
            downloadOwnershipDao = dao,
            json = json,
            statesFlow = MutableStateFlow(emptyMap()),
            downloadManager = mockManager,
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
        )

        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = trackFailed.id,
                state = Download.STATE_FAILED,
                percent = 10f,
                failureReason = Download.FAILURE_REASON_UNKNOWN,
            ),
            null,
        )
        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = trackQueued.id,
                state = Download.STATE_STOPPED,
                percent = 0f,
                bytesDownloaded = 0L,
                contentLength = 3_500_000L,
            ),
            null,
        )
        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = trackDownloading.id,
                state = Download.STATE_DOWNLOADING,
                percent = 40f,
                bytesDownloaded = 1_677_722L,
                contentLength = 4_194_304L,
            ),
            null,
        )
        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = trackCompleted.id,
                state = Download.STATE_COMPLETED,
                percent = 100f,
                bytesDownloaded = 4_404_019L,
                contentLength = 4_404_019L,
            ),
            null,
        )

        val activeQueue = tracker.observeActiveDownloads("user-1").first()
        assertEquals(
            "Active queue must emit Downloading -> Queued -> Failed and exclude Completed",
            listOf(trackDownloading.id, trackQueued.id, trackFailed.id),
            activeQueue.map { it.track.id },
        )
        assertEquals(1_677_722L, activeQueue[0].bytesDownloaded)
        assertEquals(4_194_304L, activeQueue[0].contentLength)
        assertTrue(activeQueue[1].waitingForWifi)

        val sizes = tracker.observeDownloadedSizes("user-1").first()
        assertEquals(mapOf(trackCompleted.id to 4_404_019L), sizes)
        assertEquals("4.2 MB", formatDownloadBytes(sizes.getValue(trackCompleted.id)))
    }

    @Test
    fun downloadTracker_computesSmoothedBytesPerSecondAndResetsWhenNotDownloading() = runTest {
        val track = sampleTrack(id = "t-speed", title = "Fast Track")
        val entity = UserDownloadEntity(
            userId = "user-1",
            trackId = track.id,
            trackSnapshotJson = track.toSnapshotJson(json),
            createdAt = 1_000L,
        )
        val dao = mockk<DownloadOwnershipDao>(relaxed = true)
        every { dao.observeUserDownloads("user-1") } returns MutableStateFlow(listOf(entity))

        val mockManager = mockk<DownloadManager>(relaxed = true)
        every { mockManager.isInitialized } returns false
        every { mockManager.currentDownloads } returns emptyList()

        var clockMs = 1_000L
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val tracker = DownloadTracker(
            downloadOwnershipDao = dao,
            json = json,
            statesFlow = MutableStateFlow(emptyMap()),
            downloadManager = mockManager,
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
            nowMs = { clockMs },
        )

        // Baseline sample at t = 1000ms, 0 bytes -> speed 0 B/s
        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = track.id,
                state = Download.STATE_DOWNLOADING,
                percent = 0f,
                bytesDownloaded = 0L,
                contentLength = 4_194_304L,
            ),
            null,
        )
        assertEquals(0L, tracker.observeActiveDownloads("user-1").first().single().bytesPerSecond)

        // 500ms later: +512 KB -> instant 1.0 MB/s (1,048,576 B/s)
        clockMs += 500L
        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = track.id,
                state = Download.STATE_DOWNLOADING,
                percent = 12.5f,
                bytesDownloaded = 524_288L,
                contentLength = 4_194_304L,
            ),
            null,
        )
        val firstSpeed = tracker.observeActiveDownloads("user-1").first().single().bytesPerSecond
        assertEquals(1_048_576L, firstSpeed)
        assertEquals("1.0 MB/s", formatDownloadSpeed(firstSpeed))

        // 500ms later: +1 MB -> instant 2.0 MB/s -> EMA = 0.6 * 2,097,152 + 0.4 * 1,048,576 = 1,677,721 B/s
        clockMs += 500L
        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = track.id,
                state = Download.STATE_DOWNLOADING,
                percent = 37.5f,
                bytesDownloaded = 1_572_864L,
                contentLength = 4_194_304L,
            ),
            null,
        )
        val emaSpeed = tracker.observeActiveDownloads("user-1").first().single().bytesPerSecond
        assertEquals(1_677_721L, emaSpeed)
        assertEquals("1.6 MB/s", formatDownloadSpeed(emaSpeed))

        // Transitioning to Queued resets live speed back to 0L
        clockMs += 500L
        tracker.downloadManagerListener.onDownloadChanged(
            mockManager,
            media3Download(
                id = track.id,
                state = Download.STATE_QUEUED,
                percent = 37.5f,
                bytesDownloaded = 1_572_864L,
                contentLength = 4_194_304L,
            ),
            null,
        )
        assertEquals(0L, tracker.observeActiveDownloads("user-1").first().single().bytesPerSecond)
    }

    @Test
    fun libraryViewModel_exposesActiveDownloadsSizesAndHandlesCancelRetry() = runTest {
        val activeTrack = sampleTrack(id = "t-active", title = "Hati-Hati di Jalan")
        val failedTrack = sampleTrack(id = "t-failed", title = "Retry Me")
        val completedTrack = sampleTrack(id = "t-done", title = "Monokrom")

        val activeList = listOf(
            ActiveDownloadItem(
                track = activeTrack,
                state = DownloadState.Downloading(
                    progress = 0.55f,
                    bytesDownloaded = 2_200_000L,
                    contentLength = 4_000_000L,
                ),
            ),
            ActiveDownloadItem(
                track = failedTrack,
                state = DownloadState.Failed("Network error"),
            ),
        )

        val authRepo = mockk<AuthRepository>(relaxed = true)
        every { authRepo.currentUser } returns MutableStateFlow(UserProfile("user-1", "u@mood.app", "MOOD User"))
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTracks("user-1") } returns flowOf(emptyList())
        every { libraryRepo.observeLikedTrackIds("user-1") } returns flowOf(emptySet())
        every { libraryRepo.observePlaylists("user-1") } returns flowOf(emptyList())
        every { libraryRepo.observeAllTrackAffinities("user-1") } returns flowOf(emptyList())

        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadedTracks("user-1") } returns flowOf(listOf(completedTrack))
        every { downloadRepo.observeDownloadStates("user-1") } returns flowOf(
            mapOf(
                activeTrack.id to activeList[0].state,
                failedTrack.id to activeList[1].state,
                completedTrack.id to DownloadState.Completed,
            ),
        )
        every { downloadRepo.observeActiveDownloads("user-1") } returns flowOf(activeList)
        every { downloadRepo.observeDownloadedSizes("user-1") } returns flowOf(
            mapOf(completedTrack.id to 4_404_019L),
        )
        coEvery { downloadRepo.removeDownload("user-1", activeTrack.id) } returns Result.success(Unit)
        coEvery { downloadRepo.enqueueDownload("user-1", failedTrack) } returns Result.success(Unit)

        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        val toggleLike = mockk<ToggleLikeTrackUseCase>(relaxed = true)
        val downloadTrack = DownloadTrackUseCase(authRepo, downloadRepo)

        val vm = LibraryViewModel(
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = toggleLike,
            downloadTrackUseCase = downloadTrack,
            downloadTrackBatchUseCase = DownloadTrackBatchUseCase(authRepo, downloadTrack),
        )
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.activeDownloads.size)
        assertEquals(4_404_019L, vm.uiState.value.downloadedTrackBytes[completedTrack.id])

        vm.cancelOrRemoveDownload(activeTrack.id)
        vm.retryDownload(failedTrack)
        advanceUntilIdle()

        coVerify(exactly = 1) { downloadRepo.removeDownload("user-1", activeTrack.id) }
        coVerify(exactly = 1) { downloadRepo.enqueueDownload("user-1", failedTrack) }
    }

    @Test
    fun searchRanking_preservesOfficialFirstForHatiHatiDijalanAndExplicitArtistCovers() {
        val tulusOfficial = sampleTrack(
            id = "tulus-off",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            channelName = "Tulus - Topic",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
            durationSec = 242,
        )
        val cinemaTujoeh = sampleTrack(
            id = "cinema-tujoeh",
            title = "TULUS - HATI HATI DIJALAN",
            artist = "CINEMA TUJOEH",
            channelName = "CINEMA TUJOEH",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
            durationSec = 244,
        )
        val mrNeinAsmr = sampleTrack(
            id = "mr-nein",
            title = "Hati-Hati di Jalan 33 Minutes",
            artist = "Mr. Nein ASMR",
            channelName = "Mr. Nein ASMR",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
            durationSec = 2029,
        )

        val tulusRanked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "hati hati dijalan",
            tracks = listOf(mrNeinAsmr, cinemaTujoeh, tulusOfficial),
        )
        assertEquals(listOf(tulusOfficial.id, cinemaTujoeh.id, mrNeinAsmr.id), tulusRanked.map { it.id })

        val adeleOfficial = sampleTrack(
            id = "adele-off",
            title = "All I Ask",
            artist = "Adele",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )
        val brunoCover = sampleTrack(
            id = "bruno-cover",
            title = "Bruno Mars - All I Ask (Live Lounge)",
            artist = "BBC Radio 1 Fan",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
        )
        val brunoRanked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "All I Ask Bruno Mars",
            tracks = listOf(adeleOfficial, brunoCover),
        )
        assertEquals(brunoCover.id, brunoRanked.first().id)

        val rossaOfficial = sampleTrack(
            id = "rossa-off",
            title = "Terlalu Cinta",
            artist = "Rossa",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )
        val afganCover = sampleTrack(
            id = "afgan-cover",
            title = "Afgan - Terlalu Cinta (Live)",
            artist = "Live Stage Fan",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
        )
        val afganRanked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "Terlalu Cinta Afgan",
            tracks = listOf(rossaOfficial, afganCover),
        )
        assertEquals(afganCover.id, afganRanked.first().id)
    }

    private fun media3Download(
        id: String,
        state: Int,
        percent: Float,
        bytesDownloaded: Long = 1024L,
        contentLength: Long = 2048L,
        failureReason: Int = Download.FAILURE_REASON_NONE,
    ): Download {
        val request = DownloadRequest.Builder(id, Uri.parse("https://cdn.mood.app/audio/$id.m4a"))
            .setCustomCacheKey(id)
            .build()
        val progress = DownloadProgress().apply {
            this.bytesDownloaded = bytesDownloaded
            this.percentDownloaded = percent
        }
        return Download(
            request,
            state,
            1_000L,
            2_000L,
            contentLength,
            Download.STOP_REASON_NONE,
            failureReason,
            progress,
        )
    }

    private fun sampleTrack(
        id: String,
        title: String,
        artist: String = "Artist $id",
        channelName: String = artist,
        trustTier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        catalogSource: TrackCatalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        durationSec: Int = 215,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = durationSec,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w240-h240",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        channelName = channelName,
        catalogSource = catalogSource,
        channelTrustTier = trustTier,
    )
}
