package com.mood.app.media.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import androidx.media3.exoplayer.workmanager.WorkManagerScheduler
import com.mood.app.MainActivity
import com.mood.app.R
import com.mood.app.data.local.prefs.UserSettingsDataSource
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground [DownloadService] backed by the singleton [DownloadManager] and [WorkManagerScheduler].
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class MoodDownloadService : DownloadService(
    NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    R.string.download_notification_channel_name,
    0,
) {

    @Inject
    lateinit var injectedDownloadManager: DownloadManager

    @Inject
    lateinit var downloadNotificationHelper: DownloadNotificationHelper

    @Inject
    lateinit var userSettingsDataSource: UserSettingsDataSource

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        // Keep DownloadManager requirements continuously aligned with persisted Wi-Fi-only setting
        // (initial launch requirement is also applied synchronously in MediaModule.provideDownloadManager).
        serviceScope.launch {
            runCatching {
                userSettingsDataSource.settings
                    .map { it.downloadOverWifiOnly }
                    .distinctUntilChanged()
                    .collect { wifiOnly ->
                        injectedDownloadManager.requirements = Requirements(
                            if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK,
                        )
                    }
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun getDownloadManager(): DownloadManager = injectedDownloadManager

    override fun getScheduler(): Scheduler = WorkManagerScheduler(this, WORK_NAME)

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int,
    ): Notification = downloadNotificationHelper.buildProgressNotification(
        this,
        R.drawable.ic_launcher_monochrome,
        createMainActivityPendingIntent(),
        null,
        downloads,
        notMetRequirements,
    )

    private fun createMainActivityPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_DOWNLOADS, true)
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val NOTIFICATION_ID = 2001
        const val CHANNEL_ID = "mood_download_channel"
        private const val WORK_NAME = "mood_downloads"
    }
}
