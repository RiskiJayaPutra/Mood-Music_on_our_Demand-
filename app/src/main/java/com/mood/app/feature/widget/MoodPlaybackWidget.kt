package com.mood.app.feature.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mood.app.MainActivity
import com.mood.app.R
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MoodWidgetEntryPoint {
    fun authRepository(): AuthRepository
    fun playerRepository(): PlayerRepository
    fun libraryRepository(): LibraryRepository
    fun toggleLikeTrackUseCase(): ToggleLikeTrackUseCase
    fun widgetUpdater(): MoodWidgetUpdater
}

/**
 * Jetpack Glance home-screen widget rendering live MOOD playback state from the shared
 * [PlayerRepository] singleton with [SizeMode.Responsive] layouts (2x2 compact, 4x1 strip,
 * 4x2 medium, 4x3 expanded), downsampled software artwork (<=160x160), and Like + Transport controls.
 */
class MoodPlaybackWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(
            SIZE_COMPACT_2X2,
            SIZE_STRIP_4X1,
            SIZE_MEDIUM_4X2,
            SIZE_EXPANDED_4X3,
        ),
    )

    override fun onCompositionError(
        context: Context,
        glanceId: GlanceId,
        appWidgetId: Int,
        throwable: Throwable,
    ) {
        Log.e("MoodPlaybackWidget", "Widget composition failed for id=$appWidgetId", throwable)
        super.onCompositionError(context, glanceId, appWidgetId, throwable)
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            MoodWidgetEntryPoint::class.java,
        )
        val playerRepository = entryPoint.playerRepository()
        val authRepository = entryPoint.authRepository()
        val libraryRepository = entryPoint.libraryRepository()
        entryPoint.widgetUpdater().ensureObserving()

        val currentUser = authRepository.currentUser.value
        val cachedSnapshot = if (currentUser != null) {
            MoodWidgetSnapshotStore.read(context)
        } else {
            null
        }
        val currentTrack = playerRepository.playbackState.value.currentTrack
        val artworkUrl = currentTrack?.artworkUrl?.takeIf { it.isNotBlank() }
            ?: cachedSnapshot?.artworkUrl?.takeIf { it.isNotBlank() }

        // Decode downsampled software bitmap above provideContent so RemoteViews redraws stay lean.
        val artworkBitmap = MoodWidgetArtworkLoader.loadDownsampledBitmap(context, artworkUrl)
        val initialTrackId = currentTrack?.id ?: cachedSnapshot?.trackId
        val initialLiked = if (currentUser != null && initialTrackId != null) {
            runCatching {
                initialTrackId in (libraryRepository.observeLikedTrackIds(currentUser.uid).firstOrNull().orEmpty())
            }.getOrDefault(false)
        } else {
            false
        }

        provideContent {
            val throttledPlaybackFlow = remember(playerRepository) {
                playerRepository.playbackState.distinctUntilChanged { old, new ->
                    old.currentTrack?.id == new.currentTrack?.id &&
                        old.currentTrack?.artworkUrl == new.currentTrack?.artworkUrl &&
                        old.isPlaying == new.isPlaying &&
                        old.isBuffering == new.isBuffering
                }
            }
            val playbackState by throttledPlaybackFlow.collectAsState(
                initial = playerRepository.playbackState.value,
            )
            val likedIdsFlow = remember(libraryRepository, currentUser?.uid) {
                currentUser?.uid?.let { libraryRepository.observeLikedTrackIds(it) }
            }
            val likedIds by (likedIdsFlow?.collectAsState(initial = if (initialLiked && initialTrackId != null) setOf(initialTrackId) else emptySet())
                ?: remember { mutableStateOf(emptySet()) })
            val activeTrackId = playbackState.currentTrack?.id ?: cachedSnapshot?.trackId
            val isLiked = activeTrackId != null && activeTrackId in likedIds
            val activeArtworkUrl = playbackState.currentTrack?.artworkUrl?.takeIf { it.isNotBlank() }
                ?: cachedSnapshot?.artworkUrl?.takeIf { it.isNotBlank() }
            var currentArtworkBitmap by remember { mutableStateOf(artworkBitmap) }

            LaunchedEffect(activeArtworkUrl) {
                if (activeArtworkUrl != artworkUrl) {
                    currentArtworkBitmap = MoodWidgetArtworkLoader.loadDownsampledBitmap(context, activeArtworkUrl)
                } else {
                    currentArtworkBitmap = artworkBitmap
                }
            }

            GlanceTheme(colors = MoodWidgetGlanceColors) {
                MoodWidgetContent(
                    playbackState = playbackState,
                    cachedSnapshot = cachedSnapshot,
                    artworkBitmap = currentArtworkBitmap,
                    isLiked = isLiked,
                )
            }
        }
    }

    companion object {
        private val MoodWidgetLightScheme = lightColorScheme(
            primary = Color(0xFF0B7A5C),
            onPrimary = Color(0xFFFFFFFF),
            surface = Color(0xFFF6F7FA),
            onSurface = Color(0xFF12161E),
            surfaceVariant = Color(0xFFE7ECF2),
            onSurfaceVariant = Color(0xFF4C5565),
            outline = Color(0xFF9AA3B2),
            background = Color(0xFFF6F7FA),
            onBackground = Color(0xFF12161E),
        )
        private val MoodWidgetDarkScheme = darkColorScheme(
            primary = Color(0xFF22C997),
            onPrimary = Color(0xFF052017),
            surface = Color(0xFF171A21),
            onSurface = Color(0xFFF3F5F8),
            surfaceVariant = Color(0xFF212631),
            onSurfaceVariant = Color(0xFFA2AAB8),
            outline = Color(0xFF556070),
            background = Color(0xFF171A21),
            onBackground = Color(0xFFF3F5F8),
        )
        internal val MoodWidgetGlanceColors = ColorProviders(
            light = MoodWidgetLightScheme,
            dark = MoodWidgetDarkScheme,
        )

        val SIZE_COMPACT_2X2 = DpSize(130.dp, 110.dp)
        val SIZE_STRIP_4X1 = DpSize(240.dp, 64.dp)
        val SIZE_MEDIUM_4X2 = DpSize(240.dp, 120.dp)
        val SIZE_EXPANDED_4X3 = DpSize(240.dp, 195.dp)

        private val HEART_FILLED_BITMAP: Bitmap by lazy {
            MoodWidgetArtworkLoader.createHeartGlyphBitmap(
                filled = true,
                colorArgb = AndroidColor.parseColor("#FF4D6D"),
            )
        }
        private val HEART_OUTLINE_BITMAP: Bitmap by lazy {
            MoodWidgetArtworkLoader.createHeartGlyphBitmap(
                filled = false,
                colorArgb = AndroidColor.parseColor("#F3F5F8"),
            )
        }
        private val HEART_DISABLED_BITMAP: Bitmap by lazy {
            MoodWidgetArtworkLoader.createHeartGlyphBitmap(
                filled = false,
                colorArgb = AndroidColor.parseColor("#55A2AAB8"),
            )
        }

        internal fun heartBitmap(isLiked: Boolean, enabled: Boolean): Bitmap = when {
            !enabled -> HEART_DISABLED_BITMAP
            isLiked -> HEART_FILLED_BITMAP
            else -> HEART_OUTLINE_BITMAP
        }
    }
}

@Composable
private fun MoodWidgetContent(
    playbackState: PlaybackState,
    cachedSnapshot: WidgetTrackSnapshot? = null,
    artworkBitmap: Bitmap? = null,
    isLiked: Boolean = false,
) {
    val size = LocalSize.current
    val track = playbackState.currentTrack
    val displayTitle = track?.title ?: cachedSnapshot?.title ?: "MOOD Music"
    val displayArtist = when {
        playbackState.isBuffering && track != null -> "Memuat • ${track.artistName}"
        track != null -> track.artistName
        cachedSnapshot != null -> cachedSnapshot.artistName
        else -> "Ketuk untuk putar musik"
    }
    val hasTrack = track != null || cachedSnapshot != null
    val primaryText = GlanceTheme.colors.onSurface
    val secondaryText = GlanceTheme.colors.onSurfaceVariant
    val accentTint = GlanceTheme.colors.primary
    val disabledTint = GlanceTheme.colors.outline
    val widgetBackground = GlanceTheme.colors.widgetBackground

    val openAppAction = if (hasTrack) {
        actionStartActivity<MainActivity>(
            actionParametersOf(
                ActionParameters.Key<Boolean>(MainActivity.EXTRA_OPEN_NOW_PLAYING) to true,
            ),
        )
    } else {
        actionStartActivity<MainActivity>()
    }

    val isStrip = size.width >= 220.dp && size.height < 100.dp
    val isCompact = size.width < 220.dp
    val isExpanded = size.width >= 220.dp && size.height >= 180.dp

    when {
        isStrip -> {
            // 4x1 compact horizontal strip: artwork + title/artist + Play/Pause + Next
            Row(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(widgetBackground)
                    .cornerRadius(20.dp)
                    .clickable(openAppAction)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WidgetArtworkTile(
                    bitmap = artworkBitmap,
                    side = 44.dp,
                    accentTint = accentTint,
                )
                Spacer(modifier = GlanceModifier.width(10.dp))
                Column(
                    modifier = GlanceModifier.defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = displayTitle,
                        style = TextStyle(
                            color = primaryText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                    Text(
                        text = displayArtist,
                        style = TextStyle(
                            color = secondaryText,
                            fontSize = 11.sp,
                        ),
                        maxLines = 1,
                    )
                }
                Spacer(modifier = GlanceModifier.width(6.dp))
                WidgetTransportButton(
                    drawableRes = if (playbackState.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
                    contentDescription = if (playbackState.isPlaying) "Jeda" else "Putar",
                    enabled = hasTrack,
                    tint = if (hasTrack) accentTint else disabledTint,
                    modifier = GlanceModifier.size(48.dp),
                    iconSize = 24.dp,
                    onClickAction = actionRunCallback<WidgetPlayPauseAction>(),
                )
                WidgetTransportButton(
                    drawableRes = R.drawable.ic_widget_next,
                    contentDescription = "Lagu berikutnya",
                    enabled = hasTrack,
                    tint = if (hasTrack) primaryText else disabledTint,
                    modifier = GlanceModifier.size(48.dp),
                    iconSize = 22.dp,
                    onClickAction = actionRunCallback<WidgetNextAction>(),
                )
            }
        }

        isCompact -> {
            // 2x2 compact square card: artwork + title + Play/Pause + Next
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(widgetBackground)
                    .cornerRadius(20.dp)
                    .clickable(openAppAction)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WidgetArtworkTile(
                        bitmap = artworkBitmap,
                        side = 44.dp,
                        accentTint = accentTint,
                    )
                    Spacer(modifier = GlanceModifier.width(8.dp))
                    Column(
                        modifier = GlanceModifier.defaultWeight(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = displayTitle,
                            style = TextStyle(
                                color = primaryText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                        )
                        Text(
                            text = displayArtist,
                            style = TextStyle(
                                color = secondaryText,
                                fontSize = 11.sp,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                Spacer(modifier = GlanceModifier.height(6.dp))
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    WidgetLikeButton(
                        isLiked = isLiked,
                        enabled = hasTrack,
                        modifier = GlanceModifier.size(44.dp),
                    )
                    Spacer(modifier = GlanceModifier.defaultWeight())
                    WidgetTransportButton(
                        drawableRes = if (playbackState.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
                        contentDescription = if (playbackState.isPlaying) "Jeda" else "Putar",
                        enabled = hasTrack,
                        tint = if (hasTrack) accentTint else disabledTint,
                        modifier = GlanceModifier.size(44.dp),
                        iconSize = 24.dp,
                        onClickAction = actionRunCallback<WidgetPlayPauseAction>(),
                    )
                    Spacer(modifier = GlanceModifier.defaultWeight())
                    WidgetTransportButton(
                        drawableRes = R.drawable.ic_widget_next,
                        contentDescription = "Lagu berikutnya",
                        enabled = hasTrack,
                        tint = if (hasTrack) primaryText else disabledTint,
                        modifier = GlanceModifier.size(44.dp),
                        iconSize = 22.dp,
                        onClickAction = actionRunCallback<WidgetNextAction>(),
                    )
                }
            }
        }

        isExpanded -> {
            // 4x3 expanded card: prominent 84dp artwork + metadata + full transport + Like
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(widgetBackground)
                    .cornerRadius(20.dp)
                    .clickable(openAppAction)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WidgetArtworkTile(
                        bitmap = artworkBitmap,
                        side = 84.dp,
                        accentTint = accentTint,
                    )
                    Spacer(modifier = GlanceModifier.width(14.dp))
                    Column(
                        modifier = GlanceModifier.defaultWeight(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (playbackState.isPlaying) "SEDANG DIPUTAR" else "MOOD MUSIC",
                            style = TextStyle(
                                color = accentTint,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                        )
                        Spacer(modifier = GlanceModifier.height(4.dp))
                        Text(
                            text = displayTitle,
                            style = TextStyle(
                                color = primaryText,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 2,
                        )
                        Spacer(modifier = GlanceModifier.height(3.dp))
                        Text(
                            text = displayArtist,
                            style = TextStyle(
                                color = secondaryText,
                                fontSize = 13.sp,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                Spacer(modifier = GlanceModifier.height(12.dp))
                WidgetFullControlRow(
                    isPlaying = playbackState.isPlaying,
                    isLiked = isLiked,
                    hasTrack = hasTrack,
                    primaryText = primaryText,
                    accentTint = accentTint,
                    disabledTint = disabledTint,
                )
            }
        }

        else -> {
            // 4x2 medium default card: 52dp artwork + title/artist + Prev / Play-Pause / Next / Like
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(widgetBackground)
                    .cornerRadius(20.dp)
                    .clickable(openAppAction)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WidgetArtworkTile(
                        bitmap = artworkBitmap,
                        side = 52.dp,
                        accentTint = accentTint,
                    )
                    Spacer(modifier = GlanceModifier.width(12.dp))
                    Column(
                        modifier = GlanceModifier.defaultWeight(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = displayTitle,
                            style = TextStyle(
                                color = primaryText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                        )
                        Spacer(modifier = GlanceModifier.height(2.dp))
                        Text(
                            text = displayArtist,
                            style = TextStyle(
                                color = secondaryText,
                                fontSize = 12.sp,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                Spacer(modifier = GlanceModifier.height(8.dp))
                WidgetFullControlRow(
                    isPlaying = playbackState.isPlaying,
                    isLiked = isLiked,
                    hasTrack = hasTrack,
                    primaryText = primaryText,
                    accentTint = accentTint,
                    disabledTint = disabledTint,
                )
            }
        }
    }
}

@Composable
private fun WidgetFullControlRow(
    isPlaying: Boolean,
    isLiked: Boolean,
    hasTrack: Boolean,
    primaryText: ColorProvider,
    accentTint: ColorProvider,
    disabledTint: ColorProvider,
) {
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WidgetTransportButton(
            drawableRes = R.drawable.ic_widget_prev,
            contentDescription = "Lagu sebelumnya",
            enabled = hasTrack,
            tint = if (hasTrack) primaryText else disabledTint,
            modifier = GlanceModifier.size(48.dp),
            onClickAction = actionRunCallback<WidgetPrevAction>(),
        )
        Spacer(modifier = GlanceModifier.defaultWeight())
        WidgetTransportButton(
            drawableRes = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            contentDescription = if (isPlaying) "Jeda" else "Putar",
            enabled = hasTrack,
            tint = if (hasTrack) accentTint else disabledTint,
            modifier = GlanceModifier.size(48.dp),
            iconSize = 28.dp,
            onClickAction = actionRunCallback<WidgetPlayPauseAction>(),
        )
        Spacer(modifier = GlanceModifier.defaultWeight())
        WidgetTransportButton(
            drawableRes = R.drawable.ic_widget_next,
            contentDescription = "Lagu berikutnya",
            enabled = hasTrack,
            tint = if (hasTrack) primaryText else disabledTint,
            modifier = GlanceModifier.size(48.dp),
            onClickAction = actionRunCallback<WidgetNextAction>(),
        )
        Spacer(modifier = GlanceModifier.defaultWeight())
        WidgetLikeButton(
            isLiked = isLiked,
            enabled = hasTrack,
            modifier = GlanceModifier.size(48.dp),
        )
    }
}

@Composable
private fun WidgetArtworkTile(
    bitmap: Bitmap?,
    side: Dp,
    accentTint: ColorProvider,
) {
    // Note: cornerRadius applies on API 31+; pre-API-31 renders cleanly as a square artwork tile.
    Box(
        modifier = GlanceModifier
            .size(side)
            .cornerRadius(10.dp)
            .background(GlanceTheme.colors.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = "Sampul lagu",
                contentScale = ContentScale.Crop,
                modifier = GlanceModifier
                    .size(side)
                    .cornerRadius(10.dp),
            )
        } else {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_music),
                contentDescription = "MOOD",
                colorFilter = ColorFilter.tint(accentTint),
                modifier = GlanceModifier.size(side / 2),
            )
        }
    }
}

@Composable
private fun WidgetLikeButton(
    isLiked: Boolean,
    enabled: Boolean,
    modifier: GlanceModifier,
) {
    val boxModifier = if (enabled) {
        modifier.clickable(actionRunCallback<WidgetLikeAction>())
    } else {
        modifier
    }
    val heartTint = when {
        !enabled -> GlanceTheme.colors.outline
        isLiked -> ColorProvider(Color(0xFFFF4D6D))
        else -> GlanceTheme.colors.onSurface
    }
    Box(
        modifier = boxModifier,
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(MoodPlaybackWidget.heartBitmap(isLiked = isLiked, enabled = enabled)),
            contentDescription = if (isLiked) "Hapus dari disukai" else "Sukai lagu",
            colorFilter = ColorFilter.tint(heartTint),
            modifier = GlanceModifier.size(22.dp),
        )
    }
}

@Composable
private fun WidgetTransportButton(
    @DrawableRes drawableRes: Int,
    contentDescription: String,
    enabled: Boolean,
    tint: ColorProvider,
    modifier: GlanceModifier,
    iconSize: Dp = 26.dp,
    onClickAction: Action,
) {
    val boxModifier = if (enabled) {
        modifier.clickable(onClickAction)
    } else {
        modifier
    }
    Box(
        modifier = boxModifier,
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(drawableRes),
            contentDescription = contentDescription,
            colorFilter = ColorFilter.tint(tint),
            modifier = GlanceModifier.size(iconSize),
        )
    }
}

private suspend fun resolveWidgetPlayerRepository(context: Context): PlayerRepository {
    val entryPoint = EntryPointAccessors.fromApplication(
        context.applicationContext,
        MoodWidgetEntryPoint::class.java,
    )
    entryPoint.widgetUpdater().ensureObserving()
    val repo = entryPoint.playerRepository()
    if (repo.playbackState.value.currentTrack == null) {
        val uid = entryPoint.authRepository().currentUser.value?.uid
        if (!uid.isNullOrBlank()) {
            runCatching { repo.restoreForUser(uid) }
        }
    }
    return repo
}

class WidgetPlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val repo = resolveWidgetPlayerRepository(context)
        if (repo.playbackState.value.currentTrack != null) {
            repo.togglePlayPause()
        }
    }
}

class WidgetNextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val repo = resolveWidgetPlayerRepository(context)
        if (repo.playbackState.value.currentTrack != null) {
            repo.skipNext()
        }
    }
}

class WidgetPrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val repo = resolveWidgetPlayerRepository(context)
        if (repo.playbackState.value.currentTrack != null) {
            repo.skipPrevious()
        }
    }
}

class WidgetLikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            MoodWidgetEntryPoint::class.java,
        )
        val repo = resolveWidgetPlayerRepository(context)
        val currentTrack = repo.playbackState.value.currentTrack ?: return
        runCatching { entryPoint.toggleLikeTrackUseCase().invoke(currentTrack) }
        runCatching { MoodPlaybackWidget().updateAll(context) }
    }
}

class MoodPlaybackWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MoodPlaybackWidget()
}
