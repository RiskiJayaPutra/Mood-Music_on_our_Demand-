package com.mood.app.media.download

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.toTrack
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * Tracks Media3 [DownloadManager] / [androidx.media3.exoplayer.offline.DownloadIndex] progress
 * and intersects it with Room [DownloadOwnershipDao] ownership for user-isolated observation.
 */
@OptIn(UnstableApi::class)
@Singleton
class DownloadTracker internal constructor(
    private val downloadOwnershipDao: DownloadOwnershipDao,
    private val json: Json,
    private val statesFlow: MutableStateFlow<Map<String, DownloadState>>,
    downloadManager: DownloadManager?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    @Inject
    constructor(
        downloadManager: DownloadManager,
        downloadOwnershipDao: DownloadOwnershipDao,
        json: Json,
    ) : this(
        downloadOwnershipDao = downloadOwnershipDao,
        json = json,
        statesFlow = MutableStateFlow(emptyMap()),
        downloadManager = downloadManager,
        ioDispatcher = Dispatchers.IO,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    val downloadStates: StateFlow<Map<String, DownloadState>> = statesFlow.asStateFlow()

    internal val downloadManagerListener = object : DownloadManager.Listener {
        override fun onInitialized(downloadManager: DownloadManager) {
            scheduleRefreshFromDownloadIndex(downloadManager)
        }

        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            val mappedState = mapToDownloadState(download)
            statesFlow.update { current ->
                if (mappedState == DownloadState.NotDownloaded) {
                    current - download.request.id
                } else {
                    current + (download.request.id to mappedState)
                }
            }
        }

        override fun onDownloadRemoved(
            downloadManager: DownloadManager,
            download: Download,
        ) {
            statesFlow.update { current -> current - download.request.id }
        }
    }

    init {
        if (downloadManager != null) {
            downloadManager.addListener(downloadManagerListener)
            if (downloadManager.isInitialized) {
                scheduleRefreshFromDownloadIndex(downloadManager)
            }
        }
    }

    fun observeDownloadsForUser(userId: String): Flow<Map<String, DownloadState>> =
        combine(downloadOwnershipDao.observeUserDownloads(userId), statesFlow) { ownedEntities, states ->
            buildMap {
                for (entity in ownedEntities) {
                    put(entity.trackId, states[entity.trackId] ?: DownloadState.NotDownloaded)
                }
            }
        }

    fun observeDownloadedTracks(userId: String): Flow<List<Track>> {
        val completedIdsFlow = statesFlow
            .map { states ->
                states.mapNotNullTo(hashSetOf()) { (trackId, state) ->
                    trackId.takeIf { state is DownloadState.Completed }
                }
            }
            .distinctUntilChanged()

        return combine(
            downloadOwnershipDao.observeUserDownloads(userId),
            completedIdsFlow,
        ) { ownedEntities, completedIds ->
            ownedEntities.mapNotNull { entity ->
                if (entity.trackId in completedIds) {
                    runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull()
                } else {
                    null
                }
            }
        }
    }

    private fun scheduleRefreshFromDownloadIndex(downloadManager: DownloadManager) {
        scope.launch {
            val loaded: Map<String, DownloadState>? = try {
                val cursor = downloadManager.downloadIndex.getDownloads()
                try {
                    buildMap {
                        while (cursor.moveToNext()) {
                            val download = cursor.download
                            val mapped = mapToDownloadState(download)
                            if (mapped != DownloadState.NotDownloaded) {
                                put(download.request.id, mapped)
                            }
                        }
                    }
                } finally {
                    cursor.close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to read Media3 DownloadIndex", e)
                null
            }
            if (loaded != null) {
                statesFlow.update { current -> loaded + current }
            }
        }
    }

    companion object {
        private const val TAG = "DownloadTracker"

        fun mapToDownloadState(download: Download): DownloadState = when (download.state) {
            Download.STATE_QUEUED,
            Download.STATE_STOPPED -> DownloadState.Queued(
                progress = normalizeProgress(download.percentDownloaded),
            )
            Download.STATE_DOWNLOADING,
            Download.STATE_RESTARTING -> DownloadState.Downloading(
                progress = normalizeProgress(download.percentDownloaded),
            )
            Download.STATE_COMPLETED -> DownloadState.Completed
            Download.STATE_FAILED -> DownloadState.Failed(
                reason = if (download.failureReason == Download.FAILURE_REASON_NONE) {
                    null
                } else {
                    "Download failed (code ${download.failureReason})"
                },
            )
            Download.STATE_REMOVING -> DownloadState.NotDownloaded
            else -> DownloadState.NotDownloaded
        }

        private fun normalizeProgress(percentDownloaded: Float): Float =
            if (percentDownloaded == C.PERCENTAGE_UNSET.toFloat() || percentDownloaded < 0f) {
                0f
            } else {
                (percentDownloaded / 100f).coerceIn(0f, 1f)
            }
    }
}
