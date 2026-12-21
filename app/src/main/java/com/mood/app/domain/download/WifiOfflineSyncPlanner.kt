package com.mood.app.domain.download

import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity

data class WifiSyncPlan(
    val tracksToEnqueue: List<Track>,
    val tracksToPrune: List<String> = emptyList(),
    val existingOfflineCount: Int,
    val remainingBudget: Int,
    val blockedByLowStorage: Boolean = false,
)

/**
 * Pure domain planner selecting which Liked and Frequently Played tracks should be
 * auto-cached on Wi-Fi without exceeding the user's offline track cap or exhausting disk space.
 *
 * Supports LRU rotation for [autoSyncedTrackIds] only — manually downloaded tracks are
 * strictly protected and never pruned.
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
        autoSyncedTrackIds: Set<String> = emptySet(),
    ): WifiSyncPlan {
        val activeOrCompletedIds = existingDownloadStates
            .filterValues { state ->
                state is DownloadState.Completed ||
                    state is DownloadState.Downloading ||
                    state is DownloadState.Queued
            }
            .keys

        val existingCount = activeOrCompletedIds.size
        val safeMaxTracks = maxTracks.coerceAtLeast(0)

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

        val likedIds = likedTracks.mapTo(HashSet()) { it.id }
        val affinityById = affinities.associateBy { it.track.id }

        // Only completed/active AUTO_WIFI tracks can ever be rotated out (MANUAL downloads are untouchable).
        val completedAutoSyncIds = activeOrCompletedIds.filter { it in autoSyncedTrackIds }
        val rankedStaleAutoSyncIds = completedAutoSyncIds.sortedWith(
            compareBy<String> { if (it in likedIds) 1 else 0 }
                .thenBy { affinityById[it]?.positivePlayCount ?: 0 }
                .thenBy { affinityById[it]?.lastPlayedAt ?: 0L },
        )

        // 1. If user lowered maxTracks below existingCount, prune oldest/stalest AUTO_WIFI overflow first.
        val overflowCount = (existingCount - safeMaxTracks).coerceAtLeast(0)
        val overflowPrunes = rankedStaleAutoSyncIds.take(overflowCount)

        if (availableStorageBytes < MIN_FREE_STORAGE_BYTES) {
            return WifiSyncPlan(
                tracksToEnqueue = emptyList(),
                tracksToPrune = overflowPrunes,
                existingOfflineCount = existingCount,
                remainingBudget = (safeMaxTracks - (existingCount - overflowPrunes.size)).coerceAtLeast(0),
                blockedByLowStorage = true,
            )
        }

        val orderedCandidates = buildList {
            addAll(likedTracks)
            addAll(frequentTracks)
            addAll(recentHistory)
        }

        val seenIds = HashSet<String>(activeOrCompletedIds)
        val missingHighPriority = mutableListOf<Track>()
        for (track in orderedCandidates) {
            if (track.id.isBlank() || track.isLocalDeviceTrack) continue
            if (!seenIds.add(track.id)) continue
            missingHighPriority += track
        }

        val effectiveExistingAfterOverflow = existingCount - overflowPrunes.size
        val freeSlots = (safeMaxTracks - effectiveExistingAfterOverflow).coerceAtLeast(0)

        // 2. LRU Rotation: if cap is full (or nearly full) and there are newly Liked / high-play tracks,
        // swap out stale non-liked AUTO_WIFI tracks to make room.
        val desiredCount = minOf(missingHighPriority.size, maxEnqueuePerRun.coerceAtLeast(0))
        val additionalSlotsNeeded = (desiredCount - freeSlots).coerceAtLeast(0)
        val swappableAutoSyncIds = rankedStaleAutoSyncIds
            .drop(overflowPrunes.size)
            .filter { staleId -> staleId !in likedIds }

        val rotationPrunes = mutableListOf<String>()
        if (additionalSlotsNeeded > 0 && swappableAutoSyncIds.isNotEmpty()) {
            // Only rotate stale non-liked AUTO_WIFI tracks for candidates that are Liked or have higher plays
            val eligibleForRotation = missingHighPriority
                .drop(freeSlots)
                .take(additionalSlotsNeeded)
            for ((idx, candidate) in eligibleForRotation.withIndex()) {
                val staleId = swappableAutoSyncIds.getOrNull(idx) ?: break
                val candidateIsLiked = candidate.id in likedIds
                val candidatePlays = affinityById[candidate.id]?.positivePlayCount ?: 0
                val stalePlays = affinityById[staleId]?.positivePlayCount ?: 0
                if (candidateIsLiked || candidatePlays > stalePlays) {
                    rotationPrunes += staleId
                }
            }
        }

        val totalPrunes = (overflowPrunes + rotationPrunes).distinct()
        val effectiveBudget = (safeMaxTracks - (existingCount - totalPrunes.size)).coerceAtLeast(0)
        val enqueueLimit = minOf(effectiveBudget, maxEnqueuePerRun.coerceAtLeast(0))
        val selected = missingHighPriority.take(enqueueLimit)

        return WifiSyncPlan(
            tracksToEnqueue = selected,
            tracksToPrune = totalPrunes,
            existingOfflineCount = existingCount,
            remainingBudget = effectiveBudget,
            blockedByLowStorage = false,
        )
    }
}
