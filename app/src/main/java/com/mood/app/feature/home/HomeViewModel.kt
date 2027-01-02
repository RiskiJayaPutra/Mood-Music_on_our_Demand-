package com.mood.app.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.recommendation.CandidateProvenance
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.recommendation.TimeOfDayRecommender
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.RelatedTrackBundle
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.GetTracksByMoodUseCase
import com.mood.app.domain.usecase.StartTrackRadioUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val selectedMood: MoodCategory = MoodCategory.CHILL,
    val userFirstName: String? = null,
    val activeTrackId: String? = null,
    val activeTrackArtworkUrl: String? = null,
    val activeTrackTitle: String = "",
    val isPlaying: Boolean = false,
    val quickResumeTracks: List<Track> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val timeOfDayTitle: String = "",
    val timeOfDaySubtitle: String = "",
    val timeOfDayTracks: List<Track> = emptyList(),
    val frequentlyPlayedTracks: List<TrackAffinity> = emptyList(),
    val recommendedTracks: List<Track> = emptyList(),
    val recommendedSubtitle: String? = null,
    val isLoadingRecommendations: Boolean = false,
    val curatedPlaylists: List<Playlist> = emptyList(),
    val likedTrackIds: Set<String> = emptySet(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val userPlaylists: List<Playlist> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val loadMoreError: String? = null,
    val errorMessage: String? = null,
)

/** Drives the Home screen mood selector, personalized shelves, curated playlists, and mood feed. */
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
    private val recommender: SpotifyStyleTrackRecommender = SpotifyStyleTrackRecommender(),
    private val timeOfDayRecommender: TimeOfDayRecommender = TimeOfDayRecommender(),
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState(isLoading = true))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    private val startTrackRadioUseCase = StartTrackRadioUseCase(
        musicRepository = musicRepository,
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        playerRepository = playerRepository,
        recommender = recommender,
    )

    private var currentPage = 0
    private var loadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var personalRecJob: Job? = null
    private var radioJob: Job? = null
    private val inFlightLikeTrackIds = mutableSetOf<String>()
    private val inFlightDownloadTrackIds = mutableSetOf<String>()

    private var latestPersonalInputs: UserHomeData? = null
    private var rawMoodTracks: List<Track> = emptyList()
    private var lastActivePlaybackTrack: Track? = null
    private var lastPersonalUserId: String? = null
    private var lastPersonalSeedSignature: List<String> = emptyList()
    private var lastPersonalFetchAtMs: Long = 0L

    init {
        observeUserScopedState()
        observeDownloadStates()
        observePlaybackSummary()
        loadMoodContent(mood = _uiState.value.selectedMood, refreshPlaylists = true)
    }

    private data class PlaybackSummary(
        val track: Track?,
        val isPlaying: Boolean,
    )

    private fun observePlaybackSummary() {
        val stateFlow = runCatching { playerRepository.playbackState }.getOrNull() ?: return
        stateFlow
            .map { PlaybackSummary(track = it.currentTrack, isPlaying = it.isPlaying) }
            .distinctUntilChanged { old, new ->
                old.track?.id == new.track?.id && old.isPlaying == new.isPlaying
            }
            .onEach { summary ->
                lastActivePlaybackTrack = summary.track
                _uiState.update { state ->
                    state.copy(
                        activeTrackId = summary.track?.id,
                        activeTrackArtworkUrl = summary.track?.artworkUrl,
                        activeTrackTitle = summary.track?.title.orEmpty(),
                        isPlaying = summary.isPlaying,
                        quickResumeTracks = buildQuickResumeTracks(
                            currentTrack = summary.track,
                            personalData = latestPersonalInputs,
                            timeOfDayTracks = state.timeOfDayTracks,
                            fallbackMoodTracks = state.tracks,
                        ),
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    private fun observeDownloadStates() {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) flowOf(emptyMap()) else downloadRepository.observeDownloadStates(user.uid)
            }
            .onEach { downloads ->
                _uiState.update { it.copy(downloadStates = downloads) }
            }
            .launchIn(viewModelScope)
    }

    private fun observeUserScopedState() {
        authRepository.currentUser
            .flatMapLatest { user ->
                if (user == null) {
                    flowOf(
                        UserHomeData(
                            uid = null,
                            likedIds = emptySet(),
                            likedTracks = emptyList(),
                            historyTracks = emptyList(),
                            affinities = emptyList(),
                            userPlaylists = emptyList(),
                        ),
                    )
                } else {
                    combine(
                        libraryRepository.observeLikedTrackIds(user.uid),
                        libraryRepository.observeLikedTracks(user.uid),
                        libraryRepository.observeHistory(user.uid),
                        libraryRepository.observeTrackAffinities(user.uid),
                        libraryRepository.observePlaylists(user.uid),
                    ) { likedIds, likedTracks, historyTracks, affinities, playlists ->
                        UserHomeData(
                            uid = user.uid,
                            likedIds = likedIds,
                            likedTracks = likedTracks,
                            historyTracks = historyTracks,
                            affinities = affinities,
                            userPlaylists = playlists,
                        )
                    }
                }
            }
            .onEach { data ->
                latestPersonalInputs = data
                val visibleAffinities = data.affinities.filter {
                    TrackVisibilityPolicy.isVisibleOnDiscovery(it.track, data.likedIds)
                }
                val frequent = recommender.rankFrequentlyPlayed(visibleAffinities)
                val userChanged = data.uid != lastPersonalUserId
                if (userChanged) {
                    personalRecJob?.cancel()
                    lastPersonalUserId = data.uid
                    lastPersonalSeedSignature = emptyList()
                    lastPersonalFetchAtMs = 0L
                }

                _uiState.update { state ->
                    val projectedMoodTracks = if (rawMoodTracks.isNotEmpty()) {
                        TrackVisibilityPolicy.filterAndRankForDiscovery(rawMoodTracks, data.likedIds)
                    } else {
                        state.tracks.filter { TrackVisibilityPolicy.isVisibleOnDiscovery(it, data.likedIds) }
                    }
                    val projectedRecommended = if (userChanged || data.uid == null) {
                        emptyList()
                    } else {
                        state.recommendedTracks.filter { TrackVisibilityPolicy.isVisibleOnDiscovery(it, data.likedIds) }
                    }
                    val timeMix = timeOfDayRecommender.buildMix(
                        affinities = visibleAffinities,
                        likedTracks = data.likedTracks,
                        fallbackTracks = projectedMoodTracks,
                    )
                    val firstName = authRepository.currentUser.value?.displayName
                        ?.trim()
                        ?.split(Regex("\\s+"))
                        ?.firstOrNull()
                        ?.takeIf { it.isNotBlank() }
                    state.copy(
                        userFirstName = firstName,
                        tracks = projectedMoodTracks,
                        likedTrackIds = data.likedIds,
                        userPlaylists = data.userPlaylists,
                        timeOfDayTitle = timeMix.bucket.title,
                        timeOfDaySubtitle = timeMix.bucket.subtitle,
                        timeOfDayTracks = timeMix.tracks,
                        frequentlyPlayedTracks = frequent,
                        quickResumeTracks = buildQuickResumeTracks(
                            currentTrack = lastActivePlaybackTrack,
                            personalData = data,
                            timeOfDayTracks = timeMix.tracks,
                            fallbackMoodTracks = projectedMoodTracks,
                        ),
                        recommendedTracks = projectedRecommended,
                        recommendedSubtitle = if (userChanged || data.uid == null) null else state.recommendedSubtitle,
                        isLoadingRecommendations = if (data.uid == null) false else state.isLoadingRecommendations,
                    )
                }

                if (data.uid != null) {
                    maybeLoadPersonalRecommendations(data = data, frequent = frequent, force = false)
                }
            }
            .launchIn(viewModelScope)
    }

    private fun maybeLoadPersonalRecommendations(
        data: UserHomeData,
        frequent: List<TrackAffinity>,
        force: Boolean,
    ) {
        val uid = data.uid ?: return
        val seeds = recommender.selectHomeSeedTracks(
            affinities = data.affinities,
            likedTracks = data.likedTracks,
            historyTracks = data.historyTracks,
        )
        if (seeds.isEmpty()) {
            personalRecJob?.cancel()
            _uiState.update {
                it.copy(
                    recommendedTracks = emptyList(),
                    recommendedSubtitle = null,
                    isLoadingRecommendations = false,
                )
            }
            return
        }

        val seedSignature = seeds.map { it.id }
        val now = System.currentTimeMillis()
        val isCacheFresh = !force &&
            uid == lastPersonalUserId &&
            seedSignature == lastPersonalSeedSignature &&
            (now - lastPersonalFetchAtMs) < PERSONAL_REC_CACHE_TTL_MS &&
            _uiState.value.recommendedTracks.isNotEmpty()
        if (isCacheFresh) return

        personalRecJob?.cancel()

        val subtitle = when {
            seeds.size >= 2 -> "Terinspirasi dari ${seeds[0].artistName} & ${seeds[1].artistName}"
            else -> "Mirip dengan ${seeds.first().title}"
        }

        personalRecJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingRecommendations = true) }
            val perSeedBundles = coroutineScope {
                seeds.map { seed ->
                    val otherSeeds = seeds.filterNot { it.id == seed.id }
                    async {
                        val bundle = runCatching {
                            musicRepository.getRelatedTrackBundle(
                                track = seed,
                                tasteSeedTracks = otherSeeds,
                                limit = PERSONAL_CANDIDATES_PER_SEED,
                            ).getOrNull()
                        }.getOrNull()
                        if (bundle != null && bundle.tracks.isNotEmpty()) {
                            bundle
                        } else {
                            RelatedTrackBundle(
                                tracks = runCatching {
                                    musicRepository.getRelatedTracks(seed, limit = PERSONAL_CANDIDATES_PER_SEED)
                                        .getOrDefault(emptyList())
                                }.getOrDefault(emptyList()),
                            )
                        }
                    }
                }.awaitAll()
            }
            if (authRepository.currentUser.value?.uid != uid) return@launch

            val mergedProvenance = LinkedHashMap<String, CandidateProvenance>()
            val mergedSourceRank = LinkedHashMap<String, Int>()
            perSeedBundles.forEach { bundle ->
                bundle.provenance.forEach { (trackId, prov) ->
                    val existing = mergedProvenance[trackId]
                    if (existing == null || prov.coOccurrenceWeight > existing.coOccurrenceWeight) {
                        mergedProvenance[trackId] = prov
                    }
                }
                bundle.sourceRank.forEach { (trackId, rank) ->
                    val existing = mergedSourceRank[trackId]
                    if (existing == null || rank < existing) {
                        mergedSourceRank[trackId] = rank
                    }
                }
            }

            val interleavedCandidates = interleaveLists(perSeedBundles.map { it.tracks })
            val primaryRecommended = recommender.recommendForHomeDiscovery(
                seeds = seeds,
                candidates = interleavedCandidates,
                affinities = data.affinities,
                likedTracks = data.likedTracks,
                historyTracks = data.historyTracks,
                frequentTracks = frequent.map { it.track },
                limit = PERSONAL_REC_LIMIT,
                candidateProvenance = mergedProvenance,
                candidateSourceRank = mergedSourceRank,
            )

            // Backfill with Official trending tracks when strict discovery filtering leaves < 6 items.
            val recommended = if (primaryRecommended.size < PERSONAL_REC_MIN_RESULTS) {
                val trendingBackfill = runCatching {
                    musicRepository.getTrendingTracks(page = 0, pageSize = PAGE_SIZE)
                        .getOrDefault(emptyList())
                }.getOrDefault(emptyList())
                if (trendingBackfill.isNotEmpty()) {
                    val excludedIds = buildSet {
                        seeds.forEach { add(it.id) }
                        frequent.forEach { add(it.track.id) }
                        primaryRecommended.forEach { add(it.id) }
                    }
                    val visibleBackfill = TrackVisibilityPolicy.filterAndRankForDiscovery(
                        tracks = trendingBackfill.filterNot { it.id in excludedIds },
                        likedTrackIds = data.likedIds,
                    )
                    (primaryRecommended + visibleBackfill)
                        .distinctBy { it.id }
                        .take(PERSONAL_REC_LIMIT)
                } else {
                    primaryRecommended
                }
            } else {
                primaryRecommended
            }

            if (recommended.isNotEmpty()) {
                lastPersonalSeedSignature = seedSignature
                lastPersonalFetchAtMs = System.currentTimeMillis()
            }

            _uiState.update { state ->
                if (recommended.isNotEmpty()) {
                    state.copy(
                        recommendedTracks = recommended,
                        recommendedSubtitle = subtitle,
                        isLoadingRecommendations = false,
                    )
                } else {
                    // Keep prior cached tracks & subtitle untouched instead of mislabeling them.
                    state.copy(isLoadingRecommendations = false)
                }
            }
        }
    }

    private fun interleaveLists(lists: List<List<Track>>): List<Track> {
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        val seen = HashSet<String>()
        val result = ArrayList<Track>()
        for (i in 0 until maxLen) {
            for (list in lists) {
                val item = list.getOrNull(i) ?: continue
                if (seen.add(item.id)) {
                    result += item
                }
            }
        }
        return result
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
        latestPersonalInputs?.let { data ->
            if (data.uid != null) {
                maybeLoadPersonalRecommendations(
                    data = data,
                    frequent = _uiState.value.frequentlyPlayedTracks,
                    force = true,
                )
            }
        }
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
                    loadMoreError = null,
                    errorMessage = null,
                )
            }
            coroutineScope {
                val tracksDeferred = async {
                    getTracksByMoodUseCase.paged(mood = mood, page = 0, pageSize = PAGE_SIZE)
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
                    onSuccess = { paged ->
                        rawMoodTracks = paged.items
                        val personalData = latestPersonalInputs
                        val likedIds = personalData?.likedIds ?: _uiState.value.likedTrackIds
                        val visibleTracks = TrackVisibilityPolicy.filterAndRankForDiscovery(
                            tracks = paged.items,
                            likedTrackIds = likedIds,
                        )
                        val timeMix = timeOfDayRecommender.buildMix(
                            affinities = personalData?.affinities.orEmpty(),
                            likedTracks = personalData?.likedTracks.orEmpty(),
                            fallbackTracks = visibleTracks,
                        )
                        _uiState.update {
                            it.copy(
                                tracks = visibleTracks,
                                curatedPlaylists = updatedPlaylists,
                                timeOfDayTitle = timeMix.bucket.title,
                                timeOfDaySubtitle = timeMix.bucket.subtitle,
                                timeOfDayTracks = timeMix.tracks,
                                quickResumeTracks = buildQuickResumeTracks(
                                    currentTrack = lastActivePlaybackTrack,
                                    personalData = personalData,
                                    timeOfDayTracks = timeMix.tracks,
                                    fallbackMoodTracks = visibleTracks,
                                ),
                                isLoading = false,
                                hasMore = paged.hasNextPage,
                                errorMessage = null,
                            )
                        }
                    },
                    onFailure = { error ->
                        val readable = error.toReadableMessage()
                        val preserveLoadedTracks = _uiState.value.selectedMood == mood && _uiState.value.tracks.isNotEmpty()
                        if (preserveLoadedTracks) {
                            _uiState.update {
                                it.copy(
                                    curatedPlaylists = updatedPlaylists,
                                    isLoading = false,
                                    errorMessage = null,
                                )
                            }
                            _events.trySend(readable)
                        } else {
                            rawMoodTracks = emptyList()
                            _uiState.update {
                                it.copy(
                                    tracks = emptyList(),
                                    curatedPlaylists = updatedPlaylists,
                                    isLoading = false,
                                    hasMore = false,
                                    errorMessage = readable,
                                )
                            }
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
            _uiState.update { it.copy(isLoadingMore = true, loadMoreError = null) }
            getTracksByMoodUseCase.paged(
                mood = requestedMood,
                page = nextPage,
                pageSize = PAGE_SIZE,
            ).fold(
                onSuccess = { paged ->
                    if (_uiState.value.selectedMood != requestedMood) return@launch
                    currentPage = nextPage
                    rawMoodTracks = (rawMoodTracks + paged.items).distinctBy { it.id }
                    val likedIds = latestPersonalInputs?.likedIds ?: _uiState.value.likedTrackIds
                    val merged = TrackVisibilityPolicy.filterAndRankForDiscovery(
                        tracks = rawMoodTracks,
                        likedTrackIds = likedIds,
                    )
                    _uiState.update {
                        it.copy(
                            tracks = merged,
                            isLoadingMore = false,
                            hasMore = paged.hasNextPage,
                            loadMoreError = null,
                        )
                    }
                },
                onFailure = { error ->
                    if (_uiState.value.selectedMood != requestedMood) return@launch
                    val readable = error.toReadableMessage()
                    _uiState.update { it.copy(isLoadingMore = false, loadMoreError = readable) }
                    _events.trySend(readable)
                },
            )
        }
    }

    fun playQuickResumeTrack(track: Track) {
        playFromList(track = track, list = _uiState.value.quickResumeTracks)
    }

    fun playTrack(track: Track) {
        playFromList(track = track, list = _uiState.value.tracks)
    }

    fun playFrequentTrack(track: Track) {
        playFromList(
            track = track,
            list = _uiState.value.frequentlyPlayedTracks.map { it.track },
        )
    }

    fun playTimeOfDayTrack(track: Track) {
        playFromList(
            track = track,
            list = _uiState.value.timeOfDayTracks,
        )
    }

    fun playRecommendedTrack(track: Track) {
        // Seed a 1-track queue for "Mungkin Kamu Suka" so Next recommends songs matching the chosen
        // track's vibe/artist instead of playing the unrelated next card from the mixed shelf.
        viewModelScope.launch {
            playerRepository.playQueue(tracks = listOf(track), startIndex = 0)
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

    private fun playFromList(track: Track, list: List<Track>) {
        val queue = list.ifEmpty { listOf(track) }
        val index = queue.indexOfFirst { it.id == track.id }.let { if (it >= 0) it else 0 }
        viewModelScope.launch {
            playerRepository.playQueue(tracks = queue, startIndex = index)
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

    fun downloadOrRemove(track: Track) {
        val user = authRepository.currentUser.value
        if (user == null) {
            _events.trySend("Silakan masuk terlebih dahulu untuk mengelola unduhan.")
            return
        }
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

    private fun buildQuickResumeTracks(
        currentTrack: Track?,
        personalData: UserHomeData?,
        timeOfDayTracks: List<Track>,
        fallbackMoodTracks: List<Track>,
    ): List<Track> {
        val likedIds = personalData?.likedIds ?: _uiState.value.likedTrackIds
        val pool = LinkedHashMap<String, Track>(8)
        if (currentTrack != null) {
            pool[currentTrack.id] = currentTrack
        }
        personalData?.historyTracks.orEmpty()
            .filter { TrackVisibilityPolicy.isVisibleOnDiscovery(it, likedIds) }
            .forEach { pool.putIfAbsent(it.id, it) }
        personalData?.affinities.orEmpty()
            .sortedByDescending { it.positivePlayCount }
            .map { it.track }
            .filter { TrackVisibilityPolicy.isVisibleOnDiscovery(it, likedIds) }
            .forEach { pool.putIfAbsent(it.id, it) }
        if (pool.size < QUICK_RESUME_LIMIT) {
            timeOfDayTracks.forEach { pool.putIfAbsent(it.id, it) }
        }
        if (pool.size < QUICK_RESUME_LIMIT) {
            fallbackMoodTracks.forEach { pool.putIfAbsent(it.id, it) }
        }
        return pool.values.take(QUICK_RESUME_LIMIT)
    }

    fun startTrackRadio(track: Track) {
        radioJob?.cancel()
        radioJob = viewModelScope.launch {
            _events.trySend("Menyiapkan MOOD Radio dari \"${track.title}\"...")
            startTrackRadioUseCase(track).fold(
                onSuccess = { total ->
                    _events.trySend("MOOD Radio dimulai ($total lagu)")
                },
                onFailure = { error ->
                    _events.trySend(error.toReadableMessage())
                },
            )
        }
    }

    private data class UserHomeData(
        val uid: String?,
        val likedIds: Set<String>,
        val likedTracks: List<Track>,
        val historyTracks: List<Track>,
        val affinities: List<TrackAffinity>,
        val userPlaylists: List<Playlist>,
    )

    private companion object {
        const val PAGE_SIZE = 20
        const val PLAYLIST_PAGE_SIZE = 12
        const val QUICK_RESUME_LIMIT = 4
        const val PERSONAL_CANDIDATES_PER_SEED = 14
        const val PERSONAL_REC_LIMIT = 10
        const val PERSONAL_REC_MIN_RESULTS = 6
        const val PERSONAL_REC_CACHE_TTL_MS = 2L * 60L * 60L * 1000L
    }
}
