package com.mood.app.data.repository

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.LyricDisplayMode
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.media.cache.MediaCacheProvider
import com.mood.app.media.download.DownloadCommandDispatcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext

/**
 * [SettingsRepository] backed by DataStore preferences, Media3 [DownloadCommandDispatcher],
 * and [MediaCacheProvider] cache inspection/cleanup.
 */
@OptIn(UnstableApi::class)
@Singleton
class SettingsRepositoryImpl @Inject constructor(
    private val settingsDataSource: UserSettingsDataSource,
    private val mediaCacheProvider: MediaCacheProvider,
    private val downloadCommandDispatcher: DownloadCommandDispatcher,
    @ApplicationScope applicationScope: CoroutineScope,
) : SettingsRepository {

    override val settings: Flow<UserSettings> = settingsDataSource.settings

    init {
        settingsDataSource.settings
            .map { it.downloadOverWifiOnly }
            .distinctUntilChanged()
            .onEach { wifiOnly ->
                withContext(Dispatchers.Main.immediate) {
                    runCatching { downloadCommandDispatcher.updateWifiOnlyRequirement(wifiOnly) }
                }
            }
            .launchIn(applicationScope)
    }

    override suspend fun setAutoplayEnabled(enabled: Boolean) {
        settingsDataSource.setAutoplayEnabled(enabled)
    }

    override suspend fun setAudioQuality(quality: AudioQualityPreference) {
        val previous = settingsDataSource.settings.first().audioQuality
        settingsDataSource.setAudioQuality(quality)
        if (previous != quality) {
            // Evict partial stream-cache spans from the old bitrate so SimpleCache never stitches
            // mismatched byte ranges under the same track cache key (downloadCache stays untouched).
            withContext(Dispatchers.IO) {
                runCatching { mediaCacheProvider.clearStreamCache() }
            }
        }
    }

    override suspend fun setDownloadOverWifiOnly(wifiOnly: Boolean) {
        settingsDataSource.setDownloadOverWifiOnly(wifiOnly)
        withContext(Dispatchers.Main.immediate) {
            runCatching { downloadCommandDispatcher.updateWifiOnlyRequirement(wifiOnly) }
        }
    }

    override suspend fun setLoudnessNormalizationEnabled(enabled: Boolean) {
        settingsDataSource.setLoudnessNormalizationEnabled(enabled)
    }

    override suspend fun setCrossfadeDurationSec(seconds: Int) {
        settingsDataSource.setCrossfadeDurationSec(seconds)
    }

    override suspend fun setEqualizerEnabled(enabled: Boolean) {
        settingsDataSource.setEqualizerEnabled(enabled)
    }

    override suspend fun selectEqualizerPreset(preset: EqualizerPreset) {
        settingsDataSource.selectEqualizerPreset(preset)
    }

    override suspend fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) {
        settingsDataSource.setEqualizerBandGain(bandIndex, gainDb)
    }

    override suspend fun setBassBoostDb(gainDb: Float) {
        settingsDataSource.setBassBoostDb(gainDb)
    }

    override suspend fun resetEqualizer() {
        settingsDataSource.resetEqualizer()
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        settingsDataSource.setPlaybackSpeed(speed)
    }

    override suspend fun setPlaybackPitch(pitch: Float) {
        settingsDataSource.setPlaybackPitch(pitch)
    }

    override suspend fun resetSpeedAndPitch() {
        settingsDataSource.resetSpeedAndPitch()
    }

    override suspend fun setCrossDeviceResumeEnabled(enabled: Boolean) {
        settingsDataSource.setCrossDeviceResumeEnabled(enabled)
    }

    override suspend fun setOfflineModeEnabled(enabled: Boolean) {
        settingsDataSource.setOfflineModeEnabled(enabled)
    }

    override suspend fun setThemeMode(mode: AppThemeMode) {
        settingsDataSource.setThemeMode(mode)
    }

    override suspend fun setExcludedLocalFolders(folders: Set<String>) {
        settingsDataSource.setExcludedLocalFolders(folders)
    }

    override suspend fun setLyricTimingOffsetMs(offsetMs: Int) {
        settingsDataSource.setLyricTimingOffsetMs(offsetMs)
    }

    override suspend fun setStreamCacheMaxMb(maxMb: Int) {
        val sanitizedMb = UserSettings.sanitizeStreamCacheMaxMb(maxMb)
        settingsDataSource.setStreamCacheMaxMb(sanitizedMb)
        withContext(Dispatchers.IO) {
            runCatching {
                mediaCacheProvider.updateStreamCacheMaxBytes(sanitizedMb * 1024L * 1024L)
            }
        }
    }

    override suspend fun setWifiAutoSyncEnabled(enabled: Boolean) {
        settingsDataSource.setWifiAutoSyncEnabled(enabled)
    }

    override suspend fun setWifiAutoSyncMaxTracks(maxTracks: Int) {
        settingsDataSource.setWifiAutoSyncMaxTracks(maxTracks)
    }

    override suspend fun setDefaultLyricDisplayMode(mode: LyricDisplayMode) {
        settingsDataSource.setDefaultLyricDisplayMode(mode)
    }

    override suspend fun setSkippedUpdateVersionCode(versionCode: Int) {
        settingsDataSource.setSkippedUpdateVersionCode(versionCode)
    }

    override suspend fun setBluetoothEqAutoSwitchEnabled(enabled: Boolean) {
        settingsDataSource.setBluetoothEqAutoSwitchEnabled(enabled)
    }

    override suspend fun setBluetoothDeviceEqPreset(deviceKey: String, preset: EqualizerPreset?) {
        settingsDataSource.setBluetoothDeviceEqPreset(deviceKey, preset)
    }

    override suspend fun getStorageUsage(): StorageUsageSummary = withContext(Dispatchers.IO) {
        StorageUsageSummary(
            streamCacheBytes = mediaCacheProvider.streamCacheSizeBytes(),
            offlineDownloadsBytes = mediaCacheProvider.offlineDownloadsSizeBytes(),
        )
    }

    override suspend fun clearStreamCache(): StorageUsageSummary = clearStreamCache(excludeTrackId = null)

    override suspend fun clearStreamCache(excludeTrackId: String?): StorageUsageSummary =
        withContext(Dispatchers.IO) {
            mediaCacheProvider.clearStreamCache(excludeTrackId = excludeTrackId)
            StorageUsageSummary(
                streamCacheBytes = mediaCacheProvider.streamCacheSizeBytes(),
                offlineDownloadsBytes = mediaCacheProvider.offlineDownloadsSizeBytes(),
            )
        }
}
