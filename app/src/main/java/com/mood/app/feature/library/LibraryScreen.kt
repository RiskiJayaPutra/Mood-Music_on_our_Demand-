package com.mood.app.feature.library

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.mood.app.ui.navigation.MoodBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.data.local.media.LocalAudioPermissionHelper
import com.mood.app.ui.components.MoodContentDialog
import com.mood.app.ui.components.MoodFilterChip
import com.mood.app.ui.components.MoodLinearProgressBar
import com.mood.app.data.local.media.MediaStoreTrackMapper
import com.mood.app.domain.model.ActiveDownloadItem
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.FollowedArtist
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.formatDownloadBytes
import com.mood.app.domain.model.formatDownloadSpeed
import com.mood.app.domain.recommendation.SmartAutoPlaylist
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.BulkActionBar
import com.mood.app.ui.components.BulkActionSpec
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.ContextualSelectionTopBar
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.components.UserPlaylistRow
import com.mood.app.ui.components.rememberSelectionModeState
import com.mood.app.ui.navigation.LocalShowUndoSnackbar
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.theme.LocalIsDarkTheme
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.theme.MoodSpacing
import com.mood.app.ui.theme.MoodTestTags
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt

/** Library hub with Liked Songs, User Playlists (create/delete), Offline Downloads, and Sign Out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onPlaylistClick: (playlistId: String, source: PlaylistSource) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenInsights: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    requestedTab: LibraryTab? = null,
    onConsumeRequestedTab: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val showUndoSnackbar = LocalShowUndoSnackbar.current
    var showCreatePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var showImportPlaylistSheet by rememberSaveable { mutableStateOf(false) }
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showConfirmDownloadAllLiked by remember { mutableStateOf(false) }
    var showConfirmBulkDelete by remember { mutableStateOf(false) }
    var showConfirmClearAllDownloads by remember { mutableStateOf(false) }
    var showFolderExcludeDialog by remember { mutableStateOf(false) }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }
    var playlistTargetTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    val selection = rememberSelectionModeState()

    MoodBackHandler(enabled = selection.isActive) {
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
        LibraryTab.ARTISTS -> emptyList()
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

    CollectUiEvents(
        events = viewModel.events,
        onEvent = onShowMessage,
    )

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
                            text = "Koleksi",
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
                    }
                }
            }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .testTag(MoodTestTags.LIBRARY_TABS),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibraryTab.entries.forEach { tab ->
                val activeDownloadCount = uiState.activeDownloads.size
                val labelText = when (tab) {
                    LibraryTab.DOWNLOADS -> when {
                        activeDownloadCount > 0 && uiState.downloadedTracks.isNotEmpty() ->
                            "${tab.label} (${uiState.downloadedTracks.size} + $activeDownloadCount)"
                        activeDownloadCount > 0 ->
                            "${tab.label} ($activeDownloadCount)"
                        uiState.downloadedTracks.isNotEmpty() ->
                            "${tab.label} (${uiState.downloadedTracks.size})"
                        else -> tab.label
                    }
                    else -> {
                        val count = when (tab) {
                            LibraryTab.LIKED -> uiState.likedTracks.size
                            LibraryTab.PLAYLISTS -> uiState.playlists.size
                            LibraryTab.ARTISTS -> uiState.followedArtists.size
                            LibraryTab.DOWNLOADS -> 0
                            LibraryTab.LOCAL -> uiState.localTracks.size
                        }
                        if (count > 0) "${tab.label} ($count)" else tab.label
                    }
                }
                val hasActiveTransfer = tab == LibraryTab.DOWNLOADS && uiState.activeDownloads.any {
                    it.state is DownloadState.Downloading || it.state is DownloadState.Queued
                }
                val hasOnlyFailedDownloads = tab == LibraryTab.DOWNLOADS &&
                    activeDownloadCount > 0 && !hasActiveTransfer
                MoodFilterChip(
                    selected = uiState.selectedTab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    label = labelText,
                    leadingIcon = when {
                        hasActiveTransfer -> {
                            {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        }
                        hasOnlyFailedDownloads -> {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        else -> null
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (!uiState.errorMessage.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = uiState.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        val showInitialSkeleton = uiState.isLoading && when (uiState.selectedTab) {
            LibraryTab.LIKED -> uiState.likedTracks.isEmpty()
            LibraryTab.PLAYLISTS -> uiState.playlists.isEmpty() && uiState.smartAutoPlaylists.isEmpty()
            LibraryTab.ARTISTS -> uiState.followedArtists.isEmpty()
            LibraryTab.DOWNLOADS -> uiState.downloadedTracks.isEmpty() && uiState.activeDownloads.isEmpty()
            LibraryTab.LOCAL -> false
        }
        val reducedMotion = LocalReducedMotion.current
        if (showInitialSkeleton) {
            TrackListSkeleton(itemCount = 6)
        } else {
            // MOT-005: subtle reduced-motion-aware crossfade between Library tabs
            AnimatedContent(
                targetState = uiState.selectedTab,
                transitionSpec = {
                    val ms = if (reducedMotion) 0 else 160
                    fadeIn(tween(ms)) togetherWith fadeOut(tween(ms))
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                label = "LibraryTabCrossfade",
            ) { activeTab ->
                Column(modifier = Modifier.fillMaxSize()) {
                when (activeTab) {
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
                                text = "${uiState.likedTracks.size} lagu favorit",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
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
                        contentPadding = PaddingValues(top = 4.dp, bottom = listBottomPadding),
                    ) {
                        itemsIndexed(
                            items = uiState.likedTracks,
                            key = { _, track -> track.id },
                            contentType = { _, _ -> "liked-track" },
                        ) { index, track ->
                            val isSelected = selection.isActive && selection.isSelected(track.id)
                            LibraryItemCard(isSelected = isSelected) {
                                TrackRow(
                                    track = track,
                                    isLiked = true,
                                    downloadState = uiState.downloadStates[track.id] ?: DownloadState.NotDownloaded,
                                    selectionMode = selection.isActive,
                                    isSelected = isSelected,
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
            LibraryTab.PLAYLISTS -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { showImportPlaylistSheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Impor URL")
                    }
                    OutlinedButton(onClick = { showCreatePlaylistDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Playlist Baru")
                    }
                }

                val useTwoPanePlaylists = LocalWindowWidthClass.current.isExpanded && !selection.isActive
                LaunchedEffect(useTwoPanePlaylists, uiState.playlists, uiState.selectedTabletPlaylistId) {
                    if (useTwoPanePlaylists) {
                        val currentId = uiState.selectedTabletPlaylistId
                        val stillExists = currentId != null && uiState.playlists.any { it.id == currentId }
                        if (!stillExists) {
                            viewModel.selectTabletPlaylist(uiState.playlists.firstOrNull()?.id)
                        }
                    }
                }

                if (uiState.playlists.isEmpty() && uiState.smartAutoPlaylists.isEmpty()) {
                    MoodEmptyState(
                        title = "Belum ada playlist",
                        subtitle = "Buat playlist kustom untuk mengumpulkan lagu favoritmu.",
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        actionLabel = "Buat Playlist",
                        onAction = { showCreatePlaylistDialog = true },
                    )
                } else {
                    val masterPlaylistsList: @Composable (Modifier) -> Unit = { listModifier ->
                        LazyColumn(
                            modifier = listModifier,
                            contentPadding = PaddingValues(bottom = listBottomPadding),
                        ) {
                            if (uiState.smartAutoPlaylists.isNotEmpty() && !selection.isActive) {
                                item(key = "smart-auto-playlists-header") {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoMode,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = "Mix Pintar MOOD",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.semantics { heading() },
                                        )
                                    }
                                }
                                item(key = "smart-auto-playlists-row") {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.padding(bottom = 14.dp),
                                    ) {
                                        items(
                                            items = uiState.smartAutoPlaylists,
                                            key = { mix -> mix.id },
                                            contentType = { "smart-mix" },
                                        ) { mix ->
                                            SmartAutoPlaylistCard(
                                                mix = mix,
                                                onPlayClick = {
                                                    viewModel.playTrackList(mix.tracks, startIndex = 0)
                                                    onShowMessage("Memutar ${mix.title}")
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            if (uiState.playlists.isEmpty()) {
                                item(key = "user-playlists-empty-hint") {
                                    MoodEmptyState(
                                        title = "Belum ada playlist kustom",
                                        subtitle = "Buat playlist kustom untuk mengumpulkan lagu favoritmu.",
                                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                        actionLabel = "Buat Playlist",
                                        onAction = { showCreatePlaylistDialog = true },
                                    )
                                }
                            } else {
                                items(
                                    items = uiState.playlists,
                                    key = { playlist -> playlist.id },
                                    contentType = { "playlist-row" },
                                ) { playlist ->
                                    val isSelected = if (selection.isActive) {
                                        selection.isSelected(playlist.id)
                                    } else {
                                        useTwoPanePlaylists && uiState.selectedTabletPlaylistId == playlist.id
                                    }
                                    LibraryItemCard(isSelected = isSelected) {
                                        UserPlaylistRow(
                                            playlist = playlist,
                                            selectionMode = selection.isActive,
                                            isSelected = isSelected,
                                            onClick = {
                                                if (selection.isActive) {
                                                    selection.toggle(playlist.id)
                                                } else if (useTwoPanePlaylists) {
                                                    viewModel.selectTabletPlaylist(playlist.id)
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
                    }

                    if (useTwoPanePlaylists) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            masterPlaylistsList(Modifier.weight(0.42f).fillMaxSize())
                            VerticalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                            LibraryTabletPlaylistDetailPane(
                                playlist = uiState.selectedTabletPlaylist,
                                likedTrackIds = uiState.likedTrackIds,
                                downloadStates = uiState.downloadStates,
                                listBottomPadding = listBottomPadding,
                                onPlayTrackAt = { tracks, index -> viewModel.playTrackList(tracks, index) },
                                onShufflePlay = { tracks ->
                                    val shuffled = tracks.shuffled()
                                    viewModel.playTrackList(shuffled, startIndex = 0)
                                },
                                onOpenFullDetail = { playlistId ->
                                    onPlaylistClick(playlistId, PlaylistSource.USER_LIBRARY)
                                },
                                onToggleLike = viewModel::toggleLike,
                                onDownloadClick = viewModel::downloadOrRemove,
                                onPlayNext = viewModel::playNext,
                                onAddToQueue = viewModel::addToQueue,
                                onAddToPlaylist = { track -> playlistTargetTracks = listOf(track) },
                                onOpenArtistDetail = onOpenArtistDetail,
                                onOpenAlbumDetail = onOpenAlbumDetail,
                                modifier = Modifier.weight(0.58f),
                            )
                        }
                    } else {
                        masterPlaylistsList(Modifier.fillMaxSize())
                    }
                }
            }
            LibraryTab.ARTISTS -> {
                if (uiState.followedArtists.isEmpty()) {
                    MoodEmptyState(
                        title = "Belum ada artis yang diikuti",
                        subtitle = "Buka halaman profil artis lalu ketuk Ikuti untuk menyimpan artis favoritmu di sini.",
                        icon = Icons.Rounded.Person,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 4.dp, bottom = listBottomPadding),
                    ) {
                        items(
                            items = uiState.followedArtists,
                            key = { artist -> artist.artistKey },
                            contentType = { "followed-artist" },
                        ) { artist ->
                            LibraryItemCard {
                                FollowedArtistRow(
                                    artist = artist,
                                    clickable = onOpenArtistDetail != null,
                                    onClick = {
                                        onOpenArtistDetail?.invoke(artist.artistName, artist.channelId)
                                    },
                                    onUnfollowClick = {
                                        if (showUndoSnackbar != null) {
                                            viewModel.unfollowArtist(artist, emitEvent = false)
                                            showUndoSnackbar("Berhenti mengikuti ${artist.artistName}") {
                                                viewModel.followArtist(artist)
                                            }
                                        } else {
                                            viewModel.unfollowArtist(artist)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            LibraryTab.DOWNLOADS -> {
                if (uiState.activeDownloads.isEmpty() && uiState.downloadedTracks.isEmpty()) {
                    MoodEmptyState(
                        title = "Belum ada unduhan offline",
                        subtitle = "Unduh lagu dari Home, Search, atau Playlist untuk didengarkan tanpa internet.",
                        icon = Icons.Rounded.DownloadDone,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = listBottomPadding),
                    ) {
                        if (uiState.activeDownloads.isNotEmpty()) {
                            item(key = "active-downloads-header") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "Antrean Unduhan (${uiState.activeDownloads.size})",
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
                                items = uiState.activeDownloads,
                                key = { item -> "active_dl_${item.track.id}" },
                                contentType = { "active-download" },
                            ) { item ->
                                ActiveDownloadQueueCard(
                                    item = item,
                                    onCancel = { viewModel.cancelOrRemoveDownload(item.track.id) },
                                    onRetry = { viewModel.retryDownload(item.track) },
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                                )
                            }
                            if (uiState.downloadedTracks.isNotEmpty()) {
                                item(key = "active-completed-spacer") {
                                    Spacer(modifier = Modifier.height(10.dp))
                                }
                            }
                        }

                        if (uiState.downloadedTracks.isNotEmpty()) {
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
                                            text = "Tersimpan Offline (${uiState.downloadedTracks.size})",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onBackground,
                                        )
                                        Text(
                                            text = "Tahan untuk pilih banyak",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (!selection.isActive) {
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
                            }

                            itemsIndexed(
                                items = uiState.downloadedTracks,
                                key = { _, track -> track.id },
                                contentType = { _, _ -> "downloaded-track" },
                            ) { index, track ->
                                val isSelected = selection.isActive && selection.isSelected(track.id)
                                LibraryItemCard(isSelected = isSelected) {
                                    TrackRow(
                                        track = track,
                                        isLiked = track.id in uiState.likedTrackIds,
                                        downloadState = uiState.downloadStates[track.id] ?: DownloadState.Completed,
                                        selectionMode = selection.isActive,
                                        isSelected = isSelected,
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
                    uiState.localTracks.isEmpty() && uiState.excludedLocalFolders.isEmpty() -> {
                        MoodEmptyState(
                            title = "Belum ada lagu lokal",
                            subtitle = "Tidak ditemukan file audio musik (>5 detik) di penyimpanan perangkat.",
                            icon = Icons.Rounded.FolderOpen,
                            actionLabel = "Pindai Ulang",
                            onAction = { viewModel.refreshLocalAudio(silent = false) },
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
                            onRefresh = { viewModel.refreshLocalAudio(silent = false) },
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
                                            text = "${visibleTracks.size} lagu di perangkat",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (uiState.discoveredLocalFolders.isNotEmpty() || uiState.excludedLocalFolders.isNotEmpty()) {
                                                OutlinedButton(
                                                    onClick = { showFolderExcludeDialog = true },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.FolderOff,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    val excludedCount = uiState.excludedLocalFolders.size
                                                    Text(if (excludedCount > 0) "Folder ($excludedCount)" else "Folder")
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { viewModel.refreshLocalAudio(silent = false) },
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
                                                Text("Pindai")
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
                                                MoodFilterChip(
                                                    selected = false,
                                                    onClick = {
                                                        if (showUndoSnackbar != null) {
                                                            viewModel.toggleExcludeLocalFolder(noiseFolder, emitEvent = false)
                                                            showUndoSnackbar("Folder \"$noiseFolder\" disembunyikan") {
                                                                viewModel.toggleExcludeLocalFolder(noiseFolder, emitEvent = false)
                                                            }
                                                        } else {
                                                            viewModel.toggleExcludeLocalFolder(noiseFolder)
                                                        }
                                                    },
                                                    label = "Sembunyikan $noiseFolder",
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
                                                    onClick = { viewModel.selectLocalFolder(null) },
                                                    label = "Semua Folder",
                                                )
                                            }
                                            items(
                                                items = visibleFolders,
                                                key = { folder -> "folder_$folder" },
                                                contentType = { "folder-chip" },
                                            ) { folder ->
                                                MoodFilterChip(
                                                    selected = uiState.selectedLocalFolder.equals(folder, ignoreCase = true),
                                                    onClick = { viewModel.selectLocalFolder(folder) },
                                                    label = folder,
                                                )
                                            }
                                        }
                                    }
                                }

                                if (visibleTracks.isEmpty()) {
                                    item(key = "local-all-excluded-empty", contentType = "empty") {
                                        MoodEmptyState(
                                            title = "Semua folder disembunyikan",
                                            subtitle = "Tampilkan kembali folder audio yang dikecualikan untuk melihat musik lokal.",
                                            icon = Icons.Rounded.FolderOff,
                                            actionLabel = "Tampilkan Semua Folder",
                                            onAction = viewModel::clearExcludedLocalFolders,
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
                                                    onClick = { viewModel.playTrackList(visibleTracks, index) },
                                                    onToggleLike = { viewModel.toggleLike(track) },
                                                    onDownloadClick = {},
                                                    onPlayNextClick = { viewModel.playNext(track) },
                                                    onAddToQueueClick = { viewModel.addToQueue(track) },
                                                    onAddToPlaylistClick = { playlistTargetTracks = listOf(track) },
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
                LibraryTab.ARTISTS,
                LibraryTab.LOCAL,
                -> emptyList()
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
                "${selection.count} playlist terpilih akan dihapus permanen dari koleksimu."
            LibraryTab.ARTISTS,
            LibraryTab.LOCAL,
            -> "" to ""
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
                        LibraryTab.ARTISTS,
                        LibraryTab.LOCAL,
                        -> Unit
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

    if (showImportPlaylistSheet || uiState.importProgress != null) {
        ImportPlaylistSheet(
            importProgress = uiState.importProgress,
            onStartImport = { rawUrl, customName ->
                viewModel.startPlaylistImport(rawUrl, customName)
            },
            onOpenPlaylist = { playlistId ->
                showImportPlaylistSheet = false
                viewModel.dismissImportProgress()
                onPlaylistClick(playlistId, PlaylistSource.USER_LIBRARY)
            },
            onDismiss = {
                showImportPlaylistSheet = false
                viewModel.dismissImportProgress()
            },
        )
    }

    playlistToDelete?.let { target ->
        MoodConfirmDialog(
            title = "Hapus Playlist?",
            message = "\"${target.name}\" akan dihapus permanen dari koleksimu.",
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
            message = "Pemutaran akan dihentikan. Koleksi yang sudah tersinkron tetap tersimpan di akunmu.",
            confirmLabel = "Keluar",
            isDestructive = true,
            onConfirm = {
                showSignOutDialog = false
                viewModel.signOut()
            },
            onDismiss = { showSignOutDialog = false },
        )
    }

    if (showFolderExcludeDialog) {
        LocalFolderExcludeDialog(
            discoveredFolders = uiState.discoveredLocalFolders,
            excludedFolders = uiState.excludedLocalFolders,
            onToggleExclude = viewModel::toggleExcludeLocalFolder,
            onClearAll = {
                viewModel.clearExcludedLocalFolders()
                showFolderExcludeDialog = false
            },
            onDismiss = { showFolderExcludeDialog = false },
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
private fun FollowedArtistRow(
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
                text = "Artis diikuti",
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
                contentDescription = "Berhenti mengikuti ${artist.artistName}",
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
private fun LibraryItemCard(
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
private fun ActiveDownloadQueueCard(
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
            val speedSuffix = if (speedLabel.isNotEmpty()) " · $speedLabel" else ""
            when {
                item.contentLength > 0L ->
                    "$percent% · ${formatDownloadBytes(item.bytesDownloaded)} / ${formatDownloadBytes(item.contentLength)}$speedSuffix"
                item.bytesDownloaded > 0L ->
                    "$percent% · ${formatDownloadBytes(item.bytesDownloaded)}$speedSuffix"
                speedLabel.isNotEmpty() ->
                    "Mengunduh $percent% · $speedLabel"
                else -> "Mengunduh $percent%..."
            }
        }
        is DownloadState.Queued -> when {
            item.waitingForWifi -> "Menunggu Wi-Fi..."
            progress > 0f -> "Menunggu antrean · ${(progress * 100f).roundToInt()}%"
            else -> "Menunggu antrean..."
        }
        is DownloadState.Failed -> "Unduhan gagal"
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
                            contentDescription = "Coba Lagi",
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
                        contentDescription = "Batalkan unduhan",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CreatePlaylistDialog(
    onConfirm: (name: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var nameTouched by remember { mutableStateOf(false) }
    var description by remember { mutableStateOf("") }
    val trimmedName = name.trim()
    val nameError = when {
        nameTouched && trimmedName.isEmpty() -> "Nama playlist tidak boleh kosong"
        trimmedName.length > 80 -> "Maksimal 80 karakter"
        else -> null
    }
    val canSubmit = trimmedName.isNotEmpty() && trimmedName.length <= 80

    MoodContentDialog(
        title = "Buat Playlist",
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = { onConfirm(trimmedName, description.trim()) },
                enabled = canSubmit,
            ) {
                Text("Buat")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal")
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
                label = { Text("Nama playlist") },
                isError = nameError != null,
                supportingText = nameError?.let { err -> { Text(err) } },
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
    }
}

@Composable
private fun SmartAutoPlaylistCard(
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
                            contentDescription = "Putar ${mix.title}",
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
private fun LocalFolderExcludeDialog(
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
        title = "Filter Folder Audio Lokal",
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Selesai")
            }
        },
        dismissButton = if (excludedFolders.isNotEmpty()) {
            {
                TextButton(onClick = onClearAll) {
                    Text("Tampilkan Semua")
                }
            }
        } else {
            null
        },
    ) {
        if (allFolders.isEmpty()) {
            Text("Belum ada folder audio yang terdeteksi.")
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
