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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.InsightsPeriod
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeBucketShare
import com.mood.app.ui.components.ArtistAvatar
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.MoodErrorState
import com.mood.app.ui.components.TrackArtwork
import com.mood.app.ui.components.share.ShareStudioContent
import com.mood.app.ui.components.share.ShareStudioSheet
import kotlin.math.roundToInt

/** Personal MOOD listening recap showing listening minutes, peak hours, top artists, and top tracks. */
@OptIn(ExperimentalMaterial3Api::class)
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
    val insights = uiState.insights
    val primaryAccent = MaterialTheme.colorScheme.primary
    var showShareStudio by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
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
                        contentDescription = "Kembali",
                    )
                }
            },
            title = {
                Text(
                    text = "MOOD Insights",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            actions = {
                if (!uiState.isLoading && insights.totalTracksPlayed > 0) {
                    IconButton(onClick = { showShareStudio = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Bagikan Kartu Recap MOOD",
                        )
                    }
                }
            },
        )

        if (!uiState.isLoading) {
            InsightsPeriodSelectorRow(
                selectedPeriod = uiState.selectedPeriod,
                onSelectPeriod = viewModel::selectPeriod,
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
                    onRetry = viewModel::retry,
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
                    title = "Belum ada statistik dengar",
                    subtitle = if (uiState.selectedPeriod == InsightsPeriod.ALL_TIME) {
                        "Putar lagu favoritmu beberapa kali untuk melihat recap personal MOOD."
                    } else {
                        "Belum ada lagu diputar pada periode ${uiState.selectedPeriod.label.lowercase()}. Pilih rentang waktu lain untuk melihat Wrapped-mu."
                    },
                    icon = Icons.Rounded.BarChart,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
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
                            text = "Top Artis Kamu",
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
                            onClick = {
                                if (onOpenArtistDetail != null) {
                                    onOpenArtistDetail(artist.artistName, null)
                                } else {
                                    viewModel.openArtistSearch(artist.artistName)
                                    onOpenArtistSearch()
                                }
                            },
                        )
                    }
                }

                if (insights.topTracks.isNotEmpty()) {
                    item(key = "insights-top-tracks-header") {
                        Text(
                            text = "Lagu Paling Sering Diputar",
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
                                .clickable { viewModel.playTopTrack(affinity.track) },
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
                                    contentDescription = "Sampul ${affinity.track.title}",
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
                                        text = "${affinity.track.artistName} • ${affinity.positivePlayCount}x diputar",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Putar ${affinity.track.title}",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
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
    val cs = MaterialTheme.colorScheme
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(
            items = INSIGHTS_PERIOD_CHIPS,
            key = { it.name },
        ) { period ->
            val isSelected = period == selectedPeriod
            FilterChip(
                selected = isSelected,
                onClick = { onSelectPeriod(period) },
                shape = CircleShape,
                label = {
                    Text(
                        text = period.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color.Transparent,
                    selectedContainerColor = cs.primary,
                    labelColor = cs.onSurfaceVariant,
                    selectedLabelColor = cs.onPrimary,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = cs.outline.copy(alpha = 0.6f),
                    selectedBorderColor = Color.Transparent,
                ),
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
                    text = "MOOD WRAPPED • ${insights.period.badgeLabel}",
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
                    artistName = topArtist?.artistName ?: displayName?.takeIf { it.isNotBlank() } ?: "MOOD",
                    avatarUrl = topArtist?.let { artistAvatarUrls[it.artistName] },
                    secondaryFallbackUrl = topArtist?.artworkUrl?.takeIf { it.isNotBlank() },
                    size = 64.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (topArtist != null) "Artis #1 Kamu" else "Wrapped Kamu",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = topArtist?.artistName ?: displayName?.takeIf { it.isNotBlank() } ?: "MOOD Listener",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${insights.formattedDurationSummary()} • ${insights.totalPositivePlays}x diputar",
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
                                imageVector = Icons.Rounded.AutoAwesome,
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
                    text = "Bagikan Wrapped",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                )
            }
        }
    }
}

@Composable
private fun InsightsSkeleton(contentPadding: PaddingValues) {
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
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp),
        ) {}
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp),
        ) {}
        repeat(3) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
            ) {}
        }
    }
}

@Composable
private fun InsightsSummaryCard(
    displayName: String?,
    insights: ListeningInsights,
) {
    val accent = MaterialTheme.colorScheme.primary
    val surfaceColor = MaterialTheme.colorScheme.surface
    val heroGradient = remember(accent, surfaceColor) {
        Brush.verticalGradient(
            colors = listOf(
                accent.copy(alpha = 0.24f),
                surfaceColor,
            ),
        )
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = surfaceColor,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.34f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(heroGradient)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (displayName.isNullOrBlank()) "Recap Pribadi" else "Recap ${displayName.trim()}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                InsightMetricColumn(
                    value = insights.formattedMinutesValue(),
                    label = "Menit Dengar",
                )
                InsightMetricColumn(
                    value = "${insights.totalTracksPlayed}",
                    label = "Lagu Unik",
                )
                InsightMetricColumn(
                    value = "${insights.totalPositivePlays}",
                    label = "Putar Penuh",
                )
            }

            insights.peakBucket?.let { peak ->
                Text(
                    text = "Waktu dengar favorit: ${peak.title}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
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
                text = "Distribusi Waktu Dengar",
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
                            text = "$pct%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { entry.shareFraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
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
                        text = "$rank. ${artist.artistName}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "$pct% (${artist.positivePlayCount}x)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { artist.shareFraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
        }
    }
}
