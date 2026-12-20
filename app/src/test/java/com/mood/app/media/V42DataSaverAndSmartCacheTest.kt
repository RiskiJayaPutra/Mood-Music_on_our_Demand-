package com.mood.app.media

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.UserSettings
import com.mood.app.media.cache.DynamicLruCacheEvictor
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import io.mockk.every
import io.mockk.mockk
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class V42DataSaverAndSmartCacheTest {

    @Test
    fun userSettings_defaultsToAutoQualityAnd1GbSmartCache_andSanitizesCapOptions() {
        val defaults = UserSettings()
        assertEquals(AudioQualityPreference.AUTO, defaults.audioQuality)
        assertEquals(1024, defaults.streamCacheMaxMb)
        assertEquals(listOf(300, 500, 1024), UserSettings.STREAM_CACHE_OPTIONS_MB)

        assertEquals(300, UserSettings.sanitizeStreamCacheMaxMb(300))
        assertEquals(500, UserSettings.sanitizeStreamCacheMaxMb(500))
        assertEquals(1024, UserSettings.sanitizeStreamCacheMaxMb(1024))
        assertEquals(1024, UserSettings.sanitizeStreamCacheMaxMb(9999))
        assertEquals(1024, UserSettings.sanitizeStreamCacheMaxMb(0))
        assertEquals(1024, UserSettings.sanitizeStreamCacheMaxMb(-50))
    }

    @Test
    fun artworkUrlUpgrader_thumbnailUrlForList_downgradesGoogleArtAndYtimgWithoutBreakingShareHd() {
        val hdGoogle = "https://lh3.googleusercontent.com/art123=w1080-h1080-l90-rj"
        val tinyGoogle = "https://lh3.googleusercontent.com/art123=w60-h60-l90-rj"
        val channelArt = "https://yt3.ggpht.com/avatar99=s800"
        val ytMaxRes = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        val ytSdRes = "https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg?sqp=-oaymwEc"

        assertEquals(
            "https://lh3.googleusercontent.com/art123=w226-h226-l80-rj",
            ArtworkUrlUpgrader.thumbnailUrlForList(hdGoogle),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/art123=w226-h226-l80-rj",
            ArtworkUrlUpgrader.thumbnailUrlForList(tinyGoogle),
        )
        assertEquals(
            "https://yt3.ggpht.com/avatar99=w226-h226-l80-rj",
            ArtworkUrlUpgrader.thumbnailUrlForList(channelArt),
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg",
            ArtworkUrlUpgrader.thumbnailUrlForList(ytMaxRes),
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg",
            ArtworkUrlUpgrader.thumbnailUrlForList(ytSdRes),
        )

        assertEquals(
            listOf(
                "https://lh3.googleusercontent.com/art123=w226-h226-l80-rj",
                hdGoogle,
            ),
            ArtworkUrlUpgrader.candidateUrlsForListThumbnail(hdGoogle),
        )
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg",
                ytMaxRes,
            ),
            ArtworkUrlUpgrader.candidateUrlsForListThumbnail(ytMaxRes),
        )
        assertTrue(ArtworkUrlUpgrader.candidateUrlsForListThumbnail("   ").isEmpty())

        // Share Studio HD upgrader must stay untouched at 1080×1080
        assertEquals(
            "https://lh3.googleusercontent.com/art123=w1080-h1080-l90-rj",
            ArtworkUrlUpgrader.upgradeGoogleArtUrl(tinyGoogle),
        )
    }

    @Test
    fun artworkUrlUpgrader_candidateUrlsForNowPlaying_uses544pxOnMeteredCellularAnd1080pxOnWifi() {
        val rawGoogle = "https://lh3.googleusercontent.com/coverABC=w60-h60-l90-rj"

        val cellularGoogle = ArtworkUrlUpgrader.candidateUrlsForNowPlaying(
            artworkUrl = rawGoogle,
            trackId = null,
            isMeteredNetwork = true,
        )
        assertEquals(
            listOf(
                "https://lh3.googleusercontent.com/coverABC=w544-h544-l85-rj",
                "https://lh3.googleusercontent.com/coverABC=w300-h300-l80-rj",
                rawGoogle,
            ),
            cellularGoogle,
        )

        val wifiGoogle = ArtworkUrlUpgrader.candidateUrlsForNowPlaying(
            artworkUrl = rawGoogle,
            trackId = null,
            isMeteredNetwork = false,
        )
        assertEquals(
            "https://lh3.googleusercontent.com/coverABC=w1080-h1080-l90-rj",
            wifiGoogle.first(),
        )

        val rawYtimg = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
        val cellularYtimg = ArtworkUrlUpgrader.candidateUrlsForNowPlaying(
            artworkUrl = rawYtimg,
            trackId = "dQw4w9WgXcQ",
            isMeteredNetwork = true,
        )
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg",
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            ),
            cellularYtimg,
        )
        assertFalse(cellularYtimg.any { it.contains("maxresdefault") })

        val wifiYtimg = ArtworkUrlUpgrader.candidateUrlsForNowPlaying(
            artworkUrl = rawYtimg,
            trackId = "dQw4w9WgXcQ",
            isMeteredNetwork = false,
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
            wifiYtimg.first(),
        )
    }

    @Test
    fun dynamicLruCacheEvictor_evictsOldestOnInsertAndImmediatelyWhenCapIsLowered() {
        val evictor = DynamicLruCacheEvictor(initialMaxBytes = 1_000L)
        val removedKeys = mutableListOf<String>()
        val cache = mockk<Cache>(relaxed = true)
        every { cache.removeSpan(any()) } answers {
            val span = firstArg<CacheSpan>()
            removedKeys += span.key
            evictor.onSpanRemoved(cache, span)
        }

        val spanA = CacheSpan("track-a", 0L, 400L, 100L, File("a"))
        val spanB = CacheSpan("track-b", 0L, 400L, 200L, File("b"))
        val spanC = CacheSpan("track-c", 0L, 400L, 300L, File("c"))

        evictor.onSpanAdded(cache, spanA)
        evictor.onSpanAdded(cache, spanB)
        assertEquals(800L, evictor.currentSizeBytes)
        assertTrue(removedKeys.isEmpty())

        // Adding spanC brings total to 1200 > 1000 -> oldest spanA (ts=100) must be evicted
        evictor.onSpanAdded(cache, spanC)
        assertEquals(listOf("track-a"), removedKeys)
        assertEquals(800L, evictor.currentSizeBytes)

        // Touch spanB to make it newest (ts=500), so spanC (ts=300) is now the oldest
        val spanBTouched = CacheSpan("track-b", 0L, 400L, 500L, File("b"))
        evictor.onSpanTouched(cache, spanB, spanBTouched)
        assertEquals(800L, evictor.currentSizeBytes)

        // Lowering maxBytes from 1000 -> 500 immediately evicts spanC (ts=300), leaving only spanB (400 <= 500)
        evictor.updateMaxBytes(cache, 500L)
        assertEquals(listOf("track-a", "track-c"), removedKeys)
        assertEquals(400L, evictor.currentSizeBytes)
        assertEquals(500L, evictor.currentMaxBytes)

        // Proactive eviction on onStartFile when upcoming span would exceed 500B cap
        evictor.onStartFile(cache, "track-d", 0L, 250L)
        assertEquals(listOf("track-a", "track-c", "track-b"), removedKeys)
        assertEquals(0L, evictor.currentSizeBytes)

        // Raising cap allows larger spans without eviction
        evictor.updateMaxBytes(cache, 2_000L)
        val spanD = CacheSpan("track-d", 0L, 900L, 600L, File("d"))
        val spanE = CacheSpan("track-e", 0L, 900L, 700L, File("e"))
        evictor.onSpanAdded(cache, spanD)
        evictor.onSpanAdded(cache, spanE)
        assertEquals(1_800L, evictor.currentSizeBytes)
        assertEquals(3, removedKeys.size)
    }
}
