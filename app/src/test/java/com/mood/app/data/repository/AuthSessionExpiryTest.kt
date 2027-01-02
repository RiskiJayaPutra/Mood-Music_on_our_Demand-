package com.mood.app.data.repository

import app.cash.turbine.test
import com.mood.app.data.remote.firebase.AuthDataSource
import com.mood.app.domain.model.UserProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthSessionExpiryTest {

    private class FakeAuthDataSource(initialUser: UserProfile?) : AuthDataSource {
        val state = MutableStateFlow(initialUser)
        override fun currentUserSnapshot(): UserProfile? = state.value
        override fun observeCurrentUser(): Flow<UserProfile?> = state
        override suspend fun signInWithEmail(email: String, password: String): UserProfile {
            val profile = UserProfile(uid = "uid-1", email = email, displayName = "Listener")
            state.value = profile
            return profile
        }
        override suspend fun registerWithEmail(
            email: String,
            password: String,
            displayName: String,
        ): UserProfile {
            val profile = UserProfile(uid = "uid-1", email = email, displayName = displayName)
            state.value = profile
            return profile
        }
        override suspend fun signInWithGoogleIdToken(idToken: String): UserProfile {
            val profile = UserProfile(uid = "uid-google", email = "g@mood.app", displayName = "Google")
            state.value = profile
            return profile
        }
        override suspend fun signOut() {
            state.value = null
        }
    }

    @Test
    fun unexpectedAuthStateDrop_emitsSessionExpiredEvent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repoScope = TestScope(dispatcher)
        val initialUser = UserProfile(uid = "uid-1", email = "a@mood.app", displayName = "Anang")
        val fakeDataSource = FakeAuthDataSource(initialUser)
        val repo = AuthRepositoryImpl(
            authDataSource = fakeDataSource,
            applicationScope = repoScope,
            remoteSyncSession = null,
        )
        repoScope.advanceUntilIdle()

        repo.sessionExpiredEvents.test {
            // Simulate Firebase token revocation / remote session expiration (not manual signOut).
            fakeDataSource.state.value = null
            repoScope.advanceUntilIdle()

            assertEquals(Unit, awaitItem())
            assertNull(repo.currentUser.value)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun manualSignOut_doesNotEmitSessionExpiredEvent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repoScope = TestScope(dispatcher)
        val initialUser = UserProfile(uid = "uid-1", email = "a@mood.app", displayName = "Anang")
        val fakeDataSource = FakeAuthDataSource(initialUser)
        val repo = AuthRepositoryImpl(
            authDataSource = fakeDataSource,
            applicationScope = repoScope,
            remoteSyncSession = null,
        )
        repoScope.advanceUntilIdle()

        repo.sessionExpiredEvents.test {
            repo.signOut()
            repoScope.advanceUntilIdle()

            expectNoEvents()
            assertNull(repo.currentUser.value)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
