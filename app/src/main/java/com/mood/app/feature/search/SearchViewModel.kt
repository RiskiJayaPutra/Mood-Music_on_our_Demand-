package com.mood.app.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.LyricSearchMatch
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.PagedResult
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.SearchFilterType
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.policy.DomainTextNormalizer
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.recommendation.CandidateProvenance
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PaginationTokenProvider
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.SearchTracksByLyricsUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class SearchUiState(
    val query: String = "",
    val selectedMood: MoodCategory? = null,
    val selectedFilter: SearchFilterType = SearchFilterType.SONGS,
    val results: List<Track> = emptyList(),
    val lyricResults: List<LyricSearchMatch> = emptyList(),
    val lyricSnippetsByTrackId: Map<String, String> = emptyMap(),
    val localResults: List<Track> = emptyList(),
    val hasLocalAudioPermission: Boolean = false,
    val playlistResults: List<Playlist> = emptyList(),
    val artistResults: List<ArtistSummary> = emptyList(),
    val topArtistResult: ArtistSummary? = null,
    val recommendedTracks: List<Track> = emptyList(),
    val isLoadingRecommendations: Boolean = false,
    val recentSearches: List<String> = emptyList(),
    val searchSuggestions: List<String> = emptyList(),
    val didYouMeanSuggestion: String? = null,
    val likedTrackIds: Set<String> = emptySet(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val userPlaylists: List<Playlist> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadMoreError: String? = null,
    val hasMore: Boolean = false,
    val hasSearched: Boolean = false,
    val errorMessage: String? = null,
) {
    val hasAnyResultsForActiveFilter: Boolean
        get() = when (selectedFilter) {
            SearchFilterType.SONGS -> results.isNotEmpty() || topArtistResult != null
            SearchFilterType.LYRICS -> lyricResults.isNotEmpty()
            SearchFilterType.PLAYLISTS -> playlistResults.isNotEmpty()
            SearchFilterType.ARTISTS -> artistResults.isNotEmpty()
            SearchFilterType.LOCAL -> localResults.isNotEmpty()
        }
}

private data class SearchRequest(
    val query: String = "",
    val mood: MoodCategory? = null,
    val filter: SearchFilterType = SearchFilterType.SONGS,
    val immediate: Boolean = false,
    val retryNonce: Int = 0,
    val initiated: Boolean = false,
)

private sealed interface SearchDispatch {
    data object Cleared : SearchDispatch
    data class Loading(val filter: SearchFilterType) : SearchDispatch
    data class TracksLoaded(
        val query: String,
        val result: Result<PagedResult<Track>>,
        val autoLyricMatches: List<LyricSearchMatch> = emptyList(),
        val typoCorrection: String? = null,
        val topArtist: ArtistSummary? = null,
    ) : SearchDispatch
    data class LyricsLoaded(
        val query: String,
        val result: Result<List<LyricSearchMatch>>,
    ) : SearchDispatch
    data class LocalTracksLoaded(val tracks: List<Track>, val hasPermission: Boolean) : SearchDispatch
    data class PlaylistsLoaded(
        val query: String,
        val mood: MoodCategory?,
        val result: Result<List<Playlist>>,
    ) : SearchDispatch
    data class ArtistsLoaded(
        val query: String,
        val result: Result<List<ArtistSummary>>,
    ) : SearchDispatch
}

/** Handles debounced multi-filter search (Songs, Lyrics, Playlists, Artists, Device Local) and per-user recent search history. */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchTracksUseCase: SearchTracksUseCase,
    private val musicRepository: MusicRepository?,
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val playerRepository: PlayerRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
    private val searchNavigationCoordinator: SearchNavigationCoordinator?,
    private val localAudioRepository: LocalAudioRepository,
    private val searchTracksByLyricsUseCase: SearchTracksByLyricsUseCase? = null,
    private val recommender: SpotifyStyleTrackRecommender = SpotifyStyleTrackRecommender(),
) : ViewModel() {

    constructor(
        searchTracksUseCase: SearchTracksUseCase,
        musicRepository: MusicRepository?,
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        searchNavigationCoordinator: SearchNavigationCoordinator?,
    ) : this(
        searchTracksUseCase = searchTracksUseCase,
        musicRepository = musicRepository,
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        searchNavigationCoordinator = searchNavigationCoordinator,
        localAudioRepository = NO_OP_LOCAL_AUDIO_REPOSITORY,
        searchTracksByLyricsUseCase = null,
    )

    constructor(
        searchTracksUseCase: SearchTracksUseCase,
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
    ) : this(
        searchTracksUseCase = searchTracksUseCase,
        musicRepository = null,
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        searchNavigationCoordinator = null,
        localAudioRepository = NO_OP_LOCAL_AUDIO_REPOSITORY,
        searchTracksByLyricsUseCase = null,
    )

    private val _searchRequest = MutableStateFlow(SearchRequest())

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    private var currentPage = 0
    private var loadMoreJob: Job? = null
    private var suggestionsJob: Job? = null
    private var recommendationsJob: Job? = null
    private var lastRecommendedUserId: String? = null
    private var recommendationsLoadedOnce: Boolean = false
    private var rawRecommendedTracks: List<Track> = emptyList()
    private var rawSearchResults: List<Track> = emptyList()
    @Volatile
    private var userArtistAffinities: Map<String, Double> = emptyMap()
    @Volatile
    private var playedTrackIds: Set<String> = emptySet()

    init {
        observeUserScopedState()
        observeUserPersonalization()
        observeSearchPipeline()
        observeExternalSearchRequests()
    }

    private fun observeUserPersonalization() {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(emptyMap<String, Double>() to emptySet<String>())
                } else {
                    combine(
                        libraryRepository.observeTrackAffinities(user.uid),
                        libraryRepository.observeHistory(user.uid),
                    ) { affinities, history ->
                        val artistScores = HashMap<String, Double>()
                        val played = HashSet<String>(affinities.size + history.size)
                        for (affinity in affinities) {
                            if (affinity.positivePlayCount > 0 || affinity.totalListenMs >= 30_000L) {
                                played += affinity.track.id
                            }
                            val artistKey = DomainTextNormalizer.normalizeArtist(affinity.track.artistName)
                            if (artistKey.isNotBlank()) {
                                val contrib = (affinity.positivePlayCount * 0.28) +
                                    ((affinity.totalListenMs / 180_000.0) * 0.18)
                                artistScores[artistKey] = (artistScores[artistKey] ?: 0.0) + contrib
                            }
                        }
                        for (track in history) {
                            played += track.id
                            val artistKey = DomainTextNormalizer.normalizeArtist(track.artistName)
                            if (artistKey.isNotBlank()) {
                                artistScores[artistKey] = (artistScores[artistKey] ?: 0.0) + 0.15
                            }
                        }
                        val normalizedAffinities = artistScores.mapValues { (_, raw) ->
                            raw.coerceIn(0.0, 1.0)
                        }
                        normalizedAffinities to played
                    }
                }
            }
            .onEach { (artistAffinities, played) ->
                userArtistAffinities = artistAffinities
                playedTrackIds = played
            }
            .launchIn(viewModelScope)
    }

    private fun observeExternalSearchRequests() {
        searchNavigationCoordinator?.pendingQuery
            ?.onEach { pending ->
                if (!pending.isNullOrBlank()) {
                    val consumed = searchNavigationCoordinator.consumePendingQuery()
                    if (!consumed.isNullOrBlank()) {
                        selectRecentSearch(consumed)
                    }
                }
            }
            ?.launchIn(viewModelScope)
    }

    private data class UserSearchScopeSnapshot(
        val likedIds: Set<String> = emptySet(),
        val downloads: Map<String, DownloadState> = emptyMap(),
        val playlists: List<Playlist> = emptyList(),
        val recentSearches: List<String> = emptyList(),
    )

    private fun observeUserScopedState() {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(UserSearchScopeSnapshot())
                } else {
                    combine(
                        libraryRepository.observeLikedTrackIds(user.uid),
                        downloadRepository.observeDownloadStates(user.uid),
                        libraryRepository.observePlaylists(user.uid),
                        libraryRepository.observeRecentSearches(user.uid),
                    ) { likedIds, downloads, playlists, recent ->
                        UserSearchScopeSnapshot(
                            likedIds = likedIds,
                            downloads = downloads,
                            playlists = playlists,
                            recentSearches = recent,
                        )
                    }
                }
            }
            .onEach { snapshot ->
                _uiState.update { state ->
                    val updatedRecommended = if (rawRecommendedTracks.isNotEmpty()) {
                        TrackVisibilityPolicy.filterAndRankForDiscovery(
                            tracks = rawRecommendedTracks,
                            likedTrackIds = snapshot.likedIds,
                        ).take(PAGE_SIZE)
                    } else {
                        state.recommendedTracks.filter {
                            TrackVisibilityPolicy.isVisibleOnDiscovery(it, snapshot.likedIds)
                        }
                    }
                    state.copy(
                        likedTrackIds = snapshot.likedIds,
                        downloadStates = snapshot.downloads,
                        userPlaylists = snapshot.playlists,
                        recentSearches = snapshot.recentSearches,
                        recommendedTracks = updatedRecommended,
                    )
                }
                val currentUid = authRepository.currentUser.value?.uid
                if (!recommendationsLoadedOnce || currentUid != lastRecommendedUserId) {
                    loadInitialRecommendations(currentUid)
                }
            }
            .launchIn(viewModelScope)
    }

    private fun loadInitialRecommendations(userId: String?) {
        val repo = musicRepository ?: return
        recommendationsLoadedOnce = true
        lastRecommendedUserId = userId
        recommendationsJob?.cancel()
        recommendationsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingRecommendations = true) }
            val likedIds = _uiState.value.likedTrackIds
            var seedTracks: List<Track> = emptyList()
            var affinities: List<com.mood.app.domain.model.TrackAffinity> = emptyList()
            var likedTracks: List<Track> = emptyList()
            var historyTracks: List<Track> = emptyList()
            val mergedProvenance = LinkedHashMap<String, CandidateProvenance>()
            val mergedSourceRank = LinkedHashMap<String, Int>()

            val personalTracks = if (userId != null) {
                runCatching {
                    affinities = libraryRepository.observeTrackAffinities(userId).firstOrNull().orEmpty()
                    likedTracks = libraryRepository.observeLikedTracks(userId).firstOrNull().orEmpty()
                    historyTracks = libraryRepository.observeHistory(userId).firstOrNull().orEmpty()
                    val affinityTracks = affinities
                        .sortedByDescending { it.positivePlayCount }
                        .map { it.track }
                    val selected = ArrayList<Track>(MAX_RECOMMENDATION_SEEDS)
                    val seenArtists = HashSet<String>()
                    for (candidate in affinityTracks + likedTracks + historyTracks) {
                        if (candidate.isLocalDeviceTrack) continue
                        val artistKey = candidate.artistName.trim().lowercase(Locale.ROOT)
                        if (selected.isEmpty() || artistKey !in seenArtists) {
                            selected.add(candidate)
                            if (artistKey.isNotBlank()) seenArtists.add(artistKey)
                            if (selected.size >= MAX_RECOMMENDATION_SEEDS) break
                        }
                    }
                    seedTracks = selected
                }

                if (seedTracks.isNotEmpty()) {
                    val bundles = coroutineScope {
                        seedTracks.mapIndexed { index, seed ->
                            val otherSeeds = seedTracks.filterNot { it.id == seed.id }
                            val fetchLimit = if (index == 0) 20 else 14
                            async {
                                val bundle = runCatching {
                                    repo.getRelatedTrackBundle(
                                        track = seed,
                                        tasteSeedTracks = otherSeeds,
                                        limit = fetchLimit,
                                    ).getOrNull()
                                }.getOrNull()
                                if (bundle != null && bundle.tracks.isNotEmpty()) {
                                    bundle
                                } else {
                                    com.mood.app.domain.repository.RelatedTrackBundle(
                                        tracks = runCatching {
                                            repo.getRelatedTracks(seed, limit = fetchLimit).getOrDefault(emptyList())
                                        }.getOrDefault(emptyList()),
                                    )
                                }
                            }
                        }.map { it.await() }
                    }
                    bundles.forEach { bundle ->
                        bundle.provenance.forEach { (id, prov) ->
                            val existing = mergedProvenance[id]
                            if (existing == null || prov.coOccurrenceWeight > existing.coOccurrenceWeight) {
                                mergedProvenance[id] = prov
                            }
                        }
                        bundle.sourceRank.forEach { (id, rank) ->
                            val existing = mergedSourceRank[id]
                            if (existing == null || rank < existing) {
                                mergedSourceRank[id] = rank
                            }
                        }
                    }
                    // Interleave across seeds so all taste clusters appear fairly
                    val maxLen = bundles.maxOfOrNull { it.tracks.size } ?: 0
                    buildList {
                        for (i in 0 until maxLen) {
                            for (b in bundles) {
                                if (i < b.tracks.size) add(b.tracks[i])
                            }
                        }
                    }
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }

            val personalQuality = personalTracks
                .filter { YouTubeMapper.isQualityMusicTrack(it) }
                .distinctBy { it.id }

            // Score with SpotifyStyleTrackRecommender (enforcing cooldown, taste intersection,
            // artist spacing, and excluding overplayed frequent songs so Search pre-recommendations
            // feel fresh & unplayed rather than repeating history).
            val smartRankedPersonal = if (seedTracks.isNotEmpty() && personalQuality.isNotEmpty()) {
                val frequentTracks = recommender.rankFrequentlyPlayed(affinities, limit = 8).map { it.track }
                recommender.recommendForHomeDiscovery(
                    seeds = seedTracks,
                    candidates = personalQuality,
                    affinities = affinities,
                    likedTracks = likedTracks,
                    historyTracks = historyTracks,
                    frequentTracks = frequentTracks,
                    limit = PAGE_SIZE,
                    candidateProvenance = mergedProvenance,
                    candidateSourceRank = mergedSourceRank,
                )
            } else {
                TrackVisibilityPolicy.filterAndRankForDiscovery(
                    tracks = personalQuality,
                    likedTrackIds = likedIds,
                )
            }

            val trendingTracks = if (smartRankedPersonal.size < TARGET_RECOMMENDATIONS) {
                runCatching { repo.getTrendingTracks(page = 0, pageSize = PAGE_SIZE).getOrDefault(emptyList()) }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }

            val visibleBackfill = if (trendingTracks.isNotEmpty()) {
                val existingIds = smartRankedPersonal.mapTo(HashSet()) { it.id }
                TrackVisibilityPolicy.filterAndRankForDiscovery(
                    tracks = trendingTracks
                        .filter { YouTubeMapper.isQualityMusicTrack(it) && it.id !in existingIds },
                    likedTrackIds = likedIds,
                )
            } else {
                emptyList()
            }

            var finalList = (smartRankedPersonal + visibleBackfill).distinctBy { it.id }

            if (finalList.size < MIN_RECOMMENDATIONS) {
                val moodBackfill = runCatching {
                    repo.getTracksByMood(
                        mood = MoodCategory.CHILL,
                        page = 0,
                        pageSize = PAGE_SIZE,
                    ).getOrDefault(emptyList())
                }.getOrDefault(emptyList())
                if (moodBackfill.isNotEmpty()) {
                    val existingIds = finalList.mapTo(HashSet()) { it.id }
                    val visibleMood = TrackVisibilityPolicy.filterAndRankForDiscovery(
                        tracks = moodBackfill
                            .filter { YouTubeMapper.isQualityMusicTrack(it) && it.id !in existingIds },
                        likedTrackIds = likedIds,
                    )
                    finalList = (finalList + visibleMood).distinctBy { it.id }
                }
            }

            rawRecommendedTracks = (personalQuality + trendingTracks).distinctBy { it.id }
            val latestLikedIds = _uiState.value.likedTrackIds
            val finalVisible = finalList
                .filter { TrackVisibilityPolicy.isVisibleOnDiscovery(it, latestLikedIds) }
                .take(PAGE_SIZE)

            _uiState.update {
                it.copy(
                    recommendedTracks = finalVisible,
                    isLoadingRecommendations = false,
                )
            }
        }
    }

    private fun observeSearchPipeline() {
        _searchRequest
            .filter { it.initiated }
            .debounce { req ->
                when {
                    req.immediate -> 0L
                    req.filter == SearchFilterType.LOCAL && req.query.isBlank() -> 0L
                    req.filter == SearchFilterType.LYRICS && req.query.isBlank() -> 0L
                    req.query.isBlank() && req.mood == null -> 0L
                    else -> DEBOUNCE_MILLIS
                }
            }
            .map { req -> req.copy(query = req.query.trim()) }
            .distinctUntilChanged { old, new ->
                old.query == new.query &&
                    old.mood == new.mood &&
                    old.filter == new.filter &&
                    old.retryNonce == new.retryNonce
            }
            .flatMapLatest { tuple ->
                loadMoreJob?.cancel()
                loadMoreJob = null
                val isEmptyRequest = when (tuple.filter) {
                    SearchFilterType.LOCAL -> false
                    SearchFilterType.LYRICS -> tuple.query.isEmpty()
                    else -> tuple.query.isEmpty() && tuple.mood == null
                }
                if (isEmptyRequest) {
                    flowOf<SearchDispatch>(SearchDispatch.Cleared)
                } else {
                    flow<SearchDispatch> {
                        currentPage = 0
                        emit(SearchDispatch.Loading(tuple.filter))
                        when (tuple.filter) {
                            SearchFilterType.SONGS -> {
                                val lyricUseCase = searchTracksByLyricsUseCase
                                val shouldAutoDetectLyrics = lyricUseCase != null &&
                                    LyricSnippetMatcher.isLikelyLyricQuery(tuple.query)
                                if (shouldAutoDetectLyrics) {
                                    val (tracksResult, autoLyricMatches) = coroutineScope {
                                        val tracksDeferred = async {
                                            searchTracksUseCase.paged(
                                                query = tuple.query,
                                                mood = tuple.mood,
                                                page = 0,
                                                pageSize = PAGE_SIZE,
                                            )
                                        }
                                        val lyricsDeferred = async {
                                            runCatching {
                                                val knownTracks = buildKnownTracksById()
                                                lyricUseCase(
                                                    rawQuery = tuple.query,
                                                    cachedTracksById = knownTracks,
                                                    limit = AUTO_LYRIC_SEARCH_LIMIT,
                                                ).getOrDefault(emptyList())
                                            }.onFailure { throwable ->
                                                if (throwable is CancellationException) throw throwable
                                            }.getOrDefault(emptyList())
                                        }
                                        tracksDeferred.await() to lyricsDeferred.await()
                                    }
                                    val typoCorrection = resolveTypoCorrectionIfNeeded(
                                        query = tuple.query,
                                        tracksResult = tracksResult,
                                        autoLyricMatches = autoLyricMatches,
                                    )
                                    emit(
                                        SearchDispatch.TracksLoaded(
                                            query = tuple.query,
                                            result = tracksResult,
                                            autoLyricMatches = autoLyricMatches,
                                            typoCorrection = typoCorrection,
                                        ),
                                    )
                                } else {
                                    val shouldCheckTopArtist = tuple.mood == null &&
                                        tuple.query.isNotBlank() &&
                                        tuple.query.split(DomainTextNormalizer.WHITESPACE_REGEX)
                                            .count { it.isNotBlank() } in 1..4
                                    val (result, topArtist) = coroutineScope {
                                        val tracksDeferred = async {
                                            searchTracksUseCase.paged(
                                                query = tuple.query,
                                                mood = tuple.mood,
                                                page = 0,
                                                pageSize = PAGE_SIZE,
                                            )
                                        }
                                        val artistDeferred = async {
                                            if (shouldCheckTopArtist) {
                                                resolveTopArtistIfMatching(tuple.query)
                                            } else {
                                                null
                                            }
                                        }
                                        tracksDeferred.await() to artistDeferred.await()
                                    }
                                    val typoCorrection = resolveTypoCorrectionIfNeeded(
                                        query = tuple.query,
                                        tracksResult = result,
                                        autoLyricMatches = emptyList(),
                                    )
                                    emit(
                                        SearchDispatch.TracksLoaded(
                                            query = tuple.query,
                                            result = result,
                                            typoCorrection = typoCorrection,
                                            topArtist = topArtist,
                                        ),
                                    )
                                }
                            }
                            SearchFilterType.LYRICS -> {
                                val lyricUseCase = searchTracksByLyricsUseCase
                                val result = if (lyricUseCase != null) {
                                    val knownTracks = buildKnownTracksById()
                                    lyricUseCase(
                                        rawQuery = tuple.query,
                                        cachedTracksById = knownTracks,
                                        limit = PAGE_SIZE,
                                    )
                                } else if (musicRepository != null) {
                                    musicRepository.searchTracksByLyrics(
                                        lyricSnippet = tuple.query,
                                        limit = PAGE_SIZE,
                                    ).map { tracks -> tracks.map { LyricSearchMatch(track = it) } }
                                } else {
                                    Result.success(emptyList())
                                }
                                emit(SearchDispatch.LyricsLoaded(query = tuple.query, result = result))
                            }
                            SearchFilterType.PLAYLISTS -> {
                                val result = musicRepository?.searchPlaylists(
                                    query = tuple.query,
                                    mood = tuple.mood,
                                    page = 0,
                                    pageSize = PAGE_SIZE,
                                ) ?: Result.success(emptyList())
                                emit(
                                    SearchDispatch.PlaylistsLoaded(
                                        query = tuple.query,
                                        mood = tuple.mood,
                                        result = result,
                                    ),
                                )
                            }
                            SearchFilterType.ARTISTS -> {
                                val effectiveQuery = tuple.query.ifBlank { tuple.mood?.label.orEmpty() }
                                val result = if (effectiveQuery.isBlank()) {
                                    Result.success(emptyList())
                                } else {
                                    musicRepository?.searchArtists(
                                        query = effectiveQuery,
                                        page = 0,
                                        pageSize = PAGE_SIZE,
                                    ) ?: Result.success(emptyList())
                                }
                                emit(
                                    SearchDispatch.ArtistsLoaded(
                                        query = effectiveQuery,
                                        result = result,
                                    ),
                                )
                            }
                            SearchFilterType.LOCAL -> {
                                val hasPermission = localAudioRepository.hasReadAudioPermission()
                                val tracks = if (hasPermission) {
                                    localAudioRepository.searchLocalTracks(tuple.query)
                                } else {
                                    emptyList()
                                }
                                emit(SearchDispatch.LocalTracksLoaded(tracks = tracks, hasPermission = hasPermission))
                            }
                        }
                    }
                }
            }
            .onEach { dispatch ->
                when (dispatch) {
                    SearchDispatch.Cleared -> {
                        currentPage = 0
                        rawSearchResults = emptyList()
                        _uiState.update {
                            it.copy(
                                results = emptyList(),
                                lyricResults = emptyList(),
                                lyricSnippetsByTrackId = emptyMap(),
                                playlistResults = emptyList(),
                                artistResults = emptyList(),
                                topArtistResult = null,
                                didYouMeanSuggestion = null,
                                isLoading = false,
                                isLoadingMore = false,
                                hasMore = false,
                                hasSearched = false,
                                errorMessage = null,
                            )
                        }
                    }
                    is SearchDispatch.Loading -> {
                        _uiState.update {
                            it.copy(
                                isLoading = true,
                                isLoadingMore = false,
                                errorMessage = null,
                            )
                        }
                    }
                    is SearchDispatch.TracksLoaded -> {
                        val lyricSnippets = extractLyricSnippets(dispatch.autoLyricMatches)
                        dispatch.result.fold(
                            onSuccess = { paged ->
                                rawSearchResults = paged.items
                                val likedIds = _uiState.value.likedTrackIds
                                val standardRanked = if (dispatch.query.isNotBlank()) {
                                    // Explicit search: 4-tier Query-Intent + Official-First + Personalization
                                    // (keeps specific cover/live/indie requests searchable!)
                                    TrackVisibilityPolicy.rankExplicitSearchResults(
                                        query = dispatch.query,
                                        tracks = paged.items,
                                        likedTrackIds = likedIds,
                                        userArtistAffinities = userArtistAffinities,
                                        playedTrackIds = playedTrackIds,
                                    )
                                } else {
                                    // Pure mood-chip browse (no query typed): strict official + liked-only
                                    TrackVisibilityPolicy.filterAndRankForDiscovery(
                                        tracks = paged.items,
                                        likedTrackIds = likedIds,
                                    )
                                }
                                val finalRanked = if (dispatch.autoLyricMatches.isNotEmpty()) {
                                    mergeAutoLyricMatches(
                                        query = dispatch.query,
                                        standardRanked = standardRanked,
                                        autoLyricMatches = dispatch.autoLyricMatches,
                                    )
                                } else {
                                    standardRanked
                                }
                                _uiState.update {
                                    it.copy(
                                        results = finalRanked,
                                        topArtistResult = dispatch.topArtist,
                                        lyricSnippetsByTrackId = lyricSnippets,
                                        didYouMeanSuggestion = dispatch.typoCorrection,
                                        isLoading = false,
                                        hasMore = paged.hasNextPage,
                                        hasSearched = true,
                                        errorMessage = null,
                                    )
                                }
                            },
                            onFailure = { error ->
                                if (dispatch.autoLyricMatches.isNotEmpty()) {
                                    val fallbackTracks = dispatch.autoLyricMatches.map { it.track }
                                    rawSearchResults = fallbackTracks
                                    _uiState.update {
                                        it.copy(
                                            results = fallbackTracks,
                                            lyricSnippetsByTrackId = lyricSnippets,
                                            isLoading = false,
                                            hasMore = false,
                                            hasSearched = true,
                                            errorMessage = null,
                                        )
                                    }
                                } else {
                                    rawSearchResults = emptyList()
                                    _uiState.update {
                                        it.copy(
                                            results = emptyList(),
                                            lyricSnippetsByTrackId = emptyMap(),
                                            isLoading = false,
                                            hasMore = false,
                                            hasSearched = true,
                                            errorMessage = error.toReadableMessage(),
                                        )
                                    }
                                }
                            },
                        )
                    }
                    is SearchDispatch.LyricsLoaded -> {
                        dispatch.result.fold(
                            onSuccess = { matches ->
                                val snippets = extractLyricSnippets(matches)
                                _uiState.update {
                                    it.copy(
                                        lyricResults = matches,
                                        lyricSnippetsByTrackId = snippets,
                                        isLoading = false,
                                        hasMore = false,
                                        hasSearched = true,
                                        errorMessage = null,
                                    )
                                }
                            },
                            onFailure = { error ->
                                _uiState.update {
                                    it.copy(
                                        lyricResults = emptyList(),
                                        lyricSnippetsByTrackId = emptyMap(),
                                        isLoading = false,
                                        hasMore = false,
                                        hasSearched = true,
                                        errorMessage = error.toReadableMessage(),
                                    )
                                }
                            },
                        )
                    }
                    is SearchDispatch.LocalTracksLoaded -> {
                        _uiState.update {
                            it.copy(
                                localResults = dispatch.tracks,
                                hasLocalAudioPermission = dispatch.hasPermission,
                                isLoading = false,
                                hasMore = false,
                                hasSearched = true,
                                errorMessage = null,
                            )
                        }
                    }
                    is SearchDispatch.PlaylistsLoaded -> {
                        dispatch.result.fold(
                            onSuccess = { playlists ->
                                val tokenHasMore = (musicRepository as? PaginationTokenProvider)
                                    ?.hasMoreSearchPlaylists(dispatch.query, dispatch.mood, 0)
                                _uiState.update {
                                    it.copy(
                                        playlistResults = playlists,
                                        isLoading = false,
                                        hasMore = tokenHasMore ?: (playlists.size >= PAGE_SIZE),
                                        hasSearched = true,
                                        errorMessage = null,
                                    )
                                }
                            },
                            onFailure = { error ->
                                _uiState.update {
                                    it.copy(
                                        playlistResults = emptyList(),
                                        isLoading = false,
                                        hasMore = false,
                                        hasSearched = true,
                                        errorMessage = error.toReadableMessage(),
                                    )
                                }
                            },
                        )
                    }
                    is SearchDispatch.ArtistsLoaded -> {
                        dispatch.result.fold(
                            onSuccess = { artists ->
                                val tokenHasMore = (musicRepository as? PaginationTokenProvider)
                                    ?.hasMoreSearchArtists(dispatch.query, 0)
                                _uiState.update {
                                    it.copy(
                                        artistResults = artists,
                                        isLoading = false,
                                        hasMore = tokenHasMore ?: (artists.size >= PAGE_SIZE),
                                        hasSearched = true,
                                        errorMessage = null,
                                    )
                                }
                            },
                            onFailure = { error ->
                                _uiState.update {
                                    it.copy(
                                        artistResults = emptyList(),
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
        suggestionsJob?.cancel()
        suggestionsJob = null
        val activeRequest = _searchRequest.value
        _searchRequest.value = activeRequest.copy(
            query = query,
            immediate = false,
            initiated = true,
        )
        val trimmed = query.trim()
        val shouldClearNow = when (activeRequest.filter) {
            SearchFilterType.LOCAL -> false
            SearchFilterType.LYRICS -> query.isBlank()
            else -> query.isBlank() && activeRequest.mood == null
        }
        _uiState.update { state ->
            if (shouldClearNow) {
                state.copy(
                    query = query,
                    results = emptyList(),
                    lyricResults = emptyList(),
                    lyricSnippetsByTrackId = emptyMap(),
                    playlistResults = emptyList(),
                    artistResults = emptyList(),
                    topArtistResult = null,
                    searchSuggestions = emptyList(),
                    isLoading = false,
                    isLoadingMore = false,
                    hasMore = false,
                    hasSearched = false,
                    errorMessage = null,
                )
            } else {
                state.copy(
                    query = query,
                    searchSuggestions = if (trimmed.length < 2) emptyList() else state.searchSuggestions,
                    isLoadingMore = false,
                    errorMessage = null,
                )
            }
        }

        if (trimmed.length >= 2 &&
            activeRequest.filter != SearchFilterType.LOCAL &&
            activeRequest.filter != SearchFilterType.LYRICS
        ) {
            fetchSuggestionsDebounced(trimmed)
        }
    }

    private fun fetchSuggestionsDebounced(trimmedQuery: String) {
        suggestionsJob = viewModelScope.launch {
            delay(SUGGESTIONS_DEBOUNCE_MILLIS)
            if (_uiState.value.query.trim() != trimmedQuery) return@launch
            val remoteSuggestions = try {
                musicRepository?.getSearchSuggestions(trimmedQuery).orEmpty()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
            if (_uiState.value.query.trim() != trimmedQuery) return@launch

            val matchingRecent = _uiState.value.recentSearches.filter { recent ->
                recent.contains(trimmedQuery, ignoreCase = true) &&
                    !recent.equals(trimmedQuery, ignoreCase = true)
            }
            val merged = buildList {
                val seen = HashSet<String>()
                matchingRecent.forEach { item ->
                    val cleaned = item.trim()
                    if (cleaned.isNotBlank() && seen.add(cleaned.lowercase(Locale.ROOT))) {
                        add(cleaned)
                    }
                }
                remoteSuggestions.forEach { item ->
                    val cleaned = item.trim()
                    if (cleaned.isNotBlank() && seen.add(cleaned.lowercase(Locale.ROOT))) {
                        add(cleaned)
                    }
                }
            }.take(MAX_SUGGESTIONS)

            _uiState.update { state ->
                if (state.query.trim() == trimmedQuery) {
                    state.copy(searchSuggestions = merged)
                } else {
                    state
                }
            }
        }
    }

    fun submitQuery() {
        suggestionsJob?.cancel()
        suggestionsJob = null
        _uiState.update { it.copy(searchSuggestions = emptyList()) }
        val current = _searchRequest.value
        val trimmed = current.query.trim()
        val isEmptySubmission = when (current.filter) {
            SearchFilterType.LOCAL -> false
            SearchFilterType.LYRICS -> trimmed.isEmpty()
            else -> trimmed.isEmpty() && current.mood == null
        }
        if (isEmptySubmission) return
        if (trimmed.length >= 2) {
            recordSearchQueryAsync(trimmed)
        }
        _searchRequest.update {
            it.copy(
                immediate = true,
                retryNonce = it.retryNonce + 1,
                initiated = true,
            )
        }
    }

    fun selectSuggestion(suggestion: String) {
        selectRecentSearch(suggestion)
    }

    fun selectRecentSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        loadMoreJob?.cancel()
        loadMoreJob = null
        suggestionsJob?.cancel()
        suggestionsJob = null
        _searchRequest.update {
            SearchRequest(
                query = trimmed,
                mood = null,
                filter = SearchFilterType.SONGS,
                immediate = true,
                retryNonce = it.retryNonce + 1,
                initiated = true,
            )
        }
        _uiState.update {
            it.copy(
                query = trimmed,
                selectedMood = null,
                selectedFilter = SearchFilterType.SONGS,
                searchSuggestions = emptyList(),
                isLoadingMore = false,
                errorMessage = null,
            )
        }
        recordSearchQueryAsync(trimmed)
    }

    fun selectArtistResult(artist: ArtistSummary) {
        selectRecentSearch(artist.name)
    }

    fun recordCurrentQueryIfPresent() {
        val trimmed = _uiState.value.query.trim()
        if (trimmed.length >= 2) {
            recordSearchQueryAsync(trimmed)
        }
    }

    fun deleteRecentSearch(query: String) {
        val uid = authRepository.currentUser.value?.uid ?: return
        viewModelScope.launch {
            libraryRepository.deleteRecentSearch(uid, query)
        }
    }

    fun clearRecentSearches() {
        val uid = authRepository.currentUser.value?.uid ?: return
        viewModelScope.launch {
            libraryRepository.clearRecentSearches(uid)
        }
    }

    private fun recordSearchQueryAsync(query: String) {
        val uid = authRepository.currentUser.value?.uid ?: return
        viewModelScope.launch {
            libraryRepository.recordRecentSearch(uid, query)
        }
    }

    fun onFilterSelected(filter: SearchFilterType) {
        if (_searchRequest.value.filter == filter) return
        loadMoreJob?.cancel()
        loadMoreJob = null
        if (filter == SearchFilterType.LYRICS || filter == SearchFilterType.LOCAL) {
            suggestionsJob?.cancel()
            suggestionsJob = null
        }
        _searchRequest.update {
            it.copy(
                filter = filter,
                immediate = true,
                initiated = true,
            )
        }
        _uiState.update { state ->
            val clearForBlankLyrics = filter == SearchFilterType.LYRICS && state.query.isBlank()
            state.copy(
                selectedFilter = filter,
                searchSuggestions = if (filter == SearchFilterType.LYRICS || filter == SearchFilterType.LOCAL) {
                    emptyList()
                } else {
                    state.searchSuggestions
                },
                lyricResults = if (clearForBlankLyrics) emptyList() else state.lyricResults,
                lyricSnippetsByTrackId = if (clearForBlankLyrics) emptyMap() else state.lyricSnippetsByTrackId,
                hasSearched = if (clearForBlankLyrics) false else state.hasSearched,
                isLoadingMore = false,
                hasMore = false,
                errorMessage = null,
            )
        }
    }

    fun onMoodFilterToggle(mood: MoodCategory?) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        val current = _searchRequest.value
        val nextMood = if (mood == null || current.mood == mood) null else mood
        _searchRequest.value = current.copy(
            mood = nextMood,
            immediate = true,
            initiated = true,
        )
        val shouldClearNow = when (current.filter) {
            SearchFilterType.LOCAL -> false
            SearchFilterType.LYRICS -> current.query.isBlank()
            else -> current.query.isBlank() && nextMood == null
        }
        _uiState.update { state ->
            if (shouldClearNow) {
                state.copy(
                    selectedMood = null,
                    results = emptyList(),
                    lyricResults = emptyList(),
                    lyricSnippetsByTrackId = emptyMap(),
                    playlistResults = emptyList(),
                    artistResults = emptyList(),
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

    fun fillQuery(query: String) {
        onQueryChange(query)
    }

    fun clearSearchSession() {
        loadMoreJob?.cancel()
        loadMoreJob = null
        suggestionsJob?.cancel()
        suggestionsJob = null
        currentPage = 0
        rawSearchResults = emptyList()
        _searchRequest.value = SearchRequest(
            query = "",
            mood = null,
            filter = SearchFilterType.SONGS,
            immediate = true,
            initiated = true,
        )
        _uiState.update {
            it.copy(
                query = "",
                selectedMood = null,
                selectedFilter = SearchFilterType.SONGS,
                results = emptyList(),
                lyricResults = emptyList(),
                lyricSnippetsByTrackId = emptyMap(),
                playlistResults = emptyList(),
                artistResults = emptyList(),
                topArtistResult = null,
                searchSuggestions = emptyList(),
                isLoading = false,
                isLoadingMore = false,
                hasMore = false,
                hasSearched = false,
                errorMessage = null,
            )
        }
    }

    fun retry() {
        loadMoreJob?.cancel()
        loadMoreJob = null
        _searchRequest.update {
            it.copy(
                immediate = true,
                retryNonce = it.retryNonce + 1,
                initiated = true,
            )
        }
    }

    fun loadMore() {
        val current = _uiState.value
        val trimmedQuery = current.query.trim()
        if (current.isLoading || current.isLoadingMore || !current.hasMore) return
        if (trimmedQuery.isEmpty() && current.selectedMood == null) return

        val requestedQuery = trimmedQuery
        val requestedMood = current.selectedMood
        val requestedFilter = current.selectedFilter
        val nextPage = currentPage + 1
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true, loadMoreError = null) }
            when (requestedFilter) {
                SearchFilterType.SONGS -> {
                    searchTracksUseCase.paged(
                        query = requestedQuery,
                        mood = requestedMood,
                        page = nextPage,
                        pageSize = PAGE_SIZE,
                    ).fold(
                        onSuccess = { paged ->
                            if (_uiState.value.query.trim() != requestedQuery ||
                                _uiState.value.selectedMood != requestedMood ||
                                _uiState.value.selectedFilter != requestedFilter
                            ) {
                                return@launch
                            }
                            currentPage = nextPage
                            val existingResults = _uiState.value.results
                            val existingIds = existingResults.mapTo(HashSet()) { it.id }
                            val newRawItems = paged.items.filter { it.id !in existingIds }
                            rawSearchResults = (rawSearchResults + newRawItems).distinctBy { it.id }
                            val likedIds = _uiState.value.likedTrackIds
                            val rankedNewPage = if (requestedQuery.isNotBlank()) {
                                TrackVisibilityPolicy.rankExplicitSearchResults(
                                    query = requestedQuery,
                                    tracks = newRawItems,
                                    likedTrackIds = likedIds,
                                    userArtistAffinities = userArtistAffinities,
                                    playedTrackIds = playedTrackIds,
                                )
                            } else {
                                TrackVisibilityPolicy.filterAndRankForDiscovery(
                                    tracks = newRawItems,
                                    likedTrackIds = likedIds,
                                )
                            }
                            val preserveVersion = requestedQuery.isNotBlank() &&
                                CoreSongTitleDeduplicator.detectVersionBucket(requestedQuery) !=
                                CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO
                            val dedupKeySelector: (Track) -> String = if (requestedQuery.isNotBlank()) {
                                { track ->
                                    CoreSongTitleDeduplicator.searchDedupKey(
                                        track = track,
                                        preserveVersionBucket = preserveVersion,
                                    )
                                }
                            } else {
                                { track -> CoreSongTitleDeduplicator.extractCoreSongTitle(track).ifBlank { track.id } }
                            }
                            val existingDedupKeys = existingResults.mapTo(HashSet(), dedupKeySelector)
                            val appendedNewItems = rankedNewPage.filter { candidate ->
                                candidate.id !in existingIds && existingDedupKeys.add(dedupKeySelector(candidate))
                            }
                            _uiState.update {
                                it.copy(
                                    results = it.results + appendedNewItems,
                                    isLoadingMore = false,
                                    loadMoreError = null,
                                    hasMore = paged.hasNextPage,
                                )
                            }
                        },
                        onFailure = { error ->
                            if (_uiState.value.query.trim() != requestedQuery ||
                                _uiState.value.selectedMood != requestedMood ||
                                _uiState.value.selectedFilter != requestedFilter
                            ) {
                                return@launch
                            }
                            val readable = error.toReadableMessage()
                            _uiState.update { it.copy(isLoadingMore = false, loadMoreError = readable) }
                            _events.trySend(readable)
                        },
                    )
                }
                SearchFilterType.PLAYLISTS -> {
                    val result = musicRepository?.searchPlaylists(
                        query = requestedQuery,
                        mood = requestedMood,
                        page = nextPage,
                        pageSize = PAGE_SIZE,
                    ) ?: Result.success(emptyList())
                    result.fold(
                        onSuccess = { morePlaylists ->
                            if (_uiState.value.query.trim() != requestedQuery ||
                                _uiState.value.selectedMood != requestedMood ||
                                _uiState.value.selectedFilter != requestedFilter
                            ) {
                                return@launch
                            }
                            currentPage = nextPage
                            val merged = (_uiState.value.playlistResults + morePlaylists).distinctBy { it.id }
                            val tokenHasMore = (musicRepository as? PaginationTokenProvider)
                                ?.hasMoreSearchPlaylists(requestedQuery, requestedMood, nextPage)
                            _uiState.update {
                                it.copy(
                                    playlistResults = merged,
                                    isLoadingMore = false,
                                    loadMoreError = null,
                                    hasMore = tokenHasMore ?: (morePlaylists.size >= PAGE_SIZE),
                                )
                            }
                        },
                        onFailure = { error ->
                            if (_uiState.value.query.trim() != requestedQuery ||
                                _uiState.value.selectedMood != requestedMood ||
                                _uiState.value.selectedFilter != requestedFilter
                            ) {
                                return@launch
                            }
                            val readable = error.toReadableMessage()
                            _uiState.update { it.copy(isLoadingMore = false, loadMoreError = readable) }
                            _events.trySend(readable)
                        },
                    )
                }
                SearchFilterType.ARTISTS -> {
                    val effectiveQuery = requestedQuery.ifBlank { requestedMood?.label.orEmpty() }
                    val result = if (effectiveQuery.isBlank()) {
                        Result.success(emptyList())
                    } else {
                        musicRepository?.searchArtists(
                            query = effectiveQuery,
                            page = nextPage,
                            pageSize = PAGE_SIZE,
                        ) ?: Result.success(emptyList())
                    }
                    result.fold(
                        onSuccess = { moreArtists ->
                            if (_uiState.value.query.trim() != requestedQuery ||
                                _uiState.value.selectedMood != requestedMood ||
                                _uiState.value.selectedFilter != requestedFilter
                            ) {
                                return@launch
                            }
                            currentPage = nextPage
                            val merged = (_uiState.value.artistResults + moreArtists).distinctBy { it.id }
                            val tokenHasMore = (musicRepository as? PaginationTokenProvider)
                                ?.hasMoreSearchArtists(effectiveQuery, nextPage)
                            _uiState.update {
                                it.copy(
                                    artistResults = merged,
                                    isLoadingMore = false,
                                    loadMoreError = null,
                                    hasMore = tokenHasMore ?: (moreArtists.size >= PAGE_SIZE),
                                )
                            }
                        },
                        onFailure = { error ->
                            if (_uiState.value.query.trim() != requestedQuery ||
                                _uiState.value.selectedMood != requestedMood ||
                                _uiState.value.selectedFilter != requestedFilter
                            ) {
                                return@launch
                            }
                            val readable = error.toReadableMessage()
                            _uiState.update { it.copy(isLoadingMore = false, loadMoreError = readable) }
                            _events.trySend(readable)
                        },
                    )
                }
                SearchFilterType.LYRICS -> {
                    _uiState.update { it.copy(isLoadingMore = false, hasMore = false) }
                }
                SearchFilterType.LOCAL -> {
                    _uiState.update { it.copy(isLoadingMore = false, hasMore = false) }
                }
            }
        }
    }

    fun syncLocalAudioPermission() {
        val hasPermission = localAudioRepository.hasReadAudioPermission()
        val previouslyHad = _uiState.value.hasLocalAudioPermission
        if (hasPermission != previouslyHad) {
            _uiState.update { it.copy(hasLocalAudioPermission = hasPermission) }
            if (hasPermission && _uiState.value.selectedFilter == SearchFilterType.LOCAL) {
                retry()
            }
        }
    }

    fun onLocalAudioPermissionResult(granted: Boolean) {
        val effective = granted && localAudioRepository.hasReadAudioPermission()
        _uiState.update { it.copy(hasLocalAudioPermission = effective) }
        if (effective) {
            retry()
        } else {
            _events.trySend("Izin audio diperlukan untuk mencari musik lokal HP")
        }
    }

    fun playRecommendedTrack(track: Track) {
        // Seed a 1-track queue so Next generates contextual recommendations anchored to the chosen
        // song rather than stepping sequentially through the mixed pre-search recommendation shelf.
        viewModelScope.launch {
            playerRepository.playQueue(tracks = listOf(track), startIndex = 0)
        }
    }

    fun playLocalTrack(track: Track) {
        val list = _uiState.value.localResults.ifEmpty { listOf(track) }
        val index = list.indexOfFirst { it.id == track.id }.let { if (it >= 0) it else 0 }
        viewModelScope.launch {
            playerRepository.playQueue(tracks = list, startIndex = index)
        }
    }

    fun playLyricResult(match: LyricSearchMatch) {
        playTrack(match.track)
    }

    fun playTrack(track: Track) {
        recordCurrentQueryIfPresent()
        val state = _uiState.value
        // When playing a specific search query hit, seed a 1-track queue so Spotify-style Up Next
        // fills related songs rather than playing duplicate uploads/covers from the search page.
        val queue = when {
            state.query.isNotBlank() -> listOf(track)
            state.selectedFilter == SearchFilterType.LYRICS ->
                state.lyricResults.map { it.track }.ifEmpty { listOf(track) }
            else -> state.results.ifEmpty { listOf(track) }
        }
        val index = queue.indexOfFirst { it.id == track.id }.let { if (it >= 0) it else 0 }
        viewModelScope.launch {
            playerRepository.playQueue(tracks = queue, startIndex = index)
        }
    }

    private suspend fun resolveTopArtistIfMatching(query: String): ArtistSummary? {
        val repo = musicRepository ?: return null
        val normQuery = DomainTextNormalizer.normalizeArtist(query)
        if (normQuery.length < 2) return null
        val candidates = withTimeoutOrNull(TOP_ARTIST_LOOKUP_TIMEOUT_MS) {
            runCatching { repo.searchArtists(query = query, page = 0, pageSize = 3).getOrDefault(emptyList()) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
        }.orEmpty()
        val top = candidates.firstOrNull() ?: return null
        val normArtist = DomainTextNormalizer.normalizeArtist(top.name)
        if (normArtist.isBlank()) return null
        val matchesStrongly = normArtist == normQuery ||
            (normQuery.length >= 3 && normArtist.startsWith(normQuery)) ||
            (normQuery.length >= 4 && DomainTextNormalizer.isWithinEditDistanceOne(normQuery, normArtist))
        return if (matchesStrongly) top else null
    }

    private suspend fun resolveTypoCorrectionIfNeeded(
        query: String,
        tracksResult: Result<PagedResult<Track>>,
        autoLyricMatches: List<LyricSearchMatch>,
    ): String? {
        val trimmed = query.trim()
        if (trimmed.length < 3) return null
        if (autoLyricMatches.any { it.isConfirmedByLyrics }) return null
        val items = tracksResult.getOrNull()?.items.orEmpty()
        if (items.isNotEmpty()) {
            val rankedPreview = TrackVisibilityPolicy.rankExplicitSearchResults(
                query = trimmed,
                tracks = items,
                likedTrackIds = _uiState.value.likedTrackIds,
                userArtistAffinities = userArtistAffinities,
                playedTrackIds = playedTrackIds,
            )
            val topTrack = rankedPreview.firstOrNull()
            if (TrackVisibilityPolicy.hasStrictTokenMatch(trimmed, topTrack)) {
                return null
            }
        }
        val normalizedQuery = TrackVisibilityPolicy.normalizeIndonesianQuery(trimmed)
        val existingCandidate = _uiState.value.searchSuggestions.firstOrNull { suggestion ->
            TrackVisibilityPolicy.normalizeIndonesianQuery(suggestion) != normalizedQuery
        }
        if (existingCandidate != null) return existingCandidate

        val remoteSuggestions = try {
            musicRepository?.getSearchSuggestions(trimmed).orEmpty()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        return remoteSuggestions.firstOrNull { suggestion ->
            val cleaned = suggestion.trim()
            cleaned.isNotBlank() &&
                TrackVisibilityPolicy.normalizeIndonesianQuery(cleaned) != normalizedQuery
        }?.trim()
    }

    private suspend fun buildKnownTracksById(): Map<String, Track> {
        val known = LinkedHashMap<String, Track>()
        rawRecommendedTracks.forEach { known.putIfAbsent(it.id, it) }
        _uiState.value.recommendedTracks.forEach { known.putIfAbsent(it.id, it) }
        val uid = authRepository.currentUser.value?.uid ?: return known
        runCatching {
            libraryRepository.observeLikedTracks(uid).firstOrNull().orEmpty()
                .forEach { known.putIfAbsent(it.id, it) }
        }.onFailure { if (it is CancellationException) throw it }
        runCatching {
            libraryRepository.observeTrackAffinities(uid).firstOrNull().orEmpty()
                .forEach { affinity -> known.putIfAbsent(affinity.track.id, affinity.track) }
        }.onFailure { if (it is CancellationException) throw it }
        runCatching {
            libraryRepository.observeHistory(uid).firstOrNull().orEmpty()
                .forEach { known.putIfAbsent(it.id, it) }
        }.onFailure { if (it is CancellationException) throw it }
        return known
    }

    private fun extractLyricSnippets(matches: List<LyricSearchMatch>): Map<String, String> =
        matches.mapNotNull { match ->
            match.matchedSnippet
                ?.takeIf { it.isNotBlank() }
                ?.let { snippet -> match.track.id to snippet }
        }.toMap()

    private fun mergeAutoLyricMatches(
        query: String,
        standardRanked: List<Track>,
        autoLyricMatches: List<LyricSearchMatch>,
    ): List<Track> {
        val confirmedOfficial = autoLyricMatches.filter { it.isConfirmedByLyrics && it.track.isOfficialMusic }
        val standardTitleMatchesWeak =
            TrackVisibilityPolicy.countFullIntentMatches(query, standardRanked) == 0
        val promotedUnconfirmedOfficial = if (standardTitleMatchesWeak) {
            autoLyricMatches
                .filter { !it.isConfirmedByLyrics && it.track.isOfficialMusic }
                .take(MAX_UNCONFIRMED_AUTO_LYRIC_PROMOTIONS)
        } else {
            emptyList()
        }
        val promotedConfirmedFallback = if (standardTitleMatchesWeak && confirmedOfficial.isEmpty()) {
            autoLyricMatches.filter { it.isConfirmedByLyrics }
        } else {
            emptyList()
        }
        val promotedTracks = (confirmedOfficial + promotedUnconfirmedOfficial + promotedConfirmedFallback)
            .map { it.track }
            .distinctBy { it.id }

        if (promotedTracks.isEmpty()) return standardRanked

        val seenIds = HashSet<String>(promotedTracks.size + standardRanked.size)
        val seenCoreKeys = HashSet<String>(promotedTracks.size + standardRanked.size)
        val merged = ArrayList<Track>(promotedTracks.size + standardRanked.size)

        fun tryAdd(track: Track) {
            if (!seenIds.add(track.id)) return
            val coreKey = CoreSongTitleDeduplicator.compactCoreKey(
                CoreSongTitleDeduplicator.extractCoreSongTitle(track),
            ).ifBlank { track.id }
            if (seenCoreKeys.add(coreKey)) {
                merged.add(track)
            }
        }

        promotedTracks.forEach(::tryAdd)
        standardRanked.forEach(::tryAdd)
        return merged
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

    fun addToPlaylist(playlistId: String, track: Track) {
        val user = authRepository.currentUser.value
        if (user == null) {
            _events.trySend("Silakan masuk terlebih dahulu untuk mengedit playlist.")
            return
        }
        viewModelScope.launch {
            libraryRepository.addTrackToPlaylist(user.uid, playlistId, track).fold(
                onSuccess = { _events.trySend("\"${track.title}\" ditambahkan ke playlist") },
                onFailure = { _events.trySend(it.toReadableMessage()) },
            )
        }
    }

    private companion object {
        const val DEBOUNCE_MILLIS = 400L
        const val SUGGESTIONS_DEBOUNCE_MILLIS = 150L
        const val MAX_SUGGESTIONS = 8
        const val PAGE_SIZE = 20
        const val AUTO_LYRIC_SEARCH_LIMIT = 8
        const val MAX_UNCONFIRMED_AUTO_LYRIC_PROMOTIONS = 3
        const val MAX_RECOMMENDATION_SEEDS = 2
        const val TARGET_RECOMMENDATIONS = 12
        const val MIN_RECOMMENDATIONS = 8
        const val TOP_ARTIST_LOOKUP_TIMEOUT_MS = 900L

        val NO_OP_LOCAL_AUDIO_REPOSITORY = object : LocalAudioRepository {
            override val localTracks: StateFlow<List<Track>> = MutableStateFlow(emptyList())
            override fun hasReadAudioPermission(): Boolean = false
            override suspend fun refreshLocalTracks(): Result<List<Track>> = Result.success(emptyList())
            override suspend fun searchLocalTracks(query: String): List<Track> = emptyList()
        }
    }
}
