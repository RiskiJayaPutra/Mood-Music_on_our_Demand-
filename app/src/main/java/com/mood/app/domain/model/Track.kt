package com.mood.app.domain.model

/**
 * Trust classification of the uploader/channel behind a [Track].
 * Used by [com.mood.app.domain.policy.TrackVisibilityPolicy] to prioritize official releases
 * and restrict non-official channels to user-liked tracks on discovery/recommendation surfaces.
 */
enum class ChannelTrustTier(val priorityRank: Int) {
    /** YouTube Music licensed Art Track (`MUSIC_SONGS`, `"- Topic"`, `"Provided to YouTube by"`). */
    OFFICIAL_ART_TRACK(4),

    /** Verified Official Artist Channel (OAC), VEVO, or trusted official record label channel. */
    OFFICIAL_CHANNEL(3),

    /** Local audio file owned on the user's device. */
    LOCAL_DEVICE(3),

    /** Legacy snapshot saved before v4.0.0 without explicit channel trust metadata. */
    UNKNOWN_LEGACY(1),

    /** Fan reupload, unofficial lyrics video, cover, nightcore, sped-up, or unverified channel. */
    NON_OFFICIAL(0);

    val isOfficialOrOwned: Boolean
        get() = this == OFFICIAL_ART_TRACK || this == OFFICIAL_CHANNEL || this == LOCAL_DEVICE
}

/**
 * Origin extractor/catalog surface from which a [Track] was mapped.
 */
enum class TrackCatalogSource {
    YOUTUBE_MUSIC_SONGS,
    YOUTUBE_MUSIC_VIDEOS,
    YOUTUBE_WEB_VIDEOS,
    YOUTUBE_RELATED,
    YOUTUBE_RADIO_MIX,
    YOUTUBE_PLAYLIST,
    YOUTUBE_STREAM_INFO,
    LOCAL_DEVICE,
    UNKNOWN,
}

/**
 * Pure domain representation of a playable music track.
 */
data class Track(
    val id: String,
    val title: String,
    val artistName: String,
    val albumName: String,
    val albumId: String,
    val durationSec: Int,
    val artworkUrl: String,
    val streamUrl: String,
    val downloadUrl: String?,
    val isDownloadAllowed: Boolean,
    val releaseYear: Int? = null,
    val channelId: String? = null,
    val channelName: String = "",
    val isUploaderVerified: Boolean = false,
    val catalogSource: TrackCatalogSource = TrackCatalogSource.UNKNOWN,
    val channelTrustTier: ChannelTrustTier = ChannelTrustTier.UNKNOWN_LEGACY,
    val loudnessDb: Float? = null,
    val audioFormatLabel: String? = null,
    val localFolderName: String? = null,
    val viewCount: Long = 0L,
    val primaryGenre: String? = null,
    val externalPopularityRank: Int = 0,
) {
    val isLocalDeviceTrack: Boolean
        get() = id.startsWith(LOCAL_TRACK_ID_PREFIX) ||
            streamUrl.startsWith("content://", ignoreCase = true) ||
            streamUrl.startsWith("file://", ignoreCase = true)

    val isOfficialMusic: Boolean
        get() = isLocalDeviceTrack || channelTrustTier.isOfficialOrOwned

    companion object {
        const val LOCAL_TRACK_ID_PREFIX = "local:"
    }
}
