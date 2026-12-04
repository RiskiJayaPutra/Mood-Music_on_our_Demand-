package com.mood.app.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.mood.app.data.remote.update.OkHttpAppUpdateChecker
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.SignOutUseCase
import com.mood.app.media.audio.MoodFadeAudioProcessor
import com.mood.app.media.audio.PlaybackAudioCoordinator
import com.mood.app.media.cache.YouTubeResolvingDataSource
import com.mood.app.media.service.MediaCallerValidator
import io.mockk.coEvery
import io.mockk.mockk
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V31CriticalHotfixTest {

    @Test
    fun `PB-03 MoodFadeAudioProcessor safely bypasses 24-bit and 32-bit PCM without crashing`() {
        val processor = MoodFadeAudioProcessor(gainSupplier = { 1f })

        val out24 = processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, out24)
        assertFalse(processor.isActive())

        val out32 = processor.configure(AudioProcessor.AudioFormat(96_000, 2, C.ENCODING_PCM_32BIT))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, out32)
        assertFalse(processor.isActive())

        val out16 = processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_16BIT, out16.encoding)
        assertTrue(processor.isActive())
    }

    @Test
    fun `PB-04 MoodFadeAudioProcessor smoothly ramps gain per frame without abrupt step`() {
        var currentTarget = 1f
        val processor = MoodFadeAudioProcessor(gainSupplier = { currentTarget })
        processor.configure(AudioProcessor.AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        currentTarget = 0f
        val frames = 10
        val input = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
        repeat(frames) { input.putShort(10_000.toShort()) }
        input.flip()

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        val samples = IntArray(frames) { output.short.toInt() }

        // First sample should be near 9000 (smoothly ramping down from 1.0), final sample near 0.
        assertTrue("Expected smooth ramp start > 5000, got ${samples.first()}", samples.first() > 5_000)
        assertEquals(0, samples.last())
        assertTrue("Expected monotonic decrease", samples[0] > samples[4] && samples[4] > samples[9])
    }

    @Test
    fun `PB-01 PlaybackAudioCoordinator multiplies sleepFadeGain and duckGain independently`() {
        val coordinator = PlaybackAudioCoordinator(
            loudnessNormalizationEnabled = MutableStateFlow(true),
            crossfadeDurationSec = MutableStateFlow(5),
        )
        coordinator.setSleepFadeGain(0.5f)
        coordinator.setDuckGain(0.25f)
        assertEquals(0.125f, coordinator.effectiveFadeGain, 0.0001f)

        coordinator.resetDuckGain()
        assertEquals(0.5f, coordinator.effectiveFadeGain, 0.0001f)

        coordinator.resetSleepFadeGain()
        assertEquals(1.0f, coordinator.effectiveFadeGain, 0.0001f)
    }

    @Test
    fun `PB-05 YouTubeResolvingDataSource invalidates and retries once on HTTP 403`() {
        var resolveCount = 0
        var invalidatedUrl: String? = null
        val resolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioUrl(watchUrl: String): String = resolveAudioUrlBlocking(watchUrl)
            override fun resolveAudioUrlBlocking(watchUrl: String): String {
                resolveCount++
                return if (resolveCount == 1) "https://cdn.example/stale.m4a" else "https://cdn.example/fresh.m4a"
            }
            override fun invalidate(watchUrl: String) {
                invalidatedUrl = watchUrl
            }
        }

        val openedUris = mutableListOf<String>()
        val fakeUpstream = object : DataSource {
            private var currentUri: Uri? = null
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long {
                val uri = dataSpec.uri.toString()
                openedUris += uri
                currentUri = dataSpec.uri
                if (uri.contains("stale")) {
                    throw HttpDataSource.InvalidResponseCodeException(
                        403,
                        "Forbidden",
                        null,
                        emptyMap(),
                        dataSpec,
                        ByteArray(0),
                    )
                }
                return 1024L
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = currentUri
            override fun close() = Unit
        }

        val resolving = YouTubeResolvingDataSource(fakeUpstream, resolver)
        val spec = DataSpec(Uri.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        val length = resolving.open(spec)

        assertEquals(1024L, length)
        assertEquals(2, resolveCount)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", invalidatedUrl)
        assertEquals(
            listOf("https://cdn.example/stale.m4a", "https://cdn.example/fresh.m4a"),
            openedUris,
        )
    }

    @Test
    fun `DT-01 OkHttpAppUpdateChecker rejects untrusted download host and oversized manifest`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val checker = OkHttpAppUpdateChecker(
                okHttpClient = OkHttpClient(),
                json = Json { ignoreUnknownKeys = true },
                manifestUrl = server.url("/version.json").toString(),
                currentVersionCode = 3,
                currentVersionName = "3.0.0",
                allowCleartextForTesting = true,
            )

            // Untrusted HTTPS host should be rejected
            server.enqueue(
                MockResponse().setBody(
                    """{"versionCode": 4, "versionName": "3.1.0", "downloadUrl": "https://evil-phish.example/mood.apk"}""",
                ),
            )
            val untrustedResult = checker.checkForUpdate()
            assertTrue(untrustedResult is AppUpdateStatus.Error)

            // Oversized (> 64 KB) manifest body should be rejected
            val oversizedPayload = " ".repeat(70 * 1024)
            server.enqueue(MockResponse().setBody(oversizedPayload))
            val oversizedResult = checker.checkForUpdate()
            assertTrue(oversizedResult is AppUpdateStatus.Error)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `DT-04 MediaCallerValidator allows self and trusted hosts while rejecting random third-party apps`() {
        assertTrue(MediaCallerValidator.isTrustedPackageName("com.mood.app", "com.mood.app"))
        assertTrue(MediaCallerValidator.isTrustedPackageName("com.google.android.projection.gearhead", "com.mood.app"))
        assertTrue(MediaCallerValidator.isTrustedPackageName("com.android.systemui", "com.mood.app"))
        assertFalse(MediaCallerValidator.isTrustedPackageName("com.evil.spyware", "com.mood.app"))
        assertFalse(MediaCallerValidator.isTrustedPackageName("", "com.mood.app"))
    }

    @Test
    fun `VM-01 SignOutUseCase pauses downloads, stops player, then signs out auth in strict order`() = runTest {
        val events = mutableListOf<String>()
        val playerRepository = mockk<PlayerRepository>()
        val authRepository = mockk<AuthRepository>()
        coEvery { playerRepository.stopAndClearOnLogout() } coAnswers { events += "stop_player" }
        coEvery { authRepository.signOut() } coAnswers { events += "auth_signout" }

        val useCase = SignOutUseCase(
            playerRepository = playerRepository,
            authRepository = authRepository,
            pauseDownloads = { events += "pause_downloads" },
        )
        useCase()

        assertEquals(listOf("pause_downloads", "stop_player", "auth_signout"), events)
    }
}
