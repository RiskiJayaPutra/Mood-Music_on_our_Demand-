package com.mood.app.data.remote.jamendo

import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import retrofit2.HttpException

/**
 * Maps Jamendo API DTOs and transport/HTTP exceptions into pure domain models and [AppError]s.
 */
@Singleton
class JamendoMapper @Inject constructor() {

    fun toTrack(dto: JamendoTrackDto): Track {
        val cleanDownloadUrl = dto.audiodownload?.trim()?.takeIf { it.isNotEmpty() }
        return Track(
            id = dto.id,
            title = dto.name,
            artistName = dto.artistName,
            albumName = dto.albumName,
            albumId = dto.albumId,
            durationSec = dto.duration,
            artworkUrl = dto.albumImage.ifBlank { dto.image },
            streamUrl = dto.audio,
            downloadUrl = cleanDownloadUrl,
            isDownloadAllowed = dto.audiodownloadAllowed && cleanDownloadUrl != null,
        )
    }

    fun toPlaylist(dto: JamendoPlaylistDto): Playlist {
        return Playlist(
            id = dto.id,
            name = dto.name,
            description = dto.description,
            artworkUrl = dto.image?.takeIf { it.isNotBlank() },
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = emptyList(),
            trackCount = dto.tracksCount,
        )
    }

    fun toPlaylistDetail(dto: JamendoPlaylistTracksDto): Playlist {
        val tracks = dto.tracks.map(::toTrack)
        val artworkUrl = dto.image?.takeIf { it.isNotBlank() }
            ?: tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl
        return Playlist(
            id = dto.id,
            name = dto.name,
            description = dto.description,
            artworkUrl = artworkUrl,
            source = PlaylistSource.REMOTE_JAMENDO,
            tracks = tracks,
            trackCount = tracks.size,
        )
    }

    fun mapError(throwable: Throwable): AppError {
        return when (throwable) {
            is AppError -> throwable
            is MissingApiKeyIOException -> AppError.MissingApiKey
            is HttpException -> AppError.NetworkError(throwable)
            is IOException -> AppError.NetworkError(throwable)
            else -> AppError.UnknownError(throwable)
        }
    }
}
