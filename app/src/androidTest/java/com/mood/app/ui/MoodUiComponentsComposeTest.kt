package com.mood.app.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.ui.components.MoodPlaybackScrubber
import com.mood.app.ui.components.MoodSectionHeader
import com.mood.app.ui.components.TrackRow
import com.mood.app.ui.navigation.MainScaffold
import com.mood.app.ui.theme.MoodTestTags
import com.mood.app.ui.theme.MoodTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Jetpack Compose UI tests (`UIUX-045`) verifying core accessibility semantics,
 * Offline Mode visual/semantic dimming, 0s scrubber guard, and `MoodTestTags` wiring.
 */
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
}
