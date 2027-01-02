package com.mood.app.feature.library

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.data.local.media.MediaStoreTrackMapper
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodFilterChip
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.navigation.LocalShowUndoSnackbar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryLocalTabSection(
    uiState: LibraryUiState,
    listBottomPadding: Dp,
    onRequestAudioPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRefreshLocalAudio: (silent: Boolean) -> Unit,
    onOpenFolderExcludeDialog: () -> Unit,
    onSelectLocalFolder: (String?) -> Unit,
    onToggleExcludeLocalFolder: (folderName: String, emitEvent: Boolean) -> Unit,
    onClearExcludedLocalFolders: () -> Unit,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int) -> Unit,
    onToggleLike: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylistClick: (Track) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
) {
    val showUndoSnackbar = LocalShowUndoSnackbar.current
    when {
        !uiState.hasLocalAudioPermission -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                MoodEmptyState(
                    title = stringResource(R.string.library_local_permission_title),
                    subtitle = stringResource(R.string.library_local_permission_subtitle),
                    icon = Icons.Rounded.FolderOpen,
                    actionLabel = stringResource(R.string.library_local_permission_action),
                    onAction = onRequestAudioPermission,
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onOpenAppSettings) {
                    Text(stringResource(R.string.library_local_open_app_settings))
                }
            }
        }
        uiState.isScanningLocalAudio && uiState.localTracks.isEmpty() -> {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator()
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.library_local_scanning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        uiState.localTracks.isEmpty() && uiState.excludedLocalFolders.isEmpty() -> {
            MoodEmptyState(
                title = stringResource(R.string.library_local_empty_title),
                subtitle = stringResource(R.string.library_local_empty_subtitle),
                icon = Icons.Rounded.FolderOpen,
                actionLabel = stringResource(R.string.library_local_rescan),
                onAction = { onRefreshLocalAudio(false) },
            )
        }
        else -> {
            val visibleTracks = uiState.visibleLocalTracks
            val visibleFolders = remember(uiState.localTracks) {
                uiState.localTracks
                    .mapNotNull { it.localFolderName?.trim()?.takeIf { n -> n.isNotEmpty() } }
                    .distinctBy { it.lowercase() }
                    .sortedBy { it.lowercase() }
            }
            val quickNoiseFolders = remember(uiState.discoveredLocalFolders, uiState.excludedLocalFolders) {
                uiState.discoveredLocalFolders.filter { folder ->
                    MediaStoreTrackMapper.COMMON_NOISE_FOLDER_NAMES.any { noise ->
                        folder.equals(noise, ignoreCase = true)
                    } && uiState.excludedLocalFolders.none { it.equals(folder, ignoreCase = true) }
                }
            }

            PullToRefreshBox(
                isRefreshing = uiState.isScanningLocalAudio && visibleTracks.isNotEmpty(),
                onRefresh = { onRefreshLocalAudio(false) },
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = listBottomPadding),
                ) {
                    item(key = "local-header-bar", contentType = "local-header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.library_local_track_count, visibleTracks.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (uiState.discoveredLocalFolders.isNotEmpty() || uiState.excludedLocalFolders.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = onOpenFolderExcludeDialog,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.FolderOff,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        val excludedCount = uiState.excludedLocalFolders.size
                                        Text(
                                            if (excludedCount > 0) {
                                                stringResource(
                                                    R.string.library_local_folder_button_count,
                                                    excludedCount,
                                                )
                                            } else {
                                                stringResource(R.string.library_local_folder_button)
                                            },
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = { onRefreshLocalAudio(false) },
                                    enabled = !uiState.isScanningLocalAudio,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    if (uiState.isScanningLocalAudio) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.library_local_scan))
                                }
                            }
                        }
                    }

                    if (quickNoiseFolders.isNotEmpty()) {
                        item(key = "local-noise-chips", contentType = "local-chips") {
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(
                                    items = quickNoiseFolders,
                                    key = { folder -> "noise_$folder" },
                                    contentType = { "noise-folder-chip" },
                                ) { noiseFolder ->
                                    val folderHiddenMessage = stringResource(
                                        R.string.library_local_folder_hidden,
                                        noiseFolder,
                                    )
                                    MoodFilterChip(
                                        selected = false,
                                        onClick = {
                                            if (showUndoSnackbar != null) {
                                                onToggleExcludeLocalFolder(noiseFolder, false)
                                                showUndoSnackbar(folderHiddenMessage) {
                                                    onToggleExcludeLocalFolder(noiseFolder, false)
                                                }
                                            } else {
                                                onToggleExcludeLocalFolder(noiseFolder, true)
                                            }
                                        },
                                        label = stringResource(R.string.library_local_hide_folder, noiseFolder),
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.FolderOff,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (visibleFolders.size > 1) {
                        item(key = "local-folder-chips", contentType = "local-chips") {
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                item(key = "local-folder-all") {
                                    MoodFilterChip(
                                        selected = uiState.selectedLocalFolder == null,
                                        onClick = { onSelectLocalFolder(null) },
                                        label = stringResource(R.string.library_local_all_folders),
                                    )
                                }
                                items(
                                    items = visibleFolders,
                                    key = { folder -> "folder_$folder" },
                                    contentType = { "folder-chip" },
                                ) { folder ->
                                    MoodFilterChip(
                                        selected = uiState.selectedLocalFolder.equals(folder, ignoreCase = true),
                                        onClick = { onSelectLocalFolder(folder) },
                                        label = folder,
                                    )
                                }
                            }
                        }
                    }

                    if (visibleTracks.isEmpty()) {
                        item(key = "local-all-excluded-empty", contentType = "empty") {
                            MoodEmptyState(
                                title = stringResource(R.string.library_local_all_excluded_title),
                                subtitle = stringResource(R.string.library_local_all_excluded_subtitle),
                                icon = Icons.Rounded.FolderOff,
                                actionLabel = stringResource(R.string.library_local_show_all_folders_action),
                                onAction = onClearExcludedLocalFolders,
                            )
                        }
                    } else {
                        itemsIndexed(
                            items = visibleTracks,
                            key = { _, track -> track.id },
                            contentType = { _, _ -> "local-track" },
                        ) { index, track ->
                            LibraryItemCard {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    TrackRow(
                                        track = track,
                                        isLiked = track.id in uiState.likedTrackIds,
                                        downloadState = DownloadState.NotDownloaded,
                                        onClick = { onPlayTrackList(visibleTracks, index) },
                                        onToggleLike = { onToggleLike(track) },
                                        onDownloadClick = {},
                                        onPlayNextClick = { onPlayNext(track) },
                                        onAddToQueueClick = { onAddToQueue(track) },
                                        onAddToPlaylistClick = { onAddToPlaylistClick(track) },
                                        onOpenArtistClick = onOpenArtistDetail?.takeIf {
                                            track.artistName.isNotBlank() &&
                                                !track.artistName.equals("Unknown Artist", ignoreCase = true)
                                        }?.let { open -> { open(track.artistName, track.channelId) } },
                                    )
                                    val formatBadge = track.audioFormatLabel?.takeIf { it.isNotBlank() }
                                    val folderBadge = track.localFolderName?.takeIf { it.isNotBlank() }
                                    if (formatBadge != null || folderBadge != null) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 76.dp, end = 14.dp, bottom = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (formatBadge != null) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                                ) {
                                                    Text(
                                                        text = formatBadge,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                            if (folderBadge != null) {
                                                Text(
                                                    text = folderBadge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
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
        }
    }
}
