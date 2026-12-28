package com.mood.app.domain.policy

import com.mood.app.domain.model.Track
import java.util.Locale

/**
 * Extracts canonical core song titles so the same song uploaded by different channels,
 * lyric videos, live sessions, or covers (e.g. `"Takut"` vs `"Idgitaf - Takut (Lirik Lagu)"`
 * vs `"Takut Acoustic Cover"`) is recognized as the same song and never repeated back-to-back
 * in Autoplay, Next Music, MOOD Radio, or Smart Shuffle.
 */
object CoreSongTitleDeduplicator {

    enum class TrackVersionBucket {
        STUDIO,
        LIVE,
        ACOUSTIC,
        REMIX,
        SPED_UP_SLOWED,
        KARAOKE_INSTRUMENTAL,
    }

    private val BRACKET_CONTENT_REGEX = Regex("\\s*[\\(\\[\\{][^\\)\\]\\}]*[\\)\\]\\}]")
    private val FEAT_TAIL_REGEX = Regex(
        pattern = "\\s+(feat\\.?|ft\\.?|featuring|prod\\.?\\s*by|with)\\b.*$",
        option = RegexOption.IGNORE_CASE,
    )
    private val TRAILING_PIPE_OR_SLASH_REGEX = Regex("\\s*(\\|+|//+|•).*$")
    private val SPED_UP_SLOWED_REGEX = Regex(
        pattern = "\\b(sped\\s*up|speed\\s*up|slowed|dj\\s+slow|nightcore|8d(\\s*audio)?|bass\\s*boosted|reverb)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val KARAOKE_INSTRUMENTAL_REGEX = Regex(
        pattern = "\\b(karaoke|instrumental|minus\\s*one|no\\s*vocal|off\\s*vocal|backing\\s*track)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val REMIX_REGEX = Regex(
        pattern = "\\b(remix|dj\\s+remix|dj\\s+viral|dj\\s+tiktok|koplo|jedag\\s*jedug|mashup|megamix|bootleg|club\\s*mix|extended\\s*mix|vip\\s*mix)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val LIVE_REGEX = Regex(
        pattern = "\\b(live|concert|konser|fancam|on\\s*air|tiny\\s*desk|live\\s+session|live\\s+lounge|live\\s+at|live\\s+from)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val ACOUSTIC_REGEX = Regex(
        pattern = "\\b(acoustic|akustik|unplugged|stripped|piano\\s+version|guitar\\s+version|piano\\s+cover|guitar\\s+cover|fingerstyle)\\b",
        option = RegexOption.IGNORE_CASE,
    )
    private val VERSION_NOISE_WORDS = setOf(
        "official", "video", "audio", "music", "mv", "visualizer", "lyric", "lyrics", "lirik",
        "lagu", "hd", "hq", "4k", "acoustic", "akustik", "live", "session", "lounge", "cover",
        "covered", "by", "remix", "sped", "up", "speed", "slowed", "reverb", "nightcore",
        "karaoke", "instrumental", "version", "ver", "edit", "radio", "extended", "remastered",
        "remaster", "unplugged", "stripped", "piano", "guitar", "fingerstyle", "tiktok", "viral",
        "full", "album", "ost", "soundtrack", "topic", "vevo",
    )
    private val SPACED_DASH_SEPARATOR_REGEX = Regex("\\s+[-–—]\\s+")
    private val DASH_SEPARATOR_REGEX = Regex("\\s+[-–—]\\s+|\\s*[–—]\\s*")
    private const val FUZZY_JACCARD_THRESHOLD = 0.80
    private const val FUZZY_LEVENSHTEIN_MIN_COMPACT_LENGTH = 9

    /**
     * Returns the normalized core song title stripped of artist prefixes/suffixes, bracketed tags,
     * and version/upload noise.
     *
     * Examples:
     * - `extractCoreSongTitle("Takut", "Idgitaf")` -> `"takut"`
     * - `extractCoreSongTitle("Idgitaf - Takut (Lirik Lagu)", "Musik Lirik")` -> `"takut"`
     * - `extractCoreSongTitle("Takut (Official Music Video)", "Idgitaf Official")` -> `"takut"`
     * - `extractCoreSongTitle("Takut Cover Acoustic", "Random Channel")` -> `"takut"`
     */
    fun extractCoreSongTitle(title: String, artistName: String = ""): String {
        var working = title.trim()
        if (working.isEmpty()) return ""

        // 1. Remove trailing "| Channel", "// ...", bracketed metadata "(Official Video)", "[Lirik]"
        working = working
            .replace(TRAILING_PIPE_OR_SLASH_REGEX, "")
            .replace(BRACKET_CONTENT_REGEX, " ")
            .replace(FEAT_TAIL_REGEX, "")
            .trim()

        // 2. Handle "Artist - Song" or "Song - Artist" / "Song - Official Video" separators
        val dashParts = working
            .split(SPACED_DASH_SEPARATOR_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val cleanArtist = normalizeArtist(artistName)
        if (dashParts.size >= 2) {
            // Drop any segment that is purely version noise (e.g., "Official Audio", "Lirik Lagu")
            val meaningfulParts = dashParts.filter { part ->
                val tokens = tokenize(part)
                tokens.isNotEmpty() && !tokens.all { it in VERSION_NOISE_WORDS }
            }
            working = when {
                meaningfulParts.isEmpty() -> dashParts.first()
                meaningfulParts.size == 1 -> meaningfulParts.first()
                cleanArtist.isNotEmpty() -> {
                    // Prefer the segment that is NOT the uploader/artist name
                    val firstNorm = normalizeBasic(meaningfulParts[0])
                    val secondNorm = normalizeBasic(meaningfulParts[1])
                    when {
                        firstNorm == cleanArtist || firstNorm.contains(cleanArtist) || cleanArtist.contains(firstNorm) ->
                            meaningfulParts[1]
                        secondNorm == cleanArtist || secondNorm.contains(cleanArtist) || cleanArtist.contains(secondNorm) ->
                            meaningfulParts[0]
                        else -> {
                            // Standard YouTube upload format when channel is a lyric/fan channel:
                            // "Idgitaf - Takut" -> artist on left, song title on right!
                            meaningfulParts[1]
                        }
                    }
                }
                else -> meaningfulParts[1]
            }
        }

        // 3. Strip trailing version/cover/lirik tokens (e.g. "Takut Cover Acoustic" -> "takut")
        val tokens = tokenize(working).toMutableList()
        while (tokens.size > 1 && tokens.last() in VERSION_NOISE_WORDS) {
            tokens.removeAt(tokens.lastIndex)
        }
        while (tokens.size > 1 && tokens.first() in VERSION_NOISE_WORDS) {
            tokens.removeAt(0)
        }

        // 4. Remove leading artist prefix if concatenated without a dash (e.g. "Idgitaf Takut")
        if (cleanArtist.isNotEmpty()) {
            val artistTokens = tokenize(cleanArtist)
            if (artistTokens.isNotEmpty() && tokens.size > artistTokens.size &&
                tokens.take(artistTokens.size) == artistTokens
            ) {
                val remainder = tokens.drop(artistTokens.size)
                if (remainder.isNotEmpty() && !remainder.all { it in VERSION_NOISE_WORDS }) {
                    return remainder.joinToString(" ")
                }
            }
        }

        return tokens.joinToString(" ")
    }

    fun extractCoreSongTitle(track: Track): String =
        extractCoreSongTitle(track.title, track.artistName)

    /**
     * Strips all whitespace and punctuation so spacing/hyphenation variants like
     * `"Hati-Hati di Jalan"` and `"HATI HATI DIJALAN"` collapse to `"hatihatidijalan"`.
     */
    fun compactCoreKey(text: String): String = text
        .lowercase(Locale.ROOT)
        .replace(DomainTextNormalizer.NON_ALNUM_REGEX, "")

    /**
     * Pre-indexed mutable core-title matcher with an O(1) compact-key [HashSet] fast path
     * and a precomputed signature list for fuzzy Jaccard / edit-distance checks, avoiding
     * per-candidate re-tokenization in hot recommendation and shuffle loops.
     */
    class MutableCoreTitleIndex(initialTitles: Collection<String> = emptyList()) {
        private val compactKeys = HashSet<String>()
        private val signatures = ArrayList<CoreTitleSignature>()

        init {
            initialTitles.forEach(::addCoreTitle)
        }

        val isEmpty: Boolean get() = signatures.isEmpty()

        fun addCoreTitle(rawTitle: String): Boolean {
            val signature = buildCoreTitleSignature(rawTitle) ?: return false
            if (!compactKeys.add(signature.compact)) return false
            signatures.add(signature)
            return true
        }

        fun addTrack(track: Track): Boolean = addCoreTitle(extractCoreSongTitle(track))

        fun matches(candidate: Track): Boolean {
            if (signatures.isEmpty()) return false
            val candidateForms = buildCandidateTitleSignatures(candidate)
            if (candidateForms.isEmpty()) return false
            for (candSig in candidateForms) {
                if (candSig.compact in compactKeys) return true
            }
            for (candSig in candidateForms) {
                for (exSig in signatures) {
                    if (isSameCoreTitle(candSig, exSig)) return true
                }
            }
            return false
        }
    }

    /**
     * Returns `true` when [candidate] represents the same core song as any title in [excludedCoreTitles]
     * (used to prevent playing `"Takut"` -> `"Takut"` or `"Hati-Hati di Jalan"` -> `"HATI HATI DIJALAN"`
     * / `"Hati-Hati di Jalan - Tulus (Live)"` from a different channel in Autoplay/Radio).
     */
    fun matchesAnyCoreTitle(candidate: Track, excludedCoreTitles: Set<String>): Boolean {
        if (excludedCoreTitles.isEmpty()) return false
        return MutableCoreTitleIndex(excludedCoreTitles).matches(candidate)
    }

    /**
     * Classifies [text] (a track title or user search query) into a coarse [TrackVersionBucket]
     * so live/acoustic/remix/sped-up/karaoke versions can be preserved when explicitly requested
     * or demoted when unrequested.
     */
    fun detectVersionBucket(text: String): TrackVersionBucket {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return TrackVersionBucket.STUDIO
        return when {
            SPED_UP_SLOWED_REGEX.containsMatchIn(trimmed) -> TrackVersionBucket.SPED_UP_SLOWED
            KARAOKE_INSTRUMENTAL_REGEX.containsMatchIn(trimmed) -> TrackVersionBucket.KARAOKE_INSTRUMENTAL
            REMIX_REGEX.containsMatchIn(trimmed) -> TrackVersionBucket.REMIX
            LIVE_REGEX.containsMatchIn(trimmed) -> TrackVersionBucket.LIVE
            ACOUSTIC_REGEX.containsMatchIn(trimmed) -> TrackVersionBucket.ACOUSTIC
            else -> TrackVersionBucket.STUDIO
        }
    }

    /**
     * Deduplication key for explicit Search results: keeps distinct artist covers separate
     * (e.g. `"all i ask|adele"` vs `"all i ask|bruno mars"`) while collapsing duplicate uploads
     * of the same artist's version in favor of the official channel.
     */
    fun searchDedupKey(track: Track): String =
        searchDedupKey(track = track, preserveVersionBucket = false)

    /**
     * Version-aware search deduplication key. When [preserveVersionBucket] is `true`, appends
     * `"|<TrackVersionBucket>"` so explicitly searched variants like `"Monokrom (Live)"` do not
     * collide with Studio `"Monokrom"`.
     */
    fun searchDedupKey(track: Track, preserveVersionBucket: Boolean): String {
        val coreTitle = extractCoreSongTitle(track)
        val artist = extractPerformerHint(track)
        if (coreTitle.isEmpty()) return track.id
        return if (preserveVersionBucket) {
            "$coreTitle|$artist|${detectVersionBucket(track.title).name}"
        } else {
            "$coreTitle|$artist"
        }
    }

    /**
     * Extracts the likely performing artist for Search deduplication (handles `"Artist - Song"`
     * uploaded by a third-party fan channel so `"Adele - All I Ask"` by `"Indo Lyrics"` maps
     * to performer `"adele"` rather than `"indo lyrics"`).
     */
    fun extractPerformerHint(track: Track): String {
        val cleanChannelArtist = normalizeArtist(track.artistName)
        if (track.channelTrustTier.isOfficialOrOwned && cleanChannelArtist.isNotEmpty()) {
            return cleanChannelArtist
        }
        val dashParts = track.title
            .replace(TRAILING_PIPE_OR_SLASH_REGEX, "")
            .replace(BRACKET_CONTENT_REGEX, " ")
            .split(SPACED_DASH_SEPARATOR_REGEX)
            .map { normalizeBasic(it) }
            .filter { it.isNotBlank() }
        if (dashParts.size >= 2) {
            val coreTitle = extractCoreSongTitle(track)
            val otherHalf = dashParts.firstOrNull { it != coreTitle } ?: dashParts.first()
            if (otherHalf.isNotBlank()) return otherHalf
        }
        return cleanChannelArtist
    }

    fun normalizeArtist(artist: String): String =
        DomainTextNormalizer.normalizeArtist(artist)

    private fun normalizeBasic(raw: String): String =
        DomainTextNormalizer.normalizeBasic(raw)

    private fun tokenize(raw: String): List<String> =
        normalizeBasic(raw).split(" ").filter { it.isNotBlank() }

    private fun buildCoreTitleSignature(raw: String): CoreTitleSignature? {
        val tokens = tokenize(raw)
        if (tokens.isEmpty()) return null
        val normalized = tokens.joinToString(" ")
        val compact = compactCoreKey(normalized)
        return if (compact.length < 2) null else CoreTitleSignature(normalized, compact, tokens)
    }

    private fun stripEdgeNoise(tokens: List<String>): String {
        val list = tokens.toMutableList()
        while (list.size > 1 && list.last() in VERSION_NOISE_WORDS) list.removeAt(list.lastIndex)
        while (list.size > 1 && list.first() in VERSION_NOISE_WORDS) list.removeAt(0)
        return list.joinToString(" ")
    }

    private data class CoreTitleSignature(
        val normalized: String,
        val compact: String,
        val tokens: List<String>,
    ) {
        val tokenSet: Set<String> = tokens.toSet()
        val digits: String = compact.filter { it.isDigit() }
    }

    private fun buildCandidateTitleSignatures(candidate: Track): List<CoreTitleSignature> {
        val signatures = LinkedHashMap<String, CoreTitleSignature>()
        fun addForm(rawNormalized: String) {
            val tokens = tokenize(rawNormalized)
            if (tokens.isEmpty()) return
            val normalized = tokens.joinToString(" ")
            val compact = compactCoreKey(normalized)
            if (compact.length >= 2) {
                signatures.putIfAbsent(compact, CoreTitleSignature(normalized, compact, tokens))
            }
        }

        addForm(extractCoreSongTitle(candidate))

        val cleanedTitle = candidate.title
            .replace(TRAILING_PIPE_OR_SLASH_REGEX, "")
            .replace(BRACKET_CONTENT_REGEX, " ")
            .replace(FEAT_TAIL_REGEX, "")
            .trim()
        val dashParts = cleanedTitle
            .split(DASH_SEPARATOR_REGEX)
            .map { it.replace(FEAT_TAIL_REGEX, "").trim() }
            .filter { it.isNotBlank() }

        if (dashParts.size >= 2) {
            val cleanArtist = normalizeArtist(candidate.artistName)
            val cleanArtistCompact = compactCoreKey(cleanArtist)
            val meaningfulParts = dashParts
                .map { stripEdgeNoise(tokenize(it)) }
                .filter { part ->
                    val partTokens = tokenize(part)
                    partTokens.isNotEmpty() && !partTokens.all { it in VERSION_NOISE_WORDS }
                }

            val nonArtistParts = if (cleanArtistCompact.length >= 2) {
                meaningfulParts.filterNot { part -> compactCoreKey(part) == cleanArtistCompact }
            } else {
                meaningfulParts
            }
            val partsToInspect = nonArtistParts.ifEmpty { meaningfulParts }
            partsToInspect.forEach { part ->
                if (compactCoreKey(part).length >= 3) {
                    addForm(part)
                }
            }
        }

        return signatures.values.toList()
    }

    private fun isSameCoreTitle(
        candidate: CoreTitleSignature,
        excluded: CoreTitleSignature,
    ): Boolean {
        if (candidate.normalized == excluded.normalized || candidate.compact == excluded.compact) {
            return true
        }
        // Distinct numeric suffixes/parts (e.g. "Song 1" vs "Song 2") or distinct 1-char labels
        // (e.g. "Track A" vs "Track B", "Part I" vs "Part II") are different tracks, not typos.
        if (candidate.digits.isNotEmpty() && excluded.digits.isNotEmpty() &&
            candidate.digits != excluded.digits
        ) {
            return false
        }
        if (candidate.tokens.size >= 2 && excluded.tokens.size >= 2 &&
            candidate.tokens.last().length == 1 && excluded.tokens.last().length == 1 &&
            candidate.tokens.last() != excluded.tokens.last()
        ) {
            return false
        }
        if (candidate.tokenSet.size >= 2 && excluded.tokenSet.size >= 2 &&
            tokenJaccard(candidate.tokenSet, excluded.tokenSet) >= FUZZY_JACCARD_THRESHOLD
        ) {
            return true
        }
        if (candidate.compact.length >= FUZZY_LEVENSHTEIN_MIN_COMPACT_LENGTH &&
            excluded.compact.length >= FUZZY_LEVENSHTEIN_MIN_COMPACT_LENGTH &&
            DomainTextNormalizer.isWithinEditDistanceOne(candidate.compact, excluded.compact)
        ) {
            return true
        }
        return false
    }

    private fun tokenJaccard(aTokens: Set<String>, bTokens: Set<String>): Double {
        if (aTokens.isEmpty() || bTokens.isEmpty()) return 0.0
        val intersection = aTokens.count { it in bTokens }
        val union = aTokens.size + bTokens.size - intersection
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }
}
