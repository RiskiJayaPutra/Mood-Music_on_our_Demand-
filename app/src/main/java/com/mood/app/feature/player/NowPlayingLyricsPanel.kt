package com.mood.app.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mood.app.domain.lyrics.LyricSelectionPolicy
import com.mood.app.domain.lyrics.LyricSelectionState
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.UserSettings
import com.mood.app.ui.theme.MoodColors
import java.util.Locale

/**
 * Self-contained synced & plain lyrics panel for [NowPlayingScreen] with MOOD v4.0 Multi-Line
 * Lyric Selection (`1..5` contiguous lines via 2-tap range selection).
 * Must always be hosted in a bounded container (never inside a vertically scrolling parent).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NowPlayingLyricsPanel(
    lyricsState: LyricsState,
    activeLyricIndex: Int,
    accentColor: Color,
    onSeekToLine: (Long) -> Unit,
    onRetryLyrics: () -> Unit,
    onShareLyricLines: (List<String>) -> Unit,
    lyricTimingOffsetMs: Int = 0,
    onAdjustLyricOffset: (Int) -> Unit = {},
    onResetLyricOffset: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    val haptic = LocalHapticFeedback.current
    Surface(
        modifier = modifier,
        shape = shape,
        color = MoodColors.SurfaceVariant.copy(alpha = 0.65f),
    ) {
        when (lyricsState) {
            is LyricsState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            color = accentColor,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = "Mencari lirik...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MoodColors.TextSecondary,
                        )
                    }
                }
            }
            is LyricsState.Unavailable -> {
                LyricsStatusMessage(
                    title = "Lirik belum tersedia",
                    subtitle = "Kami belum menemukan lirik untuk lagu ini.",
                    actionLabel = null,
                    accentColor = accentColor,
                    onAction = null,
                )
            }
            is LyricsState.Error -> {
                LyricsStatusMessage(
                    title = "Gagal memuat lirik",
                    subtitle = lyricsState.message,
                    actionLabel = "Coba Lagi",
                    accentColor = accentColor,
                    onAction = onRetryLyrics,
                )
            }
            is LyricsState.Available -> {
                val lyrics = lyricsState.lyrics
                val selectableLines = remember(lyrics) { lyrics.toSelectableLines() }
                when {
                    lyrics.isInstrumental -> {
                        LyricsStatusMessage(
                            title = "Instrumental",
                            subtitle = "Nikmati alunan musiknya.",
                            actionLabel = null,
                            accentColor = accentColor,
                            onAction = null,
                        )
                    }
                    selectableLines.isEmpty() -> {
                        LyricsStatusMessage(
                            title = "Lirik belum tersedia",
                            subtitle = "Kami belum menemukan lirik untuk lagu ini.",
                            actionLabel = null,
                            accentColor = accentColor,
                            onAction = null,
                        )
                    }
                    else -> {
                        val isSynced = lyrics.syncedLines.isNotEmpty()
                        val activeTimestampMs = if (isSynced) {
                            lyrics.syncedLines.getOrNull(activeLyricIndex)?.timestampMs
                        } else {
                            null
                        }
                        val activeSelectableIndex = remember(selectableLines, activeTimestampMs) {
                            if (activeTimestampMs == null) {
                                -1
                            } else {
                                selectableLines.indexOfFirst { it.timestampMs == activeTimestampMs }
                            }
                        }

                        var selectionState by remember(lyrics.trackId) {
                            mutableStateOf(LyricSelectionState())
                        }
                        val listState = rememberLazyListState()

                        BackHandler(enabled = selectionState.isActive) {
                            selectionState = LyricSelectionState()
                        }

                        // Auto-scroll active synced line ONLY when not selecting & user isn't dragging
                        LaunchedEffect(activeSelectableIndex, lyrics.trackId, selectionState.isActive) {
                            if (isSynced &&
                                !selectionState.isActive &&
                                activeSelectableIndex in selectableLines.indices &&
                                !listState.isScrollInProgress
                            ) {
                                val viewportHeight = listState.layoutInfo.viewportSize.height
                                val centerOffset = if (viewportHeight > 0) -(viewportHeight / 3) else 0
                                listState.animateScrollToItem(
                                    index = activeSelectableIndex,
                                    scrollOffset = centerOffset,
                                )
                            }
                        }

                        Column(modifier = Modifier.fillMaxSize()) {
                            // Sticky Top Action Header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MoodColors.ElevatedSurface.copy(alpha = 0.52f))
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = when {
                                        selectionState.isActive -> selectionState.limitFeedback
                                            ?: "Pilih hingga ${LyricSelectionPolicy.MAX_LINES} baris berurutan"
                                        isSynced -> "Ketuk loncat · Tahan pilih lirik"
                                        else -> "Lirik teks · Tahan pilih lirik"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selectionState.limitFeedback != null) {
                                        accentColor
                                    } else {
                                        MoodColors.TextSecondary.copy(alpha = 0.85f)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!selectionState.isActive) {
                                    if (isSynced) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        LyricTimingOffsetStepper(
                                            offsetMs = lyricTimingOffsetMs,
                                            accentColor = accentColor,
                                            onDecrement = { onAdjustLyricOffset(-UserSettings.LYRIC_OFFSET_STEP_MS) },
                                            onIncrement = { onAdjustLyricOffset(UserSettings.LYRIC_OFFSET_STEP_MS) },
                                            onReset = onResetLyricOffset,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                val seedIdx = activeSelectableIndex.takeIf { it in selectableLines.indices } ?: 0
                                                selectionState = LyricSelectionPolicy.startWith(seedIdx, selectableLines)
                                            },
                                        shape = RoundedCornerShape(50),
                                        color = accentColor.copy(alpha = 0.18f),
                                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Share,
                                                contentDescription = "Pilih lirik untuk dibagikan",
                                                tint = accentColor,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = "Bagikan",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MoodColors.TextPrimary,
                                            )
                                        }
                                    }
                                }
                            }

                            // Unified LazyColumn for Synced & Plain Lyrics
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(
                                    items = selectableLines,
                                    key = { idx, line -> "${lyrics.trackId}_${line.timestampMs ?: -1L}_$idx" },
                                ) { index, line ->
                                    val isActive = isSynced && index == activeSelectableIndex
                                    val isSelected = selectionState.isActive && index in selectionState.selectedIndices

                                    val textColor by animateColorAsState(
                                        targetValue = when {
                                            selectionState.isActive && isSelected -> MoodColors.TextPrimary
                                            selectionState.isActive -> MoodColors.TextSecondary.copy(alpha = 0.42f)
                                            isActive -> MoodColors.TextPrimary
                                            isSynced -> MoodColors.TextSecondary.copy(alpha = 0.58f)
                                            else -> MoodColors.TextPrimary.copy(alpha = 0.90f)
                                        },
                                        label = "lyricLineColor",
                                    )
                                    val rowBg by animateColorAsState(
                                        targetValue = when {
                                            isSelected -> accentColor.copy(alpha = 0.22f)
                                            !selectionState.isActive && isActive -> accentColor.copy(alpha = 0.14f)
                                            else -> Color.Transparent
                                        },
                                        label = "lyricRowBg",
                                    )

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(rowBg)
                                            .combinedClickable(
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
                                                        LyricSelectionPolicy.toggle(selectionState, index, selectableLines)
                                                    } else {
                                                        LyricSelectionPolicy.startWith(index, selectableLines)
                                                    }
                                                },
                                            )
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (selectionState.isActive) {
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (isSelected) accentColor else MoodColors.OutlineSubtle.copy(alpha = 0.45f),
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (isSelected) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = Color(0xFF0A0D10),
                                                        modifier = Modifier.size(13.dp),
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = line.text,
                                            style = when {
                                                isSelected -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                !selectionState.isActive && isActive -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                                                else -> MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                                            },
                                            color = textColor,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }

                                    if (line.isStanzaBreakAfter) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                    }
                                }
                            }

                            // Docked Multi-Line Selection Action Bar
                            AnimatedVisibility(
                                visible = selectionState.isActive,
                                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MoodColors.ElevatedSurface.copy(alpha = 0.96f),
                                    tonalElevation = 4.dp,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        TextButton(
                                            onClick = { selectionState = LyricSelectionState() },
                                        ) {
                                            Text("Batal", color = MoodColors.TextSecondary)
                                        }

                                        Text(
                                            text = "${selectionState.selectedCount}/${LyricSelectionPolicy.MAX_LINES} baris",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MoodColors.TextPrimary,
                                        )

                                        Button(
                                            enabled = selectionState.selectedCount > 0,
                                            onClick = {
                                                val chosen = LyricSelectionPolicy.selectedTexts(
                                                    state = selectionState,
                                                    lines = selectableLines,
                                                )
                                                if (chosen.isNotEmpty()) {
                                                    selectionState = LyricSelectionState()
                                                    onShareLyricLines(chosen)
                                                }
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = accentColor,
                                                contentColor = Color(0xFF0A0D10),
                                            ),
                                        ) {
                                            Text(
                                                text = "Buat Kartu",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsStatusMessage(
    title: String,
    subtitle: String,
    actionLabel: String?,
    accentColor: Color,
    onAction: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = null,
                tint = MoodColors.TextSecondary,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MoodColors.TextPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MoodColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) {
                    Text(text = actionLabel, color = accentColor)
                }
            }
        }
    }
}

@Composable
private fun LyricTimingOffsetStepper(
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
        offsetMs == 0 -> "0.0d"
        offsetMs % 500 == 0 -> String.format(Locale.US, "%+.1fd", seconds)
        else -> String.format(Locale.US, "%+.2fd", seconds)
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = MoodColors.SurfaceVariant.copy(alpha = 0.85f),
        border = BorderStroke(
            width = 1.dp,
            color = if (offsetMs != 0) accentColor.copy(alpha = 0.55f) else MoodColors.OutlineSubtle.copy(alpha = 0.5f),
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "−",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (canDecrement) MoodColors.TextPrimary else MoodColors.TextSecondary.copy(alpha = 0.4f),
                modifier = Modifier
                    .clip(RoundedCornerShape(topStart = 50.dp, bottomStart = 50.dp))
                    .clickable(enabled = canDecrement, onClick = onDecrement)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (offsetMs != 0) accentColor else MoodColors.TextSecondary,
                modifier = Modifier
                    .clickable(enabled = offsetMs != 0, onClick = onReset)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Text(
                text = "+",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (canIncrement) MoodColors.TextPrimary else MoodColors.TextSecondary.copy(alpha = 0.4f),
                modifier = Modifier
                    .clip(RoundedCornerShape(topEnd = 50.dp, bottomEnd = 50.dp))
                    .clickable(enabled = canIncrement, onClick = onIncrement)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}
