package com.mood.app.feature.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.formatDuration
import com.mood.app.ui.theme.MoodColors
import kotlinx.coroutines.CoroutineScope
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
@OptIn(ExperimentalMaterial3Api::class)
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
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var showConfirmClearQueue by remember { mutableStateOf(false) }

    val uiEntries = remember { mutableStateListOf<QueueUiEntry>() }
    var overscrollJob by remember { mutableStateOf<Job?>(null) }

    val dragDropState = remember(listState, scope) {
        QueueDragDropState(
            state = listState,
            scope = scope,
            maxDraggableIndex = { uiEntries.lastIndex },
            onVisualMove = { from, to ->
                if (from in uiEntries.indices && to in uiEntries.indices && from != to) {
                    val moved = uiEntries.removeAt(from)
                    uiEntries.add(to, moved)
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
    }

    LaunchedEffect(queue, dragDropState.currentIndexOfDraggedItem) {
        if (dragDropState.currentIndexOfDraggedItem == null) {
            uiEntries.clear()
            uiEntries.addAll(buildQueueUiEntries(queue))
        }
    }

    val hideThen: (() -> Unit) -> Unit = { action ->
        scope.launch {
            sheetState.hide()
            onDismiss()
            action()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = 0.55f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MoodColors.ElevatedSurface,
                contentColor = MoodColors.TextPrimary,
            ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(10.dp))
                Card(
                    modifier = Modifier
                        .width(48.dp)
                        .height(4.dp)
                        .align(Alignment.CenterHorizontally),
                    shape = RoundedCornerShape(50),
                    colors = CardDefaults.cardColors(containerColor = MoodColors.OutlineSubtle),
                ) {}

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Up Next",
                            style = MaterialTheme.typography.titleLarge,
                            color = MoodColors.TextPrimary,
                        )
                        Text(
                            text = "${queue.size} tracks in queue • Tahan untuk urutkan",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MoodColors.TextSecondary,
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
                            contentDescription = "Close queue",
                            tint = MoodColors.TextSecondary,
                        )
                    }
                }

                if (uiEntries.isEmpty()) {
                    Text(
                        text = "Your playback queue is empty.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MoodColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                    )
                    QueueBottomInsetSpacer()
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.pointerInput(dragDropState) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { offset ->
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
                                accentColor = accentColor,
                                onClick = { hideThen { onSelectIndex(index) } },
                                onRemoveClick = { onRemoveIndex(index) },
                                modifier = rowModifier,
                            )
                        }
                        item(key = "queue-bottom-inset") {
                            QueueBottomInsetSpacer()
                        }
                    }
                }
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

private class QueueDragDropState(
    private val state: LazyListState,
    private val scope: CoroutineScope,
    private val maxDraggableIndex: () -> Int,
    private val onVisualMove: (from: Int, to: Int) -> Unit,
    private val onCommitMove: (startIndex: Int, endIndex: Int) -> Unit,
    private val onCancelReset: () -> Unit,
) {
    var currentIndexOfDraggedItem by mutableStateOf<Int?>(null)
        private set
    var previouslyDraggedIndex by mutableStateOf<Int?>(null)
        private set
    val settlingOffset = Animatable(0f)

    private var draggedDistance by mutableFloatStateOf(0f)
    private var initialOffset by mutableIntStateOf(0)
    private var initialStartIndex by mutableIntStateOf(-1)
    private var initialElementSize by mutableIntStateOf(0)

    private val currentElement: LazyListItemInfo?
        get() = currentIndexOfDraggedItem?.let { target ->
            state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
        }

    val draggingItemOffset: Float
        get() = currentElement?.let { item ->
            initialOffset + draggedDistance - item.offset
        } ?: 0f

    fun onDragStart(pointerY: Float) {
        val maxIdx = maxDraggableIndex()
        state.layoutInfo.visibleItemsInfo
            .firstOrNull { item ->
                item.index in 0..maxIdx && pointerY.toInt() in item.offset..(item.offset + item.size)
            }
            ?.let { item ->
                currentIndexOfDraggedItem = item.index
                initialStartIndex = item.index
                initialOffset = item.offset
                initialElementSize = item.size
                draggedDistance = 0f
            }
    }

    fun onDrag(deltaY: Float) {
        draggedDistance += deltaY
        val hovered = currentElement ?: return
        val startOffset = initialOffset + draggedDistance
        val endOffset = startOffset + initialElementSize
        val maxIdx = maxDraggableIndex()

        val target = state.layoutInfo.visibleItemsInfo
            .asSequence()
            .filter { it.index in 0..maxIdx && it.index != hovered.index }
            .filterNot { it.offset + it.size < startOffset || it.offset > endOffset }
            .firstOrNull { candidate ->
                if (startOffset - hovered.offset > 0f) {
                    endOffset > candidate.offset + candidate.size
                } else {
                    startOffset < candidate.offset
                }
            }

        if (target != null) {
            val from = hovered.index
            val to = target.index
            onVisualMove(from, to)
            currentIndexOfDraggedItem = to
        }
    }

    fun checkForOverScroll(): Float {
        if (currentIndexOfDraggedItem == null) return 0f
        val startOffset = initialOffset + draggedDistance
        val endOffset = startOffset + initialElementSize
        val viewportStart = state.layoutInfo.viewportStartOffset
        val viewportEnd = state.layoutInfo.viewportEndOffset
        return when {
            draggedDistance > 0f -> (endOffset - viewportEnd + 50f).takeIf { it > 0f } ?: 0f
            draggedDistance < 0f -> (startOffset - viewportStart - 50f).takeIf { it < 0f } ?: 0f
            else -> 0f
        }
    }

    fun onDragInterrupted(end: Boolean) {
        val droppedAt = currentIndexOfDraggedItem
        val startIdx = initialStartIndex
        val leftover = draggingItemOffset

        currentIndexOfDraggedItem = null
        draggedDistance = 0f
        initialOffset = 0
        initialStartIndex = -1
        initialElementSize = 0

        if (end && droppedAt != null && startIdx >= 0 && droppedAt != startIdx) {
            previouslyDraggedIndex = droppedAt
            scope.launch {
                settlingOffset.snapTo(leftover)
                settlingOffset.animateTo(0f, tween(160))
                previouslyDraggedIndex = null
            }
            onCommitMove(startIdx, droppedAt)
        } else if (!end) {
            onCancelReset()
        }
    }
}

@Composable
private fun QueueTrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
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
            contentDescription = "Reorder ${track.title}",
            tint = MoodColors.TextSecondary.copy(alpha = 0.7f),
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
                color = if (isCurrent) accentColor else MoodColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${track.artistName} • ${formatDuration(track.durationSec)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MoodColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (isCurrent) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = if (isPlaying) "Currently playing" else "Current track",
                tint = accentColor,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .size(20.dp),
            )
        }

        IconButton(
            onClick = onRemoveClick,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove ${track.title} from queue",
                tint = MoodColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun QueueBottomInsetSpacer() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp),
    )
}
