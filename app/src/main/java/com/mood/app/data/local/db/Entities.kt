package com.mood.app.data.local.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.DownloadOrigin
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.OfficialChannelClassifier
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Entity(
    tableName = "liked_tracks",
    primaryKeys = ["userId", "trackId"],
    indices = [Index(name = "index_liked_tracks_userId_likedAt", value = ["userId", "likedAt"])],
)
data class LikedTrackEntity(
    val userId: String,
    val trackId: String,
    val trackSnapshotJson: String,
    val likedAt: Long,
)

@Entity(
    tableName = "user_playlists",
    primaryKeys = ["userId", "playlistId"],
    indices = [Index(name = "index_user_playlists_userId_updatedAt", value = ["userId", "updatedAt"])],
)
data class UserPlaylistEntity(
    val playlistId: String,
    val userId: String,
    val name: String,
    val description: String,
    val tracksJson: String,
    val updatedAt: Long,
)

@Entity(
    tableName = "playback_history",
    primaryKeys = ["userId", "trackId"],
    indices = [Index(name = "index_playback_history_userId_playedAt", value = ["userId", "playedAt"])],
)
data class HistoryEntity(
    val userId: String,
    val trackId: String,
    val trackSnapshotJson: String,
    val playedAt: Long,
)

@Entity(
    tableName = "user_downloads",
    primaryKeys = ["userId", "trackId"],
    indices = [Index(name = "index_user_downloads_trackId", value = ["trackId"])],
)
data class UserDownloadEntity(
    val userId: String,
    val trackId: String,
    val trackSnapshotJson: String,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "MANUAL")
    val downloadOrigin: String = DownloadOrigin.MANUAL.name,
)

@Entity(
    tableName = "track_affinities",
    primaryKeys = ["userId", "trackId"],
    indices = [Index(name = "index_track_affinities_userId_lastPlayedAt", value = ["userId", "lastPlayedAt"])],
)
data class TrackAffinityEntity(
    val userId: String,
    val trackId: String,
    val artistKey: String,
    val trackSnapshotJson: String,
    val positivePlayCount: Int,
    val earlySkipCount: Int,
    val totalListenMs: Long,
    val lastPlayedAt: Long,
    @ColumnInfo(defaultValue = "0")
    val morningListenMs: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val afternoonListenMs: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val eveningListenMs: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val lateNightListenMs: Long = 0L,
)

@Entity(tableName = "cached_lyrics")
data class CachedLyricsEntity(
    @androidx.room.PrimaryKey
    val trackId: String,
    val syncedLrc: String?,
    val plainLyrics: String?,
    val isInstrumental: Boolean,
    val fetchedAt: Long,
)

@Entity(
    tableName = "recent_searches",
    primaryKeys = ["userId", "queryKey"],
    indices = [Index(name = "index_recent_searches_userId_searchedAt", value = ["userId", "searchedAt"])],
)
data class RecentSearchEntity(
    val userId: String,
    val queryKey: String,
    val queryText: String,
    val searchedAt: Long,
)

@Entity(
    tableName = "persisted_queue",
    primaryKeys = ["userId", "position"],
    indices = [Index(name = "index_persisted_queue_userId", value = ["userId"])],
)
data class PersistedQueueItemEntity(
    val userId: String,
    val position: Int,
    val trackId: String,
    val trackSnapshotJson: String,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0")
    val isUserQueued: Boolean = false,
)

@Entity(
    tableName = "followed_artists",
    primaryKeys = ["userId", "artistKey"],
    indices = [Index(name = "index_followed_artists_userId_followedAt", value = ["userId", "followedAt"])],
)
data class FollowedArtistEntity(
    val userId: String,
    val artistKey: String,
    val artistName: String,
    val channelId: String?,
    val avatarUrl: String?,
    val followedAt: Long,
)

/**
 * Persistent Room cache for translated and romanized lyric lines per track and target language.
 */
@Entity(
    tableName = "cached_lyric_translations",
    primaryKeys = ["trackId", "targetLang"],
)
data class CachedLyricTranslationEntity(
    val trackId: String,
    val targetLang: String,
    val sourceLang: String,
    val translatedLinesJson: String,
    val romanizedLinesJson: String,
    val fetchedAt: Long,
)

/**
 * Serializable snapshot of [Track] stored inside Room JSON columns for offline rendering.
 */
@Serializable
data class TrackSnapshotDto(
    val id: String,
    val title: String,
    val artistName: String,
    val albumName: String = "",
    val albumId: String = "",
    val durationSec: Int = 0,
    val artworkUrl: String = "",
    val streamUrl: String = "",
    val downloadUrl: String? = null,
    val isDownloadAllowed: Boolean = false,
    val releaseYear: Int? = null,
    val channelId: String? = null,
    val channelName: String = "",
    val isUploaderVerified: Boolean = false,
    val catalogSource: String? = null,
    val channelTrustTier: String? = null,
    val loudnessDb: Float? = null,
    val audioFormatLabel: String? = null,
    val localFolderName: String? = null,
)

fun Track.toSnapshotDto(): TrackSnapshotDto = TrackSnapshotDto(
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
    releaseYear = releaseYear,
    channelId = channelId,
    channelName = channelName,
    isUploaderVerified = isUploaderVerified,
    catalogSource = catalogSource.name,
    channelTrustTier = channelTrustTier.name,
    loudnessDb = loudnessDb,
    audioFormatLabel = audioFormatLabel,
    localFolderName = localFolderName,
)

fun TrackSnapshotDto.toDomain(): Track {
    val parsedSource = catalogSource
        ?.let { raw -> runCatching { TrackCatalogSource.valueOf(raw) }.getOrNull() }
        ?: if (id.startsWith(Track.LOCAL_TRACK_ID_PREFIX)) {
            TrackCatalogSource.LOCAL_DEVICE
        } else {
            TrackCatalogSource.UNKNOWN
        }
    val parsedTier = channelTrustTier
        ?.let { raw -> runCatching { ChannelTrustTier.valueOf(raw) }.getOrNull() }
        ?: OfficialChannelClassifier.inferFromLegacySnapshot(
            id = id,
            title = title,
            artistName = artistName,
            artworkUrl = artworkUrl,
            streamUrl = streamUrl,
        )
    return Track(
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
        releaseYear = releaseYear,
        channelId = channelId,
        channelName = channelName,
        isUploaderVerified = isUploaderVerified,
        catalogSource = parsedSource,
        channelTrustTier = parsedTier,
        loudnessDb = loudnessDb,
        audioFormatLabel = audioFormatLabel,
        localFolderName = localFolderName,
    )
}

fun Track.toSnapshotJson(json: Json): String =
    json.encodeToString(TrackSnapshotDto.serializer(), toSnapshotDto())

fun String.toTrack(json: Json): Track =
    json.decodeFromString(TrackSnapshotDto.serializer(), this).toDomain()

fun List<Track>.toSnapshotJson(json: Json): String =
    json.encodeToString(map { it.toSnapshotDto() })

fun String.toTrackList(json: Json): List<Track> {
    if (isBlank()) return emptyList()
    return json.decodeFromString<List<TrackSnapshotDto>>(this).map { it.toDomain() }
}
