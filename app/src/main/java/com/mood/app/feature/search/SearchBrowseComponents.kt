package com.mood.app.feature.search

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.motion.MoodMotion
import com.mood.app.ui.motion.pressScale
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.theme.MoodTestTags
import com.mood.app.ui.theme.accentColor

/**
 * Stateless, ViewModel-free browse mode UI for Search (entry pill, Mood Browse Grid, and
 * Official-First recommendations) suitable for direct Compose UI testing without Hilt.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SearchBrowseContent(
    uiState: SearchUiState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    onOpenSearch: () -> Unit = {},
    onSelectMoodTile: (MoodCategory) -> Unit = {},
    onPlayTrack: (Track) -> Unit = {},
    onToggleLike: (Track) -> Unit = {},
    onDownloadClick: (Track) -> Unit = {},
    onPlayNextClick: (Track) -> Unit = {},
    onAddToQueueClick: (Track) -> Unit = {},
    onAddToPlaylistClick: (Track) -> Unit = {},
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
) {
    SearchBrowseModeContent(
        uiState = uiState,
        contentPadding = contentPadding,
        sharedTransitionScope = null,
        animatedVisibilityScope = null,
        onOpenSearch = onOpenSearch,
        onSelectMoodTile = onSelectMoodTile,
        onPlayTrack = onPlayTrack,
        onToggleLike = onToggleLike,
        onDownloadClick = onDownloadClick,
        onPlayNextClick = onPlayNextClick,
        onAddToQueueClick = onAddToQueueClick,
        onAddToPlaylistClick = onAddToPlaylistClick,
        onOpenArtistDetail = onOpenArtistDetail,
        onOpenAlbumDetail = onOpenAlbumDetail,
        modifier = modifier,
    )
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun SearchBrowseModeContent(
    uiState: SearchUiState,
    contentPadding: PaddingValues,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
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
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(24.dp)
    val pillInteraction = remember { MutableInteractionSource() }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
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
                    text = stringResource(R.string.nav_search),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 16.dp, bottom = 12.dp),
                )

                val sharedBoundsModifier = if (
                    sharedTransitionScope != null && animatedVisibilityScope != null
                ) {
                    with(sharedTransitionScope) {
                        Modifier.sharedBounds(
                            sharedContentState = rememberSharedContentState(key = SEARCH_BAR_SHARED_KEY),
                            animatedVisibilityScope = animatedVisibilityScope,
                            boundsTransform = MoodMotion.SpatialBoundsTransform,
                            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                        )
                    }
                } else {
                    Modifier
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(MoodTestTags.SEARCH_ENTRY_PILL)
                        .then(sharedBoundsModifier)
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
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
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
                            text = stringResource(R.string.search_placeholder),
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

        item(key = "browse-mood-grid", contentType = "mood-grid") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.search_browse_moods_title),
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
                        text = stringResource(R.string.search_browse_rec_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.search_browse_rec_subtitle),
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
                        onOpenArtistClick = trackArtistAction(track, onOpenArtistDetail),
                        onOpenAlbumClick = trackAlbumAction(track, onOpenAlbumDetail),
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
internal fun MoodBrowseTile(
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

internal fun moodTileIcon(mood: MoodCategory): ImageVector = when (mood) {
    MoodCategory.CHILL -> Icons.Rounded.Headphones
    MoodCategory.FOCUS -> Icons.Rounded.CenterFocusStrong
    MoodCategory.HAPPY -> Icons.Rounded.WbSunny
    MoodCategory.SAD -> Icons.Rounded.Nightlight
    MoodCategory.ENERGETIC -> Icons.Rounded.Bolt
    MoodCategory.ROMANTIC -> Icons.Rounded.Favorite
}

@Composable
internal fun SearchHistoryAndQuickRecSection(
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
                title = stringResource(R.string.search_history_empty_title),
                subtitle = stringResource(R.string.search_history_empty_subtitle),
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
                        text = stringResource(R.string.search_recent_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(onClick = { showConfirmClearHistory = true }) {
                        Text(stringResource(R.string.search_clear_all))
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
                            contentDescription = stringResource(R.string.search_refill_query_cd, query),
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
                            contentDescription = stringResource(R.string.search_delete_recent_cd, query),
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
                        text = stringResource(R.string.search_quick_rec_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = stringResource(R.string.search_quick_rec_subtitle),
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
                        onOpenArtistClick = trackArtistAction(track, onOpenArtistDetail),
                        onOpenAlbumClick = trackAlbumAction(track, onOpenAlbumDetail),
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }

    if (showConfirmClearHistory) {
        MoodConfirmDialog(
            title = stringResource(R.string.search_clear_history_dialog_title),
            message = stringResource(R.string.search_clear_history_dialog_message, recentSearches.size),
            confirmLabel = stringResource(R.string.search_clear_all),
            isDestructive = true,
            onConfirm = {
                showConfirmClearHistory = false
                onClearAll()
            },
            onDismiss = { showConfirmClearHistory = false },
        )
    }
}

internal fun trackArtistAction(
    track: Track,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)?,
): (() -> Unit)? = onOpenArtistDetail?.takeIf {
    track.artistName.isNotBlank() &&
        !track.artistName.equals("Unknown Artist", ignoreCase = true)
}?.let { open -> { open(track.artistName, track.channelId) } }

internal fun trackAlbumAction(
    track: Track,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)?,
): (() -> Unit)? = onOpenAlbumDetail?.takeIf { track.albumId.isNotBlank() }?.let { open ->
    { open(track.albumId, track.albumName.ifBlank { track.title }, track.artistName) }
}
