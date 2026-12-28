package com.mood.app.domain.lyrics

import com.mood.app.data.remote.lyrics.LrcLibTrackDto
import com.mood.app.data.remote.lyrics.OkHttpLrcLibClient
import com.mood.app.domain.model.LyricLine
import io.mockk.mockk
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserAndLrcLibClientTest {

    @Test
    fun parseSyncedLyrics_parsesTimestampsSortsChronologicallyAndIgnoresMetadata() {
        val rawLrc = """
            [ar:Example Artist]
            [ti:Example Song]
            [00:12.00][01:05.50] Chorus line
            [00:05.250] Opening verse
            [00:08.5] Second verse
            [00:15.00]
        """.trimIndent()

        val lines = LrcParser.parseSyncedLyrics(rawLrc)

        assertEquals(
            listOf(
                LyricLine(timestampMs = 5_250L, text = "Opening verse"),
                LyricLine(timestampMs = 8_500L, text = "Second verse"),
                LyricLine(timestampMs = 12_000L, text = "Chorus line"),
                LyricLine(timestampMs = 65_500L, text = "Chorus line"),
            ),
            lines,
        )
    }

    @Test
    fun findActiveLineIndex_appliesLeadTimeAndBinarySearchesBoundaries() {
        val lines = listOf(
            LyricLine(timestampMs = 5_000L, text = "Line 1"),
            LyricLine(timestampMs = 10_000L, text = "Line 2"),
            LyricLine(timestampMs = 20_000L, text = "Line 3"),
        )

        assertEquals(-1, LrcParser.findActiveLineIndex(emptyList(), 5_000L))
        assertEquals(-1, LrcParser.findActiveLineIndex(lines, 4_800L))
        assertEquals(0, LrcParser.findActiveLineIndex(lines, 4_850L))
        assertEquals(0, LrcParser.findActiveLineIndex(lines, 9_800L))
        assertEquals(1, LrcParser.findActiveLineIndex(lines, 9_850L))
        assertEquals(2, LrcParser.findActiveLineIndex(lines, 35_000L))
    }

    @Test
    fun cleanTrackQuery_stripsYouTubeUploadSuffixesAndLeadingArtistPrefix() {
        val (title1, artist1) = LrcParser.cleanTrackQuery(
            title = "Taylor Swift - Cruel Summer (Official Music Video)",
            artistName = "Taylor Swift - Topic",
        )
        assertEquals("Cruel Summer", title1)
        assertEquals("Taylor Swift", artist1)

        val (title2, artist2) = LrcParser.cleanTrackQuery(
            title = "Midnight Rain [Official Lyric Video] (feat. Someone)",
            artistName = "ArtistVEVO",
        )
        assertEquals("Midnight Rain", title2)
        assertEquals("Artist", artist2)
    }

    @Test
    fun selectBestSearchMatch_prefersSyncedLyricsAndClosestDuration() {
        val client = OkHttpLrcLibClient(
            okHttpClient = mockk<OkHttpClient>(relaxed = true),
            json = Json { ignoreUnknownKeys = true },
        )

        val emptyCandidate = LrcLibTrackDto(id = 1L, duration = 200.0)
        val plainClosest = LrcLibTrackDto(id = 2L, duration = 200.0, plainLyrics = "Plain")
        val syncedFar = LrcLibTrackDto(id = 3L, duration = 240.0, syncedLyrics = "[00:01.00] Far")
        val syncedClose = LrcLibTrackDto(id = 4L, duration = 198.0, syncedLyrics = "[00:01.00] Close")

        val chosen = client.selectBestSearchMatch(
            candidates = listOf(emptyCandidate, plainClosest, syncedFar, syncedClose),
            targetDurationSec = 200,
        )

        assertEquals(4L, chosen?.id)
        assertNull(client.selectBestSearchMatch(listOf(emptyCandidate), targetDurationSec = 200))
    }

    @Test
    fun isLabelUploader_delegatesToOfficialChannelClassifierAndLrcAggregators() {
        assertTrue(LrcParser.isLabelUploader("Musica Studio's"))
        assertTrue(LrcParser.isLabelUploader("HITS Records and Mahalini"))
        assertTrue(LrcParser.isLabelUploader("88rising"))
        assertTrue(LrcParser.isLabelUploader("THE FIRST TAKE"))
        assertTrue(LrcParser.isLabelUploader("Genius"))
        assertTrue(LrcParser.isLabelUploader("starshipTV"))
        assertTrue(LrcParser.isLabelUploader("Stone Music Entertainment"))
        assertTrue(LrcParser.isLabelUploader("Trinity Optima"))
        assertFalse(LrcParser.isLabelUploader("Tulus"))
    }

    @Test
    fun lyricSnippetMatcher_matchesIndonesianColloquialismsInSecondaryPass() {
        val plain = """
            Hati-hati di jalan menuju pulang
            Aku tidak tau yang ada di sini
            Rasanya sedih banget malam ini
        """.trimIndent()

        assertEquals(
            "Hati-hati di jalan menuju pulang",
            LyricSnippetMatcher.findMatchingSnippet("hati2 dijalan", plain, null),
        )
        assertEquals(
            "Aku tidak tau yang ada di sini",
            LyricSnippetMatcher.findMatchingSnippet("aku gak tau yg ada disini", plain, null),
        )
        assertEquals(
            "Rasanya sedih banget malam ini",
            LyricSnippetMatcher.findMatchingSnippet("sedih bgt", plain, null),
        )
    }
}

