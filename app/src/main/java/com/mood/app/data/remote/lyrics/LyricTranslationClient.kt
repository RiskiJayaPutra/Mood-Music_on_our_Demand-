package com.mood.app.data.remote.lyrics

import com.mood.app.data.remote.awaitCancellableResponse
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.lyrics.LyricRomanizer
import com.mood.app.domain.model.LyricTranslationResult
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
 * and Mandarin CJK lines.
 *
 * Includes:
 * - Chorus / repeated-line deduplication (cuts network requests & enforces identical translations)
 * - Automatic newline drift detection with binary-split re-fetch to guarantee 1:1 line alignment
 * - Offline fallback to [LyricRomanizer] for missing Kana/Hangul romanization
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
                // 1. Deduplicate repeated lines (e.g. chorus) so we send fewer chars and get
                // 100% consistent translations across repeated sections.
                val uniqueLines = ArrayList<String>()
                val uniqueIndexByKey = LinkedHashMap<String, Int>()
                val originalToUniqueIdx = IntArray(lines.size) { -1 }

                lines.forEachIndexed { idx, raw ->
                    val normalized = raw.trim()
                    if (normalized.isEmpty()) {
                        originalToUniqueIdx[idx] = -1
                    } else {
                        val existing = uniqueIndexByKey[normalized]
                        if (existing != null) {
                            originalToUniqueIdx[idx] = existing
                        } else {
                            val newIdx = uniqueLines.size
                            uniqueLines += normalized
                            uniqueIndexByKey[normalized] = newIdx
                            originalToUniqueIdx[idx] = newIdx
                        }
                    }
                }

                if (uniqueLines.isEmpty()) {
                    return@withContext Result.success(
                        LyricTranslationResult(
                            trackId = trackId,
                            sourceLang = targetLang,
                            targetLang = targetLang,
                            translatedLines = List(lines.size) { "" },
                            romanizedLines = List(lines.size) { "" },
                        ),
                    )
                }

                val chunks = chunkLines(uniqueLines, MAX_CHUNK_CHARS)
                val uniqueTranslated = ArrayList<String>(uniqueLines.size)
                val uniqueRomanized = ArrayList<String>(uniqueLines.size)
                var detectedLang = ""
                val splitBudget = SplitBudget(MAX_SPLIT_REQUESTS)

                for (chunk in chunks) {
                    currentCoroutineContext().ensureActive()
                    val parsed = fetchChunkWithExactAlignment(chunk, targetLang, splitBudget)
                    if (detectedLang.isBlank() && parsed.sourceLang.isNotBlank()) {
                        detectedLang = parsed.sourceLang
                    }
                    for (idx in chunk.indices) {
                        val orig = chunk[idx]
                        val translated = parsed.translatedLines.getOrElse(idx) { "" }.trim()
                        val remoteRomanized = parsed.romanizedLines.getOrElse(idx) { "" }.trim()
                        val mergedRomanized = when {
                            remoteRomanized.isNotEmpty() && !remoteRomanized.equals(orig, ignoreCase = true) ->
                                remoteRomanized
                            else -> LyricRomanizer.romanizeLine(orig).orEmpty()
                        }
                        uniqueTranslated += translated
                        uniqueRomanized += mergedRomanized
                    }
                }

                // 2. Scatter deduplicated translations back to all original line indices (1:1).
                val finalTranslated = List(lines.size) { idx ->
                    val uIdx = originalToUniqueIdx[idx]
                    if (uIdx >= 0) uniqueTranslated.getOrElse(uIdx) { "" } else ""
                }
                val finalRomanized = List(lines.size) { idx ->
                    val uIdx = originalToUniqueIdx[idx]
                    if (uIdx >= 0) uniqueRomanized.getOrElse(uIdx) { "" } else ""
                }

                Result.success(
                    LyricTranslationResult(
                        trackId = trackId,
                        sourceLang = detectedLang.ifBlank { "auto" },
                        targetLang = targetLang,
                        translatedLines = finalTranslated,
                        romanizedLines = finalRomanized,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    /**
     * Fetches a chunk and verifies that the returned newline count matches [chunk.size].
     * When Google Translate merges or splits lines (drift), binary-splits the chunk down
     * to single-line requests (capped at [MAX_SPLIT_REQUESTS]) so every timestamp stays aligned 1:1.
     */
    private suspend fun fetchChunkWithExactAlignment(
        chunk: List<String>,
        targetLang: String,
        splitBudget: SplitBudget,
    ): ParsedChunk {
        currentCoroutineContext().ensureActive()
        val rawParsed = fetchChunk(chunk, targetLang)
        if (chunk.size <= 1 || !rawParsed.hasLineCountDrift || splitBudget.remaining < 2) {
            return rawParsed
        }
        splitBudget.remaining -= 2
        val mid = chunk.size / 2
        val left = fetchChunkWithExactAlignment(chunk.subList(0, mid), targetLang, splitBudget)
        val right = fetchChunkWithExactAlignment(chunk.subList(mid, chunk.size), targetLang, splitBudget)
        return ParsedChunk(
            sourceLang = left.sourceLang.ifBlank { right.sourceLang },
            translatedLines = left.translatedLines + right.translatedLines,
            romanizedLines = left.romanizedLines + right.romanizedLines,
            hasLineCountDrift = false,
        )
    }

    private suspend fun fetchChunk(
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

        okHttpClient.newCall(request).awaitCancellableResponse().use { response ->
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

    private class SplitBudget(var remaining: Int)

    internal data class ParsedChunk(
        val sourceLang: String,
        val translatedLines: List<String>,
        val romanizedLines: List<String>,
        val hasLineCountDrift: Boolean = false,
    )

    internal companion object {
        const val DEFAULT_ENDPOINT_URL = "https://translate.googleapis.com/translate_a/single"
        const val MAX_CHUNK_CHARS = 1_600
        const val MAX_SPLIT_REQUESTS = 16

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
            val rawTranslatedLines = splitPreservingLines(translatedBuilder.toString())
            val translatedDrift = expectedLineCount > 1 && rawTranslatedLines.size != expectedLineCount

            val translatedSplit = if (expectedLineCount == 1) {
                listOf(rawTranslatedLines.joinToString(" ").trim())
            } else {
                List(expectedLineCount) { idx -> rawTranslatedLines.getOrElse(idx) { "" }.trim() }
            }

            val romanizedSplit = if (romanizedBuilder.isNotEmpty()) {
                val rawRomajiLines = splitPreservingLines(romanizedBuilder.toString())
                if (expectedLineCount == 1) {
                    listOf(rawRomajiLines.joinToString(" ").trim())
                } else {
                    List(expectedLineCount) { idx -> rawRomajiLines.getOrElse(idx) { "" }.trim() }
                }
            } else {
                List(expectedLineCount) { "" }
            }

            return ParsedChunk(
                sourceLang = detectedLang,
                translatedLines = translatedSplit,
                romanizedLines = romanizedSplit,
                hasLineCountDrift = translatedDrift,
            )
        }

        private fun splitPreservingLines(rawBlock: String): List<String> {
            val normalized = rawBlock.replace("\r\n", "\n").trimEnd('\n')
            if (normalized.isEmpty()) return emptyList()
            return normalized.split('\n').map { it.trim() }
        }
    }
}
