package com.mood.app.feature.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.feature.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsViewModelAndPrefsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var dataSource: UserSettingsDataSource

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<Context>()
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempFolder.root, "settings_test_${System.nanoTime()}.preferences_pb") },
        )
        dataSource = UserSettingsDataSource(dataStore)
    }

    @After
    fun tearDown() {
        dataStoreScope.cancel()
    }

    @Test
    fun userSettingsDataSource_persistsAutoplayQualityWifiLoudnessAndCrossfade() = runTest {
        val initial = dataSource.settings.first()
        assertTrue(initial.autoplayEnabled)
        assertEquals(AudioQualityPreference.AUTO, initial.audioQuality)
        assertFalse(initial.downloadOverWifiOnly)
        assertTrue(initial.loudnessNormalizationEnabled)
        assertEquals(0, initial.crossfadeDurationSec)
        assertEquals(UserSettings.DEFAULT_STREAM_CACHE_MAX_MB, initial.streamCacheMaxMb)

        dataSource.setAutoplayEnabled(false)
        dataSource.setAudioQuality(AudioQualityPreference.DATA_SAVER)
        dataSource.setDownloadOverWifiOnly(true)
        dataSource.setLoudnessNormalizationEnabled(false)
        dataSource.setCrossfadeDurationSec(8)

        val updated = dataSource.settings.first()
        assertFalse(updated.autoplayEnabled)
        assertEquals(AudioQualityPreference.DATA_SAVER, updated.audioQuality)
        assertTrue(updated.downloadOverWifiOnly)
        assertFalse(updated.loudnessNormalizationEnabled)
        assertEquals(8, updated.crossfadeDurationSec)

        // Unsupported crossfade seconds are sanitized to 0 (Off)
        dataSource.setCrossfadeDurationSec(99)
        assertEquals(0, dataSource.settings.first().crossfadeDurationSec)
    }

    @Test
    fun userSettingsDataSource_persistsEqualizerPresetsCustomBandsAndSpeedPitch() = runTest {
        dataSource.selectEqualizerPreset(EqualizerPreset.BASS_BOOST)
        dataSource.setEqualizerBandGain(bandIndex = 3, gainDb = 42.0f)
        dataSource.setBassBoostDb(99.0f)
        dataSource.setPlaybackSpeed(2.5f)
        dataSource.setPlaybackPitch(0.5f)

        val clamped = dataSource.settings.first()
        assertTrue(clamped.equalizer.enabled)
        assertEquals(EqualizerPreset.CUSTOM, clamped.equalizer.preset)
        assertEquals(EqualizerSettings.MAX_GAIN_DB, clamped.equalizer.bandGainsDb[3], 0.01f)
        assertEquals(EqualizerSettings.MAX_BASS_BOOST_DB, clamped.equalizer.bassBoostDb, 0.01f)
        assertEquals(UserSettings.MAX_SPEED, clamped.playbackSpeed, 0.01f)
        assertEquals(UserSettings.MIN_PITCH, clamped.playbackPitch, 0.01f)

        dataSource.setPlaybackSpeed(1.25f)
        dataSource.setPlaybackPitch(1.1f)
        dataSource.selectEqualizerPreset(EqualizerPreset.VOCAL)
        val activePreset = dataSource.settings.first()
        assertEquals(EqualizerPreset.VOCAL, activePreset.equalizer.preset)
        assertEquals(1.25f, activePreset.playbackSpeed, 0.01f)
        assertEquals(1.1f, activePreset.playbackPitch, 0.01f)

        dataSource.resetEqualizer()
        dataSource.resetSpeedAndPitch()
        val reset = dataSource.settings.first()
        assertFalse(reset.equalizer.enabled)
        assertEquals(EqualizerPreset.FLAT, reset.equalizer.preset)
        assertEquals(0f, reset.equalizer.bassBoostDb, 0.01f)
        assertEquals(1.0f, reset.playbackSpeed, 0.01f)
        assertEquals(1.0f, reset.playbackPitch, 0.01f)
    }

    @Test
    fun settingsViewModel_updatesPreferencesClearsCacheAndSignsOut() = runTest {
        val settingsFlow = MutableStateFlow(UserSettings())
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepository.settings } returns settingsFlow
        coEvery { settingsRepository.getStorageUsage() } returns StorageUsageSummary(
            streamCacheBytes = 2_097_152L,
            offlineDownloadsBytes = 10_485_760L,
        )
        coEvery { settingsRepository.clearStreamCache() } returns StorageUsageSummary(
            streamCacheBytes = 0L,
            offlineDownloadsBytes = 10_485_760L,
        )
        coEvery { settingsRepository.setAutoplayEnabled(any()) } coAnswers {
            settingsFlow.value = settingsFlow.value.copy(autoplayEnabled = firstArg())
        }
        coEvery { settingsRepository.setAudioQuality(any()) } coAnswers {
            settingsFlow.value = settingsFlow.value.copy(audioQuality = firstArg())
        }
        coEvery { settingsRepository.setDownloadOverWifiOnly(any()) } coAnswers {
            settingsFlow.value = settingsFlow.value.copy(downloadOverWifiOnly = firstArg())
        }
        coEvery { settingsRepository.setLoudnessNormalizationEnabled(any()) } coAnswers {
            settingsFlow.value = settingsFlow.value.copy(loudnessNormalizationEnabled = firstArg())
        }
        coEvery { settingsRepository.setCrossfadeDurationSec(any()) } coAnswers {
            settingsFlow.value = settingsFlow.value.copy(crossfadeDurationSec = firstArg())
        }

        val authRepository = mockk<AuthRepository>(relaxed = true)
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "uid-1", email = "user@mood.app", displayName = "Riski"),
        )

        val viewModel = SettingsViewModel(
            settingsRepository = settingsRepository,
            authRepository = authRepository,
        )
        advanceUntilIdle()

        assertEquals("Riski", viewModel.uiState.value.userDisplayName)
        assertEquals(2_097_152L, viewModel.uiState.value.storageUsage.streamCacheBytes)

        viewModel.setAutoplayEnabled(false)
        viewModel.setAudioQuality(AudioQualityPreference.DATA_SAVER)
        viewModel.setDownloadOverWifiOnly(true)
        viewModel.setLoudnessNormalizationEnabled(false)
        viewModel.setCrossfadeDurationSec(5)
        viewModel.clearStreamCache()
        viewModel.signOut()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.settings.autoplayEnabled)
        assertEquals(AudioQualityPreference.DATA_SAVER, viewModel.uiState.value.settings.audioQuality)
        assertTrue(viewModel.uiState.value.settings.downloadOverWifiOnly)
        assertFalse(viewModel.uiState.value.settings.loudnessNormalizationEnabled)
        assertEquals(5, viewModel.uiState.value.settings.crossfadeDurationSec)
        assertEquals(0L, viewModel.uiState.value.storageUsage.streamCacheBytes)
        coVerify(exactly = 1) { authRepository.signOut() }

        viewModel.events.test {
            val firstMsg = awaitItem()
            assertTrue(firstMsg.isNotBlank())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun setStreamCacheMaxMb_persistsSanitizesAndRefreshesStorageUsage() = runTest {
        assertEquals(1024, dataSource.settings.first().streamCacheMaxMb)

        dataSource.setStreamCacheMaxMb(300)
        assertEquals(300, dataSource.settings.first().streamCacheMaxMb)

        dataSource.setStreamCacheMaxMb(500)
        assertEquals(500, dataSource.settings.first().streamCacheMaxMb)

        dataSource.setStreamCacheMaxMb(9999)
        assertEquals(1024, dataSource.settings.first().streamCacheMaxMb)

        val settingsFlow = MutableStateFlow(UserSettings())
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        var currentCacheBytes = 800L * 1024L * 1024L
        every { settingsRepository.settings } returns settingsFlow
        coEvery { settingsRepository.getStorageUsage() } answers {
            StorageUsageSummary(
                streamCacheBytes = currentCacheBytes,
                offlineDownloadsBytes = 0L,
            )
        }
        coEvery { settingsRepository.setStreamCacheMaxMb(any()) } coAnswers {
            val requested = UserSettings.sanitizeStreamCacheMaxMb(firstArg())
            settingsFlow.value = settingsFlow.value.copy(streamCacheMaxMb = requested)
            currentCacheBytes = minOf(currentCacheBytes, requested * 1024L * 1024L)
        }

        val authRepository = mockk<AuthRepository>(relaxed = true)
        every { authRepository.currentUser } returns MutableStateFlow(null)

        val viewModel = SettingsViewModel(
            settingsRepository = settingsRepository,
            authRepository = authRepository,
        )
        advanceUntilIdle()
        assertEquals(800L * 1024L * 1024L, viewModel.uiState.value.storageUsage.streamCacheBytes)

        viewModel.setStreamCacheMaxMb(300)
        advanceUntilIdle()

        assertEquals(300, viewModel.uiState.value.settings.streamCacheMaxMb)
        assertEquals(300L * 1024L * 1024L, viewModel.uiState.value.storageUsage.streamCacheBytes)
        coVerify(exactly = 1) { settingsRepository.setStreamCacheMaxMb(300) }
    }

    @Test
    fun formatByteSize_formatsBytesKbMbAndGbCleanly() {
        assertEquals("0 B", formatByteSize(0L))
        assertEquals("512 B", formatByteSize(512L))
        assertEquals("1.5 KB", formatByteSize(1_536L))
        assertEquals("2.0 MB", formatByteSize(2_097_152L))
        assertEquals("1.00 GB", formatByteSize(1_073_741_824L))
        assertEquals("300 MB", formatCacheCapLabel(300))
        assertEquals("500 MB", formatCacheCapLabel(500))
        assertEquals("1 GB", formatCacheCapLabel(1024))
    }
}
