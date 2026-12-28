package com.mood.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mood.app.data.local.db.CachedLyricTranslationEntity
import com.mood.app.data.local.db.CachedLyricsEntity
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.HistoryEntity
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.LikedTrackEntity
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.db.UserDownloadEntity
import com.mood.app.data.local.db.UserPlaylistEntity
import com.mood.app.data.local.db.toSnapshotJson
import com.mood.app.data.local.db.toTrack
import com.mood.app.data.local.db.toTrackList
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoodLocalStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: MoodDatabase
    private lateinit var libraryDao: LibraryDao
    private lateinit var downloadOwnershipDao: DownloadOwnershipDao
    private lateinit var lyricsDao: LyricsDao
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
        lyricsDao = database.lyricsDao()

        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempFolder.root, "mood_playback_test.preferences_pb") },
        )
        playbackPreferences = PlaybackPreferencesDataSource(dataStore)
    }

    @After
    fun tearDown() {
        database.close()
        dataStoreScope.cancel()
    }

    @Test
    fun likedTracks_andUserDownloads_areIsolatedBetweenUserAAndUserB() = runTest {
        val trackA = sampleTrack(id = "track-1", title = "Sunset Drive")
        val trackB = sampleTrack(id = "track-2", title = "Night Rain")

        libraryDao.upsertLikedTrack(
            LikedTrackEntity(
                userId = "user-a",
                trackId = trackA.id,
                trackSnapshotJson = trackA.toSnapshotJson(json),
                likedAt = 1_000L,
            ),
        )
        libraryDao.upsertLikedTrack(
            LikedTrackEntity(
                userId = "user-b",
                trackId = trackB.id,
                trackSnapshotJson = trackB.toSnapshotJson(json),
                likedAt = 2_000L,
            ),
        )

        downloadOwnershipDao.upsertUserDownload(
            UserDownloadEntity(
                userId = "user-a",
                trackId = trackA.id,
                trackSnapshotJson = trackA.toSnapshotJson(json),
                createdAt = 1_000L,
            ),
        )
        downloadOwnershipDao.upsertUserDownload(
            UserDownloadEntity(
                userId = "user-b",
                trackId = trackB.id,
                trackSnapshotJson = trackB.toSnapshotJson(json),
                createdAt = 2_000L,
            ),
        )

        val userALiked = libraryDao.observeLikedTracks("user-a").first()
        val userBLiked = libraryDao.observeLikedTracks("user-b").first()
        assertEquals(listOf("track-1"), userALiked.map { it.trackId })
        assertEquals(trackA, userALiked.single().trackSnapshotJson.toTrack(json))
        assertEquals(listOf("track-2"), userBLiked.map { it.trackId })
        assertEquals(listOf("track-1"), libraryDao.observeLikedTrackIds("user-a").first())
        assertTrue(libraryDao.isTrackLiked("user-a", "track-1"))
        assertFalse(libraryDao.isTrackLiked("user-a", "track-2"))

        val userADownloads = downloadOwnershipDao.observeUserDownloads("user-a").first()
        val userBDownloads = downloadOwnershipDao.observeUserDownloads("user-b").first()
        assertEquals(listOf("track-1"), userADownloads.map { it.trackId })
        assertEquals(listOf("track-2"), userBDownloads.map { it.trackId })
    }

    @Test
    fun deleteUserDownload_reportsRemainingOwnerCountWhenAnotherUserOwnsSameTrack() = runTest {
        val sharedTrack = sampleTrack(id = "shared-track", title = "Shared Horizon")
        val snapshot = sharedTrack.toSnapshotJson(json)

        downloadOwnershipDao.upsertUserDownload(
            UserDownloadEntity(
                userId = "user-a",
                trackId = sharedTrack.id,
                trackSnapshotJson = snapshot,
                createdAt = 1_000L,
            ),
        )
        downloadOwnershipDao.upsertUserDownload(
            UserDownloadEntity(
                userId = "user-b",
                trackId = sharedTrack.id,
                trackSnapshotJson = snapshot,
                createdAt = 2_000L,
            ),
        )

        assertEquals(2, downloadOwnershipDao.countOwnersForTrack(sharedTrack.id))

        downloadOwnershipDao.deleteUserDownload(userId = "user-a", trackId = sharedTrack.id)

        assertEquals(1, downloadOwnershipDao.countOwnersForTrack(sharedTrack.id))
        assertTrue(downloadOwnershipDao.observeUserDownloads("user-a").first().isEmpty())
        assertEquals(listOf(sharedTrack.id), downloadOwnershipDao.observeUserDownloads("user-b").first().map { it.trackId })

        downloadOwnershipDao.deleteUserDownload(userId = "user-b", trackId = sharedTrack.id)

        assertEquals(0, downloadOwnershipDao.countOwnersForTrack(sharedTrack.id))
    }

    @Test
    fun replaceLikedTracksForUser_onlyAffectsTargetUserAndPreservesOtherUsers() = runTest {
        val track1 = sampleTrack(id = "t-1", title = "First")
        val track2 = sampleTrack(id = "t-2", title = "Second")
        val track3 = sampleTrack(id = "t-3", title = "Third")
        val track4 = sampleTrack(id = "t-4", title = "Fourth")

        libraryDao.upsertLikedTrack(LikedTrackEntity("user-a", track1.id, track1.toSnapshotJson(json), 100L))
        libraryDao.upsertLikedTrack(LikedTrackEntity("user-a", track2.id, track2.toSnapshotJson(json), 200L))
        libraryDao.upsertLikedTrack(LikedTrackEntity("user-b", track3.id, track3.toSnapshotJson(json), 300L))

        libraryDao.replaceLikedTracksForUser(
            userId = "user-a",
            items = listOf(
                LikedTrackEntity("user-a", track4.id, track4.toSnapshotJson(json), 400L),
            ),
        )

        val userALiked = libraryDao.observeLikedTracks("user-a").first()
        val userBLiked = libraryDao.observeLikedTracks("user-b").first()
        assertEquals(listOf("t-4"), userALiked.map { it.trackId })
        assertEquals(listOf("t-3"), userBLiked.map { it.trackId })
    }

    @Test
    fun playbackPreferences_clampsNegativeRestoredPositionToZeroAndScopesByUserId() = runTest {
        playbackPreferences.savePlaybackSnapshot(
            userId = "user-a",
            trackId = "track-a",
            positionMs = -500L,
            shuffleEnabled = true,
            repeatMode = RepeatMode.ALL,
        )
        playbackPreferences.savePlaybackSnapshot(
            userId = "user-b",
            trackId = "track-b",
            positionMs = 42_000L,
            shuffleEnabled = false,
            repeatMode = RepeatMode.ONE,
        )

        val snapshotA = playbackPreferences.readPlaybackSnapshot("user-a").first()
        val snapshotB = playbackPreferences.readPlaybackSnapshot("user-b").first()
        val snapshotUnset = playbackPreferences.readPlaybackSnapshot("user-c").first()

        assertEquals("track-a", snapshotA.trackId)
        assertEquals(0L, snapshotA.positionMs)
        assertTrue(snapshotA.shuffleEnabled)
        assertEquals(RepeatMode.ALL, snapshotA.repeatMode)

        assertEquals("track-b", snapshotB.trackId)
        assertEquals(42_000L, snapshotB.positionMs)
        assertFalse(snapshotB.shuffleEnabled)
        assertEquals(RepeatMode.ONE, snapshotB.repeatMode)

        assertNull(snapshotUnset.trackId)
        assertEquals(0L, snapshotUnset.positionMs)
        assertFalse(snapshotUnset.shuffleEnabled)
        assertEquals(RepeatMode.OFF, snapshotUnset.repeatMode)

        // Corrupt persisted negative position and invalid RepeatMode string should safely clamp/fallback.
        dataStore.edit { prefs ->
            prefs[longPreferencesKey("playback_user-corrupt_position_ms")] = -999L
            prefs[stringPreferencesKey("playback_user-corrupt_repeat_mode")] = "INVALID_MODE"
            prefs[stringPreferencesKey("playback_user-corrupt_track_id")] = "track-corrupt"
        }

        val corruptSnapshot = playbackPreferences.readPlaybackSnapshot("user-corrupt").first()
        assertEquals("track-corrupt", corruptSnapshot.trackId)
        assertEquals(0L, corruptSnapshot.positionMs)
        assertEquals(RepeatMode.OFF, corruptSnapshot.repeatMode)
    }

    @Test
    fun playlistsAndHistory_roundTripTrackSnapshotsAndRespectUserPartitioning() = runTest {
        val tracks = listOf(
            sampleTrack(id = "p-1", title = "One"),
            sampleTrack(id = "p-2", title = "Two"),
        )
        libraryDao.upsertPlaylist(
            UserPlaylistEntity(
                playlistId = "pl-1",
                userId = "user-a",
                name = "Focus Mix",
                description = "Coding beats",
                tracksJson = tracks.toSnapshotJson(json),
                updatedAt = 5_000L,
            ),
        )
        libraryDao.upsertPlaylist(
            UserPlaylistEntity(
                playlistId = "pl-1",
                userId = "user-b",
                name = "User B Mix",
                description = "",
                tracksJson = emptyList<Track>().toSnapshotJson(json),
                updatedAt = 6_000L,
            ),
        )

        val userAPlaylist = libraryDao.observePlaylist("user-a", "pl-1").first()
        assertEquals("Focus Mix", userAPlaylist?.name)
        assertEquals(tracks, userAPlaylist?.tracksJson?.toTrackList(json))

        libraryDao.replacePlaylistsForUser(
            userId = "user-a",
            items = emptyList(),
        )
        assertTrue(libraryDao.observePlaylists("user-a").first().isEmpty())
        assertEquals(1, libraryDao.observePlaylists("user-b").first().size)

        libraryDao.upsertHistory(HistoryEntity("user-a", "h-1", tracks[0].toSnapshotJson(json), 100L))
        libraryDao.upsertHistory(HistoryEntity("user-a", "h-2", tracks[1].toSnapshotJson(json), 200L))
        val history = libraryDao.observeHistory("user-a", limit = 1).first()
        assertEquals(listOf("h-2"), history.map { it.trackId })
    }

    @Test
    fun recordAffinitySignal_tracksPositiveAndEarlySkipCountsScopedByUserId() = runTest {
        val favTrack = sampleTrack("fav-1", "Midnight Vibes")
        val skippedTrack = sampleTrack("skip-1", "Quick Skip")

        libraryDao.recordAffinitySignal(
            userId = "user-a",
            trackId = favTrack.id,
            artistKey = "artist fav 1",
            trackSnapshotJson = favTrack.toSnapshotJson(json),
            isPositivePlay = true,
            isEarlySkip = false,
            playedDurationMs = 95_000L,
            timestampMs = 1_000L,
        )
        libraryDao.recordAffinitySignal(
            userId = "user-a",
            trackId = favTrack.id,
            artistKey = "artist fav 1",
            trackSnapshotJson = favTrack.toSnapshotJson(json),
            isPositivePlay = true,
            isEarlySkip = false,
            playedDurationMs = 120_000L,
            timestampMs = 2_000L,
        )
        libraryDao.recordAffinitySignal(
            userId = "user-a",
            trackId = skippedTrack.id,
            artistKey = "artist skip 1",
            trackSnapshotJson = skippedTrack.toSnapshotJson(json),
            isPositivePlay = false,
            isEarlySkip = true,
            playedDurationMs = 4_000L,
            timestampMs = 3_000L,
        )
        libraryDao.recordAffinitySignal(
            userId = "user-b",
            trackId = favTrack.id,
            artistKey = "artist fav 1",
            trackSnapshotJson = favTrack.toSnapshotJson(json),
            isPositivePlay = true,
            isEarlySkip = false,
            playedDurationMs = 40_000L,
            timestampMs = 4_000L,
        )

        val userAAffinities = libraryDao.observeTrackAffinities("user-a").first()
        val userBAffinities = libraryDao.observeTrackAffinities("user-b").first()
        assertEquals(2, userAAffinities.size)
        assertEquals(favTrack.id, userAAffinities.first().trackId)
        assertEquals(2, userAAffinities.first().positivePlayCount)
        assertEquals(215_000L, userAAffinities.first().totalListenMs)
        assertEquals(1, userAAffinities.last().earlySkipCount)
        assertEquals(1, userBAffinities.size)
        assertEquals(1, userBAffinities.first().positivePlayCount)
    }

    @Test
    fun lyricsDao_roundTripsCachedLyricsAndOverwritesOnUpsert() = runTest {
        assertNull(lyricsDao.getLyrics("yt_1"))

        val initial = CachedLyricsEntity(
            trackId = "yt_1",
            syncedLrc = "[00:01.00] Hello",
            plainLyrics = "Hello",
            isInstrumental = false,
            fetchedAt = 1_000L,
        )
        lyricsDao.upsertLyrics(initial)
        assertEquals(initial, lyricsDao.getLyrics("yt_1"))

        val updated = initial.copy(
            syncedLrc = null,
            plainLyrics = null,
            isInstrumental = true,
            fetchedAt = 2_000L,
        )
        lyricsDao.upsertLyrics(updated)
        assertEquals(updated, lyricsDao.getLyrics("yt_1"))
    }

    @Test
    fun libraryDao_recentSearchesDedupesTrimsToCapAndSupportsDeleteAndClear() = runTest {
        for (i in 1..18) {
            libraryDao.recordRecentSearchAndTrim(
                userId = "user-a",
                queryKey = "query $i",
                queryText = "Query $i",
                searchedAt = i * 1_000L,
                limit = 15,
            )
        }
        // Duplicate with different case updates timestamp cleanly without extra row
        libraryDao.recordRecentSearchAndTrim(
            userId = "user-a",
            queryKey = "query 1",
            queryText = "Query 1 Updated",
            searchedAt = 25_000L,
            limit = 15,
        )
        libraryDao.recordRecentSearchAndTrim(
            userId = "user-b",
            queryKey = "other",
            queryText = "Other",
            searchedAt = 1_000L,
            limit = 15,
        )

        val recentA = libraryDao.observeRecentSearches("user-a").first()
        assertEquals(15, recentA.size)
        assertEquals("Query 1 Updated", recentA.first().queryText)
        assertFalse(recentA.any { it.queryKey == "query 2" })

        libraryDao.deleteRecentSearch("user-a", "query 18")
        assertEquals(14, libraryDao.observeRecentSearches("user-a").first().size)

        libraryDao.clearRecentSearches("user-a")
        assertTrue(libraryDao.observeRecentSearches("user-a").first().isEmpty())
        assertEquals(1, libraryDao.observeRecentSearches("user-b").first().size)
    }

    @Test
    fun libraryDao_observeAllTrackAffinitiesReturnsUnboundedTailWhileCappedQueryStopsAt100() = runTest {
        for (i in 1..105) {
            val track = sampleTrack("aff-$i", "Title $i")
            libraryDao.recordAffinitySignal(
                userId = "user-unbounded",
                trackId = track.id,
                artistKey = "artist $i",
                trackSnapshotJson = track.toSnapshotJson(json),
                isPositivePlay = true,
                isEarlySkip = false,
                playedDurationMs = 30_000L,
                timestampMs = i * 1_000L,
            )
        }

        val capped = libraryDao.observeTrackAffinities("user-unbounded").first()
        val unbounded = libraryDao.observeAllTrackAffinities("user-unbounded").first()
        assertEquals(100, capped.size)
        assertEquals(105, unbounded.size)
    }

    @Test
    fun lyricsDao_trimTranslations_trimsCompositePkRowsAccuratelyByRowid() = runTest {
        lyricsDao.upsertTranslation(
            CachedLyricTranslationEntity("track-1", "en", "ja", "[]", "[]", fetchedAt = 100L),
        )
        lyricsDao.upsertTranslation(
            CachedLyricTranslationEntity("track-1", "id", "ja", "[]", "[]", fetchedAt = 300L),
        )
        lyricsDao.upsertTranslation(
            CachedLyricTranslationEntity("track-2", "id", "ko", "[]", "[]", fetchedAt = 200L),
        )

        lyricsDao.trimTranslations(maxRows = 2)

        assertNull(lyricsDao.getTranslation("track-1", "en"))
        assertEquals(300L, lyricsDao.getTranslation("track-1", "id")?.fetchedAt)
        assertEquals(200L, lyricsDao.getTranslation("track-2", "id")?.fetchedAt)
    }

    @Test
    fun libraryDao_getLikedTrackAndRecordHistoryAndTrim_workAtomically() = runTest {
        val track1 = sampleTrack("h-1", "One")
        val track2 = sampleTrack("h-2", "Two")
        val track3 = sampleTrack("h-3", "Three")

        libraryDao.upsertLikedTrack(LikedTrackEntity("u1", track1.id, track1.toSnapshotJson(json), 100L))
        assertEquals(track1.id, libraryDao.getLikedTrack("u1", track1.id)?.trackId)
        assertNull(libraryDao.getLikedTrack("u1", track2.id))

        libraryDao.recordHistoryAndTrim(HistoryEntity("u1", track1.id, track1.toSnapshotJson(json), 100L), maxRows = 2)
        libraryDao.recordHistoryAndTrim(HistoryEntity("u1", track2.id, track2.toSnapshotJson(json), 200L), maxRows = 2)
        libraryDao.recordHistoryAndTrim(HistoryEntity("u1", track3.id, track3.toSnapshotJson(json), 300L), maxRows = 2)

        val historyIds = libraryDao.observeHistory("u1", limit = 10).first().map { it.trackId }
        assertEquals(listOf(track3.id, track2.id), historyIds)
    }

    private fun sampleTrack(id: String, title: String) = Track(
        id = id,
        title = title,
        artistName = "Artist $id",
        albumName = "Album $id",
        albumId = "alb-$id",
        durationSec = 180,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://stream.example.com/$id.mp3",
        downloadUrl = "https://download.example.com/$id.mp3",
        isDownloadAllowed = true,
    )
}
