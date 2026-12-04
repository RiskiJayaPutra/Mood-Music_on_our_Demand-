package com.mood.app.media.controller

import androidx.media3.common.Player
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track

/**
 * Pure mapping helpers between Media3 player constants/snapshots and domain [PlaybackState].
 */
object PlaybackStateMapper {

    fun resolveRestoredIndexAndPosition(
        queue: List<Track>,
        savedTrackId: String?,
        savedPositionMs: Long,
        savedTrackDurationMs: Long = 0L,
    ): Pair<Int, Long> {
        if (queue.isEmpty() || savedTrackId.isNullOrBlank()) {
            return -1 to 0L
        }
        val index = queue.indexOfFirst { it.id == savedTrackId }
        if (index < 0) {
            return -1 to 0L
        }
        val trackDurationMs = queue[index].durationSec.coerceAtLeast(0) * 1000L
        val effectiveDurationMs = when {
            savedTrackDurationMs > 0L -> savedTrackDurationMs
            trackDurationMs > 0L -> trackDurationMs
            else -> 0L
        }
        val safePositionMs = if (effectiveDurationMs > 0L) {
            savedPositionMs.coerceIn(0L, effectiveDurationMs)
        } else {
            savedPositionMs.coerceAtLeast(0L)
        }
        return index to safePositionMs
    }

    fun toMedia3RepeatMode(repeatMode: RepeatMode): Int = when (repeatMode) {
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

    fun toDomainRepeatMode(media3RepeatMode: Int): RepeatMode = when (media3RepeatMode) {
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        else -> RepeatMode.OFF
    }

    fun nextRepeatMode(current: RepeatMode): RepeatMode = when (current) {
        RepeatMode.OFF -> RepeatMode.ALL
        RepeatMode.ALL -> RepeatMode.ONE
        RepeatMode.ONE -> RepeatMode.OFF
    }

    fun mapToPlaybackState(
        queue: List<Track>,
        currentMediaId: String?,
        currentMediaItemIndex: Int,
        isPlaying: Boolean,
        playbackState: Int,
        currentPositionMs: Long,
        durationMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: Int,
        sleepTimer: SleepTimerState = SleepTimerState.Off,
        errorMessage: String? = null,
        previousDurationMs: Long = 0L,
    ): PlaybackState {
        val resolvedIndex = when {
            queue.isEmpty() -> -1
            currentMediaItemIndex in queue.indices &&
                (currentMediaId == null || queue[currentMediaItemIndex].id == currentMediaId) ->
                currentMediaItemIndex
            !currentMediaId.isNullOrBlank() ->
                queue.indexOfFirst { it.id == currentMediaId }
            currentMediaItemIndex in queue.indices ->
                currentMediaItemIndex
            else -> -1
        }
        val currentTrack = queue.getOrNull(resolvedIndex)
        val metadataDurationMs = (currentTrack?.durationSec ?: 0).coerceAtLeast(0) * 1000L
        val resolvedDurationMs = when {
            currentTrack == null -> 0L
            durationMs > 0L -> durationMs
            previousDurationMs > 0L -> previousDurationMs
            else -> metadataDurationMs
        }
        val safePositionMs = if (currentTrack == null) {
            0L
        } else {
            currentPositionMs.coerceAtLeast(0L)
        }

        return PlaybackState(
            queue = queue,
            currentIndex = resolvedIndex,
            currentTrack = currentTrack,
            isPlaying = isPlaying,
            isBuffering = playbackState == Player.STATE_BUFFERING,
            positionMs = safePositionMs,
            durationMs = resolvedDurationMs,
            shuffleEnabled = shuffleEnabled,
            repeatMode = toDomainRepeatMode(repeatMode),
            sleepTimer = sleepTimer,
            errorMessage = errorMessage,
        )
    }
}
