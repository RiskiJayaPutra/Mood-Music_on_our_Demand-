package com.mood.app.media

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticEntry
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AppUpdateChecker
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.LibraryBackupUseCase
import com.mood.app.domain.usecase.SignOutUseCase
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.auth.AuthViewModel
import com.mood.app.feature.settings.SettingsViewModel
import com.mood.app.media.audio.LoudnessEffectHandle
import com.mood.app.media.audio.MoodEqualizerAudioProcessor
import com.mood.app.media.audio.MoodLoudnessNormalizer
import com.mood.app.ui.theme.MoodTypography
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class V332PerformanceAndFidelityTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `PB-14 MoodEqualizerAudioProcessor soft-limiter prevents digital clipping under max BassBoost and Band0`() {
        // Transparent below knee (0.85), smoothly bounded above knee.
        assertEquals(0.5, MoodEqualizerAudioProcessor.softLimit(0.5), 1e-9)
        assertEquals(-0.84, MoodEqualizerAudioProcessor.softLimit(-0.84), 1e-9)
        val midSoft = MoodEqualizerAudioProcessor.softLimit(1.0)
        assertTrue(midSoft > 0.85 && midSoft < 1.0)
        val high = MoodEqualizerAudioProcessor.softLimit(4.0)
        assertTrue(high > 0.85 && high <= 1.0)
        val low = MoodEqualizerAudioProcessor.softLimit(-4.0)
        assertTrue(low < -0.85 && low >= -1.0)
        assertEquals(0.0, MoodEqualizerAudioProcessor.softLimit(Double.NaN), 1e-9)

        val extremeConfig = EqualizerSettings(
            enabled = true,
            preset = EqualizerPreset.CUSTOM,
            bandGainsDb = listOf(12f, 0f, 0f, 0f, 0f),
            bassBoostDb = 12f,
        )
        val processor = MoodEqualizerAudioProcessor { extremeConfig }
        processor.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val numFrames = 1024
        val input = ByteBuffer.allocateDirect(numFrames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until numFrames) {
            val sample = (sin(2.0 * PI * 60.0 * i / 48_000.0) * 0.95).toFloat()
            input.putFloat(sample)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        var maxPeak = 0f
        while (output.remaining() >= 4) {
            val sample = output.float
            assertTrue("Output must be finite", sample.isFinite())
            maxPeak = maxOf(maxPeak, abs(sample))
        }
        assertTrue("Soft-limiter must keep peaks <= 1.0 (was $maxPeak)", maxPeak <= 1.0f)
        assertTrue("Output must retain strong audible signal", maxPeak > 0.3f)
    }

    @Test
    fun `PB-15 MoodLoudnessNormalizer defaults neutral 0 mB and recreates dead handle on failure`() {
        assertEquals(0, MoodLoudnessNormalizer.computeTargetGainMb(null))

        var creationCount = 0
        var failSecondSetTargetGain = true
        val handles = mutableListOf<LoudnessEffectHandle>()

        val normalizer = MoodLoudnessNormalizer { _ ->
            val id = ++creationCount
            object : LoudnessEffectHandle {
                var released = false
                override fun setEnabled(enabled: Boolean) = Unit
                override fun setTargetGain(gainMb: Int) {
                    if (id == 1 && failSecondSetTargetGain && gainMb == 400) {
                        throw IllegalStateException("Effect dead")
                    }
                }
                override fun release() {
                    released = true
                }
            }.also { handles += it }
        }

        normalizer.apply(enabled = true, audioSessionId = 42, loudnessDb = 0f)
        assertEquals(1, creationCount)

        // Same session, handle throws -> normalizer releases dead handle and creates fresh one.
        normalizer.apply(enabled = true, audioSessionId = 42, loudnessDb = -4.0f)
        assertEquals(2, creationCount)
    }

    @Test
    fun `VM-09 AuthViewModel prevents duplicate concurrent email sign-in submissions`() = runTest {
        val gate = CompletableDeferred<Result<com.mood.app.domain.model.UserProfile>>()
        val authRepo = mockk<AuthRepository>()
        coEvery { authRepo.signInWithEmail("user@mood.app", "secret123") } coAnswers { gate.await() }

        val vm = AuthViewModel(authRepo)
        vm.onEmailChange("user@mood.app")
        vm.onPasswordChange("secret123")

        vm.submitEmailAuth()
        vm.submitEmailAuth()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isLoading)
        coVerify(exactly = 1) { authRepo.signInWithEmail("user@mood.app", "secret123") }

        gate.complete(Result.failure(RuntimeException("network")))
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `VM-10 PB-16 SettingsViewModel passes activeTrackId to clearStreamCache and resets busy flags in finally`() = runTest {
        val activeTrack = Track(
            id = "yt_playing_now",
            title = "Live Song",
            artistName = "Artist",
            albumName = "",
            albumId = "",
            durationSec = 200,
            artworkUrl = "",
            streamUrl = "https://music.youtube.com/watch?v=yt_playing_now",
            downloadUrl = null,
            isDownloadAllowed = true,
        )
        val settingsRepo = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepo.settings } returns flowOf(UserSettings())
        coEvery { settingsRepo.getStorageUsage() } returns StorageUsageSummary(streamCacheBytes = 1024L)
        coEvery { settingsRepo.clearStreamCache("yt_playing_now") } returns StorageUsageSummary(streamCacheBytes = 0L)

        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(null)
        val playerRepo = mockk<PlayerRepository>()
        every { playerRepo.playbackState } returns MutableStateFlow(PlaybackState(currentTrack = activeTrack))
        val downloadRepo = mockk<DownloadRepository>(relaxed = true)

        val failingUpdater = AppUpdateChecker { throw IllegalStateException("boom") }
        val noopLogger = object : AppDiagnosticLogger {
            override fun record(severity: DiagnosticSeverity, tag: String, message: String) = Unit
            override fun entriesSnapshot(): List<DiagnosticEntry> = emptyList()
            override fun clear() = Unit
        }

        val vm = SettingsViewModel(
            settingsRepository = settingsRepo,
            authRepository = authRepo,
            appUpdateChecker = failingUpdater,
            diagnosticLogger = noopLogger,
            libraryBackupUseCase = mockk<LibraryBackupUseCase>(relaxed = true),
            signOutUseCase = mockk<SignOutUseCase>(relaxed = true),
            playerRepository = playerRepo,
            downloadRepository = downloadRepo,
        )
        advanceUntilIdle()

        vm.clearStreamCache()
        advanceUntilIdle()
        coVerify(exactly = 1) { settingsRepo.clearStreamCache("yt_playing_now") }
        assertFalse(vm.uiState.value.isClearingCache)

        // Even if update checker throws, isCheckingUpdate resets to false in finally.
        runCatching {
            vm.checkForUpdates()
            advanceUntilIdle()
        }
        assertFalse(vm.uiState.value.isCheckingUpdate)
    }

    @Test
    fun `UI-17 MoodTypography defines complete typography scale`() {
        assertEquals(32f, MoodTypography.displaySmall.fontSize.value, 0.01f)
        assertEquals(22f, MoodTypography.headlineSmall.fontSize.value, 0.01f)
        assertEquals(14f, MoodTypography.titleSmall.fontSize.value, 0.01f)
        assertEquals(12f, MoodTypography.bodySmall.fontSize.value, 0.01f)
        assertEquals(12f, MoodTypography.labelMedium.fontSize.value, 0.01f)
    }
}
