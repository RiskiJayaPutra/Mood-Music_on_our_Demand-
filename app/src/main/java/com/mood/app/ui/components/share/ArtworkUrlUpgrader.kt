package com.mood.app.ui.components.share

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor

/**
 * Resolves ultra-high-resolution artwork URLs and eliminates black letterbox bars & adaptive-icon
 * safe-zone bloat so MOOD Share Studio cards render razor-sharp at native 1080px+ resolution.
 */
object ArtworkUrlUpgrader {

    private val GOOGLE_USER_CONTENT_SIZE_REGEX = Regex("=[ws]\\d+(-h\\d+)?[^/?#]*$", RegexOption.IGNORE_CASE)
    private val YTIMG_VIDEO_ID_REGEX = Regex(
        pattern = "https?://(?:[a-z0-9-]+\\.)?ytimg\\.com/vi(?:_webp)?/([A-Za-z0-9_-]{6,})/",
        option = RegexOption.IGNORE_CASE,
    )
    private const val HIGH_RES_GOOGLE_SUFFIX = "=w1080-h1080-l90-rj"
    private const val MEDIUM_RES_GOOGLE_SUFFIX = "=w544-h544-l90-rj"
    private const val FALLBACK_GOOGLE_SUFFIX = "=s800"
    private const val LIST_THUMBNAIL_GOOGLE_SUFFIX = "=w226-h226-l80-rj"
    private const val CELLULAR_NOW_PLAYING_GOOGLE_SUFFIX = "=w544-h544-l85-rj"
    private const val CELLULAR_FALLBACK_GOOGLE_SUFFIX = "=w300-h300-l80-rj"
    private const val BLACK_BAR_LUMINANCE_THRESHOLD = 14.0

    /**
     * Upgrades tiny Google/YouTube Music square thumbnails (`=w60-h60` / `=w120-h120`) to crisp
     * `1080×1080` YouTube Music CDN artwork URLs (`=w1080-h1080-l90-rj`).
     */
    fun upgradeGoogleArtUrl(url: String): String = rewriteGoogleArtUrl(url, HIGH_RES_GOOGLE_SUFFIX)

    /**
     * Rewrites artwork URLs to bandwidth-efficient thumbnail dimensions for compact list/card rows:
     * Google Art hosts -> `=w226-h226-l80-rj`, `ytimg.com` `maxresdefault`/`sddefault` -> `mqdefault.jpg`.
     */
    fun thumbnailUrlForList(artworkUrl: String?): String {
        val trimmed = artworkUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (isGoogleArtHost(trimmed)) {
            return rewriteGoogleArtUrl(trimmed, LIST_THUMBNAIL_GOOGLE_SUFFIX)
        }
        val ytIdFromUrl = YTIMG_VIDEO_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
        if (!ytIdFromUrl.isNullOrBlank() &&
            (trimmed.contains("maxresdefault", ignoreCase = true) || trimmed.contains("sddefault", ignoreCase = true))
        ) {
            return "https://i.ytimg.com/vi/$ytIdFromUrl/mqdefault.jpg"
        }
        return trimmed
    }

    /**
     * Returns an ordered, deduplicated list of lightweight thumbnail candidate URLs for track rows and cards.
     */
    fun candidateUrlsForListThumbnail(artworkUrl: String?): List<String> {
        val raw = artworkUrl?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        val ordered = LinkedHashSet<String>()
        val thumb = thumbnailUrlForList(raw)
        if (thumb.isNotBlank()) ordered += thumb
        ordered += raw
        return ordered.toList()
    }

    /**
     * Returns network-aware candidate URLs for the Now Playing cover:
     * - Unmetered (Wi-Fi): full HD cascade via [candidateUrlsForHighRes]
     * - Metered (Cellular): crisp `544×544` Google Art or `sddefault`/`hqdefault` YouTube covers (skipping `maxresdefault.jpg`)
     */
    fun candidateUrlsForNowPlaying(
        artworkUrl: String?,
        trackId: String? = null,
        isMeteredNetwork: Boolean = false,
    ): List<String> {
        if (!isMeteredNetwork) {
            return candidateUrlsForHighRes(artworkUrl = artworkUrl, trackId = trackId)
        }
        val ordered = LinkedHashSet<String>()
        val raw = artworkUrl?.trim().orEmpty()

        if (raw.isNotEmpty()) {
            if (isGoogleArtHost(raw)) {
                ordered += rewriteGoogleArtUrl(raw, CELLULAR_NOW_PLAYING_GOOGLE_SUFFIX)
                ordered += rewriteGoogleArtUrl(raw, CELLULAR_FALLBACK_GOOGLE_SUFFIX)
            }
            val ytIdFromUrl = YTIMG_VIDEO_ID_REGEX.find(raw)?.groupValues?.getOrNull(1)
            if (!ytIdFromUrl.isNullOrBlank()) {
                ordered += "https://i.ytimg.com/vi/$ytIdFromUrl/sddefault.jpg"
                ordered += "https://i.ytimg.com/vi/$ytIdFromUrl/hqdefault.jpg"
            }
            ordered += raw
        }

        val cleanTrackId = trackId?.trim()
            ?.takeIf { it.length >= 6 && !it.startsWith("local:") && it.matches(Regex("^[A-Za-z0-9_-]+$")) }
        if (cleanTrackId != null && ordered.none { it.contains("sddefault") || it.contains("hqdefault") }) {
            ordered += "https://i.ytimg.com/vi/$cleanTrackId/sddefault.jpg"
            ordered += "https://i.ytimg.com/vi/$cleanTrackId/hqdefault.jpg"
        }

        return ordered.toList()
    }

    /**
     * Returns an ordered cascade of high-res candidate URLs (best quality first) for Coil decoding.
     */
    fun candidateUrlsForHighRes(
        artworkUrl: String?,
        trackId: String? = null,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val raw = artworkUrl?.trim().orEmpty()

        if (raw.isNotEmpty()) {
            if (isGoogleArtHost(raw)) {
                ordered += rewriteGoogleArtUrl(raw, HIGH_RES_GOOGLE_SUFFIX)
                ordered += rewriteGoogleArtUrl(raw, MEDIUM_RES_GOOGLE_SUFFIX)
                ordered += rewriteGoogleArtUrl(raw, FALLBACK_GOOGLE_SUFFIX)
            }
            val ytIdFromUrl = YTIMG_VIDEO_ID_REGEX.find(raw)?.groupValues?.getOrNull(1)
            if (!ytIdFromUrl.isNullOrBlank()) {
                ordered += "https://i.ytimg.com/vi/$ytIdFromUrl/maxresdefault.jpg"
                ordered += "https://i.ytimg.com/vi/$ytIdFromUrl/sddefault.jpg"
                ordered += "https://i.ytimg.com/vi/$ytIdFromUrl/hqdefault.jpg"
            }
            ordered += raw
        }

        val cleanTrackId = trackId?.trim()
            ?.takeIf { it.length >= 6 && !it.startsWith("local:") && it.matches(Regex("^[A-Za-z0-9_-]+$")) }
        if (cleanTrackId != null && ordered.none { it.contains("maxresdefault") }) {
            ordered += "https://i.ytimg.com/vi/$cleanTrackId/maxresdefault.jpg"
            ordered += "https://i.ytimg.com/vi/$cleanTrackId/sddefault.jpg"
            ordered += "https://i.ytimg.com/vi/$cleanTrackId/hqdefault.jpg"
        }

        return ordered.toList()
    }

    /**
     * Returns the first/best high-resolution candidate URL for display, or `null` if blank.
     */
    fun bestDisplayUrl(
        artworkUrl: String?,
        trackId: String? = null,
    ): String? = candidateUrlsForHighRes(artworkUrl = artworkUrl, trackId = trackId)
        .firstOrNull()
        ?.takeIf { it.isNotBlank() }

    private fun isGoogleArtHost(url: String): Boolean =
        url.contains("lh3.googleusercontent.com", ignoreCase = true) ||
            url.contains("yt3.ggpht.com", ignoreCase = true) ||
            url.contains("yt3.googleusercontent.com", ignoreCase = true)

    private fun rewriteGoogleArtUrl(url: String, suffix: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || !isGoogleArtHost(trimmed)) return trimmed
        return if (GOOGLE_USER_CONTENT_SIZE_REGEX.containsMatchIn(trimmed)) {
            GOOGLE_USER_CONTENT_SIZE_REGEX.replace(trimmed, suffix)
        } else {
            "$trimmed$suffix"
        }
    }

    /**
     * Detects and removes top/bottom black letterbox bars found on YouTube 4:3 `hqdefault`/`sddefault`
     * thumbnails so the square cover crop maximizes real image pixels.
     */
    fun cropLetterboxBars(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        if (w < 64 || h < 64) return source
        // Only 4:3-ish landscape images carry standard YouTube 12.5% black letterbox bars.
        val aspect = w.toFloat() / h.toFloat()
        if (aspect !in 1.25f..1.42f) return source

        val bandHeight = (h * 0.125f).toInt().coerceAtLeast(6)
        val seamMargin = (bandHeight / 10).coerceIn(2, 6)
        val topIsBlack = isBandMostlyBlack(source, startY = 1, endY = (bandHeight - seamMargin).coerceAtLeast(2))
        val bottomIsBlack = isBandMostlyBlack(
            source,
            startY = (h - bandHeight + seamMargin).coerceAtMost(h - 2),
            endY = h - 1,
        )
        val centerIsBlack = isBandMostlyBlack(source, startY = h / 3, endY = (h * 2) / 3)
        if (!topIsBlack || !bottomIsBlack || centerIsBlack) return source

        val croppedHeight = (h - bandHeight * 2).coerceAtLeast(16)
        return runCatching {
            Bitmap.createBitmap(source, 0, bandHeight, w, croppedHeight)
        }.getOrDefault(source)
    }

    /**
     * Tightly crops transparent adaptive-icon safe-zone padding around the MOOD Fox mark so the
     * logo renders crisply at full target size instead of shrinking inside empty margins.
     */
    fun cropTightTransparentBounds(source: Bitmap, alphaThreshold: Int = 18): Bitmap {
        val w = source.width
        val h = source.height
        if (w <= 4 || h <= 4) return source

        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1

        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                val alpha = (pixels[rowOffset + x] ushr 24) and 0xFF
                if (alpha >= alphaThreshold) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return source

        // Keep square bounds centered around the tight content box with 2% breathing pad
        val contentW = maxX - minX + 1
        val contentH = maxY - minY + 1
        val side = (maxOf(contentW, contentH) * 1.04f).toInt().coerceAtMost(minOf(w, h))
        val cx = (minX + maxX) / 2
        val cy = (minY + maxY) / 2
        val left = (cx - side / 2).coerceIn(0, (w - side).coerceAtLeast(0))
        val top = (cy - side / 2).coerceIn(0, (h - side).coerceAtLeast(0))
        val safeSide = side.coerceAtMost(minOf(w - left, h - top)).coerceAtLeast(1)

        return runCatching {
            Bitmap.createBitmap(source, left, top, safeSide, safeSide)
        }.getOrDefault(source)
    }

    private fun isBandMostlyBlack(bitmap: Bitmap, startY: Int, endY: Int): Boolean {
        val w = bitmap.width
        val safeStartY = startY.coerceIn(0, (bitmap.height - 1).coerceAtLeast(0))
        val safeEndY = endY.coerceIn(safeStartY + 1, bitmap.height)
        val bandH = safeEndY - safeStartY
        if (w <= 0 || bandH <= 0) return false

        val pixels = IntArray(w * bandH)
        bitmap.getPixels(pixels, 0, w, 0, safeStartY, w, bandH)

        val stepX = (w / 16).coerceAtLeast(1)
        val stepY = (bandH / 6).coerceAtLeast(1)
        var sumLum = 0.0
        var count = 0
        var y = 0
        while (y < bandH) {
            val rowOffset = y * w
            var x = 0
            while (x < w) {
                val px = pixels[rowOffset + x]
                val lum = 0.299 * AndroidColor.red(px) +
                    0.587 * AndroidColor.green(px) +
                    0.114 * AndroidColor.blue(px)
                sumLum += lum
                count += 1
                x += stepX
            }
            y += stepY
        }
        return count > 0 && (sumLum / count) <= BLACK_BAR_LUMINANCE_THRESHOLD
    }
}
