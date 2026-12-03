package com.mood.app.data.repository

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AudioQualityPreference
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
        settingsDataSource.setAudioQuality(quality)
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

    override suspend fun getStorageUsage(): StorageUsageSummary = withContext(Dispatchers.IO) {
        StorageUsageSummary(
            streamCacheBytes = mediaCacheProvider.streamCacheSizeBytes(),
            offlineDownloadsBytes = mediaCacheProvider.offlineDownloadsSizeBytes(),
        )
    }

    override suspend fun clearStreamCache(): StorageUsageSummary = withContext(Dispatchers.IO) {
        mediaCacheProvider.clearStreamCache()
        StorageUsageSummary(
            streamCacheBytes = mediaCacheProvider.streamCacheSizeBytes(),
            offlineDownloadsBytes = mediaCacheProvider.offlineDownloadsSizeBytes(),
        )
    }
}
