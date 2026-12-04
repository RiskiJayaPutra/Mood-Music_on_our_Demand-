package com.mood.app.domain.usecase

import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.PlayerRepository

/**
 * Enforces deterministic sign-out teardown ordering:
 * 1. Pause active offline downloads so User A's jobs do not keep running across sign-out.
 * 2. Stop playback, persist final snapshot under User A's UID, and clear active queue.
 * 3. Detach Firestore listeners and clear Firebase Auth session.
 */
class SignOutUseCase(
    private val playerRepository: PlayerRepository,
    private val authRepository: AuthRepository,
    private val pauseDownloads: () -> Unit = {},
) {
    suspend operator fun invoke() {
        runCatching { pauseDownloads() }
        runCatching { playerRepository.stopAndClearOnLogout() }
        authRepository.signOut()
    }
}
