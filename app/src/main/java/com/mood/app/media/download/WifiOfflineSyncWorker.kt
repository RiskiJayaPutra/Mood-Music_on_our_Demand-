package com.mood.app.media.download

import android.content.Context
import android.os.StatFs
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.download.WifiOfflineSyncPlanner
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.media.cache.MediaCacheProvider
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * WorkManager worker constrained to unmetered (Wi-Fi) networks that auto-caches the user's
 * Liked and Frequently Played tracks for offline playback up to their configured track budget.
 */
class WifiOfflineSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WifiOfflineSyncEntryPoint {
        fun settingsRepository(): SettingsRepository
        fun authRepository(): AuthRepository
        fun libraryRepository(): LibraryRepository
        fun downloadRepository(): DownloadRepository
        fun diagnosticLogger(): AppDiagnosticLogger
        fun mediaCacheProvider(): MediaCacheProvider
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val deps = EntryPointAccessors.fromApplication(
            applicationContext,
            WifiOfflineSyncEntryPoint::class.java,
        )
        val settings = deps.settingsRepository().settings.first()
        val isManualTrigger = inputData.getBoolean(KEY_MANUAL_TRIGGER, false)

        // Always re-read settings inside the worker; return success (not failure/retry) when disabled.
        if (!settings.wifiAutoSyncEnabled && !isManualTrigger) {
            return@withContext Result.success()
        }

        val user = deps.authRepository().currentUser.first()
            ?: return@withContext Result.success()

        return@withContext try {
            val likedTracks = deps.libraryRepository().observeLikedTracks(user.uid).first()
            val affinities = deps.libraryRepository().observeAllTrackAffinities(user.uid).first()
            val history = deps.libraryRepository().observeHistory(user.uid).first()
            val downloadStates = deps.downloadRepository().observeDownloadStates(user.uid).first()
            val autoSyncedIds = deps.downloadRepository().observeAutoSyncedTrackIds(user.uid).first()
            val availableBytes = runCatching {
                StatFs(deps.mediaCacheProvider().downloadsDir.path).availableBytes
            }.getOrDefault(Long.MAX_VALUE)

            val plan = WifiOfflineSyncPlanner.plan(
                likedTracks = likedTracks,
                affinities = affinities,
                recentHistory = history,
                existingDownloadStates = downloadStates,
                maxTracks = settings.wifiAutoSyncMaxTracks,
                availableStorageBytes = availableBytes,
                autoSyncedTrackIds = autoSyncedIds,
            )

            var prunedCount = 0
            for (staleTrackId in plan.tracksToPrune) {
                val removed = deps.downloadRepository().removeDownload(user.uid, staleTrackId)
                if (removed.isSuccess) {
                    prunedCount++
                }
            }

            if (plan.blockedByLowStorage) {
                deps.diagnosticLogger().record(
                    DiagnosticSeverity.WARN,
                    TAG,
                    "Auto-sync Wi-Fi dilewati: ruang penyimpanan tersisa rendah (pruned: $prunedCount)",
                )
                return@withContext Result.success()
            }

            var enqueuedCount = 0
            for (track in plan.tracksToEnqueue) {
                val res = deps.downloadRepository().enqueueAutoSyncDownload(user.uid, track)
                if (res.isSuccess) {
                    enqueuedCount++
                }
            }

            if (enqueuedCount > 0 || prunedCount > 0) {
                deps.diagnosticLogger().record(
                    DiagnosticSeverity.INFO,
                    TAG,
                    "Auto-sync Wi-Fi: +$enqueuedCount baru, -$prunedCount rotasi LRU (total: ${plan.existingOfflineCount - prunedCount + enqueuedCount}/${settings.wifiAutoSyncMaxTracks})",
                )
            }
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            deps.diagnosticLogger().record(
                DiagnosticSeverity.WARN,
                TAG,
                "Auto-sync Wi-Fi gagal: ${t.message ?: "unknown"}",
            )
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val TAG = "WifiOfflineSync"
        const val KEY_MANUAL_TRIGGER = "manual_trigger"
        private const val MAX_RETRY_ATTEMPTS = 3
    }
}
