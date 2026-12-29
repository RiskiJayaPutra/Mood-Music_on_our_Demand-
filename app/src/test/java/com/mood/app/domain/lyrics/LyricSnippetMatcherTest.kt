package com.mood.app.domain.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricSnippetMatcherTest {

    @Test
    fun findMatchingSnippet_matchesRomajiAgainstJapaneseKanaAndMixedKanjiLines() {
        val japaneseLyrics = """
            [00:10.00] いつものように笑ってたんだ
            [00:15.00] きっとまた会えるよね
            [00:20.00] ありがとう さようなら
        """.trimIndent()

        // Pure kana prefix compact match
        assertEquals(
            "いつものように笑ってたんだ",
            LyricSnippetMatcher.findMatchingSnippet(
                query = "itsumo no you ni",
                plainLyrics = null,
                syncedLrc = japaneseLyrics,
            ),
        )

        // Mixed Kana + Kanji ordered romanized pass ("笑" stays Kanji while "itsumo no you ni" & "tteta" romanize)
        assertEquals(
            "いつものように笑ってたんだ",
            LyricSnippetMatcher.findMatchingSnippet(
                query = "itsumo no you ni waratteta",
                plainLyrics = null,
                syncedLrc = japaneseLyrics,
            ),
        )

        // Exact pure-kana line match
        assertEquals(
            "ありがとう さようなら",
            LyricSnippetMatcher.findMatchingSnippet(
                query = "arigatou sayounara",
                plainLyrics = null,
                syncedLrc = japaneseLyrics,
            ),
        )

        // Unrelated Latin query must NOT falsely match
        assertNull(
            LyricSnippetMatcher.findMatchingSnippet(
                query = "never gonna give you up",
                plainLyrics = null,
                syncedLrc = japaneseLyrics,
            ),
        )
    }

    @Test
    fun findMatchingSnippet_matchesRomajiAgainstKoreanHangulPlainAndSyncedLyrics() {
        val koreanPlain = """
            오늘도 너를 생각해
            사랑해요 너무 보고 싶어
            밤하늘의 별처럼
        """.trimIndent()

        assertEquals(
            "사랑해요 너무 보고 싶어",
            LyricSnippetMatcher.findMatchingSnippet(
                query = "saranghaeyo neomu bogo sipeo",
                plainLyrics = koreanPlain,
                syncedLrc = null,
            ),
        )

        val koreanSynced = """
            [00:21.50] 사랑해요 너무 보고 싶어
        """.trimIndent()

        assertEquals(
            "사랑해요 너무 보고 싶어",
            LyricSnippetMatcher.findMatchingSnippet(
                query = "bogo sipeo",
                plainLyrics = null,
                syncedLrc = koreanSynced,
            ),
        )

        assertNull(
            LyricSnippetMatcher.findMatchingSnippet(
                query = "mianhae gajima",
                plainLyrics = koreanPlain,
                syncedLrc = null,
            ),
        )
    }

    @Test
    fun findMatchingSnippet_matchesRomajiViaDirectHiraganaConversionIncludingKatakanaLyrics() {
        val katakanaAndKanaLyrics = """
            コーヒーの香りがする朝に
            ずっとそばにいてほしい
        """.trimIndent()

        assertEquals(
            "ずっとそばにいてほしい",
            LyricSnippetMatcher.findMatchingSnippet(
                query = "zutto soba ni ite",
                plainLyrics = katakanaAndKanaLyrics,
                syncedLrc = null,
            ),
        )

        assertEquals(
            "コーヒーの香りがする朝に",
            LyricSnippetMatcher.findMatchingSnippet(
                query = "koohii no",
                plainLyrics = katakanaAndKanaLyrics,
                syncedLrc = null,
            ),
        )
    }
}
