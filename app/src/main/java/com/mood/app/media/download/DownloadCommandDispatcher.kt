package com.mood.app.media.download

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import com.mood.app.media.service.MoodDownloadService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over Media3 [DownloadService] static command dispatchers for testability.
 */
@OptIn(UnstableApi::class)
interface DownloadCommandDispatcher {
    fun enqueueDownload(request: DownloadRequest)

    fun removeDownload(trackId: String)

    fun updateWifiOnlyRequirement(wifiOnly: Boolean) {}

    fun pauseAllDownloads() {}

    fun resumeDownloads() {}
}

@OptIn(UnstableApi::class)
@Singleton
class Media3DownloadCommandDispatcher @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val downloadManager: DownloadManager,
) : DownloadCommandDispatcher {

    override fun enqueueDownload(request: DownloadRequest) {
        DownloadService.sendAddDownload(
            context,
            MoodDownloadService::class.java,
            request,
            false,
        )
    }

    override fun removeDownload(trackId: String) {
        DownloadService.sendRemoveDownload(
            context,
            MoodDownloadService::class.java,
            trackId,
            false,
        )
    }

    override fun updateWifiOnlyRequirement(wifiOnly: Boolean) {
        val reqs = Requirements(
            if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK,
        )
        downloadManager.requirements = reqs
        runCatching {
            DownloadService.sendSetRequirements(
                context,
                MoodDownloadService::class.java,
                reqs,
                false,
            )
        }
    }

    override fun pauseAllDownloads() {
        runCatching {
            DownloadService.sendPauseDownloads(
                context,
                MoodDownloadService::class.java,
                false,
            )
        }
    }

    override fun resumeDownloads() {
        runCatching {
            DownloadService.sendResumeDownloads(
                context,
                MoodDownloadService::class.java,
                false,
            )
        }
    }
}
