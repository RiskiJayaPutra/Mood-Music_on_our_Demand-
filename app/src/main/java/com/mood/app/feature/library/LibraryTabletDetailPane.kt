package com.mood.app.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodEntityHeroBackdrop
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackRow

/**
 * Right-hand master-detail pane rendered beside the Library playlists list on Expanded
 * (`>= 840dp`) tablet and foldable windows (`UIUX-042`).
 */
@Composable
internal fun LibraryTabletPlaylistDetailPane(
    playlist: Playlist?,
    likedTrackIds: Set<String>,
    downloadStates: Map<String, DownloadState>,
    listBottomPadding: Dp,
    onPlayTrackAt: (tracks: List<Track>, index: Int) -> Unit,
    onShufflePlay: (tracks: List<Track>) -> Unit,
    onOpenFullDetail: (playlistId: String) -> Unit,
    onToggleLike: (Track) -> Unit,
    onDownloadClick: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (playlist == null) {
        MoodEmptyState(
            title = stringResource(R.string.library_tablet_select_playlist_title),
            subtitle = stringResource(R.string.library_tablet_select_playlist_subtitle),
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            modifier = modifier.fillMaxSize(),
        )
        return
    }

    val tracks = playlist.tracks
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = listBottomPadding),
    ) {
        item(key = "tablet-playlist-hero-${playlist.id}") {
            MoodEntityHeroBackdrop {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        TrackArtwork(
                            artworkUrl = playlist.artworkUrl ?: tracks.firstOrNull()?.artworkUrl,
                            contentDescription = stringResource(R.string.library_playlist_cover_cd, playlist.name),
                            fallbackTitle = playlist.name,
                            sizeDp = 96,
                            cornerDp = 14,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = playlist.name,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { heading() },
                            )
                            val count = tracks.size.takeIf { it > 0 } ?: playlist.trackCount
                            Text(
                                text = stringResource(R.string.library_track_count, count),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (playlist.description.isNotBlank()) {
                                Text(
                                    text = playlist.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { onPlayTrackAt(tracks, 0) },
                            enabled = tracks.isNotEmpty(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.player_play))
                        }
                        OutlinedButton(
                            onClick = { onShufflePlay(tracks) },
                            enabled = tracks.size > 1,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shuffle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.library_action_shuffle))
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = { onOpenFullDetail(playlist.id) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.library_tablet_manage_playlist))
                        }
                    }
                }
            }
        }

        if (tracks.isEmpty()) {
            item(key = "tablet-playlist-empty-${playlist.id}") {
                Spacer(modifier = Modifier.height(12.dp))
                MoodEmptyState(
                    title = stringResource(R.string.library_tablet_playlist_empty_title),
                    subtitle = stringResource(R.string.library_tablet_playlist_empty_subtitle),
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                )
            }
        } else {
            itemsIndexed(
                items = tracks,
                key = { _, track -> "tablet-pl-${playlist.id}-${track.id}" },
                contentType = { _, _ -> "tablet-playlist-track" },
            ) { index, track ->
                TrackRow(
                    track = track,
                    isLiked = track.id in likedTrackIds,
                    downloadState = downloadStates[track.id] ?: DownloadState.NotDownloaded,
                    onClick = { onPlayTrackAt(tracks, index) },
                    onToggleLike = { onToggleLike(track) },
                    onDownloadClick = { onDownloadClick(track) },
                    onPlayNextClick = { onPlayNext(track) },
                    onAddToQueueClick = { onAddToQueue(track) },
                    onAddToPlaylistClick = { onAddToPlaylist(track) },
                    onOpenArtistClick = onOpenArtistDetail?.let { open ->
                        { open(track.artistName, null) }
                    },
                    onOpenAlbumClick = if (onOpenAlbumDetail != null && !track.albumId.isNullOrBlank()) {
                        {
                            onOpenAlbumDetail(
                                track.albumId.orEmpty(),
                                track.albumName.ifBlank { track.title },
                                track.artistName,
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
