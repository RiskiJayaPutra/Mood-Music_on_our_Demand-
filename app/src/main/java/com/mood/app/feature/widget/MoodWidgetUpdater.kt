package com.mood.app.feature.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.repository.PlayerRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Lightweight persisted snapshot of the last known widget track so the Home Widget never
 * blanks out after process death before [PlayerRepository] restores its queue.
 */
data class WidgetTrackSnapshot(
    val trackId: String,
    val title: String,
    val artistName: String,
    val isPlaying: Boolean,
)

object MoodWidgetSnapshotStore {
    private const val PREFS_NAME = "mood_widget_snapshot"
    private const val KEY_TRACK_ID = "track_id"
    private const val KEY_TITLE = "title"
    private const val KEY_ARTIST = "artist"
    private const val KEY_IS_PLAYING = "is_playing"

    fun save(context: Context, state: PlaybackState) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val track = state.currentTrack
        if (track == null) {
            prefs.edit().putBoolean(KEY_IS_PLAYING, false).apply()
            return
        }
        prefs.edit()
            .putString(KEY_TRACK_ID, track.id)
            .putString(KEY_TITLE, track.title)
            .putString(KEY_ARTIST, track.artistName)
            .putBoolean(KEY_IS_PLAYING, state.isPlaying)
            .apply()
    }

    fun read(context: Context): WidgetTrackSnapshot? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val trackId = prefs.getString(KEY_TRACK_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        val title = prefs.getString(KEY_TITLE, null)?.takeIf { it.isNotBlank() } ?: return null
        val artist = prefs.getString(KEY_ARTIST, "").orEmpty()
        return WidgetTrackSnapshot(
            trackId = trackId,
            title = title,
            artistName = artist,
            isPlaying = false,
        )
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}

/**
 * Observes shared [PlayerRepository.playbackState] on [applicationScope] and re-issues
 * Glance Home Widget updates only when track identity, play/pause, or buffering state changes.
 */
@Singleton
class MoodWidgetUpdater internal constructor(
    private val playerRepository: PlayerRepository,
    private val applicationScope: CoroutineScope,
    private val updateWidgets: suspend () -> Unit,
    private val persistSnapshot: (PlaybackState) -> Unit = {},
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        playerRepository: PlayerRepository,
        @ApplicationScope applicationScope: CoroutineScope,
    ) : this(
        playerRepository = playerRepository,
        applicationScope = applicationScope,
        updateWidgets = { MoodPlaybackWidget().updateAll(context) },
        persistSnapshot = { state -> MoodWidgetSnapshotStore.save(context, state) },
    )

    private val observing = AtomicBoolean(false)
    private var observeJob: Job? = null

    private data class WidgetStateKey(
        val trackId: String?,
        val isPlaying: Boolean,
        val isBuffering: Boolean,
    )

    fun ensureObserving() {
        if (!observing.compareAndSet(false, true)) return
        val job = applicationScope.launch {
            playerRepository.playbackState
                .map { state ->
                    WidgetStateKey(
                        trackId = state.currentTrack?.id,
                        isPlaying = state.isPlaying,
                        isBuffering = state.isBuffering,
                    ) to state
                }
                .distinctUntilChanged { old, new -> old.first == new.first }
                .collect { (_, state) ->
                    runCatching { persistSnapshot(state) }
                    runCatching { updateWidgets() }
                }
        }
        job.invokeOnCompletion {
            observing.set(false)
        }
        observeJob = job
    }
}
