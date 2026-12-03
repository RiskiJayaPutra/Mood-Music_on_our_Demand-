package com.mood.app.data.repository

import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackLyrics
import com.mood.app.domain.repository.LyricsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Cache-first [LyricsRepository] backed by Room [LyricsDao] for offline display and
 * [LrcLibClient] for synchronized LRC / plain lyrics lookup.
 */
@Singleton
class LyricsRepositoryImpl @Inject constructor(
    private val lyricsDao: LyricsDao,
    private val lrcLibClient: LrcLibClient,
) : LyricsRepository {

    override fun observeLyrics(track: Track): Flow<LyricsState> = flow {
        val cached = runCatching { lyricsDao.getLyrics(track.id) }.getOrNull()
        val cachedDomain = cached?.let { entity ->
            TrackLyrics(
                trackId = entity.trackId,
                syncedLines = LrcParser.parseSyncedLyrics(entity.syncedLrc),
                plainLyrics = entity.plainLyrics?.takeIf { it.isNotBlank() },
                isInstrumental = entity.isInstrumental,
            )
        }?.takeIf { it.isInstrumental || it.syncedLines.isNotEmpty() || !it.plainLyrics.isNullOrBlank() }

        if (cachedDomain != null) {
            emit(LyricsState.Available(cachedDomain))
            return@flow
        }

        emit(LyricsState.Loading)
        try {
            val remote = lrcLibClient.fetchLyrics(track)
            if (remote == null) {
                emit(LyricsState.Unavailable)
                return@flow
            }
            val domain = remote.toDomain(track.id)
            if (!domain.isInstrumental && domain.syncedLines.isEmpty() && domain.plainLyrics.isNullOrBlank()) {
                emit(LyricsState.Unavailable)
                return@flow
            }
            emit(LyricsState.Available(domain))
            runCatching {
                lyricsDao.upsertLyrics(
                    CachedLyricsEntity(
                        trackId = track.id,
                        syncedLrc = remote.syncedLrc,
                        plainLyrics = remote.plainLyrics,
                        isInstrumental = remote.isInstrumental,
                        fetchedAt = System.currentTimeMillis(),
                    ),
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emit(LyricsState.Error("Gagal memuat lirik. Periksa koneksi internet."))
        }
    }.flowOn(Dispatchers.IO)
}

