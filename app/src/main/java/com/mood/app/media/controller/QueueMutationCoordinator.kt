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
        withRebuildGuard: (() -> Unit) -> Unit,
    ): List<Track> {
        val currentIndex = player.currentMediaItemIndex
            .takeIf { it in activeQueue.indices }
            ?: currentIndexFallback.coerceIn(0, activeQueue.lastIndex)
        val insertIndex = (currentIndex + 1).coerceAtMost(activeQueue.size)
        autoAppendedTrackIds -= track.id
        smartInjectedTrackIds -= track.id
        val updatedQueue = activeQueue.toMutableList().apply { add(insertIndex, track) }
        withRebuildGuard {
            player.addMediaItem(insertIndex, track.toMediaItem())
        }
        return updatedQueue
    }

    inline fun appendTrack(
        player: Player,
        activeQueue: List<Track>,
        track: Track,
        autoAppendedTrackIds: MutableSet<String>,
        smartInjectedTrackIds: MutableSet<String>,
        withRebuildGuard: (() -> Unit) -> Unit,
    ): List<Track> {
        autoAppendedTrackIds -= track.id
        smartInjectedTrackIds -= track.id
        val updatedQueue = activeQueue + track
        withRebuildGuard {
            player.addMediaItem(track.toMediaItem())
        }
        return updatedQueue
    }

    inline fun moveItem(
        player: Player,
        activeQueue: List<Track>,
        fromIndex: Int,
        toIndex: Int,
        oldCurrentIndex: Int,
        autoAppendedTrackIds: MutableSet<String>,
        smartInjectedTrackIds: MutableSet<String>,
        withRebuildGuard: (() -> Unit) -> Unit,
    ): MoveOutcome {
        withRebuildGuard {
            player.moveMediaItem(fromIndex, toIndex)
        }
        val updatedQueue = activeQueue.toMutableList().apply {
            val moved = removeAt(fromIndex)
            autoAppendedTrackIds -= moved.id
            smartInjectedTrackIds -= moved.id
            add(toIndex, moved)
        }
        val newIndex = when {
            oldCurrentIndex == fromIndex -> toIndex
            fromIndex < oldCurrentIndex && toIndex >= oldCurrentIndex -> oldCurrentIndex - 1
            fromIndex > oldCurrentIndex && toIndex <= oldCurrentIndex -> oldCurrentIndex + 1
            else -> oldCurrentIndex
        }.coerceIn(0, updatedQueue.lastIndex)
        return MoveOutcome(updatedQueue = updatedQueue, newCurrentIndex = newIndex)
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
