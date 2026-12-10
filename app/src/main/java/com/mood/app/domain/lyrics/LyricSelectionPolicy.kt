package com.mood.app.domain.lyrics

import com.mood.app.domain.model.TrackLyrics

/**
 * Unified selectable lyric row model working identically for synced LRC lyrics and plain lyrics.
 */
data class SelectableLyricLine(
    val index: Int,
    val text: String,
    val timestampMs: Long? = null,
    val isStanzaBreakAfter: Boolean = false,
)

/**
 * Immutable multi-line selection state for MOOD's Lyric Share Picker (`1..5` lines).
 */
data class LyricSelectionState(
    val isActive: Boolean = false,
    val selectedIndices: Set<Int> = emptySet(),
    val limitFeedback: String? = null,
) {
    val selectedCount: Int get() = selectedIndices.size
}

/**
 * Splits [TrackLyrics] into selectable non-empty lines regardless of whether synced timestamps exist.
 */
fun TrackLyrics.toSelectableLines(): List<SelectableLyricLine> {
    if (isInstrumental) return emptyList()
    if (syncedLines.isNotEmpty()) {
        return syncedLines
            .mapNotNull { line ->
                val cleaned = line.text.trim()
                if (cleaned.isEmpty() || cleaned == "♪" || cleaned == "♫") {
                    null
                } else {
                    line.timestampMs to cleaned
                }
            }
            .mapIndexed { idx, (ts, text) ->
                SelectableLyricLine(index = idx, text = text, timestampMs = ts)
            }
    }

    val rawPlain = plainLyrics?.takeIf { it.isNotBlank() } ?: return emptyList()
    val rawLines = rawPlain.split(Regex("\\r?\\n"))
    val result = mutableListOf<SelectableLyricLine>()
    var pendingBreak = false
    for (raw in rawLines) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            if (result.isNotEmpty()) pendingBreak = true
            continue
        }
        if (pendingBreak && result.isNotEmpty()) {
            result[result.lastIndex] = result.last().copy(isStanzaBreakAfter = true)
            pendingBreak = false
        }
        result += SelectableLyricLine(index = result.size, text = trimmed, timestampMs = null)
    }
    return result
}

/**
 * Pure contiguous multi-line selection reducer (Spotify/Apple Music style 2-tap range selection):
 * - Tap line A then line D -> automatically selects lines A..D if `<= 5` lines and `<= 260` chars.
 * - Tap boundary line -> deselects that edge.
 * - Tap interior line -> trims range to `min..tapped`.
 * - Tap far away (`> 5` lines away) -> cleanly re-anchors selection to `{tapped}` so the user is never stuck.
 */
object LyricSelectionPolicy {
    const val MAX_LINES = 5
    const val MAX_CHARS = 260

    fun isContiguous(indices: Set<Int>): Boolean {
        if (indices.size <= 1) return true
        val min = indices.min()
        val max = indices.max()
        return (max - min + 1) == indices.size
    }

    fun startWith(index: Int, lines: List<SelectableLyricLine>): LyricSelectionState {
        if (lines.isEmpty()) return LyricSelectionState(isActive = false)
        val safeIndex = index.coerceIn(0, lines.lastIndex)
        return LyricSelectionState(
            isActive = true,
            selectedIndices = setOf(safeIndex),
            limitFeedback = null,
        )
    }

    fun toggle(
        state: LyricSelectionState,
        index: Int,
        lines: List<SelectableLyricLine>,
    ): LyricSelectionState {
        if (index !in lines.indices) return state
        val sanitized = state.selectedIndices.filter { it in lines.indices }
        if (sanitized.isEmpty()) {
            return state.copy(
                isActive = true,
                selectedIndices = setOf(index),
                limitFeedback = null,
            )
        }

        val minIdx = sanitized.min()
        val maxIdx = sanitized.max()
        // Enforce contiguous baseline even if a non-contiguous state was somehow supplied.
        val current = if ((maxIdx - minIdx + 1) <= MAX_LINES) {
            (minIdx..maxIdx).toSet()
        } else {
            setOf(minIdx)
        }
        val activeMin = current.min()
        val activeMax = current.max()

        // Tapping an already-selected line
        if (index in current) {
            return when {
                current.size == 1 -> state.copy(selectedIndices = emptySet(), limitFeedback = null)
                index == activeMin -> state.copy(
                    selectedIndices = ((activeMin + 1)..activeMax).toSet(),
                    limitFeedback = null,
                )
                index == activeMax -> state.copy(
                    selectedIndices = (activeMin until activeMax).toSet(),
                    limitFeedback = null,
                )
                else -> state.copy(selectedIndices = (activeMin..index).toSet(), limitFeedback = null)
            }
        }

        // Tapping an unselected line -> compute contiguous candidate range
        val newMin = minOf(activeMin, index)
        val newMax = maxOf(activeMax, index)
        val spanCount = newMax - newMin + 1

        if (spanCount > MAX_LINES) {
            // Re-anchor cleanly to the newly tapped line so non-contiguous gaps are impossible.
            return state.copy(
                isActive = true,
                selectedIndices = setOf(index),
                limitFeedback = "Maksimal $MAX_LINES baris berurutan — pilihan dipindah ke baris baru",
            )
        }

        val candidateRange = (newMin..newMax).toSet()
        val totalChars = candidateRange.sumOf { lines[it].text.length } + (spanCount - 1)
        if (totalChars > MAX_CHARS) {
            return state.copy(
                selectedIndices = current,
                limitFeedback = "Maksimal $MAX_CHARS karakter agar teks kartu tetap tajam",
            )
        }

        return state.copy(
            isActive = true,
            selectedIndices = candidateRange,
            limitFeedback = null,
        )
    }

    fun selectedTexts(
        state: LyricSelectionState,
        lines: List<SelectableLyricLine>,
    ): List<String> = state.selectedIndices
        .sorted()
        .mapNotNull { idx -> lines.getOrNull(idx)?.text?.takeIf { it.isNotBlank() } }
}
