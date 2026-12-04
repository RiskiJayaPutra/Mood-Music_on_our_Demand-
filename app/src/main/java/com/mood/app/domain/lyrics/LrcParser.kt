package com.mood.app.domain.lyrics

import com.mood.app.domain.model.LyricLine
import java.util.Locale

/**
 * Pure Kotlin parser for LRC timestamps and YouTube title/artist noise cleaning before lyric lookup.
 */
object LrcParser {

    private val TIMESTAMP_REGEX = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    private val BRACKETED_YOUTUBE_NOISE_REGEX = Regex(
        "\\((?:official|music\\s*video|lyric(?:s)?|audio|hd|hq|4k|visualizer|mv|live|feat\\.?|ft\\.?)\\b[^)]*\\)|" +
            "\\[(?:official|music\\s*video|lyric(?:s)?|audio|hd|hq|4k|visualizer|mv|live)\\b[^\\]]*\\]",
        RegexOption.IGNORE_CASE,
    )
    private val TOPIC_VEVO_REGEX = Regex("\\s*-\\s*topic$|vevo$|\\s+official$", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Parses LRC text with `[mm:ss.xx]` or `[mm:ss.xxx]` timestamps into chronologically sorted [LyricLine] items.
     */
    fun parseSyncedLyrics(rawLrc: String?): List<LyricLine> {
        if (rawLrc.isNullOrBlank()) return emptyList()
        val parsed = ArrayList<LyricLine>()

        rawLrc.lineSequence().forEach { line ->
            val matches = TIMESTAMP_REGEX.findAll(line).toList()
            if (matches.isEmpty()) return@forEach

            val text = line.replace(TIMESTAMP_REGEX, "").trim()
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
                val totalMs = minutes * 60_000L + seconds * 1_000L + millis
                parsed += LyricLine(timestampMs = totalMs, text = text)
            }
        }

        return parsed.sortedBy { it.timestampMs }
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
     * Strips YouTube Music upload suffixes (`(Official Video)`, `- Topic`, `VEVO`) so LRCLIB matches accurately.
     */
    fun cleanTrackQuery(title: String, artistName: String): Pair<String, String> {
        val cleanArtist = artistName
            .replace(TOPIC_VEVO_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        var cleanTitle = title
            .replace(BRACKETED_YOUTUBE_NOISE_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        // Many YouTube titles are formatted as "Artist - Song Title". Strip duplicate leading artist.
        if (cleanArtist.isNotBlank()) {
            val prefix = "${cleanArtist.lowercase(Locale.ROOT)} - "
            if (cleanTitle.lowercase(Locale.ROOT).startsWith(prefix)) {
                cleanTitle = cleanTitle.substring(prefix.length).trim()
            }
        }

        return cleanTitle.ifBlank { title.trim() } to cleanArtist.ifBlank { artistName.trim() }
    }

    private const val SYNC_LEAD_MS = 150L
}

