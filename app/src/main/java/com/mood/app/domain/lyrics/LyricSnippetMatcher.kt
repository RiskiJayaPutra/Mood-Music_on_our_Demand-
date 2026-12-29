package com.mood.app.domain.lyrics

import com.mood.app.domain.policy.DomainTextNormalizer
import java.util.Locale

/**
 * Pure Kotlin helper for lyric-to-song search: SQLite LIKE wildcard escaping, lyric query
 * cleaning/detection, and multi-tier snippet extraction across plain lyrics and synced LRC.
 */
object LyricSnippetMatcher {

    private const val MAX_SNIPPET_LENGTH = 120
    private const val MIN_NORMALIZED_QUERY_LENGTH = 3
    private const val MIN_COMPACT_QUERY_LENGTH = 4
    private const val MIN_OVERLAP_TOKENS = 2
    private const val MIN_OVERLAP_RATIO = 0.65
    private const val MIN_ROMAJI_MATCHED_CHARS = 6
    private const val MAX_ROMAJI_INTER_TOKEN_GAP = 6
    private const val MIN_IMPLICIT_LYRIC_WORDS = 4
    private const val MIN_EXPLICIT_LYRIC_OTHER_WORDS = 2

    private val QUOTE_CHARS = setOf('"', '\'', '“', '”', '‘', '’', '`')
    private val EXPLICIT_LYRIC_KEYWORD_REGEX = Regex("\\b(lirik|lyrics?)\\b", RegexOption.IGNORE_CASE)
    private val LEADING_LYRIC_NOISE_REGEX = Regex(
        "^(?:lirik\\s+lagu|lagu\\s+lirik|song\\s+lyrics?|lyrics?|lirik)(?:\\s*[:\\-–—]|\\s+|$)",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_LYRIC_NOISE_REGEX = Regex(
        "(?:\\s*[\\(\\[](?:lirik(?:\\s+lagu)?|lyrics?|song\\s+lyrics?)[\\)\\]]|(?:\\s*[:\\-–—|]|\\s+)(?:lirik\\s+lagu|lagu\\s+lirik|song\\s+lyrics?|lyrics?|lirik))$",
        RegexOption.IGNORE_CASE,
    )
    private val SECTION_HEADER_REGEX = Regex(
        "^\\s*\\[(?:verse|chorus|pre-?chorus|post-?chorus|bridge|intro|outro|hook|refrain|reff|interlude|instrumental)[^\\]]*\\]\\s*$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Escapes `\`, `%`, and `_` (in that exact order) for SQLite `LIKE ... ESCAPE '\'`.
     */
    fun escapeSqlLike(raw: String): String = raw
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

    /**
     * Strips leading/trailing `"lirik"`, `"lyrics"`, `"lirik lagu"`, surrounding quotes,
     * and collapses internal whitespace.
     */
    fun cleanLyricQuery(raw: String): String {
        var current = raw.replace(DomainTextNormalizer.WHITESPACE_REGEX, " ").trim()
        if (current.isEmpty()) return ""

        repeat(4) {
            val before = current
            current = trimOuterQuotes(current)
            current = current.replace(LEADING_LYRIC_NOISE_REGEX, "").trim()
            current = current.replace(TRAILING_LYRIC_NOISE_REGEX, "").trim()
            current = trimOuterQuotes(current)
            current = current.replace(DomainTextNormalizer.WHITESPACE_REGEX, " ").trim()
            if (current == before || current.isEmpty()) return@repeat
        }
        return current
    }

    /**
     * Expands common Indonesian colloquial abbreviations (`yg`, `gak`, `dgn`, `dijalan`) into
     * standard wording to improve remote YouTube Music lyric-indexed query recall.
     */
    fun expandIndonesianLyricSearchQuery(cleaned: String): String {
        if (cleaned.isBlank()) return ""
        return cleaned.split(DomainTextNormalizer.WHITESPACE_REGEX)
            .filter { it.isNotBlank() }
            .joinToString(" ") { token ->
                val lower = token.lowercase(Locale.ROOT)
                DomainTextNormalizer.INDONESIAN_COLLOQUIAL_TOKENS[lower] ?: token
            }
            .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
            .trim()
    }

    /**
     * Returns `true` when [rawQuery] is likely a lyric phrase rather than a track/artist title:
     * - Explicitly mentions `"lirik"` or `"lyrics"` alongside at least 2 other words, OR
     * - Cleaned query has `>= 4` whitespace-separated words and does NOT contain `" - "`.
     */
    fun isLikelyLyricQuery(rawQuery: String): Boolean {
        val trimmed = rawQuery.replace(DomainTextNormalizer.WHITESPACE_REGEX, " ").trim()
        if (trimmed.isEmpty()) return false

        val cleaned = cleanLyricQuery(trimmed)
        if (cleaned.isEmpty()) return false

        val cleanedWords = cleaned.split(" ").filter { it.isNotBlank() }
        if (EXPLICIT_LYRIC_KEYWORD_REGEX.containsMatchIn(trimmed)) {
            return cleanedWords.size >= MIN_EXPLICIT_LYRIC_OTHER_WORDS
        }

        if (trimmed.contains(" - ")) return false
        return cleanedWords.size >= MIN_IMPLICIT_LYRIC_WORDS
    }

    /**
     * Finds the cleanest 1–2 line lyric excerpt matching [query] from [plainLyrics] or [syncedLrc].
     *
     * Matching tiers (preferring single lines over 2-line pairs within each tier):
     * 1. Exact normalized substring match (case-insensitive, punctuation-stripped).
     * 2. Space-stripped compact substring match (`"dijalan"` vs `"di jalan"`).
     * 3. High token overlap (`>= 65%` of query tokens present in a 1–2 line window, min 2 tokens).
     *
     * Falls back to a secondary Indonesian colloquial/reduplication normalization pass (`yg`,
     * `hati2`, `dijalan`, `bgt`, etc.) when the primary pass finds no match.
     *
     * Returns the matched original lyric text cleanly truncated to `<= 120` chars, or `null`.
     */
    fun findMatchingSnippet(
        query: String,
        plainLyrics: String?,
        syncedLrc: String?,
    ): String? {
        val cleanedQuery = cleanLyricQuery(query)
        val normalizedQuery = DomainTextNormalizer.normalizeBasic(cleanedQuery)
        if (normalizedQuery.length < MIN_NORMALIZED_QUERY_LENGTH) return null

        val sourceText = when {
            !plainLyrics.isNullOrBlank() -> plainLyrics
            !syncedLrc.isNullOrBlank() -> LrcParser.stripLrcTimestamps(syncedLrc)
            else -> return null
        }

        val lines = sourceText.lineSequence()
            .map { it.replace(DomainTextNormalizer.WHITESPACE_REGEX, " ").trim() }
            .filter { it.isNotBlank() && !SECTION_HEADER_REGEX.matches(it) }
            .toList()
        if (lines.isEmpty()) return null

        val normalizedLines = lines.map(DomainTextNormalizer::normalizeBasic)
        findBestSnippetForNormalized(
            lines = lines,
            normalizedQuery = normalizedQuery,
            normalizedLines = normalizedLines,
        )?.let { return it }

        val indonesianQuery = DomainTextNormalizer.normalizeIndonesianQuery(cleanedQuery)
        if (indonesianQuery.length >= MIN_NORMALIZED_QUERY_LENGTH) {
            val indonesianLines = lines.map(DomainTextNormalizer::normalizeIndonesianQuery)
            if (indonesianQuery != normalizedQuery || indonesianLines != normalizedLines) {
                findBestSnippetForNormalized(
                    lines = lines,
                    normalizedQuery = indonesianQuery,
                    normalizedLines = indonesianLines,
                )?.let { return it }
            }
        }

        // Third pass: Direct Romaji -> Hiragana and Romanized matching when lyrics contain
        // CJK/Kana/Hangul and query is Latin
        if (!LyricRomanizer.containsNonLatinScript(cleanedQuery) &&
            LyricRomanizer.containsNonLatinScript(sourceText)
        ) {
            val hiraganaQuery = LyricRomanizer.romajiToHiragana(cleanedQuery)
            if (hiraganaQuery.length >= MIN_NORMALIZED_QUERY_LENGTH &&
                LyricRomanizer.isPureHiragana(hiraganaQuery)
            ) {
                val hiraganaLines = lines.map { line ->
                    LyricRomanizer.normalizeKanaToHiragana(line)
                }
                findBestSnippetForNormalized(
                    lines = lines,
                    normalizedQuery = hiraganaQuery,
                    normalizedLines = hiraganaLines,
                )?.let { return it }
            }

            val romanizedNormalizedLines = lines.map { line ->
                val romanized = LyricRomanizer.romanizeLine(line) ?: line
                DomainTextNormalizer.normalizeBasic(romanized)
            }
            findBestSnippetForNormalized(
                lines = lines,
                normalizedQuery = normalizedQuery,
                normalizedLines = romanizedNormalizedLines,
            )?.let { return it }

            findBestRomanizedOrderedSnippet(
                lines = lines,
                normalizedQuery = normalizedQuery,
                normalizedRomanizedLines = romanizedNormalizedLines,
            )?.let { return it }
        }

        return null
    }

    /**
     * Ordered compact-token matching for romanized Japanese/Korean lines where words lack spaces
     * and isolated Kanji characters may interrupt a phrase (e.g. `"itsumo no you ni waratteta"`
     * matching `"いつものように笑ってたんだ"` -> `"itsumonoyouni笑ttetanda"`).
     */
    private fun findBestRomanizedOrderedSnippet(
        lines: List<String>,
        normalizedQuery: String,
        normalizedRomanizedLines: List<String>,
    ): String? {
        val queryTokens = normalizedQuery.split(" ").filter { it.isNotBlank() }
        if (queryTokens.size < MIN_OVERLAP_TOKENS) return null
        val compactLines = normalizedRomanizedLines.map { it.replace(" ", "") }

        var bestText: String? = null
        var bestRatio = 0.0
        var bestChars = 0
        var bestIsSingleLine = false

        fun evaluateWindow(text: String, compactWindow: String, isSingleLine: Boolean) {
            if (compactWindow.length < MIN_ROMAJI_MATCHED_CHARS) return
            var cursor = 0
            var matchedTokens = 0
            var matchedChars = 0
            var hasAnchor = false

            for (token in queryTokens) {
                val foundIdx = compactWindow.indexOf(token, startIndex = cursor)
                if (foundIdx >= 0) {
                    val isAnchorToken = token.length >= 4
                    val withinTightGap = matchedTokens == 0 || (foundIdx - cursor) <= MAX_ROMAJI_INTER_TOKEN_GAP
                    if (isAnchorToken || (hasAnchor && withinTightGap)) {
                        cursor = foundIdx + token.length
                        matchedTokens++
                        matchedChars += token.length
                        if (isAnchorToken) hasAnchor = true
                        continue
                    }
                }
                // Handle kana suffix right after a Kanji stem (e.g., "waratteta" -> "tteta")
                if (token.length >= 6 && hasAnchor) {
                    val suffixLen = (token.length / 2).coerceAtLeast(4)
                    val suffix = token.substring(token.length - suffixLen)
                    val suffixIdx = compactWindow.indexOf(suffix, startIndex = cursor)
                    if (suffixIdx >= 0 && (suffixIdx - cursor) <= MAX_ROMAJI_INTER_TOKEN_GAP) {
                        cursor = suffixIdx + suffix.length
                        matchedTokens++
                        matchedChars += suffix.length
                    }
                }
            }

            if (!hasAnchor || matchedTokens < MIN_OVERLAP_TOKENS || matchedChars < MIN_ROMAJI_MATCHED_CHARS) {
                return
            }
            val ratio = matchedTokens.toDouble() / queryTokens.size.toDouble()
            if (ratio < MIN_OVERLAP_RATIO) return

            val isBetter = when {
                bestText == null -> true
                ratio > bestRatio -> true
                ratio == bestRatio && matchedChars > bestChars -> true
                ratio == bestRatio && matchedChars == bestChars && isSingleLine && !bestIsSingleLine -> true
                else -> false
            }
            if (isBetter) {
                bestText = text
                bestRatio = ratio
                bestChars = matchedChars
                bestIsSingleLine = isSingleLine
            }
        }

        for (i in lines.indices) {
            evaluateWindow(lines[i], compactLines[i], isSingleLine = true)
        }
        for (i in 0 until lines.lastIndex) {
            evaluateWindow(
                text = "${lines[i]}\n${lines[i + 1]}",
                compactWindow = compactLines[i] + compactLines[i + 1],
                isSingleLine = false,
            )
        }

        return bestText?.let(::trimSnippetCleanly)
    }

    private fun findBestSnippetForNormalized(
        lines: List<String>,
        normalizedQuery: String,
        normalizedLines: List<String>,
    ): String? {
        val compactQuery = normalizedQuery.replace(" ", "")
        val queryTokens = normalizedQuery.split(" ").filter { it.isNotBlank() }.distinct()
        val compactLines = normalizedLines.map { it.replace(" ", "") }

        // Tier 1: Exact normalized substring (single line first, then adjacent 2-line pair)
        for (i in lines.indices) {
            if (normalizedLines[i].contains(normalizedQuery)) {
                return trimSnippetCleanly(lines[i])
            }
        }
        for (i in 0 until lines.lastIndex) {
            val pairNorm = "${normalizedLines[i]} ${normalizedLines[i + 1]}"
            if (pairNorm.contains(normalizedQuery)) {
                return trimSnippetCleanly("${lines[i]}\n${lines[i + 1]}")
            }
        }

        // Tier 2: Space-stripped compact substring ("dijalan" vs "di jalan")
        if (compactQuery.length >= MIN_COMPACT_QUERY_LENGTH) {
            for (i in lines.indices) {
                if (compactLines[i].contains(compactQuery)) {
                    return trimSnippetCleanly(lines[i])
                }
            }
            for (i in 0 until lines.lastIndex) {
                val pairCompact = compactLines[i] + compactLines[i + 1]
                if (pairCompact.contains(compactQuery)) {
                    return trimSnippetCleanly("${lines[i]}\n${lines[i + 1]}")
                }
            }
        }

        // Tier 3: High token overlap (>= 65% of query tokens, min 2 matching tokens)
        if (queryTokens.size >= MIN_OVERLAP_TOKENS) {
            var bestText: String? = null
            var bestRatio = 0.0
            var bestMatches = 0
            var bestIsSingleLine = false

            fun evaluateWindow(text: String, normWindow: String, compactWindow: String, isSingleLine: Boolean) {
                val windowTokens = normWindow.split(" ").filter { it.isNotBlank() }.toSet()
                if (windowTokens.isEmpty()) return
                val matched = queryTokens.count { token ->
                    token in windowTokens || (token.length >= 5 && compactWindow.contains(token))
                }
                if (matched < MIN_OVERLAP_TOKENS) return
                val ratio = matched.toDouble() / queryTokens.size.toDouble()
                if (ratio < MIN_OVERLAP_RATIO) return

                val isBetter = when {
                    bestText == null -> true
                    ratio > bestRatio -> true
                    ratio == bestRatio && matched > bestMatches -> true
                    ratio == bestRatio && matched == bestMatches && isSingleLine && !bestIsSingleLine -> true
                    else -> false
                }
                if (isBetter) {
                    bestText = text
                    bestRatio = ratio
                    bestMatches = matched
                    bestIsSingleLine = isSingleLine
                }
            }

            for (i in lines.indices) {
                evaluateWindow(
                    text = lines[i],
                    normWindow = normalizedLines[i],
                    compactWindow = compactLines[i],
                    isSingleLine = true,
                )
            }
            for (i in 0 until lines.lastIndex) {
                evaluateWindow(
                    text = "${lines[i]}\n${lines[i + 1]}",
                    normWindow = "${normalizedLines[i]} ${normalizedLines[i + 1]}",
                    compactWindow = compactLines[i] + compactLines[i + 1],
                    isSingleLine = false,
                )
            }

            bestText?.let { return trimSnippetCleanly(it) }
        }

        return null
    }

    private fun trimOuterQuotes(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && (text[start].isWhitespace() || text[start] in QUOTE_CHARS)) {
            start++
        }
        while (end > start && (text[end - 1].isWhitespace() || text[end - 1] in QUOTE_CHARS)) {
            end--
        }
        return text.substring(start, end)
    }

    private fun trimSnippetCleanly(text: String): String {
        val trimmed = text.trim()
        if (trimmed.length <= MAX_SNIPPET_LENGTH) return trimmed
        val cut = trimmed.substring(0, MAX_SNIPPET_LENGTH - 1)
        val lastBreak = cut.lastIndexOfAny(charArrayOf(' ', '\n'))
        val candidate = if (lastBreak >= MAX_SNIPPET_LENGTH * 2 / 3) {
            cut.substring(0, lastBreak)
        } else {
            cut
        }
        return candidate.trimEnd(' ', '\n', ',', ';', ':', '-', '–', '—') + "…"
    }
}
