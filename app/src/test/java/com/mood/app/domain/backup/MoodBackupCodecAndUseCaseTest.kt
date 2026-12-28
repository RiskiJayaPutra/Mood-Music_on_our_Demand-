package com.mood.app.domain.backup

import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.LyricDisplayMode
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.LibraryBackupUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodBackupCodecAndUseCaseTest {

    private val cloudTrack1 = Track(
        id = "yt-101",
        title = "Midnight City",
        artistName = "M83",
        albumName = "Hurry Up",
        albumId = "alb-1",
        durationSec = 243,
        artworkUrl = "https://img.example.com/101.jpg",
        streamUrl = "https://stream.example.com/101",
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    private val cloudTrack2 = Track(
        id = "yt-202",
        title = "Nightcall",
        artistName = "Kavinsky",
        albumName = "OutRun",
        albumId = "alb-2",
        durationSec = 258,
        artworkUrl = "https://img.example.com/202.jpg",
        streamUrl = "https://stream.example.com/202",
        downloadUrl = null,
        isDownloadAllowed = true,
    )

    private val localDeviceTrack = Track(
        id = "local:42",
        title = "Local Demo",
        artistName = "Device Artist",
        albumName = "Downloads",
        albumId = "local_album:1",
        durationSec = 180,
        artworkUrl = "",
        streamUrl = "content://media/external/audio/media/42",
        downloadUrl = null,
        isDownloadAllowed = false,
    )

    @Test
    fun `encode and decode round-trips liked tracks, playlists, and settings while skipping local tracks`() {
        val playlist = Playlist(
            id = "pl-1",
            name = "Late Night Drive",
            description = "Synthwave essentials",
            artworkUrl = cloudTrack1.artworkUrl,
            source = PlaylistSource.USER_LIBRARY,
            tracks = listOf(cloudTrack1, localDeviceTrack, cloudTrack2),
            trackCount = 3,
        )
        val settings = UserSettings(
            autoplayEnabled = false,
            audioQuality = AudioQualityPreference.HIGH,
            downloadOverWifiOnly = true,
            loudnessNormalizationEnabled = true,
            crossfadeDurationSec = 8,
            equalizer = EqualizerSettings(
                enabled = true,
                preset = EqualizerPreset.CUSTOM,
                bandGainsDb = listOf(4f, 2f, 0f, -1f, 3f),
                bassBoostDb = 4.5f,
            ),
            playbackSpeed = 1.15f,
            playbackPitch = 0.95f,
            crossDeviceResumeEnabled = false,
        )

        val encoded = MoodBackupCodec.encode(
            likedTracks = listOf(cloudTrack1, localDeviceTrack),
            playlists = listOf(playlist),
            settings = settings,
            exportedAtMs = 1_733_300_000_000L,
        )
        val decoded = MoodBackupCodec.decode(encoded).getOrThrow()

        assertTrue(encoded.contains("\"schemaVersion\": ${MoodBackupCodec.CURRENT_SCHEMA_VERSION}"))
        assertEquals(listOf("yt-101"), decoded.likedTracks.map { it.id })
        assertEquals(1, decoded.playlists.size)
        assertEquals(listOf("yt-101", "yt-202"), decoded.playlists.first().tracks.map { it.id })

        val restoredSettings = decoded.settings!!
        assertFalse(restoredSettings.autoplayEnabled)
        assertEquals(AudioQualityPreference.HIGH, restoredSettings.audioQuality)
        assertTrue(restoredSettings.downloadOverWifiOnly)
        assertEquals(8, restoredSettings.crossfadeDurationSec)
        assertTrue(restoredSettings.equalizer.enabled)
        assertEquals(EqualizerPreset.CUSTOM, restoredSettings.equalizer.preset)
        assertEquals(4.5f, restoredSettings.equalizer.bassBoostDb, 0.001f)
        assertEquals(1.15f, restoredSettings.playbackSpeed, 0.001f)
        assertEquals(0.95f, restoredSettings.playbackPitch, 0.001f)
        assertFalse(restoredSettings.crossDeviceResumeEnabled)
    }

    @Test
    fun `decode rejects unsupported future schemaVersion and empty objects`() {
        val futureJson = """{"schemaVersion":99,"likedTracks":[],"playlists":[]}"""
        assertTrue(MoodBackupCodec.decode(futureJson).isFailure)

        assertTrue(MoodBackupCodec.decode("{}").isFailure)
        assertTrue(MoodBackupCodec.decode("   ").isFailure)
        assertTrue(MoodBackupCodec.decode("not valid json").isFailure)
    }

    @Test
    fun `LibraryBackupUseCase imports idempotently without duplicating existing liked tracks`() = runTest {
        val sourceLibrary = FakeBackupLibraryRepository(
            initialLiked = listOf(cloudTrack1, cloudTrack2),
            initialPlaylists = listOf(
                Playlist(
                    id = "pl-drive",
                    name = "Drive Mix",
                    description = "Exported",
                    artworkUrl = cloudTrack1.artworkUrl,
                    source = PlaylistSource.USER_LIBRARY,
                    tracks = listOf(cloudTrack1, cloudTrack2),
                    trackCount = 2,
                ),
            ),
        )
        val sourceSettings = FakeBackupSettingsRepository(
            UserSettings(
                autoplayEnabled = false,
                crossfadeDurationSec = 5,
                crossDeviceResumeEnabled = false,
            ),
        )
        val exportUseCase = LibraryBackupUseCase(sourceLibrary, sourceSettings)
        val json = exportUseCase.exportBackupJson("user-a").getOrThrow()

        // Destination already likes cloudTrack1; import should only add cloudTrack2.
        val destLibrary = FakeBackupLibraryRepository(initialLiked = listOf(cloudTrack1))
        val destSettings = FakeBackupSettingsRepository(UserSettings())
        val importUseCase = LibraryBackupUseCase(destLibrary, destSettings)

        val summary = importUseCase.importBackupJson("user-b", json).getOrThrow()
        assertEquals(1, summary.likedTracksAdded)
        assertEquals(1, summary.playlistsImported)
        assertTrue(summary.settingsRestored)
        assertEquals(setOf("yt-101", "yt-202"), destLibrary.liked.value.map { it.id }.toSet())
        assertEquals(1, destLibrary.playlists.value.size)
        assertEquals("Drive Mix", destLibrary.playlists.value.first().name)
        assertFalse(destSettings.settings.value.autoplayEnabled)
        assertEquals(5, destSettings.settings.value.crossfadeDurationSec)
        assertFalse(destSettings.settings.value.crossDeviceResumeEnabled)
    }

    @Test
    fun `encode decode and import restore extended UserSettings and sanitize legacy backups`() = runTest {
        val richSettings = UserSettings(
            audioQuality = AudioQualityPreference.AUTO,
            themeMode = AppThemeMode.AMOLED,
            lyricTimingOffsetMs = 500,
            streamCacheMaxMb = 500,
            wifiAutoSyncEnabled = true,
            wifiAutoSyncMaxTracks = 50,
            defaultLyricDisplayMode = LyricDisplayMode.BOTH,
        )
        val encoded = MoodBackupCodec.encode(
            likedTracks = listOf(cloudTrack1),
            playlists = emptyList(),
            settings = richSettings,
            exportedAtMs = 1_733_300_000_000L,
        )
        val decoded = MoodBackupCodec.decode(encoded).getOrThrow().settings!!
        assertEquals(AudioQualityPreference.AUTO, decoded.audioQuality)
        assertEquals(AppThemeMode.AMOLED, decoded.themeMode)
        assertEquals(500, decoded.lyricTimingOffsetMs)
        assertEquals(500, decoded.streamCacheMaxMb)
        assertTrue(decoded.wifiAutoSyncEnabled)
        assertEquals(50, decoded.wifiAutoSyncMaxTracks)
        assertEquals(LyricDisplayMode.BOTH, decoded.defaultLyricDisplayMode)

        // Import restores all 6 extended fields onto SettingsRepository
        val destLibrary = FakeBackupLibraryRepository()
        val destSettings = FakeBackupSettingsRepository(UserSettings())
        val useCase = LibraryBackupUseCase(destLibrary, destSettings)
        val summary = useCase.importBackupJson("user-c", encoded).getOrThrow()
        assertTrue(summary.settingsRestored)
        assertEquals(AppThemeMode.AMOLED, destSettings.settings.value.themeMode)
        assertEquals(500, destSettings.settings.value.lyricTimingOffsetMs)
        assertEquals(500, destSettings.settings.value.streamCacheMaxMb)
        assertTrue(destSettings.settings.value.wifiAutoSyncEnabled)
        assertEquals(50, destSettings.settings.value.wifiAutoSyncMaxTracks)
        assertEquals(LyricDisplayMode.BOTH, destSettings.settings.value.defaultLyricDisplayMode)

        // Legacy backup omitting new fields & containing invalid values falls back safely to UserSettings defaults
        val legacyJson = """
            {
              "schemaVersion": 1,
              "settings": {
                "autoplayEnabled": true,
                "lyricTimingOffsetMs": 9999,
                "streamCacheMaxMb": 9999,
                "wifiAutoSyncMaxTracks": 999
              }
            }
        """.trimIndent()
        val legacyDecoded = MoodBackupCodec.decode(legacyJson).getOrThrow().settings!!
        assertEquals(AudioQualityPreference.AUTO, legacyDecoded.audioQuality)
        assertEquals(AppThemeMode.DARK, legacyDecoded.themeMode)
        assertEquals(UserSettings.MAX_LYRIC_OFFSET_MS, legacyDecoded.lyricTimingOffsetMs)
        assertEquals(UserSettings.DEFAULT_STREAM_CACHE_MAX_MB, legacyDecoded.streamCacheMaxMb)
        assertFalse(legacyDecoded.wifiAutoSyncEnabled)
        assertEquals(UserSettings.DEFAULT_WIFI_AUTO_SYNC_MAX_TRACKS, legacyDecoded.wifiAutoSyncMaxTracks)
        assertEquals(LyricDisplayMode.ORIGINAL, legacyDecoded.defaultLyricDisplayMode)
    }

    @Test
    fun `LibraryBackupUseCase rethrows CancellationException during export and import`() = runTest {
        val cancellingLibrary = object : LibraryRepository by FakeBackupLibraryRepository() {
            override fun observeLikedTracks(userId: String): Flow<List<Track>> = flow {
                throw CancellationException("export cancelled")
            }

            override fun observeLikedTrackIds(userId: String): Flow<Set<String>> = flow {
                throw CancellationException("import cancelled")
            }
        }
        val settingsRepo = FakeBackupSettingsRepository(UserSettings())
        val useCase = LibraryBackupUseCase(cancellingLibrary, settingsRepo)

        var exportCancelled = false
        try {
            useCase.exportBackupJson("user-a")
        } catch (_: CancellationException) {
            exportCancelled = true
        }
        assertTrue("exportBackupJson must rethrow CancellationException", exportCancelled)

        val validJson = MoodBackupCodec.encode(
            likedTracks = listOf(cloudTrack1),
            playlists = emptyList(),
            settings = UserSettings(),
        )
        var importCancelled = false
        try {
            useCase.importBackupJson("user-a", validJson)
        } catch (_: CancellationException) {
            importCancelled = true
        }
        assertTrue("importBackupJson must rethrow CancellationException", importCancelled)
    }

    private class FakeBackupLibraryRepository(
        initialLiked: List<Track> = emptyList(),
        initialPlaylists: List<Playlist> = emptyList(),
    ) : LibraryRepository {
        val liked = MutableStateFlow(initialLiked)
        val playlists = MutableStateFlow(initialPlaylists)

        override fun observeLikedTracks(userId: String): Flow<List<Track>> = liked.asStateFlow()
        override fun observeLikedTrackIds(userId: String): Flow<Set<String>> =
            liked.map { list -> list.map { it.id }.toSet() }
        override fun observePlaylists(userId: String): Flow<List<Playlist>> = playlists.asStateFlow()
        override fun observePlaylistDetail(userId: String, playlistId: String): Flow<Playlist?> =
            playlists.map { list -> list.firstOrNull { it.id == playlistId } }
        override fun observeHistory(userId: String): Flow<List<Track>> = flowOf(emptyList())

        override suspend fun toggleLike(userId: String, track: Track): Result<Boolean> {
            val current = liked.value
            return if (current.any { it.id == track.id }) {
                liked.value = current.filterNot { it.id == track.id }
                Result.success(false)
            } else {
                liked.value = current + track
                Result.success(true)
            }
        }

        override suspend fun createPlaylist(userId: String, name: String, description: String): Result<Playlist> =
            Result.failure(UnsupportedOperationException())
        override suspend fun renamePlaylist(userId: String, playlistId: String, newName: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun deletePlaylist(userId: String, playlistId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun addTrackToPlaylist(userId: String, playlistId: String, track: Track): Result<Unit> =
            Result.success(Unit)
        override suspend fun removeTrackFromPlaylist(userId: String, playlistId: String, trackId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun recordHistory(userId: String, track: Track) = Unit
        override suspend fun importSharedPlaylist(userId: String, sharedPlaylist: Playlist): Result<Playlist> {
            val imported = sharedPlaylist.copy(id = "imported-${playlists.value.size + 1}")
            playlists.value = playlists.value + imported
            return Result.success(imported)
        }
        override suspend fun syncFromRemote(userId: String): Result<Unit> = Result.success(Unit)
    }

    private class FakeBackupSettingsRepository(initial: UserSettings) : SettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings = state.asStateFlow()

        override suspend fun setAutoplayEnabled(enabled: Boolean) {
            state.value = state.value.copy(autoplayEnabled = enabled)
        }
        override suspend fun setAudioQuality(quality: AudioQualityPreference) {
            state.value = state.value.copy(audioQuality = quality)
        }
        override suspend fun setDownloadOverWifiOnly(wifiOnly: Boolean) {
            state.value = state.value.copy(downloadOverWifiOnly = wifiOnly)
        }
        override suspend fun setLoudnessNormalizationEnabled(enabled: Boolean) {
            state.value = state.value.copy(loudnessNormalizationEnabled = enabled)
        }
        override suspend fun setCrossfadeDurationSec(seconds: Int) {
            state.value = state.value.copy(crossfadeDurationSec = seconds)
        }
        override suspend fun setEqualizerEnabled(enabled: Boolean) {
            state.value = state.value.copy(equalizer = state.value.equalizer.copy(enabled = enabled))
        }
        override suspend fun selectEqualizerPreset(preset: EqualizerPreset) {
            state.value = state.value.copy(equalizer = state.value.equalizer.copy(preset = preset))
        }
        override suspend fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) {
            val updated = state.value.equalizer.bandGainsDb.toMutableList()
            if (bandIndex in updated.indices) updated[bandIndex] = gainDb
            state.value = state.value.copy(
                equalizer = state.value.equalizer.copy(preset = EqualizerPreset.CUSTOM, bandGainsDb = updated),
            )
        }
        override suspend fun setBassBoostDb(gainDb: Float) {
            state.value = state.value.copy(equalizer = state.value.equalizer.copy(bassBoostDb = gainDb))
        }
        override suspend fun resetEqualizer() {
            state.value = state.value.copy(equalizer = EqualizerSettings())
        }
        override suspend fun setPlaybackSpeed(speed: Float) {
            state.value = state.value.copy(playbackSpeed = speed)
        }
        override suspend fun setPlaybackPitch(pitch: Float) {
            state.value = state.value.copy(playbackPitch = pitch)
        }
        override suspend fun resetSpeedAndPitch() {
            state.value = state.value.copy(playbackSpeed = 1.0f, playbackPitch = 1.0f)
        }
        override suspend fun setCrossDeviceResumeEnabled(enabled: Boolean) {
            state.value = state.value.copy(crossDeviceResumeEnabled = enabled)
        }
        override suspend fun setThemeMode(mode: AppThemeMode) {
            state.value = state.value.copy(themeMode = mode)
        }
        override suspend fun setLyricTimingOffsetMs(offsetMs: Int) {
            state.value = state.value.copy(lyricTimingOffsetMs = offsetMs)
        }
        override suspend fun setStreamCacheMaxMb(maxMb: Int) {
            state.value = state.value.copy(streamCacheMaxMb = maxMb)
        }
        override suspend fun setWifiAutoSyncEnabled(enabled: Boolean) {
            state.value = state.value.copy(wifiAutoSyncEnabled = enabled)
        }
        override suspend fun setWifiAutoSyncMaxTracks(maxTracks: Int) {
            state.value = state.value.copy(wifiAutoSyncMaxTracks = maxTracks)
        }
        override suspend fun setDefaultLyricDisplayMode(mode: LyricDisplayMode) {
            state.value = state.value.copy(defaultLyricDisplayMode = mode)
        }
        override suspend fun getStorageUsage(): StorageUsageSummary = StorageUsageSummary()
        override suspend fun clearStreamCache(): StorageUsageSummary = StorageUsageSummary()
    }
}
