package com.mood.app.domain.usecase

import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository

/**
 * Toggles the liked state of a [Track] for the currently authenticated user.
 */
class ToggleLikeTrackUseCase(
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
) {
    suspend operator fun invoke(track: Track): Result<Boolean> {
        val user = authRepository.currentUser.value
            ?: return Result.failure(AppError.NotAuthenticated)
        return libraryRepository.toggleLike(user.uid, track)
    }
}
