package com.mood.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import com.mood.app.R
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.motion.MoodMotion
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.theme.MoodTestTags
import com.mood.app.ui.theme.MoodWindowWidthClass

enum class BottomNavTab(
    val route: MoodRoute,
    @param:StringRes val labelRes: Int,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    HOME(
        route = MoodRoute.Home,
        labelRes = R.string.nav_home,
        label = "Beranda",
        icon = Icons.Outlined.Home,
        selectedIcon = Icons.Rounded.Home,
    ),
    SEARCH(
        route = MoodRoute.Search,
        labelRes = R.string.nav_search,
        label = "Cari",
        icon = Icons.Outlined.Search,
        selectedIcon = Icons.Rounded.Search,
    ),
    LIBRARY(
        route = MoodRoute.Library,
        labelRes = R.string.nav_library,
        label = "Koleksi",
        icon = Icons.Outlined.LibraryMusic,
        selectedIcon = Icons.Rounded.LibraryMusic,
    ),
}

private val WIDE_SCREEN_BREAKPOINT = 600.dp

/** Propagates user Offline Mode state so list rows dim unavailable streaming tracks without prop drilling. */
val LocalOfflineMode = staticCompositionLocalOf { false }

/** Shows a short snackbar with an "Urungkan" action for reversible destructive operations. */
val LocalShowUndoSnackbar = staticCompositionLocalOf<((message: String, onUndo: () -> Unit) -> Unit)?> { null }

private fun NavDestination?.matchesBottomTab(tab: BottomNavTab): Boolean {
    if (this == null) return false
    return when (tab) {
        BottomNavTab.HOME -> hasRoute(MoodRoute.Home::class)
        BottomNavTab.SEARCH -> hasRoute(MoodRoute.Search::class)
        BottomNavTab.LIBRARY -> hasRoute(MoodRoute.Library::class) ||
            hasRoute(MoodRoute.Insights::class) ||
            hasRoute(MoodRoute.Settings::class)
    }
}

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
    isOfflineMode: Boolean = false,
    showOfflineBanner: Boolean = isOfflineMode,
    onDisableOfflineMode: (() -> Unit)? = null,
    miniPlayerContent: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val movableContent = remember(content) {
        movableContentOf(content)
    }
    val snackbarScope = rememberCoroutineScope()
    val undoActionLabel = stringResource(R.string.action_undo)
    val showUndoSnackbar: (String, () -> Unit) -> Unit = remember(snackbarHostState, snackbarScope, undoActionLabel) {
        { message, onUndo ->
            snackbarScope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                val result = snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = undoActionLabel,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    onUndo()
                }
            }
        }
    }
    val baseInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val reducedMotion = LocalReducedMotion.current
    val barEnter = if (reducedMotion) fadeIn(tween(120)) else MoodMotion.BarEnter
    val barExit = if (reducedMotion) fadeOut(tween(100)) else MoodMotion.BarExit

    val adaptiveWindowWidthClass = MoodWindowWidthClass.fromAdaptiveInfo(currentWindowAdaptiveInfo())

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        val containerWidthClass = MoodWindowWidthClass.fromWidth(maxWidth)
        // Respect whichever is narrower so multi-window / split-screen containers never overflow.
        val windowWidthClass = if (containerWidthClass.ordinal < adaptiveWindowWidthClass.ordinal) {
            containerWidthClass
        } else {
            adaptiveWindowWidthClass
        }
        val useNavigationRail = windowWidthClass.isWide && maxWidth >= WIDE_SCREEN_BREAKPOINT

        CompositionLocalProvider(
            LocalWindowWidthClass provides windowWidthClass,
            LocalOfflineMode provides isOfflineMode,
            LocalShowUndoSnackbar provides showUndoSnackbar,
        ) {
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
                                val selected = currentDestination.matchesBottomTab(tab)
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { onNavigateToTab(tab.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.icon,
                                            contentDescription = null,
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes)) },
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
                        snackbarHost = { MoodSnackbarHost(hostState = snackbarHostState) },
                        topBar = {
                            OfflineModeBanner(
                                visible = showOfflineBanner,
                                onDisableOfflineMode = onDisableOfflineMode,
                            )
                        },
                        bottomBar = {
                            AnimatedVisibility(
                                visible = showMiniPlayer,
                                enter = barEnter,
                                exit = barExit,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
                                        miniPlayerContent()
                                    }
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
                    snackbarHost = { MoodSnackbarHost(hostState = snackbarHostState) },
                    topBar = {
                        OfflineModeBanner(
                            visible = isOfflineMode,
                            onDisableOfflineMode = onDisableOfflineMode,
                        )
                    },
                    bottomBar = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            AnimatedVisibility(
                                visible = showMiniPlayer,
                                enter = barEnter,
                                exit = barExit,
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
                                enter = barEnter,
                                exit = barExit,
                            ) {
                                NavigationBar(
                                    modifier = Modifier.semantics { isTraversalGroup = true },
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ) {
                                    BottomNavTab.entries.forEach { tab ->
                                        val selected = currentDestination.matchesBottomTab(tab)
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { onNavigateToTab(tab.route) },
                                            icon = {
                                                Icon(
                                                    imageVector = if (selected) tab.selectedIcon else tab.icon,
                                                    contentDescription = null,
                                                )
                                            },
                                            label = { Text(stringResource(tab.labelRes)) },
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
}

@Composable
private fun MoodSnackbarHost(
    hostState: SnackbarHostState,
) {
    SnackbarHost(hostState = hostState) { data ->
        Snackbar(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            action = data.visuals.actionLabel?.let { actionLabel ->
                {
                    TextButton(onClick = { data.performAction() }) {
                        Text(
                            text = actionLabel,
                            color = MaterialTheme.colorScheme.inversePrimary,
                        )
                    }
                }
            },
            dismissAction = if (data.visuals.withDismissAction) {
                {
                    IconButton(onClick = { data.dismiss() }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_close),
                        )
                    }
                }
            } else {
                null
            },
        ) {
            Text(
                text = data.visuals.message,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OfflineModeBanner(
    visible: Boolean,
    onDisableOfflineMode: (() -> Unit)?,
) {
    AnimatedVisibility(visible = visible) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(MoodTestTags.OFFLINE_MODE_BANNER)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.offline_mode_banner_message),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onDisableOfflineMode != null) {
                    TextButton(
                        onClick = onDisableOfflineMode,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.offline_mode_disable_action),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}
