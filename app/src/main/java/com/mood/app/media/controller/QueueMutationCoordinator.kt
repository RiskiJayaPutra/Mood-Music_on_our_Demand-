package com.mood.app.media.controller

import androidx.media3.common.Player
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator

/**
 * Pure & Media3-synchronized queue mutation coordinator extracted from [PlayerControllerManager].
 * Encapsulates Play Next insertion, Append, Reorder, Remove, Tail replacement, and cross-channel
 * core-title deduplication when appending autoplay recommendations.
 */
internal object QueueMutationCoordinator {

    private val DASH_SEPARATOR_REGEX = Regex("\\s+[-–—]\\s+")

    data class MoveOutcome(
        val updatedQueue: List<Track>,
        val newCurrentIndex: Int,
    )

    data class RemoveOutcome(
        val updatedQueue: List<Track>,
        val newCurrentIndex: Int,
        val removedCurrent: Boolean,
    )

    inline fun insertPlayNext(
        player: Player,
        activeQueue: List<Track>,
        currentIndexFallback: Int,
        track: Track,
        autoAppendedTrackIds: MutableSet<String>,
        smartInjectedTrackIds: MutableSet<String>,
        userQueuedTrackIds: MutableSet<String> = mutableSetOf(),
        withRebuildGuard: (() -> Unit) -> Unit,
    ): List<Track> {
        if (activeQueue.isEmpty()) {
            userQueuedTrackIds += track.id
            autoAppendedTrackIds -= track.id
            smartInjectedTrackIds -= track.id
            withRebuildGuard {
                player.addMediaItem(0, track.toMediaItem())
            }
            return listOf(track)
        }
        val currentIndex = player.currentMediaItemIndex
            .takeIf { it in activeQueue.indices }
            ?: currentIndexFallback.coerceIn(0, activeQueue.lastIndex)
        val mutableQueue = activeQueue.toMutableList()
        val removedAutoIndices = removeUpcomingAutoOrSmartDuplicates(
            mutableQueue = mutableQueue,
            currentIndex = currentIndex,
            trackId = track.id,
            autoAppendedTrackIds = autoAppendedTrackIds,
            smartInjectedTrackIds = smartInjectedTrackIds,
        )
        val insertIndex = (currentIndex + 1).coerceAtMost(mutableQueue.size)
        mutableQueue.add(insertIndex, track)
        withRebuildGuard {
            removedAutoIndices.forEach { idx -> player.removeMediaItem(idx) }
            player.addMediaItem(insertIndex, track.toMediaItem())
        }
        userQueuedTrackIds += track.id
        autoAppendedTrackIds -= track.id
        smartInjectedTrackIds -= track.id
        return mutableQueue
    }

    inline fun appendTrack(
        player: Player,
        activeQueue: List<Track>,
        track: Track,
        autoAppendedTrackIds: MutableSet<String>,
        smartInjectedTrackIds: MutableSet<String>,
        currentIndexFallback: Int = 0,
        userQueuedTrackIds: MutableSet<String> = mutableSetOf(),
        withRebuildGuard: (() -> Unit) -> Unit,
    ): List<Track> {
        if (activeQueue.isEmpty()) {
            userQueuedTrackIds += track.id
            autoAppendedTrackIds -= track.id
            smartInjectedTrackIds -= track.id
            withRebuildGuard {
                player.addMediaItem(0, track.toMediaItem())
            }
            return listOf(track)
        }
        val currentIndex = player.currentMediaItemIndex
            .takeIf { it in activeQueue.indices }
            ?: currentIndexFallback.coerceIn(0, activeQueue.lastIndex)
        val mutableQueue = activeQueue.toMutableList()
        val removedAutoIndices = removeUpcomingAutoOrSmartDuplicates(
            mutableQueue = mutableQueue,
            currentIndex = currentIndex,
            trackId = track.id,
            autoAppendedTrackIds = autoAppendedTrackIds,
            smartInjectedTrackIds = smartInjectedTrackIds,
        )
        var insertIndex = (currentIndex + 1).coerceAtMost(mutableQueue.size)
        while (insertIndex < mutableQueue.size && mutableQueue[insertIndex].id in userQueuedTrackIds) {
            insertIndex++
        }
        mutableQueue.add(insertIndex, track)
        withRebuildGuard {
            removedAutoIndices.forEach { idx -> player.removeMediaItem(idx) }
            player.addMediaItem(insertIndex, track.toMediaItem())
        }
        userQueuedTrackIds += track.id
        autoAppendedTrackIds -= track.id
        smartInjectedTrackIds -= track.id
        return mutableQueue
    }

    inline fun moveItem(
        player: Player,
        activeQueue: List<Track>,
        fromIndex: Int,
        toIndex: Int,
        oldCurrentIndex: Int,
        autoAppendedTrackIds: MutableSet<String>,
        smartInjectedTrackIds: MutableSet<String>,
        userQueuedTrackIds: MutableSet<String> = mutableSetOf(),
        withRebuildGuard: (() -> Unit) -> Unit,
    ): MoveOutcome {
        withRebuildGuard {
            player.moveMediaItem(fromIndex, toIndex)
        }
        val updatedQueue = activeQueue.toMutableList()
        val moved = updatedQueue.removeAt(fromIndex)
        val wasUserQueued = moved.id in userQueuedTrackIds
        autoAppendedTrackIds -= moved.id
        smartInjectedTrackIds -= moved.id
        updatedQueue.add(toIndex, moved)
        val newIndex = when {
            oldCurrentIndex == fromIndex -> toIndex
            fromIndex < oldCurrentIndex && toIndex >= oldCurrentIndex -> oldCurrentIndex - 1
            fromIndex > oldCurrentIndex && toIndex <= oldCurrentIndex -> oldCurrentIndex + 1
            else -> oldCurrentIndex
        }.coerceIn(0, updatedQueue.lastIndex)
        if (toIndex <= newIndex) {
            userQueuedTrackIds -= moved.id
        } else {
            val allPrecedingUpcomingAreUserQueued =
                ((newIndex + 1) until toIndex).all { idx -> updatedQueue[idx].id in userQueuedTrackIds }
            val hasFollowingUserQueued =
                (toIndex + 1) in updatedQueue.indices && updatedQueue[toIndex + 1].id in userQueuedTrackIds
            val inContiguousUserZone = allPrecedingUpcomingAreUserQueued && when {
                toIndex == newIndex + 1 -> wasUserQueued || hasFollowingUserQueued || fromIndex > newIndex
                else -> wasUserQueued || hasFollowingUserQueued
            }
            if (inContiguousUserZone) {
                userQueuedTrackIds += moved.id
            } else {
                userQueuedTrackIds -= moved.id
            }
        }
        pruneConsumedUserQueuedIds(
            activeQueue = updatedQueue,
            currentIndex = newIndex,
            userQueuedTrackIds = userQueuedTrackIds,
        )
        return MoveOutcome(updatedQueue = updatedQueue, newCurrentIndex = newIndex)
    }

    fun pruneConsumedUserQueuedIds(
        activeQueue: List<Track>,
        currentIndex: Int,
        userQueuedTrackIds: MutableSet<String>,
    ) {
        if (userQueuedTrackIds.isEmpty()) return
        if (activeQueue.isEmpty()) {
            userQueuedTrackIds.clear()
            return
        }
        val upcomingIds = activeQueue
            .drop((currentIndex + 1).coerceAtLeast(0))
            .mapTo(HashSet()) { it.id }
        userQueuedTrackIds.retainAll(upcomingIds)
    }

    @PublishedApi
    internal fun removeUpcomingAutoOrSmartDuplicates(
        mutableQueue: MutableList<Track>,
        currentIndex: Int,
        trackId: String,
        autoAppendedTrackIds: Set<String>,
        smartInjectedTrackIds: Set<String>,
    ): List<Int> {
        val removedIndices = mutableListOf<Int>()
        for (idx in mutableQueue.lastIndex downTo (currentIndex + 1)) {
            val candidateId = mutableQueue[idx].id
            if (candidateId == trackId &&
                (candidateId in autoAppendedTrackIds || candidateId in smartInjectedTrackIds)
            ) {
                mutableQueue.removeAt(idx)
                removedIndices += idx
            }
        }
        return removedIndices
    }

    inline fun removeItem(
        player: Player,
        activeQueue: List<Track>,
        index: Int,
        oldCurrentIndex: Int,
        withRebuildGuard: (() -> Unit) -> Unit,
    ): RemoveOutcome {
        withRebuildGuard {
            player.removeMediaItem(index)
        }
        val updatedQueue = activeQueue.toMutableList().apply { removeAt(index) }
        val removedCurrent = index == oldCurrentIndex
        val fallbackIndex = when {
            index < oldCurrentIndex -> oldCurrentIndex - 1
            removedCurrent -> oldCurrentIndex.coerceAtMost(updatedQueue.lastIndex)
            else -> oldCurrentIndex
        }.coerceIn(0, updatedQueue.lastIndex)
        val newIndex = if (player.mediaItemCount == updatedQueue.size &&
            player.currentMediaItemIndex in updatedQueue.indices
        ) {
            player.currentMediaItemIndex
        } else {
            fallbackIndex
        }
        return RemoveOutcome(
            updatedQueue = updatedQueue,
            newCurrentIndex = newIndex,
            removedCurrent = removedCurrent,
        )
    }

    inline fun replaceQueueTail(
        player: Player?,
        oldQueueSize: Int,
        currentIndex: Int,
        updatedQueue: List<Track>,
        withRebuildGuard: (() -> Unit) -> Unit,
    ) {
        if (player == null || currentIndex !in updatedQueue.indices) return
        val newTail = updatedQueue.drop(currentIndex + 1)
        withRebuildGuard {
            player.replaceMediaItems(
                currentIndex + 1,
                oldQueueSize,
                newTail.map { it.toMediaItem() },
            )
        }
    }

    fun deduplicateTracksForAppend(
        activeQueue: List<Track>,
        newTracks: List<Track>,
    ): List<Track> {
        val existingIds = activeQueue.mapTo(HashSet(activeQueue.size)) { it.id }
        val existingCoreTitles = activeQueue
            .mapNotNull { CoreSongTitleDeduplicator.extractCoreSongTitle(it).takeIf { t -> t.length >= 2 } }
            .toMutableSet()
        val existingCompactCoreTitles = existingCoreTitles
            .mapNotNull { it.replace(" ", "").takeIf { compact -> compact.length >= 4 } }
            .toMutableSet()

        return buildList {
            for (candidate in newTracks) {
                if (!existingIds.add(candidate.id)) continue
                if (CoreSongTitleDeduplicator.matchesAnyCoreTitle(candidate, existingCoreTitles)) continue
                val compactCandidates = compactCoreTitleCandidates(candidate)
                if (compactCandidates.any { it in existingCompactCoreTitles }) continue

                CoreSongTitleDeduplicator.extractCoreSongTitle(candidate)
                    .takeIf { it.length >= 2 }
                    ?.let { core ->
                        existingCoreTitles += core
                        core.replace(" ", "").takeIf { it.length >= 4 }?.let { existingCompactCoreTitles += it }
                    }
                add(candidate)
            }
        }
    }

    private fun compactCoreTitleCandidates(track: Track): List<String> = buildList {
        val primary = CoreSongTitleDeduplicator.extractCoreSongTitle(track).replace(" ", "")
        if (primary.length >= 4) add(primary)
        val segments = track.title.split(DASH_SEPARATOR_REGEX)
        if (segments.size >= 2) {
            for (segment in segments) {
                val segCore = CoreSongTitleDeduplicator.extractCoreSongTitle(segment, "").replace(" ", "")
                if (segCore.length >= 4) add(segCore)
            }
        }
    }
}
