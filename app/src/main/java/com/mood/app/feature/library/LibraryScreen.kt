package com.mood.app.feature.library

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import com.mood.app.ui.components.BulkActionBar
import com.mood.app.ui.components.BulkActionSpec
import com.mood.app.ui.components.ContextualSelectionTopBar
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.components.UserPlaylistRow
import com.mood.app.ui.components.rememberSelectionModeState

/** Library hub with Liked Songs, User Playlists (create/delete), Offline Downloads, and Sign Out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onPlaylistClick: (playlistId: String, source: PlaylistSource) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenInsights: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    requestedTab: LibraryTab? = null,
    onConsumeRequestedTab: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showConfirmDownloadAllLiked by remember { mutableStateOf(false) }
    var showConfirmBulkDelete by remember { mutableStateOf(false) }
    var showConfirmClearAllDownloads by remember { mutableStateOf(false) }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }
    var playlistTargetTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    val selection = rememberSelectionModeState()

    BackHandler(enabled = selection.isActive) {
        selection.exit()
    }

    LaunchedEffect(uiState.selectedTab) {
        selection.exit()
    }

    LaunchedEffect(requestedTab) {
        if (requestedTab != null) {
            viewModel.selectTab(requestedTab)
            onConsumeRequestedTab()
        }
    }

    val activeSelectableIds = when (uiState.selectedTab) {
        LibraryTab.LIKED -> uiState.likedTracks.map { it.id }
        LibraryTab.PLAYLISTS -> uiState.playlists.map { it.id }
        LibraryTab.DOWNLOADS -> uiState.downloadedTracks.map { it.id }
        LibraryTab.LOCAL -> emptyList()
    }
    LaunchedEffect(activeSelectableIds) {
        if (selection.isActive) {
            selection.pruneMissing(activeSelectableIds.toSet())
        }
    }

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

    val listBottomPadding = contentPadding.calculateBottomPadding() + if (selection.isActive) 92.dp else 24.dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (selection.isActive) {
                val allReachable = activeSelectableIds.take(selection.maxSelection)
                val allSelected = allReachable.isNotEmpty() && allReachable.all { selection.isSelected(it) }
                ContextualSelectionTopBar(
                    selectedCount = selection.count,
                    allSelected = allSelected,
                    onClose = selection::exit,
                    onToggleSelectAll = {
                        val ok = selection.toggleSelectAll(activeSelectableIds)
                        if (!ok) {
                            onShowMessage("Maksimal ${selection.maxSelection} item dipilih sekaligus")
                        }
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Koleksi Anda",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        val subtitle = uiState.userDisplayName?.takeIf { it.isNotBlank() }
                            ?: uiState.userEmail
                            ?: "Sudah masuk"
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
                                contentDescription = "Buka Statistik MOOD",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "Buka pengaturan",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { showSignOutDialog = true }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Logout,
                                contentDescription = "Keluar akun",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                items = LibraryTab.entries,
                key = { it.name },
            ) { tab ->
                val count = when (tab) {
                    LibraryTab.LIKED -> uiState.likedTracks.size
                    LibraryTab.PLAYLISTS -> uiState.playlists.size
                    LibraryTab.DOWNLOADS -> uiState.downloadedTracks.size
                    LibraryTab.LOCAL -> uiState.localTracks.size
                }
                val labelText = if (count > 0) "${tab.label} ($count)" else tab.label
                FilterChip(
                    selected = uiState.selectedTab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    label = {
                        Text(
                            text = labelText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        when (uiState.selectedTab) {
            LibraryTab.LIKED -> {
                if (uiState.likedTracks.isEmpty()) {
                    MoodEmptyState(
                        title = "Belum ada lagu disukai",
                        subtitle = "Ketuk ikon hati pada lagu mana saja untuk menyimpannya di sini.",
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
                            onClick = { showConfirmDownloadAllLiked = true },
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
                            Text("Unduh Semua")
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
                                selectionMode = selection.isActive,
                                isSelected = selection.isSelected(track.id),
                                onClick = {
                                    if (selection.isActive) {
                                        selection.toggle(track.id)
                                    } else {
                                        viewModel.playTrackList(uiState.likedTracks, index)
                                    }
                                },
                                onLongClick = { selection.start(track.id) },
                                onToggleLike = { viewModel.toggleLike(track) },
                                onDownloadClick = { viewModel.downloadOrRemove(track) },
                                onPlayNextClick = { viewModel.playNext(track) },
                                onAddToQueueClick = { viewModel.addToQueue(track) },
                                onAddToPlaylistClick = { playlistTargetTracks = listOf(track) },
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
                        Text("Playlist Baru")
                    }
                }

                if (uiState.playlists.isEmpty()) {
                    MoodEmptyState(
                        title = "Belum ada playlist",
                        subtitle = "Buat playlist kustom untuk mengumpulkan lagu favoritmu.",
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        actionLabel = "Buat Playlist",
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
                                selectionMode = selection.isActive,
                                isSelected = selection.isSelected(playlist.id),
                                onClick = {
                                    if (selection.isActive) {
                                        selection.toggle(playlist.id)
                                    } else {
                                        onPlaylistClick(playlist.id, PlaylistSource.USER_LIBRARY)
                                    }
                                },
                                onLongClick = { selection.start(playlist.id) },
                                onDeleteClick = { playlistToDelete = playlist },
                            )
                        }
                    }
                }
            }
            LibraryTab.DOWNLOADS -> {
                if (uiState.downloadedTracks.isEmpty()) {
                    MoodEmptyState(
                        title = "Belum ada unduhan offline",
                        subtitle = "Unduh lagu dari Home, Search, atau Playlist untuk didengarkan tanpa internet.",
                        icon = Icons.Rounded.DownloadDone,
                    )
                } else {
                    if (!selection.isActive) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${uiState.downloadedTracks.size} lagu offline · Tahan untuk pilih banyak",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { showConfirmClearAllDownloads = true }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Hapus Semua",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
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
                                selectionMode = selection.isActive,
                                isSelected = selection.isSelected(track.id),
                                onClick = {
                                    if (selection.isActive) {
                                        selection.toggle(track.id)
                                    } else {
                                        viewModel.playTrackList(uiState.downloadedTracks, index)
                                    }
                                },
                                onLongClick = { selection.start(track.id) },
                                onToggleLike = { viewModel.toggleLike(track) },
                                onDownloadClick = { viewModel.removeDownload(track.id) },
                                onPlayNextClick = { viewModel.playNext(track) },
                                onAddToQueueClick = { viewModel.addToQueue(track) },
                                onAddToPlaylistClick = { playlistTargetTracks = listOf(track) },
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

                        PullToRefreshBox(
                            isRefreshing = uiState.isScanningLocalAudio && uiState.localTracks.isNotEmpty(),
                            onRefresh = { viewModel.refreshLocalAudio(silent = false) },
                            modifier = Modifier.fillMaxSize(),
                        ) {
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
                                        onAddToPlaylistClick = { playlistTargetTracks = listOf(track) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        if (selection.isActive && selection.count > 0) {
            val selectedIdSet = selection.selectedIds.toSet()
            val actions = when (uiState.selectedTab) {
                LibraryTab.DOWNLOADS -> listOf(
                    BulkActionSpec(
                        label = "Playlist",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        onClick = {
                            val targets = uiState.downloadedTracks.filter { it.id in selectedIdSet }
                            if (targets.isNotEmpty()) playlistTargetTracks = targets
                        },
                    ),
                    BulkActionSpec(
                        label = "Hapus (${selection.count})",
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        onClick = { showConfirmBulkDelete = true },
                    ),
                )
                LibraryTab.LIKED -> listOf(
                    BulkActionSpec(
                        label = "Unduh",
                        icon = Icons.Rounded.Download,
                        onClick = {
                            val targets = uiState.likedTracks.filter { it.id in selectedIdSet }
                            viewModel.downloadSelectedTracks(targets)
                            selection.exit()
                        },
                    ),
                    BulkActionSpec(
                        label = "Playlist",
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        onClick = {
                            val targets = uiState.likedTracks.filter { it.id in selectedIdSet }
                            if (targets.isNotEmpty()) playlistTargetTracks = targets
                        },
                    ),
                    BulkActionSpec(
                        label = "Hapus (${selection.count})",
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        onClick = { showConfirmBulkDelete = true },
                    ),
                )
                LibraryTab.PLAYLISTS -> listOf(
                    BulkActionSpec(
                        label = "Hapus Playlist (${selection.count})",
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        onClick = { showConfirmBulkDelete = true },
                    ),
                )
                LibraryTab.LOCAL -> emptyList()
            }
            if (actions.isNotEmpty()) {
                BulkActionBar(
                    actions = actions,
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
    }

    if (showConfirmDownloadAllLiked) {
        val eligibleCount = uiState.likedTracks.count { track ->
            val state = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded
            !track.isLocalDeviceTrack &&
                track.isDownloadAllowed &&
                (state is DownloadState.NotDownloaded || state is DownloadState.Failed)
        }
        MoodConfirmDialog(
            title = "Unduh Semua Lagu Favorit?",
            message = if (eligibleCount > 0) {
                "$eligibleCount lagu akan diunduh ke penyimpanan offline. Pastikan kuota atau jaringan Wi-Fi tersedia."
            } else {
                "Semua lagu favorit yang memenuhi syarat sudah tersimpan offline atau sedang diunduh."
            },
            confirmLabel = if (eligibleCount > 0) "Unduh ($eligibleCount)" else "Lanjutkan",
            isDestructive = false,
            onConfirm = {
                showConfirmDownloadAllLiked = false
                viewModel.downloadAllLiked()
            },
            onDismiss = { showConfirmDownloadAllLiked = false },
        )
    }

    if (showConfirmClearAllDownloads) {
        val allIds = uiState.downloadedTracks.map { it.id }
        MoodConfirmDialog(
            title = "Hapus Semua Unduhan Offline?",
            message = "Seluruh ${allIds.size} file audio offline akan dihapus dari penyimpanan perangkat.",
            confirmLabel = "Hapus Semua",
            isDestructive = true,
            onConfirm = {
                showConfirmClearAllDownloads = false
                viewModel.removeDownloadsBatch(allIds)
            },
            onDismiss = { showConfirmClearAllDownloads = false },
        )
    }

    if (showConfirmBulkDelete && selection.count > 0) {
        val selectedIdSet = selection.selectedIds.toSet()
        val (title, message) = when (uiState.selectedTab) {
            LibraryTab.DOWNLOADS -> "Hapus ${selection.count} Unduhan?" to
                "${selection.count} file audio offline terpilih akan dihapus dari perangkat."
            LibraryTab.LIKED -> "Hapus ${selection.count} Lagu Favorit?" to
                "${selection.count} lagu terpilih akan dihapus dari daftar Lagu Disukai."
            LibraryTab.PLAYLISTS -> "Hapus ${selection.count} Playlist?" to
                "${selection.count} playlist terpilih akan dihapus permanen dari pustaka Anda."
            LibraryTab.LOCAL -> "" to ""
        }
        if (title.isNotEmpty()) {
            MoodConfirmDialog(
                title = title,
                message = message,
                confirmLabel = "Hapus (${selection.count})",
                isDestructive = true,
                onConfirm = {
                    showConfirmBulkDelete = false
                    when (uiState.selectedTab) {
                        LibraryTab.DOWNLOADS -> viewModel.removeDownloadsBatch(selection.selectedIds.toList())
                        LibraryTab.LIKED -> viewModel.unlikeTracksBatch(
                            uiState.likedTracks.filter { it.id in selectedIdSet },
                        )
                        LibraryTab.PLAYLISTS -> viewModel.deletePlaylistsBatch(selection.selectedIds.toList())
                        LibraryTab.LOCAL -> Unit
                    }
                    selection.exit()
                },
                onDismiss = { showConfirmBulkDelete = false },
            )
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
        MoodConfirmDialog(
            title = "Hapus Playlist?",
            message = "\"${target.name}\" akan dihapus permanen dari pustaka Anda.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onConfirm = {
                viewModel.deletePlaylist(target.id)
                playlistToDelete = null
            },
            onDismiss = { playlistToDelete = null },
        )
    }

    if (showSignOutDialog) {
        MoodConfirmDialog(
            title = "Keluar dari MOOD?",
            message = "Pemutaran akan dihentikan. Pustaka yang sudah tersinkron tetap tersimpan di akun Anda.",
            confirmLabel = "Keluar",
            isDestructive = true,
            onConfirm = {
                showSignOutDialog = false
                viewModel.signOut()
            },
            onDismiss = { showSignOutDialog = false },
        )
    }

    if (playlistTargetTracks.isNotEmpty()) {
        val targets = playlistTargetTracks
        AddToPlaylistSheet(
            track = targets.first(),
            playlists = uiState.playlists,
            onSelectPlaylist = { playlist ->
                if (targets.size == 1) {
                    viewModel.addToPlaylist(playlist.id, targets.first())
                } else {
                    viewModel.addTracksToPlaylistBatch(playlist.id, targets)
                    selection.exit()
                }
            },
            onCreateNewPlaylistClick = { showCreatePlaylistDialog = true },
            onDismiss = { playlistTargetTracks = emptyList() },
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
        title = { Text("Buat Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nama playlist") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Deskripsi (opsional)") },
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
                Text("Buat")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal")
            }
        },
    )
}
