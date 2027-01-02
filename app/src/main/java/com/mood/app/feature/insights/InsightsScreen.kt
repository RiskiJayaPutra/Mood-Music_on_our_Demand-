package com.mood.app.feature.insights

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.GraphicEq
import com.mood.app.ui.components.MoodFilterChip
import com.mood.app.ui.components.MoodLinearProgressBar
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.domain.model.Track
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.InsightsPeriod
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeBucketShare
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.MoodSkeletonBlock
import com.mood.app.ui.components.ProvideMoodShimmerClock
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.theme.LocalWindowWidthClass
import com.mood.app.ui.components.share.ShareStudioContent
import com.mood.app.ui.components.share.ShareStudioSheet
import kotlin.math.roundToInt

/** Personal MOOD listening recap showing listening minutes, peak hours, top artists, and top tracks. */
@Composable
fun InsightsScreen(
    onBack: () -> Unit,
    onOpenArtistSearch: () -> Unit,
    onOpenArtistDetail: ((artistName: String, channelId: String?) -> Unit)? = null,
    onShowMessage: (String) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: InsightsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    InsightsScreenContent(
        uiState = uiState,
        onBack = onBack,
        onSelectPeriod = viewModel::selectPeriod,
        onRetry = viewModel::retry,
        onPlayTopTrack = viewModel::playTopTrack,
        onArtistClick = { artistName ->
            if (onOpenArtistDetail != null) {
                onOpenArtistDetail(artistName, null)
            } else {
                viewModel.openArtistSearch(artistName)
                onOpenArtistSearch()
            }
        },
        onShowMessage = onShowMessage,
        contentPadding = contentPadding,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreenContent(
    uiState: InsightsUiState,
    onBack: () -> Unit = {},
    onSelectPeriod: (InsightsPeriod) -> Unit = {},
    onRetry: () -> Unit = {},
    onPlayTopTrack: (Track) -> Unit = {},
    onArtistClick: (artistName: String) -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    modifier: Modifier = Modifier,
) {
    val insights = uiState.insights
    val primaryAccent = MaterialTheme.colorScheme.primary
    var showShareStudio by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(top = contentPadding.calculateTopPadding()),
            windowInsets = WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.insights_back_cd),
                    )
                }
            },
            title = {
                Text(
                    text = stringResource(R.string.insights_title),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            actions = {
                if (!uiState.isLoading && insights.totalTracksPlayed > 0) {
                    IconButton(onClick = { showShareStudio = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = stringResource(R.string.insights_share_recap_cd),
                        )
                    }
                }
            },
        )

        if (!uiState.isLoading) {
            InsightsPeriodSelectorRow(
                selectedPeriod = uiState.selectedPeriod,
                onSelectPeriod = onSelectPeriod,
            )
        }

        if (uiState.isLoading) {
            InsightsSkeleton(contentPadding = contentPadding)
        } else if (uiState.errorMessage != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = contentPadding.calculateBottomPadding()),
                contentAlignment = Alignment.Center,
            ) {
                MoodErrorState(
                    message = uiState.errorMessage.orEmpty(),
                    onRetry = onRetry,
                )
            }
        } else if (insights.totalTracksPlayed == 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = contentPadding.calculateBottomPadding()),
                contentAlignment = Alignment.Center,
            ) {
                MoodEmptyState(
                    title = stringResource(R.string.insights_empty_title),
                    subtitle = if (uiState.selectedPeriod == InsightsPeriod.ALL_TIME) {
                        stringResource(R.string.insights_empty_subtitle_all_time)
                    } else {
                        stringResource(
                            R.string.insights_empty_subtitle_period,
                            uiState.selectedPeriod.label.lowercase(),
                        )
                    },
                    icon = Icons.Rounded.BarChart,
                )
            }
        } else {
            val widthClass = LocalWindowWidthClass.current
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    modifier = Modifier
                        .then(
                            if (widthClass.isWide) Modifier.widthIn(max = 780.dp) else Modifier,
                        )
                        .fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = contentPadding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    item(key = "mood-wrapped-hero") {
                        MoodWrappedHeroCard(
                            displayName = uiState.userDisplayName,
                            insights = insights,
                            artistAvatarUrls = uiState.artistAvatarUrls,
                            onShareWrapped = { showShareStudio = true },
                        )
                    }

                    item(key = "insights-hero") {
                        InsightsSummaryCard(
                            displayName = uiState.userDisplayName,
                            insights = insights,
                        )
                    }

                    if (insights.timeDistribution.any { it.trackCount > 0 }) {
                        item(key = "insights-time-distribution") {
                            TimeDistributionCard(shares = insights.timeDistribution)
                        }
                    }

                    if (insights.topArtists.isNotEmpty()) {
                        item(key = "insights-top-artists-header") {
                            Text(
                                text = stringResource(R.string.insights_top_artists_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        itemsIndexed(
                            items = insights.topArtists,
                            key = { index, artist -> "artist_${index}_${artist.artistName}" },
                            contentType = { _, _ -> "top_artist" },
                        ) { index, artist ->
                            TopArtistInsightRow(
                                rank = index + 1,
                                artist = artist,
                                avatarUrl = uiState.artistAvatarUrls[artist.artistName],
                                onClick = { onArtistClick(artist.artistName) },
                            )
                        }
                    }

                    if (insights.topTracks.isNotEmpty()) {
                        item(key = "insights-top-tracks-header") {
                            Text(
                                text = stringResource(R.string.insights_top_tracks_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        itemsIndexed(
                            items = insights.topTracks,
                            key = { _, affinity -> "top_track_${affinity.track.id}" },
                            contentType = { _, _ -> "top_track" },
                        ) { index, affinity ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onPlayTopTrack(affinity.track) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.width(24.dp),
                                    )
                                    TrackArtwork(
                                        artworkUrl = affinity.track.artworkUrl,
                                        contentDescription = stringResource(
                                            R.string.insights_track_artwork_cd,
                                            affinity.track.title,
                                        ),
                                        fallbackTitle = affinity.track.title,
                                        sizeDp = 48,
                                        cornerDp = 8,
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = affinity.track.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.insights_top_track_subtitle,
                                                affinity.track.artistName,
                                                affinity.positivePlayCount,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(
                                            R.string.insights_play_track_cd,
                                            affinity.track.title,
                                        ),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showShareStudio && insights.totalTracksPlayed > 0) {
        ShareStudioSheet(
            content = ShareStudioContent.Insights(
                insights = insights,
                userDisplayName = uiState.userDisplayName,
            ),
            accentColor = primaryAccent,
            onShowMessage = onShowMessage,
            onDismiss = { showShareStudio = false },
        )
    }
}

private val INSIGHTS_PERIOD_CHIPS = listOf(
    InsightsPeriod.ALL_TIME,
    InsightsPeriod.THIS_MONTH,
    InsightsPeriod.LAST_3_MONTHS,
    InsightsPeriod.THIS_YEAR,
)

@Composable
private fun InsightsPeriodSelectorRow(
    selectedPeriod: InsightsPeriod,
    onSelectPeriod: (InsightsPeriod) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        INSIGHTS_PERIOD_CHIPS.forEach { period ->
            MoodFilterChip(
                selected = period == selectedPeriod,
                onClick = { onSelectPeriod(period) },
                label = period.label,
                useFilledSelection = true,
            )
        }
    }
}

@Composable
private fun MoodWrappedHeroCard(
    displayName: String?,
    insights: ListeningInsights,
    artistAvatarUrls: Map<String, String>,
    onShareWrapped: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val topArtist = insights.topArtists.firstOrNull()
    val heroGradient = remember(cs.primary, cs.surfaceVariant, cs.surface) {
        Brush.linearGradient(
            colors = listOf(
                cs.primary.copy(alpha = 0.30f),
                cs.surfaceVariant.copy(alpha = 0.85f),
                cs.surface,
            ),
        )
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cs.surface,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.38f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(heroGradient)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = cs.primary.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.34f)),
            ) {
                Text(
                    text = stringResource(R.string.insights_wrapped_badge, insights.period.badgeLabel),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    ),
                    color = cs.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ArtistAvatar(
                    artistName = topArtist?.artistName ?: displayName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.app_name),
                    avatarUrl = topArtist?.let { artistAvatarUrls[it.artistName] },
                    secondaryFallbackUrl = topArtist?.artworkUrl?.takeIf { it.isNotBlank() },
                    size = 64.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (topArtist != null) R.string.insights_top_artist_label else R.string.insights_wrapped_fallback_label,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = topArtist?.artistName ?: displayName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.insights_default_listener_name),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.insights_wrapped_stats_summary,
                            insights.formattedDurationSummary(),
                            insights.totalPositivePlays,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (insights.dominantVibeLabel.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = insights.dominantVibeLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Button(
                onClick = onShareWrapped,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.primary,
                    contentColor = cs.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.insights_share_wrapped_action),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                )
            }
        }
    }
}

@Composable
private fun InsightsSkeleton(contentPadding: PaddingValues) {
    ProvideMoodShimmerClock {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            MoodSkeletonBlock(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp),
            )
            MoodSkeletonBlock(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp),
            )
            repeat(3) {
                MoodSkeletonBlock(
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp),
                )
            }
        }
    }
}

@Composable
private fun InsightsSummaryCard(
    displayName: String?,
    insights: ListeningInsights,
) {
    val cs = MaterialTheme.colorScheme
    // Calm utility metrics strip below the single MoodWrappedHeroCard (avoids competing twin hero gradients).
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (displayName.isNullOrBlank()) {
                    stringResource(R.string.insights_activity_summary_default)
                } else {
                    stringResource(R.string.insights_activity_summary_named, displayName.trim())
                },
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                InsightMetricColumn(
                    value = insights.formattedMinutesValue(),
                    label = stringResource(R.string.insights_metric_listening_minutes),
                )
                InsightMetricColumn(
                    value = "${insights.totalTracksPlayed}",
                    label = stringResource(R.string.insights_metric_unique_tracks),
                )
                InsightMetricColumn(
                    value = "${insights.totalPositivePlays}",
                    label = stringResource(R.string.insights_metric_full_plays),
                )
            }

            insights.peakBucket?.let { peak ->
                Text(
                    text = stringResource(R.string.insights_favorite_listening_time, peak.title),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InsightMetricColumn(value: String, label: String) {
    Column {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TimeDistributionCard(shares: List<TimeBucketShare>) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.insights_time_distribution_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            shares.forEach { entry ->
                val pct = (entry.shareFraction * 100f).roundToInt()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = entry.bucket.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.insights_percentage_format, pct),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    MoodLinearProgressBar(
                        progress = { entry.shareFraction.coerceIn(0f, 1f) },
                        height = 6.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun TopArtistInsightRow(
    rank: Int,
    artist: ArtistInsight,
    avatarUrl: String?,
    onClick: () -> Unit,
) {
    val pct = (artist.shareFraction * 100f).roundToInt()
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ArtistAvatar(
                artistName = artist.artistName,
                avatarUrl = avatarUrl,
                secondaryFallbackUrl = artist.artworkUrl?.takeIf { it.isNotBlank() },
                size = 44.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.insights_artist_rank_name, rank, artist.artistName),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.insights_artist_share_plays, pct, artist.positivePlayCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                MoodLinearProgressBar(
                    progress = { artist.shareFraction.coerceIn(0f, 1f) },
                    height = 5.dp,
                )
            }
        }
    }
}
