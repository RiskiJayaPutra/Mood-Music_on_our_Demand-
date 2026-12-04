package com.mood.app.feature.library

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.data.local.media.LocalAudioPermissionHelper
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.components.UserPlaylistRow

/** Library hub with Liked Songs, User Playlists (create/delete), Offline Downloads, and Sign Out. */
@Composable
fun LibraryScreen(
    onPlaylistClick: (playlistId: String, source: PlaylistSource) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenInsights: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var showSignOutDialog by remember { mutableStateOf(false) }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onLocalAudioPermissionResult(granted)
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.syncLocalAudioPermission()
        onPauseOrDispose {}
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message ->
            onShowMessage(message)
        }
    }

    val listBottomPadding = contentPadding.calculateBottomPadding() + 24.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Your Library",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                val subtitle = uiState.userDisplayName?.takeIf { it.isNotBlank() }
                    ?: uiState.userEmail
                    ?: "Signed in"
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenInsights) {
                    Icon(
                        imageVector = Icons.Rounded.BarChart,
                        contentDescription = "Open MOOD Insights",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Open settings",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { showSignOutDialog = true }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Logout,
                        contentDescription = "Sign out",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            LibraryTab.entries.forEachIndexed { index, tab ->
                SegmentedButton(
                    selected = uiState.selectedTab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = LibraryTab.entries.size,
                    ),
                ) {
                    Text(
                        text = tab.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (uiState.selectedTab) {
            LibraryTab.LIKED -> {
                if (uiState.likedTracks.isEmpty()) {
                    MoodEmptyState(
                        title = "No liked songs yet",
                        subtitle = "Tap the heart on any track to save it here.",
                        icon = Icons.Rounded.FavoriteBorder,
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${uiState.likedTracks.size} lagu favorit",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = viewModel::downloadAllLiked,
                            enabled = !uiState.isDownloadingAllLiked,
                        ) {
                            if (uiState.isDownloadingAllLiked) {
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
                            Text("Download All")
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = listBottomPadding),
                    ) {
                        itemsIndexed(
                            items = uiState.likedTracks,
                            key = { _, track -> track.id },
                        ) { index, track ->
                            TrackRow(
                                track = track,
                                isLiked = true,
                                downloadState = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded,
                                onClick = { viewModel.playTrackList(uiState.likedTracks, index) },
                                onToggleLike = { viewModel.toggleLike(track) },
                                onDownloadClick = { viewModel.downloadOrRemove(track) },
                                onPlayNextClick = { viewModel.playNext(track) },
                                onAddToQueueClick = { viewModel.addToQueue(track) },
                                onAddToPlaylistClick = { playlistTargetTrack = track },
                            )
                        }
                    }
                }
            }
            LibraryTab.PLAYLISTS -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(onClick = { showCreatePlaylistDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("New Playlist")
                    }
                }

                if (uiState.playlists.isEmpty()) {
                    MoodEmptyState(
                        title = "No playlists yet",
                        subtitle = "Create a custom playlist to organize your favorite tracks.",
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        actionLabel = "Create Playlist",
                        onAction = { showCreatePlaylistDialog = true },
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = listBottomPadding),
                    ) {
                        items(
                            items = uiState.playlists,
                            key = { playlist -> playlist.id },
                        ) { playlist ->
                            UserPlaylistRow(
                                playlist = playlist,
                                onClick = {
                                    onPlaylistClick(playlist.id, PlaylistSource.USER_LIBRARY)
                                },
                                onDeleteClick = { playlistToDelete = playlist },
                            )
                        }
                    }
                }
            }
            LibraryTab.DOWNLOADS -> {
                if (uiState.downloadedTracks.isEmpty()) {
                    MoodEmptyState(
                        title = "No offline downloads",
                        subtitle = "Download licensed Jamendo tracks to listen offline.",
                        icon = Icons.Rounded.DownloadDone,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = listBottomPadding),
                    ) {
                        itemsIndexed(
                            items = uiState.downloadedTracks,
                            key = { _, track -> track.id },
                        ) { index, track ->
                            TrackRow(
                                track = track,
                                isLiked = track.id in uiState.likedTrackIds,
                                downloadState = uiState.downloadStates[track.id] ?: DownloadState.Completed,
                                onClick = { viewModel.playTrackList(uiState.downloadedTracks, index) },
                                onToggleLike = { viewModel.toggleLike(track) },
                                onDownloadClick = { viewModel.removeDownload(track.id) },
                                onPlayNextClick = { viewModel.playNext(track) },
                                onAddToQueueClick = { viewModel.addToQueue(track) },
                                onAddToPlaylistClick = { playlistTargetTrack = track },
                            )
                        }
                    }
                }
            }
            LibraryTab.LOCAL -> {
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
                                title = "Putar Musik Lokal HP",
                                subtitle = "Izinkan MOOD memindai file MP3, FLAC, dan M4A di penyimpanan perangkat untuk diputar offline.",
                                icon = Icons.Rounded.FolderOpen,
                                actionLabel = "Izinkan Akses Audio",
                                onAction = {
                                    audioPermissionLauncher.launch(LocalAudioPermissionHelper.requiredPermission())
                                },
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            TextButton(
                                onClick = {
                                    val settingsIntent = Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null),
                                    )
                                    runCatching { context.startActivity(settingsIntent) }
                                },
                            ) {
                                Text("Buka Pengaturan Aplikasi")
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
                                text = "Memindai file audio perangkat...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    uiState.localTracks.isEmpty() -> {
                        MoodEmptyState(
                            title = "Belum ada lagu lokal",
                            subtitle = "Tidak ditemukan file audio musik (>5 detik) di penyimpanan perangkat.",
                            icon = Icons.Rounded.FolderOpen,
                            actionLabel = "Pindai Ulang",
                            onAction = { viewModel.refreshLocalAudio(silent = false) },
                        )
                    }
                    else -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${uiState.localTracks.size} lagu di perangkat",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = { viewModel.refreshLocalAudio(silent = false) },
                                enabled = !uiState.isScanningLocalAudio,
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
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pindai Ulang")
                            }
                        }

                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = listBottomPadding),
                        ) {
                            itemsIndexed(
                                items = uiState.localTracks,
                                key = { _, track -> track.id },
                            ) { index, track ->
                                TrackRow(
                                    track = track,
                                    isLiked = track.id in uiState.likedTrackIds,
                                    downloadState = DownloadState.NotDownloaded,
                                    onClick = { viewModel.playTrackList(uiState.localTracks, index) },
                                    onToggleLike = { viewModel.toggleLike(track) },
                                    onDownloadClick = {},
                                    onPlayNextClick = { viewModel.playNext(track) },
                                    onAddToQueueClick = { viewModel.addToQueue(track) },
                                    onAddToPlaylistClick = { playlistTargetTrack = track },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onConfirm = { name, description ->
                viewModel.createPlaylist(name, description)
                showCreatePlaylistDialog = false
            },
            onDismiss = { showCreatePlaylistDialog = false },
        )
    }

    playlistToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { playlistToDelete = null },
            title = { Text("Delete playlist?") },
            text = { Text("\"${target.name}\" will be removed from your library.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deletePlaylist(target.id)
                        playlistToDelete = null
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            title = { Text("Sign out of MOOD?") },
            text = { Text("Playback will stop. Your synced library remains linked to your account.") },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutDialog = false
                        viewModel.signOut()
                    },
                ) {
                    Text("Sign Out")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    playlistTargetTrack?.let { target ->
        AddToPlaylistSheet(
            track = target,
            playlists = uiState.playlists,
            onSelectPlaylist = { playlist -> viewModel.addToPlaylist(playlist.id, target) },
            onCreateNewPlaylistClick = { showCreatePlaylistDialog = true },
            onDismiss = { playlistTargetTrack = null },
        )
    }
}

@Composable
private fun CreatePlaylistDialog(
    onConfirm: (name: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, description) },
                enabled = name.trim().isNotEmpty(),
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
