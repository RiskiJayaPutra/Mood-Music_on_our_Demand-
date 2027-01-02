package com.mood.app.feature.artist

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mood.app.R
import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodEntityHeroBackdrop
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.MoodSectionHeader
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.motion.rememberDeterministicArtworkPainter
import com.mood.app.ui.motion.rememberMoodHaptics
import com.mood.app.ui.navigation.LocalShowUndoSnackbar

/**
 * Dedicated Artist Profile screen featuring a circular hero avatar, Play All / Shuffle controls,
 * Top Official Tracks list, and horizontal Albums shelf.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    onBack: () -> Unit,
    onAlbumClick: (albumId: String, albumTitle: String, artistName: String) -> Unit,
    onShowMessage: (String) -> Unit,
    onArtistClick: ((artistName: String, channelId: String?) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: ArtistDetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val showUndoSnackbar = LocalShowUndoSnackbar.current
    val reducedMotion = LocalReducedMotion.current
    val listState = rememberLazyListState()
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }

    val showCollapsedTitle by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 140
        }
    }
    val topBarTitleAlpha by animateFloatAsState(
        targetValue = if (showCollapsedTitle || uiState.detail == null) 1f else 0f,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 180),
        label = "artistTopBarTitleAlpha",
    )

    CollectUiEvents(
        events = viewModel.events,
        onEvent = onShowMessage,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TopAppBar(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(top = contentPadding.calculateTopPadding()),
            windowInsets = WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.artist_back_cd),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            },
            title = {
                Text(
                    text = uiState.artistName,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { alpha = topBarTitleAlpha },
                )
            },
        )

        when {
            uiState.isLoading && uiState.detail == null -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
                ) {
                    item(key = "artist-skeleton") {
                        TrackListSkeleton(itemCount = 6)
                    }
                }
            }
            uiState.errorMessage != null && uiState.detail == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = contentPadding.calculateBottomPadding()),
                    contentAlignment = Alignment.Center,
                ) {
                    MoodErrorState(
                        message = uiState.errorMessage.orEmpty(),
                        onRetry = viewModel::loadArtist,
                    )
                }
            }
            else -> {
                val detail = uiState.detail
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 28.dp),
                ) {
                    if (detail != null) {
                        item(key = "artist-hero") {
                            val unfollowMessage = stringResource(
                                R.string.artist_unfollow_snackbar,
                                detail.artistName,
                            )
                            ArtistHeroHeader(
                                detail = detail,
                                isFollowed = uiState.isFollowed,
                                hasTracks = detail.topTracks.isNotEmpty(),
                                onToggleFollow = {
                                    val wasFollowed = uiState.isFollowed
                                    if (wasFollowed && showUndoSnackbar != null) {
                                        viewModel.toggleFollow(emitUnfollowEvent = false)
                                        showUndoSnackbar(unfollowMessage) {
                                            viewModel.toggleFollow(emitUnfollowEvent = false)
                                        }
                                    } else {
                                        viewModel.toggleFollow()
                                    }
                                },
                                onPlayAll = { viewModel.playAll(shuffle = false) },
                                onShuffle = { viewModel.playAll(shuffle = true) },
                            )
                        }

                        if (detail.topTracks.isNotEmpty()) {
                            item(key = "artist-tracks-header") {
                                MoodSectionHeader(title = stringResource(R.string.artist_top_tracks_title))
                            }
                            itemsIndexed(
                                items = detail.topTracks,
                                key = { _, track -> "artist_track_${track.id}" },
                                contentType = { _, _ -> "artist_track" },
                            ) { index, track ->
                                TrackRow(
                                    track = track,
                                    isLiked = track.id in uiState.likedTrackIds,
                                    downloadState = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded,
                                    isCurrentTrack = track.id == uiState.currentTrackId,
                                    isPlaying = uiState.isPlaying,
                                    onClick = { viewModel.playTrackAt(index) },
                                    onToggleLike = { viewModel.toggleLike(track) },
                                    onDownloadClick = { viewModel.downloadOrRemove(track) },
                                    onPlayNextClick = { viewModel.playNext(track) },
                                    onAddToQueueClick = { viewModel.addToQueue(track) },
                                    onAddToPlaylistClick = { playlistTargetTrack = track },
                                    onOpenAlbumClick = if (track.albumId.isNotBlank()) {
                                        { onAlbumClick(track.albumId, track.albumName.ifBlank { track.title }, track.artistName) }
                                    } else {
                                        null
                                    },
                                )
                            }
                        } else {
                            item(key = "artist-empty-tracks") {
                                MoodEmptyState(
                                    title = stringResource(R.string.artist_empty_tracks_title),
                                    subtitle = stringResource(R.string.artist_empty_tracks_subtitle),
                                    actionLabel = stringResource(R.string.artist_reload_action),
                                    onAction = viewModel::loadArtist,
                                )
                            }
                        }

                        if (detail.albums.isNotEmpty()) {
                            item(key = "artist-albums-header") {
                                MoodSectionHeader(title = stringResource(R.string.artist_albums_section_title))
                            }
                            item(key = "artist-albums-shelf") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(
                                        items = detail.albums,
                                        key = { album -> album.albumId },
                                        contentType = { "artist_album" },
                                    ) { album ->
                                        ArtistAlbumCard(
                                            album = album,
                                            onClick = {
                                                onAlbumClick(
                                                    album.albumId,
                                                    album.title,
                                                    album.artistName.ifBlank { detail.artistName },
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (detail.relatedArtists.isNotEmpty()) {
                            item(key = "artist-related-header") {
                                MoodSectionHeader(title = stringResource(R.string.artist_related_section_title))
                            }
                            item(key = "artist-related-shelf") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(
                                        items = detail.relatedArtists,
                                        key = { related -> "related_${related.id}_${related.name}" },
                                        contentType = { "related_artist" },
                                    ) { related ->
                                        RelatedArtistCard(
                                            artist = related,
                                            onClick = {
                                                onArtistClick?.invoke(
                                                    related.name,
                                                    related.id.takeUnless { it.startsWith("deezer_artist:") }
                                                        ?.takeIf { it.isNotBlank() },
                                                )
                                            },
                                        )
                                    }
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
private fun ArtistHeroHeader(
    detail: ArtistDetail,
    isFollowed: Boolean,
    hasTracks: Boolean,
    onToggleFollow: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
) {
    val haptics = rememberMoodHaptics()
    val reducedMotion = LocalReducedMotion.current
    MoodEntityHeroBackdrop {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ArtistAvatar(
                artistName = detail.artistName,
                avatarUrl = detail.avatarUrl,
                secondaryFallbackUrl = detail.topTracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
                size = 124.dp,
                highRes = true,
            )

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = detail.artistName,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (!detail.subscriberCountText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = detail.subscriberCountText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            AnimatedContent(
                targetState = isFollowed,
                transitionSpec = {
                    val ms = if (reducedMotion) 0 else 180
                    fadeIn(tween(ms)) togetherWith fadeOut(tween(ms))
                },
                label = "ArtistFollowMorph",
            ) { followed ->
                if (followed) {
                    FilledTonalButton(
                        onClick = {
                            haptics.tick()
                            onToggleFollow()
                        },
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.artist_following))
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            haptics.confirm()
                            onToggleFollow()
                        },
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PersonAdd,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.artist_follow))
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            ) {
                Button(
                    onClick = onPlayAll,
                    enabled = hasTracks,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.artist_play_all))
                }
                OutlinedButton(
                    onClick = onShuffle,
                    enabled = hasTracks,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.artist_shuffle))
                }
            }
        }
    }
}

@Composable
private fun RelatedArtistCard(
    artist: ArtistSummary,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(96.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ArtistAvatar(
            artistName = artist.name,
            avatarUrl = artist.artworkUrl,
            size = 74.dp,
            highRes = false,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!artist.subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = artist.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ArtistAlbumCard(
    album: AlbumDetail,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(148.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            TrackArtwork(
                artworkUrl = album.artworkUrl,
                contentDescription = album.title,
                fallbackTitle = album.title,
                sizeDp = 128,
                cornerDp = 10,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = album.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = album.releaseYear?.toString()
                        ?: stringResource(R.string.artist_album_fallback_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
