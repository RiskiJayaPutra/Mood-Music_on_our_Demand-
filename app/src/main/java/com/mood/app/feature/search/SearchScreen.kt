package com.mood.app.feature.search

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.data.local.media.LocalAudioPermissionHelper
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.LyricSearchMatch
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.SearchFilterType
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.MoodChipRow
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.navigation.MoodBackHandler
import kotlinx.coroutines.flow.first

internal const val SEARCH_BAR_SHARED_KEY = "mood_search_bar"

/**
 * Two-state animated Search screen (MOOD v4.0.0):
 * - **Browse Mode**: Sleek 48dp single-line trigger pill (never wraps to 2 lines), 2-column
 *   Mood Browse Grid, and Official-First recommended tracks.
 * - **Active Search Mode**: Smooth `SharedTransitionLayout` (`sharedBounds`) morph into a dedicated
 *   search page with `BasicTextField`, 10-item Search History (tap / fill / delete / clear),
 *   Quick Recommendations, and live 4-tier Official-First + Artist-Intent results.
 */
@Composable
fun SearchScreen(
    onShowMessage: (String) -> Unit,
    onPlaylistClick: (String, PlaylistSource) -> Unit = { _, _ -> },
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    onSearchActiveChanged: (Boolean) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var audioPermissionDeniedOnce by rememberSaveable { mutableStateOf(false) }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            audioPermissionDeniedOnce = true
        }
        viewModel.onLocalAudioPermissionResult(granted)
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.syncLocalAudioPermission()
        onPauseOrDispose {}
    }

    val openAppAudioSettings: () -> Unit = {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
        runCatching { context.startActivity(intent) }
    }

    CollectUiEvents(
        events = viewModel.events,
        onEvent = onShowMessage,
    )

    SearchScreenContent(
        uiState = uiState,
        contentPadding = contentPadding,
        onSearchActiveChanged = onSearchActiveChanged,
        onClearSearchSession = viewModel::clearSearchSession,
        onQueryChange = viewModel::onQueryChange,
        onSubmitQuery = viewModel::submitQuery,
        onFilterSelected = viewModel::onFilterSelected,
        onMoodFilterToggle = viewModel::onMoodFilterToggle,
        onSelectRecentQuery = viewModel::selectRecentSearch,
        onSelectSuggestion = viewModel::selectSuggestion,
        onFillRecentQuery = viewModel::fillQuery,
        onDeleteRecentQuery = viewModel::deleteRecentSearch,
        onClearAllRecent = viewModel::clearRecentSearches,
        onRetry = viewModel::retry,
        onLoadMore = viewModel::loadMore,
        onRequestLocalPermission = {
            if (audioPermissionDeniedOnce) {
                openAppAudioSettings()
            } else {
                audioPermissionLauncher.launch(LocalAudioPermissionHelper.requiredPermission())
            }
        },
        localPermissionActionLabel = if (audioPermissionDeniedOnce) {
            stringResource(R.string.search_open_app_settings)
        } else {
            stringResource(R.string.search_allow_audio_access)
        },
        onPlayTrack = viewModel::playTrack,
        onPlayLyricResult = viewModel::playLyricResult,
        onPlayLocalTrack = viewModel::playLocalTrack,
        onPlayRecommendedTrack = viewModel::playRecommendedTrack,
        onToggleLike = viewModel::toggleLike,
        onDownloadClick = viewModel::downloadOrRemove,
        onPlayNextClick = viewModel::playNext,
        onAddToQueueClick = viewModel::addToQueue,
        onAddToPlaylist = viewModel::addToPlaylist,
        onOpenArtistDetail = onOpenArtistDetail,
        onOpenAlbumDetail = onOpenAlbumDetail,
        onPlaylistClick = { playlist ->
            viewModel.recordCurrentQueryIfPresent()
            onPlaylistClick(playlist.id, playlist.source)
        },
        onArtistClick = { artist ->
            viewModel.recordCurrentQueryIfPresent()
            if (onOpenArtistDetail != null) {
                val channelId = artist.id.takeUnless { it.startsWith("deezer_artist:") }
                onOpenArtistDetail(artist.name, channelId)
            } else {
                viewModel.selectArtistResult(artist)
            }
        },
    )
}

/**
 * ViewModel-free, Hilt-free Search screen content hosting both Browse Mode and Active Search Mode
 * with shared-bounds transitions, pagination detection, and add-to-playlist sheet support.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SearchScreenContent(
    uiState: SearchUiState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    initialSearchActive: Boolean =
        uiState.query.isNotBlank() || uiState.selectedMood != null || uiState.hasSearched,
    onSearchActiveChanged: (Boolean) -> Unit = {},
    onClearSearchSession: () -> Unit = {},
    onQueryChange: (String) -> Unit = {},
    onSubmitQuery: () -> Unit = {},
    onFilterSelected: (SearchFilterType) -> Unit = {},
    onMoodFilterToggle: (MoodCategory?) -> Unit = {},
    onSelectRecentQuery: (String) -> Unit = {},
    onSelectSuggestion: (String) -> Unit = {},
    onFillRecentQuery: (String) -> Unit = {},
    onDeleteRecentQuery: (String) -> Unit = {},
    onClearAllRecent: () -> Unit = {},
    onRetry: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onRequestLocalPermission: () -> Unit = {},
    localPermissionActionLabel: String = stringResource(R.string.search_allow_audio_access),
    onPlayTrack: (Track) -> Unit = {},
    onPlayLyricResult: (LyricSearchMatch) -> Unit = {},
    onPlayLocalTrack: (Track) -> Unit = {},
    onPlayRecommendedTrack: (Track) -> Unit = {},
    onToggleLike: (Track) -> Unit = {},
    onDownloadClick: (Track) -> Unit = {},
    onPlayNextClick: (Track) -> Unit = {},
    onAddToQueueClick: (Track) -> Unit = {},
    onAddToPlaylist: (playlistId: String, track: Track) -> Unit = { _, _ -> },
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    onPlaylistClick: (Playlist) -> Unit = {},
    onArtistClick: (ArtistSummary) -> Unit = {},
) {
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }
    var isSearchActive by rememberSaveable {
        mutableStateOf(initialSearchActive)
    }

    // Automatically enter active search if an external artist search arrived (NowPlaying / Insights)
    LaunchedEffect(uiState.query, uiState.selectedMood, uiState.hasSearched) {
        if (uiState.query.isNotBlank() || uiState.selectedMood != null || uiState.hasSearched) {
            isSearchActive = true
        }
    }

    LaunchedEffect(isSearchActive) {
        onSearchActiveChanged(isSearchActive)
    }

    DisposableEffect(Unit) {
        onDispose {
            onSearchActiveChanged(false)
        }
    }

    val exitActiveSearch: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
        onClearSearchSession()
        isSearchActive = false
    }

    MoodBackHandler(enabled = isSearchActive) {
        exitActiveSearch()
    }

    val activeResultCount = when (uiState.selectedFilter) {
        SearchFilterType.SONGS -> uiState.results.size
        SearchFilterType.LYRICS -> uiState.lyricResults.size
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
            onLoadMore()
        }
    }

    SharedTransitionLayout(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        AnimatedContent(
            targetState = isSearchActive,
            transitionSpec = {
                fadeIn(animationSpec = tween(220)) togetherWith fadeOut(animationSpec = tween(160))
            },
            label = "SearchModeTransition",
        ) { active ->
            if (!active) {
                SearchBrowseModeContent(
                    uiState = uiState,
                    contentPadding = contentPadding,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@AnimatedContent,
                    onOpenSearch = { isSearchActive = true },
                    onSelectMoodTile = { mood ->
                        isSearchActive = true
                        onMoodFilterToggle(mood)
                    },
                    onPlayTrack = onPlayRecommendedTrack,
                    onToggleLike = onToggleLike,
                    onDownloadClick = onDownloadClick,
                    onPlayNextClick = onPlayNextClick,
                    onAddToQueueClick = onAddToQueueClick,
                    onAddToPlaylistClick = { track -> playlistTargetTrack = track },
                    onOpenArtistDetail = onOpenArtistDetail,
                    onOpenAlbumDetail = onOpenAlbumDetail,
                )
            } else {
                SearchActiveModeContent(
                    uiState = uiState,
                    listState = listState,
                    contentPadding = contentPadding,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@AnimatedContent,
                    onBack = exitActiveSearch,
                    onQueryChange = onQueryChange,
                    onSubmitQuery = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onSubmitQuery()
                    },
                    onFilterSelected = onFilterSelected,
                    onMoodFilterToggle = onMoodFilterToggle,
                    onSelectRecentQuery = { query ->
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onSelectRecentQuery(query)
                    },
                    onSelectSuggestion = { suggestion ->
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onSelectSuggestion(suggestion)
                    },
                    onFillRecentQuery = onFillRecentQuery,
                    onDeleteRecentQuery = onDeleteRecentQuery,
                    onClearAllRecent = onClearAllRecent,
                    onRetry = onRetry,
                    onRetryLoadMore = onLoadMore,
                    onRequestLocalPermission = onRequestLocalPermission,
                    localPermissionActionLabel = localPermissionActionLabel,
                    onPlayTrack = onPlayTrack,
                    onPlayLyricResult = onPlayLyricResult,
                    onPlayLocalTrack = onPlayLocalTrack,
                    onPlayRecommendedTrack = onPlayRecommendedTrack,
                    onToggleLike = onToggleLike,
                    onDownloadClick = onDownloadClick,
                    onPlayNextClick = onPlayNextClick,
                    onAddToQueueClick = onAddToQueueClick,
                    onAddToPlaylistClick = { track -> playlistTargetTrack = track },
                    onOpenArtistDetail = onOpenArtistDetail,
                    onOpenAlbumDetail = onOpenAlbumDetail,
                    onPlaylistClick = onPlaylistClick,
                    onArtistClick = { artist ->
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onArtistClick(artist)
                    },
                )
            }
        }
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

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SearchActiveModeContent(
    uiState: SearchUiState,
    listState: LazyListState,
    contentPadding: PaddingValues,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmitQuery: () -> Unit,
    onFilterSelected: (SearchFilterType) -> Unit,
    onMoodFilterToggle: (MoodCategory?) -> Unit,
    onSelectRecentQuery: (String) -> Unit,
    onSelectSuggestion: (String) -> Unit,
    onFillRecentQuery: (String) -> Unit,
    onDeleteRecentQuery: (String) -> Unit,
    onClearAllRecent: () -> Unit,
    onRetry: () -> Unit,
    onRetryLoadMore: () -> Unit = {},
    onRequestLocalPermission: () -> Unit,
    localPermissionActionLabel: String = stringResource(R.string.search_allow_audio_access),
    onPlayTrack: (Track) -> Unit,
    onPlayLyricResult: (LyricSearchMatch) -> Unit,
    onPlayLocalTrack: (Track) -> Unit,
    onPlayRecommendedTrack: (Track) -> Unit,
    onToggleLike: (Track) -> Unit,
    onDownloadClick: (Track) -> Unit,
    onPlayNextClick: (Track) -> Unit,
    onAddToQueueClick: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    onPlaylistClick: (Playlist) -> Unit,
    onArtistClick: (ArtistSummary) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // Focus keyboard AFTER sharedBounds transition finishes so IME never causes morph jank.
    LaunchedEffect(Unit) {
        if (uiState.query.isBlank() && uiState.selectedMood == null && !uiState.hasSearched) {
            snapshotFlow { sharedTransitionScope.isTransitionActive }.first { !it }
            runCatching {
                focusRequester.requestFocus()
                keyboardController?.show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        SearchActiveTopBar(
            query = uiState.query,
            selectedFilter = uiState.selectedFilter,
            focusRequester = focusRequester,
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            onBack = onBack,
            onQueryChange = onQueryChange,
            onSubmitQuery = onSubmitQuery,
        )

        SearchCategoryFilterRow(
            selectedFilter = uiState.selectedFilter,
            onFilterSelected = onFilterSelected,
        )

        // Keep pinned chrome <= 2 tiers once text search results are displayed (unless a mood filter is active).
        AnimatedVisibility(
            visible = uiState.selectedFilter != SearchFilterType.LYRICS &&
                uiState.selectedFilter != SearchFilterType.ARTISTS &&
                uiState.selectedFilter != SearchFilterType.LOCAL &&
                (!uiState.hasSearched || uiState.selectedMood != null),
        ) {
            MoodChipRow(
                selectedMood = uiState.selectedMood,
                includeAllOption = true,
                onClearMood = { onMoodFilterToggle(null) },
                onMoodSelected = { mood -> onMoodFilterToggle(mood) },
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .imePadding(),
        ) {
            val isImeVisible = WindowInsets.ime.asPaddingValues().calculateBottomPadding() > 0.dp
            val activeBottomPadding = if (isImeVisible) {
                8.dp
            } else {
                contentPadding.calculateBottomPadding()
            }
            when {
                uiState.selectedFilter == SearchFilterType.LOCAL && !uiState.hasLocalAudioPermission -> {
                    SearchLocalPermissionEmptyState(
                        actionLabel = localPermissionActionLabel,
                        bottomPadding = activeBottomPadding,
                        onRequestPermission = onRequestLocalPermission,
                    )
                }
                uiState.selectedFilter != SearchFilterType.LOCAL &&
                    uiState.selectedFilter != SearchFilterType.LYRICS &&
                    uiState.query.isNotBlank() &&
                    uiState.searchSuggestions.isNotEmpty() &&
                    (uiState.isLoading || !uiState.hasSearched) -> {
                    LiveAutocompleteSuggestionsSection(
                        suggestions = uiState.searchSuggestions,
                        isLoading = uiState.isLoading,
                        contentBottomPadding = activeBottomPadding + 24.dp,
                        onSelectSuggestion = onSelectSuggestion,
                        onFillSuggestion = onFillRecentQuery,
                    )
                }
                uiState.isLoading && !uiState.hasAnyResultsForActiveFilter -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = activeBottomPadding),
                    ) {
                        TrackListSkeleton()
                    }
                }
                uiState.errorMessage != null && !uiState.hasAnyResultsForActiveFilter -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = activeBottomPadding),
                    ) {
                        MoodErrorState(
                            message = uiState.errorMessage.orEmpty(),
                            onRetry = onRetry,
                        )
                    }
                }
                uiState.selectedFilter == SearchFilterType.LYRICS && uiState.query.isBlank() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = activeBottomPadding),
                    ) {
                        MoodEmptyState(
                            title = stringResource(R.string.search_lyrics_empty_title),
                            subtitle = stringResource(R.string.search_lyrics_empty_subtitle),
                            icon = Icons.Rounded.Lyrics,
                        )
                    }
                }
                !uiState.hasSearched && uiState.query.isBlank() && uiState.selectedMood == null -> {
                    SearchHistoryAndQuickRecSection(
                        recentSearches = uiState.recentSearches,
                        recommendedTracks = uiState.recommendedTracks,
                        isLoadingRecommendations = uiState.isLoadingRecommendations,
                        likedTrackIds = uiState.likedTrackIds,
                        downloadStates = uiState.downloadStates,
                        contentBottomPadding = activeBottomPadding + 24.dp,
                        onSelectQuery = onSelectRecentQuery,
                        onFillQuery = onFillRecentQuery,
                        onDeleteQuery = onDeleteRecentQuery,
                        onClearAll = onClearAllRecent,
                        onPlayTrack = onPlayRecommendedTrack,
                        onToggleLike = onToggleLike,
                        onDownloadClick = onDownloadClick,
                        onPlayNextClick = onPlayNextClick,
                        onAddToQueueClick = onAddToQueueClick,
                        onAddToPlaylistClick = onAddToPlaylistClick,
                        onOpenArtistDetail = onOpenArtistDetail,
                        onOpenAlbumDetail = onOpenAlbumDetail,
                    )
                }
                uiState.hasSearched && !uiState.hasAnyResultsForActiveFilter -> {
                    val canClearMood = uiState.selectedMood != null &&
                        uiState.selectedFilter != SearchFilterType.LYRICS
                    val typoSuggestion = uiState.didYouMeanSuggestion
                        ?.takeIf { uiState.selectedFilter == SearchFilterType.SONGS }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = activeBottomPadding),
                    ) {
                        MoodEmptyState(
                            title = stringResource(
                                R.string.search_no_results_title,
                                uiState.selectedFilter.label.lowercase(),
                            ),
                            subtitle = if (typoSuggestion != null) {
                                stringResource(R.string.search_no_results_did_you_mean, typoSuggestion)
                            } else if (uiState.selectedFilter == SearchFilterType.LYRICS) {
                                stringResource(R.string.search_no_results_lyrics_subtitle)
                            } else {
                                stringResource(R.string.search_no_results_subtitle)
                            },
                            icon = Icons.Rounded.SearchOff,
                            actionLabel = when {
                                typoSuggestion != null -> stringResource(
                                    R.string.search_action_search_query,
                                    typoSuggestion,
                                )
                                canClearMood -> stringResource(R.string.search_action_clear_mood_filter)
                                else -> null
                            },
                            onAction = when {
                                typoSuggestion != null -> {
                                    { onSelectSuggestion(typoSuggestion) }
                                }
                                canClearMood -> {
                                    { onMoodFilterToggle(null) }
                                }
                                else -> null
                            },
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = activeBottomPadding + 24.dp),
                    ) {
                        val didYouMean = uiState.didYouMeanSuggestion
                        if (uiState.selectedFilter == SearchFilterType.SONGS && !didYouMean.isNullOrBlank()) {
                            item(key = "did-you-mean-banner", contentType = "did-you-mean") {
                                DidYouMeanBanner(
                                    suggestion = didYouMean,
                                    onClick = { onSelectSuggestion(didYouMean) },
                                )
                            }
                        }
                        if (uiState.selectedFilter != SearchFilterType.LOCAL &&
                            uiState.selectedFilter != SearchFilterType.LYRICS &&
                            uiState.query.isNotBlank() &&
                            uiState.searchSuggestions.isNotEmpty()
                        ) {
                            item(key = "live-suggestion-chips", contentType = "suggestion-chips") {
                                LiveSuggestionChipStrip(
                                    suggestions = uiState.searchSuggestions,
                                    onSelectSuggestion = onSelectSuggestion,
                                )
                            }
                        }

                        when (uiState.selectedFilter) {
                            SearchFilterType.SONGS -> {
                                val topArtist = uiState.topArtistResult
                                if (topArtist != null) {
                                    item(
                                        key = "top-artist-${topArtist.id}",
                                        contentType = "top-artist",
                                    ) {
                                        SearchTopArtistCard(
                                            artist = topArtist,
                                            onClick = { onArtistClick(topArtist) },
                                            modifier = Modifier.animateItem(),
                                        )
                                    }
                                }
                                items(
                                    items = uiState.results,
                                    key = { track -> track.id },
                                    contentType = { "song" },
                                ) { track ->
                                    val matchedSnippet = uiState.lyricSnippetsByTrackId[track.id]
                                    Column(modifier = Modifier.animateItem()) {
                                        TrackRow(
                                            track = track,
                                            isLiked = track.id in uiState.likedTrackIds,
                                            downloadState = uiState.downloadStates[track.id]
                                                ?: DownloadState.NotDownloaded,
                                            onClick = { onPlayTrack(track) },
                                            onToggleLike = { onToggleLike(track) },
                                            onDownloadClick = { onDownloadClick(track) },
                                            onPlayNextClick = { onPlayNextClick(track) },
                                            onAddToQueueClick = { onAddToQueueClick(track) },
                                            onAddToPlaylistClick = { onAddToPlaylistClick(track) },
                                            onOpenArtistClick = trackArtistAction(track, onOpenArtistDetail),
                                            onOpenAlbumClick = trackAlbumAction(track, onOpenAlbumDetail),
                                        )
                                        if (!matchedSnippet.isNullOrBlank()) {
                                            LyricSnippetQuotePill(
                                                snippet = matchedSnippet,
                                                onClick = { onPlayTrack(track) },
                                            )
                                        }
                                    }
                                }
                            }
                            SearchFilterType.LYRICS -> {
                                items(
                                    items = uiState.lyricResults,
                                    key = { match -> "lyric-${match.track.id}" },
                                    contentType = { "lyric-song" },
                                ) { match ->
                                    val track = match.track
                                    val matchedSnippet = match.matchedSnippet
                                        ?: uiState.lyricSnippetsByTrackId[track.id]
                                    Column(modifier = Modifier.animateItem()) {
                                        TrackRow(
                                            track = track,
                                            isLiked = track.id in uiState.likedTrackIds,
                                            downloadState = uiState.downloadStates[track.id]
                                                ?: DownloadState.NotDownloaded,
                                            onClick = { onPlayLyricResult(match) },
                                            onToggleLike = { onToggleLike(track) },
                                            onDownloadClick = { onDownloadClick(track) },
                                            onPlayNextClick = { onPlayNextClick(track) },
                                            onAddToQueueClick = { onAddToQueueClick(track) },
                                            onAddToPlaylistClick = { onAddToPlaylistClick(track) },
                                            onOpenArtistClick = trackArtistAction(track, onOpenArtistDetail),
                                            onOpenAlbumClick = trackAlbumAction(track, onOpenAlbumDetail),
                                        )
                                        if (!matchedSnippet.isNullOrBlank()) {
                                            LyricSnippetQuotePill(
                                                snippet = matchedSnippet,
                                                onClick = { onPlayLyricResult(match) },
                                            )
                                        }
                                    }
                                }
                            }
                            SearchFilterType.PLAYLISTS -> {
                                items(
                                    items = uiState.playlistResults,
                                    key = { playlist -> playlist.id },
                                    contentType = { "playlist" },
                                ) { playlist ->
                                    SearchPlaylistRow(
                                        playlist = playlist,
                                        onClick = { onPlaylistClick(playlist) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                            SearchFilterType.ARTISTS -> {
                                items(
                                    items = uiState.artistResults,
                                    key = { artist -> artist.id },
                                    contentType = { "artist" },
                                ) { artist ->
                                    SearchArtistRow(
                                        artist = artist,
                                        onClick = { onArtistClick(artist) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                            SearchFilterType.LOCAL -> {
                                items(
                                    items = uiState.localResults,
                                    key = { track -> track.id },
                                    contentType = { "local" },
                                ) { track ->
                                    TrackRow(
                                        track = track,
                                        isLiked = track.id in uiState.likedTrackIds,
                                        downloadState = DownloadState.NotDownloaded,
                                        onClick = { onPlayLocalTrack(track) },
                                        onToggleLike = { onToggleLike(track) },
                                        onDownloadClick = {},
                                        onPlayNextClick = { onPlayNextClick(track) },
                                        onAddToQueueClick = { onAddToQueueClick(track) },
                                        onAddToPlaylistClick = { onAddToPlaylistClick(track) },
                                        onOpenArtistClick = trackArtistAction(track, onOpenArtistDetail),
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }

                        if (uiState.isLoadingMore) {
                            item(key = "search-loading-more", contentType = "loading-more") {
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
                            item(key = "search-load-more-retry", contentType = "loading-more-error") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.search_load_more_error),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    TextButton(onClick = onRetryLoadMore) {
                                        Text(stringResource(R.string.action_retry))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
