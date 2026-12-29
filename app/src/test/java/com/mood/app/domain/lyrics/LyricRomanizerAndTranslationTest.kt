package com.mood.app.domain.lyrics

import com.mood.app.data.remote.lyrics.LyricTranslationClient
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LyricRomanizerAndTranslationTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun romanizeLine_hiraganaAndKatakana_convertsToHepburnRomaji() {
        assertEquals("arigatou", LyricRomanizer.romanizeLine("ありがとう"))
        assertEquals("sayonara", LyricRomanizer.romanizeLine("さよなら"))
        assertEquals("kyou", LyricRomanizer.romanizeLine("きょう"))
        assertEquals("matta", LyricRomanizer.romanizeLine("まった"))
        assertEquals("koohii", LyricRomanizer.romanizeLine("コーヒー"))
    }

    @Test
    fun romanizeLine_koreanHangul_convertsToRevisedRomanization() {
        assertEquals("saranghae", LyricRomanizer.romanizeLine("사랑해"))
        assertEquals("annyeonghaseyo", LyricRomanizer.romanizeLine("안녕하세요"))
    }

    @Test
    fun scriptDetectors_distinguishLatinKanaHangulAndKanji() {
        assertFalse(LyricRomanizer.containsNonLatinScript("Hati-hati di jalan"))
        assertNull(LyricRomanizer.romanizeLine("Hati-hati di jalan"))
        assertTrue(LyricRomanizer.containsNonLatinScript("いつものように笑ってたんだ"))
        assertTrue(LyricRomanizer.containsCjkKanji("白日"))
        assertFalse(LyricRomanizer.containsCjkKanji("ありがとう"))
        assertTrue(LyricRomanizer.containsNonLatinScript("사랑해"))
    }

    @Test
    fun translationClient_parsesIndonesianTranslationAndKanjiRomanization() = runTest {
        val fakeResponse = """
            [
              [
                ["Tersenyum seperti biasa\n", "いつものように笑ってたんだ\n", null, null, 10],
                ["Mari melangkah maju", "前に進もう", null, null, 10],
                [null, null, null, "Itsumo no you ni warattetanda\nMae ni susumou"]
              ],
              null,
              "ja"
            ]
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(fakeResponse))

        val client = LyricTranslationClient(
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            baseEndpointUrl = server.url("/translate_a/single").toString(),
        )

        val result = client.translateLines(
            trackId = "hakujitsu",
            lines = listOf("いつものように笑ってたんだ", "前に進もう"),
            targetLang = "id",
        )

        assertTrue(result.isSuccess)
        val payload = result.getOrThrow()
        assertEquals("ja", payload.sourceLang)
        assertEquals("id", payload.targetLang)
        assertEquals(
            listOf("Tersenyum seperti biasa", "Mari melangkah maju"),
            payload.translatedLines,
        )
        assertEquals(
            listOf("Itsumo no you ni warattetanda", "Mae ni susumou"),
            payload.romanizedLines,
        )
    }

    @Test
    fun translationClient_fallsBackToLocalRomanizerWhenRemoteOmitsTransliteration() = runTest {
        val fakeResponse = """
            [
              [
                ["Aku mencintaimu", "사랑해", null, null, 10]
              ],
              null,
              "ko"
            ]
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(fakeResponse))

        val client = LyricTranslationClient(
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            baseEndpointUrl = server.url("/translate_a/single").toString(),
        )

        val payload = client.translateLines("kpop-1", listOf("사랑해")).getOrThrow()
        assertEquals(listOf("Aku mencintaimu"), payload.translatedLines)
        assertEquals(listOf("saranghae"), payload.romanizedLines)
    }

    @Test
    fun romajiToHiragana_convertsPhrasesDigraphsGeminatesAndMoraicN() {
        assertEquals("いつものように", LyricRomanizer.romajiToHiragana("itsumo no you ni"))
        assertEquals("いつものようにわらってた", LyricRomanizer.romajiToHiragana("itsumo no you ni waratteta"))
        assertEquals("しゃしちつきょりょにゃじゃ", LyricRomanizer.romajiToHiragana("sha shi chi tsu kyo ryo nya jya"))
        assertEquals("きっとゆっくりいっぱいいっしょまっちゃ", LyricRomanizer.romajiToHiragana("kitto yukkuri ippai issho matcha"))
        assertEquals("かんたん", LyricRomanizer.romajiToHiragana("kantan"))
        assertEquals("みんな", LyricRomanizer.romajiToHiragana("minna"))
        assertEquals("ん", LyricRomanizer.romajiToHiragana("nn"))
        assertEquals("しんあい", LyricRomanizer.romajiToHiragana("shin'ai"))
        assertEquals("こんにちわ", LyricRomanizer.romajiToHiragana("konnichiwa"))
        assertEquals("きみのなわ", LyricRomanizer.romajiToHiragana("kimi no na wa"))
    }

    @Test
    fun translationClient_returnsFailureOnHttpError() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))

        val client = LyricTranslationClient(
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            baseEndpointUrl = server.url("/translate_a/single").toString(),
        )

        val result = client.translateLines("err-1", listOf("Hello world"))
        assertTrue(result.isFailure)
        assertNotNull(result.exceptionOrNull())
    }
}
