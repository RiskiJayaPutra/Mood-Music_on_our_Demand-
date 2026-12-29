package com.mood.app.data.repository

import android.util.Log
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.mood.app.data.local.db.FollowedArtistEntity
import com.mood.app.data.local.db.HistoryEntity
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.LikedTrackEntity
import com.mood.app.data.local.db.PersistedQueueItemEntity
import com.mood.app.data.local.db.TrackAffinityEntity
import com.mood.app.data.local.db.UserPlaylistEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.local.db.toTrack
import com.mood.app.data.local.db.toTrackList
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.data.remote.firebase.RemoteTrackAffinity
import com.mood.app.data.remote.runNonCancellingCatching
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.FollowedArtist
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistShareHelper
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.RemotePlaybackSession
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.policy.DomainTextNormalizer
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.domain.recommendation.TimeOfDayRecommender
import com.mood.app.domain.repository.LibraryRepository
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * Offline-first [LibraryRepository] backed by uid-partitioned Room tables ([LibraryDao]) as the
 * single source of truth for UI reads, synchronized with [LibraryRemoteDataSource].
 */
@Singleton
class LibraryRepositoryImpl @Inject constructor(
    private val libraryDao: LibraryDao,
    private val remoteDataSource: LibraryRemoteDataSource,
    private val json: Json,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) : LibraryRepository, RemoteSyncSession {

    // Lock order invariant: never acquire syncMutex while holding writeMutex.
    private val syncMutex = Mutex()
    private val writeMutex = Mutex()
    private var syncJob: Job? = null
    private val syncGeneration = AtomicLong(0L)
    private val pendingLocalPlaylistIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    private fun pendingPlaylistKey(userId: String, playlistId: String): String = "$userId:$playlistId"

    override fun observeLikedTracks(userId: String): Flow<List<Track>> =
        libraryDao.observeLikedTracks(userId).map { entities ->
            entities.mapNotNull { entity ->
                runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull()
            }
        }

    override fun observeLikedTrackIds(userId: String): Flow<Set<String>> =
        libraryDao.observeLikedTrackIds(userId).map { it.toSet() }

    override fun observePlaylists(userId: String): Flow<List<Playlist>> =
        libraryDao.observePlaylists(userId).map { entities ->
            entities.map { it.toDomain() }
        }

    override fun observePlaylistDetail(userId: String, playlistId: String): Flow<Playlist?> =
        libraryDao.observePlaylist(userId, playlistId).map { entity ->
            entity?.toDomain()
        }

    override fun observeHistory(userId: String): Flow<List<Track>> =
        libraryDao.observeHistory(userId).map { entities ->
            entities.mapNotNull { entity ->
                runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull()
            }
        }

    override fun observeRecentSearches(userId: String): Flow<List<String>> =
        libraryDao.observeRecentSearches(userId).map { entities ->
            entities.map { it.queryText }
        }

    override suspend fun recordRecentSearch(userId: String, query: String) {
        val cleaned = query.trim()
        if (cleaned.length < 2) return
        val key = cleaned.lowercase(Locale.ROOT)
        runNonCancellingCatching {
            libraryDao.recordRecentSearchAndTrim(
                userId = userId,
                queryKey = key,
                queryText = cleaned,
                searchedAt = System.currentTimeMillis(),
            )
        }
    }

    override suspend fun deleteRecentSearch(userId: String, query: String) {
        val key = query.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return
        runNonCancellingCatching { libraryDao.deleteRecentSearch(userId, key) }
    }

    override suspend fun clearRecentSearches(userId: String) {
        runNonCancellingCatching { libraryDao.clearRecentSearches(userId) }
    }

    override suspend fun publishSharedPlaylist(
        ownerUid: String,
        ownerName: String?,
        playlist: Playlist,
    ): Result<String> {
        val shareableTracks = PlaylistShareHelper.filterShareableTracks(playlist.tracks)
        if (shareableTracks.isEmpty()) {
            return Result.failure(
                AppError.UnknownError(
                    IllegalStateException("Playlist belum memiliki lagu streaming yang bisa dibagikan."),
                ),
            )
        }
        val shareId = "pl_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val snapshot = playlist.copy(
            id = shareId,
            source = PlaylistSource.SHARED_SNAPSHOT,
            tracks = shareableTracks,
            trackCount = shareableTracks.size,
        )
        return try {
            remoteDataSource.publishSharedPlaylist(
                ownerUid = ownerUid,
                ownerName = ownerName,
                playlist = snapshot,
                shareId = shareId,
                sharedAt = System.currentTimeMillis(),
            )
            Result.success(shareId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun fetchSharedPlaylist(shareId: String): Result<Playlist?> {
        if (!PlaylistShareHelper.isValidShareId(shareId)) {
            return Result.success(null)
        }
        return try {
            Result.success(remoteDataSource.fetchSharedPlaylist(shareId.trim()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun importSharedPlaylist(
        userId: String,
        sharedPlaylist: Playlist,
    ): Result<Playlist> = writeMutex.withLock {
        val trimmedName = sharedPlaylist.name.trim().take(MAX_PLAYLIST_NAME_LENGTH).ifBlank { "Shared Playlist" }
        val trimmedDescription = sharedPlaylist.description.trim().take(MAX_PLAYLIST_DESCRIPTION_LENGTH)
        val clampedTracks = sharedPlaylist.tracks.take(MAX_PLAYLIST_TRACKS)
        val now = System.currentTimeMillis()
        val entity = UserPlaylistEntity(
            playlistId = UUID.randomUUID().toString(),
            userId = userId,
            name = trimmedName,
            description = trimmedDescription,
            tracksJson = clampedTracks.toSnapshotJson(json),
            updatedAt = now,
        )
        val pendingKey = pendingPlaylistKey(userId, entity.playlistId)
        executeLockedWithRollback(
            writeOptimistic = {
                pendingLocalPlaylistIds.add(pendingKey)
                libraryDao.upsertPlaylist(entity)
                entity.toDomain()
            },
            remoteCall = { playlist ->
                remoteDataSource.upsertPlaylist(userId, playlist.withoutLocalDeviceTracks(), now)
                pendingLocalPlaylistIds.remove(pendingKey)
            },
            rollback = {
                pendingLocalPlaylistIds.remove(pendingKey)
                libraryDao.deletePlaylist(userId, entity.playlistId)
            },
        )
    }

    override suspend fun toggleLike(userId: String, track: Track): Result<Boolean> =
        writeMutex.withLock {
            val previousEntity = libraryDao.getLikedTrack(userId, track.id)
            val newLikedState = previousEntity == null
            val now = System.currentTimeMillis()
            executeLockedWithRollback(
                writeOptimistic = {
                    if (newLikedState) {
                        libraryDao.upsertLikedTrack(
                            LikedTrackEntity(
                                userId = userId,
                                trackId = track.id,
                                trackSnapshotJson = track.toSnapshotJson(json),
                                likedAt = now,
                            ),
                        )
                    } else {
                        libraryDao.deleteLikedTrack(userId, track.id)
                    }
                    newLikedState
                },
                remoteCall = { liked ->
                    if (!track.isLocalDeviceTrack) {
                        remoteDataSource.setTrackLiked(userId, track, liked, now)
                    }
                },
                rollback = {
                    if (previousEntity != null) {
                        libraryDao.upsertLikedTrack(previousEntity)
                    } else {
                        libraryDao.deleteLikedTrack(userId, track.id)
                    }
                },
            )
        }

    override suspend fun ensureTrackLiked(userId: String, track: Track): Result<Boolean> =
        writeMutex.withLock {
            val previousEntity = libraryDao.getLikedTrack(userId, track.id)
            if (previousEntity != null) {
                return@withLock Result.success(false)
            }
            val now = System.currentTimeMillis()
            executeLockedWithRollback(
                writeOptimistic = {
                    libraryDao.upsertLikedTrack(
                        LikedTrackEntity(
                            userId = userId,
                            trackId = track.id,
                            trackSnapshotJson = track.toSnapshotJson(json),
                            likedAt = now,
                        ),
                    )
                    true
                },
                remoteCall = {
                    if (!track.isLocalDeviceTrack) {
                        remoteDataSource.setTrackLiked(userId, track, true, now)
                    }
                },
                rollback = {
                    libraryDao.deleteLikedTrack(userId, track.id)
                },
            )
        }

    override suspend fun createPlaylist(
        userId: String,
        name: String,
        description: String,
    ): Result<Playlist> {
        val trimmedName = name.trim().take(MAX_PLAYLIST_NAME_LENGTH)
        if (trimmedName.isEmpty()) {
            return Result.failure(
                AppError.UnknownError(IllegalArgumentException("Playlist name cannot be blank")),
            )
        }
        return writeMutex.withLock {
            val now = System.currentTimeMillis()
            val entity = UserPlaylistEntity(
                playlistId = UUID.randomUUID().toString(),
                userId = userId,
                name = trimmedName,
                description = description.trim().take(MAX_PLAYLIST_DESCRIPTION_LENGTH),
                tracksJson = emptyList<Track>().toSnapshotJson(json),
                updatedAt = now,
            )
            val pendingKey = pendingPlaylistKey(userId, entity.playlistId)
            executeLockedWithRollback(
                writeOptimistic = {
                    pendingLocalPlaylistIds.add(pendingKey)
                    libraryDao.upsertPlaylist(entity)
                    entity.toDomain()
                },
                remoteCall = { playlist ->
                    remoteDataSource.upsertPlaylist(userId, playlist, now)
                    pendingLocalPlaylistIds.remove(pendingKey)
                },
                rollback = {
                    pendingLocalPlaylistIds.remove(pendingKey)
                    libraryDao.deletePlaylist(userId, entity.playlistId)
                },
            )
        }
    }

    override suspend fun renamePlaylist(
        userId: String,
        playlistId: String,
        newName: String,
    ): Result<Unit> {
        val trimmedName = newName.trim().take(MAX_PLAYLIST_NAME_LENGTH)
        if (trimmedName.isEmpty()) {
            return Result.failure(
                AppError.UnknownError(IllegalArgumentException("Playlist name cannot be blank")),
            )
        }
        return writeMutex.withLock {
            val previous = libraryDao.observePlaylist(userId, playlistId).first()
                ?: return@withLock Result.failure(
                    AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found")),
                )
            val now = System.currentTimeMillis()
            val updated = previous.copy(name = trimmedName, updatedAt = now)
            val pendingKey = pendingPlaylistKey(userId, playlistId)
            val wasPending = pendingKey in pendingLocalPlaylistIds
            executeLockedWithRollback(
                writeOptimistic = {
                    pendingLocalPlaylistIds.add(pendingKey)
                    libraryDao.upsertPlaylist(updated)
                },
                remoteCall = {
                    remoteDataSource.upsertPlaylist(userId, updated.toDomain().withoutLocalDeviceTracks(), now)
                    pendingLocalPlaylistIds.remove(pendingKey)
                },
                rollback = {
                    if (!wasPending) {
                        pendingLocalPlaylistIds.remove(pendingKey)
                    }
                    libraryDao.upsertPlaylist(previous)
                },
            )
        }
    }

    override suspend fun deletePlaylist(userId: String, playlistId: String): Result<Unit> =
        writeMutex.withLock {
            val previous = libraryDao.observePlaylist(userId, playlistId).first()
            val pendingKey = pendingPlaylistKey(userId, playlistId)
            val wasPending = pendingKey in pendingLocalPlaylistIds
            executeLockedWithRollback(
                writeOptimistic = {
                    pendingLocalPlaylistIds.remove(pendingKey)
                    libraryDao.deletePlaylist(userId, playlistId)
                },
                remoteCall = {
                    remoteDataSource.deletePlaylist(userId, playlistId)
                },
                rollback = {
                    if (wasPending) {
                        pendingLocalPlaylistIds.add(pendingKey)
                    }
                    if (previous != null) {
                        libraryDao.upsertPlaylist(previous)
                    }
                },
            )
        }

    override suspend fun addTrackToPlaylist(
        userId: String,
        playlistId: String,
        track: Track,
    ): Result<Unit> = writeMutex.withLock {
        val previous = libraryDao.observePlaylist(userId, playlistId).first()
            ?: return@withLock Result.failure(
                AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found")),
            )
        val currentTracks = runCatching { previous.tracksJson.toTrackList(json) }.getOrDefault(emptyList())
        if (currentTracks.any { it.id == track.id }) {
            return@withLock Result.success(Unit)
        }
        if (currentTracks.size >= MAX_PLAYLIST_TRACKS) {
            return@withLock Result.failure(
                AppError.UnknownError(
                    IllegalStateException(PLAYLIST_TRACK_LIMIT_ERROR_MESSAGE),
                ),
            )
        }
        val now = System.currentTimeMillis()
        val updated = previous.copy(
            tracksJson = (currentTracks + track).toSnapshotJson(json),
            updatedAt = now,
        )
        val pendingKey = pendingPlaylistKey(userId, playlistId)
        val wasPending = pendingKey in pendingLocalPlaylistIds
        executeLockedWithRollback(
            writeOptimistic = {
                pendingLocalPlaylistIds.add(pendingKey)
                libraryDao.upsertPlaylist(updated)
            },
            remoteCall = {
                remoteDataSource.upsertPlaylist(userId, updated.toDomain().withoutLocalDeviceTracks(), now)
                pendingLocalPlaylistIds.remove(pendingKey)
            },
            rollback = {
                if (!wasPending) {
                    pendingLocalPlaylistIds.remove(pendingKey)
                }
                libraryDao.upsertPlaylist(previous)
            },
        )
    }

    override suspend fun removeTrackFromPlaylist(
        userId: String,
        playlistId: String,
        trackId: String,
    ): Result<Unit> = writeMutex.withLock {
        val previous = libraryDao.observePlaylist(userId, playlistId).first()
            ?: return@withLock Result.failure(
                AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found")),
            )
        val currentTracks = runCatching { previous.tracksJson.toTrackList(json) }.getOrDefault(emptyList())
        val updatedTracks = currentTracks.filterNot { it.id == trackId }
        if (updatedTracks.size == currentTracks.size) {
            return@withLock Result.success(Unit)
        }
        val now = System.currentTimeMillis()
        val updated = previous.copy(
            tracksJson = updatedTracks.toSnapshotJson(json),
            updatedAt = now,
        )
        val pendingKey = pendingPlaylistKey(userId, playlistId)
        val wasPending = pendingKey in pendingLocalPlaylistIds
        executeLockedWithRollback(
            writeOptimistic = {
                pendingLocalPlaylistIds.add(pendingKey)
                libraryDao.upsertPlaylist(updated)
            },
            remoteCall = {
                remoteDataSource.upsertPlaylist(userId, updated.toDomain().withoutLocalDeviceTracks(), now)
                pendingLocalPlaylistIds.remove(pendingKey)
            },
            rollback = {
                if (!wasPending) {
                    pendingLocalPlaylistIds.remove(pendingKey)
                }
                libraryDao.upsertPlaylist(previous)
            },
        )
    }

    override suspend fun reorderPlaylistTracks(
        userId: String,
        playlistId: String,
        fromIndex: Int,
        toIndex: Int,
    ): Result<Unit> = writeMutex.withLock {
        val previous = libraryDao.observePlaylist(userId, playlistId).first()
            ?: return@withLock Result.failure(
                AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found")),
            )
        val currentTracks = runCatching { previous.tracksJson.toTrackList(json) }.getOrDefault(emptyList())
        if (fromIndex !in currentTracks.indices || toIndex !in currentTracks.indices || fromIndex == toIndex) {
            return@withLock Result.success(Unit)
        }
        val reordered = currentTracks.toMutableList().apply {
            val moved = removeAt(fromIndex)
            add(toIndex, moved)
        }
        val now = System.currentTimeMillis()
        val updated = previous.copy(
            tracksJson = reordered.toSnapshotJson(json),
            updatedAt = now,
        )
        val pendingKey = pendingPlaylistKey(userId, playlistId)
        val wasPending = pendingKey in pendingLocalPlaylistIds
        executeLockedWithRollback(
            writeOptimistic = {
                pendingLocalPlaylistIds.add(pendingKey)
                libraryDao.upsertPlaylist(updated)
            },
            remoteCall = {
                remoteDataSource.upsertPlaylist(userId, updated.toDomain().withoutLocalDeviceTracks(), now)
                pendingLocalPlaylistIds.remove(pendingKey)
            },
            rollback = {
                if (!wasPending) {
                    pendingLocalPlaylistIds.remove(pendingKey)
                }
                libraryDao.upsertPlaylist(previous)
            },
        )
    }

    override suspend fun recordHistory(userId: String, track: Track) {
        libraryDao.recordHistoryAndTrim(
            entity = HistoryEntity(
                userId = userId,
                trackId = track.id,
                trackSnapshotJson = track.toSnapshotJson(json),
                playedAt = System.currentTimeMillis(),
            ),
            maxRows = MAX_HISTORY_ROWS,
        )
    }

    override fun observeTrackAffinities(userId: String): Flow<List<TrackAffinity>> =
        libraryDao.observeTrackAffinities(userId).map { rows ->
            rows.mapNotNull { entity -> entity.toDomainOrNull() }
        }

    override fun observeAllTrackAffinities(userId: String): Flow<List<TrackAffinity>> =
        libraryDao.observeAllTrackAffinities(userId).map { rows ->
            rows.mapNotNull { entity -> entity.toDomainOrNull() }
        }

    override suspend fun recordTrackOutcome(
        userId: String,
        track: Track,
        playedDurationMs: Long,
        isPositivePlay: Boolean,
        isEarlySkip: Boolean,
    ) {
        if (!isPositivePlay && !isEarlySkip) return
        val now = System.currentTimeMillis()
        val artistKey = track.artistName.lowercase(Locale.ROOT)
            .replace(Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        val attributedMs = if (isPositivePlay) playedDurationMs.coerceAtLeast(0L) else 0L
        val bucket = TimeOfDayRecommender().bucketForTimestamp(now)
        libraryDao.recordAffinitySignal(
            userId = userId,
            trackId = track.id,
            artistKey = artistKey,
            trackSnapshotJson = track.toSnapshotJson(json),
            isPositivePlay = isPositivePlay,
            isEarlySkip = isEarlySkip,
            playedDurationMs = playedDurationMs,
            timestampMs = now,
            morningDeltaMs = if (bucket == TimeOfDayBucket.MORNING) attributedMs else 0L,
            afternoonDeltaMs = if (bucket == TimeOfDayBucket.AFTERNOON) attributedMs else 0L,
            eveningDeltaMs = if (bucket == TimeOfDayBucket.EVENING) attributedMs else 0L,
            lateNightDeltaMs = if (bucket == TimeOfDayBucket.LATE_NIGHT) attributedMs else 0L,
        )
        val updatedLocal = libraryDao.getTrackAffinity(userId, track.id) ?: return
        if (track.isLocalDeviceTrack) return
        runNonCancellingCatching {
            remoteDataSource.upsertAffinity(
                userId = userId,
                affinity = RemoteTrackAffinity(
                    track = track,
                    positivePlayCount = updatedLocal.positivePlayCount,
                    earlySkipCount = updatedLocal.earlySkipCount,
                    totalListenMs = updatedLocal.totalListenMs,
                    lastPlayedAt = updatedLocal.lastPlayedAt,
                    morningListenMs = updatedLocal.morningListenMs,
                    afternoonListenMs = updatedLocal.afternoonListenMs,
                    eveningListenMs = updatedLocal.eveningListenMs,
                    lateNightListenMs = updatedLocal.lateNightListenMs,
                ),
            )
        }
    }

    override suspend fun saveRemotePlaybackSession(
        userId: String,
        session: RemotePlaybackSession,
    ) {
        if (session.track.isLocalDeviceTrack) return
        runNonCancellingCatching {
            remoteDataSource.saveRemotePlaybackSession(userId, session)
        }.onFailure { throwable ->
            Log.w(TAG, "Cross-device playback session save failed", throwable)
        }
    }

    override suspend fun fetchRemotePlaybackSession(userId: String): RemotePlaybackSession? =
        runNonCancellingCatching {
            remoteDataSource.fetchRemotePlaybackSession(userId)
        }.onFailure { throwable ->
            Log.w(TAG, "Cross-device playback session fetch failed", throwable)
        }.getOrNull()

    override suspend fun getPersistedQueue(userId: String): List<Track> {
        if (userId.isBlank()) return emptyList()
        return runNonCancellingCatching {
            libraryDao.getPersistedQueue(userId).mapNotNull { entity ->
                runCatching { entity.trackSnapshotJson.toTrack(json) }.getOrNull()
            }
        }.getOrDefault(emptyList())
    }

    override suspend fun replacePersistedQueue(userId: String, items: List<Track>) {
        if (userId.isBlank()) return
        val now = System.currentTimeMillis()
        val entities = items.take(MAX_PERSISTED_QUEUE_SIZE).mapIndexed { index, track ->
            PersistedQueueItemEntity(
                userId = userId,
                position = index,
                trackId = track.id,
                trackSnapshotJson = track.toSnapshotJson(json),
                updatedAt = now,
            )
        }
        runNonCancellingCatching {
            libraryDao.replacePersistedQueue(userId, entities)
        }
    }

    override suspend fun clearPersistedQueue(userId: String) {
        if (userId.isBlank()) return
        runNonCancellingCatching { libraryDao.clearPersistedQueue(userId) }
    }

    override fun observeFollowedArtists(userId: String): Flow<List<FollowedArtist>> {
        if (userId.isBlank()) return flowOf(emptyList())
        return libraryDao.observeFollowedArtists(userId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun observeIsArtistFollowed(userId: String, artistName: String): Flow<Boolean> {
        if (userId.isBlank()) return flowOf(false)
        val artistKey = DomainTextNormalizer.normalizeArtist(artistName)
        if (artistKey.isEmpty()) return flowOf(false)
        return libraryDao.observeIsArtistFollowed(userId, artistKey)
    }

    override suspend fun toggleFollowArtist(
        userId: String,
        artistName: String,
        channelId: String?,
        avatarUrl: String?,
    ): Result<Boolean> {
        if (userId.isBlank()) {
            return Result.failure(
                AppError.UnknownError(IllegalArgumentException("User ID cannot be blank")),
            )
        }
        val trimmedName = artistName.trim()
        val artistKey = DomainTextNormalizer.normalizeArtist(trimmedName)
        if (artistKey.isEmpty()) {
            return Result.failure(
                AppError.UnknownError(IllegalArgumentException("Artist name cannot be blank")),
            )
        }
        return writeMutex.withLock {
            try {
                val alreadyFollowed = libraryDao.isArtistFollowed(userId, artistKey)
                if (alreadyFollowed) {
                    libraryDao.deleteFollowedArtist(userId, artistKey)
                    Result.success(false)
                } else {
                    libraryDao.upsertFollowedArtist(
                        FollowedArtistEntity(
                            userId = userId,
                            artistKey = artistKey,
                            artistName = trimmedName,
                            channelId = channelId?.trim()?.takeIf { it.isNotEmpty() },
                            avatarUrl = avatarUrl?.trim()?.takeIf { it.isNotEmpty() },
                            followedAt = System.currentTimeMillis(),
                        ),
                    )
                    Result.success(true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(mapError(t))
            }
        }
    }

    override suspend fun unfollowArtist(userId: String, artistKey: String): Result<Unit> {
        if (userId.isBlank()) return Result.success(Unit)
        val normalizedKey = DomainTextNormalizer.normalizeArtist(artistKey)
        if (normalizedKey.isEmpty()) return Result.success(Unit)
        return writeMutex.withLock {
            try {
                libraryDao.deleteFollowedArtist(userId, normalizedKey)
                Result.success(Unit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(mapError(t))
            }
        }
    }

    override suspend fun syncFromRemote(userId: String): Result<Unit> {
        val likedReady = CompletableDeferred<Unit>()
        val playlistsReady = CompletableDeferred<Unit>()
        val affinitiesReady = CompletableDeferred<Unit>()
        val generation: Long

        syncMutex.withLock {
            syncJob?.cancelAndJoin()
            generation = syncGeneration.incrementAndGet()
            syncJob = applicationScope.launch {
                launch {
                    collectStreamIntoRoom(
                        flow = remoteDataSource.observeLikedTracks(userId),
                        readySignal = likedReady,
                    ) { items ->
                        projectLikedTracks(userId, items, generation)
                    }
                }
                launch {
                    collectStreamIntoRoom(
                        flow = remoteDataSource.observePlaylistsWithTimestamps(userId),
                        readySignal = playlistsReady,
                    ) { items ->
                        projectPlaylists(userId, items, generation)
                    }
                }
                launch {
                    syncAffinitiesStream(userId, generation, affinitiesReady)
                }
            }
        }

        return try {
            awaitAll(likedReady, playlistsReady, affinitiesReady)
            Result.success(Unit)
        } catch (ce: CancellationException) {
            currentCoroutineContext().ensureActive()
            Result.failure(AppError.UnknownError(ce))
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun detachRemoteListeners() {
        syncMutex.withLock {
            syncGeneration.incrementAndGet()
            syncJob?.cancelAndJoin()
            syncJob = null
            pendingLocalPlaylistIds.clear()
        }
    }

    private suspend fun <T> collectStreamIntoRoom(
        flow: Flow<T>,
        readySignal: CompletableDeferred<Unit>,
        project: suspend (T) -> Unit,
    ) {
        try {
            flow.collect { item ->
                project(item)
                if (!readySignal.isCompleted) {
                    readySignal.complete(Unit)
                }
            }
            if (!readySignal.isCompleted) {
                readySignal.complete(Unit)
            }
        } catch (ce: CancellationException) {
            readySignal.cancel(ce)
            throw ce
        } catch (t: Throwable) {
            if (!readySignal.isCompleted) {
                readySignal.completeExceptionally(t)
            } else {
                Log.w(TAG, "Firestore sync stream failed after initial sync", t)
            }
        }
    }

    private suspend fun projectLikedTracks(
        userId: String,
        items: List<Pair<Track, Long>>,
        expectedGeneration: Long,
    ) {
        writeMutex.withLock {
            if (syncGeneration.get() != expectedGeneration) return
            val entities = items.map { (track, likedAt) ->
                LikedTrackEntity(
                    userId = userId,
                    trackId = track.id,
                    trackSnapshotJson = track.toSnapshotJson(json),
                    likedAt = likedAt,
                )
            }
            libraryDao.replaceLikedTracksForUser(userId, entities)
        }
    }

    private suspend fun projectPlaylists(
        userId: String,
        playlists: List<Pair<Playlist, Long>>,
        expectedGeneration: Long,
    ) {
        val localPlaylistsToPush = mutableListOf<Pair<Playlist, Long>>()
        writeMutex.withLock {
            if (syncGeneration.get() != expectedGeneration) return
            val existingById = libraryDao.getPlaylistsSnapshot(userId).associateBy { it.playlistId }
            val userPrefix = "$userId:"
            val pendingIds = synchronized(pendingLocalPlaylistIds) {
                pendingLocalPlaylistIds.mapNotNull { key ->
                    if (key.startsWith(userPrefix)) key.removePrefix(userPrefix) else null
                }.toSet()
            }
            val baseTime = System.currentTimeMillis()
            val remoteIds = HashSet<String>(playlists.size)
            val entities = playlists.mapIndexed { index, (playlist, remoteUpdatedAt) ->
                remoteIds += playlist.id
                val existing = existingById[playlist.id]
                val existingTracks = existing
                    ?.let { row ->
                        runCatching { row.tracksJson.toTrackList(json) }.getOrDefault(emptyList())
                    }
                    .orEmpty()
                val resolvedUpdatedAt = if (remoteUpdatedAt > 0L) remoteUpdatedAt else baseTime - index

                if (existing != null && (existing.updatedAt > resolvedUpdatedAt || playlist.id in pendingIds)) {
                    // Local offline edit is pending remote ACK or strictly newer than the incoming remote snapshot:
                    // preserve local edits instead of overwriting with stale cloud state.
                    localPlaylistsToPush += existing.toDomain().withoutLocalDeviceTracks() to existing.updatedAt
                    existing
                } else {
                    val localOnlyTracks = existingTracks.filter { it.isLocalDeviceTrack }
                    val mergedTracks = if (localOnlyTracks.isEmpty()) {
                        playlist.tracks
                    } else {
                        (playlist.tracks + localOnlyTracks).distinctBy { it.id }
                    }
                    UserPlaylistEntity(
                        playlistId = playlist.id,
                        userId = userId,
                        name = playlist.name,
                        description = playlist.description,
                        tracksJson = mergedTracks.toSnapshotJson(json),
                        updatedAt = resolvedUpdatedAt,
                    )
                }
            }.toMutableList()

            existingById.forEach { (playlistId, existing) ->
                if (playlistId !in remoteIds && playlistId in pendingIds) {
                    entities += existing
                    localPlaylistsToPush += existing.toDomain().withoutLocalDeviceTracks() to existing.updatedAt
                }
            }

            libraryDao.replacePlaylistsForUser(userId, entities)
        }
        localPlaylistsToPush.forEach { (playlist, updatedAt) ->
            if (syncGeneration.get() != expectedGeneration) return
            try {
                remoteDataSource.upsertPlaylist(userId, playlist, updatedAt)
                pendingLocalPlaylistIds.remove(pendingPlaylistKey(userId, playlist.id))
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep playlist ID pending so subsequent remote snapshots preserve it and retry.
            }
        }
    }

    private suspend fun syncAffinitiesStream(
        userId: String,
        expectedGeneration: Long,
        readySignal: CompletableDeferred<Unit>,
    ) {
        var didBackfillLocal = false
        try {
            remoteDataSource.observeAffinities(userId).collect { remoteItems ->
                writeMutex.withLock {
                    if (syncGeneration.get() != expectedGeneration) return@withLock
                    val entities = remoteItems.map { remote ->
                        TrackAffinityEntity(
                            userId = userId,
                            trackId = remote.track.id,
                            artistKey = remote.track.artistName.lowercase(Locale.ROOT)
                                .replace(Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE), "")
                                .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
                                .trim(),
                            trackSnapshotJson = remote.track.toSnapshotJson(json),
                            positivePlayCount = remote.positivePlayCount,
                            earlySkipCount = remote.earlySkipCount,
                            totalListenMs = remote.totalListenMs,
                            lastPlayedAt = remote.lastPlayedAt,
                            morningListenMs = remote.morningListenMs,
                            afternoonListenMs = remote.afternoonListenMs,
                            eveningListenMs = remote.eveningListenMs,
                            lateNightListenMs = remote.lateNightListenMs,
                        )
                    }
                    libraryDao.mergeRemoteAffinities(userId, entities)
                }

                if (!didBackfillLocal) {
                    didBackfillLocal = true
                    backfillLocalAffinitiesToRemote(userId, remoteItems, expectedGeneration)
                }
                if (!readySignal.isCompleted) {
                    readySignal.complete(Unit)
                }
            }
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            Log.w(TAG, "Cloud taste affinity sync failed", throwable)
        } finally {
            if (!readySignal.isCompleted) {
                readySignal.complete(Unit)
            }
        }
    }

    private suspend fun backfillLocalAffinitiesToRemote(
        userId: String,
        remoteItems: List<RemoteTrackAffinity>,
        expectedGeneration: Long,
    ) {
        val remoteMap = remoteItems.associateBy { it.track.id }
        val localRows = runNonCancellingCatching { libraryDao.observeAllTrackAffinities(userId).first() }
            .getOrDefault(emptyList())
        val pendingBatch = buildList {
            for (local in localRows) {
                if (syncGeneration.get() != expectedGeneration) return
                val remote = remoteMap[local.trackId]
                val localAhead = remote == null ||
                    local.positivePlayCount > remote.positivePlayCount ||
                    local.earlySkipCount > remote.earlySkipCount ||
                    local.totalListenMs > remote.totalListenMs ||
                    local.lastPlayedAt > remote.lastPlayedAt ||
                    local.morningListenMs > remote.morningListenMs ||
                    local.afternoonListenMs > remote.afternoonListenMs ||
                    local.eveningListenMs > remote.eveningListenMs ||
                    local.lateNightListenMs > remote.lateNightListenMs
                if (!localAhead) continue
                val track = runCatching { local.trackSnapshotJson.toTrack(json) }.getOrNull() ?: continue
                if (track.isLocalDeviceTrack) continue
                add(
                    RemoteTrackAffinity(
                        track = track,
                        positivePlayCount = maxOf(local.positivePlayCount, remote?.positivePlayCount ?: 0),
                        earlySkipCount = maxOf(local.earlySkipCount, remote?.earlySkipCount ?: 0),
                        totalListenMs = maxOf(local.totalListenMs, remote?.totalListenMs ?: 0L),
                        lastPlayedAt = maxOf(local.lastPlayedAt, remote?.lastPlayedAt ?: 0L),
                        morningListenMs = maxOf(local.morningListenMs, remote?.morningListenMs ?: 0L),
                        afternoonListenMs = maxOf(local.afternoonListenMs, remote?.afternoonListenMs ?: 0L),
                        eveningListenMs = maxOf(local.eveningListenMs, remote?.eveningListenMs ?: 0L),
                        lateNightListenMs = maxOf(local.lateNightListenMs, remote?.lateNightListenMs ?: 0L),
                    ),
                )
            }
        }
        if (pendingBatch.isEmpty() || syncGeneration.get() != expectedGeneration) return
        runNonCancellingCatching {
            remoteDataSource.upsertAffinitiesBatch(
                userId = userId,
                affinities = pendingBatch,
            )
        }
    }

    private suspend inline fun <T> executeLockedWithRollback(
        crossinline writeOptimistic: suspend () -> T,
        crossinline remoteCall: suspend (T) -> Unit,
        crossinline rollback: suspend () -> Unit,
    ): Result<T> {
        return try {
            val resultValue = writeOptimistic()
            try {
                remoteCall(resultValue)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (!isOfflineOrTransient(t)) {
                    rollback()
                    return Result.failure(mapError(t))
                }
            }
            Result.success(resultValue)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    private fun isOfflineOrTransient(throwable: Throwable): Boolean {
        return when (throwable) {
            is IOException,
            is FirebaseNetworkException,
            is AppError.NetworkError,
            -> true
            is FirebaseFirestoreException -> throwable.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                throwable.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
            else -> false
        }
    }

    private fun mapError(throwable: Throwable): AppError {
        return when (throwable) {
            is AppError -> throwable
            is IOException, is FirebaseNetworkException -> AppError.NetworkError(throwable)
            is FirebaseFirestoreException -> {
                if (throwable.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                    throwable.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
                ) {
                    AppError.NetworkError(throwable)
                } else {
                    AppError.UnknownError(throwable)
                }
            }
            else -> AppError.UnknownError(throwable)
        }
    }

    private fun UserPlaylistEntity.toDomain(): Playlist {
        val tracks = runCatching { tracksJson.toTrackList(json) }.getOrDefault(emptyList())
        val artworkUrl = tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl
        return Playlist(
            id = playlistId,
            name = name,
            description = description,
            artworkUrl = artworkUrl,
            source = PlaylistSource.USER_LIBRARY,
            tracks = tracks,
            trackCount = tracks.size,
        )
    }

    private fun Playlist.withoutLocalDeviceTracks(): Playlist {
        val cloudTracks = tracks.filterNot { it.isLocalDeviceTrack }
        if (cloudTracks.size == tracks.size) return this
        return copy(
            tracks = cloudTracks,
            trackCount = cloudTracks.size,
            artworkUrl = artworkUrl?.takeIf { !it.startsWith("content://") }
                ?: cloudTracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl,
        )
    }

    private fun FollowedArtistEntity.toDomain(): FollowedArtist = FollowedArtist(
        artistKey = artistKey,
        artistName = artistName,
        channelId = channelId,
        avatarUrl = avatarUrl,
        followedAt = followedAt,
    )

    private fun TrackAffinityEntity.toDomainOrNull(): TrackAffinity? {
        val track = runCatching { trackSnapshotJson.toTrack(json) }.getOrNull() ?: return null
        return TrackAffinity(
            track = track,
            positivePlayCount = positivePlayCount,
            earlySkipCount = earlySkipCount,
            totalListenMs = totalListenMs,
            lastPlayedAt = lastPlayedAt,
            morningListenMs = morningListenMs,
            afternoonListenMs = afternoonListenMs,
            eveningListenMs = eveningListenMs,
            lateNightListenMs = lateNightListenMs,
        )
    }

    companion object {
        private const val TAG = "LibraryRepositoryImpl"
        private const val MAX_HISTORY_ROWS = 500
        private const val MAX_PERSISTED_QUEUE_SIZE = 150
        private const val MAX_PLAYLIST_NAME_LENGTH = 120
        private const val MAX_PLAYLIST_DESCRIPTION_LENGTH = 500
        const val MAX_PLAYLIST_TRACKS = 300
        const val PLAYLIST_TRACK_LIMIT_ERROR_MESSAGE = "Playlist sudah mencapai batas maksimal 300 lagu."
    }
}
