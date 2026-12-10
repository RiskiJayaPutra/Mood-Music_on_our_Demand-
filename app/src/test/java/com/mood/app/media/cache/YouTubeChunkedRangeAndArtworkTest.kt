package com.mood.app.media.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.domain.model.formatDownloadSpeed
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.schabi.newpipe.extractor.Image

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class YouTubeChunkedRangeAndArtworkTest {

    @Test
    fun youTubeMapper_selectBestThumbnailUrl_picksHighOverLowAndUnknownAndUpgradesGoogleUrl() {
        val thumbnails = listOf(
            Image("https://lh3.googleusercontent.com/art1=w60-h60-l90-rj", 60, 60, Image.ResolutionLevel.LOW),
            Image("https://lh3.googleusercontent.com/art1=w120-h120-l90-rj", -1, -1, Image.ResolutionLevel.UNKNOWN),
            Image("https://lh3.googleusercontent.com/art1=w226-h226-l90-rj", 226, 226, Image.ResolutionLevel.MEDIUM),
            Image("https://lh3.googleusercontent.com/art1=w544-h544-l90-rj", 544, 544, Image.ResolutionLevel.HIGH),
        )

        val selected = YouTubeMapper.selectBestThumbnailUrl(thumbnails)
        assertEquals("https://lh3.googleusercontent.com/art1=w1080-h1080-l90-rj", selected)

        val highTieBreak = listOf(
            Image("https://i.ytimg.com/vi/abc12345/sddefault.jpg", 640, 480, Image.ResolutionLevel.HIGH),
            Image("https://i.ytimg.com/vi/abc12345/maxresdefault.jpg", 1280, 720, Image.ResolutionLevel.HIGH),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc12345/maxresdefault.jpg",
            YouTubeMapper.selectBestThumbnailUrl(highTieBreak),
        )
    }

    @Test
    fun artworkUrlUpgrader_emitsExpectedGoogleCascadeYtimgSqpCascadeAndBestDisplayUrl() {
        val rawGoogle = "https://lh3.googleusercontent.com/coverXYZ=w60-h60-l90-rj"
        val googleCandidates = ArtworkUrlUpgrader.candidateUrlsForHighRes(rawGoogle)
        assertEquals(
            listOf(
                "https://lh3.googleusercontent.com/coverXYZ=w1080-h1080-l90-rj",
                "https://lh3.googleusercontent.com/coverXYZ=w544-h544-l90-rj",
                "https://lh3.googleusercontent.com/coverXYZ=s800",
                rawGoogle,
            ),
            googleCandidates,
        )
        assertEquals(
            "https://lh3.googleusercontent.com/coverXYZ=w1080-h1080-l90-rj",
            ArtworkUrlUpgrader.bestDisplayUrl(rawGoogle),
        )

        val rawYtimgWithSqp =
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=-oaymwEcCNACELwBSFXyq4qpAw4IARUAAIhCGAFwAcABBg==&rs=AOn4CL"
        val ytimgCandidates = ArtworkUrlUpgrader.candidateUrlsForHighRes(rawYtimgWithSqp)
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg",
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                rawYtimgWithSqp,
            ),
            ytimgCandidates,
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
            ArtworkUrlUpgrader.bestDisplayUrl(rawYtimgWithSqp),
        )
        assertNull(ArtworkUrlUpgrader.bestDisplayUrl("   "))
        assertNull(ArtworkUrlUpgrader.bestDisplayUrl(null, trackId = "local:99"))
    }

    @Test
    fun chunkedRangeDataSource_splitsFourMbGoogleVideoTransferParsesContentRangeAndReassemblesPayload() {
        val totalSize = 4 * 1024 * 1024 // 4 MiB
        val payload = ByteArray(totalSize) { idx -> (idx * 31 + 7).toByte() }
        val upstream = FakeRangeDataSource(payload = payload, includeContentRange = true)

        val dataSource = YouTubeChunkedRangeDataSource(upstream = upstream)
        val uri = Uri.parse("https://rr3---sn-npoe7n7s.googlevideo.com/videoplayback?expire=9999999")
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setKey("track-4mb")
            .build()

        val reportedLength = dataSource.open(spec)
        assertEquals(totalSize.toLong(), reportedLength)

        val output = ByteArrayOutputStream(totalSize)
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = dataSource.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) break
            output.write(buffer, 0, read)
        }
        dataSource.close()

        assertArrayEquals(payload, output.toByteArray())
        assertEquals(
            listOf(
                0L to YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
                YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES to YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
                (YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES * 2L) to
                    (totalSize - YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES * 2L),
            ),
            upstream.openedRanges,
        )
    }

    @Test
    fun chunkedRangeDataSource_passesNonGoogleVideoStraightThroughAndHandlesHttp416AsEof() {
        val directPayload = ByteArray(256 * 1024) { idx -> (idx and 0xFF).toByte() }
        val directUpstream = FakeRangeDataSource(payload = directPayload, includeContentRange = false)
        val directDs = YouTubeChunkedRangeDataSource(upstream = directUpstream, chunkSizeBytes = 64 * 1024L)

        val directSpec = DataSpec(Uri.parse("https://cdn.example.com/audio/song.m4a"))
        assertEquals(directPayload.size.toLong(), directDs.open(directSpec))
        val directOut = readAllBytes(directDs)
        directDs.close()

        assertArrayEquals(directPayload, directOut)
        assertEquals(listOf(0L to C.LENGTH_UNSET.toLong()), directUpstream.openedRanges)

        // Exact chunk-size multiple without Content-Range: third chunk triggers HTTP 416 -> clean EOF.
        val chunkSize = 64 * 1024L
        val exactMultiplePayload = ByteArray((chunkSize * 2).toInt()) { idx -> ((idx * 17) and 0xFF).toByte() }
        val noRangeHeaderUpstream = FakeRangeDataSource(payload = exactMultiplePayload, includeContentRange = false)
        val chunkedDs = YouTubeChunkedRangeDataSource(upstream = noRangeHeaderUpstream, chunkSizeBytes = chunkSize)

        val gvSpec = DataSpec(Uri.parse("https://rr1.googlevideo.com/videoplayback?id=exact"))
        chunkedDs.open(gvSpec)
        val reassembled = readAllBytes(chunkedDs)
        chunkedDs.close()

        assertArrayEquals(exactMultiplePayload, reassembled)
        assertTrue(noRangeHeaderUpstream.openedRanges.size == 3)
    }

    @Test
    fun formatDownloadSpeed_formatsIdleKbAndMbCleanly() {
        assertEquals("", formatDownloadSpeed(0L))
        assertEquals("", formatDownloadSpeed(-50L))
        assertEquals("512 KB/s", formatDownloadSpeed(512L * 1024L))
        assertEquals("2.4 MB/s", formatDownloadSpeed((2.4 * 1024.0 * 1024.0).toLong()))
    }

    private fun readAllBytes(dataSource: DataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val count = dataSource.read(buf, 0, buf.size)
            if (count == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, count)
        }
        return out.toByteArray()
    }

    private class FakeRangeDataSource(
        private val payload: ByteArray,
        private val includeContentRange: Boolean,
    ) : DataSource {

        val openedRanges = mutableListOf<Pair<Long, Long>>()
        private var currentUri: Uri? = null
        private var currentHeaders: Map<String, List<String>> = emptyMap()
        private var cursor: Int = 0
        private var endExclusive: Int = 0

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            openedRanges += dataSpec.position to dataSpec.length
            currentUri = dataSpec.uri
            val start = dataSpec.position.toInt()
            if (start >= payload.size) {
                throw HttpDataSource.InvalidResponseCodeException(
                    416,
                    "Range Not Satisfiable",
                    null,
                    mapOf("Content-Range" to listOf("bytes */${payload.size}")),
                    dataSpec,
                    ByteArray(0),
                )
            }
            val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                payload.size
            } else {
                minOf(payload.size, start + dataSpec.length.toInt())
            }
            cursor = start
            endExclusive = end
            val chunkLen = end - start
            currentHeaders = if (includeContentRange && dataSpec.length != C.LENGTH_UNSET.toLong()) {
                mapOf(
                    "Content-Range" to listOf("bytes $start-${end - 1}/${payload.size}"),
                    "Content-Length" to listOf(chunkLen.toString()),
                )
            } else {
                mapOf("Content-Length" to listOf(chunkLen.toString()))
            }
            return chunkLen.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (cursor >= endExclusive) return C.RESULT_END_OF_INPUT
            val toCopy = minOf(length, endExclusive - cursor)
            System.arraycopy(payload, cursor, buffer, offset, toCopy)
            cursor += toCopy
            return toCopy
        }

        override fun getUri(): Uri? = currentUri

        override fun getResponseHeaders(): Map<String, List<String>> = currentHeaders

        override fun close() {
            cursor = endExclusive
        }
    }
}
