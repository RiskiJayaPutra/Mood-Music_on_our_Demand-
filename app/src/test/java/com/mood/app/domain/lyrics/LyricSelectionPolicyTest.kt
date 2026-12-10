package com.mood.app.domain.lyrics

import com.mood.app.domain.model.LyricLine
import com.mood.app.domain.model.TrackLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricSelectionPolicyTest {

    @Test
    fun toSelectableLines_parsesSyncedLyricsAndFiltersFillerGlyphs() {
        val lyrics = TrackLyrics(
            trackId = "yt_01",
            syncedLines = listOf(
                LyricLine(0L, "♪"),
                LyricLine(1_000L, "  First real line  "),
                LyricLine(3_000L, "   "),
                LyricLine(5_000L, "Second real line"),
                LyricLine(8_000L, "♫"),
            ),
            plainLyrics = null,
            isInstrumental = false,
        )

        val selectable = lyrics.toSelectableLines()
        assertEquals(2, selectable.size)
        assertEquals("First real line", selectable[0].text)
        assertEquals(1_000L, selectable[0].timestampMs)
        assertEquals("Second real line", selectable[1].text)
        assertEquals(5_000L, selectable[1].timestampMs)
    }

    @Test
    fun toSelectableLines_splitsPlainLyricsAndMarksStanzaBreaks() {
        val lyrics = TrackLyrics(
            trackId = "yt_02",
            syncedLines = emptyList(),
            plainLyrics = "Line one\r\nLine two\r\n\r\nChorus one\nChorus two",
            isInstrumental = false,
        )

        val selectable = lyrics.toSelectableLines()
        assertEquals(4, selectable.size)
        assertFalse(selectable[0].isStanzaBreakAfter)
        assertTrue(selectable[1].isStanzaBreakAfter)
        assertFalse(selectable[2].isStanzaBreakAfter)
        assertNull(selectable[0].timestampMs)
    }

    @Test
    fun toSelectableLines_returnsEmptyForInstrumentalTracks() {
        val lyrics = TrackLyrics(
            trackId = "yt_03",
            syncedLines = listOf(LyricLine(1_000L, "Ignored")),
            plainLyrics = "Ignored",
            isInstrumental = true,
        )
        assertTrue(lyrics.toSelectableLines().isEmpty())
    }

    @Test
    fun toggle_selectsContiguousTwoTapRangeAndTrimsOrDeselectsCleanly() {
        val lines = (0..7).map { idx -> SelectableLyricLine(idx, "Baris ke-$idx") }

        var state = LyricSelectionPolicy.startWith(1, lines)
        assertEquals(setOf(1), state.selectedIndices)

        // 2-tap range expansion 1..4 (4 lines <= MAX_LINES)
        state = LyricSelectionPolicy.toggle(state, 4, lines)
        assertEquals(setOf(1, 2, 3, 4), state.selectedIndices)
        assertNull(state.limitFeedback)
        assertEquals(
            listOf("Baris ke-1", "Baris ke-2", "Baris ke-3", "Baris ke-4"),
            LyricSelectionPolicy.selectedTexts(state, lines),
        )

        // Tap interior line 2 -> trims to 1..2
        state = LyricSelectionPolicy.toggle(state, 2, lines)
        assertEquals(setOf(1, 2), state.selectedIndices)

        // Tap min boundary 1 -> leaves only {2}
        state = LyricSelectionPolicy.toggle(state, 1, lines)
        assertEquals(setOf(2), state.selectedIndices)

        // Tap sole remaining line -> clears selection
        state = LyricSelectionPolicy.toggle(state, 2, lines)
        assertTrue(state.selectedIndices.isEmpty())
    }

    @Test
    fun toggle_reAnchorsCleanlyWhenRangeExceedsMaxFiveLines() {
        val lines = (0..9).map { idx -> SelectableLyricLine(idx, "Baris $idx") }
        val start = LyricSelectionPolicy.startWith(0, lines)

        val jumped = LyricSelectionPolicy.toggle(start, 6, lines)
        assertEquals(setOf(6), jumped.selectedIndices)
        assertNotNull(jumped.limitFeedback)
    }

    @Test
    fun toggle_enforces260CharCapWithoutCorruptingExistingSelection() {
        val longLine = "A".repeat(140)
        val lines = listOf(
            SelectableLyricLine(0, longLine),
            SelectableLyricLine(1, longLine),
        )
        val start = LyricSelectionPolicy.startWith(0, lines)
        val blocked = LyricSelectionPolicy.toggle(start, 1, lines)

        assertEquals(setOf(0), blocked.selectedIndices)
        assertNotNull(blocked.limitFeedback)
    }
}
