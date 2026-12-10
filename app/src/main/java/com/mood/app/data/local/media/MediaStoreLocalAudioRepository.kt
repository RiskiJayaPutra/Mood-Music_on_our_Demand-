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
import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import com.mood.app.domain.repository.LocalAudioRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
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
 * Pure row-to-[Track] mapper, format/folder detector, and folder exclusion helpers for local audio.
 */
object MediaStoreTrackMapper {
    private val ALBUM_ART_BASE_URI: Uri by lazy { Uri.parse("content://media/external/audio/albumart") }
    private const val MAX_LRC_FILE_BYTES = 512L * 1024L

    val COMMON_NOISE_FOLDER_NAMES = setOf(
        "WhatsApp Audio",
        "WhatsApp Voice Notes",
        "Call Recordings",
        "CallRecordings",
        "Recordings",
        "Voice Recorder",
        "Notifications",
        "Ringtones",
        "Alarms",
    )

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
        mimeType: String? = null,
        displayName: String? = null,
        relativePath: String? = null,
        dataPath: String? = null,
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
        val formatLabel = detectAudioFormatLabel(
            mimeType = mimeType,
            fileName = displayName ?: dataPath,
        )
        val folderName = extractParentFolderName(
            relativePath = relativePath,
            dataPath = dataPath,
        )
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
            catalogSource = TrackCatalogSource.LOCAL_DEVICE,
            channelTrustTier = ChannelTrustTier.LOCAL_DEVICE,
            audioFormatLabel = formatLabel,
            localFolderName = folderName,
        )
    }

    /**
     * Resolves a concise uppercase codec/container badge (`FLAC`, `WAV`, `MP3`, `M4A`, `OPUS`, `OGG`, `AAC`)
     * from the MediaStore MIME type and/or file extension.
     */
    fun detectAudioFormatLabel(mimeType: String?, fileName: String?): String? {
        val ext = fileName
            ?.trim()
            ?.substringAfterLast('/', "")
            ?.substringAfterLast('\\', "")
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        when (ext) {
            "flac" -> return "FLAC"
            "wav", "wave" -> return "WAV"
            "mp3" -> return "MP3"
            "m4a", "mp4" -> return "M4A"
            "opus" -> return "OPUS"
            "ogg", "oga" -> return "OGG"
            "aac" -> return "AAC"
            "aiff", "aif" -> return "AIFF"
            "alac" -> return "ALAC"
            "wma" -> return "WMA"
        }

        val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            mime.contains("flac") -> "FLAC"
            mime.contains("wav") || mime.contains("x-wav") -> "WAV"
            mime == "audio/mpeg" || mime.contains("mp3") -> "MP3"
            mime.contains("opus") -> "OPUS"
            mime.contains("ogg") || mime.contains("vorbis") -> "OGG"
            mime.contains("mp4") || mime.contains("m4a") -> "M4A"
            mime.contains("aac") -> "AAC"
            else -> null
        }
    }

    /**
     * Extracts the immediate parent directory name from Android 10+ `RELATIVE_PATH`
     * (e.g. `"Music/HiRes/"` -> `"HiRes"`) or legacy `DATA` path (`"/storage/emulated/0/WhatsApp Audio/a.mp3"` -> `"WhatsApp Audio"`).
     */
    fun extractParentFolderName(relativePath: String?, dataPath: String?): String? {
        val fromRelative = relativePath
            ?.replace('\\', '/')
            ?.trim('/')
            ?.split('/')
            ?.lastOrNull { it.isNotBlank() }
        if (!fromRelative.isNullOrBlank()) return fromRelative

        val normalizedData = dataPath?.replace('\\', '/')?.trim().orEmpty()
        if (normalizedData.isBlank()) return null
        val parentPath = normalizedData.substringBeforeLast('/', missingDelimiterValue = "")
        return parentPath.trim('/').split('/').lastOrNull { it.isNotBlank() }
    }

    /**
     * Excludes local tracks whose [Track.localFolderName] matches any entry in [excludedFolders]
     * (case-insensitive, trimmed).
     */
    fun filterExcludedFolders(tracks: List<Track>, excludedFolders: Set<String>): List<Track> {
        if (excludedFolders.isEmpty()) return tracks
        val normalizedExcluded = excludedFolders
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalizedExcluded.isEmpty()) return tracks
        return tracks.filter { track ->
            val folder = track.localFolderName?.trim()?.lowercase(Locale.ROOT)
            folder == null || folder !in normalizedExcluded
        }
    }

    /**
     * Reads a sibling `.lrc` lyrics file next to [audioFilePath] (e.g. `song.flac` -> `song.lrc`),
     * safely capped at 512 KB.
     */
    fun readSidecarLrcForAudioPath(audioFilePath: String?): String? {
        val cleanedPath = audioFilePath?.trim().orEmpty()
        if (cleanedPath.isBlank()) return null
        return runCatching {
            val audioFile = File(cleanedPath)
            val parent = audioFile.parentFile ?: return@runCatching null
            val baseName = audioFile.nameWithoutExtension
            if (baseName.isBlank()) return@runCatching null
            val candidates = listOf(
                File(parent, "$baseName.lrc"),
                File(parent, "$baseName.LRC"),
            )
            val lrcFile = candidates.firstOrNull { file ->
                file.exists() && file.isFile && file.canRead() && file.length() in 1L..MAX_LRC_FILE_BYTES
            } ?: return@runCatching null
            lrcFile.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun filterTracks(tracks: List<Track>, rawQuery: String): List<Track> {
        val tokens = rawQuery
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return tracks
        return tracks.filter { track ->
            val searchable = buildString {
                append(track.title)
                append(' ')
                append(track.artistName)
                append(' ')
                append(track.albumName)
                if (!track.localFolderName.isNullOrBlank()) {
                    append(' ')
                    append(track.localFolderName)
                }
            }
            tokens.all { token -> searchable.contains(token, ignoreCase = true) }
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

    @Suppress("DEPRECATION")
    override suspend fun refreshLocalTracks(): Result<List<Track>> = withContext(Dispatchers.IO) {
        if (!hasReadAudioPermission()) {
            _localTracks.value = emptyList()
            return@withContext Result.success(emptyList())
        }

        try {
            val projection = buildList {
                add(MediaStore.Audio.Media._ID)
                add(MediaStore.Audio.Media.TITLE)
                add(MediaStore.Audio.Media.ARTIST)
                add(MediaStore.Audio.Media.ALBUM)
                add(MediaStore.Audio.Media.ALBUM_ID)
                add(MediaStore.Audio.Media.DURATION)
                add(MediaStore.Audio.Media.MIME_TYPE)
                add(MediaStore.Audio.Media.DISPLAY_NAME)
                add(MediaStore.Audio.Media.DATA)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Audio.Media.RELATIVE_PATH)
                }
            }.toTypedArray()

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
                val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val displayNameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val relativePathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    -1
                }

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
                        mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) else null,
                        displayName = if (displayNameCol >= 0) cursor.getString(displayNameCol) else null,
                        relativePath = if (relativePathCol >= 0) cursor.getString(relativePathCol) else null,
                        dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null,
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

    companion object {
        private const val TAG = "LocalAudio"
        private const val MIN_DURATION_MS = 5_000L
        private const val OBSERVER_DEBOUNCE_MS = 750L

        /**
         * Safely checks for a sibling `.lrc` sidecar file next to a local device [Track]
         * (supporting both `file://` URIs and `content://` MediaStore URIs via `DATA` column).
         */
        @Suppress("DEPRECATION")
        fun findSidecarLrcText(context: Context, track: Track): String? {
            if (!track.isLocalDeviceTrack) return null
            return runCatching {
                val uriString = track.streamUrl.trim()
                val filePath = when {
                    uriString.startsWith("file://", ignoreCase = true) -> {
                        Uri.parse(uriString).path
                    }
                    uriString.startsWith("content://", ignoreCase = true) -> {
                        val uri = Uri.parse(uriString)
                        context.contentResolver.query(
                            uri,
                            arrayOf(MediaStore.Audio.Media.DATA),
                            null,
                            null,
                            null,
                        )?.use { cursor ->
                            val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                            if (dataIdx >= 0 && cursor.moveToFirst()) cursor.getString(dataIdx) else null
                        }
                    }
                    else -> null
                }
                MediaStoreTrackMapper.readSidecarLrcForAudioPath(filePath)
            }.getOrNull()
        }
    }
}
