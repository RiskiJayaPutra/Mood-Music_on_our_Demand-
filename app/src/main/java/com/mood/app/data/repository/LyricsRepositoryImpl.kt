package com.mood.app.data.repository

import android.content.Context
import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.local.media.MediaStoreLocalAudioRepository
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackLyrics
import com.mood.app.domain.repository.LyricsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Cache-first [LyricsRepository] backed by local `.lrc` sidecar files for device audio,
 * Room [LyricsDao] for offline display, and [LrcLibClient] for synchronized LRC / plain lyrics lookup.
 */
@Singleton
class LyricsRepositoryImpl internal constructor(
    private val lyricsDao: LyricsDao,
    private val lrcLibClient: LrcLibClient,
    private val nowMs: () -> Long,
    private val localLrcReader: suspend (Track) -> String? = { null },
) : LyricsRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        lyricsDao: LyricsDao,
        lrcLibClient: LrcLibClient,
    ) : this(
        lyricsDao = lyricsDao,
        lrcLibClient = lrcLibClient,
        nowMs = System::currentTimeMillis,
        localLrcReader = { track -> MediaStoreLocalAudioRepository.findSidecarLrcText(context, track) },
    )

    constructor(
        lyricsDao: LyricsDao,
        lrcLibClient: LrcLibClient,
    ) : this(
        lyricsDao = lyricsDao,
        lrcLibClient = lrcLibClient,
        nowMs = System::currentTimeMillis,
    )

    override fun observeLyrics(track: Track): Flow<LyricsState> = flow {
        // 1. Local device tracks check sibling `.lrc` sidecar first before touching cache/network.
        if (track.isLocalDeviceTrack) {
            val sidecarRaw = runCatching { localLrcReader(track) }.getOrNull()?.takeIf { it.isNotBlank() }
            if (sidecarRaw != null) {
                val synced = LrcParser.parseSyncedLyrics(sidecarRaw)
                val plain = if (synced.isEmpty()) sidecarRaw.trim() else null
                val localLyrics = TrackLyrics(
                    trackId = track.id,
                    syncedLines = synced,
                    plainLyrics = plain,
                    isInstrumental = false,
                )
                if (localLyrics.syncedLines.isNotEmpty() || !localLyrics.plainLyrics.isNullOrBlank()) {
                    emit(LyricsState.Available(localLyrics))
                    return@flow
                }
            }
        }

        val now = nowMs()
        val cached = runCatching { lyricsDao.getLyrics(track.id) }.getOrNull()
        val cachedDomain = cached?.let { entity ->
            TrackLyrics(
                trackId = entity.trackId,
                syncedLines = LrcParser.parseSyncedLyrics(entity.syncedLrc),
                plainLyrics = entity.plainLyrics?.takeIf { it.isNotBlank() },
                isInstrumental = entity.isInstrumental,
            )
        }?.takeIf { it.isInstrumental || it.syncedLines.isNotEmpty() || !it.plainLyrics.isNullOrBlank() }

        val isCacheFresh = cached != null &&
            cached.fetchedAt > 0L &&
            (now - cached.fetchedAt) in 0L..LYRICS_CACHE_TTL_MS

        if (cachedDomain != null && isCacheFresh) {
            emit(LyricsState.Available(cachedDomain))
            return@flow
        }

        if (cachedDomain != null) {
            // Serve stale cache immediately so offline users keep lyrics, then refresh in background.
            emit(LyricsState.Available(cachedDomain))
        } else {
            emit(LyricsState.Loading)
        }

        try {
            val remote = lrcLibClient.fetchLyrics(track)
            if (remote == null) {
                if (cachedDomain == null) {
                    emit(LyricsState.Unavailable)
                }
                return@flow
            }
            val domain = remote.toDomain(track.id)
            if (!domain.isInstrumental && domain.syncedLines.isEmpty() && domain.plainLyrics.isNullOrBlank()) {
                if (cachedDomain == null) {
                    emit(LyricsState.Unavailable)
                }
                return@flow
            }
            emit(LyricsState.Available(domain))
            runCatching {
                val writeNow = nowMs()
                lyricsDao.upsertLyrics(
                    CachedLyricsEntity(
                        trackId = track.id,
                        syncedLrc = remote.syncedLrc,
                        plainLyrics = remote.plainLyrics,
                        isInstrumental = remote.isInstrumental,
                        fetchedAt = writeNow,
                    ),
                )
                lyricsDao.deleteExpiredLyrics(writeNow - LYRICS_CACHE_TTL_MS)
                lyricsDao.trimLyrics(MAX_CACHED_LYRICS_ROWS)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (cachedDomain == null) {
                emit(LyricsState.Error("Gagal memuat lirik. Periksa koneksi internet."))
            }
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        internal const val LYRICS_CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        internal const val MAX_CACHED_LYRICS_ROWS = 200
    }
}
