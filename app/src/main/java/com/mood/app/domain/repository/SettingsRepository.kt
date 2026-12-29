package com.mood.app.domain.repository

import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.LyricDisplayMode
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

    suspend fun setEqualizerEnabled(enabled: Boolean) {}

    suspend fun selectEqualizerPreset(preset: EqualizerPreset) {}

    suspend fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) {}

    suspend fun setBassBoostDb(gainDb: Float) {}

    suspend fun resetEqualizer() {}

    suspend fun setPlaybackSpeed(speed: Float) {}

    suspend fun setPlaybackPitch(pitch: Float) {}

    suspend fun resetSpeedAndPitch() {}

    suspend fun setCrossDeviceResumeEnabled(enabled: Boolean) {}

    suspend fun setOfflineModeEnabled(enabled: Boolean) {}

    suspend fun setThemeMode(mode: AppThemeMode) {}

    suspend fun setExcludedLocalFolders(folders: Set<String>) {}

    suspend fun setLyricTimingOffsetMs(offsetMs: Int) {}

    suspend fun setStreamCacheMaxMb(maxMb: Int) = Unit

    suspend fun setWifiAutoSyncEnabled(enabled: Boolean) = Unit

    suspend fun setWifiAutoSyncMaxTracks(maxTracks: Int) = Unit

    suspend fun setDefaultLyricDisplayMode(mode: LyricDisplayMode) = Unit

    suspend fun setSkippedUpdateVersionCode(versionCode: Int) = Unit

    suspend fun setBluetoothEqAutoSwitchEnabled(enabled: Boolean) = Unit

    suspend fun setBluetoothDeviceEqPreset(deviceKey: String, preset: EqualizerPreset?) = Unit

    suspend fun getStorageUsage(): StorageUsageSummary

    suspend fun clearStreamCache(): StorageUsageSummary

    suspend fun clearStreamCache(excludeTrackId: String?): StorageUsageSummary = clearStreamCache()
}
