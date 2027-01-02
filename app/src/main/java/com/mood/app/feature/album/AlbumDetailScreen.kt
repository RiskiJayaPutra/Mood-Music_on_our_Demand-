package com.mood.app.feature.album

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.domain.model.AlbumDetail
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodEntityHeroBackdrop
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.motion.LocalReducedMotion

/**
 * Dedicated Album Detail screen with square cover hero, Play All / Shuffle controls,
 * and numbered album tracklist.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    onBack: () -> Unit,
    onArtistClick: (artistName: String, channelId: String?) -> Unit,
    onShowMessage: (String) -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: AlbumDetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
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
        label = "albumTopBarTitleAlpha",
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
                        contentDescription = stringResource(R.string.album_back_cd),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            },
            title = {
                Text(
                    text = uiState.albumTitle,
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
                    item(key = "album-skeleton") {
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
                        onRetry = viewModel::loadAlbum,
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
                        item(key = "album-hero") {
                            AlbumHeroHeader(
                                detail = detail,
                                onArtistClick = {
                                    if (detail.artistName.isNotBlank()) {
                                        onArtistClick(
                                            detail.artistName,
                                            detail.tracks.firstOrNull()?.channelId,
                                        )
                                    }
                                },
                                onPlayAll = { viewModel.playAll(shuffle = false) },
                                onShuffle = { viewModel.playAll(shuffle = true) },
                            )
                        }

                        if (detail.tracks.isEmpty()) {
                            item(key = "album-empty") {
                                MoodEmptyState(
                                    title = stringResource(R.string.album_empty_tracks_title),
                                    subtitle = stringResource(R.string.album_empty_tracks_subtitle),
                                    actionLabel = stringResource(R.string.album_reload_action),
                                    onAction = viewModel::loadAlbum,
                                )
                            }
                        } else {
                            itemsIndexed(
                                items = detail.tracks,
                                key = { index, track -> "album_track_${index}_${track.id}" },
                                contentType = { _, _ -> "album_track" },
                            ) { index, track ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (track.id == uiState.currentTrackId) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .width(24.dp),
                                    )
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
                                        onOpenArtistClick = if (
                                            track.artistName.isNotBlank() &&
                                            !track.artistName.equals("Unknown Artist", ignoreCase = true)
                                        ) {
                                            { onArtistClick(track.artistName, track.channelId) }
                                        } else {
                                            null
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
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
private fun AlbumHeroHeader(
    detail: AlbumDetail,
    onArtistClick: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
) {
    MoodEntityHeroBackdrop {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TrackArtwork(
                artworkUrl = detail.artworkUrl,
                contentDescription = detail.title,
                fallbackTitle = detail.title,
                sizeDp = 176,
                cornerDp = 16,
            )

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = detail.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )

            Spacer(modifier = Modifier.height(4.dp))

            val artistFallbackLabel = stringResource(R.string.album_artist_fallback_label)
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onArtistClick)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = detail.artistName.ifBlank { artistFallbackLabel },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val trackCountText = if (detail.tracks.isNotEmpty()) {
                stringResource(R.string.album_track_count, detail.tracks.size)
            } else {
                null
            }
            val metaParts = buildList {
                detail.releaseYear?.let { add(it.toString()) }
                trackCountText?.let { add(it) }
            }
            if (metaParts.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            ) {
                Button(
                    onClick = onPlayAll,
                    enabled = detail.tracks.isNotEmpty(),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.album_play_all))
                }
                OutlinedButton(
                    onClick = onShuffle,
                    enabled = detail.tracks.isNotEmpty(),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.album_shuffle))
                }
            }
        }
    }
}
