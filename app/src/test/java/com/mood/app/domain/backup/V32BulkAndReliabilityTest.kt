package com.mood.app.domain.backup

import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.domain.model.TrackUrlSanitizer
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.LibraryBackupUseCase
import com.mood.app.feature.settings.readBoundedUtf8
import com.mood.app.ui.components.SelectionModeState
import java.io.ByteArrayInputStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V32BulkAndReliabilityTest {

    private val ytTrack1 = Track(
        id = "dQw4w9WgXcQ",
        title = "Never Gonna Give You Up",
        artistName = "Rick Astley",
        albumName = "Whenever You Need Somebody",
        albumId = "alb-1",
        durationSec = 213,
        artworkUrl = "https://img.example.com/1.jpg",
        streamUrl = "https://rr3---sn-test.googlevideo.com/videoplayback?expire=123",
        downloadUrl = "https://rr3---sn-test.googlevideo.com/videoplayback?expire=123",
        isDownloadAllowed = true,
    )

    private val ytTrack2 = Track(
        id = "fJ9rUzIMcZQ",
        title = "Bohemian Rhapsody",
        artistName = "Queen",
        albumName = "A Night at the Opera",
        albumId = "alb-2",
        durationSec = 354,
        artworkUrl = "https://img.example.com/2.jpg",
        streamUrl = "https://www.youtube.com/watch?v=fJ9rUzIMcZQ",
        downloadUrl = "https://www.youtube.com/watch?v=fJ9rUzIMcZQ",
        isDownloadAllowed = true,
    )

    @Test
    fun `UI-01 SelectionModeState enforces single-funnel cap, auto-exits on last toggle, and stays active on deselect-all`() {
        val state = SelectionModeState(maxSelection = 3)
        assertFalse(state.isActive)

        assertTrue(state.start("a"))
        assertTrue(state.isActive)
        assertEquals(1, state.count)

        // Toggling off the sole item exits selection mode
        assertTrue(state.toggle("a"))
        assertFalse(state.isActive)
        assertEquals(0, state.count)

        // toggleSelectAll truncates cleanly at maxSelection = 3
        assertFalse(state.toggleSelectAll(listOf("a", "b", "c", "d", "e")))
        assertTrue(state.isActive)
        assertEquals(listOf("a", "b", "c"), state.selectedIds)

        // Pressing select-all again when all reachable items are selected clears while STAYING active
        assertTrue(state.toggleSelectAll(listOf("a", "b", "c", "d", "e")))
        assertTrue(state.isActive)
        assertEquals(0, state.count)

        // pruneMissing removes deleted IDs and auto-exits when empty
        state.start("x")
        state.pruneMissing(setOf("y"))
        assertFalse(state.isActive)
    }

    @Test
    fun `UI-03 TrackShareHelper omits dead mood and YouTube URLs for local device tracks`() {
        val localTrack = Track(
            id = "local:9981",
            title = "Voice Memo",
            artistName = "My Phone",
            albumName = "Recordings",
            albumId = "local_album:1",
            durationSec = 65,
            artworkUrl = "",
            streamUrl = "content://media/external/audio/media/9981",
            downloadUrl = null,
            isDownloadAllowed = false,
        )
        val localShare = TrackShareHelper.formatShareText(localTrack)
        assertFalse(localShare.contains("mood://track/"))
        assertFalse(localShare.contains("youtube.com"))
        assertTrue(localShare.contains("Voice Memo"))

        val cloudShare = TrackShareHelper.formatShareText(ytTrack2)
        assertTrue(cloudShare.contains("mood://track/fJ9rUzIMcZQ"))
    }

    @Test
    fun `DT-06 TrackUrlSanitizer blocks unsafe schemes and canonicalizes expired googlevideo CDN URLs`() {
        assertNull(TrackUrlSanitizer.canonicalizeRemoteStreamUrl("id1", "file:///etc/passwd"))
        assertNull(TrackUrlSanitizer.canonicalizeRemoteStreamUrl("id1", "content://media/external/audio/media/1"))
        assertNull(TrackUrlSanitizer.canonicalizeRemoteStreamUrl("id1", "http://insecure.example/a.mp3"))
        assertNull(TrackUrlSanitizer.canonicalizeRemoteStreamUrl("local:12", "https://example.com/a.mp3"))

        val sanitized = TrackUrlSanitizer.sanitizeRemoteTrack(ytTrack1)!!
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", sanitized.streamUrl)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", sanitized.downloadUrl)
    }

    @Test
    fun `DT-07 LibraryBackupUseCase deduplicates playlists, never unlikes on read error, and restores bassBoost on non-custom presets`() =
        runTest {
            val backupJson = MoodBackupCodec.encode(
                likedTracks = listOf(ytTrack1, ytTrack2),
                playlists = listOf(
                    Playlist(
                        id = "pl-1",
                        name = "Favorites Mix",
                        description = "My mix",
                        artworkUrl = ytTrack1.artworkUrl,
                        source = PlaylistSource.USER_LIBRARY,
                        tracks = listOf(ytTrack1, ytTrack2),
                        trackCount = 2,
                    ),
                ),
                settings = UserSettings(
                    equalizer = EqualizerSettings(
                        enabled = true,
                        preset = EqualizerPreset.ROCK,
                        bassBoostDb = 4.5f,
                    ),
                ),
            )

            // Destination already has ytTrack1 liked and "favorites mix" with ytTrack1,
            // AND observeLikedTrackIds throws to simulate a read error.
            val destLibrary = FakeIdempotentLibraryRepository(
                initialLiked = listOf(ytTrack1),
                initialPlaylists = listOf(
                    Playlist(
                        id = "existing-pl",
                        name = "  favorites mix ",
                        description = "",
                        artworkUrl = ytTrack1.artworkUrl,
                        source = PlaylistSource.USER_LIBRARY,
                        tracks = listOf(ytTrack1),
                        trackCount = 1,
                    ),
                ),
                failLikedIdsRead = true,
            )
            val destSettings = FakeSettingsRepo(UserSettings())
            val useCase = LibraryBackupUseCase(destLibrary, destSettings)

            val preview = useCase.previewBackupJson(backupJson).getOrThrow()
            assertEquals(2, preview.likedTrackCount)
            assertEquals(1, preview.playlistCount)
            assertTrue(preview.hasSettings)

            val summary = useCase.importBackupJson("u1", backupJson).getOrThrow()
            assertEquals(1, summary.likedTracksAdded)
            assertEquals(0, summary.playlistsImported)
            assertEquals(1, summary.playlistsMerged)
            assertEquals(0, summary.failedOperations)

            // ytTrack1 must NEVER have been unliked, and no duplicate playlist created!
            assertEquals(setOf("dQw4w9WgXcQ", "fJ9rUzIMcZQ"), destLibrary.liked.value.map { it.id }.toSet())
            assertEquals(1, destLibrary.playlists.value.size)
            assertEquals(listOf("dQw4w9WgXcQ", "fJ9rUzIMcZQ"), destLibrary.playlists.value.first().tracks.map { it.id })
            assertEquals(EqualizerPreset.ROCK, destSettings.settings.value.equalizer.preset)
            assertEquals(4.5f, destSettings.settings.value.equalizer.bassBoostDb, 0.001f)
        }

    @Test
    fun `DT-07 readBoundedUtf8 rejects streams larger than maxBytes without OOM`() {
        val small = readBoundedUtf8(ByteArrayInputStream("hello".toByteArray()), maxBytes = 10)
        assertEquals("hello", small)

        val oversized = runCatching {
            readBoundedUtf8(ByteArrayInputStream(ByteArray(128) { 'a'.code.toByte() }), maxBytes = 64)
        }
        assertTrue(oversized.isFailure)
    }

    private class FakeIdempotentLibraryRepository(
        initialLiked: List<Track>,
        initialPlaylists: List<Playlist>,
        private val failLikedIdsRead: Boolean = false,
    ) : LibraryRepository {
        val liked = MutableStateFlow(initialLiked)
        val playlists = MutableStateFlow(initialPlaylists)

        override fun observeLikedTracks(userId: String): Flow<List<Track>> = liked.asStateFlow()
        override fun observeLikedTrackIds(userId: String): Flow<Set<String>> =
            if (failLikedIdsRead) {
                flow { throw IllegalStateException("Transient read error") }
            } else {
                liked.map { list -> list.map { it.id }.toSet() }
            }
        override fun observePlaylists(userId: String): Flow<List<Playlist>> = playlists.asStateFlow()
        override fun observePlaylistDetail(userId: String, playlistId: String): Flow<Playlist?> =
            playlists.map { list -> list.firstOrNull { it.id == playlistId } }
        override fun observeHistory(userId: String): Flow<List<Track>> = flowOf(emptyList())

        override suspend fun toggleLike(userId: String, track: Track): Result<Boolean> {
            val exists = liked.value.any { it.id == track.id }
            liked.value = if (exists) liked.value.filterNot { it.id == track.id } else liked.value + track
            return Result.success(!exists)
        }

        override suspend fun ensureTrackLiked(userId: String, track: Track): Result<Boolean> {
            if (liked.value.any { it.id == track.id }) return Result.success(false)
            liked.value = liked.value + track
            return Result.success(true)
        }

        override suspend fun createPlaylist(userId: String, name: String, description: String): Result<Playlist> =
            Result.failure(UnsupportedOperationException())
        override suspend fun renamePlaylist(userId: String, playlistId: String, newName: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun deletePlaylist(userId: String, playlistId: String): Result<Unit> = Result.success(Unit)
        override suspend fun addTrackToPlaylist(userId: String, playlistId: String, track: Track): Result<Unit> {
            playlists.value = playlists.value.map { pl ->
                if (pl.id == playlistId && pl.tracks.none { it.id == track.id }) {
                    pl.copy(tracks = pl.tracks + track, trackCount = pl.tracks.size + 1)
                } else {
                    pl
                }
            }
            return Result.success(Unit)
        }
        override suspend fun removeTrackFromPlaylist(userId: String, playlistId: String, trackId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun recordHistory(userId: String, track: Track) = Unit
        override suspend fun importSharedPlaylist(userId: String, sharedPlaylist: Playlist): Result<Playlist> {
            val created = sharedPlaylist.copy(id = "new-${playlists.value.size + 1}")
            playlists.value = playlists.value + created
            return Result.success(created)
        }
        override suspend fun syncFromRemote(userId: String): Result<Unit> = Result.success(Unit)
    }

    private class FakeSettingsRepo(initial: UserSettings) : SettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings = state.asStateFlow()
        override suspend fun setAutoplayEnabled(enabled: Boolean) { state.value = state.value.copy(autoplayEnabled = enabled) }
        override suspend fun setAudioQuality(quality: AudioQualityPreference) { state.value = state.value.copy(audioQuality = quality) }
        override suspend fun setDownloadOverWifiOnly(wifiOnly: Boolean) { state.value = state.value.copy(downloadOverWifiOnly = wifiOnly) }
        override suspend fun setLoudnessNormalizationEnabled(enabled: Boolean) { state.value = state.value.copy(loudnessNormalizationEnabled = enabled) }
        override suspend fun setCrossfadeDurationSec(seconds: Int) { state.value = state.value.copy(crossfadeDurationSec = seconds) }
        override suspend fun setEqualizerEnabled(enabled: Boolean) { state.value = state.value.copy(equalizer = state.value.equalizer.copy(enabled = enabled)) }
        override suspend fun selectEqualizerPreset(preset: EqualizerPreset) { state.value = state.value.copy(equalizer = state.value.equalizer.copy(preset = preset)) }
        override suspend fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) = Unit
        override suspend fun setBassBoostDb(gainDb: Float) { state.value = state.value.copy(equalizer = state.value.equalizer.copy(bassBoostDb = gainDb)) }
        override suspend fun resetEqualizer() = Unit
        override suspend fun setPlaybackSpeed(speed: Float) { state.value = state.value.copy(playbackSpeed = speed) }
        override suspend fun setPlaybackPitch(pitch: Float) { state.value = state.value.copy(playbackPitch = pitch) }
        override suspend fun resetSpeedAndPitch() = Unit
        override suspend fun setCrossDeviceResumeEnabled(enabled: Boolean) { state.value = state.value.copy(crossDeviceResumeEnabled = enabled) }
        override suspend fun getStorageUsage(): StorageUsageSummary = StorageUsageSummary()
        override suspend fun clearStreamCache(): StorageUsageSummary = StorageUsageSummary()
    }
}
