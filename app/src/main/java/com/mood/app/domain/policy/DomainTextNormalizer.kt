package com.mood.app.domain.policy

import java.util.Locale
import kotlin.math.abs

/**
 * Shared pure-Kotlin text normalization utilities and precompiled regexes used across
 * domain policies, lyric matching, and recommendation engines.
 */
object DomainTextNormalizer {

    val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    val WHITESPACE_REGEX = Regex("\\s+")
    val TOPIC_VEVO_SUFFIX_REGEX = Regex("\\s*-\\s*topic$|(?<=\\S)vevo$", RegexOption.IGNORE_CASE)

    private val INDONESIAN_REDUPLICATION_REGEX = Regex("(?<![a-z0-9])([a-z]{2,})2\\b")
    private val NON_REDUPLICATION_PREFIXES = setOf(
        "part", "vol", "ver", "cd", "ps", "mp", "track", "side", "disc", "pt", "act", "no", "ep",
    )

    val INDONESIAN_COLLOQUIAL_TOKENS: Map<String, String> = mapOf(
        "yg" to "yang",
        "gak" to "tidak",
        "ga" to "tidak",
        "nggak" to "tidak",
        "ngga" to "tidak",
        "dgn" to "dengan",
        "utk" to "untuk",
        "sm" to "sama",
        "dijalan" to "di jalan",
        "disini" to "di sini",
        "disana" to "di sana",
        "bgt" to "banget",
    )

    /**
     * Lowercases with [Locale.ROOT], replaces non-alphanumeric runs with single spaces, and trims.
     */
    fun normalizeBasic(raw: String): String = raw
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM_REGEX, " ")
        .trim()

    /**
     * Normalizes an artist or channel name with [Locale.ROOT], stripping trailing `"- Topic"`
     * and `"VEVO"` suffixes before punctuation cleanup.
     */
    fun normalizeArtist(raw: String): String = raw
        .trim()
        .replace(TOPIC_VEVO_SUFFIX_REGEX, "")
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM_REGEX, " ")
        .trim()

    /**
     * Normalizes Indonesian colloquialisms (`hati2` -> `hati hati`, `dijalan` -> `di jalan`,
     * `yg` -> `yang`, `gak`/`ga`/`nggak`/`ngga` -> `tidak`, `bgt` -> `banget`, etc.) while
     * preserving non-reduplication numeric tokens such as `part2` and `mp2`.
     */
    fun normalizeIndonesianQuery(rawQuery: String): String {
        val lowered = normalizeBasic(rawQuery)
        if (lowered.isEmpty()) return ""

        val expandedReduplication = INDONESIAN_REDUPLICATION_REGEX.replace(lowered) { match ->
            val word = match.groupValues[1]
            if (word in NON_REDUPLICATION_PREFIXES) {
                match.value
            } else {
                "$word $word"
            }
        }

        return expandedReduplication
            .split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { token -> INDONESIAN_COLLOQUIAL_TOKENS[token] ?: token }
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    /**
     * Returns `true` if strings [a] and [b] are equal or within Levenshtein edit distance 1.
     */
    fun isWithinEditDistanceOne(a: String, b: String): Boolean {
        val lenA = a.length
        val lenB = b.length
        if (abs(lenA - lenB) > 1) return false
        if (a == b) return true
        var i = 0
        var j = 0
        var edits = 0
        while (i < lenA && j < lenB) {
            if (a[i] == b[j]) {
                i++
                j++
            } else {
                edits++
                if (edits > 1) return false
                when {
                    lenA > lenB -> i++
                    lenB > lenA -> j++
                    else -> {
                        i++
                        j++
                    }
                }
            }
        }
        if (i < lenA || j < lenB) edits++
        return edits <= 1
    }
}
