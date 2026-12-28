package com.mood.app.media.download

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.scheduler.Requirements
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.toTrack
import com.mood.app.domain.model.ActiveDownloadItem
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

private data class DownloadMetrics(
    val bytesDownloaded: Long,
    val contentLength: Long,
    val waitingForWifi: Boolean,
    val bytesPerSecond: Long = 0L,
)

private data class SpeedSample(
    val bytesDownloaded: Long,
    val timestampMs: Long,
    val emaBytesPerSecond: Long,
)

/**
 * Tracks Media3 [DownloadManager] / [androidx.media3.exoplayer.offline.DownloadIndex] progress
 * and intersects it with Room [DownloadOwnershipDao] ownership for user-isolated observation.
 *
 * Includes a lightweight 500ms progress polling loop active ONLY while downloads are actively
 * queued or transferring bytes (since Media3 only invokes `onDownloadChanged` on discrete state
 * transitions) and race-proof tombstoning so an in-flight `DownloadIndex` refresh never
 * resurrects removed items.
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
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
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
    private val speedSamples = ConcurrentHashMap<String, SpeedSample>()
    private val metricsFlow = MutableStateFlow<Map<String, DownloadMetrics>>(emptyMap())
    private var progressTickerJob: Job? = null

    @Volatile
    private var downloadIndexLoaded: Boolean = false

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
            val waitingForUnmetered = isWaitingForUnmeteredNetwork(downloadManager)
            val mappedState = mapToDownloadState(download, waitingForUnmetered)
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
            metricsFlow.update { current ->
                if (mappedState == DownloadState.NotDownloaded) {
                    speedSamples.remove(download.request.id)
                    current - download.request.id
                } else {
                    val speed = computeSmoothedSpeed(
                        trackId = download.request.id,
                        downloadState = download.state,
                        bytesDownloaded = download.bytesDownloaded,
                    )
                    current + (download.request.id to extractMetrics(download, waitingForUnmetered, speed))
                }
            }
            syncProgressTicker(downloadManager)
        }

        override fun onDownloadRemoved(
            downloadManager: DownloadManager,
            download: Download,
        ) {
            removedTrackIds.add(download.request.id)
            speedSamples.remove(download.request.id)
            statesFlow.update { current -> current - download.request.id }
            metricsFlow.update { current -> current - download.request.id }
            syncProgressTicker(downloadManager)
        }

        override fun onRequirementsStateChanged(
            downloadManager: DownloadManager,
            requirements: Requirements,
            notMetRequirements: Int,
        ) {
            val waitingForUnmetered = (notMetRequirements and Requirements.NETWORK_UNMETERED) != 0
            val currentDownloads = runCatching { downloadManager.currentDownloads.toList() }.getOrDefault(emptyList())
            if (currentDownloads.isNotEmpty()) {
                statesFlow.update { current ->
                    var updated = current
                    for (download in currentDownloads) {
                        val id = download.request.id
                        if (id !in removedTrackIds) {
                            val mapped = mapToDownloadState(download, waitingForUnmetered)
                            if (mapped != DownloadState.NotDownloaded) {
                                updated = updated + (id to mapped)
                            }
                        }
                    }
                    updated
                }
                metricsFlow.update { current ->
                    var updated = current
                    for (download in currentDownloads) {
                        val id = download.request.id
                        if (id !in removedTrackIds) {
                            val speed = computeSmoothedSpeed(
                                trackId = id,
                                downloadState = download.state,
                                bytesDownloaded = download.bytesDownloaded,
                            )
                            updated = updated + (id to extractMetrics(download, waitingForUnmetered, speed))
                        }
                    }
                    updated
                }
            }
            syncProgressTicker(downloadManager, notMetRequirementsOverride = notMetRequirements)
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
        if (downloadIndexLoaded) {
            return statesFlow.value[trackId] is DownloadState.Completed
        }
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

    /**
     * Emits all user-owned tracks currently in `Downloading`, `Queued`, or `Failed` states,
     * ordered `Downloading` first, then `Queued`, then `Failed`.
     */
    fun observeActiveDownloads(userId: String): Flow<List<ActiveDownloadItem>> =
        combine(
            downloadOwnershipDao.observeUserDownloads(userId),
            statesFlow,
            metricsFlow,
        ) { ownedEntities, states, metricsByTrackId ->
            ownedEntities.mapIndexedNotNull { index, entity ->
                val rawState = states[entity.trackId] ?: return@mapIndexedNotNull null
                if (rawState !is DownloadState.Downloading &&
                    rawState !is DownloadState.Queued &&
                    rawState !is DownloadState.Failed
                ) {
                    return@mapIndexedNotNull null
                }
                val track = runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull()
                    ?: return@mapIndexedNotNull null
                val metrics = metricsByTrackId[entity.trackId]
                val effectiveState = when (rawState) {
                    is DownloadState.Downloading -> if (metrics != null) {
                        rawState.copy(
                            bytesDownloaded = metrics.bytesDownloaded,
                            contentLength = metrics.contentLength,
                        )
                    } else {
                        rawState
                    }
                    is DownloadState.Queued -> if (metrics != null) {
                        rawState.copy(
                            bytesDownloaded = metrics.bytesDownloaded,
                            contentLength = metrics.contentLength,
                            waitingForWifi = metrics.waitingForWifi,
                        )
                    } else {
                        rawState
                    }
                    else -> rawState
                }
                val item = ActiveDownloadItem(
                    track = track,
                    state = effectiveState,
                    bytesDownloaded = metrics?.bytesDownloaded ?: when (effectiveState) {
                        is DownloadState.Downloading -> effectiveState.bytesDownloaded
                        is DownloadState.Queued -> effectiveState.bytesDownloaded
                        else -> 0L
                    },
                    contentLength = metrics?.contentLength ?: when (effectiveState) {
                        is DownloadState.Downloading -> effectiveState.contentLength
                        is DownloadState.Queued -> effectiveState.contentLength
                        else -> -1L
                    },
                    waitingForWifi = metrics?.waitingForWifi
                        ?: ((effectiveState as? DownloadState.Queued)?.waitingForWifi ?: false),
                    bytesPerSecond = if (effectiveState is DownloadState.Downloading) {
                        metrics?.bytesPerSecond ?: 0L
                    } else {
                        0L
                    },
                )
                Triple(activeStateOrder(effectiveState), index, item)
            }
                .sortedWith(compareBy<Triple<Int, Int, ActiveDownloadItem>> { it.first }.thenBy { it.second })
                .map { it.third }
        }.distinctUntilChanged()

    /**
     * Emits known byte sizes (`> 0L`) for completed offline tracks owned by [userId].
     */
    fun observeDownloadedSizes(userId: String): Flow<Map<String, Long>> =
        combine(
            downloadOwnershipDao.observeUserDownloads(userId),
            statesFlow,
            metricsFlow,
        ) { ownedEntities, states, metricsByTrackId ->
            buildMap {
                for (entity in ownedEntities) {
                    if (states[entity.trackId] is DownloadState.Completed) {
                        val metrics = metricsByTrackId[entity.trackId]
                        val bytes = metrics?.bytesDownloaded?.takeIf { it > 0L }
                            ?: metrics?.contentLength?.takeIf { it > 0L }
                        if (bytes != null) {
                            put(entity.trackId, bytes)
                        }
                    }
                }
            }
        }.distinctUntilChanged()

    private fun syncProgressTicker(
        manager: DownloadManager,
        notMetRequirementsOverride: Int? = null,
    ) {
        val requirementsMet = if (notMetRequirementsOverride != null) {
            notMetRequirementsOverride == 0
        } else {
            runCatching { manager.notMetRequirements == 0 }.getOrDefault(false)
        }
        val hasActive = requirementsMet && runCatching {
            manager.currentDownloads.any { isActivePollingState(it.state) }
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
                val currentRequirementsMet = runCatching { manager.notMetRequirements == 0 }.getOrDefault(false)
                val waitingForUnmetered = isWaitingForUnmeteredNetwork(manager)
                val stillActive = currentRequirementsMet &&
                    activeDownloads.any { isActivePollingState(it.state) }
                if (activeDownloads.isNotEmpty()) {
                    statesFlow.update { current ->
                        var updated = current
                        for (download in activeDownloads) {
                            val mapped = mapToDownloadState(download, waitingForUnmetered)
                            if (mapped != DownloadState.NotDownloaded && download.request.id !in removedTrackIds) {
                                updated = updated + (download.request.id to mapped)
                            }
                        }
                        updated
                    }
                    metricsFlow.update { current ->
                        var updated = current
                        for (download in activeDownloads) {
                            if (download.state != Download.STATE_REMOVING && download.request.id !in removedTrackIds) {
                                val speed = computeSmoothedSpeed(
                                    trackId = download.request.id,
                                    downloadState = download.state,
                                    bytesDownloaded = download.bytesDownloaded,
                                )
                                updated = updated + (
                                    download.request.id to extractMetrics(download, waitingForUnmetered, speed)
                                )
                            }
                        }
                        updated
                    }
                }
                if (!stillActive) break
            }
            progressTickerJob = null
        }
    }

    private fun scheduleRefreshFromDownloadIndex(downloadManager: DownloadManager) {
        scope.launch {
            val waitingForUnmetered = isWaitingForUnmeteredNetwork(downloadManager)
            val loaded: Pair<Map<String, DownloadState>, Map<String, DownloadMetrics>>? = try {
                val cursor = downloadManager.downloadIndex.getDownloads()
                try {
                    val stateMap = LinkedHashMap<String, DownloadState>()
                    val metricsMap = LinkedHashMap<String, DownloadMetrics>()
                    while (cursor.moveToNext()) {
                        val download = cursor.download
                        val mapped = mapToDownloadState(download, waitingForUnmetered)
                        if (mapped != DownloadState.NotDownloaded) {
                            stateMap[download.request.id] = mapped
                            metricsMap[download.request.id] = extractMetrics(download, waitingForUnmetered)
                        }
                    }
                    stateMap to metricsMap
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
                val (loadedStates, loadedMetrics) = loaded
                statesFlow.update { current ->
                    val filteredLoaded = loadedStates.filterKeys { id -> id !in removedTrackIds }
                    filteredLoaded + current
                }
                metricsFlow.update { current ->
                    val filteredLoaded = loadedMetrics.filterKeys { id -> id !in removedTrackIds }
                    filteredLoaded + current
                }
                downloadIndexLoaded = true
            }
        }
    }

    private fun computeSmoothedSpeed(
        trackId: String,
        downloadState: Int,
        bytesDownloaded: Long,
    ): Long {
        if (downloadState != Download.STATE_DOWNLOADING) {
            speedSamples.remove(trackId)
            return 0L
        }
        val now = nowMs()
        val safeBytes = bytesDownloaded.coerceAtLeast(0L)
        val previous = speedSamples[trackId]
        if (previous == null) {
            speedSamples[trackId] = SpeedSample(
                bytesDownloaded = safeBytes,
                timestampMs = now,
                emaBytesPerSecond = 0L,
            )
            return 0L
        }
        val elapsedMs = now - previous.timestampMs
        if (elapsedMs < MIN_SPEED_SAMPLE_INTERVAL_MS) {
            return previous.emaBytesPerSecond
        }
        val deltaBytes = (safeBytes - previous.bytesDownloaded).coerceAtLeast(0L)
        val instantBps = (deltaBytes * 1_000L) / elapsedMs
        val smoothedBps = if (previous.emaBytesPerSecond <= 0L) {
            instantBps
        } else {
            (SPEED_EMA_ALPHA * instantBps + (1.0 - SPEED_EMA_ALPHA) * previous.emaBytesPerSecond).toLong()
        }
        speedSamples[trackId] = SpeedSample(
            bytesDownloaded = safeBytes,
            timestampMs = now,
            emaBytesPerSecond = smoothedBps,
        )
        return smoothedBps
    }

    private fun isWaitingForUnmeteredNetwork(manager: DownloadManager): Boolean =
        runCatching {
            (manager.notMetRequirements and Requirements.NETWORK_UNMETERED) != 0
        }.getOrDefault(false)

    companion object {
        private const val TAG = "DownloadTracker"
        private const val PROGRESS_POLL_INTERVAL_MS = 500L
        private const val MIN_SPEED_SAMPLE_INTERVAL_MS = 100L
        private const val SPEED_EMA_ALPHA = 0.6

        private fun isActivePollingState(state: Int): Boolean =
            state == Download.STATE_DOWNLOADING ||
                state == Download.STATE_RESTARTING

        private fun activeStateOrder(state: DownloadState): Int = when (state) {
            is DownloadState.Downloading -> 0
            is DownloadState.Queued -> 1
            is DownloadState.Failed -> 2
            else -> 3
        }

        private fun extractMetrics(
            download: Download,
            waitingForUnmetered: Boolean = false,
            bytesPerSecond: Long = 0L,
        ): DownloadMetrics = DownloadMetrics(
            bytesDownloaded = download.bytesDownloaded.coerceAtLeast(0L),
            contentLength = normalizeContentLength(download.contentLength),
            waitingForWifi = download.state == Download.STATE_STOPPED ||
                (download.state == Download.STATE_QUEUED && waitingForUnmetered),
            bytesPerSecond = if (download.state == Download.STATE_DOWNLOADING) {
                bytesPerSecond.coerceAtLeast(0L)
            } else {
                0L
            },
        )

        fun mapToDownloadState(download: Download): DownloadState =
            mapToDownloadState(download = download, waitingForUnmetered = false)

        internal fun mapToDownloadState(
            download: Download,
            waitingForUnmetered: Boolean,
        ): DownloadState {
            val bytesDownloaded = download.bytesDownloaded.coerceAtLeast(0L)
            val contentLength = normalizeContentLength(download.contentLength)
            return when (download.state) {
                Download.STATE_QUEUED,
                Download.STATE_STOPPED -> DownloadState.Queued(
                    progress = normalizeProgress(download.percentDownloaded),
                    bytesDownloaded = bytesDownloaded,
                    contentLength = contentLength,
                    waitingForWifi = download.state == Download.STATE_STOPPED || waitingForUnmetered,
                )
                Download.STATE_DOWNLOADING,
                Download.STATE_RESTARTING -> DownloadState.Downloading(
                    progress = normalizeProgress(download.percentDownloaded),
                    bytesDownloaded = bytesDownloaded,
                    contentLength = contentLength,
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
        }

        private fun normalizeContentLength(contentLength: Long): Long =
            if (contentLength > 0L) contentLength else -1L

        private fun normalizeProgress(percentDownloaded: Float): Float =
            if (percentDownloaded == C.PERCENTAGE_UNSET.toFloat() || percentDownloaded < 0f) {
                0f
            } else {
                (percentDownloaded / 100f).coerceIn(0f, 1f)
            }
    }
}
