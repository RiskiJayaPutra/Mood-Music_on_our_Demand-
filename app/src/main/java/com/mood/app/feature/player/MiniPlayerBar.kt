package com.mood.app.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.ui.components.TrackArtwork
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

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .onSizeChanged { containerWidthPx = it.width.toFloat() },
        contentAlignment = Alignment.Center,
    ) {
        // Horizontal skip backdrop hint
        AnimatedVisibility(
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
                        contentDescription = "Lagu sebelumnya",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = if (isNext) "Lagu berikutnya" else "Lagu sebelumnya",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (isNext) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Lagu berikutnya",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // Vertical swipe-down dismiss backdrop hint
        AnimatedVisibility(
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
                    contentDescription = "Tutup pemutar",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Lepas untuk tutup pemutar",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val playPauseActionLabel = if (uiState.isPlaying) "Jeda" else "Putar"
        val playPauseContentDesc = when {
            uiState.isBuffering -> "Memuat pemutaran"
            uiState.isPlaying -> "Jeda"
            else -> "Putar"
        }
        val skipNextContentDesc = if (uiState.isPreparingNextTrack) {
            "Menyiapkan lagu berikutnya"
        } else {
            "Lagu berikutnya"
        }

        Surface(
            onClick = onOpenNowPlaying,
            modifier = Modifier
                .fillMaxWidth()
                .systemGestureExclusion()
                .semantics {
                    customActions = buildList {
                        add(
                            CustomAccessibilityAction(label = "Lagu sebelumnya") {
                                currentOnSkipPrevious()
                                true
                            },
                        )
                        add(
                            CustomAccessibilityAction(label = "Lagu berikutnya") {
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
                                CustomAccessibilityAction(label = "Tutup pemutar") {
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
                .pointerInput(track.id) {
                    detectHorizontalDragGestures(
                        onDragStart = { skipHapticFired = false },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val maxTravel = (containerWidthPx * 0.34f).coerceAtLeast(110f)
                            val nextValue = (offsetX.value + dragAmount).coerceIn(-maxTravel, maxTravel)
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
                        },
                        onDragCancel = {
                            skipHapticFired = false
                            coroutineScope.launch {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                )
                            }
                        },
                        onDragEnd = {
                            skipHapticFired = false
                            val action = PlayerGesturePolicy.evaluateMiniPlayerSwipe(
                                offsetX = offsetX.value,
                                containerWidthPx = containerWidthPx,
                            )
                            when (action) {
                                SwipeTrackAction.NEXT -> currentOnSkipNext()
                                SwipeTrackAction.PREVIOUS -> currentOnSkipPrevious()
                                SwipeTrackAction.NONE -> Unit
                            }
                            coroutineScope.launch {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                )
                            }
                        },
                    )
                }
                .pointerInput(track.id, onDismiss != null) {
                    if (currentOnDismiss == null) return@pointerInput
                    detectVerticalDragGestures(
                        onDragStart = { dismissHapticFired = false },
                        onVerticalDrag = { change, dragAmount ->
                            val candidate = (offsetY.value + dragAmount).coerceIn(0f, dismissThresholdPx * 1.8f)
                            if (candidate > 0f || offsetY.value > 0f) {
                                change.consume()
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
                        },
                        onDragCancel = {
                            dismissHapticFired = false
                            coroutineScope.launch {
                                offsetY.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                )
                            }
                        },
                        onDragEnd = {
                            dismissHapticFired = false
                            val shouldDismiss = PlayerGesturePolicy.evaluatePullDownCollapse(
                                offsetY = offsetY.value,
                                thresholdPx = dismissThresholdPx,
                            )
                            coroutineScope.launch {
                                if (shouldDismiss) {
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
                        },
                    )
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
    LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier
            .fillMaxWidth()
            .height(2.5.dp),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant,
        strokeCap = StrokeCap.Butt,
        drawStopIndicator = {},
    )
}
