package com.mood.app.domain.repository

import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * Contract for user-scoped offline audio downloads and state observation.
 */
interface DownloadRepository {
    fun observeDownloadStates(userId: String): Flow<Map<String, DownloadState>>

    fun observeDownloadedTracks(userId: String): Flow<List<Track>>

    suspend fun enqueueDownload(userId: String, track: Track): Result<Unit>

    suspend fun removeDownload(userId: String, trackId: String): Result<Unit>
}
