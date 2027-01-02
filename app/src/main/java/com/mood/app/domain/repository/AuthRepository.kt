package com.mood.app.domain.repository

import com.mood.app.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Contract for user authentication state and sign-in/sign-out operations.
 */
interface AuthRepository {
    val currentUser: StateFlow<UserProfile?>

    /** Emits when an active user session drops unexpectedly (e.g., revoked/expired token) rather than manual sign-out. */
    val sessionExpiredEvents: Flow<Unit> get() = emptyFlow()

    suspend fun signInWithEmail(email: String, password: String): Result<UserProfile>

    suspend fun registerWithEmail(
        email: String,
        password: String,
        displayName: String,
    ): Result<UserProfile>

    suspend fun signInWithGoogleIdToken(idToken: String): Result<UserProfile>

    suspend fun sendPasswordResetEmail(email: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("Password reset is not supported"))

    suspend fun deleteAccount(password: String? = null): Result<Unit> =
        Result.failure(UnsupportedOperationException("Account deletion is not supported"))

    suspend fun signOut()
}
