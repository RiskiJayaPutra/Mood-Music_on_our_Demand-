package com.mood.app.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.MoodChipRow
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow

/** Search screen featuring 400ms debounced track search and mood filter chips. */
@Composable
fun SearchScreen(
    onShowMessage: (String) -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }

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
    LaunchedEffect(shouldLoadMore, uiState.results.size) {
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
            text = "Search",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
        )

        OutlinedTextField(
            value = uiState.query,
            onValueChange = viewModel::onQueryChange,
            placeholder = { Text("Artists, tracks, or vibes") },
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
                            contentDescription = "Clear search query",
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        Spacer(modifier = Modifier.height(12.dp))

        MoodChipRow(
            selectedMood = uiState.selectedMood,
            includeAllOption = true,
            onClearMood = { viewModel.onMoodFilterToggle(null) },
            onMoodSelected = { mood -> viewModel.onMoodFilterToggle(mood) },
        )

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .imePadding(),
        ) {
            when {
                uiState.isLoading && uiState.results.isEmpty() -> {
                    TrackListSkeleton()
                }
                uiState.errorMessage != null && uiState.results.isEmpty() -> {
                    MoodErrorState(
                        message = uiState.errorMessage.orEmpty(),
                        onRetry = viewModel::retry,
                    )
                }
                !uiState.hasSearched && uiState.query.isBlank() && uiState.selectedMood == null -> {
                    MoodEmptyState(
                        title = "Find your next favorite track",
                        subtitle = "Search by song title or artist, or tap a mood chip to explore.",
                        icon = Icons.Rounded.Search,
                    )
                }
                uiState.hasSearched && uiState.results.isEmpty() -> {
                    MoodEmptyState(
                        title = "No matching tracks",
                        subtitle = "Try a different keyword or clear the mood filter.",
                        icon = Icons.Rounded.SearchOff,
                        actionLabel = if (uiState.selectedMood != null) "Clear mood filter" else null,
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
                        items(
                            items = uiState.results,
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
                                onAddToPlaylistClick = { playlistTargetTrack = track },
                            )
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
