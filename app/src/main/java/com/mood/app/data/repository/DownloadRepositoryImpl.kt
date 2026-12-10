package com.mood.app.data.repository

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.UserDownloadEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.domain.model.ActiveDownloadItem
import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackUrlSanitizer
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.media.download.DownloadCommandDispatcher
import com.mood.app.media.download.DownloadTracker
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Multi-account ref-counted [DownloadRepository] backed by Room [DownloadOwnershipDao]
 * and Media3 [DownloadTracker] / [DownloadCommandDispatcher].
 */
@OptIn(UnstableApi::class)
@Singleton
class DownloadRepositoryImpl @Inject constructor(
    private val downloadOwnershipDao: DownloadOwnershipDao,
    private val downloadTracker: DownloadTracker,
    private val commandDispatcher: DownloadCommandDispatcher,
    private val json: Json,
) : DownloadRepository {

    private val mutationMutex = Mutex()

    override fun observeDownloadStates(userId: String): Flow<Map<String, DownloadState>> =
        downloadTracker.observeDownloadsForUser(userId)

    override fun observeDownloadedTracks(userId: String): Flow<List<Track>> =
        downloadTracker.observeDownloadedTracks(userId)

    override fun observeActiveDownloads(userId: String): Flow<List<ActiveDownloadItem>> =
        downloadTracker.observeActiveDownloads(userId)

    override fun observeDownloadedSizes(userId: String): Flow<Map<String, Long>> =
        downloadTracker.observeDownloadedSizes(userId)

    /**
     * Returns `true` only when [DownloadTracker] verifies `Download.STATE_COMPLETED` in Media3's
     * download index (never relying on partial 1-byte stream cache checks).
     */
    fun isTrackDownloaded(trackId: String): Boolean =
        downloadTracker.isTrackDownloaded(trackId)

    override suspend fun enqueueDownload(userId: String, track: Track): Result<Unit> {
        if (userId.isBlank()) {
            return Result.failure(AppError.NotAuthenticated)
        }
        val downloadUrl = track.downloadUrl
        if (track.isLocalDeviceTrack ||
            !track.isDownloadAllowed ||
            !TrackUrlSanitizer.isSafeRemoteHttpsUrl(downloadUrl)
        ) {
            return Result.failure(AppError.DownloadNotAllowed)
        }
        val safeUrl = downloadUrl!!.trim()

        return mutationMutex.withLock {
            val existingEntity = try {
                downloadOwnershipDao.getUserDownload(userId, track.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return@withLock Result.failure(AppError.UnknownError(e))
            }

            try {
                downloadOwnershipDao.upsertUserDownload(
                    UserDownloadEntity(
                        userId = userId,
                        trackId = track.id,
                        trackSnapshotJson = track.toSnapshotJson(json),
                        createdAt = System.currentTimeMillis(),
                    ),
                )
                val request = DownloadRequest.Builder(track.id, Uri.parse(safeUrl))
                    .setCustomCacheKey(track.id)
                    .build()
                commandDispatcher.enqueueDownload(request)
                Result.success(Unit)
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    runCatching {
                        if (existingEntity != null) {
                            downloadOwnershipDao.upsertUserDownload(existingEntity)
                        } else {
                            downloadOwnershipDao.deleteUserDownload(userId, track.id)
                        }
                    }
                }
                if (e is CancellationException) {
                    throw e
                }
                Result.failure(AppError.UnknownError(e))
            }
        }
    }

    override suspend fun removeDownload(userId: String, trackId: String): Result<Unit> {
        if (userId.isBlank()) {
            return Result.failure(AppError.NotAuthenticated)
        }
        if (trackId.isBlank()) {
            return Result.success(Unit)
        }

        return mutationMutex.withLock {
            try {
                downloadOwnershipDao.deleteUserDownload(userId, trackId)
                val remainingOwners = downloadOwnershipDao.countOwnersForTrack(trackId)
                if (remainingOwners == 0) {
                    commandDispatcher.removeDownload(trackId)
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(AppError.UnknownError(e))
            }
        }
    }
}
