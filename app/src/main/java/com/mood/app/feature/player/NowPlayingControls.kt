package com.mood.app.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.ShuffleMode
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.motion.rememberMoodHaptics
import com.mood.app.ui.theme.LocalMoodSemanticColors
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * Complete controls section for [NowPlayingScreen]: track header with spring-pop Like,
 * high-contrast non-snapping scrubber, and primary transport controls.
 */
@Composable
internal fun NowPlayingControlsSection(
    uiState: PlayerUiState,
    positionMsFlow: StateFlow<Long>,
    accentColor: Color,
    onToggleLike: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    onStartRadioClick: () -> Unit,
    onArtistClick: () -> Unit,
    onOpenLyricsClick: (() -> Unit)? = null,
    onOpenQueueClick: (() -> Unit)? = null,
    showBottomCueBar: Boolean = true,
) {
    val track = uiState.currentTrack ?: return
    val playbackError = uiState.playbackState.errorMessage?.takeIf { it.isNotBlank() }
    AnimatedVisibility(visible = playbackError != null) {
        Surface(
            onClick = onTogglePlayPause,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = playbackError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "Coba lagi",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
    TrackHeaderRow(
        title = track.title,
        artistName = track.artistName,
        isLiked = uiState.isLiked,
        onToggleLike = onToggleLike,
        onArtistClick = onArtistClick,
    )

    Spacer(modifier = Modifier.height(14.dp))

    PlaybackScrubber(
        positionMsFlow = positionMsFlow,
        durationMs = uiState.durationMs,
        accentColor = accentColor,
        onScrubChange = onScrubChange,
        onScrubCommit = onScrubCommit,
    )

    Spacer(modifier = Modifier.height(10.dp))

    TransportControlsRow(
        isPlaying = uiState.isPlaying,
        isBuffering = uiState.isBuffering,
        isPreparingNextTrack = uiState.isPreparingNextTrack,
        shuffleMode = uiState.shuffleMode,
        repeatMode = uiState.repeatMode,
        accentColor = accentColor,
        onToggleShuffle = onToggleShuffle,
        onSkipPrevious = onSkipPrevious,
        onTogglePlayPause = onTogglePlayPause,
        onSkipNext = onSkipNext,
        onCycleRepeat = onCycleRepeat,
    )

    if (showBottomCueBar && (onOpenLyricsClick != null || onOpenQueueClick != null)) {
        Spacer(modifier = Modifier.height(8.dp))
        NowPlayingBottomCueRow(
            onOpenLyrics = onOpenLyricsClick,
            onStartRadio = onStartRadioClick,
            onOpenQueue = onOpenQueueClick,
        )
    }
}

@Composable
private fun NowPlayingBottomCueRow(
    onOpenLyrics: (() -> Unit)?,
    onStartRadio: () -> Unit,
    onOpenQueue: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onOpenLyrics != null) {
            TextButton(
                onClick = onOpenLyrics,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lyrics,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Lirik",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }

        IconButton(
            onClick = onStartRadio,
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "Mulai MOOD Radio dari lagu ini" },
        ) {
            Icon(
                imageVector = Icons.Rounded.Radio,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }

        if (onOpenQueue != null) {
            TextButton(
                onClick = onOpenQueue,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Antrean",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }
    }
}

@Composable
private fun TrackHeaderRow(
    title: String,
    artistName: String,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    onArtistClick: () -> Unit,
) {
    val semanticColors = LocalMoodSemanticColors.current
    val haptics = rememberMoodHaptics()
    var likePopTrigger by remember { mutableStateOf(false) }
    val likeScale by animateFloatAsState(
        targetValue = if (likePopTrigger) 1.24f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        finishedListener = { likePopTrigger = false },
        label = "nowPlayingLikeScale",
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onArtistClick)
                    .semantics { contentDescription = "Buka halaman artis $artistName" }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = artistName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        IconButton(
            onClick = {
                if (isLiked) haptics.tick() else haptics.confirm()
                likePopTrigger = true
                onToggleLike()
            },
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = if (isLiked) "Hapus $title dari disukai" else "Sukai $title"
                },
        ) {
            Icon(
                imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = null,
                tint = if (isLiked) semanticColors.likedHeart else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(28.dp)
                    .graphicsLayer {
                        scaleX = likeScale
                        scaleY = likeScale
                    },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackScrubber(
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    accentColor: Color,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1L)
    val livePositionMs by positionMsFlow.collectAsStateWithLifecycle()
    var isSliding by remember { mutableStateOf(false) }
    var pendingCommitMs by remember { mutableStateOf<Long?>(null) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(pendingCommitMs) {
        val target = pendingCommitMs ?: return@LaunchedEffect
        delay(1_500L)
        if (pendingCommitMs == target) {
            pendingCommitMs = null
        }
    }

    val activePendingMs = pendingCommitMs?.takeIf { abs(livePositionMs - it) > 1_500L }
    val displayedPositionMs = when {
        isSliding -> (dragFraction * safeDurationMs).roundToLong().coerceIn(0L, safeDurationMs)
        activePendingMs != null -> activePendingMs.coerceIn(0L, safeDurationMs)
        else -> livePositionMs.coerceIn(0L, safeDurationMs)
    }
    val sliderFraction = if (isSliding) {
        dragFraction
    } else {
        (displayedPositionMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
    }
    val formattedCurrent = formatPlaybackMillis(displayedPositionMs)
    val formattedTotal = formatPlaybackMillis(durationMs.coerceAtLeast(0L))

    val thumbInteractionSource = remember { MutableInteractionSource() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = if (durationMs > 0L) sliderFraction else 0f,
            enabled = durationMs > 0L,
            onValueChange = { fraction ->
                val clamped = fraction.coerceIn(0f, 1f)
                isSliding = true
                pendingCommitMs = null
                dragFraction = clamped
                onScrubChange((clamped * safeDurationMs).roundToLong())
            },
            onValueChangeFinished = {
                val targetMs = (dragFraction * safeDurationMs).roundToLong()
                isSliding = false
                pendingCommitMs = targetMs
                onScrubCommit(targetMs)
            },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "Posisi pemutaran"
                    stateDescription = "$formattedCurrent dari $formattedTotal"
                },
            interactionSource = thumbInteractionSource,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.onSurface,
                activeTrackColor = accentColor,
                inactiveTrackColor = Color.White.copy(alpha = 0.26f),
            ),
            track = { sliderState ->
                SliderDefaults.Track(
                    modifier = Modifier.height(4.dp),
                    sliderState = sliderState,
                    colors = SliderDefaults.colors(
                        activeTrackColor = accentColor,
                        inactiveTrackColor = Color.White.copy(alpha = 0.26f),
                    ),
                    thumbTrackGapSize = 0.dp,
                    drawTick = { _, _ -> },
                    drawStopIndicator = null,
                )
            },
            thumb = {
                SliderDefaults.Thumb(
                    modifier = Modifier
                        .height(22.dp)
                        .width(12.dp)
                        .padding(vertical = 5.dp),
                    thumbSize = DpSize(12.dp, 12.dp),
                    interactionSource = thumbInteractionSource,
                    colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.onSurface),
                )
            },
        )

        Spacer(modifier = Modifier.height(2.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatPlaybackMillis(displayedPositionMs),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatPlaybackMillis(durationMs.coerceAtLeast(0L)),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TransportControlsRow(
    isPlaying: Boolean,
    isBuffering: Boolean,
    isPreparingNextTrack: Boolean,
    shuffleMode: ShuffleMode,
    repeatMode: RepeatMode,
    accentColor: Color,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onCycleRepeat: () -> Unit,
) {
    val haptics = rememberMoodHaptics()
    val reducedMotion = LocalReducedMotion.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shuffleActive = shuffleMode != ShuffleMode.OFF
        val shuffleStateText = when (shuffleMode) {
            ShuffleMode.OFF -> "Mati"
            ShuffleMode.BALANCED -> "Acak Seimbang"
            ShuffleMode.SMART -> "Smart Shuffle"
        }
        val playPauseDesc = when {
            isBuffering -> "Memuat pemutaran"
            isPlaying -> "Jeda"
            else -> "Putar"
        }
        val skipNextDesc = if (isPreparingNextTrack) "Menyiapkan lagu berikutnya" else "Lagu berikutnya"
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(
                onClick = {
                    haptics.toggle()
                    onToggleShuffle()
                },
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = "Mode acak"
                        stateDescription = shuffleStateText
                    },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shuffle,
                    contentDescription = null,
                    tint = if (shuffleActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (shuffleMode == ShuffleMode.SMART) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 5.dp)
                        .size(13.dp),
                )
            }
            if (shuffleActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 5.dp)
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                )
            }
        }

        IconButton(
            onClick = {
                haptics.tick()
                onSkipPrevious()
            },
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "Lagu sebelumnya" },
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(34.dp),
            )
        }

        FilledIconButton(
            onClick = {
                haptics.toggle()
                onTogglePlayPause()
            },
            modifier = Modifier
                .size(68.dp)
                .semantics { contentDescription = playPauseDesc },
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.onSurface,
                contentColor = MaterialTheme.colorScheme.background,
            ),
        ) {
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.8.dp,
                    color = MaterialTheme.colorScheme.background,
                )
            } else {
                AnimatedContent(
                    targetState = isPlaying,
                    transitionSpec = {
                        if (reducedMotion) {
                            fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        } else {
                            (fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.82f)) togetherWith
                                (fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.82f))
                        }
                    },
                    label = "playPauseIconMorph",
                ) { playing ->
                    Icon(
                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }
        }

        IconButton(
            onClick = {
                haptics.tick()
                onSkipNext()
            },
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = skipNextDesc },
        ) {
            if (isPreparingNextTrack) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.4.dp,
                    color = accentColor,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        val repeatStateText = when (repeatMode) {
            RepeatMode.OFF -> "Mati"
            RepeatMode.ALL -> "Semua lagu"
            RepeatMode.ONE -> "Satu lagu"
        }
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(
                onClick = {
                    haptics.toggle()
                    onCycleRepeat()
                },
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = "Mode ulangi"
                        stateDescription = repeatStateText
                    },
            ) {
                val repeatIcon = if (repeatMode == RepeatMode.ONE) {
                    Icons.Rounded.RepeatOne
                } else {
                    Icons.Rounded.Repeat
                }
                val repeatTint = if (repeatMode == RepeatMode.OFF) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    accentColor
                }
                Icon(
                    imageVector = repeatIcon,
                    contentDescription = null,
                    tint = repeatTint,
                )
            }
            if (repeatMode != RepeatMode.OFF) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 5.dp)
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                )
            }
        }
    }
}
