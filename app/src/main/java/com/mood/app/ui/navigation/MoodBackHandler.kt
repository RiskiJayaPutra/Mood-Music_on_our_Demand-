package com.mood.app.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

/**
 * Predictive-back-ready back interceptor (`UIUX-027`) backed by AndroidX `NavigationBackHandler`
 * whenever a `NavigationEventDispatcherOwner` is present, with a safe `BackHandler` fallback for
 * standalone Compose test hosts.
 */
@Composable
fun MoodBackHandler(
    enabled: Boolean = true,
    onBack: () -> Unit,
) {
    if (LocalNavigationEventDispatcherOwner.current != null) {
        val state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
        NavigationBackHandler(
            state = state,
            isBackEnabled = enabled,
            onBackCompleted = onBack,
        )
    } else {
        BackHandler(enabled = enabled, onBack = onBack)
    }
}
