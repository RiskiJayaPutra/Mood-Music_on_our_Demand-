package com.mood.app.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AuthMode {
    LOGIN,
    REGISTER,
}

data class AuthUiState(
    val mode: AuthMode = AuthMode.LOGIN,
    val email: String = "",
    val password: String = "",
    val displayName: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

/** Manages Login, Registration, and Google Sign-In state for [AuthScreen]. */
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authRepository: AuthRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    fun setMode(mode: AuthMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null) }
    }

    fun onEmailChange(email: String) {
        _uiState.update { it.copy(email = email, errorMessage = null) }
    }

    fun onPasswordChange(password: String) {
        _uiState.update { it.copy(password = password, errorMessage = null) }
    }

    fun onDisplayNameChange(displayName: String) {
        _uiState.update { it.copy(displayName = displayName, errorMessage = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun setGoogleLoading(loading: Boolean) {
        _uiState.update { it.copy(isLoading = loading, errorMessage = null) }
    }

    fun onGoogleSignInError(message: String) {
        _uiState.update { it.copy(isLoading = false, errorMessage = message) }
    }

    fun submitEmailAuth() {
        val current = _uiState.value
        val trimmedEmail = current.email.trim()
        val trimmedName = current.displayName.trim()

        val validationError = when {
            trimmedEmail.isBlank() -> "Please enter your email address."
            !trimmedEmail.contains("@") || !trimmedEmail.contains(".") ->
                "Please enter a valid email address."
            current.password.length < MIN_PASSWORD_LENGTH ->
                "Password must be at least $MIN_PASSWORD_LENGTH characters."
            current.mode == AuthMode.REGISTER && trimmedName.isBlank() ->
                "Please enter a display name."
            else -> null
        }

        if (validationError != null) {
            _uiState.update { it.copy(errorMessage = validationError, isLoading = false) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val result = when (current.mode) {
                AuthMode.LOGIN -> authRepository.signInWithEmail(trimmedEmail, current.password)
                AuthMode.REGISTER -> authRepository.registerWithEmail(
                    email = trimmedEmail,
                    password = current.password,
                    displayName = trimmedName,
                )
            }
            result.fold(
                onSuccess = {
                    _uiState.update { it.copy(isLoading = false, errorMessage = null) }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(isLoading = false, errorMessage = error.toReadableMessage())
                    }
                },
            )
        }
    }

    fun signInWithGoogleIdToken(idToken: String) {
        if (idToken.isBlank()) {
            _uiState.update {
                it.copy(isLoading = false, errorMessage = "Google Sign-In returned an empty token.")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            authRepository.signInWithGoogleIdToken(idToken).fold(
                onSuccess = {
                    _uiState.update { it.copy(isLoading = false, errorMessage = null) }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(isLoading = false, errorMessage = error.toReadableMessage())
                    }
                },
            )
        }
    }

    private companion object {
        const val MIN_PASSWORD_LENGTH = 6
    }
}
