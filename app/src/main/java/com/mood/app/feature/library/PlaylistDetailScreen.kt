package com.mood.app.feature.library

import android.content.Intent
import com.mood.app.ui.navigation.MoodBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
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
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.components.formatDuration
import com.mood.app.ui.components.rememberLazyListDragDropState
import com.mood.app.ui.components.rememberSelectionModeState
import com.mood.app.ui.motion.rememberMoodHaptics
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shared playlist detail screen: read-only for curated/shared playlists and editable
 * (multi-select, shuffle play, collapsing header, drag-to-reorder) for user playlists.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
                                onClick = {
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
                                        if ((currentPlaylist?.tracks?.size ?: 0) > 1) {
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
                            onRetry = if (!uiState.isEditable) viewModel::retry else null,
                        )
                    }
                }
                loadedPlaylist != null && isReordering -> {
                    PlaylistReorderList(
                        tracks = loadedPlaylist.tracks,
                        bottomPadding = contentPadding.calculateBottomPadding() + 24.dp,
                        onMoveTrack = viewModel::reorderTrack,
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
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TrackArtwork(
                                    artworkUrl = playlist.artworkUrl ?: playlist.tracks.firstOrNull()?.artworkUrl,
                                    contentDescription = "Sampul ${playlist.name}",
                                    fallbackTitle = playlist.name,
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
                                                uiState.isEditable -> "Playlist Kamu"
                                                uiState.isSharedSnapshot -> "Playlist Dibagikan"
                                                else -> "Playlist Pilihan"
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
                                        text = "${playlist.tracks.size} lagu",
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
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Button(
                                        onClick = viewModel::playAll,
                                        modifier = Modifier
                                            .weight(1.1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(24.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = null,
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Putar")
                                    }

                                    OutlinedButton(
                                        onClick = viewModel::shufflePlay,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(24.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Shuffle,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Acak")
                                    }

                                    OutlinedIconButton(
                                        onClick = { showConfirmDownloadAll = true },
                                        enabled = !uiState.isDownloadingAll,
                                        modifier = Modifier.size(48.dp),
                                        shape = CircleShape,
                                        border = BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                                        ),
                                    ) {
                                        if (uiState.isDownloadingAll) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.Download,
                                                contentDescription = "Unduh semua lagu playlist",
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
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
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp),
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
                                    Text("Simpan ke Koleksi Saya")
                                }
                            }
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
                                    onOpenArtistClick = onOpenArtistDetail?.takeIf {
                                        track.artistName.isNotBlank() &&
                                            !track.artistName.equals("Unknown Artist", ignoreCase = true)
                                    }?.let { open -> { open(track.artistName, track.channelId) } },
                                    onOpenAlbumClick = onOpenAlbumDetail?.takeIf { track.albumId.isNotBlank() }
                                        ?.let { open ->
                                            { open(track.albumId, track.albumName.ifBlank { track.title }, track.artistName) }
                                        },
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
                "$eligibleCount lagu akan diunduh ke penyimpanan offline. Pastikan jaringan Wi-Fi atau kuotamu mencukupi."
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
            title = { Text("Ubah Nama Playlist") },
            text = {
                val trimmed = newName.trim()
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
            },
            confirmButton = {
                val trimmed = newName.trim()
                Button(
                    onClick = {
                        viewModel.renamePlaylist(trimmed)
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
        )
    }

    if (showDeleteDialog && uiState.isEditable && uiState.playlist != null) {
        MoodConfirmDialog(
            title = "Hapus Playlist?",
            message = "\"${uiState.playlist?.name}\" akan dihapus permanen dari koleksimu.",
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

@Composable
private fun PlaylistReorderList(
    tracks: List<Track>,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onMoveTrack: (fromIndex: Int, toIndex: Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val moodHaptics = rememberMoodHaptics()
    val reorderTracks = remember { mutableStateListOf<Track>() }
    val overscrollJobHolder = remember { object { var job: Job? = null } }

    val dragDropState = rememberLazyListDragDropState(
        lazyListState = listState,
        scope = scope,
        maxDraggableIndex = { reorderTracks.lastIndex },
        onVisualMove = { from, to ->
            if (from in reorderTracks.indices && to in reorderTracks.indices && from != to) {
                val moved = reorderTracks.removeAt(from)
                reorderTracks.add(to, moved)
                moodHaptics.tick()
            }
        },
        onCommitMove = { startIndex, endIndex ->
            onMoveTrack(startIndex, endIndex)
        },
        onCancelReset = {
            reorderTracks.clear()
            reorderTracks.addAll(tracks)
        },
    )

    LaunchedEffect(tracks, dragDropState.currentIndexOfDraggedItem) {
        if (dragDropState.currentIndexOfDraggedItem == null) {
            reorderTracks.clear()
            reorderTracks.addAll(tracks)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "Tahan lalu geser lagu untuk mengubah urutan playlist.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(dragDropState) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            moodHaptics.dragStart()
                            dragDropState.onDragStart(offset.y)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragDropState.onDrag(dragAmount.y)
                            if (overscrollJobHolder.job?.isActive != true) {
                                dragDropState.checkForOverScroll()
                                    .takeIf { it != 0f }
                                    ?.let { delta ->
                                        overscrollJobHolder.job = scope.launch {
                                            listState.animateScrollBy(delta * 1.3f, tween(150))
                                        }
                                    }
                                    ?: run { overscrollJobHolder.job?.cancel() }
                            }
                        },
                        onDragEnd = {
                            overscrollJobHolder.job?.cancel()
                            dragDropState.onDragInterrupted(end = true)
                        },
                        onDragCancel = {
                            overscrollJobHolder.job?.cancel()
                            dragDropState.onDragInterrupted(end = false)
                        },
                    )
                },
        ) {
            itemsIndexed(
                items = reorderTracks,
                key = { _, track -> track.id },
                contentType = { _, _ -> "reorder_track" },
            ) { index, track ->
                val isDragging = index == dragDropState.currentIndexOfDraggedItem
                val isSettling = index == dragDropState.previouslyDraggedIndex
                val rowModifier = when {
                    isDragging -> Modifier
                        .zIndex(1f)
                        .graphicsLayer { translationY = dragDropState.draggingItemOffset }
                    isSettling -> Modifier
                        .zIndex(0.5f)
                        .graphicsLayer { translationY = dragDropState.settlingOffset.value }
                    else -> Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                }
                val canMoveUp = index > 0
                val canMoveDown = index < reorderTracks.lastIndex
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isDragging) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                    tonalElevation = if (isDragging) 6.dp else 0.dp,
                    modifier = rowModifier
                        .fillMaxWidth()
                        .semantics {
                            customActions = buildList {
                                if (canMoveUp) {
                                    add(
                                        CustomAccessibilityAction(label = "Pindah ke atas") {
                                            onMoveTrack(index, index - 1)
                                            true
                                        },
                                    )
                                }
                                if (canMoveDown) {
                                    add(
                                        CustomAccessibilityAction(label = "Pindah ke bawah") {
                                            onMoveTrack(index, index + 1)
                                            true
                                        },
                                    )
                                }
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DragHandle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        TrackArtwork(
                            artworkUrl = track.artworkUrl,
                            contentDescription = null,
                            fallbackTitle = track.title,
                            sizeDp = 46,
                            cornerDp = 8,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${track.artistName} • ${formatDuration(track.durationSec)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { onMoveTrack(index, index - 1) },
                            enabled = canMoveUp,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowUp,
                                contentDescription = "Pindahkan ${track.title} ke atas",
                                tint = if (canMoveUp) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                },
                            )
                        }
                        IconButton(
                            onClick = { onMoveTrack(index, index + 1) },
                            enabled = canMoveDown,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Pindahkan ${track.title} ke bawah",
                                tint = if (canMoveDown) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
