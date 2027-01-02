package com.mood.app.ui.components.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mood.app.domain.lyrics.LyricSelectionPolicy
import com.mood.app.domain.lyrics.LyricSelectionState
import com.mood.app.domain.lyrics.SelectableLyricLine
import com.mood.app.ui.motion.LocalReducedMotion
import com.mood.app.ui.motion.rememberMoodHaptics
import com.mood.app.ui.theme.bestContrastInk
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackShareHelper
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.ui.components.EndOfModalBottomSheet
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.components.ShareCardRenderer
import com.mood.app.ui.components.ShareCardSharer
import com.mood.app.ui.motion.pressScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Payload entering MOOD's Ultra-HD Share Studio from either Now Playing or Listening Insights.
 */
sealed interface ShareStudioContent {
    data class TrackOrLyric(
        val track: Track,
        val initialTab: ShareStudioTab = ShareStudioTab.TRACK,
        val selectableLyrics: List<SelectableLyricLine> = emptyList(),
        val initialSelectedLines: List<String> = emptyList(),
        val activeSelectableIndex: Int = 0,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val isPlaying: Boolean = true,
        val onShareTextLink: (() -> Unit)? = null,
    ) : ShareStudioContent

    data class Insights(
        val insights: ListeningInsights,
        val userDisplayName: String? = null,
    ) : ShareStudioContent
}

private data class LoadedStudioAssets(
    val trackArtwork: Bitmap? = null,
    val artistArtworks: Map<String, Bitmap> = emptyMap(),
    val trackArtworks: Map<String, Bitmap> = emptyMap(),
    val brandLogo: Bitmap? = null,
    val isReady: Boolean = false,
)

/**
 * Interactive WYSIWYG Ultra-HD Share Studio modal for MOOD v4.0:
 * - Live off-main preview (`0.5x` scale) across 5 editorial presets × 3 native aspect ratios
 * - Built-in Multi-Line Lyric Picker (`1..5` lines) when customizing lyric cards
 * - Native `1080×1920` / `1080×1350` / `1080×1080` lossless PNG export to Sharesheet, Instagram Story,
 *   or `Pictures/MOOD` gallery.
 */
@Composable
fun ShareStudioSheet(
    content: ShareStudioContent,
    accentColor: Color,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val accentArgb = accentColor.toArgb()

    val isInstagramInstalled = remember(context) {
        ShareCardSharer.isInstagramInstalled(context)
    }

    // Stable asset identity key (excludes live-ticking positionMs / lambdas so switching
    // tabs, ratios, presets, or lyric lines never drops or reloads cached artworks).
    val assetKey: Any = when (content) {
        is ShareStudioContent.TrackOrLyric -> Triple(
            content.track.id,
            content.track.artworkUrl,
            content.track.streamUrl,
        )
        is ShareStudioContent.Insights -> Pair(
            content.insights.topArtists.take(3).map { it.artistName to it.artworkUrl },
            content.insights.topTracks.take(3).map { it.track.id to it.track.artworkUrl },
        )
    }

    val sessionKey: Any = when (content) {
        is ShareStudioContent.TrackOrLyric -> Triple(
            content.track.id,
            content.initialTab,
            content.initialSelectedLines,
        )
        is ShareStudioContent.Insights -> Pair(
            content.userDisplayName,
            content.insights.totalListeningMinutes,
        )
    }

    val renderContentKey: Any = when (content) {
        is ShareStudioContent.TrackOrLyric -> Pair(content.track, content.isPlaying)
        is ShareStudioContent.Insights -> content
    }

    var activeTab by remember(sessionKey) {
        mutableStateOf(
            when (content) {
                is ShareStudioContent.TrackOrLyric -> content.initialTab
                is ShareStudioContent.Insights -> ShareStudioTab.TRACK
            },
        )
    }
    var selectedPreset by remember { mutableStateOf(ShareCardThemePreset.AURA_GLASS) }
    var aspectRatio by remember { mutableStateOf(ShareCardAspectRatio.STORY_9_16) }
    var isEditingLyrics by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }

    val selectableLines = (content as? ShareStudioContent.TrackOrLyric)?.selectableLyrics.orEmpty()

    var selectedLyricLines by remember(sessionKey) {
        mutableStateOf(
            when (content) {
                is ShareStudioContent.TrackOrLyric -> {
                    val cleaned = content.initialSelectedLines.map { it.trim() }.filter { it.isNotEmpty() }.take(5)
                    if (cleaned.isNotEmpty()) {
                        cleaned
                    } else if (content.initialTab == ShareStudioTab.LYRIC && content.selectableLyrics.isNotEmpty()) {
                        defaultSeedLines(content.selectableLyrics, content.activeSelectableIndex)
                    } else {
                        emptyList()
                    }
                }
                is ShareStudioContent.Insights -> emptyList()
            },
        )
    }

    var inlineSelectionState by remember(sessionKey) {
        mutableStateOf(
            seedSelectionState(
                lines = selectableLines,
                selectedTexts = selectedLyricLines,
                fallbackIndex = (content as? ShareStudioContent.TrackOrLyric)?.activeSelectableIndex ?: 0,
            ),
        )
    }

    var assets by remember(assetKey) { mutableStateOf(LoadedStudioAssets()) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            previewBitmap = null
            assets = LoadedStudioAssets()
        }
    }

    // Load high-resolution artwork(s) & tight-cropped MOOD logo asynchronously
    LaunchedEffect(assetKey) {
        val loaded = withContext(Dispatchers.IO) {
            val brandLogo = ShareCardSharer.loadBrandLogoBitmap(context)
            when (content) {
                is ShareStudioContent.TrackOrLyric -> {
                    val art = ShareCardSharer.loadHighResArtworkBitmap(
                        context = context,
                        artworkUrl = content.track.artworkUrl,
                        trackId = content.track.id,
                        isLocalDeviceTrack = content.track.isLocalDeviceTrack,
                        streamUrl = content.track.streamUrl,
                    )
                    LoadedStudioAssets(
                        trackArtwork = art,
                        brandLogo = brandLogo,
                        isReady = true,
                    )
                }
                is ShareStudioContent.Insights -> coroutineScope {
                    // Insights Bento tiles draw 88px avatars & 96px track covers; 320px keeps >3x
                    // supersampling sharpness while cutting bitmap memory from ~34MB down to ~2.4MB.
                    val artistJobs = content.insights.topArtists.take(3).map { artist ->
                        async {
                            val bmp = artist.artworkUrl?.let {
                                ShareCardSharer.loadHighResArtworkBitmap(
                                    context = context,
                                    artworkUrl = it,
                                    targetEdgePx = 320,
                                )
                            }
                            artist.artistName to bmp
                        }
                    }
                    val trackJobs = content.insights.topTracks.take(3).map { affinity ->
                        async {
                            val bmp = ShareCardSharer.loadHighResArtworkBitmap(
                                context = context,
                                artworkUrl = affinity.track.artworkUrl,
                                trackId = affinity.track.id,
                                isLocalDeviceTrack = affinity.track.isLocalDeviceTrack,
                                streamUrl = affinity.track.streamUrl,
                                targetEdgePx = 320,
                            )
                            affinity.track.id to bmp
                        }
                    }
                    val artistsMap = artistJobs.awaitAll()
                        .mapNotNull { (k, v) -> v?.let { k to it } }
                        .toMap()
                    val tracksMap = trackJobs.awaitAll()
                        .mapNotNull { (k, v) -> v?.let { k to it } }
                        .toMap()
                    LoadedStudioAssets(
                        artistArtworks = artistsMap,
                        trackArtworks = tracksMap,
                        brandLogo = brandLogo,
                        isReady = true,
                    )
                }
            }
        }
        assets = loaded
    }

    // Re-render live 0.5x WYSIWYG preview on Dispatchers.Default (cancels stale renders on rapid taps).
    // Never eagerly recycle the previous previewBitmap or brandLogo — Android RenderThread may still
    // be reading them during frame swap or modal exit animation; NativeAllocationRegistry reclaims them safely.
    LaunchedEffect(renderContentKey, assets, activeTab, selectedPreset, aspectRatio, selectedLyricLines, accentArgb) {
        if (!assets.isReady) return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            renderStudioCard(
                content = content,
                activeTab = activeTab,
                selectedLyricLines = selectedLyricLines,
                preset = selectedPreset,
                aspectRatio = aspectRatio,
                accentArgb = accentArgb,
                assets = assets,
                renderScale = 0.5f,
            )
        }
        previewBitmap = rendered
    }

    val activeLyricLinesForRender = if (activeTab == ShareStudioTab.LYRIC) selectedLyricLines else emptyList()

    val accentInk = accentColor.bestContrastInk()
    val moodHaptics = rememberMoodHaptics()

    MoodModalBottomSheet(onDismiss = onDismiss, scrollable = false) { hideThen ->
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isLandscapeCompact = maxWidth >= 560.dp && maxHeight < 540.dp
            val boundedMaxHeight = if (maxHeight.value.isFinite() && maxHeight < 2000.dp) maxHeight else 700.dp
            val previewMaxHeight = if (isLandscapeCompact) {
                (boundedMaxHeight - 112.dp).coerceIn(160.dp, 280.dp)
            } else {
                (boundedMaxHeight * 0.42f).coerceIn(180.dp, 336.dp)
            }
            val pickerMaxHeight = (boundedMaxHeight - 140.dp).coerceIn(220.dp, 400.dp)

            val runNativeExport: (suspend (Bitmap) -> Unit) -> Unit = { exporter ->
                if (!isExporting) {
                    coroutineScope.launch {
                        isExporting = true
                        try {
                            val hdBitmap = withContext(Dispatchers.Default) {
                                renderStudioCard(
                                    content = content,
                                    activeTab = activeTab,
                                    selectedLyricLines = activeLyricLinesForRender,
                                    preset = selectedPreset,
                                    aspectRatio = aspectRatio,
                                    accentArgb = accentArgb,
                                    assets = assets,
                                    renderScale = 1.0f,
                                )
                            }
                            exporter(hdBitmap)
                        } catch (_: Throwable) {
                            onShowMessage("Gagal merender kartu HD")
                        } finally {
                            isExporting = false
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 1. Studio Top Bar (Mode Toggle / Title + Aspect Ratio + Close)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    when (content) {
                        is ShareStudioContent.TrackOrLyric -> {
                            if (selectableLines.isNotEmpty()) {
                                ModeTogglePills(
                                    activeTab = activeTab,
                                    accentColor = accentColor,
                                    onSelectTab = { tab ->
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        activeTab = tab
                                        if (tab == ShareStudioTab.LYRIC && selectedLyricLines.isEmpty()) {
                                            selectedLyricLines = defaultSeedLines(selectableLines, content.activeSelectableIndex)
                                            inlineSelectionState = seedSelectionState(
                                                selectableLines,
                                                selectedLyricLines,
                                                content.activeSelectableIndex,
                                            )
                                        }
                                        if (tab == ShareStudioTab.TRACK) {
                                            isEditingLyrics = false
                                        }
                                    },
                                )
                            } else {
                                Text(
                                    text = "Studio Bagikan",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        is ShareStudioContent.Insights -> {
                            Text(
                                text = "Studio Recap MOOD",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // Aspect Ratio Cycler Pill (9:16 -> 4:5 -> 1:1)
                        val ratioInteraction = remember { MutableInteractionSource() }
                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .pressScale(ratioInteraction)
                                .clip(RoundedCornerShape(50))
                                .clickable(
                                    interactionSource = ratioInteraction,
                                    indication = LocalIndication.current,
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    aspectRatio = aspectRatio.next()
                                },
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AspectRatio,
                                    contentDescription = "Ganti rasio kartu",
                                    tint = accentColor,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = aspectRatio.shortLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }

                        IconButton(
                            onClick = { hideThen {} },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Tutup Studio",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // 2. Center Stage: Either Inline Multi-Line Lyric Picker OR Responsive Preview + Controls
                AnimatedContent(
                    targetState = isEditingLyrics,
                    transitionSpec = {
                        fadeIn(tween(220)) togetherWith fadeOut(tween(150))
                    },
                    label = "ShareStudioViewport",
                ) { editing ->
                    if (editing && content is ShareStudioContent.TrackOrLyric) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            InlineLyricPickerStage(
                                lines = selectableLines,
                                selectionState = inlineSelectionState,
                                accentColor = accentColor,
                                maxStageHeight = pickerMaxHeight,
                                onToggleLine = { idx ->
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    inlineSelectionState = LyricSelectionPolicy.toggle(
                                        state = inlineSelectionState,
                                        index = idx,
                                        lines = selectableLines,
                                    )
                                },
                                onApply = {
                                    val chosen = LyricSelectionPolicy.selectedTexts(inlineSelectionState, selectableLines)
                                    if (chosen.isNotEmpty()) {
                                        selectedLyricLines = chosen
                                        activeTab = ShareStudioTab.LYRIC
                                    }
                                    isEditingLyrics = false
                                },
                                onCancel = { isEditingLyrics = false },
                            )
                            EndOfModalBottomSheet()
                        }
                    } else {
                        val previewFrame: @Composable (Modifier) -> Unit = { frameMod ->
                            val reducedMotion = LocalReducedMotion.current
                            val targetRatio = aspectRatio.widthPx.toFloat() / aspectRatio.heightPx.toFloat()
                            // MOT-014: smooth aspect-ratio spring morph between 9:16 Story and 1:1 Square
                            val animatedRatio by animateFloatAsState(
                                targetValue = targetRatio,
                                animationSpec = if (reducedMotion) {
                                    snap()
                                } else {
                                    spring(
                                        dampingRatio = 0.85f,
                                        stiffness = Spring.StiffnessMediumLow,
                                    )
                                },
                                label = "ShareCardAspectRatioMorph",
                            )
                            Box(
                                modifier = frameMod.heightIn(max = previewMaxHeight),
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .heightIn(max = previewMaxHeight)
                                        .aspectRatio(animatedRatio, matchHeightConstraintsFirst = true),
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shadowElevation = 10.dp,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
                                ) {
                                    val bmp = previewBitmap
                                    if (bmp != null && !bmp.isRecycled) {
                                        val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                                        Image(
                                            bitmap = imageBitmap,
                                            contentDescription = "Pratinjau Kartu MOOD HD",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CircularProgressIndicator(
                                                color = accentColor,
                                                modifier = Modifier.size(28.dp),
                                                strokeWidth = 2.5.dp,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        val controlsSection: @Composable (Modifier) -> Unit = { controlsMod ->
                            Column(
                                modifier = controlsMod,
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // Inline "Ubah Lirik (X/5 baris)" Pill when in LYRIC mode
                                if (content is ShareStudioContent.TrackOrLyric &&
                                    activeTab == ShareStudioTab.LYRIC &&
                                    selectableLines.isNotEmpty()
                                ) {
                                    val editInteraction = remember { MutableInteractionSource() }
                                    Surface(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .pressScale(editInteraction)
                                            .clip(RoundedCornerShape(50))
                                            .clickable(
                                                interactionSource = editInteraction,
                                                indication = LocalIndication.current,
                                            ) {
                                                inlineSelectionState = seedSelectionState(
                                                    lines = selectableLines,
                                                    selectedTexts = selectedLyricLines,
                                                    fallbackIndex = content.activeSelectableIndex,
                                                )
                                                isEditingLyrics = true
                                            },
                                        color = accentColor.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.EditNote,
                                                contentDescription = null,
                                                tint = accentColor,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "Ubah Lirik (${selectedLyricLines.size}/5 baris)",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }

                                // 3. 5 Editorial Preset Selector Strip
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ShareCardThemePreset.entries.forEach { preset ->
                                        PresetChip(
                                            preset = preset,
                                            selected = preset == selectedPreset,
                                            accentColor = accentColor,
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                selectedPreset = preset
                                            },
                                        )
                                    }
                                }

                                // 4. Export Action Row (Lossless 1080px PNG)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Button(
                                        enabled = !isExporting && assets.isReady,
                                        onClick = {
                                            val prefix = filePrefixFor(content, activeTab)
                                            val shareText = shareCaptionFor(content, activeLyricLinesForRender)
                                            runNativeExport { hdBitmap ->
                                                ShareCardSharer.shareBitmapCard(
                                                    context = context,
                                                    bitmap = hdBitmap,
                                                    filePrefix = prefix,
                                                    shareText = shareText,
                                                ).onSuccess {
                                                    hideThen {}
                                                }.onFailure {
                                                    onShowMessage("Gagal membuka menu bagikan")
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = accentColor,
                                            contentColor = accentInk,
                                        ),
                                    ) {
                                        if (isExporting) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = accentInk,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.Share,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "Bagikan HD",
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }

                                    if (isInstagramInstalled) {
                                        OutlinedButton(
                                            enabled = !isExporting && assets.isReady,
                                            onClick = {
                                                val prefix = filePrefixFor(content, activeTab)
                                                val (topHex, bottomHex) = ShareCardRenderer.backdropHexColors(selectedPreset, accentArgb)
                                                runNativeExport { hdBitmap ->
                                                    ShareCardSharer.shareToInstagramStory(
                                                        context = context,
                                                        bitmap = hdBitmap,
                                                        filePrefix = prefix,
                                                        topHexColor = topHex,
                                                        bottomHexColor = bottomHex,
                                                    ).onSuccess {
                                                        hideThen {}
                                                    }.onFailure {
                                                        onShowMessage("Gagal membuka Instagram Story")
                                                    }
                                                }
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                            shape = RoundedCornerShape(14.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp),
                                            border = BorderStroke(1.2.dp, lerp(accentColor, Color.White, 0.40f).copy(alpha = 0.65f)),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
                                                contentColor = MaterialTheme.colorScheme.onSurface,
                                                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f),
                                                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                            ),
                                        ) {
                                            Icon(
                                                imageVector = InstagramGlyphIcon,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "IG Story",
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }

                                // Secondary utility row: Simpan Galeri, Salin Teks/Lirik, Bagikan Tautan
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    UtilityActionPill(
                                        icon = Icons.Rounded.Download,
                                        label = "Simpan",
                                        enabled = !isExporting && assets.isReady,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val prefix = filePrefixFor(content, activeTab)
                                            runNativeExport { hdBitmap ->
                                                ShareCardSharer.saveCardToGallery(
                                                    context = context,
                                                    bitmap = hdBitmap,
                                                    filePrefix = prefix,
                                                ).onSuccess { msg ->
                                                    moodHaptics.confirm()
                                                    onShowMessage(msg)
                                                }.onFailure {
                                                    moodHaptics.reject()
                                                    onShowMessage("Gagal menyimpan kartu ke galeri")
                                                }
                                            }
                                        },
                                    )
                                    UtilityActionPill(
                                        icon = Icons.Rounded.ContentCopy,
                                        label = if (activeLyricLinesForRender.isNotEmpty()) "Salin Lirik" else "Salin Teks",
                                        enabled = true,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val textToCopy = copyTextFor(content, activeLyricLinesForRender)
                                            copyToClipboard(context, textToCopy)
                                            moodHaptics.confirm()
                                            onShowMessage(
                                                if (activeLyricLinesForRender.isNotEmpty()) "Lirik disalin" else "Info disalin",
                                            )
                                        },
                                    )
                                    if (content is ShareStudioContent.TrackOrLyric && content.onShareTextLink != null) {
                                        UtilityActionPill(
                                            icon = Icons.Rounded.Link,
                                            label = if (content.track.isLocalDeviceTrack) "Teks" else "Tautan",
                                            enabled = true,
                                            modifier = Modifier.weight(1f),
                                            onClick = { hideThen { content.onShareTextLink.invoke() } },
                                        )
                                    }
                                }

                                EndOfModalBottomSheet()
                            }
                        }

                        if (isLandscapeCompact) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                previewFrame(Modifier.weight(0.45f))
                                controlsSection(
                                    Modifier
                                        .weight(0.55f)
                                        .verticalScroll(rememberScrollState()),
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                previewFrame(Modifier.fillMaxWidth())
                                controlsSection(Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeTogglePills(
    activeTab: ShareStudioTab,
    accentColor: Color,
    onSelectTab: (ShareStudioTab) -> Unit,
) {
    val activeInk = accentColor.bestContrastInk()
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .selectableGroup()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ShareStudioTab.entries.forEach { tab ->
                val selected = tab == activeTab
                val bg by animateColorAsState(
                    targetValue = if (selected) accentColor else Color.Transparent,
                    label = "studioTabBg",
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) activeInk else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "studioTabFg",
                )
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(50))
                        .background(bg)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelectTab(tab) },
                        )
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = fg,
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetChip(
    preset: ShareCardThemePreset,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
) {
    val swatchColor = when (preset) {
        ShareCardThemePreset.AURA_GLASS -> accentColor
        ShareCardThemePreset.EDITORIAL -> Color(0xFFD6C7A9)
        ShareCardThemePreset.VINYL -> Color(0xFF3A3F4B)
        ShareCardThemePreset.CHROMA_BLOCK -> accentColor.copy(alpha = 0.9f)
        ShareCardThemePreset.MIDNIGHT_MINIMAL -> Color(0xFF000000)
    }
    val chipInteraction = remember { MutableInteractionSource() }
    Surface(
        modifier = Modifier
            .pressScale(chipInteraction)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = chipInteraction,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) accentColor.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accentColor else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(swatchColor),
            )
            Text(
                text = preset.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UtilityActionPill(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.72f else 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun InlineLyricPickerStage(
    lines: List<SelectableLyricLine>,
    selectionState: LyricSelectionState,
    accentColor: Color,
    maxStageHeight: Dp,
    onToggleLine: (Int) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
) {
    val accentInk = accentColor.bestContrastInk()
    val moodHaptics = rememberMoodHaptics()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 220.dp, max = maxStageHeight),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = selectionState.limitFeedback
                ?: "Ketuk 1–5 baris berurutan untuk kartu lirik (${selectionState.selectedCount}/${LyricSelectionPolicy.MAX_LINES})",
            style = MaterialTheme.typography.labelMedium,
            color = if (selectionState.limitFeedback != null) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )

        Surface(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    items = lines,
                    key = { idx, line -> "${idx}_${line.text.hashCode()}" },
                    contentType = { _, _ -> "lyric_picker_line" },
                ) { index, line ->
                    val isSelected = index in selectionState.selectedIndices
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) accentColor.copy(alpha = 0.22f) else Color.Transparent)
                            .toggleable(
                                value = isSelected,
                                role = Role.Checkbox,
                                onValueChange = { onToggleLine(index) },
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) accentColor else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = accentInk,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                        Text(
                            text = line.text,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (line.isStanzaBreakAfter) {
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Batal")
            }
            Button(
                enabled = selectionState.selectedCount > 0,
                onClick = onApply,
                modifier = Modifier
                    .weight(1.4f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = accentInk,
                ),
            ) {
                Text(
                    text = "Terapkan (${selectionState.selectedCount})",
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

private fun renderStudioCard(
    content: ShareStudioContent,
    activeTab: ShareStudioTab,
    selectedLyricLines: List<String>,
    preset: ShareCardThemePreset,
    aspectRatio: ShareCardAspectRatio,
    accentArgb: Int,
    assets: LoadedStudioAssets,
    renderScale: Float,
): Bitmap = when (content) {
    is ShareStudioContent.TrackOrLyric -> ShareCardRenderer.renderTrackOrLyricCard(
        track = content.track,
        lyricLines = if (activeTab == ShareStudioTab.LYRIC) selectedLyricLines else emptyList(),
        preset = preset,
        aspectRatio = aspectRatio,
        accentColorArgb = accentArgb,
        artworkBitmap = assets.trackArtwork,
        brandLogoBitmap = assets.brandLogo,
        positionMs = content.positionMs,
        durationMs = content.durationMs,
        isPlaying = content.isPlaying,
        renderScale = renderScale,
    )
    is ShareStudioContent.Insights -> ShareCardRenderer.renderInsightsStudioCard(
        insights = content.insights,
        userDisplayName = content.userDisplayName,
        preset = preset,
        aspectRatio = aspectRatio,
        accentColorArgb = accentArgb,
        artistArtworks = assets.artistArtworks,
        trackArtworks = assets.trackArtworks,
        brandLogoBitmap = assets.brandLogo,
        renderScale = renderScale,
    )
}

private fun defaultSeedLines(
    lines: List<SelectableLyricLine>,
    activeIndex: Int,
): List<String> {
    if (lines.isEmpty()) return emptyList()
    val start = activeIndex.coerceIn(0, lines.lastIndex)
    val end = (start + 1).coerceAtMost(lines.lastIndex)
    val twoLines = (start..end).map { lines[it].text }
    return if (twoLines.sumOf { it.length } <= LyricSelectionPolicy.MAX_CHARS) {
        twoLines
    } else {
        listOf(lines[start].text)
    }
}

private fun seedSelectionState(
    lines: List<SelectableLyricLine>,
    selectedTexts: List<String>,
    fallbackIndex: Int,
): LyricSelectionState {
    if (lines.isEmpty()) return LyricSelectionState(isActive = false)
    if (selectedTexts.isEmpty()) {
        return LyricSelectionPolicy.startWith(fallbackIndex.coerceIn(0, lines.lastIndex), lines)
    }
    val firstTarget = selectedTexts.first()
    val startIdx = lines.indexOfFirst { it.text == firstTarget }.takeIf { it >= 0 }
        ?: fallbackIndex.coerceIn(0, lines.lastIndex)
    val endIdx = (startIdx + selectedTexts.size - 1).coerceAtMost(lines.lastIndex)
    return LyricSelectionState(
        isActive = true,
        selectedIndices = (startIdx..endIdx).toSet(),
    )
}

private fun filePrefixFor(content: ShareStudioContent, tab: ShareStudioTab): String = when (content) {
    is ShareStudioContent.TrackOrLyric -> if (tab == ShareStudioTab.LYRIC) {
        "lyric_${content.track.id}"
    } else {
        "track_${content.track.id}"
    }
    is ShareStudioContent.Insights -> "mood_recap"
}

private fun shareCaptionFor(content: ShareStudioContent, lyricLines: List<String>): String = when (content) {
    is ShareStudioContent.TrackOrLyric -> {
        if (lyricLines.isNotEmpty()) {
            val quote = lyricLines.joinToString("\n")
            "“$quote”\n- ${content.track.title} · ${content.track.artistName}\n${TrackShareHelper.formatShareText(content.track)}"
        } else {
            TrackShareHelper.formatShareText(content.track)
        }
    }
    is ShareStudioContent.Insights -> {
        "MOOD Listening Recap: ${content.insights.formattedMinutesText()} · ${content.insights.totalTracksPlayed} lagu diputar!"
    }
}

private fun copyTextFor(content: ShareStudioContent, lyricLines: List<String>): String = when (content) {
    is ShareStudioContent.TrackOrLyric -> {
        if (lyricLines.isNotEmpty()) {
            "${lyricLines.joinToString("\n")}\n\n- ${content.track.title} (${content.track.artistName})"
        } else {
            TrackShareHelper.formatShareText(content.track)
        }
    }
    is ShareStudioContent.Insights -> {
        val topArtist = content.insights.topArtists.firstOrNull()?.artistName?.let { " · Top Artis: $it" }.orEmpty()
        "MOOD Recap: ${content.insights.formattedMinutesText()}, ${content.insights.totalTracksPlayed} pemutaran$topArtist"
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("MOOD Share", text))
}

private val InstagramGlyphIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "InstagramGlyph",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        // Rounded square camera frame (outer stroke sits within the 20×20 live area)
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(8f, 3f)
            horizontalLineTo(16f)
            arcTo(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 21f, y1 = 8f)
            verticalLineTo(16f)
            arcTo(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 16f, y1 = 21f)
            horizontalLineTo(8f)
            arcTo(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 3f, y1 = 16f)
            verticalLineTo(8f)
            arcTo(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 8f, y1 = 3f)
            close()
        }
        // Centered camera lens circle (cx = 12, cy = 12, r = 4)
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(16f, 12f)
            arcTo(4f, 4f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 8f, y1 = 12f)
            arcTo(4f, 4f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 16f, y1 = 12f)
            close()
        }
        // Top-right filled flash dot (cx = 17.5, cy = 6.5, r = 1.25)
        path(
            fill = SolidColor(Color.White),
        ) {
            moveTo(18.75f, 6.5f)
            arcTo(1.25f, 1.25f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 16.25f, y1 = 6.5f)
            arcTo(1.25f, 1.25f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 18.75f, y1 = 6.5f)
            close()
        }
    }.build()
}
