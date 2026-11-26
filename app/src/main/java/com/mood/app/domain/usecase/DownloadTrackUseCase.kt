package com.mood.app.domain.usecase

import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository

/**
 * Validates authentication and track download eligibility before enqueuing an offline download.
 */
class DownloadTrackUseCase(
    private val authRepository: AuthRepository,
    private val downloadRepository: DownloadRepository,
) {
    suspend operator fun invoke(track: Track): Result<Unit> {
        val user = authRepository.currentUser.value
            ?: return Result.failure(AppError.NotAuthenticated)
        if (!track.isDownloadAllowed || track.downloadUrl.isNullOrBlank()) {
            return Result.failure(AppError.DownloadNotAllowed)
        }
        return downloadRepository.enqueueDownload(user.uid, track)
    }
}
