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
            "https://lh3.googleusercontent.com/abcXYZ123=w1080-h1080-l90-rj",
            ArtworkUrlUpgrader.upgradeGoogleArtUrl(lowResYtm),
        )

        val channelThumb = "https://yt3.ggpht.com/avatar99=s120-c-k-c0x00ffffff-no-rj"
        assertEquals(
            "https://yt3.ggpht.com/avatar99=w1080-h1080-l90-rj",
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

    @Test
    fun shareCardRenderer_sequentialRendersNeverRecycleCallerArtworkOrLogo() {
        val track = Track(
            id = "yt_recycle_guard_01",
            title = "Tak Segampang Itu",
            artistName = "Anggi Marito",
            albumName = "Tak Segampang Itu",
            albumId = "alb_guard",
            durationSec = 231,
            artworkUrl = "",
            streamUrl = "https://music.youtube.com/watch?v=yt_recycle_guard_01",
            downloadUrl = null,
            isDownloadAllowed = true,
            releaseYear = 2022,
        )
        val lyricLines = listOf(
            "Tak segampang itu ku mencari penggantimu",
            "Tak segampang itu ku menemukan sosok seperti dirimu cinta",
            "Kau tahu betul bagaimana cara meruntuhkan hatiku",
            "Meski ku tahu kau tak lagi sama seperti dulu",
            "Namun rasa ini masih saja tertinggal untukmu",
        )
        // 400×400 artwork and 256×256 logo deliberately exceed 2.2× target sizes so
        // drawProgressiveBitmap exercises its 2× downscaling path on every render.
        val sampleArt = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(66, 135, 245))
        }
        val sampleLogo = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(29, 185, 84))
        }

        val sequence = listOf(
            Triple(lyricLines, ShareCardAspectRatio.STORY_9_16, ShareCardThemePreset.AURA_GLASS),
            Triple(emptyList<String>(), ShareCardAspectRatio.STORY_9_16, ShareCardThemePreset.AURA_GLASS),
            Triple(emptyList<String>(), ShareCardAspectRatio.STORY_9_16, ShareCardThemePreset.VINYL),
            Triple(lyricLines, ShareCardAspectRatio.SQUARE_1_1, ShareCardThemePreset.VINYL),
            Triple(lyricLines, ShareCardAspectRatio.FEED_4_5, ShareCardThemePreset.EDITORIAL),
        )

        try {
            sequence.forEach { (lines, ratio, preset) ->
                val out = ShareCardRenderer.renderTrackOrLyricCard(
                    track = track,
                    lyricLines = lines,
                    preset = preset,
                    aspectRatio = ratio,
                    accentColorArgb = AndroidColor.rgb(29, 185, 84),
                    artworkBitmap = sampleArt,
                    brandLogoBitmap = sampleLogo,
                    positionMs = 64_000L,
                    durationMs = 231_000L,
                    renderScale = 1.0f,
                )
                assertEquals(ratio.widthPx, out.width)
                assertEquals(ratio.heightPx, out.height)
                assertFalse("artworkBitmap must never be recycled during $preset/$ratio render", sampleArt.isRecycled)
                assertFalse("brandLogoBitmap must never be recycled during $preset/$ratio render", sampleLogo.isRecycled)
                out.recycle()
            }
        } finally {
            if (!sampleArt.isRecycled) sampleArt.recycle()
            if (!sampleLogo.isRecycled) sampleLogo.recycle()
        }

        // Extra guard: rendering with already-recycled bitmaps must still succeed without throwing.
        val recycledSafeOut = ShareCardRenderer.renderTrackOrLyricCard(
            track = track,
            lyricLines = emptyList(),
            preset = ShareCardThemePreset.VINYL,
            aspectRatio = ShareCardAspectRatio.STORY_9_16,
            accentColorArgb = AndroidColor.rgb(29, 185, 84),
            artworkBitmap = sampleArt,
            brandLogoBitmap = sampleLogo,
            renderScale = 0.5f,
        )
        assertEquals(540, recycledSafeOut.width)
        assertEquals(960, recycledSafeOut.height)
        recycledSafeOut.recycle()
    }

    @Test
    fun shareCardRenderer_vinylPresetRendersFullDiscAcrossAllRatiosWithoutRecyclingArtwork() {
        val track = Track(
            id = "yt_vinyl_all_ratios",
            title = "Komang",
            artistName = "Raim Laode",
            albumName = "Komang",
            albumId = "alb_vinyl",
            durationSec = 222,
            artworkUrl = "",
            streamUrl = "https://music.youtube.com/watch?v=yt_vinyl_all_ratios",
            downloadUrl = null,
            isDownloadAllowed = true,
            releaseYear = 2022,
        )
        val lyricLines = listOf(
            "Sebab kau terlalu indah dari sekedar kata",
            "Dunia berhenti sejenak menikmati indahmu",
        )
        val sampleArt = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(186, 82, 54))
        }
        val sampleLogo = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(29, 185, 84))
        }

        try {
            for (ratio in ShareCardAspectRatio.entries) {
                // Track mode ("Lagu" tab) with full centered vinyl disc
                val trackCard = ShareCardRenderer.renderTrackOrLyricCard(
                    track = track,
                    lyricLines = emptyList(),
                    preset = ShareCardThemePreset.VINYL,
                    aspectRatio = ratio,
                    accentColorArgb = AndroidColor.rgb(232, 134, 72),
                    artworkBitmap = sampleArt,
                    brandLogoBitmap = sampleLogo,
                    positionMs = 74_000L,
                    durationMs = 222_000L,
                    renderScale = 1.0f,
                )
                assertEquals(ratio.widthPx, trackCard.width)
                assertEquals(ratio.heightPx, trackCard.height)
                assertFalse("artworkBitmap must never be recycled in VINYL track mode ($ratio)", sampleArt.isRecycled)
                assertFalse("brandLogoBitmap must never be recycled in VINYL track mode ($ratio)", sampleLogo.isRecycled)
                trackCard.recycle()

                // Lyric mode ("Lirik" tab) with full circular header vinyl disc
                val lyricCard = ShareCardRenderer.renderTrackOrLyricCard(
                    track = track,
                    lyricLines = lyricLines,
                    preset = ShareCardThemePreset.VINYL,
                    aspectRatio = ratio,
                    accentColorArgb = AndroidColor.rgb(232, 134, 72),
                    artworkBitmap = sampleArt,
                    brandLogoBitmap = sampleLogo,
                    renderScale = 1.0f,
                )
                assertEquals(ratio.widthPx, lyricCard.width)
                assertEquals(ratio.heightPx, lyricCard.height)
                assertFalse("artworkBitmap must never be recycled in VINYL lyric mode ($ratio)", sampleArt.isRecycled)
                assertFalse("brandLogoBitmap must never be recycled in VINYL lyric mode ($ratio)", sampleLogo.isRecycled)
                lyricCard.recycle()
            }
        } finally {
            if (!sampleArt.isRecycled) sampleArt.recycle()
            if (!sampleLogo.isRecycled) sampleLogo.recycle()
        }
    }

    @Test
    fun shareCardRenderer_filtersGenericYouTubeMusicAlbumAndRendersCleanly() {
        val ytMusicTrack = Track(
            id = "yt_generic_album_01",
            title = "Gala Bunga Matahari",
            artistName = "Sal Priadi",
            albumName = "YouTube Music",
            albumId = "",
            durationSec = 209,
            artworkUrl = "",
            streamUrl = "https://music.youtube.com/watch?v=yt_generic_album_01",
            downloadUrl = null,
            isDownloadAllowed = true,
            releaseYear = 2024,
        )
        assertEquals("Sal Priadi", ShareCardRenderer.formatArtistSubtitle(ytMusicTrack))
        assertEquals(
            "Sal Priadi",
            ShareCardRenderer.formatArtistSubtitle(ytMusicTrack.copy(albumName = "Single")),
        )
        assertEquals(
            "Sal Priadi",
            ShareCardRenderer.formatArtistSubtitle(ytMusicTrack.copy(albumName = "Pemutar MOOD")),
        )
        assertEquals(
            "Sal Priadi · MARKERS AND SUCH PENS FLASHDISKS",
            ShareCardRenderer.formatArtistSubtitle(ytMusicTrack.copy(albumName = "MARKERS AND SUCH PENS FLASHDISKS")),
        )

        val sampleArt = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(240, 196, 62))
        }
        try {
            val out = ShareCardRenderer.renderTrackOrLyricCard(
                track = ytMusicTrack,
                lyricLines = emptyList(),
                preset = ShareCardThemePreset.AURA_GLASS,
                aspectRatio = ShareCardAspectRatio.STORY_9_16,
                accentColorArgb = AndroidColor.rgb(240, 196, 62),
                artworkBitmap = sampleArt,
                positionMs = 45_000L,
                durationMs = 209_000L,
                renderScale = 1.0f,
            )
            assertEquals(ShareCardAspectRatio.STORY_9_16.widthPx, out.width)
            assertEquals(ShareCardAspectRatio.STORY_9_16.heightPx, out.height)
            assertFalse(sampleArt.isRecycled)
            out.recycle()
        } finally {
            if (!sampleArt.isRecycled) sampleArt.recycle()
        }
    }
}
