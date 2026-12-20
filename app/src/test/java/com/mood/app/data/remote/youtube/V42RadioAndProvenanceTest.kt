package com.mood.app.data.remote.youtube

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.LikedTrackEntity
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.repository.MusicRepositoryImpl
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.MoodCategory
import com.mood.app.domain.model.Playlist
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.recommendation.CandidateProvenance
import com.mood.app.domain.recommendation.RecommendationContext
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.recommendation.TrackContextExtractor
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.RelatedTrackBundle
import com.mood.app.media.controller.PlayerControllerManager
import com.mood.app.media.controller.toMediaItem
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V42RadioAndProvenanceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: MoodDatabase
    private lateinit var libraryDao: LibraryDao
    private lateinit var downloadOwnershipDao: DownloadOwnershipDao
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var playbackPreferences: PlaybackPreferencesDataSource

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MoodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        libraryDao = database.libraryDao()
        downloadOwnershipDao = database.downloadOwnershipDao()

        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempFolder.root, "v42_radio_test_${System.nanoTime()}.preferences_pb") },
        )
        playbackPreferences = PlaybackPreferencesDataSource(dataStore)
    }

    @After
    fun tearDown() {
        database.close()
        dataStoreScope.cancel()
    }

    @Test
    fun canonicalRadioPlaylistUrl_buildsRdamvmAutoMixUrl() {
        assertEquals(
            "https://www.youtube.com/playlist?list=RDAMVMZaI2IlHwmgQ",
            YouTubeMapper.canonicalRadioPlaylistUrl("ZaI2IlHwmgQ"),
        )
        assertEquals(
            "https://www.youtube.com/playlist?list=RDAMVMabc123_XYZ",
            YouTubeMapper.canonicalRadioPlaylistUrl("  abc123_XYZ  "),
        )
    }

    @Test
    fun toTrack_andToTrackFromStreamInfo_mapViewCountAndClampNegativeToZero() {
        val positiveItem = StreamInfoItem(
            0,
            "https://music.youtube.com/watch?v=ZaI2IlHwmgQ",
            "Hati-Hati di Jalan",
            StreamType.VIDEO_STREAM,
        ).apply {
            uploaderName = "TULUS - Topic"
            duration = 242L
            viewCount = 87_654_321L
        }
        val unknownViewItem = StreamInfoItem(
            0,
            "https://music.youtube.com/watch?v=negView1234",
            "Monokrom",
            StreamType.VIDEO_STREAM,
        ).apply {
            uploaderName = "TULUS"
            duration = 214L
            viewCount = -1L
        }

        assertEquals(87_654_321L, YouTubeMapper.toTrack(positiveItem)!!.viewCount)
        assertEquals(0L, YouTubeMapper.toTrack(unknownViewItem)!!.viewCount)

        val positiveInfo = mockk<StreamInfo>(relaxed = true) {
            every { streamType } returns StreamType.VIDEO_STREAM
            every { duration } returns 242L
            every { isShortFormContent } returns false
            every { thumbnails } returns emptyList()
            every { uploadDate } returns null
            every { name } returns "Hati-Hati di Jalan"
            every { uploaderName } returns "TULUS"
            every { uploaderUrl } returns "https://www.youtube.com/channel/UC_TULUS"
            every { isUploaderVerified } returns true
            every { description } returns null
            every { category } returns "Music"
            every { uploaderSubscriberCount } returns 4_000_000L
            every { viewCount } returns 120_000_000L
        }
        val negativeInfo = mockk<StreamInfo>(relaxed = true) {
            every { streamType } returns StreamType.VIDEO_STREAM
            every { duration } returns 200L
            every { isShortFormContent } returns false
            every { thumbnails } returns emptyList()
            every { uploadDate } returns null
            every { name } returns "Monokrom"
            every { uploaderName } returns "TULUS"
            every { uploaderUrl } returns null
            every { isUploaderVerified } returns false
            every { description } returns null
            every { category } returns "Music"
            every { uploaderSubscriberCount } returns -1L
            every { viewCount } returns -1L
        }

        assertEquals(120_000_000L, YouTubeMapper.toTrackFromStreamInfo("ZaI2IlHwmgQ", positiveInfo)!!.viewCount)
        assertEquals(0L, YouTubeMapper.toTrackFromStreamInfo("negView1234", negativeInfo)!!.viewCount)
    }

    @Test
    fun tasteBridgeQuery_bridgesCompatibleTasteArtistAndNeverReturnsBarePopularSongsHits() {
        val seedIndo = sampleTrack(id = "seed-tulus", title = "Hati-Hati di Jalan", artistName = "TULUS")
        val englishLiked = sampleTrack(id = "liked-en", title = "Drivers License", artistName = "Olivia Rodrigo")
        val indoLiked = sampleTrack(id = "liked-id", title = "Bertaut", artistName = "Nadin Amizah")

        val bridgeQuery = NewPipeYouTubeMusicClient.buildTasteBridgeEnrichmentQuery(
            seedTrack = seedIndo,
            seedContext = TrackContextExtractor.extract(seedIndo),
            tasteSeedTracks = listOf(englishLiked, indoLiked),
        )
        assertEquals("Nadin Amizah TULUS", bridgeQuery)

        val neutralSeed = sampleTrack(id = "neutral-1", title = "Signal 9", artistName = "Monolith")
        val fallbackQuery = NewPipeYouTubeMusicClient.buildTasteBridgeEnrichmentQuery(
            seedTrack = neutralSeed,
            seedContext = TrackContextExtractor.extract(neutralSeed),
            tasteSeedTracks = emptyList(),
        )
        assertFalse(fallbackQuery.equals("popular songs hits", ignoreCase = true))
        assertTrue(fallbackQuery.contains("Monolith"))
    }

    @Test
    fun relatedTrackBundle_flowsProvenanceSourceRankAndCompatibleTasteSeedsThroughRepoAndPlayerController() = runTest {
        val seed = sampleTrack(id = "seed-indo", title = "Hati-Hati di Jalan", artistName = "TULUS")
        val likedEnglish = sampleTrack(id = "liked-en", title = "Drivers License", artistName = "Olivia Rodrigo")
        val likedSameArtist = sampleTrack(id = "liked-same", title = "Monokrom", artistName = "TULUS")
        val likedIndo1 = sampleTrack(id = "liked-id-1", title = "Bertaut", artistName = "Nadin Amizah")
        val likedIndo2 = sampleTrack(id = "liked-id-2", title = "Sial", artistName = "Mahalini")

        val userId = "user-v42-prov"
        listOf(likedEnglish, likedSameArtist, likedIndo1, likedIndo2).forEachIndexed { idx, track ->
            libraryDao.upsertLikedTrack(
                LikedTrackEntity(
                    userId = userId,
                    trackId = track.id,
                    trackSnapshotJson = track.toSnapshotJson(json),
                    likedAt = 10_000L - idx * 100L,
                ),
            )
        }

        val radioTrack = sampleTrack(id = "radio-1", title = "Tak Segampang Itu", artistName = "Anggi Marito")
        val directTrack = sampleTrack(id = "direct-1", title = "Komang", artistName = "Raim Laode")
        val expectedBundle = RelatedTrackBundle(
            tracks = listOf(radioTrack, directTrack),
            provenance = mapOf(
                radioTrack.id to CandidateProvenance.RADIO_MIX,
                directTrack.id to CandidateProvenance.DIRECT_RELATED,
            ),
            sourceRank = mapOf(
                radioTrack.id to 0,
                directTrack.id to 1,
            ),
        )

        var receivedTasteSeeds: List<Track> = emptyList()
        var receivedLimit = -1
        val fakeClient = object : YouTubeMusicClient {
            override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int) = emptyList<Track>()
            override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
            override suspend fun getCuratedPlaylistDetail(playlistId: String) = error("unused")
            override suspend fun getRelatedTrackBundle(
                track: Track,
                tasteSeedTracks: List<Track>,
                limit: Int,
            ): RelatedTrackBundle {
                receivedTasteSeeds = tasteSeedTracks
                receivedLimit = limit
                return expectedBundle
            }
        }
        val musicRepository = MusicRepositoryImpl(fakeClient)

        // Direct MusicRepositoryImpl check including limit clamping
        val directResult = musicRepository.getRelatedTrackBundle(seed, tasteSeedTracks = listOf(likedIndo1), limit = 0)
        assertTrue(directResult.isSuccess)
        assertEquals(expectedBundle, directResult.getOrThrow())
        assertEquals(1, receivedLimit)

        // End-to-end flow through PlayerControllerManager -> SpotifyStyleTrackRecommender
        val recommender = spyk(SpotifyStyleTrackRecommender())
        val contextSlot = slot<RecommendationContext>()
        val provenanceSlot = slot<Map<String, CandidateProvenance>>()
        val rankSlot = slot<Map<String, Int>>()
        every {
            recommender.recommendNext(
                context = capture(contextSlot),
                candidates = any(),
                candidateProvenance = capture(provenanceSlot),
                candidateSourceRank = capture(rankSlot),
                blockedTrackIds = any(),
                blockedArtists = any(),
            )
        } answers { callOriginal() }

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.hasNextMediaItem() } returns false
        every { fakePlayer.currentMediaItem } returns seed.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.duration } returns 242_000L

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = userId, email = "v42@mood.test", displayName = "V42"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            recommender = recommender,
            playerConnector = { fakePlayer },
        )

        try {
            controllerManager.playQueue(listOf(seed), startIndex = 0)
            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (controllerManager.playbackState.value.queue.size < 3) {
                        delay(15L)
                    }
                }
            }

            assertEquals(listOf(likedIndo1.id, likedIndo2.id), receivedTasteSeeds.map { it.id })
            assertEquals(expectedBundle.provenance, provenanceSlot.captured)
            assertEquals(expectedBundle.sourceRank, rankSlot.captured)
            assertEquals(expectedBundle.provenance, contextSlot.captured.candidateProvenance)
            assertEquals(expectedBundle.sourceRank, contextSlot.captured.candidateSourceRank)
            assertEquals(listOf(likedIndo1.id, likedIndo2.id), contextSlot.captured.additionalSeeds.map { it.id })
            assertTrue(controllerManager.playbackState.value.queue.map { it.id }.containsAll(listOf(seed.id, radioTrack.id, directTrack.id)))
        } finally {
            controllerManager.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun appendRecommendedTracksLocked_rejectsSameCoreSongDuplicateLikeHatiHatiDiJalan() = runTest {
        val originalTrack = sampleTrack(
            id = "tulus-orig",
            title = "Hati-Hati di Jalan",
            artistName = "TULUS",
        )
        val fanDuplicate = sampleTrack(
            id = "fan-dup-hati-hati",
            title = "TULUS - HATI HATI DIJALAN",
            artistName = "Musik Lirik",
        )
        val distinctTrack = sampleTrack(
            id = "nadin-bertaut",
            title = "Bertaut",
            artistName = "Nadin Amizah",
        )

        val musicRepository = MusicRepositoryImpl(
            object : YouTubeMusicClient {
                override suspend fun getTracksByMood(mood: MoodCategory, page: Int, pageSize: Int) = emptyList<Track>()
                override suspend fun getTrendingTracks(page: Int, pageSize: Int) = emptyList<Track>()
                override suspend fun searchTracks(query: String, mood: MoodCategory?, page: Int, pageSize: Int) = emptyList<Track>()
                override suspend fun getCuratedPlaylists(page: Int, pageSize: Int) = emptyList<Playlist>()
                override suspend fun getCuratedPlaylistDetail(playlistId: String) = error("unused")
                override suspend fun getRelatedTrackBundle(
                    track: Track,
                    tasteSeedTracks: List<Track>,
                    limit: Int,
                ): RelatedTrackBundle = RelatedTrackBundle(
                    tracks = listOf(fanDuplicate, distinctTrack),
                    provenance = mapOf(
                        fanDuplicate.id to CandidateProvenance.RADIO_MIX,
                        distinctTrack.id to CandidateProvenance.RADIO_MIX,
                    ),
                    sourceRank = mapOf(
                        fanDuplicate.id to 0,
                        distinctTrack.id to 1,
                    ),
                )
            },
        )

        // Force recommender output to include the duplicate so appendRecommendedTracksLocked itself is verified.
        val stubRecommender = mockk<SpotifyStyleTrackRecommender>(relaxed = true)
        every {
            stubRecommender.recommendNext(any(), any(), any(), any(), any(), any())
        } returns listOf(fanDuplicate, distinctTrack)

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns false
        every { fakePlayer.hasNextMediaItem() } returns false
        every { fakePlayer.currentMediaItem } returns originalTrack.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.duration } returns 242_000L

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-dedup", email = "dedup@mood.test", displayName = "Dedup"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = musicRepository,
            recommender = stubRecommender,
            playerConnector = { fakePlayer },
        )

        try {
            controllerManager.playQueue(listOf(originalTrack), startIndex = 0)
            withContext(Dispatchers.IO) {
                withTimeout(5_000L) {
                    while (controllerManager.playbackState.value.queue.size < 2) {
                        delay(15L)
                    }
                }
            }

            assertEquals(
                listOf(originalTrack.id, distinctTrack.id),
                controllerManager.playbackState.value.queue.map { it.id },
            )
        } finally {
            controllerManager.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    @Test
    fun nextTrackPreresolve_waitsUntilLast15SecondsAndSkipsEagerFetchOnStartAndTransition() = runTest {
        val track1 = sampleTrack(id = "ytTrack0001", title = "First Song", artistName = "TULUS")
        val track2 = sampleTrack(id = "ytTrack0002", title = "Second Song", artistName = "Nadin Amizah")
        val positionRef = AtomicLong(2_000L)
        val listenerSlot = slot<Player.Listener>()

        val fakePlayer = mockk<Player>(relaxed = true)
        every { fakePlayer.addListener(capture(listenerSlot)) } returns Unit
        every { fakePlayer.playbackState } returns Player.STATE_READY
        every { fakePlayer.isPlaying } returns true
        every { fakePlayer.currentPosition } answers { positionRef.get() }
        every { fakePlayer.duration } returns 200_000L
        every { fakePlayer.currentMediaItem } returns track1.toMediaItem()
        every { fakePlayer.currentMediaItemIndex } returns 0
        every { fakePlayer.mediaItemCount } returns 2
        every { fakePlayer.getMediaItemAt(0) } returns track1.toMediaItem()
        every { fakePlayer.getMediaItemAt(1) } returns track2.toMediaItem()
        every { fakePlayer.hasNextMediaItem() } returns true
        every { fakePlayer.repeatMode } returns Player.REPEAT_MODE_OFF
        every { fakePlayer.shuffleModeEnabled } returns false

        val authRepository = mockk<AuthRepository>()
        every { authRepository.currentUser } returns MutableStateFlow(
            UserProfile(uid = "user-preresolve", email = "pre@mood.test", displayName = "Pre"),
        )
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        coEvery { libraryRepository.recordHistory(any(), any()) } returns Unit
        val resolver = mockk<YouTubeAudioStreamResolver>(relaxed = true)
        coEvery { resolver.resolveAudioUrl(any()) } returns "https://rr1.googlevideo.com/audio.m4a"

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controllerManager = PlayerControllerManager(
            preferencesDataSource = playbackPreferences,
            libraryDao = libraryDao,
            downloadOwnershipDao = downloadOwnershipDao,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            json = json,
            scope = managerScope,
            mainDispatcher = Dispatchers.Unconfined,
            musicRepository = null,
            audioStreamResolver = resolver,
            playerConnector = { fakePlayer },
        )

        try {
            controllerManager.playQueue(listOf(track1, track2), startIndex = 0)
            listenerSlot.captured.onMediaItemTransition(
                track1.toMediaItem(),
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            )
            // Wait past one ticker cycle while 198s remain -> must NOT pre-resolve yet.
            withContext(Dispatchers.IO) { delay(700L) }
            coVerify(exactly = 0) { resolver.resolveAudioUrl(any()) }

            // Enter final 15 seconds (10s remaining) -> must pre-resolve next track once.
            positionRef.set(190_000L)
            coVerify(timeout = 2_500L, exactly = 1) { resolver.resolveAudioUrl(track2.streamUrl) }
        } finally {
            controllerManager.stopAndClearOnLogout()
            managerScope.cancel()
        }
    }

    private fun sampleTrack(
        id: String,
        title: String,
        artistName: String,
        durationSec: Int = 210,
    ): Track = Track(
        id = id,
        title = title,
        artistName = artistName,
        albumName = "YouTube Music",
        albumId = "",
        durationSec = durationSec,
        artworkUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        streamUrl = YouTubeMapper.canonicalWatchUrl(id),
        downloadUrl = YouTubeMapper.canonicalWatchUrl(id),
        isDownloadAllowed = true,
        channelTrustTier = ChannelTrustTier.OFFICIAL_ART_TRACK,
    )
}
