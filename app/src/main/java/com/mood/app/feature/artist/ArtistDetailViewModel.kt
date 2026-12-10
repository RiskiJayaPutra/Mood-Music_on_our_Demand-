package com.mood.app.feature.artist

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.ArtistDetail
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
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

data class ArtistDetailUiState(
    val artistName: String = "",
    val detail: ArtistDetail? = null,
    val likedTrackIds: Set<String> = emptySet(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val userPlaylists: List<Playlist> = emptyList(),
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ArtistDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val authRepository: AuthRepository,
    private val playerRepository: PlayerRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
) : ViewModel() {

    private val artistName: String = savedStateHandle.get<String>("artistName").orEmpty().trim()
    private val channelId: String? = savedStateHandle.get<String>("channelId")?.takeIf { it.isNotBlank() }

    private val _uiState = MutableStateFlow(
        ArtistDetailUiState(
            artistName = artistName.ifBlank { "Artis" },
            isLoading = true,
        ),
    )
    val uiState: StateFlow<ArtistDetailUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    private var loadJob: Job? = null
    private val inFlightLikes = mutableSetOf<String>()
    private val inFlightDownloads = mutableSetOf<String>()

    init {
        observeUserState()
        observePlayback()
        loadArtist()
    }

    private fun observeUserState() {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(Triple(emptySet<String>(), emptyMap<String, DownloadState>(), emptyList<Playlist>()))
                } else {
                    combine(
                        libraryRepository.observeLikedTrackIds(user.uid),
                        downloadRepository.observeDownloadStates(user.uid),
                        libraryRepository.observePlaylists(user.uid),
                    ) { likedIds, downloadStates, playlists ->
                        Triple(likedIds, downloadStates, playlists)
                    }
                }
            }
            .onEach { (likedIds, downloadStates, playlists) ->
                _uiState.update {
                    it.copy(
                        likedTrackIds = likedIds,
                        downloadStates = downloadStates,
                        userPlaylists = playlists,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    private fun observePlayback() {
        playerRepository.playbackState
            .onEach { state ->
                _uiState.update {
                    it.copy(
                        currentTrackId = state.currentTrack?.id,
                        isPlaying = state.isPlaying,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    fun loadArtist() {
        loadJob?.cancel()
        if (artistName.isBlank()) {
            _uiState.update {
                it.copy(isLoading = false, errorMessage = "Profil artis tidak valid.")
            }
            return
        }
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            musicRepository.getArtistDetail(artistName = artistName, channelId = channelId).fold(
                onSuccess = { detail ->
                    if (detail == null) {
                        _uiState.update {
                            it.copy(isLoading = false, errorMessage = "Profil artis tidak ditemukan.")
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                artistName = detail.artistName.ifBlank { artistName },
                                detail = detail,
                                isLoading = false,
                                errorMessage = null,
                            )
                        }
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
    }

    fun playAll(shuffle: Boolean = false) {
        val tracks = _uiState.value.detail?.topTracks.orEmpty()
        if (tracks.isEmpty()) return
        val queue = if (shuffle) tracks.shuffled() else tracks
        viewModelScope.launch {
            playerRepository.playQueue(queue, startIndex = 0)
        }
    }

    fun playTrackAt(index: Int) {
        val tracks = _uiState.value.detail?.topTracks.orEmpty()
        if (index !in tracks.indices) return
        viewModelScope.launch {
            playerRepository.playQueue(tracks, startIndex = index)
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

    fun toggleLike(track: Track) {
        if (!inFlightLikes.add(track.id)) return
        viewModelScope.launch {
            try {
                toggleLikeTrackUseCase(track).onFailure { err ->
                    _events.trySend(err.toReadableMessage())
                }
            } finally {
                inFlightLikes.remove(track.id)
            }
        }
    }

    fun downloadOrRemove(track: Track) {
        val user = authRepository.currentUser.value ?: return
        if (!inFlightDownloads.add(track.id)) return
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
                inFlightDownloads.remove(track.id)
            }
        }
    }

    fun addToPlaylist(playlistId: String, track: Track) {
        val user = authRepository.currentUser.value ?: return
        viewModelScope.launch {
            libraryRepository.addTrackToPlaylist(user.uid, playlistId, track).fold(
                onSuccess = { _events.trySend("\"${track.title}\" ditambahkan ke playlist") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }
}
