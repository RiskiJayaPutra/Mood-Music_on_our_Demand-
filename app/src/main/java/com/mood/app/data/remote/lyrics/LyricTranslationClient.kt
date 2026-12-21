package com.mood.app.data.remote.lyrics

import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.lyrics.LyricRomanizer
import com.mood.app.domain.model.LyricTranslationResult
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Lightweight HTTPS batch client translating lyric lines to Indonesian (`tl=id`) while
 * simultaneously requesting source romanization (`dt=rm`) for Japanese Kanji/Kana, Korean Hangul,
 * and Mandarin CJK lines. Merges missing romanizations with offline [LyricRomanizer].
 */
@Singleton
class LyricTranslationClient internal constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val baseEndpointUrl: String = DEFAULT_ENDPOINT_URL,
) {

    @Inject
    constructor(
        @MediaOkHttpClient okHttpClient: OkHttpClient,
        json: Json,
    ) : this(
        okHttpClient = okHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build(),
        json = json,
        baseEndpointUrl = DEFAULT_ENDPOINT_URL,
    )

    suspend fun translateLines(
        trackId: String,
        lines: List<String>,
        targetLang: String = LyricTranslationResult.DEFAULT_TARGET_LANG,
    ): Result<LyricTranslationResult> {
        if (lines.isEmpty()) {
            return Result.success(
                LyricTranslationResult(
                    trackId = trackId,
                    sourceLang = targetLang,
                    targetLang = targetLang,
                    translatedLines = emptyList(),
                    romanizedLines = emptyList(),
                ),
            )
        }

        return withContext(Dispatchers.IO) {
            try {
                val chunks = chunkLines(lines, MAX_CHUNK_CHARS)
                val allTranslated = ArrayList<String>(lines.size)
                val allRomanized = ArrayList<String>(lines.size)
                var detectedLang = ""

                for (chunk in chunks) {
                    val parsed = fetchChunk(chunk, targetLang)
                    if (detectedLang.isBlank() && parsed.sourceLang.isNotBlank()) {
                        detectedLang = parsed.sourceLang
                    }
                    for (idx in chunk.indices) {
                        val orig = chunk[idx]
                        val translated = parsed.translatedLines.getOrElse(idx) { "" }.trim()
                        val remoteRomanized = parsed.romanizedLines.getOrElse(idx) { "" }.trim()
                        val mergedRomanized = when {
                            remoteRomanized.isNotEmpty() && !remoteRomanized.equals(orig.trim(), ignoreCase = true) ->
                                remoteRomanized
                            else -> LyricRomanizer.romanizeLine(orig).orEmpty()
                        }
                        allTranslated += translated
                        allRomanized += mergedRomanized
                    }
                }

                Result.success(
                    LyricTranslationResult(
                        trackId = trackId,
                        sourceLang = detectedLang.ifBlank { "auto" },
                        targetLang = targetLang,
                        translatedLines = allTranslated,
                        romanizedLines = allRomanized,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    private fun fetchChunk(
        chunk: List<String>,
        targetLang: String,
    ): ParsedChunk {
        val joined = chunk.joinToString("\n")
        val url = baseEndpointUrl.toHttpUrl().newBuilder()
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", "auto")
            .addQueryParameter("tl", targetLang)
            .addQueryParameter("dt", "t")
            .addQueryParameter("dt", "rm")
            .build()

        val formBody = FormBody.Builder()
            .add("q", joined)
            .build()

        val request = Request.Builder()
            .url(url)
            .post(formBody)
            .header("User-Agent", "Mozilla/5.0")
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Gagal menerjemahkan lirik (HTTP ${response.code})")
            }
            val raw = response.body?.string()?.trim().orEmpty()
            if (raw.isEmpty()) {
                throw IOException("Respons terjemahan kosong")
            }
            return parseResponseJson(raw, chunk.size, json)
        }
    }

    internal data class ParsedChunk(
        val sourceLang: String,
        val translatedLines: List<String>,
        val romanizedLines: List<String>,
    )

    internal companion object {
        const val DEFAULT_ENDPOINT_URL = "https://translate.googleapis.com/translate_a/single"
        const val MAX_CHUNK_CHARS = 1_600

        fun chunkLines(lines: List<String>, maxChars: Int): List<List<String>> {
            val result = mutableListOf<List<String>>()
            var current = mutableListOf<String>()
            var currentLen = 0
            for (line in lines) {
                val addition = line.length + 1
                if (current.isNotEmpty() && currentLen + addition > maxChars) {
                    result += current
                    current = mutableListOf()
                    currentLen = 0
                }
                current += line
                currentLen += addition
            }
            if (current.isNotEmpty()) {
                result += current
            }
            return result
        }

        fun parseResponseJson(
            rawJson: String,
            expectedLineCount: Int,
            json: Json,
        ): ParsedChunk {
            val root = json.parseToJsonElement(rawJson) as? JsonArray
                ?: throw IOException("Format respons terjemahan tidak valid")

            val segments = root.getOrNull(0) as? JsonArray
                ?: throw IOException("Segmen terjemahan tidak ditemukan")

            val translatedBuilder = StringBuilder()
            val romanizedBuilder = StringBuilder()

            for (segmentElement in segments) {
                val row = segmentElement as? JsonArray ?: continue
                val translatedPart = (row.getOrNull(0) as? JsonPrimitive)?.contentOrNull
                if (translatedPart != null) {
                    translatedBuilder.append(translatedPart)
                }
                val sourceRomanizedPart = (row.getOrNull(3) as? JsonPrimitive)?.contentOrNull
                if (sourceRomanizedPart != null) {
                    if (romanizedBuilder.isNotEmpty()) romanizedBuilder.append('\n')
                    romanizedBuilder.append(sourceRomanizedPart)
                }
            }

            val detectedLang = (root.getOrNull(2) as? JsonPrimitive)?.contentOrNull.orEmpty()

            val translatedSplit = alignLines(translatedBuilder.toString(), expectedLineCount)
            val romanizedSplit = if (romanizedBuilder.isNotEmpty()) {
                alignLines(romanizedBuilder.toString(), expectedLineCount)
            } else {
                List(expectedLineCount) { "" }
            }

            return ParsedChunk(
                sourceLang = detectedLang,
                translatedLines = translatedSplit,
                romanizedLines = romanizedSplit,
            )
        }

        private fun alignLines(rawBlock: String, expectedCount: Int): List<String> {
            val split = rawBlock.replace("\r\n", "\n").split('\n')
            return List(expectedCount) { idx ->
                split.getOrElse(idx) { "" }.trim()
            }
        }
    }
}
