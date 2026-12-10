package com.mood.app.ui.components.share

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeBucketShare
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.ui.components.ShareCardRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArtworkUrlUpgraderAndShareCardTest {

    @Test
    fun upgradeGoogleArtUrl_upgradesLowResThumbnailsTo1200pxAndLeavesNonGoogleIntact() {
        val lowResYtm = "https://lh3.googleusercontent.com/abcXYZ123=w60-h60-l90-rj"
        assertEquals(
            "https://lh3.googleusercontent.com/abcXYZ123=w1200-h1200-l95-rj",
            ArtworkUrlUpgrader.upgradeGoogleArtUrl(lowResYtm),
        )

        val channelThumb = "https://yt3.ggpht.com/avatar99=s120-c-k-c0x00ffffff-no-rj"
        assertEquals(
            "https://yt3.ggpht.com/avatar99=w1200-h1200-l95-rj",
            ArtworkUrlUpgrader.upgradeGoogleArtUrl(channelThumb),
        )

        val plainHost = "https://cdn.example.com/art/cover.jpg"
        assertEquals(plainHost, ArtworkUrlUpgrader.upgradeGoogleArtUrl(plainHost))
    }

    @Test
    fun candidateUrlsForHighRes_buildsMaxResCascadeAndSkipsLocalIds() {
        val ytCandidates = ArtworkUrlUpgrader.candidateUrlsForHighRes(
            artworkUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            trackId = "dQw4w9WgXcQ",
        )
        assertTrue(ytCandidates.first().endsWith("/maxresdefault.jpg"))
        assertTrue(ytCandidates.any { it.endsWith("/sddefault.jpg") })
        assertTrue(ytCandidates.any { it.endsWith("/hqdefault.jpg") })

        val localCandidates = ArtworkUrlUpgrader.candidateUrlsForHighRes(
            artworkUrl = null,
            trackId = "local:42",
        )
        assertTrue(localCandidates.isEmpty())
    }

    @Test
    fun cropLetterboxBars_stripsFourByThreeBlackBarsAndPreservesSquareArt() {
        // 480×360 4:3 image with 45px black top/bottom letterbox bars and bright middle
        val w = 480
        val h = 360
        val pixels = IntArray(w * h) { idx ->
            val y = idx / w
            if (y in 45 until 315) AndroidColor.rgb(210, 120, 90) else AndroidColor.BLACK
        }
        val letterboxed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        letterboxed.setPixels(pixels, 0, w, 0, 0, w, h)

        val cropped = ArtworkUrlUpgrader.cropLetterboxBars(letterboxed)
        assertEquals(480, cropped.width)
        assertEquals(270, cropped.height)
        cropped.recycle()
        letterboxed.recycle()

        // Solid-black 4:3 album cover must NOT be cropped
        val allBlack = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888)
        allBlack.eraseColor(AndroidColor.BLACK)
        val untouchedBlack = ArtworkUrlUpgrader.cropLetterboxBars(allBlack)
        assertEquals(360, untouchedBlack.height)
        allBlack.recycle()

        // 400×400 square cover must stay untouched
        val square = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        square.eraseColor(AndroidColor.BLUE)
        val untouched = ArtworkUrlUpgrader.cropLetterboxBars(square)
        assertEquals(400, untouched.width)
        assertEquals(400, untouched.height)
        square.recycle()
    }

    @Test
    fun cropTightTransparentBounds_removesAdaptiveIconSafeZoneMargin() {
        val side = 200
        val pixels = IntArray(side * side) { idx ->
            val x = idx % side
            val y = idx / side
            if (x in 60 until 140 && y in 60 until 140) {
                AndroidColor.rgb(29, 185, 84)
            } else {
                AndroidColor.TRANSPARENT
            }
        }
        val adaptiveIcon = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        adaptiveIcon.setPixels(pixels, 0, side, 0, 0, side, side)

        val tight = ArtworkUrlUpgrader.cropTightTransparentBounds(adaptiveIcon)
        assertTrue(tight.width < 110)
        assertEquals(tight.width, tight.height)
        if (tight !== adaptiveIcon) tight.recycle()
        adaptiveIcon.recycle()
    }

    @Test
    fun shareCardRenderer_rendersAllPresetsRatiosAndMultiLineLyricsAtExactDimensions() {
        val track = Track(
            id = "yt_hd_01",
            title = "Terlalu Cinta",
            artistName = "Rossa",
            albumName = "Kembali",
            albumId = "alb_1",
            durationSec = 246,
            artworkUrl = "",
            streamUrl = "https://music.youtube.com/watch?v=yt_hd_01",
            downloadUrl = null,
            isDownloadAllowed = true,
            releaseYear = 2006,
        )
        val fiveLines = listOf(
            "Jangan tanyakan mengapa",
            "Karena ku tak tahu lagi",
            "Terlalu cinta membuatku",
            "Tak bisa melepas dirimu",
            "Walau hati ini terluka",
        )
        val sampleArt = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(42, 130, 196))
        }
        val sampleLogo = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(29, 185, 84))
        }

        try {
            // Every ratio × preset for Track Card
            for (ratio in ShareCardAspectRatio.entries) {
                for (preset in ShareCardThemePreset.entries) {
                    val bmp = ShareCardRenderer.renderTrackOrLyricCard(
                        track = track,
                        lyricLines = emptyList(),
                        preset = preset,
                        aspectRatio = ratio,
                        accentColorArgb = AndroidColor.rgb(29, 185, 84),
                        artworkBitmap = sampleArt,
                        brandLogoBitmap = sampleLogo,
                        positionMs = 82_000L,
                        durationMs = 246_000L,
                        renderScale = 1.0f,
                    )
                    assertEquals(ratio.widthPx, bmp.width)
                    assertEquals(ratio.heightPx, bmp.height)
                    bmp.recycle()
                }
            }

            // Every ratio × preset for 5-line Multi-Line Lyric Card
            for (ratio in ShareCardAspectRatio.entries) {
                for (preset in ShareCardThemePreset.entries) {
                    val bmp = ShareCardRenderer.renderTrackOrLyricCard(
                        track = track,
                        lyricLines = fiveLines,
                        preset = preset,
                        aspectRatio = ratio,
                        accentColorArgb = AndroidColor.rgb(235, 195, 52),
                        artworkBitmap = sampleArt,
                        brandLogoBitmap = sampleLogo,
                        renderScale = 1.0f,
                    )
                    assertEquals(ratio.widthPx, bmp.width)
                    assertEquals(ratio.heightPx, bmp.height)
                    bmp.recycle()
                }
            }

            // Half-scale WYSIWYG preview check (9:16 -> 540×960)
            val preview = ShareCardRenderer.renderTrackOrLyricCard(
                track = track,
                lyricLines = fiveLines.take(2),
                preset = ShareCardThemePreset.VINYL,
                aspectRatio = ShareCardAspectRatio.STORY_9_16,
                renderScale = 0.5f,
            )
            assertEquals(540, preview.width)
            assertEquals(960, preview.height)
            preview.recycle()
        } finally {
            sampleArt.recycle()
            sampleLogo.recycle()
        }
    }

    @Test
    fun shareCardRenderer_rendersBentoInsightsCardAcrossAllRatiosAndPresets() {
        val sampleTrack = Track(
            id = "yt_i1",
            title = "Takut",
            artistName = "Idgitaf",
            albumName = "Mengudara",
            albumId = "a1",
            durationSec = 218,
            artworkUrl = "",
            streamUrl = "https://music.youtube.com/watch?v=yt_i1",
            downloadUrl = null,
            isDownloadAllowed = true,
            releaseYear = 2021,
        )
        val insights = ListeningInsights(
            totalListeningMinutes = 428L,
            totalListenMs = 428L * 60_000L,
            totalTracksPlayed = 94,
            totalPositivePlays = 94,
            peakBucket = TimeOfDayBucket.LATE_NIGHT,
            topArtists = listOf(
                ArtistInsight("Idgitaf", 180L * 60_000L, 38, 0.42f, null),
                ArtistInsight("Rossa", 120L * 60_000L, 26, 0.28f, null),
                ArtistInsight("Tulus", 90L * 60_000L, 19, 0.20f, null),
            ),
            topTracks = listOf(
                TrackAffinity(sampleTrack, 24, 0, 90L * 60_000L, 1_700_000_000_000L),
                TrackAffinity(sampleTrack.copy(id = "yt_i2", title = "Satu-Satu"), 16, 0, 60L * 60_000L, 1_700_000_000_000L),
                TrackAffinity(sampleTrack.copy(id = "yt_i3", title = "Hati-Hati di Jalan", artistName = "Tulus"), 12, 0, 45L * 60_000L, 1_700_000_000_000L),
            ),
            timeDistribution = listOf(
                TimeBucketShare(TimeOfDayBucket.MORNING, 12, 40L * 60_000L, 0.14f),
                TimeBucketShare(TimeOfDayBucket.AFTERNOON, 20, 80L * 60_000L, 0.22f),
                TimeBucketShare(TimeOfDayBucket.EVENING, 24, 110L * 60_000L, 0.26f),
                TimeBucketShare(TimeOfDayBucket.LATE_NIGHT, 38, 198L * 60_000L, 0.38f),
            ),
        )

        for (ratio in ShareCardAspectRatio.entries) {
            for (preset in ShareCardThemePreset.entries) {
                val bmp = ShareCardRenderer.renderInsightsStudioCard(
                    insights = insights,
                    userDisplayName = "Yuyaa",
                    preset = preset,
                    aspectRatio = ratio,
                    accentColorArgb = AndroidColor.rgb(29, 185, 84),
                    renderScale = 1.0f,
                )
                assertEquals(ratio.widthPx, bmp.width)
                assertEquals(ratio.heightPx, bmp.height)
                bmp.recycle()
            }
        }

        // WCAG contrast solver sanity check
        val maxContrast = ShareCardRenderer.wcagContrastRatio(AndroidColor.WHITE, AndroidColor.BLACK)
        assertTrue(maxContrast >= 20.9)
        assertFalse(ShareCardRenderer.backdropHexColors(ShareCardThemePreset.AURA_GLASS).first.isBlank())
    }
}
