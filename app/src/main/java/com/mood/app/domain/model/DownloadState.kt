package com.mood.app.domain.model

import java.util.Locale

/**
 * Tracks whether an offline download was explicitly requested by the user ([MANUAL], never auto-pruned)
 * or automatically cached by Wi-Fi Auto-Sync ([AUTO_WIFI], eligible for LRU rotation when tastes shift).
 */
enum class DownloadOrigin {
    MANUAL,
    AUTO_WIFI,
}

/**
 * Offline download lifecycle state for a track.
 *
 * `Queued` and `Downloading` preserve equality semantics on [progress] so existing state
 * assertions remain 100% source- and behavior-compatible, while [ActiveDownloadItem] carries
 * full byte/Wi-Fi metadata for live queue UI updates without `StateFlow` conflation.
 */
sealed interface DownloadState {
    data object NotDownloaded : DownloadState

    data class Queued(
        val progress: Float = 0f,
        val bytesDownloaded: Long = 0L,
        val contentLength: Long = -1L,
        val waitingForWifi: Boolean = false,
    ) : DownloadState {
        override fun equals(other: Any?): Boolean =
            this === other || (
                other is Queued &&
                    progress.compareTo(other.progress) == 0 &&
                    waitingForWifi == other.waitingForWifi
                )

        override fun hashCode(): Int = 31 * progress.hashCode() + waitingForWifi.hashCode()
    }

    data class Downloading(
        val progress: Float,
        val bytesDownloaded: Long = 0L,
        val contentLength: Long = -1L,
    ) : DownloadState {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Downloading && progress.compareTo(other.progress) == 0)

        override fun hashCode(): Int = progress.hashCode()
    }

    data object Completed : DownloadState

    data class Failed(val reason: String? = null) : DownloadState
}

/**
 * Live active offline download queue entry (queued, downloading, or failed).
 */
data class ActiveDownloadItem(
    val track: Track,
    val state: DownloadState,
    val bytesDownloaded: Long = when (state) {
        is DownloadState.Downloading -> state.bytesDownloaded
        is DownloadState.Queued -> state.bytesDownloaded
        else -> 0L
    },
    val contentLength: Long = when (state) {
        is DownloadState.Downloading -> state.contentLength
        is DownloadState.Queued -> state.contentLength
        else -> -1L
    },
    val waitingForWifi: Boolean = (state as? DownloadState.Queued)?.waitingForWifi ?: false,
    val bytesPerSecond: Long = 0L,
)

/**
 * Formats byte counts cleanly for offline queue and storage badges (e.g. `"4.2 MB"`, `"512 KB"`).
 */
fun formatDownloadBytes(bytes: Long): String {
    if (bytes <= 0L) return "0.0 MB"
    val oneMb = 1024.0 * 1024.0
    return if (bytes < 102_400L) {
        val kb = (bytes / 1024L).coerceAtLeast(1L)
        "$kb KB"
    } else {
        String.format(Locale.US, "%.1f MB", bytes / oneMb)
    }
}

/**
 * Formats live download transfer speed cleanly (e.g. `"512 KB/s"`, `"2.4 MB/s"`), or `""` when idle.
 */
fun formatDownloadSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return ""
    val oneMb = 1024L * 1024L
    return if (bytesPerSecond < oneMb) {
        val kbPerSec = (bytesPerSecond / 1024L).coerceAtLeast(1L)
        "$kbPerSec KB/s"
    } else {
        String.format(Locale.US, "%.1f MB/s", bytesPerSecond / oneMb.toDouble())
    }
}
