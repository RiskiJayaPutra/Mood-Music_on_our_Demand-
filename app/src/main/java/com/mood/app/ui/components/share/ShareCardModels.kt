package com.mood.app.ui.components.share

/**
 * Native pixel-exact export aspect ratios for MOOD Ultra-HD Share Studio.
 * Default is `STORY_9_16` (1080×1920) to match Instagram Stories, WhatsApp Status, and TikTok 1:1
 * without platform downscaling blur.
 */
enum class ShareCardAspectRatio(
    val label: String,
    val shortLabel: String,
    val widthPx: Int,
    val heightPx: Int,
) {
    STORY_9_16(
        label = "Story 9:16",
        shortLabel = "9:16",
        widthPx = 1080,
        heightPx = 1920,
    ),
    FEED_4_5(
        label = "Feed 4:5",
        shortLabel = "4:5",
        widthPx = 1080,
        heightPx = 1350,
    ),
    SQUARE_1_1(
        label = "Square 1:1",
        shortLabel = "1:1",
        widthPx = 1080,
        heightPx = 1080,
    );

    fun next(): ShareCardAspectRatio = when (this) {
        STORY_9_16 -> FEED_4_5
        FEED_4_5 -> SQUARE_1_1
        SQUARE_1_1 -> STORY_9_16
    }
}

/**
 * 5 editorial visual presets replacing MOOD's rigid v3 box-in-box share cards.
 */
enum class ShareCardThemePreset(
    val label: String,
) {
    AURA_GLASS("Aura Kaca"),
    EDITORIAL("Editorial"),
    VINYL("Vinyl"),
    CHROMA_BLOCK("Warna Penuh"),
    MIDNIGHT_MINIMAL("Minimalis"),
}

/**
 * Content tab inside Now Playing Share Studio.
 */
enum class ShareStudioTab(val label: String) {
    TRACK("Lagu"),
    LYRIC("Lirik"),
}
