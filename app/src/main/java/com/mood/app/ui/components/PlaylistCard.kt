package com.mood.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.domain.model.Playlist
import com.mood.app.ui.motion.pressScale
import com.mood.app.ui.motion.rememberDeterministicArtworkPainter

/** Horizontal carousel card for curated Jamendo playlists on Home. */
@Composable
fun CuratedPlaylistCard(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(14.dp)
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val fallbackPainter = rememberDeterministicArtworkPainter(playlist.name)

    Column(
        modifier = modifier
            .width(152.dp)
            .pressScale(interactionSource = interactionSource, pressedScale = 0.965f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Subtle stacked-edge visual accent distinguishing playlists from single tracks.
        Box(
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .height(3.dp)
                .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                ),
            shape = cardShape,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                val artShape = RoundedCornerShape(10.dp)
                val artworkUrl = playlist.artworkUrl
                val imageRequest = remember(context, artworkUrl) {
                    artworkUrl?.takeIf { it.isNotBlank() }?.let { url ->
                        ImageRequest.Builder(context)
                            .data(url)
                            .diskCacheKey(url)
                            .memoryCacheKey("$url#384")
                            .size(384, 384)
                            .crossfade(true)
                            .build()
                    }
                }
                if (imageRequest == null) {
                    Image(
                        painter = fallbackPainter,
                        contentDescription = "Sampul ${playlist.name}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(132.dp)
                            .clip(artShape),
                    )
                } else {
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = "Sampul ${playlist.name}",
                        placeholder = fallbackPainter,
                        error = fallbackPainter,
                        fallback = fallbackPainter,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(132.dp)
                            .clip(artShape),
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (playlist.trackCount > 0) "${playlist.trackCount} lagu" else "Playlist kurasi",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Row card for user-owned playlists on Library with optional multi-select mode. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserPlaylistRow(
    playlist: Playlist,
    onClick: () -> Unit,
    onDeleteClick: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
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
            .padding(horizontal = 16.dp, vertical = 10.dp),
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
            artworkUrl = playlist.artworkUrl ?: playlist.tracks.firstOrNull()?.artworkUrl,
            contentDescription = "Sampul ${playlist.name}",
            fallbackTitle = playlist.name,
            sizeDp = 56,
            cornerDp = 10,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val countText = "${playlist.trackCount} lagu"
            val subtitle = if (playlist.description.isNotBlank()) {
                "$countText • ${playlist.description}"
            } else {
                countText
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!selectionMode && onDeleteClick != null) {
            IconButton(onClick = onDeleteClick) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Hapus ${playlist.name}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
