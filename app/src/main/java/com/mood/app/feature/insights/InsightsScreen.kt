package com.mood.app.feature.insights

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.recommendation.ArtistInsight
import com.mood.app.domain.recommendation.ListeningInsights
import com.mood.app.domain.recommendation.TimeBucketShare
import com.mood.app.ui.components.MoodEmptyState
import com.mood.app.ui.components.ShareCardRenderer
import com.mood.app.ui.components.ShareCardSharer
import com.mood.app.ui.components.TrackArtwork
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Personal MOOD listening recap showing listening minutes, peak hours, top artists, and top tracks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen(
    onBack: () -> Unit,
    onOpenArtistSearch: () -> Unit,
    onShowMessage: (String) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: InsightsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val insights = uiState.insights
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val primaryAccentArgb = MaterialTheme.colorScheme.primary.toArgb()
    var isSharingCard by remember { mutableStateOf(false) }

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
                    IconButton(
                        enabled = !isSharingCard,
                        onClick = {
                            if (isSharingCard) return@IconButton
                            coroutineScope.launch {
                                isSharingCard = true
                                try {
                                    val bitmap = withContext(Dispatchers.Default) {
                                        val logo = ShareCardSharer.loadBrandLogoBitmap(context)
                                        try {
                                            ShareCardRenderer.renderInsightsCard(
                                                insights = insights,
                                                accentColorArgb = primaryAccentArgb,
                                                brandLogoBitmap = logo,
                                            )
                                        } finally {
                                            if (logo != null && !logo.isRecycled) logo.recycle()
                                        }
                                    }
                                    ShareCardSharer.shareBitmapCard(
                                        context = context,
                                        bitmap = bitmap,
                                        filePrefix = "mood_recap",
                                        shareText = "MOOD Listening Recap: ${insights.formattedMinutesText()} · ${insights.totalTracksPlayed} lagu diputar!",
                                    ).onFailure {
                                        onShowMessage("Gagal membagikan kartu recap")
                                    }
                                } catch (_: Throwable) {
                                    onShowMessage("Gagal membuat kartu recap")
                                } finally {
                                    isSharingCard = false
                                }
                            }
                        },
                    ) {
                        if (isSharingCard) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "Bagikan Kartu Recap MOOD",
                            )
                        }
                    }
                }
            },
        )

        if (uiState.isLoading) {
            InsightsSkeleton(contentPadding = contentPadding)
        } else if (insights.totalTracksPlayed == 0) {
            MoodEmptyState(
                title = "Belum ada statistik dengar",
                subtitle = "Putar lagu favoritmu beberapa kali untuk melihat recap personal MOOD.",
                icon = Icons.Rounded.BarChart,
            )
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
                        )
                    }
                    itemsIndexed(
                        items = insights.topArtists,
                        key = { index, artist -> "artist_${index}_${artist.artistName}" },
                    ) { index, artist ->
                        TopArtistInsightRow(
                            rank = index + 1,
                            artist = artist,
                            onClick = {
                                viewModel.openArtistSearch(artist.artistName)
                                onOpenArtistSearch()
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
                        )
                    }
                    itemsIndexed(
                        items = insights.topTracks,
                        key = { _, affinity -> "top_track_${affinity.track.id}" },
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
        Column(
            modifier = Modifier.padding(14.dp),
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
