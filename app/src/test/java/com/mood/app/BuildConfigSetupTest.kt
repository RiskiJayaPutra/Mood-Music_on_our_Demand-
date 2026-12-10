package com.mood.app

import androidx.compose.ui.graphics.Color
import com.mood.app.ui.theme.MoodColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class BuildConfigSetupTest {

    @Test
    fun buildConfigAndMoodColors_matchExpectedConfiguration() {
        assertEquals("com.mood.app", BuildConfig.APPLICATION_ID)
        assertNotNull(BuildConfig.UPDATE_MANIFEST_URL)
        assertNotNull(BuildConfig.GOOGLE_WEB_CLIENT_ID)
        assertEquals(Color(0xFF0D0F14), MoodColors.Background)
        assertEquals(Color(0xFF171A21), MoodColors.ElevatedSurface)
        assertEquals(Color(0xFF1DB954), MoodColors.DefaultAccent)
    }
}
