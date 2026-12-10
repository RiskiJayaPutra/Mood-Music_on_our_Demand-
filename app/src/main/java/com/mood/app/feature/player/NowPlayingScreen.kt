package com.mood.app.feature.player

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.toSelectableLines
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
 * Full-screen Now Playing route with dynamic artwork-derived palette, queue-synced [NowPlayingArtworkPager],
 * pull-down-to-collapse gesture, adaptive non-conflicting lyrics layout, and unified modal sheets.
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

    var showLyrics by rememberSaveable { mutableStateOf(false) }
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

    Box(
        modifier = modifier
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
            .then(if (!showLyrics) pullDownModifier else Modifier)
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
                        val artworkSize = minOf(maxHeight - 88.dp, maxWidth - 340.dp).coerceIn(130.dp, 290.dp)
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
                            // Non-scrolling Row keeps lyrics LazyColumn free from nested vertical scroll conflicts.
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(24.dp),
                            ) {
                                NowPlayingMediaSlot(
                                    showLyrics = showLyrics,
                                    uiState = uiState,
                                    fallbackTrack = track,
                                    accentColor = paletteColors.accent,
                                    onSeekToLine = viewModel::onScrubCommit,
                                    onRetryLyrics = viewModel::retryLyrics,
                                    onSwipeNext = viewModel::skipNext,
                                    onSwipePrevious = viewModel::skipPrevious,
                                    onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                    onSeekByDelta = viewModel::seekByDelta,
                                    onShareLyricLines = openLyricShareStudio,
                                    onAdjustLyricOffset = viewModel::adjustLyricTimingOffset,
                                    onResetLyricOffset = viewModel::resetLyricTimingOffset,
                                    modifier = if (showLyrics) {
                                        Modifier
                                            .width(maxOf(artworkSize, 260.dp))
                                            .fillMaxHeight()
                                    } else {
                                        Modifier.size(artworkSize)
                                    },
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 8.dp),
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    NowPlayingControlsSection(
                                        uiState = uiState,
                                        accentColor = paletteColors.accent,
                                        showLyrics = showLyrics,
                                        onToggleLike = viewModel::onToggleLike,
                                        onScrubChange = viewModel::onScrubChange,
                                        onScrubCommit = viewModel::onScrubCommit,
                                        onToggleShuffle = viewModel::toggleShuffle,
                                        onSkipPrevious = viewModel::skipPrevious,
                                        onTogglePlayPause = viewModel::togglePlayPause,
                                        onSkipNext = viewModel::skipNext,
                                        onCycleRepeat = viewModel::cycleRepeatMode,
                                        onToggleLyricsClick = { showLyrics = !showLyrics },
                                        onDownloadClick = viewModel::onDownloadClick,
                                        onAddToPlaylistClick = { showAddToPlaylistSheet = true },
                                        onOpenQueueClick = { showQueueSheet = true },
                                        onOpenSleepTimerClick = { showSleepTimerSheet = true },
                                        onOpenAudioEffectsClick = { showAudioEffectsSheet = true },
                                        onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                        onArtistClick = openArtist,
                                    )
                                }
                            }
                        }
                    }

                    isCompactHeight && showLyrics -> {
                        // Bounded flex Column prevents nested verticalScroll + LazyColumn gesture fights.
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            NowPlayingTopBar(
                                subtitle = track.albumName.ifBlank { "Pemutar MOOD" },
                                onBack = onBack,
                                onShareTrack = openTrackShareStudio,
                                modifier = pullDownModifier,
                            )
                            NowPlayingMediaSlot(
                                showLyrics = true,
                                uiState = uiState,
                                fallbackTrack = track,
                                accentColor = paletteColors.accent,
                                onSeekToLine = viewModel::onScrubCommit,
                                onRetryLyrics = viewModel::retryLyrics,
                                onSwipeNext = viewModel::skipNext,
                                onSwipePrevious = viewModel::skipPrevious,
                                onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                onSeekByDelta = viewModel::seekByDelta,
                                onShareLyricLines = openLyricShareStudio,
                                onAdjustLyricOffset = viewModel::adjustLyricTimingOffset,
                                onResetLyricOffset = viewModel::resetLyricTimingOffset,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .widthIn(max = 440.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            NowPlayingControlsSection(
                                uiState = uiState,
                                accentColor = paletteColors.accent,
                                showLyrics = true,
                                onToggleLike = viewModel::onToggleLike,
                                onScrubChange = viewModel::onScrubChange,
                                onScrubCommit = viewModel::onScrubCommit,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onSkipPrevious = viewModel::skipPrevious,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onSkipNext = viewModel::skipNext,
                                onCycleRepeat = viewModel::cycleRepeatMode,
                                onToggleLyricsClick = { showLyrics = false },
                                onDownloadClick = viewModel::onDownloadClick,
                                onAddToPlaylistClick = { showAddToPlaylistSheet = true },
                                onOpenQueueClick = { showQueueSheet = true },
                                onOpenSleepTimerClick = { showSleepTimerSheet = true },
                                onOpenAudioEffectsClick = { showAudioEffectsSheet = true },
                                onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                onArtistClick = openArtist,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }

                    isCompactHeight -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            NowPlayingTopBar(
                                subtitle = track.albumName.ifBlank { "Pemutar MOOD" },
                                onBack = onBack,
                                onShareTrack = openTrackShareStudio,
                                modifier = pullDownModifier,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            NowPlayingMediaSlot(
                                showLyrics = false,
                                uiState = uiState,
                                fallbackTrack = track,
                                accentColor = paletteColors.accent,
                                onSeekToLine = viewModel::onScrubCommit,
                                onRetryLyrics = viewModel::retryLyrics,
                                onSwipeNext = viewModel::skipNext,
                                onSwipePrevious = viewModel::skipPrevious,
                                onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                onSeekByDelta = viewModel::seekByDelta,
                                onShareLyricLines = openLyricShareStudio,
                                onAdjustLyricOffset = viewModel::adjustLyricTimingOffset,
                                onResetLyricOffset = viewModel::resetLyricTimingOffset,
                                modifier = Modifier.size(180.dp),
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            NowPlayingControlsSection(
                                uiState = uiState,
                                accentColor = paletteColors.accent,
                                showLyrics = false,
                                onToggleLike = viewModel::onToggleLike,
                                onScrubChange = viewModel::onScrubChange,
                                onScrubCommit = viewModel::onScrubCommit,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onSkipPrevious = viewModel::skipPrevious,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onSkipNext = viewModel::skipNext,
                                onCycleRepeat = viewModel::cycleRepeatMode,
                                onToggleLyricsClick = { showLyrics = true },
                                onDownloadClick = viewModel::onDownloadClick,
                                onAddToPlaylistClick = { showAddToPlaylistSheet = true },
                                onOpenQueueClick = { showQueueSheet = true },
                                onOpenSleepTimerClick = { showSleepTimerSheet = true },
                                onOpenAudioEffectsClick = { showAudioEffectsSheet = true },
                                onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                onArtistClick = openArtist,
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }

                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            NowPlayingTopBar(
                                subtitle = track.albumName.ifBlank { "Pemutar MOOD" },
                                onBack = onBack,
                                onShareTrack = openTrackShareStudio,
                                modifier = pullDownModifier,
                            )
                            Spacer(modifier = Modifier.weight(0.45f))
                            Box(
                                modifier = Modifier
                                    .weight(1f, fill = showLyrics)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                NowPlayingMediaSlot(
                                    showLyrics = showLyrics,
                                    uiState = uiState,
                                    fallbackTrack = track,
                                    accentColor = paletteColors.accent,
                                    onSeekToLine = viewModel::onScrubCommit,
                                    onRetryLyrics = viewModel::retryLyrics,
                                    onSwipeNext = viewModel::skipNext,
                                    onSwipePrevious = viewModel::skipPrevious,
                                    onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                    onSeekByDelta = viewModel::seekByDelta,
                                    onShareLyricLines = openLyricShareStudio,
                                    onAdjustLyricOffset = viewModel::adjustLyricTimingOffset,
                                    onResetLyricOffset = viewModel::resetLyricTimingOffset,
                                    modifier = if (showLyrics) {
                                        Modifier
                                            .widthIn(max = 440.dp)
                                            .fillMaxWidth()
                                            .fillMaxHeight()
                                    } else {
                                        Modifier
                                            .widthIn(max = 360.dp)
                                            .aspectRatio(1f, matchHeightConstraintsFirst = true)
                                    },
                                )
                            }
                            Spacer(modifier = Modifier.weight(0.45f))
                            NowPlayingControlsSection(
                                uiState = uiState,
                                accentColor = paletteColors.accent,
                                showLyrics = showLyrics,
                                onToggleLike = viewModel::onToggleLike,
                                onScrubChange = viewModel::onScrubChange,
                                onScrubCommit = viewModel::onScrubCommit,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onSkipPrevious = viewModel::skipPrevious,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onSkipNext = viewModel::skipNext,
                                onCycleRepeat = viewModel::cycleRepeatMode,
                                onToggleLyricsClick = { showLyrics = !showLyrics },
                                onDownloadClick = viewModel::onDownloadClick,
                                onAddToPlaylistClick = { showAddToPlaylistSheet = true },
                                onOpenQueueClick = { showQueueSheet = true },
                                onOpenSleepTimerClick = { showSleepTimerSheet = true },
                                onOpenAudioEffectsClick = { showAudioEffectsSheet = true },
                                onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                onArtistClick = openArtist,
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }
                }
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
        val activeTs = availableLyrics?.syncedLines?.getOrNull(uiState.activeLyricIndex)?.timestampMs
        val activeSelectableIndex = remember(selectableLyrics, activeTs) {
            if (activeTs == null) {
                0
            } else {
                selectableLyrics.indexOfFirst { it.timestampMs == activeTs }.coerceAtLeast(0)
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
private fun NowPlayingMediaSlot(
    showLyrics: Boolean,
    uiState: PlayerUiState,
    fallbackTrack: Track,
    accentColor: Color,
    onSeekToLine: (Long) -> Unit,
    onRetryLyrics: () -> Unit,
    onSwipeNext: () -> Unit,
    onSwipePrevious: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onSeekByDelta: (Long) -> Unit,
    onShareLyricLines: (List<String>) -> Unit,
    onAdjustLyricOffset: (Int) -> Unit,
    onResetLyricOffset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = showLyrics,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        modifier = modifier,
        label = "NowPlayingMediaSlot",
    ) { displayingLyrics ->
        if (displayingLyrics) {
            NowPlayingLyricsPanel(
                lyricsState = uiState.lyricsState,
                activeLyricIndex = uiState.activeLyricIndex,
                accentColor = accentColor,
                onSeekToLine = onSeekToLine,
                onRetryLyrics = onRetryLyrics,
                onShareLyricLines = onShareLyricLines,
                lyricTimingOffsetMs = uiState.audioSettings.lyricTimingOffsetMs,
                onAdjustLyricOffset = onAdjustLyricOffset,
                onResetLyricOffset = onResetLyricOffset,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            NowPlayingArtworkPager(
                queue = uiState.queue,
                currentIndex = uiState.currentIndex,
                fallbackTrack = fallbackTrack,
                repeatMode = uiState.repeatMode,
                positionMs = uiState.displayPositionMs,
                durationMs = uiState.durationMs,
                accentColor = accentColor,
                onSwipeNext = onSwipeNext,
                onSwipePrevious = onSwipePrevious,
                onJumpToQueueIndex = onJumpToQueueIndex,
                onSeekByDelta = onSeekByDelta,
                modifier = Modifier.fillMaxSize(),
            )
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
