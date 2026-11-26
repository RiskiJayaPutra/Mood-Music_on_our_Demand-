package com.mood.app.domain.model

/**
 * Offline download lifecycle state for a track.
 */
sealed interface DownloadState {
    data object NotDownloaded : DownloadState
    data class Queued(val progress: Float = 0f) : DownloadState
    data class Downloading(val progress: Float) : DownloadState
    data object Completed : DownloadState
    data class Failed(val reason: String? = null) : DownloadState
}
