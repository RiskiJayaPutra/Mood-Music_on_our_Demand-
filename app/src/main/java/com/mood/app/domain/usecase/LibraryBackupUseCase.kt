package com.mood.app.domain.usecase

import com.mood.app.domain.backup.BackupPreview
import com.mood.app.domain.backup.BackupRestoreSummary
import com.mood.app.domain.backup.MoodBackupCodec
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.SettingsRepository
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * Exports, previews, and idempotently restores portable `.mood.json` library and settings backups.
 *
 * - Uses [LibraryRepository.ensureTrackLiked] so re-imports or read errors can never unlike tracks.
 * - Deduplicates playlists by normalized name, merging missing tracks into existing playlists
 *   instead of creating duplicate UUID copies on every import.
 * - Restores bass boost across all equalizer presets (not only [EqualizerPreset.CUSTOM]).
 */
class LibraryBackupUseCase(
    private val libraryRepository: LibraryRepository,
    private val settingsRepository: SettingsRepository,
) {

    fun previewBackupJson(rawJson: String): Result<BackupPreview> =
        MoodBackupCodec.decode(rawJson).map { decoded ->
            BackupPreview(
                likedTrackCount = decoded.likedTracks.size,
                playlistCount = decoded.playlists.size,
                hasSettings = decoded.settings != null,
            )
        }

    suspend fun exportBackupJson(userId: String): Result<String> = try {
        val likedTracks = libraryRepository.observeLikedTracks(userId).first()
        val playlists = libraryRepository.observePlaylists(userId).first()
        val settings = settingsRepository.settings.first()
        Result.success(
            MoodBackupCodec.encode(
                likedTracks = likedTracks,
                playlists = playlists,
                settings = settings,
            ),
        )
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    suspend fun importBackupJson(
        userId: String,
        rawJson: String,
    ): Result<BackupRestoreSummary> {
        val decoded = MoodBackupCodec.decode(rawJson).getOrElse { return Result.failure(it) }
        val existingLikedIds = try {
            libraryRepository.observeLikedTrackIds(userId).first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptySet()
        }

        var likedAdded = 0
        var failedOperations = 0
        for (track in decoded.likedTracks) {
            if (track.id !in existingLikedIds) {
                val res = libraryRepository.ensureTrackLiked(userId, track)
                if (res.isSuccess) {
                    if (res.getOrDefault(false)) likedAdded++
                } else {
                    failedOperations++
                }
            }
        }

        val existingPlaylistsByName = try {
            libraryRepository.observePlaylists(userId).first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }.associateBy { it.name.trim().lowercase(Locale.ROOT) }

        var playlistsImported = 0
        var playlistsMerged = 0
        for (playlist in decoded.playlists) {
            val key = playlist.name.trim().lowercase(Locale.ROOT)
            val existing = existingPlaylistsByName[key]
            if (existing != null) {
                val existingTrackIds = existing.tracks.map { it.id }.toSet()
                val missingTracks = playlist.tracks.filterNot { it.id in existingTrackIds }
                var anyMerged = false
                for (missing in missingTracks) {
                    val addRes = libraryRepository.addTrackToPlaylist(userId, existing.id, missing)
                    if (addRes.isSuccess) {
                        anyMerged = true
                    } else {
                        failedOperations++
                    }
                }
                if (anyMerged) {
                    playlistsMerged++
                }
            } else {
                val res = libraryRepository.importSharedPlaylist(userId, playlist)
                if (res.isSuccess) {
                    playlistsImported++
                } else {
                    failedOperations++
                }
            }
        }

        val totalLibraryItems = decoded.likedTracks.size + decoded.playlists.size
        if (totalLibraryItems > 0 &&
            likedAdded == 0 &&
            playlistsImported == 0 &&
            playlistsMerged == 0 &&
            failedOperations >= totalLibraryItems
        ) {
            return Result.failure(
                IllegalStateException("Gagal memulihkan data pustaka dari file backup."),
            )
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
            settingsRepository.setThemeMode(restored.themeMode)
            settingsRepository.setLyricTimingOffsetMs(restored.lyricTimingOffsetMs)
            settingsRepository.setStreamCacheMaxMb(restored.streamCacheMaxMb)
            settingsRepository.setWifiAutoSyncEnabled(restored.wifiAutoSyncEnabled)
            settingsRepository.setWifiAutoSyncMaxTracks(restored.wifiAutoSyncMaxTracks)
            settingsRepository.setDefaultLyricDisplayMode(restored.defaultLyricDisplayMode)
            if (restored.equalizer.preset == EqualizerPreset.CUSTOM) {
                restored.equalizer.bandGainsDb.forEachIndexed { idx, gain ->
                    settingsRepository.setEqualizerBandGain(idx, gain)
                }
            } else {
                settingsRepository.selectEqualizerPreset(restored.equalizer.preset)
            }
            settingsRepository.setBassBoostDb(restored.equalizer.bassBoostDb)
            settingsRepository.setEqualizerEnabled(restored.equalizer.enabled)
            settingsRestored = true
        }

        return Result.success(
            BackupRestoreSummary(
                likedTracksAdded = likedAdded,
                playlistsImported = playlistsImported,
                settingsRestored = settingsRestored,
                playlistsMerged = playlistsMerged,
                failedOperations = failedOperations,
            ),
        )
    }
}
