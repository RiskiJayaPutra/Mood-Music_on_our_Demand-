package com.mood.app.feature.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.AudioEffectsBottomSheet
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.share.ShareStudioContent
import com.mood.app.ui.components.share.ShareStudioSheet
import com.mood.app.ui.components.share.ShareStudioTab
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.navigation.LocalShowUndoSnackbar
import com.mood.app.ui.theme.ForceDarkContent
import com.mood.app.ui.theme.LocalIsTabletopPosture
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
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
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    ForceDarkContent {
        NowPlayingScreenContent(
            viewModel = viewModel,
            onBack = onBack,
            onOpenArtistSearch = onOpenArtistSearch,
            onOpenArtistDetail = onOpenArtistDetail,
            onOpenAlbumDetail = onOpenAlbumDetail,
            modifier = modifier,
            contentPadding = contentPadding,
        )
    }
}

@Composable
private fun NowPlayingScreenContent(
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onOpenArtistSearch: () -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)?,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)?,
    modifier: Modifier,
    contentPadding: PaddingValues,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val track = uiState.currentTrack
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val showUndoSnackbar = LocalShowUndoSnackbar.current

    val paletteColors = rememberAnimatedArtworkPalette(
        artworkUrl = track?.artworkUrl,
        fallbackAccent = MaterialTheme.colorScheme.primary,
        title = track?.title.orEmpty(),
    )

    var showFullScreenLyrics by rememberSaveable { mutableStateOf(false) }
    var showToolsSheet by rememberSaveable { mutableStateOf(false) }
    var showConfirmRemoveDownload by remember { mutableStateOf(false) }
    var showQueueSheet by rememberSaveable { mutableStateOf(false) }
    var showJamSheet by rememberSaveable { mutableStateOf(false) }
    var showAddToPlaylistSheet by rememberSaveable { mutableStateOf(false) }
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

    val pageBackground = MaterialTheme.colorScheme.background
    val backgroundBrush = remember(paletteColors.backgroundTint, pageBackground) {
        smoothVerticalGradientBrush(
            from = paletteColors.backgroundTint,
            to = pageBackground,
        )
    }

    val speedNonDefault = abs(uiState.audioSettings.playbackSpeed - 1.0f) >= 0.02f
    val pitchNonDefault = abs(uiState.audioSettings.playbackPitch - 1.0f) >= 0.02f
    val audioEffectsActive = uiState.audioSettings.equalizer.isEffectivelyActive ||
        speedNonDefault ||
        pitchNonDefault
    val effectsBadge = when {
        speedNonDefault -> stringResource(
            R.string.np_effects_badge_speed,
            String.format(Locale.US, "%.2g", uiState.audioSettings.playbackSpeed),
        )
        uiState.audioSettings.equalizer.isEffectivelyActive -> stringResource(R.string.np_effects_badge_eq)
        pitchNonDefault -> stringResource(R.string.np_effects_badge_pitch)
        else -> null
    }
    val sleepTimerActive = uiState.sleepTimer !is SleepTimerState.Off
    val sleepBadge = when (val timer = uiState.sleepTimer) {
        is SleepTimerState.Countdown -> {
            val mins = ceil(timer.remainingMs / 60_000.0).toInt().coerceAtLeast(1)
            stringResource(R.string.np_sleep_timer_badge_minutes, mins)
        }
        is SleepTimerState.EndOfTrack -> stringResource(R.string.np_sleep_timer_badge_end)
        SleepTimerState.Off -> null
    }
    val isDownloadInProgress = uiState.downloadState is DownloadState.Queued ||
        uiState.downloadState is DownloadState.Downloading
    val hasActiveToolBadge = sleepTimerActive || audioEffectsActive || isDownloadInProgress || uiState.jamRoomState != null

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = collapseOffsetY.value
                    val progress = (collapseOffsetY.value / (collapseThresholdPx * 3f)).coerceIn(0f, 1f)
                    alpha = (1f - progress * 0.45f).coerceIn(0.55f, 1f)
                }
                .background(backgroundBrush)
                .drawWithCache {
                    val glowBrush = smoothRadialGlowBrush(
                        glowColor = paletteColors.glowTint,
                        center = Offset(size.width * 0.5f, size.height * 0.24f),
                        radius = maxOf(size.width, size.height) * 0.72f,
                        maxAlpha = 0.44f,
                    )
                    onDrawBehind {
                        drawRect(brush = glowBrush)
                    }
                }
                .padding(contentPadding),
        ) {
            if (track == null) {
                Column(modifier = Modifier.fillMaxSize()) {
                    NowPlayingHeaderBar(
                        subtitle = "",
                        accentColor = paletteColors.accent,
                        hasActiveToolBadge = false,
                        onBack = onBack,
                        onShareTrack = null,
                        onOpenTools = null,
                        modifier = pullDownModifier,
                    )
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        MoodEmptyState(
                            title = stringResource(R.string.np_empty_title),
                            subtitle = stringResource(R.string.np_empty_subtitle),
                            actionLabel = stringResource(R.string.np_empty_action),
                            onAction = onBack,
                        )
                    }
                }
            } else {
                val topBarSubtitle = remember(track.id, track.albumName, track.title) {
                    cleanAlbumSubtitle(track)
                }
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

                val openAlbum: (() -> Unit)? = if (onOpenAlbumDetail != null && track.albumId.isNotBlank()) {
                    {
                        onOpenAlbumDetail(
                            track.albumId,
                            track.albumName.ifBlank { topBarSubtitle.ifBlank { track.title } },
                            track.artistName,
                        )
                    }
                } else {
                    null
                }

                val isTabletopPosture = LocalIsTabletopPosture.current

                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val viewportHeight = maxHeight
                    val isLandscape = !isTabletopPosture && maxWidth > maxHeight && (maxWidth >= 560.dp || maxHeight < 520.dp)
                    val isCompactHeight = viewportHeight < 560.dp

                    when {
                        isTabletopPosture -> {
                            NowPlayingTabletopLayout(
                                maxWidth = maxWidth,
                                maxHeight = maxHeight,
                                track = track,
                                uiState = uiState,
                                positionMsFlow = viewModel.displayPositionMs,
                                topBarSubtitle = topBarSubtitle,
                                accentColor = paletteColors.accent,
                                hasActiveToolBadge = hasActiveToolBadge,
                                pullDownModifier = pullDownModifier,
                                onBack = onBack,
                                onOpenAlbum = openAlbum,
                                onShareTrack = openTrackShareStudio,
                                onOpenTools = { showToolsSheet = true },
                                onToggleLike = viewModel::onToggleLike,
                                onScrubChange = viewModel::onScrubChange,
                                onScrubCommit = viewModel::onScrubCommit,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onSkipPrevious = viewModel::skipPrevious,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onSkipNext = viewModel::skipNext,
                                onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                onSeekByDelta = viewModel::seekByDelta,
                                onCycleRepeat = viewModel::cycleRepeatMode,
                                onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                onArtistClick = openArtist,
                                onOpenLyricsClick = { showFullScreenLyrics = true },
                                onOpenQueueClick = { showQueueSheet = true },
                            )
                        }
                        isLandscape -> {
                            NowPlayingLandscapeLayout(
                                maxWidth = maxWidth,
                                maxHeight = maxHeight,
                                viewportHeight = viewportHeight,
                                track = track,
                                uiState = uiState,
                                positionMsFlow = viewModel.displayPositionMs,
                                topBarSubtitle = topBarSubtitle,
                                accentColor = paletteColors.accent,
                                hasActiveToolBadge = hasActiveToolBadge,
                                pullDownModifier = pullDownModifier,
                                onBack = onBack,
                                onOpenAlbum = openAlbum,
                                onShareTrack = openTrackShareStudio,
                                onOpenTools = { showToolsSheet = true },
                                onToggleLike = viewModel::onToggleLike,
                                onScrubChange = viewModel::onScrubChange,
                                onScrubCommit = viewModel::onScrubCommit,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onSkipPrevious = viewModel::skipPrevious,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onSkipNext = viewModel::skipNext,
                                onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                onSeekByDelta = viewModel::seekByDelta,
                                onCycleRepeat = viewModel::cycleRepeatMode,
                                onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                onArtistClick = openArtist,
                                onOpenLyricsClick = { showFullScreenLyrics = true },
                                onOpenQueueClick = { showQueueSheet = true },
                                onRetryLyrics = viewModel::retryLyrics,
                            )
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
                                    (maxHeight - 396.dp).coerceAtLeast(220.dp),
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
                                // First viewport page: fills at least full screen height so Lyrics Preview stays
                                // cleanly hidden below the fold while allowing expansion at large font scales.
                                val heroPageModifier = if (isCompactHeight) {
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = viewportHeight)
                                        .padding(bottom = 16.dp)
                                } else {
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = viewportHeight)
                                        .padding(bottom = 20.dp)
                                }
                                Column(
                                    modifier = heroPageModifier,
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    NowPlayingHeaderBar(
                                        subtitle = topBarSubtitle,
                                        accentColor = paletteColors.accent,
                                        hasActiveToolBadge = hasActiveToolBadge,
                                        onBack = onBack,
                                        onSubtitleClick = openAlbum,
                                        onShareTrack = openTrackShareStudio,
                                        onOpenTools = { showToolsSheet = true },
                                        modifier = pullDownModifier,
                                    )

                                    if (isCompactHeight) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                    } else {
                                        Spacer(modifier = Modifier.weight(0.9f))
                                    }

                                    NowPlayingArtworkPager(
                                        queue = uiState.queue,
                                        currentIndex = uiState.currentIndex,
                                        fallbackTrack = track,
                                        repeatMode = uiState.repeatMode,
                                        positionMsProvider = { viewModel.displayPositionMs.value },
                                        durationMs = uiState.durationMs,
                                        accentColor = paletteColors.accent,
                                        onSwipeNext = viewModel::skipNext,
                                        onSwipePrevious = viewModel::skipPrevious,
                                        onJumpToQueueIndex = viewModel::onJumpToQueueIndex,
                                        onSeekByDelta = viewModel::seekByDelta,
                                        modifier = Modifier.size(artworkSize),
                                    )

                                    if (isCompactHeight) {
                                        Spacer(modifier = Modifier.height(16.dp))
                                    } else {
                                        Spacer(modifier = Modifier.weight(1.1f))
                                    }

                                    NowPlayingControlsSection(
                                        uiState = uiState,
                                        positionMsFlow = viewModel.displayPositionMs,
                                        accentColor = paletteColors.accent,
                                        onToggleLike = viewModel::onToggleLike,
                                        onScrubChange = viewModel::onScrubChange,
                                        onScrubCommit = viewModel::onScrubCommit,
                                        onToggleShuffle = viewModel::toggleShuffle,
                                        onSkipPrevious = viewModel::skipPrevious,
                                        onTogglePlayPause = viewModel::togglePlayPause,
                                        onSkipNext = viewModel::skipNext,
                                        onCycleRepeat = viewModel::cycleRepeatMode,
                                        onStartRadioClick = viewModel::startRadioFromCurrentTrack,
                                        onArtistClick = openArtist,
                                        onOpenLyricsClick = { showFullScreenLyrics = true },
                                        onOpenQueueClick = { showQueueSheet = true },
                                        showBottomCueBar = !isCompactHeight,
                                    )
                                }

                                Spacer(modifier = Modifier.height(12.dp))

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
                                    artistAvatarUrl = uiState.artistAvatarUrl,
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
        val reducedMotion = LocalReducedMotion.current
        AnimatedVisibility(
            visible = showFullScreenLyrics && track != null,
            enter = if (reducedMotion) {
                fadeIn(animationSpec = tween(durationMillis = 120))
            } else {
                slideInVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    initialOffsetY = { it },
                ) + fadeIn(animationSpec = tween(durationMillis = 200))
            },
            exit = if (reducedMotion) {
                fadeOut(animationSpec = tween(durationMillis = 100))
            } else {
                slideOutVertically(
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                    targetOffsetY = { it },
                ) + fadeOut(animationSpec = tween(durationMillis = 160))
            },
        ) {
            if (track != null) {
                FullScreenLyricsOverlay(
                    trackTitle = track.title,
                    artistName = track.artistName,
                    lyricsState = uiState.lyricsState,
                    activeLyricIndex = uiState.activeLyricIndex,
                    positionMsFlow = viewModel.displayPositionMs,
                    durationMs = uiState.durationMs,
                    isPlaying = uiState.isPlaying,
                    isBuffering = uiState.isBuffering,
                    accentColor = paletteColors.accent,
                    lyricTimingOffsetMs = uiState.audioSettings.lyricTimingOffsetMs,
                    contentPadding = contentPadding,
                    lyricDisplayMode = uiState.lyricDisplayMode,
                    lyricTranslation = uiState.lyricTranslation,
                    isTranslatingLyrics = uiState.isTranslatingLyrics,
                    lyricTranslationError = uiState.lyricTranslationError,
                    onSelectLyricDisplayMode = viewModel::setLyricDisplayMode,
                    onRetryLyricTranslation = viewModel::retryLyricTranslation,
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

    if (showToolsSheet && track != null) {
        NowPlayingToolsSheet(
            track = track,
            downloadState = uiState.downloadState,
            queueCount = uiState.queue.size,
            audioEffectsActive = audioEffectsActive,
            audioEffectsBadge = effectsBadge,
            sleepTimerActive = sleepTimerActive,
            sleepTimerBadge = sleepBadge,
            accentColor = paletteColors.accent,
            onOpenFullScreenLyrics = { showFullScreenLyrics = true },
            onOpenAudioEffects = { showAudioEffectsSheet = true },
            onOpenSleepTimer = { showSleepTimerSheet = true },
            onDownloadClick = {
                val isRemovable = uiState.downloadState is DownloadState.Completed ||
                    uiState.downloadState is DownloadState.Queued ||
                    uiState.downloadState is DownloadState.Downloading
                if (isRemovable) {
                    showConfirmRemoveDownload = true
                } else {
                    viewModel.onDownloadClick()
                }
            },
            onOpenAddToPlaylist = { showAddToPlaylistSheet = true },
            onOpenQueue = { showQueueSheet = true },
            onDismiss = { showToolsSheet = false },
        )
    }

    if (showConfirmRemoveDownload && track != null) {
        val isCompleted = uiState.downloadState is DownloadState.Completed
        MoodConfirmDialog(
            title = if (isCompleted) {
                stringResource(R.string.np_remove_download_title)
            } else {
                stringResource(R.string.np_cancel_download_title)
            },
            message = if (isCompleted) {
                stringResource(R.string.np_remove_download_message, track.title)
            } else {
                stringResource(R.string.np_cancel_download_message, track.title)
            },
            confirmLabel = if (isCompleted) {
                stringResource(R.string.action_delete)
            } else {
                stringResource(R.string.np_cancel_download_confirm)
            },
            isDestructive = true,
            onConfirm = {
                showConfirmRemoveDownload = false
                viewModel.onDownloadClick()
            },
            onDismiss = { showConfirmRemoveDownload = false },
        )
    }

    if (showQueueSheet) {
        QueueBottomSheet(
            queue = uiState.queue,
            currentIndex = uiState.currentIndex,
            isPlaying = uiState.isPlaying,
            accentColor = paletteColors.accent,
            recommendationSummary = uiState.recommendationSummary,
            smartInjectedTrackIds = uiState.smartInjectedTrackIds,
            userQueuedTrackIds = uiState.userQueuedTrackIds,
            autoAppendedTrackIds = uiState.autoAppendedTrackIds,
            onRefreshUpNext = viewModel::refreshUpNext,
            selectedUpNextTuning = uiState.upNextTuning,
            onSelectUpNextTuning = viewModel::onSelectUpNextTuning,
            activeJamRoomCode = uiState.jamRoomState?.roomCode,
            onOpenJamSheet = { showJamSheet = true },
            onSelectIndex = { index -> viewModel.onJumpToQueueIndex(index) },
            onMoveItem = { from, to -> viewModel.onMoveQueueItem(from, to) },
            onRemoveIndex = { index ->
                val removed = uiState.queue.getOrNull(index)
                viewModel.onRemoveQueueItem(index)
                if (removed != null) {
                    showUndoSnackbar?.invoke(
                        context.getString(R.string.queue_removed_snackbar, removed.title),
                    ) {
                        viewModel.onRestoreRemovedQueueItem(removed, index)
                    }
                }
            },
            onClearQueue = viewModel::onClearQueue,
            onDismiss = { showQueueSheet = false },
        )
    }

    if (showJamSheet) {
        MoodJamBottomSheet(
            jamRoomState = uiState.jamRoomState,
            isJamBusy = uiState.isJamBusy,
            isJamCloudAvailable = uiState.isJamCloudAvailable,
            jamErrorMessage = uiState.jamErrorMessage,
            currentTrackTitle = track?.title,
            accentColor = paletteColors.accent,
            onCreateRoom = viewModel::createJamRoom,
            onJoinRoom = viewModel::joinJamRoom,
            onLeaveRoom = viewModel::leaveJamRoom,
            onCopyRoomCode = { code ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(
                    ClipData.newPlainText(context.getString(R.string.jam_clipboard_label), code),
                )
                viewModel.reportMessage(context.getString(R.string.jam_code_copied_message, code))
            },
            onDismiss = {
                viewModel.clearJamError()
                showJamSheet = false
            },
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
            activeBluetoothDevice = uiState.activeBluetoothDevice,
            bluetoothEqAutoSwitchEnabled = uiState.audioSettings.bluetoothEqAutoSwitchEnabled,
            bluetoothEqPresets = uiState.audioSettings.bluetoothEqPresets,
            onToggleBluetoothAutoSwitch = viewModel::onToggleBluetoothAutoSwitch,
            onSelectBluetoothDevicePreset = viewModel::onSelectBluetoothDevicePreset,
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
        val sharePositionSnapshotMs = remember(showShareSheet, track.id) {
            viewModel.displayPositionMs.value
        }
        ShareStudioSheet(
            content = ShareStudioContent.TrackOrLyric(
                track = track,
                initialTab = shareStudioInitialTab,
                selectableLyrics = selectableLyrics,
                initialSelectedLines = selectedLyricLines,
                activeSelectableIndex = activeSelectableIndex,
                positionMs = sharePositionSnapshotMs,
                durationMs = uiState.durationMs,
                isPlaying = uiState.isPlaying,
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

private fun shareTrackLink(context: Context, track: Track) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "${track.title} - ${track.artistName}")
        putExtra(Intent.EXTRA_TEXT, TrackShareHelper.formatShareText(track))
    }
    val chooser = Intent.createChooser(
        shareIntent,
        context.getString(R.string.np_share_track_chooser_title),
    )
    runCatching { context.startActivity(chooser) }
}

/** Formats milliseconds cleanly as `m:ss` with [Locale.US]. */
internal fun formatPlaybackMillis(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
