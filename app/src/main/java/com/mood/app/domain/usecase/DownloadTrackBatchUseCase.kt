package com.mood.app.domain.usecase

import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.BatchDownloadResult
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository

/**
 * Shared batch download helper used by both PlaylistDetail and Liked Songs so
 * eligible, not-yet-downloaded tracks are queued idempotently without duplicating loop logic.
 */
class DownloadTrackBatchUseCase(
    private val authRepository: AuthRepository,
    private val downloadTrackUseCase: DownloadTrackUseCase,
) {
    suspend operator fun invoke(
        tracks: List<Track>,
        existingDownloadStates: Map<String, DownloadState>,
    ): BatchDownloadResult {
        if (authRepository.currentUser.value == null) {
            return BatchDownloadResult(
                enqueuedCount = 0,
                alreadyDownloadedOrActiveCount = 0,
                ineligibleCount = 0,
                failedCount = 0,
                requiresSignIn = true,
            )
        }
        var enqueued = 0
        var skippedAlreadyPresent = 0
        var localSkipped = 0
        var ineligible = 0
        var failed = 0

        tracks.distinctBy { it.id }.forEach { track ->
            if (track.isLocalDeviceTrack) {
                localSkipped += 1
                return@forEach
            }
            val currentState = existingDownloadStates[track.id] ?: DownloadState.NotDownloaded
            val isAlreadyStoredOrQueued = currentState is DownloadState.Completed ||
                currentState is DownloadState.Queued ||
                currentState is DownloadState.Downloading
            if (isAlreadyStoredOrQueued) {
                skippedAlreadyPresent += 1
                return@forEach
            }
            if (!track.isDownloadAllowed || track.downloadUrl.isNullOrBlank()) {
                ineligible += 1
                return@forEach
            }
            downloadTrackUseCase(track).fold(
                onSuccess = { enqueued += 1 },
                onFailure = { error ->
                    if (error is AppError.DownloadNotAllowed) {
                        ineligible += 1
                    } else {
                        failed += 1
                    }
                },
            )
        }

        return BatchDownloadResult(
            enqueuedCount = enqueued,
            alreadyDownloadedOrActiveCount = skippedAlreadyPresent,
            ineligibleCount = ineligible,
            failedCount = failed,
            localSkippedCount = localSkipped,
        )
    }
}
