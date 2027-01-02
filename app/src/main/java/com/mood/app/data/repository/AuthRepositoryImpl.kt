package com.mood.app.data.repository

import android.util.Log
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.mood.app.data.remote.firebase.AuthDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Coordinates tearing down active remote sync listeners when the user signs out.
 */
interface RemoteSyncSession {
    suspend fun detachRemoteListeners()
}

/**
 * [AuthRepository] implementation delegating to [AuthDataSource] and detaching active Firestore
 * sync listeners on sign-out without wiping uid-partitioned local Room data.
 */
@Singleton
class AuthRepositoryImpl @Inject constructor(
    private val authDataSource: AuthDataSource,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
    private val remoteSyncSession: RemoteSyncSession? = null,
) : AuthRepository {

    private val _currentUser = MutableStateFlow(authDataSource.currentUserSnapshot())
    override val currentUser: StateFlow<UserProfile?> = _currentUser.asStateFlow()

    private val _sessionExpiredEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val sessionExpiredEvents: Flow<Unit> = _sessionExpiredEvents.asSharedFlow()

    @Volatile
    private var intentionalSignOut = false

    init {
        applicationScope.launch {
            authDataSource.observeCurrentUser()
                .distinctUntilChanged()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    Log.w(TAG, "Auth state observation failed", throwable)
                }
                .collect { user ->
                    val previousUser = _currentUser.value
                    _currentUser.value = user
                    if (user != null) {
                        intentionalSignOut = false
                    } else if (previousUser != null) {
                        if (intentionalSignOut) {
                            intentionalSignOut = false
                        } else {
                            _sessionExpiredEvents.tryEmit(Unit)
                        }
                    }
                }
        }
    }

    override suspend fun signInWithEmail(email: String, password: String): Result<UserProfile> =
        safeAuthCall {
            intentionalSignOut = false
            val user = authDataSource.signInWithEmail(email, password)
            _currentUser.value = user
            user
        }

    override suspend fun registerWithEmail(
        email: String,
        password: String,
        displayName: String,
    ): Result<UserProfile> = safeAuthCall {
        intentionalSignOut = false
        val user = authDataSource.registerWithEmail(email, password, displayName)
        _currentUser.value = user
        user
    }

    override suspend fun signInWithGoogleIdToken(idToken: String): Result<UserProfile> =
        safeAuthCall {
            intentionalSignOut = false
            val user = authDataSource.signInWithGoogleIdToken(idToken)
            _currentUser.value = user
            user
        }

    override suspend fun sendPasswordResetEmail(email: String): Result<Unit> =
        safeAuthCall {
            authDataSource.sendPasswordResetEmail(email)
        }

    override suspend fun deleteAccount(password: String?): Result<Unit> =
        safeAuthCall {
            intentionalSignOut = true
            try {
                remoteSyncSession?.detachRemoteListeners()
                authDataSource.deleteAccount(password)
                _currentUser.value = null
            } catch (t: Throwable) {
                if (_currentUser.value != null) {
                    intentionalSignOut = false
                }
                throw t
            }
        }

    override suspend fun signOut() {
        intentionalSignOut = true
        remoteSyncSession?.detachRemoteListeners()
        authDataSource.signOut()
        _currentUser.value = null
    }

    private inline fun <T> safeAuthCall(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    private fun mapError(throwable: Throwable): AppError {
        return when (throwable) {
            is AppError -> throwable
            is FirebaseNetworkException, is IOException -> AppError.NetworkError(throwable)
            is FirebaseAuthWeakPasswordException -> AppError.UnknownError(
                IllegalStateException("Kata sandi terlalu lemah. Gunakan minimal 6 karakter.", throwable),
            )
            is FirebaseAuthUserCollisionException -> AppError.UnknownError(
                IllegalStateException("Email ini sudah terdaftar. Silakan masuk atau gunakan email lain.", throwable),
            )
            is FirebaseAuthInvalidUserException -> AppError.UnknownError(
                IllegalStateException("Akun dengan email ini tidak ditemukan.", throwable),
            )
            is FirebaseAuthInvalidCredentialsException -> AppError.UnknownError(
                IllegalStateException("Email atau kata sandi kurang tepat. Coba periksa lagi.", throwable),
            )
            is FirebaseAuthRecentLoginRequiredException -> AppError.UnknownError(
                IllegalStateException(
                    "Demi keamanan, masukkan kata sandi akunmu atau keluar lalu masuk lagi sebelum menghapus akun.",
                    throwable,
                ),
            )
            is FirebaseTooManyRequestsException -> AppError.UnknownError(
                IllegalStateException("Terlalu banyak percobaan. Tunggu sebentar lalu coba lagi.", throwable),
            )
            else -> AppError.UnknownError(throwable)
        }
    }

    private companion object {
        const val TAG = "AuthRepositoryImpl"
    }
}
