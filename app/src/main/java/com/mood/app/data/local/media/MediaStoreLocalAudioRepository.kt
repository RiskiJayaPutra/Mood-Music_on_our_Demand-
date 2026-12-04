package com.mood.app.data.local.media

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.LocalAudioRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Resolves the least-privilege runtime audio permission required for the running Android API level.
 */
object LocalAudioPermissionHelper {
    fun requiredPermission(sdkInt: Int = Build.VERSION.SDK_INT): String =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, requiredPermission()) == PackageManager.PERMISSION_GRANTED
}

/**
 * Pure row-to-[Track] mapper for [MediaStore.Audio.Media] queries.
 */
object MediaStoreTrackMapper {
    private val ALBUM_ART_BASE_URI: Uri = Uri.parse("content://media/external/audio/albumart")

    fun fromMediaStoreRow(
        mediaId: Long,
        rawTitle: String?,
        rawArtist: String?,
        rawAlbum: String?,
        albumId: Long,
        durationMs: Long,
        contentUri: String = ContentUris.withAppendedId(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            mediaId,
        ).toString(),
    ): Track {
        val title = rawTitle?.trim().takeUnless { it.isNullOrEmpty() } ?: "Unknown Track"
        val artist = rawArtist?.trim()
            .takeUnless { it.isNullOrEmpty() || it.equals("<unknown>", ignoreCase = true) }
            ?: "Unknown Artist"
        val album = rawAlbum?.trim()
            .takeUnless { it.isNullOrEmpty() || it.equals("<unknown>", ignoreCase = true) }
            ?: "Device Storage"
        val artworkUrl = if (albumId > 0L) {
            ContentUris.withAppendedId(ALBUM_ART_BASE_URI, albumId).toString()
        } else {
            ""
        }
        return Track(
            id = "${Track.LOCAL_TRACK_ID_PREFIX}$mediaId",
            title = title,
            artistName = artist,
            albumName = album,
            albumId = "local_album:$albumId",
            durationSec = (durationMs.coerceAtLeast(0L) / 1_000L).toInt(),
            artworkUrl = artworkUrl,
            streamUrl = contentUri,
            downloadUrl = null,
            isDownloadAllowed = false,
        )
    }

    fun filterTracks(tracks: List<Track>, rawQuery: String): List<Track> {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) return tracks
        return tracks.filter { track ->
            track.title.contains(needle, ignoreCase = true) ||
                track.artistName.contains(needle, ignoreCase = true) ||
                track.albumName.contains(needle, ignoreCase = true)
        }
    }
}

/**
 * [LocalAudioRepository] powered by Android [MediaStore.Audio.Media].
 *
 * Always checks runtime permission dynamically before querying and guards against [SecurityException].
 */
@Singleton
class MediaStoreLocalAudioRepository private constructor(
    private val context: Context,
    private val diagnosticLogger: AppDiagnosticLogger,
    private val applicationScope: CoroutineScope?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Unit,
) : LocalAudioRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        diagnosticLogger: AppDiagnosticLogger,
        @ApplicationScope applicationScope: CoroutineScope,
    ) : this(
        context = context,
        diagnosticLogger = diagnosticLogger,
        applicationScope = applicationScope,
        internalMarker = Unit,
    )

    constructor(
        context: Context,
        diagnosticLogger: AppDiagnosticLogger,
    ) : this(
        context = context,
        diagnosticLogger = diagnosticLogger,
        applicationScope = null,
        internalMarker = Unit,
    )

    private val _localTracks = MutableStateFlow<List<Track>>(emptyList())
    override val localTracks: StateFlow<List<Track>> = _localTracks.asStateFlow()

    private val observerRegistered = AtomicBoolean(false)
    private var observerRefreshJob: Job? = null

    private val mediaStoreObserver: ContentObserver by lazy {
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val scope = applicationScope ?: return
                observerRefreshJob?.cancel()
                observerRefreshJob = scope.launch {
                    delay(OBSERVER_DEBOUNCE_MS)
                    refreshLocalTracks()
                }
            }
        }
    }

    override fun hasReadAudioPermission(): Boolean {
        val granted = LocalAudioPermissionHelper.hasPermission(context)
        if (!granted && _localTracks.value.isNotEmpty()) {
            _localTracks.value = emptyList()
        } else if (granted) {
            ensureObserverRegistered()
        }
        return granted
    }

    private fun ensureObserverRegistered() {
        if (applicationScope == null) return
        if (!observerRegistered.compareAndSet(false, true)) return
        runCatching {
            context.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaStoreObserver,
            )
        }.onFailure {
            observerRegistered.set(false)
        }
    }

    /**
     * Loads embedded album artwork using Android 10+ [android.content.ContentResolver.loadThumbnail]
     * when available, returning `null` safely if the file has no cover or permission is absent.
     */
    suspend fun loadCoverThumbnail(contentUriString: String, sizePx: Int = 256): Bitmap? =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
            if (!hasReadAudioPermission()) return@withContext null
            val uri = runCatching { Uri.parse(contentUriString) }.getOrNull() ?: return@withContext null
            runCatching {
                context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
            }.getOrNull()
        }

    override suspend fun refreshLocalTracks(): Result<List<Track>> = withContext(Dispatchers.IO) {
        if (!hasReadAudioPermission()) {
            _localTracks.value = emptyList()
            return@withContext Result.success(emptyList())
        }

        try {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DURATION,
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
            val selectionArgs = arrayOf(MIN_DURATION_MS.toString())
            val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC, ${MediaStore.Audio.Media.TITLE} ASC"

            val scanned = mutableListOf<Track>()
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)

                while (cursor.moveToNext()) {
                    val mediaId = cursor.getLong(idCol)
                    val durationMs = cursor.getLong(durationCol)
                    if (durationMs < MIN_DURATION_MS) continue
                    scanned += MediaStoreTrackMapper.fromMediaStoreRow(
                        mediaId = mediaId,
                        rawTitle = cursor.getString(titleCol),
                        rawArtist = cursor.getString(artistCol),
                        rawAlbum = cursor.getString(albumCol),
                        albumId = cursor.getLong(albumIdCol),
                        durationMs = durationMs,
                    )
                }
            }
            _localTracks.value = scanned
            Result.success(scanned)
        } catch (se: SecurityException) {
            _localTracks.value = emptyList()
            diagnosticLogger.record(
                DiagnosticSeverity.WARN,
                TAG,
                "Audio storage permission revoked during scan",
            )
            Result.failure(se)
        } catch (t: Throwable) {
            diagnosticLogger.record(
                DiagnosticSeverity.WARN,
                TAG,
                "Local audio scan failed: ${t.message ?: t.javaClass.simpleName}",
            )
            Result.failure(t)
        }
    }

    override suspend fun searchLocalTracks(query: String): List<Track> {
        if (!hasReadAudioPermission()) {
            _localTracks.value = emptyList()
            return emptyList()
        }
        val current = _localTracks.value.ifEmpty {
            refreshLocalTracks().getOrDefault(emptyList())
        }
        return MediaStoreTrackMapper.filterTracks(current, query)
    }

    private companion object {
        const val TAG = "LocalAudio"
        const val MIN_DURATION_MS = 5_000L
        const val OBSERVER_DEBOUNCE_MS = 750L
    }
}
