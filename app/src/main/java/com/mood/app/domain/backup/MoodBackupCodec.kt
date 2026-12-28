package com.mood.app.domain.backup

import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import com.mood.app.domain.model.LyricDisplayMode
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackUrlSanitizer
import com.mood.app.domain.model.UserSettings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class BackupTrackDto(
    val id: String = "",
    val title: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val albumId: String = "",
    val durationSec: Int = 0,
    val artworkUrl: String = "",
    val streamUrl: String = "",
    val downloadUrl: String? = null,
    val isDownloadAllowed: Boolean = false,
)

@Serializable
data class BackupPlaylistDto(
    val name: String = "",
    val description: String = "",
    val tracks: List<BackupTrackDto> = emptyList(),
)

@Serializable
data class BackupSettingsDto(
    val autoplayEnabled: Boolean = true,
    val audioQuality: String = AudioQualityPreference.AUTO.name,
    val downloadOverWifiOnly: Boolean = false,
    val loudnessNormalizationEnabled: Boolean = true,
    val crossfadeDurationSec: Int = 0,
    val equalizerEnabled: Boolean = false,
    val equalizerPreset: String = EqualizerPreset.FLAT.name,
    val equalizerBandGainsDb: List<Float> = List(EqualizerSettings.BAND_COUNT) { 0f },
    val bassBoostDb: Float = 0f,
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    val crossDeviceResumeEnabled: Boolean = true,
    val themeMode: String = AppThemeMode.DARK.name,
    val lyricTimingOffsetMs: Int = 0,
    val streamCacheMaxMb: Int = UserSettings.DEFAULT_STREAM_CACHE_MAX_MB,
    val wifiAutoSyncEnabled: Boolean = false,
    val wifiAutoSyncMaxTracks: Int = UserSettings.DEFAULT_WIFI_AUTO_SYNC_MAX_TRACKS,
    val defaultLyricDisplayMode: String = LyricDisplayMode.ORIGINAL.name,
)

@Serializable
data class MoodBackupEnvelope(
    val schemaVersion: Int = MoodBackupCodec.CURRENT_SCHEMA_VERSION,
    val exportedAtMs: Long = 0L,
    val likedTracks: List<BackupTrackDto> = emptyList(),
    val playlists: List<BackupPlaylistDto> = emptyList(),
    val settings: BackupSettingsDto? = null,
)

data class DecodedMoodBackup(
    val likedTracks: List<Track>,
    val playlists: List<Playlist>,
    val settings: UserSettings?,
)

data class BackupPreview(
    val likedTrackCount: Int,
    val playlistCount: Int,
    val hasSettings: Boolean,
)

data class BackupRestoreSummary(
    val likedTracksAdded: Int,
    val playlistsImported: Int,
    val settingsRestored: Boolean,
    val playlistsMerged: Int = 0,
    val failedOperations: Int = 0,
)

/**
 * Pure Kotlin serializer/deserializer for portable `.mood.json` backups.
 *
 * Enforces explicit schemaVersion bounds, entry caps, and rejects empty/unrelated JSON files
 * before any local database or DataStore mutation is attempted.
 */
object MoodBackupCodec {
    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_LIKED_TRACKS = 5_000
    const val MAX_PLAYLISTS = 300

    private val codecJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        isLenient = true
    }

    fun encode(
        likedTracks: List<Track>,
        playlists: List<Playlist>,
        settings: UserSettings,
        exportedAtMs: Long = System.currentTimeMillis(),
    ): String {
        val envelope = MoodBackupEnvelope(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            exportedAtMs = exportedAtMs,
            likedTracks = likedTracks
                .mapNotNull(TrackUrlSanitizer::sanitizeRemoteTrack)
                .take(MAX_LIKED_TRACKS)
                .map { it.toBackupDto() },
            playlists = playlists
                .take(MAX_PLAYLISTS)
                .map { pl ->
                    BackupPlaylistDto(
                        name = pl.name.trim(),
                        description = pl.description.trim(),
                        tracks = pl.tracks
                            .mapNotNull(TrackUrlSanitizer::sanitizeRemoteTrack)
                            .take(TrackUrlSanitizer.MAX_TRACKS_PER_PLAYLIST)
                            .map { it.toBackupDto() },
                    )
                },
            settings = settings.toBackupDto(),
        )
        return codecJson.encodeToString(MoodBackupEnvelope.serializer(), envelope)
    }

    fun decode(rawJson: String): Result<DecodedMoodBackup> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("File backup kosong."))
        }
        val envelope = runCatching {
            codecJson.decodeFromString(MoodBackupEnvelope.serializer(), trimmed)
        }.getOrElse {
            return Result.failure(IllegalArgumentException("Format JSON backup MOOD tidak valid.", it))
        }

        if (envelope.schemaVersion < 1 || envelope.schemaVersion > CURRENT_SCHEMA_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    "Versi backup (${envelope.schemaVersion}) tidak didukung oleh aplikasi ini.",
                ),
            )
        }

        val liked = envelope.likedTracks
            .take(MAX_LIKED_TRACKS)
            .mapNotNull { it.toDomainOrNull() }
            .distinctBy { it.id }

        val playlists = envelope.playlists
            .take(MAX_PLAYLISTS)
            .mapNotNull { dto ->
                val name = dto.name.trim()
                if (name.isEmpty()) return@mapNotNull null
                val tracks = dto.tracks
                    .mapNotNull { it.toDomainOrNull() }
                    .distinctBy { it.id }
                    .take(TrackUrlSanitizer.MAX_TRACKS_PER_PLAYLIST)
                Playlist(
                    id = "",
                    name = name,
                    description = dto.description.trim(),
                    artworkUrl = tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
                    source = PlaylistSource.USER_LIBRARY,
                    tracks = tracks,
                    trackCount = tracks.size,
                )
            }

        val restoredSettings = envelope.settings?.toDomain()

        if (liked.isEmpty() && playlists.isEmpty() && restoredSettings == null) {
            return Result.failure(
                IllegalArgumentException("File tidak berisi lagu favorit, playlist, atau pengaturan MOOD."),
            )
        }

        return Result.success(
            DecodedMoodBackup(
                likedTracks = liked,
                playlists = playlists,
                settings = restoredSettings,
            ),
        )
    }

    private fun Track.toBackupDto(): BackupTrackDto = BackupTrackDto(
        id = id,
        title = title,
        artistName = artistName,
        albumName = albumName,
        albumId = albumId,
        durationSec = durationSec,
        artworkUrl = artworkUrl,
        streamUrl = streamUrl,
        downloadUrl = downloadUrl,
        isDownloadAllowed = isDownloadAllowed,
    )

    private fun BackupTrackDto.toDomainOrNull(): Track? {
        val cleanId = id.trim()
        val cleanTitle = title.trim()
        val cleanStream = streamUrl.trim()
        if (cleanId.isEmpty() || cleanTitle.isEmpty() || cleanStream.isEmpty()) return null
        val candidate = Track(
            id = cleanId,
            title = cleanTitle,
            artistName = artistName.trim().ifBlank { "Unknown Artist" },
            albumName = albumName.trim(),
            albumId = albumId.trim(),
            durationSec = durationSec.coerceAtLeast(0),
            artworkUrl = artworkUrl.trim(),
            streamUrl = cleanStream,
            downloadUrl = downloadUrl?.trim()?.takeIf { it.isNotEmpty() },
            isDownloadAllowed = isDownloadAllowed,
        )
        return TrackUrlSanitizer.sanitizeRemoteTrack(candidate)
    }

    private fun UserSettings.toBackupDto(): BackupSettingsDto = BackupSettingsDto(
        autoplayEnabled = autoplayEnabled,
        audioQuality = audioQuality.name,
        downloadOverWifiOnly = downloadOverWifiOnly,
        loudnessNormalizationEnabled = loudnessNormalizationEnabled,
        crossfadeDurationSec = crossfadeDurationSec,
        equalizerEnabled = equalizer.enabled,
        equalizerPreset = equalizer.preset.name,
        equalizerBandGainsDb = equalizer.bandGainsDb,
        bassBoostDb = equalizer.bassBoostDb,
        playbackSpeed = playbackSpeed,
        playbackPitch = playbackPitch,
        crossDeviceResumeEnabled = crossDeviceResumeEnabled,
        themeMode = themeMode.name,
        lyricTimingOffsetMs = UserSettings.sanitizeLyricOffsetMs(lyricTimingOffsetMs),
        streamCacheMaxMb = UserSettings.sanitizeStreamCacheMaxMb(streamCacheMaxMb),
        wifiAutoSyncEnabled = wifiAutoSyncEnabled,
        wifiAutoSyncMaxTracks = UserSettings.sanitizeWifiAutoSyncMaxTracks(wifiAutoSyncMaxTracks),
        defaultLyricDisplayMode = defaultLyricDisplayMode.name,
    )

    private fun BackupSettingsDto.toDomain(): UserSettings {
        val quality = AudioQualityPreference.entries.firstOrNull { it.name == audioQuality }
            ?: AudioQualityPreference.AUTO
        val preset = EqualizerPreset.entries.firstOrNull { it.name == equalizerPreset }
            ?: EqualizerPreset.FLAT
        val safeCrossfade = if (crossfadeDurationSec in UserSettings.CROSSFADE_OPTIONS_SEC) {
            crossfadeDurationSec
        } else {
            0
        }
        val safeThemeMode = AppThemeMode.entries.firstOrNull { it.name == themeMode }
            ?: AppThemeMode.DARK
        val safeLyricDisplayMode = LyricDisplayMode.entries.firstOrNull { it.name == defaultLyricDisplayMode }
            ?: LyricDisplayMode.ORIGINAL
        return UserSettings(
            autoplayEnabled = autoplayEnabled,
            audioQuality = quality,
            downloadOverWifiOnly = downloadOverWifiOnly,
            loudnessNormalizationEnabled = loudnessNormalizationEnabled,
            crossfadeDurationSec = safeCrossfade,
            equalizer = EqualizerSettings(
                enabled = equalizerEnabled,
                preset = preset,
                bandGainsDb = equalizerBandGainsDb,
                bassBoostDb = bassBoostDb,
            ).sanitized(),
            playbackSpeed = UserSettings.sanitizeSpeed(playbackSpeed),
            playbackPitch = UserSettings.sanitizePitch(playbackPitch),
            crossDeviceResumeEnabled = crossDeviceResumeEnabled,
            themeMode = safeThemeMode,
            lyricTimingOffsetMs = UserSettings.sanitizeLyricOffsetMs(lyricTimingOffsetMs),
            streamCacheMaxMb = UserSettings.sanitizeStreamCacheMaxMb(streamCacheMaxMb),
            wifiAutoSyncEnabled = wifiAutoSyncEnabled,
            wifiAutoSyncMaxTracks = UserSettings.sanitizeWifiAutoSyncMaxTracks(wifiAutoSyncMaxTracks),
            defaultLyricDisplayMode = safeLyricDisplayMode,
        )
    }
}
