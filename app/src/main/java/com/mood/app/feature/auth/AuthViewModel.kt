package com.mood.app.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AuthMode {
    LOGIN,
    REGISTER,
}

enum class AuthLoadingSource {
    EMAIL,
    GOOGLE,
}

data class AuthUiState(
    val mode: AuthMode = AuthMode.LOGIN,
    val email: String = "",
    val password: String = "",
    val displayName: String = "",
    val isLoading: Boolean = false,
    val loadingSource: AuthLoadingSource? = null,
    val errorMessage: String? = null,
    val displayNameError: String? = null,
    val emailError: String? = null,
    val passwordError: String? = null,
    val showResetPasswordDialog: Boolean = false,
    val resetEmailInput: String = "",
    val resetEmailError: String? = null,
    val isSendingReset: Boolean = false,
    val resetSuccessMessage: String? = null,
)

/** Manages Login, Registration, Password Reset, and Google Sign-In state for [AuthScreen]. */
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authRepository: AuthRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()
    private var authJob: Job? = null
    private var resetJob: Job? = null

    fun setMode(mode: AuthMode) {
        _uiState.update {
            it.copy(
                mode = mode,
                errorMessage = null,
                displayNameError = null,
                emailError = null,
                passwordError = null,
                resetSuccessMessage = null,
            )
        }
    }

    fun onEmailChange(email: String) {
        _uiState.update {
            it.copy(
                email = email,
                errorMessage = null,
                emailError = null,
                resetSuccessMessage = null,
            )
        }
    }

    fun onPasswordChange(password: String) {
        _uiState.update {
            it.copy(
                password = password,
                errorMessage = null,
                passwordError = null,
            )
        }
    }

    fun onDisplayNameChange(displayName: String) {
        _uiState.update {
            it.copy(
                displayName = displayName,
                errorMessage = null,
                displayNameError = null,
            )
        }
    }

    fun clearError() {
        _uiState.update {
            it.copy(
                errorMessage = null,
                displayNameError = null,
                emailError = null,
                passwordError = null,
            )
        }
    }

    fun resetForm() {
        _uiState.value = AuthUiState()
    }

    fun openResetPasswordDialog() {
        val currentEmail = _uiState.value.email.trim()
        _uiState.update {
            it.copy(
                showResetPasswordDialog = true,
                resetEmailInput = currentEmail,
                resetEmailError = null,
                resetSuccessMessage = null,
            )
        }
    }

    fun dismissResetPasswordDialog() {
        if (_uiState.value.isSendingReset) return
        _uiState.update {
            it.copy(
                showResetPasswordDialog = false,
                resetEmailError = null,
            )
        }
    }

    fun onResetEmailChange(email: String) {
        _uiState.update { it.copy(resetEmailInput = email, resetEmailError = null) }
    }

    fun submitPasswordReset() {
        val current = _uiState.value
        if (current.isSendingReset || resetJob?.isActive == true) return
        val trimmedEmail = current.resetEmailInput.trim()
        val validationError = when {
            trimmedEmail.isBlank() -> "Masukkan alamat emailmu dulu."
            !isValidEmail(trimmedEmail) -> "Format alamat email belum valid."
            else -> null
        }
        if (validationError != null) {
            _uiState.update { it.copy(resetEmailError = validationError) }
            return
        }

        resetJob?.cancel()
        resetJob = viewModelScope.launch {
            _uiState.update { it.copy(isSendingReset = true, resetEmailError = null) }
            try {
                authRepository.sendPasswordResetEmail(trimmedEmail).fold(
                    onSuccess = {
                        _uiState.update {
                            it.copy(
                                isSendingReset = false,
                                showResetPasswordDialog = false,
                                resetEmailError = null,
                                email = trimmedEmail,
                                resetSuccessMessage = "Tautan atur ulang kata sandi sudah dikirim ke $trimmedEmail. Cek kotak masuk atau folder spam.",
                            )
                        }
                    },
                    onFailure = { error ->
                        _uiState.update {
                            it.copy(
                                isSendingReset = false,
                                resetEmailError = error.toReadableMessage(),
                            )
                        }
                    },
                )
            } finally {
                if (_uiState.value.isSendingReset) {
                    _uiState.update { it.copy(isSendingReset = false) }
                }
            }
        }
    }

    fun setGoogleLoading(loading: Boolean) {
        _uiState.update {
            it.copy(
                isLoading = loading,
                loadingSource = if (loading) AuthLoadingSource.GOOGLE else null,
                errorMessage = null,
            )
        }
    }

    fun onGoogleSignInError(message: String) {
        _uiState.update {
            it.copy(
                isLoading = false,
                loadingSource = null,
                errorMessage = message,
            )
        }
    }

    fun submitEmailAuth() {
        val current = _uiState.value
        if (current.isLoading || authJob?.isActive == true) return
        val trimmedEmail = current.email.trim()
        val trimmedName = current.displayName.trim()

        val displayNameErr = if (current.mode == AuthMode.REGISTER && trimmedName.isBlank()) {
            "Masukkan nama tampilanmu."
        } else {
            null
        }
        val emailErr = when {
            trimmedEmail.isBlank() -> "Masukkan alamat emailmu."
            !isValidEmail(trimmedEmail) -> "Format alamat email belum valid."
            else -> null
        }
        val passwordErr = if (current.password.length < MIN_PASSWORD_LENGTH) {
            "Kata sandi minimal $MIN_PASSWORD_LENGTH karakter."
        } else {
            null
        }

        val firstError = emailErr ?: passwordErr ?: displayNameErr
        if (firstError != null) {
            _uiState.update {
                it.copy(
                    displayNameError = displayNameErr,
                    emailError = emailErr,
                    passwordError = passwordErr,
                    errorMessage = firstError,
                    isLoading = false,
                    loadingSource = null,
                )
            }
            return
        }

        authJob?.cancel()
        authJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingSource = AuthLoadingSource.EMAIL,
                    errorMessage = null,
                    displayNameError = null,
                    emailError = null,
                    passwordError = null,
                    resetSuccessMessage = null,
                )
            }
            try {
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
                        _uiState.value = AuthUiState()
                    },
                    onFailure = { error ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                loadingSource = null,
                                errorMessage = error.toReadableMessage(),
                            )
                        }
                    },
                )
            } finally {
                if (_uiState.value.isLoading) {
                    _uiState.update { it.copy(isLoading = false, loadingSource = null) }
                }
            }
        }
    }

    fun signInWithGoogleIdToken(idToken: String) {
        if (authJob?.isActive == true) return
        if (idToken.isBlank()) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    loadingSource = null,
                    errorMessage = "Login dengan Google belum selesai. Coba lagi.",
                )
            }
            return
        }
        authJob?.cancel()
        authJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    loadingSource = AuthLoadingSource.GOOGLE,
                    errorMessage = null,
                    displayNameError = null,
                    emailError = null,
                    passwordError = null,
                    resetSuccessMessage = null,
                )
            }
            try {
                authRepository.signInWithGoogleIdToken(idToken).fold(
                    onSuccess = {
                        _uiState.value = AuthUiState()
                    },
                    onFailure = { error ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                loadingSource = null,
                                errorMessage = error.toReadableMessage(),
                            )
                        }
                    },
                )
            } finally {
                if (_uiState.value.isLoading) {
                    _uiState.update { it.copy(isLoading = false, loadingSource = null) }
                }
            }
        }
    }

    private fun isValidEmail(email: String): Boolean {
        val atIndex = email.indexOf('@')
        if (atIndex <= 0 || atIndex >= email.lastIndex) return false
        val domain = email.substring(atIndex + 1)
        val dotIndex = domain.lastIndexOf('.')
        return dotIndex > 0 && dotIndex < domain.lastIndex && !email.any { it.isWhitespace() }
    }

    private companion object {
        const val MIN_PASSWORD_LENGTH = 6
    }
}
