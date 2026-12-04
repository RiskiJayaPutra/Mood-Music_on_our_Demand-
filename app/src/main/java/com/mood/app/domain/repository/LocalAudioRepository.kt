package com.mood.app.domain.repository

import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.StateFlow

/**
 * Scans and queries audio tracks stored locally on the Android device (MP3, FLAC, M4A, OGG, WAV).
 */
interface LocalAudioRepository {
    val localTracks: StateFlow<List<Track>>

    fun hasReadAudioPermission(): Boolean

    suspend fun refreshLocalTracks(): Result<List<Track>>

    suspend fun searchLocalTracks(query: String): List<Track>
}
