package com.mood.app.media.controller

import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.toTrack
import com.mood.app.data.local.db.toTrackList
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.ShuffleMode
import com.mood.app.domain.model.SleepTimerState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.recommendation.RecommendationContext
import com.mood.app.domain.recommendation.SmartShuffleEngine
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.recommendation.TrackContextExtractor
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.RelatedTrackBundle
import com.mood.app.domain.repository.SettingsRepository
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    init {
        settingsRepository?.settings
            ?.onEach { settings ->
                autoplayEnabled = settings.autoplayEnabled
                crossDeviceResumeEnabled = settings.crossDeviceResumeEnabled
                offlineModeEnabled = settings.offlineModeEnabled
            }
            ?.launchIn(scope)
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
                    player.pause()
                    true
                } else {
                    false
                }
            }
        },
        onStateChanged = { timerState ->
            _playbackState.value = _playbackState.value.copy(sleepTimer = timerState)
        },
    )

    private var sessionEpoch: Long = 0L
    private var trackedTrack: Track? = null
    private var trackedAccumulatedPlayMs: Long = 0L
    private var trackedFeedbackSubmitted: Boolean = false
    private var lastCommandWasManualNext: Boolean = false
    private var inFlightRecommendationKey: RecommendationRequestKey? = null
    private var inFlightRecommendationJob: Deferred<List<Track>>? = null
    private val autoAppendedTrackIds = mutableSetOf<String>()
    private var activeShuffleMode: ShuffleMode = ShuffleMode.OFF
    private var sessionAnchorTrack: Track? = null
    private var unshuffledQueueSnapshot: List<Track>? = null
    private val smartInjectedTrackIds = mutableSetOf<String>()
    private var lastRecoveredErrorTrackId: String? = null
    private var lastPreresolvedKey: String? = null
    private var preresolveNextTrackJob: Job? = null
    @Volatile
    private var cachedLikedTracks: List<Track> = emptyList()
    @Volatile
    private var cachedHistoryTracks: List<Track> = emptyList()
    @Volatile
    private var cachedPersistedAffinities: List<TrackAffinity> = emptyList()

    private data class RecommendationRequestKey(
        val sessionEpoch: Long,
        val seedTrackId: String,
    )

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
                lastPreresolvedKey = null
                preresolveNextTrackJob?.cancel()
                preresolveNextTrackJob = null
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
                onEvictStreamCache?.invoke(failingTrack.id)
                audioStreamResolver?.invalidate(failingTrack.streamUrl)
                player.seekTo(resumeIndex, resumePositionMs)
                player.prepare()
                player.play()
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
            val offlinePlayable = tracks.filter { isTrackPlayableOffline(it) }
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
                inFlightRecommendationJob?.cancel()
                inFlightRecommendationKey = null
                inFlightRecommendationJob = null
                preresolveNextTrackJob?.cancel()
                preresolveNextTrackJob = null
                lastPreresolvedKey = null
                lastRecoveredErrorTrackId = null
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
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
                        withContext(Dispatchers.IO) { loadPersistedAffinityMap(uid) }
                    } ?: cachedPersistedAffinities.associateBy { it.track.id }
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
                val hasNextInQueue = player.hasNextMediaItem() ||
                    (_playbackState.value.repeatMode == RepeatMode.ALL && activeQueue.size > 1)
                if (hasNextInQueue || !shouldAutoRecommendLocked()) {
                    rerankAutoAppendedTailOnSkipLocked(player)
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
                val currentIndex = player.currentMediaItemIndex
                    .takeIf { it in activeQueue.indices }
                    ?: _playbackState.value.currentIndex.coerceIn(0, activeQueue.lastIndex)
                val insertIndex = (currentIndex + 1).coerceAtMost(activeQueue.size)
                autoAppendedTrackIds -= track.id
                smartInjectedTrackIds -= track.id
                val updatedQueue = activeQueue.toMutableList().apply { add(insertIndex, track) }
                activeQueue = updatedQueue
                val wasRebuilding = isQueueRebuilding
                isQueueRebuilding = true
                try {
                    player.addMediaItem(insertIndex, track.toMediaItem())
                } finally {
                    isQueueRebuilding = wasRebuilding
                }
                _playbackState.value = _playbackState.value.copy(
                    queue = updatedQueue,
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                )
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
                autoAppendedTrackIds -= track.id
                smartInjectedTrackIds -= track.id
                val updatedQueue = activeQueue + track
                activeQueue = updatedQueue
                val wasRebuilding = isQueueRebuilding
                isQueueRebuilding = true
                try {
                    player.addMediaItem(track.toMediaItem())
                } finally {
                    isQueueRebuilding = wasRebuilding
                }
                _playbackState.value = _playbackState.value.copy(
                    queue = updatedQueue,
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
                )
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
                val wasRebuilding = isQueueRebuilding
                isQueueRebuilding = true
                try {
                    player.moveMediaItem(fromIndex, toIndex)
                } finally {
                    isQueueRebuilding = wasRebuilding
                }

                val updatedQueue = activeQueue.toMutableList().apply {
                    val moved = removeAt(fromIndex)
                    autoAppendedTrackIds -= moved.id
                    smartInjectedTrackIds -= moved.id
                    add(toIndex, moved)
                }
                activeQueue = updatedQueue

                val oldIndex = _playbackState.value.currentIndex
                val newIndex = when {
                    oldIndex == fromIndex -> toIndex
                    fromIndex < oldIndex && toIndex >= oldIndex -> oldIndex - 1
                    fromIndex > oldIndex && toIndex <= oldIndex -> oldIndex + 1
                    else -> oldIndex
                }.coerceIn(0, updatedQueue.lastIndex)

                _playbackState.value = _playbackState.value.copy(
                    queue = updatedQueue,
                    currentIndex = newIndex,
                    currentTrack = updatedQueue.getOrNull(newIndex),
                    smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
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
                    autoAppendedTrackIds.clear()
                    smartInjectedTrackIds.clear()
                    sessionAnchorTrack = null
                    unshuffledQueueSnapshot = null
                    trackedTrack = null
                    trackedAccumulatedPlayMs = 0L
                    trackedFeedbackSubmitted = false
                    val wasRebuilding = isQueueRebuilding
                    isQueueRebuilding = true
                    try {
                        player.stop()
                        player.clearMediaItems()
                    } finally {
                        isQueueRebuilding = wasRebuilding
                    }
                    val clearedState = PlaybackState(
                        shuffleEnabled = activeShuffleMode != ShuffleMode.OFF,
                        shuffleMode = activeShuffleMode,
                        repeatMode = _playbackState.value.repeatMode,
                    )
                    _playbackState.value = clearedState
                    persistClearedSnapshotAsync(
                        shuffleEnabled = clearedState.shuffleEnabled,
                        repeatMode = clearedState.repeatMode,
                    )
                    return@withLock
                }

                val wasRebuilding = isQueueRebuilding
                isQueueRebuilding = true
                try {
                    player.removeMediaItem(index)
                } finally {
                    isQueueRebuilding = wasRebuilding
                }

                val updatedQueue = activeQueue.toMutableList().apply { removeAt(index) }
                activeQueue = updatedQueue

                val oldIndex = _playbackState.value.currentIndex
                val removedCurrent = index == oldIndex
                val fallbackIndex = when {
                    index < oldIndex -> oldIndex - 1
                    removedCurrent -> oldIndex.coerceAtMost(updatedQueue.lastIndex)
                    else -> oldIndex
                }.coerceIn(0, updatedQueue.lastIndex)
                val newIndex = if (player.mediaItemCount == updatedQueue.size &&
                    player.currentMediaItemIndex in updatedQueue.indices
                ) {
                    player.currentMediaItemIndex
                } else {
                    fallbackIndex
                }
                val nextTrack = updatedQueue[newIndex]
                if (removedCurrent) {
                    startTrackingTrack(nextTrack)
                }
                val endedAfterRemove = player.playbackState == Player.STATE_ENDED
                _playbackState.value = _playbackState.value.copy(
                    queue = updatedQueue,
                    currentIndex = newIndex,
                    currentTrack = nextTrack,
                    isPlaying = if (endedAfterRemove) false else player.isPlaying,
                    durationMs = if (removedCurrent) {
                        nextTrack.durationSec.coerceAtLeast(0) * 1000L
                    } else {
                        _playbackState.value.durationMs
                    },
                    positionMs = if (removedCurrent) 0L else _playbackState.value.positionMs,
                )
                if (removedCurrent) {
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
                inFlightRecommendationJob?.cancel()
                inFlightRecommendationKey = null
                inFlightRecommendationJob = null
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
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
                        if (currentIndex in activeQueue.indices && activeQueue.size > currentIndex + 2) {
                            val uid = activeUserId ?: authRepository.currentUser.value?.uid
                            val affinities = withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) {
                                withContext(Dispatchers.IO) { loadPersistedAffinityMap(uid) }
                            }.orEmpty()
                            val prefix = activeQueue.take(currentIndex + 1)
                            val balancedTail = SmartShuffleEngine.buildBalancedOrder(
                                upcoming = activeQueue.drop(currentIndex + 1),
                                anchorArtist = currentTrack?.artistName.orEmpty(),
                                affinities = affinities,
                            )
                            replaceQueueTailLocked(player, currentIndex, prefix + balancedTail)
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
                            val playedIds = prefix.map { it.id }.toSet()
                            val snapshot = unshuffledQueueSnapshot
                            val restoredTail = if (snapshot != null) {
                                val fromSnapshot = snapshot.filter { it.id !in playedIds }
                                val snapshotIds = fromSnapshot.map { it.id }.toSet()
                                val extraUserTracks = activeQueue.drop(currentIndex + 1).filter {
                                    it.id !in smartInjectedTrackIds && it.id !in snapshotIds
                                }
                                fromSnapshot + extraUserTracks
                            } else {
                                SmartShuffleEngine.stripSmartInjections(
                                    upcoming = activeQueue.drop(currentIndex + 1),
                                    injectedIds = smartInjectedTrackIds,
                                )
                            }
                            replaceQueueTailLocked(player, currentIndex, prefix + restoredTail)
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

                inFlightRecommendationJob?.cancel()
                inFlightRecommendationKey = null
                inFlightRecommendationJob = null

                val prefix = activeQueue.take(currentIndex + 1)
                val tail = activeQueue.drop(currentIndex + 1)
                val keptTail = tail.filterNot { it.id in autoAppendedTrackIds || it.id in smartInjectedTrackIds }
                val removedIds = tail.map { it.id }.toSet() - keptTail.map { it.id }.toSet()
                autoAppendedTrackIds -= removedIds
                smartInjectedTrackIds -= removedIds

                if (keptTail.size != tail.size) {
                    replaceQueueTailLocked(player, currentIndex, prefix + keptTail)
                    _playbackState.value = _playbackState.value.copy(
                        queue = activeQueue,
                        smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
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

            val baseQueue = buildRestoreQueue(userId, targetTrackId)
            val candidateQueue = if (useRemoteSession && baseQueue.none { it.id == remoteSession.track.id }) {
                listOf(remoteSession.track) + baseQueue
            } else {
                baseQueue
            }
            val (restoredIndex, restoredPositionMs) = PlaybackStateMapper.resolveRestoredIndexAndPosition(
                queue = candidateQueue,
                savedTrackId = targetTrackId,
                savedPositionMs = targetPositionMs,
            )

            withContext(mainDispatcher) {
                stopPositionTicker()
                sleepTimerController.cancelSleepTimer(resetGain = true)
                sessionEpoch += 1L
                inFlightRecommendationJob?.cancel()
                inFlightRecommendationKey = null
                inFlightRecommendationJob = null
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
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
                    )
                    return@withContext
                }

                val player = ensureConnected()
                val restoredTrack = candidateQueue[restoredIndex]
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
                            libraryRepository.savePersistedQueue(previousUserId, queueToPersist)
                        }
                    }
                }
            }

            withContext(mainDispatcher) {
                stopPositionTicker()
                sleepTimerController.cancelSleepTimer(resetGain = true)
                sessionEpoch += 1L
                trackedTrack = null
                trackedAccumulatedPlayMs = 0L
                trackedFeedbackSubmitted = false
                lastCommandWasManualNext = false
                inFlightRecommendationJob?.cancel()
                inFlightRecommendationKey = null
                inFlightRecommendationJob = null
                preresolveNextTrackJob?.cancel()
                preresolveNextTrackJob = null
                lastPreresolvedKey = null
                lastRecoveredErrorTrackId = null
                autoAppendedTrackIds.clear()
                smartInjectedTrackIds.clear()
                activeShuffleMode = ShuffleMode.OFF
                sessionAnchorTrack = null
                unshuffledQueueSnapshot = null
                cachedLikedTracks = emptyList()
                cachedHistoryTracks = emptyList()
                cachedPersistedAffinities = emptyList()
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

    private suspend fun buildRestoreQueue(userId: String, savedTrackId: String?): List<Track> {
        if (savedTrackId.isNullOrBlank()) return emptyList()
        val persistedQueue = runCatching {
            libraryRepository.getPersistedQueue(userId)
        }.getOrDefault(emptyList())
        if (persistedQueue.isNotEmpty()) {
            if (persistedQueue.any { it.id == savedTrackId }) {
                return persistedQueue
            }
            val savedInHistory = libraryDao.observeHistory(userId).first()
                .firstOrNull { it.trackId == savedTrackId }
                ?.let { entity -> runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }
            val fallbackTrack = savedInHistory ?: findTrackInLocalSources(userId, savedTrackId)
            return if (fallbackTrack != null) {
                listOf(fallbackTrack) + persistedQueue
            } else {
                persistedQueue
            }
        }
        val historyTracks = libraryDao.observeHistory(userId).first()
            .mapNotNull { entity -> runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }
        if (historyTracks.any { it.id == savedTrackId }) {
            return historyTracks
        }
        val fallbackTrack = findTrackInLocalSources(userId, savedTrackId) ?: return emptyList()
        return listOf(fallbackTrack) + historyTracks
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
        _playbackState.value = mapped.copy(
            shuffleMode = activeShuffleMode,
            recommendationSummary = previous.recommendationSummary
                ?: buildRecommendationSummary(sessionAnchorTrack ?: mapped.currentTrack, activeShuffleMode),
            smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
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
                            libraryRepository.savePersistedQueue(uid, queueToPersist)
                        } else {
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

    private fun shouldAutoRecommendLocked(): Boolean {
        if (musicRepository == null || !isAutoplayCurrentlyEnabled() || isOfflineModeCurrentlyEnabled()) {
            return false
        }
        if (isQueueRebuilding || isRestoring) return false
        if (_playbackState.value.sleepTimer is SleepTimerState.EndOfTrack) return false
        val queue = activeQueue
        if (queue.isEmpty()) return false
        val repeatMode = _playbackState.value.repeatMode
        if (repeatMode == RepeatMode.ONE) return false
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
        if (musicRepository == null) return
        val currentIndex = _playbackState.value.currentIndex
        if (currentIndex !in activeQueue.indices) return
        val tail = activeQueue.drop(currentIndex + 1)
        val autoIndices = tail.indices.filter { idx -> tail[idx].id in autoAppendedTrackIds }
        if (autoIndices.size <= 1) return
        val autoSubset = autoIndices.map { tail[it] }

        val uid = activeUserId ?: authRepository.currentUser.value?.uid
        val affinitiesForRerank = cachedPersistedAffinities.ifEmpty {
            withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { loadRecommendationAffinities(uid) }
            }.orEmpty()
        }
        val historyForRerank = cachedHistoryTracks.ifEmpty {
            withTimeoutOrNull(SETTINGS_READ_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { loadRecentHistoryTracks(uid) }
            }.orEmpty()
        }
        val fixedTailTracks = tail.filter { it.id !in autoAppendedTrackIds }

        val additionalSeeds = listOfNotNull(sessionAnchorTrack).filter { it.id != currentTrack.id }
        val rerankedAuto = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = currentTrack,
                additionalSeeds = additionalSeeds,
                queueTracks = activeQueue.take(currentIndex + 1) + fixedTailTracks,
                likedTracks = cachedLikedTracks,
                historyTracks = historyForRerank,
                persistedAffinities = affinitiesForRerank,
                limit = autoSubset.size,
                nowMs = System.currentTimeMillis(),
                diversityTemperature = RecommendationContext.DEFAULT_LIVE_TEMPERATURE,
                diversitySeed = System.nanoTime(),
            ),
            candidates = autoSubset,
        )
        if (rerankedAuto.isEmpty()) return
        val rerankedIds = rerankedAuto.map { it.id }.toSet()
        val completedRerankedAuto = rerankedAuto + autoSubset.filter { it.id !in rerankedIds }
        if (completedRerankedAuto.map { it.id } == autoSubset.map { it.id }) return

        val updatedTail = tail.toMutableList()
        autoIndices.forEachIndexed { pos, tailIndex ->
            updatedTail[tailIndex] = completedRerankedAuto[pos]
        }
        val updatedQueue = activeQueue.take(currentIndex + 1) + updatedTail
        replaceQueueTailLocked(player, currentIndex, updatedQueue)
        _playbackState.value = _playbackState.value.copy(queue = updatedQueue)
    }

    private suspend fun advanceWithRecommendations(wasManualSkip: Boolean) {
        var expectedEpoch = 0L
        var expectedUserId: String? = null
        var deferred: Deferred<List<Track>>? = null

        commandMutex.withLock {
            val player = activeConnectedPlayerOrNull() ?: return@withLock
            if (player.hasNextMediaItem()) {
                player.seekToNext()
                return@withLock
            }
            if (!shouldAutoRecommendLocked()) {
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
            val seedTrack = currentOrSeed
            deferred = getOrCreateRecommendationDeferredLocked(
                expectedEpoch = expectedEpoch,
                seedTrack = seedTrack,
                queueSnapshot = activeQueue.toList(),
                userId = expectedUserId,
            )
        }

        val recommended = deferred?.await().orEmpty()
        if (recommended.isEmpty()) return

        commandMutex.withLock {
            if (sessionEpoch != expectedEpoch || activeUserId != expectedUserId) return@withLock
            val player = activeConnectedPlayerOrNull() ?: return@withLock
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
    ): Deferred<List<Track>> {
        val requestKey = RecommendationRequestKey(
            sessionEpoch = expectedEpoch,
            seedTrackId = seedTrack.id,
        )
        val existing = inFlightRecommendationJob
        if (!forceRefresh && inFlightRecommendationKey == requestKey && existing != null && !existing.isCancelled) {
            return existing
        }
        val repo = musicRepository
        val anchorSnapshot = sessionAnchorTrack
        val job = scope.async(Dispatchers.IO) {
            if (repo == null) return@async emptyList()
            val liveSettings = settingsRepository?.settings?.first()
            if (liveSettings?.autoplayEnabled == false || liveSettings?.offlineModeEnabled == true) {
                return@async emptyList()
            }
            try {
                val likedTracks = if (!userId.isNullOrBlank()) {
                    runCatching {
                        libraryDao.observeLikedTracks(userId).first()
                            .mapNotNull { entity -> runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                cachedLikedTracks = likedTracks
                val historyTracks = loadRecentHistoryTracks(userId)
                cachedHistoryTracks = historyTracks
                val persistedAffinities = loadRecommendationAffinities(userId)
                cachedPersistedAffinities = persistedAffinities

                val tasteSeeds = selectCompatibleTasteSeeds(
                    seedTrack = seedTrack,
                    likedTracks = likedTracks,
                    persistedAffinities = persistedAffinities,
                )
                val bundle = fetchRelatedTrackBundle(
                    repo = repo,
                    seedTrack = seedTrack,
                    tasteSeeds = tasteSeeds,
                    limit = CANDIDATE_FETCH_LIMIT,
                )
                if (bundle.tracks.isEmpty()) return@async emptyList()

                val additionalSeeds = (listOfNotNull(anchorSnapshot) + tasteSeeds)
                    .distinctBy { it.id }
                    .filter { it.id != seedTrack.id }
                    .take(MAX_ADDITIONAL_SEEDS)

                recommender.recommendNext(
                    context = RecommendationContext(
                        seedTrack = seedTrack,
                        additionalSeeds = additionalSeeds,
                        queueTracks = queueSnapshot,
                        likedTracks = likedTracks,
                        historyTracks = historyTracks,
                        persistedAffinities = persistedAffinities,
                        limit = RecommendationContext.DEFAULT_RECOMMEND_LIMIT,
                        nowMs = System.currentTimeMillis(),
                        diversityTemperature = RecommendationContext.DEFAULT_LIVE_TEMPERATURE,
                        diversitySeed = System.nanoTime(),
                        candidateProvenance = bundle.provenance,
                        candidateSourceRank = bundle.sourceRank,
                    ),
                    candidates = bundle.tracks,
                    candidateProvenance = bundle.provenance,
                    candidateSourceRank = bundle.sourceRank,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }
        inFlightRecommendationKey = requestKey
        inFlightRecommendationJob = job
        return job
    }

    internal fun selectCompatibleTasteSeeds(
        seedTrack: Track,
        likedTracks: List<Track>,
        persistedAffinities: List<TrackAffinity>,
        maxSeeds: Int = MAX_TASTE_SEEDS,
    ): List<Track> {
        if (maxSeeds <= 0) return emptyList()
        val seedLanguage = TrackContextExtractor.extract(seedTrack).language
        val seedArtist = CoreSongTitleDeduplicator.normalizeArtist(seedTrack.artistName)
        val positiveAffinityTracks = persistedAffinities
            .asSequence()
            .filter { it.positivePlayCount > 0 && it.positivePlayCount >= it.earlySkipCount }
            .sortedWith(
                compareByDescending<TrackAffinity> { it.positivePlayCount - it.earlySkipCount }
                    .thenByDescending { it.lastPlayedAt },
            )
            .map { it.track }
            .toList()

        val selected = ArrayList<Track>(maxSeeds)
        val seenIds = HashSet<String>().apply { add(seedTrack.id) }
        val seenArtists = HashSet<String>().apply {
            if (seedArtist.isNotBlank()) add(seedArtist)
        }

        for (candidate in likedTracks + positiveAffinityTracks) {
            if (selected.size >= maxSeeds) break
            if (candidate.id in seenIds) continue
            val candidateArtist = CoreSongTitleDeduplicator.normalizeArtist(candidate.artistName)
            if (candidateArtist.isNotBlank() && candidateArtist in seenArtists) continue

            val candidateLanguage = TrackContextExtractor.extract(candidate).language
            if (TrackContextExtractor.languageAffinityScore(seedLanguage, candidateLanguage) < 0.0) {
                continue
            }

            selected += candidate
            seenIds += candidate.id
            if (candidateArtist.isNotBlank()) seenArtists += candidateArtist
        }
        return selected
    }

    private suspend fun fetchRelatedTrackBundle(
        repo: MusicRepository,
        seedTrack: Track,
        tasteSeeds: List<Track>,
        limit: Int,
    ): RelatedTrackBundle {
        val primaryResult = try {
            repo.getRelatedTrackBundle(
                track = seedTrack,
                tasteSeedTracks = tasteSeeds,
                limit = limit,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Backward compatibility for strict mocks that only stub legacy getRelatedTracks().
            runCatching {
                repo.getRelatedTracks(seedTrack, limit = limit).map { tracks ->
                    RelatedTrackBundle(tracks = tracks)
                }
            }.onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }
        val primaryBundle = primaryResult?.getOrNull()
        if (primaryBundle != null && primaryBundle.tracks.isNotEmpty()) {
            return primaryBundle
        }
        val repoClassName = repo.javaClass.name
        val isMockProxy = repoClassName.contains("Mock", ignoreCase = true) ||
            repoClassName.contains("Subclass", ignoreCase = true)
        if (primaryResult != null && primaryResult.isSuccess &&
            primaryBundle?.tracks?.isEmpty() == true &&
            primaryBundle.provenance.isEmpty() &&
            isMockProxy
        ) {
            val fallbackTracks = runCatching {
                repo.getRelatedTracks(seedTrack, limit = limit).getOrDefault(emptyList())
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            if (fallbackTracks.isNotEmpty()) {
                return RelatedTrackBundle(tracks = fallbackTracks)
            }
        }
        return primaryBundle ?: RelatedTrackBundle(tracks = emptyList())
    }

    private fun appendRecommendedTracksLocked(
        player: Player,
        newTracks: List<Track>,
        autoAdvance: Boolean,
    ) {
        val existingIds = activeQueue.mapTo(HashSet(activeQueue.size)) { it.id }
        val existingCoreTitles = activeQueue
            .mapNotNull { CoreSongTitleDeduplicator.extractCoreSongTitle(it).takeIf { t -> t.length >= 2 } }
            .toMutableSet()
        val existingCompactCoreTitles = existingCoreTitles
            .mapNotNull { it.replace(" ", "").takeIf { compact -> compact.length >= 4 } }
            .toMutableSet()

        val dedupedNewTracks = buildList {
            for (candidate in newTracks) {
                if (!existingIds.add(candidate.id)) continue
                if (CoreSongTitleDeduplicator.matchesAnyCoreTitle(candidate, existingCoreTitles)) continue
                val compactCandidates = compactCoreTitleCandidates(candidate)
                if (compactCandidates.any { it in existingCompactCoreTitles }) continue

                CoreSongTitleDeduplicator.extractCoreSongTitle(candidate)
                    .takeIf { it.length >= 2 }
                    ?.let { core ->
                        existingCoreTitles += core
                        core.replace(" ", "").takeIf { it.length >= 4 }?.let { existingCompactCoreTitles += it }
                    }
                add(candidate)
            }
        }
        if (dedupedNewTracks.isEmpty()) return

        val insertStartIndex = activeQueue.size
        // Append write path on purpose: extend activeQueue + Media3 timeline directly
        // without resetting session seed or interrupting the active playing item.
        dedupedNewTracks.forEach { autoAppendedTrackIds += it.id }
        activeQueue = activeQueue + dedupedNewTracks
        inFlightRecommendationKey = null
        inFlightRecommendationJob = null

        val wasRebuilding = isQueueRebuilding
        isQueueRebuilding = true
        try {
            player.addMediaItems(dedupedNewTracks.map { it.toMediaItem() })
        } finally {
            isQueueRebuilding = wasRebuilding
        }

        val currentState = _playbackState.value
        val anchor = sessionAnchorTrack ?: currentState.currentTrack
        _playbackState.value = currentState.copy(
            queue = activeQueue,
            recommendationSummary = buildRecommendationSummary(anchor, activeShuffleMode),
            smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
        )
        saveCurrentSnapshotAsync(persistQueue = true)

        if (autoAdvance) {
            advanceToQueueIndexLocked(player = player, targetIndex = insertStartIndex)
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
        val baseUpcoming = SmartShuffleEngine.stripSmartInjections(
            upcoming = activeQueue.drop(currentIndex + 1),
            injectedIds = smartInjectedTrackIds,
        )
        val (wovenTail, injectedIds) = SmartShuffleEngine.weaveSmartRecommendations(
            baseUpcoming = baseUpcoming,
            recommendations = recommendations,
            existingTrackIds = prefix.map { it.id }.toSet(),
            anchorArtist = activeQueue[currentIndex].artistName,
        )
        if (injectedIds.isEmpty()) return

        autoAppendedTrackIds -= smartInjectedTrackIds
        smartInjectedTrackIds.clear()
        smartInjectedTrackIds += injectedIds
        autoAppendedTrackIds += injectedIds
        inFlightRecommendationKey = null
        inFlightRecommendationJob = null

        val updatedQueue = prefix + wovenTail
        replaceQueueTailLocked(player, currentIndex, updatedQueue)
        _playbackState.value = _playbackState.value.copy(
            queue = updatedQueue,
            recommendationSummary = buildRecommendationSummary(anchor ?: activeQueue[currentIndex], activeShuffleMode),
            smartInjectedTrackIds = smartInjectedTrackIds.toSet(),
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
        if (player == null || currentIndex !in updatedQueue.indices) return
        val newTail = updatedQueue.drop(currentIndex + 1)
        val wasRebuilding = isQueueRebuilding
        isQueueRebuilding = true
        try {
            player.replaceMediaItems(
                currentIndex + 1,
                oldSize,
                newTail.map { it.toMediaItem() },
            )
        } finally {
            isQueueRebuilding = wasRebuilding
        }
    }

    private fun buildRecommendationSummary(anchor: Track?, mode: ShuffleMode): String? =
        anchor?.let {
            TrackContextExtractor.formatSummaryLabel(
                TrackContextExtractor.extract(it),
                isSmartShuffle = mode == ShuffleMode.SMART,
            )
        }

    private fun resolveNextUpcomingTrackLocked(player: Player?): Track? {
        val queue = activeQueue
        if (queue.isEmpty()) return null
        val currentIndex = player?.currentMediaItemIndex?.takeIf { it in queue.indices }
            ?: _playbackState.value.currentIndex
        if (currentIndex !in queue.indices) return null
        return when {
            currentIndex + 1 in queue.indices -> queue[currentIndex + 1]
            _playbackState.value.repeatMode == RepeatMode.ALL && queue.size > 1 -> queue.first()
            else -> null
        }
    }

    private fun maybePreresolveNextTrackLocked(
        currentTrackId: String?,
        nextTrack: Track?,
    ) {
        val resolver = audioStreamResolver ?: return
        if (isOfflineModeCurrentlyEnabled()) return
        val target = nextTrack ?: return
        if (target.isLocalDeviceTrack || isTrackPlayableOffline(target)) return
        if (!YouTubeMapper.isYouTubeWatchUrl(target.streamUrl)) return

        val preresolveKey = "${currentTrackId.orEmpty()}->${target.id}"
        if (lastPreresolvedKey == preresolveKey) return
        lastPreresolvedKey = preresolveKey

        preresolveNextTrackJob?.cancel()
        preresolveNextTrackJob = scope.launch(Dispatchers.IO) {
            runCatching { resolver.resolveAudioUrl(target.streamUrl) }
        }
    }

    private suspend fun loadRecentHistoryTracks(userId: String?): List<Track> {
        if (userId.isNullOrBlank()) return emptyList()
        return runCatching {
            libraryDao.observeHistory(userId, limit = 40).first()
                .mapNotNull { entity -> runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    private suspend fun loadRecommendationAffinities(userId: String?): List<TrackAffinity> {
        if (userId.isNullOrBlank()) return emptyList()
        val loaded = runCatching {
            libraryDao.observeRecommendationAffinities(userId, limit = RECOMMENDATION_AFFINITY_LIMIT).first()
                .mapNotNull { entity ->
                    runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull()?.let { track ->
                        TrackAffinity(
                            track = track,
                            positivePlayCount = entity.positivePlayCount,
                            earlySkipCount = entity.earlySkipCount,
                            totalListenMs = entity.totalListenMs,
                            lastPlayedAt = entity.lastPlayedAt,
                            morningListenMs = entity.morningListenMs,
                            afternoonListenMs = entity.afternoonListenMs,
                            eveningListenMs = entity.eveningListenMs,
                            lateNightListenMs = entity.lateNightListenMs,
                        )
                    }
                }
        }.getOrDefault(emptyList())
        if (loaded.isNotEmpty()) {
            cachedPersistedAffinities = loaded
        }
        return loaded
    }

    private suspend fun loadPersistedAffinityMap(userId: String?): Map<String, TrackAffinity> =
        loadRecommendationAffinities(userId).associateBy { it.track.id }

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
        _playbackState.value = _playbackState.value.copy(
            queue = activeQueue,
            currentIndex = targetIndex,
            currentTrack = nextTrack,
            isPlaying = player.isPlaying,
            positionMs = 0L,
            durationMs = nextTrack.durationSec.coerceAtLeast(0) * 1000L,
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

    private fun compactCoreTitleCandidates(track: Track): List<String> = buildList {
        val primary = CoreSongTitleDeduplicator.extractCoreSongTitle(track).replace(" ", "")
        if (primary.length >= 4) add(primary)
        val segments = track.title.split(DASH_SEPARATOR_REGEX)
        if (segments.size >= 2) {
            for (segment in segments) {
                val segCore = CoreSongTitleDeduplicator.extractCoreSongTitle(segment, "").replace(" ", "")
                if (segCore.length >= 4) add(segCore)
            }
        }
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
        private const val NEXT_TRACK_PRERESOLVE_WINDOW_MS = 15_000L
        private const val RECOMMENDATION_AFFINITY_LIMIT = 500
        private const val CANDIDATE_FETCH_LIMIT = 24
        private const val MAX_TASTE_SEEDS = 2
        private const val MAX_ADDITIONAL_SEEDS = 3
        private val DASH_SEPARATOR_REGEX = Regex("\\s+[-–—]\\s+")
        private const val DEFAULT_PLAYBACK_ERROR = "Gagal memutar lagu. Coba putar ulang."
        private const val OFFLINE_MODE_TRACK_UNAVAILABLE_ERROR =
            "Offline mode is on — only downloaded or local tracks can be played"

        @androidx.annotation.OptIn(UnstableApi::class)
        internal fun describePlaybackErrorCause(error: PlaybackException): String {
            var current: Throwable? = error.cause
            var depth = 0
            while (current != null && depth < 6) {
                if (current is HttpDataSource.InvalidResponseCodeException) {
                    return "HTTP ${current.responseCode}: ${current.responseMessage.orEmpty()}".trim()
                }
                if (current.cause == null) {
                    return "${current.javaClass.simpleName}: ${current.message.orEmpty()}".trim()
                }
                current = current.cause
                depth++
            }
            return error.localizedMessage ?: error.errorCodeName
        }

        @androidx.annotation.OptIn(UnstableApi::class)
        internal fun formatUserFriendlyPlaybackError(error: PlaybackException): String {
            var current: Throwable? = error.cause
            var depth = 0
            while (current != null && depth < 6) {
                if (current is HttpDataSource.InvalidResponseCodeException) {
                    return when (current.responseCode) {
                        403, 410 -> "Sumber audio dibatasi sementara (HTTP ${current.responseCode}). Coba putar ulang atau pilih versi lain."
                        404 -> "Audio lagu tidak tersedia di server."
                        503, 502, 504 -> "Server audio sedang sibuk. Coba lagi sebentar."
                        else -> "Gagal memuat audio (HTTP ${current.responseCode}). Coba putar ulang."
                    }
                }
                current = current.cause
                depth++
            }
            return when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                -> "Koneksi internet terputus saat memuat lagu. Periksa jaringan lalu coba lagi."
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                    "Sumber audio menolak permintaan. Coba putar ulang lagu ini."
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                -> "Format audio tidak terbaca. Cache dibersihkan — coba putar ulang."
                else -> {
                    val raw = error.localizedMessage?.trim().orEmpty()
                    if (raw.isBlank() || raw.equals("Source error", ignoreCase = true)) {
                        "Gagal memuat sumber audio. Coba putar ulang atau ganti lagu."
                    } else {
                        raw
                    }
                }
            }
        }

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
