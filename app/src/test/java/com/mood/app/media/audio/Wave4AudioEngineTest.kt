package com.mood.app.media.audio

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.mood.app.data.remote.youtube.NewPipeInitializer
import com.mood.app.data.remote.youtube.NewPipeYouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.media.cache.YouTubeResolvingDataSource
import com.mood.app.media.controller.extractLoudnessDbFromExtras
import com.mood.app.media.controller.toDomainTrackOrNull
import com.mood.app.media.controller.toMediaItem
import com.mood.app.media.service.MoodPlaybackService
import io.mockk.every
import io.mockk.mockk
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Wave4AudioEngineTest {

    @Test
    fun mediaItemMapper_roundTripsLoudnessDbAndHandlesDoubleOrMissingExtras() {
        val track = sampleTrack(id = "yt_loud_1", loudnessDb = -5.4f)
        val mediaItem = track.toMediaItem()

        val extras = mediaItem.mediaMetadata.extras
        assertNotNull(extras)
        assertTrue(extras!!.containsKey(MoodPlaybackService.EXTRA_LOUDNESS_DB))
        assertEquals(-5.4f, extras.getFloat(MoodPlaybackService.EXTRA_LOUDNESS_DB), 1e-4f)

        val reconstructed = mediaItem.toDomainTrackOrNull()
        assertNotNull(reconstructed)
        assertEquals(-5.4f, reconstructed!!.loudnessDb!!, 1e-4f)

        val neutralTrack = sampleTrack(id = "yt_neutral_1", loudnessDb = null)
        val neutralItem = neutralTrack.toMediaItem()
        assertNull(neutralItem.mediaMetadata.extras)
        assertNull(neutralItem.toDomainTrackOrNull()?.loudnessDb)

        val nanTrack = sampleTrack(id = "yt_nan_1", loudnessDb = Float.NaN)
        assertNull(nanTrack.toMediaItem().mediaMetadata.extras)

        val doubleBundle = Bundle().apply {
            putDouble(MoodPlaybackService.EXTRA_LOUDNESS_DB, 3.25)
        }
        assertEquals(3.25f, extractLoudnessDbFromExtras(doubleBundle)!!, 1e-4f)
    }

    @Test
    fun streamResolver_extractsPlayerResponseLoudnessAndCachesByVideoIdAndWatchUrl() {
        val playerResponse = linkedMapOf<String, Any>(
            "playerConfig" to linkedMapOf<String, Any>(
                "audioConfig" to linkedMapOf<String, Any>(
                    "loudnessDb" to -4.75,
                ),
            ),
        )
        val extracted = NewPipeYouTubeAudioStreamResolver.extractLoudnessDbFromPlayerResponse(playerResponse)
        assertNotNull(extracted)
        assertEquals(-4.75f, extracted!!, 1e-4f)
        assertEquals(475, MoodLoudnessNormalizer.computeTargetGainMb(extracted))

        val perceptualFallback = linkedMapOf<String, Any>(
            "playerConfig" to linkedMapOf<String, Any>(
                "audioConfig" to linkedMapOf<String, Any>(
                    "perceptualLoudnessDb" to 2.5,
                ),
            ),
        )
        assertEquals(
            2.5f,
            NewPipeYouTubeAudioStreamResolver.extractLoudnessDbFromPlayerResponse(perceptualFallback)!!,
            1e-4f,
        )

        val resolver = NewPipeYouTubeAudioStreamResolver(
            initializer = mockk<NewPipeInitializer>(relaxed = true),
            fetcher = { "https://cdn.example/audio.webm" },
            nowMs = { 5_000L },
        )
        resolver.cacheLoudnessForTest("https://www.youtube.com/watch?v=dQw4w9WgXcQ", -4.75f)
        assertEquals(-4.75f, resolver.cachedLoudnessDb("dQw4w9WgXcQ")!!, 1e-4f)
        assertEquals(-4.75f, resolver.cachedLoudnessDb("https://music.youtube.com/watch?v=dQw4w9WgXcQ")!!, 1e-4f)
    }

    @Test
    fun streamSelector_handlesOpus251HighM4aAndAutoMeteredQualityResolution() {
        assertEquals(
            AudioQualityPreference.HIGH,
            NewPipeYouTubeAudioStreamResolver.resolveEffectiveQuality(
                preference = AudioQualityPreference.AUTO,
                isNetworkMetered = false,
            ),
        )
        assertEquals(
            AudioQualityPreference.DATA_SAVER,
            NewPipeYouTubeAudioStreamResolver.resolveEffectiveQuality(
                preference = AudioQualityPreference.AUTO,
                isNetworkMetered = true,
            ),
        )

        val opus251 = fakeAudioStream(
            url = "https://cdn.example/opus-251.webm",
            format = MediaFormat.WEBMA_OPUS,
            itag = 251,
            avgBitrate = 160,
            codec = "opus",
        )
        val opus250 = fakeAudioStream(
            url = "https://cdn.example/opus-250.webm",
            format = MediaFormat.WEBMA_OPUS,
            itag = 250,
            avgBitrate = 70,
            codec = "opus",
        )
        val opus249 = fakeAudioStream(
            url = "https://cdn.example/opus-249.webm",
            format = MediaFormat.WEBMA_OPUS,
            itag = 249,
            avgBitrate = 50,
            codec = "opus",
        )
        val m4a140 = fakeAudioStream(
            url = "https://cdn.example/m4a-140.m4a",
            format = MediaFormat.M4A,
            itag = 140,
            avgBitrate = 128,
            codec = "mp4a.40.2",
        )
        val m4a141 = fakeAudioStream(
            url = "https://cdn.example/m4a-141.m4a",
            format = MediaFormat.M4A,
            itag = 141,
            avgBitrate = 256,
            codec = "mp4a.40.2",
        )
        val m4a139 = fakeAudioStream(
            url = "https://cdn.example/m4a-139.m4a",
            format = MediaFormat.M4A,
            itag = 139,
            avgBitrate = 48,
            codec = "mp4a.40.5",
        )

        // HIGH prefers Opus 251 (160 kbps) over standard M4A 140 (128 kbps).
        val highOpusChoice = NewPipeYouTubeAudioStreamResolver.selectBestAudioStream(
            audioStreams = listOf(m4a139, m4a140, opus249, opus250, opus251),
            quality = AudioQualityPreference.HIGH,
        )
        assertEquals(opus251.content, highOpusChoice?.content)

        // When ultra-high M4A 141 (256 kbps) is available, HIGH picks it.
        val ultraHighChoice = NewPipeYouTubeAudioStreamResolver.selectBestAudioStream(
            audioStreams = listOf(m4a140, opus251, m4a141),
            quality = AudioQualityPreference.HIGH,
        )
        assertEquals(m4a141.content, ultraHighChoice?.content)

        // DATA_SAVER picks reliable ~70 kbps Opus (itag 250) first over 50 kbps (249) / 48 kbps (139)
        // which frequently hit HTTP 403 on YouTube VISIONOS CDN edges.
        val dataSaverChoice = NewPipeYouTubeAudioStreamResolver.selectBestAudioStream(
            audioStreams = listOf(m4a139, m4a140, opus249, opus250, opus251),
            quality = AudioQualityPreference.DATA_SAVER,
        )
        assertEquals(opus250.content, dataSaverChoice?.content)

        // AUTO adapts dynamically based on metered network state.
        val autoWifi = NewPipeYouTubeAudioStreamResolver.selectBestAudioStream(
            audioStreams = listOf(m4a140, opus250, opus251),
            quality = AudioQualityPreference.AUTO,
            isNetworkMetered = false,
        )
        val autoCellular = NewPipeYouTubeAudioStreamResolver.selectBestAudioStream(
            audioStreams = listOf(m4a140, opus250, opus251),
            quality = AudioQualityPreference.AUTO,
            isNetworkMetered = true,
        )
        assertEquals(opus251.content, autoWifi?.content)
        assertEquals(opus250.content, autoCellular?.content)
    }

    @Test
    fun resolvingDataSource_retriesOnceOnHttp503AndSocketTimeoutAndDoesNotRetry404() {
        val watchSpec = DataSpec(Uri.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))

        // 1. HTTP 503 invalidates and retries once.
        var resolves503 = 0
        var invalidated503 = 0
        val resolver503 = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String) = resolveAudioUrlBlocking(watchUrl)
            override fun resolveAudioUrlBlocking(watchUrl: String): String {
                resolves503++
                return if (resolves503 == 1) "https://cdn.example/edge-503.webm" else "https://cdn.example/edge-ok.webm"
            }

            override fun invalidate(watchUrl: String) {
                invalidated503++
            }
        }
        val upstream503 = fakeUpstream { spec ->
            if (spec.uri.toString().contains("edge-503")) {
                throw HttpDataSource.InvalidResponseCodeException(
                    503,
                    "Service Unavailable",
                    null,
                    emptyMap(),
                    spec,
                    ByteArray(0),
                )
            }
            2048L
        }
        val ds503 = YouTubeResolvingDataSource(upstream503, resolver503)
        assertEquals(2048L, ds503.open(watchSpec))
        assertEquals(2, resolves503)
        assertEquals(1, invalidated503)

        // 2. Wrapped SocketTimeoutException invalidates and retries once.
        var resolvesTimeout = 0
        var invalidatedTimeout = 0
        val resolverTimeout = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String) = resolveAudioUrlBlocking(watchUrl)
            override fun resolveAudioUrlBlocking(watchUrl: String): String {
                resolvesTimeout++
                return if (resolvesTimeout == 1) "https://cdn.example/slow-edge.webm" else "https://cdn.example/fast-edge.webm"
            }

            override fun invalidate(watchUrl: String) {
                invalidatedTimeout++
            }
        }
        val upstreamTimeout = fakeUpstream { spec ->
            if (spec.uri.toString().contains("slow-edge")) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    SocketTimeoutException("read timed out"),
                    spec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            4096L
        }
        val dsTimeout = YouTubeResolvingDataSource(upstreamTimeout, resolverTimeout)
        assertEquals(4096L, dsTimeout.open(watchSpec))
        assertEquals(2, resolvesTimeout)
        assertEquals(1, invalidatedTimeout)

        // 3. HTTP 404 is NOT retried.
        var resolves404 = 0
        val resolver404 = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String) = resolveAudioUrlBlocking(watchUrl)
            override fun resolveAudioUrlBlocking(watchUrl: String): String {
                resolves404++
                return "https://cdn.example/missing.webm"
            }
        }
        val upstream404 = fakeUpstream { spec ->
            throw HttpDataSource.InvalidResponseCodeException(
                404,
                "Not Found",
                null,
                emptyMap(),
                spec,
                ByteArray(0),
            )
        }
        val ds404 = YouTubeResolvingDataSource(upstream404, resolver404)
        try {
            ds404.open(watchSpec)
            fail("Expected HTTP 404 to propagate without retry")
        } catch (expected: HttpDataSource.InvalidResponseCodeException) {
            assertEquals(404, expected.responseCode)
            assertEquals(1, resolves404)
        }
    }

    @Test
    fun crossfadePolicy_allowsLinearizedShuffleAndExcludesSameAlbumGaplessTransitions() {
        // Same real album + same artist (case-insensitive) -> gapless exclusion active.
        assertTrue(
            CrossfadePolicy.isSameAlbumTransition(
                currentAlbumTitle = "The Dark Side of the Moon",
                currentArtist = "Pink Floyd",
                nextAlbumTitle = "the dark side of the moon",
                nextArtist = "pink floyd",
            ),
        )
        // Generic placeholders ("Single", "YouTube Music", blank) are NOT treated as gapless albums.
        assertFalse(
            CrossfadePolicy.isSameAlbumTransition(
                currentAlbumTitle = "Single",
                currentArtist = "NIKI",
                nextAlbumTitle = "Single",
                nextArtist = "NIKI",
            ),
        )
        assertFalse(
            CrossfadePolicy.isSameAlbumTransition(
                currentAlbumTitle = "YouTube Music",
                currentArtist = "NIKI",
                nextAlbumTitle = "YouTube Music",
                nextArtist = "NIKI",
            ),
        )
        assertFalse(
            CrossfadePolicy.isSameAlbumTransition(
                currentAlbumTitle = "   ",
                currentArtist = "NIKI",
                nextAlbumTitle = "   ",
                nextArtist = "NIKI",
            ),
        )
        // Same album name by different artists is not a gapless transition.
        assertFalse(
            CrossfadePolicy.isSameAlbumTransition(
                currentAlbumTitle = "Greatest Hits",
                currentArtist = "Artist A",
                nextAlbumTitle = "Greatest Hits",
                nextArtist = "Artist B",
            ),
        )

        // Shuffle ON with linearized timeline permits crossfade.
        assertTrue(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 6,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 180_000L,
                shuffleEnabled = true,
                allowLinearizedShuffle = true,
                isSameAlbumTransition = false,
            ),
        )

        // Same-album gapless transition skips crossfade even when crossfade is enabled.
        assertFalse(
            CrossfadePolicy.shouldCrossfade(
                crossfadeDurationSec = 6,
                repeatMode = RepeatMode.OFF,
                hasNextMediaItem = true,
                trackDurationMs = 180_000L,
                shuffleEnabled = false,
                allowLinearizedShuffle = true,
                isSameAlbumTransition = true,
            ),
        )
    }

    @Test
    fun moodFadeAudioProcessor_scales24Bit32BitAndFloatPcmCleanly() {
        val gain = 0.5f
        val processor = MoodFadeAudioProcessor(gainSupplier = { gain }, enableHighResPcm = true)

        // 1. PCM 24-bit (signed positive + negative samples)
        val out24Fmt = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT))
        assertEquals(C.ENCODING_PCM_24BIT, out24Fmt.encoding)
        assertTrue(processor.isActive)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input24 = ByteBuffer.allocateDirect(6).order(ByteOrder.nativeOrder())
        putPcm24Le(input24, 4_000_000)
        putPcm24Le(input24, -2_000_000)
        input24.flip()

        processor.queueInput(input24)
        assertEquals(0, input24.remaining())
        val out24 = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(6, out24.remaining())
        assertEquals(2_000_000, getPcm24Le(out24))
        assertEquals(-1_000_000, getPcm24Le(out24))

        // 2. PCM 32-bit
        val out32Fmt = processor.configure(AudioProcessor.AudioFormat(96_000, 2, C.ENCODING_PCM_32BIT))
        assertEquals(C.ENCODING_PCM_32BIT, out32Fmt.encoding)
        assertTrue(processor.isActive)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input32 = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).apply {
            putInt(1_000_000_000)
            putInt(-500_000_000)
            flip()
        }
        processor.queueInput(input32)
        assertEquals(0, input32.remaining())
        val out32 = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(8, out32.remaining())
        assertEquals(500_000_000, out32.int)
        assertEquals(-250_000_000, out32.int)

        // 3. PCM Float
        val outFloatFmt = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_FLOAT, outFloatFmt.encoding)
        assertTrue(processor.isActive)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val inputFloat = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).apply {
            putFloat(0.8f)
            putFloat(-0.4f)
            flip()
        }
        processor.queueInput(inputFloat)
        assertEquals(0, inputFloat.remaining())
        val outFloat = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(0.4f, outFloat.float, 1e-4f)
        assertEquals(-0.2f, outFloat.float, 1e-4f)
    }

    @Test
    fun moodEqualizerAudioProcessor_processes24Bit32BitAndFloatPcmWithoutDroppingBytes() {
        var config = EqualizerSettings(enabled = false)
        val processor = MoodEqualizerAudioProcessor { config }

        // 1. PCM 24-bit boost test (910 Hz sine on Left channel, silence on Right channel)
        val fmt24 = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT))
        assertEquals(C.ENCODING_PCM_24BIT, fmt24.encoding)
        assertTrue(processor.isActive)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val numFrames = 1024
        fun make24BitSineBuffer(): ByteBuffer {
            val buf = ByteBuffer.allocateDirect(numFrames * 6).order(ByteOrder.nativeOrder())
            for (i in 0 until numFrames) {
                val sample = (sin(2.0 * PI * 910.0 * i / 48_000.0) * 1_500_000.0).toInt()
                putPcm24Le(buf, sample)
                putPcm24Le(buf, 0)
            }
            buf.flip()
            return buf
        }

        val bypassIn24 = make24BitSineBuffer()
        processor.queueInput(bypassIn24)
        assertEquals(0, bypassIn24.remaining())
        val bypassOut24 = processor.output
        assertEquals(numFrames * 6, bypassOut24.remaining())
        val bypassRms24 = channelRms24(bypassOut24, numFrames, channel = 0, totalChannels = 2)

        config = EqualizerSettings(
            enabled = true,
            preset = EqualizerPreset.CUSTOM,
            bandGainsDb = listOf(0f, 0f, 10f, 0f, 0f),
            bassBoostDb = 0f,
        )
        val boostIn24 = make24BitSineBuffer()
        processor.queueInput(boostIn24)
        assertEquals(0, boostIn24.remaining())
        val boostOut24 = processor.output
        val boostRms24 = channelRms24(boostOut24, numFrames, channel = 0, totalChannels = 2)
        val rightRms24 = channelRms24(boostOut24, numFrames, channel = 1, totalChannels = 2)
        assertTrue("Expected boosted 24-bit RMS > bypass RMS ($boostRms24 vs $bypassRms24)", boostRms24 > bypassRms24 * 1.4)
        assertEquals(0.0, rightRms24, 0.01)

        // 2. PCM 32-bit
        val fmt32 = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_32BIT))
        assertEquals(C.ENCODING_PCM_32BIT, fmt32.encoding)
        assertTrue(processor.isActive)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input32 = ByteBuffer.allocateDirect(numFrames * 8).order(ByteOrder.nativeOrder())
        for (i in 0 until numFrames) {
            val sample = (sin(2.0 * PI * 910.0 * i / 48_000.0) * 300_000_000.0).toInt()
            input32.putInt(sample)
            input32.putInt(0)
        }
        input32.flip()
        processor.queueInput(input32)
        assertEquals(0, input32.remaining())
        val out32 = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(numFrames * 8, out32.remaining())
        assertTrue(channelRms32(out32, numFrames, channel = 0, totalChannels = 2) > 200_000_000.0)
        assertEquals(0.0, channelRms32(out32, numFrames, channel = 1, totalChannels = 2), 0.01)

        // 3. PCM Float
        val fmtFloat = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_FLOAT, fmtFloat.encoding)
        assertTrue(processor.isActive)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val inputFloat = ByteBuffer.allocateDirect(numFrames * 8).order(ByteOrder.nativeOrder())
        for (i in 0 until numFrames) {
            val sample = (sin(2.0 * PI * 910.0 * i / 48_000.0) * 0.25).toFloat()
            inputFloat.putFloat(sample)
            inputFloat.putFloat(0f)
        }
        inputFloat.flip()
        processor.queueInput(inputFloat)
        assertEquals(0, inputFloat.remaining())
        val outFloat = processor.output.order(ByteOrder.nativeOrder())
        assertEquals(numFrames * 8, outFloat.remaining())
        assertTrue(channelRmsFloat(outFloat, numFrames, channel = 0, totalChannels = 2) > 0.20)
        assertEquals(0.0, channelRmsFloat(outFloat, numFrames, channel = 1, totalChannels = 2), 1e-4)
    }

    private fun sampleTrack(id: String, loudnessDb: Float?): Track = Track(
        id = id,
        title = "Wave 4 Track",
        artistName = "MOOD Artist",
        albumName = "Wave 4 Album",
        albumId = "alb_4",
        durationSec = 210,
        artworkUrl = "https://example.com/art.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        loudnessDb = loudnessDb,
    )

    private fun fakeAudioStream(
        url: String,
        format: MediaFormat,
        itag: Int,
        avgBitrate: Int,
        codec: String,
    ): AudioStream = mockk {
        every { isUrl } returns true
        every { deliveryMethod } returns DeliveryMethod.PROGRESSIVE_HTTP
        every { content } returns url
        every { this@mockk.format } returns format
        every { this@mockk.itag } returns itag
        every { averageBitrate } returns avgBitrate
        every { bitrate } returns avgBitrate * 1_000
        every { this@mockk.codec } returns codec
    }

    private fun fakeUpstream(onOpen: (DataSpec) -> Long): DataSource = object : DataSource {
        private var currentUri: Uri? = null
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long {
            currentUri = dataSpec.uri
            return onOpen(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = currentUri
        override fun close() = Unit
    }

    private fun putPcm24Le(buffer: ByteBuffer, sample: Int) {
        buffer.put((sample and 0xFF).toByte())
        buffer.put(((sample ushr 8) and 0xFF).toByte())
        buffer.put(((sample ushr 16) and 0xFF).toByte())
    }

    private fun getPcm24Le(buffer: ByteBuffer): Int {
        val b0 = buffer.get().toInt() and 0xFF
        val b1 = buffer.get().toInt() and 0xFF
        val b2 = buffer.get().toInt()
        return (b2 shl 16) or (b1 shl 8) or b0
    }

    private fun channelRms24(buffer: ByteBuffer, numFrames: Int, channel: Int, totalChannels: Int): Double {
        var sumSq = 0.0
        for (frame in 0 until numFrames) {
            val offset = (frame * totalChannels + channel) * 3
            val b0 = buffer.get(offset).toInt() and 0xFF
            val b1 = buffer.get(offset + 1).toInt() and 0xFF
            val b2 = buffer.get(offset + 2).toInt()
            val sample = ((b2 shl 16) or (b1 shl 8) or b0).toDouble()
            sumSq += sample * sample
        }
        return sqrt(sumSq / numFrames)
    }

    private fun channelRms32(buffer: ByteBuffer, numFrames: Int, channel: Int, totalChannels: Int): Double {
        var sumSq = 0.0
        for (frame in 0 until numFrames) {
            val offset = (frame * totalChannels + channel) * 4
            val sample = buffer.getInt(offset).toDouble()
            sumSq += sample * sample
        }
        return sqrt(sumSq / numFrames)
    }

    private fun channelRmsFloat(buffer: ByteBuffer, numFrames: Int, channel: Int, totalChannels: Int): Double {
        var sumSq = 0.0
        for (frame in 0 until numFrames) {
            val offset = (frame * totalChannels + channel) * 4
            val sample = buffer.getFloat(offset).toDouble()
            sumSq += sample * sample
        }
        return sqrt(sumSq / numFrames)
    }
}
