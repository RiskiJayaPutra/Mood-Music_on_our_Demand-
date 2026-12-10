package com.mood.app.data.remote.youtube

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.mood.app.media.cache.YouTubeStreamResolvingDataSourceFactory
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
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
    fun selectBestAudioStream_prefersProgressiveM4aAndIgnoresDash() {
        val dashStream = mockk<AudioStream> {
            every { isUrl } returns true
            every { deliveryMethod } returns DeliveryMethod.DASH
            every { content } returns "https://dash.example/manifest.mpd"
            every { format } returns MediaFormat.M4A
            every { averageBitrate } returns 320
            every { bitrate } returns 320_000
        }
        val opusStream = mockk<AudioStream> {
            every { isUrl } returns true
            every { deliveryMethod } returns DeliveryMethod.PROGRESSIVE_HTTP
            every { content } returns "https://cdn.example/opus.webm"
            every { format } returns MediaFormat.WEBMA_OPUS
            every { averageBitrate } returns 160
            every { bitrate } returns 160_000
        }
        val m4aStream = mockk<AudioStream> {
            every { isUrl } returns true
            every { deliveryMethod } returns DeliveryMethod.PROGRESSIVE_HTTP
            every { content } returns "https://cdn.example/aac.m4a"
            every { format } returns MediaFormat.M4A
            every { averageBitrate } returns 128
            every { bitrate } returns 128_000
        }

        val chosen = YouTubeMapper.selectBestAudioStream(listOf(dashStream, opusStream, m4aStream))
        assertEquals("https://cdn.example/aac.m4a", chosen?.content)
    }

    @Test
    fun selectBestAudioStream_whenPreferLowBitrate_picksSmallestProgressiveM4a() {
        val lowM4a = mockk<AudioStream> {
            every { isUrl } returns true
            every { deliveryMethod } returns DeliveryMethod.PROGRESSIVE_HTTP
            every { content } returns "https://cdn.example/aac-low.m4a"
            every { format } returns MediaFormat.M4A
            every { averageBitrate } returns 48
            every { bitrate } returns 48_000
        }
        val highM4a = mockk<AudioStream> {
            every { isUrl } returns true
            every { deliveryMethod } returns DeliveryMethod.PROGRESSIVE_HTTP
            every { content } returns "https://cdn.example/aac-high.m4a"
            every { format } returns MediaFormat.M4A
            every { averageBitrate } returns 256
            every { bitrate } returns 256_000
        }

        val saver = YouTubeMapper.selectBestAudioStream(listOf(highM4a, lowM4a), preferLowBitrate = true)
        val high = YouTubeMapper.selectBestAudioStream(listOf(highM4a, lowM4a), preferLowBitrate = false)
        assertEquals("https://cdn.example/aac-low.m4a", saver?.content)
        assertEquals("https://cdn.example/aac-high.m4a", high?.content)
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
