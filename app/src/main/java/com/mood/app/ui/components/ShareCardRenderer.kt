package com.mood.app.ui.components

import android.graphics.Bitmap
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
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.ui.components.ArtworkPaletteSampler.COLOR_INK_LIGHT
import com.mood.app.ui.components.ArtworkPaletteSampler.COLOR_OBSIDIAN
import com.mood.app.ui.components.ArtworkPaletteSampler.DEFAULT_ACCENT
import com.mood.app.ui.components.ArtworkPaletteSampler.blendColors
import com.mood.app.ui.components.ArtworkPaletteSampler.buildAlphaSmoothstepStops
import com.mood.app.ui.components.ArtworkPaletteSampler.buildSmoothstepStops
import com.mood.app.ui.components.ArtworkPaletteSampler.resolvePalette
import com.mood.app.ui.components.ArtworkPaletteSampler.safeMetricsFor
import com.mood.app.ui.components.ArtworkPaletteSampler.snap
import com.mood.app.ui.components.ArtworkPaletteSampler.toHexRgb
import com.mood.app.ui.components.ArtworkPaletteSampler.withAlpha
import com.mood.app.ui.components.LyricCardPainter.drawMultiLineLyricLayout
import com.mood.app.ui.components.StatsCardPainter.drawBentoInsightsLayout
import com.mood.app.ui.components.VinylCardPainter.drawTrackShowcaseLayout
import com.mood.app.ui.components.share.ShareCardAspectRatio
import com.mood.app.ui.components.share.ShareCardThemePreset
import kotlin.math.roundToInt

/**
 * Ultra-HD Canvas rendering facade for MOOD Share Studio.
 * Delegates palette resolution to [ArtworkPaletteSampler] and specialized layouts to
 * [LyricCardPainter], [VinylCardPainter], and [StatsCardPainter].
 */
object ShareCardRenderer {
    const val CARD_WIDTH = 1080
    const val CARD_HEIGHT = 1350

    @Volatile
    private var cachedGrainTile: Bitmap? = null

    internal fun wcagContrastRatio(fg: Int, bg: Int): Double =
        ArtworkPaletteSampler.wcagContrastRatio(fg, bg)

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


    internal fun drawPillBadge(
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

    internal fun drawSignatureFooter(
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

    internal fun drawRoundedArtwork(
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

    internal fun drawCircularAvatar(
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
    internal fun drawProgressiveBitmap(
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


    internal fun crispTextPaint(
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

    internal fun crispBitmapPaint(): Paint = Paint(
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

    internal fun buildStaticLayout(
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

    internal fun drawLayout(canvas: Canvas, layout: StaticLayout, left: Float, top: Float) {
        canvas.save()
        canvas.translate(left.roundToInt().toFloat(), top.roundToInt().toFloat())
        layout.draw(canvas)
        canvas.restore()
    }

    internal fun centerSquareSrcRect(bitmap: Bitmap): Rect {
        val side = minOf(bitmap.width, bitmap.height)
        val left = (bitmap.width - side) / 2
        val top = (bitmap.height - side) / 2
        return Rect(left, top, left + side, top + side)
    }

    internal fun getOrCreateGrainTile(): Bitmap {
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

}