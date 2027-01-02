package com.mood.app.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.lyrics.LyricRomanizer
import com.mood.app.domain.lyrics.LyricSelectionPolicy
import com.mood.app.domain.lyrics.LyricSelectionState
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.LyricDisplayMode
import com.mood.app.domain.model.LyricTranslationResult
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.UserSettings
import com.mood.app.ui.navigation.MoodBackHandler
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.StateFlow

/**
 * Full-screen immersive Spotify-style lyrics overlay with generous 22-24sp typography,
 * synced auto-scroll, landscape 2-pane support, lyric mode selector, timing offset stepper,
 * playback scrubber + centered Play/Pause + Share controls, and strict contiguous 1-5 line
 * selection mode that feeds directly into MOOD Share Studio HD.
 */
@Composable
internal fun FullScreenLyricsOverlay(
    trackTitle: String,
    artistName: String,
    lyricsState: LyricsState,
    activeLyricIndex: Int,
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    isPlaying: Boolean,
    isBuffering: Boolean,
    accentColor: Color,
    lyricTimingOffsetMs: Int,
    contentPadding: PaddingValues,
    lyricDisplayMode: LyricDisplayMode = LyricDisplayMode.ORIGINAL,
    lyricTranslation: LyricTranslationResult? = null,
    isTranslatingLyrics: Boolean = false,
    lyricTranslationError: String? = null,
    onSelectLyricDisplayMode: (LyricDisplayMode) -> Unit = {},
    onRetryLyricTranslation: () -> Unit = {},
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToLine: (Long) -> Unit,
    onRetryLyrics: () -> Unit,
    onShareLyricLines: (List<String>) -> Unit,
    onAdjustLyricOffset: (Int) -> Unit,
    onResetLyricOffset: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val backdropBrush = remember(accentColor) {
        val lum = perceivedLuminance(accentColor)
        val topTone = lerp(accentColor, Color(0xFF0A0D12), (0.34f + 0.42f * lum).coerceIn(0.38f, 0.78f))
        val bottomTone = lerp(topTone, Color(0xFF07090D), 0.56f)
        smoothVerticalGradientBrush(from = topTone, to = bottomTone)
    }

    val availableLyrics = (lyricsState as? LyricsState.Available)?.lyrics
    val selectableLines = remember(availableLyrics) {
        availableLyrics?.toSelectableLines().orEmpty()
    }
    val hasNonLatinScript = remember(selectableLines) {
        LyricRomanizer.containsNonLatinScript(selectableLines.map { it.text })
    }
    val offlineRomanizedLines = remember(selectableLines, hasNonLatinScript) {
        if (hasNonLatinScript) {
            LyricRomanizer.romanizeLines(selectableLines.map { it.text })
        } else {
            emptyList()
        }
    }
    val availableDisplayModes = remember(hasNonLatinScript) {
        if (hasNonLatinScript) {
            listOf(
                LyricDisplayMode.ORIGINAL,
                LyricDisplayMode.ROMANIZED,
                LyricDisplayMode.TRANSLATED_ID,
                LyricDisplayMode.BOTH,
            )
        } else {
            listOf(
                LyricDisplayMode.ORIGINAL,
                LyricDisplayMode.TRANSLATED_ID,
            )
        }
    }
    val isSynced = availableLyrics?.syncedLines?.isNotEmpty() == true && selectableLines.isNotEmpty()
    val activeSelectableIndex = remember(availableLyrics, selectableLines, activeLyricIndex) {
        if (availableLyrics == null) {
            -1
        } else {
            resolveActiveSelectableLyricIndex(availableLyrics, selectableLines, activeLyricIndex)
        }
    }

    var selectionState by remember(availableLyrics?.trackId) {
        mutableStateOf(LyricSelectionState())
    }
    val listState = rememberLazyListState()

    MoodBackHandler(enabled = true) {
        if (selectionState.isActive) {
            selectionState = LyricSelectionState()
        } else {
            onDismiss()
        }
    }

    // Smooth upward auto-scroll active synced line ONLY when not selecting and user is not scrolling manually.
    LaunchedEffect(activeSelectableIndex, availableLyrics?.trackId, selectionState.isActive) {
        if (isSynced &&
            !selectionState.isActive &&
            activeSelectableIndex in selectableLines.indices &&
            !listState.isScrollInProgress
        ) {
            val layoutInfo = listState.layoutInfo
            val viewportHeight = layoutInfo.viewportSize.height
            val targetOffset = if (viewportHeight > 0) viewportHeight / 3 else 0
            val visibleItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeSelectableIndex }
            if (visibleItem != null) {
                val delta = (visibleItem.offset - targetOffset).toFloat()
                if (abs(delta) > 1f) {
                    listState.animateScrollBy(
                        value = delta,
                        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
                    )
                }
            } else {
                listState.animateScrollToItem(
                    index = activeSelectableIndex,
                    scrollOffset = -targetOffset,
                )
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(backdropBrush)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(contentPadding),
    ) {
        val isLandscapeTwoPane = maxWidth > maxHeight && maxWidth >= 560.dp
        var showTimingOffsetBar by remember { mutableStateOf(false) }

        val topBarSlot: @Composable () -> Unit = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        selectionState = LyricSelectionState()
                        onDismiss()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.np_lyrics_close_fullscreen_cd),
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = trackTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = artistName,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.74f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }

                if (isSynced && !selectionState.isActive) {
                    val timingOffsetDesc = stringResource(R.string.np_lyrics_timing_offset_cd)
                    val timingOffsetStateDesc = if (lyricTimingOffsetMs == 0) {
                        stringResource(R.string.np_lyrics_offset_normal)
                    } else {
                        stringResource(
                            R.string.np_lyrics_offset_seconds_desc,
                            String.format(Locale.US, "%+.1f", lyricTimingOffsetMs / 1000.0),
                        )
                    }
                    IconButton(
                        onClick = { showTimingOffsetBar = !showTimingOffsetBar },
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                contentDescription = timingOffsetDesc
                                stateDescription = timingOffsetStateDesc
                            },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Timer,
                            contentDescription = null,
                            tint = if (lyricTimingOffsetMs != 0 || showTimingOffsetBar) {
                                accentColor
                            } else {
                                Color.White.copy(alpha = 0.88f)
                            },
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(48.dp))
                }
            }
        }

        val controlsMetadataSlot: @Composable () -> Unit = {
            AnimatedVisibility(visible = isSynced && !selectionState.isActive && showTimingOffsetBar) {
                LyricTimingOffsetBar(
                    offsetMs = lyricTimingOffsetMs,
                    accentColor = accentColor,
                    onDecrement = { onAdjustLyricOffset(-UserSettings.LYRIC_OFFSET_STEP_MS) },
                    onIncrement = { onAdjustLyricOffset(UserSettings.LYRIC_OFFSET_STEP_MS) },
                    onReset = onResetLyricOffset,
                )
            }

            if (availableLyrics != null && !availableLyrics.isInstrumental && selectableLines.isNotEmpty() && !selectionState.isActive) {
                LyricDisplayModeBar(
                    modes = availableDisplayModes,
                    selectedMode = lyricDisplayMode,
                    isLoading = isTranslatingLyrics,
                    errorMessage = lyricTranslationError,
                    onSelectMode = onSelectLyricDisplayMode,
                    onRetry = onRetryLyricTranslation,
                )
            }

            AnimatedVisibility(
                visible = selectionState.isActive,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(140)),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Black.copy(alpha = 0.30f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                ) {
                    Text(
                        text = selectionState.limitFeedback
                            ?: stringResource(
                                R.string.np_lyrics_selection_hint,
                                LyricSelectionPolicy.MAX_LINES,
                                selectionState.selectedCount,
                                LyricSelectionPolicy.MAX_LINES,
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selectionState.limitFeedback != null) {
                            Color(0xFFFFE082)
                        } else {
                            Color.White
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
        }

        val lyricsViewportSlot: @Composable (Modifier) -> Unit = { viewportModifier ->
            Box(modifier = viewportModifier) {
                when (lyricsState) {
                    is LyricsState.Loading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    modifier = Modifier.size(34.dp),
                                )
                                Text(
                                    text = stringResource(R.string.np_lyrics_loading),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Color.White.copy(alpha = 0.80f),
                                )
                            }
                        }
                    }
                    is LyricsState.Unavailable -> {
                        FullScreenLyricsStatusMessage(
                            title = stringResource(R.string.np_lyrics_unavailable_title),
                            subtitle = stringResource(R.string.np_lyrics_unavailable_subtitle),
                            actionLabel = null,
                            onAction = null,
                        )
                    }
                    is LyricsState.Error -> {
                        FullScreenLyricsStatusMessage(
                            title = stringResource(R.string.np_lyrics_error_title),
                            subtitle = lyricsState.message,
                            actionLabel = stringResource(R.string.action_retry),
                            onAction = onRetryLyrics,
                        )
                    }
                    is LyricsState.Available -> {
                        when {
                            lyricsState.lyrics.isInstrumental -> {
                                FullScreenLyricsStatusMessage(
                                    title = stringResource(R.string.np_lyrics_instrumental_title),
                                    subtitle = stringResource(R.string.np_lyrics_instrumental_subtitle),
                                    actionLabel = null,
                                    onAction = null,
                                )
                            }
                            selectableLines.isEmpty() -> {
                                FullScreenLyricsStatusMessage(
                                    title = stringResource(R.string.np_lyrics_unavailable_title),
                                    subtitle = stringResource(R.string.np_lyrics_unavailable_subtitle),
                                    actionLabel = null,
                                    onAction = null,
                                )
                            }
                            else -> {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    itemsIndexed(
                                        items = selectableLines,
                                        key = { idx, line ->
                                            "fs_${lyricsState.lyrics.trackId}_${line.timestampMs ?: -1L}_$idx"
                                        },
                                        contentType = { _, _ -> "fullscreen_lyric_line" },
                                    ) { index, line ->
                                        val isActive = isSynced && index == activeSelectableIndex
                                        val isSelected = selectionState.isActive &&
                                            index in selectionState.selectedIndices
                                        val isPassed = isSynced &&
                                            !selectionState.isActive &&
                                            activeSelectableIndex >= 0 &&
                                            index < activeSelectableIndex
                                        val romajiLine = if (
                                            lyricDisplayMode == LyricDisplayMode.ROMANIZED ||
                                            lyricDisplayMode == LyricDisplayMode.BOTH
                                        ) {
                                            lyricTranslation?.romanizedLines?.getOrNull(index)
                                                ?.takeIf { it.isNotBlank() }
                                                ?: offlineRomanizedLines.getOrNull(index)?.takeIf { it.isNotBlank() }
                                        } else {
                                            null
                                        }
                                        val translatedLine = if (
                                            lyricDisplayMode == LyricDisplayMode.TRANSLATED_ID ||
                                            lyricDisplayMode == LyricDisplayMode.BOTH
                                        ) {
                                            lyricTranslation?.translatedLines?.getOrNull(index)
                                                ?.takeIf {
                                                    it.isNotBlank() &&
                                                        !it.equals(line.text.trim(), ignoreCase = true)
                                                }
                                        } else {
                                            null
                                        }

                                        FullScreenLyricLineRow(
                                            line = line,
                                            isSynced = isSynced,
                                            isSelectionMode = selectionState.isActive,
                                            isActive = isActive,
                                            isSelected = isSelected,
                                            isPassed = isPassed,
                                            romajiLine = romajiLine,
                                            translatedLine = translatedLine,
                                            accentColor = accentColor,
                                            onClick = {
                                                if (selectionState.isActive) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    selectionState = LyricSelectionPolicy.toggle(
                                                        state = selectionState,
                                                        index = index,
                                                        lines = selectableLines,
                                                    )
                                                } else if (line.timestampMs != null) {
                                                    onSeekToLine(line.timestampMs)
                                                }
                                            },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                selectionState = if (selectionState.isActive) {
                                                    LyricSelectionPolicy.toggle(
                                                        state = selectionState,
                                                        index = index,
                                                        lines = selectableLines,
                                                    )
                                                } else {
                                                    LyricSelectionPolicy.startWith(index, selectableLines)
                                                }
                                            },
                                        )

                                        if (line.isStanzaBreakAfter) {
                                            Spacer(modifier = Modifier.height(10.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val bottomBarSlot: @Composable () -> Unit = {
            FullScreenLyricsBottomBar(
                isSelectionMode = selectionState.isActive,
                selectedCount = selectionState.selectedCount,
                positionMsFlow = positionMsFlow,
                durationMs = durationMs,
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                canShare = selectableLines.isNotEmpty(),
                onCancelSelection = { selectionState = LyricSelectionState() },
                onConfirmShareSelection = {
                    val chosen = LyricSelectionPolicy.selectedTexts(
                        state = selectionState,
                        lines = selectableLines,
                    )
                    if (chosen.isNotEmpty()) {
                        selectionState = LyricSelectionState()
                        onShareLyricLines(chosen)
                    }
                },
                onScrubChange = onScrubChange,
                onScrubCommit = onScrubCommit,
                onTogglePlayPause = onTogglePlayPause,
                onStartSelection = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val seedIdx = activeSelectableIndex
                        .takeIf { it in selectableLines.indices }
                        ?: 0
                    selectionState = LyricSelectionPolicy.startWith(seedIdx, selectableLines)
                },
            )
        }

        if (isLandscapeTwoPane) {
            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .weight(0.38f)
                        .fillMaxHeight()
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        topBarSlot()
                        controlsMetadataSlot()
                    }
                    bottomBarSlot()
                }
                lyricsViewportSlot(
                    Modifier
                        .weight(0.62f)
                        .fillMaxHeight(),
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                topBarSlot()
                controlsMetadataSlot()
                lyricsViewportSlot(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                bottomBarSlot()
            }
        }
    }
}

@Composable
private fun LyricTimingOffsetBar(
    offsetMs: Int,
    accentColor: Color,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    onReset: () -> Unit,
) {
    val canDecrement = offsetMs > UserSettings.MIN_LYRIC_OFFSET_MS
    val canIncrement = offsetMs < UserSettings.MAX_LYRIC_OFFSET_MS
    val seconds = offsetMs / 1000.0
    val label = when {
        offsetMs == 0 -> stringResource(R.string.np_lyrics_offset_zero_short)
        offsetMs % 500 == 0 -> stringResource(
            R.string.np_lyrics_offset_short_format,
            String.format(Locale.US, "%+.1f", seconds),
        )
        else -> stringResource(
            R.string.np_lyrics_offset_short_format,
            String.format(Locale.US, "%+.2f", seconds),
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color.Black.copy(alpha = 0.34f),
        border = BorderStroke(
            width = 1.dp,
            color = if (offsetMs != 0) accentColor.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.16f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.np_lyrics_sync_label),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.85f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = onDecrement,
                    enabled = canDecrement,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Remove,
                        contentDescription = stringResource(R.string.np_lyrics_offset_decrement_cd),
                        tint = if (canDecrement) Color.White else Color.White.copy(alpha = 0.35f),
                    )
                }
                TextButton(
                    onClick = onReset,
                    enabled = offsetMs != 0,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (offsetMs != 0) accentColor else Color.White.copy(alpha = 0.85f),
                    )
                }
                IconButton(
                    onClick = onIncrement,
                    enabled = canIncrement,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.np_lyrics_offset_increment_cd),
                        tint = if (canIncrement) Color.White else Color.White.copy(alpha = 0.35f),
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricDisplayModeBar(
    modes: List<LyricDisplayMode>,
    selectedMode: LyricDisplayMode,
    isLoading: Boolean,
    errorMessage: String?,
    onSelectMode: (LyricDisplayMode) -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            modes.forEach { mode ->
                val selected = mode == selectedMode
                Surface(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelectMode(mode) },
                        ),
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) {
                        Color.White
                    } else {
                        Color.Black.copy(alpha = 0.28f)
                    },
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) {
                            Color.White
                        } else {
                            Color.White.copy(alpha = 0.20f)
                        },
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color(0xFF0A0D10) else Color.White.copy(alpha = 0.88f),
                        )
                        if (selected && isLoading && mode != LyricDisplayMode.ORIGINAL) {
                            CircularProgressIndicator(
                                strokeWidth = 1.8.dp,
                                color = Color(0xFF0A0D10),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
        }

        if (errorMessage != null && selectedMode != LyricDisplayMode.ORIGINAL) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFFFE082),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onRetry,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.action_retry),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }
        }
    }
}
