package com.mood.app.feature.library

import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mood.app.R
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.formatDuration
import com.mood.app.ui.components.rememberLazyListDragDropState
import com.mood.app.ui.motion.rememberMoodHaptics
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Stateless playlist detail header displaying artwork, source badge, title, track count,
 * play/shuffle/download actions, and optional shared-playlist save button.
 */
@Composable
fun PlaylistDetailHeaderContent(
    playlist: Playlist,
    isEditable: Boolean = false,
    isSharedSnapshot: Boolean = false,
    isDownloadingAll: Boolean = false,
    isImportingPlaylist: Boolean = false,
    onPlayAll: () -> Unit = {},
    onShufflePlay: () -> Unit = {},
    onRequestDownloadAll: () -> Unit = {},
    onImportSharedPlaylist: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackArtwork(
                artworkUrl = playlist.artworkUrl ?: playlist.tracks.firstOrNull()?.artworkUrl,
                contentDescription = stringResource(R.string.playlist_cover_cd, playlist.name),
                fallbackTitle = playlist.name,
                sizeDp = 96,
                cornerDp = 14,
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = when {
                            isEditable -> stringResource(R.string.playlist_badge_user)
                            isSharedSnapshot -> stringResource(R.string.playlist_badge_shared)
                            else -> stringResource(R.string.playlist_badge_curated)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (playlist.description.isNotBlank()) {
                    Text(
                        text = playlist.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.playlist_track_count, playlist.tracks.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (playlist.tracks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onPlayAll,
                    modifier = Modifier
                        .weight(1.1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.player_play))
                }

                OutlinedButton(
                    onClick = onShufflePlay,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.playlist_action_shuffle))
                }

                OutlinedIconButton(
                    onClick = onRequestDownloadAll,
                    enabled = !isDownloadingAll,
                    modifier = Modifier.size(48.dp),
                    shape = CircleShape,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                    ),
                ) {
                    if (isDownloadingAll) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = stringResource(R.string.playlist_download_all_cd),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        if (isSharedSnapshot) {
            OutlinedButton(
                onClick = onImportSharedPlaylist,
                enabled = !isImportingPlaylist,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(24.dp),
            ) {
                if (isImportingPlaylist) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.LibraryAdd,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.playlist_save_to_library))
            }
        }
    }
}

@Composable
internal fun PlaylistReorderList(
    tracks: List<Track>,
    bottomPadding: Dp,
    onMoveTrack: (fromIndex: Int, toIndex: Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val moodHaptics = rememberMoodHaptics()
    val reorderTracks = remember { mutableStateListOf<Track>() }
    val overscrollJobHolder = remember { object { var job: Job? = null } }
    val moveUpActionLabel = stringResource(R.string.playlist_reorder_move_up)
    val moveDownActionLabel = stringResource(R.string.playlist_reorder_move_down)

    val dragDropState = rememberLazyListDragDropState(
        lazyListState = listState,
        scope = scope,
        maxDraggableIndex = { reorderTracks.lastIndex },
        onVisualMove = { from, to ->
            if (from in reorderTracks.indices && to in reorderTracks.indices && from != to) {
                val moved = reorderTracks.removeAt(from)
                reorderTracks.add(to, moved)
                moodHaptics.tick()
            }
        },
        onCommitMove = { startIndex, endIndex ->
            onMoveTrack(startIndex, endIndex)
        },
        onCancelReset = {
            reorderTracks.clear()
            reorderTracks.addAll(tracks)
        },
    )

    LaunchedEffect(tracks, dragDropState.currentIndexOfDraggedItem) {
        if (dragDropState.currentIndexOfDraggedItem == null) {
            reorderTracks.clear()
            reorderTracks.addAll(tracks)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.playlist_reorder_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(dragDropState) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            moodHaptics.dragStart()
                            dragDropState.onDragStart(offset.y)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragDropState.onDrag(dragAmount.y)
                            if (overscrollJobHolder.job?.isActive != true) {
                                dragDropState.checkForOverScroll()
                                    .takeIf { it != 0f }
                                    ?.let { delta ->
                                        overscrollJobHolder.job = scope.launch {
                                            listState.animateScrollBy(delta * 1.3f, tween(150))
                                        }
                                    }
                                    ?: run { overscrollJobHolder.job?.cancel() }
                            }
                        },
                        onDragEnd = {
                            overscrollJobHolder.job?.cancel()
                            dragDropState.onDragInterrupted(end = true)
                        },
                        onDragCancel = {
                            overscrollJobHolder.job?.cancel()
                            dragDropState.onDragInterrupted(end = false)
                        },
                    )
                },
        ) {
            itemsIndexed(
                items = reorderTracks,
                key = { _, track -> track.id },
                contentType = { _, _ -> "reorder_track" },
            ) { index, track ->
                val isDragging = index == dragDropState.currentIndexOfDraggedItem
                val isSettling = index == dragDropState.previouslyDraggedIndex
                val rowModifier = when {
                    isDragging -> Modifier
                        .zIndex(1f)
                        .graphicsLayer { translationY = dragDropState.draggingItemOffset }
                    isSettling -> Modifier
                        .zIndex(0.5f)
                        .graphicsLayer { translationY = dragDropState.settlingOffset.value }
                    else -> Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                }
                val canMoveUp = index > 0
                val canMoveDown = index < reorderTracks.lastIndex
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isDragging) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                    tonalElevation = if (isDragging) 6.dp else 0.dp,
                    modifier = rowModifier
                        .fillMaxWidth()
                        .semantics {
                            customActions = buildList {
                                if (canMoveUp) {
                                    add(
                                        CustomAccessibilityAction(label = moveUpActionLabel) {
                                            onMoveTrack(index, index - 1)
                                            true
                                        },
                                    )
                                }
                                if (canMoveDown) {
                                    add(
                                        CustomAccessibilityAction(label = moveDownActionLabel) {
                                            onMoveTrack(index, index + 1)
                                            true
                                        },
                                    )
                                }
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DragHandle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        TrackArtwork(
                            artworkUrl = track.artworkUrl,
                            contentDescription = null,
                            fallbackTitle = track.title,
                            sizeDp = 46,
                            cornerDp = 8,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.playlist_reorder_track_meta,
                                    track.artistName,
                                    formatDuration(track.durationSec),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { onMoveTrack(index, index - 1) },
                            enabled = canMoveUp,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowUp,
                                contentDescription = stringResource(
                                    R.string.playlist_reorder_move_track_up_cd,
                                    track.title,
                                ),
                                tint = if (canMoveUp) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                },
                            )
                        }
                        IconButton(
                            onClick = { onMoveTrack(index, index + 1) },
                            enabled = canMoveDown,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = stringResource(
                                    R.string.playlist_reorder_move_track_down_cd,
                                    track.title,
                                ),
                                tint = if (canMoveDown) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
