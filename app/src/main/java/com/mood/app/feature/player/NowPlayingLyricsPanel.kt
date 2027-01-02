package com.mood.app.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mood.app.R
import com.mood.app.domain.lyrics.LyricSelectionPolicy
import com.mood.app.domain.lyrics.SelectableLyricLine
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.TrackLyrics
import com.mood.app.ui.components.MoodPlaybackScrubber
import com.mood.app.ui.motion.LocalReducedMotion
import kotlinx.coroutines.flow.StateFlow

/**
 * Resolves the active index inside [selectableLines] corresponding to [activeLyricIndex] in
 * [TrackLyrics.syncedLines], gracefully falling back to the most recent selectable line when
 * the active timestamp sits on a filtered filler glyph (`♪`).
 */
internal fun resolveActiveSelectableLyricIndex(
    lyrics: TrackLyrics,
    selectableLines: List<SelectableLyricLine>,
    activeLyricIndex: Int,
): Int {
    if (lyrics.syncedLines.isEmpty() || selectableLines.isEmpty()) return -1
    val activeTimestampMs = lyrics.syncedLines.getOrNull(activeLyricIndex)?.timestampMs ?: return -1
    val exact = selectableLines.indexOfFirst { it.timestampMs == activeTimestampMs }
    if (exact >= 0) return exact
    return selectableLines.indexOfLast { (it.timestampMs ?: Long.MAX_VALUE) <= activeTimestampMs }
}

/**
 * Spotify-style artwork-palette-tinted "Pratinjau lirik" card displayed below the playback controls
 * on [NowPlayingScreen]. Shows up to 5 live lines and opens [FullScreenLyricsOverlay] on tap.
 */
@Composable
internal fun NowPlayingLyricsPreviewCard(
    lyricsState: LyricsState,
    activeLyricIndex: Int,
    accentColor: Color,
    onOpenFullScreenLyrics: () -> Unit,
    onRetryLyrics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(24.dp)
    val surfaceColor = MaterialTheme.colorScheme.surface
    val cardColor = remember(accentColor, surfaceColor) {
        val tintedBase = lerp(surfaceColor, accentColor, 0.36f)
        val lum = perceivedLuminance(tintedBase)
        lerp(tintedBase, Color(0xFF0C1016), (0.16f + 0.44f * lum).coerceIn(0.18f, 0.72f))
    }
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onOpenFullScreenLyrics,
            ),
        shape = cardShape,
        color = cardColor,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.np_lyrics_preview_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.28f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInFull,
                        contentDescription = stringResource(R.string.np_lyrics_open_fullscreen_cd),
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            when (lyricsState) {
                is LyricsState.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(vertical = 8.dp),
                    ) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.np_lyrics_preview_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.80f),
                        )
                    }
                }
                is LyricsState.Unavailable -> {
                    Text(
                        text = stringResource(R.string.np_lyrics_preview_unavailable),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                is LyricsState.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.np_lyrics_preview_error),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.90f),
                        )
                        Text(
                            text = lyricsState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                is LyricsState.Available -> {
                    val lyrics = lyricsState.lyrics
                    val selectableLines = remember(lyrics) { lyrics.toSelectableLines() }
                    when {
                        lyrics.isInstrumental -> {
                            Text(
                                text = stringResource(R.string.np_lyrics_preview_instrumental),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.80f),
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                        selectableLines.isEmpty() -> {
                            Text(
                                text = stringResource(R.string.np_lyrics_preview_unavailable),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.78f),
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                        else -> {
                            val isSynced = lyrics.syncedLines.isNotEmpty()
                            val activeSelectableIndex = remember(lyrics, selectableLines, activeLyricIndex) {
                                resolveActiveSelectableLyricIndex(lyrics, selectableLines, activeLyricIndex)
                            }
                            val windowStart = if (isSynced && activeSelectableIndex in selectableLines.indices) {
                                (activeSelectableIndex - 1).coerceIn(
                                    0,
                                    (selectableLines.size - 5).coerceAtLeast(0),
                                )
                            } else {
                                0
                            }

                            if (isSynced) {
                                val reducedMotion = LocalReducedMotion.current
                                // Key AnimatedContent strictly on windowStart so advancing activeSelectableIndex
                                // inside the same 5-line window never triggers a duplicate slide-out/in flicker.
                                AnimatedContent(
                                    targetState = windowStart,
                                    transitionSpec = {
                                        if (reducedMotion) {
                                            fadeIn(tween(120)) togetherWith fadeOut(tween(100))
                                        } else {
                                            val isForward = targetState >= initialState
                                            val enter = slideInVertically(
                                                animationSpec = tween(
                                                    durationMillis = 360,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                            ) { height ->
                                                val delta = (height * 0.24f).toInt()
                                                if (isForward) delta else -delta
                                            } + fadeIn(
                                                animationSpec = tween(
                                                    durationMillis = 280,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                            )
                                            val exit = slideOutVertically(
                                                animationSpec = tween(
                                                    durationMillis = 300,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                            ) { height ->
                                                val delta = (height * 0.24f).toInt()
                                                if (isForward) -delta else delta
                                            } + fadeOut(
                                                animationSpec = tween(
                                                    durationMillis = 200,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                            )
                                            enter togetherWith exit
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clipToBounds(),
                                    label = "LyricsPreviewWindowSlide",
                                ) { targetStart ->
                                    val safeStart = targetStart.coerceIn(0, selectableLines.lastIndex)
                                    val safeEnd = (safeStart + 4).coerceAtMost(selectableLines.lastIndex)
                                    val previewLines = selectableLines.subList(safeStart, safeEnd + 1)

                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        previewLines.forEachIndexed { offset, line ->
                                            val absoluteIndex = safeStart + offset
                                            val isActive = absoluteIndex == activeSelectableIndex
                                            val animMs = if (reducedMotion) 0 else 280
                                            val lineAlpha by animateFloatAsState(
                                                targetValue = when {
                                                    isActive -> 1f
                                                    activeSelectableIndex >= 0 && absoluteIndex < activeSelectableIndex -> 0.50f
                                                    else -> 0.78f
                                                },
                                                animationSpec = tween(
                                                    durationMillis = animMs,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                                label = "previewLyricLineAlpha",
                                            )
                                            val lineScale by animateFloatAsState(
                                                targetValue = if (isActive) 1f else 0.90f,
                                                animationSpec = tween(
                                                    durationMillis = animMs,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                                label = "previewLyricLineScale",
                                            )
                                            // Keep fontSize & lineHeight constant so active-line transitions scale smoothly
                                            // in graphicsLayer without triggering text reflow jitter.
                                            Text(
                                                text = line.text,
                                                style = MaterialTheme.typography.titleMedium.copy(
                                                    fontSize = 19.sp,
                                                    lineHeight = 25.sp,
                                                    fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Bold,
                                                ),
                                                color = Color.White,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.graphicsLayer {
                                                    alpha = lineAlpha
                                                    scaleX = lineScale
                                                    scaleY = lineScale
                                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                                },
                                            )
                                        }
                                    }
                                }
                            } else {
                                val windowEnd = (windowStart + 4).coerceAtMost(selectableLines.lastIndex)
                                val previewLines = selectableLines.subList(windowStart, windowEnd + 1)
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    previewLines.forEach { line ->
                                        Text(
                                            text = line.text,
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontSize = 17.sp,
                                                lineHeight = 23.sp,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                            color = Color.White.copy(alpha = 0.88f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onOpenFullScreenLyrics,
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF0A0D10),
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.np_lyrics_show_button),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (lyricsState is LyricsState.Error) {
                    TextButton(onClick = onRetryLyrics) {
                        Text(
                            text = stringResource(R.string.action_retry),
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Selectable, synced lyric row rendered inside [FullScreenLyricsOverlay].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FullScreenLyricLineRow(
    line: SelectableLyricLine,
    isSynced: Boolean,
    isSelectionMode: Boolean,
    isActive: Boolean,
    isSelected: Boolean,
    isPassed: Boolean,
    romajiLine: String?,
    translatedLine: String?,
    accentColor: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val lyricAnimDuration = if (reducedMotion) 0 else 300
    val lineScale by animateFloatAsState(
        targetValue = if (isSelectionMode || !isSynced || isActive) {
            1f
        } else {
            0.92f
        },
        animationSpec = tween(
            durationMillis = lyricAnimDuration,
            easing = FastOutSlowInEasing,
        ),
        label = "fsLyricLineScale",
    )
    val lineTranslationY by animateFloatAsState(
        targetValue = when {
            reducedMotion || isSelectionMode || !isSynced || isActive -> 0f
            isPassed -> -4f
            else -> 4f
        },
        animationSpec = tween(
            durationMillis = lyricAnimDuration,
            easing = FastOutSlowInEasing,
        ),
        label = "fsLyricLineOffsetY",
    )
    val lineAlpha by animateFloatAsState(
        targetValue = when {
            isSelectionMode && isSelected -> 1f
            isSelectionMode -> 0.42f
            isActive -> 1f
            isPassed -> 0.48f
            isSynced -> 0.66f
            else -> 0.90f
        },
        animationSpec = tween(
            durationMillis = lyricAnimDuration,
            easing = FastOutSlowInEasing,
        ),
        label = "fsLyricLineAlpha",
    )
    val rowBackground by animateColorAsState(
        targetValue = if (isSelected) {
            Color.White.copy(alpha = 0.18f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 200),
        label = "fsLyricRowBg",
    )
    val rowBorderColor by animateColorAsState(
        targetValue = if (isSelected) {
            Color.White.copy(alpha = 0.36f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 200),
        label = "fsLyricRowBorder",
    )

    val rowShape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(rowBackground)
            .border(
                width = 1.dp,
                color = rowBorderColor,
                shape = rowShape,
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(
                horizontal = if (isSelectionMode) 14.dp else 6.dp,
                vertical = if (isSelectionMode) 11.dp else 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isSelectionMode) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) {
                            Color.White
                        } else {
                            Color.White.copy(alpha = 0.22f)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color(0xFF0A0D10),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    scaleX = lineScale
                    scaleY = lineScale
                    translationY = lineTranslationY
                    alpha = lineAlpha
                    transformOrigin = TransformOrigin(0f, 0.5f)
                },
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            // Keep fontSize & lineHeight constant so active-line highlights never
            // cause vertical reflow jitter; prominence scales in graphicsLayer.
            Text(
                text = line.text,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 24.sp,
                    lineHeight = 32.sp,
                    fontWeight = when {
                        isSelected || (!isSelectionMode && isActive) -> FontWeight.ExtraBold
                        else -> FontWeight.Bold
                    },
                ),
                color = Color.White,
            )
            if (romajiLine != null) {
                Text(
                    text = romajiLine,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        fontStyle = FontStyle.Italic,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = Color.White.copy(alpha = 0.78f),
                )
            }
            if (translatedLine != null) {
                Text(
                    text = translatedLine,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = lerp(accentColor, Color.White, 0.55f),
                )
            }
        }
    }
}

@Composable
internal fun FullScreenLyricsBottomBar(
    isSelectionMode: Boolean,
    selectedCount: Int,
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    isPlaying: Boolean,
    isBuffering: Boolean,
    canShare: Boolean,
    onCancelSelection: () -> Unit,
    onConfirmShareSelection: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onStartSelection: () -> Unit,
) {
    AnimatedContent(
        targetState = isSelectionMode,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
        label = "FullScreenLyricsBottomBar",
    ) { isSelecting ->
        if (isSelecting) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                shape = RoundedCornerShape(22.dp),
                color = Color.Black.copy(alpha = 0.36f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = onCancelSelection) {
                        Text(
                            text = stringResource(R.string.action_cancel),
                            color = Color.White.copy(alpha = 0.88f),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Text(
                        text = stringResource(
                            R.string.np_lyrics_selected_count,
                            selectedCount,
                            LyricSelectionPolicy.MAX_LINES,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )

                    Button(
                        enabled = selectedCount > 0,
                        onClick = onConfirmShareSelection,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color(0xFF0A0D10),
                            disabledContainerColor = Color.White.copy(alpha = 0.30f),
                            disabledContentColor = Color(0xFF0A0D10).copy(alpha = 0.55f),
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.np_lyrics_share_button),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                FullScreenLyricsScrubber(
                    positionMsFlow = positionMsFlow,
                    durationMs = durationMs,
                    onScrubChange = onScrubChange,
                    onScrubCommit = onScrubCommit,
                )

                Spacer(modifier = Modifier.height(6.dp))

                val playPauseLabel = when {
                    isBuffering -> stringResource(R.string.np_buffering_playback)
                    isPlaying -> stringResource(R.string.player_pause)
                    else -> stringResource(R.string.player_play)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(modifier = Modifier.size(48.dp))

                    FilledIconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier
                            .size(60.dp)
                            .semantics { contentDescription = playPauseLabel },
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color.White,
                            contentColor = Color(0xFF0A0D10),
                        ),
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.6.dp,
                                color = Color(0xFF0A0D10),
                            )
                        } else {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }

                    IconButton(
                        enabled = canShare,
                        onClick = onStartSelection,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = stringResource(R.string.np_lyrics_select_to_share_cd),
                            tint = if (canShare) Color.White else Color.White.copy(alpha = 0.32f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FullScreenLyricsStatusMessage(
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF0A0D10),
                    ),
                ) {
                    Text(
                        text = actionLabel,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun FullScreenLyricsScrubber(
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
) {
    MoodPlaybackScrubber(
        positionMsFlow = positionMsFlow,
        durationMs = durationMs,
        activeTrackColor = Color.White,
        thumbColor = Color.White,
        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
        labelColor = Color.White.copy(alpha = 0.78f),
        thumbContainerHeight = 20.dp,
        onScrubChange = onScrubChange,
        onScrubCommit = onScrubCommit,
    )
}
