package com.mood.app.data.repository

import android.content.Context
import com.mood.app.data.local.db.CachedLyricTranslationEntity
import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.local.media.MediaStoreLocalAudioRepository
import com.mood.app.data.remote.cloud.CloudSharedLyricTranslationRequest
import com.mood.app.data.remote.cloud.MoodCloudApiClient
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.remote.lyrics.LyricTranslationClient
import com.mood.app.data.remote.runNonCancellingCatching
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.model.CachedLyricText
import com.mood.app.domain.model.LyricTranslationResult
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackLyrics
import com.mood.app.domain.repository.LyricsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Cache-first [LyricsRepository] backed by local `.lrc` sidecar files for device audio,
 * Room [LyricsDao] for offline display, a 24-hour in-memory negative cache for unavailable tracks,
 * and [LrcLibClient] for synchronized LRC / plain lyrics lookup.
 */
@Singleton
class LyricsRepositoryImpl internal constructor(
    private val lyricsDao: LyricsDao,
    private val lrcLibClient: LrcLibClient,
    private val nowMs: () -> Long,
    private val localLrcReader: suspend (Track) -> String? = { null },
    private val lyricTranslationClient: LyricTranslationClient? = null,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val cloudApiClient: MoodCloudApiClient? = null,
) : LyricsRepository {

    private val negativeCache = ConcurrentHashMap<String, Long>()

    @Inject
    constructor(
        @ApplicationContext context: Context,
        lyricsDao: LyricsDao,
        lrcLibClient: LrcLibClient,
        lyricTranslationClient: LyricTranslationClient,
        json: Json,
        cloudApiClient: MoodCloudApiClient,
    ) : this(
        lyricsDao = lyricsDao,
        lrcLibClient = lrcLibClient,
        nowMs = System::currentTimeMillis,
        localLrcReader = { track -> MediaStoreLocalAudioRepository.findSidecarLrcText(context, track) },
        lyricTranslationClient = lyricTranslationClient,
        json = json,
        cloudApiClient = cloudApiClient,
    )

    constructor(
        lyricsDao: LyricsDao,
        lrcLibClient: LrcLibClient,
    ) : this(
        lyricsDao = lyricsDao,
        lrcLibClient = lrcLibClient,
        nowMs = System::currentTimeMillis,
    )

    /**
     * Clears any 24-hour negative-cache entry for [trackId] (called on explicit retry/force refresh).
     */
    fun clearNegativeCache(trackId: String) {
        negativeCache.remove(trackId)
    }

    /**
     * Clears all negative-cache entries.
     */
    fun clearAllNegativeCache() {
        negativeCache.clear()
    }

    override suspend fun searchCachedLyricsBySnippet(
        escapedLowerQuery: String,
        limit: Int,
    ): List<CachedLyricText> = withContext(Dispatchers.IO) {
        runNonCancellingCatching {
            lyricsDao.searchByLyricSnippet(
                escapedLowerQuery = escapedLowerQuery,
                limit = limit,
            ).map { entity ->
                CachedLyricText(
                    trackId = entity.trackId,
                    plainLyrics = entity.plainLyrics,
                    syncedLrc = entity.syncedLrc,
                    isInstrumental = entity.isInstrumental,
                )
            }
        }.getOrDefault(emptyList())
    }

    override suspend fun getOrFetchRawLyrics(track: Track): CachedLyricText? = withContext(Dispatchers.IO) {
        val now = nowMs()
        val cached = runNonCancellingCatching { lyricsDao.getLyrics(track.id) }.getOrNull()
        if (cached != null &&
            (cached.isInstrumental || !cached.plainLyrics.isNullOrBlank() || !cached.syncedLrc.isNullOrBlank())
        ) {
            return@withContext CachedLyricText(
                trackId = cached.trackId,
                plainLyrics = cached.plainLyrics,
                syncedLrc = cached.syncedLrc,
                isInstrumental = cached.isInstrumental,
            )
        }

        val missedAt = negativeCache[track.id]
        if (missedAt != null) {
            if ((now - missedAt) in 0L..NEGATIVE_CACHE_TTL_MS) {
                return@withContext null
            } else {
                negativeCache.remove(track.id, missedAt)
            }
        }

        val remote = try {
            lrcLibClient.fetchLyrics(track)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return@withContext null
        }

        if (remote == null ||
            (!remote.isInstrumental && remote.syncedLrc.isNullOrBlank() && remote.plainLyrics.isNullOrBlank())
        ) {
            recordNegativeCache(track.id, nowMs())
            return@withContext null
        }

        negativeCache.remove(track.id)
        runNonCancellingCatching {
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

        CachedLyricText(
            trackId = track.id,
            plainLyrics = remote.plainLyrics,
            syncedLrc = remote.syncedLrc,
            isInstrumental = remote.isInstrumental,
        )
    }

    override fun observeLyrics(track: Track): Flow<LyricsState> =
        observeLyrics(track = track, forceRefresh = false)

    fun observeLyrics(track: Track, forceRefresh: Boolean): Flow<LyricsState> = flow {
        if (forceRefresh) {
            negativeCache.remove(track.id)
        }

        // 1. Local device tracks check sibling `.lrc` sidecar first before touching cache/network.
        if (track.isLocalDeviceTrack) {
            val sidecarRaw = runNonCancellingCatching { localLrcReader(track) }.getOrNull()?.takeIf { it.isNotBlank() }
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
                    negativeCache.remove(track.id)
                    emit(LyricsState.Available(localLyrics))
                    return@flow
                }
            }
        }

        val now = nowMs()
        val cached = runNonCancellingCatching { lyricsDao.getLyrics(track.id) }.getOrNull()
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

        if (cachedDomain != null && isCacheFresh && !forceRefresh) {
            emit(LyricsState.Available(cachedDomain))
            return@flow
        }

        // Check 24-hour negative cache before hitting lrclib.net on replays.
        if (cachedDomain == null && !forceRefresh) {
            val missedAt = negativeCache[track.id]
            if (missedAt != null) {
                if ((now - missedAt) in 0L..NEGATIVE_CACHE_TTL_MS) {
                    emit(LyricsState.Unavailable)
                    return@flow
                } else {
                    negativeCache.remove(track.id, missedAt)
                }
            }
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
                    recordNegativeCache(track.id, nowMs())
                    emit(LyricsState.Unavailable)
                }
                return@flow
            }
            val domain = remote.toDomain(track.id)
            if (!domain.isInstrumental && domain.syncedLines.isEmpty() && domain.plainLyrics.isNullOrBlank()) {
                if (cachedDomain == null) {
                    recordNegativeCache(track.id, nowMs())
                    emit(LyricsState.Unavailable)
                }
                return@flow
            }
            negativeCache.remove(track.id)
            emit(LyricsState.Available(domain))
            runNonCancellingCatching {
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

    override suspend fun getOrFetchTranslation(
        trackId: String,
        lines: List<String>,
        targetLang: String,
    ): Result<LyricTranslationResult> = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) {
            return@withContext Result.success(
                LyricTranslationResult(
                    trackId = trackId,
                    sourceLang = targetLang,
                    targetLang = targetLang,
                    translatedLines = emptyList(),
                    romanizedLines = emptyList(),
                ),
            )
        }

        val listSerializer = ListSerializer(String.serializer())
        val cached = runNonCancellingCatching { lyricsDao.getTranslation(trackId, targetLang) }.getOrNull()
        val now = nowMs()
        if (cached != null && (now - cached.fetchedAt) in 0L..LYRICS_CACHE_TTL_MS) {
            val cachedTranslated = runCatching {
                json.decodeFromString(listSerializer, cached.translatedLinesJson)
            }.getOrNull()
            val cachedRomanized = runCatching {
                json.decodeFromString(listSerializer, cached.romanizedLinesJson)
            }.getOrNull()
            if (cachedTranslated != null && cachedRomanized != null &&
                cachedTranslated.size == lines.size && cachedRomanized.size == lines.size
            ) {
                return@withContext Result.success(
                    LyricTranslationResult(
                        trackId = trackId,
                        sourceLang = cached.sourceLang,
                        targetLang = cached.targetLang,
                        translatedLines = cachedTranslated,
                        romanizedLines = cachedRomanized,
                    ),
                )
            }
        }

        // Step 2: Check shared MOOD Cloud lyric translation cache before hitting Google Translate.
        val cloud = cloudApiClient?.takeIf { it.isEnabled }
        if (cloud != null) {
            val shared = runNonCancellingCatching {
                cloud.fetchSharedLyricTranslation(trackId = trackId, targetLang = targetLang)
            }.getOrNull()
            if (shared != null &&
                shared.translatedLines.size == lines.size &&
                (shared.romanizedLines.isEmpty() || shared.romanizedLines.size == lines.size)
            ) {
                val alignedRomanized = if (shared.romanizedLines.size == lines.size) {
                    shared.romanizedLines
                } else {
                    List(lines.size) { "" }
                }
                val fromCloud = LyricTranslationResult(
                    trackId = trackId,
                    sourceLang = shared.sourceLang.ifBlank { "auto" },
                    targetLang = shared.targetLang.ifBlank { targetLang },
                    translatedLines = shared.translatedLines,
                    romanizedLines = alignedRomanized,
                )
                runNonCancellingCatching {
                    lyricsDao.upsertTranslation(
                        CachedLyricTranslationEntity(
                            trackId = trackId,
                            targetLang = fromCloud.targetLang,
                            sourceLang = fromCloud.sourceLang,
                            translatedLinesJson = json.encodeToString(listSerializer, fromCloud.translatedLines),
                            romanizedLinesJson = json.encodeToString(listSerializer, fromCloud.romanizedLines),
                            fetchedAt = nowMs(),
                        ),
                    )
                    lyricsDao.trimTranslations(MAX_CACHED_LYRICS_ROWS)
                }
                return@withContext Result.success(fromCloud)
            }
        }

        val client = lyricTranslationClient
            ?: return@withContext Result.failure(IllegalStateException("Layanan terjemahan belum tersedia"))

        val remoteResult = client.translateLines(
            trackId = trackId,
            lines = lines,
            targetLang = targetLang,
        )
        remoteResult.onSuccess { fetched ->
            runNonCancellingCatching {
                lyricsDao.upsertTranslation(
                    CachedLyricTranslationEntity(
                        trackId = trackId,
                        targetLang = fetched.targetLang,
                        sourceLang = fetched.sourceLang,
                        translatedLinesJson = json.encodeToString(listSerializer, fetched.translatedLines),
                        romanizedLinesJson = json.encodeToString(listSerializer, fetched.romanizedLines),
                        fetchedAt = nowMs(),
                    ),
                )
                lyricsDao.trimTranslations(MAX_CACHED_LYRICS_ROWS)
            }
            if (cloud != null && fetched.translatedLines.isNotEmpty()) {
                runNonCancellingCatching {
                    cloud.publishSharedLyricTranslation(
                        trackId = trackId,
                        payload = CloudSharedLyricTranslationRequest(
                            targetLang = fetched.targetLang,
                            sourceLang = fetched.sourceLang,
                            translatedLines = fetched.translatedLines,
                            romanizedLines = fetched.romanizedLines,
                        ),
                    )
                }
            }
        }
        remoteResult
    }

    private fun recordNegativeCache(trackId: String, timestampMs: Long) {
        if (negativeCache.size >= MAX_NEGATIVE_CACHE_ENTRIES) {
            val cutoff = timestampMs - NEGATIVE_CACHE_TTL_MS
            negativeCache.entries.removeIf { it.value < cutoff }
            if (negativeCache.size >= MAX_NEGATIVE_CACHE_ENTRIES) {
                negativeCache.clear()
            }
        }
        negativeCache[trackId] = timestampMs
    }

    companion object {
        internal const val LYRICS_CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        internal const val NEGATIVE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        internal const val MAX_CACHED_LYRICS_ROWS = 200
        internal const val MAX_NEGATIVE_CACHE_ENTRIES = 500
    }
}
