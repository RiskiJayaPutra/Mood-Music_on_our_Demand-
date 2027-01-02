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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.AudioEffectsBottomSheet
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.components.share.ShareStudioContent
import com.mood.app.ui.components.share.ShareStudioSheet
import com.mood.app.ui.components.share.ShareStudioTab
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.navigation.LocalShowUndoSnackbar
import com.mood.app.ui.theme.ForceDarkContent
import com.mood.app.ui.theme.LocalIsTabletopPosture
import com.mood.app.ui.theme.MoodExtraTypography
import com.mood.app.ui.theme.bestContrastInk
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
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
        speedNonDefault -> String.format(Locale.US, "%.2gx", uiState.audioSettings.playbackSpeed)
        uiState.audioSettings.equalizer.isEffectivelyActive -> "EQ"
        pitchNonDefault -> "Nada"
        else -> null
    }
    val sleepTimerActive = uiState.sleepTimer !is SleepTimerState.Off
    val sleepBadge = when (val timer = uiState.sleepTimer) {
        is SleepTimerState.Countdown -> {
            val mins = ceil(timer.remainingMs / 60_000.0).toInt().coerceAtLeast(1)
            "${mins}m"
        }
        is SleepTimerState.EndOfTrack -> "Akhir"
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
                            title = "Belum ada lagu yang diputar",
                            subtitle = "Pilih lagu dari Beranda, Cari, atau Koleksi untuk mulai mendengarkan.",
                            actionLabel = "Jelajahi musik",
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
                            // UIUX-042: Foldable tabletop posture (top half artwork, bottom half controls)
                            val tabletopArtworkSize = minOf(maxWidth - 64.dp, (maxHeight * 0.36f)).coerceIn(140.dp, 280.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 24.dp),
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
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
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
                                        modifier = Modifier.size(tabletopArtworkSize),
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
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
                                        showBottomCueBar = true,
                                    )
                                }
                            }
                        }
                        isLandscape -> {
                            val artworkSize = minOf(maxHeight - 88.dp, maxWidth - 360.dp)
                                .coerceIn(130.dp, 290.dp)
                            val rightScrollState = rememberScrollState()
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 24.dp),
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
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                                ) {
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
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .verticalScroll(rightScrollState)
                                            .padding(vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = (viewportHeight - 72.dp).coerceAtLeast(220.dp)),
                                            verticalArrangement = Arrangement.Center,
                                        ) {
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
                                            )
                                        }
                                        NowPlayingLyricsPreviewCard(
                                            lyricsState = uiState.lyricsState,
                                            activeLyricIndex = uiState.activeLyricIndex,
                                            accentColor = paletteColors.accent,
                                            onOpenFullScreenLyrics = { showFullScreenLyrics = true },
                                            onRetryLyrics = viewModel::retryLyrics,
                                        )
                                        NowPlayingAboutArtistCard(
                                            track = track,
                                            artistAvatarUrl = uiState.artistAvatarUrl,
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
            title = if (isCompleted) "Hapus Unduhan Offline?" else "Batalkan Unduhan?",
            message = if (isCompleted) {
                "File audio offline \"${track.title}\" akan dihapus dari penyimpanan perangkat."
            } else {
                "Unduhan lagu \"${track.title}\" yang sedang berjalan akan dibatalkan."
            },
            confirmLabel = if (isCompleted) "Hapus" else "Batalkan",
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
                    showUndoSnackbar?.invoke("Dihapus dari antrean: ${removed.title}") {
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
                cm?.setPrimaryClip(ClipData.newPlainText("MOOD Jam Code", code))
                viewModel.reportMessage("Kode Jam $code disalin")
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

private fun cleanAlbumSubtitle(track: Track): String {
    val album = track.albumName.trim()
    if (album.isBlank()) return ""
    if (album.equals("YouTube Music", ignoreCase = true) ||
        album.equals("Single", ignoreCase = true) ||
        album.equals("Pemutar MOOD", ignoreCase = true) ||
        album.equals(track.title.trim(), ignoreCase = true)
    ) {
        return ""
    }
    return album
}

@Composable
private fun NowPlayingHeaderBar(
    subtitle: String,
    accentColor: Color,
    hasActiveToolBadge: Boolean,
    onBack: () -> Unit,
    onSubtitleClick: (() -> Unit)? = null,
    onShareTrack: (() -> Unit)? = null,
    onOpenTools: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val hasTwoTrailingActions = onShareTrack != null && onOpenTools != null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Tutup layar pemutar",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(30.dp),
                )
            }
            if (hasTwoTrailingActions) {
                Spacer(modifier = Modifier.width(48.dp))
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp)
                .then(
                    if (onSubtitleClick != null && subtitle.isNotBlank()) {
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(
                                onClickLabel = "Buka album $subtitle",
                                onClick = onSubtitleClick,
                            )
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    } else {
                        Modifier
                    },
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.player_now_playing_overline),
                style = MoodExtraTypography.overline,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (hasTwoTrailingActions) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onShareTrack,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Bagikan lagu",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(
                        onClick = onOpenTools,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Alat pemutar & menu lainnya",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (hasActiveToolBadge) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 7.dp, end = 7.dp)
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(accentColor)
                                .border(1.5.dp, MaterialTheme.colorScheme.background, CircleShape),
                        )
                    }
                }
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }
    }
}

@Composable
private fun NowPlayingToolsSheet(
    track: Track,
    downloadState: DownloadState,
    queueCount: Int,
    audioEffectsActive: Boolean,
    audioEffectsBadge: String?,
    sleepTimerActive: Boolean,
    sleepTimerBadge: String?,
    accentColor: Color,
    onOpenFullScreenLyrics: () -> Unit,
    onOpenAudioEffects: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onDownloadClick: () -> Unit,
    onOpenAddToPlaylist: () -> Unit,
    onOpenQueue: () -> Unit,
    onDismiss: () -> Unit,
) {
    MoodModalBottomSheet(onDismiss = onDismiss) { hideThen ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "Alat Pemutar",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${track.title} · ${track.artistName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            NowPlayingToolRow(
                icon = Icons.Rounded.Lyrics,
                title = "Lirik Layar Penuh",
                subtitle = "Lihat lirik sinkron & bagikan potongan lirik",
                accentColor = accentColor,
                isActive = false,
                badgeText = null,
                onClick = { hideThen(onOpenFullScreenLyrics) },
            )

            NowPlayingToolRow(
                icon = Icons.Rounded.Tune,
                title = "Equalizer, Bass & Tempo",
                subtitle = if (audioEffectsActive) {
                    "Efek audio aktif · ketuk untuk ubah"
                } else {
                    "Atur 5-band EQ, Bass Boost, kecepatan & pitch"
                },
                accentColor = accentColor,
                isActive = audioEffectsActive,
                badgeText = audioEffectsBadge,
                onClick = { hideThen(onOpenAudioEffects) },
            )

            NowPlayingToolRow(
                icon = Icons.Rounded.Bedtime,
                title = "Sleep Timer",
                subtitle = if (sleepTimerActive) {
                    "Pengatur waktu tidur sedang berjalan"
                } else {
                    "Hentikan pemutaran otomatis"
                },
                accentColor = accentColor,
                isActive = sleepTimerActive,
                badgeText = sleepTimerBadge,
                onClick = { hideThen(onOpenSleepTimer) },
            )

            if (!track.isLocalDeviceTrack) {
                val isDownloading = downloadState is DownloadState.Downloading ||
                    downloadState is DownloadState.Queued
                val isCompleted = downloadState is DownloadState.Completed
                val downloadProgress = when (downloadState) {
                    is DownloadState.Downloading -> downloadState.progress.coerceIn(0f, 1f)
                    is DownloadState.Queued -> downloadState.progress.coerceIn(0f, 1f)
                    else -> 0f
                }
                val downloadTitle = when {
                    !track.isDownloadAllowed -> "Unduh Offline"
                    isCompleted -> "Terunduh Offline"
                    isDownloading -> "Mengunduh Offline..."
                    else -> "Unduh Offline"
                }
                val downloadSubtitle = when {
                    !track.isDownloadAllowed -> "Tidak tersedia untuk lagu ini"
                    isCompleted -> "Tersimpan di perangkat · ketuk untuk hapus"
                    isDownloading -> "Ketuk untuk membatalkan unduhan"
                    else -> "Simpan lagu agar bisa diputar tanpa internet"
                }
                val downloadBadge = when {
                    isCompleted -> "Tersimpan"
                    isDownloading && downloadProgress > 0f -> "${(downloadProgress * 100f).roundToInt()}%"
                    isDownloading -> "Antrean"
                    else -> null
                }
                val downloadIcon = when {
                    !track.isDownloadAllowed -> Icons.Rounded.Block
                    isCompleted -> Icons.Rounded.CheckCircle
                    else -> Icons.Rounded.Download
                }

                NowPlayingToolRow(
                    icon = downloadIcon,
                    title = downloadTitle,
                    subtitle = downloadSubtitle,
                    accentColor = accentColor,
                    isActive = isCompleted || isDownloading,
                    badgeText = downloadBadge,
                    enabled = track.isDownloadAllowed,
                    showProgressSpinner = isDownloading,
                    progressFraction = downloadProgress,
                    onClick = { hideThen(onDownloadClick) },
                )
            }

            NowPlayingToolRow(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                title = "Tambah ke Playlist",
                subtitle = "Simpan ke playlist kustommu",
                accentColor = accentColor,
                isActive = false,
                badgeText = null,
                onClick = { hideThen(onOpenAddToPlaylist) },
            )

            NowPlayingToolRow(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                title = "Antrean Pemutaran",
                subtitle = "Lihat & atur urutan lagu berikutnya",
                accentColor = accentColor,
                isActive = false,
                badgeText = if (queueCount > 0) "$queueCount lagu" else null,
                mutedBadge = true,
                onClick = { hideThen(onOpenQueue) },
            )
        }
    }
}

@Composable
private fun NowPlayingToolRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color,
    isActive: Boolean,
    badgeText: String?,
    enabled: Boolean = true,
    mutedBadge: Boolean = false,
    showProgressSpinner: Boolean = false,
    progressFraction: Float = 0f,
    onClick: () -> Unit,
) {
    val rowShape = RoundedCornerShape(14.dp)
    val badgeContentColor = accentColor.bestContrastInk()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .clickable(enabled = enabled, onClick = onClick),
        shape = rowShape,
        color = if (isActive) {
            accentColor.copy(alpha = 0.12f)
        } else {
            Color.White.copy(alpha = 0.055f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (isActive) {
                accentColor.copy(alpha = 0.36f)
            } else {
                Color.White.copy(alpha = 0.09f)
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (isActive) {
                            accentColor.copy(alpha = 0.22f)
                        } else {
                            Color.White.copy(alpha = 0.09f)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (showProgressSpinner) {
                    if (progressFraction > 0f) {
                        CircularProgressIndicator(
                            progress = { progressFraction },
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                            trackColor = Color.White.copy(alpha = 0.18f),
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                        )
                    }
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = when {
                            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            isActive -> accentColor
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.size(21.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!badgeText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (mutedBadge) Color.White.copy(alpha = 0.12f) else accentColor,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (mutedBadge) MaterialTheme.colorScheme.onSurface else badgeContentColor,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            } else if (enabled) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun NowPlayingAboutArtistCard(
    track: Track,
    artistAvatarUrl: String?,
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
    val cleanAlbumName = remember(track.id, track.albumName, track.title) {
        cleanAlbumSubtitle(track)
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
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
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
                    color = MaterialTheme.colorScheme.onSurface,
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
                ArtistAvatar(
                    artistName = cleanArtistName,
                    avatarUrl = artistAvatarUrl,
                    size = 56.dp,
                    accentColor = accentColor,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = cleanArtistName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = cleanAlbumName.takeIf { it.isNotBlank() }?.let { "Dari album $it" }
                            ?: "Jelajahi lagu populer & diskografi",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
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
        putExtra(Intent.EXTRA_SUBJECT, "${track.title} - ${track.artistName}")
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
