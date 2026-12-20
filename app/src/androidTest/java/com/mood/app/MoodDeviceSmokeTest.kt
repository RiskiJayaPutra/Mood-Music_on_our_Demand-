package com.mood.app

import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.media3.datasource.DataSpec
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeBucketShare
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.media.cache.QualityScopedStreamCacheKeyFactory
import com.mood.app.media.service.MoodPlaybackService
import com.mood.app.ui.components.ShareCardRenderer
import com.mood.app.ui.components.share.ShareCardAspectRatio
import com.mood.app.ui.components.share.ShareCardThemePreset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device instrumentation smoke tests covering app launch, native Android Skia ShareCard
 * rendering, Media3 cache isolation, Recents swipe-dismiss service teardown, and Room SQLite
 * lyric search.
 */
@RunWith(AndroidJUnit4::class)
class MoodDeviceSmokeTest {

    private fun sampleTrack(): Track = Track(
        id = "FtjnAkW72hE",
        title = "Takut",
        artistName = "Idgitaf",
        albumName = "Mengudara",
        albumId = "alb-takut",
        durationSec = 235,
        artworkUrl = "https://lh3.googleusercontent.com/sample=w544-h544",
        streamUrl = "https://www.youtube.com/watch?v=FtjnAkW72hE",
        downloadUrl = "https://www.youtube.com/watch?v=FtjnAkW72hE",
        isDownloadAllowed = true,
        channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    )

    @Test
    fun appLaunch_startsMainActivityToResumedWithoutCrash() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.mood.app", context.packageName)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                assertNotNull(activity.window?.decorView)
                assertFalse(activity.isFinishing)
            }
        }
    }

    @Test
    fun media3CacheKeyFactory_isolatesHighAndDataSaverOnAndroidRuntime() {
        var quality = AudioQualityPreference.HIGH
        val factory = QualityScopedStreamCacheKeyFactory(effectiveQualityProvider = { quality })
        val ytSpec = DataSpec.Builder()
            .setUri(Uri.parse("https://www.youtube.com/watch?v=FtjnAkW72hE"))
            .setKey("FtjnAkW72hE")
            .build()

        assertEquals("FtjnAkW72hE|HIGH", factory.buildCacheKey(ytSpec))
        quality = AudioQualityPreference.DATA_SAVER
        assertEquals("FtjnAkW72hE|DATA_SAVER", factory.buildCacheKey(ytSpec))

        val localSpec = DataSpec.Builder()
            .setUri(Uri.parse("content://media/external/audio/media/99"))
            .setKey("local-99")
            .build()
        assertEquals("local-99", factory.buildCacheKey(localSpec))
    }

    @Test
    fun shareCardRenderer_rendersNativeTrackLyricAndInsightsCardsOnSkiaCanvas() {
        val track = sampleTrack()
        val storyBitmap = ShareCardRenderer.renderTrackOrLyricCard(
            track = track,
            lyricLines = listOf("Sudah di kepala dua", "Harus mulai dari mana?"),
            preset = ShareCardThemePreset.AURA_GLASS,
            aspectRatio = ShareCardAspectRatio.STORY_9_16,
            renderScale = 0.5f,
        )
        try {
            assertEquals(540, storyBitmap.width)
            assertEquals(960, storyBitmap.height)
            assertFalse(storyBitmap.isRecycled)
        } finally {
            storyBitmap.recycle()
        }

        val vinylBitmap = ShareCardRenderer.renderTrackOrLyricCard(
            track = track,
            lyricLines = emptyList(),
            preset = ShareCardThemePreset.VINYL,
            aspectRatio = ShareCardAspectRatio.SQUARE_1_1,
            positionMs = 45_000L,
            durationMs = 235_000L,
            isPlaying = true,
            renderScale = 0.5f,
        )
        try {
            assertEquals(540, vinylBitmap.width)
            assertEquals(540, vinylBitmap.height)
        } finally {
            vinylBitmap.recycle()
        }

        val insights = ListeningInsights(
            totalListeningMinutes = 60L,
            totalListenMs = 3_600_000L,
            totalTracksPlayed = 18,
            totalPositivePlays = 42,
            peakBucket = TimeOfDayBucket.LATE_NIGHT,
            topTracks = emptyList(),
            topArtists = listOf(
                ArtistInsight(
                    artistName = "Idgitaf",
                    totalListenMs = 1_200_000L,
                    positivePlayCount = 15,
                    shareFraction = 0.35f,
                    artworkUrl = null,
                ),
            ),
            timeDistribution = listOf(
                TimeBucketShare(
                    bucket = TimeOfDayBucket.LATE_NIGHT,
                    trackCount = 12,
                    listenMs = 2_400_000L,
                    shareFraction = 0.67f,
                ),
            ),
        )
        val insightsBitmap = ShareCardRenderer.renderInsightsStudioCard(
            insights = insights,
            userDisplayName = "Anang",
            preset = ShareCardThemePreset.EDITORIAL,
            aspectRatio = ShareCardAspectRatio.FEED_4_5,
            renderScale = 0.5f,
        )
        try {
            assertEquals(540, insightsBitmap.width)
            assertEquals(675, insightsBitmap.height)
        } finally {
            insightsBitmap.recycle()
        }
    }

    @Test
    fun playbackServiceShutdownHelper_executesFullRecentsTeardownOrder() {
        val events = mutableListOf<String>()
        MoodPlaybackService.performTaskRemovedShutdown(
            stopCrossfadeAndReleaseSpare = { events += "cancel_crossfade" },
            activePlayer = null,
            sessionPlayer = null,
            abandonAudioFocus = { events += "abandon_focus" },
            stopForegroundAndRemoveNotification = { events += "remove_notification" },
            stopService = { events += "stop_service" },
        )
        assertEquals(
            listOf("cancel_crossfade", "abandon_focus", "remove_notification", "stop_service"),
            events,
        )
    }

    @Test
    fun roomDatabase_lyricsSnippetSearchEscapesWildcardsOnRealAndroidSqlite() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.lyricsDao()
            dao.upsertLyrics(
                CachedLyricsEntity(
                    trackId = "takut-1",
                    syncedLrc = "[00:12.00] Sudah di kepala dua\n[00:16.00] 100% bergejolak_hati",
                    plainLyrics = "Sudah di kepala dua\n100% bergejolak_hati",
                    isInstrumental = false,
                    fetchedAt = System.currentTimeMillis(),
                ),
            )
            dao.upsertLyrics(
                CachedLyricsEntity(
                    trackId = "other-2",
                    syncedLrc = null,
                    plainLyrics = "1000 bergejolakXhati",
                    isInstrumental = false,
                    fetchedAt = System.currentTimeMillis(),
                ),
            )

            val normalHits = dao.searchByLyricSnippet(
                escapedLowerQuery = LyricSnippetMatcher.escapeSqlLike("kepala dua"),
                limit = 10,
            )
            assertEquals(1, normalHits.size)
            assertEquals("takut-1", normalHits.first().trackId)

            // Escaped `%` and `_` must match literal characters only, NOT "1000 bergejolakXhati"
            val escapedHits = dao.searchByLyricSnippet(
                escapedLowerQuery = LyricSnippetMatcher.escapeSqlLike("100% bergejolak_hati"),
                limit = 10,
            )
            assertEquals(1, escapedHits.size)
            assertEquals("takut-1", escapedHits.first().trackId)
        } finally {
            db.close()
        }
    }
}
