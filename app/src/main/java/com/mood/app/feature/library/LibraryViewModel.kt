package com.mood.app.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

enum class LibraryTab(val label: String) {
    LIKED("Disukai"),
    PLAYLISTS("Playlist"),
    DOWNLOADS("Offline"),
    LOCAL("Perangkat"),
}

data class LibraryUiState(
    val selectedTab: LibraryTab = LibraryTab.LIKED,
    val userEmail: String? = null,
    val userDisplayName: String? = null,
    val likedTracks: List<Track> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val playlists: List<Playlist> = emptyList(),
    val downloadedTracks: List<Track> = emptyList(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val localTracks: List<Track> = emptyList(),
    val hasLocalAudioPermission: Boolean = false,
    val isScanningLocalAudio: Boolean = false,
    val isDownloadingAllLiked: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

private data class LibrarySnapshot(
    val email: String?,
    val displayName: String?,
    val likedTracks: List<Track>,
    val likedIds: Set<String>,
    val playlists: List<Playlist>,
    val downloadedTracks: List<Track>,
    val downloadStates: Map<String, DownloadState>,
)

/** Manages user-scoped Liked Songs, Playlists, Offline Downloads, and Sign Out. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val playerRepository: PlayerRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
    private val downloadTrackBatchUseCase: DownloadTrackBatchUseCase,
    private val localAudioRepository: LocalAudioRepository,
) : ViewModel() {

    constructor(
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        downloadTrackBatchUseCase: DownloadTrackBatchUseCase =
            DownloadTrackBatchUseCase(authRepository, downloadTrackUseCase),
    ) : this(
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        downloadTrackBatchUseCase = downloadTrackBatchUseCase,
        localAudioRepository = object : LocalAudioRepository {
            override val localTracks: StateFlow<List<Track>> = MutableStateFlow(emptyList())
            override fun hasReadAudioPermission(): Boolean = false
            override suspend fun refreshLocalTracks(): Result<List<Track>> = Result.success(emptyList())
            override suspend fun searchLocalTracks(query: String): List<Track> = emptyList()
        },
    )

    private val _uiState = MutableStateFlow(
        LibraryUiState(
            isLoading = true,
            hasLocalAudioPermission = localAudioRepository.hasReadAudioPermission(),
        ),
    )
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    init {
        observeLibraryData()
        observeLocalTracks()
    }

    private fun observeLocalTracks() {
        localAudioRepository.localTracks
            .onEach { tracks ->
                _uiState.update {
                    it.copy(
                        localTracks = tracks,
                        hasLocalAudioPermission = localAudioRepository.hasReadAudioPermission(),
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    private fun observeLibraryData() {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(
                        LibrarySnapshot(
                            email = null,
                            displayName = null,
                            likedTracks = emptyList(),
                            likedIds = emptySet(),
                            playlists = emptyList(),
                            downloadedTracks = emptyList(),
                            downloadStates = emptyMap(),
                        ),
                    )
                } else {
                    combine(
                        libraryRepository.observeLikedTracks(user.uid),
                        libraryRepository.observeLikedTrackIds(user.uid),
                        libraryRepository.observePlaylists(user.uid),
                        downloadRepository.observeDownloadedTracks(user.uid),
                        downloadRepository.observeDownloadStates(user.uid),
                    ) { likedTracks, likedIds, playlists, downloadedTracks, downloadStates ->
                        LibrarySnapshot(
                            email = user.email,
                            displayName = user.displayName,
                            likedTracks = likedTracks,
                            likedIds = likedIds,
                            playlists = playlists,
                            downloadedTracks = downloadedTracks,
                            downloadStates = downloadStates,
                        )
                    }
                }
            }
            .onEach { snapshot ->
                _uiState.update {
                    it.copy(
                        userEmail = snapshot.email,
                        userDisplayName = snapshot.displayName,
                        likedTracks = snapshot.likedTracks,
                        likedTrackIds = snapshot.likedIds,
                        playlists = snapshot.playlists,
                        downloadedTracks = snapshot.downloadedTracks,
                        downloadStates = snapshot.downloadStates,
                        isLoading = false,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    fun selectTab(tab: LibraryTab) {
        _uiState.update {
            it.copy(
                selectedTab = tab,
                hasLocalAudioPermission = localAudioRepository.hasReadAudioPermission(),
            )
        }
        if (tab == LibraryTab.LOCAL && localAudioRepository.hasReadAudioPermission() && _uiState.value.localTracks.isEmpty()) {
            refreshLocalAudio(silent = true)
        }
    }

    fun syncLocalAudioPermission() {
        val granted = localAudioRepository.hasReadAudioPermission()
        _uiState.update { it.copy(hasLocalAudioPermission = granted) }
        if (granted && _uiState.value.localTracks.isEmpty()) {
            refreshLocalAudio(silent = true)
        }
    }

    fun onLocalAudioPermissionResult(granted: Boolean) {
        val effectiveGranted = granted && localAudioRepository.hasReadAudioPermission()
        _uiState.update { it.copy(hasLocalAudioPermission = effectiveGranted) }
        if (effectiveGranted) {
            refreshLocalAudio(silent = false)
        } else {
            _events.trySend("Izin audio ditolak — aktifkan di Pengaturan jika ingin memutar musik lokal")
        }
    }

    fun refreshLocalAudio(silent: Boolean = false) {
        if (_uiState.value.isScanningLocalAudio) return
        val granted = localAudioRepository.hasReadAudioPermission()
        _uiState.update { it.copy(hasLocalAudioPermission = granted) }
        if (!granted) return

        viewModelScope.launch {
            _uiState.update { it.copy(isScanningLocalAudio = true) }
            val result = localAudioRepository.refreshLocalTracks()
            _uiState.update {
                it.copy(
                    isScanningLocalAudio = false,
                    hasLocalAudioPermission = localAudioRepository.hasReadAudioPermission(),
                )
            }
            result.fold(
                onSuccess = { tracks ->
                    if (!silent) {
                        _events.trySend("Ditemukan ${tracks.size} file audio lokal")
                    }
                },
                onFailure = { err ->
                    _events.trySend(err.toReadableMessage())
                },
            )
        }
    }

    private var createPlaylistJob: kotlinx.coroutines.Job? = null
    private val inFlightPlaylistDeletes = mutableSetOf<String>()
    private val inFlightLikeTrackIds = mutableSetOf<String>()
    private val inFlightDownloadTrackIds = mutableSetOf<String>()

    fun createPlaylist(name: String, description: String = "") {
        val user = authRepository.currentUser.value ?: return
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            _events.trySend("Nama playlist tidak boleh kosong.")
            return
        }
        if (createPlaylistJob?.isActive == true) return
        createPlaylistJob = viewModelScope.launch {
            libraryRepository.createPlaylist(
                userId = user.uid,
                name = trimmedName,
                description = description.trim(),
            ).fold(
                onSuccess = { _events.trySend("Playlist \"$trimmedName\" berhasil dibuat") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }

    fun deletePlaylist(playlistId: String) {
        val user = authRepository.currentUser.value ?: return
        if (!inFlightPlaylistDeletes.add(playlistId)) return
        viewModelScope.launch {
            try {
                libraryRepository.deletePlaylist(user.uid, playlistId).fold(
                    onSuccess = { _events.trySend("Playlist dihapus") },
                    onFailure = { _events.trySend(it.toReadableMessage()) },
                )
            } finally {
                inFlightPlaylistDeletes.remove(playlistId)
            }
        }
    }

    fun playTrackList(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            playerRepository.playQueue(tracks = tracks, startIndex = startIndex)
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

    fun removeDownload(trackId: String) {
        val user = authRepository.currentUser.value ?: return
        viewModelScope.launch {
            downloadRepository.removeDownload(user.uid, trackId).fold(
                onSuccess = { _events.trySend("Unduhan offline dihapus") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }

    fun downloadOrRemove(track: Track) {
        val user = authRepository.currentUser.value ?: return
        if (!inFlightDownloadTrackIds.add(track.id)) return
        val state = _uiState.value.downloadStates[track.id] ?: DownloadState.NotDownloaded
        viewModelScope.launch {
            try {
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
            } finally {
                inFlightDownloadTrackIds.remove(track.id)
            }
        }
    }

    fun downloadAllLiked() {
        val tracks = _uiState.value.likedTracks
        if (tracks.isEmpty() || _uiState.value.isDownloadingAllLiked) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDownloadingAllLiked = true) }
            try {
                val result = downloadTrackBatchUseCase(tracks, _uiState.value.downloadStates)
                _events.trySend(result.formatSummaryMessage("lagu favorit"))
            } finally {
                _uiState.update { it.copy(isDownloadingAllLiked = false) }
            }
        }
    }

    fun toggleLike(track: Track) {
        if (!inFlightLikeTrackIds.add(track.id)) return
        viewModelScope.launch {
            try {
                toggleLikeTrackUseCase(track).onFailure { error ->
                    _events.trySend(error.toReadableMessage())
                }
            } finally {
                inFlightLikeTrackIds.remove(track.id)
            }
        }
    }

    fun addToPlaylist(playlistId: String, track: Track) {
        val user = authRepository.currentUser.value ?: return
        viewModelScope.launch {
            libraryRepository.addTrackToPlaylist(user.uid, playlistId, track).fold(
                onSuccess = { _events.trySend("Added \"${track.title}\" to playlist") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }

    fun removeDownloadsBatch(trackIds: List<String>) {
        val user = authRepository.currentUser.value ?: return
        val uniqueIds = trackIds.distinct()
        if (uniqueIds.isEmpty()) return
        viewModelScope.launch {
            var removed = 0
            for (id in uniqueIds) {
                if (downloadRepository.removeDownload(user.uid, id).isSuccess) {
                    removed++
                }
            }
            _events.trySend(
                if (removed > 0) "Menghapus $removed unduhan offline" else "Gagal menghapus unduhan",
            )
        }
    }

    fun unlikeTracksBatch(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val likedIds = _uiState.value.likedTrackIds
        viewModelScope.launch {
            var removed = 0
            for (track in tracks.distinctBy { it.id }) {
                if (track.id in likedIds && toggleLikeTrackUseCase(track).isSuccess) {
                    removed++
                }
            }
            _events.trySend(
                if (removed > 0) "Menghapus $removed lagu dari favorit" else "Tidak ada lagu yang dihapus",
            )
        }
    }

    fun deletePlaylistsBatch(playlistIds: List<String>) {
        val user = authRepository.currentUser.value ?: return
        val uniqueIds = playlistIds.distinct()
        if (uniqueIds.isEmpty()) return
        viewModelScope.launch {
            var deleted = 0
            for (id in uniqueIds) {
                if (libraryRepository.deletePlaylist(user.uid, id).isSuccess) {
                    deleted++
                }
            }
            _events.trySend(
                if (deleted > 0) "Menghapus $deleted playlist" else "Gagal menghapus playlist",
            )
        }
    }

    fun addTracksToPlaylistBatch(playlistId: String, tracks: List<Track>) {
        val user = authRepository.currentUser.value ?: return
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            var added = 0
            for (track in tracks.distinctBy { it.id }) {
                if (libraryRepository.addTrackToPlaylist(user.uid, playlistId, track).isSuccess) {
                    added++
                }
            }
            _events.trySend("Menambahkan $added lagu ke playlist")
        }
    }

    fun downloadSelectedTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        viewModelScope.launch {
            val result = downloadTrackBatchUseCase(tracks, _uiState.value.downloadStates)
            _events.trySend(result.formatSummaryMessage("lagu terpilih"))
        }
    }

    fun signOut() {
        viewModelScope.launch {
            playerRepository.stopAndClearOnLogout()
            authRepository.signOut()
        }
    }
}
