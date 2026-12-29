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

    /**
     * Deterministic Hepburn romaji -> Hiragana converter for Japanese lyric search.
     * Handles digraphs (`sha/shi/chi/tsu/kyo/ryo/nya/jya`), geminate consonants
     * (`tt/kk/pp/ss/tch` -> `っ`), moraic nasal `n` (`nn`, `n'`, `n` before consonant or
     * word boundary -> `ん`), and collapses inter-word whitespace (e.g. `"itsumo no you ni"`
     * -> `"いつものように"`).
     */
    fun romajiToHiragana(romaji: String): String {
        val trimmed = romaji.trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(java.util.Locale.ROOT)
        val out = StringBuilder(lower.length)
        var i = 0
        while (i < lower.length) {
            val ch = lower[i]

            if (ch.isWhitespace()) {
                i++
                continue
            }

            // Explicit moraic nasal delimiter: "n'" -> "ん"
            if (ch == 'n' && i + 1 < lower.length && lower[i + 1] == '\'') {
                out.append('ん')
                i += 2
                continue
            }

            // Geminate "tch" (e.g., "matcha" -> "まっちゃ")
            if (ch == 't' && i + 2 < lower.length && lower[i + 1] == 'c' && lower[i + 2] == 'h') {
                out.append('っ')
                i++
                continue
            }

            // Geminate double consonants (tt/kk/pp/ss/etc., excluding 'n')
            if (ch in GEMINATE_CONSONANTS && i + 1 < lower.length && lower[i + 1] == ch) {
                out.append('っ')
                i++
                continue
            }

            // 4-char explicit small tsu ("ltsu" / "xtsu")
            if (i + 4 <= lower.length) {
                val quad = lower.substring(i, i + 4)
                if (quad == "ltsu" || quad == "xtsu") {
                    out.append('っ')
                    i += 4
                    continue
                }
            }

            // 3-char Hepburn/Kunrei syllables and digraphs
            if (i + 3 <= lower.length) {
                val tri = lower.substring(i, i + 3)
                val mapped3 = ROMAJI_3_TO_HIRAGANA[tri]
                if (mapped3 != null) {
                    out.append(mapped3)
                    i += 3
                    continue
                }
            }

            // Moraic nasal 'n' handling:
            // - "nn" followed by vowel or 'y' (e.g. "minna", "konnichiwa") -> emit 'ん' and keep 2nd 'n'
            // - "nn" at end / before space or consonant -> consume both as 'ん'
            // - single 'n' NOT followed by vowel or 'y' -> emit 'ん'
            if (ch == 'n') {
                val next = lower.getOrNull(i + 1)
                if (next == 'n') {
                    val afterNext = lower.getOrNull(i + 2)
                    out.append('ん')
                    i += if (afterNext != null && (afterNext in VOWELS || afterNext == 'y')) 1 else 2
                    continue
                }
                if (next == null || (next !in VOWELS && next != 'y')) {
                    out.append('ん')
                    i++
                    continue
                }
            }

            // 2-char syllables
            if (i + 2 <= lower.length) {
                val bi = lower.substring(i, i + 2)
                val mapped2 = ROMAJI_2_TO_HIRAGANA[bi]
                if (mapped2 != null) {
                    out.append(mapped2)
                    i += 2
                    continue
                }
            }

            // 1-char vowels
            val vowelKana = ROMAJI_1_TO_HIRAGANA[ch]
            if (vowelKana != null) {
                out.append(vowelKana)
                i++
                continue
            }

            // Convert existing Katakana to Hiragana or preserve other chars
            out.append(if (isKatakana(ch.code)) toHiragana(ch) else ch)
            i++
        }
        return out.toString()
    }

    internal fun isPureHiragana(text: String): Boolean =
        text.isNotEmpty() && text.all { ch -> isHiragana(ch.code) || ch.isWhitespace() }

    internal fun normalizeKanaToHiragana(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            val code = ch.code
            when {
                ch == 'ー' -> {
                    val prev = out.lastOrNull()
                    val prolonged = prev?.let { HIRAGANA_LONG_VOWEL_ECHO[it] }
                    if (prolonged != null) out.append(prolonged) else out.append(ch)
                }
                code in 0x30A1..0x30F6 -> out.append((code - 0x60).toChar())
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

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
    private val GEMINATE_CONSONANTS = setOf(
        'b', 'c', 'd', 'f', 'g', 'h', 'j', 'k', 'm', 'p', 'q', 'r', 's', 't', 'v', 'w', 'x', 'z',
    )
    private val MULTI_SPACE_REGEX = Regex("\\s{2,}")

    private val ROMAJI_3_TO_HIRAGANA = mapOf(
        "kya" to "きゃ", "kyu" to "きゅ", "kyo" to "きょ",
        "sha" to "しゃ", "shi" to "し", "shu" to "しゅ", "she" to "しぇ", "sho" to "しょ",
        "sya" to "しゃ", "syu" to "しゅ", "syo" to "しょ",
        "cha" to "ちゃ", "chi" to "ち", "chu" to "ちゅ", "che" to "ちぇ", "cho" to "ちょ",
        "tya" to "ちゃ", "tyu" to "ちゅ", "tyo" to "ちょ",
        "tsu" to "つ",
        "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ",
        "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
        "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ",
        "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
        "gya" to "ぎゃ", "gyu" to "ぎゅ", "gyo" to "ぎょ",
        "jya" to "じゃ", "jyu" to "じゅ", "jyo" to "じょ",
        "zya" to "じゃ", "zyu" to "じゅ", "zyo" to "じょ",
        "bya" to "びゃ", "byu" to "びゅ", "byo" to "びょ",
        "pya" to "ぴゃ", "pyu" to "ぴゅ", "pyo" to "ぴょ",
        "dya" to "ぢゃ", "dyu" to "ぢゅ", "dyo" to "ぢょ",
    )

    private val ROMAJI_2_TO_HIRAGANA = mapOf(
        "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
        "sa" to "さ", "si" to "し", "su" to "す", "se" to "せ", "so" to "そ",
        "ta" to "た", "ti" to "ち", "tu" to "つ", "te" to "て", "to" to "と",
        "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の",
        "ha" to "は", "hi" to "ひ", "hu" to "ふ", "fu" to "ふ", "he" to "へ", "ho" to "ほ",
        "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
        "ya" to "や", "yu" to "ゆ", "yo" to "よ",
        "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
        "wa" to "わ", "wi" to "ゐ", "we" to "ゑ", "wo" to "を",
        "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
        "za" to "ざ", "zi" to "じ", "ji" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
        "ja" to "じゃ", "ju" to "じゅ", "je" to "じぇ", "jo" to "じょ",
        "da" to "だ", "di" to "ぢ", "du" to "づ", "de" to "で", "do" to "ど",
        "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
        "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
        "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ",
        "va" to "ゔぁ", "vi" to "ゔぃ", "vu" to "ゔ", "ve" to "ゔぇ", "vo" to "ゔぉ",
    )

    private val ROMAJI_1_TO_HIRAGANA = mapOf(
        'a' to 'あ', 'i' to 'い', 'u' to 'う', 'e' to 'え', 'o' to 'お',
    )

    private val HIRAGANA_LONG_VOWEL_ECHO = mapOf(
        'あ' to 'あ', 'か' to 'あ', 'さ' to 'あ', 'た' to 'あ', 'な' to 'あ', 'は' to 'あ', 'ま' to 'あ', 'や' to 'あ', 'ら' to 'あ', 'わ' to 'あ',
        'が' to 'あ', 'ざ' to 'あ', 'だ' to 'あ', 'ば' to 'あ', 'ぱ' to 'あ', 'ゃ' to 'あ',
        'い' to 'い', 'き' to 'い', 'し' to 'い', 'ち' to 'い', 'に' to 'い', 'ひ' to 'い', 'み' to 'い', 'り' to 'い',
        'ぎ' to 'い', 'じ' to 'い', 'ぢ' to 'い', 'び' to 'い', 'ぴ' to 'い',
        'う' to 'う', 'く' to 'う', 'す' to 'う', 'つ' to 'う', 'ぬ' to 'う', 'ふ' to 'う', 'む' to 'う', 'ゆ' to 'う', 'る' to 'う',
        'ぐ' to 'う', 'ず' to 'う', 'づ' to 'う', 'ぶ' to 'う', 'ぷ' to 'う', 'ゅ' to 'う',
        'え' to 'え', 'け' to 'え', 'せ' to 'え', 'て' to 'え', 'ね' to 'え', 'へ' to 'え', 'め' to 'え', 'れ' to 'え',
        'げ' to 'え', 'ぜ' to 'え', 'で' to 'え', 'べ' to 'え', 'ぺ' to 'え',
        'お' to 'お', 'こ' to 'お', 'そ' to 'お', 'と' to 'お', 'の' to 'お', 'ほ' to 'お', 'も' to 'お', 'よ' to 'お', 'ろ' to 'お', 'を' to 'お',
        'ご' to 'お', 'ぞ' to 'お', 'ど' to 'お', 'ぼ' to 'お', 'ぽ' to 'お', 'ょ' to 'お',
    )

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
