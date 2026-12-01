package com.mood.app.media.controller

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.toTrack
import com.mood.app.data.local.db.toTrackList
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.media.service.MoodPlaybackService
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ExecutionException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
        playerConnector = { error("Replaced in init") },
    ) {
        this.mediaControllerConnector = { connectMediaController(context, ::onControllerDisconnected) }
    }

    private var mediaControllerConnector: (suspend () -> Player)? = null

    private val commandMutex = Mutex()
    private val snapshotMutex = Mutex()
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private var activePlayer: Player? = null
    private var activeQueue: List<Track> = emptyList()
    private var activeUserId: String? = null
    private var progressJob: Job? = null
    private var isQueueRebuilding: Boolean = false
    private var isRestoring: Boolean = false

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncStateFromPlayer()
            if (isPlaying) {
                startPositionTicker()
            } else {
                stopPositionTicker()
                saveCurrentSnapshotAsync()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncStateFromPlayer()
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                stopPositionTicker()
            }
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            syncStateFromPlayer()
            if (!isQueueRebuilding &&
                !isRestoring &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            ) {
                val track = _playbackState.value.currentTrack
                if (track != null) {
                    recordHistoryAsync(track)
                    saveCurrentSnapshotAsync(overridePositionMs = 0L)
                }
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            syncStateFromPlayer()
            if (!isRestoring) {
                saveCurrentSnapshotAsync()
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            syncStateFromPlayer()
            if (!isRestoring) {
                saveCurrentSnapshotAsync()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            stopPositionTicker()
            syncStateFromPlayer(errorMessage = error.localizedMessage ?: DEFAULT_PLAYBACK_ERROR)
        }
    }

    suspend fun playQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        commandMutex.withLock {
            withContext(mainDispatcher) {
                val player = ensureConnected()
                val currentPreferences = _playbackState.value
                activeUserId = authRepository.currentUser.value?.uid ?: activeUserId
                activeQueue = tracks
                isQueueRebuilding = true
                try {
                    player.shuffleModeEnabled = currentPreferences.shuffleEnabled
                    player.repeatMode = PlaybackStateMapper.toMedia3RepeatMode(currentPreferences.repeatMode)
                    player.setMediaItems(tracks.map { it.toMediaItem() }, safeIndex, 0L)
                    player.prepare()
                    player.play()
                } finally {
                    isQueueRebuilding = false
                }

                val selectedTrack = tracks[safeIndex]
                _playbackState.value = PlaybackState(
                    queue = tracks,
                    currentIndex = safeIndex,
                    currentTrack = selectedTrack,
                    isPlaying = player.isPlaying,
                    isBuffering = player.playbackState == Player.STATE_BUFFERING,
                    positionMs = 0L,
                    durationMs = selectedTrack.durationSec.coerceAtLeast(0) * 1000L,
                    shuffleEnabled = currentPreferences.shuffleEnabled,
                    repeatMode = currentPreferences.repeatMode,
                    errorMessage = null,
                )
                if (player.isPlaying) {
                    startPositionTicker()
                }
                recordHistoryAsync(selectedTrack)
                saveCurrentSnapshotAsync(overridePositionMs = 0L)
            }
        }
    }

    fun togglePlayPause() {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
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
                saveCurrentSnapshotAsync(overridePositionMs = safePositionMs)
            }
        }
    }

    fun skipNext() {
        scope.launch(mainDispatcher) {
            commandMutex.withLock {
                val (player, _) = ensureConnectedAndPrepared(autoPlay = false) ?: return@withLock
                player.seekToNext()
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
            connected.shuffleModeEnabled = _playbackState.value.shuffleEnabled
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
            commandMutex.withLock {
                val nextShuffle = !_playbackState.value.shuffleEnabled
                activeConnectedPlayerOrNull()?.shuffleModeEnabled = nextShuffle
                _playbackState.value = _playbackState.value.copy(shuffleEnabled = nextShuffle)
                saveCurrentSnapshotAsync()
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
            // Snapshot preferences and local tracks BEFORE issuing any player commands.
            val snapshot = preferencesDataSource.readPlaybackSnapshot(userId).first()
            val candidateQueue = buildRestoreQueue(userId, snapshot.trackId)
            val (restoredIndex, restoredPositionMs) = PlaybackStateMapper.resolveRestoredIndexAndPosition(
                queue = candidateQueue,
                savedTrackId = snapshot.trackId,
                savedPositionMs = snapshot.positionMs,
            )

            withContext(mainDispatcher) {
                stopPositionTicker()
                activeUserId = userId

                if (restoredIndex < 0) {
                    activeQueue = emptyList()
                    activeConnectedPlayerOrNull()?.let { player ->
                        isRestoring = true
                        try {
                            player.stop()
                            player.clearMediaItems()
                            player.shuffleModeEnabled = snapshot.shuffleEnabled
                            player.repeatMode = PlaybackStateMapper.toMedia3RepeatMode(snapshot.repeatMode)
                        } finally {
                            isRestoring = false
                        }
                    }
                    _playbackState.value = PlaybackState(
                        shuffleEnabled = snapshot.shuffleEnabled,
                        repeatMode = snapshot.repeatMode,
                    )
                    return@withContext
                }

                val player = ensureConnected()
                val restoredTrack = candidateQueue[restoredIndex]
                activeQueue = candidateQueue
                isRestoring = true
                try {
                    player.playWhenReady = false
                    player.shuffleModeEnabled = snapshot.shuffleEnabled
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
                    repeatMode = snapshot.repeatMode,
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
                    }
                }
            }

            withContext(mainDispatcher) {
                stopPositionTicker()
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
        val previous = _playbackState.value
        val candidateMediaId = player.currentMediaItem?.mediaId
        val candidateTrackId = candidateMediaId ?: activeQueue.getOrNull(player.currentMediaItemIndex)?.id
        val previousDuration = if (candidateTrackId != null && candidateTrackId == previous.currentTrack?.id) {
            previous.durationMs
        } else {
            0L
        }

        _playbackState.value = PlaybackStateMapper.mapToPlaybackState(
            queue = activeQueue,
            currentMediaId = candidateMediaId,
            currentMediaItemIndex = player.currentMediaItemIndex,
            isPlaying = player.isPlaying,
            playbackState = player.playbackState,
            currentPositionMs = player.currentPosition,
            durationMs = player.duration,
            shuffleEnabled = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            errorMessage = errorMessage ?: if (player.playerError == null) null else previous.errorMessage,
            previousDurationMs = previousDuration,
        )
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
                sinceLastSaveMs += POSITION_TICK_INTERVAL_MS
                if (sinceLastSaveMs >= SNAPSHOT_SAVE_INTERVAL_MS) {
                    sinceLastSaveMs = 0L
                    saveCurrentSnapshotAsync(overridePositionMs = pos)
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

    private fun saveCurrentSnapshotAsync(overridePositionMs: Long? = null) {
        if (isQueueRebuilding || isRestoring) return
        val uid = activeUserId ?: authRepository.currentUser.value?.uid ?: return
        val fallbackTrackId = _playbackState.value.currentTrack?.id ?: return
        val capturedPosition = (overridePositionMs ?: activePlayer?.currentPosition ?: _playbackState.value.positionMs)
            .coerceAtLeast(0L)
        scope.launch {
            runCatching {
                snapshotMutex.withLock {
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
                }
            }
        }
    }

    companion object {
        private const val POSITION_TICK_INTERVAL_MS = 500L
        private const val SNAPSHOT_SAVE_INTERVAL_MS = 5_000L
        private const val DEFAULT_PLAYBACK_ERROR = "Unable to play track"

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
