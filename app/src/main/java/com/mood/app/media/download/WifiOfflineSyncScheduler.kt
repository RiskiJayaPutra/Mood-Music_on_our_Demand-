package com.mood.app.media.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.mood.app.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Single DataStore-driven scheduler for [WifiOfflineSyncWorker].
 * Observed once on the process-lifetime scope in [com.mood.app.MoodApplication] so toggling
 * Wi-Fi Auto-Sync or changing the max-track budget takes effect immediately without restart.
 */
@Singleton
class WifiOfflineSyncScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) {
    private val started = AtomicBoolean(false)

    fun observeAndSchedule(applicationScope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            settingsRepository.settings
                .map { it.wifiAutoSyncEnabled to it.wifiAutoSyncMaxTracks }
                .distinctUntilChanged()
                .collect { (enabled, _) ->
                    if (enabled) {
                        schedulePeriodic()
                    } else {
                        cancelPeriodic()
                    }
                }
        }
    }

    fun schedulePeriodic() {
        val workManager = resolveWorkManager() ?: return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<WifiOfflineSyncWorker>(
            REPEAT_INTERVAL_HOURS,
            TimeUnit.HOURS,
        )
            .setConstraints(constraints)
            .addTag(WORK_TAG)
            .build()

        workManager.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun cancelPeriodic() {
        val workManager = resolveWorkManager() ?: return
        workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME)
    }

    fun triggerImmediateWifiSync() {
        val workManager = resolveWorkManager() ?: return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .build()

        val request = OneTimeWorkRequestBuilder<WifiOfflineSyncWorker>()
            .setConstraints(constraints)
            .setInputData(
                Data.Builder()
                    .putBoolean(WifiOfflineSyncWorker.KEY_MANUAL_TRIGGER, true)
                    .build(),
            )
            .addTag(WORK_TAG)
            .build()

        workManager.enqueueUniqueWork(
            UNIQUE_ONETIME_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun resolveWorkManager(): WorkManager? {
        if (!WorkManager.isInitialized()) return null
        return runCatching { WorkManager.getInstance(context) }.getOrNull()
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK_NAME = "mood_wifi_offline_sync_periodic"
        const val UNIQUE_ONETIME_WORK_NAME = "mood_wifi_offline_sync_now"
        const val WORK_TAG = "mood_wifi_offline_sync"
        const val REPEAT_INTERVAL_HOURS = 6L
    }
}
