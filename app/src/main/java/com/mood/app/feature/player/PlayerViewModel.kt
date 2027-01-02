package com.mood.app.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseAuth
import com.mood.app.data.remote.cloud.MoodJamClient
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.lyrics.LyricRomanizer
import com.mood.app.domain.lyrics.toSelectableLines
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.JamRoomState
import com.mood.app.domain.model.LyricDisplayMode
import com.mood.app.domain.model.LyricLine
import com.mood.app.domain.model.LyricTranslationResult
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UpNextTuning
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.recommendation.SmartShuffleEngine
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.StartTrackRadioUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.feature.search.SearchNavigationCoordinator
import com.mood.app.media.audio.BluetoothAudioDeviceObserver
import com.mood.app.media.audio.ConnectedAudioOutput
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlin.math.abs

data class PlayerUiState(
    val playbackState: PlaybackState = PlaybackState(),
    val isLiked: Boolean = false,
    val downloadState: DownloadState = DownloadState.NotDownloaded,
    val hasActiveDownload: Boolean = false,
    val userPlaylists: List<Playlist> = emptyList(),
    val isDraggingScrubber: Boolean = false,
    val dragPositionMs: Long = 0L,
    val pendingSeekTargetMs: Long? = null,
    val lyricsState: LyricsState = LyricsState.Unavailable,
    val activeLyricIndex: Int = -1,
    val lyricDisplayMode: LyricDisplayMode = LyricDisplayMode.ORIGINAL,
    val lyricTranslation: LyricTranslationResult? = null,
    val isTranslatingLyrics: Boolean = false,
    val lyricTranslationError: String? = null,
    val audioSettings: UserSettings = UserSettings(),
    val isMiniPlayerDismissed: Boolean = false,
    val artistAvatarUrl: String? = null,
    val activeBluetoothDevice: ConnectedAudioOutput? = null,
    val jamRoomState: JamRoomState? = null,
    val isJamBusy: Boolean = false,
    val isJamCloudAvailable: Boolean = false,
    val jamErrorMessage: String? = null,
) {
    val currentTrack: Track? get() = playbackState.currentTrack
    val isMiniPlayerVisible: Boolean get() = currentTrack != null && !isMiniPlayerDismissed
    val queue: List<Track> get() = playbackState.queue
    val currentIndex: Int get() = playbackState.currentIndex
    val isPlaying: Boolean get() = playbackState.isPlaying
    val isBuffering: Boolean get() = playbackState.isBuffering
    val isPreparingNextTrack: Boolean get() = playbackState.isPreparingNextTrack
    val durationMs: Long
        get() = playbackState.durationMs.takeIf { it > 0L }
            ?: ((playbackState.currentTrack?.durationSec ?: 0) * 1000L)
    val displayPositionMs: Long
        get() = when {
            isDraggingScrubber -> dragPositionMs
            pendingSeekTargetMs != null -> pendingSeekTargetMs
            else -> playbackState.positionMs
        }
    val shuffleEnabled: Boolean get() = playbackState.shuffleEnabled
    val shuffleMode: ShuffleMode get() = playbackState.shuffleMode
    val recommendationSummary: String? get() = playbackState.recommendationSummary
    val smartInjectedTrackIds: Set<String> get() = playbackState.smartInjectedTrackIds
    val userQueuedTrackIds: Set<String> get() = playbackState.userQueuedTrackIds
    val autoAppendedTrackIds: Set<String> get() = playbackState.autoAppendedTrackIds
    val upNextTuning: UpNextTuning get() = playbackState.upNextTuning
    val repeatMode: RepeatMode get() = playbackState.repeatMode
    val sleepTimer: SleepTimerState get() = playbackState.sleepTimer
}

private data class ScrubberState(
    val isDragging: Boolean = false,
    val dragPositionMs: Long = 0L,
    val pendingSeekTargetMs: Long? = null,
)

private data class UserLibrarySnapshot(
    val likedTrackIds: Set<String> = emptySet(),
    val downloadStates: Map<String, DownloadState> = emptyMap(),
    val playlists: List<Playlist> = emptyList(),
    val hasActiveDownload: Boolean = false,
)

private data class LyricOverlayState(
    val displayMode: LyricDisplayMode = LyricDisplayMode.ORIGINAL,
    val translation: LyricTranslationResult? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

private data class JamUiSnapshot(
    val roomState: JamRoomState? = null,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
)

private data class PlayerExtrasSnapshot(
    val settings: UserSettings = UserSettings(),
    val isMiniDismissed: Boolean = false,
    val lyricOverlay: LyricOverlayState = LyricOverlayState(),
    val artistAvatarUrl: String? = null,
    val activeBluetoothDevice: ConnectedAudioOutput? = null,
    val jam: JamUiSnapshot = JamUiSnapshot(),
)

/**
 * Coordinates playback controls, scrubber drag gating, like/download/playlist actions,
 * and one-shot snackbar error messages for MiniPlayer and NowPlaying.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val playerRepository: PlayerRepository,
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    private val toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
    private val downloadTrackUseCase: DownloadTrackUseCase,
    private val lyricsRepository: LyricsRepository,
    private val searchNavigationCoordinator: SearchNavigationCoordinator = SearchNavigationCoordinator(),
    private val settingsRepository: SettingsRepository?,
    private val startTrackRadioUseCase: StartTrackRadioUseCase?,
    private val musicRepository: MusicRepository?,
    private val bluetoothAudioDeviceObserver: BluetoothAudioDeviceObserver? = null,
    private val moodJamClient: MoodJamClient? = null,
) : ViewModel() {

    constructor(
        playerRepository: PlayerRepository,
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        lyricsRepository: LyricsRepository,
        searchNavigationCoordinator: SearchNavigationCoordinator = SearchNavigationCoordinator(),
        settingsRepository: SettingsRepository?,
        startTrackRadioUseCase: StartTrackRadioUseCase?,
    ) : this(
        playerRepository = playerRepository,
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        lyricsRepository = lyricsRepository,
        searchNavigationCoordinator = searchNavigationCoordinator,
        settingsRepository = settingsRepository,
        startTrackRadioUseCase = startTrackRadioUseCase,
        musicRepository = null,
        bluetoothAudioDeviceObserver = null,
        moodJamClient = null,
    )

    constructor(
        playerRepository: PlayerRepository,
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        downloadRepository: DownloadRepository,
        toggleLikeTrackUseCase: ToggleLikeTrackUseCase,
        downloadTrackUseCase: DownloadTrackUseCase,
        lyricsRepository: LyricsRepository,
        searchNavigationCoordinator: SearchNavigationCoordinator = SearchNavigationCoordinator(),
    ) : this(
        playerRepository = playerRepository,
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        downloadRepository = downloadRepository,
        toggleLikeTrackUseCase = toggleLikeTrackUseCase,
        downloadTrackUseCase = downloadTrackUseCase,
        lyricsRepository = lyricsRepository,
        searchNavigationCoordinator = searchNavigationCoordinator,
        settingsRepository = null,
        startTrackRadioUseCase = null,
        musicRepository = null,
        bluetoothAudioDeviceObserver = null,
        moodJamClient = null,
    )

    private val scrubberState = MutableStateFlow(ScrubberState())
    private val miniPlayerDismissed = MutableStateFlow(false)
    private val lyricsRetryTrigger = MutableStateFlow(0)
    private val lyricOverlayState = MutableStateFlow(LyricOverlayState())
    private val jamUiState = MutableStateFlow(JamUiSnapshot())
    private var pendingSeekClearJob: Job? = null
    private var lyricTranslationJob: Job? = null
    private var jamActionJob: Job? = null
    private var jamObserveJob: Job? = null

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()
    private var radioJob: Job? = null
    private val inFlightLikeTrackIds = mutableSetOf<String>()
    private val inFlightDownloadTrackIds = mutableSetOf<String>()

    private val userSnapshotFlow: Flow<UserLibrarySnapshot> = authRepository.currentUser
        .flatMapLatest { user ->
            if (user == null) {
                flowOf(UserLibrarySnapshot())
            } else {
                combine(
                    libraryRepository.observeLikedTrackIds(user.uid),
                    downloadRepository.observeDownloadStates(user.uid),
                    libraryRepository.observePlaylists(user.uid),
                ) { likedIds, downloadStates, playlists ->
                    UserLibrarySnapshot(
                        likedTrackIds = likedIds,
                        downloadStates = downloadStates,
                        playlists = playlists,
                        hasActiveDownload = downloadStates.values.any { state ->
                            state is DownloadState.Queued || state is DownloadState.Downloading
                        },
                    )
                }
            }
        }
        .distinctUntilChanged()

    private val lyricsFlow: Flow<LyricsState> = combine(
        playerRepository.playbackState
            .map { it.currentTrack }
            .distinctUntilChanged { old, new -> old?.id == new?.id },
        lyricsRetryTrigger,
    ) { track, _ -> track }
        .flatMapLatest { track ->
            if (track == null) {
                flowOf(LyricsState.Unavailable)
            } else {
                lyricsRepository.observeLyrics(track)
            }
        }

    private val artistAvatarFlow: Flow<String?> = playerRepository.playbackState
        .map { state ->
            val track = state.currentTrack ?: return@map null
            val (_, cleaned) = LrcParser.cleanTrackQuery("", track.artistName)
            val artistName = cleaned.ifBlank { track.artistName.trim() }
            if (artistName.isBlank() || artistName.equals("Unknown Artist", ignoreCase = true)) {
                null
            } else {
                artistName to track.channelId
            }
        }
        .distinctUntilChanged()
        .flatMapLatest { artistKey ->
            val repo = musicRepository
            if (artistKey == null || repo == null) {
                flowOf(null)
            } else {
                flow {
                    emit(null)
                    val resolved = runCatching {
                        repo.getArtistAvatarUrl(
                            artistName = artistKey.first,
                            channelId = artistKey.second,
                        ).getOrNull()
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    emit(resolved)
                }
            }
        }

    private val deviceAndJamFlow: Flow<Pair<ConnectedAudioOutput?, JamUiSnapshot>> = combine(
        bluetoothAudioDeviceObserver?.activeBluetoothOutput ?: flowOf(null),
        jamUiState,
    ) { activeDevice, jam ->
        activeDevice to jam
    }

    private val settingsAndOverlayFlow: Flow<PlayerExtrasSnapshot> = combine(
        settingsRepository?.settings ?: flowOf(UserSettings()),
        miniPlayerDismissed,
        lyricOverlayState,
        artistAvatarFlow,
        deviceAndJamFlow,
    ) { settings, dismissed, overlay, avatarUrl, (activeBluetoothDevice, jam) ->
        PlayerExtrasSnapshot(
            settings = settings,
            isMiniDismissed = dismissed,
            lyricOverlay = overlay,
            artistAvatarUrl = avatarUrl,
            activeBluetoothDevice = activeBluetoothDevice,
            jam = jam,
        )
    }

    /**
     * Live playback position stream isolated from [uiState] so 500ms progress ticks
     * only recompose leaf scrubbers and the 2.5dp mini-player progress bar.
     */
    val displayPositionMs: StateFlow<Long> = combine(
        playerRepository.playbackState
            .map { it.positionMs }
            .distinctUntilChanged(),
        scrubberState,
    ) { positionMs, scrubber ->
        when {
            scrubber.isDragging -> scrubber.dragPositionMs
            scrubber.pendingSeekTargetMs != null -> scrubber.pendingSeekTargetMs
            else -> positionMs
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = 0L,
    )

    private val playbackMetadataFlow: Flow<PlaybackState> = playerRepository.playbackState
        .map { it.copy(positionMs = 0L) }
        .distinctUntilChanged()

    private val lyricsWithActiveIndexFlow: Flow<Pair<LyricsState, Int>> = combine(
        lyricsFlow,
        displayPositionMs,
        settingsRepository?.settings
            ?.map { it.lyricTimingOffsetMs }
            ?.distinctUntilChanged()
            ?: flowOf(0),
    ) { lyricsState, effectivePositionMs, offsetMs ->
        val activeLyricIndex = (lyricsState as? LyricsState.Available)?.let { available ->
            computeActiveLyricIndex(
                lines = available.lyrics.syncedLines,
                positionMs = effectivePositionMs,
                offsetMs = offsetMs,
            )
        } ?: -1
        lyricsState to activeLyricIndex
    }.distinctUntilChanged()

    val uiState: StateFlow<PlayerUiState> = combine(
        playbackMetadataFlow,
        userSnapshotFlow,
        scrubberState,
        lyricsWithActiveIndexFlow,
        settingsAndOverlayFlow,
    ) { playback, userSnapshot, scrubber, (lyricsState, activeLyricIndex), extras ->
        val audioSettings = extras.settings
        val isMiniDismissed = extras.isMiniDismissed
        val lyricOverlay = extras.lyricOverlay
        val trackId = playback.currentTrack?.id
        val matchingTranslation = lyricOverlay.translation?.takeIf { it.trackId == trackId }
        PlayerUiState(
            playbackState = playback,
            isLiked = trackId != null && trackId in userSnapshot.likedTrackIds,
            downloadState = trackId?.let { userSnapshot.downloadStates[it] } ?: DownloadState.NotDownloaded,
            hasActiveDownload = userSnapshot.hasActiveDownload,
            userPlaylists = userSnapshot.playlists,
            isDraggingScrubber = scrubber.isDragging,
            dragPositionMs = scrubber.dragPositionMs,
            pendingSeekTargetMs = scrubber.pendingSeekTargetMs,
            lyricsState = lyricsState,
            activeLyricIndex = activeLyricIndex,
            lyricDisplayMode = lyricOverlay.displayMode,
            lyricTranslation = matchingTranslation,
            isTranslatingLyrics = lyricOverlay.isLoading,
            lyricTranslationError = lyricOverlay.error,
            audioSettings = audioSettings,
            isMiniPlayerDismissed = isMiniDismissed,
            artistAvatarUrl = extras.artistAvatarUrl,
            activeBluetoothDevice = extras.activeBluetoothDevice,
            jamRoomState = extras.jam.roomState,
            isJamBusy = extras.jam.isBusy,
            isJamCloudAvailable = moodJamClient?.isEnabled == true,
            jamErrorMessage = extras.jam.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = PlayerUiState(
            isJamCloudAvailable = moodJamClient?.isEnabled == true,
        ),
    )

    init {
        playerRepository.playbackState
            .map { it.currentTrack?.id }
            .distinctUntilChanged()
            .onEach {
                pendingSeekClearJob?.cancel()
                lyricTranslationJob?.cancel()
                scrubberState.value = ScrubberState()
                miniPlayerDismissed.value = false
                lyricOverlayState.value = LyricOverlayState()
            }
            .launchIn(viewModelScope)

        playerRepository.playbackState
            .map { it.isPlaying }
            .distinctUntilChanged()
            .onEach { playing ->
                if (playing) {
                    miniPlayerDismissed.value = false
                }
            }
            .launchIn(viewModelScope)

        playerRepository.playbackState
            .onEach { playback ->
                val current = scrubberState.value
                val pendingTarget = current.pendingSeekTargetMs
                if (!current.isDragging &&
                    pendingTarget != null &&
                    abs(playback.positionMs - pendingTarget) <= SEEK_CATCHUP_TOLERANCE_MS
                ) {
                    pendingSeekClearJob?.cancel()
                    scrubberState.update {
                        if (it.pendingSeekTargetMs == pendingTarget) {
                            it.copy(pendingSeekTargetMs = null)
                        } else {
                            it
                        }
                    }
                }
            }
            .launchIn(viewModelScope)

        playerRepository.playbackState
            .map { it.errorMessage }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { error -> _events.trySend(error) }
            .launchIn(viewModelScope)

        playerRepository.playbackState
            .map { it.isPreparingNextTrack }
            .distinctUntilChanged()
            .onEach { preparing ->
                if (preparing) {
                    _events.trySend("Menyiapkan lagu berikutnya...")
                }
            }
            .launchIn(viewModelScope)

        // Auto-apply the user's persisted lyric display preference when lyrics load for a new song.
        combine(
            lyricsFlow,
            settingsRepository?.settings?.map { it.defaultLyricDisplayMode }?.distinctUntilChanged()
                ?: flowOf(LyricDisplayMode.ORIGINAL),
        ) { lyricsState, preferredMode ->
            lyricsState to preferredMode
        }
            .distinctUntilChanged()
            .onEach { (lyricsState, preferredMode) ->
                val available = lyricsState as? LyricsState.Available ?: return@onEach
                if (preferredMode == LyricDisplayMode.ORIGINAL) return@onEach
                if (lyricOverlayState.value.translation?.trackId == available.lyrics.trackId) return@onEach
                val lines = available.lyrics.toSelectableLines().map { it.text }
                if (lines.isEmpty()) return@onEach
                val hasNonLatin = LyricRomanizer.containsNonLatinScript(lines)
                val effectiveMode = when {
                    preferredMode == LyricDisplayMode.ROMANIZED && !hasNonLatin -> LyricDisplayMode.ORIGINAL
                    preferredMode == LyricDisplayMode.BOTH && !hasNonLatin -> LyricDisplayMode.TRANSLATED_ID
                    else -> preferredMode
                }
                if (effectiveMode != LyricDisplayMode.ORIGINAL) {
                    applyLyricDisplayMode(
                        mode = effectiveMode,
                        trackId = available.lyrics.trackId,
                        lines = lines,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    fun togglePlayPause() {
        miniPlayerDismissed.value = false
        playerRepository.togglePlayPause()
    }

    fun dismissMiniPlayer() {
        if (uiState.value.isPlaying) {
            playerRepository.togglePlayPause()
        }
        miniPlayerDismissed.value = true
    }

    fun restoreMiniPlayer() {
        miniPlayerDismissed.value = false
    }

    fun seekByDelta(deltaMs: Long) {
        val state = uiState.value
        val duration = state.durationMs.coerceAtLeast(0L)
        if (duration <= 0L) return
        val currentScrubber = scrubberState.value
        val currentPos = when {
            currentScrubber.isDragging -> currentScrubber.dragPositionMs
            currentScrubber.pendingSeekTargetMs != null -> currentScrubber.pendingSeekTargetMs
            else -> playerRepository.playbackState.value.positionMs
        }
        val target = (currentPos + deltaMs).coerceIn(0L, duration)
        onScrubCommit(target)
    }

    fun skipNext() {
        playerRepository.skipNext()
    }

    fun skipPrevious() {
        playerRepository.skipPrevious()
    }

    fun toggleShuffle() {
        val nextMode = SmartShuffleEngine.nextShuffleMode(uiState.value.shuffleMode)
        playerRepository.toggleShuffle()
        val feedback = when (nextMode) {
            ShuffleMode.BALANCED -> "Acak Seimbang aktif"
            ShuffleMode.SMART -> "Smart Shuffle aktif, menyisipkan lagu se-vibe"
            ShuffleMode.OFF -> "Mode acak dimatikan"
        }
        _events.trySend(feedback)
    }

    fun refreshUpNext() {
        playerRepository.refreshUpNext()
        _events.trySend("Menyegarkan rekomendasi lagu berikutnya...")
    }

    fun cycleRepeatMode() {
        playerRepository.cycleRepeatMode()
    }

    fun onScrubChange(positionMs: Long) {
        pendingSeekClearJob?.cancel()
        val maxDuration = uiState.value.durationMs.coerceAtLeast(0L)
        scrubberState.value = ScrubberState(
            isDragging = true,
            dragPositionMs = positionMs.coerceIn(0L, maxDuration),
            pendingSeekTargetMs = null,
        )
    }

    fun onScrubCommit(positionMs: Long? = null) {
        val currentScrubber = scrubberState.value
        val rawTarget = positionMs ?: if (currentScrubber.isDragging) currentScrubber.dragPositionMs else return
        val maxDuration = uiState.value.durationMs.coerceAtLeast(0L)
        val clampedTarget = rawTarget.coerceIn(0L, maxDuration)
        scrubberState.value = ScrubberState(
            isDragging = false,
            dragPositionMs = 0L,
            pendingSeekTargetMs = clampedTarget,
        )
        pendingSeekClearJob?.cancel()
        pendingSeekClearJob = viewModelScope.launch {
            delay(PENDING_SEEK_TIMEOUT_MS)
            scrubberState.update {
                if (it.pendingSeekTargetMs == clampedTarget) {
                    it.copy(pendingSeekTargetMs = null)
                } else {
                    it
                }
            }
        }
        playerRepository.seekTo(clampedTarget)
    }

    fun onJumpToQueueIndex(index: Int) {
        val queue = uiState.value.queue
        if (index !in queue.indices) return
        viewModelScope.launch {
            playerRepository.playQueue(queue, index)
        }
    }

    fun onMoveQueueItem(fromIndex: Int, toIndex: Int) {
        playerRepository.moveQueueItem(fromIndex, toIndex)
    }

    fun onRemoveQueueItem(index: Int) {
        playerRepository.removeQueueItem(index)
    }

    fun onRestoreRemovedQueueItem(track: Track, targetIndex: Int) {
        playerRepository.addToQueue(track)
        val updatedQueue = playerRepository.playbackState.value.queue
        val addedIndex = updatedQueue.indexOfLast { it.id == track.id }
        val clampedTarget = targetIndex.coerceIn(0, updatedQueue.lastIndex.coerceAtLeast(0))
        if (addedIndex >= 0 && addedIndex != clampedTarget) {
            playerRepository.moveQueueItem(addedIndex, clampedTarget)
        }
    }

    fun onClearQueue() {
        playerRepository.clearQueue()
        _events.trySend("Antrean pemutaran dibersihkan")
    }

    fun onSelectUpNextTuning(tuning: UpNextTuning) {
        playerRepository.setUpNextTuning(tuning)
    }

    fun onToggleBluetoothAutoSwitch(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository?.setBluetoothEqAutoSwitchEnabled(enabled)
        }
    }

    fun onSelectBluetoothDevicePreset(deviceKey: String, preset: EqualizerPreset?) {
        viewModelScope.launch {
            settingsRepository?.setBluetoothDeviceEqPreset(deviceKey, preset)
            val label = preset?.displayTitle ?: "Default"
            _events.trySend("Auto-EQ perangkat diatur ke $label")
        }
    }

    fun createJamRoom() {
        val client = moodJamClient
        if (client == null || !client.isEnabled) {
            _events.trySend(JAM_CLOUD_UNCONFIGURED_MESSAGE)
            return
        }
        if (jamUiState.value.isBusy) return
        jamActionJob?.cancel()
        jamActionJob = viewModelScope.launch {
            jamUiState.update { it.copy(isBusy = true, errorMessage = null) }
            val displayName = resolveJamDisplayName()
            val authToken = resolveJamAuthToken()
            client.createRoom(
                displayName = displayName,
                authToken = authToken,
                initialTrack = uiState.value.currentTrack,
            ).fold(
                onSuccess = { room ->
                    jamUiState.value = JamUiSnapshot(roomState = room, isBusy = false, errorMessage = null)
                    _events.trySend("MOOD Jam dibuat: ${room.roomCode}")
                    startObservingJamRoom(
                        client = client,
                        roomCode = room.roomCode,
                        authToken = authToken,
                        displayName = displayName,
                    )
                },
                onFailure = { error ->
                    val readable = error.toReadableMessage()
                    jamUiState.update { it.copy(isBusy = false, errorMessage = readable) }
                    _events.trySend(readable)
                },
            )
        }
    }

    fun joinJamRoom(code: String) {
        val client = moodJamClient
        if (client == null || !client.isEnabled) {
            jamUiState.update { it.copy(errorMessage = JAM_CLOUD_UNCONFIGURED_MESSAGE) }
            _events.trySend(JAM_CLOUD_UNCONFIGURED_MESSAGE)
            return
        }
        val normalizedCode = code.trim().uppercase()
        if (normalizedCode.length < 4) {
            val msg = "Masukkan kode Jam yang valid"
            jamUiState.update { it.copy(errorMessage = msg) }
            _events.trySend(msg)
            return
        }
        if (jamUiState.value.isBusy) return
        jamActionJob?.cancel()
        jamActionJob = viewModelScope.launch {
            jamUiState.update { it.copy(isBusy = true, errorMessage = null) }
            val displayName = resolveJamDisplayName()
            val authToken = resolveJamAuthToken()
            client.joinRoom(
                roomCode = normalizedCode,
                displayName = displayName,
                authToken = authToken,
            ).fold(
                onSuccess = { room ->
                    jamUiState.value = JamUiSnapshot(roomState = room, isBusy = false, errorMessage = null)
                    _events.trySend("Bergabung ke MOOD Jam ${room.roomCode}")
                    startObservingJamRoom(
                        client = client,
                        roomCode = room.roomCode,
                        authToken = authToken,
                        displayName = displayName,
                    )
                },
                onFailure = { error ->
                    val readable = error.toReadableMessage()
                    jamUiState.update { it.copy(isBusy = false, errorMessage = readable) }
                    _events.trySend(readable)
                },
            )
        }
    }

    fun clearJamError() {
        jamUiState.update { it.copy(errorMessage = null) }
    }

    fun leaveJamRoom() {
        jamActionJob?.cancel()
        jamActionJob = null
        jamObserveJob?.cancel()
        jamObserveJob = null
        val hadRoom = jamUiState.value.roomState != null
        jamUiState.value = JamUiSnapshot()
        if (hadRoom) {
            _events.trySend("Keluar dari sesi MOOD Jam")
        }
    }

    private fun startObservingJamRoom(
        client: MoodJamClient,
        roomCode: String,
        authToken: String,
        displayName: String,
    ) {
        jamObserveJob?.cancel()
        jamObserveJob = viewModelScope.launch {
            client.observeRoom(
                roomCode = roomCode,
                authToken = authToken,
                displayName = displayName,
            )
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    jamUiState.update {
                        it.copy(
                            errorMessage = "Koneksi sinkronisasi Jam terputus. Coba gabung ulang jika pemutaran tidak sinkron.",
                        )
                    }
                }
                .collect { snapshot ->
                    jamUiState.update { it.copy(roomState = snapshot, errorMessage = null) }
                }
        }
    }

    private fun resolveJamDisplayName(): String =
        authRepository.currentUser.value?.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "MOOD Listener"

    private suspend fun resolveJamAuthToken(): String = try {
        FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token.orEmpty()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        ""
    }

    fun onToggleLike() {
        val track = uiState.value.currentTrack ?: return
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

    fun onDownloadClick() {
        val track = uiState.value.currentTrack ?: return
        val user = authRepository.currentUser.value
        if (user == null) {
            _events.trySend("Silakan masuk terlebih dahulu untuk mengelola unduhan.")
            return
        }
        if (!inFlightDownloadTrackIds.add(track.id)) return
        val state = uiState.value.downloadState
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

    fun onAddToPlaylist(playlistId: String) {
        val track = uiState.value.currentTrack ?: return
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

    fun retryLyrics() {
        lyricsRetryTrigger.update { it + 1 }
    }

    fun adjustLyricTimingOffset(deltaMs: Int) {
        val current = uiState.value.audioSettings.lyricTimingOffsetMs
        val sanitized = UserSettings.sanitizeLyricOffsetMs(current + deltaMs)
        viewModelScope.launch {
            settingsRepository?.setLyricTimingOffsetMs(sanitized)
        }
    }

    fun resetLyricTimingOffset() {
        viewModelScope.launch {
            settingsRepository?.setLyricTimingOffsetMs(0)
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        playerRepository.setSleepTimerMinutes(minutes)
        if (minutes > 0) {
            _events.trySend("Sleep timer diatur ke $minutes menit")
        }
    }

    fun setSleepTimerEndOfTrack() {
        playerRepository.setSleepTimerEndOfTrack()
        _events.trySend("Musik akan berhenti setelah lagu ini selesai")
    }

    fun cancelSleepTimer() {
        playerRepository.cancelSleepTimer()
        _events.trySend("Sleep timer dibatalkan")
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository?.setEqualizerEnabled(enabled) }
    }

    fun selectEqualizerPreset(preset: EqualizerPreset) {
        viewModelScope.launch { settingsRepository?.selectEqualizerPreset(preset) }
    }

    fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) {
        viewModelScope.launch { settingsRepository?.setEqualizerBandGain(bandIndex, gainDb) }
    }

    fun setBassBoostDb(gainDb: Float) {
        viewModelScope.launch { settingsRepository?.setBassBoostDb(gainDb) }
    }

    fun resetEqualizer() {
        viewModelScope.launch {
            settingsRepository?.resetEqualizer()
            _events.trySend("Equalizer direset ke Flat")
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        viewModelScope.launch { settingsRepository?.setPlaybackSpeed(speed) }
    }

    fun setPlaybackPitch(pitch: Float) {
        viewModelScope.launch { settingsRepository?.setPlaybackPitch(pitch) }
    }

    fun resetSpeedAndPitch() {
        viewModelScope.launch { settingsRepository?.resetSpeedAndPitch() }
    }

    fun startRadioFromCurrentTrack() {
        val track = uiState.value.currentTrack ?: return
        val useCase = startTrackRadioUseCase ?: return
        radioJob?.cancel()
        radioJob = viewModelScope.launch {
            _events.trySend("Menyiapkan MOOD Radio dari \"${track.title}\"...")
            useCase(track).fold(
                onSuccess = { totalCount ->
                    _events.trySend("MOOD Radio aktif ($totalCount lagu)")
                },
                onFailure = { error ->
                    _events.trySend(error.toReadableMessage())
                },
            )
        }
    }

    fun reportMessage(message: String) {
        _events.trySend(message)
    }

    fun setLyricDisplayMode(mode: LyricDisplayMode) {
        viewModelScope.launch {
            settingsRepository?.setDefaultLyricDisplayMode(mode)
        }
        val available = uiState.value.lyricsState as? LyricsState.Available
        if (available == null || mode == LyricDisplayMode.ORIGINAL) {
            lyricOverlayState.update { it.copy(displayMode = mode, error = null) }
            return
        }
        val lines = available.lyrics.toSelectableLines().map { it.text }
        if (lines.isEmpty()) {
            lyricOverlayState.update { it.copy(displayMode = mode, error = null) }
            return
        }
        applyLyricDisplayMode(mode = mode, trackId = available.lyrics.trackId, lines = lines)
    }

    private fun applyLyricDisplayMode(
        mode: LyricDisplayMode,
        trackId: String,
        lines: List<String>,
    ) {
        val currentOverlay = lyricOverlayState.value
        lyricOverlayState.update { it.copy(displayMode = mode, error = null) }
        if (mode == LyricDisplayMode.ORIGINAL) return

        // If we already have a cached/fetched translation for this track, no network call needed.
        if (currentOverlay.translation?.trackId == trackId) return

        // For pure Kana/Hangul romanization without Kanji, offline LyricRomanizer is instant.
        if (mode == LyricDisplayMode.ROMANIZED && !LyricRomanizer.containsCjkKanji(lines)) {
            val offlineRomaji = LyricRomanizer.romanizeLines(lines)
            if (offlineRomaji.any { it.isNotBlank() }) {
                lyricOverlayState.update {
                    it.copy(
                        translation = LyricTranslationResult(
                            trackId = trackId,
                            sourceLang = "auto",
                            translatedLines = List(lines.size) { "" },
                            romanizedLines = offlineRomaji,
                        ),
                        isLoading = false,
                        error = null,
                    )
                }
                return
            }
        }

        requestLyricTranslation(trackId = trackId, lines = lines)
    }

    fun retryLyricTranslation() {
        val available = uiState.value.lyricsState as? LyricsState.Available ?: return
        val lines = available.lyrics.toSelectableLines().map { it.text }
        if (lines.isEmpty()) return
        requestLyricTranslation(trackId = available.lyrics.trackId, lines = lines)
    }

    private fun requestLyricTranslation(trackId: String, lines: List<String>) {
        lyricTranslationJob?.cancel()
        lyricTranslationJob = viewModelScope.launch {
            lyricOverlayState.update { it.copy(isLoading = true, error = null) }
            val result = lyricsRepository.getOrFetchTranslation(
                trackId = trackId,
                lines = lines,
            )
            result.fold(
                onSuccess = { fetched ->
                    if (uiState.value.currentTrack?.id == trackId) {
                        lyricOverlayState.update {
                            it.copy(
                                translation = fetched,
                                isLoading = false,
                                error = null,
                            )
                        }
                    }
                },
                onFailure = {
                    if (uiState.value.currentTrack?.id == trackId) {
                        val offlineRomaji = LyricRomanizer.romanizeLines(lines)
                        val fallback = if (offlineRomaji.any { it.isNotBlank() }) {
                            LyricTranslationResult(
                                trackId = trackId,
                                sourceLang = "auto",
                                translatedLines = List(lines.size) { "" },
                                romanizedLines = offlineRomaji,
                            )
                        } else {
                            null
                        }
                        lyricOverlayState.update {
                            it.copy(
                                translation = it.translation ?: fallback,
                                isLoading = false,
                                error = "Gagal memuat terjemahan. Periksa koneksi internet.",
                            )
                        }
                    }
                },
            )
        }
    }

    fun openArtistSearch(artistName: String): Boolean {
        val (_, cleanedArtist) = LrcParser.cleanTrackQuery("", artistName)
        val query = cleanedArtist.ifBlank { artistName.trim() }
        if (query.isBlank() || query.equals("Unknown Artist", ignoreCase = true)) {
            return false
        }
        searchNavigationCoordinator.requestSearch(query)
        return true
    }

    companion object {
        private const val SEEK_CATCHUP_TOLERANCE_MS = 1_500L
        private const val PENDING_SEEK_TIMEOUT_MS = 1_500L
        const val JAM_CLOUD_UNCONFIGURED_MESSAGE =
            "MOOD Jam belum tersedia saat ini. Coba lagi nanti."

        /**
         * Computes the active synced lyric index after applying the user's manual
         * [offsetMs] timing shift (`-2000ms .. +2000ms`).
         */
        fun computeActiveLyricIndex(
            lines: List<LyricLine>,
            positionMs: Long,
            offsetMs: Int,
        ): Int {
            val sanitizedOffset = UserSettings.sanitizeLyricOffsetMs(offsetMs)
            val shiftedPositionMs = (positionMs + sanitizedOffset).coerceAtLeast(0L)
            return LrcParser.findActiveLineIndex(lines, shiftedPositionMs)
        }
    }
}
