package com.mood.app.feature.player

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.mood.app.R
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import com.mood.app.ui.motion.rememberDeterministicArtworkPainter
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Queue-backed [HorizontalPager] for Now Playing artwork with feedback-loop prevention
 * (`isAnimatingFromPlayer` guard + `settledPage` dispatch), double-tap seek zones,
 * and deterministic gradient placeholders.
 */
@Composable
internal fun NowPlayingArtworkPager(
    queue: List<Track>,
    currentIndex: Int,
    fallbackTrack: Track,
    repeatMode: RepeatMode,
    positionMsProvider: () -> Long,
    durationMs: Long,
    accentColor: Color,
    onSwipeNext: () -> Unit,
    onSwipePrevious: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onSeekByDelta: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val effectiveQueue = if (queue.isNotEmpty()) queue else listOf(fallbackTrack)
    val safeIndex = currentIndex.coerceIn(0, effectiveQueue.lastIndex)

    val pagerState = rememberPagerState(
        initialPage = safeIndex,
        pageCount = { effectiveQueue.size },
    )
    var isAnimatingFromPlayer by remember { mutableStateOf(false) }
    var isUserDraggingActive by remember { mutableStateOf(false) }

    val latestCurrentIndex by rememberUpdatedState(safeIndex)
    val latestOnNext by rememberUpdatedState(onSwipeNext)
    val latestOnJump by rememberUpdatedState(onJumpToQueueIndex)
    val latestPositionMsProvider by rememberUpdatedState(positionMsProvider)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestOnSeekByDelta by rememberUpdatedState(onSeekByDelta)

    val haptic = LocalHapticFeedback.current
    var containerWidthPx by remember { mutableFloatStateOf(0f) }
    var seekFeedbackDirection by remember { mutableStateOf<SeekDirection?>(null) }
    var seekFeedbackToken by remember { mutableLongStateOf(0L) }

    LaunchedEffect(seekFeedbackToken) {
        if (seekFeedbackToken > 0L) {
            delay(650L)
            seekFeedbackDirection = null
        }
    }

    // Player -> Pager sync (guarded so programmatic scroll never fights user drag or loops back)
    LaunchedEffect(safeIndex, effectiveQueue.size) {
        val clamped = safeIndex.coerceIn(0, (pagerState.pageCount - 1).coerceAtLeast(0))
        if (!isUserDraggingActive && pagerState.currentPage != clamped) {
            isAnimatingFromPlayer = true
            try {
                if (abs(pagerState.currentPage - clamped) <= 3) {
                    pagerState.animateScrollToPage(clamped)
                } else {
                    pagerState.scrollToPage(clamped)
                }
            } finally {
                isAnimatingFromPlayer = false
            }
        }
    }

    // Track user drag state + Pager -> Player sync (dispatches only on settledPage)
    LaunchedEffect(pagerState) {
        launch {
            snapshotFlow { pagerState.isScrollInProgress to isAnimatingFromPlayer }
                .distinctUntilChanged()
                .collect { (scrolling, animating) ->
                    isUserDraggingActive = scrolling && !animating
                }
        }
        launch {
            snapshotFlow { pagerState.settledPage }
                .distinctUntilChanged()
                .collect { settledPage ->
                    if (isAnimatingFromPlayer) return@collect
                    when (PlayerGesturePolicy.computePagerSeekAction(settledPage, latestCurrentIndex)) {
                        PagerSeekAction.NO_OP -> Unit
                        PagerSeekAction.NEXT -> {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnNext()
                        }
                        PagerSeekAction.PREVIOUS -> {
                            // Route backward swipe to exact settled page so swiping past 3s changes
                            // track instead of restarting the current one and bouncing the pager back.
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnJump(settledPage)
                        }
                        PagerSeekAction.JUMP -> {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnJump(settledPage)
                        }
                    }
                }
        }
    }

    val rewind10sLabel = stringResource(R.string.np_seek_backward_10s)
    val forward10sLabel = stringResource(R.string.np_seek_forward_10s)

    Box(
        modifier = modifier
            .onSizeChanged { containerWidthPx = it.width.toFloat() }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(label = rewind10sLabel) {
                        latestOnSeekByDelta(-10_000L)
                        seekFeedbackDirection = SeekDirection.BACKWARD
                        seekFeedbackToken += 1L
                        true
                    },
                    CustomAccessibilityAction(label = forward10sLabel) {
                        latestOnSeekByDelta(10_000L)
                        seekFeedbackDirection = SeekDirection.FORWARD
                        seekFeedbackToken += 1L
                        true
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = repeatMode != RepeatMode.ONE && effectiveQueue.size > 1,
            pageSpacing = 14.dp,
            contentPadding = PaddingValues(0.dp),
            key = { page ->
                val item = effectiveQueue.getOrNull(page)
                if (item != null) "${item.id}#$page" else "page#$page"
            },
            modifier = Modifier
                .fillMaxSize()
                .systemGestureExclusion(),
        ) { page ->
            val pageTrack = effectiveQueue.getOrNull(page) ?: fallbackTrack

            ArtworkCard(
                track = pageTrack,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                            .coerceIn(-1f, 1f)
                        val absOffset = abs(pageOffset)
                        val scale = 1f - (absOffset * 0.08f)
                        scaleX = scale
                        scaleY = scale
                        alpha = 1f - (absOffset * 0.30f)
                    }
                    .pointerInput(pageTrack.id) {
                        detectTapGestures(
                            onDoubleTap = { tapOffset ->
                                val decision = PlayerGesturePolicy.evaluateDoubleTapSeek(
                                    tapX = tapOffset.x,
                                    containerWidthPx = containerWidthPx,
                                    currentPositionMs = latestPositionMsProvider(),
                                    durationMs = latestDurationMs,
                                ) ?: return@detectTapGestures
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnSeekByDelta(decision.deltaMs)
                                seekFeedbackDirection = decision.direction
                                seekFeedbackToken += 1L
                            },
                        )
                    },
            )
        }

        // Double-tap seek feedback pill (-10d / +10d)
        AnimatedVisibility(
            visible = seekFeedbackDirection != null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(240)),
            modifier = Modifier
                .align(
                    if (seekFeedbackDirection == SeekDirection.BACKWARD) {
                        Alignment.CenterStart
                    } else {
                        Alignment.CenterEnd
                    },
                )
                .padding(horizontal = 20.dp),
        ) {
            val isBackward = seekFeedbackDirection == SeekDirection.BACKWARD
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.background.copy(alpha = 0.80f),
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = if (isBackward) rewind10sLabel else forward10sLabel
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (isBackward) Icons.Rounded.FastRewind else Icons.Rounded.FastForward,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = if (isBackward) {
                            stringResource(R.string.np_seek_backward_10s_short)
                        } else {
                            stringResource(R.string.np_seek_forward_10s_short)
                        },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtworkCard(
    track: Track,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(20.dp)
    val isMetered = remember(context, track.id) {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.isActiveNetworkMetered == true
        }.getOrDefault(false)
    }
    val decodePx = if (isMetered) 600 else 1080
    val candidates = remember(track.id, track.artworkUrl, isMetered) {
        ArtworkUrlUpgrader.candidateUrlsForNowPlaying(
            artworkUrl = track.artworkUrl,
            trackId = track.id,
            isMeteredNetwork = isMetered,
        )
    }
    var candidateIndex by remember(track.id, track.artworkUrl, isMetered) { mutableIntStateOf(0) }
    val currentUrl = candidates.getOrNull(candidateIndex)

    val fallbackPainter = rememberDeterministicArtworkPainter(track.title)
    val imageRequest = remember(context, currentUrl, decodePx) {
        currentUrl?.takeIf { it.isNotBlank() }?.let { url ->
            ImageRequest.Builder(context)
                .data(url)
                .diskCacheKey(url)
                .memoryCacheKey("$url#$decodePx")
                .size(decodePx, decodePx)
                .precision(Precision.INEXACT)
                .crossfade(true)
                .build()
        }
    }

    Surface(
        modifier = modifier.shadow(elevation = 16.dp, shape = shape),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        if (imageRequest == null) {
            NowPlayingArtworkPlaceholder(title = track.title)
        } else {
            AsyncImage(
                model = imageRequest,
                contentDescription = stringResource(R.string.np_album_artwork_cd, track.title),
                placeholder = fallbackPainter,
                error = fallbackPainter,
                fallback = fallbackPainter,
                contentScale = ContentScale.Crop,
                onError = {
                    if (candidateIndex + 1 < candidates.size) {
                        candidateIndex += 1
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape),
            )
        }
    }
}

@Composable
internal fun NowPlayingArtworkPlaceholder(title: String = "") {
    val fallbackPalette = remember(title) {
        deterministicTitlePalette(title = title)
    }
    val placeholderBrush = remember(fallbackPalette) {
        smoothVerticalGradientBrush(
            from = fallbackPalette.glowTint,
            to = fallbackPalette.backgroundTint,
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(placeholderBrush),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = fallbackPalette.accent.copy(alpha = 0.85f),
            modifier = Modifier.size(72.dp),
        )
    }
}
