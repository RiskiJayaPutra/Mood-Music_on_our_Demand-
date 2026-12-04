package com.mood.app.feature.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mood.app.domain.model.LyricsState
import com.mood.app.ui.theme.MoodColors

/**
 * Self-contained synced/plain lyrics panel for [NowPlayingScreen].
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
    onShareLyricQuote: (String) -> Unit,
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
                    lyrics.syncedLines.isNotEmpty() -> {
                        val listState = rememberLazyListState()
                        LaunchedEffect(activeLyricIndex, lyrics.trackId) {
                            if (activeLyricIndex in lyrics.syncedLines.indices &&
                                !listState.isScrollInProgress
                            ) {
                                val viewportHeight = listState.layoutInfo.viewportSize.height
                                val centerOffset = if (viewportHeight > 0) -(viewportHeight / 3) else 0
                                listState.animateScrollToItem(
                                    index = activeLyricIndex,
                                    scrollOffset = centerOffset,
                                )
                            }
                        }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item(key = "lyrics-quote-hint") {
                                Text(
                                    text = "Ketuk untuk loncat • Tahan baris untuk bagikan kutipan",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MoodColors.TextSecondary.copy(alpha = 0.78f),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                )
                            }
                            itemsIndexed(
                                items = lyrics.syncedLines,
                                key = { index, line -> "${lyrics.trackId}_${line.timestampMs}_$index" },
                            ) { index, line ->
                                val isActive = index == activeLyricIndex
                                val textColor by animateColorAsState(
                                    targetValue = if (isActive) {
                                        MoodColors.TextPrimary
                                    } else {
                                        MoodColors.TextSecondary.copy(alpha = 0.55f)
                                    },
                                    label = "lyricLineColor",
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            if (isActive) accentColor.copy(alpha = 0.14f) else Color.Transparent,
                                        )
                                        .combinedClickable(
                                            onClick = { onSeekToLine(line.timestampMs) },
                                            onLongClick = {
                                                val quote = line.text.trim()
                                                if (quote.isNotEmpty()) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    onShareLyricQuote(quote)
                                                }
                                            },
                                        )
                                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = line.text.ifBlank { "♪" },
                                        style = if (isActive) {
                                            MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                                        } else {
                                            MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                                        },
                                        color = textColor,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isActive && line.text.isNotBlank()) {
                                        IconButton(
                                            onClick = { onShareLyricQuote(line.text.trim()) },
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Share,
                                                contentDescription = "Bagikan kutipan lirik",
                                                tint = accentColor,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    !lyrics.plainLyrics.isNullOrBlank() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Lirik tanpa sinkronisasi",
                                style = MaterialTheme.typography.labelMedium,
                                color = accentColor,
                            )
                            Text(
                                text = lyrics.plainLyrics,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MoodColors.TextPrimary,
                            )
                        }
                    }
                    else -> {
                        LyricsStatusMessage(
                            title = "Lirik belum tersedia",
                            subtitle = "Kami belum menemukan lirik untuk lagu ini.",
                            actionLabel = null,
                            accentColor = accentColor,
                            onAction = null,
                        )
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
