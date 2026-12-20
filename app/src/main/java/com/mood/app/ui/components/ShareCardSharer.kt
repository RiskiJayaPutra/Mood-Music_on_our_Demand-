package com.mood.app.ui.components

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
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
import com.mood.app.ui.components.share.ArtworkUrlUpgrader
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    private const val DEFAULT_HIGH_RES_EDGE_PX = 1200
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
        targetEdgePx: Int = DEFAULT_HIGH_RES_EDGE_PX,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val safeEdgePx = targetEdgePx.coerceIn(160, DEFAULT_HIGH_RES_EDGE_PX)
        if (isLocalDeviceTrack && !streamUrl.isNullOrBlank()) {
            loadLocalEmbeddedArt(context, streamUrl, safeEdgePx)?.let { return@withContext it }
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
                    .size(safeEdgePx, safeEdgePx)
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

    private fun loadLocalEmbeddedArt(
        context: Context,
        streamUrl: String,
        targetEdgePx: Int = DEFAULT_HIGH_RES_EDGE_PX,
    ): Bitmap? {
        val uri = runCatching { Uri.parse(streamUrl) }.getOrNull() ?: return null
        val maxEdge = minOf(MAX_EMBEDDED_EDGE_PX, targetEdgePx.coerceAtLeast(320))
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
            while ((bounds.outWidth / sampleSize) > maxEdge ||
                (bounds.outHeight / sampleSize) > maxEdge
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
                context.contentResolver.loadThumbnail(uri, Size(targetEdgePx, targetEdgePx), null)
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