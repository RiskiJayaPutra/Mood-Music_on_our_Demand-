package com.mood.app.data.local.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.UserSettings
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/**
 * Preferences DataStore wrapper managing app-wide playback, streaming, and download settings.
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
                ?: AudioQualityPreference.HIGH
            UserSettings(
                autoplayEnabled = prefs[AUTOPLAY_KEY] ?: true,
                audioQuality = quality,
                downloadOverWifiOnly = prefs[WIFI_ONLY_KEY] ?: false,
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

    private companion object {
        val AUTOPLAY_KEY = booleanPreferencesKey("settings_autoplay_enabled")
        val AUDIO_QUALITY_KEY = stringPreferencesKey("settings_audio_quality")
        val WIFI_ONLY_KEY = booleanPreferencesKey("settings_download_wifi_only")
    }
}
