package com.mood.app

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mood.app.data.remote.cloud.MoodJamClient
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistShareHelper
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AppUpdateChecker
import com.mood.app.domain.repository.AppUpdateInstaller
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.feature.auth.AuthScreen
import com.mood.app.feature.player.MiniPlayerBar
import com.mood.app.feature.player.NowPlayingScreen
import com.mood.app.feature.player.PlayerViewModel
import com.mood.app.feature.widget.MoodWidgetUpdater
import com.mood.app.media.download.DownloadCommandDispatcher
import com.mood.app.ui.components.ForceUpdateScreen
import com.mood.app.ui.components.OptionalUpdateDialog
import com.mood.app.ui.motion.MoodMotion
import com.mood.app.ui.navigation.LocalShowUndoSnackbar
import com.mood.app.ui.navigation.MainScaffold
import com.mood.app.ui.navigation.MoodNavHost
import com.mood.app.ui.navigation.MoodRoute
import com.mood.app.ui.navigation.navigateToArtistSearch
import com.mood.app.ui.navigation.navigateToBottomTab
import com.mood.app.ui.permissions.NotificationPermissionEffect
import com.mood.app.ui.theme.LocalIsTabletopPosture
import com.mood.app.ui.theme.MoodTheme
import com.mood.app.ui.theme.accentColor
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import java.net.URI
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Extracts and validates the share ID from a universal MOOD shared playlist deep link
 * (`mood://playlist/shared/{shareId}`).
 */
fun extractSharedPlaylistId(uri: Uri?): String? =
    extractSharedPlaylistId(uri?.toString())

/** Pure Kotlin URI parser backing [extractSharedPlaylistId] for JVM unit testability. */
fun extractSharedPlaylistId(rawUri: String?): String? {
    val raw = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!parsed.scheme.equals("mood", ignoreCase = true)) return null
    if (!parsed.host.equals("playlist", ignoreCase = true)) return null
    val segments = parsed.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
    if (segments.size != 2 || !segments[0].equals("shared", ignoreCase = true)) return null
    val shareId = segments[1].trim()
    return shareId.takeIf { PlaylistShareHelper.isValidShareId(it) }
}

/** Coordinates app-level session lifecycle (sync, deep links, playback restore/clear) and active mood theme. */
@HiltViewModel
class MainSessionViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val playerRepository: PlayerRepository,
    private val musicRepository: MusicRepository,
    private val settingsRepository: SettingsRepository,
    private val downloadCommandDispatcher: DownloadCommandDispatcher,
    private val appUpdateChecker: AppUpdateChecker,
    private val appUpdateInstaller: AppUpdateInstaller,
    private val moodJamClient: MoodJamClient,
    moodWidgetUpdater: MoodWidgetUpdater,
) : ViewModel() {

    val currentUser: StateFlow<UserProfile?> = authRepository.currentUser
    val updateDownloadState: StateFlow<AppUpdateDownloadState> = appUpdateInstaller.downloadState

    val themeMode: StateFlow<AppThemeMode> = settingsRepository.settings
        .map { it.themeMode }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AppThemeMode.DARK,
        )

    val skippedUpdateVersionCode: StateFlow<Int> = settingsRepository.settings
        .map { it.skippedUpdateVersionCode }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = 0,
        )

    val offlineModeEnabled: StateFlow<Boolean> = settingsRepository.settings
        .map { it.offlineModeEnabled }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = false,
        )

    fun disableOfflineMode() {
        viewModelScope.launch {
            settingsRepository.setOfflineModeEnabled(false)
            _events.trySend("Mode Offline dimatikan")
        }
    }

    private val _activeMood = MutableStateFlow(MoodCategory.CHILL)
    val activeMood: StateFlow<MoodCategory> = _activeMood.asStateFlow()

    private val pendingDeepLinkTrackId = MutableStateFlow<String?>(null)
    private val pendingCloudSharedPlaylistId = MutableStateFlow<String?>(null)
    private val _pendingSharedPlaylistId = MutableStateFlow<String?>(null)
    val pendingSharedPlaylistId: StateFlow<String?> = _pendingSharedPlaylistId.asStateFlow()
    private val _pendingImportedPlaylistId = MutableStateFlow<String?>(null)
    val pendingImportedPlaylistId: StateFlow<String?> = _pendingImportedPlaylistId.asStateFlow()
    private val _pendingOpenNowPlaying = MutableStateFlow(false)
    val pendingOpenNowPlaying: StateFlow<Boolean> = _pendingOpenNowPlaying.asStateFlow()
    private val _pendingOpenDownloads = MutableStateFlow(false)
    val pendingOpenDownloads: StateFlow<Boolean> = _pendingOpenDownloads.asStateFlow()
    private val _pendingAppUpdate = MutableStateFlow<AppUpdateStatus.UpdateAvailable?>(null)
    val pendingAppUpdate: StateFlow<AppUpdateStatus.UpdateAvailable?> = _pendingAppUpdate.asStateFlow()
    private val _isResolvingDeepLink = MutableStateFlow(false)
    val isResolvingDeepLink: StateFlow<Boolean> = _isResolvingDeepLink.asStateFlow()
    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()
    private val _optionalUpdateDismissed = MutableStateFlow(false)
    val optionalUpdateDismissed: StateFlow<Boolean> = _optionalUpdateDismissed.asStateFlow()
    private val _sessionExpiredMessage = MutableStateFlow<String?>(null)
    val sessionExpiredMessage: StateFlow<String?> = _sessionExpiredMessage.asStateFlow()
    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    fun dismissSessionExpiredMessage() {
        _sessionExpiredMessage.value = null
    }

    private var lastSyncedUid: String? = null
    private var syncJob: Job? = null
    private var restoreJob: Job? = null
    private var deepLinkTrackJob: Job? = null
    private var cloudSharedPlaylistJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null

    init {
        moodWidgetUpdater.ensureObserving()
        recheckAppUpdate()
        viewModelScope.launch {
            authRepository.sessionExpiredEvents.collect {
                _sessionExpiredMessage.value = "Sesi akunmu berakhir. Silakan masuk kembali untuk melanjutkan."
            }
        }
        viewModelScope.launch {
            authRepository.currentUser
                .distinctUntilChangedBy { it?.uid }
                .collect { user ->
                    val uid = user?.uid
                    if (uid != null && uid != lastSyncedUid) {
                        _sessionExpiredMessage.value = null
                        lastSyncedUid = uid
                        syncJob?.cancel()
                        restoreJob?.cancel()
                        recheckAppUpdate(force = true)
                        downloadCommandDispatcher.resumeDownloads()
                        syncJob = launch { libraryRepository.syncFromRemote(uid) }
                        restoreJob = launch {
                            // Do not clobber a cold-start mood://track/{id} deep link.
                            if (pendingDeepLinkTrackId.value == null) {
                                playerRepository.restoreForUser(uid)
                            }
                        }
                    } else if (uid == null && lastSyncedUid != null) {
                        lastSyncedUid = null
                        syncJob?.cancel()
                        syncJob = null
                        restoreJob?.cancel()
                        restoreJob = null
                        deepLinkTrackJob?.cancel()
                        deepLinkTrackJob = null
                        cloudSharedPlaylistJob?.cancel()
                        cloudSharedPlaylistJob = null
                        _pendingOpenNowPlaying.value = false
                        _pendingOpenDownloads.value = false
                        // Drain buffered events so pre-logout messages never leak into the next user.
                        while (_events.tryReceive().isSuccess) {
                            // intentionally drained
                        }
                        downloadCommandDispatcher.pauseAllDownloads()
                        playerRepository.stopAndClearOnLogout()
                    }
                }
        }

        viewModelScope.launch {
            combine(
                authRepository.currentUser.distinctUntilChangedBy { it?.uid },
                pendingDeepLinkTrackId,
            ) { user, trackId ->
                user?.uid to trackId
            }.collect { (uid, trackId) ->
                if (uid != null && trackId != null) {
                    pendingDeepLinkTrackId.value = null
                    restoreJob?.cancel()
                    deepLinkTrackJob?.cancel()
                    deepLinkTrackJob = launch { openSharedTrack(trackId) }
                }
            }
        }

        viewModelScope.launch {
            combine(
                authRepository.currentUser.distinctUntilChangedBy { it?.uid },
                pendingCloudSharedPlaylistId,
            ) { user, shareId ->
                user?.uid to shareId
            }.collect { (uid, shareId) ->
                if (uid != null && shareId != null) {
                    pendingCloudSharedPlaylistId.value = null
                    cloudSharedPlaylistJob?.cancel()
                    cloudSharedPlaylistJob = launch { importCloudSharedPlaylist(uid, shareId) }
                }
            }
        }
    }

    fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING, false)) {
            _pendingOpenNowPlaying.value = true
            intent.removeExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING)
        }
        if (intent.getBooleanExtra(MainActivity.EXTRA_OPEN_DOWNLOADS, false)) {
            _pendingOpenDownloads.value = true
            intent.removeExtra(MainActivity.EXTRA_OPEN_DOWNLOADS)
        }
        if (intent.action != Intent.ACTION_VIEW) return
        val cloudShareId = extractSharedPlaylistId(intent.data)
        if (cloudShareId != null) {
            pendingCloudSharedPlaylistId.value = cloudShareId
            return
        }
        val dataString = intent.dataString
        val trackId = TrackShareHelper.parseDeepLinkTrackId(dataString)
        if (trackId != null) {
            pendingDeepLinkTrackId.value = trackId
            return
        }
        val shareId = PlaylistShareHelper.parseDeepLinkShareId(dataString)
        if (shareId != null) {
            _pendingSharedPlaylistId.value = shareId
        }
    }

    fun consumePendingSharedPlaylistId() {
        _pendingSharedPlaylistId.value = null
    }

    fun consumePendingImportedPlaylistId() {
        _pendingImportedPlaylistId.value = null
    }

    fun consumePendingOpenNowPlaying() {
        _pendingOpenNowPlaying.value = false
    }

    fun consumePendingOpenDownloads() {
        _pendingOpenDownloads.value = false
    }

    private suspend fun importCloudSharedPlaylist(userId: String, shareId: String) {
        if (!moodJamClient.isEnabled) {
            _events.trySend("MOOD Cloud belum dikonfigurasi untuk membuka playlist bersama.")
            return
        }
        _isResolvingDeepLink.value = true
        try {
            moodJamClient.fetchSharedPlaylist(shareId).fold(
                onSuccess = { snapshot ->
                    val playlistToImport = Playlist(
                        id = snapshot.shareId,
                        name = snapshot.title.ifBlank { "Shared Playlist" },
                        description = snapshot.description.ifBlank {
                            snapshot.creatorName.trim().takeIf { it.isNotEmpty() }
                                ?.let { "Dibagikan oleh $it" }
                                .orEmpty()
                        },
                        artworkUrl = snapshot.tracks.firstOrNull()?.artworkUrl?.takeIf { it.isNotBlank() },
                        source = PlaylistSource.USER_LIBRARY,
                        tracks = snapshot.tracks,
                        trackCount = snapshot.tracks.size,
                    )
                    libraryRepository.importSharedPlaylist(userId, playlistToImport).fold(
                        onSuccess = { saved ->
                            _events.trySend("Playlist \"${saved.name}\" (${saved.trackCount} lagu) disimpan ke Koleksi.")
                            _pendingImportedPlaylistId.value = saved.id
                        },
                        onFailure = {
                            _events.trySend("Gagal menyimpan playlist \"${playlistToImport.name}\" ke Koleksi.")
                        },
                    )
                },
                onFailure = {
                    _events.trySend("Gagal memuat playlist bersama. Tautan mungkin tidak valid atau kedaluwarsa.")
                },
            )
        } finally {
            _isResolvingDeepLink.value = false
        }
    }

    private suspend fun openSharedTrack(trackId: String) {
        _isResolvingDeepLink.value = true
        try {
            musicRepository.getTrackById(trackId).fold(
                onSuccess = { track ->
                    if (track != null) {
                        playerRepository.playQueue(listOf(track), startIndex = 0)
                        _events.trySend("Memutar \"${track.title}\"")
                    } else {
                        _events.trySend("Lagu yang dibagikan tidak ditemukan.")
                    }
                },
                onFailure = {
                    _events.trySend("Gagal membuka tautan lagu.")
                },
            )
        } finally {
            _isResolvingDeepLink.value = false
        }
    }

    fun onMoodChanged(mood: MoodCategory) {
        _activeMood.value = mood
    }

    fun recheckAppUpdate(force: Boolean = false) {
        if (!force && _isCheckingUpdate.value) return
        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            _isCheckingUpdate.value = true
            try {
                when (val status = appUpdateChecker.checkForUpdate()) {
                    is AppUpdateStatus.UpdateAvailable -> {
                        val previousVersionCode = _pendingAppUpdate.value?.latestVersionCode
                        _pendingAppUpdate.value = status
                        if (status.isMandatory || previousVersionCode != status.latestVersionCode) {
                            _optionalUpdateDismissed.value = false
                        }
                    }

                    is AppUpdateStatus.UpToDate -> {
                        _pendingAppUpdate.value = null
                        _optionalUpdateDismissed.value = false
                    }

                    is AppUpdateStatus.NotConfigured,
                    is AppUpdateStatus.Error -> Unit
                }
            } finally {
                _isCheckingUpdate.value = false
            }
        }
    }

    fun dismissOptionalUpdate() {
        val current = _pendingAppUpdate.value ?: return
        if (!current.isMandatory) {
            appUpdateInstaller.resetState()
            _optionalUpdateDismissed.value = true
        }
    }

    fun skipOptionalUpdateVersion() {
        val current = _pendingAppUpdate.value ?: return
        if (current.isMandatory) return
        appUpdateInstaller.resetState()
        _optionalUpdateDismissed.value = true
        viewModelScope.launch {
            settingsRepository.setSkippedUpdateVersionCode(current.latestVersionCode)
        }
    }

    fun startInAppUpdateDownload(
        update: AppUpdateStatus.UpdateAvailable,
        onFallbackToBrowser: (String) -> Unit,
    ) {
        if (!appUpdateInstaller.supportsInAppDownload(update)) {
            onFallbackToBrowser(update.downloadUrl)
            return
        }
        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            val result = appUpdateInstaller.downloadAndVerify(update)
            if (result is AppUpdateDownloadState.ReadyToInstall) {
                val launched = appUpdateInstaller.launchInstaller(result.apkFilePath)
                if (!launched) {
                    _events.trySend("Gagal membuka installer Android.")
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        appUpdateInstaller.cancelDownload()
    }

    fun installDownloadedApk(apkFilePath: String) {
        if (!appUpdateInstaller.launchInstaller(apkFilePath)) {
            if (!appUpdateInstaller.canInstallPackages()) {
                appUpdateInstaller.openUnknownSourcesSettings()
            } else {
                _events.trySend("Gagal membuka paket APK pembaruan.")
            }
        }
    }

    fun openInstallUnknownSourcesSettings() {
        if (!appUpdateInstaller.openUnknownSourcesSettings()) {
            _events.trySend("Buka Pengaturan perangkat untuk mengizinkan pemasangan APK.")
        }
    }
}

/** Single-activity host for the MOOD Compose UI. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val sessionViewModel: MainSessionViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        // Process launch intent only on fresh creation so screen rotation / config changes never
        // replay an old ACTION_VIEW deep link and interrupt active playback.
        if (savedInstanceState == null) {
            sessionViewModel.handleIncomingIntent(intent)
        }
        setContent {
            val currentUser by sessionViewModel.currentUser.collectAsStateWithLifecycle()
            val activeMood by sessionViewModel.activeMood.collectAsStateWithLifecycle()
            val themeMode by sessionViewModel.themeMode.collectAsStateWithLifecycle()
            val pendingSharedPlaylistId by sessionViewModel.pendingSharedPlaylistId.collectAsStateWithLifecycle()
            val pendingImportedPlaylistId by sessionViewModel.pendingImportedPlaylistId.collectAsStateWithLifecycle()
            val pendingOpenNowPlaying by sessionViewModel.pendingOpenNowPlaying.collectAsStateWithLifecycle()
            val pendingOpenDownloads by sessionViewModel.pendingOpenDownloads.collectAsStateWithLifecycle()
            val pendingAppUpdate by sessionViewModel.pendingAppUpdate.collectAsStateWithLifecycle()
            val isCheckingUpdate by sessionViewModel.isCheckingUpdate.collectAsStateWithLifecycle()
            val optionalUpdateDismissed by sessionViewModel.optionalUpdateDismissed.collectAsStateWithLifecycle()
            val skippedUpdateVersionCode by sessionViewModel.skippedUpdateVersionCode.collectAsStateWithLifecycle()
            val offlineModeEnabled by sessionViewModel.offlineModeEnabled.collectAsStateWithLifecycle()
            val isResolvingDeepLink by sessionViewModel.isResolvingDeepLink.collectAsStateWithLifecycle()
            val sessionExpiredMessage by sessionViewModel.sessionExpiredMessage.collectAsStateWithLifecycle()
            val updateDownloadState by sessionViewModel.updateDownloadState.collectAsStateWithLifecycle()
            val isMandatoryUpdateBlocking = pendingAppUpdate?.isMandatory == true
            var isNowPlayingRoute by remember { mutableStateOf(false) }

            LaunchedEffect(currentUser?.uid) {
                if (currentUser == null) {
                    isNowPlayingRoute = false
                }
            }

            // Force dark system bars whenever a dark-surface route (NowPlaying or ForceUpdate) is active.
            val useLightSystemBars = themeMode == AppThemeMode.LIGHT &&
                !isMandatoryUpdateBlocking &&
                !isNowPlayingRoute

            LaunchedEffect(useLightSystemBars) {
                val barStyle = if (useLightSystemBars) {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
            }

            val isTabletopPosture by produceState(initialValue = false, key1 = this@MainActivity) {
                WindowInfoTracker.getOrCreate(this@MainActivity)
                    .windowLayoutInfo(this@MainActivity)
                    .collect { layoutInfo ->
                        value = layoutInfo.displayFeatures
                            .filterIsInstance<FoldingFeature>()
                            .any { feature ->
                                feature.state == FoldingFeature.State.HALF_OPENED &&
                                    feature.orientation == FoldingFeature.Orientation.HORIZONTAL
                            }
                    }
            }

            CompositionLocalProvider(LocalIsTabletopPosture provides isTabletopPosture) {
                MoodTheme(
                    activeMoodAccent = activeMood.accentColor(),
                    themeMode = themeMode,
                ) {
                MoodApp(
                    currentUser = currentUser,
                    sessionExpiredMessage = sessionExpiredMessage,
                    onDismissSessionExpiredMessage = sessionViewModel::dismissSessionExpiredMessage,
                    sessionEvents = sessionViewModel.events,
                    pendingSharedPlaylistId = pendingSharedPlaylistId,
                    onConsumeSharedPlaylistId = sessionViewModel::consumePendingSharedPlaylistId,
                    pendingImportedPlaylistId = pendingImportedPlaylistId,
                    onConsumeImportedPlaylistId = sessionViewModel::consumePendingImportedPlaylistId,
                    pendingOpenNowPlaying = pendingOpenNowPlaying,
                    onConsumeOpenNowPlaying = sessionViewModel::consumePendingOpenNowPlaying,
                    pendingOpenDownloads = pendingOpenDownloads,
                    onConsumeOpenDownloads = sessionViewModel::consumePendingOpenDownloads,
                    onMoodChanged = sessionViewModel::onMoodChanged,
                    onNowPlayingRouteChanged = { isNowPlayingRoute = it },
                    isOfflineMode = offlineModeEnabled,
                    isResolvingDeepLink = isResolvingDeepLink,
                    onDisableOfflineMode = sessionViewModel::disableOfflineMode,
                    pendingUpdate = pendingAppUpdate,
                    isCheckingUpdate = isCheckingUpdate,
                    optionalDismissed = optionalUpdateDismissed,
                    skippedUpdateVersionCode = skippedUpdateVersionCode,
                    updateDownloadState = updateDownloadState,
                    onDownloadUpdate = { update ->
                        sessionViewModel.startInAppUpdateDownload(
                            update = update,
                            onFallbackToBrowser = ::openUpdateDownloadUrl,
                        )
                    },
                    onCancelDownload = sessionViewModel::cancelUpdateDownload,
                    onInstallApk = sessionViewModel::installDownloadedApk,
                    onOpenInstallSettings = sessionViewModel::openInstallUnknownSourcesSettings,
                    onOpenBrowserFallback = { update -> openUpdateDownloadUrl(update.downloadUrl) },
                    onRecheckUpdate = { sessionViewModel.recheckAppUpdate(force = true) },
                    onDismissOptionalUpdate = sessionViewModel::dismissOptionalUpdate,
                    onSkipOptionalUpdateVersion = sessionViewModel::skipOptionalUpdateVersion,
                )
            }
            }
        }
    }

    private fun openUpdateDownloadUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return
        runCatching {
            val uri = Uri.parse(trimmed)
            if (uri.scheme.equals("https", ignoreCase = true)) {
                val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(viewIntent)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sessionViewModel.handleIncomingIntent(intent)
    }

    companion object {
        const val EXTRA_OPEN_NOW_PLAYING = "com.mood.app.EXTRA_OPEN_NOW_PLAYING"
        const val EXTRA_OPEN_DOWNLOADS = "com.mood.app.EXTRA_OPEN_DOWNLOADS"
    }
}

@Composable
private fun MoodApp(
    currentUser: UserProfile?,
    sessionExpiredMessage: String?,
    onDismissSessionExpiredMessage: () -> Unit,
    sessionEvents: Flow<String>,
    pendingSharedPlaylistId: String?,
    onConsumeSharedPlaylistId: () -> Unit,
    pendingImportedPlaylistId: String?,
    onConsumeImportedPlaylistId: () -> Unit,
    pendingOpenNowPlaying: Boolean,
    onConsumeOpenNowPlaying: () -> Unit,
    pendingOpenDownloads: Boolean,
    onConsumeOpenDownloads: () -> Unit,
    onMoodChanged: (MoodCategory) -> Unit,
    onNowPlayingRouteChanged: (Boolean) -> Unit,
    isOfflineMode: Boolean,
    isResolvingDeepLink: Boolean,
    onDisableOfflineMode: () -> Unit,
    pendingUpdate: AppUpdateStatus.UpdateAvailable?,
    isCheckingUpdate: Boolean,
    optionalDismissed: Boolean,
    skippedUpdateVersionCode: Int,
    updateDownloadState: AppUpdateDownloadState,
    onDownloadUpdate: (AppUpdateStatus.UpdateAvailable) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallApk: (String) -> Unit,
    onOpenInstallSettings: () -> Unit,
    onOpenBrowserFallback: (AppUpdateStatus.UpdateAvailable) -> Unit,
    onRecheckUpdate: () -> Unit,
    onDismissOptionalUpdate: () -> Unit,
    onSkipOptionalUpdateVersion: () -> Unit,
) {
    if (pendingUpdate != null && pendingUpdate.isMandatory) {
        ForceUpdateScreen(
            update = pendingUpdate,
            isRechecking = isCheckingUpdate,
            downloadState = updateDownloadState,
            onDownloadUpdate = { onDownloadUpdate(pendingUpdate) },
            onCancelDownload = onCancelDownload,
            onInstallApk = onInstallApk,
            onOpenInstallSettings = onOpenInstallSettings,
            onOpenBrowserFallback = { onOpenBrowserFallback(pendingUpdate) },
            onRecheck = onRecheckUpdate,
        )
        return
    }

    AuthGate(
        currentUser = currentUser,
        sessionExpiredMessage = sessionExpiredMessage,
        onDismissSessionExpiredMessage = onDismissSessionExpiredMessage,
        sessionEvents = sessionEvents,
        pendingSharedPlaylistId = pendingSharedPlaylistId,
        onConsumeSharedPlaylistId = onConsumeSharedPlaylistId,
        pendingImportedPlaylistId = pendingImportedPlaylistId,
        onConsumeImportedPlaylistId = onConsumeImportedPlaylistId,
        pendingOpenNowPlaying = pendingOpenNowPlaying,
        onConsumeOpenNowPlaying = onConsumeOpenNowPlaying,
        pendingOpenDownloads = pendingOpenDownloads,
        onConsumeOpenDownloads = onConsumeOpenDownloads,
        onMoodChanged = onMoodChanged,
        onNowPlayingRouteChanged = onNowPlayingRouteChanged,
        isOfflineMode = isOfflineMode,
        isResolvingDeepLink = isResolvingDeepLink,
        onDisableOfflineMode = onDisableOfflineMode,
    )

    if (
        currentUser != null &&
        pendingUpdate != null &&
        !optionalDismissed &&
        pendingUpdate.latestVersionCode > skippedUpdateVersionCode
    ) {
        OptionalUpdateDialog(
            update = pendingUpdate,
            downloadState = updateDownloadState,
            onDownloadUpdate = { onDownloadUpdate(pendingUpdate) },
            onCancelDownload = onCancelDownload,
            onInstallApk = onInstallApk,
            onOpenInstallSettings = onOpenInstallSettings,
            onOpenBrowserFallback = { onOpenBrowserFallback(pendingUpdate) },
            onDismiss = onDismissOptionalUpdate,
            onSkipThisVersion = onSkipOptionalUpdateVersion,
        )
    }
}

@Composable
private fun AuthGate(
    currentUser: UserProfile?,
    sessionExpiredMessage: String?,
    onDismissSessionExpiredMessage: () -> Unit,
    sessionEvents: Flow<String>,
    pendingSharedPlaylistId: String?,
    onConsumeSharedPlaylistId: () -> Unit,
    pendingImportedPlaylistId: String?,
    onConsumeImportedPlaylistId: () -> Unit,
    pendingOpenNowPlaying: Boolean,
    onConsumeOpenNowPlaying: () -> Unit,
    pendingOpenDownloads: Boolean,
    onConsumeOpenDownloads: () -> Unit,
    onMoodChanged: (MoodCategory) -> Unit,
    onNowPlayingRouteChanged: (Boolean) -> Unit,
    isOfflineMode: Boolean,
    isResolvingDeepLink: Boolean,
    onDisableOfflineMode: () -> Unit,
) {
    if (currentUser == null) {
        AuthScreen(
            sessionExpiredMessage = sessionExpiredMessage,
            onDismissSessionExpiredMessage = onDismissSessionExpiredMessage,
        )
    } else {
        key(currentUser.uid) {
            val navController = rememberNavController()
            val snackbarHostState = remember { SnackbarHostState() }
            val backStackEntry by navController.currentBackStackEntryAsState()
            val currentDestination = backStackEntry?.destination
            val isNowPlaying = currentDestination?.hasRoute(MoodRoute.NowPlaying::class) == true
            val isOnSearchTab = currentDestination?.hasRoute(MoodRoute.Search::class) == true
            var isSearchOverlayActive by remember { mutableStateOf(false) }

            LaunchedEffect(isNowPlaying) {
                onNowPlayingRouteChanged(isNowPlaying)
            }
            LaunchedEffect(isOnSearchTab) {
                if (!isOnSearchTab) {
                    isSearchOverlayActive = false
                }
            }
            val playerViewModel: PlayerViewModel = hiltViewModel()
            val lifecycleOwner = LocalLifecycleOwner.current

            LaunchedEffect(playerViewModel, lifecycleOwner) {
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    playerViewModel.events.collect { message ->
                        launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                }
            }

            LaunchedEffect(sessionEvents, lifecycleOwner) {
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    sessionEvents.collect { message ->
                        launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                }
            }

            LaunchedEffect(pendingSharedPlaylistId) {
                val shareId = pendingSharedPlaylistId ?: return@LaunchedEffect
                onConsumeSharedPlaylistId()
                navController.navigate(
                    MoodRoute.PlaylistDetail(
                        playlistId = shareId,
                        source = PlaylistSource.SHARED_SNAPSHOT.name,
                    ),
                ) {
                    launchSingleTop = true
                }
            }

            LaunchedEffect(pendingImportedPlaylistId) {
                val playlistId = pendingImportedPlaylistId ?: return@LaunchedEffect
                onConsumeImportedPlaylistId()
                navController.navigate(
                    MoodRoute.PlaylistDetail(
                        playlistId = playlistId,
                        source = PlaylistSource.USER_LIBRARY.name,
                    ),
                ) {
                    launchSingleTop = true
                }
            }

            LaunchedEffect(pendingOpenNowPlaying) {
                if (pendingOpenNowPlaying) {
                    onConsumeOpenNowPlaying()
                    navController.navigate(MoodRoute.NowPlaying) {
                        launchSingleTop = true
                    }
                }
            }

            NotificationPermissionObserver(playerViewModel = playerViewModel)

            val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            // MOT-002: single-owner MiniPlayer visibility (emits only when visibility boolean changes, zero 2Hz churn).
            val miniPlayerVisibleFlow = remember(playerViewModel) {
                playerViewModel.uiState
                    .map { it.isMiniPlayerVisible }
                    .distinctUntilChanged()
            }
            val isMiniPlayerVisible by miniPlayerVisibleFlow.collectAsStateWithLifecycle(initialValue = false)

            Box(modifier = Modifier.fillMaxSize()) {
                MainScaffold(
                    currentDestination = currentDestination,
                    onNavigateToTab = { route -> navController.navigateToBottomTab(route) },
                    snackbarHostState = snackbarHostState,
                    showBottomBar = !isNowPlaying && !(isSearchOverlayActive && isImeVisible),
                    showMiniPlayer = !isNowPlaying && isMiniPlayerVisible,
                    isOfflineMode = isOfflineMode,
                    showOfflineBanner = isOfflineMode && !isNowPlaying,
                    onDisableOfflineMode = onDisableOfflineMode,
                    miniPlayerContent = {
                        MiniPlayerSlot(
                            playerViewModel = playerViewModel,
                            onOpenNowPlaying = {
                                navController.navigate(MoodRoute.NowPlaying) {
                                    launchSingleTop = true
                                }
                            },
                        )
                    },
                ) { innerPadding ->
                    MoodNavHost(
                        navController = navController,
                        innerPadding = innerPadding,
                        snackbarHostState = snackbarHostState,
                        onMoodChanged = onMoodChanged,
                        onSearchActiveChanged = { active -> isSearchOverlayActive = active },
                        pendingOpenDownloads = pendingOpenDownloads,
                        onConsumeOpenDownloads = onConsumeOpenDownloads,
                        onOpenNowPlaying = {
                            navController.navigate(MoodRoute.NowPlaying) {
                                launchSingleTop = true
                            }
                        },
                        nowPlayingContent = { contentPadding, onBack ->
                            NowPlayingScreen(
                                viewModel = playerViewModel,
                                contentPadding = contentPadding,
                                onBack = onBack,
                                onOpenArtistSearch = {
                                    navController.navigateToArtistSearch()
                                },
                                onOpenArtistDetail = { artistName, channelId ->
                                    navController.navigate(
                                        MoodRoute.ArtistDetail(
                                            artistName = artistName,
                                            channelId = channelId,
                                        ),
                                    ) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenAlbumDetail = { albumId, albumTitle, artistName ->
                                    navController.navigate(
                                        MoodRoute.AlbumDetail(
                                            albumId = albumId,
                                            albumTitle = albumTitle,
                                            artistName = artistName,
                                        ),
                                    ) {
                                        launchSingleTop = true
                                    }
                                },
                            )
                        },
                    )
                }

                AnimatedVisibility(
                    visible = isResolvingDeepLink,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding(),
                ) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun NotificationPermissionObserver(
    playerViewModel: PlayerViewModel,
) {
    val shouldRequestFlow = remember(playerViewModel) {
        playerViewModel.uiState
            .map { it.isPlaying || it.hasActiveDownload }
            .distinctUntilChanged()
    }
    val shouldRequest by shouldRequestFlow.collectAsStateWithLifecycle(initialValue = false)
    NotificationPermissionEffect(shouldRequest = shouldRequest)
}

@Composable
private fun MiniPlayerSlot(
    playerViewModel: PlayerViewModel,
    onOpenNowPlaying: () -> Unit,
) {
    val playerUiState by playerViewModel.uiState.collectAsStateWithLifecycle()
    val showUndoSnackbar = LocalShowUndoSnackbar.current
    MiniPlayerBar(
        uiState = playerUiState,
        positionMsFlow = playerViewModel.displayPositionMs,
        onOpenNowPlaying = onOpenNowPlaying,
        onTogglePlayPause = playerViewModel::togglePlayPause,
        onSkipNext = playerViewModel::skipNext,
        onSkipPrevious = playerViewModel::skipPrevious,
        onDismiss = {
            playerViewModel.dismissMiniPlayer()
            showUndoSnackbar?.invoke("Pemutar disembunyikan") {
                playerViewModel.restoreMiniPlayer()
            }
        },
    )
}
