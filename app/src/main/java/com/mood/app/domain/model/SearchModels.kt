package com.mood.app.domain.model

/**
 * Category filters available on SearchScreen.
 */
enum class SearchFilterType(val label: String) {
    SONGS("Lagu"),
    LYRICS("Lirik"),
    PLAYLISTS("Playlist"),
    ARTISTS("Artis"),
    LOCAL("Perangkat"),
}

/**
 * Lyric-based track search match with optional confirmed lyric quote snippet.
 */
data class LyricSearchMatch(
    val track: Track,
    val matchedSnippet: String? = null,
    val isConfirmedByLyrics: Boolean = false,
)

/**
 * Lightweight artist search match mapped from YouTube Music artist results.
 */
data class ArtistSummary(
    val id: String,
    val name: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
)

/**
 * Aggregated result from enqueuing a batch offline download ("Download All").
 */
data class BatchDownloadResult(
    val enqueuedCount: Int,
    val alreadyDownloadedOrActiveCount: Int,
    val ineligibleCount: Int,
    val failedCount: Int,
    val requiresSignIn: Boolean = false,
    val localSkippedCount: Int = 0,
) {
    val totalEligiblePending: Int get() = enqueuedCount + failedCount

    fun formatSummaryMessage(targetLabel: String = "lagu"): String {
        if (requiresSignIn) return "Silakan login untuk mengunduh $targetLabel."
        val notes = buildList {
            if (localSkippedCount > 0) add("$localSkippedCount lokal dilewati")
            if (alreadyDownloadedOrActiveCount > 0 && enqueuedCount > 0) {
                add("$alreadyDownloadedOrActiveCount sudah offline")
            }
            if (ineligibleCount > 0) add("$ineligibleCount tak tersedia")
            if (failedCount > 0) add("$failedCount gagal")
        }
        return when {
            enqueuedCount > 0 && notes.isNotEmpty() ->
                "Mengunduh $enqueuedCount $targetLabel (${notes.joinToString(", ")})"
            enqueuedCount > 0 ->
                "Mengunduh $enqueuedCount $targetLabel"
            failedCount > 0 ->
                "Sebagian unduhan gagal dijadwalkan ($failedCount gagal)"
            localSkippedCount > 0 && alreadyDownloadedOrActiveCount == 0 && ineligibleCount == 0 ->
                "Semua lagu terpilih sudah tersimpan lokal di perangkat"
            alreadyDownloadedOrActiveCount > 0 && localSkippedCount > 0 ->
                "Lagu sudah tersimpan offline ($localSkippedCount lokal dilewati)"
            alreadyDownloadedOrActiveCount > 0 ->
                "Semua lagu sudah tersimpan offline atau sedang diproses"
            else ->
                "Tidak ada lagu yang dapat diunduh"
        }
    }
}
