package com.mood.app.media.controller

import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.PersistedQueueItemEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.local.db.toTrack
import com.mood.app.data.local.db.toTrackList
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.UpNextTuning
import com.mood.app.domain.recommendation.SmartShuffleEngine
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.media.audio.BluetoothAudioDeviceObserver
import com.mood.app.media.audio.BluetoothAutoEqCoordinator
import com.mood.app.media.audio.PlaybackAudioCoordinator
import com.mood.app.media.cache.MediaCacheProvider
import com.mood.app.media.download.DownloadTracker
import com.mood.app.media.service.MoodPlaybackService
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ExecutionException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/**
 * Manages the Media3 [MediaController] connection, playback transport commands, position ticker,
 * uid-scoped playback snapshot persistence/restore, and logout teardown.
 */
@Singleton
class PlayerControllerManager internal constructor(
    private val preferencesDataSource: PlaybackPreferencesDataSource,
    private val libraryDao: LibraryDao,
    private val downloadOwnershipDao: DownloadOwnershipDao,
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val json: Json,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val musicRepository: MusicRepository? = null,
    private val recommender: SpotifyStyleTrackRecommender = SpotifyStyleTrackRecommender(),
    private val settingsRepository: SettingsRepository? = null,
    private val audioCoordinator: PlaybackAudioCoordinator? = null,
    private val diagnosticLogger: AppDiagnosticLogger? = null,
    private val downloadTracker: DownloadTracker? = null,
    private val audioStreamResolver: YouTubeAudioStreamResolver? = null,
    private val onEvictStreamCache: ((trackId: String) -> Unit)? = null,
    private val lyricsRepository: LyricsRepository? = null,
    private val bluetoothAudioDeviceObserver: BluetoothAudioDeviceObserver? = null,
    private val bluetoothAutoEqCoordinator: BluetoothAutoEqCoordinator? = null,
    private val playerConnector: suspend () -> Player,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        preferencesDataSource: PlaybackPreferencesDataSource,
        libraryDao: LibraryDao,
        downloadOwnershipDao: DownloadOwnershipDao,
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        musicRepository: MusicRepository,
        recommender: SpotifyStyleTrackRecommender,
        settingsRepository: SettingsRepository,
        audioCoordinator: PlaybackAudioCoordinator,
        diagnosticLogger: AppDiagnosticLogger,
        downloadTracker: DownloadTracker,
        audioStreamResolver: YouTubeAudioStreamResolver,
        mediaCacheProvider: MediaCacheProvider,
        lyricsRepository: LyricsRepository,
        bluetoothAudioDeviceObserver: BluetoothAudioDeviceObserver,
        bluetoothAutoEqCoordinator: BluetoothAutoEqCoordinator,
        json: Json,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        preferencesDataSource = preferencesDataSource,
        libraryDao = libraryDao,
        downloadOwnershipDao = downloadOwnershipDao,
        authRepository = authRepository,
        libraryRepository = libraryRepository,
        json = json,
        scope = scope,
        mainDispatcher = Dispatchers.Main.immediate,
        musicRepository = musicRepository,
        recommender = recommender,
        settingsRepository = settingsRepository,
        audioCoordinator = audioCoordinator,
        diagnosticLogger = diagnosticLogger,
        downloadTracker = downloadTracker,
        audioStreamResolver = audioStreamResolver,
        onEvictStreamCache = { trackId -> mediaCacheProvider.evictStreamCacheForTrack(trackId) },
        lyricsRepository = lyricsRepository,
        bluetoothAudioDeviceObserver = bluetoothAudioDeviceObserver,
        bluetoothAutoEqCoordinator = bluetoothAutoEqCoordinator,
        playerConnector = { error("Replaced in init") },
    ) {
        this.mediaControllerConnector = { connectMediaController(context, ::onControllerDisconnected) }
    }

    @Volatile
    private var autoplayEnabled: Boolean =
        (settingsRepository?.settings as? StateFlow<com.mood.app.domain.model.UserSettings>)
            ?.value
            ?.autoplayEnabled
            ?: true

    @Volatile
    private var crossDeviceResumeEnabled: Boolean =
        (settingsRepository?.settings as? StateFlow<com.mood.app.domain.model.UserSettings>)
            ?.value
            ?.crossDeviceResumeEnabled
            ?: true

    @Volatile
    private var offlineModeEnabled: Boolean =
        (settingsRepository?.settings as? StateFlow<com.mood.app.domain.model.UserSettings>)
            ?.value
            ?.offlineModeEnabled
            ?: false

    private var lastRemoteSessionTrackId: String? = null
    private var lastRemoteSessionSyncMs: Long = 0L
    @Volatile
    private var previousNonBtEqualizer: EqualizerSettings? = null

    init {
        settingsRepository?.settings
            ?.onEach { settings ->
                autoplayEnabled = settings.autoplayEnabled
                crossDeviceResumeEnabled = settings.crossDeviceResumeEnabled
                offlineModeEnabled = settings.offlineModeEnabled
            }
            ?.launchIn(scope)

        if (bluetoothAudioDeviceObserver != null && bluetoothAutoEqCoordinator != null && settingsRepository != null) {
            scope.launch {
                combine(
                    bluetoothAudioDeviceObserver.activeBluetoothOutput,
                    settingsRepository.settings,
                ) { connectedDevice, settings ->
                    connectedDevice to settings
                }.collect { (connectedDevice, settings) ->
                    val transition = bluetoothAutoEqCoordinator.resolveTargetEqualizer(
                        connectedDevice = connectedDevice,
                        autoSwitchEnabled = settings.bluetoothEqAutoSwitchEnabled,
                        savedPresets = settings.bluetoothEqPresets,
                        currentEqualizer = settings.equalizer,
                        previousNonBtEqualizer = previousNonBtEqualizer,
                    )
                    if (transition != null) {
                        previousNonBtEqualizer = transition.previousNonBtEqualizer
                        if (transition.targetEqualizer.sanitized() != settings.equalizer.sanitized()) {
                            runCatching {
                                applyAutoEqualizer(settingsRepository, transition.targetEqualizer)
                            }
                        }
                    }
                }
            }
        }
    }

    private var mediaControllerConnector: (suspend () -> Player)? = null

    private val commandMutex = Mutex()
    private val snapshotMutex = Mutex()
    private val remoteSyncMutex = Mutex()
    private val localDeviceName: String by lazy {
        runCatching { Build.MODEL.orEmpty() }.getOrDefault("")
    }
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private var activePlayer: Player? = null
    private var activeQueue: List<Track> = emptyList()
    private var activeUserId: String? = null
    private var progressJob: Job? = null
    private var isQueueRebuilding: Boolean = false
    private var isRestoring: Boolean = false

    private val sleepTimerController = SleepTimerController(
        scope = scope,
        mainDispatcher = mainDispatcher,
        audioCoordinator = audioCoordinator,
        snapshotProvider = {
            val state = _playbackState.value
            val player = activeConnectedPlayerOrNull()
            SleepTimerController.PlaybackTimingSnapshot(
                currentTrack = state.currentTrack,
                isPlaying = state.isPlaying,
                positionMs = (player?.currentPosition ?: state.positionMs).coerceAtLeast(0L),
                durationMs = player?.duration?.takeIf { it > 0L } ?: state.durationMs,
                playbackSpeed = player?.playbackParameters?.speed?.coerceAtLeast(0.1f) ?: 1f,
            )
        },
        onPauseRequested = {
            commandMutex.withLock {
                val player = activeConnectedPlayerOrNull()
                if (player != null) {
                    val wasActive = player.playWhenReady || player.isPlaying
                    player.pause()
                    wasActive
                } else {
                    false
                }
            }
        },
        onStateChanged = { timerState ->
            _playbackState.value = _playbackState.value.copy(sleepTimer = timerState)
        },
    )

    private val nextTrackPreResolver = NextTrackPreResolver(
        scope = scope,
        audioStreamResolver = audioStreamResolver,
        lyricsRepository = lyricsRepository,
    )

    private val autoplayCoordinator = AutoplayRadioCoordinator(
        libraryDao = libraryDao,
        json = json,
        scope = scope,
        musicRepository = musicRepository,
        recommender = recommender,
        settingsRepository = settingsRepository,
    )

    private var sessionEpoch: Long = 0L
    private var trackedTrack: Track? = null
    private var trackedAccumulatedPlayMs: Long = 0L
    private var trackedFeedbackSubmitted: Boolean = false
    private var lastCommandWasManualNext: Boolean = false
    private val userQueuedTrackIds = mutableSetOf<String>()
    private val autoAppendedTrackIds = mutableSetOf<String>()
    private var activeShuffleMode: ShuffleMode = ShuffleMode.OFF
    private var activeUpNextTuning: UpNextTuning = UpNextTuning.BALANCED
    private var sessionAnchorTrack: Track? = null
    private var unshuffledQueueSnapshot: List<Track>? = null
    private val smartInjectedTrackIds = mutableSetOf<String>()
    private var lastRecoveredErrorTrackId: String? = null

    private inline fun withQueueRebuildGuard(block: () -> Unit) {
        val wasRebuilding = isQueueRebuilding
        isQueueRebuilding = true
        try {
            block()
        } finally {
            isQueueRebuilding = wasRebuilding
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncStateFromPlayer()
            if (isPlaying) {
                startPositionTicker()
            } else {
                stopPositionTicker()
                saveCurrentSnapshotAsync(forceRemoteSync = true, persistQueue = true)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            syncStateFromPlayer()
            sleepTimerController.onPlayWhenReadyChanged(playWhenReady)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                lastRecoveredErrorTrackId = null
            }
            syncStateFromPlayer()
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                stopPositionTicker()
            }
            if (playbackState == Player.STATE_ENDED) {
                if (sleepTimerController.onPlaybackEnded()) {
                    return
                }
                val player = activeConnectedPlayerOrNull()
                if (player != null && !player.hasNextMediaItem() && shouldAutoRecommendLocked()) {
                    scope.launch(mainDispatcher) {
                        advanceWithRecommendations(wasManualSkip = false)
                    }
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            val previousTrack = trackedTrack ?: _playbackState.value.currentTrack
            val previousDurationMs = _playbackState.value.durationMs
            val isCrossfadeSwap = audioCoordinator?.consumeCrossfadeTransition(mediaItem?.mediaId) == true
            val isManualSeekOrSkip = !isCrossfadeSwap &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK || lastCommandWasManualNext)
            val completedNaturally =
                isCrossfadeSwap || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO

            syncStateFromPlayer()

            val nextTrack = _playbackState.value.currentTrack
            if (!isQueueRebuilding && !isRestoring) {
                sleepTimerController.onMediaItemTransition(
                    previousTrack = previousTrack,
                    nextTrack = nextTrack,
                    completedNaturally = completedNaturally,
                    pausePlayer = { activeConnectedPlayerOrNull()?.pause() },
                )
            }

            if (!isQueueRebuilding && !isRestoring && previousTrack != null && previousTrack.id != nextTrack?.id) {
                val effectivePlayedMs = if (completedNaturally) {
                    maxOf(
                        trackedAccumulatedPlayMs,
                        previousDurationMs.takeIf { it > 0L }
                            ?: SpotifyStyleTrackRecommender.POSITIVE_LISTEN_THRESHOLD_MS,
                    )
                } else {
                    trackedAccumulatedPlayMs
                }
                flushTrackedOutcome(
                    track = previousTrack,
                    playedDurationMs = effectivePlayedMs,
                    wasManualSkip = isManualSeekOrSkip,
                )
            }

            if (nextTrack?.id != previousTrack?.id || trackedTrack == null) {
                lastRecoveredErrorTrackId = null
                nextTrackPreResolver.cancelPreresolve()
                startTrackingTrack(nextTrack)
            } else {
                lastCommandWasManualNext = false
            }

            if (!isQueueRebuilding &&
                !isRestoring &&
                nextTrack != null &&
                (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED ||
                    (previousTrack != null && previousTrack.id != nextTrack.id))
            ) {
                recordHistoryAsync(nextTrack)
                saveCurrentSnapshotAsync(
                    overridePositionMs = 0L,
                    forceRemoteSync = true,
                    persistQueue = true,
                )
            }

            val connectedPlayer = activeConnectedPlayerOrNull()
            connectedPlayer?.let(::maybePrefetchRecommendationsLocked)
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            syncStateFromPlayer()
            if (!isRestoring) {
                saveCurrentSnapshotAsync()
                activeConnectedPlayerOrNull()?.let(::maybePrefetchRecommendationsLocked)
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            syncStateFromPlayer()
            if (!isRestoring) {
                saveCurrentSnapshotAsync()
                activeConnectedPlayerOrNull()?.let(::maybePrefetchRecommendationsLocked)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val currentState = _playbackState.value
            val failingTrack = currentState.currentTrack
            val player = activeConnectedPlayerOrNull()
            val causeSummary = describePlaybackErrorCause(error)
            if (failingTrack != null &&
                player != null &&
                !failingTrack.isLocalDeviceTrack &&
                !isOfflineModeCurrentlyEnabled() &&
                YouTubeMapper.isYouTubeWatchUrl(failingTrack.streamUrl) &&
                lastRecoveredErrorTrackId != failingTrack.id
            ) {
                lastRecoveredErrorTrackId = failingTrack.id
                val capturedEpoch = sessionEpoch
                val resumePositionMs = player.currentPosition
                    .coerceAtLeast(currentState.positionMs)
                    .coerceAtLeast(0L)
                val resumeIndex = player.currentMediaItemIndex
                    .takeIf { it in activeQueue.indices }
                    ?: currentState.currentIndex.coerceIn(0, activeQueue.lastIndex.coerceAtLeast(0))
                diagnosticLogger?.record(
                    severity = DiagnosticSeverity.WARN,
                    tag = "Player",
                    message = "Auto-recovering ${failingTrack.id} at ${resumePositionMs}ms after ${error.errorCodeName} ($causeSummary)",
                )
                scope.launch(Dispatchers.IO) {
                    runCatching { onEvictStreamCache?.invoke(failingTrack.id) }
                    runCatching { audioStreamResolver?.invalidate(failingTrack.streamUrl) }
                    withContext(mainDispatcher) {
                        commandMutex.withLock {
                            if (sessionEpoch != capturedEpoch) return@withLock
                            if (_playbackState.value.currentTrack?.id != failingTrack.id) return@withLock
                            val livePlayer = activeConnectedPlayerOrNull() ?: return@withLock
                            val targetIndex = activeQueue.indexOfFirst { it.id == failingTrack.id }
                                .takeIf { it >= 0 }
                                ?: resumeIndex
                            livePlayer.seekTo(targetIndex, resumePositionMs)
                            livePlayer.prepare()
                            livePlayer.play()
                        }
                    }
                }
                return
            }

            stopPositionTicker()
            val errorMsg = formatUserFriendlyPlaybackError(error)
            diagnosticLogger?.record(
                severity = DiagnosticSeverity.ERROR,
                tag = "Player",
                message = "code=${error.errorCodeName} ($causeSummary): $errorMsg",
            )
            syncStateFromPlayer(errorMessage = errorMsg)
        }
    }

    suspend fun playQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val requestedIndex = startIndex.coerceIn(0, tracks.lastIndex)
        val requestedTrack = tracks[requestedIndex]
        val (playableTracks, safeIndex) = if (isOfflineModeCurrentlyEnabled()) {
            val offlinePlayable = withContext(Dispatchers.IO) {
                tracks.filter { isTrackPlayableOffline(it) }
            }
            if (offlinePlayable.isEmpty()) {
                withContext(mainDispatcher) {
                    _playbackState.value = _playbackState.value.copy(
                        errorMessage = OFFLINE_MODE_TRACK_UNAVAILABLE_ERROR,
                    )
                }
                return
            }
            val mappedIndex = offlinePlayable.indexOfFirst { it.id == requestedTrack.id }
                .takeIf { it >= 0 }
                ?: 0
            offlinePlayable to mappedIndex
        } else {
            tracks to requestedIndex
        }
        commandMutex.withLock {
            withContext(mainDispatcher) {
                trackedTrack?.let { prev ->
                    flushTrackedOutcome(
                        track = prev,
                        playedDurationMs = trackedAccumulatedPlayMs,
                        wasManualSkip = false,
                    )
                }
                sessionEpoch += 1L
                autoplayCoordinator.cancelInFlight()
                nextTrackPreResolver.cancelPreresolve()
                lastRecoveredErrorTrackId = null
                userQueuedTrackIds.clear()
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
                activeUpNextTuning = UpNextTuning.BALANCED
                unshuffledQueueSnapshot = null

                val player = ensureConnected()
                val currentPreferences = _playbackState.value
                val selectedTrack = playableTracks[safeIndex]
                sessionAnchorTrack = selectedTrack
                activeUserId = authRepository.currentUser.value?.uid ?: activeUserId

                val effectiveQueue = if (activeShuffleMode != ShuffleMode.OFF && playableTracks.size > safeIndex + 2) {
                    unshuffledQueueSnapshot = playableTracks
                    val uid = activeUserId ?: authRepository.currentUser.value?.uid
                    val affinities = withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) {
                        withContext(Dispatchers.IO) { autoplayCoordinator.loadPersistedAffinityMap(uid) }
                    } ?: autoplayCoordinator.cachedPersistedAffinities.associateBy { it.track.id }
                    val prefix = playableTracks.take(safeIndex + 1)
                    val balancedTail = SmartShuffleEngine.buildBalancedOrder(
                        upcoming = playableTracks.drop(safeIndex + 1),
                        anchorArtist = selectedTrack.artistName,
                        affinities = affinities,
                    )
                    prefix + balancedTail
                } else {
                    playableTracks
                }
                activeQueue = effectiveQueue
                isQueueRebuilding = true
                try {
                    // MOOD owns the shuffled play order in activeQueue + ExoPlayer timeline
                    // so NowPlayingArtworkPager, QueueBottomSheet, and Crossfade share one index space.
                    player.shuffleModeEnabled = false
                    player.repeatMode = PlaybackStateMapper.toMedia3RepeatMode(currentPreferences.repeatMode)
                    player.setMediaItems(effectiveQueue.map { it.toMediaItem() }, safeIndex, 0L)
                    player.prepare()
                    player.play()
                } finally {
                    isQueueRebuilding = false
                }

                sleepTimerController.onQueueReplaced()
                _playbackState.value = PlaybackState(
                    queue = effectiveQueue,
                    currentIndex = safeIndex,
                    currentTrack = selectedTrack,
                    isPlaying = player.isPlaying,
                    isBuffering = player.playbackState == Player.STATE_BUFFERING,
                    positionMs = 0L,
                    durationMs = selectedTrack.durationSec.coerceAtLeast(0) * 1000L,
                    shuffleEnabled = activeShuffleMode != ShuffleMode.OFF,
                    shuffleMode = activeShuffleMode,
                    repeatMode = currentPreferences.repeatMode,
                    sleepTimer = _playbackState.value.sleepTimer,
                    recommendationSummary = buildRecommendationSummary(selectedTrack, activeShuffleMode),
                    smartInjectedTrackIds = emptySet(),
                    userQueuedTrackIds = emptySet(),
                    autoAppendedTrackIds = emptySet(),
                    upNextTuning = UpNextTuning.BALANCED,
                    errorMessage = null,
                )
                startTrackingTrack(selectedTrack)
                if (player.isPlaying) {
                    startPositionTicker()
                }
                recordHistoryAsync(selectedTrack)
                saveCurrentSnapshotAsync(
                    overridePositionMs = 0L,
                    forceRemoteSync = true,
                    persistQueue = true,
                )
                maybePrefetchRecommendationsLocked(player)
                if (activeShuffleMode == ShuffleMode.SMART) {
                    launchSmartWeaveIfNeededLocked(
                        expectedEpoch = sessionEpoch,
                        expectedUserId = activeUserId,
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                try {
                    val (player, reconnected) = ensureConnectedAndPrepared(autoPlay = true) ?: return@withLock
                    if (reconnected) return@withLock

                    if (player.isPlaying) {
                        player.pause()
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.seekTo(0L)
                        } else if (player.playbackState == Player.STATE_IDLE) {
                            player.prepare()
                        }
                        player.play()
                    }
                } finally {
                    audioCoordinator?.resetSleepFadeGain()
                }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val safePositionMs = positionMs.coerceAtLeast(0L)
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock
                player.seekTo(safePositionMs)
                _playbackState.value = _playbackState.value.copy(positionMs = safePositionMs)
                sleepTimerController.onSeekDuringActiveTimer(
                    positionMs = safePositionMs,
                    durationMs = player.duration.takeIf { it > 0L } ?: _playbackState.value.durationMs,
                    speed = player.playbackParameters.speed.coerceAtLeast(0.1f),
                )
                saveCurrentSnapshotAsync(overridePositionMs = safePositionMs, forceRemoteSync = true)
            }
        }
    }

    fun skipNext() {
        scope.launch(mainDispatcher) {
            var shouldRecommendAtEnd = false
            commandMutex.withLock {
                lastCommandWasManualNext = true
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock
                val currentIndex = player.currentMediaItemIndex.takeIf { it in activeQueue.indices }
                    ?: _playbackState.value.currentIndex
                val hasNextLinearTrack = currentIndex >= 0 && currentIndex + 1 in activeQueue.indices
                val hasNextInQueue = player.hasNextMediaItem() ||
                    hasNextLinearTrack ||
                    (_playbackState.value.repeatMode == RepeatMode.ALL && activeQueue.size > 1)
                if (hasNextInQueue) {
                    rerankAutoAppendedTailOnSkipLocked(player)
                    if (player.hasNextMediaItem() || _playbackState.value.repeatMode == RepeatMode.ALL) {
                        player.seekToNext()
                    } else if (hasNextLinearTrack) {
                        advanceToQueueIndexLocked(player = player, targetIndex = currentIndex + 1)
                    }
                    return@withLock
                }
                if (!shouldAutoRecommendLocked(allowManualRepeatOneOverride = true)) {
                    player.seekToNext()
                    return@withLock
                }
                shouldRecommendAtEnd = true
            }
            if (shouldRecommendAtEnd) {
                advanceWithRecommendations(wasManualSkip = true)
            }
        }
    }

    fun skipPrevious() {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock
                player.seekToPrevious()
            }
        }
    }

    fun playNext(track: Track) {
        scope.launch(mainDispatcher) {
            var startEmptyQueue = false
            commandMutex.withLock {
                if (activeQueue.isEmpty()) {
                    startEmptyQueue = true
                    return@withLock
                }
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock
                val updatedQueue = QueueMutationCoordinator.insertPlayNext(
                    player = player,
                    activeQueue = activeQueue,
                    currentIndexFallback = _playbackState.value.currentIndex,
                    track = track,
                    autoAppendedTrackIds = autoAppendedTrackIds,
                    smartInjectedTrackIds = smartInjectedTrackIds,
                    userQueuedTrackIds = userQueuedTrackIds,
                    withRebuildGuard = ::withQueueRebuildGuard,
                )
                activeQueue = updatedQueue
                _playbackState.value = _playbackState.value.copy(
                    queue = updatedQueue,
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                    userQueuedTrackIds = userQueuedTrackIds.toSet(),
                    autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                )
                if (audioStreamResolver?.currentEffectiveQuality() != com.mood.app.domain.model.AudioQualityPreference.DATA_SAVER) {
                    maybePreresolveNextTrackLocked(
                        currentTrackId = _playbackState.value.currentTrack?.id,
                        nextTrack = resolveNextUpcomingTrackLocked(player),
                    )
                }
                saveCurrentSnapshotAsync(persistQueue = true)
            }
            if (startEmptyQueue) {
                playQueue(listOf(track), startIndex = 0)
            }
        }
    }

    fun addToQueue(track: Track) {
        scope.launch(mainDispatcher) {
            var startEmptyQueue = false
            commandMutex.withLock {
                if (activeQueue.isEmpty()) {
                    startEmptyQueue = true
                    return@withLock
                }
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock
                val updatedQueue = QueueMutationCoordinator.appendTrack(
                    player = player,
                    activeQueue = activeQueue,
                    track = track,
                    autoAppendedTrackIds = autoAppendedTrackIds,
                    smartInjectedTrackIds = smartInjectedTrackIds,
                    currentIndexFallback = _playbackState.value.currentIndex,
                    userQueuedTrackIds = userQueuedTrackIds,
                    withRebuildGuard = ::withQueueRebuildGuard,
                )
                activeQueue = updatedQueue
                _playbackState.value = _playbackState.value.copy(
                    queue = updatedQueue,
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                    userQueuedTrackIds = userQueuedTrackIds.toSet(),
                    autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                )
                if (audioStreamResolver?.currentEffectiveQuality() != com.mood.app.domain.model.AudioQualityPreference.DATA_SAVER) {
                    maybePreresolveNextTrackLocked(
                        currentTrackId = _playbackState.value.currentTrack?.id,
                        nextTrack = resolveNextUpcomingTrackLocked(player),
                    )
                }
                saveCurrentSnapshotAsync(persistQueue = true)
            }
            if (startEmptyQueue) {
                playQueue(listOf(track), startIndex = 0)
            }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                if (fromIndex !in activeQueue.indices || toIndex !in activeQueue.indices || fromIndex == toIndex) {
                    return@withLock
                }
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock
                val outcome = QueueMutationCoordinator.moveItem(
                    player = player,
                    activeQueue = activeQueue,
                    fromIndex = fromIndex,
                    toIndex = toIndex,
                    oldCurrentIndex = _playbackState.value.currentIndex,
                    autoAppendedTrackIds = autoAppendedTrackIds,
                    smartInjectedTrackIds = smartInjectedTrackIds,
                    userQueuedTrackIds = userQueuedTrackIds,
                    withRebuildGuard = ::withQueueRebuildGuard,
                )
                activeQueue = outcome.updatedQueue
                _playbackState.value = _playbackState.value.copy(
                    queue = outcome.updatedQueue,
                    currentIndex = outcome.newCurrentIndex,
                    currentTrack = outcome.updatedQueue.getOrNull(outcome.newCurrentIndex),
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                    userQueuedTrackIds = userQueuedTrackIds.toSet(),
                    autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                )
                saveCurrentSnapshotAsync(persistQueue = true)
                maybePrefetchRecommendationsLocked(player)
            }
        }
    }

    fun removeQueueItem(index: Int) {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                if (index !in activeQueue.indices) return@withLock
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock

                if (activeQueue.size == 1) {
                    stopPositionTicker()
                    activeQueue = emptyList()
                    userQueuedTrackIds.clear()
                    autoAppendedTrackIds.clear()
                    smartInjectedTrackIds.clear()
                    activeUpNextTuning = UpNextTuning.BALANCED
                    sessionAnchorTrack = null
                    unshuffledQueueSnapshot = null
                    trackedTrack = null
                    trackedAccumulatedPlayMs = 0L
                    trackedFeedbackSubmitted = false
                    withQueueRebuildGuard {
                        player.stop()
                        player.clearMediaItems()
                    }
                    val clearedState = PlaybackState(
                        shuffleEnabled = activeShuffleMode != ShuffleMode.OFF,
                        shuffleMode = activeShuffleMode,
                        repeatMode = _playbackState.value.repeatMode,
                        userQueuedTrackIds = emptySet(),
                        autoAppendedTrackIds = emptySet(),
                    )
                    _playbackState.value = clearedState
                    persistClearedSnapshotAsync(
                        shuffleEnabled = clearedState.shuffleEnabled,
                        repeatMode = clearedState.repeatMode,
                    )
                    return@withLock
                }

                val removedTrackId = activeQueue[index].id
                val outcome = QueueMutationCoordinator.removeItem(
                    player = player,
                    activeQueue = activeQueue,
                    index = index,
                    oldCurrentIndex = _playbackState.value.currentIndex,
                    withRebuildGuard = ::withQueueRebuildGuard,
                )
                activeQueue = outcome.updatedQueue
                QueueMutationCoordinator.pruneConsumedUserQueuedIds(
                    activeQueue = activeQueue,
                    currentIndex = outcome.newCurrentIndex,
                    userQueuedTrackIds = userQueuedTrackIds,
                )
                if (activeQueue.none { it.id == removedTrackId }) {
                    autoAppendedTrackIds -= removedTrackId
                    smartInjectedTrackIds -= removedTrackId
                }
                val nextTrack = outcome.updatedQueue[outcome.newCurrentIndex]
                if (outcome.removedCurrent) {
                    startTrackingTrack(nextTrack)
                }
                val endedAfterRemove = player.playbackState == Player.STATE_ENDED
                _playbackState.value = _playbackState.value.copy(
                    queue = outcome.updatedQueue,
                    currentIndex = outcome.newCurrentIndex,
                    currentTrack = nextTrack,
                    isPlaying = if (endedAfterRemove) false else player.isPlaying,
                    durationMs = if (outcome.removedCurrent) {
                        nextTrack.durationSec.coerceAtLeast(0) * 1000L
                    } else {
                        _playbackState.value.durationMs
                    },
                    positionMs = if (outcome.removedCurrent) 0L else _playbackState.value.positionMs,
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                    userQueuedTrackIds = userQueuedTrackIds.toSet(),
                    autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                )
                if (outcome.removedCurrent) {
                    recordHistoryAsync(nextTrack)
                    saveCurrentSnapshotAsync(
                        overridePositionMs = 0L,
                        forceRemoteSync = true,
                        persistQueue = true,
                    )
                } else {
                    saveCurrentSnapshotAsync(persistQueue = true)
                }
                maybePrefetchRecommendationsLocked(player)
            }
        }
    }

    fun clearQueue() {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                stopPositionTicker()
                sleepTimerController.cancelSleepTimer(resetGain = true)
                sessionEpoch += 1L
                autoplayCoordinator.cancelInFlight()
                userQueuedTrackIds.clear()
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
                activeUpNextTuning = UpNextTuning.BALANCED
                sessionAnchorTrack = null
                unshuffledQueueSnapshot = null
                activeQueue = emptyList()
                activeConnectedPlayerOrNull()?.let { player ->
                    isQueueRebuilding = true
                    try {
                        player.stop()
                        player.clearMediaItems()
                    } finally {
                        isQueueRebuilding = false
                    }
                }
                _playbackState.value = _playbackState.value.copy(
                    queue = emptyList(),
                    currentIndex = -1,
                    currentTrack = null,
                    isPlaying = false,
                    isBuffering = false,
                    positionMs = 0L,
                    durationMs = 0L,
                    recommendationSummary = null,
                    smartInjectedTrackIds = emptySet(),
                    userQueuedTrackIds = emptySet(),
                    autoAppendedTrackIds = emptySet(),
                    upNextTuning = UpNextTuning.BALANCED,
                    errorMessage = null,
                )
                val uid = activeUserId ?: authRepository.currentUser.value?.uid
                if (uid != null) {
                    val state = _playbackState.value
                    scope.launch {
                        runCatching {
                            snapshotMutex.withLock {
                                preferencesDataSource.savePlaybackSnapshot(
                                    userId = uid,
                                    trackId = null,
                                    positionMs = 0L,
                                    shuffleEnabled = state.shuffleEnabled,
                                    repeatMode = state.repeatMode,
                                )
                                libraryDao.clearPersistedQueue(uid)
                                libraryRepository.clearPersistedQueue(uid)
                            }
                        }
                    }
                }
            }
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerController.setSleepTimerMinutes(minutes)
    }

    fun setSleepTimerEndOfTrack() {
        sleepTimerController.setSleepTimerEndOfTrack()
    }

    fun cancelSleepTimer() {
        sleepTimerController.cancelSleepTimer(resetGain = true)
    }

    private suspend fun ensureConnectedAndPrepared(autoPlay: Boolean): Pair<Player, Boolean>? {
        activeConnectedPlayerOrNull()?.let { return it to false }
        val queue = activeQueue
        val index = _playbackState.value.currentIndex
        if (queue.isEmpty() || index !in queue.indices) return null

        val resumePosition = _playbackState.value.positionMs.coerceAtLeast(0L)
        val connected = ensureConnected()
        isRestoring = true
        try {
            connected.playWhenReady = autoPlay
            connected.shuffleModeEnabled = false
            connected.repeatMode =
                PlaybackStateMapper.toMedia3RepeatMode(_playbackState.value.repeatMode)
            connected.setMediaItems(queue.map { it.toMediaItem() }, index, resumePosition)
            connected.prepare()
            if (autoPlay) {
                connected.play()
            }
        } finally {
            isRestoring = false
        }
        syncStateFromPlayer()
        return connected to true
    }

    fun toggleShuffle() {
        scope.launch(mainDispatcher) {
            var shouldLaunchSmartWeave = false
            var weaveEpoch = 0L
            var weaveUserId: String? = null

            commandMutex.withLock {
                val nextMode = SmartShuffleEngine.nextShuffleMode(activeShuffleMode)
                activeShuffleMode = nextMode
                val player = activeConnectedPlayerOrNull()
                player?.shuffleModeEnabled = false

                val currentIndex = player?.currentMediaItemIndex?.takeIf { it in activeQueue.indices }
                    ?: _playbackState.value.currentIndex
                val currentTrack = activeQueue.getOrNull(currentIndex) ?: _playbackState.value.currentTrack
                val anchor = sessionAnchorTrack ?: currentTrack

                when (nextMode) {
                    ShuffleMode.BALANCED -> {
                        if (unshuffledQueueSnapshot == null && activeQueue.isNotEmpty()) {
                            unshuffledQueueSnapshot = activeQueue
                        }
                        if (currentIndex in activeQueue.indices) {
                            val prefix = activeQueue.take(currentIndex + 1)
                            val upcoming = activeQueue.drop(currentIndex + 1)
                            val pinnedUserQueue = upcoming.takeWhile { it.id in userQueuedTrackIds }
                            val rest = upcoming.drop(pinnedUserQueue.size)
                            if (rest.size > 1) {
                                val uid = activeUserId ?: authRepository.currentUser.value?.uid
                                val affinities = withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) {
                                    withContext(Dispatchers.IO) { autoplayCoordinator.loadPersistedAffinityMap(uid) }
                                }.orEmpty()
                                val balancedRest = SmartShuffleEngine.buildBalancedOrder(
                                    upcoming = rest,
                                    anchorArtist = (pinnedUserQueue.lastOrNull() ?: currentTrack)?.artistName.orEmpty(),
                                    affinities = affinities,
                                )
                                replaceQueueTailLocked(player, currentIndex, prefix + pinnedUserQueue + balancedRest)
                            }
                        }
                    }

                    ShuffleMode.SMART -> {
                        if (unshuffledQueueSnapshot == null && activeQueue.isNotEmpty()) {
                            unshuffledQueueSnapshot = activeQueue
                        }
                        shouldLaunchSmartWeave = activeQueue.isNotEmpty()
                        weaveEpoch = sessionEpoch
                        weaveUserId = activeUserId ?: authRepository.currentUser.value?.uid
                    }

                    ShuffleMode.OFF -> {
                        if (currentIndex in activeQueue.indices) {
                            val prefix = activeQueue.take(currentIndex + 1)
                            val upcoming = activeQueue.drop(currentIndex + 1)
                            val pinnedUserQueue = upcoming.takeWhile { it.id in userQueuedTrackIds }
                            val playedIds = prefix.mapTo(HashSet()) { it.id }
                            val excludedIds = playedIds + pinnedUserQueue.mapTo(HashSet()) { it.id }
                            val snapshot = unshuffledQueueSnapshot
                            val restoredRest = if (snapshot != null) {
                                val fromSnapshot = snapshot.filter { it.id !in excludedIds }
                                val snapshotIds = fromSnapshot.mapTo(HashSet()) { it.id }
                                val extraUpcomingTracks = upcoming.drop(pinnedUserQueue.size).filter {
                                    it.id !in smartInjectedTrackIds &&
                                        it.id !in snapshotIds &&
                                        it.id !in excludedIds
                                }
                                fromSnapshot + extraUpcomingTracks
                            } else {
                                SmartShuffleEngine.stripSmartInjections(
                                    upcoming = upcoming.drop(pinnedUserQueue.size),
                                    injectedIds = smartInjectedTrackIds,
                                )
                            }
                            replaceQueueTailLocked(player, currentIndex, prefix + pinnedUserQueue + restoredRest)
                        }
                        autoAppendedTrackIds -= smartInjectedTrackIds
                        smartInjectedTrackIds.clear()
                        unshuffledQueueSnapshot = null
                    }
                }

                _playbackState.value = _playbackState.value.copy(
                    queue = activeQueue,
                    shuffleEnabled = nextMode != ShuffleMode.OFF,
                    shuffleMode = nextMode,
                    recommendationSummary = buildRecommendationSummary(anchor, nextMode),
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                    userQueuedTrackIds = userQueuedTrackIds.toSet(),
                    autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                )
                saveCurrentSnapshotAsync(persistQueue = true)
                if (player != null) {
                    maybePrefetchRecommendationsLocked(player)
                }
            }

            if (shouldLaunchSmartWeave) {
                launchSmartWeaveIfNeededLocked(
                    expectedEpoch = weaveEpoch,
                    expectedUserId = weaveUserId,
                )
            }
        }
    }

    fun refreshUpNext() {
        if (isOfflineModeCurrentlyEnabled()) return
        scope.launch(mainDispatcher) {
            var expectedEpoch = 0L
            var expectedUserId: String? = null
            var seedTrack: Track? = null
            var anchorAtStart: Track? = null
            var queueSnapshot: List<Track> = emptyList()
            var modeAtStart: ShuffleMode = ShuffleMode.OFF

            commandMutex.withLock {
                if (activeQueue.isEmpty()) return@withLock
                val player = activeConnectedPlayerOrNull()
                val currentIndex = player?.currentMediaItemIndex?.takeIf { it in activeQueue.indices }
                    ?: _playbackState.value.currentIndex.coerceIn(0, activeQueue.lastIndex)
                val currentTrack = activeQueue.getOrNull(currentIndex) ?: return@withLock

                autoplayCoordinator.cancelInFlight()

                val prefix = activeQueue.take(currentIndex + 1)
                val tail = activeQueue.drop(currentIndex + 1)
                val keptTail = tail.filterNot { track ->
                    track.id !in userQueuedTrackIds &&
                        (track.id in autoAppendedTrackIds || track.id in smartInjectedTrackIds)
                }
                val removedIds = tail.map { it.id }.toSet() - keptTail.map { it.id }.toSet()
                autoAppendedTrackIds -= removedIds
                smartInjectedTrackIds -= removedIds

                if (keptTail.size != tail.size) {
                    replaceQueueTailLocked(player, currentIndex, prefix + keptTail)
                    _playbackState.value = _playbackState.value.copy(
                        queue = activeQueue,
                        smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                        userQueuedTrackIds = userQueuedTrackIds.toSet(),
                        autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                    )
                }

                expectedEpoch = sessionEpoch
                expectedUserId = activeUserId ?: authRepository.currentUser.value?.uid
                seedTrack = currentTrack
                anchorAtStart = sessionAnchorTrack ?: currentTrack
                queueSnapshot = activeQueue.toList()
                modeAtStart = activeShuffleMode
            }

            val resolvedSeed = seedTrack ?: return@launch
            val deferred = commandMutex.withLock {
                if (sessionEpoch != expectedEpoch) return@withLock null
                getOrCreateRecommendationDeferredLocked(
                    expectedEpoch = expectedEpoch,
                    seedTrack = resolvedSeed,
                    queueSnapshot = queueSnapshot,
                    userId = expectedUserId,
                    forceRefresh = true,
                )
            } ?: return@launch

            val freshRecs = deferred.await()
            if (freshRecs.isEmpty()) return@launch

            commandMutex.withLock {
                if (sessionEpoch != expectedEpoch || activeUserId != expectedUserId) return@withLock
                val player = activeConnectedPlayerOrNull() ?: return@withLock
                if (modeAtStart == ShuffleMode.SMART && activeShuffleMode == ShuffleMode.SMART) {
                    weaveSmartRecommendationsLocked(player, freshRecs, anchorAtStart)
                } else {
                    appendRecommendedTracksLocked(
                        player = player,
                        newTracks = freshRecs,
                        autoAdvance = false,
                    )
                }
            }
        }
    }

    fun setUpNextTuning(tuning: UpNextTuning) {
        scope.launch(mainDispatcher) {
            var expectedEpoch = 0L
            var expectedUserId: String? = null
            var seedTrack: Track? = null
            var anchorAtStart: Track? = null
            var queueSnapshot: List<Track> = emptyList()
            var modeAtStart: ShuffleMode = ShuffleMode.OFF

            commandMutex.withLock {
                activeUpNextTuning = tuning
                _playbackState.value = _playbackState.value.copy(upNextTuning = tuning)

                if (activeQueue.isEmpty() || isOfflineModeCurrentlyEnabled()) return@withLock
                val player = activeConnectedPlayerOrNull()
                val currentIndex = player?.currentMediaItemIndex?.takeIf { it in activeQueue.indices }
                    ?: _playbackState.value.currentIndex.coerceIn(0, activeQueue.lastIndex)
                val currentTrack = activeQueue.getOrNull(currentIndex) ?: return@withLock

                autoplayCoordinator.cancelInFlight()

                // Strip ONLY auto-appended / smart-injected recommendations; never touch
                // Zone 1 userQueuedTrackIds or explicit playlist tracks.
                val prefix = activeQueue.take(currentIndex + 1)
                val tail = activeQueue.drop(currentIndex + 1)
                val keptTail = tail.filterNot { track ->
                    track.id !in userQueuedTrackIds &&
                        (track.id in autoAppendedTrackIds || track.id in smartInjectedTrackIds)
                }
                val removedIds = tail.map { it.id }.toSet() - keptTail.map { it.id }.toSet()
                autoAppendedTrackIds -= removedIds
                smartInjectedTrackIds -= removedIds

                if (keptTail.size != tail.size) {
                    replaceQueueTailLocked(player, currentIndex, prefix + keptTail)
                }
                _playbackState.value = _playbackState.value.copy(
                    queue = activeQueue,
                    upNextTuning = tuning,
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                    userQueuedTrackIds = userQueuedTrackIds.toSet(),
                    autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                )

                expectedEpoch = sessionEpoch
                expectedUserId = activeUserId ?: authRepository.currentUser.value?.uid
                seedTrack = currentTrack
                anchorAtStart = sessionAnchorTrack ?: currentTrack
                queueSnapshot = activeQueue.toList()
                modeAtStart = activeShuffleMode
            }

            val resolvedSeed = seedTrack ?: return@launch
            val deferred = commandMutex.withLock {
                if (sessionEpoch != expectedEpoch || activeUpNextTuning != tuning) return@withLock null
                getOrCreateRecommendationDeferredLocked(
                    expectedEpoch = expectedEpoch,
                    seedTrack = resolvedSeed,
                    queueSnapshot = queueSnapshot,
                    userId = expectedUserId,
                    forceRefresh = true,
                )
            } ?: return@launch

            val freshRecs = deferred.await()
            if (freshRecs.isEmpty()) return@launch

            commandMutex.withLock {
                if (sessionEpoch != expectedEpoch ||
                    activeUserId != expectedUserId ||
                    activeUpNextTuning != tuning
                ) {
                    return@withLock
                }
                val player = activeConnectedPlayerOrNull() ?: return@withLock
                if (modeAtStart == ShuffleMode.SMART && activeShuffleMode == ShuffleMode.SMART) {
                    weaveSmartRecommendationsLocked(player, freshRecs, anchorAtStart)
                } else {
                    appendRecommendedTracksLocked(
                        player = player,
                        newTracks = freshRecs,
                        autoAdvance = false,
                    )
                }
            }
        }
    }

    fun cycleRepeatMode() {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                val nextMode = PlaybackStateMapper.nextRepeatMode(_playbackState.value.repeatMode)
                activeConnectedPlayerOrNull()?.repeatMode = PlaybackStateMapper.toMedia3RepeatMode(nextMode)
                _playbackState.value = _playbackState.value.copy(repeatMode = nextMode)
                saveCurrentSnapshotAsync()
            }
        }
    }

    suspend fun restoreForUser(userId: String) {
        commandMutex.withLock {
            // If playback is already initialized for this user (e.g. MainActivity recreated while
            // MoodPlaybackService kept playing in the background), re-sync state without interrupting
            // audio, wiping the active queue, or cancelling an active sleep timer.
            val alreadyActiveForUser = withContext(mainDispatcher) {
                val existingPlayer = activeConnectedPlayerOrNull()
                val hasActiveMedia = activeQueue.isNotEmpty() || (existingPlayer?.mediaItemCount ?: 0) > 0
                if (activeUserId == userId && hasActiveMedia) {
                    syncStateFromPlayer()
                    true
                } else {
                    false
                }
            }
            if (alreadyActiveForUser) return

            // Snapshot preferences and local tracks BEFORE issuing any player commands.
            val snapshot = preferencesDataSource.readPlaybackSnapshot(userId).first()
            val remoteSession = if (!resolveOfflineModeEnabled() && resolveCrossDeviceResumeEnabled()) {
                runCatching {
                    withTimeoutOrNull(REMOTE_SESSION_FETCH_TIMEOUT_MS) {
                        libraryRepository.fetchRemotePlaybackSession(userId)
                    }
                }.getOrNull()
            } else {
                null
            }
            val nowMs = System.currentTimeMillis()
            val isRemoteTimestampSane = remoteSession != null &&
                remoteSession.updatedAtMs in 1L..(nowMs + MAX_REMOTE_CLOCK_SKEW_FUTURE_MS)
            val isStaleSameDevice = remoteSession != null &&
                localDeviceName.isNotBlank() &&
                remoteSession.deviceName == localDeviceName &&
                remoteSession.updatedAtMs <= snapshot.updatedAtMs
            val useRemoteSession = remoteSession != null &&
                !remoteSession.track.isLocalDeviceTrack &&
                isRemoteTimestampSane &&
                !isStaleSameDevice &&
                (snapshot.trackId.isNullOrBlank() || remoteSession.updatedAtMs > snapshot.updatedAtMs)

            val targetTrackId = if (useRemoteSession) remoteSession.track.id else snapshot.trackId
            val targetPositionMs = if (useRemoteSession) remoteSession.positionMs else snapshot.positionMs

            val baseEntries = buildRestoreQueueWithMetadata(userId, targetTrackId)
            val candidateEntries = if (useRemoteSession && baseEntries.none { it.track.id == remoteSession.track.id }) {
                listOf(RestoredQueueEntry(remoteSession.track, isUserQueued = false)) + baseEntries
            } else {
                baseEntries
            }
            val candidateQueue = candidateEntries.map { it.track }
            val (restoredIndex, restoredPositionMs) = PlaybackStateMapper.resolveRestoredIndexAndPosition(
                queue = candidateQueue,
                savedTrackId = targetTrackId,
                savedPositionMs = targetPositionMs,
            )

            withContext(mainDispatcher) {
                stopPositionTicker()
                sleepTimerController.cancelSleepTimer(resetGain = true)
                sessionEpoch += 1L
                autoplayCoordinator.cancelInFlight()
                userQueuedTrackIds.clear()
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
                activeUpNextTuning = UpNextTuning.BALANCED
                unshuffledQueueSnapshot = null
                val restoredShuffleMode = if (snapshot.shuffleEnabled) {
                    ShuffleMode.BALANCED
                } else {
                    ShuffleMode.OFF
                }
                activeShuffleMode = restoredShuffleMode
                activeUserId = userId

                if (restoredIndex < 0) {
                    sessionAnchorTrack = null
                    activeQueue = emptyList()
                    activeConnectedPlayerOrNull()?.let { player ->
                        isRestoring = true
                        try {
                            player.stop()
                            player.clearMediaItems()
                            player.shuffleModeEnabled = false
                            player.repeatMode = PlaybackStateMapper.toMedia3RepeatMode(snapshot.repeatMode)
                        } finally {
                            isRestoring = false
                        }
                    }
                    _playbackState.value = PlaybackState(
                        shuffleEnabled = snapshot.shuffleEnabled,
                        shuffleMode = restoredShuffleMode,
                        repeatMode = snapshot.repeatMode,
                        userQueuedTrackIds = emptySet(),
                        autoAppendedTrackIds = emptySet(),
                    )
                    return@withContext
                }

                val player = ensureConnected()
                val restoredTrack = candidateQueue[restoredIndex]
                val restoredUserQueuedIds = candidateEntries
                    .filterIndexed { idx, entry -> idx > restoredIndex && entry.isUserQueued }
                    .map { it.track.id }
                userQueuedTrackIds.addAll(restoredUserQueuedIds)
                sessionAnchorTrack = restoredTrack
                activeQueue = candidateQueue
                startTrackingTrack(restoredTrack)
                isRestoring = true
                try {
                    player.playWhenReady = false
                    player.shuffleModeEnabled = false
                    player.repeatMode = PlaybackStateMapper.toMedia3RepeatMode(snapshot.repeatMode)
                    player.setMediaItems(
                        candidateQueue.map { it.toMediaItem() },
                        restoredIndex,
                        restoredPositionMs,
                    )
                    player.prepare()
                } finally {
                    isRestoring = false
                }

                _playbackState.value = PlaybackState(
                    queue = candidateQueue,
                    currentIndex = restoredIndex,
                    currentTrack = restoredTrack,
                    isPlaying = false,
                    isBuffering = false,
                    positionMs = restoredPositionMs,
                    durationMs = restoredTrack.durationSec.coerceAtLeast(0) * 1000L,
                    shuffleEnabled = snapshot.shuffleEnabled,
                    shuffleMode = restoredShuffleMode,
                    repeatMode = snapshot.repeatMode,
                    recommendationSummary = buildRecommendationSummary(restoredTrack, restoredShuffleMode),
                    smartInjectedTrackIds = emptySet(),
                    userQueuedTrackIds = userQueuedTrackIds.toSet(),
                    autoAppendedTrackIds = emptySet(),
                    errorMessage = null,
                )
            }
        }
    }

    suspend fun stopAndClearOnLogout() {
        commandMutex.withLock {
            val currentState = _playbackState.value
            val previousUserId = activeUserId ?: authRepository.currentUser.value?.uid
            val positionSnapshot = withContext(mainDispatcher) {
                activeConnectedPlayerOrNull()?.currentPosition?.coerceAtLeast(0L) ?: currentState.positionMs
            }

            if (previousUserId != null && currentState.currentTrack != null) {
                runCatching {
                    snapshotMutex.withLock {
                        preferencesDataSource.savePlaybackSnapshot(
                            userId = previousUserId,
                            trackId = currentState.currentTrack.id,
                            positionMs = positionSnapshot,
                            shuffleEnabled = currentState.shuffleEnabled,
                            repeatMode = currentState.repeatMode,
                        )
                        val queueToPersist = currentState.queue.take(MAX_PERSISTED_QUEUE_SIZE)
                        if (queueToPersist.isNotEmpty()) {
                            persistQueueWithUserQueuedFlags(
                                userId = previousUserId,
                                queue = queueToPersist,
                                currentIndex = currentState.currentIndex,
                                queuedTrackIds = currentState.userQueuedTrackIds,
                            )
                        }
                    }
                }
            }

            withContext(mainDispatcher) {
                stopPositionTicker()
                sleepTimerController.cancelSleepTimer(resetGain = true)
                bluetoothAutoEqCoordinator?.reset()
                previousNonBtEqualizer = null
                sessionEpoch += 1L
                trackedTrack = null
                trackedAccumulatedPlayMs = 0L
                trackedFeedbackSubmitted = false
                lastCommandWasManualNext = false
                autoplayCoordinator.cancelInFlight()
                nextTrackPreResolver.clearSession()
                lastRecoveredErrorTrackId = null
                userQueuedTrackIds.clear()
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
                activeShuffleMode = ShuffleMode.OFF
                activeUpNextTuning = UpNextTuning.BALANCED
                sessionAnchorTrack = null
                unshuffledQueueSnapshot = null
                autoplayCoordinator.clearSessionCaches()
                recommender.resetSession()

                activeUserId = null
                activeQueue = emptyList()
                activeConnectedPlayerOrNull()?.let { player ->
                    isRestoring = true
                    try {
                        player.stop()
                        player.clearMediaItems()
                    } finally {
                        isRestoring = false
                    }
                }
                _playbackState.value = PlaybackState()
            }
        }
    }

    private data class RestoredQueueEntry(
        val track: Track,
        val isUserQueued: Boolean,
    )

    private suspend fun persistQueueWithUserQueuedFlags(
        userId: String,
        queue: List<Track>,
        currentIndex: Int,
        queuedTrackIds: Set<String>,
    ) {
        val now = System.currentTimeMillis()
        val entities = queue.mapIndexed { index, track ->
            PersistedQueueItemEntity(
                userId = userId,
                position = index,
                trackId = track.id,
                trackSnapshotJson = track.toSnapshotJson(json),
                updatedAt = now,
                isUserQueued = track.id in queuedTrackIds && index > currentIndex,
            )
        }
        libraryDao.replacePersistedQueue(userId, entities)
    }

    private suspend fun applyAutoEqualizer(
        repo: SettingsRepository,
        target: EqualizerSettings,
    ) {
        val sanitized = target.sanitized()
        when {
            sanitized.preset == EqualizerPreset.CUSTOM -> {
                sanitized.bandGainsDb.forEachIndexed { index, gainDb ->
                    repo.setEqualizerBandGain(index, gainDb)
                }
                repo.setBassBoostDb(sanitized.bassBoostDb)
                if (!sanitized.enabled) {
                    repo.setEqualizerEnabled(false)
                }
            }
            sanitized.preset == EqualizerPreset.FLAT && !sanitized.enabled -> {
                repo.resetEqualizer()
            }
            else -> {
                repo.selectEqualizerPreset(sanitized.preset)
                if (!sanitized.enabled) {
                    repo.setEqualizerEnabled(false)
                }
            }
        }
    }

    private suspend fun buildRestoreQueueWithMetadata(
        userId: String,
        savedTrackId: String?,
    ): List<RestoredQueueEntry> {
        if (savedTrackId.isNullOrBlank()) return emptyList()
        val persistedEntities = runCatching {
            libraryDao.getPersistedQueue(userId)
        }.getOrDefault(emptyList())
        val persistedEntries = if (persistedEntities.isNotEmpty()) {
            persistedEntities.mapNotNull { entity ->
                runCatching { entity.trackSnapshotJson.toTrack(json) }
                    .getOrNull()
                    ?.let { track -> RestoredQueueEntry(track = track, isUserQueued = entity.isUserQueued) }
            }
        } else {
            runCatching {
                libraryRepository.getPersistedQueue(userId)
            }.getOrDefault(emptyList()).map { track ->
                RestoredQueueEntry(track = track, isUserQueued = false)
            }
        }
        if (persistedEntries.isNotEmpty()) {
            if (persistedEntries.any { it.track.id == savedTrackId }) {
                return persistedEntries
            }
            val savedInHistory = libraryDao.observeHistory(userId).first()
                .firstOrNull { it.trackId == savedTrackId }
                ?.let { entity -> runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }
            val fallbackTrack = savedInHistory ?: findTrackInLocalSources(userId, savedTrackId)
            return if (fallbackTrack != null) {
                listOf(RestoredQueueEntry(fallbackTrack, isUserQueued = false)) + persistedEntries
            } else {
                persistedEntries
            }
        }
        val historyTracks = libraryDao.observeHistory(userId).first()
            .mapNotNull { entity -> runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }
        if (historyTracks.any { it.id == savedTrackId }) {
            return historyTracks.map { RestoredQueueEntry(it, isUserQueued = false) }
        }
        val fallbackTrack = findTrackInLocalSources(userId, savedTrackId) ?: return emptyList()
        return (listOf(fallbackTrack) + historyTracks).map { RestoredQueueEntry(it, isUserQueued = false) }
    }

    private suspend fun findTrackInLocalSources(userId: String, trackId: String): Track? {
        libraryDao.observeLikedTracks(userId).first()
            .firstOrNull { it.trackId == trackId }
            ?.let { entity -> return runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }

        downloadOwnershipDao.observeUserDownloads(userId).first()
            .firstOrNull { it.trackId == trackId }
            ?.let { entity -> return runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }

        libraryDao.observePlaylists(userId).first().forEach { playlistEntity ->
            val tracks = runCatching { playlistEntity.tracksJson.toTrackList(json) }.getOrDefault(emptyList())
            tracks.firstOrNull { it.id == trackId }?.let { return it }
        }
        return null
    }

    private suspend fun ensureConnected(): Player {
        activeConnectedPlayerOrNull()?.let { return it }
        val connector = mediaControllerConnector ?: playerConnector
        val connected = connector()
        connected.addListener(playerListener)
        activePlayer = connected
        return connected
    }

    private fun activeConnectedPlayerOrNull(): Player? {
        val player = activePlayer ?: return null
        if (player is MediaController && !player.isConnected) {
            detachStalePlayer(player)
            return null
        }
        return player
    }

    private fun detachStalePlayer(player: Player) {
        runCatching { player.removeListener(playerListener) }
        if (player is MediaController) {
            runCatching { player.release() }
        }
        if (activePlayer === player) {
            activePlayer = null
        }
    }

    internal fun onControllerDisconnected(controller: MediaController) {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                stopPositionTicker()
                if (activePlayer === controller) {
                    runCatching { controller.removeListener(playerListener) }
                    activePlayer = null
                    _playbackState.value = _playbackState.value.copy(
                        isPlaying = false,
                        isBuffering = false,
                    )
                }
                runCatching { controller.release() }
            }
        }
    }

    private fun syncStateFromPlayer(errorMessage: String? = null) {
        val player = activePlayer ?: return
        reconcileQueueWithPlayerTimelineLocked(player)
        val previous = _playbackState.value
        val candidateMediaId = player.currentMediaItem?.mediaId
        val candidateTrackId = candidateMediaId ?: activeQueue.getOrNull(player.currentMediaItemIndex)?.id
        val previousDuration = if (candidateTrackId != null && candidateTrackId == previous.currentTrack?.id) {
            previous.durationMs
        } else {
            0L
        }

        val mapped = PlaybackStateMapper.mapToPlaybackState(
            queue = activeQueue,
            currentMediaId = candidateMediaId,
            currentMediaItemIndex = player.currentMediaItemIndex,
            isPlaying = player.isPlaying,
            playbackState = player.playbackState,
            currentPositionMs = player.currentPosition,
            durationMs = player.duration,
            shuffleEnabled = activeShuffleMode != ShuffleMode.OFF,
            repeatMode = player.repeatMode,
            sleepTimer = previous.sleepTimer,
            errorMessage = errorMessage ?: if (player.playerError == null) null else previous.errorMessage,
            previousDurationMs = previousDuration,
        )
        if (!isQueueRebuilding && !isRestoring) {
            QueueMutationCoordinator.pruneConsumedUserQueuedIds(
                activeQueue = activeQueue,
                currentIndex = mapped.currentIndex,
                userQueuedTrackIds = userQueuedTrackIds,
            )
        }
        _playbackState.value = mapped.copy(
            shuffleMode = activeShuffleMode,
            upNextTuning = activeUpNextTuning,
            recommendationSummary = previous.recommendationSummary
                ?: buildRecommendationSummary(sessionAnchorTrack ?: mapped.currentTrack, activeShuffleMode),
            smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
            userQueuedTrackIds = userQueuedTrackIds.toSet(),
            autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
        )
    }

    private fun reconcileQueueWithPlayerTimelineLocked(player: Player) {
        if (isQueueRebuilding || isRestoring) return
        val itemCount = player.mediaItemCount
        if (itemCount <= 0) return
        val mismatch = activeQueue.size != itemCount ||
            activeQueue.indices.any { idx -> activeQueue[idx].id != player.getMediaItemAt(idx).mediaId }
        if (!mismatch) return

        val existingById = activeQueue.associateBy { it.id }
        val reconstructed = ArrayList<Track>(itemCount)
        for (idx in 0 until itemCount) {
            val item = runCatching { player.getMediaItemAt(idx) }.getOrNull() ?: continue
            val track = existingById[item.mediaId] ?: item.toDomainTrackOrNull() ?: continue
            reconstructed += track
        }
        if (reconstructed.isNotEmpty()) {
            activeQueue = reconstructed
        }
    }

    private fun startPositionTicker() {
        progressJob?.cancel()
        progressJob = scope.launch(mainDispatcher) {
            var sinceLastSaveMs = 0L
            while (isActive) {
                delay(POSITION_TICK_INTERVAL_MS)
                val player = activePlayer ?: break
                if (!player.isPlaying) break
                val pos = player.currentPosition.coerceAtLeast(0L)
                val currentState = _playbackState.value
                val updatedDuration = player.duration.takeIf { it > 0L } ?: currentState.durationMs
                _playbackState.value = currentState.copy(
                    positionMs = pos,
                    durationMs = updatedDuration,
                )
                val activeTrack = currentState.currentTrack
                if (activeTrack != null && activeTrack.id == trackedTrack?.id) {
                    trackedAccumulatedPlayMs += POSITION_TICK_INTERVAL_MS
                    if (!trackedFeedbackSubmitted &&
                        trackedAccumulatedPlayMs >= SpotifyStyleTrackRecommender.POSITIVE_LISTEN_THRESHOLD_MS
                    ) {
                        trackedFeedbackSubmitted = true
                        val outcome = recommender.recordPlaybackOutcome(
                            track = activeTrack,
                            playedDurationMs = trackedAccumulatedPlayMs,
                            wasManualSkip = false,
                        )
                        persistOutcomeAsync(
                            track = activeTrack,
                            playedDurationMs = trackedAccumulatedPlayMs,
                            isPositivePlay = outcome.isPositivePlay,
                            isEarlySkip = outcome.isEarlySkip,
                        )
                        if (outcome.isPositivePlay) {
                            nextTrackPreResolver.preCacheLyricsInBackground(
                                track = activeTrack,
                                isOfflineMode = isOfflineModeCurrentlyEnabled(),
                            )
                        }
                    }
                }
                val remainingMs = updatedDuration - pos
                if (updatedDuration > 0L && remainingMs in 1L..NEXT_TRACK_PRERESOLVE_WINDOW_MS) {
                    maybePreresolveNextTrackLocked(
                        currentTrackId = activeTrack?.id,
                        nextTrack = resolveNextUpcomingTrackLocked(player),
                    )
                }
                sinceLastSaveMs += POSITION_TICK_INTERVAL_MS
                if (sinceLastSaveMs >= SNAPSHOT_SAVE_INTERVAL_MS) {
                    sinceLastSaveMs = 0L
                    saveCurrentSnapshotAsync(overridePositionMs = pos, forceRemoteSync = false)
                }
            }
        }
    }

    private fun stopPositionTicker() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun recordHistoryAsync(track: Track) {
        val uid = activeUserId ?: authRepository.currentUser.value?.uid ?: return
        scope.launch {
            runCatching { libraryRepository.recordHistory(uid, track) }
        }
    }

    private fun persistClearedSnapshotAsync(
        shuffleEnabled: Boolean,
        repeatMode: RepeatMode,
    ) {
        val uid = activeUserId ?: authRepository.currentUser.value?.uid ?: return
        scope.launch {
            runCatching {
                snapshotMutex.withLock {
                    preferencesDataSource.savePlaybackSnapshot(
                        userId = uid,
                        trackId = null,
                        positionMs = 0L,
                        shuffleEnabled = shuffleEnabled,
                        repeatMode = repeatMode,
                    )
                    libraryRepository.clearPersistedQueue(uid)
                }
            }
        }
    }

    private fun saveCurrentSnapshotAsync(
        overridePositionMs: Long? = null,
        forceRemoteSync: Boolean = false,
        persistQueue: Boolean = false,
    ) {
        if (isQueueRebuilding || isRestoring) return
        val uid = activeUserId ?: authRepository.currentUser.value?.uid ?: return
        val fallbackTrackId = _playbackState.value.currentTrack?.id ?: return
        val capturedPosition = (overridePositionMs ?: activePlayer?.currentPosition ?: _playbackState.value.positionMs)
            .coerceAtLeast(0L)
        scope.launch {
            runCatching {
                var pendingRemoteSession: RemotePlaybackSession? = null
                snapshotMutex.withLock {
                    if (isQueueRebuilding || isRestoring) return@withLock
                    val latestState = _playbackState.value
                    val latestTrackId = latestState.currentTrack?.id ?: fallbackTrackId
                    val latestPosition = if (overridePositionMs != null && latestTrackId == fallbackTrackId) {
                        capturedPosition
                    } else {
                        latestState.positionMs.coerceAtLeast(0L)
                    }
                    preferencesDataSource.savePlaybackSnapshot(
                        userId = uid,
                        trackId = latestTrackId,
                        positionMs = latestPosition,
                        shuffleEnabled = latestState.shuffleEnabled,
                        repeatMode = latestState.repeatMode,
                    )
                    if (persistQueue) {
                        val queueToPersist = latestState.queue.take(MAX_PERSISTED_QUEUE_SIZE)
                        if (queueToPersist.isNotEmpty()) {
                            persistQueueWithUserQueuedFlags(
                                userId = uid,
                                queue = queueToPersist,
                                currentIndex = latestState.currentIndex,
                                queuedTrackIds = latestState.userQueuedTrackIds,
                            )
                        } else {
                            libraryDao.clearPersistedQueue(uid)
                            libraryRepository.clearPersistedQueue(uid)
                        }
                    }
                    val latestTrack = latestState.currentTrack
                    if (
                        latestTrack != null &&
                        !latestTrack.isLocalDeviceTrack &&
                        !isOfflineModeCurrentlyEnabled() &&
                        resolveCrossDeviceResumeEnabled()
                    ) {
                        val now = System.currentTimeMillis()
                        val trackChanged = lastRemoteSessionTrackId != latestTrack.id
                        val throttleElapsed = now - lastRemoteSessionSyncMs >= REMOTE_SESSION_SYNC_INTERVAL_MS
                        if (trackChanged || throttleElapsed || forceRemoteSync) {
                            lastRemoteSessionTrackId = latestTrack.id
                            lastRemoteSessionSyncMs = now
                            pendingRemoteSession = RemotePlaybackSession(
                                track = latestTrack,
                                positionMs = latestPosition,
                                updatedAtMs = now,
                                deviceName = localDeviceName,
                            )
                        }
                    }
                }
                val sessionToWrite = pendingRemoteSession
                if (sessionToWrite != null) {
                    remoteSyncMutex.withLock {
                        withContext(Dispatchers.IO) {
                            libraryRepository.saveRemotePlaybackSession(
                                userId = uid,
                                session = sessionToWrite,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun startTrackingTrack(track: Track?) {
        trackedTrack = track
        trackedAccumulatedPlayMs = 0L
        trackedFeedbackSubmitted = false
        lastCommandWasManualNext = false
        if (track != null) {
            recommender.recordTrackImpression(track)
        }
    }

    private fun flushTrackedOutcome(
        track: Track,
        playedDurationMs: Long,
        wasManualSkip: Boolean,
    ) {
        if (trackedFeedbackSubmitted) return
        trackedFeedbackSubmitted = true
        val outcome = recommender.recordPlaybackOutcome(
            track = track,
            playedDurationMs = playedDurationMs,
            wasManualSkip = wasManualSkip,
        )
        persistOutcomeAsync(
            track = track,
            playedDurationMs = playedDurationMs,
            isPositivePlay = outcome.isPositivePlay,
            isEarlySkip = outcome.isEarlySkip,
        )
        if (outcome.isPositivePlay) {
            nextTrackPreResolver.preCacheLyricsInBackground(
                track = track,
                isOfflineMode = isOfflineModeCurrentlyEnabled(),
            )
        }
    }

    private fun persistOutcomeAsync(
        track: Track,
        playedDurationMs: Long,
        isPositivePlay: Boolean,
        isEarlySkip: Boolean,
    ) {
        if (!isPositivePlay && !isEarlySkip) return
        val uid = activeUserId ?: authRepository.currentUser.value?.uid ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                libraryRepository.recordTrackOutcome(
                    userId = uid,
                    track = track,
                    playedDurationMs = playedDurationMs,
                    isPositivePlay = isPositivePlay,
                    isEarlySkip = isEarlySkip,
                )
            }
        }
    }

    private fun isAutoplayCurrentlyEnabled(): Boolean =
        (settingsRepository?.settings as? StateFlow<com.mood.app.domain.model.UserSettings>)
            ?.value
            ?.autoplayEnabled
            ?: autoplayEnabled

    private fun isOfflineModeCurrentlyEnabled(): Boolean =
        (settingsRepository?.settings as? StateFlow<com.mood.app.domain.model.UserSettings>)
            ?.value
            ?.offlineModeEnabled
            ?: offlineModeEnabled

    private suspend fun resolveOfflineModeEnabled(): Boolean {
        val repo = settingsRepository ?: return offlineModeEnabled
        val live = runCatching {
            withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) { repo.settings.first().offlineModeEnabled }
        }.getOrNull()
        if (live != null) {
            offlineModeEnabled = live
            return live
        }
        return offlineModeEnabled
    }

    private fun isTrackPlayableOffline(track: Track): Boolean =
        track.isLocalDeviceTrack || downloadTracker?.isTrackDownloaded(track.id) == true

    private suspend fun resolveCrossDeviceResumeEnabled(): Boolean {
        val repo = settingsRepository ?: return crossDeviceResumeEnabled
        val live = runCatching {
            withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) { repo.settings.first().crossDeviceResumeEnabled }
        }.getOrNull()
        if (live != null) {
            crossDeviceResumeEnabled = live
            return live
        }
        return crossDeviceResumeEnabled
    }

    private fun shouldAutoRecommendLocked(allowManualRepeatOneOverride: Boolean = false): Boolean {
        if (musicRepository == null || !isAutoplayCurrentlyEnabled() || isOfflineModeCurrentlyEnabled()) {
            return false
        }
        if (isQueueRebuilding || isRestoring) return false
        if (_playbackState.value.sleepTimer is SleepTimerState.EndOfTrack) return false
        val queue = activeQueue
        if (queue.isEmpty()) return false
        val repeatMode = _playbackState.value.repeatMode
        if (repeatMode == RepeatMode.ONE && !allowManualRepeatOneOverride) return false
        if (repeatMode == RepeatMode.ALL && queue.size > 1) return false
        return true
    }

    private fun remainingTracksInQueue(player: Player): Int {
        val queue = activeQueue
        if (queue.isEmpty()) return Int.MAX_VALUE
        val index = player.currentMediaItemIndex.takeIf { it in queue.indices }
            ?: _playbackState.value.currentIndex
        if (index !in queue.indices) return Int.MAX_VALUE
        return (queue.lastIndex - index).coerceAtLeast(0)
    }

    private fun maybePrefetchRecommendationsLocked(player: Player) {
        if (!shouldAutoRecommendLocked()) return
        if (remainingTracksInQueue(player) > PREFETCH_REMAINING_THRESHOLD) return
        val seedTrack = _playbackState.value.currentTrack ?: activeQueue.lastOrNull() ?: return
        val expectedEpoch = sessionEpoch
        val expectedUserId = activeUserId ?: authRepository.currentUser.value?.uid
        val deferred = getOrCreateRecommendationDeferredLocked(
            expectedEpoch = expectedEpoch,
            seedTrack = seedTrack,
            queueSnapshot = activeQueue.toList(),
            userId = expectedUserId,
        )
        scope.launch(mainDispatcher) {
            val recommended = deferred.await()
            if (recommended.isEmpty()) return@launch
            commandMutex.withLock {
                if (sessionEpoch != expectedEpoch || activeUserId != expectedUserId) return@withLock
                val connectedPlayer = activeConnectedPlayerOrNull() ?: return@withLock
                appendRecommendedTracksLocked(
                    player = connectedPlayer,
                    newTracks = recommended,
                    autoAdvance = false,
                )
            }
        }
    }

    private suspend fun rerankAutoAppendedTailOnSkipLocked(player: Player) {
        val currentTrack = _playbackState.value.currentTrack ?: return
        val playedBeforeSkip = trackedAccumulatedPlayMs
        if (trackedTrack?.id == currentTrack.id) {
            flushTrackedOutcome(
                track = currentTrack,
                playedDurationMs = playedBeforeSkip,
                wasManualSkip = true,
            )
        }
        val currentIndex = _playbackState.value.currentIndex
        val uid = activeUserId ?: authRepository.currentUser.value?.uid
        val updatedQueue = autoplayCoordinator.rerankAutoAppendedTail(
            currentTrack = currentTrack,
            sessionAnchorTrack = sessionAnchorTrack,
            activeQueue = activeQueue,
            currentIndex = currentIndex,
            autoAppendedTrackIds = autoAppendedTrackIds,
            userId = uid,
            upNextTuning = activeUpNextTuning,
        )
        if (updatedQueue != null) {
            replaceQueueTailLocked(player, currentIndex, updatedQueue)
            _playbackState.value = _playbackState.value.copy(
                queue = updatedQueue,
                userQueuedTrackIds = userQueuedTrackIds.toSet(),
                autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
            )
        }

        // True Skip-Pivot Replacement: after >= 2 consecutive early skips, don't just reshuffle
        // the same boring auto-appended batch — fetch a fresh pivot wave in the background and
        // replace the upcoming auto-appended tail while keeping any user-pinned "Play Next" items.
        if (recommender.isSkipPivotActive() && shouldAutoRecommendLocked()) {
            val staleAutoCount = activeQueue
                .drop(currentIndex + 1)
                .count { it.id in autoAppendedTrackIds }
            if (staleAutoCount > 0) {
                val expectedEpoch = sessionEpoch
                val expectedUserId = uid
                val pivotSeed = activeQueue.getOrNull(currentIndex + 1) ?: currentTrack
                val deferred = getOrCreateRecommendationDeferredLocked(
                    expectedEpoch = expectedEpoch,
                    seedTrack = pivotSeed,
                    queueSnapshot = activeQueue.toList(),
                    userId = expectedUserId,
                    forceRefresh = true,
                )
                scope.launch(mainDispatcher) {
                    val freshPivot = deferred.await()
                    if (freshPivot.isEmpty()) return@launch
                    commandMutex.withLock {
                        if (sessionEpoch != expectedEpoch || activeUserId != expectedUserId) return@withLock
                        val connectedPlayer = activeConnectedPlayerOrNull() ?: return@withLock
                        val liveIndex = connectedPlayer.currentMediaItemIndex
                            .takeIf { it in activeQueue.indices }
                            ?: _playbackState.value.currentIndex
                        if (liveIndex !in activeQueue.indices) return@withLock
                        val prefix = activeQueue.take(liveIndex + 1)
                        val pinnedTail = activeQueue.drop(liveIndex + 1).filter { it.id !in autoAppendedTrackIds }
                        val preservedIds = (prefix + pinnedTail).mapTo(HashSet()) { it.id }
                        val replacementAuto = freshPivot.filter { it.id !in preservedIds }
                        if (replacementAuto.isEmpty()) return@withLock
                        activeQueue.drop(liveIndex + 1)
                            .filter { it.id in autoAppendedTrackIds }
                            .forEach { autoAppendedTrackIds.remove(it.id) }
                        replacementAuto.forEach { autoAppendedTrackIds += it.id }
                        val pivotedQueue = prefix + pinnedTail + replacementAuto
                        replaceQueueTailLocked(connectedPlayer, liveIndex, pivotedQueue)
                        _playbackState.value = _playbackState.value.copy(
                            queue = pivotedQueue,
                            userQueuedTrackIds = userQueuedTrackIds.toSet(),
                            autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
                        )
                        saveCurrentSnapshotAsync(persistQueue = true)
                    }
                }
            }
        }
    }

    private suspend fun advanceWithRecommendations(wasManualSkip: Boolean) {
        var expectedEpoch = 0L
        var expectedUserId: String? = null
        var startTrackId: String? = null
        var deferred: Deferred<List<Track>>? = null

        commandMutex.withLock {
            val player = activeConnectedPlayerOrNull() ?: return@withLock
            val currentIndex = player.currentMediaItemIndex.takeIf { it in activeQueue.indices }
                ?: _playbackState.value.currentIndex
            if (player.hasNextMediaItem()) {
                player.seekToNext()
                return@withLock
            }
            if (currentIndex >= 0 && currentIndex + 1 in activeQueue.indices) {
                advanceToQueueIndexLocked(player = player, targetIndex = currentIndex + 1)
                return@withLock
            }
            if (!shouldAutoRecommendLocked(allowManualRepeatOneOverride = wasManualSkip)) {
                return@withLock
            }
            val currentOrSeed = _playbackState.value.currentTrack ?: activeQueue.lastOrNull() ?: return@withLock
            val playedBeforeCommand = trackedAccumulatedPlayMs
            if (trackedTrack?.id == currentOrSeed.id) {
                val effectiveDuration = if (wasManualSkip) {
                    playedBeforeCommand
                } else {
                    maxOf(
                        playedBeforeCommand,
                        _playbackState.value.durationMs.takeIf { it > 0L }
                            ?: SpotifyStyleTrackRecommender.POSITIVE_LISTEN_THRESHOLD_MS,
                    )
                }
                flushTrackedOutcome(
                    track = currentOrSeed,
                    playedDurationMs = effectiveDuration,
                    wasManualSkip = wasManualSkip,
                )
            }

            expectedEpoch = sessionEpoch
            expectedUserId = activeUserId ?: authRepository.currentUser.value?.uid
            startTrackId = currentOrSeed.id
            val seedTrack = currentOrSeed
            deferred = getOrCreateRecommendationDeferredLocked(
                expectedEpoch = expectedEpoch,
                seedTrack = seedTrack,
                queueSnapshot = activeQueue.toList(),
                userId = expectedUserId,
            )
        }

        val preparingNoticeJob = if (wasManualSkip) {
            scope.launch(mainDispatcher) {
                delay(PREPARING_NEXT_FEEDBACK_DELAY_MS)
                if (sessionEpoch == expectedEpoch) {
                    _playbackState.value = _playbackState.value.copy(isPreparingNextTrack = true)
                }
            }
        } else {
            null
        }

        val recommended = try {
            deferred?.await().orEmpty()
        } finally {
            preparingNoticeJob?.cancel()
            if (_playbackState.value.isPreparingNextTrack) {
                _playbackState.value = _playbackState.value.copy(isPreparingNextTrack = false)
            }
        }

        if (recommended.isEmpty()) {
            if (wasManualSkip) {
                commandMutex.withLock {
                    if (sessionEpoch == expectedEpoch) {
                        _playbackState.value = _playbackState.value.copy(
                            isPreparingNextTrack = false,
                            errorMessage = NEXT_TRACK_UNAVAILABLE_ERROR,
                        )
                    }
                }
            }
            return
        }

        commandMutex.withLock {
            if (sessionEpoch != expectedEpoch || activeUserId != expectedUserId) return@withLock
            val player = activeConnectedPlayerOrNull() ?: return@withLock
            val liveTrackId = _playbackState.value.currentTrack?.id ?: activeQueue.lastOrNull()?.id
            if (startTrackId != null && liveTrackId != startTrackId) return@withLock
            val currentIndex = _playbackState.value.currentIndex
            val hasNextLinearTrack = currentIndex >= 0 && currentIndex + 1 in activeQueue.indices
            if (hasNextLinearTrack) {
                advanceToQueueIndexLocked(player = player, targetIndex = currentIndex + 1)
            } else {
                appendRecommendedTracksLocked(
                    player = player,
                    newTracks = recommended,
                    autoAdvance = true,
                )
            }
        }
    }

    private fun getOrCreateRecommendationDeferredLocked(
        expectedEpoch: Long,
        seedTrack: Track,
        queueSnapshot: List<Track>,
        userId: String?,
        forceRefresh: Boolean = false,
    ): Deferred<List<Track>> = autoplayCoordinator.getOrCreateRecommendationDeferred(
        expectedEpoch = expectedEpoch,
        seedTrack = seedTrack,
        anchorSnapshot = sessionAnchorTrack,
        queueSnapshot = queueSnapshot,
        userId = userId,
        forceRefresh = forceRefresh,
        upNextTuning = activeUpNextTuning,
    )

    internal fun selectCompatibleTasteSeeds(
        seedTrack: Track,
        likedTracks: List<Track>,
        persistedAffinities: List<TrackAffinity>,
        maxSeeds: Int = MAX_TASTE_SEEDS,
    ): List<Track> = autoplayCoordinator.selectCompatibleTasteSeeds(
        seedTrack = seedTrack,
        likedTracks = likedTracks,
        persistedAffinities = persistedAffinities,
        maxSeeds = maxSeeds,
    )

    private fun appendRecommendedTracksLocked(
        player: Player,
        newTracks: List<Track>,
        autoAdvance: Boolean,
    ) {
        val dedupedNewTracks = QueueMutationCoordinator.deduplicateTracksForAppend(
            activeQueue = activeQueue,
            newTracks = newTracks,
        )
        if (dedupedNewTracks.isEmpty()) return

        val insertStartIndex = activeQueue.size
        // Append write path on purpose: extend activeQueue + Media3 timeline directly
        // without resetting session seed or interrupting the active playing item.
        dedupedNewTracks.forEach { autoAppendedTrackIds += it.id }
        activeQueue = activeQueue + dedupedNewTracks
        autoplayCoordinator.clearInFlightReference()

        withQueueRebuildGuard {
            player.addMediaItems(dedupedNewTracks.map { it.toMediaItem() })
        }

        val currentState = _playbackState.value
        val anchor = sessionAnchorTrack ?: currentState.currentTrack
        _playbackState.value = currentState.copy(
            queue = activeQueue,
            recommendationSummary = buildRecommendationSummary(anchor, activeShuffleMode),
            smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
            userQueuedTrackIds = userQueuedTrackIds.toSet(),
            autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
        )
        saveCurrentSnapshotAsync(persistQueue = true)

        if (autoAdvance) {
            advanceToQueueIndexLocked(player = player, targetIndex = insertStartIndex)
        } else if (audioStreamResolver?.currentEffectiveQuality() != com.mood.app.domain.model.AudioQualityPreference.DATA_SAVER) {
            // Proactively warm the audio stream URL for the very next Autoplay track on Wi-Fi/HIGH
            // so manual Next taps start almost instantaneously without wasting cellular data.
            maybePreresolveNextTrackLocked(
                currentTrackId = currentState.currentTrack?.id,
                nextTrack = resolveNextUpcomingTrackLocked(player),
            )
        }
    }

    private fun launchSmartWeaveIfNeededLocked(
        expectedEpoch: Long,
        expectedUserId: String?,
    ) {
        if (musicRepository == null || isOfflineModeCurrentlyEnabled()) return
        val seedTrack = sessionAnchorTrack ?: _playbackState.value.currentTrack ?: return
        val deferred = getOrCreateRecommendationDeferredLocked(
            expectedEpoch = expectedEpoch,
            seedTrack = seedTrack,
            queueSnapshot = activeQueue.toList(),
            userId = expectedUserId,
            forceRefresh = true,
        )
        scope.launch(mainDispatcher) {
            val freshRecs = deferred.await()
            if (freshRecs.isEmpty()) return@launch
            commandMutex.withLock {
                if (sessionEpoch != expectedEpoch ||
                    activeUserId != expectedUserId ||
                    activeShuffleMode != ShuffleMode.SMART
                ) {
                    return@withLock
                }
                val player = activeConnectedPlayerOrNull() ?: return@withLock
                weaveSmartRecommendationsLocked(player, freshRecs, sessionAnchorTrack ?: seedTrack)
            }
        }
    }

    private fun weaveSmartRecommendationsLocked(
        player: Player,
        recommendations: List<Track>,
        anchor: Track?,
    ) {
        val currentIndex = player.currentMediaItemIndex.takeIf { it in activeQueue.indices }
            ?: _playbackState.value.currentIndex
        if (currentIndex !in activeQueue.indices) return

        val prefix = activeQueue.take(currentIndex + 1)
        val upcoming = activeQueue.drop(currentIndex + 1)
        val pinnedUserQueue = upcoming.takeWhile { it.id in userQueuedTrackIds }
        val baseUpcoming = SmartShuffleEngine.stripSmartInjections(
            upcoming = upcoming.drop(pinnedUserQueue.size),
            injectedIds = smartInjectedTrackIds,
        )
        val preservedPrefix = prefix + pinnedUserQueue
        val (wovenRest, injectedIds) = SmartShuffleEngine.weaveSmartRecommendations(
            baseUpcoming = baseUpcoming,
            recommendations = recommendations,
            existingTrackIds = preservedPrefix.map { it.id }.toSet(),
            anchorArtist = (pinnedUserQueue.lastOrNull() ?: activeQueue[currentIndex]).artistName,
            existingTracks = preservedPrefix,
        )
        if (injectedIds.isEmpty()) return

        autoAppendedTrackIds -= smartInjectedTrackIds
        smartInjectedTrackIds.clear()
        smartInjectedTrackIds += injectedIds
        autoAppendedTrackIds += injectedIds
        autoplayCoordinator.clearInFlightReference()

        val updatedQueue = prefix + pinnedUserQueue + wovenRest
        replaceQueueTailLocked(player, currentIndex, updatedQueue)
        _playbackState.value = _playbackState.value.copy(
            queue = updatedQueue,
            recommendationSummary = buildRecommendationSummary(anchor ?: activeQueue[currentIndex], activeShuffleMode),
            smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
            userQueuedTrackIds = userQueuedTrackIds.toSet(),
            autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
        )
        saveCurrentSnapshotAsync(persistQueue = true)
    }

    private fun replaceQueueTailLocked(
        player: Player?,
        currentIndex: Int,
        updatedQueue: List<Track>,
    ) {
        val oldSize = activeQueue.size
        activeQueue = updatedQueue
        QueueMutationCoordinator.replaceQueueTail(
            player = player,
            oldQueueSize = oldSize,
            currentIndex = currentIndex,
            updatedQueue = updatedQueue,
            withRebuildGuard = ::withQueueRebuildGuard,
        )
    }

    private fun buildRecommendationSummary(anchor: Track?, mode: ShuffleMode): String? =
        autoplayCoordinator.buildRecommendationSummary(anchor, mode)

    private fun resolveNextUpcomingTrackLocked(player: Player?): Track? {
        val currentIndex = player?.currentMediaItemIndex?.takeIf { it in activeQueue.indices }
            ?: _playbackState.value.currentIndex
        return nextTrackPreResolver.resolveNextUpcomingTrack(
            queue = activeQueue,
            currentIndex = currentIndex,
            repeatMode = _playbackState.value.repeatMode,
        )
    }

    private fun maybePreresolveNextTrackLocked(
        currentTrackId: String?,
        nextTrack: Track?,
    ) {
        nextTrackPreResolver.maybePreresolveNextTrack(
            currentTrackId = currentTrackId,
            nextTrack = nextTrack,
            isOfflineMode = isOfflineModeCurrentlyEnabled(),
            isPlayableOffline = ::isTrackPlayableOffline,
        )
    }

    private fun advanceToQueueIndexLocked(
        player: Player,
        targetIndex: Int,
    ) {
        val nextTrack = activeQueue.getOrNull(targetIndex) ?: return
        startTrackingTrack(nextTrack)
        player.seekTo(targetIndex, 0L)
        if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            player.prepare()
        }
        player.play()
        QueueMutationCoordinator.pruneConsumedUserQueuedIds(
            activeQueue = activeQueue,
            currentIndex = targetIndex,
            userQueuedTrackIds = userQueuedTrackIds,
        )
        _playbackState.value = _playbackState.value.copy(
            queue = activeQueue,
            currentIndex = targetIndex,
            currentTrack = nextTrack,
            isPlaying = player.isPlaying,
            positionMs = 0L,
            durationMs = nextTrack.durationSec.coerceAtLeast(0) * 1000L,
            smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
            userQueuedTrackIds = userQueuedTrackIds.toSet(),
            autoAppendedTrackIds = autoAppendedTrackIds.toSet(),
            errorMessage = null,
        )
        if (player.isPlaying) {
            startPositionTicker()
        }
        recordHistoryAsync(nextTrack)
        saveCurrentSnapshotAsync(
            overridePositionMs = 0L,
            forceRemoteSync = true,
            persistQueue = true,
        )
    }

    companion object {
        private const val POSITION_TICK_INTERVAL_MS = 500L
        private const val SNAPSHOT_SAVE_INTERVAL_MS = 5_000L
        private const val MAX_PERSISTED_QUEUE_SIZE = 150
        private const val REMOTE_SESSION_SYNC_INTERVAL_MS = 30_000L
        private const val REMOTE_SESSION_FETCH_TIMEOUT_MS = 2_500L
        private const val SETTINGS_READ_TIMEOUT_MS = 500L
        private const val MAX_REMOTE_CLOCK_SKEW_FUTURE_MS = 5L * 60L * 1000L
        private const val PREFETCH_REMAINING_THRESHOLD = 1
        private const val PREPARING_NEXT_FEEDBACK_DELAY_MS = 1_000L
        private const val NEXT_TRACK_PRERESOLVE_WINDOW_MS = 15_000L
        private const val MAX_TASTE_SEEDS = 2
        private const val NEXT_TRACK_UNAVAILABLE_ERROR =
            "Tidak dapat memuat lagu berikutnya. Periksa koneksi internet."
        private const val OFFLINE_MODE_TRACK_UNAVAILABLE_ERROR =
            "Mode Offline aktif. Hanya lagu tersimpan atau musik lokal yang dapat diputar."

        @androidx.annotation.OptIn(UnstableApi::class)
        internal fun describePlaybackErrorCause(error: PlaybackException): String =
            PlaybackErrorFormatter.describeCause(error)

        @androidx.annotation.OptIn(UnstableApi::class)
        internal fun formatUserFriendlyPlaybackError(error: PlaybackException): String =
            PlaybackErrorFormatter.formatUserFriendlyMessage(error)

        private suspend fun connectMediaController(
            context: Context,
            onDisconnected: (MediaController) -> Unit,
        ): MediaController {
            val sessionToken = SessionToken(
                context,
                ComponentName(context, MoodPlaybackService::class.java),
            )
            val controllerListener = object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    onDisconnected(controller)
                }
            }
            val future: ListenableFuture<MediaController> =
                MediaController.Builder(context, sessionToken)
                    .setListener(controllerListener)
                    .buildAsync()
            val executor = ContextCompat.getMainExecutor(context)
            return suspendCancellableCoroutine { continuation ->
                future.addListener(
                    {
                        try {
                            continuation.resume(future.get())
                        } catch (e: ExecutionException) {
                            continuation.resumeWithException(e.cause ?: e)
                        } catch (t: Throwable) {
                            continuation.resumeWithException(t)
                        }
                    },
                    executor,
                )
                continuation.invokeOnCancellation {
                    MediaController.releaseFuture(future)
                }
            }
        }
    }
}
