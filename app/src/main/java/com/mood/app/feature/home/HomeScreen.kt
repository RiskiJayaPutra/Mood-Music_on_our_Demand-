package com.mood.app.feature.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.feature.player.rememberAnimatedArtworkPalette
import com.mood.app.feature.player.smoothVerticalGradientBrush
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.CuratedPlaylistCard
import com.mood.app.ui.components.MoodChipRow
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.MoodSectionHeader
import com.mood.app.ui.components.PlaylistCarouselSkeleton
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.motion.AnimatedEqualizerIndicator
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.motion.MoodMotion
import com.mood.app.ui.motion.entranceReveal
import com.mood.app.ui.motion.pressScale
import com.mood.app.ui.theme.LocalIsDarkTheme
import com.mood.app.ui.theme.LocalMoodSemanticColors
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.theme.MoodTestTags
import com.mood.app.ui.theme.accentColor
import java.time.LocalTime

/**
 * Overhauled MOOD v4.0.0 Home screen:
 * - Mood Mixer removed for a cleaner, scannable 4-tier visual rhythm
 * - Palette-reactive scroll-away smoothstep ambient glow (draw-phase only)
 * - Grouped top cluster (time-aware greeting, Mood chips, 2x2 Jump Back In grid)
 * - 60fps tactile spring cards, live EQ indicators, smooth `AnimatedContent` & `animateItem` choreography
 */
@Composable
fun HomeScreen(
    onPlaylistClick: (playlistId: String, source: PlaylistSource) -> Unit,
    onMoodChanged: (MoodCategory) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(uiState.selectedMood) {
        onMoodChanged(uiState.selectedMood)
    }

    CollectUiEvents(
        events = viewModel.events,
        onEvent = onShowMessage,
    )

    HomeScreenContent(
        uiState = uiState,
        onPlaylistClick = onPlaylistClick,
        onOpenSettings = onOpenSettings,
        onOpenArtistDetail = onOpenArtistDetail,
        onOpenAlbumDetail = onOpenAlbumDetail,
        contentPadding = contentPadding,
        onRefresh = viewModel::refresh,
        onSelectMood = viewModel::selectMood,
        onLoadMore = viewModel::loadMore,
        onPlayQuickResumeTrack = viewModel::playQuickResumeTrack,
        onPlayTimeOfDayTrack = viewModel::playTimeOfDayTrack,
        onPlayFrequentTrack = viewModel::playFrequentTrack,
        onPlayRecommendedTrack = viewModel::playRecommendedTrack,
        onPlayTrack = viewModel::playTrack,
        onToggleLike = viewModel::toggleLike,
        onDownloadOrRemove = viewModel::downloadOrRemove,
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::addToQueue,
        onStartTrackRadio = viewModel::startTrackRadio,
        onAddToPlaylist = viewModel::addToPlaylist,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreenContent(
    uiState: HomeUiState,
    onPlaylistClick: (playlistId: String, source: PlaylistSource) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit = {},
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(),
    onRefresh: () -> Unit = {},
    onSelectMood: (MoodCategory) -> Unit = {},
    onLoadMore: () -> Unit = {},
    onPlayQuickResumeTrack: (Track) -> Unit = {},
    onPlayTimeOfDayTrack: (Track) -> Unit = {},
    onPlayFrequentTrack: (Track) -> Unit = {},
    onPlayRecommendedTrack: (Track) -> Unit = {},
    onPlayTrack: (Track) -> Unit = {},
    onToggleLike: (Track) -> Unit = {},
    onDownloadOrRemove: (Track) -> Unit = {},
    onPlayNext: (Track) -> Unit = {},
    onAddToQueue: (Track) -> Unit = {},
    onStartTrackRadio: (Track) -> Unit = {},
    onAddToPlaylist: (playlistId: String, track: Track) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            layoutInfo.totalItemsCount > 0 && lastVisible >= layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(shouldLoadMore, uiState.tracks.size) {
        if (shouldLoadMore && uiState.hasMore && !uiState.isLoading && !uiState.isLoadingMore) {
            onLoadMore()
        }
    }

    val isDarkTheme = LocalIsDarkTheme.current
    val moodAccent = uiState.selectedMood.accentColor(isLight = !isDarkTheme)
    val artworkPalette = rememberAnimatedArtworkPalette(
        artworkUrl = uiState.activeTrackArtworkUrl,
        fallbackAccent = moodAccent,
        title = uiState.activeTrackTitle,
    )
    val pageBackground = MaterialTheme.colorScheme.background
    val glowSourceColor = if (isDarkTheme) {
        if (uiState.activeTrackId != null) {
            lerp(pageBackground, artworkPalette.glowTint, 0.42f)
        } else {
            lerp(pageBackground, moodAccent, 0.22f)
        }
    } else {
        if (uiState.activeTrackId != null) {
            lerp(pageBackground, artworkPalette.accent, 0.14f)
        } else {
            lerp(pageBackground, moodAccent, 0.10f)
        }
    }

    val pullToRefreshState = rememberPullToRefreshState()
    val isRefreshingHome = uiState.isLoading && uiState.tracks.isNotEmpty()
    val greetingText = rememberTimeGreeting(uiState.userFirstName)

    PullToRefreshBox(
        isRefreshing = isRefreshingHome,
        onRefresh = onRefresh,
        state = pullToRefreshState,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullToRefreshState,
                isRefreshing = isRefreshingHome,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = contentPadding.calculateTopPadding()),
            )
        },
        modifier = modifier
            .fillMaxSize()
            .background(pageBackground),
    ) {
        // Draw-phase scroll-away smoothstep ambient glow (zero banding, zero jump when scrolling).
        HomeAmbientGlow(
            glowColor = glowSourceColor,
            listState = listState,
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .align(Alignment.TopCenter),
        )

        val widthClass = LocalWindowWidthClass.current
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag(MoodTestTags.HOME_FEED_LIST),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding(),
                bottom = contentPadding.calculateBottomPadding() + 24.dp,
            ),
        ) {
            // Tier 1: Grouped Top Cluster (Greeting + Mood Selector + Adaptive Jump Back In Grid)
            item(key = "home-top-cluster", contentType = "top-cluster") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HomeGreetingHeader(
                        greeting = greetingText,
                        selectedMood = uiState.selectedMood,
                        isRefreshing = isRefreshingHome,
                        onRefresh = onRefresh,
                        onOpenSettings = onOpenSettings,
                    )

                    MoodChipRow(
                        selectedMood = uiState.selectedMood,
                        onMoodSelected = onSelectMood,
                        modifier = Modifier
                            .padding(vertical = 8.dp)
                            .testTag(MoodTestTags.HOME_MOOD_CHIPS),
                    )

                    if (uiState.quickResumeTracks.isNotEmpty()) {
                        JumpBackInGrid(
                            tracks = uiState.quickResumeTracks,
                            columns = widthClass.jumpBackInColumns,
                            activeTrackId = uiState.activeTrackId,
                            isPlaying = uiState.isPlaying,
                            onTrackClick = onPlayQuickResumeTrack,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .entranceReveal(staggerIndex = 0),
                        )
                    }
                }
            }

            // Tier 2: Featured "Untuk Kamu Hari Ini" (Time-of-Day Mix)
            if (uiState.timeOfDayTracks.isNotEmpty() && uiState.timeOfDayTitle.isNotBlank()) {
                item(key = "home-timeofday-header", contentType = "section-header") {
                    HomeSectionHeader(
                        title = uiState.timeOfDayTitle,
                        subtitle = uiState.timeOfDaySubtitle,
                        modifier = Modifier.entranceReveal(staggerIndex = 1),
                    )
                }

                item(key = "home-timeofday-carousel", contentType = "carousel") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.entranceReveal(staggerIndex = 1),
                    ) {
                        items(
                            items = uiState.timeOfDayTracks,
                            key = { track -> "tod-${track.id}" },
                            contentType = { "featured-track" },
                        ) { track ->
                            HomeTrackCarouselCard(
                                track = track,
                                badgeText = null,
                                isLiked = track.id in uiState.likedTrackIds,
                                isActive = track.id == uiState.activeTrackId,
                                isPlaying = uiState.isPlaying,
                                featured = true,
                                onClick = { onPlayTimeOfDayTrack(track) },
                                onToggleLike = { onToggleLike(track) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }

            // Tier 3A: Sering Kamu Putar
            if (uiState.frequentlyPlayedTracks.isNotEmpty()) {
                item(key = "home-frequent-header", contentType = "section-header") {
                    HomeSectionHeader(
                        title = stringResource(R.string.home_section_frequent_title),
                        subtitle = stringResource(R.string.home_section_frequent_subtitle),
                        modifier = Modifier.entranceReveal(staggerIndex = 2),
                    )
                }

                item(key = "home-frequent-carousel", contentType = "carousel") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.entranceReveal(staggerIndex = 2),
                    ) {
                        items(
                            items = uiState.frequentlyPlayedTracks,
                            key = { affinity -> "freq-${affinity.track.id}" },
                            contentType = { "carousel-track" },
                        ) { affinity ->
                            HomeTrackCarouselCard(
                                track = affinity.track,
                                badgeText = if (affinity.positivePlayCount > 1) {
                                    stringResource(R.string.home_play_count_badge, affinity.positivePlayCount)
                                } else {
                                    null
                                },
                                isLiked = affinity.track.id in uiState.likedTrackIds,
                                isActive = affinity.track.id == uiState.activeTrackId,
                                isPlaying = uiState.isPlaying,
                                featured = false,
                                onClick = { onPlayFrequentTrack(affinity.track) },
                                onToggleLike = { onToggleLike(affinity.track) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }

            // Tier 3B: Mungkin Kamu Suka (Smooth AnimatedContent skeleton -> cards)
            if (uiState.recommendedTracks.isNotEmpty() || uiState.isLoadingRecommendations) {
                item(key = "home-recommended-header", contentType = "section-header") {
                    HomeSectionHeader(
                        title = stringResource(R.string.home_section_recommended_title),
                        subtitle = uiState.recommendedSubtitle
                            ?: stringResource(R.string.home_section_recommended_subtitle),
                        modifier = Modifier.entranceReveal(staggerIndex = 3),
                    )
                }

                item(key = "home-recommended-carousel", contentType = "carousel") {
                    AnimatedContent(
                        targetState = uiState.recommendedTracks.isEmpty() && uiState.isLoadingRecommendations,
                        transitionSpec = { MoodMotion.sectionCrossfade() },
                        label = "HomeRecommendedState",
                    ) { showSkeleton ->
                        if (showSkeleton) {
                            PlaylistCarouselSkeleton()
                        } else {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(
                                    items = uiState.recommendedTracks,
                                    key = { track -> "rec-${track.id}" },
                                    contentType = { "carousel-track" },
                                ) { track ->
                                    HomeTrackCarouselCard(
                                        track = track,
                                        badgeText = null,
                                        isLiked = track.id in uiState.likedTrackIds,
                                        isActive = track.id == uiState.activeTrackId,
                                        isPlaying = uiState.isPlaying,
                                        featured = false,
                                        onClick = { onPlayRecommendedTrack(track) },
                                        onToggleLike = { onToggleLike(track) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Tier 3C: Playlist Pilihan
            item(key = "home-curated-header", contentType = "section-header") {
                Text(
                    text = stringResource(R.string.home_section_curated_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 10.dp)
                        .entranceReveal(staggerIndex = 4),
                )
            }

            item(key = "home-curated-carousel", contentType = "carousel") {
                val curatedState = when {
                    uiState.isLoading && uiState.curatedPlaylists.isEmpty() -> 0
                    uiState.curatedPlaylists.isEmpty() -> 1
                    else -> 2
                }
                AnimatedContent(
                    targetState = curatedState,
                    transitionSpec = { MoodMotion.sectionCrossfade() },
                    label = "HomeCuratedState",
                ) { state ->
                    when (state) {
                        0 -> PlaylistCarouselSkeleton()
                        1 -> Text(
                            text = stringResource(R.string.home_curated_offline_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        else -> LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(
                                items = uiState.curatedPlaylists,
                                key = { playlist -> playlist.id },
                                contentType = { "curated-playlist" },
                            ) { playlist ->
                                CuratedPlaylistCard(
                                    playlist = playlist,
                                    onClick = {
                                        onPlaylistClick(playlist.id, PlaylistSource.REMOTE_JAMENDO)
                                    },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }
                    }
                }
            }

            // Tier 4: Vertical Official Mood Mix Feed
            item(key = "home-tracks-header", contentType = "section-header") {
                AnimatedContent(
                    targetState = uiState.selectedMood,
                    transitionSpec = { MoodMotion.sectionCrossfade() },
                    label = "HomeMoodMixTitle",
                ) { mood ->
                    Text(
                        text = stringResource(R.string.home_mood_mix_title, mood.label),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 6.dp),
                    )
                }
            }

            when {
                uiState.isLoading && uiState.tracks.isEmpty() -> {
                    item(key = "home-tracks-skeleton", contentType = "skeleton") {
                        TrackListSkeleton()
                    }
                }
                uiState.errorMessage != null && uiState.tracks.isEmpty() -> {
                    item(key = "home-tracks-error", contentType = "error") {
                        MoodErrorState(
                            message = uiState.errorMessage.orEmpty(),
                            onRetry = onRefresh,
                        )
                    }
                }
                uiState.tracks.isEmpty() -> {
                    item(key = "home-tracks-empty", contentType = "empty") {
                        MoodEmptyState(
                            title = stringResource(R.string.home_empty_mood_title, uiState.selectedMood.label),
                            subtitle = stringResource(R.string.home_empty_mood_subtitle),
                            actionLabel = stringResource(R.string.home_action_reload),
                            onAction = onRefresh,
                        )
                    }
                }
                else -> {
                    items(
                        items = uiState.tracks,
                        key = { track -> track.id },
                        contentType = { "track-row" },
                    ) { track ->
                        TrackRow(
                            track = track,
                            isLiked = track.id in uiState.likedTrackIds,
                            downloadState = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded,
                            isCurrentTrack = track.id == uiState.activeTrackId,
                            isPlaying = uiState.isPlaying,
                            onClick = { onPlayTrack(track) },
                            onToggleLike = { onToggleLike(track) },
                            onDownloadClick = { onDownloadOrRemove(track) },
                            onPlayNextClick = { onPlayNext(track) },
                            onAddToQueueClick = { onAddToQueue(track) },
                            onStartRadioClick = { onStartTrackRadio(track) },
                            onAddToPlaylistClick = { playlistTargetTrack = track },
                            onOpenArtistClick = onOpenArtistDetail?.takeIf {
                                track.artistName.isNotBlank() &&
                                    !track.artistName.equals("Unknown Artist", ignoreCase = true)
                            }?.let { open -> { open(track.artistName, track.channelId) } },
                            onOpenAlbumClick = onOpenAlbumDetail?.takeIf { track.albumId.isNotBlank() }?.let { open ->
                                { open(track.albumId, track.albumName.ifBlank { track.title }, track.artistName) }
                            },
                            modifier = Modifier.animateItem(),
                        )
                    }

                    if (uiState.isLoadingMore) {
                        item(key = "home-loading-more", contentType = "loading-more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                        }
                    } else if (uiState.loadMoreError != null && uiState.hasMore) {
                        item(key = "home-load-more-retry", contentType = "loading-more-error") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.home_load_more_error),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                TextButton(onClick = onLoadMore) {
                                    Text(stringResource(R.string.home_load_more_retry))
                                }
                            }
                        }
                    }
                }
            }
        }

        StatusBarProtection(
            backgroundColor = pageBackground,
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .align(Alignment.TopCenter),
        )
    }

    playlistTargetTrack?.let { target ->
        AddToPlaylistSheet(
            track = target,
            playlists = uiState.userPlaylists,
            onSelectPlaylist = { playlist -> onAddToPlaylist(playlist.id, target) },
            onDismiss = { playlistTargetTrack = null },
        )
    }
}

@Composable
private fun StatusBarProtection(
    backgroundColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.drawWithCache {
            val brush = smoothVerticalGradientBrush(
                from = backgroundColor.copy(alpha = 0.85f),
                to = backgroundColor.copy(alpha = 0f),
                steps = 12,
            )
            onDrawBehind {
                drawRect(brush = brush)
            }
        },
    )
}

@Composable
private fun HomeAmbientGlow(
    glowColor: Color,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val pageBackground = MaterialTheme.colorScheme.background
    // glowColor is already animated upstream by rememberAnimatedArtworkPalette / MoodTheme;
    // draw directly without a second nested animateColorAsState.
    Box(
        modifier = modifier
            .graphicsLayer {
                if (listState.firstVisibleItemIndex == 0) {
                    val scrollOffset = listState.firstVisibleItemScrollOffset.toFloat()
                    translationY = -scrollOffset * 0.65f
                    alpha = (1f - (scrollOffset / size.height.coerceAtLeast(1f))).coerceIn(0f, 1f)
                } else {
                    translationY = -size.height
                    alpha = 0f
                }
            }
            .drawWithCache {
                val brush = smoothVerticalGradientBrush(
                    from = glowColor,
                    to = pageBackground,
                    steps = 24,
                )
                onDrawBehind {
                    drawRect(brush = brush)
                }
            },
    )
}

@Composable
private fun HomeGreetingHeader(
    greeting: String,
    selectedMood: MoodCategory,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val refreshRotationState: State<Float>? = if (isRefreshing && !reducedMotion) {
        val infinite = rememberInfiniteTransition(label = "HomeRefreshSpin")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "HomeRefreshAngle",
        )
    } else {
        null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = greeting,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AnimatedContent(
                targetState = selectedMood,
                transitionSpec = { MoodMotion.sectionCrossfade() },
                label = "HomeMoodSubtitle",
            ) { mood ->
                Text(
                    text = stringResource(R.string.home_mood_subtitle, mood.label.lowercase()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.home_refresh_cd),
                    tint = if (isRefreshing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = refreshRotationState?.value ?: 0f },
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.home_open_settings_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun JumpBackInGrid(
    tracks: List<Track>,
    columns: Int = 2,
    activeTrackId: String?,
    isPlaying: Boolean,
    onTrackClick: (Track) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeCols = columns.coerceIn(2, 4)
    val rows = tracks.take(safeCols * 2).chunked(safeCols)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        rows.forEach { rowTracks ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowTracks.forEach { track ->
                    JumpBackInTile(
                        track = track,
                        isActive = track.id == activeTrackId,
                        isPlaying = isPlaying,
                        onClick = { onTrackClick(track) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(safeCols - rowTracks.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun JumpBackInTile(
    track: Track,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val baseSurface = MaterialTheme.colorScheme.surface
    val surfaceColor by animateColorAsState(
        targetValue = if (isActive) {
            lerp(baseSurface, MaterialTheme.colorScheme.primary, 0.14f)
        } else {
            baseSurface.copy(alpha = 0.88f)
        },
        animationSpec = tween(durationMillis = 240),
        label = "JumpBackInBg",
    )

    val activeStateDescription = if (isActive) {
        stringResource(
            if (isPlaying) R.string.home_track_playing_state else R.string.home_track_paused_state,
        )
    } else {
        null
    }

    Surface(
        modifier = modifier
            .heightIn(min = 56.dp)
            .semantics(mergeDescendants = true) {
                if (activeStateDescription != null) {
                    stateDescription = activeStateDescription
                }
            }
            .pressScale(interactionSource = interactionSource, pressedScale = 0.965f)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        shape = shape,
        color = surfaceColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackArtwork(
                artworkUrl = track.artworkUrl,
                contentDescription = null,
                fallbackTitle = track.title,
                sizeDp = 56,
                cornerDp = 0,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = track.title,
                style = MaterialTheme.typography.labelLarge,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(top = 4.dp, bottom = 4.dp, end = if (isActive) 4.dp else 10.dp),
            )
            if (isActive) {
                AnimatedEqualizerIndicator(
                    isPlaying = isPlaying,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun HomeSectionHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    MoodSectionHeader(
        title = title,
        subtitle = subtitle,
        modifier = modifier,
    )
}

@Composable
private fun HomeTrackCarouselCard(
    track: Track,
    badgeText: String?,
    isLiked: Boolean,
    isActive: Boolean,
    isPlaying: Boolean,
    featured: Boolean,
    onClick: () -> Unit,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardWidth = if (featured) 158.dp else 144.dp
    val artworkSize = if (featured) 138 else 124
    val cardShape = RoundedCornerShape(14.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val semanticColors = LocalMoodSemanticColors.current
    val haptic = LocalHapticFeedback.current
    var likePopTrigger by remember { mutableStateOf(false) }
    val likeScale by animateFloatAsState(
        targetValue = if (likePopTrigger) 1.25f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        finishedListener = { likePopTrigger = false },
        label = "carouselLikeScale",
    )

    Surface(
        modifier = modifier
            .width(cardWidth)
            .pressScale(interactionSource = interactionSource, pressedScale = 0.965f)
            .clip(cardShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Box(modifier = Modifier.size(artworkSize.dp)) {
                TrackArtwork(
                    artworkUrl = track.artworkUrl,
                    contentDescription = stringResource(R.string.home_track_artwork_cd, track.title),
                    fallbackTitle = track.title,
                    sizeDp = artworkSize,
                    cornerDp = 10,
                )
                if (!badgeText.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        AnimatedEqualizerIndicator(
                            isPlaying = isPlaying,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        likePopTrigger = true
                        onToggleLike()
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(48.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = stringResource(
                                if (isLiked) R.string.home_unlike_track_cd else R.string.home_like_track_cd,
                                track.title,
                            ),
                            tint = if (isLiked) semanticColors.likedHeart else Color.White,
                            modifier = Modifier
                                .size(17.dp)
                                .graphicsLayer {
                                    scaleX = likeScale
                                    scaleY = likeScale
                                },
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall.copy(lineHeight = 20.sp),
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                minLines = 1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artistName,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun rememberTimeGreeting(firstName: String?): String {
    val hour = remember(firstName) {
        runCatching { LocalTime.now().hour }.getOrDefault(12)
    }
    val base = stringResource(
        when (hour) {
            in 5..10 -> R.string.home_greeting_morning
            in 11..14 -> R.string.home_greeting_afternoon
            in 15..17 -> R.string.home_greeting_evening
            else -> R.string.home_greeting_night
        },
    )
    return if (!firstName.isNullOrBlank()) {
        stringResource(R.string.home_greeting_with_name, base, firstName)
    } else {
        base
    }
}
