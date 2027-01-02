package com.mood.app.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.lyrics.LyricRomanizer
import com.mood.app.domain.lyrics.LyricSelectionPolicy
import com.mood.app.domain.lyrics.LyricSelectionState
import com.mood.app.domain.lyrics.SelectableLyricLine
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.LyricDisplayMode
import com.mood.app.domain.model.LyricTranslationResult
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.TrackLyrics
import com.mood.app.domain.model.UserSettings
import com.mood.app.ui.motion.LocalReducedMotion
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.text.font.FontStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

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
        offsetMs == 0 -> "0.0d"
        offsetMs % 500 == 0 -> String.format(Locale.US, "%+.1fd", seconds)
        else -> String.format(Locale.US, "%+.2fd", seconds)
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
                text = "Sinkronisasi lirik",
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
                        contentDescription = "Mundurkan lirik 0,5 detik",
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
                        contentDescription = "Majukan lirik 0,5 detik",
                        tint = if (canIncrement) Color.White else Color.White.copy(alpha = 0.35f),
                    )
                }
            }
        }
    }
}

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
                    text = "Pratinjau lirik",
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
                        contentDescription = "Buka lirik layar penuh",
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
                            text = "Mencari lirik lagu...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.80f),
                        )
                    }
                }
                is LyricsState.Unavailable -> {
                    Text(
                        text = "Lirik belum tersedia untuk lagu ini.",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                is LyricsState.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Gagal memuat lirik saat ini.",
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
                                text = "Musik instrumental. Nikmati alunannya.",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.80f),
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                        selectableLines.isEmpty() -> {
                            Text(
                                text = "Lirik belum tersedia untuk lagu ini.",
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
                        text = "Tampilkan lirik",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (lyricsState is LyricsState.Error) {
                    TextButton(onClick = onRetryLyrics) {
                        Text(
                            text = "Coba Lagi",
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
 * Full-screen immersive Spotify-style lyrics overlay with generous 22–24sp typography,
 * synced auto-scroll, playback scrubber + centered Play/Pause + Share controls, and strict
 * contiguous 1–5 line selection mode that feeds directly into MOOD Share Studio HD.
 */
@OptIn(ExperimentalFoundationApi::class)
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

    BackHandler(enabled = true) {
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
                        contentDescription = "Tutup lirik layar penuh",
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
                    IconButton(
                        onClick = { showTimingOffsetBar = !showTimingOffsetBar },
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                contentDescription = "Atur sinkronisasi waktu lirik"
                                stateDescription = if (lyricTimingOffsetMs == 0) {
                                    "Normal"
                                } else {
                                    String.format(Locale.US, "%+.1f detik", lyricTimingOffsetMs / 1000.0)
                                }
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
                            ?: "Pilih hingga ${LyricSelectionPolicy.MAX_LINES} baris berurutan (${selectionState.selectedCount}/${LyricSelectionPolicy.MAX_LINES})",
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
                                    text = "Mencari lirik...",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Color.White.copy(alpha = 0.80f),
                                )
                            }
                        }
                    }
                    is LyricsState.Unavailable -> {
                        FullScreenLyricsStatusMessage(
                            title = "Lirik belum tersedia",
                            subtitle = "Kami belum menemukan lirik untuk lagu ini.",
                            actionLabel = null,
                            onAction = null,
                        )
                    }
                    is LyricsState.Error -> {
                        FullScreenLyricsStatusMessage(
                            title = "Gagal memuat lirik",
                            subtitle = lyricsState.message,
                            actionLabel = "Coba Lagi",
                            onAction = onRetryLyrics,
                        )
                    }
                    is LyricsState.Available -> {
                        when {
                            lyricsState.lyrics.isInstrumental -> {
                                FullScreenLyricsStatusMessage(
                                    title = "Instrumental",
                                    subtitle = "Nikmati alunan musiknya.",
                                    actionLabel = null,
                                    onAction = null,
                                )
                            }
                            selectableLines.isEmpty() -> {
                                FullScreenLyricsStatusMessage(
                                    title = "Lirik belum tersedia",
                                    subtitle = "Kami belum menemukan lirik untuk lagu ini.",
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

                                        val reducedMotion = LocalReducedMotion.current
                                        val lyricAnimDuration = if (reducedMotion) 0 else 300
                                        val lineScale by animateFloatAsState(
                                            targetValue = if (selectionState.isActive || !isSynced || isActive) {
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
                                                reducedMotion || selectionState.isActive || !isSynced || isActive -> 0f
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
                                                selectionState.isActive && isSelected -> 1f
                                                selectionState.isActive -> 0.42f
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
                                                .padding(
                                                    horizontal = if (selectionState.isActive) 14.dp else 6.dp,
                                                    vertical = if (selectionState.isActive) 11.dp else 4.dp,
                                                ),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            if (selectionState.isActive) {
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
                                                            isSelected || (!selectionState.isActive && isActive) -> FontWeight.ExtraBold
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
            AnimatedContent(
                targetState = selectionState.isActive,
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
                            TextButton(
                                onClick = { selectionState = LyricSelectionState() },
                            ) {
                                Text(
                                    text = "Batal",
                                    color = Color.White.copy(alpha = 0.88f),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            Text(
                                text = "${selectionState.selectedCount}/${LyricSelectionPolicy.MAX_LINES} baris",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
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
                                    text = "Bagikan",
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
                            isBuffering -> "Memuat pemutaran"
                            isPlaying -> "Jeda"
                            else -> "Putar"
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

                            val canShare = selectableLines.isNotEmpty()
                            IconButton(
                                enabled = canShare,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    val seedIdx = activeSelectableIndex
                                        .takeIf { it in selectableLines.indices }
                                        ?: 0
                                    selectionState = LyricSelectionPolicy.startWith(seedIdx, selectableLines)
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = "Pilih lirik untuk dibagikan",
                                    tint = if (canShare) Color.White else Color.White.copy(alpha = 0.32f),
                                )
                            }
                        }
                    }
                }
            }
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
private fun FullScreenLyricsStatusMessage(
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FullScreenLyricsScrubber(
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1L)
    val livePositionMs by positionMsFlow.collectAsStateWithLifecycle()
    var isSliding by remember { mutableStateOf(false) }
    var pendingCommitMs by remember { mutableStateOf<Long?>(null) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(pendingCommitMs) {
        val target = pendingCommitMs ?: return@LaunchedEffect
        delay(1_500L)
        if (pendingCommitMs == target) {
            pendingCommitMs = null
        }
    }

    val activePendingMs = pendingCommitMs?.takeIf { abs(livePositionMs - it) > 1_500L }
    val displayedPositionMs = when {
        isSliding -> (dragFraction * safeDurationMs).roundToLong().coerceIn(0L, safeDurationMs)
        activePendingMs != null -> activePendingMs.coerceIn(0L, safeDurationMs)
        else -> livePositionMs.coerceIn(0L, safeDurationMs)
    }
    val sliderFraction = if (isSliding) {
        dragFraction
    } else {
        (displayedPositionMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
    }
    val formattedCurrent = formatPlaybackMillis(displayedPositionMs)
    val formattedTotal = formatPlaybackMillis(durationMs.coerceAtLeast(0L))

    val thumbInteractionSource = remember { MutableInteractionSource() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = sliderFraction,
            onValueChange = { fraction ->
                val clamped = fraction.coerceIn(0f, 1f)
                isSliding = true
                pendingCommitMs = null
                dragFraction = clamped
                onScrubChange((clamped * safeDurationMs).roundToLong())
            },
            onValueChangeFinished = {
                val targetMs = (dragFraction * safeDurationMs).roundToLong()
                isSliding = false
                pendingCommitMs = targetMs
                onScrubCommit(targetMs)
            },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "Posisi pemutaran"
                    stateDescription = "$formattedCurrent dari $formattedTotal"
                },
            interactionSource = thumbInteractionSource,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.25f),
            ),
            track = { sliderState ->
                SliderDefaults.Track(
                    modifier = Modifier.height(4.dp),
                    sliderState = sliderState,
                    colors = SliderDefaults.colors(
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                    ),
                    thumbTrackGapSize = 0.dp,
                    drawTick = { _, _ -> },
                    drawStopIndicator = null,
                )
            },
            thumb = {
                SliderDefaults.Thumb(
                    modifier = Modifier
                        .height(20.dp)
                        .width(12.dp)
                        .padding(vertical = 4.dp),
                    thumbSize = DpSize(12.dp, 12.dp),
                    interactionSource = thumbInteractionSource,
                    colors = SliderDefaults.colors(thumbColor = Color.White),
                )
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatPlaybackMillis(displayedPositionMs),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = Color.White.copy(alpha = 0.78f),
            )
            Text(
                text = formatPlaybackMillis(durationMs.coerceAtLeast(0L)),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = Color.White.copy(alpha = 0.78f),
            )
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
        LazyRow(
            modifier = Modifier.selectableGroup(),
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(
                items = modes,
                key = { it.name },
                contentType = { "lyric_mode_chip" },
            ) { mode ->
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
                        text = "Coba Lagi",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }
        }
    }
}
