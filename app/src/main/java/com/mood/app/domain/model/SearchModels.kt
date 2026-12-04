package com.mood.app.domain.model

/**
 * Category filters available on SearchScreen.
 */
enum class SearchFilterType(val label: String) {
    SONGS("Songs"),
    PLAYLISTS("Playlists"),
    ARTISTS("Artists"),
    LOCAL("Device"),
}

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
) {
    val totalEligiblePending: Int get() = enqueuedCount + failedCount
}
