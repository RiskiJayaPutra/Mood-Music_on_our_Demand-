package com.mood.app.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.GetTracksByMoodUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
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

data class HomeUiState(
    val selectedMood: MoodCategory = MoodCategory.CHILL,
    val tracks: List<Track> = emptyList(),
    val curatedPlaylists: List<Playlist> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val userPlaylists: List<Playlist> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val errorMessage: String? = null,
)

/** Drives the Home screen mood selector, curated playlist carousel, and mood track feed. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val getTracksByMoodUseCase: GetTracksByMoodUseCase,
    private val musicRepository: MusicRepository,
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val playerRepository: PlayerRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState(isLoading = true))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    private var currentPage = 0
    private var loadJob: Job? = null
    private var loadMoreJob: Job? = null

    init {
        observeUserScopedState()
        loadMoodContent(mood = _uiState.value.selectedMood, refreshPlaylists = true)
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

    fun selectMood(mood: MoodCategory) {
        if (mood == _uiState.value.selectedMood &&
            _uiState.value.tracks.isNotEmpty() &&
            _uiState.value.errorMessage == null
        ) {
            return
        }
        _uiState.update { it.copy(selectedMood = mood, errorMessage = null) }
        loadMoodContent(
            mood = mood,
            refreshPlaylists = _uiState.value.curatedPlaylists.isEmpty(),
        )
    }

    fun refresh() {
        loadMoodContent(
            mood = _uiState.value.selectedMood,
            refreshPlaylists = true,
        )
    }

    private fun loadMoodContent(mood: MoodCategory, refreshPlaylists: Boolean) {
        loadJob?.cancel()
        loadMoreJob?.cancel()
        loadMoreJob = null
        currentPage = 0
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    isLoadingMore = false,
                    errorMessage = null,
                )
            }
            coroutineScope {
                val tracksDeferred = async {
                    getTracksByMoodUseCase(mood = mood, page = 0, pageSize = PAGE_SIZE)
                }
                val playlistsDeferred = if (refreshPlaylists) {
                    async { musicRepository.getCuratedPlaylists(page = 0, pageSize = PLAYLIST_PAGE_SIZE) }
                } else {
                    null
                }

                val tracksResult = tracksDeferred.await()
                val playlistsResult = playlistsDeferred?.await()

                val updatedPlaylists = playlistsResult?.getOrNull() ?: _uiState.value.curatedPlaylists

                tracksResult.fold(
                    onSuccess = { tracks ->
                        _uiState.update {
                            it.copy(
                                tracks = tracks,
                                curatedPlaylists = updatedPlaylists,
                                isLoading = false,
                                hasMore = tracks.size >= PAGE_SIZE,
                                errorMessage = null,
                            )
                        }
                    },
                    onFailure = { error ->
                        _uiState.update {
                            it.copy(
                                tracks = emptyList(),
                                curatedPlaylists = updatedPlaylists,
                                isLoading = false,
                                hasMore = false,
                                errorMessage = error.toReadableMessage(),
                            )
                        }
                    },
                )
            }
        }
    }

    fun loadMore() {
        val current = _uiState.value
        if (current.isLoading || current.isLoadingMore || !current.hasMore) return

        val requestedMood = current.selectedMood
        val nextPage = currentPage + 1
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            getTracksByMoodUseCase(
                mood = requestedMood,
                page = nextPage,
                pageSize = PAGE_SIZE,
            ).fold(
                onSuccess = { moreTracks ->
                    if (_uiState.value.selectedMood != requestedMood) return@launch
                    currentPage = nextPage
                    val merged = (_uiState.value.tracks + moreTracks).distinctBy { it.id }
                    _uiState.update {
                        it.copy(
                            tracks = merged,
                            isLoadingMore = false,
                            hasMore = moreTracks.size >= PAGE_SIZE,
                        )
                    }
                },
                onFailure = { error ->
                    if (_uiState.value.selectedMood != requestedMood) return@launch
                    _uiState.update { it.copy(isLoadingMore = false) }
                    _events.trySend(error.toReadableMessage())
                },
            )
        }
    }

    fun playTrack(track: Track) {
        val queue = _uiState.value.tracks.ifEmpty { listOf(track) }
        val index = queue.indexOfFirst { it.id == track.id }.let { if (it >= 0) it else 0 }
        viewModelScope.launch {
            playerRepository.playQueue(tracks = queue, startIndex = index)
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
            _events.trySend("Please sign in to manage downloads.")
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
                        onSuccess = { _events.trySend("Removed offline download") },
                        onFailure = { _events.trySend(it.toReadableMessage()) },
                    )
                }
                is DownloadState.NotDownloaded,
                is DownloadState.Failed,
                -> {
                    downloadTrackUseCase(track).fold(
                        onSuccess = { _events.trySend("Downloading ${track.title}") },
                        onFailure = { _events.trySend(it.toReadableMessage()) },
                    )
                }
            }
        }
    }

    fun addToPlaylist(playlistId: String, track: Track) {
        val user = authRepository.currentUser.value
        if (user == null) {
            _events.trySend("Please sign in to edit playlists.")
            return
        }
        viewModelScope.launch {
            libraryRepository.addTrackToPlaylist(user.uid, playlistId, track).fold(
                onSuccess = { _events.trySend("Added \"${track.title}\" to playlist") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val PLAYLIST_PAGE_SIZE = 12
    }
}
