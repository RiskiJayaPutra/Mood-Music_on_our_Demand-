package com.mood.app.data.repository

import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UpNextTuning
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.media.controller.PlayerControllerManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

/**
 * [PlayerRepository] implementation delegating playback control and session persistence to [PlayerControllerManager].
 */
@Singleton
class PlayerRepositoryImpl @Inject constructor(
    private val playerControllerManager: PlayerControllerManager,
) : PlayerRepository {

    override val playbackState: StateFlow<PlaybackState>
        get() = playerControllerManager.playbackState

    override suspend fun playQueue(tracks: List<Track>, startIndex: Int) {
        playerControllerManager.playQueue(tracks, startIndex)
    }

    override fun togglePlayPause() {
        playerControllerManager.togglePlayPause()
    }

    override fun seekTo(positionMs: Long) {
        playerControllerManager.seekTo(positionMs)
    }

    override fun skipNext() {
        playerControllerManager.skipNext()
    }

    override fun skipPrevious() {
        playerControllerManager.skipPrevious()
    }

    override fun toggleShuffle() {
        playerControllerManager.toggleShuffle()
    }

    override fun refreshUpNext() {
        playerControllerManager.refreshUpNext()
    }

    override fun setUpNextTuning(tuning: UpNextTuning) {
        playerControllerManager.setUpNextTuning(tuning)
    }

    override fun cycleRepeatMode() {
        playerControllerManager.cycleRepeatMode()
    }

    override fun playNext(track: Track) {
        playerControllerManager.playNext(track)
    }

    override fun addToQueue(track: Track) {
        playerControllerManager.addToQueue(track)
    }

    override fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        playerControllerManager.moveQueueItem(fromIndex, toIndex)
    }

    override fun removeQueueItem(index: Int) {
        playerControllerManager.removeQueueItem(index)
    }

    override fun clearQueue() {
        playerControllerManager.clearQueue()
    }

    override fun setSleepTimerMinutes(minutes: Int) {
        playerControllerManager.setSleepTimerMinutes(minutes)
    }

    override fun setSleepTimerEndOfTrack() {
        playerControllerManager.setSleepTimerEndOfTrack()
    }

    override fun cancelSleepTimer() {
        playerControllerManager.cancelSleepTimer()
    }

    override suspend fun restoreForUser(userId: String) {
        playerControllerManager.restoreForUser(userId)
    }

    override suspend fun stopAndClearOnLogout() {
        playerControllerManager.stopAndClearOnLogout()
    }
}
