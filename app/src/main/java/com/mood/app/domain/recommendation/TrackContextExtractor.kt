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
    EAST_ASIAN("Asia", "kpop jpop"),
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
    private val YEAR_REGEX = Regex("\\b(19[7-9]\\d|20[0-2]\\d)\\b")
    private val CJK_OR_HANGUL_REGEX = Regex("[\\p{IsHangul}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHan}]")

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

    private val INDONESIAN_MARKERS = setOf(
        "kau", "kamu", "aku", "kita", "yang", "dan", "tidak", "tak", "bukan", "dengan",
        "untuk", "dari", "pada", "dalam", "cinta", "hati", "rindu", "pergi", "kembali",
        "berharap", "selalu", "pernah", "sampai", "ingin", "rasa", "senja", "malam",
        "hujan", "sendiri", "bersama", "semua", "jadi", "akan", "bisa", "lagi", "saja",
        "tentang", "dirimu", "diriku", "seperti", "harus", "tetap", "hilang", "luka",
        "menunggu", "terakhir", "usai", "pamit", "sial", "komang", "galau", "lagu",
        "tulus", "mahalini", "tiara", "andini", "lyodra", "fabio", "asher", "rizky",
        "febian", "hindia", "pamungkas", "nadin", "amizah", "fiersa", "besari", "noah",
        "sheila", "dewa", "armada", "judika", "raisya", "raisa", "afgan", "rossa",
        "keisya", "levronka", "bernadya", "sal", "priadi", "yura", "yunita", "juicy",
        "luicy", "arash", "buana", "budi", "doremi", "virgoun", "st12", "kangen",
    )

    private val ENGLISH_MARKERS = setOf(
        "love", "heart", "night", "time", "world", "life", "back", "never", "always",
        "want", "need", "know", "feel", "away", "stay", "still", "down", "over",
        "again", "everything", "nothing", "someone", "before", "after", "tonight",
        "forever", "without", "because", "through", "where", "when", "what", "why",
        "dont", "cant", "wont", "youre", "im", "ive", "ill", "she", "him", "her",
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

        val year = track.releaseYear?.takeIf { it in 1960..2030 }
            ?: YEAR_REGEX.find(rawText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1960..2030 }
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
        val language = detectLanguage(rawText, tokens)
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
        return if (seed == candidate) 1.2 else -0.6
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
     * vibe + language + release era (avoiding the old 1-artist echo chamber).
     */
    fun buildContextualDiscoveryQuery(seed: Track, context: TrackContext): String {
        val parts = mutableListOf<String>()
        when {
            context.primaryVibe != null -> parts += context.primaryVibe.queryHint
            context.language == LanguageCluster.INDONESIAN -> parts += "lagu pop"
            else -> parts += "popular songs"
        }
        if (context.language != LanguageCluster.UNKNOWN &&
            !parts.first().contains(context.language.queryHint, ignoreCase = true)
        ) {
            parts += context.language.queryHint
        }
        if (context.era != EraBucket.UNKNOWN) {
            parts += context.era.queryHint
        } else {
            parts += "hits"
        }
        if (context.styleFlag == TrackStyleFlag.ACOUSTIC && !parts.any { it.contains("akustik", true) }) {
            parts += "akustik"
        }
        val query = parts.joinToString(" ").trim()
        return query.ifBlank { "${seed.artistName} similar songs" }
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

    private fun detectLanguage(rawText: String, tokens: Set<String>): LanguageCluster {
        if (CJK_OR_HANGUL_REGEX.containsMatchIn(rawText)) return LanguageCluster.EAST_ASIAN
        val idHits = tokens.count { it in INDONESIAN_MARKERS }
        val enHits = tokens.count { it in ENGLISH_MARKERS }
        return when {
            idHits > 0 && idHits >= enHits -> LanguageCluster.INDONESIAN
            enHits > 0 && enHits > idHits -> LanguageCluster.ENGLISH_WESTERN
            else -> LanguageCluster.UNKNOWN
        }
    }

    private fun detectStyleFlag(lowerText: String, tokens: Set<String>): TrackStyleFlag = when {
        lowerText.contains("sped up") || lowerText.contains("slowed") || tokens.any { it in SPED_UP_MARKERS } ->
            TrackStyleFlag.SPED_UP
        tokens.any { it in REMIX_MARKERS } -> TrackStyleFlag.REMIX_DJ
        tokens.any { it in ACOUSTIC_MARKERS } -> TrackStyleFlag.ACOUSTIC
        tokens.any { it in LIVE_MARKERS } -> TrackStyleFlag.LIVE
        else -> TrackStyleFlag.STUDIO
    }
}
