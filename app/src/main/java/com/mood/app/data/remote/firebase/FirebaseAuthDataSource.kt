package com.mood.app.data.remote.firebase

import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.UserProfile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.tasks.await

/**
 * [AuthDataSource] backed by Firebase Authentication.
 */
@Singleton
class FirebaseAuthDataSource @Inject constructor(
    private val firebaseAuth: FirebaseAuth,
) : AuthDataSource {

    override fun currentUserSnapshot(): UserProfile? = firebaseAuth.currentUser?.toUserProfile()

    override fun observeCurrentUser(): Flow<UserProfile?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            trySend(auth.currentUser?.toUserProfile())
        }
        firebaseAuth.addAuthStateListener(listener)
        trySend(firebaseAuth.currentUser?.toUserProfile())
        awaitClose { firebaseAuth.removeAuthStateListener(listener) }
    }.distinctUntilChanged()

    override suspend fun signInWithEmail(email: String, password: String): UserProfile {
        val result = firebaseAuth.signInWithEmailAndPassword(email.trim(), password).await()
        return result.user?.toUserProfile() ?: throw AppError.NotAuthenticated
    }

    override suspend fun registerWithEmail(
        email: String,
        password: String,
        displayName: String,
    ): UserProfile {
        val trimmedName = displayName.trim()
        val result = firebaseAuth.createUserWithEmailAndPassword(email.trim(), password).await()
        val user = result.user ?: throw AppError.NotAuthenticated
        if (trimmedName.isNotEmpty()) {
            val profileUpdate = UserProfileChangeRequest.Builder()
                .setDisplayName(trimmedName)
                .build()
            user.updateProfile(profileUpdate).await()
        }
        return UserProfile(
            uid = user.uid,
            email = user.email,
            displayName = trimmedName.ifBlank { user.displayName },
        )
    }

    override suspend fun signInWithGoogleIdToken(idToken: String): UserProfile {
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val result = firebaseAuth.signInWithCredential(credential).await()
        return result.user?.toUserProfile() ?: throw AppError.NotAuthenticated
    }

    override suspend fun sendPasswordResetEmail(email: String) {
        firebaseAuth.sendPasswordResetEmail(email.trim()).await()
    }

    override suspend fun deleteAccount(reauthPassword: String?) {
        val user = firebaseAuth.currentUser ?: throw AppError.NotAuthenticated
        val password = reauthPassword?.takeIf { it.isNotBlank() }
        val email = user.email?.trim()?.takeIf { it.isNotEmpty() }
        if (password != null && email != null) {
            val credential = EmailAuthProvider.getCredential(email, password)
            user.reauthenticate(credential).await()
        }
        user.delete().await()
    }

    override suspend fun signOut() {
        firebaseAuth.signOut()
    }

    private fun FirebaseUser.toUserProfile(): UserProfile = UserProfile(
        uid = uid,
        email = email,
        displayName = displayName,
    )
}
