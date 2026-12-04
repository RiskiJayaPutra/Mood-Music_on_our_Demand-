package com.mood.app.feature.widget

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mood.app.MainActivity
import com.mood.app.R
import com.mood.app.domain.model.PlaybackState
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.PlayerRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MoodWidgetEntryPoint {
    fun authRepository(): AuthRepository
    fun playerRepository(): PlayerRepository
    fun widgetUpdater(): MoodWidgetUpdater
}

/**
 * Jetpack Glance home-screen widget rendering live MOOD playback state from the shared
 * [PlayerRepository] singleton and dispatching transport commands directly without parallel state.
 */
class MoodPlaybackWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            MoodWidgetEntryPoint::class.java,
        )
        val playerRepository = entryPoint.playerRepository()
        entryPoint.widgetUpdater().ensureObserving()
        val cachedSnapshot = if (entryPoint.authRepository().currentUser.value != null) {
            MoodWidgetSnapshotStore.read(context)
        } else {
            null
        }

        provideContent {
            val playbackState by playerRepository.playbackState.collectAsState()
            MoodWidgetContent(
                playbackState = playbackState,
                cachedSnapshot = cachedSnapshot,
            )
        }
    }
}

@Composable
private fun MoodWidgetContent(
    playbackState: PlaybackState,
    cachedSnapshot: WidgetTrackSnapshot? = null,
) {
    val track = playbackState.currentTrack
    val displayTitle = track?.title ?: cachedSnapshot?.title ?: "MOOD Music"
    val displayArtist = when {
        playbackState.isBuffering && track != null -> "Memuat • ${track.artistName}"
        track != null -> track.artistName
        cachedSnapshot != null -> cachedSnapshot.artistName
        else -> "Ketuk untuk putar musik favoritmu"
    }
    val hasTrack = track != null || cachedSnapshot != null
    val primaryText = ColorProvider(Color(0xFFF3F5F8))
    val secondaryText = ColorProvider(Color(0xFFA2AAB8))
    val accentTint = ColorProvider(Color(0xFF1DB954))
    val disabledTint = ColorProvider(Color(0x55A2AAB8))

    val openAppAction = if (hasTrack) {
        actionStartActivity<MainActivity>(
            actionParametersOf(
                ActionParameters.Key<Boolean>(MainActivity.EXTRA_OPEN_NOW_PLAYING) to true,
            ),
        )
    } else {
        actionStartActivity<MainActivity>()
    }

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ImageProvider(R.drawable.widget_bg_rounded))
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
            Box(
                modifier = GlanceModifier
                    .size(44.dp)
                    .background(ColorProvider(Color(0xFF212631))),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_music),
                    contentDescription = "MOOD",
                    colorFilter = ColorFilter.tint(accentTint),
                    modifier = GlanceModifier.size(24.dp),
                )
            }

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
                drawableRes = if (playbackState.isPlaying) {
                    R.drawable.ic_widget_pause
                } else {
                    R.drawable.ic_widget_play
                },
                contentDescription = if (playbackState.isPlaying) "Jeda" else "Putar",
                enabled = hasTrack,
                tint = if (hasTrack) accentTint else disabledTint,
                modifier = GlanceModifier.size(48.dp),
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
        }
    }
}

@Composable
private fun WidgetTransportButton(
    @DrawableRes drawableRes: Int,
    contentDescription: String,
    enabled: Boolean,
    tint: ColorProvider,
    modifier: GlanceModifier,
    onClickAction: androidx.glance.action.Action,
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
            modifier = GlanceModifier.size(26.dp),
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

class MoodPlaybackWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MoodPlaybackWidget()
}
