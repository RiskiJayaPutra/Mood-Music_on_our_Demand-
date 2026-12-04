package com.mood.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.theme.LocalMoodSemanticColors
import java.util.Locale

/** Reusable Spotify-style dark track row with artwork, like, download, and playlist actions. */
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
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val semanticColors = LocalMoodSemanticColors.current
    val rowShape = RoundedCornerShape(12.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(rowShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackArtwork(
            artworkUrl = track.artworkUrl,
            contentDescription = "${track.title} artwork",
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
            Text(
                text = "${track.artistName} • ${formatDuration(track.durationSec)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(onClick = onToggleLike) {
            Icon(
                imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = if (isLiked) "Unlike ${track.title}" else "Like ${track.title}",
                tint = if (isLiked) semanticColors.likedHeart else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        DownloadActionButton(
            trackTitle = track.title,
            isDownloadAllowed = track.isDownloadAllowed,
            downloadState = downloadState,
            onClick = onDownloadClick,
        )

        if (onPlayNextClick != null ||
            onAddToQueueClick != null ||
            onStartRadioClick != null ||
            onAddToPlaylistClick != null ||
            onRemoveFromPlaylistClick != null
        ) {
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "More actions for ${track.title}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (onPlayNextClick != null) {
                        DropdownMenuItem(
                            text = { Text("Putar Berikutnya") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onPlayNextClick()
                            },
                        )
                    }
                    if (onAddToQueueClick != null) {
                        DropdownMenuItem(
                            text = { Text("Tambah ke Antrean") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onAddToQueueClick()
                            },
                        )
                    }
                    if (onStartRadioClick != null) {
                        DropdownMenuItem(
                            text = { Text("Mulai MOOD Radio") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Radio,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onStartRadioClick()
                            },
                        )
                    }
                    if (onAddToPlaylistClick != null) {
                        DropdownMenuItem(
                            text = { Text("Add to playlist") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onAddToPlaylistClick()
                            },
                        )
                    }
                    if (onRemoveFromPlaylistClick != null) {
                        DropdownMenuItem(
                            text = { Text("Remove from playlist") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRemoveFromPlaylistClick()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadActionButton(
    trackTitle: String,
    isDownloadAllowed: Boolean,
    downloadState: DownloadState,
    onClick: () -> Unit,
) {
    val enabled = isDownloadAllowed && !trackTitle.isBlank()
    when {
        !isDownloadAllowed -> {
            IconButton(
                onClick = {},
                enabled = false,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Block,
                    contentDescription = "Download unavailable for $trackTitle",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                )
            }
        }
        downloadState is DownloadState.Completed -> {
            IconButton(onClick = onClick) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Remove offline download for $trackTitle",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        downloadState is DownloadState.Queued || downloadState is DownloadState.Downloading -> {
            val progress = when (downloadState) {
                is DownloadState.Downloading -> downloadState.progress.coerceIn(0f, 1f)
                is DownloadState.Queued -> downloadState.progress.coerceIn(0f, 1f)
            }
            IconButton(onClick = onClick) {
                if (progress > 0f) {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        else -> {
            IconButton(onClick = onClick, enabled = enabled) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "Download $trackTitle",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun TrackArtwork(
    artworkUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    sizeDp: Int = 56,
    cornerDp: Int = 10,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(cornerDp.dp)
    if (artworkUrl.isNullOrBlank()) {
        ArtworkPlaceholder(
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
                ArtworkPlaceholder(modifier = Modifier.matchParentSize())
            },
            error = {
                ArtworkPlaceholder(modifier = Modifier.matchParentSize())
            },
        )
    }
}

@Composable
private fun ArtworkPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
