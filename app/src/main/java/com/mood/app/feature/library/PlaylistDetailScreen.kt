package com.mood.app.feature.library

import android.content.Intent
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.BulkActionBar
import com.mood.app.ui.components.BulkActionSpec
import com.mood.app.ui.components.ContextualSelectionTopBar
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.components.rememberSelectionModeState

/**
 * Shared playlist detail screen: read-only for curated Jamendo playlists and editable for user playlists.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: PlaylistDetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showConfirmDownloadAll by remember { mutableStateOf(false) }
    var showConfirmBulkRemove by remember { mutableStateOf(false) }
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }
    val selection = rememberSelectionModeState()

    BackHandler(enabled = selection.isActive) {
        selection.exit()
    }

    val currentTrackIds = uiState.playlist?.tracks.orEmpty().map { it.id }
    LaunchedEffect(currentTrackIds) {
        if (selection.isActive) {
            selection.pruneMissing(currentTrackIds.toSet())
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { message ->
            onShowMessage(message)
        }
    }

    LaunchedEffect(uiState.pendingShareText) {
        val shareText = uiState.pendingShareText ?: return@LaunchedEffect
        viewModel.consumePendingShareText()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Bagikan Playlist MOOD"))
        }.onFailure {
            onShowMessage("Gagal membuka dialog berbagi")
        }
    }

    LaunchedEffect(uiState.playlistDeleted) {
        if (uiState.playlistDeleted) {
            onBack()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (selection.isActive && uiState.isEditable) {
                val allReachable = currentTrackIds.take(selection.maxSelection)
                val allSelected = allReachable.isNotEmpty() && allReachable.all { selection.isSelected(it) }
                ContextualSelectionTopBar(
                    selectedCount = selection.count,
                    allSelected = allSelected,
                    onClose = selection::exit,
                    onToggleSelectAll = {
                        val ok = selection.toggleSelectAll(currentTrackIds)
                        if (!ok) {
                            onShowMessage("Maksimal ${selection.maxSelection} lagu dipilih sekaligus")
                        }
                    },
                    modifier = Modifier.padding(
                        start = 12.dp,
                        end = 12.dp,
                        top = contentPadding.calculateTopPadding() + 8.dp,
                        bottom = 6.dp,
                    ),
                )
            } else {
                TopAppBar(
            windowInsets = WindowInsets(top = contentPadding.calculateTopPadding()),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                    )
                }
            },
            title = {
                Text(
                    text = uiState.playlist?.name ?: "Playlist",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            actions = {
                if (uiState.isEditable && uiState.playlist != null) {
                    IconButton(
                        onClick = viewModel::sharePlaylist,
                        enabled = !uiState.isSharingPlaylist,
                    ) {
                        if (uiState.isSharingPlaylist) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "Share playlist",
                            )
                        }
                    }
                    IconButton(onClick = { showRenameDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Rename playlist",
                        )
                    }
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete playlist",
                        )
                    }
                }
            },
        )
            }

        when {
            uiState.isLoading && uiState.playlist == null -> {
                TrackListSkeleton()
            }
            uiState.errorMessage != null && uiState.playlist == null -> {
                MoodErrorState(
                    message = uiState.errorMessage.orEmpty(),
                    onRetry = if (!uiState.isEditable) viewModel::retry else null,
                )
            }
            uiState.playlist != null -> {
                val playlist = uiState.playlist!!
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
                ) {
                    item(key = "playlist-detail-header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TrackArtwork(
                                artworkUrl = playlist.artworkUrl ?: playlist.tracks.firstOrNull()?.artworkUrl,
                                contentDescription = "${playlist.name} cover",
                                sizeDp = 96,
                                cornerDp = 14,
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                ) {
                                    Text(
                                        text = when {
                                            uiState.isEditable -> "Your Playlist"
                                            uiState.isSharedSnapshot -> "Shared Playlist"
                                            else -> "Curated Playlist"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                                Text(
                                    text = playlist.name,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (playlist.description.isNotBlank()) {
                                    Text(
                                        text = playlist.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${playlist.tracks.size} tracks",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (playlist.tracks.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = viewModel::playAll,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp),
                                    shape = RoundedCornerShape(23.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Play All")
                                }

                                OutlinedButton(
                                    onClick = { showConfirmDownloadAll = true },
                                    enabled = !uiState.isDownloadingAll,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(46.dp),
                                    shape = RoundedCornerShape(23.dp),
                                ) {
                                    if (uiState.isDownloadingAll) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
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
                        }

                        if (uiState.isSharedSnapshot) {
                            OutlinedButton(
                                onClick = viewModel::importSharedPlaylist,
                                enabled = !uiState.isImportingPlaylist,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .height(44.dp),
                                shape = RoundedCornerShape(22.dp),
                            ) {
                                if (uiState.isImportingPlaylist) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.LibraryAdd,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Simpan ke Library Saya")
                            }
                        }
                    }

                    if (playlist.tracks.isEmpty()) {
                        item(key = "playlist-detail-empty") {
                            MoodEmptyState(
                                title = "This playlist is empty",
                                subtitle = if (uiState.isEditable) {
                                    "Add tracks from Home or Search using the track menu."
                                } else {
                                    "No tracks were returned for this curated playlist."
                                },
                                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            )
                        }
                    } else {
                        itemsIndexed(
                            items = playlist.tracks,
                            key = { _, track -> track.id },
                        ) { index, track ->
                            TrackRow(
                                track = track,
                                isLiked = track.id in uiState.likedTrackIds,
                                downloadState = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded,
                                selectionMode = uiState.isEditable && selection.isActive,
                                isSelected = selection.isSelected(track.id),
                                onClick = {
                                    if (uiState.isEditable && selection.isActive) {
                                        selection.toggle(track.id)
                                    } else {
                                        viewModel.playFrom(index)
                                    }
                                },
                                onLongClick = if (uiState.isEditable) {
                                    { selection.start(track.id) }
                                } else {
                                    null
                                },
                                onToggleLike = { viewModel.toggleLike(track) },
                                onDownloadClick = { viewModel.downloadOrRemove(track) },
                                onPlayNextClick = { viewModel.playNext(track) },
                                onAddToQueueClick = { viewModel.addToQueue(track) },
                                onAddToPlaylistClick = { playlistTargetTrack = track },
                                onRemoveFromPlaylistClick = if (uiState.isEditable) {
                                    { viewModel.removeTrack(track.id) }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }
        }

        if (uiState.isEditable && selection.isActive && selection.count > 0) {
            val selectedIdSet = selection.selectedIds.toSet()
            val playlistTracks = uiState.playlist?.tracks.orEmpty()
            BulkActionBar(
                actions = listOf(
                    BulkActionSpec(
                        label = "Unduh",
                        icon = Icons.Rounded.Download,
                        onClick = {
                            viewModel.downloadSelectedTracks(
                                playlistTracks.filter { it.id in selectedIdSet },
                            )
                            selection.exit()
                        },
                    ),
                    BulkActionSpec(
                        label = "Hapus (${selection.count})",
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        onClick = { showConfirmBulkRemove = true },
                    ),
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 12.dp,
                        end = 12.dp,
                        bottom = contentPadding.calculateBottomPadding() + 10.dp,
                    ),
            )
        }
    }

    if (showConfirmDownloadAll && uiState.playlist != null) {
        val eligibleCount = uiState.playlist!!.tracks.count { track ->
            val state = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded
            !track.isLocalDeviceTrack &&
                track.isDownloadAllowed &&
                (state is DownloadState.NotDownloaded || state is DownloadState.Failed)
        }
        MoodConfirmDialog(
            title = "Unduh Semua Lagu Playlist?",
            message = if (eligibleCount > 0) {
                "$eligibleCount lagu akan diunduh ke penyimpanan offline. Pastikan jaringan Wi-Fi atau kuota Anda mencukupi."
            } else {
                "Semua lagu yang memenuhi syarat sudah tersimpan offline atau sedang diunduh."
            },
            confirmLabel = if (eligibleCount > 0) "Unduh ($eligibleCount)" else "Lanjutkan",
            isDestructive = false,
            onConfirm = {
                showConfirmDownloadAll = false
                viewModel.downloadAll()
            },
            onDismiss = { showConfirmDownloadAll = false },
        )
    }

    if (showConfirmBulkRemove && selection.count > 0) {
        MoodConfirmDialog(
            title = "Hapus ${selection.count} Lagu dari Playlist?",
            message = "${selection.count} lagu terpilih akan dikeluarkan dari \"${uiState.playlist?.name.orEmpty()}\".",
            confirmLabel = "Hapus (${selection.count})",
            isDestructive = true,
            onConfirm = {
                showConfirmBulkRemove = false
                viewModel.removeTracksBatch(selection.selectedIds.toList())
                selection.exit()
            },
            onDismiss = { showConfirmBulkRemove = false },
        )
    }

    if (showRenameDialog && uiState.isEditable && uiState.playlist != null) {
        var newName by remember(uiState.playlist?.name) {
            mutableStateOf(uiState.playlist?.name.orEmpty())
        }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Playlist") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renamePlaylist(newName)
                        showRenameDialog = false
                    },
                    enabled = newName.trim().isNotEmpty(),
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showDeleteDialog && uiState.isEditable && uiState.playlist != null) {
        MoodConfirmDialog(
            title = "Hapus Playlist?",
            message = "\"${uiState.playlist?.name}\" akan dihapus permanen dari pustaka Anda.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = {
                showDeleteDialog = false
                viewModel.deletePlaylist()
            },
            onDismiss = { showDeleteDialog = false },
        )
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
