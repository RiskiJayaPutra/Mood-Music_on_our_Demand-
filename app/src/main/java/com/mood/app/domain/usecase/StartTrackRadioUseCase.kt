package com.mood.app.domain.usecase

import com.mood.app.domain.model.AppError
import com.mood.app.domain.model.Track
import com.mood.app.domain.policy.TrackVisibilityPolicy
import com.mood.app.domain.recommendation.MoodMixerEngine
import com.mood.app.domain.recommendation.RecommendationContext
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.recommendation.TrackContextExtractor
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull

/**
 * Seeds and starts an anti-duplicate, artist-spaced MOOD Radio session from any [seedTrack].
 */
class StartTrackRadioUseCase(
    private val musicRepository: MusicRepository,
    private val authRepository: AuthRepository,
    private val libraryRepository: LibraryRepository,
    private val playerRepository: PlayerRepository,
    private val recommender: SpotifyStyleTrackRecommender = SpotifyStyleTrackRecommender(),
) {

    suspend operator fun invoke(
        seedTrack: Track,
        radioSize: Int = DEFAULT_RADIO_SIZE,
    ): Result<Int> {
        val uid = authRepository.currentUser.value?.uid
        val likedTracks = if (uid != null) {
            runCatchingCancellable { libraryRepository.observeLikedTracks(uid).firstOrNull().orEmpty() }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val historyTracks = if (uid != null) {
            runCatchingCancellable { libraryRepository.observeHistory(uid).firstOrNull().orEmpty() }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val affinities = if (uid != null) {
            runCatchingCancellable { libraryRepository.observeAllTrackAffinities(uid).firstOrNull().orEmpty() }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val localLibraryFallback = (likedTracks + historyTracks + affinities.map { it.track })
            .filterNot { it.id == seedTrack.id }
            .distinctBy { it.id }

        val rawCandidatesResult = fetchRadioCandidates(
            seedTrack = seedTrack,
            radioSize = radioSize,
            localLibraryFallback = localLibraryFallback,
        )
        val rawCandidates = rawCandidatesResult.getOrElse { error ->
            if (error is CancellationException) throw error
            return Result.failure(error)
        }

        val likedIds = likedTracks.map { it.id }.toSet()
        val eligibleCandidates = TrackVisibilityPolicy.filterAndRankForDiscovery(
            tracks = rawCandidates,
            likedTrackIds = likedIds,
            deduplicateByCoreTitle = false,
        )

        val ranked = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seedTrack,
                queueTracks = listOf(seedTrack),
                likedTracks = likedTracks,
                historyTracks = historyTracks,
                persistedAffinities = affinities,
                limit = radioSize,
                diversityTemperature = SpotifyStyleTrackRecommender.DEFAULT_LIVE_TEMPERATURE,
                strictNonOfficialLikedOnly = true,
            ),
            candidates = eligibleCandidates,
        )

        val spaced = MoodMixerEngine.enforceArtistSpacing(
            candidates = ranked.filterNot { it.id == seedTrack.id },
            initialPreviousArtist = seedTrack.artistName,
            limit = radioSize,
        )
        if (spaced.isEmpty()) {
            return Result.failure(
                AppError.UnknownError(
                    IllegalStateException("Tidak ditemukan lagu yang cocok untuk MOOD Radio."),
                ),
            )
        }

        val finalQueue = listOf(seedTrack) + spaced
        playerRepository.playQueue(tracks = finalQueue, startIndex = 0)
        return Result.success(finalQueue.size)
    }

    private suspend fun fetchRadioCandidates(
        seedTrack: Track,
        radioSize: Int,
        localLibraryFallback: List<Track>,
    ): Result<List<Track>> {
        val fetchLimit = (radioSize * 2).coerceAtLeast(24)
        if (seedTrack.isLocalDeviceTrack) {
            val query = "${seedTrack.title} ${seedTrack.artistName}".trim()
            val remoteSearch = if (query.isNotBlank()) {
                runCatchingCancellable {
                    musicRepository.searchTracks(
                        query = query,
                        mood = null,
                        page = 0,
                        pageSize = fetchLimit,
                    )
                }.getOrElse { Result.failure(it) }
            } else {
                Result.success(emptyList())
            }
            val remoteTracks = remoteSearch.getOrNull().orEmpty()
            if (remoteTracks.isNotEmpty()) {
                return Result.success(remoteTracks)
            }
            if (localLibraryFallback.isNotEmpty()) {
                return Result.success(localLibraryFallback)
            }
            return remoteSearch
        }
        val related = musicRepository.getRelatedTracks(seedTrack, limit = fetchLimit)
        val relatedList = related.getOrNull().orEmpty()
        if (relatedList.size >= 4) {
            return Result.success(relatedList)
        }
        val contextualQuery = TrackContextExtractor.buildContextualDiscoveryQuery(seedTrack)
            .ifBlank { seedTrack.artistName.ifBlank { seedTrack.title } }
        val fallbackSearch = musicRepository.searchTracks(
            query = contextualQuery,
            mood = null,
            page = 0,
            pageSize = fetchLimit,
        )
        return fallbackSearch.map { extra -> (relatedList + extra).distinctBy { it.id } }
            .recoverCatching { err ->
                if (err is CancellationException) throw err
                if (relatedList.isNotEmpty()) relatedList else throw err
            }
    }

    private suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    companion object {
        const val DEFAULT_RADIO_SIZE = 15
    }
}
