package com.mood.app.domain.repository

import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UpNextTuning
import kotlinx.coroutines.flow.StateFlow

/**
 * Contract for controlling audio playback and persisting per-user playback sessions.
 */
interface PlayerRepository {
    val playbackState: StateFlow<PlaybackState>

    suspend fun playQueue(tracks: List<Track>, startIndex: Int = 0)

    fun togglePlayPause()

    fun seekTo(positionMs: Long)

    fun skipNext()

    fun skipPrevious()

    fun toggleShuffle()

    fun refreshUpNext() {}

    fun setUpNextTuning(tuning: UpNextTuning) {}

    fun cycleRepeatMode()

    fun playNext(track: Track) {}

    fun addToQueue(track: Track) {}

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {}

    fun removeQueueItem(index: Int) {}

    fun clearQueue() {}

    fun setSleepTimerMinutes(minutes: Int) {}

    fun setSleepTimerEndOfTrack() {}

    fun cancelSleepTimer() {}

    suspend fun restoreForUser(userId: String)

    suspend fun stopAndClearOnLogout()
}
