package com.mood.app.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.core.content.FileProvider
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.mood.app.R
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.domain.recommendation.ListeningInsights
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders 4:5 (1080x1350) dark-mode MOOD visual share cards for tracks/lyrics and listening insights.
 */
object ShareCardRenderer {
    const val CARD_WIDTH = 1080
    const val CARD_HEIGHT = 1350

    private const val COLOR_BG = 0xFF0D0F14.toInt()
    private const val COLOR_SURFACE = 0xFF171A21.toInt()
    private const val COLOR_SURFACE_VARIANT = 0xFF212631.toInt()
    private const val COLOR_OUTLINE = 0xFF2D3340.toInt()
    private const val COLOR_TEXT_PRIMARY = 0xFFF3F5F8.toInt()
    private const val COLOR_TEXT_SECONDARY = 0xFFA2AAB8.toInt()
    private const val DEFAULT_ACCENT = 0xFF1DB954.toInt()

    fun renderTrackCard(
        track: Track,
        lyricQuote: String? = null,
        accentColorArgb: Int = DEFAULT_ACCENT,
        artworkBitmap: Bitmap? = null,
        brandLogoBitmap: Bitmap? = null,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        drawBackdrop(canvas, accentColorArgb)
        val cardRect = RectF(72f, 92f, CARD_WIDTH - 72f, CARD_HEIGHT - 92f)
        drawCardContainer(canvas, cardRect)

        val badgeLabel = if (!lyricQuote.isNullOrBlank()) "LYRIC QUOTE" else "NOW PLAYING"
        drawHeader(canvas, cardRect, badgeLabel, accentColorArgb, brandLogoBitmap)

        val artSize = if (!lyricQuote.isNullOrBlank()) 440f else 540f
        val artLeft = (CARD_WIDTH - artSize) / 2f
        val artTop = cardRect.top + 150f
        val artRect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize)
        drawArtwork(canvas, artRect, artworkBitmap, accentColorArgb)

        val textLeft = cardRect.left + 64f
        val textWidth = (cardRect.width() - 128f).toInt().coerceAtLeast(200)
        var cursorY = artRect.bottom + 52f

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        cursorY += drawWrappedText(canvas, track.title, titlePaint, textLeft, cursorY, textWidth, maxLines = 2)

        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        cursorY += 12f
        cursorY += drawWrappedText(canvas, track.artistName, artistPaint, textLeft, cursorY, textWidth, maxLines = 1)

        val cleanedQuote = lyricQuote?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanedQuote != null) {
            val quoteBoxTop = cursorY + 36f
            val quoteBoxBottom = (cardRect.bottom - 126f).coerceAtLeast(quoteBoxTop + 140f)
            val quoteBox = RectF(textLeft, quoteBoxTop, cardRect.right - 64f, quoteBoxBottom)
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE_VARIANT }
            canvas.drawRoundRect(quoteBox, 24f, 24f, boxPaint)

            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColorArgb }
            canvas.drawRoundRect(
                RectF(quoteBox.left + 20f, quoteBox.top + 24f, quoteBox.left + 28f, quoteBox.bottom - 24f),
                4f,
                4f,
                barPaint,
            )

            val quotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_TEXT_PRIMARY
                textSize = 34f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
            }
            drawWrappedText(
                canvas = canvas,
                text = "“$cleanedQuote”",
                paint = quotePaint,
                left = quoteBox.left + 48f,
                top = quoteBox.top + 28f,
                width = (quoteBox.width() - 72f).toInt().coerceAtLeast(160),
                maxLines = 3,
            )
        }

        val footerText = if (track.isLocalDeviceTrack) {
            "MOOD · Music On Our Demand"
        } else {
            "MOOD · ${TrackShareHelper.buildDeepLinkUri(track.id)}"
        }
        drawFooter(canvas, cardRect, footerText)
        return bitmap
    }

    fun renderInsightsCard(
        insights: ListeningInsights,
        accentColorArgb: Int = DEFAULT_ACCENT,
        brandLogoBitmap: Bitmap? = null,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        drawBackdrop(canvas, accentColorArgb)
        val cardRect = RectF(72f, 92f, CARD_WIDTH - 72f, CARD_HEIGHT - 92f)
        drawCardContainer(canvas, cardRect)
        drawHeader(canvas, cardRect, "LISTENING RECAP", accentColorArgb, brandLogoBitmap)

        val contentLeft = cardRect.left + 64f
        val contentRight = cardRect.right - 64f
        val contentWidth = (contentRight - contentLeft).toInt()
        var y = cardRect.top + 166f

        val heroValuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColorArgb
            textSize = 86f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val heroLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 32f
        }
        y += drawWrappedText(canvas, insights.formattedMinutesText(), heroValuePaint, contentLeft, y, contentWidth, 1)
        val peakLabel = insights.peakBucket?.title?.let { " · Puncak: $it" }.orEmpty()
        y += 8f
        y += drawWrappedText(
            canvas,
            "${insights.totalTracksPlayed} kali pemutaran$peakLabel",
            heroLabelPaint,
            contentLeft,
            y,
            contentWidth,
            1,
        )

        y += 42f
        val sectionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColorArgb
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val itemTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val itemSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 28f
        }

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE_VARIANT }

        // Top Artists Card
        val artistsBoxTop = y
        val topArtists = insights.topArtists.take(3)
        val artistsBoxHeight = 96f + (topArtists.size.coerceAtLeast(1) * 76f)
        canvas.drawRoundRect(RectF(contentLeft, artistsBoxTop, contentRight, artistsBoxTop + artistsBoxHeight), 24f, 24f, boxPaint)
        var innerY = artistsBoxTop + 28f
        innerY += drawWrappedText(canvas, "TOP ARTIS", sectionPaint, contentLeft + 32f, innerY, contentWidth - 64, 1) + 12f
        if (topArtists.isEmpty()) {
            drawWrappedText(canvas, "Belum ada data artis", itemSubPaint, contentLeft + 32f, innerY, contentWidth - 64, 1)
        } else {
            topArtists.forEachIndexed { idx, artist ->
                val line = "${idx + 1}. ${artist.artistName} (${artist.positivePlayCount}x)"
                innerY += drawWrappedText(canvas, line, itemTitlePaint, contentLeft + 32f, innerY, contentWidth - 64, 1) + 14f
            }
        }

        // Top Tracks Card
        val tracksBoxTop = artistsBoxTop + artistsBoxHeight + 28f
        val topTracks = insights.topTracks.take(3)
        val tracksBoxHeight = 96f + (topTracks.size.coerceAtLeast(1) * 86f)
        canvas.drawRoundRect(RectF(contentLeft, tracksBoxTop, contentRight, tracksBoxTop + tracksBoxHeight), 24f, 24f, boxPaint)
        var trackY = tracksBoxTop + 28f
        trackY += drawWrappedText(canvas, "TOP LAGU", sectionPaint, contentLeft + 32f, trackY, contentWidth - 64, 1) + 12f
        if (topTracks.isEmpty()) {
            drawWrappedText(canvas, "Belum ada lagu teratas", itemSubPaint, contentLeft + 32f, trackY, contentWidth - 64, 1)
        } else {
            topTracks.forEachIndexed { idx, affinity ->
                val line = "${idx + 1}. ${affinity.track.title}"
                trackY += drawWrappedText(canvas, line, itemTitlePaint, contentLeft + 32f, trackY, contentWidth - 64, 1)
                trackY += drawWrappedText(canvas, "    ${affinity.track.artistName}", itemSubPaint, contentLeft + 32f, trackY, contentWidth - 64, 1) + 10f
            }
        }

        drawFooter(canvas, cardRect, "MOOD · Music On Our Demand")
        return bitmap
    }

    private fun drawBackdrop(canvas: Canvas, accentColorArgb: Int) {
        val bgPaint = Paint().apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                CARD_HEIGHT.toFloat(),
                blendWithDark(accentColorArgb, 0.28f),
                COLOR_BG,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), bgPaint)

        val glowPaint = Paint().apply {
            shader = RadialGradient(
                CARD_WIDTH * 0.5f,
                CARD_HEIGHT * 0.22f,
                CARD_WIDTH * 0.65f,
                withAlpha(accentColorArgb, 70),
                AndroidColor.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), glowPaint)
    }

    private fun drawCardContainer(canvas: Canvas, rect: RectF) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE }
        canvas.drawRoundRect(rect, 44f, 44f, fillPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = COLOR_OUTLINE
        }
        canvas.drawRoundRect(rect, 44f, 44f, strokePaint)
    }

    private fun drawHeader(
        canvas: Canvas,
        cardRect: RectF,
        badgeLabel: String,
        accentColorArgb: Int,
        brandLogoBitmap: Bitmap?,
    ) {
        val left = cardRect.left + 56f
        val top = cardRect.top + 48f
        if (brandLogoBitmap != null) {
            val logoRect = RectF(left, top, left + 68f, top + 68f)
            canvas.drawBitmap(brandLogoBitmap, null, logoRect, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 40f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val textStart = if (brandLogoBitmap != null) left + 82f else left
        canvas.drawText("MOOD", textStart, top + 48f, brandPaint)

        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(accentColorArgb, 48)
        }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColorArgb
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val textBounds = Rect()
        badgeTextPaint.getTextBounds(badgeLabel, 0, badgeLabel.length, textBounds)
        val pillWidth = textBounds.width() + 44f
        val pillRect = RectF(cardRect.right - 56f - pillWidth, top + 10f, cardRect.right - 56f, top + 58f)
        canvas.drawRoundRect(pillRect, 24f, 24f, badgePaint)
        canvas.drawText(badgeLabel, pillRect.left + 22f, pillRect.bottom - 15f, badgeTextPaint)
    }

    private fun drawArtwork(
        canvas: Canvas,
        rect: RectF,
        artworkBitmap: Bitmap?,
        accentColorArgb: Int,
    ) {
        val save = canvas.save()
        val clipPath = Path().apply { addRoundRect(rect, 36f, 36f, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        if (artworkBitmap != null) {
            val srcSize = minOf(artworkBitmap.width, artworkBitmap.height)
            val srcLeft = (artworkBitmap.width - srcSize) / 2
            val srcTop = (artworkBitmap.height - srcSize) / 2
            val srcRect = Rect(srcLeft, srcTop, srcLeft + srcSize, srcTop + srcSize)
            canvas.drawBitmap(artworkBitmap, srcRect, rect, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    rect.left,
                    rect.top,
                    rect.right,
                    rect.bottom,
                    blendWithDark(accentColorArgb, 0.45f),
                    COLOR_SURFACE_VARIANT,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, fallbackPaint)
            val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_TEXT_PRIMARY
                textSize = 180f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("♪", rect.centerX(), rect.centerY() + 60f, notePaint)
        }
        canvas.restoreToCount(save)
    }

    private fun drawFooter(canvas: Canvas, cardRect: RectF, text: String) {
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 26f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(text, cardRect.centerX(), cardRect.bottom - 48f, footerPaint)
    }

    private fun drawWrappedText(
        canvas: Canvas,
        text: String,
        paint: TextPaint,
        left: Float,
        top: Float,
        width: Int,
        maxLines: Int,
    ): Float {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.15f)
            .setIncludePad(false)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setMaxLines(maxLines)
            .build()
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        AndroidColor.argb(
            alpha.coerceIn(0, 255),
            AndroidColor.red(color),
            AndroidColor.green(color),
            AndroidColor.blue(color),
        )

    private fun blendWithDark(accent: Int, ratio: Float): Int {
        val r = (AndroidColor.red(COLOR_BG) * (1f - ratio) + AndroidColor.red(accent) * ratio).toInt()
        val g = (AndroidColor.green(COLOR_BG) * (1f - ratio) + AndroidColor.green(accent) * ratio).toInt()
        val b = (AndroidColor.blue(COLOR_BG) * (1f - ratio) + AndroidColor.blue(accent) * ratio).toInt()
        return AndroidColor.rgb(r, g, b)
    }
}

/**
 * Persists rendered visual cards into the scoped `cache/shared_cards/` directory and invokes Android Sharesheet.
 */
object ShareCardSharer {
    private const val SHARED_CARDS_DIR = "shared_cards"
    private const val MAX_CACHED_CARDS = 5

    suspend fun loadArtworkBitmap(context: Context, artworkUrl: String?): Bitmap? {
        val url = artworkUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(url)
                    .size(512)
                    .allowHardware(false)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request)
                (result as? SuccessResult)?.image?.toBitmap()
            }.getOrNull()
        }
    }

    fun loadBrandLogoBitmap(context: Context): Bitmap? = runCatching {
        BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_foreground)
    }.getOrNull()

    suspend fun shareBitmapCard(
        context: Context,
        bitmap: Bitmap,
        filePrefix: String,
        shareText: String,
    ): Result<Unit> = runCatching {
        val file = try {
            withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, SHARED_CARDS_DIR).apply { mkdirs() }
                cleanupOldCards(dir)
                val safePrefix = filePrefix.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24).ifBlank { "mood_card" }
                val target = File(dir, "${safePrefix}_${System.currentTimeMillis()}.png")
                FileOutputStream(target).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
                target
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }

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

    private fun cleanupOldCards(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".png") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        files.drop(MAX_CACHED_CARDS - 1).forEach { runCatching { it.delete() } }
    }
}
