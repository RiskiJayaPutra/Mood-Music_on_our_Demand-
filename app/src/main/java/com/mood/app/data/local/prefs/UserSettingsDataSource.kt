package com.mood.app.data.local.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.LyricDisplayMode
import com.mood.app.domain.model.UserSettings
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Preferences DataStore wrapper managing app-wide playback, streaming, DSP audio effects, and download settings.
 */
class UserSettingsDataSource(
    private val dataStore: DataStore<Preferences>,
) {

    val settings: Flow<UserSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val rawQuality = prefs[AUDIO_QUALITY_KEY]
            val quality = AudioQualityPreference.entries.firstOrNull { it.name == rawQuality }
                ?: AudioQualityPreference.AUTO
            val rawCrossfadeSec = prefs[CROSSFADE_DURATION_SEC_KEY] ?: 0
            val crossfadeSec = if (rawCrossfadeSec in UserSettings.CROSSFADE_OPTIONS_SEC) {
                rawCrossfadeSec
            } else {
                0
            }
            val eqPreset = EqualizerPreset.entries.firstOrNull { it.name == prefs[EQ_PRESET_KEY] }
                ?: EqualizerPreset.FLAT
            val eqBands = parseBandGains(prefs[EQ_BANDS_KEY])
            val eqSettings = EqualizerSettings(
                enabled = prefs[EQ_ENABLED_KEY] ?: false,
                preset = eqPreset,
                bandGainsDb = eqBands,
                bassBoostDb = prefs[EQ_BASS_BOOST_DB_KEY] ?: 0f,
            ).sanitized()
            val themeMode = AppThemeMode.entries.firstOrNull { it.name == prefs[THEME_MODE_KEY] }
                ?: AppThemeMode.DARK
            UserSettings(
                autoplayEnabled = prefs[AUTOPLAY_KEY] ?: true,
                audioQuality = quality,
                downloadOverWifiOnly = prefs[WIFI_ONLY_KEY] ?: false,
                loudnessNormalizationEnabled = prefs[LOUDNESS_NORMALIZATION_KEY] ?: true,
                crossfadeDurationSec = crossfadeSec,
                equalizer = eqSettings,
                playbackSpeed = UserSettings.sanitizeSpeed(prefs[PLAYBACK_SPEED_KEY] ?: 1.0f),
                playbackPitch = UserSettings.sanitizePitch(prefs[PLAYBACK_PITCH_KEY] ?: 1.0f),
                crossDeviceResumeEnabled = prefs[CROSS_DEVICE_RESUME_KEY] ?: true,
                offlineModeEnabled = prefs[OFFLINE_MODE_KEY] ?: false,
                themeMode = themeMode,
                excludedLocalFolders = prefs[EXCLUDED_LOCAL_FOLDERS_KEY] ?: emptySet(),
                lyricTimingOffsetMs = UserSettings.sanitizeLyricOffsetMs(prefs[LYRIC_OFFSET_MS_KEY] ?: 0),
                streamCacheMaxMb = UserSettings.sanitizeStreamCacheMaxMb(
                    prefs[STREAM_CACHE_MAX_MB_KEY] ?: UserSettings.DEFAULT_STREAM_CACHE_MAX_MB,
                ),
                wifiAutoSyncEnabled = prefs[WIFI_AUTO_SYNC_ENABLED_KEY] ?: false,
                wifiAutoSyncMaxTracks = UserSettings.sanitizeWifiAutoSyncMaxTracks(
                    prefs[WIFI_AUTO_SYNC_MAX_TRACKS_KEY] ?: UserSettings.DEFAULT_WIFI_AUTO_SYNC_MAX_TRACKS,
                ),
                defaultLyricDisplayMode = LyricDisplayMode.entries.firstOrNull {
                    it.name == prefs[DEFAULT_LYRIC_DISPLAY_MODE_KEY]
                } ?: LyricDisplayMode.ORIGINAL,
                skippedUpdateVersionCode = (prefs[SKIPPED_UPDATE_VERSION_CODE_KEY] ?: 0).coerceAtLeast(0),
                bluetoothEqAutoSwitchEnabled = prefs[BLUETOOTH_EQ_AUTO_SWITCH_KEY] ?: true,
                bluetoothEqPresets = parseBluetoothEqPresets(prefs[BLUETOOTH_EQ_PRESETS_JSON_KEY]),
            )
        }

    suspend fun setAutoplayEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[AUTOPLAY_KEY] = enabled
        }
    }

    suspend fun setAudioQuality(quality: AudioQualityPreference) {
        dataStore.edit { prefs ->
            prefs[AUDIO_QUALITY_KEY] = quality.name
        }
    }

    suspend fun setDownloadOverWifiOnly(wifiOnly: Boolean) {
        dataStore.edit { prefs ->
            prefs[WIFI_ONLY_KEY] = wifiOnly
        }
    }

    suspend fun setLoudnessNormalizationEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[LOUDNESS_NORMALIZATION_KEY] = enabled
        }
    }

    suspend fun setCrossfadeDurationSec(seconds: Int) {
        val coerced = if (seconds in UserSettings.CROSSFADE_OPTIONS_SEC) seconds else 0
        dataStore.edit { prefs ->
            prefs[CROSSFADE_DURATION_SEC_KEY] = coerced
        }
    }

    suspend fun setEqualizerEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[EQ_ENABLED_KEY] = enabled
        }
    }

    suspend fun selectEqualizerPreset(preset: EqualizerPreset) {
        val resolved = if (preset == EqualizerPreset.CUSTOM) {
            EqualizerSettings(enabled = true, preset = EqualizerPreset.CUSTOM)
        } else {
            EqualizerSettings.fromPreset(preset = preset, enabled = true)
        }
        dataStore.edit { prefs ->
            prefs[EQ_ENABLED_KEY] = resolved.enabled
            prefs[EQ_PRESET_KEY] = resolved.preset.name
            if (preset != EqualizerPreset.CUSTOM) {
                prefs[EQ_BANDS_KEY] = encodeBandGains(resolved.bandGainsDb)
                prefs[EQ_BASS_BOOST_DB_KEY] = resolved.bassBoostDb
            }
        }
    }

    suspend fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0 until EqualizerSettings.BAND_COUNT) return
        dataStore.edit { prefs ->
            val current = parseBandGains(prefs[EQ_BANDS_KEY]).toMutableList()
            current[bandIndex] = gainDb
            val sanitized = EqualizerSettings(
                enabled = true,
                preset = EqualizerPreset.CUSTOM,
                bandGainsDb = current,
                bassBoostDb = prefs[EQ_BASS_BOOST_DB_KEY] ?: 0f,
            ).sanitized()
            prefs[EQ_ENABLED_KEY] = true
            prefs[EQ_PRESET_KEY] = EqualizerPreset.CUSTOM.name
            prefs[EQ_BANDS_KEY] = encodeBandGains(sanitized.bandGainsDb)
        }
    }

    suspend fun setBassBoostDb(gainDb: Float) {
        dataStore.edit { prefs ->
            val currentBands = parseBandGains(prefs[EQ_BANDS_KEY])
            val sanitized = EqualizerSettings(
                enabled = true,
                preset = EqualizerPreset.CUSTOM,
                bandGainsDb = currentBands,
                bassBoostDb = gainDb,
            ).sanitized()
            prefs[EQ_ENABLED_KEY] = true
            prefs[EQ_PRESET_KEY] = EqualizerPreset.CUSTOM.name
            prefs[EQ_BASS_BOOST_DB_KEY] = sanitized.bassBoostDb
        }
    }

    suspend fun resetEqualizer() {
        val flat = EqualizerSettings.fromPreset(EqualizerPreset.FLAT, enabled = false)
        dataStore.edit { prefs ->
            prefs[EQ_ENABLED_KEY] = flat.enabled
            prefs[EQ_PRESET_KEY] = flat.preset.name
            prefs[EQ_BANDS_KEY] = encodeBandGains(flat.bandGainsDb)
            prefs[EQ_BASS_BOOST_DB_KEY] = flat.bassBoostDb
        }
    }

    suspend fun setPlaybackSpeed(speed: Float) {
        dataStore.edit { prefs ->
            prefs[PLAYBACK_SPEED_KEY] = UserSettings.sanitizeSpeed(speed)
        }
    }

    suspend fun setPlaybackPitch(pitch: Float) {
        dataStore.edit { prefs ->
            prefs[PLAYBACK_PITCH_KEY] = UserSettings.sanitizePitch(pitch)
        }
    }

    suspend fun resetSpeedAndPitch() {
        dataStore.edit { prefs ->
            prefs[PLAYBACK_SPEED_KEY] = 1.0f
            prefs[PLAYBACK_PITCH_KEY] = 1.0f
        }
    }

    suspend fun setCrossDeviceResumeEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[CROSS_DEVICE_RESUME_KEY] = enabled
        }
    }

    suspend fun setOfflineModeEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[OFFLINE_MODE_KEY] = enabled
        }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { prefs ->
            prefs[THEME_MODE_KEY] = mode.name
        }
    }

    suspend fun setExcludedLocalFolders(folders: Set<String>) {
        dataStore.edit { prefs ->
            prefs[EXCLUDED_LOCAL_FOLDERS_KEY] = folders.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
    }

    suspend fun setLyricTimingOffsetMs(offsetMs: Int) {
        dataStore.edit { prefs ->
            prefs[LYRIC_OFFSET_MS_KEY] = UserSettings.sanitizeLyricOffsetMs(offsetMs)
        }
    }

    suspend fun setStreamCacheMaxMb(maxMb: Int) {
        val sanitized = UserSettings.sanitizeStreamCacheMaxMb(maxMb)
        dataStore.edit { prefs ->
            prefs[STREAM_CACHE_MAX_MB_KEY] = sanitized
        }
    }

    suspend fun setWifiAutoSyncEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[WIFI_AUTO_SYNC_ENABLED_KEY] = enabled
        }
    }

    suspend fun setWifiAutoSyncMaxTracks(maxTracks: Int) {
        val sanitized = UserSettings.sanitizeWifiAutoSyncMaxTracks(maxTracks)
        dataStore.edit { prefs ->
            prefs[WIFI_AUTO_SYNC_MAX_TRACKS_KEY] = sanitized
        }
    }

    suspend fun setDefaultLyricDisplayMode(mode: LyricDisplayMode) {
        dataStore.edit { prefs ->
            prefs[DEFAULT_LYRIC_DISPLAY_MODE_KEY] = mode.name
        }
    }

    suspend fun setSkippedUpdateVersionCode(versionCode: Int) {
        dataStore.edit { prefs ->
            prefs[SKIPPED_UPDATE_VERSION_CODE_KEY] = versionCode.coerceAtLeast(0)
        }
    }

    suspend fun setBluetoothEqAutoSwitchEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[BLUETOOTH_EQ_AUTO_SWITCH_KEY] = enabled
        }
    }

    suspend fun setBluetoothDeviceEqPreset(deviceKey: String, preset: EqualizerPreset?) {
        val key = deviceKey.trim()
        if (key.isEmpty()) return
        dataStore.edit { prefs ->
            val current = parseBluetoothEqPresets(prefs[BLUETOOTH_EQ_PRESETS_JSON_KEY]).toMutableMap()
            if (preset == null) {
                current.remove(key)
            } else {
                current[key] = preset
            }
            if (current.isEmpty()) {
                prefs.remove(BLUETOOTH_EQ_PRESETS_JSON_KEY)
            } else {
                prefs[BLUETOOTH_EQ_PRESETS_JSON_KEY] = encodeBluetoothEqPresets(current)
            }
        }
    }

    private companion object {
        val AUTOPLAY_KEY = booleanPreferencesKey("settings_autoplay_enabled")
        val AUDIO_QUALITY_KEY = stringPreferencesKey("settings_audio_quality")
        val WIFI_ONLY_KEY = booleanPreferencesKey("settings_download_wifi_only")
        val LOUDNESS_NORMALIZATION_KEY = booleanPreferencesKey("settings_loudness_normalization")
        val CROSSFADE_DURATION_SEC_KEY = intPreferencesKey("settings_crossfade_duration_sec")
        val EQ_ENABLED_KEY = booleanPreferencesKey("settings_eq_enabled")
        val EQ_PRESET_KEY = stringPreferencesKey("settings_eq_preset")
        val EQ_BANDS_KEY = stringPreferencesKey("settings_eq_bands_csv")
        val EQ_BASS_BOOST_DB_KEY = floatPreferencesKey("settings_eq_bass_boost_db")
        val PLAYBACK_SPEED_KEY = floatPreferencesKey("settings_playback_speed")
        val PLAYBACK_PITCH_KEY = floatPreferencesKey("settings_playback_pitch")
        val CROSS_DEVICE_RESUME_KEY = booleanPreferencesKey("settings_cross_device_resume")
        val OFFLINE_MODE_KEY = booleanPreferencesKey("settings_offline_mode_enabled")
        val THEME_MODE_KEY = stringPreferencesKey("settings_theme_mode")
        val EXCLUDED_LOCAL_FOLDERS_KEY = stringSetPreferencesKey("settings_excluded_local_folders")
        val LYRIC_OFFSET_MS_KEY = intPreferencesKey("settings_lyric_timing_offset_ms")
        val STREAM_CACHE_MAX_MB_KEY = intPreferencesKey("stream_cache_max_mb")
        val WIFI_AUTO_SYNC_ENABLED_KEY = booleanPreferencesKey("settings_wifi_auto_sync_enabled")
        val WIFI_AUTO_SYNC_MAX_TRACKS_KEY = intPreferencesKey("settings_wifi_auto_sync_max_tracks")
        val DEFAULT_LYRIC_DISPLAY_MODE_KEY = stringPreferencesKey("settings_default_lyric_display_mode")
        val SKIPPED_UPDATE_VERSION_CODE_KEY = intPreferencesKey("skipped_update_version_code")
        val BLUETOOTH_EQ_AUTO_SWITCH_KEY = booleanPreferencesKey("bluetooth_eq_auto_switch")
        val BLUETOOTH_EQ_PRESETS_JSON_KEY = stringPreferencesKey("bluetooth_eq_presets_json")

        val lenientJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
        val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())

        fun parseBluetoothEqPresets(raw: String?): Map<String, EqualizerPreset> {
            if (raw.isNullOrBlank()) return emptyMap()
            val decoded = runCatching {
                lenientJson.decodeFromString(stringMapSerializer, raw)
            }.getOrNull() ?: return emptyMap()
            return buildMap(decoded.size) {
                for ((rawKey, rawPreset) in decoded) {
                    val key = rawKey.trim()
                    if (key.isEmpty()) continue
                    val preset = EqualizerPreset.entries.firstOrNull { it.name == rawPreset } ?: continue
                    put(key, preset)
                }
            }
        }

        fun encodeBluetoothEqPresets(presets: Map<String, EqualizerPreset>): String {
            val serialized = buildMap(presets.size) {
                for ((rawKey, preset) in presets) {
                    val key = rawKey.trim()
                    if (key.isNotEmpty()) {
                        put(key, preset.name)
                    }
                }
            }
            return lenientJson.encodeToString(stringMapSerializer, serialized)
        }

        fun parseBandGains(raw: String?): List<Float> {
            val parsed = raw.orEmpty()
                .split(',')
                .mapNotNull { it.trim().toFloatOrNull() }
            return List(EqualizerSettings.BAND_COUNT) { idx -> parsed.getOrElse(idx) { 0f } }
        }

        fun encodeBandGains(gains: List<Float>): String =
            List(EqualizerSettings.BAND_COUNT) { idx -> gains.getOrElse(idx) { 0f }.toString() }
                .joinToString(",")
    }
}
