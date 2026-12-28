package com.mood.app.feature.search

import com.mood.app.domain.lyrics.LyricSnippetMatcher
import com.mood.app.domain.model.CachedLyricText
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.model.SearchFilterType
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.SearchTracksByLyricsUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchByLyricsTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun track(
        id: String,
        title: String,
        artist: String = "Official Artist",
        tier: ChannelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 235,
        artworkUrl = "https://lh3.googleusercontent.com/$id=w544-h544",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = "https://www.youtube.com/watch?v=$id",
        isDownloadAllowed = true,
        channelTrustTier = tier,
    )

    // -------------------------------------------------------------------------
    // LyricSnippetMatcher unit tests
    // -------------------------------------------------------------------------

    @Test
    fun escapeSqlLike_escapesBackslashPercentAndUnderscoreInOrder() {
        val raw = """100% pure_love \ forever"""
        val escaped = LyricSnippetMatcher.escapeSqlLike(raw)
        assertEquals("""100\% pure\_love \\ forever""", escaped)
    }

    @Test
    fun cleanLyricQuery_stripsNoiseKeywordsQuotesAndExtraSpaces() {
        assertEquals(
            "sudah di kepala dua",
            LyricSnippetMatcher.cleanLyricQuery("""  lirik lagu "sudah di kepala dua"  """),
        )
        assertEquals(
            "cause all of me loves all of you",
            LyricSnippetMatcher.cleanLyricQuery("cause all of me loves all of you (lyrics)"),
        )
    }

    @Test
    fun isLikelyLyricQuery_distinguishesLyricPhrasesFromTitleArtistQueries() {
        assertTrue(LyricSnippetMatcher.isLikelyLyricQuery("sudah di kepala dua harus mulai dari mana"))
        assertTrue(LyricSnippetMatcher.isLikelyLyricQuery("lirik kepala dua"))
        assertTrue(LyricSnippetMatcher.isLikelyLyricQuery("all of me lyrics"))

        assertFalse(LyricSnippetMatcher.isLikelyLyricQuery("Tulus"))
        assertFalse(LyricSnippetMatcher.isLikelyLyricQuery("Hati-Hati di Jalan"))
        assertFalse(LyricSnippetMatcher.isLikelyLyricQuery("Tulus - Hati-Hati di Jalan"))
        assertFalse(LyricSnippetMatcher.isLikelyLyricQuery("lirik"))
    }

    @Test
    fun findMatchingSnippet_matchesPlainSyncedCompactAndMultiLineTokenOverlap() {
        val plain = """
            [Verse 1]
            Sudah di kepala dua
            Harus mulai dari mana?
            Ambisiku bergejolak, antusias tak karuan
            Hati-hati di jalan menuju pulang
        """.trimIndent()

        // Tier 1: exact normalized match
        val exact = LyricSnippetMatcher.findMatchingSnippet(
            query = "sudah di kepala dua",
            plainLyrics = plain,
            syncedLrc = null,
        )
        assertEquals("Sudah di kepala dua", exact)

        // Tier 1 from synced LRC when plain lyrics absent
        val synced = """
            [00:12.30] Sudah di kepala dua
            [00:16.50] Harus mulai dari mana?
        """.trimIndent()
        val fromSynced = LyricSnippetMatcher.findMatchingSnippet(
            query = "harus mulai dari mana",
            plainLyrics = null,
            syncedLrc = synced,
        )
        assertEquals("Harus mulai dari mana?", fromSynced)

        // Tier 2: compact space-insensitive Indonesian spelling
        val compact = LyricSnippetMatcher.findMatchingSnippet(
            query = "hatihati dijalan menuju pulang",
            plainLyrics = plain,
            syncedLrc = null,
        )
        assertEquals("Hati-hati di jalan menuju pulang", compact)

        // Tier 3: >= 65% token overlap across adjacent lines
        val overlap = LyricSnippetMatcher.findMatchingSnippet(
            query = "kepala dua harus mulai kemana",
            plainLyrics = plain,
            syncedLrc = null,
        )
        assertNotNull(overlap)
        assertTrue(overlap!!.contains("Sudah di kepala dua"))

        // Non-matching query returns null
        assertNull(
            LyricSnippetMatcher.findMatchingSnippet(
                query = "never gonna give you up",
                plainLyrics = plain,
                syncedLrc = null,
            ),
        )
    }

    // -------------------------------------------------------------------------
    // SearchTracksByLyricsUseCase 3-stage tests
    // -------------------------------------------------------------------------

    @Test
    fun useCase_confirmsLocalCacheAndRemoteOfficialViaLrcLibAndDeduplicatesFanUploads() = runTest {
        val localTrack = track("local-1", "Takut", "Idgitaf", ChannelTrustTier.OFFICIAL_ART_TRACK)
        val fanDuplicate = track("fan-1", "Hati-Hati di Jalan (Lirik)", "Channel Lirik", ChannelTrustTier.NON_OFFICIAL)
        val officialRemote = track("off-1", "Hati-Hati di Jalan", "Tulus", ChannelTrustTier.OFFICIAL_ART_TRACK)
        val unconfirmedRemote = track("off-2", "Monokrom", "Tulus", ChannelTrustTier.OFFICIAL_ART_TRACK)

        val lyricsRepository = mockk<LyricsRepository>()
        coEvery { lyricsRepository.searchCachedLyricsBySnippet(any(), any()) } returns listOf(
            CachedLyricText(
                trackId = localTrack.id,
                plainLyrics = "Sudah di kepala dua\nHarus mulai dari mana?",
                syncedLrc = null,
                isInstrumental = false,
            ),
        )
        coEvery { lyricsRepository.getOrFetchRawLyrics(officialRemote) } returns CachedLyricText(
            trackId = officialRemote.id,
            plainLyrics = "Sudah di kepala dua\nHati-hati di jalan",
            syncedLrc = null,
            isInstrumental = false,
        )
        coEvery { lyricsRepository.getOrFetchRawLyrics(unconfirmedRemote) } returns CachedLyricText(
            trackId = unconfirmedRemote.id,
            plainLyrics = "Lembaran foto hitam putih",
            syncedLrc = null,
            isInstrumental = false,
        )

        val musicRepo = mockk<MusicRepository>()
        coEvery { musicRepo.searchTracksByLyrics("sudah di kepala dua", any()) } returns Result.success(
            listOf(unconfirmedRemote, fanDuplicate, officialRemote),
        )

        val useCase = SearchTracksByLyricsUseCase(
            musicRepository = musicRepo,
            lyricsRepository = lyricsRepository,
        )

        val result = useCase(
            rawQuery = "lirik sudah di kepala dua",
            cachedTracksById = mapOf(localTrack.id to localTrack),
            limit = 10,
        )

        assertTrue(result.isSuccess)
        val matches = result.getOrThrow()
        // Fan upload of "Hati-Hati di Jalan" must be collapsed into Official version
        assertEquals(3, matches.size)
        assertFalse(matches.any { it.track.id == fanDuplicate.id })

        // Both confirmed Official tracks must rank ahead of unconfirmed Official track
        assertTrue(matches[0].isConfirmedByLyrics)
        assertTrue(matches[1].isConfirmedByLyrics)
        assertFalse(matches[2].isConfirmedByLyrics)
        assertEquals(localTrack.id, matches[0].track.id)
        assertEquals("Sudah di kepala dua", matches[0].matchedSnippet)
        assertEquals(officialRemote.id, matches[1].track.id)
        assertEquals("Sudah di kepala dua", matches[1].matchedSnippet)
        assertEquals(unconfirmedRemote.id, matches[2].track.id)
    }

    @Test
    fun useCase_returnsLocalCacheResultsEvenWhenRemoteFails() = runTest {
        val localTrack = track("local-1", "Takut", "Idgitaf")
        val lyricsRepository = mockk<LyricsRepository>(relaxed = true)
        coEvery { lyricsRepository.searchCachedLyricsBySnippet(any(), any()) } returns listOf(
            CachedLyricText(
                trackId = localTrack.id,
                plainLyrics = null,
                syncedLrc = "[00:10.00] Sudah di kepala dua",
                isInstrumental = false,
            ),
        )
        val musicRepo = mockk<MusicRepository>()
        coEvery { musicRepo.searchTracksByLyrics(any(), any()) } returns Result.failure(RuntimeException("Offline"))

        val useCase = SearchTracksByLyricsUseCase(musicRepo, lyricsRepository)
        val result = useCase(
            rawQuery = "sudah di kepala dua",
            cachedTracksById = mapOf(localTrack.id to localTrack),
        )

        assertTrue(result.isSuccess)
        val matches = result.getOrThrow()
        assertEquals(1, matches.size)
        assertEquals(localTrack.id, matches.first().track.id)
        assertEquals("Sudah di kepala dua", matches.first().matchedSnippet)
        assertTrue(matches.first().isConfirmedByLyrics)
    }

    @Test
    fun useCase_preservesDistinctArtistsHomonymousSongsAndCarriesOverConfirmedSnippet() = runTest {
        val adeleHello = track("a-hello", "Hello", "Adele", ChannelTrustTier.OFFICIAL_ART_TRACK)
        val lionelHello = track("l-hello", "Hello", "Lionel Richie", ChannelTrustTier.OFFICIAL_ART_TRACK)
        val confirmedFan = track("fan-takut", "Takut (Lirik)", "Channel Lirik", ChannelTrustTier.NON_OFFICIAL)
        val officialTakut = track("off-takut", "Takut", "Idgitaf", ChannelTrustTier.OFFICIAL_ART_TRACK)

        val lyricsRepository = mockk<LyricsRepository>()
        coEvery { lyricsRepository.searchCachedLyricsBySnippet(any(), any()) } returns listOf(
            CachedLyricText(
                trackId = confirmedFan.id,
                plainLyrics = "Hello from the other side",
                syncedLrc = null,
                isInstrumental = false,
            ),
        )
        coEvery { lyricsRepository.getOrFetchRawLyrics(any()) } returns null

        val musicRepo = mockk<MusicRepository>()
        coEvery { musicRepo.searchTracksByLyrics(any(), any()) } returns Result.success(
            listOf(officialTakut, adeleHello, lionelHello),
        )

        val useCase = SearchTracksByLyricsUseCase(musicRepo, lyricsRepository)
        val matches = useCase(
            rawQuery = "hello from the other side",
            cachedTracksById = mapOf(confirmedFan.id to confirmedFan),
            limit = 10,
        ).getOrThrow()

        // Distinct artists' homonymous Official tracks are both preserved
        assertTrue(matches.any { it.track.id == adeleHello.id })
        assertTrue(matches.any { it.track.id == lionelHello.id })
        // Fan upload collapses into Official track while carrying over its confirmed snippet
        assertFalse(matches.any { it.track.id == confirmedFan.id })
        val takutMatch = matches.first { it.track.id == officialTakut.id }
        assertTrue(takutMatch.isConfirmedByLyrics)
        assertEquals("Hello from the other side", takutMatch.matchedSnippet)
    }

    // -------------------------------------------------------------------------
    // SearchViewModel integration tests (LYRICS tab + SONGS auto-detection)
    // -------------------------------------------------------------------------

    private fun createSearchViewModel(
        musicRepo: MusicRepository,
        lyricsRepository: LyricsRepository,
        playerRepo: PlayerRepository = mockk(relaxed = true),
    ): SearchViewModel {
        val authRepo = mockk<AuthRepository>()
        every { authRepo.currentUser } returns MutableStateFlow(
            UserProfile(uid = "u1", email = "user@mood.app", displayName = "Anang"),
        )
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepo.observeLikedTrackIds("u1") } returns flowOf(emptySet())
        every { libraryRepo.observeLikedTracks("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeHistory("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeTrackAffinities("u1") } returns flowOf(emptyList())
        every { libraryRepo.observePlaylists("u1") } returns flowOf(emptyList())
        every { libraryRepo.observeRecentSearches("u1") } returns flowOf(emptyList())

        val downloadRepo = mockk<DownloadRepository>(relaxed = true)
        every { downloadRepo.observeDownloadStates("u1") } returns flowOf(emptyMap())
        every { playerRepo.playbackState } returns MutableStateFlow(PlaybackState())

        val searchTracksUseCase = SearchTracksUseCase(musicRepo)
        val searchByLyricsUseCase = SearchTracksByLyricsUseCase(musicRepo, lyricsRepository)

        return SearchViewModel(
            searchTracksUseCase = searchTracksUseCase,
            musicRepository = musicRepo,
            authRepository = authRepo,
            libraryRepository = libraryRepo,
            downloadRepository = downloadRepo,
            playerRepository = playerRepo,
            toggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepo, libraryRepo),
            downloadTrackUseCase = DownloadTrackUseCase(authRepo, downloadRepo),
            searchNavigationCoordinator = null,
            localAudioRepository = mockk(relaxed = true),
            searchTracksByLyricsUseCase = searchByLyricsUseCase,
        )
    }

    @Test
    fun viewModel_lyricsFilterPopulatesMatchesWithSnippetsAndPlaysSelectedMatch() = runTest {
        val takut = track("takut-id", "Takut", "Idgitaf")
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getTrendingTracks(any(), any()) } returns Result.success(emptyList())
        coEvery { musicRepo.searchTracksByLyrics("sudah di kepala dua", any()) } returns Result.success(listOf(takut))

        val lyricsRepository = mockk<LyricsRepository>()
        coEvery { lyricsRepository.searchCachedLyricsBySnippet(any(), any()) } returns emptyList()
        coEvery { lyricsRepository.getOrFetchRawLyrics(takut) } returns CachedLyricText(
            trackId = takut.id,
            plainLyrics = "Sudah di kepala dua\nHarus mulai dari mana?",
            syncedLrc = null,
            isInstrumental = false,
        )

        val playerRepo = mockk<PlayerRepository>(relaxed = true)
        val vm = createSearchViewModel(musicRepo, lyricsRepository, playerRepo)
        advanceUntilIdle()

        vm.onFilterSelected(SearchFilterType.LYRICS)
        vm.onQueryChange("sudah di kepala dua")
        vm.submitQuery()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(SearchFilterType.LYRICS, state.selectedFilter)
        assertEquals(1, state.lyricResults.size)
        assertEquals(takut.id, state.lyricResults.first().track.id)
        assertEquals("Sudah di kepala dua", state.lyricResults.first().matchedSnippet)
        assertEquals("Sudah di kepala dua", state.lyricSnippetsByTrackId[takut.id])

        vm.playLyricResult(state.lyricResults.first())
        advanceUntilIdle()
        coVerify { playerRepo.playQueue(listOf(takut), 0) }
    }

    @Test
    fun viewModel_songsFilterAutoDetectsLyricPhraseAndPromotesConfirmedOfficialTrack() = runTest {
        val unrelated = track("other-1", "Random Track", "Some Artist")
        val takut = track("takut-id", "Takut", "Idgitaf")

        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getTrendingTracks(any(), any()) } returns Result.success(emptyList())
        coEvery {
            musicRepo.searchTracks("sudah di kepala dua harus mulai dari mana", null, 0, any())
        } returns Result.success(listOf(unrelated))
        coEvery {
            musicRepo.searchTracksByLyrics("sudah di kepala dua harus mulai dari mana", any())
        } returns Result.success(listOf(takut))

        val lyricsRepository = mockk<LyricsRepository>()
        coEvery { lyricsRepository.searchCachedLyricsBySnippet(any(), any()) } returns emptyList()
        coEvery { lyricsRepository.getOrFetchRawLyrics(takut) } returns CachedLyricText(
            trackId = takut.id,
            plainLyrics = "Sudah di kepala dua\nHarus mulai dari mana?",
            syncedLrc = null,
            isInstrumental = false,
        )

        val vm = createSearchViewModel(musicRepo, lyricsRepository)
        advanceUntilIdle()

        vm.onQueryChange("sudah di kepala dua harus mulai dari mana")
        vm.submitQuery()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(SearchFilterType.SONGS, state.selectedFilter)
        assertTrue(state.results.isNotEmpty())
        assertEquals(takut.id, state.results.first().id)
        assertNotNull(state.lyricSnippetsByTrackId[takut.id])
    }

    @Test
    fun viewModel_songsFilterSkipsLyricSearchForShortArtistQuery() = runTest {
        val tulusTrack = track("tulus-1", "Monokrom", "Tulus")
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        coEvery { musicRepo.getTrendingTracks(any(), any()) } returns Result.success(emptyList())
        coEvery {
            musicRepo.searchTracks("Tulus", null, 0, any())
        } returns Result.success(listOf(tulusTrack))

        val lyricsRepository = mockk<LyricsRepository>(relaxed = true)

        val vm = createSearchViewModel(musicRepo, lyricsRepository)
        advanceUntilIdle()

        vm.onQueryChange("Tulus")
        vm.submitQuery()
        advanceUntilIdle()

        assertEquals(listOf(tulusTrack), vm.uiState.value.results)
        assertTrue(vm.uiState.value.lyricSnippetsByTrackId.isEmpty())
        coVerify(exactly = 0) { musicRepo.searchTracksByLyrics(any(), any()) }
    }
}
