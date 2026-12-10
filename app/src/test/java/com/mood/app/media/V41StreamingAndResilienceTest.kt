package com.mood.app.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.db.UserPlaylistEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.repository.LibraryRepositoryImpl
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.media.cache.YouTubeChunkedRangeDataSource
import com.mood.app.media.cache.YouTubeStreamResolvingDataSourceFactory
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V41StreamingAndResilienceTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun chunkedRangeDataSource_uses512KiBFirstChunk15MiBSubsequent_andRecoversMidTransferOn403() {
        val totalSize = 4 * 1024 * 1024 // 4 MiB
        val payload = ByteArray(totalSize) { idx -> ((idx * 37 + 11) and 0xFF).toByte() }
        val staleUri = Uri.parse("https://rr1---sn-old.googlevideo.com/videoplayback?expire=1000")
        val freshUri = Uri.parse("https://rr2---sn-fresh.googlevideo.com/videoplayback?expire=9999")

        val upstream = FakeAdaptiveRangeDataSource(
            payload = payload,
            failOnceWith403OnUri = staleUri,
            failAtPosition = YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES,
        )

        val refreshedCalls = mutableListOf<Pair<Uri, Int>>()
        val dataSource = YouTubeChunkedRangeDataSource(
            upstream = upstream,
            chunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
            initialChunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES,
            onChunkRetryRefreshUri = { failedUri, error ->
                val code = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: -1
                refreshedCalls += failedUri to code
                freshUri
            },
        )

        val spec = DataSpec.Builder()
            .setUri(staleUri)
            .setKey("track-adaptive-4mb")
            .build()

        val reportedLength = dataSource.open(spec)
        assertEquals(totalSize.toLong(), reportedLength)
        val reassembled = readAllBytes(dataSource)
        dataSource.close()

        assertArrayEquals(payload, reassembled)
        assertEquals(listOf(staleUri to 403), refreshedCalls)

        val initChunk = YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES // 512 KiB
        val mainChunk = YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES // 1.5 MiB
        val chunk3Start = initChunk + mainChunk
        val chunk4Start = chunk3Start + mainChunk
        assertEquals(
            listOf(
                OpenedRequest(staleUri, 0L, initChunk),
                OpenedRequest(staleUri, initChunk, mainChunk), // fails 403
                OpenedRequest(freshUri, initChunk, mainChunk), // retried seamlessly with fresh URI
                OpenedRequest(freshUri, chunk3Start, mainChunk),
                OpenedRequest(freshUri, chunk4Start, totalSize - chunk4Start),
            ),
            upstream.openedRequests,
        )
    }

    @Test
    fun resolvingDataSourceFactory_wiresAdaptiveChunksAndMidTransferRefreshEndToEnd() {
        val totalSize = 3 * 1024 * 1024 // 3 MiB
        val payload = ByteArray(totalSize) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
        val watchUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        val staleCdn = "https://rr1---sn-stale.googlevideo.com/videoplayback?id=stale"
        val freshCdn = "https://rr2---sn-fresh.googlevideo.com/videoplayback?id=fresh"

        var invalidated = false
        var resolveCount = 0
        val resolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String): String = resolveAudioUrlBlocking(watchUrl)
            override fun resolveAudioUrlBlocking(watchUrl: String): String {
                resolveCount += 1
                return if (invalidated) freshCdn else staleCdn
            }

            override fun invalidate(watchUrl: String) {
                invalidated = true
            }
        }

        val upstream = FakeAdaptiveRangeDataSource(
            payload = payload,
            failOnceWith403OnUri = Uri.parse(staleCdn),
            failAtPosition = YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES,
        )
        val factory = YouTubeStreamResolvingDataSourceFactory(resolver)
            .wrap(DataSource.Factory { upstream })

        val ds = factory.createDataSource()
        val length = ds.open(DataSpec(Uri.parse(watchUrl)))
        assertEquals(totalSize.toLong(), length)
        val bytes = readAllBytes(ds)
        ds.close()

        assertArrayEquals(payload, bytes)
        assertTrue(invalidated)
        assertEquals(2, resolveCount)
        assertEquals(
            YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES,
            upstream.openedRequests.first().length,
        )
        assertEquals(Uri.parse(freshCdn), upstream.openedRequests.last().uri)
    }

    @Test
    fun chunkedRangeDataSource_rejectsUnexpectedHttp200WithoutContentRangeOnChunk2() {
        val totalSize = 3 * 1024 * 1024
        val payload = ByteArray(totalSize) { idx -> (idx and 0xFF).toByte() }
        val upstream = FakeAdaptiveRangeDataSource(
            payload = payload,
            ignoreRangeOnPositionGreaterThanZero = true,
        )
        val dataSource = YouTubeChunkedRangeDataSource(
            upstream = upstream,
            chunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
            initialChunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES,
        )

        val uri = Uri.parse("https://rr3---sn-test.googlevideo.com/videoplayback?id=ignored-range")
        dataSource.open(DataSpec(uri))
        try {
            readAllBytes(dataSource)
            fail("Expected IOException when server ignores Range header on chunk 2+")
        } catch (expected: IOException) {
            assertTrue(
                "Unexpected message: ${expected.message}",
                expected.message.orEmpty().contains("Server ignored Range header"),
            )
        } finally {
            dataSource.close()
        }

        // Also verify HttpDataSource returning HTTP 200 without Content-Range even with matching length.
        val mockHttp = mockk<HttpDataSource>(relaxed = true)
        var openCount = 0
        every { mockHttp.open(any()) } answers {
            openCount += 1
            if (openCount == 1) 1024L else 1024L
        }
        every { mockHttp.responseCode } answers {
            if (openCount == 1) 206 else 200
        }
        every { mockHttp.responseHeaders } answers {
            if (openCount == 1) {
                mutableMapOf(
                    "Content-Range" to mutableListOf("bytes 0-1023/4096"),
                    "Content-Length" to mutableListOf("1024"),
                )
            } else {
                mutableMapOf("Content-Length" to mutableListOf("1024"))
            }
        }
        var chunk1ReadDone = false
        every { mockHttp.read(any(), any(), any()) } answers {
            if (!chunk1ReadDone) {
                chunk1ReadDone = true
                1024
            } else {
                C.RESULT_END_OF_INPUT
            }
        }

        val httpChunked = YouTubeChunkedRangeDataSource(
            upstream = mockHttp,
            chunkSizeBytes = 2048L,
            initialChunkSizeBytes = 1024L,
        )
        httpChunked.open(DataSpec(uri))
        try {
            val buf = ByteArray(1024)
            assertEquals(1024, httpChunked.read(buf, 0, buf.size))
            httpChunked.read(buf, 0, buf.size)
            fail("Expected IOException on HTTP 200 without Content-Range for chunk 2+")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("Server ignored Range header"))
        } finally {
            httpChunked.close()
        }
    }

    @Test
    fun libraryRepository_enforces300TrackPlaylistCapAndPreservesPendingOfflinePlaylistsAcrossSync() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fakeRemote = FakeSyncRemoteDataSource()
        val repo = LibraryRepositoryImpl(
            libraryDao = db.libraryDao(),
            remoteDataSource = fakeRemote,
            json = json,
            applicationScope = appScope,
        )

        try {
            val userId = "user-v41"

            // 1. Playlist cap: 300 tracks already present -> adding track #301 fails cleanly with Indonesian message.
            val fullTracks = (1..LibraryRepositoryImpl.MAX_PLAYLIST_TRACKS).map { idx ->
                sampleTrack(id = "yt_cap_$idx", title = "Song $idx")
            }
            val fullPlaylistId = "pl_full_300"
            db.libraryDao().upsertPlaylist(
                UserPlaylistEntity(
                    playlistId = fullPlaylistId,
                    userId = userId,
                    name = "Full 300",
                    description = "",
                    tracksJson = fullTracks.toSnapshotJson(json),
                    updatedAt = 10_000L,
                ),
            )

            val track301 = sampleTrack(id = "yt_cap_301", title = "Song 301")
            val addResult = repo.addTrackToPlaylist(userId, fullPlaylistId, track301)
            assertTrue(addResult.isFailure)
            assertEquals(
                LibraryRepositoryImpl.PLAYLIST_TRACK_LIMIT_ERROR_MESSAGE,
                addResult.exceptionOrNull()?.message,
            )
            val persistedFull = repo.observePlaylistDetail(userId, fullPlaylistId).first()
            assertEquals(300, persistedFull?.trackCount)
            assertTrue(fakeRemote.upsertedPlaylists.isEmpty())

            // 2. Offline-created playlist survives incoming remote snapshot that does not contain it,
            //    and is pushed in the background once online.
            fakeRemote.writeError = IOException("No network connection")
            val offlineCreated = repo.createPlaylist(
                userId = userId,
                name = "Offline Roadtrip",
                description = "Created in airplane mode",
            ).getOrThrow()

            val localBeforeSync = repo.observePlaylists(userId).first()
            assertTrue(localBeforeSync.any { it.id == offlineCreated.id })

            // Reconnect: remote has only a cloud playlist and does NOT know about offlineCreated yet.
            fakeRemote.writeError = null
            val cloudPlaylist = Playlist(
                id = "pl_cloud_1",
                name = "Cloud Favorites",
                description = "From another device",
                artworkUrl = null,
                source = PlaylistSource.USER_LIBRARY,
                tracks = listOf(sampleTrack(id = "yt_cloud_1", title = "Cloud Song")),
                trackCount = 1,
            )
            fakeRemote.remotePlaylistsFlow.value = listOf(cloudPlaylist to 20_000L)

            val syncResult = repo.syncFromRemote(userId)
            assertTrue(syncResult.isSuccess)

            val syncedPlaylists = repo.observePlaylists(userId).first()
            val syncedIds = syncedPlaylists.map { it.id }.toSet()
            assertTrue("Expected cloud playlist present", cloudPlaylist.id in syncedIds)
            assertTrue("Expected offline-created playlist preserved", offlineCreated.id in syncedIds)
            assertTrue(
                "Expected offline-created playlist pushed to remote on reconnect",
                fakeRemote.upsertedPlaylists.any { it.id == offlineCreated.id },
            )
        } finally {
            repo.detachRemoteListeners()
            appScope.cancel()
            db.close()
        }
    }

    private fun sampleTrack(id: String, title: String) = Track(
        id = id,
        title = title,
        artistName = "MOOD Artist",
        albumName = "MOOD Album",
        albumId = "alb_v41",
        durationSec = 195,
        artworkUrl = "https://example.com/art/$id.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    private fun readAllBytes(dataSource: DataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val count = dataSource.read(buf, 0, buf.size)
            if (count == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, count)
        }
        return out.toByteArray()
    }

    private data class OpenedRequest(
        val uri: Uri,
        val position: Long,
        val length: Long,
    )

    private class FakeAdaptiveRangeDataSource(
        private val payload: ByteArray,
        private val failOnceWith403OnUri: Uri? = null,
        private val failAtPosition: Long = -1L,
        private val ignoreRangeOnPositionGreaterThanZero: Boolean = false,
    ) : DataSource {

        val openedRequests = mutableListOf<OpenedRequest>()
        private var failedOnce = false
        private var currentUri: Uri? = null
        private var currentHeaders: Map<String, List<String>> = emptyMap()
        private var cursor = 0
        private var endExclusive = 0

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            openedRequests += OpenedRequest(dataSpec.uri, dataSpec.position, dataSpec.length)
            currentUri = dataSpec.uri

            if (!failedOnce &&
                failOnceWith403OnUri != null &&
                dataSpec.uri == failOnceWith403OnUri &&
                dataSpec.position == failAtPosition
            ) {
                failedOnce = true
                throw HttpDataSource.InvalidResponseCodeException(
                    403,
                    "Forbidden",
                    null,
                    emptyMap(),
                    dataSpec,
                    ByteArray(0),
                )
            }

            if (ignoreRangeOnPositionGreaterThanZero && dataSpec.position > 0L) {
                cursor = 0
                endExclusive = payload.size
                currentHeaders = mapOf("Content-Length" to listOf(payload.size.toString()))
                return payload.size.toLong()
            }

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
            currentHeaders = mapOf(
                "Content-Range" to listOf("bytes $start-${end - 1}/${payload.size}"),
                "Content-Length" to listOf(chunkLen.toString()),
            )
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

    private class FakeSyncRemoteDataSource : LibraryRemoteDataSource {
        val likedFlow = MutableStateFlow<List<Pair<Track, Long>>>(emptyList())
        val remotePlaylistsFlow = MutableStateFlow<List<Pair<Playlist, Long>>>(emptyList())
        val upsertedPlaylists = CopyOnWriteArrayList<Playlist>()
        @Volatile
        var writeError: Throwable? = null

        override fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>> = likedFlow

        override fun observePlaylists(userId: String): Flow<List<Playlist>> =
            MutableStateFlow(remotePlaylistsFlow.value.map { it.first })

        override fun observePlaylistsWithTimestamps(userId: String): Flow<List<Pair<Playlist, Long>>> =
            remotePlaylistsFlow

        override suspend fun setTrackLiked(userId: String, track: Track, liked: Boolean, likedAt: Long) {
            writeError?.let { throw it }
        }

        override suspend fun upsertPlaylist(userId: String, playlist: Playlist, updatedAt: Long) {
            writeError?.let { throw it }
            upsertedPlaylists += playlist
        }

        override suspend fun deletePlaylist(userId: String, playlistId: String) {
            writeError?.let { throw it }
        }
    }
}
