package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track
import java.util.Locale
import kotlin.math.abs

/**
 * Coarse release era buckets so songs from a shared cultural window
 * (e.g., 2020-2021 Covid era, late 2010s, classic pre-2010) stay cohesive in Next Music.
 */
enum class EraBucket(
    val order: Int,
    val label: String,
    val queryHint: String,
) {
    CLASSIC_PRE_2010(0, "Era <2010", "2000an nostalgia"),
    ERA_2010S_EARLY(1, "Era 2010–2014", "2010 2012 2014"),
    ERA_2010S_LATE(2, "Era 2015–2019", "2016 2018 2019"),
    ERA_COVID(3, "Era 2020–2021", "2020 2021"),
    ERA_POST_COVID(4, "Era 2022–2023", "2022 2023"),
    ERA_CURRENT(5, "Era 2024+", "2024 2025"),
    UNKNOWN(-1, "", ""),
}

enum class VibeTag(
    val label: String,
    val queryHint: String,
) {
    SAD_GALAU("Galau", "lagu galau sedih"),
    CHILL_ACOUSTIC("Santai", "lagu santai akustik"),
    ROMANTIC("Romantis", "lagu romantis cinta"),
    UPBEAT_HAPPY("Ceria", "lagu pop ceria upbeat"),
    ENERGETIC_DANCE("Energi", "lagu dance upbeat energi"),
    INDIE_NOSTALGIA("Indie", "lagu indie pop"),
}

enum class LanguageCluster(
    val label: String,
    val queryHint: String,
) {
    INDONESIAN("Indonesia", "indonesia"),
    ENGLISH_WESTERN("Barat", "pop"),
    JAPANESE("Jepang", "jpop japanese music"),
    KOREAN("Korea", "kpop korean music"),
    MANDARIN("Mandarin", "mandopop cpop"),
    UNKNOWN("", ""),
}

enum class TrackStyleFlag {
    STUDIO,
    ACOUSTIC,
    LIVE,
    REMIX_DJ,
    SPED_UP,
}

data class TrackContext(
    val releaseYear: Int?,
    val era: EraBucket,
    val primaryVibe: VibeTag?,
    val vibes: Set<VibeTag>,
    val language: LanguageCluster,
    val styleFlag: TrackStyleFlag,
    val tokens: Set<String>,
)

/**
 * Lightweight, zero-network on-device extractor classifying a [Track]'s release era,
 * emotional vibe, language cluster, and version style for context-first recommendations.
 */
object TrackContextExtractor {

    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val RELEASED_YEAR_REGEX = Regex(
        pattern = "released?(?:\\s+on|\\s+date)?\\s*[:\\-]?\\s*(19[5-9]\\d|20[0-2]\\d|2030)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val COPYRIGHT_YEAR_REGEX = Regex("(?:[℗©]|\\([pPcC]\\))\\s*(19[5-9]\\d|20[0-2]\\d|2030)\\b")
    private val BRACKETED_YEAR_REGEX = Regex("[(\\[](19[5-9]\\d|20[0-2]\\d|2030)[)\\]]")
    private val YEAR_REGEX = Regex("\\b(19[5-9]\\d|20[0-2]\\d|2030)\\b")
    private val HIRAGANA_KATAKANA_REGEX = Regex("[\\u3040-\\u30FF]")
    private val HANGUL_REGEX = Regex("[\\uAC00-\\uD7AF\\u1100-\\u11FF\\u3130-\\u318F]")
    private val CJK_HAN_REGEX = Regex("[\\p{IsHan}]")

    private val STOP_WORDS = setOf(
        "official", "video", "audio", "lyrics", "lyric", "lirik", "music", "hd", "hq",
        "feat", "ft", "the", "and", "with", "for", "from", "you", "your", "this", "that",
        "version", "edit", "topic", "vevo", "mv", "visualizer", "youtube", "lagu",
    )

    private val SAD_KEYWORDS = setOf(
        "sad", "galau", "sedih", "luka", "patah", "hati", "pergi", "hilang", "kembali",
        "berharap", "rindu", "menunggu", "pamit", "sial", "komang", "tak", "seharusnya",
        "bertahan", "terluka", "sakit", "kecewa", "menangis", "sendiri", "sepi", "usai",
        "selesai", "mantan", "terakhir", "melupakan", "lepas", "ikhlas", "tangis", "pilu",
        "cry", "crying", "broken", "heartbreak", "lonely", "tears", "goodbye", "miss",
        "hurt", "pain", "sorry", "alone", "lost", "memories", "ghost", "blue", "sadness",
        "glimpse", "drivers", "license", "someone", "loved", "unfaithful", "happier",
    )

    private val CHILL_KEYWORDS = setOf(
        "chill", "santai", "akustik", "acoustic", "senja", "kopi", "hujan", "malam",
        "tenang", "damai", "pelan", "sore", "teduh", "angin", "relax", "mellow",
        "soft", "warm", "coffee", "sunset", "midnight", "breeze", "slow", "smooth",
        "unplugged", "stripped", "piano", "guitar",
    )

    private val ROMANTIC_KEYWORDS = setOf(
        "cinta", "sayang", "kasih", "romantis", "bahagia", "bersamamu", "selamanya",
        "menikah", "janji", "sempurna", "peluk", "hati", "indah", "kekasih", "asmara",
        "love", "lover", "romance", "romantic", "forever", "darling", "sweet", "heart",
        "angel", "kiss", "marry", "beautiful", "perfect", "adore", "baby", "valentine",
    )

    private val UPBEAT_KEYWORDS = setOf(
        "happy", "ceria", "senang", "pagi", "semangat", "sunshine", "smile", "good",
        "vibes", "summer", "bright", "joy", "fun", "feel", "alright", "wonderful",
        "levitating", "dynamite", "blinding", "sugar", "uptown", "butter",
    )

    private val ENERGETIC_KEYWORDS = setOf(
        "party", "dance", "club", "workout", "gym", "pump", "hype", "bass", "edm",
        "phonk", "trap", "rock", "metal", "fire", "energy", "energetic", "power",
        "beast", "run", "running", "anthem", "dj", "remix", "jedag", "jedug", "koplo",
    )

    private val INDIE_KEYWORDS = setOf(
        "indie", "folk", "retro", "nostalgia", "kenangan", "klasik", "classic",
        "vintage", "alternative", "alt", "bedroom", "dream", "dreampop", "shoegaze",
        "secukupnya", "evaluasi", "ruang", "waktu", "monokrom", "pamungkas", "hindia",
        "feast", "payung", "banda", "neira", "fourtwnty", "fiersa", "nadin", "amizah",
    )

    private val JAPANESE_TOKEN_MARKERS = setOf(
        "yoasobi", "radwimps", "aimyon", "vaundy", "higedan", "hakujitsu", "sakayume",
        "yorushika", "zutomayo", "jpop",
    )

    private val JAPANESE_ARTIST_ONLY_MARKERS = setOf(
        "ado", "lisa", "eve",
    )

    private val JAPANESE_PHRASE_MARKERS = setOf(
        "king gnu", "kenshi yonezu", "fujii kaze", "official hige dandism",
        "mrs green apple", "back number", "one ok rock",
    )

    private val KOREAN_TOKEN_MARKERS = setOf(
        "bts", "blackpink", "newjeans", "aespa", "seventeen", "twice", "jungkook",
        "taeyeon", "day6", "enhypen", "bigbang", "kpop",
    )

    private val KOREAN_ARTIST_ONLY_MARKERS = setOf(
        "ive", "iu", "txt", "exo",
    )

    private val KOREAN_PHRASE_MARKERS = setOf(
        "stray kids", "le sserafim", "red velvet",
    )

    private val MANDARIN_TOKEN_MARKERS = setOf(
        "mandopop", "cpop",
    )

    private val MANDARIN_PHRASE_MARKERS = setOf(
        "jay chou", "jj lin", "g e m",
    )

    private val INDONESIAN_MARKERS = setOf(
        "kau", "kamu", "aku", "kita", "yang", "dan", "tidak", "tak", "bukan", "dengan",
        "untuk", "dari", "pada", "dalam", "cinta", "hati", "rindu", "pergi", "kembali",
        "berharap", "selalu", "pernah", "sampai", "ingin", "rasa", "senja", "malam",
        "hujan", "sendiri", "bersama", "semua", "jadi", "akan", "bisa", "lagi", "saja",
        "tentang", "dirimu", "diriku", "seperti", "harus", "tetap", "hilang", "luka",
        "menunggu", "terakhir", "usai", "pamit", "sial", "komang", "galau", "lagu",
        "takut", "tulus", "mahalini", "tiara", "andini", "lyodra", "fabio", "asher",
        "rizky", "febian", "hindia", "pamungkas", "nadin", "amizah", "fiersa", "besari",
        "noah", "sheila", "dewa", "armada", "judika", "raisya", "raisa", "isyana",
        "afgan", "rossa", "keisya", "levronka", "bernadya", "sal", "priadi", "yura",
        "yunita", "juicy", "luicy", "arash", "buana", "budi", "doremi", "virgoun",
        "st12", "kangen", "idgitaf", "perunggu", "barasuara",
    )

    private val INDONESIAN_ARTIST_ONLY_MARKERS = setOf(
        "feast",
    )

    private val INDONESIAN_PHRASE_MARKERS = setOf(
        "feby putri", "ghea indrawari", "lomba sihir", "reality club", "sal priadi",
        "nadin amizah", "fabio asher", "tiara andini", "nadhif basalamah", "juicy luicy",
        "for revenge", "yura yunita", "kunto aji", "ardhito pramono", "rizky febian",
        "ziva magnolya", "keisya levronka", "anggi marito", "nyoman paul", "rony parulian",
        "efek rumah kaca", "the lantis", "adrian khalif",
    )

    private val ENGLISH_MARKERS = setOf(
        "love", "heart", "night", "time", "world", "life", "back", "never", "always",
        "want", "need", "know", "feel", "away", "stay", "still", "down", "over",
        "again", "everything", "nothing", "someone", "before", "after", "tonight",
        "forever", "without", "because", "through", "where", "when", "what", "why",
        "dont", "cant", "wont", "youre", "im", "ive", "ill", "she", "him", "her",
        "drivers", "license", "olivia", "rodrigo", "taylor", "swift", "billie", "eilish",
        "adele", "sheeran", "bruno", "mars", "weeknd", "ariana", "grande", "bieber",
        "coldplay", "drake", "sza", "sabrina", "carpenter", "gracie", "abrams", "capaldi",
        "conan", "gray", "lauv", "lany", "keshi", "joji", "laufey", "mitski", "clairo",
        "halsey", "lorde", "khalid", "malone", "kendrick", "lamar", "caesar", "giveon",
        "sad", "cry", "crying", "broken", "heartbreak", "lonely", "tears", "goodbye",
        "miss", "hurt", "pain", "sorry", "alone", "lost", "memories", "ghost", "happier",
        "loved", "unfaithful", "glimpse", "falling", "running", "waiting", "thinking",
        "feeling", "leaving", "together", "remember", "forget", "beautiful", "perfect",
        "sweet", "happy", "crazy", "better", "little", "summer", "winter", "midnight",
        "sunset", "coffee", "breeze", "ocean", "river", "street", "city", "eyes", "hands",
        "mind", "soul", "voice", "story", "dream", "dreams", "stars", "moon", "heaven",
        "angel", "silence", "flowers", "shadow",
    )

    private val ENGLISH_PHRASE_MARKERS = setOf(
        "olivia rodrigo", "ed sheeran", "dua lipa", "lana del rey", "sam smith",
        "charlie puth", "shawn mendes", "harry styles", "miley cyrus", "post malone",
        "travis scott", "frank ocean", "daniel caesar", "phoebe bridgers", "stephen sanchez",
        "benson boone", "teddy swims", "noah kahan", "chappell roan", "tate mcrae",
        "cigarettes after sex", "arctic monkeys", "imagine dragons", "linkin park",
    )

    private val REMIX_MARKERS = setOf("remix", "dj", "jedag", "jedug", "club", "bootleg", "mashup", "koplo", "breakbeat")
    private val SPED_UP_MARKERS = setOf("sped", "speedup", "nightcore", "slowed", "reverb")
    private val ACOUSTIC_MARKERS = setOf("acoustic", "akustik", "unplugged", "stripped", "piano")
    private val LIVE_MARKERS = setOf("live", "concert", "konser", "stage", "session")

    fun extract(track: Track): TrackContext {
        val rawText = "${track.title} ${track.artistName} ${track.albumName}"
        val lower = rawText.lowercase(Locale.ROOT)
        val tokens = lower.split(NON_ALNUM_REGEX)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()

        val year = track.releaseYear?.takeIf { it in MIN_RELEASE_YEAR..MAX_RELEASE_YEAR }
            ?: extractReleaseYearFromText(rawText)
        val era = yearToEraBucket(year)

        val vibeScores = linkedMapOf<VibeTag, Int>()
        fun addScore(tag: VibeTag, keywords: Set<String>) {
            val hits = tokens.count { it in keywords }
            if (hits > 0) vibeScores[tag] = hits
        }
        addScore(VibeTag.SAD_GALAU, SAD_KEYWORDS)
        addScore(VibeTag.CHILL_ACOUSTIC, CHILL_KEYWORDS)
        addScore(VibeTag.ROMANTIC, ROMANTIC_KEYWORDS)
        addScore(VibeTag.UPBEAT_HAPPY, UPBEAT_KEYWORDS)
        addScore(VibeTag.ENERGETIC_DANCE, ENERGETIC_KEYWORDS)
        addScore(VibeTag.INDIE_NOSTALGIA, INDIE_KEYWORDS)

        val primaryVibe = vibeScores.maxByOrNull { it.value }?.key
        val language = detectLanguage(rawText, lower, track.artistName, tokens)
        val styleFlag = detectStyleFlag(lower, tokens)

        return TrackContext(
            releaseYear = year,
            era = era,
            primaryVibe = primaryVibe,
            vibes = vibeScores.keys,
            language = language,
            styleFlag = styleFlag,
            tokens = tokens,
        )
    }

    /**
     * Parses a plausible release year (`1950..2030`) from track/video metadata text such as
     * `"℗ 2021 Sony Music"`, `"Released on: 2020-05-14"`, or `"Album Title (2019)"`.
     */
    fun extractReleaseYearFromText(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val match = RELEASED_YEAR_REGEX.find(text)
            ?: COPYRIGHT_YEAR_REGEX.find(text)
            ?: BRACKETED_YEAR_REGEX.find(text)
            ?: YEAR_REGEX.find(text)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in MIN_RELEASE_YEAR..MAX_RELEASE_YEAR }
    }

    fun yearToEraBucket(year: Int?): EraBucket = when {
        year == null -> EraBucket.UNKNOWN
        year < 2010 -> EraBucket.CLASSIC_PRE_2010
        year <= 2014 -> EraBucket.ERA_2010S_EARLY
        year <= 2019 -> EraBucket.ERA_2010S_LATE
        year <= 2021 -> EraBucket.ERA_COVID
        year <= 2023 -> EraBucket.ERA_POST_COVID
        else -> EraBucket.ERA_CURRENT
    }

    fun eraAffinityScore(seedEra: EraBucket, candidateEra: EraBucket): Double {
        if (seedEra == EraBucket.UNKNOWN || candidateEra == EraBucket.UNKNOWN) return 0.0
        val diff = abs(seedEra.order - candidateEra.order)
        return when (diff) {
            0 -> 1.8
            1 -> 0.85
            2 -> 0.0
            else -> -1.1
        }
    }

    fun vibeAffinityScore(seed: TrackContext, candidate: TrackContext): Double {
        val seedPrimary = seed.primaryVibe ?: return 0.0
        if (candidate.vibes.isEmpty()) return 0.0
        if (candidate.primaryVibe == seedPrimary) return 2.0
        if (seedPrimary in candidate.vibes) return 1.35

        // Compatible emotional families
        val mellowFamily = setOf(VibeTag.SAD_GALAU, VibeTag.CHILL_ACOUSTIC, VibeTag.ROMANTIC, VibeTag.INDIE_NOSTALGIA)
        val highEnergyFamily = setOf(VibeTag.UPBEAT_HAPPY, VibeTag.ENERGETIC_DANCE)
        val candPrimary = candidate.primaryVibe
        return when {
            seedPrimary in mellowFamily && candPrimary in mellowFamily -> 0.65
            seedPrimary in highEnergyFamily && candPrimary in highEnergyFamily -> 0.85
            seedPrimary == VibeTag.SAD_GALAU && candPrimary == VibeTag.ENERGETIC_DANCE -> -1.5
            seedPrimary == VibeTag.CHILL_ACOUSTIC && candPrimary == VibeTag.ENERGETIC_DANCE -> -1.3
            seedPrimary == VibeTag.ENERGETIC_DANCE && candPrimary == VibeTag.SAD_GALAU -> -1.4
            else -> -0.35
        }
    }

    fun languageAffinityScore(seed: LanguageCluster, candidate: LanguageCluster): Double {
        if (seed == LanguageCluster.UNKNOWN || candidate == LanguageCluster.UNKNOWN) return 0.0
        return if (seed == candidate) 1.2 else -2.8
    }

    fun computeLanguageAffinity(seed: LanguageCluster, candidate: LanguageCluster): Double =
        languageAffinityScore(seed, candidate)

    fun styleAffinityScore(seed: TrackStyleFlag, candidate: TrackStyleFlag): Double = when {
        seed == candidate -> 0.45
        (seed == TrackStyleFlag.STUDIO || seed == TrackStyleFlag.ACOUSTIC) &&
            (candidate == TrackStyleFlag.REMIX_DJ || candidate == TrackStyleFlag.SPED_UP) -> -1.5
        (seed == TrackStyleFlag.REMIX_DJ || seed == TrackStyleFlag.SPED_UP) &&
            (candidate == TrackStyleFlag.ACOUSTIC || candidate == TrackStyleFlag.STUDIO) -> -0.6
        else -> 0.0
    }

    /**
     * Builds a diverse, multi-artist contextual search query matching the seed track's
     * vibe + language + release era (avoiding both 1-artist echo chambers and cross-language query leaks).
     */
    fun buildContextualDiscoveryQuery(
        seed: Track,
        context: TrackContext = extract(seed),
    ): String {
        val parts = mutableListOf<String>()
        val language = context.language
        val primaryLead = if (context.primaryVibe != null) {
            localizedVibeQueryHint(context.primaryVibe, language)
        } else {
            when (language) {
                LanguageCluster.INDONESIAN -> "lagu pop"
                LanguageCluster.JAPANESE -> "jpop songs"
                LanguageCluster.KOREAN -> "kpop songs"
                LanguageCluster.MANDARIN -> "mandopop songs"
                LanguageCluster.ENGLISH_WESTERN, LanguageCluster.UNKNOWN -> "popular songs"
            }
        }
        parts += primaryLead

        if (language != LanguageCluster.UNKNOWN && !isLanguageHintAlreadyPresent(primaryLead, language)) {
            parts += language.queryHint
        }

        if (context.era != EraBucket.UNKNOWN) {
            parts += localizedEraQueryHint(context.era, language)
        } else {
            parts += "hits"
        }

        if (context.styleFlag == TrackStyleFlag.ACOUSTIC) {
            val acousticWord = if (language == LanguageCluster.INDONESIAN) "akustik" else "acoustic"
            if (!parts.any { it.contains("akustik", true) || it.contains("acoustic", true) }) {
                parts += acousticWord
            }
        }

        val query = parts.joinToString(" ").trim()
        return query.ifBlank { "${seed.artistName} similar songs" }
    }

    private fun localizedVibeQueryHint(vibe: VibeTag, language: LanguageCluster): String = when (language) {
        LanguageCluster.INDONESIAN -> when (vibe) {
            VibeTag.SAD_GALAU -> "lagu galau sedih"
            VibeTag.CHILL_ACOUSTIC -> "lagu santai akustik"
            VibeTag.ROMANTIC -> "lagu romantis cinta"
            VibeTag.UPBEAT_HAPPY -> "lagu semangat pop ceria"
            VibeTag.ENERGETIC_DANCE -> "lagu dance upbeat energi"
            VibeTag.INDIE_NOSTALGIA -> "lagu indie pop nostalgia"
        }
        LanguageCluster.JAPANESE -> when (vibe) {
            VibeTag.SAD_GALAU -> "japanese emotional jpop"
            VibeTag.CHILL_ACOUSTIC -> "chill jpop acoustic"
            VibeTag.ROMANTIC -> "romantic jpop ballad"
            VibeTag.UPBEAT_HAPPY -> "upbeat jpop hits"
            VibeTag.ENERGETIC_DANCE -> "jpop anime rock"
            VibeTag.INDIE_NOSTALGIA -> "japanese indie city pop"
        }
        LanguageCluster.KOREAN -> when (vibe) {
            VibeTag.SAD_GALAU -> "korean emotional ballad kpop"
            VibeTag.CHILL_ACOUSTIC -> "chill kpop r&b"
            VibeTag.ROMANTIC -> "romantic kpop ballad"
            VibeTag.UPBEAT_HAPPY -> "upbeat kpop hits"
            VibeTag.ENERGETIC_DANCE -> "energetic kpop dance"
            VibeTag.INDIE_NOSTALGIA -> "korean indie r&b"
        }
        LanguageCluster.MANDARIN -> when (vibe) {
            VibeTag.SAD_GALAU -> "mandopop ballad"
            VibeTag.CHILL_ACOUSTIC -> "chill mandopop"
            VibeTag.ROMANTIC -> "romantic mandopop love songs"
            VibeTag.UPBEAT_HAPPY -> "upbeat mandopop hits"
            VibeTag.ENERGETIC_DANCE -> "mandopop dance pop"
            VibeTag.INDIE_NOSTALGIA -> "classic mandopop indie"
        }
        LanguageCluster.ENGLISH_WESTERN, LanguageCluster.UNKNOWN -> when (vibe) {
            VibeTag.SAD_GALAU -> "sad emotional pop"
            VibeTag.CHILL_ACOUSTIC -> "chill acoustic indie"
            VibeTag.ROMANTIC -> "romantic love songs"
            VibeTag.UPBEAT_HAPPY -> "upbeat pop hits"
            VibeTag.ENERGETIC_DANCE -> "energetic dance pop"
            VibeTag.INDIE_NOSTALGIA -> "indie pop nostalgia"
        }
    }

    private fun localizedEraQueryHint(era: EraBucket, language: LanguageCluster): String = when {
        era == EraBucket.CLASSIC_PRE_2010 && language != LanguageCluster.INDONESIAN -> "2000s classic hits"
        else -> era.queryHint
    }

    private fun isLanguageHintAlreadyPresent(lead: String, language: LanguageCluster): Boolean {
        val lowerLead = lead.lowercase(Locale.ROOT)
        return when (language) {
            LanguageCluster.INDONESIAN -> lowerLead.contains("indonesia")
            LanguageCluster.ENGLISH_WESTERN -> lowerLead.contains("pop") || lowerLead.contains("indie") || lowerLead.contains("love songs")
            LanguageCluster.JAPANESE -> lowerLead.contains("jpop") || lowerLead.contains("japanese")
            LanguageCluster.KOREAN -> lowerLead.contains("kpop") || lowerLead.contains("korean")
            LanguageCluster.MANDARIN -> lowerLead.contains("mandopop") || lowerLead.contains("cpop")
            LanguageCluster.UNKNOWN -> true
        }
    }

    /**
     * Formats a concise Indonesian context badge for [QueueBottomSheet], e.g.
     * `"Vibe: Galau · Era 2020–2021 · Ragam Baru"`.
     */
    fun formatSummaryLabel(context: TrackContext, isSmartShuffle: Boolean = false): String {
        val parts = buildList {
            context.primaryVibe?.label?.takeIf { it.isNotBlank() }?.let { add(it) }
            context.era.label.takeIf { it.isNotBlank() }?.let { add(it) }
            if (context.language != LanguageCluster.UNKNOWN) {
                add(context.language.label)
            }
        }
        val prefix = if (isSmartShuffle) "Smart Shuffle" else "Next Pintar"
        return if (parts.isEmpty()) {
            "$prefix • Ragam Segar"
        } else {
            "$prefix • ${parts.joinToString(" · ")}"
        }
    }

    private fun detectLanguage(
        rawText: String,
        lowerText: String,
        artistName: String,
        tokens: Set<String>,
    ): LanguageCluster {
        // 1. Definitive scripts first: Hiragana/Katakana -> Japanese, Hangul -> Korean.
        if (HIRAGANA_KATAKANA_REGEX.containsMatchIn(rawText)) return LanguageCluster.JAPANESE
        if (HANGUL_REGEX.containsMatchIn(rawText)) return LanguageCluster.KOREAN

        val normalizedPadded = " ${lowerText.replace(NON_ALNUM_REGEX, " ").replace(WHITESPACE_REGEX, " ").trim()} "
        val artistLower = artistName.lowercase(Locale.ROOT)
        val artistTokens = artistLower
            .split(NON_ALNUM_REGEX)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 }
            .toSet()

        // 2. Romanized East Asian markers (evaluated before Han-only fallback and English words so
        //    e.g. "白日 - Hakujitsu" by "King Gnu", "Idol" by "YOASOBI", "Super Shy" by "NewJeans"
        //    classify accurately into JAPANESE / KOREAN / MANDARIN).
        val jpHits = tokens.count { it in JAPANESE_TOKEN_MARKERS } +
            artistTokens.count { it in JAPANESE_ARTIST_ONLY_MARKERS } +
            JAPANESE_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 2
        val krHits = tokens.count { it in KOREAN_TOKEN_MARKERS } +
            artistTokens.count { it in KOREAN_ARTIST_ONLY_MARKERS } +
            KOREAN_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 2
        val zhHits = tokens.count { it in MANDARIN_TOKEN_MARKERS } +
            MANDARIN_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 2 +
            if (lowerText.contains("g.e.m")) 2 else 0

        if (jpHits > 0 || krHits > 0 || zhHits > 0) {
            return when {
                krHits >= jpHits && krHits >= zhHits && krHits > 0 -> LanguageCluster.KOREAN
                jpHits >= zhHits && jpHits > 0 -> LanguageCluster.JAPANESE
                else -> LanguageCluster.MANDARIN
            }
        }

        // 3. CJK Han without Hiragana/Katakana/Hangul and without JP/KR markers -> Mandarin.
        if (CJK_HAN_REGEX.containsMatchIn(rawText)) return LanguageCluster.MANDARIN

        // 4. Indonesian vs English/Western markers (artist phrases weighted strongly).
        val idPhraseHits = INDONESIAN_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 3 +
            artistTokens.count { it in INDONESIAN_ARTIST_ONLY_MARKERS } * 2 +
            if (artistLower.contains(".feast")) 3 else 0
        val idHits = tokens.count { it in INDONESIAN_MARKERS } + idPhraseHits
        val enPhraseHits = ENGLISH_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 3
        val enHits = tokens.count { it in ENGLISH_MARKERS } + enPhraseHits
        return when {
            idHits > 0 && idHits >= enHits -> LanguageCluster.INDONESIAN
            enHits > 0 && enHits > idHits -> LanguageCluster.ENGLISH_WESTERN
            else -> LanguageCluster.UNKNOWN
        }
    }

    private const val MIN_RELEASE_YEAR = 1950
    private const val MAX_RELEASE_YEAR = 2030

    private fun detectStyleFlag(lowerText: String, tokens: Set<String>): TrackStyleFlag = when {
        lowerText.contains("sped up") || lowerText.contains("slowed") || tokens.any { it in SPED_UP_MARKERS } ->
            TrackStyleFlag.SPED_UP
        tokens.any { it in REMIX_MARKERS } -> TrackStyleFlag.REMIX_DJ
        tokens.any { it in ACOUSTIC_MARKERS } -> TrackStyleFlag.ACOUSTIC
        tokens.any { it in LIVE_MARKERS } -> TrackStyleFlag.LIVE
        else -> TrackStyleFlag.STUDIO
    }
}
