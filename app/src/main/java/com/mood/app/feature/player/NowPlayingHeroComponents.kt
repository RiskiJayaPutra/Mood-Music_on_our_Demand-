package com.mood.app.feature.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.theme.MoodExtraTypography
import com.mood.app.ui.theme.bestContrastInk
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow

internal fun cleanAlbumSubtitle(track: Track): String {
    val album = track.albumName.trim()
    if (album.isBlank()) return ""
    if (album.equals("YouTube Music", ignoreCase = true) ||
        album.equals("Single", ignoreCase = true) ||
        album.equals("Pemutar MOOD", ignoreCase = true) ||
        album.equals(track.title.trim(), ignoreCase = true)
    ) {
        return ""
    }
    return album
}

/**
 * Foldable tabletop posture layout for [NowPlayingScreen] (top half artwork, bottom half controls).
 */
@Composable
internal fun NowPlayingTabletopLayout(
    maxWidth: Dp,
    maxHeight: Dp,
    track: Track,
    uiState: PlayerUiState,
    positionMsFlow: StateFlow<Long>,
    topBarSubtitle: String,
    accentColor: Color,
    hasActiveToolBadge: Boolean,
    pullDownModifier: Modifier,
    onBack: () -> Unit,
    onOpenAlbum: (() -> Unit)?,
    onShareTrack: () -> Unit,
    onOpenTools: () -> Unit,
    onToggleLike: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onSeekByDelta: (Long) -> Unit,
    onCycleRepeat: () -> Unit,
    onStartRadioClick: () -> Unit,
    onArtistClick: () -> Unit,
    onOpenLyricsClick: () -> Unit,
    onOpenQueueClick: () -> Unit,
) {
    // UIUX-042: Foldable tabletop posture (top half artwork, bottom half controls)
    val tabletopArtworkSize = minOf(maxWidth - 64.dp, (maxHeight * 0.36f)).coerceIn(140.dp, 280.dp)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        NowPlayingHeaderBar(
            subtitle = topBarSubtitle,
            accentColor = accentColor,
            hasActiveToolBadge = hasActiveToolBadge,
            onBack = onBack,
            onSubtitleClick = onOpenAlbum,
            onShareTrack = onShareTrack,
            onOpenTools = onOpenTools,
            modifier = pullDownModifier,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            NowPlayingArtworkPager(
                queue = uiState.queue,
                currentIndex = uiState.currentIndex,
                fallbackTrack = track,
                repeatMode = uiState.repeatMode,
                positionMsProvider = { positionMsFlow.value },
                durationMs = uiState.durationMs,
                accentColor = accentColor,
                onSwipeNext = onSkipNext,
                onSwipePrevious = onSkipPrevious,
                onJumpToQueueIndex = onJumpToQueueIndex,
                onSeekByDelta = onSeekByDelta,
                modifier = Modifier.size(tabletopArtworkSize),
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            NowPlayingControlsSection(
                uiState = uiState,
                positionMsFlow = positionMsFlow,
                accentColor = accentColor,
                onToggleLike = onToggleLike,
                onScrubChange = onScrubChange,
                onScrubCommit = onScrubCommit,
                onToggleShuffle = onToggleShuffle,
                onSkipPrevious = onSkipPrevious,
                onTogglePlayPause = onTogglePlayPause,
                onSkipNext = onSkipNext,
                onCycleRepeat = onCycleRepeat,
                onStartRadioClick = onStartRadioClick,
                onArtistClick = onArtistClick,
                onOpenLyricsClick = onOpenLyricsClick,
                onOpenQueueClick = onOpenQueueClick,
                showBottomCueBar = true,
            )
        }
    }
}

/**
 * Landscape two-pane layout for [NowPlayingScreen] (left artwork pager, right scrollable controls + cards).
 */
@Composable
internal fun NowPlayingLandscapeLayout(
    maxWidth: Dp,
    maxHeight: Dp,
    viewportHeight: Dp,
    track: Track,
    uiState: PlayerUiState,
    positionMsFlow: StateFlow<Long>,
    topBarSubtitle: String,
    accentColor: Color,
    hasActiveToolBadge: Boolean,
    pullDownModifier: Modifier,
    onBack: () -> Unit,
    onOpenAlbum: (() -> Unit)?,
    onShareTrack: () -> Unit,
    onOpenTools: () -> Unit,
    onToggleLike: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onSeekByDelta: (Long) -> Unit,
    onCycleRepeat: () -> Unit,
    onStartRadioClick: () -> Unit,
    onArtistClick: () -> Unit,
    onOpenLyricsClick: () -> Unit,
    onOpenQueueClick: () -> Unit,
    onRetryLyrics: () -> Unit,
) {
    val artworkSize = minOf(maxHeight - 88.dp, maxWidth - 360.dp)
        .coerceIn(130.dp, 290.dp)
    val rightScrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
    ) {
        NowPlayingHeaderBar(
            subtitle = topBarSubtitle,
            accentColor = accentColor,
            hasActiveToolBadge = hasActiveToolBadge,
            onBack = onBack,
            onSubtitleClick = onOpenAlbum,
            onShareTrack = onShareTrack,
            onOpenTools = onOpenTools,
            modifier = pullDownModifier,
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            NowPlayingArtworkPager(
                queue = uiState.queue,
                currentIndex = uiState.currentIndex,
                fallbackTrack = track,
                repeatMode = uiState.repeatMode,
                positionMsProvider = { positionMsFlow.value },
                durationMs = uiState.durationMs,
                accentColor = accentColor,
                onSwipeNext = onSkipNext,
                onSwipePrevious = onSkipPrevious,
                onJumpToQueueIndex = onJumpToQueueIndex,
                onSeekByDelta = onSeekByDelta,
                modifier = Modifier.size(artworkSize),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rightScrollState)
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = (viewportHeight - 72.dp).coerceAtLeast(220.dp)),
                    verticalArrangement = Arrangement.Center,
                ) {
                    NowPlayingControlsSection(
                        uiState = uiState,
                        positionMsFlow = positionMsFlow,
                        accentColor = accentColor,
                        onToggleLike = onToggleLike,
                        onScrubChange = onScrubChange,
                        onScrubCommit = onScrubCommit,
                        onToggleShuffle = onToggleShuffle,
                        onSkipPrevious = onSkipPrevious,
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipNext = onSkipNext,
                        onCycleRepeat = onCycleRepeat,
                        onStartRadioClick = onStartRadioClick,
                        onArtistClick = onArtistClick,
                        onOpenLyricsClick = onOpenLyricsClick,
                        onOpenQueueClick = onOpenQueueClick,
                    )
                }
                NowPlayingLyricsPreviewCard(
                    lyricsState = uiState.lyricsState,
                    activeLyricIndex = uiState.activeLyricIndex,
                    accentColor = accentColor,
                    onOpenFullScreenLyrics = onOpenLyricsClick,
                    onRetryLyrics = onRetryLyrics,
                )
                NowPlayingAboutArtistCard(
                    track = track,
                    artistAvatarUrl = uiState.artistAvatarUrl,
                    accentColor = accentColor,
                    onOpenArtistDetail = onArtistClick,
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
internal fun NowPlayingHeaderBar(
    subtitle: String,
    accentColor: Color,
    hasActiveToolBadge: Boolean,
    onBack: () -> Unit,
    onSubtitleClick: (() -> Unit)? = null,
    onShareTrack: (() -> Unit)? = null,
    onOpenTools: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val hasTwoTrailingActions = onShareTrack != null && onOpenTools != null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.np_close_player),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(30.dp),
                )
            }
            if (hasTwoTrailingActions) {
                Spacer(modifier = Modifier.width(48.dp))
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp)
                .then(
                    if (onSubtitleClick != null && subtitle.isNotBlank()) {
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(
                                onClickLabel = stringResource(R.string.np_open_album_cd, subtitle),
                                onClick = onSubtitleClick,
                            )
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    } else {
                        Modifier
                    },
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.player_now_playing_overline),
                style = MoodExtraTypography.overline,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (hasTwoTrailingActions) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onShareTrack,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = stringResource(R.string.np_share_track),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(
                        onClick = onOpenTools,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.np_player_tools_more),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (hasActiveToolBadge) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 7.dp, end = 7.dp)
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(accentColor)
                                .border(1.5.dp, MaterialTheme.colorScheme.background, CircleShape),
                        )
                    }
                }
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }
    }
}

@Composable
internal fun NowPlayingToolsSheet(
    track: Track,
    downloadState: DownloadState,
    queueCount: Int,
    audioEffectsActive: Boolean,
    audioEffectsBadge: String?,
    sleepTimerActive: Boolean,
    sleepTimerBadge: String?,
    accentColor: Color,
    onOpenFullScreenLyrics: () -> Unit,
    onOpenAudioEffects: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onDownloadClick: () -> Unit,
    onOpenAddToPlaylist: () -> Unit,
    onOpenQueue: () -> Unit,
    onDismiss: () -> Unit,
) {
    MoodModalBottomSheet(onDismiss = onDismiss) { hideThen ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.np_tools_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${track.title} · ${track.artistName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            NowPlayingToolRow(
                icon = Icons.Rounded.Lyrics,
                title = stringResource(R.string.np_tool_fullscreen_lyrics_title),
                subtitle = stringResource(R.string.np_tool_fullscreen_lyrics_subtitle),
                accentColor = accentColor,
                isActive = false,
                badgeText = null,
                onClick = { hideThen(onOpenFullScreenLyrics) },
            )

            NowPlayingToolRow(
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.np_tool_audio_effects_title),
                subtitle = if (audioEffectsActive) {
                    stringResource(R.string.np_tool_audio_effects_subtitle_active)
                } else {
                    stringResource(R.string.np_tool_audio_effects_subtitle_inactive)
                },
                accentColor = accentColor,
                isActive = audioEffectsActive,
                badgeText = audioEffectsBadge,
                onClick = { hideThen(onOpenAudioEffects) },
            )

            NowPlayingToolRow(
                icon = Icons.Rounded.Bedtime,
                title = stringResource(R.string.np_sleep_timer_title),
                subtitle = if (sleepTimerActive) {
                    stringResource(R.string.np_tool_sleep_timer_subtitle_active)
                } else {
                    stringResource(R.string.np_tool_sleep_timer_subtitle_inactive)
                },
                accentColor = accentColor,
                isActive = sleepTimerActive,
                badgeText = sleepTimerBadge,
                onClick = { hideThen(onOpenSleepTimer) },
            )

            if (!track.isLocalDeviceTrack) {
                val isDownloading = downloadState is DownloadState.Downloading ||
                    downloadState is DownloadState.Queued
                val isCompleted = downloadState is DownloadState.Completed
                val downloadProgress = when (downloadState) {
                    is DownloadState.Downloading -> downloadState.progress.coerceIn(0f, 1f)
                    is DownloadState.Queued -> downloadState.progress.coerceIn(0f, 1f)
                    else -> 0f
                }
                val downloadTitle = when {
                    !track.isDownloadAllowed -> stringResource(R.string.np_tool_download_title)
                    isCompleted -> stringResource(R.string.np_tool_download_title_completed)
                    isDownloading -> stringResource(R.string.np_tool_download_title_downloading)
                    else -> stringResource(R.string.np_tool_download_title)
                }
                val downloadSubtitle = when {
                    !track.isDownloadAllowed -> stringResource(R.string.np_tool_download_subtitle_unavailable)
                    isCompleted -> stringResource(R.string.np_tool_download_subtitle_completed)
                    isDownloading -> stringResource(R.string.np_tool_download_subtitle_downloading)
                    else -> stringResource(R.string.np_tool_download_subtitle_default)
                }
                val downloadBadge = when {
                    isCompleted -> stringResource(R.string.np_tool_download_badge_saved)
                    isDownloading && downloadProgress > 0f -> stringResource(
                        R.string.np_download_progress_percent,
                        (downloadProgress * 100f).roundToInt(),
                    )
                    isDownloading -> stringResource(R.string.np_tool_download_badge_queued)
                    else -> null
                }
                val downloadIcon = when {
                    !track.isDownloadAllowed -> Icons.Rounded.Block
                    isCompleted -> Icons.Rounded.CheckCircle
                    else -> Icons.Rounded.Download
                }

                NowPlayingToolRow(
                    icon = downloadIcon,
                    title = downloadTitle,
                    subtitle = downloadSubtitle,
                    accentColor = accentColor,
                    isActive = isCompleted || isDownloading,
                    badgeText = downloadBadge,
                    enabled = track.isDownloadAllowed,
                    showProgressSpinner = isDownloading,
                    progressFraction = downloadProgress,
                    onClick = { hideThen(onDownloadClick) },
                )
            }

            NowPlayingToolRow(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                title = stringResource(R.string.np_tool_add_to_playlist_title),
                subtitle = stringResource(R.string.np_tool_add_to_playlist_subtitle),
                accentColor = accentColor,
                isActive = false,
                badgeText = null,
                onClick = { hideThen(onOpenAddToPlaylist) },
            )

            NowPlayingToolRow(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                title = stringResource(R.string.np_tool_queue_title),
                subtitle = stringResource(R.string.np_tool_queue_subtitle),
                accentColor = accentColor,
                isActive = false,
                badgeText = if (queueCount > 0) stringResource(R.string.np_queue_count_tracks, queueCount) else null,
                mutedBadge = true,
                onClick = { hideThen(onOpenQueue) },
            )
        }
    }
}

@Composable
private fun NowPlayingToolRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color,
    isActive: Boolean,
    badgeText: String?,
    enabled: Boolean = true,
    mutedBadge: Boolean = false,
    showProgressSpinner: Boolean = false,
    progressFraction: Float = 0f,
    onClick: () -> Unit,
) {
    val rowShape = RoundedCornerShape(14.dp)
    val badgeContentColor = accentColor.bestContrastInk()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .clickable(enabled = enabled, onClick = onClick),
        shape = rowShape,
        color = if (isActive) {
            accentColor.copy(alpha = 0.12f)
        } else {
            Color.White.copy(alpha = 0.055f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isActive) {
                accentColor.copy(alpha = 0.36f)
            } else {
                Color.White.copy(alpha = 0.09f)
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (isActive) {
                            accentColor.copy(alpha = 0.22f)
                        } else {
                            Color.White.copy(alpha = 0.09f)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (showProgressSpinner) {
                    if (progressFraction > 0f) {
                        CircularProgressIndicator(
                            progress = { progressFraction },
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                            trackColor = Color.White.copy(alpha = 0.18f),
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                        )
                    }
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = when {
                            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            isActive -> accentColor
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.size(21.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!badgeText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (mutedBadge) Color.White.copy(alpha = 0.12f) else accentColor,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (mutedBadge) MaterialTheme.colorScheme.onSurface else badgeContentColor,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            } else if (enabled) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun NowPlayingAboutArtistCard(
    track: Track,
    artistAvatarUrl: String?,
    accentColor: Color,
    onOpenArtistDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(24.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val cleanArtistName = remember(track.artistName) {
        val (_, cleaned) = LrcParser.cleanTrackQuery("", track.artistName)
        cleaned.ifBlank { track.artistName.trim() }
    }
    val cleanAlbumName = remember(track.id, track.albumName, track.title) {
        cleanAlbumSubtitle(track)
    }
    val badgeLabel = when (track.channelTrustTier) {
        ChannelTrustTier.OFFICIAL_ART_TRACK,
        ChannelTrustTier.OFFICIAL_CHANNEL -> stringResource(R.string.np_artist_badge_official)
        else -> stringResource(R.string.np_artist_badge_default)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onOpenArtistDetail,
            ),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.09f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.np_about_artist_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = accentColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.32f)),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ArtistAvatar(
                    artistName = cleanArtistName,
                    avatarUrl = artistAvatarUrl,
                    size = 56.dp,
                    accentColor = accentColor,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = cleanArtistName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (cleanAlbumName.isNotBlank()) {
                            stringResource(R.string.np_about_artist_from_album, cleanAlbumName)
                        } else {
                            stringResource(R.string.np_about_artist_explore_subtitle)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenArtistDetail,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            ) {
                Text(
                    text = stringResource(R.string.np_about_artist_view_profile),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
