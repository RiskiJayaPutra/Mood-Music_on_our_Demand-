package com.mood.app.v52

import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.remote.cloud.AppCheckTokenProvider
import com.mood.app.data.remote.cloud.AuthTokenProvider
import com.mood.app.data.remote.cloud.MoodCloudApiClient
import com.mood.app.data.remote.cloud.MoodCloudConfig
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.remote.lyrics.LyricTranslationClient
import com.mood.app.data.repository.LyricsRepositoryImpl
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class V52CloudWiringTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun lyricsRepository_usesSharedCloudTranslationBeforeCallingGoogleTranslate() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "trackId": "hakujitsu_01",
                  "targetLang": "id",
                  "sourceLang": "ja",
                  "translatedLines": ["Tersenyum seperti biasa", "Mari melangkah maju"],
                  "romanizedLines": ["Itsumo no you ni warattetanda", "Mae ni susumou"]
                }
                """.trimIndent(),
            ),
        )

        val json = Json { ignoreUnknownKeys = true }
        val cloudClient = MoodCloudApiClient(
            okHttpClient = OkHttpClient(),
            json = json,
            config = MoodCloudConfig(baseUrl = "http://127.0.0.1:${server.port}"),
            authTokenProvider = AuthTokenProvider { "fake-token" },
            appCheckTokenProvider = AppCheckTokenProvider { null },
        )
        assertTrue("Expected cloudClient to be enabled for loopback test server", cloudClient.isEnabled)

        val lyricsDao = mockk<LyricsDao>(relaxed = true)
        coEvery { lyricsDao.getTranslation(any(), any()) } returns null
        val lrcLibClient = mockk<LrcLibClient>(relaxed = true)
        val googleTranslateClient = mockk<LyricTranslationClient>(relaxed = true)

        val repo = LyricsRepositoryImpl(
            lyricsDao = lyricsDao,
            lrcLibClient = lrcLibClient,
            nowMs = { 100_000L },
            lyricTranslationClient = googleTranslateClient,
            json = json,
            cloudApiClient = cloudClient,
        )

        val result = repo.getOrFetchTranslation(
            trackId = "hakujitsu_01",
            lines = listOf("いつものように笑ってたんだ", "前に進もう"),
            targetLang = "id",
        )

        assertTrue(result.isSuccess)
        val payload = result.getOrThrow()
        assertEquals("ja", payload.sourceLang)
        assertEquals(listOf("Tersenyum seperti biasa", "Mari melangkah maju"), payload.translatedLines)
        // Must NOT call Google Translate because shared cloud cache answered first!
        coVerify(exactly = 0) { googleTranslateClient.translateLines(any(), any(), any()) }
        coVerify(exactly = 1) { lyricsDao.upsertTranslation(any()) }
    }
}
