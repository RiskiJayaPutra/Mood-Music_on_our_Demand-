package com.mood.app.media.controller

import android.os.SystemClock
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.media.audio.PlaybackAudioCoordinator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns sleep-timer countdown, end-of-track monitoring, cosine fade-out coordination,
 * and cancellation lifecycle so [PlayerControllerManager] remains modular and testable.
 */
class SleepTimerController(
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val audioCoordinator: PlaybackAudioCoordinator? = null,
    private val snapshotProvider: () -> PlaybackTimingSnapshot,
    private val onPauseRequested: suspend () -> Boolean,
    private val onStateChanged: (SleepTimerState) -> Unit = {},
    private val fadeWindowMs: Long = PlaybackAudioCoordinator.SLEEP_FADE_WINDOW_MS,
    private val countdownTickMs: Long = DEFAULT_COUNTDOWN_TICK_MS,
    private val endOfTrackPollMs: Long = DEFAULT_END_OF_TRACK_POLL_MS,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) {
    data class PlaybackTimingSnapshot(
        val currentTrack: Track?,
        val isPlaying: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val playbackSpeed: Float = 1f,
    )

    private val _state = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    private var sleepTimerJob: Job? = null
    private var timerGeneration: Long = 0L

    fun setSleepTimerMinutes(minutes: Int) {
        if (minutes <= 0) {
            cancelSleepTimer(resetGain = true)
            return
        }
        setSleepTimerDurationMs(minutes * 60_000L)
    }

    internal fun setSleepTimerDurationMs(totalMs: Long) {
        if (totalMs <= 0L) {
            cancelSleepTimer(resetGain = true)
            return
        }
        cancelSleepTimer(resetGain = true)
        val myGeneration = ++timerGeneration
        val deadlineMs = nowMs() + totalMs
        updateState(SleepTimerState.Countdown(remainingMs = totalMs, totalDurationMs = totalMs))
        sleepTimerJob = scope.launch(mainDispatcher) {
            var remainingMs = totalMs
            var stoppedPlayback = false
            try {
                while (remainingMs > fadeWindowMs) {
                    updateState(
                        SleepTimerState.Countdown(
                            remainingMs = remainingMs,
                            totalDurationMs = totalMs,
                        ),
                    )
                    val stepMs = minOf(countdownTickMs, remainingMs - fadeWindowMs)
                    val beforeDelayMs = nowMs()
                    delay(stepMs)
                    val afterDelayMs = nowMs()
                    val wallRemainingMs = (deadlineMs - afterDelayMs).coerceAtLeast(0L)
                    val stepRemainingMs = (remainingMs - stepMs).coerceAtLeast(0L)
                    remainingMs = if (afterDelayMs > beforeDelayMs) {
                        wallRemainingMs
                    } else {
                        minOf(wallRemainingMs, stepRemainingMs)
                    }
                }
                updateState(
                    SleepTimerState.Countdown(
                        remainingMs = remainingMs.coerceAtLeast(0L),
                        totalDurationMs = totalMs,
                    ),
                )
                stoppedPlayback = executeFadeAndPause(availableWindowMs = remainingMs)
            } finally {
                if (timerGeneration == myGeneration) {
                    if (!stoppedPlayback) {
                        audioCoordinator?.resetSleepFadeGain()
                    }
                    updateState(SleepTimerState.Off)
                }
            }
        }
    }

    fun setSleepTimerEndOfTrack() {
        val currentTrack = snapshotProvider().currentTrack ?: return
        cancelSleepTimer(resetGain = true)
        val myGeneration = ++timerGeneration
        updateState(
            SleepTimerState.EndOfTrack(
                trackId = currentTrack.id,
                trackTitle = currentTrack.title,
            ),
        )
        sleepTimerJob = scope.launch(mainDispatcher) {
            var stoppedPlayback = false
            try {
                while (isActive) {
                    val activeTimer = _state.value as? SleepTimerState.EndOfTrack ?: break
                    val snapshot = snapshotProvider()
                    if (snapshot.currentTrack?.id != activeTimer.trackId) break
                    val remainingWallMs = computeRemainingWallMs(
                        durationMs = snapshot.durationMs,
                        positionMs = snapshot.positionMs,
                        speed = snapshot.playbackSpeed,
                    )
                    if (snapshot.isPlaying && remainingWallMs <= fadeWindowMs) {
                        stoppedPlayback = executeFadeAndPause(availableWindowMs = remainingWallMs)
                        break
                    }
                    delay(endOfTrackPollMs)
                }
            } finally {
                if (timerGeneration == myGeneration) {
                    if (!stoppedPlayback) {
                        audioCoordinator?.resetSleepFadeGain()
                    }
                    updateState(SleepTimerState.Off)
                }
            }
        }
    }

    fun cancelSleepTimer(resetGain: Boolean = true) {
        timerGeneration += 1L
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        if (resetGain) {
            audioCoordinator?.resetSleepFadeGain()
        }
        updateState(SleepTimerState.Off)
    }

    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (!playWhenReady && (audioCoordinator?.sleepFadeGain ?: 1f) < 1f) {
            audioCoordinator?.resetSleepFadeGain()
        }
    }

    /**
     * Handles `Player.STATE_ENDED`. Returns `true` if an End-of-Track timer was active and consumed
     * the end event (signaling caller to suppress autoplay recommendations).
     */
    fun onPlaybackEnded(): Boolean {
        if (_state.value is SleepTimerState.EndOfTrack) {
            cancelSleepTimer(resetGain = true)
            return true
        }
        return false
    }

    fun onMediaItemTransition(
        previousTrack: Track?,
        nextTrack: Track?,
        completedNaturally: Boolean,
        pausePlayer: () -> Unit,
    ) {
        val endOfTrackTimer = _state.value as? SleepTimerState.EndOfTrack ?: return
        if (previousTrack != null && nextTrack?.id != previousTrack.id) {
            if (completedNaturally && endOfTrackTimer.trackId == previousTrack.id) {
                pausePlayer()
            }
            cancelSleepTimer(resetGain = true)
        }
    }

    fun onSeekDuringActiveTimer(
        positionMs: Long,
        durationMs: Long,
        speed: Float,
    ) {
        if (_state.value is SleepTimerState.EndOfTrack && (audioCoordinator?.sleepFadeGain ?: 1f) < 1f) {
            val remainingWallMs = computeRemainingWallMs(
                durationMs = durationMs,
                positionMs = positionMs,
                speed = speed,
            )
            if (remainingWallMs > fadeWindowMs) {
                setSleepTimerEndOfTrack()
            }
        }
    }

    fun onQueueReplaced() {
        if (_state.value is SleepTimerState.EndOfTrack) {
            cancelSleepTimer(resetGain = true)
        } else {
            audioCoordinator?.resetSleepFadeGain()
        }
    }

    private suspend fun executeFadeAndPause(availableWindowMs: Long): Boolean {
        val safeWindow = availableWindowMs.coerceAtLeast(0L)
        if (audioCoordinator != null) {
            audioCoordinator.fadeOutAndHoldTail(totalWindowMs = safeWindow)
        } else if (safeWindow > 0L) {
            delay(safeWindow)
        }
        var stopped = false
        try {
            stopped = onPauseRequested()
        } finally {
            // Only reset gain immediately if pause did NOT dispatch (e.g. cancelled/disconnected).
            // When pause dispatched, onPlayWhenReadyChanged(false) resets sleepFadeGain AFTER
            // ExoPlayer actually pauses, preventing an audible volume swell right before silence.
            if (!stopped) {
                audioCoordinator?.resetSleepFadeGain()
            }
        }
        return stopped
    }

    private fun updateState(newState: SleepTimerState) {
        _state.value = newState
        audioCoordinator?.updateSleepTimerState(newState)
        onStateChanged(newState)
    }

    private fun computeRemainingWallMs(
        durationMs: Long,
        positionMs: Long,
        speed: Float,
    ): Long {
        if (durationMs <= 0L) return Long.MAX_VALUE
        val safeSpeed = speed.coerceAtLeast(0.1f)
        val remainingMediaMs = (durationMs - positionMs.coerceAtLeast(0L)).coerceAtLeast(0L)
        return (remainingMediaMs / safeSpeed).toLong()
    }

    companion object {
        private const val DEFAULT_COUNTDOWN_TICK_MS = 1_000L
        private const val DEFAULT_END_OF_TRACK_POLL_MS = 250L
    }
}
