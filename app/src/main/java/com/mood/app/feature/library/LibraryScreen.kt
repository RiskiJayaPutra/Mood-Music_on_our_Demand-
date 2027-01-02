package com.mood.app.feature.library

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.data.local.media.LocalAudioPermissionHelper
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.FollowedArtist
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.AddToPlaylistSheet
import com.mood.app.ui.components.BulkActionBar
import com.mood.app.ui.components.BulkActionSpec
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.ContextualSelectionTopBar
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodFilterChip
import com.mood.app.ui.components.TrackListSkeleton
import com.mood.app.ui.components.UserPlaylistRow
import com.mood.app.ui.components.rememberSelectionModeState
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.navigation.MoodBackHandler
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.theme.MoodTestTags

/** Library hub with Liked Songs, User Playlists (create/delete), Offline Downloads, and Sign Out. */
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

    LaunchedEffect(requestedTab) {
        if (requestedTab != null) {
            viewModel.selectTab(requestedTab)
            onConsumeRequestedTab()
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

    LibraryScreenContent(
        uiState = uiState,
        onSelectTab = viewModel::selectTab,
        onPlaylistClick = onPlaylistClick,
        onShowMessage = onShowMessage,
        onOpenInsights = onOpenInsights,
        onOpenSettings = onOpenSettings,
        onOpenArtistDetail = onOpenArtistDetail,
        onOpenAlbumDetail = onOpenAlbumDetail,
        onPlayTrackList = { tracks, startIndex -> viewModel.playTrackList(tracks, startIndex) },
        onToggleLike = viewModel::toggleLike,
        onDownloadOrRemove = viewModel::downloadOrRemove,
        onPlayNext = viewModel::playNext,
        onAddToQueue = viewModel::addToQueue,
        onSelectTabletPlaylist = viewModel::selectTabletPlaylist,
        onUnfollowArtist = { artist, emitEvent -> viewModel.unfollowArtist(artist, emitEvent = emitEvent) },
        onFollowArtist = viewModel::followArtist,
        onCancelOrRemoveDownload = viewModel::cancelOrRemoveDownload,
        onRetryDownload = viewModel::retryDownload,
        onRemoveDownload = viewModel::removeDownload,
        onDownloadAllLiked = viewModel::downloadAllLiked,
        onDownloadSelectedTracks = viewModel::downloadSelectedTracks,
        onRemoveDownloadsBatch = viewModel::removeDownloadsBatch,
        onUnlikeTracksBatch = viewModel::unlikeTracksBatch,
        onDeletePlaylistsBatch = viewModel::deletePlaylistsBatch,
        onCreatePlaylist = viewModel::createPlaylist,
        onDeletePlaylist = viewModel::deletePlaylist,
        onAddToPlaylist = viewModel::addToPlaylist,
        onAddTracksToPlaylistBatch = viewModel::addTracksToPlaylistBatch,
        onStartPlaylistImport = viewModel::startPlaylistImport,
        onDismissImportProgress = viewModel::dismissImportProgress,
        onRequestLocalAudioPermission = {
            audioPermissionLauncher.launch(LocalAudioPermissionHelper.requiredPermission())
        },
        onOpenAppSettings = {
            val settingsIntent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            )
            runCatching { context.startActivity(settingsIntent) }
        },
        onRefreshLocalAudio = { silent -> viewModel.refreshLocalAudio(silent = silent) },
        onSelectLocalFolder = viewModel::selectLocalFolder,
        onToggleExcludeLocalFolder = { folder, emitEvent ->
            viewModel.toggleExcludeLocalFolder(folder, emitEvent = emitEvent)
        },
        onClearExcludedLocalFolders = viewModel::clearExcludedLocalFolders,
        onSignOut = viewModel::signOut,
        contentPadding = contentPadding,
    )
}

/**
 * ViewModel-free stateless Library content rendering header, tab strip, error banner,
 * loading/empty states, tab content, bulk selection actions, and library dialogs.
 */
@Composable
fun LibraryScreenContent(
    uiState: LibraryUiState,
    onSelectTab: (LibraryTab) -> Unit = {},
    onPlaylistClick: (playlistId: String, source: PlaylistSource) -> Unit = { _, _ -> },
    onShowMessage: (String) -> Unit = {},
    onOpenInsights: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onOpenAlbumDetail: ((albumId: String, albumTitle: String, artistName: String) -> Unit)? = null,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int) -> Unit = { _, _ -> },
    onToggleLike: (Track) -> Unit = {},
    onDownloadOrRemove: (Track) -> Unit = {},
    onPlayNext: (Track) -> Unit = {},
    onAddToQueue: (Track) -> Unit = {},
    onSelectTabletPlaylist: (String?) -> Unit = {},
    onUnfollowArtist: (artist: FollowedArtist, emitEvent: Boolean) -> Unit = { _, _ -> },
    onFollowArtist: (FollowedArtist) -> Unit = {},
    onCancelOrRemoveDownload: (trackId: String) -> Unit = {},
    onRetryDownload: (Track) -> Unit = {},
    onRemoveDownload: (trackId: String) -> Unit = {},
    onDownloadAllLiked: () -> Unit = {},
    onDownloadSelectedTracks: (List<Track>) -> Unit = {},
    onRemoveDownloadsBatch: (List<String>) -> Unit = {},
    onUnlikeTracksBatch: (List<Track>) -> Unit = {},
    onDeletePlaylistsBatch: (List<String>) -> Unit = {},
    onCreatePlaylist: (name: String, description: String) -> Unit = { _, _ -> },
    onDeletePlaylist: (playlistId: String) -> Unit = {},
    onAddToPlaylist: (playlistId: String, track: Track) -> Unit = { _, _ -> },
    onAddTracksToPlaylistBatch: (playlistId: String, tracks: List<Track>) -> Unit = { _, _ -> },
    onStartPlaylistImport: (rawUrl: String, customName: String?) -> Unit = { _, _ -> },
    onDismissImportProgress: () -> Unit = {},
    onRequestLocalAudioPermission: () -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onRefreshLocalAudio: (silent: Boolean) -> Unit = {},
    onSelectLocalFolder: (String?) -> Unit = {},
    onToggleExcludeLocalFolder: (folderName: String, emitEvent: Boolean) -> Unit = { _, _ -> },
    onClearExcludedLocalFolders: () -> Unit = {},
    onSignOut: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    modifier: Modifier = Modifier,
) {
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

    val listBottomPadding = contentPadding.calculateBottomPadding() + if (selection.isActive) 92.dp else 24.dp

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (selection.isActive) {
                val allReachable = activeSelectableIds.take(selection.maxSelection)
                val allSelected = allReachable.isNotEmpty() && allReachable.all { selection.isSelected(it) }
                val maxSelectionMessage = stringResource(
                    R.string.library_selection_max_items,
                    selection.maxSelection,
                )
                ContextualSelectionTopBar(
                    selectedCount = selection.count,
                    allSelected = allSelected,
                    onClose = selection::exit,
                    onToggleSelectAll = {
                        val ok = selection.toggleSelectAll(activeSelectableIds)
                        if (!ok) {
                            onShowMessage(maxSelectionMessage)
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
                            text = stringResource(R.string.nav_library),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        val subtitle = uiState.userDisplayName?.takeIf { it.isNotBlank() }
                            ?: uiState.userEmail
                            ?: stringResource(R.string.library_signed_in_fallback)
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
                                contentDescription = stringResource(R.string.library_open_insights_cd),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = stringResource(R.string.library_open_settings_cd),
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
                    val tabLabel = stringResource(
                        when (tab) {
                            LibraryTab.LIKED -> R.string.library_tab_liked
                            LibraryTab.PLAYLISTS -> R.string.library_tab_playlists
                            LibraryTab.ARTISTS -> R.string.library_tab_artists
                            LibraryTab.DOWNLOADS -> R.string.library_tab_downloads
                            LibraryTab.LOCAL -> R.string.library_tab_local
                        },
                    )
                    val activeDownloadCount = uiState.activeDownloads.size
                    val labelText = when (tab) {
                        LibraryTab.DOWNLOADS -> when {
                            activeDownloadCount > 0 && uiState.downloadedTracks.isNotEmpty() ->
                                stringResource(
                                    R.string.library_tab_downloads_with_active_format,
                                    tabLabel,
                                    uiState.downloadedTracks.size,
                                    activeDownloadCount,
                                )
                            activeDownloadCount > 0 ->
                                stringResource(
                                    R.string.library_tab_count_format,
                                    tabLabel,
                                    activeDownloadCount,
                                )
                            uiState.downloadedTracks.isNotEmpty() ->
                                stringResource(
                                    R.string.library_tab_count_format,
                                    tabLabel,
                                    uiState.downloadedTracks.size,
                                )
                            else -> tabLabel
                        }
                        else -> {
                            val count = when (tab) {
                                LibraryTab.LIKED -> uiState.likedTracks.size
                                LibraryTab.PLAYLISTS -> uiState.playlists.size
                                LibraryTab.ARTISTS -> uiState.followedArtists.size
                                LibraryTab.DOWNLOADS -> 0
                                LibraryTab.LOCAL -> uiState.localTracks.size
                            }
                            if (count > 0) {
                                stringResource(R.string.library_tab_count_format, tabLabel, count)
                            } else {
                                tabLabel
                            }
                        }
                    }
                    val hasActiveTransfer = tab == LibraryTab.DOWNLOADS && uiState.activeDownloads.any {
                        it.state is DownloadState.Downloading || it.state is DownloadState.Queued
                    }
                    val hasOnlyFailedDownloads = tab == LibraryTab.DOWNLOADS &&
                        activeDownloadCount > 0 && !hasActiveTransfer
                    MoodFilterChip(
                        selected = uiState.selectedTab == tab,
                        onClick = { onSelectTab(tab) },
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
                            LibraryTab.LIKED -> LibraryLikedTabSection(
                                likedTracks = uiState.likedTracks,
                                downloadStates = uiState.downloadStates,
                                isDownloadingAllLiked = uiState.isDownloadingAllLiked,
                                selection = selection,
                                listBottomPadding = listBottomPadding,
                                onRequestDownloadAllLiked = { showConfirmDownloadAllLiked = true },
                                onPlayTrackList = onPlayTrackList,
                                onToggleLike = onToggleLike,
                                onDownloadOrRemove = onDownloadOrRemove,
                                onPlayNext = onPlayNext,
                                onAddToQueue = onAddToQueue,
                                onAddToPlaylistClick = { track -> playlistTargetTracks = listOf(track) },
                                onOpenArtistDetail = onOpenArtistDetail,
                                onOpenAlbumDetail = onOpenAlbumDetail,
                            )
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
                                        Text(stringResource(R.string.library_import_url))
                                    }
                                    OutlinedButton(onClick = { showCreatePlaylistDialog = true }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.library_new_playlist))
                                    }
                                }

                                val useTwoPanePlaylists = LocalWindowWidthClass.current.isExpanded && !selection.isActive
                                LaunchedEffect(useTwoPanePlaylists, uiState.playlists, uiState.selectedTabletPlaylistId) {
                                    if (useTwoPanePlaylists) {
                                        val currentId = uiState.selectedTabletPlaylistId
                                        val stillExists = currentId != null && uiState.playlists.any { it.id == currentId }
                                        if (!stillExists) {
                                            onSelectTabletPlaylist(uiState.playlists.firstOrNull()?.id)
                                        }
                                    }
                                }

                                if (uiState.playlists.isEmpty() && uiState.smartAutoPlaylists.isEmpty()) {
                                    MoodEmptyState(
                                        title = stringResource(R.string.library_playlists_empty_title),
                                        subtitle = stringResource(R.string.library_playlists_empty_subtitle),
                                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                        actionLabel = stringResource(R.string.library_create_playlist),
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
                                                            text = stringResource(R.string.library_smart_mix_section_title),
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
                                                            val playingMixMessage = stringResource(
                                                                R.string.library_smart_mix_playing,
                                                                mix.title,
                                                            )
                                                            SmartAutoPlaylistCard(
                                                                mix = mix,
                                                                onPlayClick = {
                                                                    onPlayTrackList(mix.tracks, 0)
                                                                    onShowMessage(playingMixMessage)
                                                                },
                                                            )
                                                        }
                                                    }
                                                }
                                            }

                                            if (uiState.playlists.isEmpty()) {
                                                item(key = "user-playlists-empty-hint") {
                                                    MoodEmptyState(
                                                        title = stringResource(R.string.library_custom_playlists_empty_title),
                                                        subtitle = stringResource(R.string.library_playlists_empty_subtitle),
                                                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                                        actionLabel = stringResource(R.string.library_create_playlist),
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
                                                                    onSelectTabletPlaylist(playlist.id)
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
                                                onPlayTrackAt = onPlayTrackList,
                                                onShufflePlay = { tracks ->
                                                    val shuffled = tracks.shuffled()
                                                    onPlayTrackList(shuffled, 0)
                                                },
                                                onOpenFullDetail = { playlistId ->
                                                    onPlaylistClick(playlistId, PlaylistSource.USER_LIBRARY)
                                                },
                                                onToggleLike = onToggleLike,
                                                onDownloadClick = onDownloadOrRemove,
                                                onPlayNext = onPlayNext,
                                                onAddToQueue = onAddToQueue,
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
                            LibraryTab.ARTISTS -> LibraryFollowedArtistsTabSection(
                                followedArtists = uiState.followedArtists,
                                listBottomPadding = listBottomPadding,
                                onOpenArtistDetail = onOpenArtistDetail,
                                onUnfollowArtist = onUnfollowArtist,
                                onFollowArtist = onFollowArtist,
                            )
                            LibraryTab.DOWNLOADS -> LibraryDownloadsTabSection(
                                activeDownloads = uiState.activeDownloads,
                                downloadedTracks = uiState.downloadedTracks,
                                likedTrackIds = uiState.likedTrackIds,
                                downloadStates = uiState.downloadStates,
                                selection = selection,
                                listBottomPadding = listBottomPadding,
                                onCancelOrRemoveDownload = onCancelOrRemoveDownload,
                                onRetryDownload = onRetryDownload,
                                onRequestClearAllDownloads = { showConfirmClearAllDownloads = true },
                                onPlayTrackList = onPlayTrackList,
                                onToggleLike = onToggleLike,
                                onRemoveDownload = onRemoveDownload,
                                onPlayNext = onPlayNext,
                                onAddToQueue = onAddToQueue,
                                onAddToPlaylistClick = { track -> playlistTargetTracks = listOf(track) },
                                onOpenArtistDetail = onOpenArtistDetail,
                                onOpenAlbumDetail = onOpenAlbumDetail,
                            )
                            LibraryTab.LOCAL -> LibraryLocalTabSection(
                                uiState = uiState,
                                listBottomPadding = listBottomPadding,
                                onRequestAudioPermission = onRequestLocalAudioPermission,
                                onOpenAppSettings = onOpenAppSettings,
                                onRefreshLocalAudio = onRefreshLocalAudio,
                                onOpenFolderExcludeDialog = { showFolderExcludeDialog = true },
                                onSelectLocalFolder = onSelectLocalFolder,
                                onToggleExcludeLocalFolder = onToggleExcludeLocalFolder,
                                onClearExcludedLocalFolders = onClearExcludedLocalFolders,
                                onPlayTrackList = onPlayTrackList,
                                onToggleLike = onToggleLike,
                                onPlayNext = onPlayNext,
                                onAddToQueue = onAddToQueue,
                                onAddToPlaylistClick = { track -> playlistTargetTracks = listOf(track) },
                                onOpenArtistDetail = onOpenArtistDetail,
                            )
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
                        label = stringResource(R.string.library_bulk_action_playlist),
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        onClick = {
                            val targets = uiState.downloadedTracks.filter { it.id in selectedIdSet }
                            if (targets.isNotEmpty()) playlistTargetTracks = targets
                        },
                    ),
                    BulkActionSpec(
                        label = stringResource(R.string.library_bulk_action_delete_count, selection.count),
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        onClick = { showConfirmBulkDelete = true },
                    ),
                )
                LibraryTab.LIKED -> listOf(
                    BulkActionSpec(
                        label = stringResource(R.string.library_bulk_action_download),
                        icon = Icons.Rounded.Download,
                        onClick = {
                            val targets = uiState.likedTracks.filter { it.id in selectedIdSet }
                            onDownloadSelectedTracks(targets)
                            selection.exit()
                        },
                    ),
                    BulkActionSpec(
                        label = stringResource(R.string.library_bulk_action_playlist),
                        icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        onClick = {
                            val targets = uiState.likedTracks.filter { it.id in selectedIdSet }
                            if (targets.isNotEmpty()) playlistTargetTracks = targets
                        },
                    ),
                    BulkActionSpec(
                        label = stringResource(R.string.library_bulk_action_delete_count, selection.count),
                        icon = Icons.Rounded.DeleteOutline,
                        isDestructive = true,
                        onClick = { showConfirmBulkDelete = true },
                    ),
                )
                LibraryTab.PLAYLISTS -> listOf(
                    BulkActionSpec(
                        label = stringResource(R.string.library_bulk_action_delete_playlists_count, selection.count),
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
            title = stringResource(R.string.library_confirm_download_all_liked_title),
            message = if (eligibleCount > 0) {
                stringResource(R.string.library_confirm_download_all_liked_message, eligibleCount)
            } else {
                stringResource(R.string.library_confirm_download_all_liked_already_saved)
            },
            confirmLabel = if (eligibleCount > 0) {
                stringResource(R.string.library_confirm_download_count, eligibleCount)
            } else {
                stringResource(R.string.library_action_continue)
            },
            isDestructive = false,
            onConfirm = {
                showConfirmDownloadAllLiked = false
                onDownloadAllLiked()
            },
            onDismiss = { showConfirmDownloadAllLiked = false },
        )
    }

    if (showConfirmClearAllDownloads) {
        val allIds = uiState.downloadedTracks.map { it.id }
        MoodConfirmDialog(
            title = stringResource(R.string.library_confirm_clear_all_downloads_title),
            message = stringResource(R.string.library_confirm_clear_all_downloads_message, allIds.size),
            confirmLabel = stringResource(R.string.library_downloads_clear_all),
            isDestructive = true,
            onConfirm = {
                showConfirmClearAllDownloads = false
                onRemoveDownloadsBatch(allIds)
            },
            onDismiss = { showConfirmClearAllDownloads = false },
        )
    }

    if (showConfirmBulkDelete && selection.count > 0) {
        val selectedIdSet = selection.selectedIds.toSet()
        val (title, message) = when (uiState.selectedTab) {
            LibraryTab.DOWNLOADS -> stringResource(
                R.string.library_confirm_bulk_delete_downloads_title,
                selection.count,
            ) to stringResource(
                R.string.library_confirm_bulk_delete_downloads_message,
                selection.count,
            )
            LibraryTab.LIKED -> stringResource(
                R.string.library_confirm_bulk_delete_liked_title,
                selection.count,
            ) to stringResource(
                R.string.library_confirm_bulk_delete_liked_message,
                selection.count,
            )
            LibraryTab.PLAYLISTS -> stringResource(
                R.string.library_confirm_bulk_delete_playlists_title,
                selection.count,
            ) to stringResource(
                R.string.library_confirm_bulk_delete_playlists_message,
                selection.count,
            )
            LibraryTab.ARTISTS,
            LibraryTab.LOCAL,
            -> "" to ""
        }
        if (title.isNotEmpty()) {
            MoodConfirmDialog(
                title = title,
                message = message,
                confirmLabel = stringResource(R.string.library_bulk_action_delete_count, selection.count),
                isDestructive = true,
                onConfirm = {
                    showConfirmBulkDelete = false
                    when (uiState.selectedTab) {
                        LibraryTab.DOWNLOADS -> onRemoveDownloadsBatch(selection.selectedIds.toList())
                        LibraryTab.LIKED -> onUnlikeTracksBatch(
                            uiState.likedTracks.filter { it.id in selectedIdSet },
                        )
                        LibraryTab.PLAYLISTS -> onDeletePlaylistsBatch(selection.selectedIds.toList())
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
                onCreatePlaylist(name, description)
                showCreatePlaylistDialog = false
            },
            onDismiss = { showCreatePlaylistDialog = false },
        )
    }

    if (showImportPlaylistSheet || uiState.importProgress != null) {
        ImportPlaylistSheet(
            importProgress = uiState.importProgress,
            onStartImport = { rawUrl, customName ->
                onStartPlaylistImport(rawUrl, customName)
            },
            onOpenPlaylist = { playlistId ->
                showImportPlaylistSheet = false
                onDismissImportProgress()
                onPlaylistClick(playlistId, PlaylistSource.USER_LIBRARY)
            },
            onDismiss = {
                showImportPlaylistSheet = false
                onDismissImportProgress()
            },
        )
    }

    playlistToDelete?.let { target ->
        MoodConfirmDialog(
            title = stringResource(R.string.library_confirm_delete_playlist_title),
            message = stringResource(R.string.library_confirm_delete_playlist_message, target.name),
            confirmLabel = stringResource(R.string.action_delete),
            isDestructive = true,
            onConfirm = {
                onDeletePlaylist(target.id)
                playlistToDelete = null
            },
            onDismiss = { playlistToDelete = null },
        )
    }

    if (showSignOutDialog) {
        MoodConfirmDialog(
            title = stringResource(R.string.library_confirm_sign_out_title),
            message = stringResource(R.string.library_confirm_sign_out_message),
            confirmLabel = stringResource(R.string.library_action_sign_out),
            isDestructive = true,
            onConfirm = {
                showSignOutDialog = false
                onSignOut()
            },
            onDismiss = { showSignOutDialog = false },
        )
    }

    if (showFolderExcludeDialog) {
        LocalFolderExcludeDialog(
            discoveredFolders = uiState.discoveredLocalFolders,
            excludedFolders = uiState.excludedLocalFolders,
            onToggleExclude = { folder -> onToggleExcludeLocalFolder(folder, true) },
            onClearAll = {
                onClearExcludedLocalFolders()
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
                    onAddToPlaylist(playlist.id, targets.first())
                } else {
                    onAddTracksToPlaylistBatch(playlist.id, targets)
                    selection.exit()
                }
            },
            onCreateNewPlaylistClick = { showCreatePlaylistDialog = true },
            onDismiss = { playlistTargetTracks = emptyList() },
        )
    }
}
