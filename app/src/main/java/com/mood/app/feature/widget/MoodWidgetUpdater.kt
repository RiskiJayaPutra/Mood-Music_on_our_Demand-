package com.mood.app.feature.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.repository.PlayerRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Observes shared [PlayerRepository.playbackState] on [applicationScope] and re-issues
 * Glance Home Widget updates only when track identity or play/pause state actually changes.
 */
@Singleton
class MoodWidgetUpdater internal constructor(
    private val playerRepository: PlayerRepository,
    private val applicationScope: CoroutineScope,
    private val updateWidgets: suspend () -> Unit,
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
    )

    private var observeJob: Job? = null

    fun ensureObserving() {
        if (observeJob?.isActive == true) return
        observeJob?.cancel()
        observeJob = applicationScope.launch {
            playerRepository.playbackState
                .map { state -> state.currentTrack?.id to state.isPlaying }
                .distinctUntilChanged()
                .collect {
                    runCatching { updateWidgets() }
                }
        }
    }
}
