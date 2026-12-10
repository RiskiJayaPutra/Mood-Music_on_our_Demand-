package com.mood.app.ui.components

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Size
import androidx.core.content.FileProvider
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import com.mood.app.R
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeBucketShare
import com.mood.app.domain.recommendation.TimeOfDayBucket
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import com.mood.app.ui.components.share.ShareCardAspectRatio
import com.mood.app.ui.components.share.ShareCardThemePreset
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ultra-HD Canvas rendering engine for MOOD v4.0 Share Studio.
 *
 * Eliminates all 9 social-media blur and visual stiffness issues:
 * - Native pixel-exact export canvases (1080×1920 Story 9:16, 1080×1350 Feed 4:5, 1080×1080 Square 1:1)
 *   with Instagram/WhatsApp Story safe zones (`180px` top / `210px` bottom).
 * - Full crisp Paint flags (`ANTI_ALIAS | SUBPIXEL_TEXT | LINEAR_TEXT | DITHER | FILTER_BITMAP`).
 * - 16-stop smoothstep gradients (RGB-preserved transparent tail) + cached 3.5% monochrome film grain
 *   to eliminate 8-bit banding and YCbCr 4:2:0 platform compression smearing.
 * - Progressive 2× downscaling for large bitmaps and tight-cropped MOOD Fox mark.
 * - 5 editorial presets (`AURA_GLASS`, `EDITORIAL`, `VINYL`, `CHROMA_BLOCK` with WCAG 4.5:1 ink solver,
 *   and `MIDNIGHT_MINIMAL`), multi-line dynamic optical lyric typography, and redesigned Bento Insights.
 */
object ShareCardRenderer {
    const val CARD_WIDTH = 1080
    const val CARD_HEIGHT = 1350

    private const val COLOR_OBSIDIAN = 0xFF0A0C11.toInt()
    private const val COLOR_EDITORIAL_BG = 0xFF111110.toInt()
    private const val COLOR_VINYL_BG = 0xFF0C0E13.toInt()
    private const val COLOR_OLED_BLACK = 0xFF000000.toInt()
    private const val COLOR_INK_LIGHT = 0xFFF6F7FA.toInt()
    private const val COLOR_INK_DARK = 0xFF101218.toInt()
    private const val DEFAULT_ACCENT = 0xFF1DB954.toInt()

    @Volatile
    private var cachedGrainTile: Bitmap? = null

    private data class CardPalette(
        val bgTop: Int,
        val bgMid: Int,
        val bgBottom: Int,
        val accent: Int,
        val secondaryGlow: Int,
        val surfaceFill: Int,
        val surfaceStroke: Int,
        val primaryInk: Int,
        val secondaryInk: Int,
        val tertiaryInk: Int,
        val dividerInk: Int,
        val isDarkBackground: Boolean,
        val useSerifHeadline: Boolean,
        val showGrain: Boolean,
        val grainAlpha: Int,
    )

    private data class SafeMetrics(
        val top: Float,
        val bottom: Float,
        val side: Float,
    )

    /** Backward-compatible 4:5 Track/Single-Quote entry point. */
    fun renderTrackCard(
        track: Track,
        lyricQuote: String? = null,
        accentColorArgb: Int = DEFAULT_ACCENT,
        artworkBitmap: Bitmap? = null,
        brandLogoBitmap: Bitmap? = null,
    ): Bitmap = renderTrackOrLyricCard(
        track = track,
        lyricLines = lyricQuote?.trim()?.takeIf { it.isNotEmpty() }?.let(::listOf).orEmpty(),
        preset = ShareCardThemePreset.AURA_GLASS,
        aspectRatio = ShareCardAspectRatio.FEED_4_5,
        accentColorArgb = accentColorArgb,
        artworkBitmap = artworkBitmap,
        brandLogoBitmap = brandLogoBitmap,
    )

    /** Backward-compatible 4:5 Insights Recap entry point. */
    fun renderInsightsCard(
        insights: ListeningInsights,
        accentColorArgb: Int = DEFAULT_ACCENT,
        brandLogoBitmap: Bitmap? = null,
    ): Bitmap = renderInsightsStudioCard(
        insights = insights,
        userDisplayName = null,
        preset = ShareCardThemePreset.AURA_GLASS,
        aspectRatio = ShareCardAspectRatio.FEED_4_5,
        accentColorArgb = accentColorArgb,
        artistArtworks = emptyMap(),
        trackArtworks = emptyMap(),
        brandLogoBitmap = brandLogoBitmap,
    )

    /**
     * Renders either a Multi-Line Lyric Card (when [lyricLines] is non-empty) or an editorial
     * Track / Now Playing Card across any [ShareCardThemePreset] and [ShareCardAspectRatio].
     *
     * Pass [renderScale] = `0.5f` for fast off-main WYSIWYG previews and `1.0f` for native HD export.
     */
    fun renderTrackOrLyricCard(
        track: Track,
        lyricLines: List<String> = emptyList(),
        preset: ShareCardThemePreset = ShareCardThemePreset.AURA_GLASS,
        aspectRatio: ShareCardAspectRatio = ShareCardAspectRatio.STORY_9_16,
        accentColorArgb: Int = DEFAULT_ACCENT,
        artworkBitmap: Bitmap? = null,
        brandLogoBitmap: Bitmap? = null,
        positionMs: Long = 0L,
        durationMs: Long = 0L,
        isPlaying: Boolean = true,
        renderScale: Float = 1f,
    ): Bitmap {
        val logicalW = aspectRatio.widthPx.toFloat()
        val logicalH = aspectRatio.heightPx.toFloat()
        val safeScale = renderScale.coerceIn(0.25f, 1.5f)
        val outW = (logicalW * safeScale).roundToInt().coerceAtLeast(1)
        val outH = (logicalH * safeScale).roundToInt().coerceAtLeast(1)

        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(outW / logicalW, outH / logicalH)

        val palette = resolvePalette(preset, accentColorArgb)
        val safe = safeMetricsFor(aspectRatio)
        val cleanedLines = lyricLines.map { it.trim() }.filter { it.isNotEmpty() }.take(5)

        drawBackdrop(
            canvas = canvas,
            w = logicalW,
            h = logicalH,
            palette = palette,
            preset = preset,
            artworkWash = if (cleanedLines.isEmpty()) artworkBitmap else null,
        )

        if (cleanedLines.isNotEmpty()) {
            drawMultiLineLyricLayout(
                canvas = canvas,
                w = logicalW,
                h = logicalH,
                safe = safe,
                track = track,
                lyricLines = cleanedLines,
                palette = palette,
                preset = preset,
                aspectRatio = aspectRatio,
                artworkBitmap = artworkBitmap,
                brandLogoBitmap = brandLogoBitmap,
            )
        } else {
            drawTrackShowcaseLayout(
                canvas = canvas,
                w = logicalW,
                h = logicalH,
                safe = safe,
                track = track,
                palette = palette,
                preset = preset,
                aspectRatio = aspectRatio,
                artworkBitmap = artworkBitmap,
                brandLogoBitmap = brandLogoBitmap,
                positionMs = positionMs,
                durationMs = durationMs,
                isPlaying = isPlaying,
            )
        }

        return bitmap
    }

    /**
     * Renders the redesigned v4 Bento Listening Insights Recap card with optional artist/track
     * artworks, personal display name, share bars, and 4-segment time-of-day rhythm bar.
     */
    fun renderInsightsStudioCard(
        insights: ListeningInsights,
        userDisplayName: String? = null,
        preset: ShareCardThemePreset = ShareCardThemePreset.AURA_GLASS,
        aspectRatio: ShareCardAspectRatio = ShareCardAspectRatio.STORY_9_16,
        accentColorArgb: Int = DEFAULT_ACCENT,
        artistArtworks: Map<String, Bitmap> = emptyMap(),
        trackArtworks: Map<String, Bitmap> = emptyMap(),
        brandLogoBitmap: Bitmap? = null,
        renderScale: Float = 1f,
    ): Bitmap {
        val logicalW = aspectRatio.widthPx.toFloat()
        val logicalH = aspectRatio.heightPx.toFloat()
        val safeScale = renderScale.coerceIn(0.25f, 1.5f)
        val outW = (logicalW * safeScale).roundToInt().coerceAtLeast(1)
        val outH = (logicalH * safeScale).roundToInt().coerceAtLeast(1)

        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(outW / logicalW, outH / logicalH)

        val palette = resolvePalette(preset, accentColorArgb)
        val safe = safeMetricsFor(aspectRatio)

        drawBackdrop(
            canvas = canvas,
            w = logicalW,
            h = logicalH,
            palette = palette,
            preset = preset,
            artworkWash = null,
        )

        drawBentoInsightsLayout(
            canvas = canvas,
            w = logicalW,
            h = logicalH,
            safe = safe,
            insights = insights,
            userDisplayName = userDisplayName,
            palette = palette,
            preset = preset,
            aspectRatio = aspectRatio,
            artistArtworks = artistArtworks,
            trackArtworks = trackArtworks,
            brandLogoBitmap = brandLogoBitmap,
        )

        return bitmap
    }

    /** Returns hex strings (`#RRGGBB`) matching the preset backdrop for Instagram Story intent extras. */
    fun backdropHexColors(
        preset: ShareCardThemePreset,
        accentColorArgb: Int = DEFAULT_ACCENT,
    ): Pair<String, String> {
        val p = resolvePalette(preset, accentColorArgb)
        return toHexRgb(p.bgTop) to toHexRgb(p.bgBottom)
    }

    // -------------------------------------------------------------------------
    // Card 1: Multi-Line Lyric Card
    // -------------------------------------------------------------------------

    private fun drawMultiLineLyricLayout(
        canvas: Canvas,
        w: Float,
        h: Float,
        safe: SafeMetrics,
        track: Track,
        lyricLines: List<String>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        aspectRatio: ShareCardAspectRatio,
        artworkBitmap: Bitmap?,
        brandLogoBitmap: Bitmap?,
    ) {
        val contentLeft = safe.side
        val contentRight = w - safe.side
        val isSquare = aspectRatio == ShareCardAspectRatio.SQUARE_1_1

        // 1. Editorial Track Header Row (full circular vinyl on VINYL, bold square cover otherwise)
        val headerTop = safe.top
        val artSize = if (isSquare) 128f else 148f
        val artRadius = if (isSquare) 22f else 26f
        val artRect = RectF(contentLeft, headerTop, contentLeft + artSize, headerTop + artSize).snap()
        if (preset == ShareCardThemePreset.VINYL) {
            drawVinylDisc(
                canvas = canvas,
                centerX = contentLeft + artSize / 2f,
                centerY = headerTop + artSize / 2f,
                radius = artSize / 2f,
                labelColor = palette.accent,
                artworkBitmap = artworkBitmap,
            )
        } else {
            drawRoundedArtwork(
                canvas = canvas,
                rect = artRect,
                radius = artRadius,
                artworkBitmap = artworkBitmap,
                accentColorArgb = palette.accent,
                borderColor = palette.surfaceStroke,
                drawShadow = true,
            )
        }

        val metaGap = if (isSquare) 28f else 32f
        val metaLeft = artRect.right + metaGap
        val metaWidth = (contentRight - metaLeft).toInt().coerceAtLeast(160)
        val headerTitlePaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (isSquare) 44f else 48f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = -0.015f,
        )
        val headerArtistPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (isSquare) 32f else 34f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )
        val titleArtistGap = if (isSquare) 6f else 8f
        val titleLayout = buildStaticLayout(track.title, headerTitlePaint, metaWidth, maxLines = 2, lineMult = 1.08f)
        val artistLayout = buildStaticLayout(track.artistName, headerArtistPaint, metaWidth, maxLines = 1, lineMult = 1.05f)
        val metaTotalH = titleLayout.height + titleArtistGap + artistLayout.height
        val metaTop = (artRect.centerY() - metaTotalH / 2f).coerceAtLeast(artRect.top)
        drawLayout(canvas, titleLayout, metaLeft, metaTop)
        drawLayout(canvas, artistLayout, metaLeft, metaTop + titleLayout.height + titleArtistGap)
        val headerBottom = maxOf(artRect.bottom, metaTop + metaTotalH)

        // Subtle divider rule on EDITORIAL and MIDNIGHT_MINIMAL
        val dividerY = headerBottom + if (isSquare) 26f else 38f
        if (preset == ShareCardThemePreset.EDITORIAL || preset == ShareCardThemePreset.MIDNIGHT_MINIMAL) {
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.dividerInk
                strokeWidth = 2f
            }
            canvas.drawLine(contentLeft, dividerY, contentRight, dividerY, linePaint)
        }

        // 2. Hero Multi-Line Lyric Stage (Open Typography — NO stiff box-in-box!)
        val footerHeight = 76f
        val footerTop = h - safe.bottom - footerHeight
        val stageTop = dividerY + if (isSquare) 24f else 36f
        val stageBottom = footerTop - 32f
        val stageHeight = (stageBottom - stageTop).coerceAtLeast(240f)

        val hasAccentRail = preset == ShareCardThemePreset.AURA_GLASS ||
            preset == ShareCardThemePreset.VINYL ||
            preset == ShareCardThemePreset.MIDNIGHT_MINIMAL
        val textLeft = if (hasAccentRail) contentLeft + 34f else contentLeft
        val textWidth = (contentRight - textLeft).toInt().coerceAtLeast(220)

        // Smart Auto-Fill Optical Typography Engine:
        // Search down from an ambitious editorial ceiling to find the largest crisp font size
        // whose combined multi-line block fills ~80% of the stage with clean breathing margins.
        val maxFont = when {
            lyricLines.size <= 2 -> if (isSquare) 92f else 108f
            lyricLines.size == 3 -> if (isSquare) 80f else 92f
            else -> if (isSquare) 70f else 82f
        }
        val minFont = 44f
        val emergencyMinFont = 32f
        var fontSize = maxFont

        val quoteTypeface = if (palette.useSerifHeadline) {
            Typeface.create(Typeface.SERIF, Typeface.BOLD)
        } else {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        val quoteGlyphSpace = if (preset == ShareCardThemePreset.EDITORIAL || preset == ShareCardThemePreset.CHROMA_BLOCK) 58f else 0f
        val usableStageH = (stageHeight - quoteGlyphSpace).coerceAtLeast(180f)
        val targetFillHeight = (stageHeight * 0.80f - quoteGlyphSpace).coerceAtLeast(180f)

        var measuredLayouts: List<StaticLayout>
        var measuredTotalH: Float
        var measuredLineGap: Float
        while (true) {
            val lineGap = if (lyricLines.size <= 1) 0f else (fontSize * 0.34f).coerceIn(16f, 34f)
            val lyricPaint = crispTextPaint(
                color = palette.primaryInk,
                size = fontSize,
                typeface = quoteTypeface,
                letterSpacing = if (palette.useSerifHeadline) -0.01f else -0.02f,
            )
            val layouts = lyricLines.map { line ->
                buildStaticLayout(
                    text = line,
                    paint = lyricPaint,
                    width = textWidth,
                    maxLines = 6,
                    lineMult = 1.18f,
                    ellipsize = false,
                )
            }
            val combinedH = layouts.sumOf { it.height }.toFloat() + lineGap * (layouts.size - 1).coerceAtLeast(0)
            val fitsTarget = combinedH <= targetFillHeight
            val reachedFloorAndFitsStage = fontSize <= minFont && combinedH <= usableStageH
            if (fitsTarget || reachedFloorAndFitsStage || fontSize <= emergencyMinFont) {
                measuredLayouts = layouts
                measuredTotalH = combinedH
                measuredLineGap = lineGap
                break
            }
            fontSize -= 2f
        }

        val blockTotalH = measuredTotalH + quoteGlyphSpace
        val blockTop = (stageTop + (stageHeight - blockTotalH) * 0.48f).coerceAtLeast(stageTop)

        if (quoteGlyphSpace > 0f) {
            val quoteMarkPaint = crispTextPaint(
                color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) withAlpha(palette.primaryInk, 120) else palette.accent,
                size = 96f,
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD),
            )
            canvas.drawText("“", textLeft - 4f, blockTop + 68f, quoteMarkPaint)
        }

        val lyricsStartY = blockTop + quoteGlyphSpace
        if (hasAccentRail) {
            val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    contentLeft,
                    lyricsStartY,
                    contentLeft,
                    lyricsStartY + measuredTotalH,
                    palette.accent,
                    withAlpha(palette.accent, 90),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(
                RectF(contentLeft, lyricsStartY + 6f, contentLeft + 8f, lyricsStartY + measuredTotalH - 6f).snap(),
                4f,
                4f,
                railPaint,
            )
        }

        var cursorY = lyricsStartY
        measuredLayouts.forEachIndexed { index, layout ->
            drawLayout(canvas, layout, textLeft, cursorY)
            cursorY += layout.height + if (index < measuredLayouts.lastIndex) measuredLineGap else 0f
        }

        // 3. Signature Brand Footer (clean monochrome logo + MOOD, no right-side clutter)
        drawSignatureFooter(
            canvas = canvas,
            left = contentLeft,
            right = contentRight,
            top = footerTop,
            badgeLabel = "",
            palette = palette,
            brandLogoBitmap = brandLogoBitmap,
        )
    }

    // -------------------------------------------------------------------------
    // Card 2: Track / Now Playing Card
    // -------------------------------------------------------------------------

    private fun drawTrackShowcaseLayout(
        canvas: Canvas,
        w: Float,
        h: Float,
        safe: SafeMetrics,
        track: Track,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        aspectRatio: ShareCardAspectRatio,
        artworkBitmap: Bitmap?,
        brandLogoBitmap: Bitmap?,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
    ) {
        val contentLeft = safe.side
        val contentRight = w - safe.side
        val contentW = contentRight - contentLeft

        // Centered Eyebrow Header
        val eyebrowPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.16f,
            align = Paint.Align.CENTER,
        )
        val eyebrowY = safe.top + 28f
        val eyebrowText = if (track.releaseYear != null && track.releaseYear in 1900..2100) {
            "SEDANG DIPUTAR · ${track.releaseYear}"
        } else {
            "SEDANG DIPUTAR"
        }
        canvas.drawText(eyebrowText, w / 2f, eyebrowY, eyebrowPaint)

        // Pre-measure showcase block for true optical vertical & horizontal centering
        val isVinyl = preset == ShareCardThemePreset.VINYL
        val artSize = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 680f
            ShareCardAspectRatio.FEED_4_5 -> 530f
            ShareCardAspectRatio.SQUARE_1_1 -> 390f
        }
        val gapToMeta = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 56f
            ShareCardAspectRatio.FEED_4_5 -> 38f
            ShareCardAspectRatio.SQUARE_1_1 -> 24f
        }
        val titleSize = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 58f
            ShareCardAspectRatio.FEED_4_5 -> 52f
            ShareCardAspectRatio.SQUARE_1_1 -> 44f
        }
        val titlePaint = crispTextPaint(
            color = palette.primaryInk,
            size = titleSize,
            typeface = Typeface.create(
                if (palette.useSerifHeadline) Typeface.SERIF else Typeface.SANS_SERIF,
                Typeface.BOLD,
            ),
            letterSpacing = -0.02f,
        )
        val artistPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 30f else 36f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )

        val textWidth = contentW.toInt().coerceAtLeast(220)
        val titleLayout = buildStaticLayout(
            text = track.title,
            paint = titlePaint,
            width = textWidth,
            maxLines = 2,
            lineMult = 1.12f,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )
        val artistSubtitle = formatArtistSubtitle(track)
        val artistLayout = buildStaticLayout(
            text = artistSubtitle,
            paint = artistPaint,
            width = textWidth,
            maxLines = 1,
            lineMult = 1.1f,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )

        val footerHeight = 76f
        val footerTop = h - safe.bottom - footerHeight
        val stageTop = eyebrowY + 24f
        val stageBottom = footerTop - 28f
        val stageH = (stageBottom - stageTop).coerceAtLeast(320f)

        val scrubberGap = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 44f
            ShareCardAspectRatio.FEED_4_5 -> 30f
            ShareCardAspectRatio.SQUARE_1_1 -> 20f
        }
        val scrubberTotalH = 42f
        val transportGap = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 40f
            ShareCardAspectRatio.FEED_4_5 -> 28f
            ShareCardAspectRatio.SQUARE_1_1 -> 18f
        }
        val transportCircleSize = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 98f
            ShareCardAspectRatio.FEED_4_5 -> 84f
            ShareCardAspectRatio.SQUARE_1_1 -> 70f
        }
        val effectiveDurationMs = if (durationMs > 0L) durationMs else track.durationSec * 1000L
        val baseBlockH = artSize + gapToMeta + titleLayout.height + 12f + artistLayout.height
        val showScrubber = effectiveDurationMs > 0L && (baseBlockH + scrubberGap + scrubberTotalH) <= stageH
        val blockWithScrubberH = baseBlockH + if (showScrubber) scrubberGap + scrubberTotalH else 0f
        val showTransportControls = (blockWithScrubberH + transportGap + transportCircleSize) <= stageH
        val totalBlockH = blockWithScrubberH + if (showTransportControls) transportGap + transportCircleSize else 0f
        val blockTop = (stageTop + (stageH - totalBlockH) * 0.48f).coerceAtLeast(stageTop)

        // Centered Hero Artwork (full circular vinyl on VINYL, rounded cover on other presets)
        val artTop = blockTop
        val artLeft = (w - artSize) / 2f
        val artRect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize).snap()
        if (isVinyl) {
            drawVinylDisc(
                canvas = canvas,
                centerX = w / 2f,
                centerY = artTop + artSize / 2f,
                radius = artSize / 2f,
                labelColor = palette.accent,
                artworkBitmap = artworkBitmap,
            )
        } else {
            drawRoundedArtwork(
                canvas = canvas,
                rect = artRect,
                radius = if (preset == ShareCardThemePreset.EDITORIAL) 18f else 42f,
                artworkBitmap = artworkBitmap,
                accentColorArgb = palette.accent,
                borderColor = palette.surfaceStroke,
                drawShadow = true,
            )
        }

        // Centered Track Title & Artist
        val metaTop = artRect.bottom + gapToMeta
        drawLayout(canvas, titleLayout, contentLeft, metaTop)

        var cursorY = metaTop + titleLayout.height + 12f
        drawLayout(canvas, artistLayout, contentLeft, cursorY)
        cursorY += artistLayout.height

        // Centered Playback Progress Scrubber
        if (showScrubber) {
            val scrubberW = minOf(contentW, 820f)
            val scrubberLeft = (w - scrubberW) / 2f
            val scrubberRight = scrubberLeft + scrubberW
            val barY = cursorY + scrubberGap
            val progress = if (positionMs > 0L) {
                (positionMs.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0.06f, 0.94f)
            } else {
                0.38f
            }
            val barTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(palette.primaryInk, 42)
            }
            val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.primaryInk else palette.accent
            }
            val barRect = RectF(scrubberLeft, barY, scrubberRight, barY + 8f).snap()
            canvas.drawRoundRect(barRect, 4f, 4f, barTrackPaint)
            val fillRight = (scrubberLeft + scrubberW * progress).coerceIn(scrubberLeft + 16f, scrubberRight)
            canvas.drawRoundRect(RectF(scrubberLeft, barY, fillRight, barY + 8f).snap(), 4f, 4f, barFillPaint)
            canvas.drawCircle(fillRight, barY + 4f, 10f, barFillPaint)

            val timePaintLeft = crispTextPaint(
                color = palette.tertiaryInk,
                size = 24f,
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
            )
            val timePaintRight = crispTextPaint(
                color = palette.tertiaryInk,
                size = 24f,
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
                align = Paint.Align.RIGHT,
            )
            val shownPosMs = if (positionMs > 0L) positionMs else (effectiveDurationMs * progress).toLong()
            canvas.drawText(formatDurationMs(shownPosMs), scrubberLeft, barY + 38f, timePaintLeft)
            canvas.drawText(formatDurationMs(effectiveDurationMs), scrubberRight, barY + 38f, timePaintRight)
            cursorY = barY + scrubberTotalH
        }

        // Centered Media Transport Controls (Previous | Pause/Continue | Next) — Lagu card only
        if (showTransportControls) {
            val transportCenterY = cursorY + transportGap + transportCircleSize / 2f
            drawTrackCardTransportControls(
                canvas = canvas,
                centerX = w / 2f,
                centerY = transportCenterY,
                circleDiameter = transportCircleSize,
                isPlaying = isPlaying,
                palette = palette,
            )
        }

        // Signature Footer
        val badge = if (track.isLocalDeviceTrack) "KOLEKSI LOKAL" else "MOOD STREAM"
        drawSignatureFooter(
            canvas = canvas,
            left = contentLeft,
            right = contentRight,
            top = footerTop,
            badgeLabel = badge,
            palette = palette,
            brandLogoBitmap = brandLogoBitmap,
        )
    }

    private fun drawTrackCardTransportControls(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        circleDiameter: Float,
        isPlaying: Boolean,
        palette: CardPalette,
    ) {
        val radius = circleDiameter / 2f
        val sideOffset = circleDiameter * 1.62f
        val skipSize = circleDiameter * 0.44f

        // Center Pause / Continue circular button with high-contrast ink
        val circleFill = palette.primaryInk
        val circleLum = relativeLuminance(circleFill)
        val glyphInk = if (circleLum > 0.35) COLOR_INK_DARK else COLOR_INK_LIGHT

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(0xFF000000.toInt(), 64)
        }
        canvas.drawCircle(centerX, centerY + 4f, radius, shadowPaint)

        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = circleFill
        }
        canvas.drawCircle(centerX, centerY, radius, circlePaint)

        val centerGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = glyphInk
            style = Paint.Style.FILL
        }
        if (isPlaying) {
            // Pause icon (two rounded vertical bars)
            val barW = circleDiameter * 0.115f
            val barH = circleDiameter * 0.36f
            val barGap = circleDiameter * 0.11f
            val barCorner = barW * 0.45f
            val leftBarRight = centerX - barGap / 2f
            val rightBarLeft = centerX + barGap / 2f
            canvas.drawRoundRect(
                RectF(leftBarRight - barW, centerY - barH / 2f, leftBarRight, centerY + barH / 2f).snap(),
                barCorner,
                barCorner,
                centerGlyphPaint,
            )
            canvas.drawRoundRect(
                RectF(rightBarLeft, centerY - barH / 2f, rightBarLeft + barW, centerY + barH / 2f).snap(),
                barCorner,
                barCorner,
                centerGlyphPaint,
            )
        } else {
            // Play / Continue triangle (optically shifted right slightly)
            val triH = circleDiameter * 0.38f
            val triW = triH * 0.86f
            val triLeft = centerX - triW * 0.40f
            val playPath = Path().apply {
                moveTo(triLeft, centerY - triH / 2f)
                lineTo(triLeft + triW, centerY)
                lineTo(triLeft, centerY + triH / 2f)
                close()
            }
            canvas.drawPath(playPath, centerGlyphPaint)
        }

        // Left (Previous |◀) and Right (Next ▶|) icons
        val skipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(palette.primaryInk, 224)
            style = Paint.Style.FILL
        }
        val barW = skipSize * 0.16f
        val barH = skipSize * 0.74f
        val triW = skipSize * 0.56f
        val triH = skipSize * 0.72f
        val totalSkipW = barW + triW
        val barRadius = barW * 0.45f

        // Previous icon on the left
        val prevCenterX = centerX - sideOffset
        val prevBarLeft = prevCenterX - totalSkipW / 2f
        canvas.drawRoundRect(
            RectF(prevBarLeft, centerY - barH / 2f, prevBarLeft + barW, centerY + barH / 2f).snap(),
            barRadius,
            barRadius,
            skipPaint,
        )
        val prevTriTipX = prevBarLeft + barW
        val prevTriPath = Path().apply {
            moveTo(prevTriTipX, centerY)
            lineTo(prevTriTipX + triW, centerY - triH / 2f)
            lineTo(prevTriTipX + triW, centerY + triH / 2f)
            close()
        }
        canvas.drawPath(prevTriPath, skipPaint)

        // Next icon on the right
        val nextCenterX = centerX + sideOffset
        val nextTriLeft = nextCenterX - totalSkipW / 2f
        val nextTriTipX = nextTriLeft + triW
        val nextTriPath = Path().apply {
            moveTo(nextTriLeft, centerY - triH / 2f)
            lineTo(nextTriTipX, centerY)
            lineTo(nextTriLeft, centerY + triH / 2f)
            close()
        }
        canvas.drawPath(nextTriPath, skipPaint)
        canvas.drawRoundRect(
            RectF(nextTriTipX, centerY - barH / 2f, nextTriTipX + barW, centerY + barH / 2f).snap(),
            barRadius,
            barRadius,
            skipPaint,
        )
    }

    // -------------------------------------------------------------------------
    // Card 3: Bento Listening Insights Card
    // -------------------------------------------------------------------------

    private fun drawBentoInsightsLayout(
        canvas: Canvas,
        w: Float,
        h: Float,
        safe: SafeMetrics,
        insights: ListeningInsights,
        userDisplayName: String?,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        aspectRatio: ShareCardAspectRatio,
        artistArtworks: Map<String, Bitmap>,
        trackArtworks: Map<String, Bitmap>,
        brandLogoBitmap: Bitmap?,
    ) {
        val contentLeft = safe.side
        val contentRight = w - safe.side
        val contentW = contentRight - contentLeft
        val gap = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 20f else 26f

        // 1. Header Row: Eyebrow + Optional Display Name Pill
        var cursorY = safe.top
        val eyebrowPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.16f,
        )
        canvas.drawText("MOOD LISTENING RECAP", contentLeft, cursorY + 28f, eyebrowPaint)

        val cleanName = userDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanName != null) {
            drawPillBadge(
                canvas = canvas,
                right = contentRight,
                top = cursorY,
                text = cleanName.take(18),
                bgColor = palette.surfaceFill,
                strokeColor = palette.surfaceStroke,
                textColor = palette.primaryInk,
            )
        }
        cursorY += 60f

        // 2. Hero Bento Tile (Big Minutes + Inline Stat Chips)
        val heroH = when (aspectRatio) {
            ShareCardAspectRatio.STORY_9_16 -> 276f
            ShareCardAspectRatio.FEED_4_5 -> 236f
            ShareCardAspectRatio.SQUARE_1_1 -> 206f
        }
        val heroRect = RectF(contentLeft, cursorY, contentRight, cursorY + heroH).snap()
        drawBentoTile(canvas, heroRect, palette, preset, cornerRadius = 32f)

        val heroPadX = 36f
        val heroNumberPaint = crispTextPaint(
            color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.primaryInk else palette.accent,
            size = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 84f else 108f,
            typeface = Typeface.create(
                if (palette.useSerifHeadline) Typeface.SERIF else Typeface.SANS_SERIF,
                Typeface.BOLD,
            ),
            letterSpacing = -0.03f,
        )
        val heroUnitPaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 30f else 34f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val minutesVal = insights.formattedMinutesValue()
        val valWidth = heroNumberPaint.measureText(minutesVal)
        val numBaseline = heroRect.top + if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) 104f else 132f
        canvas.drawText(minutesVal, heroRect.left + heroPadX, numBaseline, heroNumberPaint)
        canvas.drawText("menit mendengarkan", heroRect.left + heroPadX + valWidth + 18f, numBaseline - 8f, heroUnitPaint)

        // Two sleek stat chips inside hero tile
        val chipTop = heroRect.bottom - 74f
        var chipLeft = heroRect.left + heroPadX
        chipLeft = drawInlineStatChip(
            canvas = canvas,
            left = chipLeft,
            top = chipTop,
            text = "${insights.totalTracksPlayed} pemutaran",
            palette = palette,
        ) + 14f
        val peakBucket = insights.peakBucket
        if (peakBucket != null) {
            drawInlineStatChip(
                canvas = canvas,
                left = chipLeft,
                top = chipTop,
                text = "Puncak: ${peakBucket.title}",
                palette = palette,
            )
        }

        cursorY = heroRect.bottom + gap

        val footerHeight = 76f
        val footerTop = h - safe.bottom - footerHeight
        val availableBodyH = (footerTop - 24f - cursorY).coerceAtLeast(360f)

        if (aspectRatio == ShareCardAspectRatio.SQUARE_1_1) {
            // 2-Column Compact Bento for Square 1:1 (Top Artists Left | Top Tracks Right)
            val colW = (contentW - gap) / 2f
            val leftRect = RectF(contentLeft, cursorY, contentLeft + colW, cursorY + availableBodyH).snap()
            val rightRect = RectF(contentLeft + colW + gap, cursorY, contentRight, cursorY + availableBodyH).snap()
            drawTopArtistsTile(canvas, leftRect, insights.topArtists.take(3), artistArtworks, palette, preset, compact = true)
            drawTopTracksTile(canvas, rightRect, insights.topTracks.take(3), trackArtworks, palette, preset, compact = true)
        } else {
            // Stacked Bento for 9:16 and 4:5 (Top Artists + Top Tracks + Time Distribution Bar)
            val showDistribution = insights.timeDistribution.isNotEmpty()
            val distH = if (showDistribution) {
                if (aspectRatio == ShareCardAspectRatio.STORY_9_16) 172f else 148f
            } else {
                0f
            }
            val listBudgetH = availableBodyH - (if (showDistribution) distH + gap else 0f)
            val artistsH = (listBudgetH - gap) * 0.48f
            val tracksH = listBudgetH - gap - artistsH

            val artistsRect = RectF(contentLeft, cursorY, contentRight, cursorY + artistsH).snap()
            drawTopArtistsTile(canvas, artistsRect, insights.topArtists.take(3), artistArtworks, palette, preset, compact = false)

            val tracksRect = RectF(contentLeft, artistsRect.bottom + gap, contentRight, artistsRect.bottom + gap + tracksH).snap()
            drawTopTracksTile(canvas, tracksRect, insights.topTracks.take(3), trackArtworks, palette, preset, compact = false)

            if (showDistribution) {
                val distRect = RectF(contentLeft, tracksRect.bottom + gap, contentRight, tracksRect.bottom + gap + distH).snap()
                drawTimeDistributionTile(canvas, distRect, insights.timeDistribution, palette, preset)
            }
        }

        drawSignatureFooter(
            canvas = canvas,
            left = contentLeft,
            right = contentRight,
            top = footerTop,
            badgeLabel = "RECAP PERSONAL",
            palette = palette,
            brandLogoBitmap = brandLogoBitmap,
        )
    }

    private fun drawTopArtistsTile(
        canvas: Canvas,
        rect: RectF,
        topArtists: List<ArtistInsight>,
        artistArtworks: Map<String, Bitmap>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        compact: Boolean,
    ) {
        drawBentoTile(canvas, rect, palette, preset, cornerRadius = 28f)
        val pad = if (compact) 26f else 34f
        val eyebrowPaint = crispTextPaint(
            color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.secondaryInk else palette.accent,
            size = if (compact) 22f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.14f,
        )
        canvas.drawText("TOP ARTIS", rect.left + pad, rect.top + pad + 20f, eyebrowPaint)

        if (topArtists.isEmpty()) {
            val emptyPaint = crispTextPaint(palette.secondaryInk, 28f, Typeface.DEFAULT)
            canvas.drawText("Belum ada data artis", rect.left + pad, rect.centerY() + 10f, emptyPaint)
            return
        }

        val listTop = rect.top + pad + 44f
        val listBottom = rect.bottom - pad
        val rowCount = topArtists.size.coerceAtLeast(1)
        val rowH = ((listBottom - listTop) / rowCount).coerceAtLeast(68f)
        val avatarSize = (rowH * 0.68f).coerceIn(52f, if (compact) 60f else 74f)

        val rankPaint = crispTextPaint(
            color = palette.tertiaryInk,
            size = if (compact) 22f else 26f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val namePaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (compact) 26f else 32f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val subPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (compact) 20f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )

        topArtists.forEachIndexed { idx, artist ->
            val rowCenterY = listTop + rowH * idx + rowH / 2f
            val rankX = rect.left + pad
            canvas.drawText("0${idx + 1}", rankX, rowCenterY + 9f, rankPaint)

            val avatarLeft = rankX + if (compact) 38f else 48f
            val avatarRect = RectF(
                avatarLeft,
                rowCenterY - avatarSize / 2f,
                avatarLeft + avatarSize,
                rowCenterY + avatarSize / 2f,
            ).snap()
            val bmp = artistArtworks[artist.artistName]
            drawCircularAvatar(canvas, avatarRect, bmp, artist.artistName, palette)

            val textLeft = avatarRect.right + if (compact) 16f else 22f
            val textRight = rect.right - pad
            val textWidth = (textRight - textLeft).toInt().coerceAtLeast(100)

            val nameLayout = buildStaticLayout(artist.artistName, namePaint, textWidth, maxLines = 1, lineMult = 1.05f)
            val blockTop = rowCenterY - (nameLayout.height + (if (compact) 22f else 30f)) / 2f
            drawLayout(canvas, nameLayout, textLeft, blockTop)

            val pct = (artist.shareFraction * 100f).roundToInt().coerceIn(1, 100)
            val metaText = if (compact) "${artist.positivePlayCount}x · $pct%" else "${artist.positivePlayCount}x diputar · $pct%"
            val subY = blockTop + nameLayout.height + 4f
            val subLayout = buildStaticLayout(metaText, subPaint, textWidth, maxLines = 1, lineMult = 1.0f)
            drawLayout(canvas, subLayout, textLeft, subY)

            // Share progress bar
            if (!compact) {
                val barTop = subY + subLayout.height + 8f
                val barW = (textRight - textLeft).coerceAtLeast(60f)
                val barBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(palette.primaryInk, 28) }
                val barFg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.primaryInk else palette.accent
                }
                canvas.drawRoundRect(RectF(textLeft, barTop, textLeft + barW, barTop + 6f).snap(), 3f, 3f, barBg)
                val fillW = (barW * artist.shareFraction.coerceIn(0.08f, 1f))
                canvas.drawRoundRect(RectF(textLeft, barTop, textLeft + fillW, barTop + 6f).snap(), 3f, 3f, barFg)
            }
        }
    }

    private fun drawTopTracksTile(
        canvas: Canvas,
        rect: RectF,
        topTracks: List<com.mood.app.domain.model.TrackAffinity>,
        trackArtworks: Map<String, Bitmap>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        compact: Boolean,
    ) {
        drawBentoTile(canvas, rect, palette, preset, cornerRadius = 28f)
        val pad = if (compact) 26f else 34f
        val eyebrowPaint = crispTextPaint(
            color = if (preset == ShareCardThemePreset.CHROMA_BLOCK) palette.secondaryInk else palette.accent,
            size = if (compact) 22f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.14f,
        )
        canvas.drawText("TOP LAGU", rect.left + pad, rect.top + pad + 20f, eyebrowPaint)

        if (topTracks.isEmpty()) {
            val emptyPaint = crispTextPaint(palette.secondaryInk, 28f, Typeface.DEFAULT)
            canvas.drawText("Belum ada lagu teratas", rect.left + pad, rect.centerY() + 10f, emptyPaint)
            return
        }

        val listTop = rect.top + pad + 44f
        val listBottom = rect.bottom - pad
        val rowCount = topTracks.size.coerceAtLeast(1)
        val rowH = ((listBottom - listTop) / rowCount).coerceAtLeast(68f)
        val thumbSize = (rowH * 0.68f).coerceIn(52f, if (compact) 60f else 74f)

        val rankPaint = crispTextPaint(
            color = palette.tertiaryInk,
            size = if (compact) 22f else 26f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val titlePaint = crispTextPaint(
            color = palette.primaryInk,
            size = if (compact) 26f else 32f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val artistPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = if (compact) 20f else 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
        )
        val countPaint = crispTextPaint(
            color = palette.tertiaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            align = Paint.Align.RIGHT,
        )

        topTracks.forEachIndexed { idx, affinity ->
            val rowCenterY = listTop + rowH * idx + rowH / 2f
            val rankX = rect.left + pad
            canvas.drawText("0${idx + 1}", rankX, rowCenterY + 9f, rankPaint)

            val thumbLeft = rankX + if (compact) 38f else 48f
            val thumbRect = RectF(
                thumbLeft,
                rowCenterY - thumbSize / 2f,
                thumbLeft + thumbSize,
                rowCenterY + thumbSize / 2f,
            ).snap()
            val bmp = trackArtworks[affinity.track.id]
            drawRoundedArtwork(
                canvas = canvas,
                rect = thumbRect,
                radius = 14f,
                artworkBitmap = bmp,
                accentColorArgb = palette.accent,
                borderColor = palette.surfaceStroke,
                drawShadow = false,
            )

            val countReserve = if (compact) 0f else 74f
            val textLeft = thumbRect.right + if (compact) 16f else 22f
            val textWidth = (rect.right - pad - countReserve - textLeft).toInt().coerceAtLeast(96)
            val titleLayout = buildStaticLayout(affinity.track.title, titlePaint, textWidth, maxLines = 1, lineMult = 1.05f)
            val artistLayout = buildStaticLayout(affinity.track.artistName, artistPaint, textWidth, maxLines = 1, lineMult = 1.05f)
            val blockTop = rowCenterY - (titleLayout.height + 4f + artistLayout.height) / 2f
            drawLayout(canvas, titleLayout, textLeft, blockTop)
            drawLayout(canvas, artistLayout, textLeft, blockTop + titleLayout.height + 4f)

            if (!compact) {
                canvas.drawText("${affinity.positivePlayCount}x", rect.right - pad, rowCenterY + 8f, countPaint)
            }
        }
    }

    private fun drawTimeDistributionTile(
        canvas: Canvas,
        rect: RectF,
        distribution: List<TimeBucketShare>,
        palette: CardPalette,
        preset: ShareCardThemePreset,
    ) {
        drawBentoTile(canvas, rect, palette, preset, cornerRadius = 28f)
        val pad = 32f
        val eyebrowPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 22f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.14f,
        )
        canvas.drawText("RITME WAKTU DENGAR", rect.left + pad, rect.top + pad + 18f, eyebrowPaint)

        val nonZero = distribution.filter { it.shareFraction > 0.005f }
        if (nonZero.isEmpty()) return

        val barLeft = rect.left + pad
        val barRight = rect.right - pad
        val barTop = rect.top + pad + 38f
        val barHeight = 20f
        val barTotalW = barRight - barLeft
        val segmentGap = 6f
        val usableW = (barTotalW - segmentGap * (nonZero.size - 1).coerceAtLeast(0)).coerceAtLeast(40f)
        val sumFractions = nonZero.sumOf { it.shareFraction.toDouble() }.toFloat().coerceAtLeast(0.01f)

        var segX = barLeft
        nonZero.forEachIndexed { idx, slice ->
            val ratio = (slice.shareFraction / sumFractions).coerceIn(0.05f, 1f)
            val segW = if (idx == nonZero.lastIndex) {
                (barRight - segX).coerceAtLeast(12f)
            } else {
                (usableW * ratio).coerceAtLeast(14f)
            }
            val segColor = bucketColor(slice.bucket, palette.accent, preset)
            val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = segColor }
            canvas.drawRoundRect(RectF(segX, barTop, (segX + segW).coerceAtMost(barRight), barTop + barHeight).snap(), 10f, 10f, segPaint)
            segX += segW + segmentGap
        }

        // Legend Row
        val legendY = barTop + barHeight + 36f
        val legendPaint = crispTextPaint(
            color = palette.secondaryInk,
            size = 22f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val colStep = barTotalW / nonZero.size.coerceAtLeast(1)
        nonZero.forEachIndexed { idx, slice ->
            val colX = barLeft + colStep * idx
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bucketColor(slice.bucket, palette.accent, preset) }
            canvas.drawCircle(colX + 8f, legendY - 7f, 7f, dotPaint)
            val pct = (slice.shareFraction * 100f).roundToInt()
            canvas.drawText("${slice.bucket.shortLabel()} $pct%", colX + 24f, legendY, legendPaint)
        }
    }

    // -------------------------------------------------------------------------
    // Backdrop, Smoothstep Gradients, Monochrome Film Grain & Vinyl
    // -------------------------------------------------------------------------

    private fun drawBackdrop(
        canvas: Canvas,
        w: Float,
        h: Float,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        artworkWash: Bitmap?,
    ) {
        // 16-stop smoothstep vertical linear gradient (zero 8-bit banding)
        val bgColors = buildSmoothstepStops(palette.bgTop, palette.bgMid, palette.bgBottom, steps = 16)
        val bgPositions = FloatArray(bgColors.size) { it / (bgColors.size - 1f) }
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h, bgColors, bgPositions, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w, h, basePaint)

        // Soft ambient artwork wash behind Track Card on Aura Glass & Vinyl
        if (artworkWash != null &&
            !artworkWash.isRecycled &&
            (preset == ShareCardThemePreset.AURA_GLASS || preset == ShareCardThemePreset.VINYL)
        ) {
            val save = canvas.save()
            val washPaint = crispBitmapPaint().apply { alpha = 36 }
            val dst = RectF(-w * 0.15f, -h * 0.08f, w * 1.15f, h * 0.68f)
            val src = centerSquareSrcRect(artworkWash)
            canvas.drawBitmap(artworkWash, src, dst, washPaint)
            // Scrim fade into smooth backdrop
            val scrimColors = buildAlphaSmoothstepStops(palette.bgBottom, startAlpha = 40, endAlpha = 255, steps = 16)
            val scrimPositions = FloatArray(scrimColors.size) { it / (scrimColors.size - 1f) }
            val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader = LinearGradient(0f, h * 0.08f, 0f, h * 0.72f, scrimColors, scrimPositions, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, w, h, scrimPaint)
            canvas.restoreToCount(save)
        }

        // Smoothstep radial aura orbs (RGB-preserved alpha=0 tail!)
        when (preset) {
            ShareCardThemePreset.AURA_GLASS, ShareCardThemePreset.VINYL -> {
                drawSmoothstepRadialOrb(
                    canvas = canvas,
                    cx = w * 0.22f,
                    cy = h * 0.18f,
                    radius = w * 0.85f,
                    colorRgb = palette.accent,
                    peakAlpha = if (preset == ShareCardThemePreset.AURA_GLASS) 96 else 68,
                    canvasW = w,
                    canvasH = h,
                )
                drawSmoothstepRadialOrb(
                    canvas = canvas,
                    cx = w * 0.86f,
                    cy = h * 0.78f,
                    radius = w * 0.75f,
                    colorRgb = palette.secondaryGlow,
                    peakAlpha = if (preset == ShareCardThemePreset.AURA_GLASS) 72 else 48,
                    canvasW = w,
                    canvasH = h,
                )
            }
            ShareCardThemePreset.EDITORIAL -> {
                drawSmoothstepRadialOrb(
                    canvas = canvas,
                    cx = w * 0.82f,
                    cy = h * 0.14f,
                    radius = w * 0.62f,
                    colorRgb = palette.accent,
                    peakAlpha = 38,
                    canvasW = w,
                    canvasH = h,
                )
            }
            ShareCardThemePreset.CHROMA_BLOCK -> {
                drawSmoothstepRadialOrb(
                    canvas = canvas,
                    cx = w * 0.18f,
                    cy = h * 0.12f,
                    radius = w * 0.90f,
                    colorRgb = AndroidColor.WHITE,
                    peakAlpha = 34,
                    canvasW = w,
                    canvasH = h,
                )
            }
            ShareCardThemePreset.MIDNIGHT_MINIMAL -> {
                // Pure OLED black with ultra-subtle hairline corner accent
                drawSmoothstepRadialOrb(
                    canvas = canvas,
                    cx = w * 0.5f,
                    cy = 0f,
                    radius = w * 0.55f,
                    colorRgb = palette.accent,
                    peakAlpha = 26,
                    canvasW = w,
                    canvasH = h,
                )
            }
        }

        // Subtle monochrome film grain overlay to prevent 8-bit banding & IG 4:2:0 smearing
        if (palette.showGrain) {
            val grainTile = getOrCreateGrainTile()
            val grainPaint = Paint(Paint.DITHER_FLAG).apply {
                shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                alpha = palette.grainAlpha
            }
            canvas.drawRect(0f, 0f, w, h, grainPaint)
        }
    }

    private fun drawSmoothstepRadialOrb(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        colorRgb: Int,
        peakAlpha: Int,
        canvasW: Float,
        canvasH: Float,
    ) {
        val stops = buildAlphaSmoothstepStops(colorRgb, startAlpha = peakAlpha, endAlpha = 0, steps = 16)
        val positions = FloatArray(stops.size) { it / (stops.size - 1f) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(cx, cy, radius.coerceAtLeast(1f), stops, positions, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, canvasW, canvasH, paint)
    }

    private fun drawVinylDisc(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        radius: Float,
        labelColor: Int,
        artworkBitmap: Bitmap?,
    ) {
        // Subtle soft drop shadow beneath the vinyl disc
        val shadowOffsetX = (radius * 0.024f).coerceIn(3f, 10f)
        val shadowOffsetY = (radius * 0.045f).coerceIn(5f, 18f)
        val shadowRadius = radius * 1.08f
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                centerX + shadowOffsetX,
                centerY + shadowOffsetY,
                shadowRadius,
                intArrayOf(0xB8000000.toInt(), 0x5A000000, 0x00000000),
                floatArrayOf(0.70f, 0.89f, 1.0f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(centerX + shadowOffsetX, centerY + shadowOffsetY, shadowRadius, shadowPaint)

        // Deep matte-black outer vinyl body
        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                centerX - radius * 0.22f,
                centerY - radius * 0.22f,
                radius * 1.18f,
                intArrayOf(0xFF262932.toInt(), 0xFF13151A.toInt(), 0xFF090A0D.toInt()),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(centerX, centerY, radius, discPaint)

        // Concentric realistic micro-grooves across the playable surface
        val grooveStep = (radius * 0.028f).coerceIn(2.6f, 8.5f)
        val groovePaintLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.0045f).coerceIn(0.9f, 1.5f)
            color = 0x1EFFFFFF
        }
        val groovePaintSoft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (radius * 0.0035f).coerceIn(0.7f, 1.2f)
            color = 0x10FFFFFF
        }
        var grooveIndex = 0
        var grooveR = radius * 0.49f
        while (grooveR < radius * 0.96f) {
            canvas.drawCircle(
                centerX,
                centerY,
                grooveR,
                if (grooveIndex % 2 == 0) groovePaintLight else groovePaintSoft,
            )
            grooveR += grooveStep
            grooveIndex += 1
        }

        // Diagonal subtle specular light sheen across the vinyl surface
        val outerSheenRect = RectF(
            centerX - radius * 0.72f,
            centerY - radius * 0.72f,
            centerX + radius * 0.72f,
            centerY + radius * 0.72f,
        )
        val broadSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.34f
            color = 0x0DFFFFFF
        }
        val crispSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = radius * 0.16f
            color = 0x10FFFFFF
        }
        canvas.drawArc(outerSheenRect, -54f, 46f, false, broadSheenPaint)
        canvas.drawArc(outerSheenRect, 126f, 46f, false, broadSheenPaint)
        canvas.drawArc(outerSheenRect, -45f, 26f, false, crispSheenPaint)
        canvas.drawArc(outerSheenRect, 135f, 26f, false, crispSheenPaint)

        // Crisp outer rim highlight
        val outerRimStroke = (radius * 0.008f).coerceIn(1.2f, 2.4f)
        canvas.drawCircle(
            centerX,
            centerY,
            radius - outerRimStroke * 0.5f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = outerRimStroke
                color = 0x36FFFFFF
            },
        )

        // Large, razor-sharp circular center record label with album artwork clipped cleanly into a circle
        val labelRadius = radius * 0.44f
        val labelRect = RectF(
            centerX - labelRadius,
            centerY - labelRadius,
            centerX + labelRadius,
            centerY + labelRadius,
        )
        val save = canvas.save()
        val clip = Path().apply { addCircle(centerX, centerY, labelRadius, Path.Direction.CW) }
        canvas.clipPath(clip)
        if (artworkBitmap != null && !artworkBitmap.isRecycled) {
            drawProgressiveBitmap(canvas, artworkBitmap, centerSquareSrcRect(artworkBitmap), labelRect)
        } else {
            val fallbackLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader = RadialGradient(
                    centerX - labelRadius * 0.25f,
                    centerY - labelRadius * 0.25f,
                    labelRadius * 1.2f,
                    intArrayOf(
                        blendColors(labelColor, AndroidColor.WHITE, 0.22f),
                        labelColor,
                        blendColors(labelColor, COLOR_OBSIDIAN, 0.45f),
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(centerX, centerY, labelRadius, fallbackLabelPaint)
        }
        canvas.restoreToCount(save)

        // Thin subtle accent/metallic ring framing the center record label
        val labelRingStroke = (radius * 0.012f).coerceIn(1.5f, 3.2f)
        canvas.drawCircle(
            centerX,
            centerY,
            labelRadius + labelRingStroke * 0.45f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = labelRingStroke
                color = withAlpha(blendColors(labelColor, AndroidColor.WHITE, 0.38f), 196)
            },
        )

        // Realistic center spindle hole with crisp inner dark center and metallic rim
        val spindleRadius = radius * 0.065f
        canvas.drawCircle(
            centerX,
            centerY,
            spindleRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A0C10.toInt() },
        )
        canvas.drawCircle(
            centerX,
            centerY,
            spindleRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (radius * 0.010f).coerceIn(1.4f, 2.8f)
                color = 0x80E4E8F0.toInt()
            },
        )
    }

    // -------------------------------------------------------------------------
    // Shared UI Primitives (Artworks, Bento Tiles, Pills, Signature Footer)
    // -------------------------------------------------------------------------

    private fun drawBentoTile(
        canvas: Canvas,
        rect: RectF,
        palette: CardPalette,
        preset: ShareCardThemePreset,
        cornerRadius: Float,
    ) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.surfaceFill
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = if (preset == ShareCardThemePreset.MIDNIGHT_MINIMAL || preset == ShareCardThemePreset.EDITORIAL) 2f else 1.8f
            color = palette.surfaceStroke
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint)
    }

    private fun drawInlineStatChip(
        canvas: Canvas,
        left: Float,
        top: Float,
        text: String,
        palette: CardPalette,
    ): Float {
        val textPaint = crispTextPaint(
            color = palette.primaryInk,
            size = 24f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val textW = textPaint.measureText(text)
        val chipW = textW + 38f
        val chipH = 48f
        val chipRect = RectF(left, top, left + chipW, top + chipH).snap()
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(palette.primaryInk, 24)
        }
        canvas.drawRoundRect(chipRect, 24f, 24f, fillPaint)
        canvas.drawText(text, chipRect.left + 19f, chipRect.top + 32f, textPaint)
        return chipRect.right
    }

    private fun drawPillBadge(
        canvas: Canvas,
        right: Float,
        top: Float,
        text: String,
        bgColor: Int,
        strokeColor: Int,
        textColor: Int,
    ) {
        val textPaint = crispTextPaint(
            color = textColor,
            size = 22f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
        val textW = textPaint.measureText(text)
        val pillW = textW + 36f
        val pillH = 44f
        val pillRect = RectF(right - pillW, top, right, top + pillH).snap()
        canvas.drawRoundRect(pillRect, 22f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor })
        canvas.drawRoundRect(
            pillRect,
            22f,
            22f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = strokeColor
            },
        )
        canvas.drawText(text, pillRect.left + 18f, pillRect.top + 29f, textPaint)
    }

    private fun drawSignatureFooter(
        canvas: Canvas,
        left: Float,
        right: Float,
        top: Float,
        badgeLabel: String,
        palette: CardPalette,
        brandLogoBitmap: Bitmap?,
    ) {
        // Subtle hairline divider above signature
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.dividerInk
            strokeWidth = 1.5f
        }
        canvas.drawLine(left, top, right, top, dividerPaint)

        val rowCenterY = top + 44f
        var brandTextLeft = left
        if (brandLogoBitmap != null && !brandLogoBitmap.isRecycled) {
            val logoSize = 46f
            val logoRect = RectF(left, rowCenterY - logoSize / 2f, left + logoSize, rowCenterY + logoSize / 2f).snap()
            drawProgressiveBitmap(
                canvas = canvas,
                source = brandLogoBitmap,
                srcRect = Rect(0, 0, brandLogoBitmap.width, brandLogoBitmap.height),
                dstRect = logoRect,
            )
            brandTextLeft = logoRect.right + 14f
        }

        val brandPaint = crispTextPaint(
            color = palette.primaryInk,
            size = 30f,
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
            letterSpacing = 0.08f,
        )
        canvas.drawText("MOOD", brandTextLeft, rowCenterY + 10f, brandPaint)

        if (badgeLabel.isNotBlank()) {
            val badgePaint = crispTextPaint(
                color = palette.tertiaryInk,
                size = 21f,
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
                letterSpacing = 0.14f,
                align = Paint.Align.RIGHT,
            )
            canvas.drawText(badgeLabel, right, rowCenterY + 8f, badgePaint)
        }
    }

    private fun drawRoundedArtwork(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        artworkBitmap: Bitmap?,
        accentColorArgb: Int,
        borderColor: Int,
        drawShadow: Boolean,
    ) {
        if (drawShadow) {
            // Soft layered drop shadow (hardware-independent, crisp at any scale)
            for (pass in 1..3) {
                val expand = pass * 8f
                val shadowRect = RectF(
                    rect.left - expand * 0.5f,
                    rect.top + pass * 10f,
                    rect.right + expand * 0.5f,
                    rect.bottom + pass * 14f,
                )
                val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = withAlpha(AndroidColor.BLACK, (44 / pass).coerceAtLeast(10))
                }
                canvas.drawRoundRect(shadowRect, radius + pass * 4f, radius + pass * 4f, shadowPaint)
            }
        }

        val save = canvas.save()
        val clipPath = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        if (artworkBitmap != null && !artworkBitmap.isRecycled) {
            drawProgressiveBitmap(canvas, artworkBitmap, centerSquareSrcRect(artworkBitmap), rect)
        } else {
            val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader = LinearGradient(
                    rect.left,
                    rect.top,
                    rect.right,
                    rect.bottom,
                    blendColors(COLOR_OBSIDIAN, accentColorArgb, 0.50f),
                    blendColors(COLOR_OBSIDIAN, accentColorArgb, 0.16f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, fallbackPaint)
            val notePaint = crispTextPaint(
                color = withAlpha(COLOR_INK_LIGHT, 220),
                size = rect.width() * 0.34f,
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
                align = Paint.Align.CENTER,
            )
            canvas.drawText("♪", rect.centerX(), rect.centerY() + rect.height() * 0.12f, notePaint)
        }
        canvas.restoreToCount(save)

        // Subtle crisp rim stroke for glass sharpness
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            color = borderColor
        }
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
    }

    private fun drawCircularAvatar(
        canvas: Canvas,
        rect: RectF,
        bitmap: Bitmap?,
        label: String,
        palette: CardPalette,
    ) {
        val save = canvas.save()
        val clip = Path().apply { addOval(rect, Path.Direction.CW) }
        canvas.clipPath(clip)
        if (bitmap != null && !bitmap.isRecycled) {
            drawProgressiveBitmap(canvas, bitmap, centerSquareSrcRect(bitmap), rect)
        } else {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(palette.accent, 64)
            }
            canvas.drawOval(rect, bgPaint)
            val initial = label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "♪"
            val initPaint = crispTextPaint(
                color = palette.primaryInk,
                size = rect.width() * 0.44f,
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
                align = Paint.Align.CENTER,
            )
            canvas.drawText(initial, rect.centerX(), rect.centerY() + rect.height() * 0.15f, initPaint)
        }
        canvas.restoreToCount(save)
        canvas.drawOval(
            rect,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = palette.surfaceStroke
            },
        )
    }

    /**
     * Progressive 2× downscale draw so shrinking a 1200px image into a 56px badge never aliases.
     * Caller's [source] bitmap is NEVER mutated or recycled.
     */
    private fun drawProgressiveBitmap(
        canvas: Canvas,
        source: Bitmap,
        srcRect: Rect,
        dstRect: RectF,
    ) {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return

        val targetW = dstRect.width().roundToInt().coerceAtLeast(1)
        val targetH = dstRect.height().roundToInt().coerceAtLeast(1)
        val srcW = srcRect.width().coerceAtLeast(1)
        val srcH = srcRect.height().coerceAtLeast(1)

        if (srcW <= targetW * 2.2f && srcH <= targetH * 2.2f) {
            canvas.drawBitmap(source, srcRect, dstRect, crispBitmapPaint())
            return
        }

        // First crop to srcRect if needed, then step down 0.5× until within 2× of destination.
        // Note: Bitmap.createBitmap(source, 0, 0, w, h) may return `source` itself for immutable
        // full-bounds bitmaps — NEVER recycle any reference identical to `source`!
        var current: Bitmap? = null
        try {
            var curW = srcW
            var curH = srcH
            var stepBmp = Bitmap.createBitmap(
                source,
                srcRect.left.coerceIn(0, source.width - 1),
                srcRect.top.coerceIn(0, source.height - 1),
                srcW.coerceAtMost(source.width - srcRect.left.coerceAtLeast(0)).coerceAtLeast(1),
                srcH.coerceAtMost(source.height - srcRect.top.coerceAtLeast(0)).coerceAtLeast(1),
            )
            current = stepBmp

            while (curW > targetW * 2 && curH > targetH * 2) {
                val nextW = (curW / 2).coerceAtLeast(targetW)
                val nextH = (curH / 2).coerceAtLeast(targetH)
                val scaled = Bitmap.createScaledBitmap(stepBmp, nextW, nextH, true)
                if (scaled !== stepBmp && stepBmp !== source && !stepBmp.isRecycled) {
                    stepBmp.recycle()
                }
                stepBmp = scaled
                current = stepBmp
                curW = nextW
                curH = nextH
            }
            if (!stepBmp.isRecycled) {
                canvas.drawBitmap(stepBmp, null, dstRect, crispBitmapPaint())
            }
        } catch (_: Throwable) {
            if (!source.isRecycled) {
                canvas.drawBitmap(source, srcRect, dstRect, crispBitmapPaint())
            }
        } finally {
            val allocated = current
            if (allocated != null && allocated !== source && !allocated.isRecycled) {
                allocated.recycle()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Palette, WCAG Contrast, Typography & Color Helpers
    // -------------------------------------------------------------------------

    private fun resolvePalette(preset: ShareCardThemePreset, rawAccent: Int): CardPalette {
        val accent = normalizeAccent(rawAccent)
        return when (preset) {
            ShareCardThemePreset.AURA_GLASS -> CardPalette(
                bgTop = blendColors(COLOR_OBSIDIAN, accent, 0.34f),
                bgMid = blendColors(COLOR_OBSIDIAN, accent, 0.16f),
                bgBottom = COLOR_OBSIDIAN,
                accent = accent,
                secondaryGlow = shiftHue(accent, 42f),
                surfaceFill = 0x18FFFFFF,
                surfaceStroke = 0x2BFFFFFF,
                primaryInk = COLOR_INK_LIGHT,
                secondaryInk = withAlpha(COLOR_INK_LIGHT, 198),
                tertiaryInk = withAlpha(COLOR_INK_LIGHT, 140),
                dividerInk = 0x24FFFFFF,
                isDarkBackground = true,
                useSerifHeadline = false,
                showGrain = true,
                grainAlpha = 10,
            )
            ShareCardThemePreset.EDITORIAL -> CardPalette(
                bgTop = 0xFF171614.toInt(),
                bgMid = COLOR_EDITORIAL_BG,
                bgBottom = 0xFF0A0A09.toInt(),
                accent = accent,
                secondaryGlow = accent,
                surfaceFill = 0x10FFFFFF,
                surfaceStroke = 0x26FFFFFF,
                primaryInk = 0xFFF5F1E8.toInt(),
                secondaryInk = withAlpha(0xFFF5F1E8.toInt(), 188),
                tertiaryInk = withAlpha(0xFFF5F1E8.toInt(), 132),
                dividerInk = 0x2EFFFFFF,
                isDarkBackground = true,
                useSerifHeadline = true,
                showGrain = true,
                grainAlpha = 12,
            )
            ShareCardThemePreset.VINYL -> CardPalette(
                bgTop = blendColors(COLOR_VINYL_BG, accent, 0.24f),
                bgMid = COLOR_VINYL_BG,
                bgBottom = 0xFF07080B.toInt(),
                accent = accent,
                secondaryGlow = shiftHue(accent, -34f),
                surfaceFill = 0x15FFFFFF,
                surfaceStroke = 0x28FFFFFF,
                primaryInk = COLOR_INK_LIGHT,
                secondaryInk = withAlpha(COLOR_INK_LIGHT, 194),
                tertiaryInk = withAlpha(COLOR_INK_LIGHT, 138),
                dividerInk = 0x24FFFFFF,
                isDarkBackground = true,
                useSerifHeadline = false,
                showGrain = true,
                grainAlpha = 10,
            )
            ShareCardThemePreset.CHROMA_BLOCK -> {
                val chromaBase = clampChromaBlockColor(accent)
                val chromaTop = blendColors(chromaBase, AndroidColor.WHITE, 0.08f)
                val chromaBottom = blendColors(chromaBase, AndroidColor.BLACK, 0.24f)
                // WCAG 2.1 relative-luminance contrast solver against mid/base tone
                val lightContrast = wcagContrastRatio(COLOR_INK_LIGHT, chromaBase)
                val darkContrast = wcagContrastRatio(COLOR_INK_DARK, chromaBase)
                val useDarkInk = darkContrast >= lightContrast && darkContrast >= 4.5
                val primaryInk = if (useDarkInk) COLOR_INK_DARK else COLOR_INK_LIGHT
                val surfaceFill = if (useDarkInk) 0x18000000 else 0x20FFFFFF
                val surfaceStroke = if (useDarkInk) 0x26000000 else 0x33FFFFFF
                CardPalette(
                    bgTop = chromaTop,
                    bgMid = chromaBase,
                    bgBottom = chromaBottom,
                    accent = primaryInk,
                    secondaryGlow = chromaTop,
                    surfaceFill = surfaceFill,
                    surfaceStroke = surfaceStroke,
                    primaryInk = primaryInk,
                    secondaryInk = withAlpha(primaryInk, 206),
                    tertiaryInk = withAlpha(primaryInk, 156),
                    dividerInk = withAlpha(primaryInk, 48),
                    isDarkBackground = !useDarkInk,
                    useSerifHeadline = false,
                    showGrain = true,
                    grainAlpha = 8,
                )
            }
            ShareCardThemePreset.MIDNIGHT_MINIMAL -> CardPalette(
                bgTop = COLOR_OLED_BLACK,
                bgMid = COLOR_OLED_BLACK,
                bgBottom = COLOR_OLED_BLACK,
                accent = accent,
                secondaryGlow = accent,
                surfaceFill = 0x0CFFFFFF,
                surfaceStroke = 0x22FFFFFF,
                primaryInk = COLOR_INK_LIGHT,
                secondaryInk = withAlpha(COLOR_INK_LIGHT, 184),
                tertiaryInk = withAlpha(COLOR_INK_LIGHT, 126),
                dividerInk = 0x22FFFFFF,
                isDarkBackground = true,
                useSerifHeadline = false,
                showGrain = false,
                grainAlpha = 0,
            )
        }
    }

    private fun safeMetricsFor(aspectRatio: ShareCardAspectRatio): SafeMetrics = when (aspectRatio) {
        ShareCardAspectRatio.STORY_9_16 -> SafeMetrics(top = 180f, bottom = 210f, side = 76f)
        ShareCardAspectRatio.FEED_4_5 -> SafeMetrics(top = 76f, bottom = 76f, side = 76f)
        ShareCardAspectRatio.SQUARE_1_1 -> SafeMetrics(top = 60f, bottom = 60f, side = 64f)
    }

    private fun crispTextPaint(
        color: Int,
        size: Float,
        typeface: Typeface,
        letterSpacing: Float = 0f,
        align: Paint.Align = Paint.Align.LEFT,
    ): TextPaint = TextPaint(
        Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.DITHER_FLAG,
    ).apply {
        this.color = color
        this.textSize = size
        this.typeface = typeface
        this.letterSpacing = letterSpacing
        this.textAlign = align
        this.hinting = Paint.HINTING_ON
    }

    private fun crispBitmapPaint(): Paint = Paint(
        Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG,
    )

    internal fun formatArtistSubtitle(track: Track): String = buildString {
        append(track.artistName.trim())
        val cleanAlbum = track.albumName.trim()
        val isGenericAlbum = cleanAlbum.equals("YouTube Music", ignoreCase = true) ||
            cleanAlbum.equals("Single", ignoreCase = true) ||
            cleanAlbum.equals("Pemutar MOOD", ignoreCase = true)
        if (cleanAlbum.isNotEmpty() &&
            !isGenericAlbum &&
            !cleanAlbum.equals(track.title.trim(), ignoreCase = true)
        ) {
            append(" · ")
            append(cleanAlbum)
        }
    }

    private fun buildStaticLayout(
        text: String,
        paint: TextPaint,
        width: Int,
        maxLines: Int,
        lineMult: Float,
        ellipsize: Boolean = true,
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    ): StaticLayout {
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .setAlignment(alignment)
            .setLineSpacing(0f, lineMult)
            .setIncludePad(false)
            .setMaxLines(maxLines)
        if (ellipsize) {
            builder.setEllipsize(TextUtils.TruncateAt.END)
        }
        return builder.build()
    }

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, left: Float, top: Float) {
        canvas.save()
        canvas.translate(left.roundToInt().toFloat(), top.roundToInt().toFloat())
        layout.draw(canvas)
        canvas.restore()
    }

    private fun centerSquareSrcRect(bitmap: Bitmap): Rect {
        val side = minOf(bitmap.width, bitmap.height)
        val left = (bitmap.width - side) / 2
        val top = (bitmap.height - side) / 2
        return Rect(left, top, left + side, top + side)
    }

    private fun getOrCreateGrainTile(): Bitmap {
        val existing = cachedGrainTile
        if (existing != null && !existing.isRecycled) return existing
        val size = 128
        val pixels = IntArray(size * size)
        var seed = 0x5EED400L
        for (i in pixels.indices) {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            val luma = ((seed ushr 33) and 0xFFL).toInt()
            pixels[i] = AndroidColor.argb(255, luma, luma, luma)
        }
        val tile = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        cachedGrainTile = tile
        return tile
    }

    private fun buildSmoothstepStops(top: Int, mid: Int, bottom: Int, steps: Int): IntArray {
        return IntArray(steps) { i ->
            val rawT = i / (steps - 1f)
            val smoothT = rawT * rawT * (3f - 2f * rawT)
            if (smoothT < 0.5f) {
                blendColors(top, mid, smoothT * 2f)
            } else {
                blendColors(mid, bottom, (smoothT - 0.5f) * 2f)
            }
        }
    }

    private fun buildAlphaSmoothstepStops(rgbColor: Int, startAlpha: Int, endAlpha: Int, steps: Int): IntArray {
        val r = AndroidColor.red(rgbColor)
        val g = AndroidColor.green(rgbColor)
        val b = AndroidColor.blue(rgbColor)
        return IntArray(steps) { i ->
            val rawT = i / (steps - 1f)
            val smoothT = rawT * rawT * (3f - 2f * rawT)
            val a = (startAlpha + (endAlpha - startAlpha) * smoothT).roundToInt().coerceIn(0, 255)
            AndroidColor.argb(a, r, g, b)
        }
    }

    private fun normalizeAccent(color: Int): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(color, hsv)
        if (hsv[1] < 0.12f || hsv[2] < 0.25f) return DEFAULT_ACCENT
        hsv[1] = hsv[1].coerceIn(0.45f, 0.90f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.92f)
        return AndroidColor.HSVToColor(hsv)
    }

    private fun clampChromaBlockColor(color: Int): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceIn(0.48f, 0.80f)
        hsv[2] = hsv[2].coerceIn(0.32f, 0.70f)
        return AndroidColor.HSVToColor(hsv)
    }

    private fun shiftHue(color: Int, degrees: Float): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + degrees + 360f) % 360f
        return AndroidColor.HSVToColor(hsv)
    }

    internal fun wcagContrastRatio(fg: Int, bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Int): Double {
        fun linear(channel: Int): Double {
            val srgb = channel / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(AndroidColor.red(color)) +
            0.7152 * linear(AndroidColor.green(color)) +
            0.0722 * linear(AndroidColor.blue(color))
    }

    private fun bucketColor(bucket: TimeOfDayBucket, accent: Int, preset: ShareCardThemePreset): Int {
        if (preset == ShareCardThemePreset.CHROMA_BLOCK) {
            return when (bucket) {
                TimeOfDayBucket.MORNING -> withAlpha(accent, 235)
                TimeOfDayBucket.AFTERNOON -> withAlpha(accent, 185)
                TimeOfDayBucket.EVENING -> withAlpha(accent, 140)
                TimeOfDayBucket.LATE_NIGHT -> withAlpha(accent, 96)
            }
        }
        return when (bucket) {
            TimeOfDayBucket.MORNING -> 0xFFF5B749.toInt()
            TimeOfDayBucket.AFTERNOON -> 0xFF38BDF8.toInt()
            TimeOfDayBucket.EVENING -> 0xFFF97316.toInt()
            TimeOfDayBucket.LATE_NIGHT -> 0xFFA78BFA.toInt()
        }
    }

    private fun TimeOfDayBucket.shortLabel(): String = when (this) {
        TimeOfDayBucket.MORNING -> "Pagi"
        TimeOfDayBucket.AFTERNOON -> "Siang"
        TimeOfDayBucket.EVENING -> "Sore"
        TimeOfDayBucket.LATE_NIGHT -> "Malam"
    }

    private fun formatDurationMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    private fun RectF.snap(): RectF = RectF(
        left.roundToInt().toFloat(),
        top.roundToInt().toFloat(),
        right.roundToInt().toFloat(),
        bottom.roundToInt().toFloat(),
    )

    private fun withAlpha(color: Int, alpha: Int): Int =
        AndroidColor.argb(
            alpha.coerceIn(0, 255),
            AndroidColor.red(color),
            AndroidColor.green(color),
            AndroidColor.blue(color),
        )

    private fun blendColors(from: Int, to: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r = (AndroidColor.red(from) * (1f - t) + AndroidColor.red(to) * t).roundToInt()
        val g = (AndroidColor.green(from) * (1f - t) + AndroidColor.green(to) * t).roundToInt()
        val b = (AndroidColor.blue(from) * (1f - t) + AndroidColor.blue(to) * t).roundToInt()
        return AndroidColor.rgb(r, g, b)
    }

    private fun toHexRgb(color: Int): String = String.format(
        Locale.US,
        "#%02X%02X%02X",
        AndroidColor.red(color),
        AndroidColor.green(color),
        AndroidColor.blue(color),
    )
}

/**
 * High-resolution artwork loader and lossless PNG export pipeline for MOOD Share Studio:
 * - Resolves local `content://` embedded art via `MediaMetadataRetriever` / `loadThumbnail`
 * - Cascades remote artwork URLs (`=w1200-h1200-l95-rj` / `maxresdefault -> sddefault -> hqdefault`)
 *   at `1200×1200` `Scale.FILL` `ARGB_8888` and strips YouTube 4:3 black letterbox bars
 * - Exports lossless PNG to Android Sharesheet, direct Instagram Story, or `Pictures/MOOD` gallery.
 */
object ShareCardSharer {
    private const val SHARED_CARDS_DIR = "shared_cards"
    private const val MAX_CACHED_CARDS = 8
    private const val INSTAGRAM_PACKAGE = "com.instagram.android"
    private const val INSTAGRAM_STORY_ACTION = "com.instagram.share.ADD_TO_STORY"
    private const val MAX_EMBEDDED_EDGE_PX = 1600
    private const val MIN_SHARP_ARTWORK_EDGE_PX = 300

    /** Backward-compatible artwork loader delegating to the v4 Ultra-HD pipeline. */
    suspend fun loadArtworkBitmap(context: Context, artworkUrl: String?): Bitmap? =
        loadHighResArtworkBitmap(context = context, artworkUrl = artworkUrl)

    suspend fun loadHighResArtworkBitmap(
        context: Context,
        artworkUrl: String?,
        trackId: String? = null,
        isLocalDeviceTrack: Boolean = false,
        streamUrl: String? = null,
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (isLocalDeviceTrack && !streamUrl.isNullOrBlank()) {
            loadLocalEmbeddedArt(context, streamUrl)?.let { return@withContext it }
        }

        val candidates = ArtworkUrlUpgrader.candidateUrlsForHighRes(
            artworkUrl = artworkUrl,
            trackId = trackId,
        )
        val imageLoader = SingletonImageLoader.get(context)
        var bestFallback: Bitmap? = null
        var bestFallbackOwned = false
        var bestFallbackMinEdge = 0
        for (url in candidates) {
            val loaded = runCatching {
                val request = ImageRequest.Builder(context)
                    .data(url)
                    .size(1200, 1200)
                    .scale(Scale.FILL)
                    .precision(Precision.INEXACT)
                    .allowHardware(false)
                    .bitmapConfig(Bitmap.Config.ARGB_8888)
                    .build()
                val result = imageLoader.execute(request)
                (result as? SuccessResult)?.image?.toBitmap()
            }.getOrNull() ?: continue

            // Skip YouTube's gray 120×90 missing-thumbnail placeholder on maxres/sd probes
            val isYtProbe = url.contains("maxresdefault", ignoreCase = true) ||
                url.contains("sddefault", ignoreCase = true)
            if (isYtProbe && loaded.width <= 120 && loaded.height <= 90) {
                continue
            }

            // Never recycle Coil's cached bitmap; cropLetterboxBars returns a fresh copy only when needed.
            val processed = ArtworkUrlUpgrader.cropLetterboxBars(loaded)
            val minEdge = minOf(processed.width, processed.height)
            if (minEdge >= MIN_SHARP_ARTWORK_EDGE_PX) {
                if (bestFallbackOwned && bestFallback != null && !bestFallback.isRecycled) {
                    bestFallback.recycle()
                }
                return@withContext processed
            }
            if (minEdge > bestFallbackMinEdge) {
                if (bestFallbackOwned && bestFallback != null && !bestFallback.isRecycled) {
                    bestFallback.recycle()
                }
                bestFallback = processed
                bestFallbackOwned = processed !== loaded
                bestFallbackMinEdge = minEdge
            } else if (processed !== loaded && !processed.isRecycled) {
                processed.recycle()
            }
        }
        bestFallback
    }

    fun loadBrandLogoBitmap(context: Context): Bitmap? = runCatching {
        val raw = BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_foreground)
            ?: return@runCatching null
        val cropped = ArtworkUrlUpgrader.cropTightTransparentBounds(raw)
        if (cropped !== raw && !raw.isRecycled) {
            raw.recycle()
        }
        cropped
    }.getOrNull()

    fun isInstagramInstalled(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                INSTAGRAM_PACKAGE,
                android.content.pm.PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(INSTAGRAM_PACKAGE, 0)
        }
        true
    }.getOrDefault(false)

    suspend fun shareBitmapCard(
        context: Context,
        bitmap: Bitmap,
        filePrefix: String,
        shareText: String,
    ): Result<Unit> = runCatching {
        val file = persistLosslessPngToCache(context, bitmap, filePrefix)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, shareText)
            clipData = ClipData.newRawUri("MOOD Share Card", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, "Bagikan Kartu MOOD").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    suspend fun shareToInstagramStory(
        context: Context,
        bitmap: Bitmap,
        filePrefix: String,
        topHexColor: String,
        bottomHexColor: String,
    ): Result<Unit> = runCatching {
        val file = persistLosslessPngToCache(context, bitmap, "${filePrefix}_ig")
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        context.grantUriPermission(
            INSTAGRAM_PACKAGE,
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        val storyIntent = Intent(INSTAGRAM_STORY_ACTION).apply {
            setDataAndType(uri, "image/png")
            putExtra("source_application", context.packageName)
            putExtra("top_background_color", topHexColor)
            putExtra("bottom_background_color", bottomHexColor)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(storyIntent)
    }

    suspend fun saveCardToGallery(
        context: Context,
        bitmap: Bitmap,
        filePrefix: String,
    ): Result<String> = runCatching {
        val safePrefix = filePrefix.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24).ifBlank { "mood_card" }
        val fileName = "${safePrefix}_${System.currentTimeMillis()}.png"
        try {
            withContext(Dispatchers.IO) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MOOD")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: error("MediaStore gagal membuat entri gambar")
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                "Gagal menyimpan PNG lossless"
                            }
                        } ?: error("Gagal membuka OutputStream MediaStore")
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    } catch (err: Throwable) {
                        runCatching { resolver.delete(uri, null, null) }
                        throw err
                    }
                    "Disimpan ke Galeri (Pictures/MOOD)"
                } else {
                    @Suppress("DEPRECATION")
                    val picturesDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                        "MOOD",
                    ).apply { mkdirs() }
                    val target = File(picturesDir, fileName)
                    FileOutputStream(target).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    "Disimpan ke Pictures/MOOD"
                }
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private suspend fun persistLosslessPngToCache(
        context: Context,
        bitmap: Bitmap,
        filePrefix: String,
    ): File = try {
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, SHARED_CARDS_DIR).apply { mkdirs() }
            cleanupOldCards(dir)
            val safePrefix = filePrefix.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24).ifBlank { "mood_card" }
            val target = File(dir, "${safePrefix}_${System.currentTimeMillis()}.png")
            FileOutputStream(target).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            target
        }
    } finally {
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }

    private fun loadLocalEmbeddedArt(context: Context, streamUrl: String): Bitmap? {
        val uri = runCatching { Uri.parse(streamUrl) }.getOrNull() ?: return null
        val embedded = runCatching {
            MediaMetadataRetriever().use { mmr ->
                mmr.setDataSource(context, uri)
                mmr.embeddedPicture
            }
        }.getOrNull()

        if (embedded != null && embedded.isNotEmpty()) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(embedded, 0, embedded.size, bounds)
            var sampleSize = 1
            while ((bounds.outWidth / sampleSize) > MAX_EMBEDDED_EDGE_PX ||
                (bounds.outHeight / sampleSize) > MAX_EMBEDDED_EDGE_PX
            ) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(embedded, 0, embedded.size, decodeOpts)
            if (decoded != null) return decoded
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching {
                context.contentResolver.loadThumbnail(uri, Size(1200, 1200), null)
            }.getOrNull()
        }
        return null
    }

    private fun cleanupOldCards(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".png") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        files.drop(MAX_CACHED_CARDS - 1).forEach { runCatching { it.delete() } }
    }
}
