package com.mood.app.data.remote.youtube

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.mood.app.media.cache.YouTubeStreamResolvingDataSourceFactory
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

@RunWith(RobolectricTestRunner::class)
class YouTubeMapperAndResolverTest {

    @Test
    fun extractYouTubeIds_handlesWatchMusicYoutuBeShortsAndPlaylistUrls() {
        assertEquals(
            "ZaI2IlHwmgQ",
            YouTubeMapper.extractYouTubeVideoId("https://music.youtube.com/watch?v=ZaI2IlHwmgQ&feature=share"),
        )
        assertEquals(
            "ZaI2IlHwmgQ",
            YouTubeMapper.extractYouTubeVideoId("https://youtu.be/ZaI2IlHwmgQ?si=abc"),
        )
        assertEquals(
            "abc123_XYZ",
            YouTubeMapper.extractYouTubeVideoId("https://www.youtube.com/shorts/abc123_XYZ"),
        )
        assertNull(YouTubeMapper.extractYouTubeVideoId("https://example.com/audio.mp3"))

        assertEquals(
            "RDCLAK5uy_kset8DisdE7LSD4TNjU6_1",
            YouTubeMapper.extractYouTubePlaylistId(
                "https://music.youtube.com/playlist?list=RDCLAK5uy_kset8DisdE7LSD4TNjU6_1",
            ),
        )
    }

    @Test
    fun toTrack_skipsLiveStreamsAndSetsCanonicalWatchUrlAndDownloadAllowed() {
        val liveItem = StreamInfoItem(
            0,
            "https://www.youtube.com/watch?v=live12345",
            "Live Radio 24/7",
            StreamType.LIVE_STREAM,
        )
        assertNull(YouTubeMapper.toTrack(liveItem))

        val songItem = StreamInfoItem(
            0,
            "https://music.youtube.com/watch?v=ZaI2IlHwmgQ",
            "Pump It",
            StreamType.VIDEO_STREAM,
        ).apply {
            uploaderName = "Black Eyed Peas"
            duration = 213L
            thumbnails = listOf(
                Image(
                    "https://lh3.googleusercontent.com/high-art",
                    544,
                    544,
                    Image.ResolutionLevel.HIGH,
                ),
            )
        }

        val track = YouTubeMapper.toTrack(songItem)!!
        assertEquals("ZaI2IlHwmgQ", track.id)
        assertEquals("Pump It", track.title)
        assertEquals("Black Eyed Peas", track.artistName)
        assertEquals(213, track.durationSec)
        assertEquals("https://www.youtube.com/watch?v=ZaI2IlHwmgQ", track.streamUrl)
        assertEquals("https://www.youtube.com/watch?v=ZaI2IlHwmgQ", track.downloadUrl)
        assertTrue(track.isDownloadAllowed)
        assertEquals("https://lh3.googleusercontent.com/high-art=w1080-h1080-l90-rj", track.artworkUrl)
    }

    @Test
    fun toPlaylist_extractsUrlSafePlaylistId() {
        val playlistItem = PlaylistInfoItem(
            0,
            "https://music.youtube.com/playlist?list=PL_HITS_2026",
            "Workout Pump",
        ).apply {
            uploaderName = "YouTube Music"
            streamCount = 40L
        }

        val playlist = YouTubeMapper.toPlaylist(playlistItem)!!
        assertEquals("PL_HITS_2026", playlist.id)
        assertEquals("Workout Pump", playlist.name)
        assertEquals(40, playlist.trackCount)
    }

    @Test
    fun isYouTubeWatchUrl_requiresHttpOrHttpsSchemeAndTrustedHost() {
        assertTrue(YouTubeMapper.isYouTubeWatchUrl("https://www.youtube.com/watch?v=ZaI2IlHwmgQ"))
        assertTrue(YouTubeMapper.isYouTubeWatchUrl("http://music.youtube.com/watch?v=ZaI2IlHwmgQ"))
        assertTrue(YouTubeMapper.isYouTubeWatchUrl("https://youtu.be/ZaI2IlHwmgQ"))
        assertFalse(YouTubeMapper.isYouTubeWatchUrl("javascript://youtube.com/watch?v=ZaI2IlHwmgQ"))
        assertFalse(YouTubeMapper.isYouTubeWatchUrl("file://youtube.com/watch?v=ZaI2IlHwmgQ"))
        assertFalse(YouTubeMapper.isYouTubeWatchUrl("https://evil-youtube.com/watch?v=ZaI2IlHwmgQ"))
    }

    @Test
    fun streamResolver_cachesWithinTtlAndRefreshesAfterExpiry() {
        var now = 1_000L
        var calls = 0
        val resolver = NewPipeYouTubeAudioStreamResolver(
            initializer = mockk(relaxed = true),
            fetcher = { url ->
                calls++
                "https://rr1.googlevideo.com/videoplayback?call=$calls&src=$url"
            },
            nowMs = { now },
        )

        val first = resolver.resolveAudioUrlBlocking("https://music.youtube.com/watch?v=ZaI2IlHwmgQ")
        val second = resolver.resolveAudioUrlBlocking("https://www.youtube.com/watch?v=ZaI2IlHwmgQ")
        assertEquals(first, second)
        assertEquals(1, calls)

        now += 91L * 60L * 1000L
        val refreshed = resolver.resolveAudioUrlBlocking("https://www.youtube.com/watch?v=ZaI2IlHwmgQ")
        assertEquals(2, calls)
        assertTrue(refreshed.contains("call=2"))
    }

    @Test
    fun resolvingDataSourceFactory_rewritesYouTubeWatchUrlsAndPassesThroughDirectUrls() {
        val openedSpec = slot<DataSpec>()
        val delegateDataSource = mockk<DataSource>(relaxed = true) {
            every { open(capture(openedSpec)) } returns 100L
        }
        val delegateFactory = DataSource.Factory { delegateDataSource }
        val resolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String) = resolveAudioUrlBlocking(watchUrl)
            override fun resolveAudioUrlBlocking(watchUrl: String): String =
                "https://rr2.googlevideo.com/audio.m4a"
        }

        val factory = YouTubeStreamResolvingDataSourceFactory(resolver).wrap(delegateFactory)
        val ds1 = factory.createDataSource()
        ds1.open(
            DataSpec.Builder()
                .setUri(Uri.parse("https://www.youtube.com/watch?v=ZaI2IlHwmgQ"))
                .setKey("ZaI2IlHwmgQ")
                .build(),
        )
        assertEquals("https://rr2.googlevideo.com/audio.m4a", openedSpec.captured.uri.toString())
        assertEquals("ZaI2IlHwmgQ", openedSpec.captured.key)

        val ds2 = factory.createDataSource()
        ds2.open(DataSpec.Builder().setUri(Uri.parse("https://cdn.example.com/file.mp3")).build())
        assertEquals("https://cdn.example.com/file.mp3", openedSpec.captured.uri.toString())
    }
}
