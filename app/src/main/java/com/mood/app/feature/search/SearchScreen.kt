package com.mood.app.feature.search

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.mood.app.ui.navigation.MoodBackHandler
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
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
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
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.MoodChipRow
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.theme.MoodTestTags
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.motion.MoodMotion
import com.mood.app.ui.motion.pressScale
import com.mood.app.ui.motion.rememberDeterministicArtworkPainter
import com.mood.app.ui.theme.accentColor
import kotlinx.coroutines.flow.first

private const val SEARCH_BAR_SHARED_KEY = "mood_search_bar"

/**
 * Two-state animated Search screen (MOOD v4.0.0):
 * - **Browse Mode**: Sleek 48dp single-line trigger pill (never wraps to 2 lines), 2-column
 *   Mood Browse Grid, and Official-First recommended tracks.
 * - **Active Search Mode**: Smooth `SharedTransitionLayout` (`sharedBounds`) morph into a dedicated
 *   search page with `BasicTextField`, 10-item Search History (tap / fill / delete / clear),
 *   Quick Recommendations, and live 4-tier Official-First + Artist-Intent results.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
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
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }
    var isSearchActive by rememberSaveable {
        mutableStateOf(
            uiState.query.isNotBlank() || uiState.selectedMood != null || uiState.hasSearched,
        )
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
        viewModel.clearSearchSession()
        isSearchActive = false
    }

    MoodBackHandler(enabled = isSearchActive) {
        exitActiveSearch()
    }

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
            viewModel.loadMore()
        }
    }

    SharedTransitionLayout(
        modifier = Modifier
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
                        viewModel.onMoodFilterToggle(mood)
                    },
                    onPlayTrack = viewModel::playRecommendedTrack,
                    onToggleLike = viewModel::toggleLike,
                    onDownloadClick = viewModel::downloadOrRemove,
                    onPlayNextClick = viewModel::playNext,
                    onAddToQueueClick = viewModel::addToQueue,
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
                    onQueryChange = viewModel::onQueryChange,
                    onSubmitQuery = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        viewModel.submitQuery()
                    },
                    onFilterSelected = viewModel::onFilterSelected,
                    onMoodFilterToggle = viewModel::onMoodFilterToggle,
                    onSelectRecentQuery = { query ->
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        viewModel.selectRecentSearch(query)
                    },
                    onSelectSuggestion = { suggestion ->
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        viewModel.selectSuggestion(suggestion)
                    },
                    onFillRecentQuery = viewModel::fillQuery,
                    onDeleteRecentQuery = viewModel::deleteRecentSearch,
                    onClearAllRecent = viewModel::clearRecentSearches,
                    onRetry = viewModel::retry,
                    onRetryLoadMore = viewModel::loadMore,
                    onRequestLocalPermission = {
                        if (audioPermissionDeniedOnce) {
                            openAppAudioSettings()
                        } else {
                            audioPermissionLauncher.launch(LocalAudioPermissionHelper.requiredPermission())
                        }
                    },
                    localPermissionActionLabel = if (audioPermissionDeniedOnce) {
                        "Buka Pengaturan Aplikasi"
                    } else {
                        "Izinkan Akses Audio"
                    },
                    onPlayTrack = viewModel::playTrack,
                    onPlayLyricResult = viewModel::playLyricResult,
                    onPlayLocalTrack = viewModel::playLocalTrack,
                    onPlayRecommendedTrack = viewModel::playRecommendedTrack,
                    onToggleLike = viewModel::toggleLike,
                    onDownloadClick = viewModel::downloadOrRemove,
                    onPlayNextClick = viewModel::playNext,
                    onAddToQueueClick = viewModel::addToQueue,
                    onAddToPlaylistClick = { track -> playlistTargetTrack = track },
                    onOpenArtistDetail = onOpenArtistDetail,
                    onOpenAlbumDetail = onOpenAlbumDetail,
                    onPlaylistClick = { playlist ->
                        viewModel.recordCurrentQueryIfPresent()
                        onPlaylistClick(playlist.id, playlist.source)
                    },
                    onArtistClick = { artist ->
                        focusManager.clearFocus()
                        keyboardController?.hide()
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

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SearchBrowseModeContent(
    uiState: SearchUiState,
    contentPadding: PaddingValues,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    onOpenSearch: () -> Unit,
    onSelectMoodTile: (MoodCategory) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onToggleLike: (Track) -> Unit,
    onDownloadClick: (Track) -> Unit,
    onPlayNextClick: (Track) -> Unit,
    onAddToQueueClick: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
) {
    val pillShape = RoundedCornerShape(24.dp)
    val pillInteraction = remember { MutableInteractionSource() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
    ) {
        item(key = "browse-header", contentType = "browse-header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Text(
                    text = "Cari",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 16.dp, bottom = 12.dp),
                )

                with(sharedTransitionScope) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(MoodTestTags.SEARCH_ENTRY_PILL)
                            .sharedBounds(
                                sharedContentState = rememberSharedContentState(key = SEARCH_BAR_SHARED_KEY),
                                animatedVisibilityScope = animatedVisibilityScope,
                                boundsTransform = MoodMotion.SpatialBoundsTransform,
                                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                            )
                            .pressScale(interactionSource = pillInteraction, pressedScale = 0.98f)
                            .clip(pillShape)
                            .clickable(
                                interactionSource = pillInteraction,
                                indication = LocalIndication.current,
                                onClick = onOpenSearch,
                            ),
                        shape = pillShape,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Cari lagu, artis, atau lirik...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        item(key = "browse-mood-grid", contentType = "mood-grid") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Jelajahi Suasana",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
                val gridColumns = LocalWindowWidthClass.current.browseGridColumns
                MoodCategory.entries.chunked(gridColumns).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowItems.forEach { mood ->
                            MoodBrowseTile(
                                mood = mood,
                                onClick = { onSelectMoodTile(mood) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat((gridColumns - rowItems.size).coerceAtLeast(0)) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (uiState.isLoadingRecommendations || uiState.recommendedTracks.isNotEmpty()) {
            item(key = "browse-rec-header", contentType = "section-header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
                ) {
                    Text(
                        text = "Rekomendasi Resmi Untukmu",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "Lagu pilihan dari channel resmi sesuai seleramu",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (uiState.isLoadingRecommendations && uiState.recommendedTracks.isEmpty()) {
                item(key = "browse-rec-skeleton", contentType = "skeleton") {
                    TrackListSkeleton(itemCount = 5)
                }
            } else {
                items(
                    items = uiState.recommendedTracks,
                    key = { track -> "browse-rec-${track.id}" },
                    contentType = { "track-row" },
                ) { track ->
                    TrackRow(
                        track = track,
                        isLiked = track.id in uiState.likedTrackIds,
                        downloadState = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded,
                        onClick = { onPlayTrack(track) },
                        onToggleLike = { onToggleLike(track) },
                        onDownloadClick = { onDownloadClick(track) },
                        onPlayNextClick = { onPlayNextClick(track) },
                        onAddToQueueClick = { onAddToQueueClick(track) },
                        onAddToPlaylistClick = { onAddToPlaylistClick(track) },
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
            }
        }
    }
}

@Composable
private fun MoodBrowseTile(
    mood: MoodCategory,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val accent = mood.accentColor()
    val startColor = lerp(MaterialTheme.colorScheme.surface, accent, 0.34f)
    val endColor = lerp(MaterialTheme.colorScheme.surfaceVariant, accent, 0.14f)
    val icon = moodTileIcon(mood)

    Box(
        modifier = modifier
            .heightIn(min = 72.dp)
            .pressScale(interactionSource = interactionSource, pressedScale = 0.96f)
            .clip(shape)
            .background(Brush.linearGradient(colors = listOf(startColor, endColor)))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent.copy(alpha = 0.28f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(44.dp)
                .graphicsLayer {
                    rotationZ = 18f
                    translationX = 6.dp.toPx()
                    translationY = 6.dp.toPx()
                },
        )
        Text(
            text = mood.label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 14.dp, end = 44.dp),
        )
    }
}

private fun moodTileIcon(mood: MoodCategory): ImageVector = when (mood) {
    MoodCategory.CHILL -> Icons.Rounded.Headphones
    MoodCategory.FOCUS -> Icons.Rounded.AutoAwesome
    MoodCategory.HAPPY -> Icons.Rounded.WbSunny
    MoodCategory.SAD -> Icons.Rounded.Nightlight
    MoodCategory.ENERGETIC -> Icons.Rounded.Bolt
    MoodCategory.ROMANTIC -> Icons.Rounded.Favorite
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
    localPermissionActionLabel: String = "Izinkan Akses Audio",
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
    val pillShape = RoundedCornerShape(24.dp)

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
        // Sleek 48dp single-line active search bar (BasicTextField, zero 2-line wrap!)
        with(sharedTransitionScope) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .heightIn(min = 48.dp)
                    .sharedBounds(
                        sharedContentState = rememberSharedContentState(key = SEARCH_BAR_SHARED_KEY),
                        animatedVisibilityScope = animatedVisibilityScope,
                        boundsTransform = MoodMotion.SpatialBoundsTransform,
                        resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                    ),
                shape = pillShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Kembali dari pencarian",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = uiState.query,
                            onValueChange = onQueryChange,
                            singleLine = true,
                            maxLines = 1,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onSubmitQuery() }),
                            decorationBox = { innerTextField ->
                                if (uiState.query.isEmpty()) {
                                    Text(
                                        text = if (uiState.selectedFilter == SearchFilterType.LYRICS) {
                                            "Ketik penggalan lirik lagu..."
                                        } else {
                                            "Cari lagu, artis, atau lirik..."
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                innerTextField()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .testTag(MoodTestTags.SEARCH_INPUT_FIELD)
                                .semantics { contentDescription = "Kolom pencarian" },
                        )
                    }

                    AnimatedVisibility(
                        visible = uiState.query.isNotEmpty(),
                        enter = scaleIn(tween(150)) + fadeIn(tween(150)),
                        exit = scaleOut(tween(120)) + fadeOut(tween(120)),
                    ) {
                        IconButton(
                            onClick = { onQueryChange("") },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Hapus kata pencarian",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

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
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = activeBottomPadding),
                    ) {
                        MoodEmptyState(
                            title = "Izin Audio Diperlukan",
                            subtitle = "Izinkan MOOD membaca file MP3, FLAC, dan M4A di perangkat untuk pencarian lokal.",
                            icon = Icons.Rounded.FolderOpen,
                            actionLabel = localPermissionActionLabel,
                            onAction = onRequestLocalPermission,
                        )
                    }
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
                            title = "Cari Lagu dari Lirik",
                            subtitle = "Ketik penggalan lirik yang kamu ingat (contoh: \"kukira kita akan bersama\") untuk menemukan lagu resminya.",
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
                            title = "Tidak ada ${uiState.selectedFilter.label.lowercase()} yang cocok",
                            subtitle = if (typoSuggestion != null) {
                                "Mungkin maksudmu \"$typoSuggestion\"?"
                            } else if (uiState.selectedFilter == SearchFilterType.LYRICS) {
                                "Coba ketik penggalan lirik yang sedikit lebih panjang atau berbeda."
                            } else {
                                "Coba kata kunci lain atau ubah filter pencarian."
                            },
                            icon = Icons.Rounded.SearchOff,
                            actionLabel = when {
                                typoSuggestion != null -> "Cari \"$typoSuggestion\""
                                canClearMood -> "Hapus filter suasana"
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
                                            onOpenArtistClick = onOpenArtistDetail?.takeIf {
                                                track.artistName.isNotBlank() &&
                                                    !track.artistName.equals("Unknown Artist", ignoreCase = true)
                                            }?.let { open -> { open(track.artistName, track.channelId) } },
                                            onOpenAlbumClick = onOpenAlbumDetail?.takeIf { track.albumId.isNotBlank() }
                                                ?.let { open ->
                                                    { open(track.albumId, track.albumName.ifBlank { track.title }, track.artistName) }
                                                },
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
                                            onOpenArtistClick = onOpenArtistDetail?.takeIf {
                                                track.artistName.isNotBlank() &&
                                                    !track.artistName.equals("Unknown Artist", ignoreCase = true)
                                            }?.let { open -> { open(track.artistName, track.channelId) } },
                                            onOpenAlbumClick = onOpenAlbumDetail?.takeIf { track.albumId.isNotBlank() }
                                                ?.let { open ->
                                                    { open(track.albumId, track.albumName.ifBlank { track.title }, track.artistName) }
                                                },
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
                                        onOpenArtistClick = onOpenArtistDetail?.takeIf {
                                            track.artistName.isNotBlank() &&
                                                !track.artistName.equals("Unknown Artist", ignoreCase = true)
                                        }?.let { open -> { open(track.artistName, track.channelId) } },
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
                                        text = "Gagal memuat hasil lainnya",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    TextButton(onClick = onRetryLoadMore) {
                                        Text("Coba Lagi")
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

@Composable
private fun LiveAutocompleteSuggestionsSection(
    suggestions: List<String>,
    isLoading: Boolean,
    contentBottomPadding: Dp,
    onSelectSuggestion: (String) -> Unit,
    onFillSuggestion: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surface,
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = contentBottomPadding),
        ) {
            items(
                items = suggestions,
                key = { suggestion -> "suggestion-${suggestion.lowercase()}" },
                contentType = { "suggestion-row" },
            ) { suggestion ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem()
                        .clickable { onSelectSuggestion(suggestion) }
                        .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = suggestion,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onFillSuggestion(suggestion) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NorthWest,
                            contentDescription = "Isi $suggestion ke kolom cari",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveSuggestionChipStrip(
    suggestions: List<String>,
    onSelectSuggestion: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        suggestions.take(6).forEach { suggestion ->
            SuggestionChip(
                onClick = { onSelectSuggestion(suggestion) },
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = {
                    Text(
                        text = suggestion,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = SuggestionChipDefaults.suggestionChipColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    labelColor = MaterialTheme.colorScheme.onSurface,
                    iconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

@Composable
private fun SearchCategoryFilterRow(
    selectedFilter: SearchFilterType,
    onFilterSelected: (SearchFilterType) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SearchFilterType.entries.forEach { filter ->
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
private fun SearchHistoryAndQuickRecSection(
    recentSearches: List<String>,
    recommendedTracks: List<Track>,
    isLoadingRecommendations: Boolean,
    likedTrackIds: Set<String>,
    downloadStates: Map<String, DownloadState>,
    contentBottomPadding: Dp,
    onSelectQuery: (String) -> Unit,
    onFillQuery: (String) -> Unit,
    onDeleteQuery: (String) -> Unit,
    onClearAll: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onToggleLike: (Track) -> Unit,
    onDownloadClick: (Track) -> Unit,
    onPlayNextClick: (Track) -> Unit,
    onAddToQueueClick: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
) {
    var showConfirmClearHistory by remember { mutableStateOf(false) }

    if (recentSearches.isEmpty() && recommendedTracks.isEmpty() && !isLoadingRecommendations) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = contentBottomPadding),
        ) {
            MoodEmptyState(
                title = "Temukan lagu favorit berikutnya",
                subtitle = "Ketik judul lagu, artis, atau cover spesifik yang kamu cari.",
                icon = Icons.Rounded.Search,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = contentBottomPadding),
    ) {
        if (recentSearches.isNotEmpty()) {
            item(key = "recent-header", contentType = "recent-header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Riwayat Pencarian",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(onClick = { showConfirmClearHistory = true }) {
                        Text("Hapus Semua")
                    }
                }
            }

            items(
                items = recentSearches.take(10),
                key = { "recent-${it.lowercase()}" },
                contentType = { "recent-row" },
            ) { query ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem()
                        .clickable { onSelectQuery(query) }
                        .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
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
                    IconButton(
                        onClick = { onFillQuery(query) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NorthWest,
                            contentDescription = "Isi ulang $query ke kolom cari",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { onDeleteQuery(query) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Hapus $query dari riwayat pencarian",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (isLoadingRecommendations || recommendedTracks.isNotEmpty()) {
            item(key = "search-rec-header", contentType = "section-header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                ) {
                    Text(
                        text = "Rekomendasi Cepat",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "Pilihan lagu resmi populer dan sesuai seleramu",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (isLoadingRecommendations && recommendedTracks.isEmpty()) {
                item(key = "search-rec-skeleton", contentType = "skeleton") {
                    TrackListSkeleton(itemCount = 5)
                }
            } else {
                items(
                    items = recommendedTracks,
                    key = { track -> "search-rec-${track.id}" },
                    contentType = { "track-row" },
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
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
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
private fun SearchTopArtistCard(
    artist: ArtistSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ArtistAvatar(
                artistName = artist.name,
                avatarUrl = artist.artworkUrl,
                size = 58.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "ARTIS",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = artist.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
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
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Buka profil ${artist.name}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SearchArtistRow(
    artist: ArtistSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtistAvatar(
            artistName = artist.name,
            avatarUrl = artist.artworkUrl,
            size = 52.dp,
        )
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
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = "Buka profil ${artist.name}",
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun DidYouMeanBanner(
    suggestion: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Mungkin maksudmu: ",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = suggestion,
                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LyricSnippetQuotePill(
    snippet: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cleanSnippet = remember(snippet) {
        snippet.replace("\n", " / ").trim()
    }
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 80.dp, end = 16.dp, bottom = 8.dp),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f),
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.30f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "\u201C$cleanSnippet\u201D",
                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
