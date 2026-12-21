package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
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
    ENGLISH_WESTERN("Barat", "english pop"),
    JAPANESE("Jepang", "jpop japanese music"),
    KOREAN("Korea", "kpop korean music"),
    MANDARIN("Mandarin", "mandopop cpop"),
    SOUTH_ASIAN("India / Asia Selatan", "bollywood hindi punjabi"),
    MIDDLE_EASTERN("Timur Tengah", "arabic music"),
    UNKNOWN("", ""),
}

data class UserLanguageProfile(
    val languageWeights: Map<LanguageCluster, Double> = emptyMap(),
    val totalSamples: Int = 0,
) {
    fun shareOf(language: LanguageCluster): Double = languageWeights[language] ?: 0.0
    fun hasLearnedAffinity(language: LanguageCluster): Boolean =
        shareOf(language) >= 0.08
}

enum class LanguageGateDecision {
    ALLOW_MATCH,
    ALLOW_LEARNED_CROSSOVER,
    ALLOW_TRENDING_CROSSOVER,
    SOFT_PENALTY_UNKNOWN,
    HARD_BLOCK,
}

enum class TrackStyleFlag {
    STUDIO,
    ACOUSTIC,
    LIVE,
    REMIX_DJ,
    SPED_UP,
}

enum class GenreFamily(
    val label: String,
    val queryHint: String,
) {
    POP("Pop", "pop hits"),
    INDIE_ALTERNATIVE("Indie & Alternative", "indie alternative"),
    RNB_SOUL("R&B & Soul", "rnb soul"),
    ROCK_METAL("Rock", "rock music"),
    HIPHOP_RAP("Hip-Hop & Rap", "hip hop rap"),
    ELECTRONIC_DANCE("Electronic & Dance", "electronic dance"),
    ACOUSTIC_FOLK("Acoustic & Folk", "acoustic folk"),
    JAZZ_LOFI("Jazz & Lo-Fi", "jazz chill"),
    CLASSICAL_SOUNDTRACK("Soundtrack & Classical", "soundtrack instrumental"),
    DANGDUT_KOPLO("Dangdut & Koplo", "dangdut koplo"),
    UNKNOWN("", ""),
}

data class TrackContext(
    val releaseYear: Int?,
    val era: EraBucket,
    val primaryVibe: VibeTag?,
    val vibes: Set<VibeTag>,
    val language: LanguageCluster,
    val styleFlag: TrackStyleFlag,
    val tokens: Set<String>,
    val genreFamily: GenreFamily = GenreFamily.UNKNOWN,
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
    private val SOUTH_ASIAN_SCRIPT_REGEX = Regex(
        "[\\u0900-\\u097F\\u0980-\\u09FF\\u0A00-\\u0A7F\\u0A80-\\u0AFF\\u0B80-\\u0BFF\\u0C00-\\u0C7F\\u0C80-\\u0CFF\\u0D00-\\u0D7F]",
    )
    private val ARABIC_SCRIPT_REGEX = Regex("[\\u0600-\\u06FF]")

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

    private val SOUTH_ASIAN_STRONG_TOKEN_MARKERS = setOf(
        "saregama", "yrf", "bollywood", "punjabi", "hindi", "tamil", "telugu",
        "pritam", "badshah", "anirudh", "arijit", "shreya", "dhillon", "diljit",
        "kakkar", "nautiyal", "rahman",
        "tumse", "pyaar", "pyar", "ishq", "mohabbat", "tumhi", "baatein", "yaadein",
        "khuda", "saathiya", "kesariya", "vaaste", "jhoome", "chaleya", "satranga",
        "raataan", "lambiyan", "kabira", "channa", "mereya", "humdard", "zaroori",
        "shayad", "bekhayali", "heeriye",
    )

    private val SOUTH_ASIAN_LYRIC_TOKEN_MARKERS = setOf(
        "tere", "dil", "mera", "tera",
    )

    private val SOUTH_ASIAN_PHRASE_MARKERS = setOf(
        "t series", "zee music", "sony music india", "tips official",
        "arijit singh", "shreya ghoshal", "atif aslam", "ap dhillon",
        "diljit dosanjh", "sidhu moose wala", "honey singh", "neha kakkar",
        "jubin nautiyal", "vishal mishra", "a r rahman", "ar rahman",
        "darshan raval", "armaan malik", "sunidhi chauhan", "sonu nigam",
        "udit narayan", "alka yagnik", "b praak",
        "tu hai", "apna bana", "pehle bhi", "ve kamleya",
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
        "feast", "fourtwnty", "gangga", "bernadya", "pamungkas", "hindia", "tulus",
    )

    private val INDONESIAN_PHRASE_MARKERS = setOf(
        "feby putri", "ghea indrawari", "lomba sihir", "reality club", "sal priadi",
        "nadin amizah", "fabio asher", "tiara andini", "nadhif basalamah", "juicy luicy",
        "for revenge", "yura yunita", "kunto aji", "ardhito pramono", "rizky febian",
        "ziva magnolya", "keisya levronka", "anggi marito", "nyoman paul", "rony parulian",
        "efek rumah kaca", "the lantis", "adrian khalif", "sheila on 7", "payung teduh",
        "banda neira", "salma salsabil", "raissa anggiani", "stephanie poetri", "rich brian",
        "maliq d essentials", "d masiv", "peterpan", "kerispatih", "samsons", "andra and the backbone",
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

    fun extract(
        track: Track,
        primaryGenreOverride: String? = null,
        releaseYearOverride: Int? = null,
    ): TrackContext {
        val rawText = "${track.title} ${track.artistName} ${track.albumName}"
        val lower = rawText.lowercase(Locale.ROOT)
        val tokens = lower.split(NON_ALNUM_REGEX)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()

        val year = releaseYearOverride?.takeIf { it in MIN_RELEASE_YEAR..MAX_RELEASE_YEAR }
            ?: track.releaseYear?.takeIf { it in MIN_RELEASE_YEAR..MAX_RELEASE_YEAR }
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
        val language = detectLanguage(rawText, track.channelName, track.artistName, tokens)
        val styleFlag = detectStyleFlag(lower, tokens)
        val genreFamily = classifyGenreFamily(
            rawGenre = primaryGenreOverride ?: track.primaryGenre,
            tokens = tokens,
        )

        return TrackContext(
            releaseYear = year,
            era = era,
            primaryVibe = primaryVibe,
            vibes = vibeScores.keys,
            language = language,
            styleFlag = styleFlag,
            tokens = tokens,
            genreFamily = genreFamily,
        )
    }

    /**
     * Maps raw external genre labels (iTunes / Deezer `primaryGenreName`) into a normalized
     * [GenreFamily] so genre similarity scoring works across English, Indonesian, J-Pop, and K-Pop.
     */
    fun classifyGenreFamily(
        rawGenre: String?,
        tokens: Set<String> = emptySet(),
    ): GenreFamily {
        val g = rawGenre?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (g.isNotEmpty()) {
            return when {
                g.contains("dangdut") || g.contains("koplo") -> GenreFamily.DANGDUT_KOPLO
                g.contains("hip-hop") || g.contains("hip hop") || g.contains("rap") -> GenreFamily.HIPHOP_RAP
                g.contains("r&b") || g.contains("rnb") || g.contains("soul") || g.contains("funk") -> GenreFamily.RNB_SOUL
                g.contains("rock") || g.contains("metal") || g.contains("punk") || g.contains("grunge") -> GenreFamily.ROCK_METAL
                g.contains("indie") || g.contains("alternative") || g.contains("britpop") || g.contains("shoegaze") -> GenreFamily.INDIE_ALTERNATIVE
                g.contains("electronic") || g.contains("dance") || g.contains("edm") || g.contains("house") || g.contains("techno") || g.contains("trance") -> GenreFamily.ELECTRONIC_DANCE
                g.contains("folk") || g.contains("singer/songwriter") || g.contains("acoustic") || g.contains("country") -> GenreFamily.ACOUSTIC_FOLK
                g.contains("jazz") || g.contains("blues") || g.contains("lo-fi") || g.contains("lofi") || g.contains("bossa") -> GenreFamily.JAZZ_LOFI
                g.contains("classical") || g.contains("soundtrack") || g.contains("anime") || g.contains("instrumental") || g.contains("orchestral") -> GenreFamily.CLASSICAL_SOUNDTRACK
                g.contains("pop") || g.contains("kayokyoku") || g.contains("mandopop") || g.contains("cantopop") -> GenreFamily.POP
                else -> GenreFamily.UNKNOWN
            }
        }
        return when {
            "koplo" in tokens || "dangdut" in tokens -> GenreFamily.DANGDUT_KOPLO
            "metal" in tokens || "punk" in tokens || "rock" in tokens -> GenreFamily.ROCK_METAL
            "edm" in tokens || "phonk" in tokens || "techno" in tokens -> GenreFamily.ELECTRONIC_DANCE
            "jazz" in tokens || "lofi" in tokens -> GenreFamily.JAZZ_LOFI
            else -> GenreFamily.UNKNOWN
        }
    }

    /**
     * Scores genre-family cohesion between seed and candidate. Returns `0.0` whenever either side
     * lacks genre metadata so unenriched tracks are never unfairly penalized.
     */
    fun genreAffinityScore(seed: GenreFamily, candidate: GenreFamily): Double {
        if (seed == GenreFamily.UNKNOWN || candidate == GenreFamily.UNKNOWN) return 0.0
        if (seed == candidate) return 0.95

        val pair = setOf(seed, candidate)
        return when {
            pair == setOf(GenreFamily.POP, GenreFamily.RNB_SOUL) -> 0.45
            pair == setOf(GenreFamily.POP, GenreFamily.INDIE_ALTERNATIVE) -> 0.45
            pair == setOf(GenreFamily.POP, GenreFamily.ACOUSTIC_FOLK) -> 0.35
            pair == setOf(GenreFamily.POP, GenreFamily.ELECTRONIC_DANCE) -> 0.30
            pair == setOf(GenreFamily.INDIE_ALTERNATIVE, GenreFamily.ACOUSTIC_FOLK) -> 0.50
            pair == setOf(GenreFamily.INDIE_ALTERNATIVE, GenreFamily.ROCK_METAL) -> 0.35
            pair == setOf(GenreFamily.RNB_SOUL, GenreFamily.HIPHOP_RAP) -> 0.45
            pair == setOf(GenreFamily.RNB_SOUL, GenreFamily.JAZZ_LOFI) -> 0.40
            pair == setOf(GenreFamily.ACOUSTIC_FOLK, GenreFamily.JAZZ_LOFI) -> 0.40
            pair == setOf(GenreFamily.ROCK_METAL, GenreFamily.ACOUSTIC_FOLK) -> -0.85
            pair == setOf(GenreFamily.ROCK_METAL, GenreFamily.JAZZ_LOFI) -> -0.95
            pair == setOf(GenreFamily.ROCK_METAL, GenreFamily.CLASSICAL_SOUNDTRACK) -> -0.85
            pair == setOf(GenreFamily.ROCK_METAL, GenreFamily.DANGDUT_KOPLO) -> -1.10
            pair == setOf(GenreFamily.ELECTRONIC_DANCE, GenreFamily.ACOUSTIC_FOLK) -> -0.80
            pair == setOf(GenreFamily.ELECTRONIC_DANCE, GenreFamily.CLASSICAL_SOUNDTRACK) -> -0.95
            pair == setOf(GenreFamily.DANGDUT_KOPLO, GenreFamily.CLASSICAL_SOUNDTRACK) -> -1.10
            pair == setOf(GenreFamily.DANGDUT_KOPLO, GenreFamily.JAZZ_LOFI) -> -0.95
            pair == setOf(GenreFamily.DANGDUT_KOPLO, GenreFamily.INDIE_ALTERNATIVE) -> -0.85
            pair == setOf(GenreFamily.HIPHOP_RAP, GenreFamily.CLASSICAL_SOUNDTRACK) -> -0.85
            else -> -0.15
        }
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

    /**
     * Builds an adaptive per-user language preference distribution from liked tracks (`2.0`),
     * persisted positive plays (`positivePlayCount.coerceAtMost(5) * 1.2`), and recent history (`0.8`),
     * ignoring [LanguageCluster.UNKNOWN] when normalizing shares across known languages.
     */
    fun buildUserLanguageProfile(
        likedTracks: List<Track>,
        persistedAffinities: List<TrackAffinity>,
        historyTracks: List<Track>,
    ): UserLanguageProfile {
        val rawWeights = mutableMapOf<LanguageCluster, Double>()
        var totalSamples = 0

        likedTracks.forEach { track ->
            val lang = extract(track).language
            if (lang != LanguageCluster.UNKNOWN) {
                rawWeights[lang] = (rawWeights[lang] ?: 0.0) + 2.0
                totalSamples += 1
            }
        }

        persistedAffinities.forEach { affinity ->
            val positivePlays = affinity.positivePlayCount.coerceAtMost(5)
            if (positivePlays > 0 && affinity.earlySkipCount <= affinity.positivePlayCount * 2) {
                val lang = extract(affinity.track).language
                if (lang != LanguageCluster.UNKNOWN) {
                    rawWeights[lang] = (rawWeights[lang] ?: 0.0) + (positivePlays * 1.2)
                    totalSamples += 1
                }
            }
        }

        historyTracks.forEach { track ->
            val lang = extract(track).language
            if (lang != LanguageCluster.UNKNOWN) {
                rawWeights[lang] = (rawWeights[lang] ?: 0.0) + 0.8
                totalSamples += 1
            }
        }

        val totalWeight = rawWeights.values.sum()
        if (totalWeight <= 0.0) {
            return UserLanguageProfile(languageWeights = emptyMap(), totalSamples = 0)
        }
        return UserLanguageProfile(
            languageWeights = rawWeights.mapValues { (_, weight) -> weight / totalWeight },
            totalSamples = totalSamples,
        )
    }

    /**
     * Evaluates adaptive language compatibility between the active seed track and a candidate,
     * hard-blocking unrequested regional drift (such as Bollywood/South Asian or Arabic tracks
     * for users without learned affinity) while permitting learned or viral same-vibe crossovers.
     */
    fun evaluateLanguageCompatibility(
        seedLanguage: LanguageCluster,
        candidateLanguage: LanguageCluster,
        userProfile: UserLanguageProfile,
        candidateViewCount: Long,
        sameVibeOrArtist: Boolean,
        isStrongCoOccurrenceNeighbor: Boolean = false,
    ): LanguageGateDecision {
        if (candidateLanguage == seedLanguage && candidateLanguage != LanguageCluster.UNKNOWN) {
            return LanguageGateDecision.ALLOW_MATCH
        }
        if (candidateLanguage == LanguageCluster.UNKNOWN) {
            return when {
                seedLanguage == LanguageCluster.UNKNOWN -> LanguageGateDecision.ALLOW_MATCH
                isStrongCoOccurrenceNeighbor -> LanguageGateDecision.ALLOW_LEARNED_CROSSOVER
                else -> LanguageGateDecision.SOFT_PENALTY_UNKNOWN
            }
        }
        if (candidateLanguage == LanguageCluster.SOUTH_ASIAN ||
            candidateLanguage == LanguageCluster.MIDDLE_EASTERN
        ) {
            return if (userProfile.hasLearnedAffinity(candidateLanguage)) {
                LanguageGateDecision.ALLOW_LEARNED_CROSSOVER
            } else {
                LanguageGateDecision.HARD_BLOCK
            }
        }
        if (seedLanguage == LanguageCluster.UNKNOWN) {
            return LanguageGateDecision.ALLOW_MATCH
        }
        if (userProfile.hasLearnedAffinity(candidateLanguage)) {
            return LanguageGateDecision.ALLOW_LEARNED_CROSSOVER
        }
        if (sameVibeOrArtist && candidateViewCount >= TRENDING_CROSSOVER_MIN_VIEWS) {
            return LanguageGateDecision.ALLOW_TRENDING_CROSSOVER
        }
        return LanguageGateDecision.HARD_BLOCK
    }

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
        val language = context.language
        if (language == LanguageCluster.UNKNOWN) {
            val anchor = seed.artistName.trim().ifBlank { seed.title.trim() }
            return if (anchor.isNotBlank()) {
                "$anchor similar songs"
            } else {
                "indie acoustic songs"
            }
        }

        val parts = mutableListOf<String>()
        val primaryLead = if (context.primaryVibe != null) {
            localizedVibeQueryHint(context.primaryVibe, language)
        } else if (context.genreFamily != GenreFamily.UNKNOWN) {
            when (language) {
                LanguageCluster.INDONESIAN -> "lagu ${context.genreFamily.queryHint} indonesia"
                LanguageCluster.JAPANESE -> "jpop ${context.genreFamily.queryHint}"
                LanguageCluster.KOREAN -> "kpop ${context.genreFamily.queryHint}"
                LanguageCluster.MANDARIN -> "mandopop ${context.genreFamily.queryHint}"
                LanguageCluster.ENGLISH_WESTERN -> "english ${context.genreFamily.queryHint}"
                else -> context.genreFamily.queryHint
            }
        } else {
            when (language) {
                LanguageCluster.INDONESIAN -> "lagu pop"
                LanguageCluster.ENGLISH_WESTERN -> "english pop"
                LanguageCluster.JAPANESE -> "jpop songs"
                LanguageCluster.KOREAN -> "kpop songs"
                LanguageCluster.MANDARIN -> "mandopop songs"
                LanguageCluster.SOUTH_ASIAN -> "bollywood hindi songs"
                LanguageCluster.MIDDLE_EASTERN -> "arabic music"
                LanguageCluster.UNKNOWN -> "${seed.artistName.trim()} similar songs".trim()
            }
        }
        parts += primaryLead

        if (!isLanguageHintAlreadyPresent(primaryLead, language)) {
            parts += language.queryHint
        }

        if (context.era != EraBucket.UNKNOWN) {
            parts += localizedEraQueryHint(context.era, language)
        } else if (!parts.any { it.contains("hits", ignoreCase = true) }) {
            parts += "hits"
        }

        if (context.styleFlag == TrackStyleFlag.ACOUSTIC) {
            val acousticWord = if (language == LanguageCluster.INDONESIAN) "akustik" else "acoustic"
            if (!parts.any { it.contains("akustik", true) || it.contains("acoustic", true) }) {
                parts += acousticWord
            }
        }

        val query = parts.joinToString(" ").trim()
        return query.ifBlank { "${seed.artistName} similar songs".trim() }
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
        LanguageCluster.SOUTH_ASIAN -> when (vibe) {
            VibeTag.SAD_GALAU -> "sad bollywood hindi songs"
            VibeTag.CHILL_ACOUSTIC -> "chill bollywood acoustic hindi"
            VibeTag.ROMANTIC -> "romantic bollywood hindi love songs"
            VibeTag.UPBEAT_HAPPY -> "upbeat bollywood punjabi hits"
            VibeTag.ENERGETIC_DANCE -> "bollywood punjabi party dance"
            VibeTag.INDIE_NOSTALGIA -> "indian indie hindi nostalgia"
        }
        LanguageCluster.MIDDLE_EASTERN -> when (vibe) {
            VibeTag.SAD_GALAU -> "sad arabic ballad music"
            VibeTag.CHILL_ACOUSTIC -> "chill arabic acoustic music"
            VibeTag.ROMANTIC -> "romantic arabic love songs"
            VibeTag.UPBEAT_HAPPY -> "upbeat arabic pop hits"
            VibeTag.ENERGETIC_DANCE -> "arabic dance pop music"
            VibeTag.INDIE_NOSTALGIA -> "arabic indie classic music"
        }
        LanguageCluster.ENGLISH_WESTERN, LanguageCluster.UNKNOWN -> when (vibe) {
            VibeTag.SAD_GALAU -> "sad emotional english pop"
            VibeTag.CHILL_ACOUSTIC -> "chill acoustic english indie"
            VibeTag.ROMANTIC -> "romantic english love songs"
            VibeTag.UPBEAT_HAPPY -> "upbeat english pop hits"
            VibeTag.ENERGETIC_DANCE -> "energetic western dance pop"
            VibeTag.INDIE_NOSTALGIA -> "english indie pop nostalgia"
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
            LanguageCluster.ENGLISH_WESTERN -> lowerLead.contains("english") || lowerLead.contains("western")
            LanguageCluster.JAPANESE -> lowerLead.contains("jpop") || lowerLead.contains("japanese")
            LanguageCluster.KOREAN -> lowerLead.contains("kpop") || lowerLead.contains("korean")
            LanguageCluster.MANDARIN -> lowerLead.contains("mandopop") || lowerLead.contains("cpop")
            LanguageCluster.SOUTH_ASIAN -> lowerLead.contains("bollywood") || lowerLead.contains("hindi") || lowerLead.contains("punjabi")
            LanguageCluster.MIDDLE_EASTERN -> lowerLead.contains("arabic")
            LanguageCluster.UNKNOWN -> true
        }
    }

    /**
     * Formats a concise Indonesian context badge for [QueueBottomSheet], e.g.
     * `"Vibe: Galau · Era 2020–2021 · Ragam Baru"`.
     */
    fun formatSummaryLabel(context: TrackContext, isSmartShuffle: Boolean = false): String {
        val parts = buildList {
            val vibeOrGenre = context.primaryVibe?.label?.takeIf { it.isNotBlank() }
                ?: context.genreFamily.label.takeIf { it.isNotBlank() }
            vibeOrGenre?.let { add(it) }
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
        channelName: String,
        artistName: String,
        tokens: Set<String>,
    ): LanguageCluster {
        val combinedRaw = if (channelName.isBlank()) rawText else "$rawText $channelName"
        val combinedLower = combinedRaw.lowercase(Locale.ROOT)

        // 1. Definitive scripts first: Hiragana/Katakana -> JP, Hangul -> KR, Indic -> South Asian, Arabic -> Middle Eastern.
        if (HIRAGANA_KATAKANA_REGEX.containsMatchIn(combinedRaw)) return LanguageCluster.JAPANESE
        if (HANGUL_REGEX.containsMatchIn(combinedRaw)) return LanguageCluster.KOREAN
        if (SOUTH_ASIAN_SCRIPT_REGEX.containsMatchIn(combinedRaw)) return LanguageCluster.SOUTH_ASIAN
        if (ARABIC_SCRIPT_REGEX.containsMatchIn(combinedRaw)) return LanguageCluster.MIDDLE_EASTERN

        val normalizedPadded = " ${combinedLower.replace(NON_ALNUM_REGEX, " ").replace(WHITESPACE_REGEX, " ").trim()} "
        val artistLower = artistName.lowercase(Locale.ROOT)
        val artistTokens = artistLower
            .split(NON_ALNUM_REGEX)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 }
            .toSet()
        val combinedTokens = if (channelName.isBlank()) {
            tokens
        } else {
            tokens + channelName.lowercase(Locale.ROOT)
                .split(NON_ALNUM_REGEX)
                .asSequence()
                .map { it.trim() }
                .filter { it.length >= 2 && it !in STOP_WORDS }
                .toSet()
        }

        // 2. Romanized East Asian & South Asian markers (evaluated before Han-only fallback and
        //    English/Indonesian words so Bollywood / J-Pop / K-Pop / Mandopop tracks with English
        //    subtitles stay accurately classified).
        val jpHits = combinedTokens.count { it in JAPANESE_TOKEN_MARKERS } +
            artistTokens.count { it in JAPANESE_ARTIST_ONLY_MARKERS } +
            JAPANESE_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 2
        val krHits = combinedTokens.count { it in KOREAN_TOKEN_MARKERS } +
            artistTokens.count { it in KOREAN_ARTIST_ONLY_MARKERS } +
            KOREAN_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 2
        val zhHits = combinedTokens.count { it in MANDARIN_TOKEN_MARKERS } +
            MANDARIN_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 2 +
            if (combinedLower.contains("g.e.m")) 2 else 0

        val saPhraseHits = SOUTH_ASIAN_PHRASE_MARKERS.count { normalizedPadded.contains(" $it ") } * 2
        val saStrongHits = combinedTokens.count { it in SOUTH_ASIAN_STRONG_TOKEN_MARKERS } + saPhraseHits
        val saLyricHits = combinedTokens.count { it in SOUTH_ASIAN_LYRIC_TOKEN_MARKERS }
        val saBaseHits = saStrongHits + saLyricHits
        // "king" only counts as South Asian when paired with Hindi/South Asian tokens (never "King Gnu").
        val saKingBoost = if (saBaseHits > 0 && "king" in artistTokens && jpHits == 0) 1 else 0
        val saHits = saBaseHits + saKingBoost

        if (jpHits > 0 || krHits > 0 || zhHits > 0 || saHits > 0) {
            return when {
                saHits > 0 && saHits >= jpHits && saHits >= krHits && saHits >= zhHits ->
                    LanguageCluster.SOUTH_ASIAN
                krHits >= jpHits && krHits >= zhHits && krHits > 0 -> LanguageCluster.KOREAN
                jpHits >= zhHits && jpHits > 0 -> LanguageCluster.JAPANESE
                else -> LanguageCluster.MANDARIN
            }
        }

        // 3. CJK Han without Hiragana/Katakana/Hangul and without JP/KR markers -> Mandarin.
        if (CJK_HAN_REGEX.containsMatchIn(combinedRaw)) return LanguageCluster.MANDARIN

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
    private const val TRENDING_CROSSOVER_MIN_VIEWS = 10_000_000L

    private fun detectStyleFlag(lowerText: String, tokens: Set<String>): TrackStyleFlag = when {
        lowerText.contains("sped up") || lowerText.contains("slowed") || tokens.any { it in SPED_UP_MARKERS } ->
            TrackStyleFlag.SPED_UP
        tokens.any { it in REMIX_MARKERS } -> TrackStyleFlag.REMIX_DJ
        tokens.any { it in ACOUSTIC_MARKERS } -> TrackStyleFlag.ACOUSTIC
        tokens.any { it in LIVE_MARKERS } -> TrackStyleFlag.LIVE
        else -> TrackStyleFlag.STUDIO
    }
}
