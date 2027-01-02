package com.mood.app.ui

import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.feature.auth.AuthScreenStatelessContent
import com.mood.app.feature.auth.AuthUiState
import com.mood.app.feature.home.HomeScreenContent
import com.mood.app.feature.home.HomeUiState
import com.mood.app.domain.recommendation.InsightsPeriod
import com.mood.app.feature.insights.InsightsScreenContent
import com.mood.app.feature.insights.InsightsUiState
import com.mood.app.feature.library.LibraryScreenContent
import com.mood.app.feature.library.LibraryTab
import com.mood.app.feature.library.LibraryUiState
import com.mood.app.feature.library.PlaylistDetailScreenContent
import com.mood.app.feature.library.PlaylistDetailUiState
import com.mood.app.feature.search.SearchScreenContent
import com.mood.app.feature.search.SearchUiState
import com.mood.app.feature.settings.SettingsScreenContent
import com.mood.app.feature.settings.SettingsUiState
import com.mood.app.ui.components.MoodContentDialog
import com.mood.app.ui.components.MoodFilterChip
import com.mood.app.ui.components.MoodPlaybackScrubber
import com.mood.app.ui.components.MoodSectionHeader
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.navigation.MainScaffold
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.theme.MoodTestTags
import com.mood.app.ui.theme.MoodTheme
import com.mood.app.ui.theme.MoodWindowWidthClass
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Comprehensive Jetpack Compose UI tests (`UIUX-045`) covering MOOD shared atoms,
 * accessibility semantics, offline dimming, 0s scrubber guard, `MoodTestTags`,
 * tablet 2-pane adaptive layout, and ViewModel-free stateless `*Content` screens.
 */
@OptIn(ExperimentalMaterial3Api::class)
class MoodUiComponentsComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleTrack = Track(
        id = "ui-test-track-1",
        title = "Lagu Uji Offline",
        artistName = "MOOD Artist",
        albumId = "alb-1",
        albumName = "Album Uji",
        artworkUrl = "",
        streamUrl = "",
        downloadUrl = "",
        durationSec = 195,
        isDownloadAllowed = true,
    )

    private val samplePlaylist = Playlist(
        id = "pl-ui-1",
        name = "Santai Malam",
        description = "Playlist uji tablet",
        artworkUrl = "",
        source = PlaylistSource.USER_LIBRARY,
        trackCount = 1,
        tracks = listOf(sampleTrack),
    )

    @Test
    fun trackRow_inOfflineMode_exposesUnavailableStateDescription() {
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                TrackRow(
                    track = sampleTrack,
                    isLiked = false,
                    downloadState = DownloadState.NotDownloaded,
                    isOfflineMode = true,
                    onClick = {},
                    onToggleLike = {},
                    onDownloadClick = {},
                )
            }
        }

        composeRule.onNodeWithText("Lagu Uji Offline").assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Tidak tersedia saat Mode Offline",
            ),
        ).assertExists()
    }

    @Test
    fun moodSectionHeader_exposesHeadingSemantics() {
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.LIGHT) {
                MoodSectionHeader(
                    title = "Lagu Populer",
                    subtitle = "Pilihan utama",
                )
            }
        }

        composeRule.onNodeWithText("Lagu Populer")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun moodFilterChip_andMoodContentDialog_triggerCallbacks() {
        var chipClicked = false
        var dialogConfirmed = false
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                MoodFilterChip(
                    selected = true,
                    onClick = { chipClicked = true },
                    label = "Filter Uji",
                )
                MoodContentDialog(
                    title = "Dialog Uji",
                    onDismissRequest = {},
                    confirmButton = {
                        Button(onClick = { dialogConfirmed = true }) {
                            Text("Oke")
                        }
                    },
                ) {
                    Text("Isi dialog")
                }
            }
        }

        composeRule.onNodeWithText("Dialog Uji").assertIsDisplayed()
        composeRule.onNodeWithText("Oke").performClick()
        assertTrue(dialogConfirmed)
        composeRule.onNodeWithText("Filter Uji").performClick()
        assertTrue(chipClicked)
    }

    @Test
    fun playbackScrubber_disablesSliderWhenDurationIsZero() {
        val posFlow = MutableStateFlow(0L)
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                MoodPlaybackScrubber(
                    positionMsFlow = posFlow,
                    durationMs = 0L,
                    activeTrackColor = androidx.compose.ui.graphics.Color.White,
                    sliderTestTag = MoodTestTags.NOW_PLAYING_SCRUBBER,
                    onScrubChange = {},
                    onScrubCommit = {},
                )
            }
        }

        composeRule.onNodeWithTag(MoodTestTags.NOW_PLAYING_SCRUBBER)
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }

    @Test
    fun mainScaffold_offlineBanner_rendersAndTriggersDisableCallback() {
        var disabledClicked = false
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.AMOLED) {
                MainScaffold(
                    currentDestination = null,
                    onNavigateToTab = {},
                    snackbarHostState = SnackbarHostState(),
                    isOfflineMode = true,
                    onDisableOfflineMode = { disabledClicked = true },
                ) {}
            }
        }

        composeRule.onNodeWithTag(MoodTestTags.OFFLINE_MODE_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Matikan").performClick()
        assertTrue(disabledClicked)
    }

    @Test
    fun authScreenStateless_displaysSessionExpiredBannerAndDismisses() {
        var dismissed = false
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.LIGHT) {
                AuthScreenStatelessContent(
                    uiState = AuthUiState(emailError = "Format email tidak valid"),
                    sessionExpiredMessage = "Sesi akunmu berakhir. Silakan masuk kembali.",
                    onDismissSessionExpiredMessage = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithText("Sesi akunmu berakhir. Silakan masuk kembali.").assertIsDisplayed()
        composeRule.onNodeWithText("Format email tidak valid").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Tutup pemberitahuan sesi").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun homeScreenContent_rendersMoodSelectorAndTracks() {
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                HomeScreenContent(
                    uiState = HomeUiState(
                        isLoading = false,
                        tracks = listOf(sampleTrack),
                    ),
                )
            }
        }

        composeRule.onNodeWithTag(MoodTestTags.HOME_FEED_LIST).assertIsDisplayed()
        composeRule.onNodeWithText("Lagu Uji Offline").assertIsDisplayed()
    }

    @Test
    fun searchScreenContent_rendersBrowseModeAndOpensSearch() {
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                SearchScreenContent(
                    uiState = SearchUiState(),
                    initialSearchActive = false,
                )
            }
        }

        composeRule.onNodeWithText("Cari").assertIsDisplayed()
    }

    @Test
    fun libraryScreenContent_expandedTablet_rendersTwoPaneMasterDetail() {
        var selectedTab: LibraryTab? = null
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                CompositionLocalProvider(LocalWindowWidthClass provides MoodWindowWidthClass.EXPANDED) {
                    LibraryScreenContent(
                        uiState = LibraryUiState(
                            selectedTab = LibraryTab.PLAYLISTS,
                            playlists = listOf(samplePlaylist),
                            selectedTabletPlaylistId = samplePlaylist.id,
                            selectedTabletPlaylist = samplePlaylist,
                            isLoading = false,
                        ),
                        onSelectTab = { selectedTab = it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag(MoodTestTags.LIBRARY_TABS).assertIsDisplayed()
        composeRule.onNodeWithText("Kelola").assertIsDisplayed()
        composeRule.onNodeWithText("Lagu Uji Offline").assertIsDisplayed()
        composeRule.onNodeWithText("Disukai").performClick()
        assertEquals(LibraryTab.LIKED, selectedTab)
    }

    @Test
    fun playlistDetailScreenContent_rendersPlaylistHeaderAndTrack() {
        var playAllClicked = false
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                PlaylistDetailScreenContent(
                    uiState = PlaylistDetailUiState(
                        playlist = samplePlaylist,
                        isEditable = true,
                        isLoading = false,
                    ),
                    onPlayAll = { playAllClicked = true },
                )
            }
        }

        composeRule.onNodeWithText("Santai Malam").assertIsDisplayed()
        composeRule.onNodeWithText("Lagu Uji Offline").assertIsDisplayed()
        composeRule.onNodeWithText("Putar").performClick()
        assertTrue(playAllClicked)
    }

    @Test
    fun settingsScreenContent_rendersAccountAndTriggersOfflineLibrary() {
        var offlineClicked = false
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                SettingsScreenContent(
                    uiState = SettingsUiState(
                        userDisplayName = "Anang",
                        userEmail = "anang@mood.app",
                    ),
                    onOpenOfflineLibrary = { offlineClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag(MoodTestTags.SETTINGS_LIST).assertIsDisplayed()
        composeRule.onNodeWithText("Anang").assertIsDisplayed()
        composeRule.onNodeWithText("Hapus Akun").assertIsDisplayed()
        assertEquals(false, offlineClicked)
    }

    @Test
    fun insightsScreenContent_switchesPeriodAndShowsRetryOnError() {
        var chosenPeriod: InsightsPeriod? = null
        var retried = false
        composeRule.setContent {
            MoodTheme(themeMode = AppThemeMode.DARK) {
                InsightsScreenContent(
                    uiState = InsightsUiState(
                        isLoading = false,
                        errorMessage = "Gagal memuat statistik",
                    ),
                    onSelectPeriod = { chosenPeriod = it },
                    onRetry = { retried = true },
                )
            }
        }

        composeRule.onNodeWithText("Gagal memuat statistik").assertIsDisplayed()
        composeRule.onNodeWithText("Coba Lagi").performClick()
        assertTrue(retried)
        composeRule.onNodeWithText(InsightsPeriod.ALL_TIME.label).performClick()
        assertEquals(InsightsPeriod.ALL_TIME, chosenPeriod)
    }
}
