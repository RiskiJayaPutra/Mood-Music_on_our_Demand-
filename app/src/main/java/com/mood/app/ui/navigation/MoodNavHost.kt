package com.mood.app.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.mood.app.domain.model.MoodCategory
import com.mood.app.feature.album.AlbumDetailScreen
import com.mood.app.feature.artist.ArtistDetailScreen
import com.mood.app.feature.home.HomeScreen
import com.mood.app.feature.insights.InsightsScreen
import com.mood.app.feature.library.LibraryScreen
import com.mood.app.feature.library.LibraryTab
import com.mood.app.feature.library.PlaylistDetailScreen
import com.mood.app.feature.player.NowPlayingScreen
import com.mood.app.feature.search.SearchScreen
import com.mood.app.feature.settings.SettingsScreen
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.motion.MoodMotion
import kotlinx.coroutines.launch

/** Top-level authenticated navigation graph for MOOD. */
@Composable
fun MoodNavHost(
    navController: NavHostController,
    innerPadding: PaddingValues,
    snackbarHostState: SnackbarHostState,
    onMoodChanged: (MoodCategory) -> Unit,
    onSearchActiveChanged: (Boolean) -> Unit = {},
    onOpenNowPlaying: () -> Unit = { navController.navigate(MoodRoute.NowPlaying) },
    nowPlayingContent: (@Composable (contentPadding: PaddingValues, onBack: () -> Unit) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    var pendingLibraryTab by remember { mutableStateOf<LibraryTab?>(null) }
    val showSnackbar: (String) -> Unit = { message ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    NavHost(
        navController = navController,
        startDestination = MoodRoute.Home,
        modifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(innerPadding),
        enterTransition = { fadeIn(animationSpec = tween(220)) },
        exitTransition = { fadeOut(animationSpec = tween(180)) },
        popEnterTransition = { fadeIn(animationSpec = tween(220)) },
        popExitTransition = { fadeOut(animationSpec = tween(180)) },
    ) {
        composable<MoodRoute.Home> {
            HomeScreen(
                contentPadding = innerPadding,
                onPlaylistClick = { playlistId, source ->
                    navController.navigate(
                        MoodRoute.PlaylistDetail(
                            playlistId = playlistId,
                            source = source.name,
                        ),
                    ) {
                        launchSingleTop = true
                    }
                },
                onMoodChanged = onMoodChanged,
                onOpenSettings = {
                    navController.navigate(MoodRoute.Settings) {
                        launchSingleTop = true
                    }
                },
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.Search> {
            SearchScreen(
                contentPadding = innerPadding,
                onSearchActiveChanged = onSearchActiveChanged,
                onPlaylistClick = { playlistId, source ->
                    navController.navigate(
                        MoodRoute.PlaylistDetail(
                            playlistId = playlistId,
                            source = source.name,
                        ),
                    ) {
                        launchSingleTop = true
                    }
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
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.Library> {
            LibraryScreen(
                contentPadding = innerPadding,
                requestedTab = pendingLibraryTab,
                onConsumeRequestedTab = { pendingLibraryTab = null },
                onPlaylistClick = { playlistId, source ->
                    navController.navigate(
                        MoodRoute.PlaylistDetail(
                            playlistId = playlistId,
                            source = source.name,
                        ),
                    ) {
                        launchSingleTop = true
                    }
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
                onOpenInsights = {
                    navController.navigate(MoodRoute.Insights) {
                        launchSingleTop = true
                    }
                },
                onOpenSettings = {
                    navController.navigate(MoodRoute.Settings) {
                        launchSingleTop = true
                    }
                },
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.Insights>(
            enterTransition = { MoodMotion.detailEnter(reducedMotion) },
            exitTransition = { MoodMotion.detailExit(reducedMotion) },
            popEnterTransition = { MoodMotion.detailPopEnter(reducedMotion) },
            popExitTransition = { MoodMotion.detailPopExit(reducedMotion) },
        ) {
            InsightsScreen(
                contentPadding = innerPadding,
                onBack = { navController.popBackStack() },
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
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.Settings>(
            enterTransition = { MoodMotion.detailEnter(reducedMotion) },
            exitTransition = { MoodMotion.detailExit(reducedMotion) },
            popEnterTransition = { MoodMotion.detailPopEnter(reducedMotion) },
            popExitTransition = { MoodMotion.detailPopExit(reducedMotion) },
        ) {
            SettingsScreen(
                contentPadding = innerPadding,
                onBack = { navController.popBackStack() },
                onOpenOfflineLibrary = {
                    pendingLibraryTab = LibraryTab.DOWNLOADS
                    navController.navigate(MoodRoute.Library) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.PlaylistDetail>(
            enterTransition = { MoodMotion.detailEnter(reducedMotion) },
            exitTransition = { MoodMotion.detailExit(reducedMotion) },
            popEnterTransition = { MoodMotion.detailPopEnter(reducedMotion) },
            popExitTransition = { MoodMotion.detailPopExit(reducedMotion) },
        ) {
            // Arguments are read by PlaylistDetailViewModel via SavedStateHandle.
            it.toRoute<MoodRoute.PlaylistDetail>()
            PlaylistDetailScreen(
                contentPadding = innerPadding,
                onBack = { navController.popBackStack() },
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.ArtistDetail>(
            enterTransition = { MoodMotion.detailEnter(reducedMotion) },
            exitTransition = { MoodMotion.detailExit(reducedMotion) },
            popEnterTransition = { MoodMotion.detailPopEnter(reducedMotion) },
            popExitTransition = { MoodMotion.detailPopExit(reducedMotion) },
        ) {
            // Arguments are read by ArtistDetailViewModel via SavedStateHandle.
            it.toRoute<MoodRoute.ArtistDetail>()
            ArtistDetailScreen(
                contentPadding = innerPadding,
                onBack = { navController.popBackStack() },
                onAlbumClick = { albumId, albumTitle, artistName ->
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
                onArtistClick = { artistName, channelId ->
                    navController.navigate(
                        MoodRoute.ArtistDetail(
                            artistName = artistName,
                            channelId = channelId,
                        ),
                    ) {
                        launchSingleTop = true
                    }
                },
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.AlbumDetail>(
            enterTransition = { MoodMotion.detailEnter(reducedMotion) },
            exitTransition = { MoodMotion.detailExit(reducedMotion) },
            popEnterTransition = { MoodMotion.detailPopEnter(reducedMotion) },
            popExitTransition = { MoodMotion.detailPopExit(reducedMotion) },
        ) {
            // Arguments are read by AlbumDetailViewModel via SavedStateHandle.
            it.toRoute<MoodRoute.AlbumDetail>()
            AlbumDetailScreen(
                contentPadding = innerPadding,
                onBack = { navController.popBackStack() },
                onArtistClick = { artistName, channelId ->
                    navController.navigate(
                        MoodRoute.ArtistDetail(
                            artistName = artistName,
                            channelId = channelId,
                        ),
                    ) {
                        launchSingleTop = true
                    }
                },
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.NowPlaying>(
            enterTransition = {
                slideInVertically(
                    animationSpec = tween(280),
                    initialOffsetY = { it },
                ) + fadeIn(animationSpec = tween(200))
            },
            exitTransition = { fadeOut(animationSpec = tween(180)) },
            popEnterTransition = { fadeIn(animationSpec = tween(180)) },
            popExitTransition = {
                slideOutVertically(
                    animationSpec = tween(240),
                    targetOffsetY = { it },
                ) + fadeOut(animationSpec = tween(200))
            },
        ) {
            val onBack: () -> Unit = { navController.popBackStack() }
            if (nowPlayingContent != null) {
                nowPlayingContent(innerPadding, onBack)
            } else {
                NowPlayingScreen(
                    viewModel = hiltViewModel(),
                    contentPadding = innerPadding,
                    onBack = onBack,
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
            }
        }
    }
}

/** Navigates between bottom-bar destinations preserving each tab's saved state. */
fun NavHostController.navigateToBottomTab(route: MoodRoute) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * Navigates cleanly to [MoodRoute.Search] from nested screens (NowPlaying, Insights) without
 * stacking duplicate Search entries or leaving dangling overlays on the backstack.
 */
fun NavHostController.navigateToArtistSearch() {
    if (!popBackStack(MoodRoute.Search, inclusive = false)) {
        popBackStack()
        navigateToBottomTab(MoodRoute.Search)
    }
}
