package com.mood.app.data.remote.firebase

import com.google.firebase.firestore.FirebaseFirestore
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackUrlSanitizer
import com.mood.app.domain.policy.OfficialChannelClassifier
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [LibraryRemoteDataSource] backed by Cloud Firestore with persistent offline local cache.
 *
 * Writes intentionally fire against the local Firestore cache without awaiting server ACK so
 * offline mutations complete immediately while Firestore queues and reconciles them on reconnect.
 */
@Singleton
class FirestoreLibraryDataSource @Inject constructor(
    private val firestore: FirebaseFirestore,
) : LibraryRemoteDataSource {

    override fun observeLikedTracks(userId: String): Flow<List<Pair<Track, Long>>> = callbackFlow {
        val registration = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_LIKED_TRACKS)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val items = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    val data = doc.data ?: return@mapNotNull null
                    val track = data.toTrackOrNull() ?: return@mapNotNull null
                    val likedAt = (data[FIELD_LIKED_AT] as? Number)?.toLong() ?: 0L
                    track to likedAt
                }.sortedByDescending { it.second }
                trySend(items)
            }
        awaitClose { registration.remove() }
    }

    override fun observePlaylists(userId: String): Flow<List<Playlist>> =
        observePlaylistsWithTimestamps(userId).map { items -> items.map { it.first } }

    override fun observePlaylistsWithTimestamps(userId: String): Flow<List<Pair<Playlist, Long>>> = callbackFlow {
        val registration = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_PLAYLISTS)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val items = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    val data = doc.data ?: return@mapNotNull null
                    val id = (data[FIELD_ID] as? String)?.takeIf { it.isNotBlank() } ?: doc.id
                    val name = (data[FIELD_NAME] as? String)?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val description = (data[FIELD_DESCRIPTION] as? String).orEmpty()
                    val rawTracks = data[FIELD_TRACKS] as? List<*>
                    val tracks = rawTracks.orEmpty().mapNotNull { entry ->
                        (entry as? Map<*, *>)?.toTrackOrNull()
                    }
                    val artworkUrl = (data[FIELD_ARTWORK_URL] as? String)?.takeIf { it.isNotBlank() }
                        ?: tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl
                    val updatedAt = (data[FIELD_UPDATED_AT] as? Number)?.toLong() ?: 0L
                    Playlist(
                        id = id,
                        name = name,
                        description = description,
                        artworkUrl = artworkUrl,
                        source = PlaylistSource.USER_LIBRARY,
                        tracks = tracks,
                        trackCount = tracks.size,
                    ) to updatedAt
                }.sortedByDescending { it.second }
                trySend(items)
            }
        awaitClose { registration.remove() }
    }

    override suspend fun setTrackLiked(
        userId: String,
        track: Track,
        liked: Boolean,
        likedAt: Long,
    ) {
        if (track.isLocalDeviceTrack) return
        val docRef = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_LIKED_TRACKS)
            .document(track.id)

        val task = if (liked) {
            docRef.set(track.toFirestoreMap() + (FIELD_LIKED_AT to likedAt))
        } else {
            docRef.delete()
        }
        // Bounded ACK await: surfaces server rejections (PERMISSION_DENIED) online without hanging offline.
        withTimeoutOrNull(REMOTE_WRITE_ACK_TIMEOUT_MS) { task.await() }
    }

    override suspend fun upsertPlaylist(
        userId: String,
        playlist: Playlist,
        updatedAt: Long,
    ) {
        val docRef = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_PLAYLISTS)
            .document(playlist.id)

        val cloudTracks = playlist.tracks
            .filterNot { it.isLocalDeviceTrack }
            .take(MAX_CLOUD_PLAYLIST_TRACKS)
        val safeArtworkUrl = playlist.artworkUrl
            ?.takeIf { !it.startsWith("content://", ignoreCase = true) && TrackUrlSanitizer.isSafeRemoteHttpsUrl(it) }
            ?: cloudTracks.firstOrNull { TrackUrlSanitizer.isSafeRemoteHttpsUrl(it.artworkUrl) }?.artworkUrl
        val safeName = playlist.name.trim().take(MAX_PLAYLIST_NAME_LENGTH).ifBlank { "Playlist" }
        val safeDescription = playlist.description.trim().take(MAX_PLAYLIST_DESCRIPTION_LENGTH)
        val payload = mapOf(
            FIELD_ID to playlist.id.take(MAX_ID_LENGTH),
            FIELD_NAME to safeName,
            FIELD_DESCRIPTION to safeDescription,
            FIELD_ARTWORK_URL to safeArtworkUrl,
            FIELD_TRACKS to cloudTracks.map { it.toFirestoreMap() },
            FIELD_TRACK_COUNT to cloudTracks.size,
            FIELD_UPDATED_AT to updatedAt.coerceAtLeast(0L),
        )
        withTimeoutOrNull(REMOTE_WRITE_ACK_TIMEOUT_MS) { docRef.set(payload).await() }
    }

    override suspend fun deletePlaylist(userId: String, playlistId: String) {
        val task = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_PLAYLISTS)
            .document(playlistId)
            .delete()
        withTimeoutOrNull(REMOTE_WRITE_ACK_TIMEOUT_MS) { task.await() }
    }

    override fun observeAffinities(userId: String): Flow<List<RemoteTrackAffinity>> = callbackFlow {
        val registration = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_AFFINITIES)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val items = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    val data = doc.data ?: return@mapNotNull null
                    val track = data.toTrackOrNull() ?: return@mapNotNull null
                    RemoteTrackAffinity(
                        track = track,
                        positivePlayCount = (data[FIELD_POSITIVE_PLAY_COUNT] as? Number)?.toInt() ?: 0,
                        earlySkipCount = (data[FIELD_EARLY_SKIP_COUNT] as? Number)?.toInt() ?: 0,
                        totalListenMs = (data[FIELD_TOTAL_LISTEN_MS] as? Number)?.toLong() ?: 0L,
                        lastPlayedAt = (data[FIELD_LAST_PLAYED_AT] as? Number)?.toLong() ?: 0L,
                        morningListenMs = (data[FIELD_MORNING_LISTEN_MS] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
                        afternoonListenMs = (data[FIELD_AFTERNOON_LISTEN_MS] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
                        eveningListenMs = (data[FIELD_EVENING_LISTEN_MS] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
                        lateNightListenMs = (data[FIELD_LATE_NIGHT_LISTEN_MS] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
                    )
                }
                trySend(items)
            }
        awaitClose { registration.remove() }
    }

    override suspend fun upsertAffinity(userId: String, affinity: RemoteTrackAffinity) {
        if (affinity.track.isLocalDeviceTrack) return
        val docRef = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_AFFINITIES)
            .document(affinity.track.id)

        withTimeoutOrNull(REMOTE_WRITE_ACK_TIMEOUT_MS) {
            docRef.set(affinity.toFirestorePayload()).await()
        }
    }

    override suspend fun upsertAffinitiesBatch(
        userId: String,
        affinities: List<RemoteTrackAffinity>,
    ) {
        val cloudAffinities = affinities.filterNot { it.track.isLocalDeviceTrack }
        if (cloudAffinities.isEmpty()) return
        val collection = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_AFFINITIES)
        cloudAffinities.chunked(MAX_WRITE_BATCH_OPS).forEach { chunk ->
            val batch = firestore.batch()
            chunk.forEach { affinity ->
                batch.set(
                    collection.document(affinity.track.id),
                    affinity.toFirestorePayload(),
                )
            }
            withTimeoutOrNull(REMOTE_WRITE_ACK_TIMEOUT_MS) { batch.commit().await() }
        }
    }

    override suspend fun publishSharedPlaylist(
        ownerUid: String,
        ownerName: String?,
        playlist: Playlist,
        shareId: String,
        sharedAt: Long,
    ) {
        val docRef = firestore
            .collection(COLLECTION_SHARED_PLAYLISTS)
            .document(shareId)

        val cloudTracks = playlist.tracks
            .filterNot { it.isLocalDeviceTrack }
            .take(MAX_CLOUD_PLAYLIST_TRACKS)
        val safeArtworkUrl = playlist.artworkUrl
            ?.takeIf { !it.startsWith("content://", ignoreCase = true) && TrackUrlSanitizer.isSafeRemoteHttpsUrl(it) }
            ?: cloudTracks.firstOrNull { TrackUrlSanitizer.isSafeRemoteHttpsUrl(it.artworkUrl) }?.artworkUrl
        val safeName = playlist.name.trim().take(MAX_PLAYLIST_NAME_LENGTH).ifBlank { "Shared Playlist" }
        val safeDescription = playlist.description.trim().take(MAX_PLAYLIST_DESCRIPTION_LENGTH)
        val safeOwnerName = ownerName?.trim()?.take(MAX_OWNER_NAME_LENGTH).orEmpty()

        val payload = mapOf(
            FIELD_ID to shareId.take(MAX_ID_LENGTH),
            FIELD_OWNER_UID to ownerUid,
            FIELD_OWNER_NAME to safeOwnerName,
            FIELD_NAME to safeName,
            FIELD_DESCRIPTION to safeDescription,
            FIELD_ARTWORK_URL to safeArtworkUrl,
            FIELD_TRACKS to cloudTracks.map { it.toFirestoreMap() },
            FIELD_TRACK_COUNT to cloudTracks.size,
            FIELD_UPDATED_AT to sharedAt.coerceAtLeast(0L),
        )
        docRef.set(payload).await()
    }

    override suspend fun fetchSharedPlaylist(shareId: String): Playlist? {
        val snapshot = firestore
            .collection(COLLECTION_SHARED_PLAYLISTS)
            .document(shareId)
            .get()
            .await()
        val data = snapshot.data ?: return null
        val name = (data[FIELD_NAME] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val ownerName = (data[FIELD_OWNER_NAME] as? String)?.trim().orEmpty()
        val rawDescription = (data[FIELD_DESCRIPTION] as? String).orEmpty()
        val description = when {
            rawDescription.isNotBlank() -> rawDescription
            ownerName.isNotBlank() -> "Dibagikan oleh $ownerName"
            else -> ""
        }
        val rawTracks = data[FIELD_TRACKS] as? List<*>
        val tracks = rawTracks.orEmpty()
            .asSequence()
            .mapNotNull { entry -> (entry as? Map<*, *>)?.toTrackOrNull() }
            .mapNotNull(TrackUrlSanitizer::sanitizeRemoteTrack)
            .distinctBy { it.id }
            .take(TrackUrlSanitizer.MAX_TRACKS_PER_PLAYLIST)
            .toList()
        val artworkUrl = (data[FIELD_ARTWORK_URL] as? String)
            ?.takeIf { TrackUrlSanitizer.isSafeRemoteHttpsUrl(it) }
            ?: tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl
        return Playlist(
            id = shareId,
            name = name,
            description = description,
            artworkUrl = artworkUrl,
            source = PlaylistSource.SHARED_SNAPSHOT,
            tracks = tracks,
            trackCount = tracks.size,
        )
    }

    override suspend fun saveRemotePlaybackSession(
        userId: String,
        session: RemotePlaybackSession,
    ) {
        if (session.track.isLocalDeviceTrack) return
        val docRef = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_PLAYBACK_STATE)
            .document(DOC_LAST_SESSION)

        val payload = mapOf(
            FIELD_TRACK to session.track.toFirestoreMap(),
            FIELD_POSITION_MS to session.positionMs.coerceAtLeast(0L),
            FIELD_UPDATED_AT to session.updatedAtMs.coerceAtLeast(0L),
            FIELD_DEVICE_NAME to session.deviceName.trim().take(MAX_DEVICE_NAME_LENGTH),
        )
        withTimeoutOrNull(REMOTE_WRITE_ACK_TIMEOUT_MS) { docRef.set(payload).await() }
    }

    override suspend fun fetchRemotePlaybackSession(userId: String): RemotePlaybackSession? {
        val snapshot = firestore
            .collection(COLLECTION_USERS)
            .document(userId)
            .collection(COLLECTION_PLAYBACK_STATE)
            .document(DOC_LAST_SESSION)
            .get()
            .await()
        val data = snapshot.data ?: return null
        val track = (data[FIELD_TRACK] as? Map<*, *>)?.toTrackOrNull() ?: return null
        if (track.isLocalDeviceTrack) return null
        val positionMs = (data[FIELD_POSITION_MS] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
        val updatedAtMs = (data[FIELD_UPDATED_AT] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
        val deviceName = (data[FIELD_DEVICE_NAME] as? String).orEmpty()
        return RemotePlaybackSession(
            track = track,
            positionMs = positionMs,
            updatedAtMs = updatedAtMs,
            deviceName = deviceName,
        )
    }

    private companion object {
        const val REMOTE_WRITE_ACK_TIMEOUT_MS = 3_000L
        const val MAX_WRITE_BATCH_OPS = 400
        const val MAX_CLOUD_PLAYLIST_TRACKS = 300
        const val MAX_PLAYLIST_NAME_LENGTH = 120
        const val MAX_PLAYLIST_DESCRIPTION_LENGTH = 500
        const val MAX_OWNER_NAME_LENGTH = 80
        const val MAX_DEVICE_NAME_LENGTH = 120
        const val MAX_ID_LENGTH = 128
        const val MAX_TRACK_TEXT_LENGTH = 240
        const val MAX_URL_LENGTH = 1024
        const val COLLECTION_USERS = "users"
        const val COLLECTION_LIKED_TRACKS = "liked_tracks"
        const val COLLECTION_PLAYLISTS = "playlists"
        const val COLLECTION_AFFINITIES = "affinities"
        const val COLLECTION_PLAYBACK_STATE = "playback_state"
        const val DOC_LAST_SESSION = "last_session"
        const val COLLECTION_SHARED_PLAYLISTS = "shared_playlists"

        const val FIELD_TRACK = "track"
        const val FIELD_POSITION_MS = "positionMs"
        const val FIELD_DEVICE_NAME = "deviceName"

        const val FIELD_OWNER_UID = "ownerUid"
        const val FIELD_OWNER_NAME = "ownerName"

        const val FIELD_POSITIVE_PLAY_COUNT = "positivePlayCount"
        const val FIELD_EARLY_SKIP_COUNT = "earlySkipCount"
        const val FIELD_TOTAL_LISTEN_MS = "totalListenMs"
        const val FIELD_LAST_PLAYED_AT = "lastPlayedAt"
        const val FIELD_MORNING_LISTEN_MS = "morningListenMs"
        const val FIELD_AFTERNOON_LISTEN_MS = "afternoonListenMs"
        const val FIELD_EVENING_LISTEN_MS = "eveningListenMs"
        const val FIELD_LATE_NIGHT_LISTEN_MS = "lateNightListenMs"

        const val FIELD_ID = "id"
        const val FIELD_TITLE = "title"
        const val FIELD_ARTIST_NAME = "artistName"
        const val FIELD_ALBUM_NAME = "albumName"
        const val FIELD_ALBUM_ID = "albumId"
        const val FIELD_DURATION_SEC = "durationSec"
        const val FIELD_ARTWORK_URL = "artworkUrl"
        const val FIELD_STREAM_URL = "streamUrl"
        const val FIELD_DOWNLOAD_URL = "downloadUrl"
        const val FIELD_IS_DOWNLOAD_ALLOWED = "isDownloadAllowed"
        const val FIELD_RELEASE_YEAR = "releaseYear"
        const val FIELD_CHANNEL_ID = "channelId"
        const val FIELD_CHANNEL_TRUST_TIER = "channelTrustTier"
        const val FIELD_LIKED_AT = "likedAt"

        const val FIELD_NAME = "name"
        const val FIELD_DESCRIPTION = "description"
        const val FIELD_TRACKS = "tracks"
        const val FIELD_TRACK_COUNT = "trackCount"
        const val FIELD_UPDATED_AT = "updatedAt"

        fun RemoteTrackAffinity.toFirestorePayload(): Map<String, Any?> =
            track.toFirestoreMap() + mapOf(
                FIELD_POSITIVE_PLAY_COUNT to positivePlayCount,
                FIELD_EARLY_SKIP_COUNT to earlySkipCount,
                FIELD_TOTAL_LISTEN_MS to totalListenMs,
                FIELD_LAST_PLAYED_AT to lastPlayedAt,
                FIELD_MORNING_LISTEN_MS to morningListenMs.coerceAtLeast(0L),
                FIELD_AFTERNOON_LISTEN_MS to afternoonListenMs.coerceAtLeast(0L),
                FIELD_EVENING_LISTEN_MS to eveningListenMs.coerceAtLeast(0L),
                FIELD_LATE_NIGHT_LISTEN_MS to lateNightListenMs.coerceAtLeast(0L),
            )

        fun Track.toFirestoreMap(): Map<String, Any?> = mapOf(
            FIELD_ID to id.take(MAX_ID_LENGTH),
            FIELD_TITLE to title.take(MAX_TRACK_TEXT_LENGTH),
            FIELD_ARTIST_NAME to artistName.take(MAX_TRACK_TEXT_LENGTH),
            FIELD_ALBUM_NAME to albumName.take(MAX_TRACK_TEXT_LENGTH),
            FIELD_ALBUM_ID to albumId.take(MAX_ID_LENGTH),
            FIELD_DURATION_SEC to durationSec.coerceIn(0, 86_400),
            FIELD_ARTWORK_URL to artworkUrl.trim()
                .takeIf { it.length <= MAX_URL_LENGTH && TrackUrlSanitizer.isSafeRemoteHttpsUrl(it) }
                .orEmpty(),
            FIELD_STREAM_URL to streamUrl.trim()
                .takeIf { it.length <= MAX_URL_LENGTH && TrackUrlSanitizer.isSafeRemoteHttpsUrl(it) }
                .orEmpty(),
            FIELD_DOWNLOAD_URL to downloadUrl?.trim()
                ?.takeIf { it.length <= MAX_URL_LENGTH && TrackUrlSanitizer.isSafeRemoteHttpsUrl(it) },
            FIELD_IS_DOWNLOAD_ALLOWED to isDownloadAllowed,
            FIELD_RELEASE_YEAR to releaseYear?.takeIf { it in 1900..2100 },
            FIELD_CHANNEL_ID to channelId?.take(MAX_ID_LENGTH),
            FIELD_CHANNEL_TRUST_TIER to channelTrustTier.name,
        )

        fun Map<*, *>.toTrackOrNull(): Track? {
            val id = (this[FIELD_ID] as? String)?.takeIf { it.isNotBlank() } ?: return null
            val title = (this[FIELD_TITLE] as? String).orEmpty()
            val artistName = (this[FIELD_ARTIST_NAME] as? String).orEmpty()
            val albumName = (this[FIELD_ALBUM_NAME] as? String).orEmpty()
            val albumId = (this[FIELD_ALBUM_ID] as? String).orEmpty()
            val durationSec = (this[FIELD_DURATION_SEC] as? Number)?.toInt() ?: 0
            val artworkUrl = (this[FIELD_ARTWORK_URL] as? String).orEmpty()
            val streamUrl = (this[FIELD_STREAM_URL] as? String).orEmpty()
            val downloadUrl = (this[FIELD_DOWNLOAD_URL] as? String)?.takeIf { it.isNotBlank() }
            val isDownloadAllowed = (this[FIELD_IS_DOWNLOAD_ALLOWED] as? Boolean) ?: false
            val releaseYear = (this[FIELD_RELEASE_YEAR] as? Number)?.toInt()?.takeIf { it in 1960..2030 }
            val channelId = (this[FIELD_CHANNEL_ID] as? String)?.takeIf { it.isNotBlank() }
            val trustTier = (this[FIELD_CHANNEL_TRUST_TIER] as? String)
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
                channelTrustTier = trustTier,
            )
        }
    }
}
