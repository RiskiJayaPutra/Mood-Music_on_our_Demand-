package com.mood.app.feature.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.InsightsPeriod
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.ListeningInsightsCalculator
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.feature.search.SearchNavigationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class InsightsUiState(
    val userDisplayName: String? = null,
    val selectedPeriod: InsightsPeriod = InsightsPeriod.ALL_TIME,
    val insights: ListeningInsights = ListeningInsights(),
    val artistAvatarUrls: Map<String, String> = emptyMap(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
)

/**
 * Computes personal listening recap (total minutes, top tracks, top artists, and local time distribution).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class InsightsViewModel internal constructor(
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val playerRepository: PlayerRepository,
    private val insightsCalculator: ListeningInsightsCalculator,
    private val searchNavigationCoordinator: SearchNavigationCoordinator,
    private val computeDispatcher: CoroutineDispatcher,
    private val musicRepository: MusicRepository? = null,
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    @Inject
    constructor(
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        playerRepository: PlayerRepository,
        musicRepository: MusicRepository?,
        insightsCalculator: ListeningInsightsCalculator = ListeningInsightsCalculator(),
        searchNavigationCoordinator: SearchNavigationCoordinator = SearchNavigationCoordinator(),
    ) : this(
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        playerRepository = playerRepository,
        insightsCalculator = insightsCalculator,
        searchNavigationCoordinator = searchNavigationCoordinator,
        computeDispatcher = Dispatchers.Default,
        musicRepository = musicRepository,
    )

    private val _selectedPeriod = MutableStateFlow(InsightsPeriod.ALL_TIME)
    private val _retryTrigger = MutableStateFlow(0)
    private val _uiState = MutableStateFlow(InsightsUiState(isLoading = true))
    val uiState: StateFlow<InsightsUiState> = _uiState.asStateFlow()
    private var avatarResolveJob: Job? = null

    init {
        val affinitiesFlow = combine(authRepository.currentUser, _retryTrigger) { user, _ -> user }
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(null to emptyList())
                } else {
                    libraryRepository.observeAllTrackAffinities(user.uid)
                        .map { list -> user.displayName to list }
                        .catch { throwable ->
                            if (throwable is CancellationException) throw throwable
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    errorMessage = "Gagal memuat statistik dengar. Coba muat ulang.",
                                )
                            }
                        }
                }
            }

        combine(affinitiesFlow, _selectedPeriod) { (displayName, affinities), period ->
            Triple(
                displayName,
                period,
                insightsCalculator.compute(
                    affinities = affinities,
                    period = period,
                    nowMs = nowProvider(),
                ),
            )
        }
            .flowOn(computeDispatcher)
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Terjadi kendala saat menghitung statistik dengar.",
                    )
                }
            }
            .onEach { (displayName, period, computed) ->
                _uiState.update {
                    it.copy(
                        userDisplayName = displayName,
                        selectedPeriod = period,
                        insights = computed,
                        isLoading = false,
                        errorMessage = null,
                    )
                }
                resolveTopArtistAvatars(computed.topArtists.map { it.artistName })
            }
            .launchIn(viewModelScope)
    }

    fun retry() {
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        _retryTrigger.update { it + 1 }
    }

    fun selectPeriod(period: InsightsPeriod) {
        if (_selectedPeriod.value == period) return
        _selectedPeriod.value = period
    }

    private fun resolveTopArtistAvatars(artistNames: List<String>) {
        val repo = musicRepository ?: return
        val existing = _uiState.value.artistAvatarUrls
        val missing = artistNames.filter { it.isNotBlank() && it !in existing }
        if (missing.isEmpty()) return
        avatarResolveJob?.cancel()
        avatarResolveJob = viewModelScope.launch {
            val resolvedPairs = coroutineScope {
                missing.map { name ->
                    async {
                        val url = runCatching {
                            repo.getArtistAvatarUrl(artistName = name).getOrNull()
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                        if (!url.isNullOrBlank()) name to url else null
                    }
                }.awaitAll().filterNotNull()
            }
            if (resolvedPairs.isNotEmpty()) {
                _uiState.update { state ->
                    state.copy(artistAvatarUrls = state.artistAvatarUrls + resolvedPairs)
                }
            }
        }
    }

    fun playTopTrack(track: Track) {
        val topList = _uiState.value.insights.topTracks.map { it.track }.ifEmpty { listOf(track) }
        val startIndex = topList.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        viewModelScope.launch {
            playerRepository.playQueue(tracks = topList, startIndex = startIndex)
        }
    }

    fun openArtistSearch(artistName: String) {
        searchNavigationCoordinator.requestSearch(artistName)
    }
}
