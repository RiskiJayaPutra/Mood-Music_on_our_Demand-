package com.mood.app.domain.lyrics

import com.mood.app.domain.model.LyricLine
import com.mood.app.domain.policy.DomainTextNormalizer
import com.mood.app.domain.policy.OfficialChannelClassifier
import java.util.Locale

/**
 * Pure Kotlin parser for LRC timestamps (including `[offset:+/-ms]` and Enhanced LRC inline
 * word-tag stripping) and YouTube/label title/artist noise cleaning before lyric lookup.
 */
object LrcParser {

    private val TIMESTAMP_REGEX = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    private val OFFSET_TAG_REGEX = Regex("^\\s*\\[offset:\\s*([+-]?\\d+)\\s*\\]\\s*$", RegexOption.IGNORE_CASE)
    private val METADATA_TAG_REGEX = Regex("^\\s*\\[[a-zA-Z]+:[^\\]]*\\]\\s*$")
    private val ENHANCED_LRC_WORD_TAG_REGEX = Regex("<\\d{1,3}:\\d{2}(?:[.,:]\\d{1,3})?>")
    private val TRAILING_PIPE_OR_OST_REGEX = Regex("\\s*(?:\\|+|//+|•).*$")
    private val BRACKETED_YOUTUBE_NOISE_REGEX = Regex(
        "\\((?:official|music\\s*video|video\\s*klip(?:\\s*resmi)?|lyric(?:s)?|lirik(?:\\s*lagu)?|" +
            "audio|hd|hq|4k|visualizer|mv|live|akustik|acoustic|ost|feat\\.?|ft\\.?)\\b[^)]*\\)|" +
            "\\[(?:official|music\\s*video|video\\s*klip(?:\\s*resmi)?|lyric(?:s)?|lirik(?:\\s*lagu)?|" +
            "audio|hd|hq|4k|visualizer|mv|live|akustik|acoustic|ost|feat\\.?|ft\\.?)\\b[^\\]]*\\]",
        RegexOption.IGNORE_CASE,
    )
    private val FEAT_TAIL_REGEX = Regex(
        "\\s+(?:feat\\.?|ft\\.?|featuring)\\b.*$",
        RegexOption.IGNORE_CASE,
    )
    private val DASH_SEPARATOR_REGEX = Regex("\\s+[-–—]\\s+")
    private val TOPIC_VEVO_REGEX = Regex("\\s*-\\s*topic$|(?<=\\S)vevo$|\\s+official$", RegexOption.IGNORE_CASE)
    private val TRAILING_OFFICIAL_REGEX = Regex("\\s+official$", RegexOption.IGNORE_CASE)

    /** LRC-specific performance/lyrics aggregator channels beyond [OfficialChannelClassifier]. */
    private val LRC_AGGREGATOR_UPLOADER_NAMES = setOf(
        "the first take",
        "genius",
        "starshiptv",
        "stone music",
        "trinity optima",
    )

    /**
     * Parses LRC text with `[mm:ss.xx]` or `[mm:ss.xxx]` timestamps into chronologically sorted
     * [LyricLine] items, applying any `[offset:+/-ms]` header tag and stripping inline Enhanced
     * LRC `<mm:ss.xx>` word timestamps.
     */
    fun parseSyncedLyrics(rawLrc: String?): List<LyricLine> {
        if (rawLrc.isNullOrBlank()) return emptyList()
        val lines = rawLrc.lines()

        var offsetMs = 0L
        for (line in lines) {
            val offsetMatch = OFFSET_TAG_REGEX.matchEntire(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                break
            }
        }

        val parsed = ArrayList<LyricLine>()
        lines.forEach { line ->
            val matches = TIMESTAMP_REGEX.findAll(line).toList()
            if (matches.isEmpty()) return@forEach

            val text = line
                .replace(TIMESTAMP_REGEX, "")
                .replace(ENHANCED_LRC_WORD_TAG_REGEX, "")
                .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
                .trim()
            if (text.isBlank()) return@forEach

            matches.forEach { match ->
                val minutes = match.groupValues[1].toLongOrNull() ?: return@forEach
                val seconds = match.groupValues[2].toLongOrNull() ?: return@forEach
                val fractionRaw = match.groupValues.getOrNull(3).orEmpty()
                val millis = when (fractionRaw.length) {
                    0 -> 0L
                    1 -> (fractionRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fractionRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fractionRaw.take(3).toLongOrNull() ?: 0L
                }
                val totalMs = (minutes * 60_000L + seconds * 1_000L + millis + offsetMs)
                    .coerceAtLeast(0L)
                parsed += LyricLine(timestampMs = totalMs, text = text)
            }
        }

        return parsed.sortedBy { it.timestampMs }
    }

    /**
     * Alias for [parseSyncedLyrics] supporting `[offset:+/-ms]` and Enhanced LRC tag stripping.
     */
    fun parseLrc(rawLrc: String?): List<LyricLine> = parseSyncedLyrics(rawLrc)

    /**
     * Converts LRC text (including Enhanced LRC word tags and metadata headers) into clean plain
     * lyrics text. Used when downgrading duration-drifted synced lyrics to plain display.
     */
    fun stripLrcTimestamps(rawLrc: String): String {
        if (rawLrc.isBlank()) return ""
        return rawLrc.lineSequence()
            .filterNot { METADATA_TAG_REGEX.matches(it) }
            .map { line ->
                line
                    .replace(TIMESTAMP_REGEX, "")
                    .replace(ENHANCED_LRC_WORD_TAG_REGEX, "")
                    .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .joinToString("\n")
    }

    /**
     * Finds the active lyric line index for [positionMs], or `-1` if playback is before the first line.
     */
    fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        val targetMs = positionMs.coerceAtLeast(0L) + SYNC_LEAD_MS
        if (targetMs < lines.first().timestampMs) return -1

        var low = 0
        var high = lines.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timestampMs <= targetMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    /**
     * Returns `true` when [uploaderName] matches a known record label or aggregator channel
     * (e.g., `"Musica Studio's"`, `"Trinity Optima"`, `"1theK"`, `"HYBE LABELS"`, `"VEVO"`).
     */
    fun isLabelUploader(uploaderName: String): Boolean {
        val trimmed = uploaderName.trim()
        if (trimmed.isEmpty()) return false
        if (OfficialChannelClassifier.isTrustedLabelChannel(trimmed)) return true
        val withoutOfficial = trimmed.replace(TRAILING_OFFICIAL_REGEX, "").trim()
        if (withoutOfficial != trimmed && OfficialChannelClassifier.isTrustedLabelChannel(withoutOfficial)) {
            return true
        }
        val normalized = DomainTextNormalizer.normalizeBasic(trimmed)
        if (normalized.isEmpty()) return false
        return normalized in LRC_AGGREGATOR_UPLOADER_NAMES ||
            LRC_AGGREGATOR_UPLOADER_NAMES.any { label ->
                label.length >= 6 && (normalized.startsWith("$label ") || normalized.endsWith(" $label"))
            }
    }

    /**
     * Strips YouTube Music & Indonesian upload noise (`(Official Music Video)`, `(Lirik Lagu)`,
     * `(Video Klip Resmi)`, `(Akustik)`, `| OST ...`, `ft.`/`feat.`, `- Topic`, `VEVO`) and
     * extracts real artist/title from `"Artist - Song"` uploads by record label channels.
     */
    fun cleanTrackQuery(title: String, artistName: String): Pair<String, String> {
        val rawArtist = artistName.trim()
        val labelUpload = isLabelUploader(rawArtist)

        var cleanArtist = rawArtist
            .replace(TOPIC_VEVO_REGEX, "")
            .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
            .trim()

        var cleanTitle = title
            .replace(TRAILING_PIPE_OR_OST_REGEX, "")
            .replace(BRACKETED_YOUTUBE_NOISE_REGEX, " ")
            .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
            .trim()

        val dashParts = cleanTitle
            .split(DASH_SEPARATOR_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

        if (dashParts.size >= 2) {
            if (labelUpload || cleanArtist.isBlank()) {
                // Label channel upload like "NOAH - Separuh Aku" by "Musica Studio's":
                // left side is the actual performing artist, right side is the song title.
                cleanArtist = dashParts[0].replace(FEAT_TAIL_REGEX, "").trim()
                cleanTitle = dashParts.drop(1).joinToString(" - ").trim()
            } else {
                val leftNorm = dashParts[0].lowercase(Locale.ROOT)
                val artistNorm = cleanArtist.lowercase(Locale.ROOT)
                if (leftNorm == artistNorm || leftNorm.startsWith("$artistNorm ") || artistNorm.startsWith("$leftNorm ")) {
                    cleanTitle = dashParts.drop(1).joinToString(" - ").trim()
                }
            }
        }

        cleanTitle = cleanTitle
            .replace(FEAT_TAIL_REGEX, "")
            .replace(DomainTextNormalizer.WHITESPACE_REGEX, " ")
            .trim()

        return cleanTitle.ifBlank { title.trim() } to cleanArtist.ifBlank { rawArtist }
    }

    private const val SYNC_LEAD_MS = 150L
}

