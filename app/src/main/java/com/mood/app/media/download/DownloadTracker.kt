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
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * Tracks Media3 [DownloadManager] / [androidx.media3.exoplayer.offline.DownloadIndex] progress
 * and intersects it with Room [DownloadOwnershipDao] ownership for user-isolated observation.
 *
 * Includes a lightweight 500ms progress polling loop active ONLY while downloads are actively
 * transferring bytes (since Media3 only invokes `onDownloadChanged` on discrete state transitions)
 * and race-proof tombstoning so an in-flight `DownloadIndex` refresh never resurrects removed items.
 */
@OptIn(UnstableApi::class)
@Singleton
class DownloadTracker internal constructor(
    private val downloadOwnershipDao: DownloadOwnershipDao,
    private val json: Json,
    private val statesFlow: MutableStateFlow<Map<String, DownloadState>>,
    private val downloadManager: DownloadManager?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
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
        mainDispatcher = Dispatchers.Main.immediate,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val removedTrackIds = ConcurrentHashMap.newKeySet<String>()
    private var progressTickerJob: Job? = null

    val downloadStates: StateFlow<Map<String, DownloadState>> = statesFlow.asStateFlow()

    internal val downloadManagerListener = object : DownloadManager.Listener {
        override fun onInitialized(downloadManager: DownloadManager) {
            scheduleRefreshFromDownloadIndex(downloadManager)
            syncProgressTicker(downloadManager)
        }

        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            val mappedState = mapToDownloadState(download)
            if (mappedState == DownloadState.NotDownloaded) {
                removedTrackIds.add(download.request.id)
            } else {
                removedTrackIds.remove(download.request.id)
            }
            statesFlow.update { current ->
                if (mappedState == DownloadState.NotDownloaded) {
                    current - download.request.id
                } else {
                    current + (download.request.id to mappedState)
                }
            }
            syncProgressTicker(downloadManager)
        }

        override fun onDownloadRemoved(
            downloadManager: DownloadManager,
            download: Download,
        ) {
            removedTrackIds.add(download.request.id)
            statesFlow.update { current -> current - download.request.id }
            syncProgressTicker(downloadManager)
        }
    }

    init {
        if (downloadManager != null) {
            downloadManager.addListener(downloadManagerListener)
            if (downloadManager.isInitialized) {
                scheduleRefreshFromDownloadIndex(downloadManager)
                syncProgressTicker(downloadManager)
            }
        }
    }

    /**
     * Verifies that [trackId] is genuinely completed in Media3's [DownloadManager.downloadIndex]
     * (`Download.STATE_COMPLETED`), avoiding false positives from 1-byte partial stream caches
     * or queued/in-progress/failed downloads.
     */
    fun isTrackDownloaded(trackId: String): Boolean {
        if (trackId.isBlank() || trackId in removedTrackIds) return false
        val manager = downloadManager
        if (manager != null) {
            val download = runCatching {
                manager.downloadIndex.getDownload(trackId)
            }.getOrNull()
            return download?.state == Download.STATE_COMPLETED
        }
        return statesFlow.value[trackId] is DownloadState.Completed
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

    private fun syncProgressTicker(manager: DownloadManager) {
        val hasActive = runCatching {
            manager.currentDownloads.any {
                it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_RESTARTING
            }
        }.getOrDefault(false)

        if (!hasActive) {
            progressTickerJob?.cancel()
            progressTickerJob = null
            return
        }
        if (progressTickerJob?.isActive == true) return
        progressTickerJob = scope.launch(mainDispatcher) {
            while (isActive) {
                delay(PROGRESS_POLL_INTERVAL_MS)
                val activeDownloads = runCatching { manager.currentDownloads.toList() }.getOrDefault(emptyList())
                val stillTransferring = activeDownloads.any {
                    it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_RESTARTING
                }
                if (activeDownloads.isNotEmpty()) {
                    statesFlow.update { current ->
                        var updated = current
                        for (download in activeDownloads) {
                            val mapped = mapToDownloadState(download)
                            if (mapped != DownloadState.NotDownloaded && download.request.id !in removedTrackIds) {
                                updated = updated + (download.request.id to mapped)
                            }
                        }
                        updated
                    }
                }
                if (!stillTransferring) break
            }
            progressTickerJob = null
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
                statesFlow.update { current ->
                    val filteredLoaded = loaded.filterKeys { id -> id !in removedTrackIds }
                    filteredLoaded + current
                }
            }
        }
    }

    companion object {
        private const val TAG = "DownloadTracker"
        private const val PROGRESS_POLL_INTERVAL_MS = 500L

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
