package com.mood.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Shared drag-to-reorder state holder for lazily composed vertical lists (`QueueBottomSheet`,
 * `PlaylistDetailScreen`). Tracks the active dragged index, live offset relative to the row's
 * current laid-out position, destination settle animation, viewport edge auto-scroll delta,
 * and commit-on-drop vs. cancel-reset semantics.
 */
@Stable
class LazyListDragDropState(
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
                item.index in 0..maxIdx &&
                    pointerY.toInt() in item.offset..(item.offset + item.size)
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

    fun onDragInterrupted(end: Boolean = false) {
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
fun rememberLazyListDragDropState(
    lazyListState: LazyListState,
    maxDraggableIndex: () -> Int,
    onVisualMove: (from: Int, to: Int) -> Unit,
    onCommitMove: (startIndex: Int, endIndex: Int) -> Unit,
    onCancelReset: () -> Unit,
    scope: CoroutineScope = rememberCoroutineScope(),
): LazyListDragDropState {
    val latestMaxDraggableIndex by rememberUpdatedState(maxDraggableIndex)
    val latestOnVisualMove by rememberUpdatedState(onVisualMove)
    val latestOnCommitMove by rememberUpdatedState(onCommitMove)
    val latestOnCancelReset by rememberUpdatedState(onCancelReset)

    return remember(lazyListState, scope) {
        LazyListDragDropState(
            state = lazyListState,
            scope = scope,
            maxDraggableIndex = { latestMaxDraggableIndex() },
            onVisualMove = { from, to -> latestOnVisualMove(from, to) },
            onCommitMove = { startIndex, endIndex -> latestOnCommitMove(startIndex, endIndex) },
            onCancelReset = { latestOnCancelReset() },
        )
    }
}
