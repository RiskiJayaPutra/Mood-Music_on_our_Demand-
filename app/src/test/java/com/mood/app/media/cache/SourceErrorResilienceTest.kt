package com.mood.app.media.cache

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.mood.app.data.remote.youtube.NewPipeYouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.media.controller.PlayerControllerManager
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod

@RunWith(RobolectricTestRunner::class)
class SourceErrorResilienceTest {

    private fun fakeStream(
        url: String,
        itag: Int,
        format: MediaFormat,
        avgKbps: Int,
        codec: String,
    ): AudioStream {
        val stream = mockk<AudioStream>(relaxed = true)
        every { stream.isUrl } returns true
        every { stream.deliveryMethod } returns DeliveryMethod.PROGRESSIVE_HTTP
        every { stream.content } returns url
        every { stream.itag } returns itag
        every { stream.format } returns format
        every { stream.averageBitrate } returns avgKbps
        every { stream.bitrate } returns avgKbps * 1000
        every { stream.codec } returns codec
        return stream
    }

    @Test
    fun rankAudioStreams_dataSaverOrdersReliableItag250Then140Then251Before403Prone249And139() {
        val m4a139 = fakeStream("https://cdn.example/139.m4a", 139, MediaFormat.M4A, 48, "mp4a.40.5")
        val m4a140 = fakeStream("https://cdn.example/140.m4a", 140, MediaFormat.M4A, 128, "mp4a.40.2")
        val opus249 = fakeStream("https://cdn.example/249.webm", 249, MediaFormat.WEBMA_OPUS, 50, "opus")
        val opus250 = fakeStream("https://cdn.example/250.webm", 250, MediaFormat.WEBMA_OPUS, 70, "opus")
        val opus251 = fakeStream("https://cdn.example/251.webm", 251, MediaFormat.WEBMA_OPUS, 160, "opus")

        val ranked = NewPipeYouTubeAudioStreamResolver.rankAudioStreams(
            audioStreams = listOf(m4a139, opus249, opus251, m4a140, opus250),
            quality = AudioQualityPreference.DATA_SAVER,
        )

        assertEquals(
            listOf(
                "https://cdn.example/250.webm",
                "https://cdn.example/140.m4a",
                "https://cdn.example/251.webm",
                "https://cdn.example/249.webm",
                "https://cdn.example/139.m4a",
            ),
            ranked.map { it.content },
        )
    }

    @Test
    fun resolvingDataSource_failsOverAcrossRankedCandidatesOnHttp403WithoutReExtractingAndEvictsCache() {
        val watchUrl = "https://www.youtube.com/watch?v=2MyjWg7P00A"
        val badUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=249"
        val goodUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=250"

        val failedMarked = mutableListOf<String>()
        val evictedKeys = mutableListOf<String>()
        var invalidations = 0

        val resolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String) = badUrl
            override fun resolveAudioUrlBlocking(watchUrl: String) = badUrl
            override fun resolveAudioCandidateUrlsBlocking(watchUrl: String) = listOf(badUrl, goodUrl)
            override fun markStreamUrlFailed(watchUrl: String, failedUrl: String) {
                failedMarked.add(failedUrl)
            }
            override fun invalidate(watchUrl: String) {
                invalidations++
            }
        }

        val openedUrls = mutableListOf<String>()
        val upstream = object : BaseDataSource(true) {
            override fun open(dataSpec: DataSpec): Long {
                val url = dataSpec.uri.toString()
                openedUrls.add(url)
                if (url == badUrl) {
                    throw HttpDataSource.InvalidResponseCodeException(
                        403,
                        "Forbidden",
                        null,
                        emptyMap(),
                        dataSpec,
                        ByteArray(0),
                    )
                }
                return 2_400_000L
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val resolving = YouTubeResolvingDataSource(
            upstream = upstream,
            streamResolver = resolver,
            onStreamCacheEvict = { key -> evictedKeys.add(key) },
        )

        val spec = DataSpec.Builder()
            .setUri(Uri.parse(watchUrl))
            .setKey("2MyjWg7P00A")
            .build()

        val length = resolving.open(spec)

        assertEquals(2_400_000L, length)
        assertEquals(listOf(badUrl, goodUrl), openedUrls)
        assertEquals(listOf(badUrl), failedMarked)
        assertEquals(listOf("2MyjWg7P00A"), evictedKeys)
        assertEquals(0, invalidations)
    }

    @Test
    fun resolvingDataSource_retriesTransientExtractionFailureOnceAndWrapsNonIoException() {
        val watchUrl = "https://www.youtube.com/watch?v=m9SMT5ipbxk"
        val goodUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=251"
        var resolveAttempts = 0
        var invalidations = 0

        val resolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String) = resolveAudioUrlBlocking(watchUrl)
            override fun resolveAudioUrlBlocking(watchUrl: String): String {
                resolveAttempts++
                if (resolveAttempts == 1) {
                    throw IllegalStateException("Temporary NewPipe parse hiccup")
                }
                return goodUrl
            }
            override fun invalidate(watchUrl: String) {
                invalidations++
            }
        }

        val upstream = object : BaseDataSource(true) {
            override fun open(dataSpec: DataSpec): Long = 4_000_000L
            override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val resolving = YouTubeResolvingDataSource(upstream = upstream, streamResolver = resolver)
        val length = resolving.open(DataSpec(Uri.parse(watchUrl)))

        assertEquals(4_000_000L, length)
        assertEquals(2, resolveAttempts)
        assertEquals(1, invalidations)
    }

    @Test
    fun qualityScopedStreamCacheKeyFactory_isolatesWifiHighAndCellularDataSaverKeys() {
        var activeQuality = AudioQualityPreference.HIGH
        val keyFactory = QualityScopedStreamCacheKeyFactory(
            effectiveQualityProvider = { activeQuality },
        )

        val ytSpec = DataSpec.Builder()
            .setUri(Uri.parse("https://www.youtube.com/watch?v=FtjnAkW72hE"))
            .setKey("FtjnAkW72hE")
            .build()

        assertEquals("FtjnAkW72hE|HIGH", keyFactory.buildCacheKey(ytSpec))

        activeQuality = AudioQualityPreference.DATA_SAVER
        assertEquals("FtjnAkW72hE|DATA_SAVER", keyFactory.buildCacheKey(ytSpec))

        // Local or non-YouTube URIs remain untouched
        val localSpec = DataSpec.Builder()
            .setUri(Uri.parse("content://media/external/audio/media/42"))
            .setKey("local-42")
            .build()
        assertEquals("local-42", keyFactory.buildCacheKey(localSpec))
    }

    @Test
    fun playerControllerErrorFormatting_replacesGenericSourceErrorWithClearIndonesianMessage() {
        val http403Cause = HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            DataSpec(Uri.parse("https://rr1---sn.googlevideo.com/videoplayback")),
            ByteArray(0),
        )
        val http403Ex = PlaybackException(
            "Source error",
            http403Cause,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )
        val friendly403 = PlayerControllerManager.formatUserFriendlyPlaybackError(http403Ex)
        assertTrue(friendly403.contains("HTTP 403"))
        assertFalse(friendly403.equals("Source error", ignoreCase = true))
        assertTrue(PlayerControllerManager.describePlaybackErrorCause(http403Ex).contains("HTTP 403"))

        val timeoutEx = PlaybackException(
            "Source error",
            SocketTimeoutException("timeout"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )
        val friendlyTimeout = PlayerControllerManager.formatUserFriendlyPlaybackError(timeoutEx)
        assertTrue(friendlyTimeout.contains("Koneksi internet", ignoreCase = true))

        val genericSourceEx = PlaybackException(
            "Source error",
            IOException("unexpected"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val friendlyGeneric = PlayerControllerManager.formatUserFriendlyPlaybackError(genericSourceEx)
        assertFalse(friendlyGeneric.equals("Source error", ignoreCase = true))
        assertTrue(friendlyGeneric.contains("Gagal memuat sumber audio", ignoreCase = true))
    }

    @Test
    fun resolvingDataSource_refreshActiveWatchUriPreservesMatchingItagAndReturnsNullWhenMissing() {
        val watchUrl = "https://www.youtube.com/watch?v=2MyjWg7P00A"
        val stale251 = "https://rr1---sn-stale.googlevideo.com/videoplayback?itag=251&expire=100"
        val fresh250 = "https://rr2---sn-fresh.googlevideo.com/videoplayback?itag=250&expire=999"
        val fresh251 = "https://rr2---sn-fresh.googlevideo.com/videoplayback?itag=251&expire=999"
        val fresh140 = "https://rr2---sn-fresh.googlevideo.com/videoplayback?itag=140&expire=999"

        val failedMarked = mutableListOf<String>()
        var invalidations = 0
        var nextCandidates = listOf(stale251)

        val resolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String) = nextCandidates.first()
            override fun resolveAudioUrlBlocking(watchUrl: String) = nextCandidates.first()
            override fun resolveAudioCandidateUrlsBlocking(watchUrl: String) = nextCandidates
            override fun markStreamUrlFailed(watchUrl: String, failedUrl: String) {
                failedMarked.add(failedUrl)
            }
            override fun invalidate(watchUrl: String) {
                invalidations++
            }
        }

        val upstream = object : BaseDataSource(true) {
            override fun open(dataSpec: DataSpec): Long = 2_000_000L
            override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val resolving = YouTubeResolvingDataSource(upstream = upstream, streamResolver = resolver)
        resolving.open(DataSpec(Uri.parse(watchUrl)))

        // Matching itag=251 must be picked even when itag=250 appears first in fresh candidates.
        nextCandidates = listOf(fresh250, fresh251)
        val refreshedMatching = resolving.refreshActiveWatchUri(Uri.parse(stale251))
        assertEquals(Uri.parse(fresh251), refreshedMatching)
        assertEquals(listOf(stale251), failedMarked)
        assertEquals(1, invalidations)

        // When no candidate matches failed itag=251, refresh must return null instead of splicing codecs.
        nextCandidates = listOf(fresh140, fresh250)
        val refreshedMissing = resolving.refreshActiveWatchUri(Uri.parse(stale251))
        assertNull(refreshedMissing)
        assertEquals(2, invalidations)
    }
}
