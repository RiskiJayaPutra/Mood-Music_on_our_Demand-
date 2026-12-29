package com.mood.app.feature.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseAuth
import com.mood.app.data.remote.cloud.MoodJamClient
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistShareHelper
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

data class PlaylistDetailUiState(
    val playlist: Playlist? = null,
    val isEditable: Boolean = false,
    val isSharedSnapshot: Boolean = false,
    val likedTrackIds: Set<String> = emptySet(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val userPlaylists: List<Playlist> = emptyList(),
    val isLoading: Boolean = true,
    val isDownloadingAll: Boolean = false,
    val isSharingPlaylist: Boolean = false,
    val isImportingPlaylist: Boolean = false,
    val pendingShareText: String? = null,
    val errorMessage: String? = null,
    val playlistDeleted: Boolean = false,
)

/**
 * Shared PlaylistDetail ViewModel supporting read-only [PlaylistSource.REMOTE_JAMENDO]
 * playlists and editable [PlaylistSource.USER_LIBRARY] playlists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlaylistDetailViewModel private constructor(
    savedStateHandle: SavedStateHandle,
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val authRepository: AuthRepository,
    private val playerRepository: PlayerRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
    private val downloadTrackBatchUseCase: DownloadTrackBatchUseCase,
    private val moodJamClient: MoodJamClient?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Unit,
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        musicRepository: MusicRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        authRepository: AuthRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        downloadTrackBatchUseCase: DownloadTrackBatchUseCase,
        moodJamClient: MoodJamClient,
    ) : this(
        savedStateHandle = savedStateHandle,
        musicRepository = musicRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        authRepository = authRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        downloadTrackBatchUseCase = downloadTrackBatchUseCase,
        moodJamClient = moodJamClient,
        internalMarker = Unit,
    )

    constructor(
        savedStateHandle: SavedStateHandle,
        musicRepository: MusicRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        authRepository: AuthRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        downloadTrackBatchUseCase: DownloadTrackBatchUseCase =
            DownloadTrackBatchUseCase(authRepository, downloadTrackUseCase),
    ) : this(
        savedStateHandle = savedStateHandle,
        musicRepository = musicRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        authRepository = authRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        downloadTrackBatchUseCase = downloadTrackBatchUseCase,
        moodJamClient = null,
        internalMarker = Unit,
    )

    private val playlistId: String = checkNotNull(savedStateHandle["playlistId"]) {
        "PlaylistDetailViewModel requires playlistId in SavedStateHandle"
    }

    val source: PlaylistSource = savedStateHandle.get<String>("source")
        ?.let { raw -> PlaylistSource.entries.firstOrNull { it.name == raw } }
        ?: PlaylistSource.REMOTE_JAMENDO

    val isEditable: Boolean = source == PlaylistSource.USER_LIBRARY
    val isSharedSnapshot: Boolean = source == PlaylistSource.SHARED_SNAPSHOT

    private val _uiState = MutableStateFlow(
        PlaylistDetailUiState(
            isEditable = isEditable,
            isSharedSnapshot = isSharedSnapshot,
            isLoading = true,
        ),
    )
    val uiState: StateFlow<PlaylistDetailUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()
    private var loadJob: Job? = null
    private var hasLoadedPlaylistOnce: Boolean = false
    private var isDeletingPlaylist: Boolean = false

    init {
        observeUserScopedState()
        loadPlaylist()
    }

    private fun observeUserScopedState() {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(Triple(emptySet(), emptyMap(), emptyList()))
                } else {
                    combine(
                        libraryRepository.observeLikedTrackIds(user.uid),
                        downloadRepository.observeDownloadStates(user.uid),
                        libraryRepository.observePlaylists(user.uid),
                    ) { likedIds, downloads, playlists ->
                        Triple(likedIds, downloads, playlists)
                    }
                }
            }
            .onEach { (likedIds, downloads, playlists) ->
                _uiState.update {
                    it.copy(
                        likedTrackIds = likedIds,
                        downloadStates = downloads,
                        userPlaylists = playlists,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    fun retry() {
        loadPlaylist()
    }

    private fun loadPlaylist() {
        loadJob?.cancel()
        loadJob = when (source) {
            PlaylistSource.REMOTE_JAMENDO -> loadRemoteCuratedPlaylist()
            PlaylistSource.USER_LIBRARY -> observeUserLibraryPlaylist()
            PlaylistSource.SHARED_SNAPSHOT -> loadSharedPlaylistSnapshot()
        }
    }

    private fun loadSharedPlaylistSnapshot(): Job = viewModelScope.launch {
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        libraryRepository.fetchSharedPlaylist(playlistId).fold(
            onSuccess = { playlist ->
                _uiState.update {
                    it.copy(
                        playlist = playlist,
                        isLoading = false,
                        errorMessage = if (playlist == null) "Playlist yang dibagikan tidak ditemukan." else null,
                    )
                }
            },
            onFailure = { error ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = error.toReadableMessage(),
                    )
                }
            },
        )
    }

    private fun loadRemoteCuratedPlaylist(): Job = viewModelScope.launch {
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        musicRepository.getCuratedPlaylistDetail(playlistId).fold(
            onSuccess = { playlist ->
                val filteredTracks = TrackVisibilityPolicy.filterAndRankForDiscovery(
                    tracks = playlist.tracks,
                    likedTrackIds = _uiState.value.likedTrackIds,
                )
                _uiState.update {
                    it.copy(
                        playlist = playlist.copy(
                            tracks = filteredTracks,
                            trackCount = filteredTracks.size,
                        ),
                        isLoading = false,
                        errorMessage = null,
                    )
                }
            },
            onFailure = { error ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = error.toReadableMessage(),
                    )
                }
            },
        )
    }

    private fun observeUserLibraryPlaylist(): Job = authRepository.currentUser
        .flatMapLatest { user ->
            if (user == null) {
                flowOf(null)
            } else {
                libraryRepository.observePlaylistDetail(user.uid, playlistId)
            }
        }
        .onEach { playlist ->
            if (playlist != null) {
                hasLoadedPlaylistOnce = true
            }
            val deletedExternally = playlist == null &&
                hasLoadedPlaylistOnce &&
                !isDeletingPlaylist &&
                !_uiState.value.playlistDeleted
            if (deletedExternally) {
                _events.trySend("Playlist telah dihapus")
            }
            _uiState.update {
                it.copy(
                    playlist = playlist,
                    isLoading = false,
                    playlistDeleted = it.playlistDeleted || deletedExternally,
                    errorMessage = if (playlist == null && !it.playlistDeleted && !deletedExternally && !isDeletingPlaylist) {
                        "Playlist tidak ditemukan."
                    } else {
                        null
                    },
                )
            }
        }
        .launchIn(viewModelScope)

    fun playAll() {
        val tracks = _uiState.value.playlist?.tracks.orEmpty()
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            playerRepository.playQueue(tracks = tracks, startIndex = 0)
        }
    }

    fun shufflePlay() {
        val tracks = _uiState.value.playlist?.tracks.orEmpty()
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            playerRepository.playQueue(tracks = tracks.shuffled(), startIndex = 0)
        }
    }

    fun reorderTrack(fromIndex: Int, toIndex: Int) {
        if (!isEditable) return
        val user = authRepository.currentUser.value ?: return
        val tracks = _uiState.value.playlist?.tracks.orEmpty()
        if (fromIndex !in tracks.indices || toIndex !in tracks.indices || fromIndex == toIndex) return
        viewModelScope.launch {
            libraryRepository.reorderPlaylistTracks(user.uid, playlistId, fromIndex, toIndex).onFailure {
                _events.trySend(it.toReadableMessage())
            }
        }
    }

    fun playFrom(index: Int) {
        val tracks = _uiState.value.playlist?.tracks.orEmpty()
        if (tracks.isEmpty()) return
        val safeIndex = index.coerceIn(0, tracks.lastIndex)
        viewModelScope.launch {
            playerRepository.playQueue(tracks = tracks, startIndex = safeIndex)
        }
    }

    fun playNext(track: Track) {
        playerRepository.playNext(track)
        _events.trySend("Diputar berikutnya: ${track.title}")
    }

    fun addToQueue(track: Track) {
        playerRepository.addToQueue(track)
        _events.trySend("Ditambahkan ke antrean: ${track.title}")
    }

    fun sharePlaylistLink(onReadyToShare: (title: String, shareText: String) -> Unit) {
        val playlist = _uiState.value.playlist ?: return
        if (_uiState.value.isSharingPlaylist) return
        val user = authRepository.currentUser.value
        val client = moodJamClient
        val shareableTracks = PlaylistShareHelper.filterShareableTracks(playlist.tracks)

        if (client?.isEnabled == true && user != null && shareableTracks.isNotEmpty()) {
            viewModelScope.launch {
                _uiState.update { it.copy(isSharingPlaylist = true) }
                try {
                    val authToken = fetchFirebaseIdToken()
                    client.publishSharedPlaylist(
                        playlistName = playlist.name,
                        creatorName = user.displayName.orEmpty(),
                        tracks = shareableTracks,
                        authToken = authToken,
                        description = playlist.description,
                    ).fold(
                        onSuccess = { link ->
                            val shareText = "Dengarkan playlist \"${playlist.name}\" di MOOD:\n${link.shareUrl}"
                            onReadyToShare(playlist.name, shareText)
                        },
                        onFailure = {
                            onReadyToShare(playlist.name, formatLocalShareSummary(playlist))
                        },
                    )
                } finally {
                    _uiState.update { it.copy(isSharingPlaylist = false) }
                }
            }
        } else {
            onReadyToShare(playlist.name, formatLocalShareSummary(playlist))
        }
    }

    private suspend fun fetchFirebaseIdToken(): String = try {
        FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token.orEmpty()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        ""
    }

    internal fun formatLocalShareSummary(playlist: Playlist): String {
        val tracks = playlist.tracks
        val header = "Playlist MOOD: ${playlist.name} (${tracks.size} lagu)"
        if (tracks.isEmpty()) return header
        val maxListed = 25
        val lines = tracks.take(maxListed).mapIndexed { index, track ->
            "${index + 1}. ${track.title} — ${track.artistName}"
        }
        val remaining = tracks.size - maxListed
        return buildString {
            append(header)
            append('\n')
            append(lines.joinToString("\n"))
            if (remaining > 0) {
                append("\n...dan $remaining lagu lainnya")
            }
        }
    }

    fun sharePlaylist() {
        val user = authRepository.currentUser.value ?: run {
            _events.trySend("Masuk akun dulu untuk membagikan playlist.")
            return
        }
        val playlist = _uiState.value.playlist ?: return
        if (_uiState.value.isSharingPlaylist) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSharingPlaylist = true) }
            libraryRepository.publishSharedPlaylist(
                ownerUid = user.uid,
                ownerName = user.displayName,
                playlist = playlist,
            ).fold(
                onSuccess = { shareId ->
                    val shareableCount = PlaylistShareHelper.filterShareableTracks(playlist.tracks).size
                    val text = PlaylistShareHelper.formatShareText(
                        playlistName = playlist.name,
                        trackCount = shareableCount,
                        shareId = shareId,
                        sharedBy = user.displayName,
                    )
                    _uiState.update { it.copy(isSharingPlaylist = false, pendingShareText = text) }
                },
                onFailure = { error ->
                    _uiState.update { it.copy(isSharingPlaylist = false) }
                    _events.trySend(error.toReadableMessage())
                },
            )
        }
    }

    fun consumePendingShareText() {
        _uiState.update { it.copy(pendingShareText = null) }
    }

    fun importSharedPlaylist() {
        val user = authRepository.currentUser.value ?: run {
            _events.trySend("Masuk akun dulu untuk menyimpan playlist.")
            return
        }
        val playlist = _uiState.value.playlist ?: return
        if (_uiState.value.isImportingPlaylist) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingPlaylist = true) }
            libraryRepository.importSharedPlaylist(user.uid, playlist).fold(
                onSuccess = { imported ->
                    _uiState.update { it.copy(isImportingPlaylist = false) }
                    _events.trySend("Playlist \"${imported.name}\" disimpan ke Library Anda")
                },
                onFailure = { error ->
                    _uiState.update { it.copy(isImportingPlaylist = false) }
                    _events.trySend(error.toReadableMessage())
                },
            )
        }
    }

    fun renamePlaylist(newName: String) {
        if (!isEditable) return
        val user = authRepository.currentUser.value ?: return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            _events.trySend("Nama playlist tidak boleh kosong.")
            return
        }
        viewModelScope.launch {
            libraryRepository.renamePlaylist(user.uid, playlistId, trimmed).fold(
                onSuccess = { _events.trySend("Playlist diubah menjadi \"$trimmed\"") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }

    fun removeTrack(trackId: String) {
        if (!isEditable) return
        val user = authRepository.currentUser.value ?: return
        viewModelScope.launch {
            libraryRepository.removeTrackFromPlaylist(user.uid, playlistId, trackId).fold(
                onSuccess = { _events.trySend("Lagu dihapus dari playlist") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }

    fun removeTracksBatch(trackIds: List<String>) {
        if (!isEditable) return
        val user = authRepository.currentUser.value ?: return
        val uniqueIds = trackIds.distinct()
        if (uniqueIds.isEmpty()) return
        viewModelScope.launch {
            var removed = 0
            for (id in uniqueIds) {
                if (libraryRepository.removeTrackFromPlaylist(user.uid, playlistId, id).isSuccess) {
                    removed++
                }
            }
            _events.trySend(
                if (removed > 0) "Menghapus $removed lagu dari playlist" else "Gagal menghapus lagu",
            )
        }
    }

    fun downloadSelectedTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            val result = downloadTrackBatchUseCase(tracks, _uiState.value.downloadStates)
            _events.trySend(result.formatSummaryMessage("lagu terpilih"))
        }
    }

    fun deletePlaylist() {
        if (!isEditable || isDeletingPlaylist) return
        val user = authRepository.currentUser.value ?: return
        isDeletingPlaylist = true
        viewModelScope.launch {
            libraryRepository.deletePlaylist(user.uid, playlistId).fold(
                onSuccess = { _uiState.update { it.copy(playlistDeleted = true, errorMessage = null) } },
                onFailure = {
                    isDeletingPlaylist = false
                    _events.trySend(it.toReadableMessage())
                },
            )
        }
    }

    fun toggleLike(track: Track) {
        viewModelScope.launch {
            toggleLikeTrackUseCase(track).onFailure { error ->
                _events.trySend(error.toReadableMessage())
            }
        }
    }

    fun downloadOrRemove(track: Track) {
        val user = authRepository.currentUser.value
        if (user == null) {
            _events.trySend("Silakan masuk terlebih dahulu untuk mengelola unduhan.")
            return
        }
        val state = _uiState.value.downloadStates[track.id] ?: DownloadState.NotDownloaded
        viewModelScope.launch {
            when (state) {
                is DownloadState.Completed,
                is DownloadState.Queued,
                is DownloadState.Downloading,
                -> {
                    downloadRepository.removeDownload(user.uid, track.id).fold(
                        onSuccess = { _events.trySend("Unduhan offline dihapus") },
                        onFailure = { _events.trySend(it.toReadableMessage()) },
                    )
                }
                is DownloadState.NotDownloaded,
                is DownloadState.Failed,
                -> {
                    downloadTrackUseCase(track).fold(
                        onSuccess = { _events.trySend("Mengunduh ${track.title}") },
                        onFailure = { _events.trySend(it.toReadableMessage()) },
                    )
                }
            }
        }
    }

    fun downloadAll() {
        val tracks = _uiState.value.playlist?.tracks.orEmpty()
        if (tracks.isEmpty() || _uiState.value.isDownloadingAll) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDownloadingAll = true) }
            try {
                val result = downloadTrackBatchUseCase(tracks, _uiState.value.downloadStates)
                _events.trySend(result.formatSummaryMessage("lagu dari playlist"))
            } finally {
                _uiState.update { it.copy(isDownloadingAll = false) }
            }
        }
    }

    fun addToPlaylist(targetPlaylistId: String, track: Track) {
        val user = authRepository.currentUser.value ?: return
        viewModelScope.launch {
            libraryRepository.addTrackToPlaylist(user.uid, targetPlaylistId, track).fold(
                onSuccess = { _events.trySend("\"${track.title}\" ditambahkan ke playlist") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }
}
