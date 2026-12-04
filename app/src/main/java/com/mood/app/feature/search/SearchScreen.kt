package com.mood.app.feature.search

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.data.local.media.LocalAudioPermissionHelper
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.SearchFilterType
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.MoodChipRow
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow

/** Search screen featuring debounced search, category filters (Songs/Playlists/Artists), and recent history. */
@Composable
fun SearchScreen(
    onShowMessage: (String) -> Unit,
    onPlaylistClick: (String, PlaylistSource) -> Unit = { _, _ -> },
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onLocalAudioPermissionResult(granted)
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message ->
            onShowMessage(message)
        }
    }

    val activeResultCount = when (uiState.selectedFilter) {
        SearchFilterType.SONGS -> uiState.results.size
        SearchFilterType.PLAYLISTS -> uiState.playlistResults.size
        SearchFilterType.ARTISTS -> uiState.artistResults.size
        SearchFilterType.LOCAL -> uiState.localResults.size
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            layoutInfo.totalItemsCount > 0 && lastVisible >= layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(shouldLoadMore, activeResultCount, uiState.selectedFilter) {
        if (shouldLoadMore && uiState.hasMore && !uiState.isLoading && !uiState.isLoadingMore) {
            viewModel.loadMore()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        Text(
            text = "Cari",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
        )

        OutlinedTextField(
            value = uiState.query,
            onValueChange = viewModel::onQueryChange,
            placeholder = { Text("Cari lagu, artis, playlist, atau suasana") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                )
            },
            trailingIcon = {
                if (uiState.query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.onQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Hapus kata pencarian",
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    focusManager.clearFocus()
                    viewModel.submitQuery()
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        Spacer(modifier = Modifier.height(10.dp))

        SearchCategoryFilterRow(
            selectedFilter = uiState.selectedFilter,
            onFilterSelected = viewModel::onFilterSelected,
        )

        if (uiState.selectedFilter != SearchFilterType.ARTISTS && uiState.selectedFilter != SearchFilterType.LOCAL) {
            Spacer(modifier = Modifier.height(4.dp))
            MoodChipRow(
                selectedMood = uiState.selectedMood,
                includeAllOption = true,
                onClearMood = { viewModel.onMoodFilterToggle(null) },
                onMoodSelected = { mood -> viewModel.onMoodFilterToggle(mood) },
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .imePadding(),
        ) {
            when {
                uiState.selectedFilter == SearchFilterType.LOCAL && !uiState.hasLocalAudioPermission -> {
                    MoodEmptyState(
                        title = "Izin Audio Diperlukan",
                        subtitle = "Izinkan MOOD membaca file MP3, FLAC, dan M4A di perangkat untuk pencarian lokal.",
                        icon = Icons.Rounded.FolderOpen,
                        actionLabel = "Izinkan Akses Audio",
                        onAction = {
                            audioPermissionLauncher.launch(LocalAudioPermissionHelper.requiredPermission())
                        },
                    )
                }
                uiState.isLoading && !uiState.hasAnyResultsForActiveFilter -> {
                    TrackListSkeleton()
                }
                uiState.errorMessage != null && !uiState.hasAnyResultsForActiveFilter -> {
                    MoodErrorState(
                        message = uiState.errorMessage.orEmpty(),
                        onRetry = viewModel::retry,
                    )
                }
                !uiState.hasSearched && uiState.query.isBlank() && uiState.selectedMood == null -> {
                    SearchDiscoverAndRecentSection(
                        recentSearches = uiState.recentSearches,
                        recommendedTracks = uiState.recommendedTracks,
                        isLoadingRecommendations = uiState.isLoadingRecommendations,
                        likedTrackIds = uiState.likedTrackIds,
                        downloadStates = uiState.downloadStates,
                        contentBottomPadding = contentPadding.calculateBottomPadding() + 24.dp,
                        onSelectQuery = { query ->
                            focusManager.clearFocus()
                            viewModel.selectRecentSearch(query)
                        },
                        onDeleteQuery = viewModel::deleteRecentSearch,
                        onClearAll = viewModel::clearRecentSearches,
                        onPlayTrack = viewModel::playRecommendedTrack,
                        onToggleLike = viewModel::toggleLike,
                        onDownloadClick = viewModel::downloadOrRemove,
                        onPlayNextClick = viewModel::playNext,
                        onAddToQueueClick = viewModel::addToQueue,
                        onAddToPlaylistClick = { track -> playlistTargetTrack = track },
                    )
                }
                uiState.hasSearched && !uiState.hasAnyResultsForActiveFilter -> {
                    MoodEmptyState(
                        title = "Tidak ada ${uiState.selectedFilter.label.lowercase()} yang cocok",
                        subtitle = "Coba kata kunci lain atau ubah filter pencarian.",
                        icon = Icons.Rounded.SearchOff,
                        actionLabel = if (uiState.selectedMood != null) "Hapus filter suasana" else null,
                        onAction = if (uiState.selectedMood != null) {
                            { viewModel.onMoodFilterToggle(null) }
                        } else {
                            null
                        },
                    )
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
                    ) {
                        when (uiState.selectedFilter) {
                            SearchFilterType.SONGS -> {
                                items(
                                    items = uiState.results,
                                    key = { track -> track.id },
                                ) { track ->
                                    TrackRow(
                                        track = track,
                                        isLiked = track.id in uiState.likedTrackIds,
                                        downloadState = uiState.downloadStates[track.id]
                                            ?: DownloadState.NotDownloaded,
                                        onClick = { viewModel.playTrack(track) },
                                        onToggleLike = { viewModel.toggleLike(track) },
                                        onDownloadClick = { viewModel.downloadOrRemove(track) },
                                        onPlayNextClick = { viewModel.playNext(track) },
                                        onAddToQueueClick = { viewModel.addToQueue(track) },
                                        onAddToPlaylistClick = { playlistTargetTrack = track },
                                    )
                                }
                            }
                            SearchFilterType.PLAYLISTS -> {
                                items(
                                    items = uiState.playlistResults,
                                    key = { playlist -> playlist.id },
                                ) { playlist ->
                                    SearchPlaylistRow(
                                        playlist = playlist,
                                        onClick = {
                                            viewModel.recordCurrentQueryIfPresent()
                                            onPlaylistClick(playlist.id, playlist.source)
                                        },
                                    )
                                }
                            }
                            SearchFilterType.ARTISTS -> {
                                items(
                                    items = uiState.artistResults,
                                    key = { artist -> artist.id },
                                ) { artist ->
                                    SearchArtistRow(
                                        artist = artist,
                                        onClick = {
                                            focusManager.clearFocus()
                                            viewModel.selectArtistResult(artist)
                                        },
                                    )
                                }
                            }
                            SearchFilterType.LOCAL -> {
                                items(
                                    items = uiState.localResults,
                                    key = { track -> track.id },
                                ) { track ->
                                    TrackRow(
                                        track = track,
                                        isLiked = track.id in uiState.likedTrackIds,
                                        downloadState = DownloadState.NotDownloaded,
                                        onClick = { viewModel.playLocalTrack(track) },
                                        onToggleLike = { viewModel.toggleLike(track) },
                                        onDownloadClick = {},
                                        onPlayNextClick = { viewModel.playNext(track) },
                                        onAddToQueueClick = { viewModel.addToQueue(track) },
                                        onAddToPlaylistClick = { playlistTargetTrack = track },
                                    )
                                }
                            }
                        }

                        if (uiState.isLoadingMore) {
                            item(key = "search-loading-more") {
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
    }

    playlistTargetTrack?.let { target ->
        AddToPlaylistSheet(
            track = target,
            playlists = uiState.userPlaylists,
            onSelectPlaylist = { playlist -> viewModel.addToPlaylist(playlist.id, target) },
            onDismiss = { playlistTargetTrack = null },
        )
    }
}

@Composable
private fun SearchCategoryFilterRow(
    selectedFilter: SearchFilterType,
    onFilterSelected: (SearchFilterType) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(
            items = SearchFilterType.entries,
            key = { it.name },
        ) { filter ->
            FilterChip(
                selected = filter == selectedFilter,
                onClick = { onFilterSelected(filter) },
                label = { Text(filter.label) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        }
    }
}

@Composable
private fun SearchDiscoverAndRecentSection(
    recentSearches: List<String>,
    recommendedTracks: List<Track>,
    isLoadingRecommendations: Boolean,
    likedTrackIds: Set<String>,
    downloadStates: Map<String, DownloadState>,
    contentBottomPadding: androidx.compose.ui.unit.Dp,
    onSelectQuery: (String) -> Unit,
    onDeleteQuery: (String) -> Unit,
    onClearAll: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onToggleLike: (Track) -> Unit,
    onDownloadClick: (Track) -> Unit,
    onPlayNextClick: (Track) -> Unit,
    onAddToQueueClick: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
) {
    var showConfirmClearHistory by remember { mutableStateOf(false) }

    if (recentSearches.isEmpty() && recommendedTracks.isEmpty() && !isLoadingRecommendations) {
        MoodEmptyState(
            title = "Temukan lagu favorit berikutnya",
            subtitle = "Cari berdasarkan judul lagu, playlist, artis, atau pilih suasana.",
            icon = Icons.Rounded.Search,
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = contentBottomPadding),
    ) {
        if (recentSearches.isNotEmpty()) {
            item(key = "recent-header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Pencarian Terakhir",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(onClick = { showConfirmClearHistory = true }) {
                        Text("Hapus Semua")
                    }
                }
            }

            items(
                items = recentSearches.take(5),
                key = { "recent-${it.lowercase()}" },
            ) { query ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectQuery(query) }
                        .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = query,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onDeleteQuery(query) }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Hapus $query dari riwayat pencarian",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (isLoadingRecommendations || recommendedTracks.isNotEmpty()) {
            item(key = "search-rec-header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
                ) {
                    Text(
                        text = "Rekomendasi Untukmu",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "Pilihan lagu populer dan sesuai seleramu",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (isLoadingRecommendations && recommendedTracks.isEmpty()) {
                item(key = "search-rec-skeleton") {
                    TrackListSkeleton(itemCount = 5)
                }
            } else {
                items(
                    items = recommendedTracks,
                    key = { track -> "search-rec-${track.id}" },
                ) { track ->
                    TrackRow(
                        track = track,
                        isLiked = track.id in likedTrackIds,
                        downloadState = downloadStates[track.id] ?: DownloadState.NotDownloaded,
                        onClick = { onPlayTrack(track) },
                        onToggleLike = { onToggleLike(track) },
                        onDownloadClick = { onDownloadClick(track) },
                        onPlayNextClick = { onPlayNextClick(track) },
                        onAddToQueueClick = { onAddToQueueClick(track) },
                        onAddToPlaylistClick = { onAddToPlaylistClick(track) },
                    )
                }
            }
        }
    }

    if (showConfirmClearHistory) {
        MoodConfirmDialog(
            title = "Hapus Semua Riwayat Pencarian?",
            message = "Seluruh ${recentSearches.size} riwayat pencarian terakhir akan dihapus.",
            confirmLabel = "Hapus Semua",
            isDestructive = true,
            onConfirm = {
                showConfirmClearHistory = false
                onClearAll()
            },
            onDismiss = { showConfirmClearHistory = false },
        )
    }
}

@Composable
private fun SearchPlaylistRow(
    playlist: Playlist,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackArtwork(
            artworkUrl = playlist.artworkUrl,
            contentDescription = "Sampul ${playlist.name}",
            fallbackTitle = playlist.name,
            sizeDp = 56,
            cornerDp = 10,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = listOfNotNull(
                playlist.description.takeIf { it.isNotBlank() },
                playlist.trackCount.takeIf { it > 0 }?.let { "$it lagu" },
            ).joinToString(" • ").ifBlank { "Playlist" }
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SearchArtistRow(
    artist: ArtistSummary,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.size(52.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            if (artist.artworkUrl.isNullOrBlank()) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SubcomposeAsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(artist.artworkUrl)
                        .crossfade(true)
                        .build(),
                    contentDescription = "${artist.name} avatar",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!artist.subtitle.isNullOrBlank()) {
                Text(
                    text = artist.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
