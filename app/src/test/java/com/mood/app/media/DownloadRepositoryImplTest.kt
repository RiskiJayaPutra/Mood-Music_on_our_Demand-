package com.mood.app.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.db.UserDownloadEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.repository.DownloadRepositoryImpl
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.media.download.DownloadCommandDispatcher
import com.mood.app.media.download.DownloadTracker
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadRepositoryImplTest {

    private lateinit var database: MoodDatabase
    private lateinit var downloadOwnershipDao: DownloadOwnershipDao
    private lateinit var fakeDispatcher: FakeDownloadCommandDispatcher
    private lateinit var fakeDownloadStates: MutableStateFlow<Map<String, DownloadState>>
    private lateinit var downloadTracker: DownloadTracker
    private lateinit var repository: DownloadRepositoryImpl

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        downloadOwnershipDao = database.downloadOwnershipDao()
        fakeDispatcher = FakeDownloadCommandDispatcher()
        fakeDownloadStates = MutableStateFlow(emptyMap())
        downloadTracker = DownloadTracker(
            downloadOwnershipDao = downloadOwnershipDao,
            json = json,
            statesFlow = fakeDownloadStates,
            downloadManager = null,
        )
        repository = DownloadRepositoryImpl(
            downloadOwnershipDao = downloadOwnershipDao,
            downloadTracker = downloadTracker,
            commandDispatcher = fakeDispatcher,
            json = json,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun enqueueDownload_whenIsDownloadAllowedFalseOrUrlBlank_returnsFailureAndDoesNotSubmitDownload() = runTest {
        val disallowed = sampleTrack(id = "t-disallowed", isDownloadAllowed = false, downloadUrl = "https://cdn.test/1.mp3")
        val nullUrl = sampleTrack(id = "t-null", isDownloadAllowed = true, downloadUrl = null)
        val blankUrl = sampleTrack(id = "t-blank", isDownloadAllowed = true, downloadUrl = "   ")

        val disallowedResult = repository.enqueueDownload("user-a", disallowed)
        val nullUrlResult = repository.enqueueDownload("user-a", nullUrl)
        val blankUrlResult = repository.enqueueDownload("user-a", blankUrl)

        assertTrue(disallowedResult.isFailure)
        assertEquals(AppError.DownloadNotAllowed, disallowedResult.exceptionOrNull())
        assertTrue(nullUrlResult.isFailure)
        assertEquals(AppError.DownloadNotAllowed, nullUrlResult.exceptionOrNull())
        assertTrue(blankUrlResult.isFailure)
        assertEquals(AppError.DownloadNotAllowed, blankUrlResult.exceptionOrNull())
        assertTrue(fakeDispatcher.enqueuedRequests.isEmpty())
        assertTrue(downloadOwnershipDao.observeUserDownloads("user-a").first().isEmpty())
    }

    @Test
    fun enqueueDownload_whenAllowed_persistsUserOwnershipAndSubmitsDownloadWithTrackIdCacheKey() = runTest {
        val track = sampleTrack(
            id = "track-99",
            downloadUrl = "https://cdn.jamendo.com/download/99.mp3",
            isDownloadAllowed = true,
        )

        val result = repository.enqueueDownload("user-a", track)

        assertTrue(result.isSuccess)
        val owned = downloadOwnershipDao.observeUserDownloads("user-a").first()
        assertEquals(listOf("track-99"), owned.map { it.trackId })
        assertEquals(1, fakeDispatcher.enqueuedRequests.size)
        val request = fakeDispatcher.enqueuedRequests.single()
        assertEquals("track-99", request.id)
        assertEquals("track-99", request.customCacheKey)
        assertEquals("https://cdn.jamendo.com/download/99.mp3", request.uri.toString())
    }

    @Test
    fun enqueueDownload_whenDispatcherThrows_rollsBackNewOwnershipRowAndRestoresExistingRow() = runTest {
        val newTrack = sampleTrack(id = "track-fail-new", isDownloadAllowed = true)
        fakeDispatcher.enqueueFailure = IllegalStateException("Foreground service start not allowed")

        val failedNewResult = repository.enqueueDownload("user-a", newTrack)

        assertTrue(failedNewResult.isFailure)
        assertTrue(failedNewResult.exceptionOrNull() is AppError.UnknownError)
        assertTrue(downloadOwnershipDao.observeUserDownloads("user-a").first().isEmpty())
        assertEquals(0, downloadOwnershipDao.countOwnersForTrack(newTrack.id))

        val existingTrack = sampleTrack(id = "track-existing", title = "Original Title", isDownloadAllowed = true)
        val originalEntity = UserDownloadEntity(
            userId = "user-a",
            trackId = existingTrack.id,
            trackSnapshotJson = existingTrack.toSnapshotJson(json),
            createdAt = 1234L,
        )
        downloadOwnershipDao.upsertUserDownload(originalEntity)

        val updatedAttempt = existingTrack.copy(title = "Updated Attempt")
        val failedExistingResult = repository.enqueueDownload("user-a", updatedAttempt)

        assertTrue(failedExistingResult.isFailure)
        val restored = downloadOwnershipDao.getUserDownload("user-a", existingTrack.id)
        assertEquals(originalEntity, restored)
    }

    @Test
    fun removeDownload_whenSecondUserStillOwnsTrack_keepsMedia3DownloadAndRemovesOnlyCurrentUserRow() = runTest {
        val sharedTrack = sampleTrack(
            id = "shared-1",
            downloadUrl = "https://cdn.jamendo.com/download/shared-1.mp3",
            isDownloadAllowed = true,
        )
        repository.enqueueDownload("user-a", sharedTrack)
        repository.enqueueDownload("user-b", sharedTrack)

        val removeResult = repository.removeDownload("user-a", sharedTrack.id)

        assertTrue(removeResult.isSuccess)
        assertTrue(fakeDispatcher.removedTrackIds.isEmpty())
        assertTrue(downloadOwnershipDao.observeUserDownloads("user-a").first().isEmpty())
        assertEquals(listOf(sharedTrack.id), downloadOwnershipDao.observeUserDownloads("user-b").first().map { it.trackId })
        assertEquals(1, downloadOwnershipDao.countOwnersForTrack(sharedTrack.id))
    }

    @Test
    fun removeDownload_whenLastOwnerRemoved_callsRemoveDownloadOnDispatcher() = runTest {
        val track = sampleTrack(
            id = "track-last",
            downloadUrl = "https://cdn.jamendo.com/download/last.mp3",
            isDownloadAllowed = true,
        )
        repository.enqueueDownload("user-a", track)
        repository.enqueueDownload("user-b", track)

        repository.removeDownload("user-a", track.id)
        assertTrue(fakeDispatcher.removedTrackIds.isEmpty())

        val finalRemove = repository.removeDownload("user-b", track.id)

        assertTrue(finalRemove.isSuccess)
        assertEquals(listOf(track.id), fakeDispatcher.removedTrackIds)
        assertEquals(0, downloadOwnershipDao.countOwnersForTrack(track.id))
        assertTrue(downloadOwnershipDao.observeUserDownloads("user-b").first().isEmpty())
    }

    @Test
    fun observeDownloadStates_isolatesStatesToActiveUserOwnership() = runTest {
        val trackA = sampleTrack(id = "track-a", title = "Alpha", isDownloadAllowed = true)
        val trackB = sampleTrack(id = "track-b", title = "Beta", isDownloadAllowed = true)
        val sharedTrack = sampleTrack(id = "track-shared", title = "Shared", isDownloadAllowed = true)

        repository.enqueueDownload("user-a", trackA)
        repository.enqueueDownload("user-a", sharedTrack)
        repository.enqueueDownload("user-b", trackB)
        repository.enqueueDownload("user-b", sharedTrack)

        fakeDownloadStates.value = mapOf(
            trackA.id to DownloadState.Completed,
            trackB.id to DownloadState.Downloading(0.65f),
            sharedTrack.id to DownloadState.Queued(0f),
        )

        val userAStates = repository.observeDownloadStates("user-a").first()
        val userBStates = repository.observeDownloadStates("user-b").first()

        assertEquals(
            mapOf(
                trackA.id to DownloadState.Completed,
                sharedTrack.id to DownloadState.Queued(0f),
            ),
            userAStates,
        )
        assertFalse(userAStates.containsKey(trackB.id))

        assertEquals(
            mapOf(
                trackB.id to DownloadState.Downloading(0.65f),
                sharedTrack.id to DownloadState.Queued(0f),
            ),
            userBStates,
        )
        assertFalse(userBStates.containsKey(trackA.id))

        val userADownloadedTracks = repository.observeDownloadedTracks("user-a").first()
        val userBDownloadedTracks = repository.observeDownloadedTracks("user-b").first()
        assertEquals(listOf(trackA.id), userADownloadedTracks.map { it.id })
        assertTrue(userBDownloadedTracks.isEmpty())
    }

    @Test
    fun mapToDownloadState_mapsAllMedia3DownloadStatesAndPercentageSentinel() {
        assertEquals(
            DownloadState.Queued(0f),
            DownloadTracker.mapToDownloadState(
                media3Download("t-queued-unset", Download.STATE_QUEUED, C.PERCENTAGE_UNSET.toFloat()),
            ),
        )
        assertEquals(
            DownloadState.Queued(0.25f, waitingForWifi = true),
            DownloadTracker.mapToDownloadState(
                media3Download("t-stopped", Download.STATE_STOPPED, 25f),
            ),
        )
        assertEquals(
            DownloadState.Downloading(0f),
            DownloadTracker.mapToDownloadState(
                media3Download("t-dl-unset", Download.STATE_DOWNLOADING, C.PERCENTAGE_UNSET.toFloat()),
            ),
        )
        assertEquals(
            DownloadState.Downloading(0.42f),
            DownloadTracker.mapToDownloadState(
                media3Download("t-dl", Download.STATE_DOWNLOADING, 42f),
            ),
        )
        assertEquals(
            DownloadState.Downloading(0.80f),
            DownloadTracker.mapToDownloadState(
                media3Download("t-restarting", Download.STATE_RESTARTING, 80f),
            ),
        )
        assertEquals(
            DownloadState.Completed,
            DownloadTracker.mapToDownloadState(
                media3Download("t-completed", Download.STATE_COMPLETED, 100f),
            ),
        )
        assertEquals(
            DownloadState.Failed("Download failed (code ${Download.FAILURE_REASON_UNKNOWN})"),
            DownloadTracker.mapToDownloadState(
                media3Download(
                    id = "t-failed-unknown",
                    state = Download.STATE_FAILED,
                    percent = 10f,
                    failureReason = Download.FAILURE_REASON_UNKNOWN,
                ),
            ),
        )
        assertEquals(
            DownloadState.NotDownloaded,
            DownloadTracker.mapToDownloadState(
                media3Download("t-removing", Download.STATE_REMOVING, 50f),
            ),
        )
    }

    @Test
    fun downloadTrackerListener_andAsyncDownloadIndexRefresh_updateStatesFlow() = runTest {
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val completedDownload = media3Download("track-1", Download.STATE_COMPLETED, 100f)
        val mockCursor = mockk<DownloadCursor>(relaxed = true)
        every { mockCursor.moveToNext() } returnsMany listOf(true, false)
        every { mockCursor.download } returns completedDownload

        val mockIndex = mockk<DownloadIndex>()
        every { mockIndex.getDownloads() } returns mockCursor

        val mockDownloadManager = mockk<DownloadManager>(relaxed = true)
        every { mockDownloadManager.isInitialized } returns true
        every { mockDownloadManager.downloadIndex } returns mockIndex

        val states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
        val tracker = DownloadTracker(
            downloadOwnershipDao = downloadOwnershipDao,
            json = json,
            statesFlow = states,
            downloadManager = mockDownloadManager,
            ioDispatcher = ioDispatcher,
        )

        // Init must not block synchronously reading DownloadIndex on the caller thread.
        assertTrue(tracker.downloadStates.value.isEmpty())
        verify(exactly = 1) { mockDownloadManager.addListener(tracker.downloadManagerListener) }

        testScheduler.advanceUntilIdle()
        assertEquals(mapOf("track-1" to DownloadState.Completed), tracker.downloadStates.value)

        val downloadingTrack2 = media3Download("track-2", Download.STATE_DOWNLOADING, 60f)
        tracker.downloadManagerListener.onDownloadChanged(mockDownloadManager, downloadingTrack2, null)
        assertEquals(
            mapOf(
                "track-1" to DownloadState.Completed,
                "track-2" to DownloadState.Downloading(0.6f),
            ),
            tracker.downloadStates.value,
        )

        val removingTrack2 = media3Download("track-2", Download.STATE_REMOVING, 60f)
        tracker.downloadManagerListener.onDownloadChanged(mockDownloadManager, removingTrack2, null)
        assertEquals(mapOf("track-1" to DownloadState.Completed), tracker.downloadStates.value)

        tracker.downloadManagerListener.onDownloadRemoved(mockDownloadManager, completedDownload)
        assertTrue(tracker.downloadStates.value.isEmpty())

        // Verify uninitialized manager defers index read until onInitialized callback.
        val lazyCursor = mockk<DownloadCursor>(relaxed = true)
        every { lazyCursor.moveToNext() } returnsMany listOf(true, false)
        every { lazyCursor.download } returns completedDownload
        val lazyIndex = mockk<DownloadIndex>()
        every { lazyIndex.getDownloads() } returns lazyCursor
        val uninitializedManager = mockk<DownloadManager>(relaxed = true)
        every { uninitializedManager.isInitialized } returns false
        every { uninitializedManager.downloadIndex } returns lazyIndex

        val lazyTracker = DownloadTracker(
            downloadOwnershipDao = downloadOwnershipDao,
            json = json,
            statesFlow = MutableStateFlow(emptyMap()),
            downloadManager = uninitializedManager,
            ioDispatcher = ioDispatcher,
        )
        testScheduler.advanceUntilIdle()
        assertTrue(lazyTracker.downloadStates.value.isEmpty())
        verify(exactly = 0) { lazyIndex.getDownloads() }

        lazyTracker.downloadManagerListener.onInitialized(uninitializedManager)
        testScheduler.advanceUntilIdle()
        assertEquals(mapOf("track-1" to DownloadState.Completed), lazyTracker.downloadStates.value)
    }

    @Test
    fun downloadTracker_fastPathsIsTrackDownloadedAfterLoadAndUpdatesStatesOnRequirementsChange() = runTest {
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val completedDownload = media3Download("track-1", Download.STATE_COMPLETED, 100f)
        val queuedDownload = media3Download("track-q", Download.STATE_QUEUED, 0f)
        val mockCursor = mockk<DownloadCursor>(relaxed = true)
        every { mockCursor.moveToNext() } returnsMany listOf(true, false)
        every { mockCursor.download } returns completedDownload

        val mockIndex = mockk<DownloadIndex>(relaxed = true)
        every { mockIndex.getDownloads() } returns mockCursor

        val mockDownloadManager = mockk<DownloadManager>(relaxed = true)
        every { mockDownloadManager.isInitialized } returns true
        every { mockDownloadManager.downloadIndex } returns mockIndex
        every { mockDownloadManager.currentDownloads } returns listOf(queuedDownload)

        val tracker = DownloadTracker(
            downloadOwnershipDao = downloadOwnershipDao,
            json = json,
            statesFlow = MutableStateFlow(emptyMap()),
            downloadManager = mockDownloadManager,
            ioDispatcher = ioDispatcher,
            mainDispatcher = ioDispatcher,
        )

        testScheduler.advanceUntilIdle()

        // Once DownloadIndex has loaded, isTrackDownloaded must use in-memory statesFlow without SQLite lookup.
        assertTrue(tracker.isTrackDownloaded("track-1"))
        assertFalse(tracker.isTrackDownloaded("track-missing"))
        verify(exactly = 0) { mockIndex.getDownload(any()) }

        // Requirements unmet -> statesFlow immediately reflects waitingForWifi = true.
        val unmeteredReq = Requirements(Requirements.NETWORK_UNMETERED)
        tracker.downloadManagerListener.onRequirementsStateChanged(
            mockDownloadManager,
            unmeteredReq,
            Requirements.NETWORK_UNMETERED,
        )
        val waitingState = tracker.downloadStates.value["track-q"] as? DownloadState.Queued
        assertTrue(waitingState != null && waitingState.waitingForWifi)

        // Requirements met -> statesFlow immediately clears waitingForWifi = false.
        tracker.downloadManagerListener.onRequirementsStateChanged(
            mockDownloadManager,
            unmeteredReq,
            0,
        )
        val readyState = tracker.downloadStates.value["track-q"] as? DownloadState.Queued
        assertTrue(readyState != null && !readyState.waitingForWifi)
    }

    private fun media3Download(
        id: String,
        state: Int,
        percent: Float,
        failureReason: Int = Download.FAILURE_REASON_NONE,
    ): Download {
        val request = DownloadRequest.Builder(id, Uri.parse("https://cdn.jamendo.com/download/$id.mp3"))
            .setCustomCacheKey(id)
            .build()
        val progress = DownloadProgress().apply {
            bytesDownloaded = 1024L
            percentDownloaded = percent
        }
        return Download(
            request,
            state,
            1_000L,
            2_000L,
            2048L,
            Download.STOP_REASON_NONE,
            failureReason,
            progress,
        )
    }

    private fun sampleTrack(
        id: String,
        title: String = "Track $id",
        downloadUrl: String? = "https://cdn.jamendo.com/download/$id.mp3",
        isDownloadAllowed: Boolean = true,
    ): Track = Track(
        id = id,
        title = title,
        artistName = "Artist $id",
        albumName = "Album $id",
        albumId = "album-$id",
        durationSec = 180,
        artworkUrl = "https://cdn.jamendo.com/art/$id.jpg",
        streamUrl = "https://cdn.jamendo.com/stream/$id.mp3",
        downloadUrl = downloadUrl,
        isDownloadAllowed = isDownloadAllowed,
    )

    private class FakeDownloadCommandDispatcher : DownloadCommandDispatcher {
        val enqueuedRequests = mutableListOf<DownloadRequest>()
        val removedTrackIds = mutableListOf<String>()
        var enqueueFailure: Throwable? = null

        override fun enqueueDownload(request: DownloadRequest) {
            enqueueFailure?.let { throw it }
            enqueuedRequests += request
        }

        override fun removeDownload(trackId: String) {
            removedTrackIds += trackId
        }
    }
}
