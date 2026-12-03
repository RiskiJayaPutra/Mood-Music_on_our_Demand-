package com.mood.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.feature.auth.AuthScreen
import com.mood.app.feature.player.MiniPlayerBar
import com.mood.app.feature.player.NowPlayingScreen
import com.mood.app.feature.player.PlayerViewModel
import com.mood.app.ui.navigation.MainScaffold
import com.mood.app.ui.navigation.MoodNavHost
import com.mood.app.ui.navigation.MoodRoute
import com.mood.app.ui.navigation.navigateToBottomTab
import com.mood.app.ui.permissions.NotificationPermissionEffect
import com.mood.app.ui.theme.MoodTheme
import com.mood.app.ui.theme.accentColor
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** Coordinates app-level session lifecycle (sync & playback restore/clear) and active mood theme. */
@HiltViewModel
class MainSessionViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val playerRepository: PlayerRepository,
) : ViewModel() {

    val currentUser: StateFlow<UserProfile?> = authRepository.currentUser

    private val _activeMood = MutableStateFlow(MoodCategory.CHILL)
    val activeMood: StateFlow<MoodCategory> = _activeMood.asStateFlow()

    private var lastSyncedUid: String? = null

    init {
        viewModelScope.launch {
            authRepository.currentUser
                .distinctUntilChangedBy { it?.uid }
                .collect { user ->
                    val uid = user?.uid
                    if (uid != null && uid != lastSyncedUid) {
                        lastSyncedUid = uid
                        launch { libraryRepository.syncFromRemote(uid) }
                        launch { playerRepository.restoreForUser(uid) }
                    } else if (uid == null && lastSyncedUid != null) {
                        lastSyncedUid = null
                        playerRepository.stopAndClearOnLogout()
                    }
                }
        }
    }

    fun onMoodChanged(mood: MoodCategory) {
        _activeMood.value = mood
    }
}

/** Single-activity host for the MOOD Compose UI. */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        setContent {
            val sessionViewModel: MainSessionViewModel = hiltViewModel()
            val currentUser by sessionViewModel.currentUser.collectAsStateWithLifecycle()
            val activeMood by sessionViewModel.activeMood.collectAsStateWithLifecycle()

            MoodTheme(activeMoodAccent = activeMood.accentColor()) {
                AuthGate(
                    currentUser = currentUser,
                    onMoodChanged = sessionViewModel::onMoodChanged,
                )
            }
        }
    }
}

@Composable
private fun AuthGate(
    currentUser: UserProfile?,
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
            val playerViewModel: PlayerViewModel = hiltViewModel()
            val playerUiState by playerViewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(playerViewModel) {
                playerViewModel.events.collect { message ->
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(message)
                }
            }

            NotificationPermissionEffect(
                shouldRequest = playerUiState.isPlaying || playerUiState.hasActiveDownload,
            )

            MainScaffold(
                currentDestination = currentDestination,
                onNavigateToTab = { route -> navController.navigateToBottomTab(route) },
                snackbarHostState = snackbarHostState,
                showBottomBar = !isNowPlaying,
                miniPlayerContent = {
                    AnimatedVisibility(
                        visible = playerUiState.currentTrack != null && !isNowPlaying,
                        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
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
                        )
                    }
                },
            ) { innerPadding ->
                MoodNavHost(
                    navController = navController,
                    innerPadding = innerPadding,
                    snackbarHostState = snackbarHostState,
                    onMoodChanged = onMoodChanged,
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
                                navController.popBackStack()
                                navController.navigateToBottomTab(MoodRoute.Search)
                            },
                        )
                    },
                )
            }
        }
    }
}
