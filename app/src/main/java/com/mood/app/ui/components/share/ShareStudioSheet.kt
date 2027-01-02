package com.mood.app.ui.components.share

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mood.app.R
import com.mood.app.domain.lyrics.LyricSelectionPolicy
import com.mood.app.domain.lyrics.SelectableLyricLine
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.ui.components.EndOfModalBottomSheet
import com.mood.app.ui.components.MoodModalBottomSheet
import com.mood.app.ui.components.ShareCardRenderer
import com.mood.app.ui.components.ShareCardSharer
import com.mood.app.ui.motion.rememberMoodHaptics
import com.mood.app.ui.theme.bestContrastInk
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

/**
 * Interactive WYSIWYG Ultra-HD Share Studio modal for MOOD v4.0:
 * - Live off-main preview (`0.5x` scale) across 5 editorial presets x 3 native aspect ratios
 * - Built-in Multi-Line Lyric Picker (`1..5` lines) when customizing lyric cards
 * - Native `1080x1920` / `1080x1350` / `1080x1080` lossless PNG export to Sharesheet, Instagram Story,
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

    DisposableEffect(Unit) {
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
    // Never eagerly recycle the previous previewBitmap or brandLogo - Android RenderThread may still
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
    val msgRenderHdFailed = stringResource(R.string.cmp_share_error_render_hd)
    val msgOpenShareFailed = stringResource(R.string.cmp_share_error_open_sheet)
    val msgOpenIgFailed = stringResource(R.string.cmp_share_error_open_ig)
    val msgSaveGalleryFailed = stringResource(R.string.cmp_share_error_save_gallery)
    val msgLyricsCopied = stringResource(R.string.cmp_share_lyrics_copied)
    val msgInfoCopied = stringResource(R.string.cmp_share_info_copied)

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
                            onShowMessage(msgRenderHdFailed)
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
                ShareStudioTopBar(
                    content = content,
                    selectableLines = selectableLines,
                    activeTab = activeTab,
                    aspectRatio = aspectRatio,
                    accentColor = accentColor,
                    onSelectTab = { tab ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeTab = tab
                        if (content is ShareStudioContent.TrackOrLyric &&
                            tab == ShareStudioTab.LYRIC &&
                            selectedLyricLines.isEmpty()
                        ) {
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
                    onCycleAspectRatio = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        aspectRatio = aspectRatio.next()
                    },
                    onClose = { hideThen {} },
                )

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
                        val renderControls: @Composable (Modifier) -> Unit = { controlsMod ->
                            ShareStudioExportControls(
                                content = content,
                                activeTab = activeTab,
                                selectableLines = selectableLines,
                                selectedLyricLines = selectedLyricLines,
                                activeLyricLinesForRender = activeLyricLinesForRender,
                                selectedPreset = selectedPreset,
                                accentColor = accentColor,
                                accentInk = accentInk,
                                isExporting = isExporting,
                                assetsReady = assets.isReady,
                                isInstagramInstalled = isInstagramInstalled,
                                onEditLyricsClick = {
                                    if (content is ShareStudioContent.TrackOrLyric) {
                                        inlineSelectionState = seedSelectionState(
                                            lines = selectableLines,
                                            selectedTexts = selectedLyricLines,
                                            fallbackIndex = content.activeSelectableIndex,
                                        )
                                        isEditingLyrics = true
                                    }
                                },
                                onSelectPreset = { preset ->
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedPreset = preset
                                },
                                onShareHdClick = {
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
                                            onShowMessage(msgOpenShareFailed)
                                        }
                                    }
                                },
                                onShareInstagramStoryClick = {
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
                                            onShowMessage(msgOpenIgFailed)
                                        }
                                    }
                                },
                                onSaveToGalleryClick = {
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
                                            onShowMessage(msgSaveGalleryFailed)
                                        }
                                    }
                                },
                                onCopyTextClick = {
                                    val textToCopy = copyTextFor(content, activeLyricLinesForRender)
                                    copyToClipboard(context, textToCopy)
                                    moodHaptics.confirm()
                                    onShowMessage(
                                        if (activeLyricLinesForRender.isNotEmpty()) msgLyricsCopied else msgInfoCopied,
                                    )
                                },
                                onShareTextLinkClick = (content as? ShareStudioContent.TrackOrLyric)
                                    ?.onShareTextLink
                                    ?.let { shareLink -> { hideThen { shareLink.invoke() } } },
                                modifier = controlsMod,
                            )
                        }

                        if (isLandscapeCompact) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                ShareStudioPreviewFrame(
                                    previewBitmap = previewBitmap,
                                    aspectRatio = aspectRatio,
                                    accentColor = accentColor,
                                    previewMaxHeight = previewMaxHeight,
                                    modifier = Modifier.weight(0.45f),
                                )
                                renderControls(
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
                                ShareStudioPreviewFrame(
                                    previewBitmap = previewBitmap,
                                    aspectRatio = aspectRatio,
                                    accentColor = accentColor,
                                    previewMaxHeight = previewMaxHeight,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                renderControls(Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}
