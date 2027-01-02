package com.mood.app.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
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
    pendingOpenDownloads: Boolean = false,
    onConsumeOpenDownloads: () -> Unit = {},
    onOpenNowPlaying: () -> Unit = { navController.navigate(MoodRoute.NowPlaying) },
    nowPlayingContent: (@Composable (contentPadding: PaddingValues, onBack: () -> Unit) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    var pendingLibraryTab by remember { mutableStateOf<LibraryTab?>(null) }

    LaunchedEffect(pendingOpenDownloads) {
        if (pendingOpenDownloads) {
            onConsumeOpenDownloads()
            pendingLibraryTab = LibraryTab.DOWNLOADS
            navController.navigateToBottomTab(MoodRoute.Library)
        }
    }
    val showSnackbar: (String) -> Unit = { message ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }
    val openArtistDetail: (artistName: String, channelId: String?) -> Unit = { artistName, channelId ->
        navController.navigate(
            MoodRoute.ArtistDetail(
                artistName = artistName,
                channelId = channelId,
            ),
        ) {
            launchSingleTop = true
        }
    }
    val openAlbumDetail: (albumId: String, albumTitle: String, artistName: String) -> Unit =
        { albumId, albumTitle, artistName ->
            navController.navigate(
                MoodRoute.AlbumDetail(
                    albumId = albumId,
                    albumTitle = albumTitle,
                    artistName = artistName,
                ),
            ) {
                launchSingleTop = true
            }
        }

    val layoutDirection = LocalLayoutDirection.current
    val horizontalStartPadding = innerPadding.calculateStartPadding(layoutDirection)
    val horizontalEndPadding = innerPadding.calculateEndPadding(layoutDirection)
    // Apply horizontal display-cutout / navigation-bar insets once at the NavHost level
    // so every screen (Home, Search, Library, Details, NowPlaying) stays clear of landscape cutouts.
    val screenPadding = PaddingValues(
        top = innerPadding.calculateTopPadding(),
        bottom = innerPadding.calculateBottomPadding(),
    )

    NavHost(
        navController = navController,
        startDestination = MoodRoute.Home,
        modifier = Modifier
            .fillMaxSize()
            .padding(start = horizontalStartPadding, end = horizontalEndPadding)
            .consumeWindowInsets(innerPadding),
        enterTransition = { fadeIn(animationSpec = tween(if (reducedMotion) 80 else 220)) },
        exitTransition = { fadeOut(animationSpec = tween(if (reducedMotion) 60 else 180)) },
        popEnterTransition = { fadeIn(animationSpec = tween(if (reducedMotion) 80 else 220)) },
        popExitTransition = { fadeOut(animationSpec = tween(if (reducedMotion) 60 else 180)) },
    ) {
        composable<MoodRoute.Home> {
            HomeScreen(
                contentPadding = screenPadding,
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
                onOpenArtistDetail = openArtistDetail,
                onOpenAlbumDetail = openAlbumDetail,
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.Search> {
            SearchScreen(
                contentPadding = screenPadding,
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
                onOpenArtistDetail = openArtistDetail,
                onOpenAlbumDetail = openAlbumDetail,
                onShowMessage = showSnackbar,
            )
        }

        composable<MoodRoute.Library> {
            LibraryScreen(
                contentPadding = screenPadding,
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
                onOpenArtistDetail = openArtistDetail,
                onOpenAlbumDetail = openAlbumDetail,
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
                contentPadding = screenPadding,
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
                contentPadding = screenPadding,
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
                contentPadding = screenPadding,
                onBack = { navController.popBackStack() },
                onOpenArtistDetail = openArtistDetail,
                onOpenAlbumDetail = openAlbumDetail,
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
                contentPadding = screenPadding,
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
                contentPadding = screenPadding,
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
                if (reducedMotion) {
                    fadeIn(animationSpec = tween(120))
                } else {
                    slideInVertically(
                        animationSpec = tween(280),
                        initialOffsetY = { it },
                    ) + fadeIn(animationSpec = tween(200))
                }
            },
            exitTransition = { fadeOut(animationSpec = tween(if (reducedMotion) 80 else 180)) },
            popEnterTransition = { fadeIn(animationSpec = tween(if (reducedMotion) 80 else 180)) },
            popExitTransition = {
                if (reducedMotion) {
                    fadeOut(animationSpec = tween(100))
                } else {
                    slideOutVertically(
                        animationSpec = tween(240),
                        targetOffsetY = { it },
                    ) + fadeOut(animationSpec = tween(200))
                }
            },
        ) {
            val onBack: () -> Unit = { navController.popBackStack() }
            if (nowPlayingContent != null) {
                nowPlayingContent(screenPadding, onBack)
            } else {
                NowPlayingScreen(
                    viewModel = hiltViewModel(),
                    contentPadding = screenPadding,
                    onBack = onBack,
                    onOpenArtistDetail = openArtistDetail,
                    onOpenAlbumDetail = openAlbumDetail,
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
