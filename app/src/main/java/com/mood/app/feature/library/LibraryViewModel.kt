package com.mood.app.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.data.local.media.MediaStoreTrackMapper
import com.mood.app.domain.model.ActiveDownloadItem
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.FollowedArtist
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistImportProgress
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.recommendation.SmartAutoPlaylist
import com.mood.app.domain.recommendation.SmartAutoPlaylistGenerator
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.ImportExternalPlaylistUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LibraryTab(val label: String) {
    LIKED("Disukai"),
    PLAYLISTS("Playlist"),
    ARTISTS("Artis"),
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
    val selectedTabletPlaylistId: String? = null,
    val selectedTabletPlaylist: Playlist? = null,
    val followedArtists: List<FollowedArtist> = emptyList(),
    val importProgress: PlaylistImportProgress? = null,
    val smartAutoPlaylists: List<SmartAutoPlaylist> = emptyList(),
    val downloadedTracks: List<Track> = emptyList(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val activeDownloads: List<ActiveDownloadItem> = emptyList(),
    val downloadedTrackBytes: Map<String, Long> = emptyMap(),
    val localTracks: List<Track> = emptyList(),
    val discoveredLocalFolders: List<String> = emptyList(),
    val excludedLocalFolders: Set<String> = emptySet(),
    val selectedLocalFolder: String? = null,
    val hasLocalAudioPermission: Boolean = false,
    val isScanningLocalAudio: Boolean = false,
    val isDownloadingAllLiked: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
) {
    val visibleLocalTracks: List<Track>
        get() {
            val activeFolder = selectedLocalFolder ?: return localTracks
            return localTracks.filter {
                it.localFolderName.equals(activeFolder, ignoreCase = true)
            }
        }
}

private data class LibrarySnapshot(
    val email: String?,
    val displayName: String?,
    val likedTracks: List<Track>,
    val likedIds: Set<String>,
    val playlists: List<Playlist>,
    val followedArtists: List<FollowedArtist> = emptyList(),
    val downloadedTracks: List<Track>,
    val downloadStates: Map<String, DownloadState>,
    val activeDownloads: List<ActiveDownloadItem> = emptyList(),
    val downloadedTrackBytes: Map<String, Long> = emptyMap(),
    val affinities: List<TrackAffinity>,
)

/** Manages user-scoped Liked Songs, Playlists, Followed Artists, Smart Auto-Playlists, Offline Downloads, and Local Audio. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel private constructor(
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val playerRepository: PlayerRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
    private val downloadTrackBatchUseCase: DownloadTrackBatchUseCase,
    private val localAudioRepository: LocalAudioRepository,
    private val settingsRepository: SettingsRepository?,
    private val importExternalPlaylistUseCase: ImportExternalPlaylistUseCase?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Unit,
) : ViewModel() {

    @Inject
    constructor(
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        downloadTrackBatchUseCase: DownloadTrackBatchUseCase,
        localAudioRepository: LocalAudioRepository,
        settingsRepository: SettingsRepository,
        importExternalPlaylistUseCase: ImportExternalPlaylistUseCase,
    ) : this(
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        downloadTrackBatchUseCase = downloadTrackBatchUseCase,
        localAudioRepository = localAudioRepository,
        settingsRepository = settingsRepository,
        importExternalPlaylistUseCase = importExternalPlaylistUseCase,
        internalMarker = Unit,
    )

    constructor(
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        downloadTrackBatchUseCase: DownloadTrackBatchUseCase,
        localAudioRepository: LocalAudioRepository,
        settingsRepository: SettingsRepository,
    ) : this(
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        downloadTrackBatchUseCase = downloadTrackBatchUseCase,
        localAudioRepository = localAudioRepository,
        settingsRepository = settingsRepository,
        importExternalPlaylistUseCase = null,
        internalMarker = Unit,
    )

    constructor(
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        downloadTrackBatchUseCase: DownloadTrackBatchUseCase,
        localAudioRepository: LocalAudioRepository,
    ) : this(
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        playerRepository = playerRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        downloadTrackBatchUseCase = downloadTrackBatchUseCase,
        localAudioRepository = localAudioRepository,
        settingsRepository = null,
        importExternalPlaylistUseCase = null,
        internalMarker = Unit,
    )

    constructor(
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        playerRepository: PlayerRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        downloadTrackBatchUseCase: DownloadTrackBatchUseCase =
            DownloadTrackBatchUseCase(authRepository, downloadTrackUseCase),
        importExternalPlaylistUseCase: ImportExternalPlaylistUseCase? = null,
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
        settingsRepository = null,
        importExternalPlaylistUseCase = importExternalPlaylistUseCase,
        internalMarker = Unit,
    )

    private val _uiState = MutableStateFlow(
        LibraryUiState(
            isLoading = true,
            hasLocalAudioPermission = localAudioRepository.hasReadAudioPermission(),
        ),
    )
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val _selectedTabletPlaylistId = MutableStateFlow<String?>(null)

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    init {
        observeLibraryData()
        observeLocalTracks()
        observeSelectedTabletPlaylist()
    }

    fun selectTabletPlaylist(playlistId: String?) {
        _selectedTabletPlaylistId.value = playlistId
        _uiState.update { it.copy(selectedTabletPlaylistId = playlistId) }
    }

    private fun observeSelectedTabletPlaylist() {
        combine(
            authRepository.currentUser,
            _selectedTabletPlaylistId,
        ) { user, playlistId ->
            user?.uid to playlistId
        }
            .flatMapLatest { (uid, playlistId) ->
                if (uid == null || playlistId.isNullOrBlank()) {
                    flowOf(null)
                } else {
                    libraryRepository.observePlaylistDetail(uid, playlistId)
                }
            }
            .onEach { detail ->
                _uiState.update { current ->
                    current.copy(selectedTabletPlaylist = detail)
                }
            }
            .launchIn(viewModelScope)
    }

    private fun observeLocalTracks() {
        val excludedFoldersFlow = settingsRepository?.settings?.map { it.excludedLocalFolders }
            ?: flowOf(emptySet())

        combine(
            localAudioRepository.localTracks,
            excludedFoldersFlow,
        ) { rawTracks, excludedFolders ->
            val discoveredFolders = rawTracks
                .mapNotNull { it.localFolderName?.trim()?.takeIf { name -> name.isNotEmpty() } }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .sortedBy { it.lowercase(Locale.ROOT) }
            val filteredTracks = MediaStoreTrackMapper.filterExcludedFolders(rawTracks, excludedFolders)
            Triple(filteredTracks, discoveredFolders, excludedFolders)
        }
            .onEach { (filteredTracks, discoveredFolders, excludedFolders) ->
                _uiState.update { current ->
                    val currentSelected = current.selectedLocalFolder
                    val validSelected = if (currentSelected != null &&
                        filteredTracks.any { it.localFolderName.equals(currentSelected, ignoreCase = true) }
                    ) {
                        currentSelected
                    } else {
                        null
                    }
                    current.copy(
                        localTracks = filteredTracks,
                        discoveredLocalFolders = discoveredFolders,
                        excludedLocalFolders = excludedFolders,
                        selectedLocalFolder = validSelected,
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
                            affinities = emptyList(),
                        ),
                    )
                } else {
                    val baseLibrary = combine(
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
                            affinities = emptyList(),
                        )
                    }
                    combine(
                        baseLibrary,
                        libraryRepository.observeAllTrackAffinities(user.uid),
                        downloadRepository.observeActiveDownloads(user.uid).onStart { emit(emptyList()) },
                        downloadRepository.observeDownloadedSizes(user.uid).onStart { emit(emptyMap()) },
                        libraryRepository.observeFollowedArtists(user.uid).onStart { emit(emptyList()) },
                    ) { snapshot, affinities, activeDownloads, downloadedTrackBytes, followedArtists ->
                        snapshot.copy(
                            affinities = affinities,
                            activeDownloads = activeDownloads,
                            downloadedTrackBytes = downloadedTrackBytes,
                            followedArtists = followedArtists,
                        )
                    }
                }
            }
            .onEach { snapshot ->
                val smartMixes = SmartAutoPlaylistGenerator.generate(
                    affinities = snapshot.affinities,
                    likedTracks = snapshot.likedTracks,
                )
                _uiState.update {
                    it.copy(
                        userEmail = snapshot.email,
                        userDisplayName = snapshot.displayName,
                        likedTracks = snapshot.likedTracks,
                        likedTrackIds = snapshot.likedIds,
                        playlists = snapshot.playlists,
                        followedArtists = snapshot.followedArtists,
                        smartAutoPlaylists = smartMixes,
                        downloadedTracks = snapshot.downloadedTracks,
                        downloadStates = snapshot.downloadStates,
                        activeDownloads = snapshot.activeDownloads,
                        downloadedTrackBytes = snapshot.downloadedTrackBytes,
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

    fun selectLocalFolder(folderName: String?) {
        _uiState.update { it.copy(selectedLocalFolder = folderName) }
    }

    fun toggleExcludeLocalFolder(folderName: String, emitEvent: Boolean = true) {
        val trimmed = folderName.trim()
        if (trimmed.isEmpty()) return
        val repo = settingsRepository ?: return
        val current = _uiState.value.excludedLocalFolders
        val existingMatch = current.firstOrNull { it.equals(trimmed, ignoreCase = true) }
        val updated = if (existingMatch != null) {
            current - existingMatch
        } else {
            current + trimmed
        }
        viewModelScope.launch {
            repo.setExcludedLocalFolders(updated)
            if (emitEvent) {
                _events.trySend(
                    if (existingMatch != null) {
                        "Folder \"$trimmed\" ditampilkan kembali"
                    } else {
                        "Folder \"$trimmed\" dikecualikan"
                    },
                )
            }
        }
    }

    fun clearExcludedLocalFolders() {
        val repo = settingsRepository ?: return
        viewModelScope.launch {
            repo.setExcludedLocalFolders(emptySet())
            _events.trySend("Semua folder audio lokal ditampilkan kembali")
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
            _events.trySend("Izin audio ditolak. Aktifkan di Pengaturan jika ingin memutar musik lokal.")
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
                        val visibleCount = MediaStoreTrackMapper.filterExcludedFolders(
                            tracks = tracks,
                            excludedFolders = _uiState.value.excludedLocalFolders,
                        ).size
                        _events.trySend("Ditemukan $visibleCount file audio lokal")
                    }
                },
                onFailure = { err ->
                    _events.trySend(err.toReadableMessage())
                },
            )
        }
    }

    private var createPlaylistJob: Job? = null
    private var importPlaylistJob: Job? = null
    private val inFlightPlaylistDeletes = mutableSetOf<String>()
    private val inFlightArtistUnfollows = mutableSetOf<String>()
    private val inFlightLikeTrackIds = mutableSetOf<String>()
    private val inFlightDownloadTrackIds = mutableSetOf<String>()

    fun unfollowArtist(artist: FollowedArtist, emitEvent: Boolean = true) {
        val user = authRepository.currentUser.value ?: return
        if (!inFlightArtistUnfollows.add(artist.artistKey)) return
        viewModelScope.launch {
            try {
                libraryRepository.unfollowArtist(user.uid, artist.artistKey).fold(
                    onSuccess = {
                        if (emitEvent) {
                            _events.trySend("Berhenti mengikuti ${artist.artistName}")
                        }
                    },
                    onFailure = { _events.trySend(it.toReadableMessage()) },
                )
            } finally {
                inFlightArtistUnfollows.remove(artist.artistKey)
            }
        }
    }

    fun followArtist(artist: FollowedArtist) {
        val user = authRepository.currentUser.value ?: return
        viewModelScope.launch {
            libraryRepository.toggleFollowArtist(
                userId = user.uid,
                artistName = artist.artistName,
                channelId = artist.channelId,
                avatarUrl = artist.avatarUrl,
            )
        }
    }

    fun startPlaylistImport(rawUrl: String, customName: String? = null) {
        val user = authRepository.currentUser.value ?: run {
            _uiState.update {
                it.copy(
                    importProgress = PlaylistImportProgress.Failed(
                        "Masuk akun terlebih dahulu untuk mengimpor playlist.",
                    ),
                )
            }
            return
        }
        val useCase = importExternalPlaylistUseCase ?: run {
            _uiState.update {
                it.copy(
                    importProgress = PlaylistImportProgress.Failed(
                        "Fitur impor playlist belum tersedia.",
                    ),
                )
            }
            return
        }
        val trimmedUrl = rawUrl.trim()
        if (trimmedUrl.isEmpty()) {
            _uiState.update {
                it.copy(
                    importProgress = PlaylistImportProgress.Failed(
                        "Tempel tautan playlist Spotify atau YouTube Music terlebih dahulu.",
                    ),
                )
            }
            return
        }
        importPlaylistJob?.cancel()
        importPlaylistJob = viewModelScope.launch {
            try {
                useCase.import(
                    userId = user.uid,
                    rawUrl = trimmedUrl,
                    customPlaylistName = customName?.trim()?.takeIf { it.isNotBlank() },
                ).collect { progress ->
                    _uiState.update { it.copy(importProgress = progress) }
                    if (progress is PlaylistImportProgress.Completed) {
                        _events.trySend(
                            "Playlist \"${progress.playlistTitle}\" diimpor (${progress.matchedCount} lagu)",
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Throwable) {
                _uiState.update {
                    it.copy(importProgress = PlaylistImportProgress.Failed(error.toReadableMessage()))
                }
            }
        }
    }

    fun dismissImportProgress() {
        importPlaylistJob?.cancel()
        importPlaylistJob = null
        _uiState.update { it.copy(importProgress = null) }
    }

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

    fun cancelOrRemoveDownload(trackId: String) {
        val user = authRepository.currentUser.value ?: return
        if (!inFlightDownloadTrackIds.add(trackId)) return
        viewModelScope.launch {
            try {
                downloadRepository.removeDownload(user.uid, trackId).fold(
                    onSuccess = { _events.trySend("Unduhan dibatalkan") },
                    onFailure = { _events.trySend(it.toReadableMessage()) },
                )
            } finally {
                inFlightDownloadTrackIds.remove(trackId)
            }
        }
    }

    fun retryDownload(track: Track) {
        if (!inFlightDownloadTrackIds.add(track.id)) return
        viewModelScope.launch {
            try {
                downloadTrackUseCase(track).fold(
                    onSuccess = { _events.trySend("Mengulang unduhan ${track.title}") },
                    onFailure = { _events.trySend(it.toReadableMessage()) },
                )
            } finally {
                inFlightDownloadTrackIds.remove(track.id)
            }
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
                onSuccess = { _events.trySend("\"${track.title}\" ditambahkan ke playlist") },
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
