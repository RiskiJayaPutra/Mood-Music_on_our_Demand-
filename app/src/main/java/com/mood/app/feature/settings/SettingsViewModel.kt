package com.mood.app.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val userDisplayName: String? = null,
    val userEmail: String? = null,
    val settings: UserSettings = UserSettings(),
    val storageUsage: StorageUsageSummary = StorageUsageSummary(),
    val isClearingCache: Boolean = false,
)

/**
 * Manages playback, streaming quality, Wi-Fi download, storage inspection, and sign-out on Settings.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val authRepository: AuthRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    init {
        combine(
            authRepository.currentUser,
            settingsRepository.settings,
        ) { user, userSettings ->
            user to userSettings
        }
            .onEach { (user, userSettings) ->
                _uiState.update {
                    it.copy(
                        userDisplayName = user?.displayName,
                        userEmail = user?.email,
                        settings = userSettings,
                    )
                }
            }
            .launchIn(viewModelScope)

        refreshStorageUsage()
    }

    fun refreshStorageUsage() {
        viewModelScope.launch {
            val summary = settingsRepository.getStorageUsage()
            _uiState.update { it.copy(storageUsage = summary) }
        }
    }

    fun setAutoplayEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoplayEnabled(enabled)
        }
    }

    fun setAudioQuality(quality: AudioQualityPreference) {
        viewModelScope.launch {
            settingsRepository.setAudioQuality(quality)
            _events.trySend("Kualitas audio diubah ke ${quality.displayTitle}")
        }
    }

    fun setDownloadOverWifiOnly(wifiOnly: Boolean) {
        viewModelScope.launch {
            settingsRepository.setDownloadOverWifiOnly(wifiOnly)
            _events.trySend(
                if (wifiOnly) "Unduhan hanya lewat Wi-Fi aktif" else "Unduhan lewat data seluler diizinkan",
            )
        }
    }

    fun setLoudnessNormalizationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setLoudnessNormalizationEnabled(enabled)
            _events.trySend(
                if (enabled) "Normalisasi volume diaktifkan" else "Normalisasi volume dimatikan",
            )
        }
    }

    fun setCrossfadeDurationSec(seconds: Int) {
        viewModelScope.launch {
            settingsRepository.setCrossfadeDurationSec(seconds)
            val label = if (seconds <= 0) "Mati" else "$seconds detik"
            _events.trySend("Crossfade diatur ke $label")
        }
    }

    fun clearStreamCache() {
        if (_uiState.value.isClearingCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            val updated = settingsRepository.clearStreamCache()
            _uiState.update {
                it.copy(
                    storageUsage = updated,
                    isClearingCache = false,
                )
            }
            _events.trySend("Cache streaming dibersihkan")
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authRepository.signOut()
        }
    }
}
