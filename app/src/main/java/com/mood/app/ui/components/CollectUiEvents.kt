package com.mood.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Lifecycle-safe collector for one-shot UI events (`Channel.receiveAsFlow()` / `SharedFlow`).
 * Collects strictly while the host lifecycle is at least [Lifecycle.State.STARTED] and dispatches
 * on [Dispatchers.Main.immediate] so events are neither delivered while stopped nor dropped during
 * transient recompositions.
 */
@Composable
fun <T> CollectUiEvents(
    events: Flow<T>,
    onEvent: (T) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnEvent by rememberUpdatedState(onEvent)

    LaunchedEffect(events, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.Main.immediate) {
                events.collect { event ->
                    latestOnEvent(event)
                }
            }
        }
    }
}
