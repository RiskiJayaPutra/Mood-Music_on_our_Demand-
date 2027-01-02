package com.mood.app.feature.library

import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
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
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.ContextualSelectionTopBar
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodContentDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.components.rememberSelectionModeState
import com.mood.app.ui.navigation.MoodBackHandler

/**
 * Shared playlist detail screen: read-only for curated/shared playlists and editable
 * (multi-select, shuffle play, collapsing header, drag-to-reorder) for user playlists.
 */
@Composable
fun PlaylistDetailScreen(
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: PlaylistDetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    CollectUiEvents(
        events = viewModel.events,
        onEvent = onShowMessage,
    )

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

    PlaylistDetailScreenContent(
        uiState = uiState,
        onBack = onBack,
        onShowMessage = onShowMessage,
        onRetry = viewModel::retry,
        onPlayAll = viewModel::playAll,
        onShufflePlay = viewModel::shufflePlay,
        onPlayFrom = viewModel::playFrom,
        onReorderTrack = viewModel::reorderTrack,
        onSharePlaylist = {
            viewModel.sharePlaylistLink { title, shareText ->
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                runCatching {
                    context.startActivity(
                        Intent.createChooser(intent, "Bagikan Playlist MOOD"),
                    )
                }.onFailure {
                    onShowMessage("Gagal membuka dialog berbagi")
                }
            }
        },
        onImportSharedPlaylist = viewModel::importSharedPlaylist,
        onDownloadAll = viewModel::downloadAll,
        onDownloadSelectedTracks = viewModel::downloadSelectedTracks,
        onToggleLike = viewModel::toggleLike,
        onDownloadOrRemove = viewModel::downloadOrRemove,
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::addToQueue,
        onAddToPlaylist = viewModel::addToPlaylist,
        onRemoveTrack = viewModel::removeTrack,
        onRemoveTracksBatch = viewModel::removeTracksBatch,
        onRenamePlaylist = viewModel::renamePlaylist,
        onDeletePlaylist = viewModel::deletePlaylist,
        onOpenArtistDetail = onOpenArtistDetail,
        onOpenAlbumDetail = onOpenAlbumDetail,
        contentPadding = contentPadding,
    )
}

/**
 * ViewModel-free stateless playlist detail content for previews and Compose UI tests.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreenContent(
    uiState: PlaylistDetailUiState,
    onBack: () -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    onRetry: () -> Unit = {},
    onPlayAll: () -> Unit = {},
    onShufflePlay: () -> Unit = {},
    onPlayFrom: (index: Int) -> Unit = {},
    onReorderTrack: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    onSharePlaylist: () -> Unit = {},
    onImportSharedPlaylist: () -> Unit = {},
    onDownloadAll: () -> Unit = {},
    onDownloadSelectedTracks: (List<Track>) -> Unit = {},
    onToggleLike: (Track) -> Unit = {},
    onDownloadOrRemove: (Track) -> Unit = {},
    onPlayNext: (Track) -> Unit = {},
    onAddToQueue: (Track) -> Unit = {},
    onAddToPlaylist: (targetPlaylistId: String, track: Track) -> Unit = { _, _ -> },
    onRemoveTrack: (trackId: String) -> Unit = {},
    onRemoveTracksBatch: (List<String>) -> Unit = {},
    onRenamePlaylist: (newName: String) -> Unit = {},
    onDeletePlaylist: () -> Unit = {},
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(),
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showConfirmDownloadAll by remember { mutableStateOf(false) }
    var showConfirmBulkRemove by remember { mutableStateOf(false) }
    var isReordering by remember { mutableStateOf(false) }
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }
    val selection = rememberSelectionModeState()

    MoodBackHandler(enabled = selection.isActive || isReordering) {
        if (isReordering) {
            isReordering = false
        } else {
            selection.exit()
        }
    }

    val currentTrackIds = uiState.playlist?.tracks.orEmpty().map { it.id }
    LaunchedEffect(currentTrackIds) {
        if (selection.isActive) {
            selection.pruneMissing(currentTrackIds.toSet())
        }
        if (currentTrackIds.size < 2) {
            isReordering = false
        }
    }

    // Collapsing TopAppBar title: fades in only after the hero header scrolls away.
    val showCollapsedTitle by remember {
        derivedStateOf {
            isReordering ||
                listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > 140
        }
    }
    val topBarTitleAlpha by animateFloatAsState(
        targetValue = if (showCollapsedTitle) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "playlistTopBarTitleAlpha",
    )

    Box(modifier = modifier.fillMaxSize()) {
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
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background)
                        .padding(top = contentPadding.calculateTopPadding()),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (isReordering) isReordering = false else onBack()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Kembali",
                            )
                        }
                    },
                    title = {
                        Text(
                            text = if (isReordering) {
                                "Urutkan Lagu"
                            } else {
                                uiState.playlist?.name ?: "Playlist"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer { alpha = topBarTitleAlpha },
                        )
                    },
                    actions = {
                        if (isReordering) {
                            TextButton(onClick = { isReordering = false }) {
                                Text("Selesai")
                            }
                        } else if (uiState.playlist != null) {
                            val currentPlaylist = uiState.playlist
                            IconButton(
                                onClick = onSharePlaylist,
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
                                        contentDescription = "Bagikan playlist",
                                    )
                                }
                            }
                            if (uiState.isEditable) {
                                Box {
                                    IconButton(onClick = { showOverflowMenu = true }) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = "Opsi playlist lainnya",
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showOverflowMenu,
                                        onDismissRequest = { showOverflowMenu = false },
                                    ) {
                                        if (currentPlaylist.tracks.size > 1) {
                                            DropdownMenuItem(
                                                text = { Text("Urutkan lagu") },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Rounded.SwapVert,
                                                        contentDescription = null,
                                                    )
                                                },
                                                onClick = {
                                                    showOverflowMenu = false
                                                    isReordering = true
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Ubah nama playlist") },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.Edit,
                                                    contentDescription = null,
                                                )
                                            },
                                            onClick = {
                                                showOverflowMenu = false
                                                showRenameDialog = true
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "Hapus playlist",
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            onClick = {
                                                showOverflowMenu = false
                                                showDeleteDialog = true
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    },
                )
            }

            val loadedPlaylist = uiState.playlist
            when {
                uiState.isLoading && loadedPlaylist == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = contentPadding.calculateBottomPadding()),
                    ) {
                        TrackListSkeleton()
                    }
                }
                uiState.errorMessage != null && loadedPlaylist == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = contentPadding.calculateBottomPadding()),
                        contentAlignment = Alignment.Center,
                    ) {
                        MoodErrorState(
                            message = uiState.errorMessage.orEmpty(),
                            onRetry = if (!uiState.isEditable) onRetry else null,
                        )
                    }
                }
                loadedPlaylist != null && isReordering -> {
                    PlaylistReorderList(
                        tracks = loadedPlaylist.tracks,
                        bottomPadding = contentPadding.calculateBottomPadding() + 24.dp,
                        onMoveTrack = onReorderTrack,
                    )
                }
                loadedPlaylist != null -> {
                    val playlist = loadedPlaylist
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            bottom = contentPadding.calculateBottomPadding() +
                                if (selection.isActive) 92.dp else 24.dp,
                        ),
                    ) {
                        item(key = "playlist-detail-header") {
                            PlaylistDetailHeaderContent(
                                playlist = playlist,
                                isEditable = uiState.isEditable,
                                isSharedSnapshot = uiState.isSharedSnapshot,
                                isDownloadingAll = uiState.isDownloadingAll,
                                isImportingPlaylist = uiState.isImportingPlaylist,
                                onPlayAll = onPlayAll,
                                onShufflePlay = onShufflePlay,
                                onRequestDownloadAll = { showConfirmDownloadAll = true },
                                onImportSharedPlaylist = onImportSharedPlaylist,
                            )
                        }

                        if (playlist.tracks.isEmpty()) {
                            item(key = "playlist-detail-empty") {
                                MoodEmptyState(
                                    title = "Playlist ini masih kosong",
                                    subtitle = if (uiState.isEditable) {
                                        "Tambahkan lagu dari Beranda atau Cari lewat menu titik tiga di lagu."
                                    } else {
                                        "Belum ada lagu yang tersedia untuk playlist pilihan ini."
                                    },
                                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                )
                            }
                        } else {
                            itemsIndexed(
                                items = playlist.tracks,
                                key = { _, track -> track.id },
                                contentType = { _, _ -> "playlist_track" },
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
                                            onPlayFrom(index)
                                        }
                                    },
                                    onLongClick = if (uiState.isEditable) {
                                        { selection.start(track.id) }
                                    } else {
                                        null
                                    },
                                    onToggleLike = { onToggleLike(track) },
                                    onDownloadClick = { onDownloadOrRemove(track) },
                                    onPlayNextClick = { onPlayNext(track) },
                                    onAddToQueueClick = { onAddToQueue(track) },
                                    onAddToPlaylistClick = { playlistTargetTrack = track },
                                    onOpenArtistClick = onOpenArtistDetail?.takeIf {
                                        track.artistName.isNotBlank() &&
                                            !track.artistName.equals("Unknown Artist", ignoreCase = true)
                                    }?.let { open -> { open(track.artistName, track.channelId) } },
                                    onOpenAlbumClick = onOpenAlbumDetail?.takeIf { track.albumId.isNotBlank() }
                                        ?.let { open ->
                                            { open(track.albumId, track.albumName.ifBlank { track.title }, track.artistName) }
                                        },
                                    onRemoveFromPlaylistClick = if (uiState.isEditable) {
                                        { onRemoveTrack(track.id) }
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
                            onDownloadSelectedTracks(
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
        val eligibleCount = uiState.playlist.tracks.count { track ->
            val state = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded
            !track.isLocalDeviceTrack &&
                track.isDownloadAllowed &&
                (state is DownloadState.NotDownloaded || state is DownloadState.Failed)
        }
        MoodConfirmDialog(
            title = "Unduh Semua Lagu Playlist?",
            message = if (eligibleCount > 0) {
                "$eligibleCount lagu akan diunduh ke penyimpanan offline. Pastikan jaringan Wi-Fi atau kuotamu mencukupi."
            } else {
                "Semua lagu yang memenuhi syarat sudah tersimpan offline atau sedang diunduh."
            },
            confirmLabel = if (eligibleCount > 0) "Unduh ($eligibleCount)" else "Lanjutkan",
            isDestructive = false,
            onConfirm = {
                showConfirmDownloadAll = false
                onDownloadAll()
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
                onRemoveTracksBatch(selection.selectedIds.toList())
                selection.exit()
            },
            onDismiss = { showConfirmBulkRemove = false },
        )
    }

    if (showRenameDialog && uiState.isEditable && uiState.playlist != null) {
        var newName by remember(uiState.playlist.name) {
            mutableStateOf(uiState.playlist.name)
        }
        val trimmed = newName.trim()
        MoodContentDialog(
            title = "Ubah Nama Playlist",
            onDismissRequest = { showRenameDialog = false },
            confirmButton = {
                Button(
                    onClick = {
                        onRenamePlaylist(trimmed)
                        showRenameDialog = false
                    },
                    enabled = trimmed.isNotEmpty() && trimmed.length <= 80,
                ) {
                    Text("Simpan")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Batal")
                }
            },
        ) {
            val renameError = when {
                trimmed.isEmpty() -> "Nama playlist tidak boleh kosong"
                trimmed.length > 80 -> "Maksimal 80 karakter"
                else -> null
            }
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text("Nama playlist") },
                isError = renameError != null,
                supportingText = renameError?.let { err -> { Text(err) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showDeleteDialog && uiState.isEditable && uiState.playlist != null) {
        MoodConfirmDialog(
            title = "Hapus Playlist?",
            message = "\"${uiState.playlist.name}\" akan dihapus permanen dari koleksimu.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = {
                showDeleteDialog = false
                onDeletePlaylist()
            },
            onDismiss = { showDeleteDialog = false },
        )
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
