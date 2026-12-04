package com.mood.app.data.local.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mood.app.domain.model.RepeatMode
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/**
 * Snapshot of persisted playback state for a single authenticated user.
 */
data class PlaybackSnapshot(
    val trackId: String?,
    val positionMs: Long,
    val shuffleEnabled: Boolean,
    val repeatMode: RepeatMode,
    val updatedAtMs: Long = 0L,
)

/**
 * Preferences DataStore wrapper storing uid-scoped playback restore snapshots.
 */
class PlaybackPreferencesDataSource(
    private val dataStore: DataStore<Preferences>,
) {

    suspend fun savePlaybackSnapshot(
        userId: String,
        trackId: String?,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: RepeatMode,
    ) {
        val safePositionMs = positionMs.coerceAtLeast(0L)
        dataStore.edit { prefs ->
            val tKey = trackIdKey(userId)
            if (trackId == null) {
                prefs.remove(tKey)
            } else {
                prefs[tKey] = trackId
            }
            prefs[positionKey(userId)] = safePositionMs
            prefs[shuffleKey(userId)] = shuffleEnabled
            prefs[repeatModeKey(userId)] = repeatMode.name
            prefs[updatedAtKey(userId)] = System.currentTimeMillis()
        }
    }

    fun readPlaybackSnapshot(userId: String): Flow<PlaybackSnapshot> =
        dataStore.data
            .catch { exception ->
                if (exception is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw exception
                }
            }
            .map { prefs ->
                val rawRepeatMode = prefs[repeatModeKey(userId)]
                val repeatMode = RepeatMode.entries.firstOrNull { it.name == rawRepeatMode }
                    ?: RepeatMode.OFF
                PlaybackSnapshot(
                    trackId = prefs[trackIdKey(userId)],
                    positionMs = (prefs[positionKey(userId)] ?: 0L).coerceAtLeast(0L),
                    shuffleEnabled = prefs[shuffleKey(userId)] ?: false,
                    repeatMode = repeatMode,
                    updatedAtMs = (prefs[updatedAtKey(userId)] ?: 0L).coerceAtLeast(0L),
                )
            }

    private fun trackIdKey(userId: String) = stringPreferencesKey("playback_${userId}_track_id")

    private fun positionKey(userId: String) = longPreferencesKey("playback_${userId}_position_ms")

    private fun shuffleKey(userId: String) = booleanPreferencesKey("playback_${userId}_shuffle_enabled")

    private fun updatedAtKey(userId: String) = longPreferencesKey("playback_${userId}_updated_at_ms")

    private fun repeatModeKey(userId: String) = stringPreferencesKey("playback_${userId}_repeat_mode")
}
