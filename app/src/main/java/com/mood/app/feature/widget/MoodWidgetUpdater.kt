package com.mood.app.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.glance.appwidget.updateAll
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import com.mood.app.di.ApplicationScope
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight persisted snapshot of the last known widget track so the Home Widget never
 * blanks out after process death before [PlayerRepository] restores its queue.
 */
data class WidgetTrackSnapshot(
    val trackId: String,
    val title: String,
    val artistName: String,
    val isPlaying: Boolean,
    val artworkUrl: String = "",
)

object MoodWidgetSnapshotStore {
    private const val PREFS_NAME = "mood_widget_snapshot"
    private const val KEY_TRACK_ID = "track_id"
    private const val KEY_TITLE = "title"
    private const val KEY_ARTIST = "artist"
    private const val KEY_IS_PLAYING = "is_playing"
    private const val KEY_ARTWORK_URL = "artwork_url"

    fun save(context: Context, state: PlaybackState) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val track = state.currentTrack
        if (track == null) {
            prefs.edit().putBoolean(KEY_IS_PLAYING, false).apply()
            return
        }
        prefs.edit()
            .putString(KEY_TRACK_ID, track.id)
            .putString(KEY_TITLE, track.title)
            .putString(KEY_ARTIST, track.artistName)
            .putString(KEY_ARTWORK_URL, track.artworkUrl)
            .putBoolean(KEY_IS_PLAYING, state.isPlaying)
            .apply()
    }

    fun read(context: Context): WidgetTrackSnapshot? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val trackId = prefs.getString(KEY_TRACK_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        val title = prefs.getString(KEY_TITLE, null)?.takeIf { it.isNotBlank() } ?: return null
        val artist = prefs.getString(KEY_ARTIST, "").orEmpty()
        val artworkUrl = prefs.getString(KEY_ARTWORK_URL, "").orEmpty()
        return WidgetTrackSnapshot(
            trackId = trackId,
            title = title,
            artistName = artist,
            isPlaying = false,
            artworkUrl = artworkUrl,
        )
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}

/**
 * Downsampled software-bitmap loader for the Glance widget.
 * Keeps every widget bitmap <= 160x160 RGB_565 (~51 KB) so updates stay far below
 * Android's RemoteViews binder budget while remaining crisp on 3x-4x launchers.
 */
object MoodWidgetArtworkLoader {
    const val WIDGET_ARTWORK_DECODE_PX = 160
    private const val ARTWORK_CACHE_KEY_PREFIX = "mood_widget_art_160:"

    @Volatile
    private var cachedUrl: String? = null

    @Volatile
    private var cachedBitmap: Bitmap? = null

    suspend fun loadDownsampledBitmap(context: Context, artworkUrl: String?): Bitmap? {
        val cleaned = artworkUrl?.trim().orEmpty()
        if (cleaned.isBlank()) return null

        val existing = cachedBitmap
        if (cachedUrl == cleaned && existing != null && !existing.isRecycled) {
            return existing
        }

        return withContext(Dispatchers.IO) {
            val loaded = runCatching {
                val loader = SingletonImageLoader.get(context.applicationContext)
                val request = ImageRequest.Builder(context.applicationContext)
                    .data(cleaned)
                    .diskCacheKey("$ARTWORK_CACHE_KEY_PREFIX$cleaned")
                    .memoryCacheKey("$ARTWORK_CACHE_KEY_PREFIX$cleaned")
                    .size(WIDGET_ARTWORK_DECODE_PX, WIDGET_ARTWORK_DECODE_PX)
                    .scale(Scale.FILL)
                    .precision(Precision.EXACT)
                    .allowHardware(false)
                    .bitmapConfig(Bitmap.Config.RGB_565)
                    .build()
                val result = loader.execute(request) as? SuccessResult ?: return@runCatching null
                val raw = result.image.toBitmap(
                    width = WIDGET_ARTWORK_DECODE_PX,
                    height = WIDGET_ARTWORK_DECODE_PX,
                )
                if (raw.width > WIDGET_ARTWORK_DECODE_PX || raw.height > WIDGET_ARTWORK_DECODE_PX) {
                    Bitmap.createScaledBitmap(raw, WIDGET_ARTWORK_DECODE_PX, WIDGET_ARTWORK_DECODE_PX, true)
                } else {
                    raw
                }
            }.getOrNull()

            if (loaded != null && !loaded.isRecycled) {
                cachedUrl = cleaned
                cachedBitmap = loaded
            }
            loaded
        }
    }

    /**
     * Generates a compact 48x48 software bitmap heart glyph (filled or outlined) for the widget
     * like button so rendering is consistent across OEM fonts and stays ~9 KB in RemoteViews.
     */
    fun createHeartGlyphBitmap(filled: Boolean, colorArgb: Int, sizePx: Int = 48): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val w = sizePx.toFloat()
        val h = sizePx.toFloat()
        val path = Path().apply {
            moveTo(w * 0.50f, h * 0.84f)
            cubicTo(w * 0.14f, h * 0.58f, w * 0.08f, h * 0.28f, w * 0.28f, h * 0.18f)
            cubicTo(w * 0.40f, h * 0.12f, w * 0.48f, h * 0.22f, w * 0.50f, h * 0.30f)
            cubicTo(w * 0.52f, h * 0.22f, w * 0.60f, h * 0.12f, w * 0.72f, h * 0.18f)
            cubicTo(w * 0.92f, h * 0.28f, w * 0.86f, h * 0.58f, w * 0.50f, h * 0.84f)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
            strokeWidth = w * 0.09f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(path, paint)
        return bitmap
    }
}

/**
 * Observes shared [PlayerRepository.playbackState] (and liked track state when available) on
 * [applicationScope] and re-issues Glance Home Widget updates only when track identity,
 * play/pause, buffering, or liked state changes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class MoodWidgetUpdater internal constructor(
    private val playerRepository: PlayerRepository,
    private val applicationScope: CoroutineScope,
    private val updateWidgets: suspend () -> Unit,
    private val persistSnapshot: (PlaybackState) -> Unit = {},
    private val likedTrackIdsFlow: Flow<Set<String>> = flowOf(emptySet()),
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        playerRepository: PlayerRepository,
        authRepository: AuthRepository,
        libraryRepository: LibraryRepository,
        @ApplicationScope applicationScope: CoroutineScope,
    ) : this(
        playerRepository = playerRepository,
        applicationScope = applicationScope,
        updateWidgets = { MoodPlaybackWidget().updateAll(context) },
        persistSnapshot = { state -> MoodWidgetSnapshotStore.save(context, state) },
        likedTrackIdsFlow = authRepository.currentUser.flatMapLatest { user ->
            if (user == null) {
                flowOf(emptySet())
            } else {
                libraryRepository.observeLikedTrackIds(user.uid)
            }
        },
    )

    private val observing = AtomicBoolean(false)
    private var observeJob: Job? = null

    private data class WidgetStateKey(
        val trackId: String?,
        val artworkUrl: String?,
        val isPlaying: Boolean,
        val isBuffering: Boolean,
        val isLiked: Boolean,
    )

    fun ensureObserving() {
        if (!observing.compareAndSet(false, true)) return
        val job = applicationScope.launch {
            combine(
                playerRepository.playbackState,
                likedTrackIdsFlow,
            ) { state, likedIds ->
                val trackId = state.currentTrack?.id
                WidgetStateKey(
                    trackId = trackId,
                    artworkUrl = state.currentTrack?.artworkUrl,
                    isPlaying = state.isPlaying,
                    isBuffering = state.isBuffering,
                    isLiked = trackId != null && trackId in likedIds,
                ) to state
            }
                .distinctUntilChanged { old, new -> old.first == new.first }
                .collect { (_, state) ->
                    runCatching { persistSnapshot(state) }
                    runCatching { updateWidgets() }
                }
        }
        job.invokeOnCompletion {
            observing.set(false)
        }
        observeJob = job
    }
}
