package com.mood.app.domain.usecase

import com.mood.app.domain.backup.BackupRestoreSummary
import com.mood.app.domain.backup.MoodBackupCodec
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first

/**
 * Exports and restores portable `.mood.json` library and settings backups safely.
 */
class LibraryBackupUseCase(
    private val libraryRepository: LibraryRepository,
    private val settingsRepository: SettingsRepository,
) {

    suspend fun exportBackupJson(userId: String): Result<String> = runCatching {
        val likedTracks = libraryRepository.observeLikedTracks(userId).first()
        val playlists = libraryRepository.observePlaylists(userId).first()
        val settings = settingsRepository.settings.first()
        MoodBackupCodec.encode(
            likedTracks = likedTracks,
            playlists = playlists,
            settings = settings,
        )
    }

    suspend fun importBackupJson(
        userId: String,
        rawJson: String,
    ): Result<BackupRestoreSummary> {
        val decoded = MoodBackupCodec.decode(rawJson).getOrElse { return Result.failure(it) }
        val existingLikedIds = runCatching {
            libraryRepository.observeLikedTrackIds(userId).first()
        }.getOrDefault(emptySet())

        var likedAdded = 0
        for (track in decoded.likedTracks) {
            if (track.id !in existingLikedIds) {
                val res = libraryRepository.toggleLike(userId, track)
                if (res.isSuccess) {
                    likedAdded++
                }
            }
        }

        var playlistsImported = 0
        for (playlist in decoded.playlists) {
            val res = libraryRepository.importSharedPlaylist(userId, playlist)
            if (res.isSuccess) {
                playlistsImported++
            }
        }

        var settingsRestored = false
        decoded.settings?.let { restored ->
            settingsRepository.setAutoplayEnabled(restored.autoplayEnabled)
            settingsRepository.setAudioQuality(restored.audioQuality)
            settingsRepository.setDownloadOverWifiOnly(restored.downloadOverWifiOnly)
            settingsRepository.setLoudnessNormalizationEnabled(restored.loudnessNormalizationEnabled)
            settingsRepository.setCrossfadeDurationSec(restored.crossfadeDurationSec)
            settingsRepository.setPlaybackSpeed(restored.playbackSpeed)
            settingsRepository.setPlaybackPitch(restored.playbackPitch)
            settingsRepository.setCrossDeviceResumeEnabled(restored.crossDeviceResumeEnabled)
            if (restored.equalizer.preset == EqualizerPreset.CUSTOM) {
                restored.equalizer.bandGainsDb.forEachIndexed { idx, gain ->
                    settingsRepository.setEqualizerBandGain(idx, gain)
                }
                settingsRepository.setBassBoostDb(restored.equalizer.bassBoostDb)
                settingsRepository.setEqualizerEnabled(restored.equalizer.enabled)
            } else {
                settingsRepository.selectEqualizerPreset(restored.equalizer.preset)
                settingsRepository.setEqualizerEnabled(restored.equalizer.enabled)
            }
            settingsRestored = true
        }

        return Result.success(
            BackupRestoreSummary(
                likedTracksAdded = likedAdded,
                playlistsImported = playlistsImported,
                settingsRestored = settingsRestored,
            ),
        )
    }
}
