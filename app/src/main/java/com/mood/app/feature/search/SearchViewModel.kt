package com.mood.app.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val selectedMood: MoodCategory? = null,
    val results: List<Track> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val userPlaylists: List<Playlist> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val hasSearched: Boolean = false,
    val errorMessage: String? = null,
)

private sealed interface SearchDispatch {
    data object Cleared : SearchDispatch
    data object Loading : SearchDispatch
    data class Loaded(val result: Result<List<Track>>) : SearchDispatch
}

/** Handles 400ms debounced track search and optional mood filtering. */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchTracksUseCase: SearchTracksUseCase,
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val playerRepository: PlayerRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
) : ViewModel() {

    private val _query = MutableStateFlow("")
    private val _selectedMood = MutableStateFlow<MoodCategory?>(null)
    private val _retryTrigger = MutableStateFlow(0)

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    private var currentPage = 0
    private var loadMoreJob: Job? = null

    init {
        observeUserScopedState()
        observeSearchPipeline()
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

    private fun observeSearchPipeline() {
        combine(_query, _selectedMood, _retryTrigger) { query, mood, retry ->
            Triple(query, mood, retry)
        }
            .drop(1)
            .debounce { (query, mood, _) ->
                if (query.isBlank() && mood == null) 0L else DEBOUNCE_MILLIS
            }
            .map { (query, mood, retry) -> Triple(query.trim(), mood, retry) }
            .distinctUntilChanged()
            .flatMapLatest { (trimmedQuery, mood, _) ->
                loadMoreJob?.cancel()
                loadMoreJob = null
                if (trimmedQuery.isEmpty() && mood == null) {
                    flowOf<SearchDispatch>(SearchDispatch.Cleared)
                } else {
                    flow<SearchDispatch> {
                        currentPage = 0
                        emit(SearchDispatch.Loading)
                        val result = searchTracksUseCase(
                            query = trimmedQuery,
                            mood = mood,
                            page = 0,
                            pageSize = PAGE_SIZE,
                        )
                        emit(SearchDispatch.Loaded(result))
                    }
                }
            }
            .onEach { dispatch ->
                when (dispatch) {
                    SearchDispatch.Cleared -> {
                        currentPage = 0
                        _uiState.update {
                            it.copy(
                                results = emptyList(),
                                isLoading = false,
                                isLoadingMore = false,
                                hasMore = false,
                                hasSearched = false,
                                errorMessage = null,
                            )
                        }
                    }
                    SearchDispatch.Loading -> {
                        _uiState.update {
                            it.copy(
                                isLoading = true,
                                isLoadingMore = false,
                                errorMessage = null,
                            )
                        }
                    }
                    is SearchDispatch.Loaded -> {
                        dispatch.result.fold(
                            onSuccess = { tracks ->
                                _uiState.update {
                                    it.copy(
                                        results = tracks,
                                        isLoading = false,
                                        hasMore = tracks.size >= PAGE_SIZE,
                                        hasSearched = true,
                                        errorMessage = null,
                                    )
                                }
                            },
                            onFailure = { error ->
                                _uiState.update {
                                    it.copy(
                                        results = emptyList(),
                                        isLoading = false,
                                        hasMore = false,
                                        hasSearched = true,
                                        errorMessage = error.toReadableMessage(),
                                    )
                                }
                            },
                        )
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    fun onQueryChange(query: String) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        _query.value = query
        val shouldClearNow = query.isBlank() && _selectedMood.value == null
        _uiState.update { state ->
            if (shouldClearNow) {
                state.copy(
                    query = query,
                    results = emptyList(),
                    isLoading = false,
                    isLoadingMore = false,
                    hasMore = false,
                    hasSearched = false,
                    errorMessage = null,
                )
            } else {
                state.copy(query = query, isLoadingMore = false, errorMessage = null)
            }
        }
    }

    fun onMoodFilterToggle(mood: MoodCategory?) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        val nextMood = if (mood == null || _selectedMood.value == mood) null else mood
        _selectedMood.value = nextMood
        val shouldClearNow = _query.value.isBlank() && nextMood == null
        _uiState.update { state ->
            if (shouldClearNow) {
                state.copy(
                    selectedMood = null,
                    results = emptyList(),
                    isLoading = false,
                    isLoadingMore = false,
                    hasMore = false,
                    hasSearched = false,
                    errorMessage = null,
                )
            } else {
                state.copy(selectedMood = nextMood, isLoadingMore = false, errorMessage = null)
            }
        }
    }

    fun retry() {
        loadMoreJob?.cancel()
        loadMoreJob = null
        _retryTrigger.update { it + 1 }
    }

    fun loadMore() {
        val current = _uiState.value
        val trimmedQuery = current.query.trim()
        if (current.isLoading || current.isLoadingMore || !current.hasMore) return
        if (trimmedQuery.isEmpty() && current.selectedMood == null) return

        val requestedQuery = trimmedQuery
        val requestedMood = current.selectedMood
        val nextPage = currentPage + 1
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            searchTracksUseCase(
                query = requestedQuery,
                mood = requestedMood,
                page = nextPage,
                pageSize = PAGE_SIZE,
            ).fold(
                onSuccess = { moreTracks ->
                    if (_uiState.value.query.trim() != requestedQuery ||
                        _uiState.value.selectedMood != requestedMood
                    ) {
                        return@launch
                    }
                    currentPage = nextPage
                    val merged = (_uiState.value.results + moreTracks).distinctBy { it.id }
                    _uiState.update {
                        it.copy(
                            results = merged,
                            isLoadingMore = false,
                            hasMore = moreTracks.size >= PAGE_SIZE,
                        )
                    }
                },
                onFailure = { error ->
                    if (_uiState.value.query.trim() != requestedQuery ||
                        _uiState.value.selectedMood != requestedMood
                    ) {
                        return@launch
                    }
                    _uiState.update { it.copy(isLoadingMore = false) }
                    _events.trySend(error.toReadableMessage())
                },
            )
        }
    }

    fun playTrack(track: Track) {
        val state = _uiState.value
        // When playing a specific search query hit, seed a 1-track queue so Spotify-style Up Next
        // fills related songs rather than playing duplicate uploads/covers from the search page.
        val queue = if (state.query.isNotBlank()) {
            listOf(track)
        } else {
            state.results.ifEmpty { listOf(track) }
        }
        val index = queue.indexOfFirst { it.id == track.id }.let { if (it >= 0) it else 0 }
        viewModelScope.launch {
            playerRepository.playQueue(tracks = queue, startIndex = index)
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
        const val DEBOUNCE_MILLIS = 400L
        const val PAGE_SIZE = 20
    }
}
