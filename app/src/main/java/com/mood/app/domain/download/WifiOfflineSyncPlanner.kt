package com.mood.app.domain.download

import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity

data class WifiSyncPlan(
    val tracksToEnqueue: List<Track>,
    val existingOfflineCount: Int,
    val remainingBudget: Int,
    val blockedByLowStorage: Boolean = false,
)

/**
 * Pure domain planner selecting which Liked and Frequently Played tracks should be
 * auto-cached on Wi-Fi without exceeding the user's offline track cap or exhausting disk space.
 */
object WifiOfflineSyncPlanner {

    const val MIN_FREE_STORAGE_BYTES: Long = 250L * 1024L * 1024L
    const val MAX_ENQUEUE_PER_RUN: Int = 10

    fun plan(
        likedTracks: List<Track>,
        affinities: List<TrackAffinity>,
        recentHistory: List<Track>,
        existingDownloadStates: Map<String, DownloadState>,
        maxTracks: Int,
        availableStorageBytes: Long,
        maxEnqueuePerRun: Int = MAX_ENQUEUE_PER_RUN,
    ): WifiSyncPlan {
        val activeOrCompletedIds = existingDownloadStates
            .filterValues { state ->
                state is DownloadState.Completed ||
                    state is DownloadState.Downloading ||
                    state is DownloadState.Queued
            }
            .keys

        val existingCount = activeOrCompletedIds.size
        val remainingBudget = (maxTracks - existingCount).coerceAtLeast(0)

        if (availableStorageBytes < MIN_FREE_STORAGE_BYTES) {
            return WifiSyncPlan(
                tracksToEnqueue = emptyList(),
                existingOfflineCount = existingCount,
                remainingBudget = remainingBudget,
                blockedByLowStorage = true,
            )
        }

        if (remainingBudget == 0 || maxEnqueuePerRun <= 0) {
            return WifiSyncPlan(
                tracksToEnqueue = emptyList(),
                existingOfflineCount = existingCount,
                remainingBudget = remainingBudget,
                blockedByLowStorage = false,
            )
        }

        val frequentTracks = affinities
            .asSequence()
            .filter { it.positivePlayCount > 0 && it.track.id.isNotBlank() }
            .sortedWith(
                compareByDescending<TrackAffinity> { it.positivePlayCount }
                    .thenByDescending { it.totalListenMs }
                    .thenByDescending { it.lastPlayedAt },
            )
            .map { it.track }
            .toList()

        val orderedCandidates = buildList {
            addAll(likedTracks)
            addAll(frequentTracks)
            addAll(recentHistory)
        }

        val limit = minOf(remainingBudget, maxEnqueuePerRun)
        val seenIds = HashSet<String>(activeOrCompletedIds)
        val selected = mutableListOf<Track>()

        for (track in orderedCandidates) {
            if (selected.size >= limit) break
            if (track.id.isBlank()) continue
            if (track.isLocalDeviceTrack) continue
            if (!seenIds.add(track.id)) continue
            selected += track
        }

        return WifiSyncPlan(
            tracksToEnqueue = selected,
            existingOfflineCount = existingCount,
            remainingBudget = remainingBudget,
            blockedByLowStorage = false,
        )
    }
}
