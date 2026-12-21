package com.mood.app.domain.repository

import com.mood.app.domain.model.ActiveDownloadItem
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Contract for user-scoped offline audio downloads and state observation.
 */
interface DownloadRepository {
    fun observeDownloadStates(userId: String): Flow<Map<String, DownloadState>>

    fun observeDownloadedTracks(userId: String): Flow<List<Track>>

    fun observeActiveDownloads(userId: String): Flow<List<ActiveDownloadItem>> = flowOf(emptyList())

    fun observeDownloadedSizes(userId: String): Flow<Map<String, Long>> = flowOf(emptyMap())

    fun observeAutoSyncedTrackIds(userId: String): Flow<Set<String>> = flowOf(emptySet())

    suspend fun enqueueDownload(userId: String, track: Track): Result<Unit>

    suspend fun enqueueAutoSyncDownload(userId: String, track: Track): Result<Unit> =
        enqueueDownload(userId, track)

    suspend fun removeDownload(userId: String, trackId: String): Result<Unit>
}
