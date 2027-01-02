package com.mood.app.feature.player

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.GraphicEq
import com.mood.app.ui.components.MoodFilterChip
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.mood.app.R
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UpNextTuning
import com.mood.app.ui.components.EndOfModalBottomSheet
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.formatDuration
import com.mood.app.ui.components.rememberLazyListDragDropState
import com.mood.app.ui.motion.rememberMoodHaptics
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class QueueUiEntry(
    val stableKey: String,
    val track: Track,
)

internal enum class QueueTrackZone {
    PAST_OR_CURRENT,
    USER_QUEUE,
    UP_NEXT,
    AUTOPLAY,
}

internal fun classifyQueueZones(
    tracks: List<Track>,
    currentIndex: Int,
    userQueuedTrackIds: Set<String>,
    autoAppendedTrackIds: Set<String>,
    smartInjectedTrackIds: Set<String>,
): List<QueueTrackZone> {
    if (tracks.isEmpty()) return emptyList()
    if (currentIndex !in tracks.indices) return List(tracks.size) { QueueTrackZone.PAST_OR_CURRENT }
    val zones = ArrayList<QueueTrackZone>(tracks.size)
    var inUserQueueZone = true
    for (index in tracks.indices) {
        if (index <= currentIndex) {
            zones += QueueTrackZone.PAST_OR_CURRENT
            continue
        }
        val trackId = tracks[index].id
        if (inUserQueueZone && trackId in userQueuedTrackIds) {
            zones += QueueTrackZone.USER_QUEUE
        } else {
            inUserQueueZone = false
            if (trackId in autoAppendedTrackIds && trackId !in smartInjectedTrackIds) {
                zones += QueueTrackZone.AUTOPLAY
            } else {
                zones += QueueTrackZone.UP_NEXT
            }
        }
    }
    return zones
}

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
    userQueuedTrackIds: Set<String> = emptySet(),
    autoAppendedTrackIds: Set<String> = emptySet(),
    onRefreshUpNext: (() -> Unit)? = null,
    selectedUpNextTuning: UpNextTuning = UpNextTuning.BALANCED,
    onSelectUpNextTuning: ((UpNextTuning) -> Unit)? = null,
    activeJamRoomCode: String? = null,
    onOpenJamSheet: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val moodHaptics = rememberMoodHaptics()
    var showConfirmClearQueue by remember { mutableStateOf(false) }

    val uiEntries = remember { mutableStateListOf<QueueUiEntry>() }
    val overscrollJobHolder = remember { object { var job: Job? = null } }

    val dragDropState = rememberLazyListDragDropState(
        lazyListState = listState,
        scope = scope,
        maxDraggableIndex = { uiEntries.lastIndex },
        onVisualMove = { from, to ->
            if (from in uiEntries.indices && to in uiEntries.indices && from != to) {
                val moved = uiEntries.removeAt(from)
                uiEntries.add(to, moved)
                moodHaptics.tick()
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
                    text = stringResource(R.string.queue_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.queue_sheet_subtitle, queue.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (onOpenJamSheet != null) {
                val isJamActive = !activeJamRoomCode.isNullOrBlank()
                Surface(
                    onClick = { hideThen { onOpenJamSheet() } },
                    shape = RoundedCornerShape(999.dp),
                    color = if (isJamActive) {
                        accentColor.copy(alpha = 0.2f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
                    },
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .defaultMinSize(minHeight = 36.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (isJamActive) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(accentColor),
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Groups,
                            contentDescription = if (isJamActive) {
                                stringResource(R.string.jam_active_room_cd, activeJamRoomCode.orEmpty())
                            } else {
                                stringResource(R.string.jam_open_cd)
                            },
                            tint = if (isJamActive) accentColor else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (isJamActive) {
                                activeJamRoomCode.orEmpty()
                            } else {
                                stringResource(R.string.jam_short_label)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isJamActive) accentColor else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (onClearQueue != null && uiEntries.isNotEmpty()) {
                TextButton(onClick = { showConfirmClearQueue = true }) {
                    Text(
                        text = stringResource(R.string.queue_clear_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            IconButton(onClick = { hideThen {} }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.queue_close_cd),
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
                    imageVector = Icons.Rounded.GraphicEq,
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
                            contentDescription = stringResource(R.string.queue_refresh_recommendations_cd),
                            tint = accentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (onSelectUpNextTuning != null && uiEntries.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                UpNextTuning.entries.forEach { tuning ->
                    MoodFilterChip(
                        selected = tuning == selectedUpNextTuning,
                        onClick = {
                            moodHaptics.tick()
                            onSelectUpNextTuning(tuning)
                        },
                        label = tuning.label,
                        accentColor = accentColor,
                    )
                }
            }
        }

        if (uiEntries.size == 1) {
            Text(
                text = stringResource(R.string.queue_single_track_tip),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }

        if (uiEntries.isEmpty()) {
            Text(
                text = stringResource(R.string.queue_empty_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
            )
            EndOfModalBottomSheet()
        } else {
            val itemZones = classifyQueueZones(
                tracks = uiEntries.map { it.track },
                currentIndex = currentIndex,
                userQueuedTrackIds = userQueuedTrackIds,
                autoAppendedTrackIds = autoAppendedTrackIds,
                smartInjectedTrackIds = smartInjectedTrackIds,
            )
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.pointerInput(dragDropState) {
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
                    items = uiEntries,
                    key = { _, entry -> entry.stableKey },
                    contentType = { _, _ -> "queue_track" },
                ) { index, entry ->
                    val isDragging = index == dragDropState.currentIndexOfDraggedItem
                    val isSettling = index == dragDropState.previouslyDraggedIndex
                    val isCurrent = index == currentIndex
                    val zone = itemZones.getOrElse(index) { QueueTrackZone.PAST_OR_CURRENT }
                    val previousZone = if (index > 0) itemZones[index - 1] else QueueTrackZone.PAST_OR_CURRENT
                    val sectionHeader = if (zone != QueueTrackZone.PAST_OR_CURRENT && zone != previousZone) {
                        when (zone) {
                            QueueTrackZone.USER_QUEUE -> stringResource(R.string.queue_section_user_queue)
                            QueueTrackZone.UP_NEXT -> stringResource(R.string.queue_section_up_next)
                            QueueTrackZone.AUTOPLAY -> stringResource(R.string.queue_section_autoplay)
                            QueueTrackZone.PAST_OR_CURRENT -> null
                        }
                    } else {
                        null
                    }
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
                    Column(modifier = rowModifier.fillMaxWidth()) {
                        if (sectionHeader != null) {
                            Text(
                                text = sectionHeader,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp,
                                color = if (zone == QueueTrackZone.USER_QUEUE) {
                                    accentColor
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(
                                    start = 10.dp,
                                    end = 10.dp,
                                    top = if (index == currentIndex + 1) 10.dp else 14.dp,
                                    bottom = 4.dp,
                                ),
                            )
                        }
                        QueueTrackRow(
                            track = entry.track,
                            isCurrent = isCurrent,
                            isPlaying = isPlaying,
                            isSmartRecommended = entry.track.id in smartInjectedTrackIds,
                            zone = zone,
                            accentColor = accentColor,
                            canMoveUp = index > 0,
                            canMoveDown = index < uiEntries.lastIndex,
                            onMoveUp = { onMoveItem(index, index - 1) },
                            onMoveDown = { onMoveItem(index, index + 1) },
                            onClick = { hideThen { onSelectIndex(index) } },
                            onRemoveClick = { onRemoveIndex(index) },
                        )
                    }
                }
                item(key = "queue-bottom-inset", contentType = "bottom_inset") {
                    EndOfModalBottomSheet()
                }
            }
        }

        if (showConfirmClearQueue && onClearQueue != null) {
            MoodConfirmDialog(
                title = stringResource(R.string.queue_clear_dialog_title),
                message = stringResource(R.string.queue_clear_dialog_message, uiEntries.size),
                confirmLabel = stringResource(R.string.queue_clear_action),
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
    zone: QueueTrackZone,
    accentColor: Color,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onClick: () -> Unit,
    onRemoveClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val zoneTag = when (zone) {
        QueueTrackZone.USER_QUEUE -> stringResource(R.string.queue_zone_tag_user)
        QueueTrackZone.AUTOPLAY -> stringResource(R.string.queue_zone_tag_autoplay)
        else -> null
    }
    val moveUpLabel = stringResource(R.string.queue_move_up_action)
    val moveDownLabel = stringResource(R.string.queue_move_down_action)
    val removeFromQueueLabel = stringResource(R.string.queue_remove_action)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .semantics {
                customActions = buildList {
                    if (canMoveUp) {
                        add(
                            CustomAccessibilityAction(label = moveUpLabel) {
                                onMoveUp()
                                true
                            },
                        )
                    }
                    if (canMoveDown) {
                        add(
                            CustomAccessibilityAction(label = moveDownLabel) {
                                onMoveDown()
                                true
                            },
                        )
                    }
                    add(
                        CustomAccessibilityAction(label = removeFromQueueLabel) {
                            onRemoveClick()
                            true
                        },
                    )
                }
            }
            .padding(start = 6.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.DragHandle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier
                .padding(end = 6.dp)
                .size(20.dp),
        )

        TrackArtwork(
            artworkUrl = track.artworkUrl,
            contentDescription = null,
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
                        imageVector = Icons.Rounded.AutoMode,
                        contentDescription = stringResource(R.string.queue_smart_shuffle_injected_cd),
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
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (zoneTag != null) {
                    Text(
                        text = "• $zoneTag",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (zone == QueueTrackZone.USER_QUEUE) {
                            accentColor.copy(alpha = 0.9f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (isCurrent) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = if (isPlaying) {
                    stringResource(R.string.queue_now_playing_cd)
                } else {
                    stringResource(R.string.queue_active_track_cd)
                },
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
                contentDescription = stringResource(R.string.queue_remove_track_cd, track.title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
