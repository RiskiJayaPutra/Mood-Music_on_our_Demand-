package com.mood.app.feature

import app.cash.turbine.test
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.local.media.MediaStoreTrackMapper
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.remote.lyrics.LrcLibResponse
import com.mood.app.data.remote.lyrics.LrcLibTrackDto
import com.mood.app.data.remote.lyrics.OkHttpLrcLibClient
import com.mood.app.data.repository.LyricsRepositoryImpl
import com.mood.app.domain.lyrics.LrcParser
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.LyricLine
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.policy.CoreSongTitleDeduplicator
import com.mood.app.domain.policy.OfficialChannelClassifier
import com.mood.app.domain.policy.TrackVisibilityPolicy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V41SearchAndLyricsUpgradeTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        channelName: String = artist,
        trustTier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        catalogSource: TrackCatalogSource = TrackCatalogSource.YOUTUBE_MUSIC_SONGS,
        durationSec: Int = 220,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = durationSec,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w240-h240",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        channelName = channelName,
        catalogSource = catalogSource,
        channelTrustTier = trustTier,
    )

    @Test
    fun indonesianColloquialQuery_hati2Dijalan_ranksOfficialTulusAboveUnofficialLyrics() {
        val official = track(
            id = "tulus-official",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            channelName = "Tulus - Topic",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
            durationSec = 242,
        )
        val unofficial = track(
            id = "fan-lirik",
            title = "Tulus - Hati2 Dijalan (Lirik)",
            artist = "Fan Lirik",
            channelName = "Fan Lirik",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
            durationSec = 244,
        )

        val ranked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "hati2 dijalan",
            tracks = listOf(unofficial, official),
        )

        assertEquals(official.id, ranked.first().id)
        assertEquals("hati hati di jalan", TrackVisibilityPolicy.normalizeIndonesianQuery("hati2 dijalan"))
        assertEquals("dirimu tidak sama", TrackVisibilityPolicy.normalizeIndonesianQuery("dirimu gak sm"))
        assertEquals("yang di sini di sana", TrackVisibilityPolicy.normalizeIndonesianQuery("yg disini disana"))
    }

    @Test
    fun versionAwareDedupAndRanking_preservesRequestedLiveAndDemotesUnrequestedSpedUp8D() {
        val monokromStudio = track(
            id = "monokrom-studio",
            title = "Monokrom",
            artist = "Tulus",
            channelName = "Tulus - Topic",
            trustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
        )
        val monokromLive = track(
            id = "monokrom-live",
            title = "Monokrom (Live)",
            artist = "Tulus",
            channelName = "Tulus Official",
            trustTier = ChannelTrustTier.OFFICIAL_CHANNEL,
        )
        val monokromSpedUp = track(
            id = "monokrom-spedup",
            title = "Monokrom (Sped Up 8D)",
            artist = "Sped Up Vibes",
            channelName = "Sped Up Vibes",
            trustTier = ChannelTrustTier.NON_OFFICIAL,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
        )

        // Explicit live query preserves both Studio and Live and ranks Live #1
        val liveRanked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "tulus monokrom live",
            tracks = listOf(monokromStudio, monokromLive),
        )
        assertTrue(
            "Explicit live search must preserve Monokrom (Live) instead of deleting it in dedup",
            liveRanked.any { it.id == monokromLive.id },
        )
        assertTrue(
            "Explicit live search keeps Studio variant without key collision",
            liveRanked.any { it.id == monokromStudio.id },
        )
        assertEquals(monokromLive.id, liveRanked.first().id)

        // Standard query demotes unrequested Sped Up 8D below Studio
        val standardRanked = TrackVisibilityPolicy.rankExplicitSearchResults(
            query = "monokrom tulus",
            tracks = listOf(monokromSpedUp, monokromStudio),
        )
        assertEquals(monokromStudio.id, standardRanked.first().id)
        assertEquals(monokromSpedUp.id, standardRanked.last().id)

        // Typo (Levenshtein distance <= 1 for token >= 4 chars) still matches studio track
        val typoMatches = TrackVisibilityPolicy.countFullIntentMatches(
            query = "monokrm tulus",
            candidates = listOf(monokromStudio),
        )
        assertEquals(1, typoMatches)
    }

    @Test
    fun sanitizeSearchQueryForRemote_stripsLeadingAndTrailingLyricNoiseWhenOtherTokensRemain() {
        assertEquals(
            "hati hati di jalan",
            TrackVisibilityPolicy.sanitizeSearchQueryForRemote("lirik hati hati di jalan"),
        )
        assertEquals(
            "hati hati di jalan",
            TrackVisibilityPolicy.sanitizeSearchQueryForRemote("lirik lagu hati hati di jalan"),
        )
        assertEquals(
            "cruel summer",
            TrackVisibilityPolicy.sanitizeSearchQueryForRemote("cruel summer lyrics"),
        )
        assertEquals(
            "lirik",
            TrackVisibilityPolicy.sanitizeSearchQueryForRemote("lirik"),
        )
    }

    @Test
    fun officialClassifier_doesNotBlindlyTrustVerifiedNonArtistChannelWithoutDashSeparator() {
        val randomVerified = OfficialChannelClassifier.classify(
            title = "Hati Hati di Jalan",
            uploaderName = "CINEMA TUJOEH",
            isUploaderVerified = true,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
            artworkUrl = "https://i.ytimg.com/vi/abc/hqdefault.jpg",
        )
        assertEquals(ChannelTrustTier.NON_OFFICIAL, randomVerified)

        val officialArtistChannel = OfficialChannelClassifier.classify(
            title = "Takut",
            uploaderName = "Idgitaf Official",
            isUploaderVerified = true,
            catalogSource = TrackCatalogSource.YOUTUBE_WEB_VIDEOS,
            artworkUrl = "https://i.ytimg.com/vi/def/hqdefault.jpg",
        )
        assertEquals(ChannelTrustTier.OFFICIAL_CHANNEL, officialArtistChannel)
    }

    @Test
    fun lrcParser_cleanTrackQuery_extractsArtistFromLabelUploadsAndStripsIndonesianNoise() {
        val (title, artist) = LrcParser.cleanTrackQuery(
            title = "NOAH - Separuh Aku (Official Music Video)",
            artistName = "Musica Studio's",
        )
        assertEquals("Separuh Aku", title)
        assertEquals("NOAH", artist)

        val (title2, artist2) = LrcParser.cleanTrackQuery(
            title = "Rossa - Terlalu Cinta (Video Klip Resmi) | OST Sinetron",
            artistName = "Trinity Optima",
        )
        assertEquals("Terlalu Cinta", title2)
        assertEquals("Rossa", artist2)

        val (title3, artist3) = LrcParser.cleanTrackQuery(
            title = "Kali Kedua (Akustik) ft. Afgan (Lirik Lagu)",
            artistName = "Raisa - Topic",
        )
        assertEquals("Kali Kedua", title3)
        assertEquals("Raisa", artist3)
    }

    @Test
    fun lrcParser_parseLrc_appliesOffsetHeaderAndStripsEnhancedLrcWordTags() {
        val raw = """
            [ar:Tulus]
            [offset:500]
            [00:12.00] <00:12.00>Hati <00:12.34>hati <00:13.10>di <00:13.50>jalan
            [00:20.25] <00:20.25>Ku <00:20.80>kira <00:21.40>kita <00:22.00>akan <00:22.50>bersama
        """.trimIndent()

        val lines = LrcParser.parseLrc(raw)
        assertEquals(
            listOf(
                LyricLine(timestampMs = 12_500L, text = "Hati hati di jalan"),
                LyricLine(timestampMs = 20_750L, text = "Ku kira kita akan bersama"),
            ),
            lines,
        )
        assertFalse(lines.any { it.text.contains("<") || it.text.contains(">") })
    }

    @Test
    fun lrcLibClient_rejectsWrongSongSyncedCandidateAndDowngradesDriftedSyncedLyrics() {
        val client = OkHttpLrcLibClient(
            okHttpClient = mockk<OkHttpClient>(relaxed = true),
            json = Json { ignoreUnknownKeys = true },
        )

        val wrongSongSynced = LrcLibTrackDto(
            id = 10L,
            trackName = "Separuh Nafas",
            artistName = "Dewa 19",
            duration = 268.0,
            syncedLyrics = "[00:05.00] Separuh nafasku terbang bersama dirimu",
            plainLyrics = "Separuh nafasku terbang bersama dirimu",
        )
        val rightSongPlain = LrcLibTrackDto(
            id = 20L,
            trackName = "Separuh Aku",
            artistName = "NOAH",
            duration = 268.0,
            syncedLyrics = null,
            plainLyrics = "Dan terjadi lagi kisah lama yang terulang kembali",
        )

        val chosen = client.selectBestSearchMatch(
            results = listOf(wrongSongSynced, rightSongPlain),
            cleanTitle = "Separuh Aku",
            cleanArtist = "NOAH",
            targetDurationSec = 268,
        )
        assertNotNull(chosen)
        assertEquals(20L, chosen?.id)

        // Duration drifts by 20s (> 8s) -> synced lyrics MUST downgrade to plain lyrics
        val driftedSynced = LrcLibTrackDto(
            id = 30L,
            trackName = "Monokrom",
            artistName = "Tulus",
            duration = 235.0,
            syncedLyrics = "[00:05.00] Lembaran foto hitam putih\n[00:10.00] Aku coba ingat lagi warna bajumu kala itu",
            plainLyrics = null,
        )
        val downgraded = client.selectBestSearchMatch(
            results = listOf(driftedSynced),
            cleanTitle = "Monokrom",
            cleanArtist = "Tulus",
            targetDurationSec = 215,
        )
        assertNotNull(downgraded)
        assertNull("Synced lyrics must be stripped when duration differs by > 8s", downgraded?.syncedLyrics)
        assertEquals(
            "Lembaran foto hitam putih\nAku coba ingat lagi warna bajumu kala itu",
            downgraded?.plainLyrics,
        )
    }

    @Test
    fun localAudioFilter_matchesMultiWordQueriesAcrossTitleArtistAndAlbum() {
        val kingGnu = Track(
            id = "local:7",
            title = "Hakujitsu",
            artistName = "King Gnu",
            albumName = "CEREMONY",
            albumId = "local_album:1",
            durationSec = 276,
            artworkUrl = "",
            streamUrl = "content://media/external/audio/media/7",
            downloadUrl = "",
            isDownloadAllowed = false,
            localFolderName = "JPop",
        )
        val other = Track(
            id = "local:8",
            title = "Monokrom",
            artistName = "Tulus",
            albumName = "Monokrom",
            albumId = "local_album:2",
            durationSec = 214,
            artworkUrl = "",
            streamUrl = "content://media/external/audio/media/8",
            downloadUrl = "",
            isDownloadAllowed = false,
            localFolderName = "Indo",
        )

        val matched = MediaStoreTrackMapper.filterTracks(listOf(kingGnu, other), "King Gnu Hakujitsu")
        assertEquals(listOf(kingGnu.id), matched.map { it.id })

        val matchedAlbum = MediaStoreTrackMapper.filterTracks(listOf(kingGnu, other), "King Gnu CEREMONY")
        assertEquals(listOf(kingGnu.id), matchedAlbum.map { it.id })
    }

    @Test
    fun lyricsRepository_negativeCachesUnavailableTracksAndClearsOnForceRefresh() = runTest {
        val lyricsDao = mockk<LyricsDao>(relaxed = true)
        val lrcLibClient = mockk<LrcLibClient>()
        var clockMs = 1_000_000L
        val repository = LyricsRepositoryImpl(
            lyricsDao = lyricsDao,
            lrcLibClient = lrcLibClient,
            nowMs = { clockMs },
        )
        val sample = track(id = "missing-1", title = "Instrumental Demo", artist = "Indie Artist")
        coEvery { lyricsDao.getLyrics(sample.id) } returns null
        coEvery { lrcLibClient.fetchLyrics(sample) } returns null

        // First call hits remote and caches negative result
        repository.observeLyrics(sample).test {
            assertEquals(LyricsState.Loading, awaitItem())
            assertEquals(LyricsState.Unavailable, awaitItem())
            awaitComplete()
        }

        // Second call within 24h hits negative cache without calling remote
        clockMs += 60_000L
        repository.observeLyrics(sample).test {
            assertEquals(LyricsState.Unavailable, awaitItem())
            awaitComplete()
        }
        coVerify(exactly = 1) { lrcLibClient.fetchLyrics(sample) }

        // Explicit forceRefresh bypasses negative cache and re-fetches
        coEvery { lrcLibClient.fetchLyrics(sample) } returns LrcLibResponse(
            syncedLrc = "[00:02.00] Found now",
            plainLyrics = "Found now",
            isInstrumental = false,
        )
        repository.observeLyrics(sample, forceRefresh = true).test {
            assertEquals(LyricsState.Loading, awaitItem())
            val state = awaitItem()
            assertTrue(state is LyricsState.Available)
            awaitComplete()
        }
        coVerify(exactly = 2) { lrcLibClient.fetchLyrics(sample) }
    }

    @Test
    fun coreSongTitleDeduplicator_detectVersionBucketAndPreserveFlagWorkAsExpected() {
        assertEquals(
            CoreSongTitleDeduplicator.TrackVersionBucket.LIVE,
            CoreSongTitleDeduplicator.detectVersionBucket("Monokrom (Live)"),
        )
        assertEquals(
            CoreSongTitleDeduplicator.TrackVersionBucket.SPED_UP_SLOWED,
            CoreSongTitleDeduplicator.detectVersionBucket("Monokrom (Sped Up 8D)"),
        )
        assertEquals(
            CoreSongTitleDeduplicator.TrackVersionBucket.ACOUSTIC,
            CoreSongTitleDeduplicator.detectVersionBucket("Monokrom (Akustik)"),
        )
        assertEquals(
            CoreSongTitleDeduplicator.TrackVersionBucket.STUDIO,
            CoreSongTitleDeduplicator.detectVersionBucket("Monokrom"),
        )
    }
}
