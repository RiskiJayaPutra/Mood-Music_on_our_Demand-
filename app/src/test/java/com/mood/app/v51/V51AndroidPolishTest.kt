package com.mood.app.v51

import com.mood.app.data.remote.lyrics.LyricTranslationClient
import com.mood.app.data.remote.update.InAppApkUpdater
import com.mood.app.data.remote.youtube.NewPipeYouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.StreamItagConfigRegistry
import com.mood.app.domain.download.WifiOfflineSyncPlanner
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.TrackCatalogSource
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod

class V51AndroidPolishTest {

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = createTempDirectory("mood-v51-test").toFile()
        StreamItagConfigRegistry.reset()
    }

    @After
    fun tearDown() {
        StreamItagConfigRegistry.reset()
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun track(id: String) = Track(
        id = id,
        title = "Title $id",
        artistName = "Artist $id",
        albumName = "Album",
        albumId = "alb",
        durationSec = 200,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://youtube.com/watch?v=$id",
        downloadUrl = "https://youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        catalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
    )

    @Test
    fun lyricTranslationClient_deduplicatesChorusAndBinarySplitsOnDrift() = runTest {
        // Request 1: 2 unique lines, simulates Google Translate merging them into 1 line (drift!)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[[["Halo dunia selamat pagi","Hello world\nGood morning",null,null,10]],null,"en"]""",
            ),
        )
        // Binary split left: "Hello world"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[[["Halo dunia","Hello world",null,null,10]],null,"en"]""",
            ),
        )
        // Binary split right: "Good morning"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[[["Selamat pagi","Good morning",null,null,10]],null,"en"]""",
            ),
        )

        val client = LyricTranslationClient(
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            baseEndpointUrl = server.url("/translate_a/single").toString(),
        )

        // 4 lines with repeated chorus ("Hello world" appears twice)
        val input = listOf("Hello world", "Good morning", "Hello world", "Good morning")
        val result = client.translateLines("t-drift", input).getOrThrow()

        assertEquals(4, result.translatedLines.size)
        assertEquals(
            listOf("Halo dunia", "Selamat pagi", "Halo dunia", "Selamat pagi"),
            result.translatedLines,
        )
        assertEquals(3, server.requestCount)
    }

    @Test
    fun wifiOfflineSyncPlanner_rotatesStaleAutoWifiOnly_andNeverPrunesManualDownloads() {
        val manualOld = track("manual-old")
        val autoStale = track("auto-stale")
        val autoLiked = track("auto-liked")
        val newLiked = track("new-liked")

        val existing: Map<String, DownloadState> = mapOf(
            manualOld.id to DownloadState.Completed,
            autoStale.id to DownloadState.Completed,
            autoLiked.id to DownloadState.Completed,
        )
        val autoSyncedIds = setOf(autoStale.id, autoLiked.id)

        val plan = WifiOfflineSyncPlanner.plan(
            likedTracks = listOf(newLiked, autoLiked),
            affinities = listOf(
                TrackAffinity(autoStale, positivePlayCount = 1, earlySkipCount = 0, totalListenMs = 60_000L, lastPlayedAt = 100L),
            ),
            recentHistory = emptyList(),
            existingDownloadStates = existing,
            maxTracks = 3,
            availableStorageBytes = 2L * 1024 * 1024 * 1024,
            autoSyncedTrackIds = autoSyncedIds,
        )

        assertEquals(listOf(autoStale.id), plan.tracksToPrune)
        assertFalse("MANUAL downloads must NEVER be pruned", manualOld.id in plan.tracksToPrune)
        assertEquals(listOf(newLiked.id), plan.tracksToEnqueue.map { it.id })
    }

    @Test
    fun inAppApkUpdater_resumesPartialDownloadViaHttp206AndVerifiesFullSha256() = runTest {
        val header = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        val body = ByteArray(4096) { i -> ((i * 7) % 251).toByte() }
        val fullBytes = header + body
        val fullSha = MessageDigest.getInstance("SHA-256")
            .digest(fullBytes)
            .joinToString("") { "%02x".format(it) }

        val firstHalf = fullBytes.copyOfRange(0, 1500)
        val secondHalf = fullBytes.copyOfRange(1500, fullBytes.size)

        // Seed interrupted .part file from a prior dropped connection
        val partFile = File(tempDir, "mood-update-v20.apk.part")
        partFile.writeBytes(firstHalf)

        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .addHeader("Content-Range", "bytes 1500-${fullBytes.size - 1}/${fullBytes.size}")
                .setBody(Buffer().write(secondHalf)),
        )

        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { true },
            launchInstallerAction = { true },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val update = AppUpdateStatus.UpdateAvailable(
            currentVersionName = "5.0.1",
            currentVersionCode = 19,
            latestVersionName = "5.1.0",
            latestVersionCode = 20,
            downloadUrl = "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest",
            releaseNotes = "Resumable test",
            apkUrl = server.url("/MOOD-v5.1.0.apk").toString(),
            sha256 = fullSha,
        )

        val result = updater.downloadAndVerify(update)
        assertTrue("Expected ReadyToInstall after HTTP 206 resume, got $result", result is AppUpdateDownloadState.ReadyToInstall)
        assertEquals(fullSha, (result as AppUpdateDownloadState.ReadyToInstall).verifiedSha256)

        val recordedRequest = server.takeRequest()
        assertEquals("bytes=1500-", recordedRequest.getHeader("Range"))
    }

    @Test
    fun streamItagConfigRegistry_overridesDataSaverItagRankingAtRuntime() {
        val s250 = mockAudioStream(itag = 250, kbps = 70, format = MediaFormat.WEBMA_OPUS)
        val s140 = mockAudioStream(itag = 140, kbps = 128, format = MediaFormat.M4A)
        val s251 = mockAudioStream(itag = 251, kbps = 160, format = MediaFormat.WEBMA_OPUS)

        // Default DATA_SAVER picks itag 250 first
        val defaultRanked = NewPipeYouTubeAudioStreamResolver.rankAudioStreams(
            audioStreams = listOf(s140, s251, s250),
            quality = AudioQualityPreference.DATA_SAVER,
        )
        assertEquals(250, defaultRanked.first().itag)

        // Remote emergency override switches DATA_SAVER priority to 140 -> 251 -> 250
        StreamItagConfigRegistry.applyOverrides(
            dataSaverItags = listOf(140, 251, 250),
            highQualityItags = emptyList(),
        )
        val overriddenRanked = NewPipeYouTubeAudioStreamResolver.rankAudioStreams(
            audioStreams = listOf(s250, s251, s140),
            quality = AudioQualityPreference.DATA_SAVER,
        )
        assertEquals(listOf(140, 251, 250), overriddenRanked.map { it.itag })
    }

    private fun mockAudioStream(itag: Int, kbps: Int, format: MediaFormat): AudioStream {
        val stream = mockk<AudioStream>(relaxed = true)
        every { stream.isUrl } returns true
        every { stream.deliveryMethod } returns DeliveryMethod.PROGRESSIVE_HTTP
        every { stream.content } returns "https://rr1---sn-test.googlevideo.com/videoplayback?itag=$itag"
        every { stream.itag } returns itag
        every { stream.averageBitrate } returns kbps
        every { stream.bitrate } returns kbps * 1000
        every { stream.format } returns format
        every { stream.codec } returns if (format == MediaFormat.WEBMA_OPUS) "opus" else "mp4a.40.2"
        return stream
    }
}
