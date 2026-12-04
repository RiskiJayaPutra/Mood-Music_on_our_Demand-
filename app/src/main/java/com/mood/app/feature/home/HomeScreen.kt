package com.mood.app.feature.home

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.MoodMixSpec
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.CuratedPlaylistCard
import com.mood.app.ui.components.EndOfModalBottomSheet
import com.mood.app.ui.components.MoodChipRow
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.components.PlaylistCarouselSkeleton
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.theme.LocalMoodSemanticColors
import com.mood.app.ui.theme.MoodColors

/** Home discovery screen with mood accent selector, curated playlists, and paginated mood feed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onPlaylistClick: (playlistId: String, source: PlaylistSource) -> Unit,
    onMoodChanged: (MoodCategory) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenSettings: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }
    var showMoodMixerSheet by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.selectedMood) {
        onMoodChanged(uiState.selectedMood)
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message ->
            onShowMessage(message)
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            layoutInfo.totalItemsCount > 0 && lastVisible >= layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(shouldLoadMore, uiState.tracks.size) {
        if (shouldLoadMore && uiState.hasMore && !uiState.isLoading && !uiState.isLoadingMore) {
            viewModel.loadMore()
        }
    }

    val pullToRefreshState = rememberPullToRefreshState()
    val isRefreshingHome = uiState.isLoading && uiState.tracks.isNotEmpty()
    PullToRefreshBox(
        isRefreshing = isRefreshingHome,
        onRefresh = viewModel::refresh,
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
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        MoodColors.Background,
                    ),
                    endY = 480f,
                ),
            ),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding(),
                bottom = contentPadding.calculateBottomPadding() + 24.dp,
            ),
        ) {
            item(key = "home-header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Jelajahi Suasana",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = "Lagu pilihan untuk suasana ${uiState.selectedMood.label.lowercase()}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = viewModel::refresh) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Muat ulang beranda",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "Buka pengaturan",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "home-mood-chips") {
                MoodChipRow(
                    selectedMood = uiState.selectedMood,
                    onMoodSelected = viewModel::selectMood,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }

            item(key = "home-mood-mixer") {
                MoodMixerCard(
                    spec = uiState.moodMixSpec,
                    isMixing = uiState.isMixingMood,
                    onCustomizeClick = { showMoodMixerSheet = true },
                    onPlayMixClick = viewModel::playCustomMoodMix,
                )
            }

            if (uiState.timeOfDayTracks.isNotEmpty() && uiState.timeOfDayTitle.isNotBlank()) {
                item(key = "home-timeofday-header") {
                    HomeSectionHeader(
                        title = uiState.timeOfDayTitle,
                        subtitle = uiState.timeOfDaySubtitle,
                    )
                }

                item(key = "home-timeofday-carousel") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(
                            items = uiState.timeOfDayTracks,
                            key = { track -> "tod-${track.id}" },
                        ) { track ->
                            HomeTrackCarouselCard(
                                track = track,
                                badgeText = null,
                                isLiked = track.id in uiState.likedTrackIds,
                                onClick = { viewModel.playTimeOfDayTrack(track) },
                                onToggleLike = { viewModel.toggleLike(track) },
                            )
                        }
                    }
                }
            }

            if (uiState.frequentlyPlayedTracks.isNotEmpty()) {
                item(key = "home-frequent-header") {
                    HomeSectionHeader(
                        title = "Sering Kamu Putar",
                        subtitle = "Lagu favorit yang sering kamu dengarkan",
                    )
                }

                item(key = "home-frequent-carousel") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(
                            items = uiState.frequentlyPlayedTracks,
                            key = { affinity -> "freq-${affinity.track.id}" },
                        ) { affinity ->
                            HomeTrackCarouselCard(
                                track = affinity.track,
                                badgeText = if (affinity.positivePlayCount > 1) "${affinity.positivePlayCount}x" else null,
                                isLiked = affinity.track.id in uiState.likedTrackIds,
                                onClick = { viewModel.playFrequentTrack(affinity.track) },
                                onToggleLike = { viewModel.toggleLike(affinity.track) },
                            )
                        }
                    }
                }
            }

            if (uiState.recommendedTracks.isNotEmpty() || uiState.isLoadingRecommendations) {
                item(key = "home-recommended-header") {
                    HomeSectionHeader(
                        title = "Mungkin Kamu Suka",
                        subtitle = uiState.recommendedSubtitle
                            ?: "Dipilih dari kebiasaan dengar dan lagu favoritmu",
                    )
                }

                item(key = "home-recommended-carousel") {
                    if (uiState.recommendedTracks.isEmpty() && uiState.isLoadingRecommendations) {
                        PlaylistCarouselSkeleton()
                    } else {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(
                                items = uiState.recommendedTracks,
                                key = { track -> "rec-${track.id}" },
                            ) { track ->
                                HomeTrackCarouselCard(
                                    track = track,
                                    badgeText = null,
                                    isLiked = track.id in uiState.likedTrackIds,
                                    onClick = { viewModel.playRecommendedTrack(track) },
                                    onToggleLike = { viewModel.toggleLike(track) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "home-curated-header") {
                Text(
                    text = "Playlist Pilihan",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
                )
            }

            item(key = "home-curated-carousel") {
                if (uiState.isLoading && uiState.curatedPlaylists.isEmpty()) {
                    PlaylistCarouselSkeleton()
                } else if (uiState.curatedPlaylists.isEmpty()) {
                    Text(
                        text = "Playlist pilihan akan tampil saat koneksi internet tersedia.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(
                            items = uiState.curatedPlaylists,
                            key = { playlist -> playlist.id },
                        ) { playlist ->
                            CuratedPlaylistCard(
                                playlist = playlist,
                                onClick = {
                                    onPlaylistClick(playlist.id, PlaylistSource.REMOTE_JAMENDO)
                                },
                            )
                        }
                    }
                }
            }

            item(key = "home-tracks-header") {
                Text(
                    text = "${uiState.selectedMood.label} Mix",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 6.dp),
                )
            }

            when {
                uiState.isLoading && uiState.tracks.isEmpty() -> {
                    item(key = "home-tracks-skeleton") {
                        TrackListSkeleton()
                    }
                }
                uiState.errorMessage != null && uiState.tracks.isEmpty() -> {
                    item(key = "home-tracks-error") {
                        MoodErrorState(
                            message = uiState.errorMessage.orEmpty(),
                            onRetry = viewModel::refresh,
                        )
                    }
                }
                uiState.tracks.isEmpty() -> {
                    item(key = "home-tracks-empty") {
                        MoodEmptyState(
                            title = "Belum ada lagu ${uiState.selectedMood.label}",
                            subtitle = "Coba pilih suasana lain atau tarik ke bawah untuk memuat ulang.",
                            actionLabel = "Muat Ulang",
                            onAction = viewModel::refresh,
                        )
                    }
                }
                else -> {
                    items(
                        items = uiState.tracks,
                        key = { track -> track.id },
                    ) { track ->
                        TrackRow(
                            track = track,
                            isLiked = track.id in uiState.likedTrackIds,
                            downloadState = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded,
                            onClick = { viewModel.playTrack(track) },
                            onToggleLike = { viewModel.toggleLike(track) },
                            onDownloadClick = { viewModel.downloadOrRemove(track) },
                            onPlayNextClick = { viewModel.playNext(track) },
                            onAddToQueueClick = { viewModel.addToQueue(track) },
                            onStartRadioClick = { viewModel.startTrackRadio(track) },
                            onAddToPlaylistClick = { playlistTargetTrack = track },
                        )
                    }

                    if (uiState.isLoadingMore) {
                        item(key = "home-loading-more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    playlistTargetTrack?.let { target ->
        AddToPlaylistSheet(
            track = target,
            playlists = uiState.userPlaylists,
            onSelectPlaylist = { playlist -> viewModel.addToPlaylist(playlist.id, target) },
            onDismiss = { playlistTargetTrack = null },
        )
    }

    if (showMoodMixerSheet) {
        MoodMixerBottomSheet(
            spec = uiState.moodMixSpec,
            isMixing = uiState.isMixingMood,
            onSelectPrimary = viewModel::updateMoodMixPrimary,
            onSelectSecondary = viewModel::updateMoodMixSecondary,
            onEnergyChange = viewModel::updateMoodMixEnergy,
            onPlayMix = {
                showMoodMixerSheet = false
                viewModel.playCustomMoodMix()
            },
            onDismiss = { showMoodMixerSheet = false },
        )
    }
}

@Composable
private fun MoodMixerCard(
    spec: MoodMixSpec,
    isMixing: Boolean,
    onCustomizeClick: () -> Unit,
    onPlayMixClick: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val surfaceColor = MaterialTheme.colorScheme.surface
    val cardGradient = remember(accent, surfaceColor) {
        Brush.horizontalGradient(
            colors = listOf(
                accent.copy(alpha = 0.16f),
                surfaceColor,
            ),
        )
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = surfaceColor,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cardGradient)
                .clickable(onClick = onCustomizeClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "MOOD Mixer",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = spec.displayTitle(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(onClick = onCustomizeClick) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "Atur MOOD Mixer",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = onPlayMixClick,
                enabled = !isMixing,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                shape = RoundedCornerShape(20.dp),
            ) {
                if (isMixing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Mix")
                }
            }
        }
    }
}

@Composable
private fun MoodMixerBottomSheet(
    spec: MoodMixSpec,
    isMixing: Boolean,
    onSelectPrimary: (MoodCategory) -> Unit,
    onSelectSecondary: (MoodCategory) -> Unit,
    onEnergyChange: (Float) -> Unit,
    onPlayMix: () -> Unit,
    onDismiss: () -> Unit,
) {
    MoodModalBottomSheet(onDismiss = onDismiss) { hideThen ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "MOOD Mixer Kustom",
                style = MaterialTheme.typography.titleMedium,
                color = MoodColors.TextPrimary,
            )
            Text(
                text = "Gabungkan 2 suasana dan atur level energi untuk membuat antrean otomatis anti-artis berulang.",
                style = MaterialTheme.typography.bodySmall,
                color = MoodColors.TextSecondary,
            )

            Text(
                text = "Mood Utama",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(MoodCategory.entries) { mood ->
                    FilterChip(
                        selected = spec.primaryMood == mood,
                        onClick = { onSelectPrimary(mood) },
                        label = { Text(mood.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }

            Text(
                text = "Mood Kedua (Blend)",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(MoodCategory.entries) { mood ->
                    FilterChip(
                        selected = spec.secondaryMood == mood,
                        onClick = { onSelectSecondary(mood) },
                        label = { Text(mood.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Level Energi",
                    style = MaterialTheme.typography.labelLarge,
                    color = MoodColors.TextPrimary,
                )
                Text(
                    text = "${spec.energyLabel()} (${(spec.sanitizedEnergy * 100).toInt()}%)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = spec.sanitizedEnergy,
                onValueChange = onEnergyChange,
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                ),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { hideThen {} },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Tutup")
                }
                Button(
                    onClick = { hideThen(onPlayMix) },
                    enabled = !isMixing,
                    modifier = Modifier.weight(1.4f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Putar Mix")
                }
            }
            EndOfModalBottomSheet()
        }
    }
}

@Composable
private fun HomeSectionHeader(
    title: String,
    subtitle: String,
) {
    Column(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeTrackCarouselCard(
    track: Track,
    badgeText: String?,
    isLiked: Boolean,
    onClick: () -> Unit,
    onToggleLike: () -> Unit,
) {
    val cardShape = RoundedCornerShape(14.dp)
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
        modifier = Modifier
            .width(148.dp)
            .clip(cardShape)
            .clickable(onClick = onClick),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Box(modifier = Modifier.size(128.dp)) {
                TrackArtwork(
                    artworkUrl = track.artworkUrl,
                    contentDescription = "Sampul ${track.title}",
                    fallbackTitle = track.title,
                    sizeDp = 128,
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
                            .background(MoodColors.Background.copy(alpha = 0.62f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = if (isLiked) "Hapus ${track.title} dari disukai" else "Sukai ${track.title}",
                            tint = if (isLiked) semanticColors.likedHeart else MoodColors.TextPrimary,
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
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artistName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
