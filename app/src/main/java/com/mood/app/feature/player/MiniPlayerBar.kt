package com.mood.app.feature.player

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.ui.components.MoodLinearProgressBar
import com.mood.app.ui.components.MoodLinearProgressBar
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.theme.MoodTestTags
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Persistent mini-player bar docked directly above the bottom [androidx.compose.material3.NavigationBar].
 * Horizontal swipe skips to next/previous track with haptic latch; downward swipe dismisses playback.
 */
@Composable
fun MiniPlayerBar(
    uiState: PlayerUiState,
    onOpenNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit = {},
    onDismiss: (() -> Unit)? = null,
    positionMsFlow: StateFlow<Long>? = null,
    modifier: Modifier = Modifier,
) {
    val track = uiState.currentTrack ?: return
    val durationMs = uiState.durationMs.coerceAtLeast(1L)

    val context = LocalContext.current
    val hintPrefs = remember(context) {
        context.getSharedPreferences("mood_ui_hints", Context.MODE_PRIVATE)
    }
    var showSwipeHint by remember {
        mutableStateOf(!hintPrefs.getBoolean("mini_player_swipe_hint_seen", false))
    }
    val dismissSwipeHint: () -> Unit = remember(hintPrefs) {
        {
            if (showSwipeHint) {
                showSwipeHint = false
                hintPrefs.edit().putBoolean("mini_player_swipe_hint_seen", true).apply()
            }
        }
    }

    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    var containerWidthPx by remember { mutableFloatStateOf(0f) }
    var skipHapticFired by remember { mutableStateOf(false) }
    var dismissHapticFired by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val dismissThresholdPx = with(LocalDensity.current) { 56.dp.toPx() }

    val currentOnSkipNext by rememberUpdatedState(onSkipNext)
    val currentOnSkipPrevious by rememberUpdatedState(onSkipPrevious)
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(track.id) {
        offsetX.snapTo(0f)
        offsetY.snapTo(0f)
    }

    val hasDismiss = onDismiss != null
    val revealSkipHint by remember {
        derivedStateOf {
            containerWidthPx > 0f &&
                abs(offsetX.value) >= containerWidthPx * PlayerGesturePolicy.MINI_PLAYER_SKIP_REVEAL_FRACTION
        }
    }
    val revealDismissHint by remember(hasDismiss, dismissThresholdPx) {
        derivedStateOf {
            hasDismiss && offsetY.value >= dismissThresholdPx * 0.45f
        }
    }
    val isSkipNext by remember {
        derivedStateOf { offsetX.value < 0f }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        AnimatedVisibility(
            visible = showSwipeHint,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(140)),
        ) {
            Surface(
                onClick = dismissSwipeHint,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(bottom = 4.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.np_mini_swipe_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.np_mini_dismiss_swipe_hint_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .onSizeChanged { containerWidthPx = it.width.toFloat() },
        contentAlignment = Alignment.Center,
    ) {
        // Horizontal skip backdrop hint
        androidx.compose.animation.AnimatedVisibility(
            visible = revealSkipHint && !revealDismissHint,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.matchParentSize(),
        ) {
            val isNext = isSkipNext
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (isNext) Arrangement.End else Arrangement.Start,
            ) {
                if (!isNext) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = stringResource(R.string.player_previous),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = if (isNext) {
                        stringResource(R.string.player_next)
                    } else {
                        stringResource(R.string.player_previous)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (isNext) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = stringResource(R.string.player_next),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // Vertical swipe-down dismiss backdrop hint
        androidx.compose.animation.AnimatedVisibility(
            visible = revealDismissHint,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(120)),
            modifier = Modifier.matchParentSize(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.30f))
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.np_mini_close_player),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.np_mini_release_to_close),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val previousTrackLabel = stringResource(R.string.player_previous)
        val nextTrackLabel = stringResource(R.string.player_next)
        val closePlayerLabel = stringResource(R.string.np_mini_close_player)
        val playPauseActionLabel = if (uiState.isPlaying) {
            stringResource(R.string.player_pause)
        } else {
            stringResource(R.string.player_play)
        }
        val playPauseContentDesc = when {
            uiState.isBuffering -> stringResource(R.string.np_buffering_playback)
            uiState.isPlaying -> stringResource(R.string.player_pause)
            else -> stringResource(R.string.player_play)
        }
        val skipNextContentDesc = if (uiState.isPreparingNextTrack) {
            stringResource(R.string.np_preparing_next_track)
        } else {
            nextTrackLabel
        }

        Surface(
            onClick = onOpenNowPlaying,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(MoodTestTags.MINI_PLAYER_BAR)
                .systemGestureExclusion()
                .semantics {
                    customActions = buildList {
                        add(
                            CustomAccessibilityAction(label = previousTrackLabel) {
                                currentOnSkipPrevious()
                                true
                            },
                        )
                        add(
                            CustomAccessibilityAction(label = nextTrackLabel) {
                                currentOnSkipNext()
                                true
                            },
                        )
                        add(
                            CustomAccessibilityAction(label = playPauseActionLabel) {
                                onTogglePlayPause()
                                true
                            },
                        )
                        if (hasDismiss) {
                            add(
                                CustomAccessibilityAction(label = closePlayerLabel) {
                                    currentOnDismiss?.invoke()
                                    true
                                },
                            )
                        }
                    }
                }
                .graphicsLayer {
                    translationX = offsetX.value
                    translationY = offsetY.value
                    val dismissAlpha = if (dismissThresholdPx > 0f && offsetY.value > 0f) {
                        (1f - (offsetY.value / (dismissThresholdPx * 2.1f))).coerceIn(0.35f, 1f)
                    } else {
                        1f
                    }
                    alpha = dismissAlpha
                }
                .pointerInput(track.id, hasDismiss) {
                    // Single axis-locked gesture detector so diagonal drags never slide X and Y at once.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var lockedHorizontal: Boolean? = null
                        var initialDeltaX = 0f
                        var initialDeltaY = 0f

                        val dragStart = awaitTouchSlopOrCancellation(down.id) { change, over ->
                            val absX = abs(over.x)
                            val absY = abs(over.y)
                            val canDragVertical = hasDismiss && currentOnDismiss != null && over.y > 0f
                            when {
                                absX >= absY -> {
                                    lockedHorizontal = true
                                    initialDeltaX = over.x
                                    change.consume()
                                }
                                canDragVertical -> {
                                    lockedHorizontal = false
                                    initialDeltaY = over.y
                                    change.consume()
                                }
                                else -> return@awaitTouchSlopOrCancellation
                            }
                        } ?: return@awaitEachGesture

                        when (lockedHorizontal) {
                            true -> {
                                skipHapticFired = false
                                val maxTravel = (containerWidthPx * 0.34f).coerceAtLeast(110f)
                                val applyHorizontal: (Float) -> Unit = { deltaX ->
                                    val nextValue = (offsetX.value + deltaX).coerceIn(-maxTravel, maxTravel)
                                    val crossed = PlayerGesturePolicy.evaluateMiniPlayerSwipe(
                                        offsetX = nextValue,
                                        containerWidthPx = containerWidthPx,
                                    ) != SwipeTrackAction.NONE
                                    if (crossed && !skipHapticFired) {
                                        skipHapticFired = true
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else if (!crossed) {
                                        skipHapticFired = false
                                    }
                                    coroutineScope.launch { offsetX.snapTo(nextValue) }
                                }
                                applyHorizontal(initialDeltaX)
                                val completed = drag(dragStart.id) { change ->
                                    val dx = change.positionChange().x
                                    if (dx != 0f) {
                                        change.consume()
                                        applyHorizontal(dx)
                                    }
                                }
                                skipHapticFired = false
                                if (completed) {
                                    val action = PlayerGesturePolicy.evaluateMiniPlayerSwipe(
                                        offsetX = offsetX.value,
                                        containerWidthPx = containerWidthPx,
                                    )
                                    when (action) {
                                        SwipeTrackAction.NEXT -> {
                                            dismissSwipeHint()
                                            currentOnSkipNext()
                                        }
                                        SwipeTrackAction.PREVIOUS -> {
                                            dismissSwipeHint()
                                            currentOnSkipPrevious()
                                        }
                                        SwipeTrackAction.NONE -> Unit
                                    }
                                }
                                coroutineScope.launch {
                                    offsetX.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    )
                                }
                            }
                            false -> {
                                dismissHapticFired = false
                                val applyVertical: (Float) -> Unit = { deltaY ->
                                    val candidate = (offsetY.value + deltaY).coerceIn(0f, dismissThresholdPx * 1.8f)
                                    val crossed = PlayerGesturePolicy.evaluatePullDownCollapse(
                                        offsetY = candidate,
                                        thresholdPx = dismissThresholdPx,
                                    )
                                    if (crossed && !dismissHapticFired) {
                                        dismissHapticFired = true
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else if (!crossed) {
                                        dismissHapticFired = false
                                    }
                                    coroutineScope.launch { offsetY.snapTo(candidate) }
                                }
                                applyVertical(initialDeltaY)
                                val completed = drag(dragStart.id) { change ->
                                    val dy = change.positionChange().y
                                    val candidate = (offsetY.value + dy).coerceIn(0f, dismissThresholdPx * 1.8f)
                                    if (candidate > 0f || offsetY.value > 0f) {
                                        change.consume()
                                        applyVertical(dy)
                                    }
                                }
                                dismissHapticFired = false
                                val shouldDismiss = completed && PlayerGesturePolicy.evaluatePullDownCollapse(
                                    offsetY = offsetY.value,
                                    thresholdPx = dismissThresholdPx,
                                )
                                coroutineScope.launch {
                                    if (shouldDismiss) {
                                        dismissSwipeHint()
                                        offsetY.animateTo(dismissThresholdPx * 2f, animationSpec = tween(140))
                                        currentOnDismiss?.invoke()
                                        offsetY.snapTo(0f)
                                    } else {
                                        offsetY.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        )
                                    }
                                }
                            }
                            null -> Unit
                        }
                    }
                },
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            shadowElevation = 6.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TrackArtwork(
                        artworkUrl = track.artworkUrl,
                        contentDescription = null,
                        fallbackTitle = track.title,
                        sizeDp = 44,
                        cornerDp = 8,
                    )

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.artistName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    IconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = playPauseContentDesc },
                    ) {
                        if (uiState.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            Icon(
                                imageVector = if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    IconButton(
                        onClick = onSkipNext,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = skipNextContentDesc },
                    ) {
                        if (uiState.isPreparingNextTrack) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                MiniPlayerProgressLine(
                    positionMsFlow = positionMsFlow,
                    fallbackPositionMs = uiState.displayPositionMs,
                    durationMs = durationMs,
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                    modifier = Modifier.background(MaterialTheme.colorScheme.surface),
                )
            }
        }
    }
    }
}

@Composable
private fun MiniPlayerProgressLine(
    positionMsFlow: StateFlow<Long>?,
    fallbackPositionMs: Long,
    durationMs: Long,
) {
    val livePositionMs = if (positionMsFlow != null) {
        positionMsFlow.collectAsStateWithLifecycle().value
    } else {
        fallbackPositionMs
    }
    val progress = (livePositionMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
    MoodLinearProgressBar(
        progress = { progress },
        height = 2.5.dp,
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant,
    )
}
