package com.mood.app.feature.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.model.ActiveDownloadItem
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.FollowedArtist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.formatDownloadBytes
import com.mood.app.domain.model.formatDownloadSpeed
import com.mood.app.domain.recommendation.SmartAutoPlaylist
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.MoodContentDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodLinearProgressBar
import com.mood.app.ui.components.SelectionModeState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.navigation.LocalShowUndoSnackbar
import com.mood.app.ui.theme.LocalIsDarkTheme
import com.mood.app.ui.theme.MoodSpacing
import kotlin.math.roundToInt

@Composable
internal fun LibraryLikedTabSection(
    likedTracks: List<Track>,
    downloadStates: Map<String, DownloadState>,
    isDownloadingAllLiked: Boolean,
    selection: SelectionModeState,
    listBottomPadding: Dp,
    onRequestDownloadAllLiked: () -> Unit,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int) -> Unit,
    onToggleLike: (Track) -> Unit,
    onDownloadOrRemove: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
) {
    if (likedTracks.isEmpty()) {
        MoodEmptyState(
            title = stringResource(R.string.library_liked_empty_title),
            subtitle = stringResource(R.string.library_liked_empty_subtitle),
            icon = Icons.Rounded.FavoriteBorder,
        )
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
            ),
        ) {
            Text(
                text = stringResource(R.string.library_liked_count, likedTracks.size),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        OutlinedButton(
            onClick = onRequestDownloadAllLiked,
            enabled = !isDownloadingAllLiked,
        ) {
            if (isDownloadingAllLiked) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.library_download_all))
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = listBottomPadding),
    ) {
        itemsIndexed(
            items = likedTracks,
            key = { _, track -> track.id },
            contentType = { _, _ -> "liked-track" },
        ) { index, track ->
            val isSelected = selection.isActive && selection.isSelected(track.id)
            LibraryItemCard(isSelected = isSelected) {
                TrackRow(
                    track = track,
                    isLiked = true,
                    downloadState = downloadStates[track.id] ?: DownloadState.NotDownloaded,
                    selectionMode = selection.isActive,
                    isSelected = isSelected,
                    onClick = {
                        if (selection.isActive) {
                            selection.toggle(track.id)
                        } else {
                            onPlayTrackList(likedTracks, index)
                        }
                    },
                    onLongClick = { selection.start(track.id) },
                    onToggleLike = { onToggleLike(track) },
                    onDownloadClick = { onDownloadOrRemove(track) },
                    onPlayNextClick = { onPlayNext(track) },
                    onAddToQueueClick = { onAddToQueue(track) },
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
            }
        }
    }
}

@Composable
internal fun LibraryFollowedArtistsTabSection(
    followedArtists: List<FollowedArtist>,
    listBottomPadding: Dp,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onUnfollowArtist: (artist: FollowedArtist, emitEvent: Boolean) -> Unit,
    onFollowArtist: (FollowedArtist) -> Unit,
) {
    val showUndoSnackbar = LocalShowUndoSnackbar.current
    if (followedArtists.isEmpty()) {
        MoodEmptyState(
            title = stringResource(R.string.library_artists_empty_title),
            subtitle = stringResource(R.string.library_artists_empty_subtitle),
            icon = Icons.Rounded.Person,
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = listBottomPadding),
    ) {
        items(
            items = followedArtists,
            key = { artist -> artist.artistKey },
            contentType = { "followed-artist" },
        ) { artist ->
            val unfollowedMessage = stringResource(
                R.string.library_artist_unfollowed,
                artist.artistName,
            )
            LibraryItemCard {
                FollowedArtistRow(
                    artist = artist,
                    clickable = onOpenArtistDetail != null,
                    onClick = {
                        onOpenArtistDetail?.invoke(artist.artistName, artist.channelId)
                    },
                    onUnfollowClick = {
                        if (showUndoSnackbar != null) {
                            onUnfollowArtist(artist, false)
                            showUndoSnackbar(unfollowedMessage) {
                                onFollowArtist(artist)
                            }
                        } else {
                            onUnfollowArtist(artist, true)
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun LibraryDownloadsTabSection(
    activeDownloads: List<ActiveDownloadItem>,
    downloadedTracks: List<Track>,
    likedTrackIds: Set<String>,
    downloadStates: Map<String, DownloadState>,
    selection: SelectionModeState,
    listBottomPadding: Dp,
    onCancelOrRemoveDownload: (trackId: String) -> Unit,
    onRetryDownload: (Track) -> Unit,
    onRequestClearAllDownloads: () -> Unit,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int) -> Unit,
    onToggleLike: (Track) -> Unit,
    onRemoveDownload: (trackId: String) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
) {
    if (activeDownloads.isEmpty() && downloadedTracks.isEmpty()) {
        MoodEmptyState(
            title = stringResource(R.string.library_downloads_empty_title),
            subtitle = stringResource(R.string.library_downloads_empty_subtitle),
            icon = Icons.Rounded.DownloadDone,
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = listBottomPadding),
    ) {
        if (activeDownloads.isNotEmpty()) {
            item(key = "active-downloads-header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.library_downloads_queue_header, activeDownloads.size),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
            }
            items(
                items = activeDownloads,
                key = { item -> "active_dl_${item.track.id}" },
                contentType = { "active-download" },
            ) { item ->
                ActiveDownloadQueueCard(
                    item = item,
                    onCancel = { onCancelOrRemoveDownload(item.track.id) },
                    onRetry = { onRetryDownload(item.track) },
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }
            if (downloadedTracks.isNotEmpty()) {
                item(key = "active-completed-spacer") {
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }
        }

        if (downloadedTracks.isNotEmpty()) {
            item(key = "completed-downloads-header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                R.string.library_downloads_completed_header,
                                downloadedTracks.size,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = stringResource(R.string.library_downloads_multiselect_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!selection.isActive) {
                        TextButton(onClick = onRequestClearAllDownloads) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.library_downloads_clear_all),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            itemsIndexed(
                items = downloadedTracks,
                key = { _, track -> track.id },
                contentType = { _, _ -> "downloaded-track" },
            ) { index, track ->
                val isSelected = selection.isActive && selection.isSelected(track.id)
                LibraryItemCard(isSelected = isSelected) {
                    TrackRow(
                        track = track,
                        isLiked = track.id in likedTrackIds,
                        downloadState = downloadStates[track.id] ?: DownloadState.Completed,
                        selectionMode = selection.isActive,
                        isSelected = isSelected,
                        onClick = {
                            if (selection.isActive) {
                                selection.toggle(track.id)
                            } else {
                                onPlayTrackList(downloadedTracks, index)
                            }
                        },
                        onLongClick = { selection.start(track.id) },
                        onToggleLike = { onToggleLike(track) },
                        onDownloadClick = { onRemoveDownload(track.id) },
                        onPlayNextClick = { onPlayNext(track) },
                        onAddToQueueClick = { onAddToQueue(track) },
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
                }
            }
        }
    }
}

@Composable
internal fun FollowedArtistRow(
    artist: FollowedArtist,
    clickable: Boolean,
    onClick: () -> Unit,
    onUnfollowClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = clickable, onClick = onClick)
            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtistAvatar(
            artistName = artist.artistName,
            avatarUrl = artist.avatarUrl,
            size = 52.dp,
            highRes = false,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.artistName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.library_artist_followed_label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onUnfollowClick,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.PersonRemove,
                contentDescription = stringResource(R.string.library_artist_unfollow_cd, artist.artistName),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (clickable) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
    }
}

@Composable
internal fun LibraryItemCard(
    isSelected: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val isDark = LocalIsDarkTheme.current
    val cs = MaterialTheme.colorScheme
    val containerColor = when {
        isSelected -> cs.primaryContainer.copy(alpha = 0.55f)
        isDark -> cs.surfaceContainerLow
        else -> cs.surface
    }
    val borderColor = if (isSelected) {
        cs.primary.copy(alpha = 0.65f)
    } else {
        cs.outlineVariant
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MoodSpacing.sm, vertical = MoodSpacing.xxs),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = if (isDark) 0.dp else 1.dp,
    ) {
        content()
    }
}

@Composable
internal fun ActiveDownloadQueueCard(
    item: ActiveDownloadItem,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = item.state
    val isFailed = state is DownloadState.Failed
    val isWaitingForWifi = state is DownloadState.Queued && item.waitingForWifi
    val progress = when (state) {
        is DownloadState.Downloading -> state.progress.coerceIn(0f, 1f)
        is DownloadState.Queued -> state.progress.coerceIn(0f, 1f)
        else -> 0f
    }
    val statusText = when (state) {
        is DownloadState.Downloading -> {
            val percent = (progress * 100f).roundToInt()
            val speedLabel = formatDownloadSpeed(item.bytesPerSecond)
            when {
                item.contentLength > 0L && speedLabel.isNotEmpty() -> stringResource(
                    R.string.library_download_progress_total_speed,
                    percent,
                    formatDownloadBytes(item.bytesDownloaded),
                    formatDownloadBytes(item.contentLength),
                    speedLabel,
                )
                item.contentLength > 0L -> stringResource(
                    R.string.library_download_progress_total,
                    percent,
                    formatDownloadBytes(item.bytesDownloaded),
                    formatDownloadBytes(item.contentLength),
                )
                item.bytesDownloaded > 0L && speedLabel.isNotEmpty() -> stringResource(
                    R.string.library_download_progress_bytes_speed,
                    percent,
                    formatDownloadBytes(item.bytesDownloaded),
                    speedLabel,
                )
                item.bytesDownloaded > 0L -> stringResource(
                    R.string.library_download_progress_bytes,
                    percent,
                    formatDownloadBytes(item.bytesDownloaded),
                )
                speedLabel.isNotEmpty() -> stringResource(
                    R.string.library_download_progress_speed,
                    percent,
                    speedLabel,
                )
                else -> stringResource(R.string.library_download_progress_percent, percent)
            }
        }
        is DownloadState.Queued -> when {
            item.waitingForWifi -> stringResource(R.string.library_download_waiting_wifi)
            progress > 0f -> stringResource(
                R.string.library_download_queued_percent,
                (progress * 100f).roundToInt(),
            )
            else -> stringResource(R.string.library_download_queued)
        }
        is DownloadState.Failed -> stringResource(R.string.library_download_failed)
        else -> ""
    }

    val isDark = LocalIsDarkTheme.current
    val cs = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    // MOT-009: elevated surfaceContainerHigh card + smooth state border & progress animation
    val cardColor = if (isDark) cs.surfaceContainerHigh else cs.surface
    val cardBorderColor by animateColorAsState(
        targetValue = if (isFailed) {
            cs.error.copy(alpha = 0.55f)
        } else {
            cs.outlineVariant
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 200),
        label = "ActiveDownloadBorderColor",
    )
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 200),
        label = "ActiveDownloadProgress",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = cardColor,
        border = BorderStroke(1.dp, cardBorderColor),
        tonalElevation = if (isDark) 0.dp else 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackArtwork(
                artworkUrl = item.track.artworkUrl,
                contentDescription = item.track.title,
                fallbackTitle = item.track.title,
                sizeDp = 48,
                cornerDp = 10,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.track.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.track.artistName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isWaitingForWifi) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                    } else if (isFailed) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isFailed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state is DownloadState.Downloading || state is DownloadState.Queued) {
                    Spacer(modifier = Modifier.height(6.dp))
                    if (progress > 0f || isWaitingForWifi) {
                        MoodLinearProgressBar(
                            progress = { animatedProgress },
                            height = 4.dp,
                        )
                    } else {
                        MoodLinearProgressBar(
                            progress = null,
                            height = 4.dp,
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isFailed) {
                    IconButton(
                        onClick = onRetry,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.action_retry),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.library_download_cancel_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CreatePlaylistDialog(
    onConfirm: (name: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var nameTouched by remember { mutableStateOf(false) }
    var description by remember { mutableStateOf("") }
    val trimmedName = name.trim()
    val nameError = when {
        nameTouched && trimmedName.isEmpty() -> stringResource(R.string.library_playlist_name_empty_error)
        trimmedName.length > 80 -> stringResource(R.string.library_playlist_name_max_length_error)
        else -> null
    }
    val canSubmit = trimmedName.isNotEmpty() && trimmedName.length <= 80

    MoodContentDialog(
        title = stringResource(R.string.library_create_playlist),
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = { onConfirm(trimmedName, description.trim()) },
                enabled = canSubmit,
            ) {
                Text(stringResource(R.string.library_create_playlist_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    nameTouched = true
                },
                label = { Text(stringResource(R.string.library_playlist_name_label)) },
                isError = nameError != null,
                supportingText = nameError?.let { err -> { Text(err) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text(stringResource(R.string.library_playlist_description_label)) },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun SmartAutoPlaylistCard(
    mix: SmartAutoPlaylist,
    onPlayClick: () -> Unit,
) {
    val isDark = LocalIsDarkTheme.current
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .width(196.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onPlayClick),
        shape = MaterialTheme.shapes.medium,
        color = if (isDark) cs.surfaceContainerLow else cs.surface,
        border = BorderStroke(1.dp, cs.outlineVariant),
        tonalElevation = if (isDark) 0.dp else 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(contentAlignment = Alignment.Center) {
                TrackArtwork(
                    artworkUrl = mix.artworkUrl,
                    contentDescription = mix.title,
                    fallbackTitle = mix.title,
                    sizeDp = 52,
                    cornerDp = 10,
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.90f),
                    modifier = Modifier.size(24.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.library_play_item_cd, mix.title),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mix.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = mix.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun LocalFolderExcludeDialog(
    discoveredFolders: List<String>,
    excludedFolders: Set<String>,
    onToggleExclude: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val allFolders = remember(discoveredFolders, excludedFolders) {
        (discoveredFolders + excludedFolders)
            .distinctBy { it.lowercase() }
            .sortedBy { it.lowercase() }
    }
    MoodContentDialog(
        title = stringResource(R.string.library_local_folder_filter_title),
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.library_action_done))
            }
        },
        dismissButton = if (excludedFolders.isNotEmpty()) {
            {
                TextButton(onClick = onClearAll) {
                    Text(stringResource(R.string.library_local_show_all_folders))
                }
            }
        } else {
            null
        },
    ) {
        if (allFolders.isEmpty()) {
            Text(stringResource(R.string.library_local_no_folders_detected))
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(
                    items = allFolders,
                    key = { it.lowercase() },
                    contentType = { "folder-filter-row" },
                ) { folder ->
                    val isExcluded = excludedFolders.any { it.equals(folder, ignoreCase = true) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleExclude(folder) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = !isExcluded,
                            onCheckedChange = { onToggleExclude(folder) },
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = folder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isExcluded) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
