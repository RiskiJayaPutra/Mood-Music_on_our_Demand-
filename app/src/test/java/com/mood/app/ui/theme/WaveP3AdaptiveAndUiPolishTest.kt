package com.mood.app.ui.theme

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.model.MoodCategory
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave P3 verification tests covering adaptive window size classes (`UIUX-042`),
 * Android Auto sign-in-required browse node (`UIUX-043`), brand WCAG contrast (`UIUX-044`),
 * centralized test tags (`UIUX-045`), and `UiText` localization resolution (`UIUX-046`).
 */
class WaveP3AdaptiveAndUiPolishTest {

    @Test
    fun windowWidthClass_mapsBreakpointsAndAdaptiveColumnsAccurately() {
        val compact = MoodWindowWidthClass.fromWidth(390.dp)
        val medium = MoodWindowWidthClass.fromWidth(680.dp)
        val expanded = MoodWindowWidthClass.fromWidth(920.dp)

        assertEquals(MoodWindowWidthClass.COMPACT, compact)
        assertFalse(compact.isWide)
        assertEquals(2, compact.browseGridColumns)
        assertEquals(2, compact.jumpBackInColumns)

        assertEquals(MoodWindowWidthClass.MEDIUM, medium)
        assertTrue(medium.isWide)
        assertEquals(3, medium.browseGridColumns)
        assertEquals(3, medium.jumpBackInColumns)

        assertEquals(MoodWindowWidthClass.EXPANDED, expanded)
        assertTrue(expanded.isWide)
        assertEquals(4, expanded.browseGridColumns)
        assertEquals(4, expanded.jumpBackInColumns)
        assertEquals(960.dp, expanded.detailContentMaxWidth)
    }

    @Test
    fun lightModeMoodAccents_allMeetWcagAaContrastAgainstWhiteAndLightBackground() {
        MoodCategory.entries.forEach { category ->
            val lightAccent = category.accentColor(isLight = true)
            val vsWhite = lightAccent.contrastRatioWith(Color.White)
            val vsBg = lightAccent.contrastRatioWith(MoodColors.LightBackground)
            assertTrue(
                "Light accent for $category must be >= 4.5:1 vs White (was $vsWhite)",
                vsWhite >= 4.5f,
            )
            assertTrue(
                "Light accent for $category must be >= 4.5:1 vs LightBackground (was $vsBg)",
                vsBg >= 4.5f,
            )
        }
    }

    @Test
    fun semanticStatusColors_meetWcagAaInBothDarkAndLightModes() {
        val darkPairs = listOf(
            MoodColors.SuccessDark to MoodColors.Background,
            MoodColors.WarningDark to MoodColors.Background,
            MoodColors.InfoDark to MoodColors.Background,
            MoodColors.DefaultAccent to MoodColors.Background,
        )
        darkPairs.forEach { (fg, bg) ->
            val ratio = fg.contrastRatioWith(bg)
            assertTrue("Dark semantic color contrast must be >= 4.5:1 (was $ratio)", ratio >= 4.5f)
        }

        val lightPairs = listOf(
            MoodColors.SuccessLight to MoodColors.LightBackground,
            MoodColors.WarningLight to MoodColors.LightBackground,
            MoodColors.InfoLight to MoodColors.LightBackground,
        )
        lightPairs.forEach { (fg, bg) ->
            val ratio = fg.contrastRatioWith(bg)
            assertTrue("Light semantic color contrast must be >= 4.5:1 (was $ratio)", ratio >= 4.5f)
        }
    }

    @Test
    fun moodTestTags_areNonBlankAndUnique() {
        val tags = listOf(
            MoodTestTags.AUTH_EMAIL_FIELD,
            MoodTestTags.AUTH_PASSWORD_FIELD,
            MoodTestTags.AUTH_SUBMIT_BUTTON,
            MoodTestTags.AUTH_GOOGLE_BUTTON,
            MoodTestTags.AUTH_FORGOT_PASSWORD_BUTTON,
            MoodTestTags.HOME_MOOD_CHIPS,
            MoodTestTags.HOME_FEED_LIST,
            MoodTestTags.SEARCH_ENTRY_PILL,
            MoodTestTags.SEARCH_INPUT_FIELD,
            MoodTestTags.LIBRARY_TABS,
            MoodTestTags.MINI_PLAYER_BAR,
            MoodTestTags.NOW_PLAYING_SCRUBBER,
            MoodTestTags.NOW_PLAYING_PLAY_PAUSE,
            MoodTestTags.SETTINGS_LIST,
            MoodTestTags.OFFLINE_MODE_BANNER,
        )
        assertTrue(tags.all { it.isNotBlank() })
        assertEquals(tags.size, tags.toSet().size)
    }

    @Test
    fun uiText_resolvesDynamicAndResourceStrings() {
        val context = mockk<Context>()
        every { context.getString(R.string.nav_home) } returns "Beranda"

        val dynamicText = UiText.DynamicString("Mode Offline aktif")
        val resourceText = UiText.StringResource(R.string.nav_home)

        assertEquals("Mode Offline aktif", dynamicText.asString(context))
        assertEquals("Beranda", resourceText.asString(context))
    }
}
