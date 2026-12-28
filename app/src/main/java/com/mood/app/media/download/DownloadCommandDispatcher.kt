package com.mood.app.media.download

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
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

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    override fun enqueueDownload(request: DownloadRequest) {
        try {
            DownloadService.sendAddDownload(
                context,
                MoodDownloadService::class.java,
                request,
                false,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "DownloadService.sendAddDownload failed in background; falling back to DownloadManager", e)
            mainHandler.post {
                runCatching { downloadManager.addDownload(request) }
            }
        }
    }

    override fun removeDownload(trackId: String) {
        try {
            DownloadService.sendRemoveDownload(
                context,
                MoodDownloadService::class.java,
                trackId,
                false,
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "DownloadService.sendRemoveDownload failed in background; falling back to DownloadManager", e)
            mainHandler.post {
                runCatching { downloadManager.removeDownload(trackId) }
            }
        }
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

    private companion object {
        const val TAG = "DownloadCmdDispatcher"
    }
}
