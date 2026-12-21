package com.mood.app

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.Options
import com.mood.app.data.remote.cloud.MoodCloudApiClient
import com.mood.app.data.remote.cloud.MoodCloudSyncCoordinator
import com.mood.app.di.ApplicationScope
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.media.download.WifiOfflineSyncScheduler
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Application entry point initializing Hilt DI, Coil 3 singleton [ImageLoader] (with shared
 * `@MediaOkHttpClient`, bounded disk/memory caches, and local `content://` audio artwork decoding),
 * and a lightweight persistent crash logger.
 */
@HiltAndroidApp
class MoodApplication : Application(), SingletonImageLoader.Factory {

    @Inject
    @MediaOkHttpClient
    lateinit var mediaOkHttpClient: OkHttpClient

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var wifiOfflineSyncScheduler: WifiOfflineSyncScheduler

    @Inject
    lateinit var cloudApiClient: MoodCloudApiClient

    @Inject
    lateinit var cloudSyncCoordinator: MoodCloudSyncCoordinator

    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
        if (::wifiOfflineSyncScheduler.isInitialized && ::applicationScope.isInitialized) {
            wifiOfflineSyncScheduler.observeAndSchedule(applicationScope)
        }
        if (::cloudApiClient.isInitialized &&
            ::cloudSyncCoordinator.isInitialized &&
            ::applicationScope.isInitialized &&
            cloudApiClient.isEnabled
        ) {
            applicationScope.launch(Dispatchers.IO) {
                runCatching { cloudSyncCoordinator.syncTrustRegistryDelta() }
            }
        }
    }

    override fun newImageLoader(context: Context): ImageLoader {
        val okHttpClient = if (::mediaOkHttpClient.isInitialized) {
            mediaOkHttpClient
        } else {
            OkHttpClient()
        }
        return ImageLoader.Builder(context)
            .components {
                add(LocalAudioArtworkFetcher.Factory(context.applicationContext))
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, MEMORY_CACHE_PERCENT)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.cacheDir, IMAGE_CACHE_DIR))
                    .maxSizeBytes(DISK_CACHE_MAX_BYTES)
                    .build()
            }
            .build()
    }

    private fun installCrashLogger() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        if (previousHandler is MoodCrashHandler) return
        Thread.setDefaultUncaughtExceptionHandler(
            MoodCrashHandler(
                appFilesDir = filesDir,
                delegate = previousHandler,
            ),
        )
    }

    internal class MoodCrashHandler(
        private val appFilesDir: File,
        private val delegate: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            runCatching {
                writeLastCrashLog(
                    filesDir = appFilesDir,
                    threadName = thread.name,
                    throwable = throwable,
                )
            }
            delegate?.uncaughtException(thread, throwable)
        }
    }

    internal class LocalAudioArtworkFetcher(
        private val context: Context,
        private val contentUri: Uri,
    ) : Fetcher {

        override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
            val bitmap = decodeLocalAudioThumbnail(context, contentUri) ?: return@withContext null
            ImageFetchResult(
                image = bitmap.asImage(),
                isSampled = true,
                dataSource = DataSource.DISK,
            )
        }

        class Factory(
            private val appContext: Context,
        ) : Fetcher.Factory<coil3.Uri> {
            override fun create(
                data: coil3.Uri,
                options: Options,
                imageLoader: ImageLoader,
            ): Fetcher? {
                if (!isLocalAudioContentUri(data)) return null
                return LocalAudioArtworkFetcher(
                    context = appContext,
                    contentUri = Uri.parse(data.toString()),
                )
            }
        }

        companion object {
            private const val THUMBNAIL_SIZE_PX = 512

            internal fun isLocalAudioContentUri(uri: coil3.Uri): Boolean {
                if (!ContentResolver.SCHEME_CONTENT.equals(uri.scheme, ignoreCase = true)) {
                    return false
                }
                val path = uri.path.orEmpty()
                return path.contains("/audio/", ignoreCase = true)
            }

            private fun decodeLocalAudioThumbnail(context: Context, uri: Uri): Bitmap? {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val thumb = runCatching {
                        context.contentResolver.loadThumbnail(
                            uri,
                            Size(THUMBNAIL_SIZE_PX, THUMBNAIL_SIZE_PX),
                            null,
                        )
                    }.getOrNull()
                    if (thumb != null) return thumb
                }

                val embeddedBitmap = runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        val bytes = retriever.embeddedPicture
                        if (bytes != null && bytes.isNotEmpty()) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } else {
                            null
                        }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull()
                if (embeddedBitmap != null) return embeddedBitmap

                return runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                }.getOrNull()
            }
        }
    }

    companion object {
        private const val IMAGE_CACHE_DIR = "image_cache"
        private const val DISK_CACHE_MAX_BYTES = 100L * 1024L * 1024L
        private const val MEMORY_CACHE_PERCENT = 0.20
        internal const val LAST_CRASH_LOG_FILE = "last_crash.log"
        internal const val MAX_CRASH_LOG_BYTES = 16 * 1024

        internal fun writeLastCrashLog(
            filesDir: File,
            threadName: String,
            throwable: Throwable,
            timestampMs: Long = System.currentTimeMillis(),
        ) {
            if (!filesDir.exists()) {
                filesDir.mkdirs()
            }
            val crashFile = File(filesDir, LAST_CRASH_LOG_FILE)
            val writer = StringWriter()
            PrintWriter(writer).use { pw ->
                pw.println("timestamp=$timestampMs")
                pw.println("thread=$threadName")
                throwable.printStackTrace(pw)
            }
            val bytes = writer.toString().toByteArray(Charsets.UTF_8)
            val bounded = if (bytes.size > MAX_CRASH_LOG_BYTES) {
                bytes.copyOf(MAX_CRASH_LOG_BYTES)
            } else {
                bytes
            }
            crashFile.writeBytes(bounded)
        }

        internal fun readLastCrashLog(filesDir: File): String? {
            val crashFile = File(filesDir, LAST_CRASH_LOG_FILE)
            if (!crashFile.exists() || !crashFile.isFile) return null
            return runCatching {
                crashFile.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
            }.getOrNull()
        }

        internal fun clearLastCrashLog(filesDir: File) {
            runCatching {
                val crashFile = File(filesDir, LAST_CRASH_LOG_FILE)
                if (crashFile.exists()) {
                    crashFile.delete()
                }
            }
        }
    }
}
