package com.mood.app.domain.model

import kotlin.math.roundToInt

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
 * Built-in equalizer tone profiles plus [CUSTOM] when sliders are edited manually.
 */
enum class EqualizerPreset(
    val displayTitle: String,
    val bandGainsDb: List<Float>,
    val bassBoostDb: Float,
) {
    FLAT(
        displayTitle = "Flat",
        bandGainsDb = listOf(0f, 0f, 0f, 0f, 0f),
        bassBoostDb = 0f,
    ),
    BASS_BOOST(
        displayTitle = "Bass Boost",
        bandGainsDb = listOf(5.5f, 3.0f, 0f, 1.0f, 2.0f),
        bassBoostDb = 6.0f,
    ),
    VOCAL(
        displayTitle = "Vocal",
        bandGainsDb = listOf(-2.0f, 0.5f, 4.0f, 3.5f, 1.0f),
        bassBoostDb = 0f,
    ),
    NIGHT_CHILL(
        displayTitle = "Night Chill",
        bandGainsDb = listOf(2.5f, 1.5f, -0.5f, 1.0f, 2.5f),
        bassBoostDb = 2.5f,
    ),
    ROCK(
        displayTitle = "Rock",
        bandGainsDb = listOf(4.0f, 1.5f, -1.0f, 2.5f, 4.5f),
        bassBoostDb = 3.0f,
    ),
    CUSTOM(
        displayTitle = "Custom",
        bandGainsDb = listOf(0f, 0f, 0f, 0f, 0f),
        bassBoostDb = 0f,
    ),
}

/**
 * Persisted 5-band Equalizer and Low-Shelf Bass Boost parameters.
 */
data class EqualizerSettings(
    val enabled: Boolean = false,
    val preset: EqualizerPreset = EqualizerPreset.FLAT,
    val bandGainsDb: List<Float> = List(BAND_COUNT) { 0f },
    val bassBoostDb: Float = 0f,
) {
    fun sanitized(): EqualizerSettings {
        val padded = List(BAND_COUNT) { index ->
            val raw = bandGainsDb.getOrElse(index) { 0f }
            if (raw.isFinite()) snapGain(raw.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)) else 0f
        }
        val safeBass = if (bassBoostDb.isFinite()) {
            snapGain(bassBoostDb.coerceIn(0f, MAX_BASS_BOOST_DB))
        } else {
            0f
        }
        return copy(bandGainsDb = padded, bassBoostDb = safeBass)
    }

    val isEffectivelyActive: Boolean
        get() = enabled && (bassBoostDb > 0.01f || bandGainsDb.any { kotlin.math.abs(it) > 0.01f })

    companion object {
        const val BAND_COUNT = 5
        const val MIN_GAIN_DB = -12f
        const val MAX_GAIN_DB = 12f
        const val MAX_BASS_BOOST_DB = 10f
        const val BASS_SHELF_HZ = 85f
        val BAND_FREQUENCIES_HZ = floatArrayOf(60f, 230f, 910f, 3_600f, 14_000f)
        val BAND_LABELS = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz")

        fun fromPreset(preset: EqualizerPreset, enabled: Boolean = true): EqualizerSettings =
            EqualizerSettings(
                enabled = enabled,
                preset = preset,
                bandGainsDb = preset.bandGainsDb,
                bassBoostDb = preset.bassBoostDb,
            ).sanitized()

        private fun snapGain(value: Float): Float = (value * 2f).roundToInt() / 2f
    }
}

/**
 * Persisted user preferences controlling playback, streaming quality, DSP audio effects, and offline downloads.
 */
data class UserSettings(
    val autoplayEnabled: Boolean = true,
    val audioQuality: AudioQualityPreference = AudioQualityPreference.HIGH,
    val downloadOverWifiOnly: Boolean = false,
    val loudnessNormalizationEnabled: Boolean = true,
    val crossfadeDurationSec: Int = 0,
    val equalizer: EqualizerSettings = EqualizerSettings(),
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    val crossDeviceResumeEnabled: Boolean = true,
) {
    companion object {
        val CROSSFADE_OPTIONS_SEC = listOf(0, 3, 5, 8, 12)
        val SPEED_PRESETS = listOf(0.8f, 0.9f, 1.0f, 1.15f, 1.25f, 1.5f)
        const val MIN_SPEED = 0.75f
        const val MAX_SPEED = 1.5f
        const val MIN_PITCH = 0.8f
        const val MAX_PITCH = 1.25f

        fun sanitizeSpeed(raw: Float): Float {
            if (!raw.isFinite()) return 1.0f
            return ((raw.coerceIn(MIN_SPEED, MAX_SPEED)) * 20f).roundToInt() / 20f
        }

        fun sanitizePitch(raw: Float): Float {
            if (!raw.isFinite()) return 1.0f
            return ((raw.coerceIn(MIN_PITCH, MAX_PITCH)) * 20f).roundToInt() / 20f
        }
    }
}

/**
 * Snapshot of local disk usage in bytes for cached streams and permanent offline downloads.
 */
data class StorageUsageSummary(
    val streamCacheBytes: Long = 0L,
    val offlineDownloadsBytes: Long = 0L,
)
