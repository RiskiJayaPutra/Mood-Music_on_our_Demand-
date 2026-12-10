package com.mood.app.feature

import app.cash.turbine.test
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.local.media.MediaStoreTrackMapper
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.repository.LyricsRepositoryImpl
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.LyricLine
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.recommendation.SmartAutoPlaylistGenerator
import com.mood.app.domain.recommendation.SmartAutoPlaylistKind
import com.mood.app.feature.player.PlayerViewModel
import io.mockk.coVerify
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Wave4FlagshipFeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun smartAutoPlaylistGenerator_returnsEmptyWhenInputsAreEmpty() {
        val result = SmartAutoPlaylistGenerator.generate(
            affinities = emptyList(),
            likedTracks = emptyList(),
            nowMs = 100_000_000_000L,
        )
        assertTrue(result.isEmpty())
    }

    @Test
    fun smartAutoPlaylistGenerator_generatesAllThreeSmartMixesWithThresholdRules() {
        val nowMs = 2_000_000_000_000L
        val dayMs = 24L * 60L * 60L * 1_000L

        val recentTopTrack = sampleTrack("t_top", "Top Hit")
        val forgottenLikedTrack = sampleTrack("t_old_liked", "Old Favorite")
        val recentlyPlayedLikedTrack = sampleTrack("t_recent_liked", "Recent Favorite")
        val nightTrack = sampleTrack("t_night", "Midnight Acoustic")

        val affinities = listOf(
            TrackAffinity(
                track = recentTopTrack,
                positivePlayCount = 12,
                earlySkipCount = 0,
                totalListenMs = 2_400_000L,
                lastPlayedAt = nowMs - 2 * dayMs,
                lateNightListenMs = 60_000L,
            ),
            TrackAffinity(
                track = forgottenLikedTrack,
                positivePlayCount = 5,
                earlySkipCount = 0,
                totalListenMs = 900_000L,
                lastPlayedAt = nowMs - 20 * dayMs, // >= 14 days ago -> Forgotten Favorites
                lateNightListenMs = 0L,
            ),
            TrackAffinity(
                track = recentlyPlayedLikedTrack,
                positivePlayCount = 4,
                earlySkipCount = 0,
                totalListenMs = 700_000L,
                lastPlayedAt = nowMs - 10 * dayMs, // < 14 days ago -> NOT forgotten
                lateNightListenMs = 0L,
            ),
            TrackAffinity(
                track = nightTrack,
                positivePlayCount = 6,
                earlySkipCount = 0,
                totalListenMs = 1_100_000L,
                lastPlayedAt = nowMs - 1 * dayMs,
                lateNightListenMs = 850_000L, // Highest late-night listening
            ),
        )

        val mixes = SmartAutoPlaylistGenerator.generate(
            affinities = affinities,
            likedTracks = listOf(forgottenLikedTrack, recentlyPlayedLikedTrack),
            nowMs = nowMs,
        )

        assertEquals(3, mixes.size)

        val mostPlayed = mixes.first { it.kind == SmartAutoPlaylistKind.MOST_PLAYED }
        assertEquals("Paling Sering Diputar", mostPlayed.title)
        assertEquals("t_top", mostPlayed.tracks.first().id)

        val forgotten = mixes.first { it.kind == SmartAutoPlaylistKind.FORGOTTEN_FAVORITES }
        assertEquals("Favorit Terlupakan", forgotten.title)
        assertEquals(listOf("t_old_liked"), forgotten.tracks.map { it.id })

        val lateNight = mixes.first { it.kind == SmartAutoPlaylistKind.LATE_NIGHT_MIX }
        assertEquals("Mix Malam", lateNight.title)
        assertEquals(listOf("t_night", "t_top"), lateNight.tracks.map { it.id })
    }

    @Test
    fun userSettings_sanitizeLyricOffsetMs_clampsAndSnapsToQuarterSecondSteps() {
        assertEquals(0, UserSettings.sanitizeLyricOffsetMs(0))
        assertEquals(250, UserSettings.sanitizeLyricOffsetMs(200))
        assertEquals(-250, UserSettings.sanitizeLyricOffsetMs(-200))
        assertEquals(500, UserSettings.sanitizeLyricOffsetMs(510))
        assertEquals(UserSettings.MAX_LYRIC_OFFSET_MS, UserSettings.sanitizeLyricOffsetMs(5_000))
        assertEquals(UserSettings.MIN_LYRIC_OFFSET_MS, UserSettings.sanitizeLyricOffsetMs(-5_000))
    }

    @Test
    fun mediaStoreTrackMapper_detectsAudioFormatsAndExtractsFolderNames() {
        assertEquals("FLAC", MediaStoreTrackMapper.detectAudioFormatLabel("audio/flac", "01_intro.flac"))
        assertEquals("WAV", MediaStoreTrackMapper.detectAudioFormatLabel("audio/x-wav", "master.wav"))
        assertEquals("MP3", MediaStoreTrackMapper.detectAudioFormatLabel("audio/mpeg", "track.mp3"))
        assertEquals("M4A", MediaStoreTrackMapper.detectAudioFormatLabel("audio/mp4", "song.m4a"))
        assertEquals("OPUS", MediaStoreTrackMapper.detectAudioFormatLabel("audio/opus", "voice.opus"))
        assertEquals("OGG", MediaStoreTrackMapper.detectAudioFormatLabel("audio/ogg", "ambient.ogg"))
        assertEquals("FLAC", MediaStoreTrackMapper.detectAudioFormatLabel("audio/flac", null))
        assertNull(MediaStoreTrackMapper.detectAudioFormatLabel(null, "unknownfile"))

        assertEquals(
            "HiRes",
            MediaStoreTrackMapper.extractParentFolderName("Music/HiRes/", null),
        )
        assertEquals(
            "WhatsApp Audio",
            MediaStoreTrackMapper.extractParentFolderName(
                null,
                "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio/AUD-2026.opus",
            ),
        )
    }

    @Test
    fun mediaStoreTrackMapper_filtersExcludedFoldersCaseInsensitively() {
        val musicTrack = sampleTrack("local:1", "Acoustic").copy(
            localFolderName = "Music",
            audioFormatLabel = "FLAC",
        )
        val waTrack = sampleTrack("local:2", "Voice Note").copy(
            localFolderName = "WhatsApp Audio",
            audioFormatLabel = "OPUS",
        )
        val callTrack = sampleTrack("local:3", "Call Rec").copy(
            localFolderName = "Call Recordings",
            audioFormatLabel = "M4A",
        )
        val unknownFolderTrack = sampleTrack("local:4", "Loose Track").copy(
            localFolderName = null,
            audioFormatLabel = "MP3",
        )

        val filtered = MediaStoreTrackMapper.filterExcludedFolders(
            tracks = listOf(musicTrack, waTrack, callTrack, unknownFolderTrack),
            excludedFolders = setOf("whatsapp audio", "CALL RECORDINGS"),
        )

        assertEquals(listOf("local:1", "local:4"), filtered.map { it.id })
    }

    @Test
    fun mediaStoreTrackMapper_readsSiblingSidecarLrcFile() {
        val audioFile = File(tempFolder.root, "midnight_song.flac").apply { writeText("fake-audio") }
        File(tempFolder.root, "midnight_song.lrc").writeText(
            "[00:05.00] Hello from local LRC\n[00:12.50] Second synced line",
        )

        val rawLrc = MediaStoreTrackMapper.readSidecarLrcForAudioPath(audioFile.absolutePath)
        assertTrue(rawLrc != null && rawLrc.contains("Hello from local LRC"))
    }

    @Test
    fun lyricsRepositoryImpl_servesLocalSidecarLrcWithoutCallingRemoteLrcLib() = runTest {
        val lyricsDao = mockk<LyricsDao>(relaxed = true)
        val lrcLibClient = mockk<LrcLibClient>(relaxed = true)
        val localTrack = sampleTrack("local:77", "Local Ballad").copy(
            streamUrl = "file:///storage/emulated/0/Music/ballad.flac",
            catalogSource = TrackCatalogSource.LOCAL_DEVICE,
            channelTrustTier = ChannelTrustTier.LOCAL_DEVICE,
        )

        val repository = LyricsRepositoryImpl(
            lyricsDao = lyricsDao,
            lrcLibClient = lrcLibClient,
            nowMs = { 1_000L },
            localLrcReader = { "[00:04.00] Line A\n[00:08.00] Line B" },
        )

        repository.observeLyrics(localTrack).test {
            val state = awaitItem()
            assertTrue(state is LyricsState.Available)
            val lines = (state as LyricsState.Available).lyrics.syncedLines
            assertEquals(
                listOf(
                    LyricLine(4_000L, "Line A"),
                    LyricLine(8_000L, "Line B"),
                ),
                lines,
            )
            awaitComplete()
        }

        coVerify(exactly = 0) { lrcLibClient.fetchLyrics(any()) }
    }

    @Test
    fun playerViewModel_computeActiveLyricIndex_appliesPositiveAndNegativeTimingOffset() {
        val lines = listOf(
            LyricLine(5_000L, "Line 1"),
            LyricLine(10_000L, "Line 2"),
            LyricLine(15_000L, "Line 3"),
        )

        // At 9.2s with 0ms offset: still on Line 1 (index 0)
        assertEquals(0, PlayerViewModel.computeActiveLyricIndex(lines, positionMs = 9_200L, offsetMs = 0))

        // With +1000ms positive offset (effective 10.2s): advances to Line 2 (index 1)
        assertEquals(1, PlayerViewModel.computeActiveLyricIndex(lines, positionMs = 9_200L, offsetMs = 1_000))

        // At 10.5s with -1000ms negative offset (effective 9.5s): holds back on Line 1 (index 0)
        assertEquals(0, PlayerViewModel.computeActiveLyricIndex(lines, positionMs = 10_500L, offsetMs = -1_000))

        // At 500ms with -2000ms offset: clamps cleanly to 0ms -> -1 (before first line)
        assertEquals(-1, PlayerViewModel.computeActiveLyricIndex(lines, positionMs = 500L, offsetMs = -2_000))
    }

    private fun sampleTrack(id: String, title: String) = Track(
        id = id,
        title = title,
        artistName = "MOOD Artist",
        albumName = "MOOD Album",
        albumId = "alb_$id",
        durationSec = 200,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://stream.example.com/$id.m4a",
        downloadUrl = null,
        isDownloadAllowed = true,
    )
}
