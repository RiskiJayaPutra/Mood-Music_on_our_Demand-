package com.mood.app.data.remote.firebase

import com.mood.app.domain.model.UserProfile
import kotlinx.coroutines.flow.Flow

/**
 * Remote authentication data source abstraction for Firebase Auth and unit testing.
 */
interface AuthDataSource {
    fun currentUserSnapshot(): UserProfile?

    fun observeCurrentUser(): Flow<UserProfile?>

    suspend fun signInWithEmail(email: String, password: String): UserProfile

    suspend fun registerWithEmail(
        email: String,
        password: String,
        displayName: String,
    ): UserProfile

    suspend fun signInWithGoogleIdToken(idToken: String): UserProfile

    suspend fun sendPasswordResetEmail(email: String) {
        throw UnsupportedOperationException("Password reset is not supported")
    }

    suspend fun deleteAccount(reauthPassword: String? = null) {
        throw UnsupportedOperationException("Account deletion is not supported")
    }

    suspend fun signOut()
}
