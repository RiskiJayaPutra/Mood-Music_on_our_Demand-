package com.mood.app.media.download

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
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
}

@OptIn(UnstableApi::class)
@Singleton
class Media3DownloadCommandDispatcher @Inject constructor(
    @param:ApplicationContext private val context: Context,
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
}
