package com.mood.app.feature.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.ListeningInsightsCalculator
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.feature.search.SearchNavigationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val insights: ListeningInsights = ListeningInsights(),
    val isLoading: Boolean = true,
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
) : ViewModel() {

    @Inject
    constructor(
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        playerRepository: PlayerRepository,
        insightsCalculator: ListeningInsightsCalculator = ListeningInsightsCalculator(),
        searchNavigationCoordinator: SearchNavigationCoordinator = SearchNavigationCoordinator(),
    ) : this(
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        playerRepository = playerRepository,
        insightsCalculator = insightsCalculator,
        searchNavigationCoordinator = searchNavigationCoordinator,
        computeDispatcher = Dispatchers.Default,
    )

    private val _uiState = MutableStateFlow(InsightsUiState(isLoading = true))
    val uiState: StateFlow<InsightsUiState> = _uiState.asStateFlow()

    init {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(null to emptyList())
                } else {
                    libraryRepository.observeAllTrackAffinities(user.uid)
                        .map { list -> user.displayName to list }
                }
            }
            .map { (displayName, affinities) ->
                displayName to insightsCalculator.compute(affinities)
            }
            .flowOn(computeDispatcher)
            .onEach { (displayName, computed) ->
                _uiState.update {
                    it.copy(
                        userDisplayName = displayName,
                        insights = computed,
                        isLoading = false,
                    )
                }
            }
            .launchIn(viewModelScope)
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
