package com.mood.app.data.remote.youtube

import com.mood.app.domain.model.ArtistSummary
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.recommendation.PeerHitTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeSearchAndCatalogServiceTest {

    private fun officialTrack(
        id: String,
        title: String,
        artist: String,
        channelName: String = "$artist - Topic",
        tier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 220,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w544-h544",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = true,
        channelName = channelName,
        catalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        channelTrustTier = tier,
    )

    @Test
    fun filterCleanMusicSuggestions_blocksExpandedJunkPatternsUnlessExplicitlyQueried() {
        val rawSuggestions = listOf(
            "hati hati di jalan tulus",
            "hati hati di jalan 1 jam",
            "hati hati di jalan 2jam",
            "hati hati di jalan instrumen",
            "hati hati di jalan instrumental",
            "hati hati di jalan tiktok version",
            "hati hati di jalan tiktok",
            "hati hati di jalan arabic version",
            "hati hati di jalan lirik dan terjemahan",
            "hati hati di jalan terjemahan",
            "magnolia bakery",
            "magnolia recipe",
            "magnolia resep",
            "magnolia pudding",
            "magnolia vinyl",
            "magnolia merch",
            "magnolia unboxing",
            "magnolia review",
            "hati hati di jalan chord gitar",
            "hati hati di jalan",
        )

        val cleaned = YouTubeSearchService.filterCleanMusicSuggestions(
            query = "hati hati",
            rawSuggestions = rawSuggestions,
        )

        assertEquals(listOf("hati hati di jalan tulus", "hati hati di jalan"), cleaned)

        // When user explicitly asks for vinyl or chord gitar, allow matching suggestions
        val explicitChord = YouTubeSearchService.filterCleanMusicSuggestions(
            query = "hati hati di jalan chord gitar",
            rawSuggestions = listOf("hati hati di jalan chord gitar", "hati hati di jalan"),
        )
        assertTrue(explicitChord.contains("hati hati di jalan chord gitar"))
    }

    @Test
    fun applyPopularityHints_matchesCompactTitlesAndProtectsAgainstZeroPopAiSpam() {
        val tulusHyphen = officialTrack("t1", "Hati-Hati di Jalan", "Tulus")
        val tulusCompact = officialTrack("t2", "Hati Hati Dijalan", "Tulus")
        val carti = officialTrack("c1", "Magnolia", "Playboi Carti")
        val laufey = officialTrack("l1", "Magnolia", "Laufey")
        val aiSpam = officialTrack("spam", "Magnolia", "Yiozeja Riosmu")
        val collab = officialTrack("col", "Die With A Smile", "Lady Gaga, Bruno Mars")

        val hints = listOf(
            PeerHitTrack("Hati Hati Di Jalan", "Tulus", popularityRank = 880_000),
            PeerHitTrack("Magnolia", "Playboi Carti", popularityRank = 920_000),
            PeerHitTrack("Magnolia", "Laufey", popularityRank = 740_000),
            PeerHitTrack("Die With A Smile", "Lady Gaga", popularityRank = 980_000),
        )

        val enriched = YouTubeSearchService.applyPopularityHints(
            tracks = listOf(tulusHyphen, tulusCompact, carti, laufey, aiSpam, collab),
            topHits = hints,
        ).associateBy { it.id }

        assertEquals(880_000, enriched.getValue("t1").externalPopularityRank)
        assertEquals(880_000, enriched.getValue("t2").externalPopularityRank)
        assertEquals(920_000, enriched.getValue("c1").externalPopularityRank)
        assertEquals(740_000, enriched.getValue("l1").externalPopularityRank)
        assertEquals(980_000, enriched.getValue("col").externalPopularityRank)
        // AI Topic spam with unrelated artist MUST NOT steal Playboi Carti's or Laufey's popularity!
        assertEquals(0, enriched.getValue("spam").externalPopularityRank)
    }

    @Test
    fun mergeAndRankArtists_deduplicatesPreservesYoutubeChannelAndPrunesIrrelevantNoise() {
        val ytArtists = listOf(
            ArtistSummary(
                id = "https://www.youtube.com/channel/UC_IDGITAF",
                name = "Idgitaf",
                subtitle = "180K subscribers",
                artworkUrl = null, // missing YTM artwork -> must fallback to Deezer picture_xl
            ),
            ArtistSummary(
                id = "https://www.youtube.com/channel/UC_DUALIPA",
                name = "Dua Lipa",
                subtitle = "24.0M subscribers",
                artworkUrl = "https://yt.example/dualipa.jpg",
            ),
        )
        val deezerArtists = listOf(
            ArtistSummary(
                id = "deezer_artist:999",
                name = "Idgitaf",
                subtitle = "45.3K penggemar",
                artworkUrl = "https://dz.example/idgitaf_xl.jpg",
            ),
            ArtistSummary(
                id = "deezer_artist:1001",
                name = "Idgitaf Acoustic",
                subtitle = "5.0K penggemar",
                artworkUrl = "https://dz.example/idgitaf_acoustic.jpg",
            ),
            ArtistSummary(
                id = "deezer_artist:1002",
                name = "Idgitaf Band",
                subtitle = "12.0K penggemar",
                artworkUrl = "https://dz.example/idgitaf_band.jpg",
            ),
        )

        val merged = YouTubeSearchService.mergeAndRankArtists(
            query = "Idgitaf",
            ytArtists = ytArtists,
            deezerArtists = deezerArtists,
            limit = 10,
        )

        // Irrelevant "Dua Lipa" must be pruned when real matches exist
        assertFalse(merged.any { it.name == "Dua Lipa" })
        assertEquals(listOf("Idgitaf", "Idgitaf Band", "Idgitaf Acoustic"), merged.map { it.name })
        // Duplicate Idgitaf keeps YTM channel URL + falls back to Deezer picture_xl
        assertEquals("https://www.youtube.com/channel/UC_IDGITAF", merged.first().id)
        assertEquals("https://dz.example/idgitaf_xl.jpg", merged.first().artworkUrl)
    }

    @Test
    fun mergeAndRankArtists_ranksExactPrefixSubstringEditDistanceAndPopularity() {
        val deezer = listOf(
            ArtistSummary("deezer_artist:1", "Bruno Major", "850K penggemar", "https://dz/1.jpg"),
            ArtistSummary("deezer_artist:2", "Bruno Mars", "18.5M penggemar", "https://dz/2.jpg"),
            ArtistSummary("deezer_artist:3", "DJ Bruno", "120K penggemar", "https://dz/3.jpg"),
            ArtistSummary("deezer_artist:4", "Bruno", "50K penggemar", "https://dz/4.jpg"),
            ArtistSummary("deezer_artist:5", "Bruto", "900K penggemar", "https://dz/5.jpg"),
        )

        val ranked = YouTubeSearchService.mergeAndRankArtists(
            query = "Bruno",
            ytArtists = emptyList(),
            deezerArtists = deezer,
            limit = 10,
        )

        // Exact ("Bruno") -> Prefix sorted by popularity ("Bruno Mars", "Bruno Major")
        // -> Substring/edit-distance-1 sorted by popularity ("Bruto", "DJ Bruno")
        assertEquals(
            listOf("Bruno", "Bruno Mars", "Bruno Major", "Bruto", "DJ Bruno"),
            ranked.map { it.name },
        )
    }

    @Test
    fun mergeAndRankArtists_promotesTopYoutubeTypoCorrectedSuperstarOverLowFanPrefix() {
        val ytArtists = listOf(
            ArtistSummary("https://www.youtube.com/channel/UC_TULUS", "Tulus", "47.0M subscribers", "https://yt/tulus.jpg"),
        )
        val deezerArtists = listOf(
            ArtistSummary("deezer_artist:1", "Tulsi Kumar", "3.7K penggemar", "https://dz/tulsi.jpg"),
            ArtistSummary("deezer_artist:2", "Tulsa", "2.4K penggemar", "https://dz/tulsa.jpg"),
        )

        val merged = YouTubeSearchService.mergeAndRankArtists(
            query = "tuls",
            ytArtists = ytArtists,
            deezerArtists = deezerArtists,
            limit = 10,
        )

        assertEquals("Tulus", merged.first().name)
    }

    @Test
    fun buildAdaptiveLyricVideoQuery_selectsIndonesianRomajiOrEnglishSuffix() {
        assertEquals(
            "sudah di kepala dua harus mulai dari mana lirik",
            YouTubeSearchService.buildAdaptiveLyricVideoQuery("sudah di kepala dua harus mulai dari mana"),
        )
        assertEquals(
            "itsumo no you ni waratteta lyrics romaji",
            YouTubeSearchService.buildAdaptiveLyricVideoQuery("itsumo no you ni waratteta"),
        )
        assertEquals(
            "sarang hae neomu bogo sipeo lyrics romaji",
            YouTubeSearchService.buildAdaptiveLyricVideoQuery("sarang hae neomu bogo sipeo"),
        )
        assertEquals(
            "cause all of me loves all of you lyrics",
            YouTubeSearchService.buildAdaptiveLyricVideoQuery("cause all of me loves all of you"),
        )
        // English "no" alone must NOT false-trigger romaji
        assertEquals(
            "no tears left to cry lyrics",
            YouTubeSearchService.buildAdaptiveLyricVideoQuery("no tears left to cry"),
        )
    }

    @Test
    fun catalogService_labelChannelGuardAndRealPortraitPriority() {
        // Record labels / broadcasters must NOT pass the artist identity guard
        assertFalse(YouTubeCatalogService.isChannelMatchingArtist("HITS Records", "Mahalini"))
        assertFalse(YouTubeCatalogService.isChannelMatchingArtist("BBC Radio 1", "Bruno Mars"))
        assertFalse(YouTubeCatalogService.isChannelMatchingArtist("Trinity Optima Production", "Rossa"))

        // Real artist channels (including - Topic, Official, VEVO) MUST pass
        assertTrue(YouTubeCatalogService.isChannelMatchingArtist("Tulus - Topic", "Tulus"))
        assertTrue(YouTubeCatalogService.isChannelMatchingArtist("Idgitaf Official", "Idgitaf"))
        assertTrue(YouTubeCatalogService.isChannelMatchingArtist("TaylorSwiftVEVO", "Taylor Swift"))

        // deezer_artist: synthetic IDs must be ignored cleanly by resolveChannelUrl
        assertNull(YouTubeCatalogService.resolveChannelUrl("deezer_artist:12345"))
        assertEquals(
            "https://www.youtube.com/channel/UC1234567890abcdef",
            YouTubeCatalogService.resolveChannelUrl("UC1234567890abcdef"),
        )

        // Real Artist Portrait priority: exact MUSIC_ARTISTS -> Deezer picture_xl -> contains MUSIC_ARTISTS
        // -> channelInfo avatar -> top track artwork
        val exactYt = ArtistSummary("https://yt/tulus", "Tulus", "1M subscribers", "https://yt/tulus_portrait.jpg")
        val containsYt = ArtistSummary("https://yt/tulus_live", "Tulus Official", "50K subscribers", "https://yt/contains.jpg")
        val deezerXl = "https://dz/tulus_xl.jpg"
        val topicAlbumCover = "https://yt/topic_album_cover.jpg"
        val trackArt = "https://yt/track_art.jpg"

        assertEquals(
            "https://yt/tulus_portrait.jpg",
            YouTubeCatalogService.resolvePreferredDetailAvatar(
                resolvedName = "Tulus",
                youtubeArtists = listOf(containsYt, exactYt),
                deezerAvatarUrl = deezerXl,
                channelInfoAvatarUrl = topicAlbumCover,
                fallbackTrackArtworkUrl = trackArt,
            ),
        )
        assertEquals(
            deezerXl,
            YouTubeCatalogService.resolvePreferredDetailAvatar(
                resolvedName = "Tulus",
                youtubeArtists = listOf(ArtistSummary("https://yt/tulus_band", "Tulus Band", null, "https://yt/band.jpg")),
                deezerAvatarUrl = deezerXl,
                channelInfoAvatarUrl = topicAlbumCover,
                fallbackTrackArtworkUrl = trackArt,
            ),
        )
        assertEquals(
            "https://yt/band.jpg",
            YouTubeCatalogService.resolvePreferredDetailAvatar(
                resolvedName = "Tulus",
                youtubeArtists = listOf(ArtistSummary("https://yt/tulus_band", "Tulus Band", null, "https://yt/band.jpg")),
                deezerAvatarUrl = null,
                channelInfoAvatarUrl = topicAlbumCover,
                fallbackTrackArtworkUrl = trackArt,
            ),
        )
        assertEquals(
            topicAlbumCover,
            YouTubeCatalogService.resolvePreferredDetailAvatar(
                resolvedName = "Tulus",
                youtubeArtists = emptyList(),
                deezerAvatarUrl = null,
                channelInfoAvatarUrl = topicAlbumCover,
                fallbackTrackArtworkUrl = trackArt,
            ),
        )
        assertEquals(
            trackArt,
            YouTubeCatalogService.resolvePreferredDetailAvatar(
                resolvedName = "Tulus",
                youtubeArtists = emptyList(),
                deezerAvatarUrl = null,
                channelInfoAvatarUrl = null,
                fallbackTrackArtworkUrl = trackArt,
            ),
        )
    }

    @Test
    fun isLikelyJapaneseRomaji_distinguishesJapaneseRomajiFromIndonesianKoreanAndEnglish() {
        assertTrue(YouTubeSearchService.isLikelyJapaneseRomaji("itsumo no you ni waratteta"))
        assertTrue(YouTubeSearchService.isLikelyJapaneseRomaji("kimi no na wa"))
        assertTrue(YouTubeSearchService.isLikelyJapaneseRomaji("zutto soba ni ite"))

        assertFalse(YouTubeSearchService.isLikelyJapaneseRomaji("hati hati di jalan"))
        assertFalse(YouTubeSearchService.isLikelyJapaneseRomaji("saranghaeyo neomu bogo sipeo"))
        assertFalse(YouTubeSearchService.isLikelyJapaneseRomaji("never gonna give you up"))
        assertFalse(YouTubeSearchService.isLikelyJapaneseRomaji("いつものように"))
    }
}
