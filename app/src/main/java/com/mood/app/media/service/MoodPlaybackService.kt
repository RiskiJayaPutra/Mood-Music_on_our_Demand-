package com.mood.app.media.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.mood.app.MainActivity
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.feature.widget.MoodWidgetUpdater
import com.mood.app.media.audio.CrossfadePolicy
import com.mood.app.media.audio.MoodLoudnessNormalizer
import com.mood.app.media.audio.PlaybackAudioCoordinator
import com.mood.app.media.cache.MediaCacheProvider
import com.mood.app.media.controller.extractLoudnessDbFromExtras
import dagger.hilt.android.AndroidEntryPoint
import java.util.LinkedHashMap
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Background [MediaLibraryService] owning the audio pipeline ([ExoPlayer] dual-slot crossfade,
 * per-session [MoodLoudnessNormalizer], EQ/fade audio processors) and Android Auto / system browse tree.
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class MoodPlaybackService : MediaLibraryService() {

    @Inject
    lateinit var mediaCacheProvider: MediaCacheProvider

    @Inject
    lateinit var audioCoordinator: PlaybackAudioCoordinator

    @Inject
    lateinit var moodWidgetUpdater: MoodWidgetUpdater

    @Inject
    lateinit var authRepository: AuthRepository

    @Inject
    lateinit var libraryRepository: LibraryRepository

    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var localAudioRepository: LocalAudioRepository

    @Inject
    lateinit var musicRepository: MusicRepository

    @Inject
    lateinit var playbackPreferencesDataSource: PlaybackPreferencesDataSource

    @Inject
    lateinit var audioStreamResolver: YouTubeAudioStreamResolver

    private class ManagedPlayerSlot(
        val player: ExoPlayer,
        val normalizer: MoodLoudnessNormalizer,
        @Volatile var released: Boolean = false,
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val searchCacheLock = Any()
    private val searchResultCache = object : LinkedHashMap<String, List<MediaItem>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MediaItem>>?): Boolean =
            size > MAX_CACHED_SEARCH_QUERIES
    }

    private var activeSlot: ManagedPlayerSlot? = null
    private var spareSlot: ManagedPlayerSlot? = null
    private var mediaLibrarySession: MediaLibrarySession? = null

    private var crossfadeWatcherJob: Job? = null
    private var crossfadeRampJob: Job? = null
    private var isCrossfading: Boolean = false
    private var crossfadeTargetMediaId: String? = null
    private var preloadedForNextIndex: Int = C.INDEX_UNSET
    private var preloadedForNextId: String? = null

    private val audioManager: AudioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    private var hasAudioFocus: Boolean = false
    private var resumeOnFocusGain: Boolean = false
    private var noisyReceiverRegistered: Boolean = false

    private val musicAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                audioCoordinator.resetDuckGain()
                cancelCrossfadeAndResetSpare()
                activeSlot?.player?.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocusGain = activeSlot?.player?.playWhenReady == true
                audioCoordinator.resetDuckGain()
                cancelCrossfadeAndResetSpare()
                activeSlot?.player?.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                audioCoordinator.setDuckGain(AUDIO_FOCUS_DUCK_GAIN)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                audioCoordinator.resetDuckGain()
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    activeSlot?.player?.play()
                }
            }
        }
    }

    private val audioFocusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                PlatformAudioAttributes.Builder()
                    .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                    .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .setWillPauseWhenDucked(false)
            .build()
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                resumeOnFocusGain = false
                cancelCrossfadeAndResetSpare()
                activeSlot?.player?.pause()
            }
        }
    }

    private fun requestServiceAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val granted = runCatching {
            audioManager.requestAudioFocus(audioFocusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
        hasAudioFocus = granted
        return granted
    }

    private fun abandonServiceAudioFocus() {
        resumeOnFocusGain = false
        if (!hasAudioFocus) return
        hasAudioFocus = false
        audioCoordinator.resetDuckGain()
        runCatching { audioManager.abandonAudioFocusRequest(audioFocusRequest) }
    }

    private val sessionCallback = object : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (controller.packageName == packageName) {
                return super.onConnect(session, controller)
            }
            if (!MediaCallerValidator.isTrustedCaller(
                    context = this@MoodPlaybackService,
                    callerPackage = controller.packageName,
                    callerUid = controller.uid,
                )
            ) {
                return MediaSession.ConnectionResult.reject()
            }
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(playerCommands)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS,
                )
                .build()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(MoodMediaBrowseTree.buildRootItem(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (parentId == MoodMediaBrowseTree.ROOT_ID) {
                val rootItems = if (authRepository.currentUser.value == null) {
                    listOf(MoodMediaBrowseTree.buildSignInRequiredItem())
                } else {
                    MoodMediaBrowseTree.buildTopLevelCategories(packageName = packageName)
                }
                val categories = MoodMediaBrowseTree.paginate(
                    items = rootItems,
                    page = page,
                    pageSize = pageSize,
                )
                return Futures.immediateFuture(LibraryResult.ofItemList(categories, params))
            }

            return launchFutureResult(
                onError = { LibraryResult.ofError(LibraryResult.RESULT_ERROR_UNKNOWN) },
            ) {
                val items = loadBrowseChildren(parentId)
                LibraryResult.ofItemList(
                    MoodMediaBrowseTree.paginate(items, page, pageSize),
                    params,
                )
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (mediaId == MoodMediaBrowseTree.ROOT_ID) {
                return Futures.immediateFuture(LibraryResult.ofItem(MoodMediaBrowseTree.buildRootItem(), null))
            }
            MoodMediaBrowseTree.buildTopLevelCategories(packageName = packageName)
                .firstOrNull { it.mediaId == mediaId }
                ?.let { return Futures.immediateFuture(LibraryResult.ofItem(it, null)) }

            return launchFutureResult(
                onError = { LibraryResult.ofError(LibraryResult.RESULT_ERROR_UNKNOWN) },
            ) {
                val item = resolveBrowseItem(mediaId)
                if (item != null) {
                    LibraryResult.ofItem(item, null)
                } else {
                    LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                }
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
            }
            return launchFutureResult(
                context = EmptyCoroutineContext,
                onError = { LibraryResult.ofError(LibraryResult.RESULT_ERROR_UNKNOWN) },
            ) {
                val items = withContext(Dispatchers.IO) { searchPlayableItems(trimmed) }
                cacheSearchResults(trimmed, items)
                session.notifySearchResultChanged(browser, query, items.size, params)
                LibraryResult.ofVoid(params)
            }
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), params))
            }
            getCachedSearchResults(trimmed)?.let { cached ->
                return Futures.immediateFuture(
                    LibraryResult.ofItemList(
                        MoodMediaBrowseTree.paginate(cached, page, pageSize),
                        params,
                    ),
                )
            }
            return launchFutureResult(
                onError = { LibraryResult.ofError(LibraryResult.RESULT_ERROR_UNKNOWN) },
            ) {
                val items = searchPlayableItems(trimmed)
                cacheSearchResults(trimmed, items)
                LibraryResult.ofItemList(
                    MoodMediaBrowseTree.paginate(items, page, pageSize),
                    params,
                )
            }
        }

        @Deprecated("Deprecated in MediaLibrarySession.Callback")
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            onPlaybackResumption(mediaSession, controller, /* isForPlayback = */ true)

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = launchFutureResult {
            buildPlaybackResumptionItems(isForPlayback)
                ?: throw UnsupportedOperationException("No recent playback items available for resumption")
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            if (controller.packageName == packageName) {
                return Futures.immediateFuture(mediaItems)
            }
            // External clients (Android Auto / Assistant) may enqueue tracks, voice search queries,
            // cached search results, or playable browse folders resolved from the user's library.
            return launchFutureResult {
                val resolved = mutableListOf<MediaItem>()
                for (requested in mediaItems) {
                    val requestedId = requested.mediaId
                    val voiceQuery = requested.requestMetadata.searchQuery?.trim().orEmpty()
                    if (requestedId.isBlank() && voiceQuery.isNotEmpty()) {
                        resolved += searchPlayableItems(voiceQuery)
                        continue
                    }
                    val expanded = expandPlayableBrowseNode(requestedId)
                    if (expanded != null) {
                        resolved += expanded
                    } else {
                        val track = resolveTrackById(requestedId)
                            ?: musicRepository.getTrackById(requestedId).getOrNull()
                        if (track != null) {
                            resolved += MoodMediaBrowseTree.buildPlayableTrackItem(track)
                        } else {
                            findCachedSearchItem(requestedId)?.let { resolved += it }
                        }
                    }
                }
                resolved
            }
        }
    }

    private val activePlayerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyLoudnessToSlot(activeSlot)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                applyLoudnessToSlot(activeSlot)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            applyLoudnessToSlot(activeSlot)
            if (isCrossfading && mediaItem?.mediaId != crossfadeTargetMediaId) {
                cancelCrossfadeAndResetSpare()
            } else if (!isCrossfading) {
                clearPreloadState()
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (!isCrossfading) {
                clearPreloadState()
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            spareSlot?.takeIf { !it.released }?.player?.repeatMode = repeatMode
            if (!isCrossfading) {
                clearPreloadState()
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (!isCrossfading) {
                clearPreloadState()
            } else {
                spareSlot?.takeIf { !it.released }?.player?.shuffleModeEnabled = shuffleModeEnabled
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                if (!requestServiceAudioFocus()) {
                    activeSlot?.player?.pause()
                    return
                }
                if (audioCoordinator.sleepFadeGain < 1f) {
                    audioCoordinator.resetSleepFadeGain()
                }
            } else {
                if (isCrossfading) {
                    cancelCrossfadeAndResetSpare()
                }
                // Reset sleep fade gain ONLY from the player's actual pause completion callback
                // so downstream audio buffers never swell right before pause takes effect.
                if (audioCoordinator.sleepFadeGain < 1f) {
                    audioCoordinator.resetSleepFadeGain()
                }
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (isCrossfading && reason == Player.DISCONTINUITY_REASON_SEEK) {
                cancelCrossfadeAndResetSpare()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                ensureCrossfadeWatcherRunning()
            } else {
                stopCrossfadeWatcher()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        moodWidgetUpdater.ensureObserving()
        ContextCompat.registerReceiver(
            this,
            becomingNoisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyReceiverRegistered = true

        val initialSlot = createPlayerSlot()
        initialSlot.player.addListener(activePlayerListener)
        activeSlot = initialSlot
        applyLoudnessToSlot(initialSlot)

        mediaLibrarySession = MediaLibrarySession.Builder(this, initialSlot.player, sessionCallback)
            .setSessionActivity(createMainActivityPendingIntent())
            .build()

        audioCoordinator.loudnessNormalizationEnabled
            .onEach { enabled ->
                applyLoudnessToSlot(activeSlot)
                if (!enabled) {
                    spareSlot?.normalizer?.release()
                } else if (isCrossfading) {
                    applyLoudnessToSlot(spareSlot)
                }
            }
            .launchIn(serviceScope)

        audioCoordinator.crossfadeDurationSec
            .onEach { seconds ->
                if (seconds <= 0) {
                    cancelCrossfadeAndResetSpare()
                    releaseSpareSlot()
                    stopCrossfadeWatcher()
                } else if (activeSlot?.player?.isPlaying == true) {
                    ensureCrossfadeWatcherRunning()
                }
            }
            .launchIn(serviceScope)

        combine(
            audioCoordinator.playbackSpeed,
            audioCoordinator.playbackPitch,
        ) { speed, pitch ->
            PlaybackParameters(speed, pitch)
        }
            .distinctUntilChanged()
            .onEach { params ->
                activeSlot?.player?.playbackParameters = params
                spareSlot?.player?.playbackParameters = params
            }
            .launchIn(serviceScope)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        performTaskRemovedShutdown(
            activePlayer = activeSlot?.takeIf { !it.released }?.player,
            sessionPlayer = mediaLibrarySession?.player,
            stopCrossfadeAndReleaseSpare = {
                stopCrossfadeWatcher()
                cancelCrossfadeAndResetSpare()
                releaseSpareSlot()
            },
            abandonAudioFocus = ::abandonServiceAudioFocus,
            stopForegroundAndRemoveNotification = {
                runCatching {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                }
            },
            stopService = {
                runCatching { pauseAllPlayersAndStopSelf() }
                    .onFailure { stopSelf() }
            },
        )
    }

    override fun onDestroy() {
        stopCrossfadeWatcher()
        crossfadeRampJob?.cancel()
        crossfadeRampJob = null
        serviceScope.cancel()

        val currentActive = activeSlot
        val currentSpare = spareSlot
        activeSlot = null
        spareSlot = null

        currentActive?.released = true
        currentSpare?.released = true
        currentActive?.player?.removeListener(activePlayerListener)
        currentActive?.normalizer?.release()
        currentSpare?.normalizer?.release()

        mediaLibrarySession?.run {
            release()
            mediaLibrarySession = null
        }
        abandonServiceAudioFocus()
        if (noisyReceiverRegistered) {
            noisyReceiverRegistered = false
            runCatching { unregisterReceiver(becomingNoisyReceiver) }
        }
        runCatching { currentActive?.player?.release() }
        runCatching { currentSpare?.player?.release() }
        super.onDestroy()
    }

    private suspend fun loadBrowseChildren(parentId: String): List<MediaItem> {
        val userId = authRepository.currentUser.value?.uid ?: return emptyList()
        return when {
            parentId == MoodMediaBrowseTree.NODE_FAVORITES ->
                libraryRepository.observeLikedTracks(userId).first()
                    .map(MoodMediaBrowseTree::buildPlayableTrackItem)

            parentId == MoodMediaBrowseTree.NODE_PLAYLISTS ->
                libraryRepository.observePlaylists(userId).first()
                    .map(MoodMediaBrowseTree::buildPlaylistFolderItem)

            parentId == MoodMediaBrowseTree.NODE_DOWNLOADS ->
                downloadRepository.observeDownloadedTracks(userId).first()
                    .map(MoodMediaBrowseTree::buildPlayableTrackItem)

            parentId == MoodMediaBrowseTree.NODE_RECENT ->
                libraryRepository.observeHistory(userId).first()
                    .map(MoodMediaBrowseTree::buildPlayableTrackItem)

            parentId == MoodMediaBrowseTree.NODE_LOCAL -> {
                if (!localAudioRepository.hasReadAudioPermission()) {
                    emptyList()
                } else {
                    val tracks = localAudioRepository.localTracks.value.ifEmpty {
                        localAudioRepository.refreshLocalTracks().getOrDefault(emptyList())
                    }
                    tracks.map(MoodMediaBrowseTree::buildPlayableTrackItem)
                }
            }

            else -> {
                val playlistId = MoodMediaBrowseTree.parsePlaylistId(parentId) ?: return emptyList()
                val playlist = libraryRepository.observePlaylistDetail(userId, playlistId).first()
                    ?: return emptyList()
                playlist.tracks.map(MoodMediaBrowseTree::buildPlayableTrackItem)
            }
        }
    }

    private suspend fun expandPlayableBrowseNode(mediaId: String): List<MediaItem>? {
        val isFolderNode = mediaId == MoodMediaBrowseTree.NODE_FAVORITES ||
            mediaId == MoodMediaBrowseTree.NODE_DOWNLOADS ||
            mediaId == MoodMediaBrowseTree.NODE_RECENT ||
            mediaId == MoodMediaBrowseTree.NODE_LOCAL ||
            MoodMediaBrowseTree.parsePlaylistId(mediaId) != null
        if (!isFolderNode) return null
        return loadBrowseChildren(mediaId).filter { it.mediaMetadata.isPlayable == true }
    }

    private suspend fun resolveBrowseItem(mediaId: String): MediaItem? {
        val userId = authRepository.currentUser.value?.uid ?: return null
        val playlistId = MoodMediaBrowseTree.parsePlaylistId(mediaId)
        if (playlistId != null) {
            val playlist = libraryRepository.observePlaylistDetail(userId, playlistId).first()
                ?: return null
            return MoodMediaBrowseTree.buildPlaylistFolderItem(playlist)
        }
        return resolveTrackById(mediaId)?.let(MoodMediaBrowseTree::buildPlayableTrackItem)
    }

    private suspend fun resolveTrackById(trackId: String): Track? {
        if (trackId.isBlank()) return null
        val userId = authRepository.currentUser.value?.uid ?: return null
        libraryRepository.observeLikedTracks(userId).first()
            .firstOrNull { it.id == trackId }
            ?.let { return it }
        downloadRepository.observeDownloadedTracks(userId).first()
            .firstOrNull { it.id == trackId }
            ?.let { return it }
        libraryRepository.observeHistory(userId).first()
            .firstOrNull { it.id == trackId }
            ?.let { return it }
        libraryRepository.observePlaylists(userId).first()
            .asSequence()
            .flatMap { it.tracks.asSequence() }
            .firstOrNull { it.id == trackId }
            ?.let { return it }
        return null
    }

    private suspend fun searchPlayableItems(query: String): List<MediaItem> {
        val remoteTracks = musicRepository.searchTracks(
            query = query,
            page = 0,
            pageSize = MAX_AUTO_SEARCH_RESULTS,
        ).getOrDefault(emptyList())
        if (remoteTracks.isNotEmpty()) {
            return remoteTracks
                .distinctBy { it.id }
                .take(MAX_AUTO_SEARCH_RESULTS)
                .map(MoodMediaBrowseTree::buildPlayableTrackItem)
        }

        val userId = authRepository.currentUser.value?.uid ?: return emptyList()
        val localCandidates = buildList {
            addAll(runCatching { downloadRepository.observeDownloadedTracks(userId).first() }.getOrDefault(emptyList()))
            addAll(runCatching { libraryRepository.observeLikedTracks(userId).first() }.getOrDefault(emptyList()))
            addAll(runCatching { libraryRepository.observeHistory(userId).first() }.getOrDefault(emptyList()))
        }
        return localCandidates
            .distinctBy { it.id }
            .filter { track ->
                track.title.contains(query, ignoreCase = true) ||
                    track.artistName.contains(query, ignoreCase = true) ||
                    track.albumName.contains(query, ignoreCase = true)
            }
            .take(MAX_AUTO_SEARCH_RESULTS)
            .map(MoodMediaBrowseTree::buildPlayableTrackItem)
    }

    private suspend fun buildPlaybackResumptionItems(
        isForPlayback: Boolean,
    ): MediaSession.MediaItemsWithStartPosition? {
        val userId = authRepository.currentUser.value?.uid ?: return null
        val snapshot = runCatching {
            playbackPreferencesDataSource.readPlaybackSnapshot(userId).first()
        }.getOrNull()

        val history = runCatching { libraryRepository.observeHistory(userId).first() }.getOrDefault(emptyList())
        val liked = runCatching { libraryRepository.observeLikedTracks(userId).first() }.getOrDefault(emptyList())
        val downloads = runCatching { downloadRepository.observeDownloadedTracks(userId).first() }.getOrDefault(emptyList())

        val snapshotTrackId = snapshot?.trackId?.takeIf { it.isNotBlank() }
        val primaryTrack = snapshotTrackId?.let { id ->
            history.firstOrNull { it.id == id }
                ?: liked.firstOrNull { it.id == id }
                ?: downloads.firstOrNull { it.id == id }
                ?: resolveTrackById(id)
                ?: musicRepository.getTrackById(id).getOrNull()
        } ?: history.firstOrNull()
            ?: liked.firstOrNull()
            ?: downloads.firstOrNull()
            ?: return null

        val queueTracks = if (!isForPlayback) {
            listOf(primaryTrack)
        } else {
            val seenIds = LinkedHashSet<String>()
            buildList {
                if (seenIds.add(primaryTrack.id)) add(primaryTrack)
                for (candidate in history + liked + downloads) {
                    if (size >= MAX_RESUMPTION_QUEUE_SIZE) break
                    if (seenIds.add(candidate.id)) add(candidate)
                }
            }
        }

        val mediaItems = queueTracks.map(MoodMediaBrowseTree::buildPlayableTrackItem)
        val startPositionMs = if (snapshot != null && snapshotTrackId == primaryTrack.id) {
            snapshot.positionMs.coerceAtLeast(0L)
        } else {
            0L
        }
        return MediaSession.MediaItemsWithStartPosition(
            mediaItems,
            0,
            startPositionMs,
        )
    }

    private fun normalizeSearchKey(query: String): String = query.trim().lowercase()

    private fun cacheSearchResults(query: String, items: List<MediaItem>) {
        synchronized(searchCacheLock) {
            searchResultCache[normalizeSearchKey(query)] = items
        }
    }

    private fun getCachedSearchResults(query: String): List<MediaItem>? =
        synchronized(searchCacheLock) {
            searchResultCache[normalizeSearchKey(query)]
        }

    private fun findCachedSearchItem(mediaId: String): MediaItem? {
        if (mediaId.isBlank()) return null
        return synchronized(searchCacheLock) {
            searchResultCache.values
                .asSequence()
                .flatten()
                .firstOrNull { it.mediaId == mediaId }
        }
    }

    private fun createPlayerSlot(): ManagedPlayerSlot {
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setAudioProcessors(
                    arrayOf(
                        audioCoordinator.createEqualizerAudioProcessor(),
                        audioCoordinator.createFadeAudioProcessor(),
                    ),
                )
                .build()
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(mediaCacheProvider.playbackDataSourceFactory)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                STREAM_MIN_BUFFER_MS,
                STREAM_MAX_BUFFER_MS,
                STREAM_BUFFER_FOR_PLAYBACK_MS,
                STREAM_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .build()

        // Audio focus and ACTION_AUDIO_BECOMING_NOISY are owned once at the service level
        // so dual-player crossfade never self-evicts focus or loses noisy-pause protection.
        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(musicAudioAttributes, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            .build()
        exoPlayer.playbackParameters = PlaybackParameters(
            audioCoordinator.playbackSpeed.value,
            audioCoordinator.playbackPitch.value,
        )

        return ManagedPlayerSlot(
            player = exoPlayer,
            normalizer = MoodLoudnessNormalizer(),
        )
    }

    private fun applyLoudnessToSlot(slot: ManagedPlayerSlot?) {
        slot ?: return
        val currentItem = slot.player.currentMediaItem
        val metadataLoudnessDb = extractLoudnessDbFromExtras(currentItem?.mediaMetadata?.extras)
        val mediaId = currentItem?.mediaId?.takeIf { it.isNotBlank() }
        val mediaUri = currentItem?.localConfiguration?.uri?.toString()
            ?: currentItem?.requestMetadata?.mediaUri?.toString()
        val loudnessDb = metadataLoudnessDb
            ?: mediaId?.let { audioStreamResolver.cachedLoudnessDb(it) }
            ?: mediaUri?.let { audioStreamResolver.cachedLoudnessDb(it) }
        slot.normalizer.apply(
            enabled = audioCoordinator.loudnessNormalizationEnabled.value,
            audioSessionId = slot.player.audioSessionId,
            loudnessDb = loudnessDb,
        )
    }

    private fun ensureCrossfadeWatcherRunning() {
        if (audioCoordinator.crossfadeDurationSec.value <= 0) return
        if (crossfadeWatcherJob?.isActive == true) return
        crossfadeWatcherJob = serviceScope.launch {
            while (isActive) {
                delay(CROSSFADE_POLL_INTERVAL_MS)
                evaluateCrossfadeStep()
            }
        }
    }

    private fun stopCrossfadeWatcher() {
        crossfadeWatcherJob?.cancel()
        crossfadeWatcherJob = null
    }

    private fun evaluateCrossfadeStep() {
        if (isCrossfading) return
        val slot = activeSlot ?: return
        val player = slot.player
        if (!player.isPlaying) return

        val crossfadeSec = audioCoordinator.crossfadeDurationSec.value
        val nextIndex = player.nextMediaItemIndex
        val hasNext = nextIndex != C.INDEX_UNSET && nextIndex in 0 until player.mediaItemCount
        val repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            else -> RepeatMode.OFF
        }
        val durationMs = player.duration
        val currentMediaItem = player.currentMediaItem
        val nextMediaItem = if (hasNext) player.getMediaItemAt(nextIndex) else null
        val isSameAlbum = CrossfadePolicy.isSameAlbumTransition(
            currentAlbumTitle = currentMediaItem?.mediaMetadata?.albumTitle?.toString(),
            currentArtist = currentMediaItem?.mediaMetadata?.artist?.toString(),
            nextAlbumTitle = nextMediaItem?.mediaMetadata?.albumTitle?.toString(),
            nextArtist = nextMediaItem?.mediaMetadata?.artist?.toString(),
        )
        if (!CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = crossfadeSec,
                repeatMode = repeatMode,
                hasNextMediaItem = hasNext,
                trackDurationMs = durationMs,
                suppressCrossfade = audioCoordinator.suppressCrossfadeForSleepTimer,
                shuffleEnabled = player.shuffleModeEnabled,
                allowLinearizedShuffle = true,
                isSameAlbumTransition = isSameAlbum,
            )
        ) {
            return
        }

        val fadeMs = CrossfadePolicy.computeFadeWindowMs(crossfadeSec)
        val remainingWallMs = CrossfadePolicy.computeWallClockRemainingMs(
            durationMs = durationMs,
            positionMs = player.currentPosition,
            playbackSpeed = player.playbackParameters.speed,
        )

        if (remainingWallMs > fadeMs + PRELOAD_HEADROOM_MS) return

        val resolvedNextItem = nextMediaItem ?: return
        val nextId = resolvedNextItem.mediaId
        if (preloadedForNextIndex != nextIndex || preloadedForNextId != nextId) {
            prepareSpareSlot(source = player, startIndex = nextIndex, targetMediaId = nextId)
        }

        val readySpare = spareSlot ?: return
        if (remainingWallMs <= fadeMs &&
            readySpare.player.playbackState == Player.STATE_READY &&
            readySpare.player.currentMediaItem?.mediaId == nextId
        ) {
            val effectiveFadeMs = minOf(fadeMs, remainingWallMs)
            if (effectiveFadeMs < MIN_EFFECTIVE_CROSSFADE_MS) return
            startCrossfadeTransition(fadeMs = effectiveFadeMs, targetMediaId = nextId)
        }
    }

    private fun prepareSpareSlot(
        source: ExoPlayer,
        startIndex: Int,
        targetMediaId: String,
    ) {
        val spare = spareSlot ?: createPlayerSlot().also { spareSlot = it }
        val items = ArrayList<MediaItem>(source.mediaItemCount)
        for (index in 0 until source.mediaItemCount) {
            items += source.getMediaItemAt(index)
        }
        spare.player.volume = 0f
        spare.player.repeatMode = source.repeatMode
        spare.player.playbackParameters = source.playbackParameters
        spare.player.setMediaItems(items, startIndex, 0L)
        spare.player.shuffleModeEnabled = source.shuffleModeEnabled
        if (source.shuffleModeEnabled) {
            extractShuffledOrderIndices(source, items.size)?.let { shuffledIndices ->
                spare.player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(shuffledIndices, 0L))
            }
        }
        spare.player.prepare()
        preloadedForNextIndex = startIndex
        preloadedForNextId = targetMediaId
    }

    private fun extractShuffledOrderIndices(source: ExoPlayer, expectedSize: Int): IntArray? {
        val timeline = source.currentTimeline
        if (timeline.isEmpty || timeline.windowCount != expectedSize) return null
        val order = IntArray(expectedSize)
        var idx = timeline.getFirstWindowIndex(/* shuffleModeEnabled = */ true)
        var pos = 0
        while (idx != C.INDEX_UNSET && pos < expectedSize) {
            order[pos++] = idx
            idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, /* shuffleModeEnabled = */ true)
        }
        return if (pos == expectedSize) order else null
    }

    private fun startCrossfadeTransition(fadeMs: Long, targetMediaId: String) {
        val outgoing = activeSlot ?: return
        val incoming = spareSlot ?: return
        if (outgoing.released || incoming.released) return
        if (!requestServiceAudioFocus()) return
        isCrossfading = true
        crossfadeTargetMediaId = targetMediaId

        incoming.player.repeatMode = outgoing.player.repeatMode
        incoming.player.playbackParameters = outgoing.player.playbackParameters
        incoming.player.volume = 0f
        incoming.player.play()
        applyLoudnessToSlot(incoming)

        outgoing.player.removeListener(activePlayerListener)
        incoming.player.addListener(activePlayerListener)
        audioCoordinator.markCrossfadeTransition(targetMediaId)
        mediaLibrarySession?.setPlayer(incoming.player)
        activeSlot = incoming
        spareSlot = outgoing

        crossfadeRampJob?.cancel()
        crossfadeRampJob = serviceScope.launch {
            try {
                val steps = (fadeMs / CROSSFADE_RAMP_STEP_MS).toInt().coerceAtLeast(1)
                val stepDelayMs = (fadeMs / steps).coerceAtLeast(1L)
                for (step in 1..steps) {
                    if (outgoing.released || incoming.released) break
                    val progress = step.toFloat() / steps.toFloat()
                    val (outGain, inGain) = CrossfadePolicy.computeEqualPowerGains(progress)
                    runCatching { outgoing.player.volume = outGain }
                    runCatching { incoming.player.volume = inGain }
                    delay(stepDelayMs)
                }
            } finally {
                if (!incoming.released) {
                    runCatching { incoming.player.volume = 1f }
                }
                if (!outgoing.released) {
                    runCatching {
                        outgoing.player.pause()
                        outgoing.player.clearMediaItems()
                        outgoing.player.volume = 1f
                    }
                    runCatching { outgoing.normalizer.release() }
                }
                isCrossfading = false
                crossfadeTargetMediaId = null
                clearPreloadState()
            }
        }
    }

    private fun cancelCrossfadeAndResetSpare() {
        crossfadeRampJob?.cancel()
        crossfadeRampJob = null
        activeSlot?.takeIf { !it.released }?.let { slot ->
            runCatching { slot.player.volume = 1f }
        }
        spareSlot?.takeIf { !it.released }?.let { slot ->
            runCatching {
                slot.player.pause()
                slot.player.clearMediaItems()
                slot.player.volume = 1f
            }
            runCatching { slot.normalizer.release() }
        }
        isCrossfading = false
        crossfadeTargetMediaId = null
        clearPreloadState()
    }

    private fun releaseSpareSlot() {
        crossfadeRampJob?.cancel()
        crossfadeRampJob = null
        val spare = spareSlot ?: return
        spareSlot = null
        spare.released = true
        runCatching {
            spare.normalizer.release()
            spare.player.release()
        }
    }

    private fun clearPreloadState() {
        preloadedForNextIndex = C.INDEX_UNSET
        preloadedForNextId = null
        if (!isCrossfading) {
            spareSlot?.takeIf { !it.released }?.player?.run {
                runCatching {
                    stop()
                    clearMediaItems()
                }
            }
        }
    }

    private fun <T> launchFutureResult(
        context: CoroutineContext = Dispatchers.IO,
        onError: ((Throwable) -> T)? = null,
        block: suspend () -> T,
    ): ListenableFuture<T> = Companion.launchFutureResult(
        scope = serviceScope,
        context = context,
        onError = onError,
        block = block,
    )

    private fun createMainActivityPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING, true)
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val CROSSFADE_POLL_INTERVAL_MS = 200L
        private const val CROSSFADE_RAMP_STEP_MS = 25L
        private const val PRELOAD_HEADROOM_MS = 5_000L
        private const val MIN_EFFECTIVE_CROSSFADE_MS = 500L
        private const val AUDIO_FOCUS_DUCK_GAIN = 0.25f
        private const val MAX_AUTO_SEARCH_RESULTS = 20
        private const val MAX_CACHED_SEARCH_QUERIES = 16
        private const val MAX_RESUMPTION_QUEUE_SIZE = 25
        private const val STREAM_MIN_BUFFER_MS = 12_000
        private const val STREAM_MAX_BUFFER_MS = 25_000
        private const val STREAM_BUFFER_FOR_PLAYBACK_MS = 1_500
        private const val STREAM_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_000
        const val EXTRA_LOUDNESS_DB = "com.mood.app.EXTRA_LOUDNESS_DB"

        internal fun <T> launchFutureResult(
            scope: CoroutineScope,
            context: CoroutineContext = Dispatchers.IO,
            onError: ((Throwable) -> T)? = null,
            block: suspend () -> T,
        ): ListenableFuture<T> {
            val future = SettableFuture.create<T>()
            val job = scope.launch(context) {
                try {
                    future.set(block())
                } catch (ce: CancellationException) {
                    future.cancel(false)
                    throw ce
                } catch (t: Throwable) {
                    if (onError != null) {
                        future.set(onError(t))
                    } else {
                        future.setException(t)
                    }
                }
            }
            job.invokeOnCompletion { cause ->
                if (!future.isDone) {
                    if (cause is CancellationException) {
                        future.cancel(false)
                    } else {
                        future.setException(
                            cause ?: IllegalStateException("Async MediaLibrarySession callback failed without result"),
                        )
                    }
                }
            }
            return future
        }

        internal fun performTaskRemovedShutdown(
            activePlayer: Player?,
            sessionPlayer: Player? = null,
            stopCrossfadeAndReleaseSpare: () -> Unit,
            abandonAudioFocus: () -> Unit,
            stopForegroundAndRemoveNotification: () -> Unit,
            stopService: () -> Unit,
        ) {
            runCatching { stopCrossfadeAndReleaseSpare() }

            val playersToStop = buildList<Player> {
                activePlayer?.let(::add)
                if (sessionPlayer != null && sessionPlayer !== activePlayer) {
                    add(sessionPlayer)
                }
            }
            playersToStop.forEach { player ->
                runCatching { player.playWhenReady = false }
                runCatching { player.pause() }
                runCatching { player.stop() }
                runCatching { player.clearMediaItems() }
            }

            runCatching { abandonAudioFocus() }
            runCatching { stopForegroundAndRemoveNotification() }
            runCatching { stopService() }
        }
    }
}
