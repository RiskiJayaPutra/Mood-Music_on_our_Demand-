package com.mood.app.domain.model

/**
 * Preferred audio bitrate tier for YouTube Music streaming and offline downloads.
 */
enum class AudioQualityPreference(
    val displayTitle: String,
    val subtitle: String,
) {
    HIGH(
        displayTitle = "High Quality",
        subtitle = "Bitrate terbaik (~128-256 kbps M4A)",
    ),
    DATA_SAVER(
        displayTitle = "Hemat Kuota",
        subtitle = "Bitrate lebih rendah untuk menghemat kuota",
    ),
}

/**
 * Persisted user preferences controlling playback, streaming quality, and offline downloads.
 */
data class UserSettings(
    val autoplayEnabled: Boolean = true,
    val audioQuality: AudioQualityPreference = AudioQualityPreference.HIGH,
    val downloadOverWifiOnly: Boolean = false,
    val loudnessNormalizationEnabled: Boolean = true,
    val crossfadeDurationSec: Int = 0,
) {
    companion object {
        val CROSSFADE_OPTIONS_SEC = listOf(0, 3, 5, 8, 12)
    }
}

/**
 * Snapshot of local disk usage in bytes for cached streams and permanent offline downloads.
 */
data class StorageUsageSummary(
    val streamCacheBytes: Long = 0L,
    val offlineDownloadsBytes: Long = 0L,
)
