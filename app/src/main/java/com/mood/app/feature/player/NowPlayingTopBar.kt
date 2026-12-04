package com.mood.app.feature.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mood.app.ui.theme.MoodColors

/**
 * Balanced 3-slot top bar for [NowPlayingScreen] with collapse button, source subtitle,
 * and single Share action (queue lives exclusively in the bottom utility bar).
 */
@Composable
internal fun NowPlayingTopBar(
    subtitle: String,
    onBack: () -> Unit,
    onShareTrack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Tutup layar pemutar",
                tint = MoodColors.TextPrimary,
                modifier = Modifier.size(30.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "SEDANG DIPUTAR",
                style = MaterialTheme.typography.labelSmall,
                color = MoodColors.TextSecondary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelLarge,
                color = MoodColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }

        if (onShareTrack != null) {
            IconButton(
                onClick = onShareTrack,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "Bagikan lagu",
                    tint = MoodColors.TextPrimary,
                )
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }
    }
}
