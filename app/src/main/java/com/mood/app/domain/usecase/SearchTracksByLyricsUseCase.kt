package com.mood.app.domain.usecase

import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.LyricSearchMatch
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.repository.MusicRepository
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 3-stage lyric-to-song search orchestrator:
 * 1. Instant local Room cached lyrics lookup (SQLite LIKE with explicit backslash escaping).
 * 2. Remote YouTube Music / YouTube lyric search with Official-First resolution.
 * 3. Parallel LRCLIB + Room snippet confirmation on the top 4 unconfirmed Official candidates.
 */
class SearchTracksByLyricsUseCase @Inject constructor(
    private val musicRepository: MusicRepository,
    private val lrcLibClient: LrcLibClient,
    private val lyricsDao: LyricsDao,
) {

    suspend operator fun invoke(
        rawQuery: String,
        cachedTracksById: Map<String, Track> = emptyMap(),
        limit: Int = DEFAULT_LIMIT,
    ): Result<List<LyricSearchMatch>> {
        val cleaned = LyricSnippetMatcher.cleanLyricQuery(rawQuery)
        if (cleaned.isBlank()) return Result.success(emptyList())
        val safeLimit = limit.coerceAtLeast(1)

        // Stage 1: Instant local Room cached lyrics lookup
        val escapedLower = LyricSnippetMatcher.escapeSqlLike(cleaned.lowercase(Locale.ROOT))
        val localCachedEntities = runCatching {
            lyricsDao.searchByLyricSnippet(
                escapedLowerQuery = escapedLower,
                limit = LOCAL_CACHE_LIMIT,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyList())

        val cachedEntityByTrackId = HashMap<String, CachedLyricsEntity>(localCachedEntities.size)
        val stage1ConfirmedTracks = ArrayList<Track>()
        val confirmedSnippetsByTrackId = ConcurrentHashMap<String, String>()

        for (entity in localCachedEntities) {
            cachedEntityByTrackId[entity.trackId] = entity
            val track = cachedTracksById[entity.trackId] ?: continue
            val snippet = LyricSnippetMatcher.findMatchingSnippet(
                query = cleaned,
                plainLyrics = entity.plainLyrics,
                syncedLrc = entity.syncedLrc,
            )
            if (snippet != null) {
                stage1ConfirmedTracks.add(track)
                confirmedSnippetsByTrackId[track.id] = snippet
            }
        }

        // Stage 2: Remote lyric search (expand Indonesian colloquialisms for higher YouTube recall)
        val remoteQuery = LyricSnippetMatcher.expandIndonesianLyricSearchQuery(cleaned)
            .ifBlank { cleaned }
        val remoteResult = musicRepository.searchTracksByLyrics(
            lyricSnippet = remoteQuery,
            limit = safeLimit,
        )
        if (remoteResult.isFailure && stage1ConfirmedTracks.isEmpty()) {
            return Result.failure(
                remoteResult.exceptionOrNull() ?: IllegalStateException("Lyric search failed"),
            )
        }
        val remoteTracks = remoteResult.getOrDefault(emptyList())

        // Merge Stage 1 + Stage 2 deduplicating by core song title (preferring Official, then confirmed).
        val mergedCandidates = deduplicateCandidates(
            tracks = stage1ConfirmedTracks + remoteTracks,
            confirmedTrackIds = confirmedSnippetsByTrackId.keys,
        )
        if (mergedCandidates.isEmpty()) {
            return Result.success(emptyList())
        }

        // Stage 3: Parallel LRCLIB snippet confirmation on top 4 unconfirmed Official candidates.
        val candidatesToConfirm = mergedCandidates
            .filter { it.isOfficialMusic && !confirmedSnippetsByTrackId.containsKey(it.id) }
            .take(MAX_LRCLIB_CONFIRMATION_CANDIDATES)

        if (candidatesToConfirm.isNotEmpty()) {
            withTimeoutOrNull(LRCLIB_CONFIRMATION_TIMEOUT_MS) {
                coroutineScope {
                    candidatesToConfirm.map { candidate ->
                        async {
                            val cached = cachedEntityByTrackId[candidate.id]
                                ?: runCatching { lyricsDao.getLyrics(candidate.id) }
                                    .onFailure { if (it is CancellationException) throw it }
                                    .getOrNull()

                            val (plain, synced) = if (
                                cached != null &&
                                (!cached.plainLyrics.isNullOrBlank() || !cached.syncedLrc.isNullOrBlank())
                            ) {
                                cached.plainLyrics to cached.syncedLrc
                            } else {
                                val remoteLyrics = runCatching { lrcLibClient.fetchLyrics(candidate) }
                                    .onFailure { if (it is CancellationException) throw it }
                                    .getOrNull()
                                if (remoteLyrics != null && !remoteLyrics.isInstrumental) {
                                    remoteLyrics.plainLyrics to remoteLyrics.syncedLrc
                                } else {
                                    null to null
                                }
                            }

                            val snippet = LyricSnippetMatcher.findMatchingSnippet(
                                query = cleaned,
                                plainLyrics = plain,
                                syncedLrc = synced,
                            )
                            if (snippet != null) {
                                confirmedSnippetsByTrackId[candidate.id] = snippet
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        val matches = mergedCandidates.map { track ->
            val snippet = confirmedSnippetsByTrackId[track.id]
            LyricSearchMatch(
                track = track,
                matchedSnippet = snippet,
                isConfirmedByLyrics = snippet != null,
            )
        }

        val ranked = matches.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<LyricSearchMatch>> { it.value.isConfirmedByLyrics }
                    .thenByDescending { it.value.track.isOfficialMusic }
                    .thenByDescending { it.value.track.channelTrustTier.priorityRank }
                    .thenBy { it.index },
            )
            .map { it.value }
            .take(safeLimit)

        return Result.success(ranked)
    }

    private fun deduplicateCandidates(
        tracks: List<Track>,
        confirmedTrackIds: Set<String>,
    ): List<Track> {
        val chosen = ArrayList<Track>(tracks.size)
        val indexByCoreKey = HashMap<String, Int>(tracks.size)
        val seenIds = HashSet<String>(tracks.size)

        for (track in tracks) {
            if (!seenIds.add(track.id)) continue
            val coreKey = coreDedupKey(track)
            val existingIndex = indexByCoreKey[coreKey]
            if (existingIndex == null) {
                indexByCoreKey[coreKey] = chosen.size
                chosen.add(track)
            } else {
                val existing = chosen[existingIndex]
                val incomingBetter = isPreferredCandidate(
                    incoming = track,
                    existing = existing,
                    confirmedTrackIds = confirmedTrackIds,
                )
                if (incomingBetter) {
                    chosen[existingIndex] = track
                }
            }
        }
        return chosen
    }

    private fun isPreferredCandidate(
        incoming: Track,
        existing: Track,
        confirmedTrackIds: Set<String>,
    ): Boolean {
        if (incoming.isOfficialMusic != existing.isOfficialMusic) {
            return incoming.isOfficialMusic
        }
        if (incoming.channelTrustTier.priorityRank != existing.channelTrustTier.priorityRank) {
            return incoming.channelTrustTier.priorityRank > existing.channelTrustTier.priorityRank
        }
        val incomingConfirmed = incoming.id in confirmedTrackIds
        val existingConfirmed = existing.id in confirmedTrackIds
        return incomingConfirmed && !existingConfirmed
    }

    private fun coreDedupKey(track: Track): String {
        val core = CoreSongTitleDeduplicator.extractCoreSongTitle(track)
        return CoreSongTitleDeduplicator.compactCoreKey(core).ifBlank { track.id }
    }

    private companion object {
        const val DEFAULT_LIMIT = 20
        const val LOCAL_CACHE_LIMIT = 8
        const val MAX_LRCLIB_CONFIRMATION_CANDIDATES = 4
        const val LRCLIB_CONFIRMATION_TIMEOUT_MS = 2_000L
    }
}
