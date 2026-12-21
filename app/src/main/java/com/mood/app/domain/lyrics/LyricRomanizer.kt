package com.mood.app.domain.lyrics

/**
 * Offline-first deterministic romanizer for Japanese Kana (Hiragana & Katakana -> Hepburn Romaji)
 * and Korean Hangul (Revised Romanization of Korean).
 * Provides instant zero-latency romanization offline and serves as a fallback alongside
 * remote Kanji/CJK romanization.
 */
object LyricRomanizer {

    fun containsNonLatinScript(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            if (isHangulSyllable(code) ||
                isHiragana(code) ||
                isKatakana(code) ||
                isCjkIdeograph(code)
            ) {
                return true
            }
        }
        return false
    }

    fun containsNonLatinScript(lines: List<String>): Boolean =
        lines.any { containsNonLatinScript(it) }

    fun containsCjkKanji(text: String): Boolean =
        text.any { isCjkIdeograph(it.code) }

    fun containsCjkKanji(lines: List<String>): Boolean =
        lines.any { containsCjkKanji(it) }

    /**
     * Romanizes Hangul syllables and Hiragana/Katakana characters in [line].
     * Returns `null` when [line] contains no romanizable characters or output equals input.
     */
    fun romanizeLine(line: String): String? {
        if (line.isBlank()) return null
        var hasConverted = false
        val out = StringBuilder(line.length * 2)
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            val code = ch.code

            when {
                isHangulSyllable(code) -> {
                    val syllableIndex = code - HANGUL_BASE
                    val initial = syllableIndex / (HANGUL_V_COUNT * HANGUL_T_COUNT)
                    val medial = (syllableIndex % (HANGUL_V_COUNT * HANGUL_T_COUNT)) / HANGUL_T_COUNT
                    val finalConsonant = syllableIndex % HANGUL_T_COUNT
                    out.append(HANGUL_INITIALS[initial])
                    out.append(HANGUL_MEDIALS[medial])
                    out.append(HANGUL_FINALS[finalConsonant])
                    hasConverted = true
                    i++
                }

                ch == 'っ' || ch == 'ッ' -> {
                    // Geminate consonant: double the first consonant of the following kana.
                    val nextRomaji = peekKanaRomaji(line, i + 1)
                    if (nextRomaji != null && nextRomaji.isNotEmpty() && nextRomaji[0].isLetter()) {
                        val doubled = if (nextRomaji.startsWith("ch")) 't' else nextRomaji[0]
                        out.append(doubled)
                        hasConverted = true
                    }
                    i++
                }

                ch == 'ー' -> {
                    // Katakana long vowel mark repeats the preceding vowel.
                    val lastVowel = out.lastOrNull()?.lowercaseChar()
                    if (lastVowel in VOWELS) {
                        out.append(lastVowel)
                        hasConverted = true
                    }
                    i++
                }

                isHiragana(code) || isKatakana(code) -> {
                    val normalizedCurrent = toHiragana(ch)
                    val pair = if (i + 1 < line.length) {
                        "$normalizedCurrent${toHiragana(line[i + 1])}"
                    } else {
                        null
                    }
                    val digraph = pair?.let { KANA_DIGRAPHS[it] }
                    if (digraph != null) {
                        out.append(digraph)
                        hasConverted = true
                        i += 2
                    } else {
                        val single = KANA_SINGLES[normalizedCurrent]
                        if (single != null) {
                            out.append(single)
                            hasConverted = true
                        } else {
                            out.append(ch)
                        }
                        i++
                    }
                }

                else -> {
                    out.append(ch)
                    i++
                }
            }
        }

        if (!hasConverted) return null
        val result = out.toString().replace(MULTI_SPACE_REGEX, " ").trim()
        return result.takeIf { it.isNotEmpty() && !it.equals(line.trim(), ignoreCase = true) }
    }

    fun romanizeLines(lines: List<String>): List<String> =
        lines.map { line -> romanizeLine(line).orEmpty() }

    private fun peekKanaRomaji(text: String, index: Int): String? {
        if (index >= text.length) return null
        val ch = text[index]
        val code = ch.code
        if (!isHiragana(code) && !isKatakana(code)) return null
        val hira = toHiragana(ch)
        if (index + 1 < text.length) {
            val pair = "$hira${toHiragana(text[index + 1])}"
            KANA_DIGRAPHS[pair]?.let { return it }
        }
        return KANA_SINGLES[hira]
    }

    private fun toHiragana(ch: Char): Char {
        val code = ch.code
        return if (code in 0x30A1..0x30F6) (code - 0x60).toChar() else ch
    }

    private fun isHangulSyllable(code: Int): Boolean = code in 0xAC00..0xD7A3
    private fun isHiragana(code: Int): Boolean = code in 0x3040..0x309F
    private fun isKatakana(code: Int): Boolean = code in 0x30A0..0x30FF
    private fun isCjkIdeograph(code: Int): Boolean = code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF

    private const val HANGUL_BASE = 0xAC00
    private const val HANGUL_V_COUNT = 21
    private const val HANGUL_T_COUNT = 28
    private val VOWELS = setOf('a', 'e', 'i', 'o', 'u')
    private val MULTI_SPACE_REGEX = Regex("\\s{2,}")

    private val HANGUL_INITIALS = arrayOf(
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp",
        "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h",
    )

    private val HANGUL_MEDIALS = arrayOf(
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae",
        "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i",
    )

    private val HANGUL_FINALS = arrayOf(
        "", "k", "k", "k", "n", "n", "n", "t", "l", "l", "l", "l", "l", "l",
        "l", "l", "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t",
    )

    private val KANA_DIGRAPHS = mapOf(
        "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
        "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho",
        "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho",
        "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
        "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
        "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
        "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
        "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
        "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo",
        "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
        "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
        "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
        "てぃ" to "ti", "でぃ" to "di", "とぅ" to "tu", "どぅ" to "du",
        "しぇ" to "she", "じぇ" to "je", "ちぇ" to "che",
        "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo",
        "ゔぁ" to "va", "ゔぃ" to "vi", "ゔぇ" to "ve", "ゔぉ" to "vo",
    )

    private val KANA_SINGLES = mapOf(
        'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
        'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
        'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
        'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
        'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
        'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
        'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
        'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
        'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
        'わ' to "wa", 'ゐ' to "wi", 'ゑ' to "we", 'を' to "wo", 'ん' to "n",
        'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
        'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
        'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
        'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
        'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
        'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
        'ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo", 'ゎ' to "wa",
        'ゔ' to "vu", '　' to " ",
    )
}
