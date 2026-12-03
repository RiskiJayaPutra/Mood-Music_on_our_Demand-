package com.mood.app.domain.repository

import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.UserSettings
import kotlinx.coroutines.flow.Flow

/**
 * Contract for reading and mutating persistent app settings and local media cache usage.
 */
interface SettingsRepository {
    val settings: Flow<UserSettings>

    suspend fun setAutoplayEnabled(enabled: Boolean)

    suspend fun setAudioQuality(quality: AudioQualityPreference)

    suspend fun setDownloadOverWifiOnly(wifiOnly: Boolean)

    suspend fun setLoudnessNormalizationEnabled(enabled: Boolean) {}

    suspend fun setCrossfadeDurationSec(seconds: Int) {}

    suspend fun getStorageUsage(): StorageUsageSummary

    suspend fun clearStreamCache(): StorageUsageSummary
}
