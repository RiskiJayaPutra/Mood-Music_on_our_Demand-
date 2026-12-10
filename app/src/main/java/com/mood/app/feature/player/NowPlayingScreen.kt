package com.mood.app.feature.player

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.AudioEffectsBottomSheet
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.share.ShareStudioContent
import com.mood.app.ui.components.share.ShareStudioSheet
import com.mood.app.ui.components.share.ShareStudioTab
import com.mood.app.ui.theme.MoodColors
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Full-screen Now Playing route with dynamic artwork-derived palette, queue-synced
 * [NowPlayingArtworkPager], pull-down-to-collapse gesture, Spotify-style scrollable
 * Lyrics Preview & About Artist cards, Full-Screen Immersive Lyrics overlay, and modal sheets.
 */
@Composable
fun NowPlayingScreen(
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onOpenArtistSearch: () -> Unit = {},
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val track = uiState.currentTrack
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    val paletteColors = rememberAnimatedArtworkPalette(
        artworkUrl = track?.artworkUrl,
        fallbackAccent = MaterialTheme.colorScheme.primary,
        title = track?.title.orEmpty(),
    )

    var showFullScreenLyrics by rememberSaveable { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistSheet by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showAudioEffectsSheet by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var shareStudioInitialTab by remember { mutableStateOf(ShareStudioTab.TRACK) }
    var selectedLyricLines by remember { mutableStateOf<List<String>>(emptyList()) }

    val openTrackShareStudio: () -> Unit = {
        selectedLyricLines = emptyList()
        shareStudioInitialTab = ShareStudioTab.TRACK
        showShareSheet = true
    }
    val openLyricShareStudio: (List<String>) -> Unit = { lines ->
        selectedLyricLines = lines
        shareStudioInitialTab = ShareStudioTab.LYRIC
        showShareSheet = true
    }

    val collapseOffsetY = remember { Animatable(0f) }
    var collapseHapticFired by remember { mutableStateOf(false) }
    val collapseThresholdPx = with(LocalDensity.current) { 112.dp.toPx() }
    val latestOnBack by rememberUpdatedState(onBack)

    val pullDownModifier = Modifier.pointerInput(collapseThresholdPx) {
        detectVerticalDragGestures(
            onDragStart = { collapseHapticFired = false },
            onVerticalDrag = { change, dragAmount ->
                val candidate = (collapseOffsetY.value + dragAmount).coerceAtLeast(0f)
                if (candidate > 0f || collapseOffsetY.value > 0f) {
                    change.consume()
                    val crossed = PlayerGesturePolicy.evaluatePullDownCollapse(
                        offsetY = candidate,
                        thresholdPx = collapseThresholdPx,
                    )
                    if (crossed && !collapseHapticFired) {
                        collapseHapticFired = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    } else if (!crossed) {
                        collapseHapticFired = false
                    }
                    coroutineScope.launch { collapseOffsetY.snapTo(candidate) }
                }
            },
            onDragCancel = {
                collapseHapticFired = false
                coroutineScope.launch {
                    collapseOffsetY.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    )
                }
            },
            onDragEnd = {
                collapseHapticFired = false
                val shouldCollapse = PlayerGesturePolicy.evaluatePullDownCollapse(
                    offsetY = collapseOffsetY.value,
                    thresholdPx = collapseThresholdPx,
                )
                coroutineScope.launch {
                    if (shouldCollapse) {
                        collapseOffsetY.animateTo(collapseThresholdPx * 3f, animationSpec = tween(150))
                        latestOnBack()
                        collapseOffsetY.snapTo(0f)
                    } else {
                        collapseOffsetY.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        )
                    }
                }
            },
        )
    }

    val backgroundBrush = remember(paletteColors.backgroundTint) {
        smoothVerticalGradientBrush(
            from = paletteColors.backgroundTint,
            to = MoodColors.Background,
        )
    }

    val activeTeaserLine = remember(uiState.lyricsState, uiState.activeLyricIndex) {
        val lyrics = (uiState.lyricsState as? LyricsState.Available)?.lyrics ?: return@remember null
        if (lyrics.isInstrumental || lyrics.syncedLines.isEmpty()) return@remember null
        val selectable = lyrics.toSelectableLines()
        val idx = resolveActiveSelectableLyricIndex(lyrics, selectable, uiState.activeLyricIndex)
        selectable.getOrNull(idx)?.text
    }

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(0, collapseOffsetY.value.roundToInt()) }
                .graphicsLayer {
                    val progress = (collapseOffsetY.value / (collapseThresholdPx * 3f)).coerceIn(0f, 1f)
                    alpha = (1f - progress * 0.45f).coerceIn(0.55f, 1f)
                }
                .background(backgroundBrush)
                .drawBehind {
                    drawRect(
                        brush = smoothRadialGlowBrush(
                            glowColor = paletteColors.glowTint,
                            center = Offset(size.width * 0.5f, size.height * 0.24f),
                            radius = maxOf(size.width, size.height) * 0.72f,
                            maxAlpha = 0.44f,
                        ),
                    )
                }
                .padding(contentPadding),
        ) {
            if (track == null) {
                Column(modifier = Modifier.fillMaxSize()) {
                    NowPlayingTopBar(
                        subtitle = "Antrean",
                        onBack = onBack,
                        onShareTrack = null,
                        modifier = pullDownModifier,
                    )
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        MoodEmptyState(
                            title = "Belum ada lagu yang diputar",
                            subtitle = "Pilih lagu dari Beranda, Cari, atau Koleksi untuk mulai mendengarkan.",
                            actionLabel = "Jelajahi musik",
                            onAction = onBack,
                        )
                    }
                }
            } else {
                val openArtist = {
                    val (_, cleanedArtist) = LrcParser.cleanTrackQuery("", track.artistName)
                    val targetArtist = cleanedArtist.ifBlank { track.artistName.trim() }
                    if (onOpenArtistDetail != null &&
                        targetArtist.isNotBlank() &&
                        !targetArtist.equals("Unknown Artist", ignoreCase = true)
                    ) {
                        onOpenArtistDetail(targetArtist, track.channelId)
                    } else if (viewModel.openArtistSearch(track.artistName)) {
                        onOpenArtistSearch()
                    }
                }

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val isLandscape = maxWidth > maxHeight && maxWidth >= 600.dp
                    val isCompactHeight = maxHeight < 560.dp

                    when {
                        isLandscape -> {
                            val artworkSize = minOf(maxHeight - 88.dp, maxWidth - 360.dp)
                                .coerceIn(130.dp, 290.dp)
                            val rightScrollState = rememberScrollState()
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 24.dp),
                            ) {
                                NowPlayingTopBar(
                                    subtitle = track.albumName.ifBlank { "Pemutar MOOD" },
                                    onBack = onBack,
                                    onShareTrack = openTrackShareStudio,
                                    modifier = pullDownModifier,
                                )
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        NowPlayingArtworkPager(
                                            queue = uiState.queue,
                                            currentIndex = uiState.currentIndex,
                                            fallbackTrack = track,
                                            repeatMode = uiState.repeatMode,
                                            positionMs = uiState.displayPositionMs,
                                            durationMs = uiState.durationMs,
                                            accentColor = paletteColors.accent,
                                            onSwipeNext = viewModel::skipNext,
                                            onSwipePrevious = viewModel::skipPrevious,
                                            onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                            onSeekByDelta = viewModel::seekByDelta,
                                            modifier = Modifier.size(artworkSize),
                                        )
                                        ActiveLyricTeaserLine(
                                            lineText = activeTeaserLine,
                                            accentColor = paletteColors.accent,
                                            onClick = { showFullScreenLyrics = true },
                                            modifier = Modifier.padding(top = 8.dp),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .verticalScroll(rightScrollState)
                                            .padding(vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp),
                                    ) {
                                        NowPlayingControlsSection(
                                            uiState = uiState,
                                            accentColor = paletteColors.accent,
                                            showLyrics = showFullScreenLyrics,
                                            onToggleLike = viewModel::onToggleLike,
                                            onScrubChange = viewModel::onScrubChange,
                                            onScrubCommit = viewModel::onScrubCommit,
                                            onToggleShuffle = viewModel::toggleShuffle,
                                            onSkipPrevious = viewModel::skipPrevious,
                                            onTogglePlayPause = viewModel::togglePlayPause,
                                            onSkipNext = viewModel::skipNext,
                                            onCycleRepeat = viewModel::cycleRepeatMode,
                                            onToggleLyricsClick = { showFullScreenLyrics = true },
                                            onDownloadClick = viewModel::onDownloadClick,
                                            onAddToPlaylistClick = { showAddToPlaylistSheet = true },
                                            onOpenQueueClick = { showQueueSheet = true },
                                            onOpenSleepTimerClick = { showSleepTimerSheet = true },
                                            onOpenAudioEffectsClick = { showAudioEffectsSheet = true },
                                            onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                            onArtistClick = openArtist,
                                        )
                                        NowPlayingLyricsPreviewCard(
                                            lyricsState = uiState.lyricsState,
                                            activeLyricIndex = uiState.activeLyricIndex,
                                            accentColor = paletteColors.accent,
                                            onOpenFullScreenLyrics = { showFullScreenLyrics = true },
                                            onRetryLyrics = viewModel::retryLyrics,
                                        )
                                        NowPlayingAboutArtistCard(
                                            track = track,
                                            accentColor = paletteColors.accent,
                                            onOpenArtistDetail = openArtist,
                                        )
                                        Spacer(modifier = Modifier.height(12.dp))
                                    }
                                }
                            }
                        }

                        else -> {
                            val scrollState = rememberScrollState()
                            val pullDownNestedScroll = remember(collapseThresholdPx, scrollState) {
                                object : NestedScrollConnection {
                                    override fun onPreScroll(
                                        available: Offset,
                                        source: NestedScrollSource,
                                    ): Offset {
                                        if (source != NestedScrollSource.UserInput) return Offset.Zero
                                        val current = collapseOffsetY.value
                                        if (current > 0f) {
                                            val candidate = (current + available.y).coerceAtLeast(0f)
                                            val consumedY = candidate - current
                                            val crossed = PlayerGesturePolicy.evaluatePullDownCollapse(
                                                offsetY = candidate,
                                                thresholdPx = collapseThresholdPx,
                                            )
                                            if (crossed && !collapseHapticFired) {
                                                collapseHapticFired = true
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (!crossed) {
                                                collapseHapticFired = false
                                            }
                                            coroutineScope.launch { collapseOffsetY.snapTo(candidate) }
                                            return Offset(0f, consumedY)
                                        }
                                        return Offset.Zero
                                    }

                                    override fun onPostScroll(
                                        consumed: Offset,
                                        available: Offset,
                                        source: NestedScrollSource,
                                    ): Offset {
                                        if (source != NestedScrollSource.UserInput) return Offset.Zero
                                        // Only start pull-down-to-collapse when already resting at top of scroll.
                                        if (scrollState.value == 0 && consumed.y == 0f && available.y > 0f) {
                                            val candidate = (collapseOffsetY.value + available.y).coerceAtLeast(0f)
                                            val crossed = PlayerGesturePolicy.evaluatePullDownCollapse(
                                                offsetY = candidate,
                                                thresholdPx = collapseThresholdPx,
                                            )
                                            if (crossed && !collapseHapticFired) {
                                                collapseHapticFired = true
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (!crossed) {
                                                collapseHapticFired = false
                                            }
                                            coroutineScope.launch { collapseOffsetY.snapTo(candidate) }
                                            return Offset(0f, available.y)
                                        }
                                        return Offset.Zero
                                    }

                                    override suspend fun onPreFling(available: Velocity): Velocity {
                                        if (collapseOffsetY.value > 0f) {
                                            collapseHapticFired = false
                                            val shouldCollapse = PlayerGesturePolicy.evaluatePullDownCollapse(
                                                offsetY = collapseOffsetY.value,
                                                thresholdPx = collapseThresholdPx,
                                            )
                                            if (shouldCollapse) {
                                                collapseOffsetY.animateTo(
                                                    collapseThresholdPx * 3f,
                                                    animationSpec = tween(150),
                                                )
                                                latestOnBack()
                                                collapseOffsetY.snapTo(0f)
                                            } else {
                                                collapseOffsetY.animateTo(
                                                    targetValue = 0f,
                                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                )
                                            }
                                            return available
                                        }
                                        return Velocity.Zero
                                    }
                                }
                            }

                            val artworkSize = if (isCompactHeight) {
                                188.dp
                            } else {
                                val availableWidth = (maxWidth - 48.dp).coerceAtLeast(180.dp)
                                minOf(
                                    availableWidth,
                                    (maxHeight - 432.dp).coerceAtLeast(212.dp),
                                    344.dp,
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .nestedScroll(pullDownNestedScroll)
                                    .verticalScroll(scrollState)
                                    .padding(horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                NowPlayingTopBar(
                                    subtitle = track.albumName.ifBlank { "Pemutar MOOD" },
                                    onBack = onBack,
                                    onShareTrack = openTrackShareStudio,
                                    modifier = pullDownModifier,
                                )

                                Spacer(modifier = Modifier.height(if (isCompactHeight) 8.dp else 14.dp))

                                NowPlayingArtworkPager(
                                    queue = uiState.queue,
                                    currentIndex = uiState.currentIndex,
                                    fallbackTrack = track,
                                    repeatMode = uiState.repeatMode,
                                    positionMs = uiState.displayPositionMs,
                                    durationMs = uiState.durationMs,
                                    accentColor = paletteColors.accent,
                                    onSwipeNext = viewModel::skipNext,
                                    onSwipePrevious = viewModel::skipPrevious,
                                    onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                    onSeekByDelta = viewModel::seekByDelta,
                                    modifier = Modifier.size(artworkSize),
                                )

                                ActiveLyricTeaserLine(
                                    lineText = activeTeaserLine,
                                    accentColor = paletteColors.accent,
                                    onClick = { showFullScreenLyrics = true },
                                    modifier = Modifier.padding(top = 12.dp),
                                )

                                Spacer(modifier = Modifier.height(if (isCompactHeight) 12.dp else 18.dp))

                                NowPlayingControlsSection(
                                    uiState = uiState,
                                    accentColor = paletteColors.accent,
                                    showLyrics = showFullScreenLyrics,
                                    onToggleLike = viewModel::onToggleLike,
                                    onScrubChange = viewModel::onScrubChange,
                                    onScrubCommit = viewModel::onScrubCommit,
                                    onToggleShuffle = viewModel::toggleShuffle,
                                    onSkipPrevious = viewModel::skipPrevious,
                                    onTogglePlayPause = viewModel::togglePlayPause,
                                    onSkipNext = viewModel::skipNext,
                                    onCycleRepeat = viewModel::cycleRepeatMode,
                                    onToggleLyricsClick = { showFullScreenLyrics = true },
                                    onDownloadClick = viewModel::onDownloadClick,
                                    onAddToPlaylistClick = { showAddToPlaylistSheet = true },
                                    onOpenQueueClick = { showQueueSheet = true },
                                    onOpenSleepTimerClick = { showSleepTimerSheet = true },
                                    onOpenAudioEffectsClick = { showAudioEffectsSheet = true },
                                    onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                    onArtistClick = openArtist,
                                )

                                Spacer(modifier = Modifier.height(20.dp))

                                NowPlayingLyricsPreviewCard(
                                    lyricsState = uiState.lyricsState,
                                    activeLyricIndex = uiState.activeLyricIndex,
                                    accentColor = paletteColors.accent,
                                    onOpenFullScreenLyrics = { showFullScreenLyrics = true },
                                    onRetryLyrics = viewModel::retryLyrics,
                                )

                                Spacer(modifier = Modifier.height(16.dp))

                                NowPlayingAboutArtistCard(
                                    track = track,
                                    accentColor = paletteColors.accent,
                                    onOpenArtistDetail = openArtist,
                                )

                                Spacer(modifier = Modifier.height(28.dp))
                            }
                        }
                    }
                }
            }
        }

        // Full-Screen Immersive Lyrics Overlay (edge-to-edge palette-tinted backdrop)
        AnimatedVisibility(
            visible = showFullScreenLyrics && track != null,
            enter = slideInVertically(
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                initialOffsetY = { it },
            ) + fadeIn(animationSpec = tween(durationMillis = 200)),
            exit = slideOutVertically(
                animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                targetOffsetY = { it },
            ) + fadeOut(animationSpec = tween(durationMillis = 160)),
        ) {
            if (track != null) {
                FullScreenLyricsOverlay(
                    trackTitle = track.title,
                    artistName = track.artistName,
                    lyricsState = uiState.lyricsState,
                    activeLyricIndex = uiState.activeLyricIndex,
                    positionMs = uiState.displayPositionMs,
                    durationMs = uiState.durationMs,
                    isPlaying = uiState.isPlaying,
                    isBuffering = uiState.isBuffering,
                    accentColor = paletteColors.accent,
                    lyricTimingOffsetMs = uiState.audioSettings.lyricTimingOffsetMs,
                    contentPadding = contentPadding,
                    onScrubChange = viewModel::onScrubChange,
                    onScrubCommit = viewModel::onScrubCommit,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onSeekToLine = viewModel::onScrubCommit,
                    onRetryLyrics = viewModel::retryLyrics,
                    onShareLyricLines = openLyricShareStudio,
                    onAdjustLyricOffset = viewModel::adjustLyricTimingOffset,
                    onResetLyricOffset = viewModel::resetLyricTimingOffset,
                    onDismiss = { showFullScreenLyrics = false },
                )
            }
        }
    }

    if (showQueueSheet) {
        QueueBottomSheet(
            queue = uiState.queue,
            currentIndex = uiState.currentIndex,
            isPlaying = uiState.isPlaying,
            accentColor = paletteColors.accent,
            recommendationSummary = uiState.recommendationSummary,
            smartInjectedTrackIds = uiState.smartInjectedTrackIds,
            onRefreshUpNext = viewModel::refreshUpNext,
            onSelectIndex = { index -> viewModel.onJumpToQueueIndex(index) },
            onMoveItem = { from, to -> viewModel.onMoveQueueItem(from, to) },
            onRemoveIndex = { index -> viewModel.onRemoveQueueItem(index) },
            onClearQueue = viewModel::onClearQueue,
            onDismiss = { showQueueSheet = false },
        )
    }

    if (showAddToPlaylistSheet && track != null) {
        AddToPlaylistSheet(
            track = track,
            playlists = uiState.userPlaylists,
            onSelectPlaylist = { playlist -> viewModel.onAddToPlaylist(playlist.id) },
            onDismiss = { showAddToPlaylistSheet = false },
        )
    }

    if (showSleepTimerSheet) {
        SleepTimerBottomSheet(
            sleepTimerState = uiState.sleepTimer,
            accentColor = paletteColors.accent,
            onSelectMinutes = { minutes ->
                viewModel.setSleepTimerMinutes(minutes)
                showSleepTimerSheet = false
            },
            onSelectEndOfTrack = {
                viewModel.setSleepTimerEndOfTrack()
                showSleepTimerSheet = false
            },
            onCancelTimer = {
                viewModel.cancelSleepTimer()
                showSleepTimerSheet = false
            },
            onDismiss = { showSleepTimerSheet = false },
        )
    }

    if (showAudioEffectsSheet) {
        AudioEffectsBottomSheet(
            equalizer = uiState.audioSettings.equalizer,
            playbackSpeed = uiState.audioSettings.playbackSpeed,
            playbackPitch = uiState.audioSettings.playbackPitch,
            accentColor = paletteColors.accent,
            onToggleEqualizer = viewModel::setEqualizerEnabled,
            onSelectPreset = viewModel::selectEqualizerPreset,
            onBandGainChange = viewModel::setEqualizerBandGain,
            onBassBoostChange = viewModel::setBassBoostDb,
            onResetEqualizer = viewModel::resetEqualizer,
            onSpeedChange = viewModel::setPlaybackSpeed,
            onPitchChange = viewModel::setPlaybackPitch,
            onResetSpeedAndPitch = viewModel::resetSpeedAndPitch,
            onDismiss = { showAudioEffectsSheet = false },
        )
    }

    if (showShareSheet && track != null) {
        val availableLyrics = (uiState.lyricsState as? LyricsState.Available)?.lyrics
        val selectableLyrics = remember(availableLyrics) {
            availableLyrics?.toSelectableLines().orEmpty()
        }
        val activeSelectableIndex = remember(availableLyrics, selectableLyrics, uiState.activeLyricIndex) {
            if (availableLyrics == null) {
                0
            } else {
                resolveActiveSelectableLyricIndex(
                    lyrics = availableLyrics,
                    selectableLines = selectableLyrics,
                    activeLyricIndex = uiState.activeLyricIndex,
                ).coerceAtLeast(0)
            }
        }
        ShareStudioSheet(
            content = ShareStudioContent.TrackOrLyric(
                track = track,
                initialTab = shareStudioInitialTab,
                selectableLyrics = selectableLyrics,
                initialSelectedLines = selectedLyricLines,
                activeSelectableIndex = activeSelectableIndex,
                positionMs = uiState.displayPositionMs,
                durationMs = uiState.durationMs,
                onShareTextLink = { shareTrackLink(context, track) },
            ),
            accentColor = paletteColors.accent,
            onShowMessage = viewModel::reportMessage,
            onDismiss = {
                showShareSheet = false
                selectedLyricLines = emptyList()
            },
        )
    }
}

@Composable
private fun ActiveLyricTeaserLine(
    lineText: String?,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = !lineText.isNullOrBlank(),
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(160)),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(50)
        Surface(
            modifier = Modifier
                .clip(shape)
                .clickable(onClick = onClick),
            shape = shape,
            color = Color.White.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.24f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lyrics,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(14.dp),
                )
                AnimatedContent(
                    targetState = lineText.orEmpty(),
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "ActiveLyricTeaserText",
                ) { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingAboutArtistCard(
    track: Track,
    accentColor: Color,
    onOpenArtistDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(24.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val cleanArtistName = remember(track.artistName) {
        val (_, cleaned) = LrcParser.cleanTrackQuery("", track.artistName)
        cleaned.ifBlank { track.artistName.trim() }
    }
    val badgeLabel = when (track.channelTrustTier) {
        ChannelTrustTier.OFFICIAL_ART_TRACK,
        ChannelTrustTier.OFFICIAL_CHANNEL -> "Artis Resmi"
        else -> "Artis"
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onOpenArtistDetail,
            ),
        shape = cardShape,
        color = MoodColors.ElevatedSurface.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.09f)),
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
                    text = "Tentang artis",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MoodColors.TextPrimary,
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = accentColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.32f)),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    modifier = Modifier.size(54.dp),
                    shape = CircleShape,
                    color = accentColor.copy(alpha = 0.18f),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = cleanArtistName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MoodColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.albumName.takeIf { it.isNotBlank() }?.let { "Dari album $it" }
                            ?: "Jelajahi lagu populer & diskografi",
                        style = MaterialTheme.typography.bodySmall,
                        color = MoodColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenArtistDetail,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MoodColors.TextPrimary),
            ) {
                Text(
                    text = "Lihat profil artis",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun shareTrackLink(context: Context, track: Track) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "${track.title} — ${track.artistName}")
        putExtra(Intent.EXTRA_TEXT, TrackShareHelper.formatShareText(track))
    }
    val chooser = Intent.createChooser(shareIntent, "Bagikan lagu via")
    runCatching { context.startActivity(chooser) }
}

/** Formats milliseconds cleanly as `m:ss` with [Locale.US]. */
internal fun formatPlaybackMillis(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
