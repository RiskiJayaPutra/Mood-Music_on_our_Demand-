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
    private val TOPIC_OR_VEVO_SUFFIX = Regex("(\\s*-\\s*topic$|vevo$)", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")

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
            .split(Regex("\\s+[-–—]\\s+"))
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
     * Returns `true` when [candidate] represents the same core song as any title in [excludedCoreTitles]
     * (used to prevent playing `"Takut"` -> `"Takut"` from a different channel in Autoplay/Radio).
     */
    fun matchesAnyCoreTitle(candidate: Track, excludedCoreTitles: Set<String>): Boolean {
        if (excludedCoreTitles.isEmpty()) return false
        val candCore = extractCoreSongTitle(candidate)
        if (candCore.length < 2) return false
        if (candCore in excludedCoreTitles) return true

        // Also check raw normalized title segments in case uploader was a fan channel formatted as
        // "Song - Artist" instead of "Artist - Song" (e.g., "Takut - Idgitaf").
        val altParts = candidate.title
            .replace(TRAILING_PIPE_OR_SLASH_REGEX, "")
            .replace(BRACKET_CONTENT_REGEX, " ")
            .split(Regex("\\s+[-–—]\\s+"))
            .map { stripEdgeNoise(tokenize(it)) }
            .filter { it.length >= 3 }
        return altParts.any { it in excludedCoreTitles }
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
     * Returns the canonical core-song deduplication key for [track], falling back to [Track.id].
     */
    fun canonicalKey(track: Track): String =
        extractCoreSongTitle(track).ifBlank { track.id }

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
            .split(Regex("\\s+[-–—]\\s+"))
            .map { normalizeBasic(it) }
            .filter { it.isNotBlank() }
        if (dashParts.size >= 2) {
            val coreTitle = extractCoreSongTitle(track)
            val otherHalf = dashParts.firstOrNull { it != coreTitle } ?: dashParts.first()
            if (otherHalf.isNotBlank()) return otherHalf
        }
        return cleanChannelArtist
    }

    fun normalizeArtist(artist: String): String = artist
        .lowercase(Locale.ROOT)
        .replace(TOPIC_OR_VEVO_SUFFIX, "")
        .replace(NON_ALNUM_REGEX, " ")
        .trim()

    private fun normalizeBasic(raw: String): String = raw
        .lowercase(Locale.ROOT)
        .replace(NON_ALNUM_REGEX, " ")
        .trim()

    private fun tokenize(raw: String): List<String> =
        normalizeBasic(raw).split(" ").filter { it.isNotBlank() }

    private fun stripEdgeNoise(tokens: List<String>): String {
        val list = tokens.toMutableList()
        while (list.size > 1 && list.last() in VERSION_NOISE_WORDS) list.removeAt(list.lastIndex)
        while (list.size > 1 && list.first() in VERSION_NOISE_WORDS) list.removeAt(0)
        return list.joinToString(" ")
    }
}
