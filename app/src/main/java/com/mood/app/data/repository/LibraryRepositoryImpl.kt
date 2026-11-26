package com.mood.app.data.repository

import com.google.firebase.firestore.FirebaseFirestoreException
import com.mood.app.data.local.db.HistoryEntity
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.LikedTrackEntity
import com.mood.app.data.local.db.UserPlaylistEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.local.db.toTrack
import com.mood.app.data.local.db.toTrackList
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.PlaylistSource
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.LibraryRepository
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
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

    private val syncMutex = Mutex()
    private var syncJob: Job? = null
    private var syncGeneration: Long = 0L

    override fun observeLikedTracks(userId: String): Flow<List<Track>> =
        libraryDao.observeLikedTracks(userId).map { entities ->
            entities.map { it.trackSnapshotJson.toTrack(json) }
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
            entities.map { it.trackSnapshotJson.toTrack(json) }
        }

    override suspend fun toggleLike(userId: String, track: Track): Result<Boolean> {
        return try {
            val currentlyLiked = libraryDao.isTrackLiked(userId, track.id)
            val newLikedState = !currentlyLiked
            val now = System.currentTimeMillis()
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
            runRemoteMutation {
                remoteDataSource.setTrackLiked(userId, track, newLikedState, now)
            }
            Result.success(newLikedState)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun createPlaylist(
        userId: String,
        name: String,
        description: String,
    ): Result<Playlist> {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return Result.failure(
                AppError.UnknownError(IllegalArgumentException("Playlist name cannot be blank")),
            )
        }
        return try {
            val now = System.currentTimeMillis()
            val entity = UserPlaylistEntity(
                playlistId = UUID.randomUUID().toString(),
                userId = userId,
                name = trimmedName,
                description = description.trim(),
                tracksJson = emptyList<Track>().toSnapshotJson(json),
                updatedAt = now,
            )
            libraryDao.upsertPlaylist(entity)
            val playlist = entity.toDomain()
            runRemoteMutation {
                remoteDataSource.upsertPlaylist(userId, playlist, now)
            }
            Result.success(playlist)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun renamePlaylist(
        userId: String,
        playlistId: String,
        newName: String,
    ): Result<Unit> {
        val trimmedName = newName.trim()
        if (trimmedName.isEmpty()) {
            return Result.failure(
                AppError.UnknownError(IllegalArgumentException("Playlist name cannot be blank")),
            )
        }
        return try {
            val existing = libraryDao.observePlaylist(userId, playlistId).first()
                ?: return Result.failure(
                    AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found")),
                )
            val now = System.currentTimeMillis()
            val updated = existing.copy(name = trimmedName, updatedAt = now)
            libraryDao.upsertPlaylist(updated)
            runRemoteMutation {
                remoteDataSource.upsertPlaylist(userId, updated.toDomain(), now)
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun deletePlaylist(userId: String, playlistId: String): Result<Unit> {
        return try {
            libraryDao.deletePlaylist(userId, playlistId)
            runRemoteMutation {
                remoteDataSource.deletePlaylist(userId, playlistId)
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun addTrackToPlaylist(
        userId: String,
        playlistId: String,
        track: Track,
    ): Result<Unit> {
        return try {
            val existing = libraryDao.observePlaylist(userId, playlistId).first()
                ?: return Result.failure(
                    AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found")),
                )
            val currentTracks = existing.tracksJson.toTrackList(json)
            if (currentTracks.any { it.id == track.id }) {
                return Result.success(Unit)
            }
            val now = System.currentTimeMillis()
            val updatedTracks = currentTracks + track
            val updated = existing.copy(
                tracksJson = updatedTracks.toSnapshotJson(json),
                updatedAt = now,
            )
            libraryDao.upsertPlaylist(updated)
            runRemoteMutation {
                remoteDataSource.upsertPlaylist(userId, updated.toDomain(), now)
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun removeTrackFromPlaylist(
        userId: String,
        playlistId: String,
        trackId: String,
    ): Result<Unit> {
        return try {
            val existing = libraryDao.observePlaylist(userId, playlistId).first()
                ?: return Result.failure(
                    AppError.UnknownError(NoSuchElementException("Playlist $playlistId not found")),
                )
            val currentTracks = existing.tracksJson.toTrackList(json)
            val updatedTracks = currentTracks.filterNot { it.id == trackId }
            if (updatedTracks.size == currentTracks.size) {
                return Result.success(Unit)
            }
            val now = System.currentTimeMillis()
            val updated = existing.copy(
                tracksJson = updatedTracks.toSnapshotJson(json),
                updatedAt = now,
            )
            libraryDao.upsertPlaylist(updated)
            runRemoteMutation {
                remoteDataSource.upsertPlaylist(userId, updated.toDomain(), now)
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun recordHistory(userId: String, track: Track) {
        libraryDao.upsertHistory(
            HistoryEntity(
                userId = userId,
                trackId = track.id,
                trackSnapshotJson = track.toSnapshotJson(json),
                playedAt = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun syncFromRemote(userId: String): Result<Unit> {
        val generation = syncMutex.withLock {
            syncJob?.cancelAndJoin()
            syncJob = null
            ++syncGeneration
        }
        return try {
            val (likedItems, playlists) = coroutineScope {
                val likedDeferred = async { remoteDataSource.observeLikedTracks(userId).first() }
                val playlistsDeferred = async { remoteDataSource.observePlaylists(userId).first() }
                likedDeferred.await() to playlistsDeferred.await()
            }

            projectLikedTracks(userId, likedItems)
            projectPlaylists(userId, playlists)

            syncMutex.withLock {
                if (syncGeneration == generation) {
                    syncJob = applicationScope.launch {
                        launch {
                            remoteDataSource.observeLikedTracks(userId)
                                .drop(1)
                                .catch { throwable ->
                                    if (throwable is CancellationException) throw throwable
                                }
                                .collect { items -> projectLikedTracks(userId, items) }
                        }
                        launch {
                            remoteDataSource.observePlaylists(userId)
                                .drop(1)
                                .catch { throwable ->
                                    if (throwable is CancellationException) throw throwable
                                }
                                .collect { items -> projectPlaylists(userId, items) }
                        }
                    }
                }
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(mapError(t))
        }
    }

    override suspend fun detachRemoteListeners() {
        syncMutex.withLock {
            syncGeneration++
            syncJob?.cancelAndJoin()
            syncJob = null
        }
    }

    private suspend fun projectLikedTracks(userId: String, items: List<Pair<Track, Long>>) {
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

    private suspend fun projectPlaylists(userId: String, playlists: List<Playlist>) {
        val baseTime = System.currentTimeMillis()
        val entities = playlists.mapIndexed { index, playlist ->
            UserPlaylistEntity(
                playlistId = playlist.id,
                userId = userId,
                name = playlist.name,
                description = playlist.description,
                tracksJson = playlist.tracks.toSnapshotJson(json),
                updatedAt = baseTime - index,
            )
        }
        libraryDao.replacePlaylistsForUser(userId, entities)
    }

    private suspend inline fun runRemoteMutation(crossinline block: suspend () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (!isOfflineOrTransient(t)) {
                throw t
            }
        }
    }

    private fun isOfflineOrTransient(throwable: Throwable): Boolean {
        return when (throwable) {
            is IOException -> true
            is AppError.NetworkError -> true
            is FirebaseFirestoreException -> throwable.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                throwable.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
            else -> false
        }
    }

    private fun mapError(throwable: Throwable): AppError {
        return when (throwable) {
            is AppError -> throwable
            is IOException -> AppError.NetworkError(throwable)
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
        val tracks = tracksJson.toTrackList(json)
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
}
