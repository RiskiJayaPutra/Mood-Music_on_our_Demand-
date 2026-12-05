package com.mood.app.feature.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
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
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.theme.LocalMoodSemanticColors
import com.mood.app.ui.theme.MoodColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

/**
 * Complete controls section for [NowPlayingScreen]: track header with spring-pop Like,
 * non-snapping scrubber, transport controls, and bottom utility row with active mini status badges.
 */
@Composable
internal fun NowPlayingControlsSection(
    uiState: PlayerUiState,
    accentColor: Color,
    showLyrics: Boolean,
    onToggleLike: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLyricsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onOpenQueueClick: () -> Unit,
    onOpenSleepTimerClick: () -> Unit,
    onOpenAudioEffectsClick: () -> Unit,
    onStartRadioClick: () -> Unit,
    onArtistClick: () -> Unit,
) {
    val track = uiState.currentTrack ?: return
    TrackHeaderRow(
        title = track.title,
        artistName = track.artistName,
        isLiked = uiState.isLiked,
        onToggleLike = onToggleLike,
        onStartRadioClick = onStartRadioClick,
        onArtistClick = onArtistClick,
    )

    Spacer(modifier = Modifier.height(14.dp))

    PlaybackScrubber(
        positionMs = uiState.displayPositionMs,
        durationMs = uiState.durationMs,
        accentColor = accentColor,
        onScrubChange = onScrubChange,
        onScrubCommit = onScrubCommit,
    )

    Spacer(modifier = Modifier.height(10.dp))

    TransportControlsRow(
        isPlaying = uiState.isPlaying,
        isBuffering = uiState.isBuffering,
        shuffleMode = uiState.shuffleMode,
        repeatMode = uiState.repeatMode,
        accentColor = accentColor,
        onToggleShuffle = onToggleShuffle,
        onSkipPrevious = onSkipPrevious,
        onTogglePlayPause = onTogglePlayPause,
        onSkipNext = onSkipNext,
        onCycleRepeat = onCycleRepeat,
    )

    Spacer(modifier = Modifier.height(14.dp))

    val speedNonDefault = abs(uiState.audioSettings.playbackSpeed - 1.0f) >= 0.02f
    val pitchNonDefault = abs(uiState.audioSettings.playbackPitch - 1.0f) >= 0.02f
    val audioEffectsActive = uiState.audioSettings.equalizer.isEffectivelyActive ||
        speedNonDefault ||
        pitchNonDefault

    val effectsBadge = when {
        speedNonDefault -> String.format(Locale.US, "%.2gx", uiState.audioSettings.playbackSpeed)
        uiState.audioSettings.equalizer.isEffectivelyActive -> "EQ"
        pitchNonDefault -> "Nada"
        else -> null
    }

    val sleepBadge = when (val timer = uiState.sleepTimer) {
        is SleepTimerState.Countdown -> {
            val mins = ceil(timer.remainingMs / 60_000.0).toInt().coerceAtLeast(1)
            "${mins}m"
        }
        is SleepTimerState.EndOfTrack -> "Akhir"
        SleepTimerState.Off -> null
    }

    SecondaryActionsRow(
        trackTitle = track.title,
        isLocalDeviceTrack = track.isLocalDeviceTrack,
        isDownloadAllowed = track.isDownloadAllowed,
        downloadState = uiState.downloadState,
        queueCount = uiState.queue.size,
        showLyrics = showLyrics,
        sleepTimerActive = uiState.sleepTimer !is SleepTimerState.Off,
        sleepTimerBadge = sleepBadge,
        audioEffectsActive = audioEffectsActive,
        audioEffectsBadge = effectsBadge,
        accentColor = accentColor,
        onToggleLyricsClick = onToggleLyricsClick,
        onOpenSleepTimerClick = onOpenSleepTimerClick,
        onOpenAudioEffectsClick = onOpenAudioEffectsClick,
        onDownloadClick = onDownloadClick,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onOpenQueueClick = onOpenQueueClick,
    )
}

@Composable
private fun TrackHeaderRow(
    title: String,
    artistName: String,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    onStartRadioClick: () -> Unit,
    onArtistClick: () -> Unit,
) {
    val semanticColors = LocalMoodSemanticColors.current
    val haptic = LocalHapticFeedback.current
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
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MoodColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onArtistClick)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = artistName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MoodColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Cari artis $artistName",
                    tint = MoodColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        IconButton(
            onClick = onStartRadioClick,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Radio,
                contentDescription = "Mulai MOOD Radio dari $title",
                tint = MoodColors.TextSecondary,
                modifier = Modifier.size(24.dp),
            )
        }

        IconButton(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                likePopTrigger = true
                onToggleLike()
            },
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = if (isLiked) "Hapus $title dari disukai" else "Sukai $title",
                tint = if (isLiked) semanticColors.likedHeart else MoodColors.TextSecondary,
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
    positionMs: Long,
    durationMs: Long,
    accentColor: Color,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1L)
    var isSliding by remember { mutableStateOf(false) }
    var pendingCommitMs by remember { mutableStateOf<Long?>(null) }
    var sliderFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(pendingCommitMs) {
        val target = pendingCommitMs ?: return@LaunchedEffect
        delay(1_500L)
        if (pendingCommitMs == target) {
            pendingCommitMs = null
        }
    }

    LaunchedEffect(positionMs, safeDurationMs, isSliding, pendingCommitMs) {
        val pending = pendingCommitMs
        if (pending != null) {
            if (!isSliding && abs(positionMs - pending) <= 1_500L) {
                pendingCommitMs = null
                sliderFraction = (positionMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
            }
        } else if (!isSliding) {
            sliderFraction = (positionMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
        }
    }

    val displayedPositionMs = when {
        isSliding -> (sliderFraction * safeDurationMs).roundToLong().coerceIn(0L, safeDurationMs)
        pendingCommitMs != null -> (pendingCommitMs ?: positionMs).coerceIn(0L, safeDurationMs)
        else -> positionMs.coerceIn(0L, safeDurationMs)
    }

    val thumbInteractionSource = remember { MutableInteractionSource() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = sliderFraction,
            onValueChange = { fraction ->
                val clamped = fraction.coerceIn(0f, 1f)
                isSliding = true
                pendingCommitMs = null
                sliderFraction = clamped
                onScrubChange((clamped * safeDurationMs).roundToLong())
            },
            onValueChangeFinished = {
                val targetMs = (sliderFraction * safeDurationMs).roundToLong()
                isSliding = false
                pendingCommitMs = targetMs
                onScrubCommit(targetMs)
            },
            modifier = Modifier.fillMaxWidth(),
            interactionSource = thumbInteractionSource,
            colors = SliderDefaults.colors(
                thumbColor = MoodColors.TextPrimary,
                activeTrackColor = accentColor,
                inactiveTrackColor = MoodColors.TextPrimary.copy(alpha = 0.22f),
            ),
            track = { sliderState ->
                SliderDefaults.Track(
                    modifier = Modifier.height(4.dp),
                    sliderState = sliderState,
                    colors = SliderDefaults.colors(
                        activeTrackColor = accentColor,
                        inactiveTrackColor = MoodColors.TextPrimary.copy(alpha = 0.22f),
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
                    colors = SliderDefaults.colors(thumbColor = MoodColors.TextPrimary),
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
                style = MaterialTheme.typography.labelSmall,
                color = MoodColors.TextSecondary,
            )
            Text(
                text = formatPlaybackMillis(durationMs.coerceAtLeast(0L)),
                style = MaterialTheme.typography.labelSmall,
                color = MoodColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun TransportControlsRow(
    isPlaying: Boolean,
    isBuffering: Boolean,
    shuffleMode: ShuffleMode,
    repeatMode: RepeatMode,
    accentColor: Color,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onCycleRepeat: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shuffleActive = shuffleMode != ShuffleMode.OFF
        val shuffleDescription = when (shuffleMode) {
            ShuffleMode.OFF -> "Mode acak: Mati"
            ShuffleMode.BALANCED -> "Mode acak: Acak Seimbang"
            ShuffleMode.SMART -> "Mode acak: Smart Shuffle"
        }
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            IconButton(
                onClick = onToggleShuffle,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shuffle,
                    contentDescription = shuffleDescription,
                    tint = if (shuffleActive) accentColor else MoodColors.TextSecondary,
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
        }

        IconButton(
            onClick = onSkipPrevious,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = "Lagu sebelumnya",
                tint = MoodColors.TextPrimary,
                modifier = Modifier.size(34.dp),
            )
        }

        FilledIconButton(
            onClick = onTogglePlayPause,
            modifier = Modifier.size(68.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MoodColors.TextPrimary,
                contentColor = MoodColors.Background,
            ),
        ) {
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.8.dp,
                    color = MoodColors.Background,
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Jeda" else "Putar",
                    modifier = Modifier.size(36.dp),
                )
            }
        }

        IconButton(
            onClick = onSkipNext,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = "Lagu berikutnya",
                tint = MoodColors.TextPrimary,
                modifier = Modifier.size(34.dp),
            )
        }

        IconButton(
            onClick = onCycleRepeat,
            modifier = Modifier.size(48.dp),
        ) {
            val repeatIcon = if (repeatMode == RepeatMode.ONE) {
                Icons.Rounded.RepeatOne
            } else {
                Icons.Rounded.Repeat
            }
            val repeatTint = if (repeatMode == RepeatMode.OFF) {
                MoodColors.TextSecondary
            } else {
                accentColor
            }
            val repeatDescription = when (repeatMode) {
                RepeatMode.OFF -> "Mode ulangi: Mati"
                RepeatMode.ALL -> "Mode ulangi: Semua"
                RepeatMode.ONE -> "Mode ulangi: Satu lagu"
            }
            Icon(
                imageVector = repeatIcon,
                contentDescription = repeatDescription,
                tint = repeatTint,
            )
        }
    }
}

@Composable
private fun SecondaryActionsRow(
    trackTitle: String,
    isLocalDeviceTrack: Boolean,
    isDownloadAllowed: Boolean,
    downloadState: DownloadState,
    queueCount: Int,
    showLyrics: Boolean,
    sleepTimerActive: Boolean,
    sleepTimerBadge: String?,
    audioEffectsActive: Boolean,
    audioEffectsBadge: String?,
    accentColor: Color,
    onToggleLyricsClick: () -> Unit,
    onOpenSleepTimerClick: () -> Unit,
    onOpenAudioEffectsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onOpenQueueClick: () -> Unit,
) {
    var showConfirmRemoveDownload by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onToggleLyricsClick,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = if (showLyrics) {
                    "Tampilkan sampul $trackTitle"
                } else {
                    "Tampilkan lirik $trackTitle"
                },
                tint = if (showLyrics) accentColor else MoodColors.TextSecondary,
            )
        }

        UtilityBadgedIconButton(
            onClick = onOpenAudioEffectsClick,
            badgeText = audioEffectsBadge,
            accentColor = accentColor,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = "Equalizer dan kecepatan putar",
                tint = if (audioEffectsActive) accentColor else MoodColors.TextSecondary,
            )
        }

        UtilityBadgedIconButton(
            onClick = onOpenSleepTimerClick,
            badgeText = sleepTimerBadge,
            accentColor = accentColor,
        ) {
            Icon(
                imageVector = Icons.Rounded.Bedtime,
                contentDescription = if (sleepTimerActive) {
                    "Kelola sleep timer aktif"
                } else {
                    "Atur sleep timer"
                },
                tint = if (sleepTimerActive) accentColor else MoodColors.TextSecondary,
            )
        }

        IconButton(
            onClick = {
                val isRemovable = downloadState is DownloadState.Completed ||
                    downloadState is DownloadState.Queued ||
                    downloadState is DownloadState.Downloading
                if (isRemovable) {
                    showConfirmRemoveDownload = true
                } else {
                    onDownloadClick()
                }
            },
            enabled = !isLocalDeviceTrack && isDownloadAllowed,
            modifier = Modifier.size(48.dp),
        ) {
            when {
                isLocalDeviceTrack -> {
                    Icon(
                        imageVector = Icons.Rounded.Smartphone,
                        contentDescription = "Musik lokal perangkat",
                        tint = accentColor.copy(alpha = 0.78f),
                    )
                }
                !isDownloadAllowed -> {
                    Icon(
                        imageVector = Icons.Rounded.Block,
                        contentDescription = "Unduhan tidak tersedia untuk $trackTitle",
                        tint = MoodColors.TextSecondary.copy(alpha = 0.45f),
                    )
                }
                downloadState is DownloadState.Completed -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Hapus unduhan offline $trackTitle",
                        tint = accentColor,
                    )
                }
                downloadState is DownloadState.Queued || downloadState is DownloadState.Downloading -> {
                    val progress = when (downloadState) {
                        is DownloadState.Downloading -> downloadState.progress.coerceIn(0f, 1f)
                        is DownloadState.Queued -> downloadState.progress.coerceIn(0f, 1f)
                    }
                    if (progress > 0f) {
                        CircularProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                        )
                    }
                }
                else -> {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "Unduh $trackTitle",
                        tint = MoodColors.TextSecondary,
                    )
                }
            }
        }

        IconButton(
            onClick = onAddToPlaylistClick,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                contentDescription = "Tambahkan $trackTitle ke playlist",
                tint = MoodColors.TextSecondary,
            )
        }

        UtilityBadgedIconButton(
            onClick = onOpenQueueClick,
            badgeText = if (queueCount > 1) queueCount.coerceAtMost(99).toString() else null,
            accentColor = accentColor,
            mutedBadge = true,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                contentDescription = "Lihat antrean ($queueCount lagu)",
                tint = MoodColors.TextSecondary,
            )
        }
    }

    if (showConfirmRemoveDownload) {
        val isCompleted = downloadState is DownloadState.Completed
        MoodConfirmDialog(
            title = if (isCompleted) "Hapus Unduhan Offline?" else "Batalkan Unduhan?",
            message = if (isCompleted) {
                "File audio offline \"$trackTitle\" akan dihapus dari penyimpanan perangkat."
            } else {
                "Unduhan lagu \"$trackTitle\" yang sedang berjalan akan dibatalkan."
            },
            confirmLabel = if (isCompleted) "Hapus" else "Batalkan",
            isDestructive = true,
            onConfirm = {
                showConfirmRemoveDownload = false
                onDownloadClick()
            },
            onDismiss = { showConfirmRemoveDownload = false },
        )
    }
}

@Composable
private fun UtilityBadgedIconButton(
    onClick: () -> Unit,
    badgeText: String?,
    accentColor: Color,
    mutedBadge: Boolean = false,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.size(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(48.dp),
        ) {
            icon()
        }
        if (!badgeText.isNullOrBlank()) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = if (mutedBadge) MoodColors.TextPrimary else MoodColors.Background,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp, end = 2.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (mutedBadge) MoodColors.SurfaceVariant else accentColor)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}
