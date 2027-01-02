package com.mood.app.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import com.mood.app.ui.motion.MoodMotion

enum class BottomNavTab(
    val route: MoodRoute,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    HOME(
        route = MoodRoute.Home,
        label = "Beranda",
        icon = Icons.Outlined.Home,
        selectedIcon = Icons.Rounded.Home,
    ),
    SEARCH(
        route = MoodRoute.Search,
        label = "Cari",
        icon = Icons.Outlined.Search,
        selectedIcon = Icons.Rounded.Search,
    ),
    LIBRARY(
        route = MoodRoute.Library,
        label = "Koleksi",
        icon = Icons.Outlined.LibraryMusic,
        selectedIcon = Icons.Rounded.LibraryMusic,
    ),
}

private val WIDE_SCREEN_BREAKPOINT = 600.dp

/**
 * Authenticated app scaffold that adapts between a bottom [NavigationBar] on compact phones
 * and a start-edge Material 3 [NavigationRail] on tablets/foldables (`maxWidth >= 600.dp`),
 * while hosting an optional [miniPlayerContent] slot.
 */
@Composable
fun MainScaffold(
    currentDestination: NavDestination?,
    onNavigateToTab: (MoodRoute) -> Unit,
    snackbarHostState: SnackbarHostState,
    showBottomBar: Boolean = true,
    showMiniPlayer: Boolean = true,
    miniPlayerContent: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val movableContent = remember(content) {
        movableContentOf(content)
    }
    val baseInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val useNavigationRail = maxWidth >= WIDE_SCREEN_BREAKPOINT

        if (useNavigationRail) {
            val wideScaffoldInsets = if (showBottomBar) {
                baseInsets.only(WindowInsetsSides.Vertical + WindowInsetsSides.End)
            } else {
                baseInsets
            }
            Row(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(visible = showBottomBar) {
                    NavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .semantics { isTraversalGroup = true },
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        windowInsets = baseInsets.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        BottomNavTab.entries.forEach { tab ->
                            val selected = currentDestination?.hasRoute(tab.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { onNavigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.icon,
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(tab.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }

                Scaffold(
                    modifier = Modifier
                        .weight(1f)
                        .semantics { isTraversalGroup = true },
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = wideScaffoldInsets,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        AnimatedVisibility(
                            visible = showMiniPlayer,
                            enter = MoodMotion.BarEnter,
                            exit = MoodMotion.BarExit,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding(),
                            ) {
                                miniPlayerContent()
                            }
                        }
                    },
                    content = movableContent,
                )
            }
        } else {
            Scaffold(
                modifier = Modifier.semantics { isTraversalGroup = true },
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = baseInsets,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                bottomBar = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        AnimatedVisibility(
                            visible = showMiniPlayer,
                            enter = MoodMotion.BarEnter,
                            exit = MoodMotion.BarExit,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (!showBottomBar) Modifier.navigationBarsPadding() else Modifier),
                            ) {
                                miniPlayerContent()
                            }
                        }
                        AnimatedVisibility(
                            visible = showBottomBar,
                            enter = MoodMotion.BarEnter,
                            exit = MoodMotion.BarExit,
                        ) {
                            NavigationBar(
                                modifier = Modifier.semantics { isTraversalGroup = true },
                                containerColor = MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ) {
                                BottomNavTab.entries.forEach { tab ->
                                    val selected = currentDestination?.hasRoute(tab.route::class) == true
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { onNavigateToTab(tab.route) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.icon,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text(tab.label) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                },
                content = movableContent,
            )
        }
    }
}
