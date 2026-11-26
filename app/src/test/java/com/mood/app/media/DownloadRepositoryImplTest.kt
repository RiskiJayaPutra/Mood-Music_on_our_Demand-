package com.mood.app.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.repository.DownloadRepositoryImpl
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.media.download.DownloadCommandDispatcher
import com.mood.app.media.download.DownloadTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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

        override fun enqueueDownload(request: DownloadRequest) {
            enqueuedRequests += request
        }

        override fun removeDownload(trackId: String) {
            removedTrackIds += trackId
        }
    }
}
