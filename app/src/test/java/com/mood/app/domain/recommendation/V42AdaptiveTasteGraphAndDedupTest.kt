package com.mood.app.domain.recommendation

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V42AdaptiveTasteGraphAndDedupTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        channelName: String = artist,
        album: String = "",
        releaseYear: Int? = 2022,
        durationSec: Int = 220,
        trustTier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        catalogSource: TrackCatalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        viewCount: Long = 10_000_000L,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = album,
        albumId = "alb-$id",
        durationSec = durationSec,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w240-h240",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        releaseYear = releaseYear,
        channelName = channelName,
        catalogSource = catalogSource,
        channelTrustTier = trustTier,
        viewCount = viewCount,
    )

    @Test
    fun southAsianBollywoodAndObscureHindiTracks_areHardBlockedForIndonesianAndEnglishProfiles() {
        val recommender = SpotifyStyleTrackRecommender()

        val indonesianSeed = track(
            id = "seed-tulus",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            releaseYear = 2022,
            viewCount = 120_000_000L,
        )
        val englishSeed = track(
            id = "seed-olivia",
            title = "Drivers License",
            artist = "Olivia Rodrigo",
            releaseYear = 2021,
            viewCount = 450_000_000L,
        )
        val userLikedIndoAndEnglish = listOf(
            track(id = "lk-id-1", title = "Sial", artist = "Mahalini", releaseYear = 2023),
            track(id = "lk-id-2", title = "Takut", artist = "Idgitaf", releaseYear = 2021),
            track(id = "lk-en-1", title = "Someone You Loved", artist = "Lewis Capaldi", releaseYear = 2019),
        )

        val kesariya = track(
            id = "sa-kesariya",
            title = "Kesariya (Love Story)",
            artist = "Arijit Singh",
            channelName = "T-Series",
            viewCount = 550_000_000L,
        )
        val tereVaaste = track(
            id = "sa-tere-vaaste",
            title = "Tere Vaaste",
            artist = "Varun Jain",
            channelName = "Saregama Music",
            viewCount = 240_000_000L,
        )
        val devanagariTrack = track(
            id = "sa-devanagari",
            title = "तुम ही हो",
            artist = "अरिजीत सिंह",
            viewCount = 300_000_000L,
        )
        val obscureHindi = track(
            id = "sa-obscure",
            title = "Dil Mere Yaadein",
            artist = "Indie Hindi Upload",
            viewCount = 500L,
        )
        val validIndonesian = track(
            id = "id-valid",
            title = "Tak Segampang Itu",
            artist = "Anggi Marito",
            releaseYear = 2022,
            viewCount = 95_000_000L,
        )
        val validEnglish = track(
            id = "en-valid",
            title = "Glimpse of Us",
            artist = "Joji",
            releaseYear = 2022,
            viewCount = 210_000_000L,
        )

        assertEquals(LanguageCluster.SOUTH_ASIAN, TrackContextExtractor.extract(kesariya).language)
        assertEquals(LanguageCluster.SOUTH_ASIAN, TrackContextExtractor.extract(tereVaaste).language)
        assertEquals(LanguageCluster.SOUTH_ASIAN, TrackContextExtractor.extract(devanagariTrack).language)
        assertEquals(LanguageCluster.SOUTH_ASIAN, TrackContextExtractor.extract(obscureHindi).language)
        // Guard: "King Gnu" must remain JAPANESE and never falsely trigger SOUTH_ASIAN
        assertEquals(
            LanguageCluster.JAPANESE,
            TrackContextExtractor.extract(track(id = "jp-king-gnu", title = "白日 - Hakujitsu", artist = "King Gnu")).language,
        )

        val userProfile = TrackContextExtractor.buildUserLanguageProfile(
            likedTracks = userLikedIndoAndEnglish,
            persistedAffinities = emptyList(),
            historyTracks = emptyList(),
        )
        assertFalse(userProfile.hasLearnedAffinity(LanguageCluster.SOUTH_ASIAN))
        assertEquals(
            LanguageGateDecision.HARD_BLOCK,
            TrackContextExtractor.evaluateLanguageCompatibility(
                seedLanguage = LanguageCluster.INDONESIAN,
                candidateLanguage = LanguageCluster.SOUTH_ASIAN,
                userProfile = userProfile,
                candidateViewCount = 550_000_000L,
                sameVibeOrArtist = true,
            ),
        )

        val indoRecs = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = indonesianSeed,
                likedTracks = userLikedIndoAndEnglish,
                limit = 5,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(kesariya, tereVaaste, devanagariTrack, obscureHindi, validIndonesian),
        )
        assertEquals(listOf(validIndonesian.id), indoRecs.map { it.id })

        val englishRecs = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = englishSeed,
                likedTracks = userLikedIndoAndEnglish,
                limit = 5,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(kesariya, tereVaaste, devanagariTrack, obscureHindi, validEnglish),
        )
        assertEquals(listOf(validEnglish.id), englishRecs.map { it.id })
    }

    @Test
    fun learnedSouthAsianAffinity_allowsSouthAsianCrossoverForUserWhoListensToBollywood() {
        val recommender = SpotifyStyleTrackRecommender()

        val indonesianSeed = track(
            id = "seed-tulus",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            releaseYear = 2022,
            viewCount = 120_000_000L,
        )
        val likedBollywood = track(
            id = "lk-sa-1",
            title = "Kesariya",
            artist = "Arijit Singh",
            channelName = "T-Series",
            viewCount = 500_000_000L,
        )
        val affinityBollywood = TrackAffinity(
            track = track(
                id = "aff-sa-1",
                title = "Channa Mereya",
                artist = "Pritam",
                channelName = "Sony Music India",
            ),
            positivePlayCount = 4,
            earlySkipCount = 0,
            totalListenMs = 840_000L,
            lastPlayedAt = 1_000L,
        )
        val likedIndo = track(id = "lk-id-1", title = "Sial", artist = "Mahalini")

        val userProfile = TrackContextExtractor.buildUserLanguageProfile(
            likedTracks = listOf(likedIndo, likedBollywood),
            persistedAffinities = listOf(affinityBollywood),
            historyTracks = emptyList(),
        )
        assertTrue(
            "User with Bollywood likes/plays must learn SOUTH_ASIAN affinity (>= 0.08), got ${userProfile.shareOf(LanguageCluster.SOUTH_ASIAN)}",
            userProfile.hasLearnedAffinity(LanguageCluster.SOUTH_ASIAN),
        )
        assertEquals(
            LanguageGateDecision.ALLOW_LEARNED_CROSSOVER,
            TrackContextExtractor.evaluateLanguageCompatibility(
                seedLanguage = LanguageCluster.INDONESIAN,
                candidateLanguage = LanguageCluster.SOUTH_ASIAN,
                userProfile = userProfile,
                candidateViewCount = 150_000_000L,
                sameVibeOrArtist = true,
            ),
        )

        val candidateBollywood = track(
            id = "cand-sa-new",
            title = "Tere Vaaste",
            artist = "Sachin-Jigar",
            channelName = "Saregama",
            releaseYear = 2023,
            viewCount = 180_000_000L,
        )
        val candidateIndo = track(
            id = "cand-id-new",
            title = "Pesan Terakhir",
            artist = "Lyodra",
            releaseYear = 2021,
            viewCount = 90_000_000L,
        )

        val recs = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = indonesianSeed,
                likedTracks = listOf(likedIndo, likedBollywood),
                persistedAffinities = listOf(affinityBollywood),
                limit = 5,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(candidateBollywood, candidateIndo),
        )

        assertTrue(
            "Learned SOUTH_ASIAN crossover candidate must be allowed in recommendations",
            recs.any { it.id == candidateBollywood.id },
        )
        assertEquals(
            "Direct seed language match should still rank #1 ahead of learned crossover",
            candidateIndo.id,
            recs.first().id,
        )
    }

    @Test
    fun trendingKpopJpopCrossoverAllowedWhileObscure400ViewTracksRejected() {
        val recommender = SpotifyStyleTrackRecommender()

        val indonesianSadSeed = track(
            id = "seed-id-sad",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            releaseYear = 2022,
            viewCount = 120_000_000L,
        )
        val indoProfile = TrackContextExtractor.buildUserLanguageProfile(
            likedTracks = listOf(track(id = "lk-1", title = "Sial", artist = "Mahalini")),
            persistedAffinities = emptyList(),
            historyTracks = emptyList(),
        )

        val trendingKpopSad = track(
            id = "kr-trending",
            title = "Lonely Tears",
            artist = "NewJeans",
            releaseYear = 2023,
            viewCount = 50_000_000L,
        )
        val trendingJpopSad = track(
            id = "jp-trending",
            title = "Broken Heart Memories",
            artist = "YOASOBI",
            releaseYear = 2022,
            viewCount = 60_000_000L,
        )
        val nonTrendingKpop = track(
            id = "kr-low-views",
            title = "Sad Goodbye Tears",
            artist = "Day6",
            releaseYear = 2022,
            viewCount = 500_000L,
        )
        val obscureUnknownTrack = track(
            id = "unk-400",
            title = "Qzxv Melodia",
            artist = "Bedroom Upload",
            releaseYear = 2022,
            viewCount = 400L,
        )
        val obscureIndonesianSearchTrack = track(
            id = "id-400-search",
            title = "Rindu Hati Sepi",
            artist = "Unknown Uploader 99",
            releaseYear = 2022,
            viewCount = 400L,
        )
        val strongIndonesianHit = track(
            id = "id-hit",
            title = "Pesan Terakhir",
            artist = "Lyodra",
            releaseYear = 2021,
            viewCount = 90_000_000L,
        )

        assertEquals(
            LanguageGateDecision.ALLOW_TRENDING_CROSSOVER,
            TrackContextExtractor.evaluateLanguageCompatibility(
                seedLanguage = LanguageCluster.INDONESIAN,
                candidateLanguage = LanguageCluster.KOREAN,
                userProfile = indoProfile,
                candidateViewCount = trendingKpopSad.viewCount,
                sameVibeOrArtist = true,
            ),
        )
        assertEquals(
            LanguageGateDecision.ALLOW_TRENDING_CROSSOVER,
            TrackContextExtractor.evaluateLanguageCompatibility(
                seedLanguage = LanguageCluster.INDONESIAN,
                candidateLanguage = LanguageCluster.JAPANESE,
                userProfile = indoProfile,
                candidateViewCount = trendingJpopSad.viewCount,
                sameVibeOrArtist = true,
            ),
        )
        assertEquals(
            LanguageGateDecision.HARD_BLOCK,
            TrackContextExtractor.evaluateLanguageCompatibility(
                seedLanguage = LanguageCluster.INDONESIAN,
                candidateLanguage = LanguageCluster.KOREAN,
                userProfile = indoProfile,
                candidateViewCount = nonTrendingKpop.viewCount,
                sameVibeOrArtist = true,
            ),
        )

        val recs = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = indonesianSadSeed,
                likedTracks = listOf(track(id = "lk-1", title = "Sial", artist = "Mahalini")),
                limit = 5,
                diversityTemperature = 0.0,
                candidateProvenance = mapOf(
                    obscureIndonesianSearchTrack.id to CandidateProvenance.CONTEXTUAL_SEARCH,
                    obscureUnknownTrack.id to CandidateProvenance.CONTEXTUAL_SEARCH,
                    trendingKpopSad.id to CandidateProvenance.RADIO_MIX,
                    trendingJpopSad.id to CandidateProvenance.DIRECT_RELATED,
                    strongIndonesianHit.id to CandidateProvenance.RADIO_MIX,
                ),
            ),
            candidates = listOf(
                obscureUnknownTrack,
                obscureIndonesianSearchTrack,
                nonTrendingKpop,
                trendingKpopSad,
                trendingJpopSad,
                strongIndonesianHit,
            ),
        )

        val ids = recs.map { it.id }
        assertTrue("Trending K-Pop with matching vibe should be allowed", trendingKpopSad.id in ids)
        assertTrue("Trending J-Pop with matching vibe should be allowed", trendingJpopSad.id in ids)
        assertFalse("Obscure 400-view unknown track must be rejected", obscureUnknownTrack.id in ids)
        assertFalse("Obscure 400-view search track must be rejected", obscureIndonesianSearchTrack.id in ids)
        assertFalse("Non-trending K-Pop without learned affinity must be hard-blocked", nonTrendingKpop.id in ids)
        assertEquals("Strong same-language Indonesian hit ranks #1", strongIndonesianHit.id, ids.first())
    }

    @Test
    fun sameSongFuzzyDedup_blocksHatiHatiDiJalanSpacingReversedChannelAndAcousticVariants() {
        val recommender = SpotifyStyleTrackRecommender()

        val seed = track(
            id = "tulus-hhdj-official",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            channelName = "Tulus - Topic",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
            viewCount = 120_000_000L,
        )
        val noSpaceVariant = track(
            id = "dup-dijalan",
            title = "TULUS - HATI HATI DIJALAN",
            artist = "CINEMA TUJOEH",
            channelName = "CINEMA TUJOEH",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            viewCount = 25_000_000L,
        )
        val reversedLive3rdParty = track(
            id = "dup-reversed-live",
            title = "Hati-Hati di Jalan - Tulus (Live)",
            artist = "CINEMA TUJOEH",
            channelName = "CINEMA TUJOEH",
            trustTier = ChannelTrustTier.OFFICIAL_CHANNEL,
            viewCount = 15_000_000L,
        )
        val acousticVariant = track(
            id = "dup-acoustic",
            title = "Hati-Hati di Jalan (Acoustic)",
            artist = "Tulus",
            channelName = "Tulus Official",
            trustTier = ChannelTrustTier.OFFICIAL_CHANNEL,
            viewCount = 18_000_000L,
        )
        val minorTypoVariant = track(
            id = "dup-typo",
            title = "Hati Hati Di Jalann",
            artist = "Tulus",
            trustTier = ChannelTrustTier.OFFICIAL_CHANNEL,
            viewCount = 5_000_000L,
        )
        val differentTulusSong = track(
            id = "tulus-monokrom",
            title = "Monokrom",
            artist = "Tulus",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
            viewCount = 85_000_000L,
        )

        assertEquals(
            CoreSongTitleDeduplicator.compactCoreKey("hati hati di jalan"),
            CoreSongTitleDeduplicator.compactCoreKey("hati hati dijalan"),
        )
        val excluded = setOf(CoreSongTitleDeduplicator.extractCoreSongTitle(seed))
        assertTrue(CoreSongTitleDeduplicator.matchesAnyCoreTitle(noSpaceVariant, excluded))
        assertTrue(CoreSongTitleDeduplicator.matchesAnyCoreTitle(reversedLive3rdParty, excluded))
        assertTrue(CoreSongTitleDeduplicator.matchesAnyCoreTitle(acousticVariant, excluded))
        assertTrue(CoreSongTitleDeduplicator.matchesAnyCoreTitle(minorTypoVariant, excluded))
        assertFalse(CoreSongTitleDeduplicator.matchesAnyCoreTitle(differentTulusSong, excluded))

        val recs = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                // Even if user liked the 3rd-party reupload, it must NEVER replay right after the same song
                likedTracks = listOf(noSpaceVariant),
                limit = 5,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(
                noSpaceVariant,
                reversedLive3rdParty,
                acousticVariant,
                minorTypoVariant,
                differentTulusSong,
            ),
        )

        assertEquals(
            "Only genuinely different song ('Monokrom') may remain after fuzzy same-song dedup",
            listOf(differentTulusSong.id),
            recs.map { it.id },
        )
    }

    @Test
    fun sameArtistPopularSongs_allowsUpToThreeDifferentHitsSpacedByOtherArtists() {
        val recommender = SpotifyStyleTrackRecommender()

        val seed = track(
            id = "tulus-hhdj",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            releaseYear = 2022,
            viewCount = 120_000_000L,
        )
        val tulusMonokrom = track(
            id = "tulus-monokrom",
            title = "Monokrom",
            artist = "Tulus",
            releaseYear = 2016,
            viewCount = 90_000_000L,
        )
        val tulusPamit = track(
            id = "tulus-pamit",
            title = "Pamit",
            artist = "Tulus",
            releaseYear = 2016,
            viewCount = 80_000_000L,
        )
        val tulusInteraksi = track(
            id = "tulus-interaksi",
            title = "Interaksi",
            artist = "Tulus",
            releaseYear = 2022,
            viewCount = 75_000_000L,
        )
        val tulusFourthHit = track(
            id = "tulus-sepatu",
            title = "Sepatu",
            artist = "Tulus",
            releaseYear = 2014,
            viewCount = 20_000_000L,
        )
        val anggiTrack = track(
            id = "anggi-tsi",
            title = "Tak Segampang Itu",
            artist = "Anggi Marito",
            releaseYear = 2022,
            viewCount = 95_000_000L,
        )
        val mahaliniTrack = track(
            id = "mahalini-sial",
            title = "Sial",
            artist = "Mahalini",
            releaseYear = 2023,
            viewCount = 110_000_000L,
        )
        val lyodraTrack = track(
            id = "lyodra-pt",
            title = "Pesan Terakhir",
            artist = "Lyodra",
            releaseYear = 2021,
            viewCount = 88_000_000L,
        )

        val recs = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = seed,
                queueTracks = listOf(seed),
                limit = 7,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(
                tulusMonokrom,
                tulusPamit,
                tulusInteraksi,
                tulusFourthHit,
                anggiTrack,
                mahaliniTrack,
                lyodraTrack,
            ),
        )

        // Position 0 right after #1 Tulus MUST be a different artist (e.g., Anggi Marito / Mahalini / Lyodra)
        assertNotEquals("First track after Tulus seed must be another artist", "Tulus", recs.first().artistName)

        // Tulus CAN appear 2-3 times with different popular hits (Monokrom, Pamit, Interaksi), capped at 3
        val tulusCount = recs.count { it.artistName == "Tulus" }
        assertTrue("Expected 2..3 popular Tulus songs in batch, got $tulusCount: ${recs.map { it.title }}", tulusCount in 2..3)
        assertEquals(SpotifyStyleTrackRecommender.MAX_PER_ARTIST_IN_BATCH, tulusCount)
        assertFalse("4th Tulus song should be capped by MAX_PER_ARTIST_IN_BATCH = 3", recs.any { it.id == tulusFourthHit.id })

        // Every Tulus appearance is separated by at least 1 other artist
        for (i in 1 until recs.size) {
            assertNotEquals(
                "Adjacent tracks must not repeat the same artist at index $i: ${recs.map { "${it.artistName}-${it.title}" }}",
                recs[i - 1].artistName,
                recs[i].artistName,
            )
        }
    }

    @Test
    fun multiSeedTasteBlend_boostsTrackMatchingBothActiveSeedAndAdditionalTasteSeeds() {
        val recommender = SpotifyStyleTrackRecommender()

        val activeSeedA = track(
            id = "seed-a",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            releaseYear = 2022,
            viewCount = 100_000_000L,
        )
        val tasteSeedB = track(
            id = "seed-b",
            title = "Pagi Semangat Ceria",
            artist = "Rizky Febian",
            releaseYear = 2022,
            viewCount = 40_000_000L,
        )
        val tasteSeedC = track(
            id = "seed-c",
            title = "Senang Pagi Cerah",
            artist = "Budi Doremi",
            releaseYear = 2022,
            viewCount = 35_000_000L,
        )

        // Candidate E matches ONLY active seed A (placed earlier in candidates for rank advantage)
        val onlySeedAMatch = track(
            id = "cand-only-a",
            title = "Luka Sepi Pergi",
            artist = "Mahalini",
            releaseYear = 2022,
            viewCount = 20_000_000L,
        )
        // Candidate D bridges active seed A (Indonesian + sad) AND taste seeds B/C (upbeat/pagi/semangat)
        val multiSeedIntersectionD = track(
            id = "cand-d-blend",
            title = "Rindu Pagi Semangat",
            artist = "Yura Yunita",
            releaseYear = 2022,
            viewCount = 20_000_000L,
        )

        val blended = recommender.recommendNext(
            context = RecommendationContext(
                seedTrack = activeSeedA,
                additionalSeeds = listOf(tasteSeedB, tasteSeedC),
                limit = 2,
                diversityTemperature = 0.0,
            ),
            candidates = listOf(onlySeedAMatch, multiSeedIntersectionD),
        )

        assertEquals(
            "Track D matching active seed A + additional taste seeds B/C must outrank single-seed match E",
            multiSeedIntersectionD.id,
            blended.first().id,
        )
    }

    @Test
    fun contextualDiscoveryQuery_neverEmitsBarePopularSongsHitsAndAnchorsEnglishAndUnknown() {
        val unknownSeed = track(id = "u1", title = "Xyzzy", artist = "Daft Punk", releaseYear = null)
        val unknownQuery = TrackContextExtractor.buildContextualDiscoveryQuery(unknownSeed)
        assertFalse("Must never emit bare 'popular songs hits': $unknownQuery", unknownQuery.equals("popular songs hits", ignoreCase = true))
        assertTrue("Unknown language query must anchor on artist: $unknownQuery", unknownQuery.contains("Daft Punk"))

        val englishNoVibeSeed = track(id = "e1", title = "Starboy", artist = "The Weeknd", releaseYear = null)
        val englishQuery = TrackContextExtractor.buildContextualDiscoveryQuery(englishNoVibeSeed)
        assertTrue(
            "English query must explicitly anchor on 'english' or 'western': $englishQuery",
            englishQuery.contains("english", ignoreCase = true) || englishQuery.contains("western", ignoreCase = true),
        )
    }
}
