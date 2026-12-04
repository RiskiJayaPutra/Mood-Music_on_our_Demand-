package com.mood.app.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.feature.player.deterministicTitlePalette
import com.mood.app.ui.theme.LocalMoodSemanticColors
import com.mood.app.ui.theme.MoodColors
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Decluttered Spotify/YTM-style dark track row:
 * - Clean title + inline 14dp offline/local badge beside artist & duration
 * - At most 2 trailing controls (spring-pop Like + MoreVert opening [TrackActionBottomSheet])
 * - Haptic feedback on long-press multi-select and Like tap
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    track: Track,
    isLiked: Boolean,
    downloadState: DownloadState,
    onClick: () -> Unit,
    onToggleLike: () -> Unit,
    onDownloadClick: () -> Unit,
    onPlayNextClick: (() -> Unit)? = null,
    onAddToQueueClick: (() -> Unit)? = null,
    onStartRadioClick: (() -> Unit)? = null,
    onAddToPlaylistClick: (() -> Unit)? = null,
    onRemoveFromPlaylistClick: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var showActionSheet by remember { mutableStateOf(false) }
    var showConfirmRemoveDownload by remember { mutableStateOf(false) }
    var likePopTrigger by remember { mutableStateOf(false) }
    val semanticColors = LocalMoodSemanticColors.current
    val haptic = LocalHapticFeedback.current
    val rowShape = RoundedCornerShape(12.dp)

    val likeScale by animateFloatAsState(
        targetValue = if (likePopTrigger) 1.28f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "TrackLikeScale",
    )
    LaunchedEffect(likePopTrigger) {
        if (likePopTrigger) {
            delay(160)
            likePopTrigger = false
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(
                if (selectionMode && isSelected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                } else {
                    Color.Transparent
                },
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = if (selectionMode || onLongClick == null) {
                    null
                } else {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    }
                },
            )
            .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onClick() },
            )
            Spacer(modifier = Modifier.width(6.dp))
        }

        TrackArtwork(
            artworkUrl = track.artworkUrl,
            contentDescription = "Sampul ${track.title}",
            fallbackTitle = track.title,
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                InlineTrackStatusBadge(
                    isLocalDeviceTrack = track.isLocalDeviceTrack,
                    downloadState = downloadState,
                )
                Text(
                    text = "${track.artistName} • ${formatDuration(track.durationSec)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (!selectionMode) {
            IconButton(
                onClick = {
                    likePopTrigger = true
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleLike()
                },
            ) {
                Icon(
                    imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (isLiked) "Hapus suka ${track.title}" else "Sukai ${track.title}",
                    tint = if (isLiked) semanticColors.likedHeart else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer {
                        scaleX = likeScale
                        scaleY = likeScale
                    },
                )
            }

            IconButton(onClick = { showActionSheet = true }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Opsi lainnya untuk ${track.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showActionSheet) {
        TrackActionBottomSheet(
            track = track,
            isLiked = isLiked,
            downloadState = downloadState,
            onToggleLike = onToggleLike,
            onDownloadAction = {
                val isRemovable = downloadState is DownloadState.Completed ||
                    downloadState is DownloadState.Queued ||
                    downloadState is DownloadState.Downloading
                if (isRemovable) {
                    showConfirmRemoveDownload = true
                } else {
                    onDownloadClick()
                }
            },
            onPlayNextClick = onPlayNextClick,
            onAddToQueueClick = onAddToQueueClick,
            onStartRadioClick = onStartRadioClick,
            onAddToPlaylistClick = onAddToPlaylistClick,
            onRemoveFromPlaylistClick = onRemoveFromPlaylistClick,
            onDismiss = { showActionSheet = false },
        )
    }

    if (showConfirmRemoveDownload) {
        val isCompleted = downloadState is DownloadState.Completed
        MoodConfirmDialog(
            title = if (isCompleted) "Hapus Unduhan Offline?" else "Batalkan Unduhan?",
            message = if (isCompleted) {
                "File audio offline \"${track.title}\" akan dihapus dari penyimpanan perangkat."
            } else {
                "Unduhan lagu \"${track.title}\" yang sedang berjalan akan dibatalkan."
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
private fun InlineTrackStatusBadge(
    isLocalDeviceTrack: Boolean,
    downloadState: DownloadState,
) {
    when {
        isLocalDeviceTrack -> {
            Icon(
                imageVector = Icons.Rounded.Smartphone,
                contentDescription = "Musik lokal perangkat",
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                modifier = Modifier.size(14.dp),
            )
        }
        downloadState is DownloadState.Completed -> {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Tersimpan offline",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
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
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun TrackActionBottomSheet(
    track: Track,
    isLiked: Boolean,
    downloadState: DownloadState,
    onToggleLike: () -> Unit,
    onDownloadAction: () -> Unit,
    onPlayNextClick: (() -> Unit)?,
    onAddToQueueClick: (() -> Unit)?,
    onStartRadioClick: (() -> Unit)?,
    onAddToPlaylistClick: (() -> Unit)?,
    onRemoveFromPlaylistClick: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val semanticColors = LocalMoodSemanticColors.current
    MoodModalBottomSheet(onDismiss = onDismiss) { hideThen ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackArtwork(
                artworkUrl = track.artworkUrl,
                contentDescription = "Sampul ${track.title}",
                fallbackTitle = track.title,
                sizeDp = 52,
                cornerDp = 10,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MoodColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${track.artistName} • ${formatDuration(track.durationSec)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MoodColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            color = MoodColors.OutlineSubtle.copy(alpha = 0.5f),
        )

        TrackSheetActionRow(
            icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = if (isLiked) "Hapus dari Lagu Disukai" else "Tambahkan ke Lagu Disukai",
            iconTint = if (isLiked) semanticColors.likedHeart else MoodColors.TextPrimary,
            onClick = { hideThen(onToggleLike) },
        )

        if (onPlayNextClick != null) {
            TrackSheetActionRow(
                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                label = "Putar Berikutnya",
                onClick = { hideThen(onPlayNextClick) },
            )
        }

        if (onAddToQueueClick != null) {
            TrackSheetActionRow(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                label = "Tambah ke Antrean",
                onClick = { hideThen(onAddToQueueClick) },
            )
        }

        if (onStartRadioClick != null) {
            TrackSheetActionRow(
                icon = Icons.Rounded.Radio,
                label = "Mulai MOOD Radio",
                onClick = { hideThen(onStartRadioClick) },
            )
        }

        if (onAddToPlaylistClick != null) {
            TrackSheetActionRow(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                label = "Tambahkan ke Playlist",
                onClick = { hideThen(onAddToPlaylistClick) },
            )
        }

        if (!track.isLocalDeviceTrack && track.isDownloadAllowed) {
            val (dlIcon, dlLabel, dlTint) = when (downloadState) {
                is DownloadState.Completed -> Triple(
                    Icons.Rounded.DeleteOutline,
                    "Hapus Unduhan Offline",
                    MaterialTheme.colorScheme.error,
                )
                is DownloadState.Queued,
                is DownloadState.Downloading,
                -> Triple(
                    Icons.Rounded.DeleteOutline,
                    "Batalkan Unduhan",
                    MaterialTheme.colorScheme.error,
                )
                else -> Triple(
                    Icons.Rounded.Download,
                    "Unduh untuk Offline",
                    MoodColors.TextPrimary,
                )
            }
            TrackSheetActionRow(
                icon = dlIcon,
                label = dlLabel,
                iconTint = dlTint,
                textColor = if (dlTint == MaterialTheme.colorScheme.error) dlTint else MoodColors.TextPrimary,
                onClick = { hideThen(onDownloadAction) },
            )
        }

        if (onRemoveFromPlaylistClick != null) {
            TrackSheetActionRow(
                icon = Icons.Rounded.DeleteOutline,
                label = "Hapus dari Playlist",
                iconTint = MaterialTheme.colorScheme.error,
                textColor = MaterialTheme.colorScheme.error,
                onClick = { hideThen(onRemoveFromPlaylistClick) },
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun TrackSheetActionRow(
    icon: ImageVector,
    label: String,
    iconTint: Color = MoodColors.TextPrimary,
    textColor: Color = MoodColors.TextPrimary,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = textColor,
        )
    }
}

@Composable
fun TrackArtwork(
    artworkUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    sizeDp: Int = 56,
    cornerDp: Int = 10,
    fallbackTitle: String? = contentDescription,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(cornerDp.dp)
    if (artworkUrl.isNullOrBlank()) {
        ArtworkPlaceholder(
            seedTitle = fallbackTitle.orEmpty(),
            modifier = modifier
                .size(sizeDp.dp)
                .clip(shape),
        )
    } else {
        SubcomposeAsyncImage(
            model = ImageRequest.Builder(context)
                .data(artworkUrl)
                .crossfade(true)
                .build(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(sizeDp.dp)
                .clip(shape),
            loading = {
                ArtworkPlaceholder(
                    seedTitle = fallbackTitle.orEmpty(),
                    modifier = Modifier.matchParentSize(),
                )
            },
            error = {
                ArtworkPlaceholder(
                    seedTitle = fallbackTitle.orEmpty(),
                    modifier = Modifier.matchParentSize(),
                )
            },
        )
    }
}

@Composable
private fun ArtworkPlaceholder(
    seedTitle: String,
    modifier: Modifier = Modifier,
) {
    val palette = remember(seedTitle) { deterministicTitlePalette(seedTitle) }
    val gradient = remember(palette) {
        Brush.linearGradient(
            colors = listOf(
                palette.accent.copy(alpha = 0.55f),
                palette.backgroundTint,
            ),
        )
    }
    Box(
        modifier = modifier.background(gradient),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.85f),
        )
    }
}

/** Formats seconds as `m:ss`. */
fun formatDuration(durationSec: Int): String {
    val safeSec = durationSec.coerceAtLeast(0)
    val minutes = safeSec / 60
    val seconds = safeSec % 60
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
