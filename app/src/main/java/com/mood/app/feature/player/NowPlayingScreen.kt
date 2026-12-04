package com.mood.app.feature.player

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.AudioEffectsBottomSheet
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.ShareCardRenderer
import com.mood.app.ui.components.ShareCardSharer
import com.mood.app.ui.theme.LocalMoodSemanticColors
import com.mood.app.ui.theme.MoodColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen Now Playing route with dynamic artwork-derived palette, non-snapping scrubber,
 * transport controls, download/like/playlist actions, and active queue bottom sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onOpenArtistSearch: () -> Unit = {},
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val track = uiState.currentTrack
    val context = LocalContext.current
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
    var selectedLyricQuote by remember { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val backgroundBrush = remember(paletteColors.backgroundTint) {
        smoothVerticalGradientBrush(
            from = paletteColors.backgroundTint,
            to = MoodColors.Background,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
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
                    subtitle = "Queue",
                    onBack = onBack,
                    onOpenQueue = null,
                )
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    MoodEmptyState(
                        title = "Nothing playing right now",
                        subtitle = "Pick a song from Home, Search, or Library to start listening.",
                        actionLabel = "Browse music",
                        onAction = onBack,
                    )
                }
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isLandscape = maxWidth > maxHeight && maxWidth >= 600.dp
                val isCompactHeight = maxHeight < 560.dp

                if (isLandscape) {
                    val artworkSize = minOf(maxHeight - 88.dp, maxWidth - 340.dp).coerceIn(120.dp, 280.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp),
                    ) {
                        NowPlayingTopBar(
                            subtitle = track.albumName.ifBlank { "Now Playing" },
                            onBack = onBack,
                            onShareTrack = { showShareSheet = true },
                            onOpenQueue = { showQueueSheet = true },
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                        ) {
                            NowPlayingMediaSlot(
                                showLyrics = showLyrics,
                                trackId = track.id,
                                artworkUrl = track.artworkUrl,
                                title = track.title,
                                positionMs = uiState.displayPositionMs,
                                durationMs = uiState.durationMs,
                                lyricsState = uiState.lyricsState,
                                activeLyricIndex = uiState.activeLyricIndex,
                                accentColor = paletteColors.accent,
                                onSeekToLine = viewModel::onScrubCommit,
                                onRetryLyrics = viewModel::retryLyrics,
                                onSwipeNext = viewModel::skipNext,
                                onSwipePrevious = viewModel::skipPrevious,
                                onSeekByDelta = viewModel::seekByDelta,
                                onShareLyricQuote = { quote ->
                                    selectedLyricQuote = quote
                                    showShareSheet = true
                                },
                                modifier = if (showLyrics) {
                                    Modifier
                                        .width(maxOf(artworkSize, 260.dp))
                                        .height(artworkSize)
                                } else {
                                    Modifier.size(artworkSize)
                                },
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 8.dp),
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
                                    onArtistClick = {
                                        if (viewModel.openArtistSearch(track.artistName)) {
                                            onOpenArtistSearch()
                                        }
                                    },
                                )
                            }
                        }
                    }
                } else if (isCompactHeight) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        NowPlayingTopBar(
                            subtitle = track.albumName.ifBlank { "Now Playing" },
                            onBack = onBack,
                            onShareTrack = { showShareSheet = true },
                            onOpenQueue = { showQueueSheet = true },
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        NowPlayingMediaSlot(
                            showLyrics = showLyrics,
                            trackId = track.id,
                            artworkUrl = track.artworkUrl,
                            title = track.title,
                            positionMs = uiState.displayPositionMs,
                            durationMs = uiState.durationMs,
                            lyricsState = uiState.lyricsState,
                            activeLyricIndex = uiState.activeLyricIndex,
                            accentColor = paletteColors.accent,
                            onSeekToLine = viewModel::onScrubCommit,
                            onRetryLyrics = viewModel::retryLyrics,
                            onSwipeNext = viewModel::skipNext,
                            onSwipePrevious = viewModel::skipPrevious,
                            onSeekByDelta = viewModel::seekByDelta,
                            onShareLyricQuote = { quote ->
                                selectedLyricQuote = quote
                                showShareSheet = true
                            },
                            modifier = if (showLyrics) {
                                Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 440.dp)
                                    .height(220.dp)
                            } else {
                                Modifier.size(180.dp)
                            },
                        )
                        Spacer(modifier = Modifier.height(16.dp))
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
                            onArtistClick = {
                                if (viewModel.openArtistSearch(track.artistName)) {
                                    onOpenArtistSearch()
                                }
                            },
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        NowPlayingTopBar(
                            subtitle = track.albumName.ifBlank { "Now Playing" },
                            onBack = onBack,
                            onShareTrack = { showShareSheet = true },
                            onOpenQueue = { showQueueSheet = true },
                        )
                        Spacer(modifier = Modifier.weight(0.5f))
                        Box(
                            modifier = Modifier
                                .weight(1f, fill = showLyrics)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            NowPlayingMediaSlot(
                                showLyrics = showLyrics,
                                trackId = track.id,
                                artworkUrl = track.artworkUrl,
                                title = track.title,
                                positionMs = uiState.displayPositionMs,
                                durationMs = uiState.durationMs,
                                lyricsState = uiState.lyricsState,
                                activeLyricIndex = uiState.activeLyricIndex,
                                accentColor = paletteColors.accent,
                                onSeekToLine = viewModel::onScrubCommit,
                                onRetryLyrics = viewModel::retryLyrics,
                                onSwipeNext = viewModel::skipNext,
                                onSwipePrevious = viewModel::skipPrevious,
                                onSeekByDelta = viewModel::seekByDelta,
                                onShareLyricQuote = { quote ->
                                    selectedLyricQuote = quote
                                    showShareSheet = true
                                },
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
                        Spacer(modifier = Modifier.weight(0.5f))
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
                            onArtistClick = {
                                if (viewModel.openArtistSearch(track.artistName)) {
                                    onOpenArtistSearch()
                                }
                            },
                        )
                        Spacer(modifier = Modifier.height(16.dp))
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

    var isSharingCard by remember { mutableStateOf(false) }

    if (showShareSheet && track != null) {
        val activeQuote = selectedLyricQuote ?: (uiState.lyricsState as? LyricsState.Available)?.let { available ->
            available.lyrics.syncedLines.getOrNull(uiState.activeLyricIndex)?.text
                ?.takeIf { it.isNotBlank() }
        }
        ShareTrackBottomSheet(
            trackTitle = track.title,
            isLocalDeviceTrack = track.isLocalDeviceTrack,
            activeLyricQuote = activeQuote,
            accentColor = paletteColors.accent,
            onShareVisualCard = {
                if (isSharingCard) return@ShareTrackBottomSheet
                showShareSheet = false
                selectedLyricQuote = null
                coroutineScope.launch {
                    isSharingCard = true
                    try {
                        val artwork = ShareCardSharer.loadArtworkBitmap(context, track.artworkUrl)
                        val cardBitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            val logo = ShareCardSharer.loadBrandLogoBitmap(context)
                            try {
                                ShareCardRenderer.renderTrackCard(
                                    track = track,
                                    lyricQuote = activeQuote,
                                    accentColorArgb = paletteColors.accent.toArgb(),
                                    artworkBitmap = artwork,
                                    brandLogoBitmap = logo,
                                )
                            } finally {
                                if (logo != null && !logo.isRecycled) logo.recycle()
                            }
                        }
                        ShareCardSharer.shareBitmapCard(
                            context = context,
                            bitmap = cardBitmap,
                            filePrefix = "track_${track.id}",
                            shareText = TrackShareHelper.formatShareText(track),
                        ).onFailure {
                            viewModel.reportMessage("Gagal membagikan kartu lagu")
                        }
                    } catch (_: Throwable) {
                        viewModel.reportMessage("Gagal membuat kartu lagu")
                    } finally {
                        isSharingCard = false
                    }
                }
            },
            onShareTextLink = {
                showShareSheet = false
                selectedLyricQuote = null
                shareTrackLink(context, track)
            },
            onDismiss = {
                showShareSheet = false
                selectedLyricQuote = null
            },
        )
    }
}

@Composable
private fun NowPlayingControlsSection(
    uiState: PlayerUiState,
    accentColor: Color,
    showLyrics: Boolean,
    onToggleLike: () -> Unit,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLyricsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onOpenQueueClick: () -> Unit,
    onOpenSleepTimerClick: () -> Unit,
    onOpenAudioEffectsClick: () -> Unit,
    onStartRadioClick: () -> Unit,
    onArtistClick: () -> Unit,
) {
    val track = uiState.currentTrack ?: return
    TrackHeaderRow(
        title = track.title,
        artistName = track.artistName,
        isLiked = uiState.isLiked,
        onToggleLike = onToggleLike,
        onStartRadioClick = onStartRadioClick,
        onArtistClick = onArtistClick,
    )

    Spacer(modifier = Modifier.height(16.dp))

    PlaybackScrubber(
        positionMs = uiState.displayPositionMs,
        durationMs = uiState.durationMs,
        accentColor = accentColor,
        onScrubChange = onScrubChange,
        onScrubCommit = onScrubCommit,
    )

    Spacer(modifier = Modifier.height(12.dp))

    TransportControlsRow(
        isPlaying = uiState.isPlaying,
        isBuffering = uiState.isBuffering,
        shuffleEnabled = uiState.shuffleEnabled,
        repeatMode = uiState.repeatMode,
        accentColor = accentColor,
        onToggleShuffle = onToggleShuffle,
        onSkipPrevious = onSkipPrevious,
        onTogglePlayPause = onTogglePlayPause,
        onSkipNext = onSkipNext,
        onCycleRepeat = onCycleRepeat,
    )

    Spacer(modifier = Modifier.height(18.dp))

    val audioEffectsActive = uiState.audioSettings.equalizer.isEffectivelyActive ||
        abs(uiState.audioSettings.playbackSpeed - 1.0f) >= 0.02f ||
        abs(uiState.audioSettings.playbackPitch - 1.0f) >= 0.02f

    SecondaryActionsRow(
        trackTitle = track.title,
        isLocalDeviceTrack = track.isLocalDeviceTrack,
        isDownloadAllowed = track.isDownloadAllowed,
        downloadState = uiState.downloadState,
        queueCount = uiState.queue.size,
        showLyrics = showLyrics,
        sleepTimerActive = uiState.sleepTimer !is SleepTimerState.Off,
        audioEffectsActive = audioEffectsActive,
        accentColor = accentColor,
        onToggleLyricsClick = onToggleLyricsClick,
        onOpenSleepTimerClick = onOpenSleepTimerClick,
        onOpenAudioEffectsClick = onOpenAudioEffectsClick,
        onDownloadClick = onDownloadClick,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onOpenQueueClick = onOpenQueueClick,
    )
}

@Composable
private fun NowPlayingTopBar(
    subtitle: String,
    onBack: () -> Unit,
    onOpenQueue: (() -> Unit)?,
    onShareTrack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Collapse Now Playing",
                tint = MoodColors.TextPrimary,
                modifier = Modifier.size(30.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "PLAYING FROM",
                style = MaterialTheme.typography.labelSmall,
                color = MoodColors.TextSecondary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelLarge,
                color = MoodColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onShareTrack != null) {
                IconButton(onClick = onShareTrack) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Share track",
                        tint = MoodColors.TextPrimary,
                    )
                }
            }
            if (onOpenQueue != null) {
                IconButton(onClick = onOpenQueue) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = "Open queue",
                        tint = MoodColors.TextPrimary,
                    )
                }
            } else if (onShareTrack == null) {
                Spacer(modifier = Modifier.width(48.dp))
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

@Composable
private fun NowPlayingMediaSlot(
    showLyrics: Boolean,
    trackId: String,
    artworkUrl: String?,
    title: String,
    positionMs: Long,
    durationMs: Long,
    lyricsState: LyricsState,
    activeLyricIndex: Int,
    accentColor: Color,
    onSeekToLine: (Long) -> Unit,
    onRetryLyrics: () -> Unit,
    onSwipeNext: () -> Unit,
    onSwipePrevious: () -> Unit,
    onSeekByDelta: (Long) -> Unit,
    onShareLyricQuote: (String) -> Unit,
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
                lyricsState = lyricsState,
                activeLyricIndex = activeLyricIndex,
                accentColor = accentColor,
                onSeekToLine = onSeekToLine,
                onRetryLyrics = onRetryLyrics,
                onShareLyricQuote = onShareLyricQuote,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            NowPlayingArtwork(
                trackId = trackId,
                artworkUrl = artworkUrl,
                title = title,
                positionMs = positionMs,
                durationMs = durationMs,
                accentColor = accentColor,
                onSwipeNext = onSwipeNext,
                onSwipePrevious = onSwipePrevious,
                onSeekByDelta = onSeekByDelta,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NowPlayingLyricsPanel(
    lyricsState: LyricsState,
    activeLyricIndex: Int,
    accentColor: Color,
    onSeekToLine: (Long) -> Unit,
    onRetryLyrics: () -> Unit,
    onShareLyricQuote: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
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
                            text = "Finding lyrics...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MoodColors.TextSecondary,
                        )
                    }
                }
            }
            is LyricsState.Unavailable -> {
                LyricsStatusMessage(
                    title = "No lyrics available",
                    subtitle = "We couldn't find lyrics for this track yet.",
                    actionLabel = null,
                    accentColor = accentColor,
                    onAction = null,
                )
            }
            is LyricsState.Error -> {
                LyricsStatusMessage(
                    title = "Couldn't load lyrics",
                    subtitle = lyricsState.message,
                    actionLabel = "Retry",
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
                            subtitle = "Enjoy the music.",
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
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item(key = "lyrics-quote-hint") {
                                Text(
                                    text = "Ketuk untuk loncat · Tahan baris untuk bagikan kutipan",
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
                                                    onShareLyricQuote(quote)
                                                }
                                            },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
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
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Share,
                                                contentDescription = "Bagikan kutipan lirik",
                                                tint = accentColor,
                                                modifier = Modifier.size(16.dp),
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
                                text = "Unsynced lyrics",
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
                            title = "No lyrics available",
                            subtitle = "We couldn't find lyrics for this track yet.",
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

@Composable
private fun NowPlayingArtwork(
    trackId: String,
    artworkUrl: String?,
    title: String,
    positionMs: Long,
    durationMs: Long,
    accentColor: Color,
    onSwipeNext: () -> Unit,
    onSwipePrevious: () -> Unit,
    onSeekByDelta: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(20.dp)
    val coroutineScope = rememberCoroutineScope()
    val dragOffsetX = remember { Animatable(0f) }
    var containerWidthPx by remember { mutableFloatStateOf(0f) }
    var seekFeedbackDirection by remember { mutableStateOf<SeekDirection?>(null) }
    var seekFeedbackToken by remember { mutableLongStateOf(0L) }

    val latestPositionMs by rememberUpdatedState(positionMs)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestOnSwipeNext by rememberUpdatedState(onSwipeNext)
    val latestOnSwipePrevious by rememberUpdatedState(onSwipePrevious)
    val latestOnSeekByDelta by rememberUpdatedState(onSeekByDelta)

    LaunchedEffect(trackId) {
        dragOffsetX.snapTo(0f)
    }

    LaunchedEffect(seekFeedbackToken) {
        if (seekFeedbackToken > 0L) {
            delay(650L)
            seekFeedbackDirection = null
        }
    }

    val swipeThresholdPx = (containerWidthPx * 0.24f).coerceAtLeast(96f)

    Box(
        modifier = modifier.onSizeChanged { containerWidthPx = it.width.toFloat() },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(dragOffsetX.value.roundToInt(), 0) }
                .graphicsLayer {
                    rotationZ = (dragOffsetX.value / 46f).coerceIn(-5.5f, 5.5f)
                }
                .shadow(elevation = 16.dp, shape = shape)
                .pointerInput(trackId) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val maxTravel = (containerWidthPx * 0.42f).coerceAtLeast(140f)
                            coroutineScope.launch {
                                dragOffsetX.snapTo(
                                    (dragOffsetX.value + dragAmount).coerceIn(-maxTravel, maxTravel),
                                )
                            }
                        },
                        onDragCancel = {
                            coroutineScope.launch {
                                dragOffsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                )
                            }
                        },
                        onDragEnd = {
                            val action = PlayerGesturePolicy.evaluateArtworkSwipe(
                                totalDragPx = dragOffsetX.value,
                                thresholdPx = swipeThresholdPx,
                            )
                            when (action) {
                                SwipeTrackAction.NEXT -> latestOnSwipeNext()
                                SwipeTrackAction.PREVIOUS -> latestOnSwipePrevious()
                                SwipeTrackAction.NONE -> Unit
                            }
                            coroutineScope.launch {
                                dragOffsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                )
                            }
                        },
                    )
                }
                .pointerInput(trackId) {
                    detectTapGestures(
                        onDoubleTap = { tapOffset ->
                            val decision = PlayerGesturePolicy.evaluateDoubleTapSeek(
                                tapX = tapOffset.x,
                                containerWidthPx = containerWidthPx,
                                currentPositionMs = latestPositionMs,
                                durationMs = latestDurationMs,
                            ) ?: return@detectTapGestures
                            latestOnSeekByDelta(decision.deltaMs)
                            seekFeedbackDirection = decision.direction
                            seekFeedbackToken += 1L
                        },
                    )
                },
            shape = shape,
            color = MoodColors.SurfaceVariant,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (artworkUrl.isNullOrBlank()) {
                    NowPlayingArtworkPlaceholder(title = title)
                } else {
                    SubcomposeAsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(artworkUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = "$title album artwork",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(shape),
                        loading = { NowPlayingArtworkPlaceholder(title = title) },
                        error = { NowPlayingArtworkPlaceholder(title = title) },
                    )
                }

                // Subtle swipe hint pill while dragging artwork past 35% of threshold.
                val dragHintAlpha = (abs(dragOffsetX.value) / swipeThresholdPx).coerceIn(0f, 1f)
                if (dragHintAlpha > 0.35f) {
                    val isSwipingNext = dragOffsetX.value < 0f
                    Surface(
                        shape = CircleShape,
                        color = MoodColors.Background.copy(alpha = 0.72f * dragHintAlpha),
                        modifier = Modifier
                            .align(if (isSwipingNext) Alignment.CenterEnd else Alignment.CenterStart)
                            .padding(horizontal = 16.dp),
                    ) {
                        Icon(
                            imageVector = if (isSwipingNext) Icons.Rounded.SkipNext else Icons.Rounded.SkipPrevious,
                            contentDescription = if (isSwipingNext) "Lagu berikutnya" else "Lagu sebelumnya",
                            tint = accentColor.copy(alpha = dragHintAlpha),
                            modifier = Modifier
                                .padding(10.dp)
                                .size(24.dp),
                        )
                    }
                }

                // Double-tap seek feedback pill (-10s / +10s).
                AnimatedVisibility(
                    visible = seekFeedbackDirection != null,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(240)),
                    modifier = Modifier
                        .align(
                            if (seekFeedbackDirection == SeekDirection.BACKWARD) {
                                Alignment.CenterStart
                            } else {
                                Alignment.CenterEnd
                            },
                        )
                        .padding(horizontal = 20.dp),
                ) {
                    val isBackward = seekFeedbackDirection == SeekDirection.BACKWARD
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MoodColors.Background.copy(alpha = 0.78f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (isBackward) Icons.Rounded.FastRewind else Icons.Rounded.FastForward,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = if (isBackward) "-10s" else "+10s",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MoodColors.TextPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingArtworkPlaceholder(title: String = "") {
    val fallbackPalette = remember(title) {
        deterministicTitlePalette(title = title)
    }
    val placeholderBrush = remember(fallbackPalette) {
        smoothVerticalGradientBrush(
            from = fallbackPalette.glowTint,
            to = fallbackPalette.backgroundTint,
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(placeholderBrush),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = fallbackPalette.accent.copy(alpha = 0.85f),
            modifier = Modifier.size(72.dp),
        )
    }
}

@Composable
private fun TrackHeaderRow(
    title: String,
    artistName: String,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    onStartRadioClick: () -> Unit,
    onArtistClick: () -> Unit,
) {
    val semanticColors = LocalMoodSemanticColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MoodColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onArtistClick)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = artistName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MoodColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Search artist $artistName",
                    tint = MoodColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        IconButton(onClick = onStartRadioClick) {
            Icon(
                imageVector = Icons.Rounded.Radio,
                contentDescription = "Start MOOD Radio from $title",
                tint = MoodColors.TextSecondary,
                modifier = Modifier.size(24.dp),
            )
        }

        IconButton(onClick = onToggleLike) {
            Icon(
                imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = if (isLiked) "Unlike $title" else "Like $title",
                tint = if (isLiked) semanticColors.likedHeart else MoodColors.TextSecondary,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackScrubber(
    positionMs: Long,
    durationMs: Long,
    accentColor: Color,
    onScrubChange: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
) {
    val safeDurationMs = durationMs.coerceAtLeast(1L)
    var isSliding by remember { mutableStateOf(false) }
    var pendingCommitMs by remember { mutableStateOf<Long?>(null) }
    var sliderFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(pendingCommitMs) {
        val target = pendingCommitMs ?: return@LaunchedEffect
        delay(1_500L)
        if (pendingCommitMs == target) {
            pendingCommitMs = null
        }
    }

    LaunchedEffect(positionMs, safeDurationMs, isSliding, pendingCommitMs) {
        val pending = pendingCommitMs
        if (pending != null) {
            if (!isSliding && abs(positionMs - pending) <= 1_500L) {
                pendingCommitMs = null
                sliderFraction = (positionMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
            }
        } else if (!isSliding) {
            sliderFraction = (positionMs.toFloat() / safeDurationMs.toFloat()).coerceIn(0f, 1f)
        }
    }

    val displayedPositionMs = when {
        isSliding -> (sliderFraction * safeDurationMs).roundToLong().coerceIn(0L, safeDurationMs)
        pendingCommitMs != null -> (pendingCommitMs ?: positionMs).coerceIn(0L, safeDurationMs)
        else -> positionMs.coerceIn(0L, safeDurationMs)
    }

    val thumbInteractionSource = remember { MutableInteractionSource() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = sliderFraction,
            onValueChange = { fraction ->
                val clamped = fraction.coerceIn(0f, 1f)
                isSliding = true
                pendingCommitMs = null
                sliderFraction = clamped
                onScrubChange((clamped * safeDurationMs).roundToLong())
            },
            onValueChangeFinished = {
                val targetMs = (sliderFraction * safeDurationMs).roundToLong()
                isSliding = false
                pendingCommitMs = targetMs
                onScrubCommit(targetMs)
            },
            modifier = Modifier.fillMaxWidth(),
            interactionSource = thumbInteractionSource,
            colors = SliderDefaults.colors(
                thumbColor = MoodColors.TextPrimary,
                activeTrackColor = accentColor,
                inactiveTrackColor = MoodColors.TextPrimary.copy(alpha = 0.22f),
            ),
            track = { sliderState ->
                SliderDefaults.Track(
                    modifier = Modifier.height(4.dp),
                    sliderState = sliderState,
                    colors = SliderDefaults.colors(
                        activeTrackColor = accentColor,
                        inactiveTrackColor = MoodColors.TextPrimary.copy(alpha = 0.22f),
                    ),
                    thumbTrackGapSize = 0.dp,
                    drawTick = { _, _ -> },
                    drawStopIndicator = null,
                )
            },
            thumb = {
                SliderDefaults.Thumb(
                    modifier = Modifier
                        .height(22.dp)
                        .width(12.dp)
                        .padding(vertical = 5.dp),
                    thumbSize = DpSize(12.dp, 12.dp),
                    interactionSource = thumbInteractionSource,
                    colors = SliderDefaults.colors(thumbColor = MoodColors.TextPrimary),
                )
            },
        )

        Spacer(modifier = Modifier.height(2.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatPlaybackMillis(displayedPositionMs),
                style = MaterialTheme.typography.labelSmall,
                color = MoodColors.TextSecondary,
            )
            Text(
                text = formatPlaybackMillis(durationMs.coerceAtLeast(0L)),
                style = MaterialTheme.typography.labelSmall,
                color = MoodColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun TransportControlsRow(
    isPlaying: Boolean,
    isBuffering: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    accentColor: Color,
    onToggleShuffle: () -> Unit,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onCycleRepeat: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onToggleShuffle) {
            Icon(
                imageVector = Icons.Rounded.Shuffle,
                contentDescription = if (shuffleEnabled) "Disable shuffle" else "Enable shuffle",
                tint = if (shuffleEnabled) accentColor else MoodColors.TextSecondary,
            )
        }

        IconButton(
            onClick = onSkipPrevious,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = "Previous track",
                tint = MoodColors.TextPrimary,
                modifier = Modifier.size(34.dp),
            )
        }

        FilledIconButton(
            onClick = onTogglePlayPause,
            modifier = Modifier.size(68.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MoodColors.TextPrimary,
                contentColor = MoodColors.Background,
            ),
        ) {
            if (isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.8.dp,
                    color = MoodColors.Background,
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    modifier = Modifier.size(36.dp),
                )
            }
        }

        IconButton(
            onClick = onSkipNext,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = "Next track",
                tint = MoodColors.TextPrimary,
                modifier = Modifier.size(34.dp),
            )
        }

        IconButton(onClick = onCycleRepeat) {
            val repeatIcon = if (repeatMode == RepeatMode.ONE) {
                Icons.Rounded.RepeatOne
            } else {
                Icons.Rounded.Repeat
            }
            val repeatTint = if (repeatMode == RepeatMode.OFF) {
                MoodColors.TextSecondary
            } else {
                accentColor
            }
            Icon(
                imageVector = repeatIcon,
                contentDescription = "Repeat mode: ${repeatMode.name}",
                tint = repeatTint,
            )
        }
    }
}

@Composable
private fun SecondaryActionsRow(
    trackTitle: String,
    isLocalDeviceTrack: Boolean,
    isDownloadAllowed: Boolean,
    downloadState: DownloadState,
    queueCount: Int,
    showLyrics: Boolean,
    sleepTimerActive: Boolean,
    audioEffectsActive: Boolean,
    accentColor: Color,
    onToggleLyricsClick: () -> Unit,
    onOpenSleepTimerClick: () -> Unit,
    onOpenAudioEffectsClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onOpenQueueClick: () -> Unit,
) {
    var showConfirmRemoveDownload by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onToggleLyricsClick) {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = if (showLyrics) {
                    "Show artwork for $trackTitle"
                } else {
                    "Show lyrics for $trackTitle"
                },
                tint = if (showLyrics) accentColor else MoodColors.TextSecondary,
            )
        }

        IconButton(onClick = onOpenAudioEffectsClick) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = "Equalizer and playback speed",
                tint = if (audioEffectsActive) accentColor else MoodColors.TextSecondary,
            )
        }

        IconButton(onClick = onOpenSleepTimerClick) {
            Icon(
                imageVector = Icons.Rounded.Bedtime,
                contentDescription = if (sleepTimerActive) {
                    "Manage active sleep timer"
                } else {
                    "Set sleep timer"
                },
                tint = if (sleepTimerActive) accentColor else MoodColors.TextSecondary,
            )
        }

        IconButton(
            onClick = {
                val isRemovable = downloadState is DownloadState.Completed ||
                    downloadState is DownloadState.Queued ||
                    downloadState is DownloadState.Downloading
                if (isRemovable) {
                    showConfirmRemoveDownload = true
                } else {
                    onDownloadClick()
                }
            },
            enabled = !isLocalDeviceTrack && isDownloadAllowed,
        ) {
            when {
                isLocalDeviceTrack -> {
                    Icon(
                        imageVector = Icons.Rounded.Smartphone,
                        contentDescription = "Musik lokal perangkat",
                        tint = accentColor.copy(alpha = 0.78f),
                    )
                }
                !isDownloadAllowed -> {
                    Icon(
                        imageVector = Icons.Rounded.Block,
                        contentDescription = "Download unavailable for $trackTitle",
                        tint = MoodColors.TextSecondary.copy(alpha = 0.45f),
                    )
                }
                downloadState is DownloadState.Completed -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Remove offline download for $trackTitle",
                        tint = accentColor,
                    )
                }
                downloadState is DownloadState.Queued || downloadState is DownloadState.Downloading -> {
                    val progress = when (downloadState) {
                        is DownloadState.Downloading -> downloadState.progress.coerceIn(0f, 1f)
                        is DownloadState.Queued -> downloadState.progress.coerceIn(0f, 1f)
                    }
                    if (progress > 0f) {
                        CircularProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.4.dp,
                            color = accentColor,
                        )
                    }
                }
                else -> {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "Download $trackTitle",
                        tint = MoodColors.TextSecondary,
                    )
                }
            }
        }

        IconButton(onClick = onAddToPlaylistClick) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                contentDescription = "Add $trackTitle to playlist",
                tint = MoodColors.TextSecondary,
            )
        }

        IconButton(onClick = onOpenQueueClick) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                contentDescription = "View queue ($queueCount tracks)",
                tint = MoodColors.TextSecondary,
            )
        }
    }

    if (showConfirmRemoveDownload) {
        val isCompleted = downloadState is DownloadState.Completed
        MoodConfirmDialog(
            title = if (isCompleted) "Hapus Unduhan Offline?" else "Batalkan Unduhan?",
            message = if (isCompleted) {
                "File audio offline \"$trackTitle\" akan dihapus dari penyimpanan perangkat."
            } else {
                "Unduhan lagu \"$trackTitle\" yang sedang berjalan akan dibatalkan."
            },
            confirmLabel = if (isCompleted) "Hapus" else "Batalkan",
            isDestructive = true,
            onConfirm = {
                showConfirmRemoveDownload = false
                onDownloadClick()
            },
            onDismiss = { showConfirmRemoveDownload = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerBottomSheet(
    sleepTimerState: SleepTimerState,
    accentColor: Color,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfTrack: () -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MoodColors.ElevatedSurface,
        contentColor = MoodColors.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Sleep Timer",
                style = MaterialTheme.typography.titleLarge,
                color = MoodColors.TextPrimary,
            )
            when (sleepTimerState) {
                is SleepTimerState.Countdown -> {
                    Text(
                        text = "Aktif — berhenti dalam ${formatPlaybackMillis(sleepTimerState.remainingMs)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = accentColor,
                    )
                }
                is SleepTimerState.EndOfTrack -> {
                    Text(
                        text = "Aktif — berhenti setelah \"${sleepTimerState.trackTitle}\" selesai",
                        style = MaterialTheme.typography.bodyMedium,
                        color = accentColor,
                    )
                }
                SleepTimerState.Off -> {
                    Text(
                        text = "Hentikan pemutaran secara otomatis dengan fade-out halus",
                        style = MaterialTheme.typography.bodySmall,
                        color = MoodColors.TextSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            listOf(15, 30, 60).forEach { minutes ->
                SleepTimerOptionRow(
                    label = "$minutes menit",
                    onClick = { onSelectMinutes(minutes) },
                )
            }

            SleepTimerOptionRow(
                label = "Akhir lagu ini",
                onClick = onSelectEndOfTrack,
            )

            if (sleepTimerState !is SleepTimerState.Off) {
                HorizontalDivider(
                    color = MoodColors.SurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                OutlinedButton(
                    onClick = onCancelTimer,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor),
                ) {
                    Text("Batalkan Sleep Timer")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SleepTimerOptionRow(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = MoodColors.SurfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MoodColors.TextPrimary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareTrackBottomSheet(
    trackTitle: String,
    isLocalDeviceTrack: Boolean,
    activeLyricQuote: String?,
    accentColor: Color,
    onShareVisualCard: () -> Unit,
    onShareTextLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MoodColors.ElevatedSurface,
        contentColor = MoodColors.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Bagikan \"$trackTitle\"",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SleepTimerOptionRow(
                label = if (!activeLyricQuote.isNullOrBlank()) {
                    "Bagikan Kartu Visual + Kutipan Lirik (PNG)"
                } else {
                    "Bagikan Kartu Visual Now Playing (PNG)"
                },
                onClick = onShareVisualCard,
            )
            if (!isLocalDeviceTrack) {
                SleepTimerOptionRow(
                    label = "Bagikan Tautan Lagu (mood://track)",
                    onClick = onShareTextLink,
                )
            } else {
                SleepTimerOptionRow(
                    label = "Bagikan Teks Judul & Artis",
                    onClick = onShareTextLink,
                )
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text("Tutup", color = accentColor)
            }
        }
    }
}

/** Formats milliseconds cleanly as `m:ss` with [Locale.US]. */
internal fun formatPlaybackMillis(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
