package com.mood.app

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.model.MoodCategory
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
import com.mood.app.ui.navigation.MainScaffold
import com.mood.app.ui.navigation.MoodNavHost
import com.mood.app.ui.navigation.MoodRoute
import com.mood.app.ui.navigation.navigateToArtistSearch
import com.mood.app.ui.navigation.navigateToBottomTab
import com.mood.app.ui.permissions.NotificationPermissionEffect
import com.mood.app.ui.theme.MoodTheme
import com.mood.app.ui.theme.accentColor
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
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

    private val _activeMood = MutableStateFlow(MoodCategory.CHILL)
    val activeMood: StateFlow<MoodCategory> = _activeMood.asStateFlow()

    private val pendingDeepLinkTrackId = MutableStateFlow<String?>(null)
    private val _pendingSharedPlaylistId = MutableStateFlow<String?>(null)
    val pendingSharedPlaylistId: StateFlow<String?> = _pendingSharedPlaylistId.asStateFlow()
    private val _pendingOpenNowPlaying = MutableStateFlow(false)
    val pendingOpenNowPlaying: StateFlow<Boolean> = _pendingOpenNowPlaying.asStateFlow()
    private val _pendingAppUpdate = MutableStateFlow<AppUpdateStatus.UpdateAvailable?>(null)
    val pendingAppUpdate: StateFlow<AppUpdateStatus.UpdateAvailable?> = _pendingAppUpdate.asStateFlow()
    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()
    private val _optionalUpdateDismissed = MutableStateFlow(false)
    val optionalUpdateDismissed: StateFlow<Boolean> = _optionalUpdateDismissed.asStateFlow()
    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    private var lastSyncedUid: String? = null
    private var syncJob: Job? = null
    private var restoreJob: Job? = null
    private var deepLinkTrackJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null

    init {
        moodWidgetUpdater.ensureObserving()
        recheckAppUpdate()
        viewModelScope.launch {
            authRepository.currentUser
                .distinctUntilChangedBy { it?.uid }
                .collect { user ->
                    val uid = user?.uid
                    if (uid != null && uid != lastSyncedUid) {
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
                        _pendingOpenNowPlaying.value = false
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
    }

    fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING, false)) {
            _pendingOpenNowPlaying.value = true
            intent.removeExtra(MainActivity.EXTRA_OPEN_NOW_PLAYING)
        }
        if (intent.action != Intent.ACTION_VIEW) return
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

    fun consumePendingOpenNowPlaying() {
        _pendingOpenNowPlaying.value = false
    }

    private suspend fun openSharedTrack(trackId: String) {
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
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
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
            val pendingOpenNowPlaying by sessionViewModel.pendingOpenNowPlaying.collectAsStateWithLifecycle()
            val pendingAppUpdate by sessionViewModel.pendingAppUpdate.collectAsStateWithLifecycle()
            val isCheckingUpdate by sessionViewModel.isCheckingUpdate.collectAsStateWithLifecycle()
            val optionalUpdateDismissed by sessionViewModel.optionalUpdateDismissed.collectAsStateWithLifecycle()
            val updateDownloadState by sessionViewModel.updateDownloadState.collectAsStateWithLifecycle()
            val isMandatoryUpdateBlocking = pendingAppUpdate?.isMandatory == true

            LaunchedEffect(themeMode, isMandatoryUpdateBlocking) {
                val barStyle = if (themeMode == AppThemeMode.LIGHT && !isMandatoryUpdateBlocking) {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            MoodTheme(
                activeMoodAccent = activeMood.accentColor(),
                themeMode = themeMode,
            ) {
                MoodApp(
                    currentUser = currentUser,
                    sessionEvents = sessionViewModel.events,
                    pendingSharedPlaylistId = pendingSharedPlaylistId,
                    onConsumeSharedPlaylistId = sessionViewModel::consumePendingSharedPlaylistId,
                    pendingOpenNowPlaying = pendingOpenNowPlaying,
                    onConsumeOpenNowPlaying = sessionViewModel::consumePendingOpenNowPlaying,
                    onMoodChanged = sessionViewModel::onMoodChanged,
                    pendingUpdate = pendingAppUpdate,
                    isCheckingUpdate = isCheckingUpdate,
                    optionalDismissed = optionalUpdateDismissed,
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
                )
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
    }
}

@Composable
private fun MoodApp(
    currentUser: UserProfile?,
    sessionEvents: Flow<String>,
    pendingSharedPlaylistId: String?,
    onConsumeSharedPlaylistId: () -> Unit,
    pendingOpenNowPlaying: Boolean,
    onConsumeOpenNowPlaying: () -> Unit,
    onMoodChanged: (MoodCategory) -> Unit,
    pendingUpdate: AppUpdateStatus.UpdateAvailable?,
    isCheckingUpdate: Boolean,
    optionalDismissed: Boolean,
    updateDownloadState: AppUpdateDownloadState,
    onDownloadUpdate: (AppUpdateStatus.UpdateAvailable) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallApk: (String) -> Unit,
    onOpenInstallSettings: () -> Unit,
    onOpenBrowserFallback: (AppUpdateStatus.UpdateAvailable) -> Unit,
    onRecheckUpdate: () -> Unit,
    onDismissOptionalUpdate: () -> Unit,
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
        sessionEvents = sessionEvents,
        pendingSharedPlaylistId = pendingSharedPlaylistId,
        onConsumeSharedPlaylistId = onConsumeSharedPlaylistId,
        pendingOpenNowPlaying = pendingOpenNowPlaying,
        onConsumeOpenNowPlaying = onConsumeOpenNowPlaying,
        onMoodChanged = onMoodChanged,
    )

    if (pendingUpdate != null && !optionalDismissed) {
        OptionalUpdateDialog(
            update = pendingUpdate,
            downloadState = updateDownloadState,
            onDownloadUpdate = { onDownloadUpdate(pendingUpdate) },
            onCancelDownload = onCancelDownload,
            onInstallApk = onInstallApk,
            onOpenInstallSettings = onOpenInstallSettings,
            onOpenBrowserFallback = { onOpenBrowserFallback(pendingUpdate) },
            onDismiss = onDismissOptionalUpdate,
        )
    }
}

@Composable
private fun AuthGate(
    currentUser: UserProfile?,
    sessionEvents: Flow<String>,
    pendingSharedPlaylistId: String?,
    onConsumeSharedPlaylistId: () -> Unit,
    pendingOpenNowPlaying: Boolean,
    onConsumeOpenNowPlaying: () -> Unit,
    onMoodChanged: (MoodCategory) -> Unit,
) {
    if (currentUser == null) {
        AuthScreen()
    } else {
        key(currentUser.uid) {
            val navController = rememberNavController()
            val snackbarHostState = remember { SnackbarHostState() }
            val backStackEntry by navController.currentBackStackEntryAsState()
            val currentDestination = backStackEntry?.destination
            val isNowPlaying = currentDestination?.hasRoute(MoodRoute.NowPlaying::class) == true
            val isOnSearchTab = currentDestination?.hasRoute(MoodRoute.Search::class) == true
            var isSearchOverlayActive by remember { mutableStateOf(false) }
            LaunchedEffect(isOnSearchTab) {
                if (!isOnSearchTab) {
                    isSearchOverlayActive = false
                }
            }
            val playerViewModel: PlayerViewModel = hiltViewModel()
            val playerUiState by playerViewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(playerViewModel) {
                playerViewModel.events.collect { message ->
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(message)
                }
            }

            LaunchedEffect(sessionEvents) {
                sessionEvents.collect { message ->
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(message)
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

            LaunchedEffect(pendingOpenNowPlaying) {
                if (pendingOpenNowPlaying) {
                    onConsumeOpenNowPlaying()
                    navController.navigate(MoodRoute.NowPlaying) {
                        launchSingleTop = true
                    }
                }
            }

            NotificationPermissionEffect(
                shouldRequest = playerUiState.isPlaying || playerUiState.hasActiveDownload,
            )

            MainScaffold(
                currentDestination = currentDestination,
                onNavigateToTab = { route -> navController.navigateToBottomTab(route) },
                snackbarHostState = snackbarHostState,
                showBottomBar = !isNowPlaying && !isSearchOverlayActive,
                showMiniPlayer = !isNowPlaying,
                miniPlayerContent = {
                    AnimatedVisibility(
                        visible = playerUiState.isMiniPlayerVisible && !isNowPlaying,
                        enter = MoodMotion.BarEnter,
                        exit = MoodMotion.BarExit,
                    ) {
                        MiniPlayerBar(
                            uiState = playerUiState,
                            onOpenNowPlaying = {
                                navController.navigate(MoodRoute.NowPlaying) {
                                    launchSingleTop = true
                                }
                            },
                            onTogglePlayPause = playerViewModel::togglePlayPause,
                            onSkipNext = playerViewModel::skipNext,
                            onSkipPrevious = playerViewModel::skipPrevious,
                            onDismiss = playerViewModel::dismissMiniPlayer,
                        )
                    }
                },
            ) { innerPadding ->
                MoodNavHost(
                    navController = navController,
                    innerPadding = innerPadding,
                    snackbarHostState = snackbarHostState,
                    onMoodChanged = onMoodChanged,
                    onSearchActiveChanged = { active -> isSearchOverlayActive = active },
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
                        )
                    },
                )
            }
        }
    }
}
