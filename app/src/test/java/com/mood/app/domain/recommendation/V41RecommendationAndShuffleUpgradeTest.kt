package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.StartTrackRadioUseCase
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V41RecommendationAndShuffleUpgradeTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String = "",
        releaseYear: Int? = null,
        durationSec: Int = 215,
        trustTier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumId = "alb-$id",
        albumName = album,
        durationSec = durationSec,
        artworkUrl = "https://img.mood.test/$id.jpg",
        streamUrl = "https://stream.mood.test/$id.m4a",
        downloadUrl = null,
        isDownloadAllowed = true,
        releaseYear = releaseYear,
        channelTrustTier = trustTier,
    )

    @Test
    fun englishSadSeed_generatesEnglishDiscoveryQueryWithoutIndonesianLeakAndPenalizesIndonesianCandidate() {
        val englishSadSeed = track(
            id = "en-seed",
            title = "Drivers License",
            artist = "Olivia Rodrigo",
            releaseYear = 2021,
        )
        val indonesianCandidate = track(
            id = "id-cand",
            title = "Takut",
            artist = "Idgitaf",
            releaseYear = 2021,
        )

        val seedCtx = TrackContextExtractor.extract(englishSadSeed)
        val idCtx = TrackContextExtractor.extract(indonesianCandidate)
        val query = TrackContextExtractor.buildContextualDiscoveryQuery(englishSadSeed, seedCtx)

        assertEquals(LanguageCluster.ENGLISH_WESTERN, seedCtx.language)
        assertEquals(VibeTag.SAD_GALAU, seedCtx.primaryVibe)
        assertEquals(LanguageCluster.INDONESIAN, idCtx.language)

        assertFalse("English discovery query must not leak Indonesian 'galau': $query", query.contains("galau", ignoreCase = true))
        assertFalse("English discovery query must not leak Indonesian 'lagu': $query", query.contains("lagu", ignoreCase = true))
        assertFalse("English discovery query must not leak Indonesian 'akustik': $query", query.contains("akustik", ignoreCase = true))
        assertTrue("English sad query should contain English mood hint: $query", query.contains("sad", ignoreCase = true))

        val crossLangAffinity = TrackContextExtractor.languageAffinityScore(seedCtx.language, idCtx.language)
        assertTrue(
            "Cross-language penalty between English and Indonesian must be <= -2.5, was $crossLangAffinity",
            crossLangAffinity <= -2.5,
        )
        assertEquals(
            crossLangAffinity,
            TrackContextExtractor.computeLanguageAffinity(seedCtx.language, idCtx.language),
            0.0001,
        )
    }

    @Test
    fun languageDetection_distinguishesJapaneseKoreanMandarinAndModernIndonesian() {
        val jpKanji = track(id = "jp-1", title = "白日 - Hakujitsu", artist = "King Gnu")
        val jpRomanized = track(id = "jp-2", title = "Idol", artist = "YOASOBI")
        val krRomanized = track(id = "kr-1", title = "Super Shy", artist = "NewJeans")
        val idModern = track(id = "id-1", title = "Takut", artist = "Idgitaf")
        val idBand = track(id = "id-2", title = "Anything You Want", artist = "Reality Club")
        val zhHan = track(id = "zh-1", title = "稻香", artist = "周杰伦")
        val zhRomanized = track(id = "zh-2", title = "Mojito", artist = "Jay Chou")

        assertEquals(LanguageCluster.JAPANESE, TrackContextExtractor.extract(jpKanji).language)
        assertEquals(LanguageCluster.JAPANESE, TrackContextExtractor.extract(jpRomanized).language)
        assertEquals(LanguageCluster.KOREAN, TrackContextExtractor.extract(krRomanized).language)
        assertEquals(LanguageCluster.INDONESIAN, TrackContextExtractor.extract(idModern).language)
        assertEquals(LanguageCluster.INDONESIAN, TrackContextExtractor.extract(idBand).language)
        assertEquals(LanguageCluster.MANDARIN, TrackContextExtractor.extract(zhHan).language)
        assertEquals(LanguageCluster.MANDARIN, TrackContextExtractor.extract(zhRomanized).language)
    }

    @Test
    fun recommender_ranksDirectRelatedAboveEarlierContextualSearchAndAppliesTieredFastSkipPenalties() {
        val recommender = SpotifyStyleTrackRecommender()
        val seed = track(
            id = "seed-en",
            title = "Drivers License",
            artist = "Olivia Rodrigo",
            releaseYear = 2021,
        )
        val contextualFirst = track(
            id = "ctx-first",
            title = "Heartbreak Memories",
            artist = "Western Artist A",
            releaseYear = 2021,
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )
        val directRelatedSecond = track(
            id = "rel-second",
            title = "Broken Heart Tears",
            artist = "Western Artist B",
            releaseYear = 2021,
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )
        val blockedById = track(
            id = "blocked-id",
            title = "Lonely Tears",
            artist = "Western Artist C",
            releaseYear = 2021,
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )
        val blockedByArtist = track(
            id = "blocked-artist-track",
            title = "Sad Goodbye",
            artist = "Blocked Singer",
            releaseYear = 2021,
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )

        val rankedByProvenance = recommender.rankNextTracks(
            context = RecommendationContext(
                seedTrack = seed,
                limit = 5,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(contextualFirst, directRelatedSecond, blockedById, blockedByArtist),
            candidateProvenance = mapOf(
                contextualFirst.id to CandidateProvenance.CONTEXTUAL_SEARCH,
                directRelatedSecond.id to CandidateProvenance.DIRECT_RELATED,
                blockedById.id to CandidateProvenance.DIRECT_RELATED,
                blockedByArtist.id to CandidateProvenance.DIRECT_RELATED,
            ),
            candidateSourceRank = mapOf(
                contextualFirst.id to 0,
                directRelatedSecond.id to 0,
                blockedById.id to 0,
                blockedByArtist.id to 0,
            ),
            blockedTrackIds = setOf(blockedById.id),
            blockedArtists = setOf("Blocked Singer"),
        )

        assertEquals(
            "DIRECT_RELATED official track must outrank CONTEXTUAL_SEARCH even when contextual appeared earlier",
            directRelatedSecond.id,
            rankedByProvenance.first().id,
        )
        assertFalse(rankedByProvenance.any { it.id == blockedById.id })
        assertFalse(rankedByProvenance.any { it.id == blockedByArtist.id })

        // Verify tiered skip penalty: fast skip (<10s, -3.5) penalizes strictly more than mild early skip (10..25s, -1.8).
        val skipRecommender = SpotifyStyleTrackRecommender()
        val fastSkipped = track(id = "sk-fast", title = "Intro One", artist = "FastSkip Artist", durationSec = 210)
        val mildSkipped = track(id = "sk-mild", title = "Intro Two", artist = "MildSkip Artist", durationSec = 210)

        val fastEval = skipRecommender.recordPlaybackOutcome(fastSkipped, playedDurationMs = 4_000L, wasManualSkip = true)
        val mildEval = skipRecommender.recordPlaybackOutcome(mildSkipped, playedDurationMs = 16_000L, wasManualSkip = true)
        assertTrue(fastEval.isEarlySkip && fastEval.isFastSkip)
        assertTrue(mildEval.isEarlySkip && !mildEval.isFastSkip)

        val fastSkipArtistCand = track(
            id = "cand-fast",
            title = "Sad Lonely Heart",
            artist = "FastSkip Artist",
            releaseYear = 2021,
        )
        val mildSkipArtistCand = track(
            id = "cand-mild",
            title = "Sad Broken Heart",
            artist = "MildSkip Artist",
            releaseYear = 2021,
        )

        // Put FastSkip Artist earlier in candidates list; its stronger fast-skip penalty must still demote it below MildSkip Artist.
        val skipRanked = skipRecommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                limit = 2,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(fastSkipArtistCand, mildSkipArtistCand),
        )
        assertEquals(
            "Artist with mild 16s skip must outrank artist with fast 4s skip",
            mildSkipArtistCand.id,
            skipRanked.first().id,
        )
    }

    @Test
    fun smartShuffle_preventsABABArtistClusteringAndDeduplicatesCoreSongsWhenWeaving() {
        val artists = listOf("Artist A", "Artist B", "Artist C", "Artist D")
        val playlist = artists.flatMapIndexed { artistIdx, artist ->
            (1..3).map { songIdx ->
                track(id = "a${artistIdx}_s$songIdx", title = "Track $artistIdx-$songIdx", artist = artist)
            }
        }

        for (seed in 1L..10L) {
            val balanced = SmartShuffleEngine.buildBalancedOrder(
                upcoming = playlist,
                anchorArtist = "Artist A",
                random = Random(seed * 31L),
            )
            assertEquals(playlist.size, balanced.size)
            assertFalse("First shuffled track should avoid anchor artist", balanced.first().artistName == "Artist A")
            for (i in balanced.indices) {
                val windowStart = (i - 3).coerceAtLeast(0)
                val priorWindowArtists = balanced.subList(windowStart, i).map { it.artistName }
                assertFalse(
                    "Artist ${balanced[i].artistName} repeated within 3-track window at index $i: ${balanced.map { it.artistName }}",
                    balanced[i].artistName in priorWindowArtists,
                )
            }
        }

        val baseUpcoming = listOf(
            track(id = "b1", title = "Takut", artist = "Idgitaf"),
            track(id = "b2", title = "Sial", artist = "Mahalini"),
            track(id = "b3", title = "Komang", artist = "Raim Laode"),
        )
        val recommendations = listOf(
            track(id = "dup-acoustic", title = "Takut (Acoustic Live)", artist = "Idgitaf"),
            track(id = "dup-lyrics", title = "Idgitaf - Takut (Lirik Lagu)", artist = "Musik Lirik"),
            track(id = "fresh-1", title = "Bertaut", artist = "Nadin Amizah"),
        )

        val (woven, injectedIds) = SmartShuffleEngine.weaveSmartRecommendations(
            baseUpcoming = baseUpcoming,
            recommendations = recommendations,
            existingTrackIds = setOf("anchor-0"),
            cadence = 2,
            maxInjections = 3,
        )

        assertEquals(setOf("fresh-1"), injectedIds)
        assertFalse(woven.any { it.id == "dup-acoustic" })
        assertFalse(woven.any { it.id == "dup-lyrics" })
        assertTrue(woven.any { it.id == "fresh-1" })
    }

    @Test
    fun extractReleaseYearFromText_parsesCopyrightReleasedOnAndBracketedYears() {
        assertEquals(2021, TrackContextExtractor.extractReleaseYearFromText("℗ 2021 Sony Music"))
        assertEquals(2020, TrackContextExtractor.extractReleaseYearFromText("Released on: 2020-02-14"))
        assertEquals(2020, TrackContextExtractor.extractReleaseYearFromText("Released on: 2020-05-14"))
        assertEquals(2019, TrackContextExtractor.extractReleaseYearFromText("Live Session (2019)"))
        assertNull(TrackContextExtractor.extractReleaseYearFromText("℗ 1939 Archive Recording"))
        assertNull(TrackContextExtractor.extractReleaseYearFromText("Release 2045"))
        assertNull(TrackContextExtractor.extractReleaseYearFromText(null))
    }

    @Test
    fun startTrackRadioUseCase_usesContextualDiscoveryQueryOnFallback() = runTest {
        val musicRepo = mockk<MusicRepository>()
        val authRepo = mockk<AuthRepository>()
        val libraryRepo = mockk<LibraryRepository>()
        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        every { authRepo.currentUser } returns MutableStateFlow(UserProfile("u1", "a@b.c", "User"))
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeHistory("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeAllTrackAffinities("u1") } returns flowOf(emptyList())

        val seed = track(
            id = "seed-radio",
            title = "Drivers License",
            artist = "Olivia Rodrigo",
            releaseYear = 2021,
        )
        val fallbackTrack = track(
            id = "fb-1",
            title = "Someone You Loved",
            artist = "Lewis Capaldi",
            releaseYear = 2019,
        )
        val querySlot = slot<String>()
        coEvery { musicRepo.getRelatedTracks(seed, any()) } returns Result.success(emptyList())
        coEvery { musicRepo.searchTracks(capture(querySlot), any(), any(), any()) } returns Result.success(listOf(fallbackTrack))

        val useCase = StartTrackRadioUseCase(musicRepo, authRepo, libraryRepo, playerRepo)
        val result = useCase(seedTrack = seed, radioSize = 5)

        assertTrue(result.isSuccess)
        assertEquals(TrackContextExtractor.buildContextualDiscoveryQuery(seed), querySlot.captured)
        assertFalse(querySlot.captured.contains("galau", ignoreCase = true))
        assertFalse(querySlot.captured.equals(seed.artistName, ignoreCase = true))
    }
}
