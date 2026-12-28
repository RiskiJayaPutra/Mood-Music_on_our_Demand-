package com.mood.app.feature.player

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.EndOfModalBottomSheet
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.formatDuration
import com.mood.app.ui.components.rememberLazyListDragDropState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class QueueUiEntry(
    val stableKey: String,
    val track: Track,
)

/**
 * Modal bottom sheet displaying the active playback queue with current track highlighting,
 * tap-to-jump playback, long-press drag-to-reorder, and per-item removal.
 */
@Composable
fun QueueBottomSheet(
    queue: List<Track>,
    currentIndex: Int,
    isPlaying: Boolean,
    accentColor: Color,
    onSelectIndex: (Int) -> Unit,
    onMoveItem: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    onRemoveIndex: (Int) -> Unit = {},
    onClearQueue: (() -> Unit)? = null,
    recommendationSummary: String? = null,
    smartInjectedTrackIds: Set<String> = emptySet(),
    onRefreshUpNext: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    var showConfirmClearQueue by remember { mutableStateOf(false) }

    val uiEntries = remember { mutableStateListOf<QueueUiEntry>() }
    var overscrollJob by remember { mutableStateOf<Job?>(null) }

    val dragDropState = rememberLazyListDragDropState(
        lazyListState = listState,
        scope = scope,
        maxDraggableIndex = { uiEntries.lastIndex },
        onVisualMove = { from, to ->
            if (from in uiEntries.indices && to in uiEntries.indices && from != to) {
                val moved = uiEntries.removeAt(from)
                uiEntries.add(to, moved)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        },
        onCommitMove = { startIndex, endIndex ->
            onMoveItem(startIndex, endIndex)
        },
        onCancelReset = {
            uiEntries.clear()
            uiEntries.addAll(buildQueueUiEntries(queue))
        },
    )

    LaunchedEffect(queue, dragDropState.currentIndexOfDraggedItem) {
        if (dragDropState.currentIndexOfDraggedItem == null) {
            uiEntries.clear()
            uiEntries.addAll(buildQueueUiEntries(queue))
        }
    }

    MoodModalBottomSheet(
        onDismiss = onDismiss,
        scrollable = false,
    ) { hideThen ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Antrean Berikutnya",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${queue.size} lagu di antrean • Tahan untuk urutkan",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (onClearQueue != null && uiEntries.isNotEmpty()) {
                TextButton(onClick = { showConfirmClearQueue = true }) {
                    Text(
                        text = "Bersihkan",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            IconButton(onClick = { hideThen {} }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup antrean",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (!recommendationSummary.isNullOrBlank() && uiEntries.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accentColor.copy(alpha = 0.12f))
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = recommendationSummary,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onRefreshUpNext != null) {
                    IconButton(
                        onClick = onRefreshUpNext,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Segarkan rekomendasi lagu berikutnya",
                            tint = accentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (uiEntries.isEmpty()) {
            Text(
                text = "Antrean pemutaran masih kosong.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
            )
            EndOfModalBottomSheet()
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.pointerInput(dragDropState) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            dragDropState.onDragStart(offset.y)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragDropState.onDrag(dragAmount.y)
                            if (overscrollJob?.isActive != true) {
                                dragDropState.checkForOverScroll()
                                    .takeIf { it != 0f }
                                    ?.let { delta ->
                                        overscrollJob = scope.launch {
                                            listState.animateScrollBy(delta * 1.3f, tween(150))
                                        }
                                    }
                                    ?: run { overscrollJob?.cancel() }
                            }
                        },
                        onDragEnd = {
                            overscrollJob?.cancel()
                            dragDropState.onDragInterrupted(end = true)
                        },
                        onDragCancel = {
                            overscrollJob?.cancel()
                            dragDropState.onDragInterrupted(end = false)
                        },
                    )
                },
            ) {
                itemsIndexed(
                    items = uiEntries,
                    key = { _, entry -> entry.stableKey },
                    contentType = { _, _ -> "queue_track" },
                ) { index, entry ->
                    val isDragging = index == dragDropState.currentIndexOfDraggedItem
                    val isSettling = index == dragDropState.previouslyDraggedIndex
                    val isCurrent = index == currentIndex
                    val rowModifier = when {
                        isDragging -> Modifier
                            .zIndex(1f)
                            .graphicsLayer {
                                translationY = dragDropState.draggingItemOffset
                            }
                        isSettling -> Modifier
                            .zIndex(0.5f)
                            .graphicsLayer {
                                translationY = dragDropState.settlingOffset.value
                            }
                        else -> Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                    }
                    QueueTrackRow(
                        track = entry.track,
                        isCurrent = isCurrent,
                        isPlaying = isPlaying,
                        isSmartRecommended = entry.track.id in smartInjectedTrackIds,
                        accentColor = accentColor,
                        onClick = { hideThen { onSelectIndex(index) } },
                        onRemoveClick = { onRemoveIndex(index) },
                        modifier = rowModifier,
                    )
                }
                item(key = "queue-bottom-inset", contentType = "bottom_inset") {
                    EndOfModalBottomSheet()
                }
            }
        }

        if (showConfirmClearQueue && onClearQueue != null) {
            MoodConfirmDialog(
                title = "Bersihkan Antrean Pemutaran?",
                message = "Seluruh ${uiEntries.size} lagu di antrean akan dihapus dan pemutaran dihentikan.",
                confirmLabel = "Bersihkan",
                isDestructive = true,
                onConfirm = {
                    showConfirmClearQueue = false
                    hideThen { onClearQueue() }
                },
                onDismiss = { showConfirmClearQueue = false },
            )
        }
    }
}

private fun buildQueueUiEntries(tracks: List<Track>): List<QueueUiEntry> {
    val counts = HashMap<String, Int>(tracks.size)
    return tracks.map { track ->
        val occurrence = (counts[track.id] ?: 0) + 1
        counts[track.id] = occurrence
        QueueUiEntry(
            stableKey = "${track.id}#$occurrence",
            track = track,
        )
    }
}

@Composable
private fun QueueTrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isSmartRecommended: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    onRemoveClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.DragHandle,
            contentDescription = "Urutkan ${track.title}",
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier
                .padding(end = 6.dp)
                .size(20.dp),
        )

        TrackArtwork(
            artworkUrl = track.artworkUrl,
            contentDescription = "${track.title} artwork",
            sizeDp = 48,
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
                color = if (isCurrent) accentColor else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isSmartRecommended) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = "Disisipkan oleh Smart Shuffle",
                        tint = accentColor,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = "${track.artistName} • ${formatDuration(track.durationSec)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (isCurrent) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = if (isPlaying) "Sedang diputar" else "Lagu aktif",
                tint = accentColor,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .size(20.dp),
            )
        }

        IconButton(
            onClick = onRemoveClick,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Hapus ${track.title} dari antrean",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
